package com.bumptech.glide.integration.cronet;

import android.util.Log;
import androidx.annotation.GuardedBy;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.ConcurrencyLimiter;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.ConcurrencyLimiter.PendingJob;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.Options;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.GlideExecutor.UncaughtThrowableStrategy;
import com.bumptech.glide.load.model.GlideUrl;
import com.google.common.base.Preconditions;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.chromium.net.CronetException;
import org.chromium.net.UrlRequest;
import org.chromium.net.UrlResponseInfo;

/**
 * Ensures that two simultaneous requests for exactly the same url make only a single http request.
 *
 * <p>Requests are started by Glide on multiple threads in a thread pool. An arbitrary number of
 * threads may attempt to start or cancel requests for one or more urls at once. Our goal is to
 * ensure:
 * <li>
 *
 *     <ul>
 *       A new request is made to cronet if a url is requested and no cronet request for that url is
 *       in progress
 *     </ul>
 *
 *     <ul>
 *       Subsequent requests for in progress urls do not make new requests to cronet, but are
 *       notified when the existing cronet request completes.
 *     </ul>
 *
 *     <ul>
 *       Cancelling a single request does not cancel the cronet request if multiple requests for the
 *       url have been made, but cancelling all requests for a url does cancel the cronet request.
 *     </ul>
 */
final class ChromiumRequestSerializer {
  private static final String TAG = "ChromiumSerializer";

  /**
   * Initial {@link Job#generation} value for unpooled jobs, which are never recycled through {@link
   * JobPool#put(Job)} and therefore never increment {@code generation}.
   */
  private static final int UNPOOLED_JOB_GENERATION = 0;

  private static final Map<Priority, Integer> GLIDE_TO_CHROMIUM_PRIORITY =
      new EnumMap<>(Priority.class);
  // Memoized so that all callers can share an instance.
  // Suppliers.memoize() is thread safe. See google3/java/com/google/common/base/Suppliers.java
  private static final Supplier<Executor> GLIDE_EXECUTOR_SUPPLIER =
      Suppliers.memoize(
          new Supplier<Executor>() {
            @Override
            public GlideExecutor get() {
              // Allow network operations, but use a single thread. See b/37684357.
              return GlideExecutor.newSourceExecutor(
                  1 /*threadCount*/, "chromium-serializer", UncaughtThrowableStrategy.DEFAULT);
            }
          });

  private abstract static class PriorityRunnable implements Runnable, Comparable<PriorityRunnable> {

    private final int priority;

    private PriorityRunnable(Priority priority) {
      this.priority = priority.ordinal();
    }

    @Override
    public final int compareTo(PriorityRunnable another) {
      if (another.priority > this.priority) {
        return -1;
      } else if (another.priority < this.priority) {
        return 1;
      }
      return 0;
    }
  }

  static {
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.IMMEDIATE, UrlRequest.Builder.REQUEST_PRIORITY_HIGHEST);
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.HIGH, UrlRequest.Builder.REQUEST_PRIORITY_MEDIUM);
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.NORMAL, UrlRequest.Builder.REQUEST_PRIORITY_LOW);
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.LOW, UrlRequest.Builder.REQUEST_PRIORITY_LOWEST);
  }

  private final JobPool jobPool;

  @GuardedBy("this")
  private final Map<GlideUrl, Job> jobs = new HashMap<>();

  private final CronetRequestFactory requestFactory;
  @Nullable private final DataLogger dataLogger;
  private final Options options;
  private final BufferQueue.BufferAllocator bufferAllocator;

  ChromiumRequestSerializer(
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable final GlideExecutor executor) {
    this(requestFactory, dataLogger, executor, Options.DEFAULT);
  }

  ChromiumRequestSerializer(
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable final GlideExecutor executor,
      Options options) {
    this(requestFactory, dataLogger, executor, options, ByteBuffer::allocateDirect);
  }

  ChromiumRequestSerializer(
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable final Executor executor,
      Options options,
      BufferQueue.BufferAllocator bufferAllocator) {
    this.requestFactory = requestFactory;
    this.dataLogger = dataLogger;
    this.options = Preconditions.checkNotNull(options);
    this.bufferAllocator = Preconditions.checkNotNull(bufferAllocator);
    if (executor == null) {
      this.jobPool = new JobPool(GLIDE_EXECUTOR_SUPPLIER);
    } else {
      this.jobPool =
          new JobPool(
              new Supplier<Executor>() {
                @Override
                public Executor get() {
                  return executor;
                }
              });
    }
  }

  void startRequest(Priority priority, GlideUrl glideUrl, Listener listener) {
    ConcurrencyLimiter limiter = options.concurrencyLimiter();
    boolean startNewRequest = false;
    Job job;
    final int jobGeneration;
    synchronized (this) {
      job = jobs.get(glideUrl);
      if (job == null) {
        startNewRequest = true;
        boolean unpooled = isolateJobLifecycle();
        job = unpooled ? jobPool.createUnpooled(glideUrl) : jobPool.get(glideUrl);
        job.setInitialPriority(priority);
        jobs.put(glideUrl, job);
      } else if (limiter != null) {
        job.maybePromotePriority(priority, limiter);
      }
      jobGeneration = job.addListenerAndGetGeneration(listener);
    }
    if (!startNewRequest) {
      return;
    }
    if (limiter == null) {
      executeStartRequest(job, jobGeneration, /* promoted= */ false, listener);
      return;
    }
    Map<String, String> headers;
    try {
      headers = glideUrl.getHeaders();
    } catch (RuntimeException | Error error) {
      if (shouldRethrowStartFailure(error, /* promoted= */ false)) {
        launchPromotedChain(job.onStartFailed(error, listener));
        throw error;
      }
      launchPromotedChain(job.onStartFailed(error, /* excludeListener= */ null));
      return;
    }
    if (job.recordHeadersAndAcquireOrEnqueue(headers, limiter)) {
      launchPromotedChain(executeStartRequest(job, jobGeneration, /* promoted= */ false, listener));
    }
  }

  void cancelRequest(GlideUrl glideUrl, Listener listener) {
    final Job job;
    synchronized (this) {
      job = jobs.get(glideUrl);
    }
    // Jobs may be cancelled before they are started.
    if (job != null) {
      job.removeListener(listener);
    }
  }

  /**
   * Builds and starts the Cronet request for {@code job}, returning the next queued {@link
   * PendingJob} to promote if this job immediately releases its concurrency slot.
   *
   * @throws RuntimeException if starting a direct (non-promoted) request fails with a runtime
   *     exception and {@link Options#catchBufferOutOfMemoryError()} is disabled.
   * @throws Error if starting a direct (non-promoted) request fails with a non-OOM {@link Error},
   *     or with {@link OutOfMemoryError} when {@link Options#catchBufferOutOfMemoryError()} is
   *     disabled.
   */
  @Nullable
  private PendingJob executeStartRequest(
      Job job, int jobGeneration, boolean promoted, @Nullable Listener initiatingListener) {
    if (options.concurrencyLimiter() != null) {
      if (job.isCancelled()) {
        return job.releaseSlot();
      }
      job.markStartTime();
    }
    if (Log.isLoggable(TAG, Log.VERBOSE)) {
      Log.v(TAG, "Fetching image url using cronet" + " url: " + job.glideUrl);
    }
    final UrlRequest cronetRequest;
    if (options.catchBufferOutOfMemoryError() || options.concurrencyLimiter() != null) {
      try {
        cronetRequest = buildAndStartCronetRequest(job);
      } catch (RuntimeException | Error error) {
        if (shouldRethrowStartFailure(error, promoted)) {
          launchPromotedChain(job.onStartFailed(error, initiatingListener));
          throw error;
        }
        return job.onStartFailed(error, /* excludeListener= */ null);
      }
    } else {
      cronetRequest = buildAndStartCronetRequest(job);
    }

    // It's possible we will be cancelled between adding the job to the job list and starting the
    // corresponding request. We don't want to hold a lock while starting the request, because
    // starting the request may block for a while and we need cancellation to happen quickly (it
    // happens on the main thread). Publish cronetRequest or detect pre-start cancellation under
    // ChromiumRequestSerializer.this, checking jobGeneration in case start() already finished and
    // returned this Job to jobPool.
    if (job.publishRequestOrShouldCancel(jobGeneration, cronetRequest)) {
      cronetRequest.cancel();
    }
    return null;
  }

  private boolean shouldRethrowStartFailure(Throwable error, boolean promoted) {
    return !promoted
        && (!options.catchBufferOutOfMemoryError()
            || !(error instanceof RuntimeException || error instanceof OutOfMemoryError));
  }

  private UrlRequest buildAndStartCronetRequest(Job job) {
    Map<String, String> headers =
        options.concurrencyLimiter() != null ? job.headers() : job.glideUrl.getHeaders();
    UrlRequest cronetRequest =
        requestFactory
            .newRequest(
                job.glideUrl.toStringUrl(),
                GLIDE_TO_CHROMIUM_PRIORITY.get(job.priority()),
                headers,
                job)
            .build();
    cronetRequest.start();
    return cronetRequest;
  }

  private boolean isolateJobLifecycle() {
    return options.discardBuffersOnCancel() || options.concurrencyLimiter() != null;
  }

  private static void launchPromotedChain(@Nullable PendingJob first) {
    for (PendingJob cur = first; cur != null; ) {
      cur = cur.onDequeuedWithSlot();
    }
  }

  private boolean guardJobIdentity() {
    return options.guardActiveJobEviction()
        || isolateJobLifecycle()
        || options.catchBufferOutOfMemoryError();
  }

  private static IOException getExceptionIfFailed(
      UrlResponseInfo info, IOException e, boolean wasCancelled) {
    if (wasCancelled) {
      return null;
    } else if (e != null) {
      return e;
    } else if (info.getHttpStatusCode() != HttpURLConnection.HTTP_OK) {
      return new HttpException(info.getHttpStatusCode());
    }
    return null;
  }

  /**
   * Manages a single cronet request for a single url with one or more active listeners.
   *
   * <p>Cronet requests are cancelled when all listeners are removed.
   */
  private final class Job extends UrlRequest.Callback {
    private final List<Listener> listeners = new ArrayList<>(2);

    private GlideUrl glideUrl;

    @GuardedBy("ChromiumRequestSerializer.this")
    private Priority priority;

    @GuardedBy("ChromiumRequestSerializer.this")
    @Nullable
    private Map<String, String> resolvedHeaders;

    @Nullable private final AtomicBoolean occupiesSlot;
    private long startTime;

    // Incremented in clearListeners() each time this Job is returned to JobPool for reuse so
    // startRequest() can detect if a fast-finishing request already recycled this Job.
    @GuardedBy("ChromiumRequestSerializer.this")
    private int generation;

    @GuardedBy("ChromiumRequestSerializer.this")
    @Nullable
    private UrlRequest request;

    private long endTimeMs;
    private long responseStartTimeMs;

    @GuardedBy("ChromiumRequestSerializer.this")
    private boolean isCancelled;

    @GuardedBy("ChromiumRequestSerializer.this")
    @Nullable
    private IOException readFailureException;

    @GuardedBy("ChromiumRequestSerializer.this")
    private boolean isFinished;

    private BufferQueue.Builder builder;

    @GuardedBy("ChromiumRequestSerializer.this")
    @Nullable
    private BufferQueue.DiscardableBuilder discardableBuilder;

    private final Supplier<Executor> executorSupplier;
    @Nullable private final PendingJob pendingHandle;

    private Job(Supplier<Executor> executorSupplier) {
      this.executorSupplier = executorSupplier;
      if (options.concurrencyLimiter() != null) {
        this.occupiesSlot = new AtomicBoolean(false);
        this.pendingHandle =
            new PendingJob(() -> {
              occupiesSlot.set(true);
              return executeStartRequest(
                  Job.this,
                  UNPOOLED_JOB_GENERATION,
                  /* promoted= */ true,
                  /* initiatingListener= */ null);
            });
      } else {
        this.occupiesSlot = null;
        this.pendingHandle = null;
      }
    }

    @Nullable
    private PendingJob releaseSlot() {
      ConcurrencyLimiter limiter = options.concurrencyLimiter();
      return limiter != null && occupiesSlot != null && occupiesSlot.compareAndSet(true, false)
          ? limiter.releaseAndPollNext()
          : null;
    }

    private void init(GlideUrl glideUrl) {
      startTime = System.currentTimeMillis();
      this.glideUrl = glideUrl;
    }

    private void markStartTime() {
      startTime = System.currentTimeMillis();
    }

    private void setInitialPriority(Priority initialPriority) {
      synchronized (ChromiumRequestSerializer.this) {
        priority = initialPriority;
      }
    }

    private boolean recordHeadersAndAcquireOrEnqueue(
        Map<String, String> headers, ConcurrencyLimiter limiter) {
      synchronized (ChromiumRequestSerializer.this) {
        if (isCancelled || isFinished) {
          isFinished = true;
          return false;
        }
        resolvedHeaders = headers;
        if (pendingHandle != null) {
          boolean acquired = limiter.tryAcquireOrEnqueue(pendingHandle, priority);
          if (acquired && occupiesSlot != null) {
            occupiesSlot.set(true);
          }
          return acquired;
        }
        return true;
      }
    }

    @Nullable
    private Map<String, String> headers() {
      synchronized (ChromiumRequestSerializer.this) {
        return resolvedHeaders;
      }
    }

    private void maybePromotePriority(Priority newPriority, ConcurrencyLimiter limiter) {
      synchronized (ChromiumRequestSerializer.this) {
        if (newPriority.compareTo(priority) < 0) {
          priority = newPriority;
          if (pendingHandle != null) {
            limiter.maybePromote(pendingHandle, newPriority);
          }
        }
      }
    }

    private int addListenerAndGetGeneration(Listener listener) {
      synchronized (ChromiumRequestSerializer.this) {
        listeners.add(listener);
        return generation;
      }
    }

    private boolean publishRequestOrShouldCancel(int expectedGeneration, UrlRequest cronetRequest) {
      synchronized (ChromiumRequestSerializer.this) {
        if (isFinished) {
          return false;
        }
        if (guardJobIdentity() && generation != expectedGeneration) {
          // generation only increments in clearListeners() when onRequestFinished returns this Job
          // to jobPool:
          // 1. cronetRequest has already completed, failed, or been cancelled, so we no longer need
          //    to retain a reference to it.
          // 2. We must not publish cronetRequest into this.request (which now belongs to the pooled
          //    or reused Job) or return true to cancel it again.
          return false;
        }
        if (isCancelled) {
          return true;
        }
        request = cronetRequest;
        return false;
      }
    }

    @Nullable
    private PendingJob onStartFailed(Throwable cause, @Nullable Listener excludeListener) {
      PendingJob next = null;
      boolean slotReleased = false;
      List<Listener> toNotify = null;
      try {
        synchronized (ChromiumRequestSerializer.this) {
          if (!isFinished) {
            isFinished = true;
            if (jobs.get(glideUrl) == this) {
              jobs.remove(glideUrl);
            }
            if (!isCancelled) {
              try {
                for (int i = 0, size = listeners.size(); i < size; i++) {
                  Listener listener = listeners.get(i);
                  if (!Objects.equals(listener, excludeListener)) {
                    if (toNotify == null) {
                      toNotify = new ArrayList<>(size);
                    }
                    toNotify.add(listener);
                  }
                }
              } finally {
                listeners.clear();
              }
            }
          }
        }
        next = releaseSlot();
        slotReleased = true;
        if (toNotify != null) {
          Exception failure =
              cause instanceof Exception ? (Exception) cause : new IOException(cause);
          for (int i = 0, size = toNotify.size(); i < size; i++) {
            toNotify.get(i).onRequestFailed(failure);
          }
        }
        return next;
      } catch (RuntimeException | Error thrown) {
        if (!slotReleased) {
          next = releaseSlot();
        }
        launchPromotedChain(next);
        throw thrown;
      }
    }

    private void removeListener(Listener listener) {
      UrlRequest requestToCancel = null;
      BufferQueue.DiscardableBuilder builderToDiscard = null;
      synchronized (ChromiumRequestSerializer.this) {
        // Note: multiple cancellation calls + a subsequent request for a url may mean we fail to
        // remove the listener here because that listener is actually for a previous request. Since
        // that race is harmless, we simply ignore it.
        if (isolateJobLifecycle() && (isFinished || isCancelled)) {
          return;
        }
        if (options.catchBufferOutOfMemoryError() && isFinished) {
          return;
        }
        boolean removed = listeners.remove(listener);
        if (guardJobIdentity() && !removed) {
          return;
        }
        if (listeners.isEmpty()) {
          isCancelled = true;
          if (options.discardBuffersOnCancel()) {
            builderToDiscard = discardableBuilder;
            discardableBuilder = null;
          }
          requestToCancel = request;
          request = null;
          // Only remove the entry if it still maps to this Job (see onRequestFinished).
          if (!guardJobIdentity() || jobs.get(glideUrl) == this) {
            jobs.remove(glideUrl);
          }
          ConcurrencyLimiter limiter = options.concurrencyLimiter();
          if (limiter != null && pendingHandle != null && limiter.removePending(pendingHandle)) {
            isFinished = true;
          }
        }
      }

      if (builderToDiscard != null) {
        builderToDiscard.discard();
      }
      // The request may not have started yet, so requestToCancel may be null.
      if (requestToCancel != null) {
        requestToCancel.cancel();
      }
    }

    @Override
    public void onRedirectReceived(UrlRequest urlRequest, UrlResponseInfo urlResponseInfo, String s)
        throws Exception {
      if (options.discardBuffersOnCancel() && isCancelled()) {
        urlRequest.cancel();
        return;
      }
      urlRequest.followRedirect();
    }

    @Override
    public void onResponseStarted(UrlRequest request, UrlResponseInfo info) {
      responseStartTimeMs = System.currentTimeMillis();
      if (options.discardBuffersOnCancel()) {
        if (isCancelled()) {
          request.cancel();
          return;
        }
        BufferQueue.DiscardableBuilder newBuilder = BufferQueue.discardableBuilder(bufferAllocator);
        final ByteBuffer firstBuffer;
        if (options.catchBufferOutOfMemoryError()) {
          try {
            firstBuffer = newBuilder.getFirstBuffer(info);
          } catch (RuntimeException | OutOfMemoryError error) {
            newBuilder.discard();
            recordReadFailureAndCancel(request, "Initial buffer alloc failed", error);
            return;
          }
        } else {
          firstBuffer = newBuilder.getFirstBuffer(info);
        }
        boolean cancelled;
        synchronized (ChromiumRequestSerializer.this) {
          cancelled = isCancelled;
          if (!cancelled) {
            discardableBuilder = newBuilder;
          }
        }
        if (cancelled) {
          newBuilder.discard();
          request.cancel();
          return;
        }
        request.read(firstBuffer);
        return;
      }
      if (options.catchBufferOutOfMemoryError()) {
        BufferQueue.Builder newBuilder = BufferQueue.builder(bufferAllocator);
        final ByteBuffer firstBuffer;
        try {
          firstBuffer = newBuilder.getFirstBuffer(info);
        } catch (RuntimeException | OutOfMemoryError error) {
          recordReadFailureAndCancel(request, "Initial buffer alloc failed", error);
          return;
        }
        builder = newBuilder;
        request.read(firstBuffer);
        return;
      }
      builder = BufferQueue.builder(bufferAllocator);
      request.read(builder.getFirstBuffer(info));
    }

    @Override
    public void onReadCompleted(
        UrlRequest urlRequest, UrlResponseInfo urlResponseInfo, ByteBuffer byteBuffer)
        throws Exception {
      if (options.discardBuffersOnCancel()) {
        BufferQueue.DiscardableBuilder localBuilder;
        synchronized (ChromiumRequestSerializer.this) {
          localBuilder = isCancelled ? null : discardableBuilder;
        }
        if (localBuilder != null) {
          ByteBuffer next = null;
          try {
            next = localBuilder.getNextBuffer(byteBuffer);
          } catch (IllegalStateException e) {
            // Expected when removeListener() concurrently calls discard() while getNextBuffer() is
            // running outside the serializer lock; fall through to cancel the Cronet request
            // cleanly instead of propagating a CallbackException to Cronet.
            if (!isCancelled()) {
              if (options.catchBufferOutOfMemoryError()) {
                recordReadFailureAndCancel(urlRequest, "Chunk buffer alloc failed", e);
                return;
              }
              throw e;
            }
          } catch (RuntimeException | OutOfMemoryError error) {
            if (!options.catchBufferOutOfMemoryError()) {
              throw error;
            }
            recordReadFailureAndCancel(urlRequest, "Chunk buffer alloc failed", error);
            return;
          }
          if (next != null && !isCancelled()) {
            urlRequest.read(next);
            return;
          }
        }
        urlRequest.cancel();
        return;
      }
      if (options.catchBufferOutOfMemoryError()) {
        final ByteBuffer next;
        try {
          next = builder == null ? null : builder.getNextBuffer(byteBuffer);
        } catch (RuntimeException | OutOfMemoryError error) {
          recordReadFailureAndCancel(urlRequest, "Chunk buffer alloc failed", error);
          return;
        }
        if (next != null) {
          urlRequest.read(next);
        }
        return;
      }
      urlRequest.read(builder.getNextBuffer(byteBuffer));
    }

    @Override
    public void onSucceeded(UrlRequest request, final UrlResponseInfo info) {
      boolean cancelled = options.discardBuffersOnCancel() && isCancelled();
      executeOrReleaseSlot(
          new PriorityRunnable(completionPriority(cancelled)) {
            @Override
            public void run() {
              if (options.concurrencyLimiter() == null) {
                runSucceeded(info);
                return;
              }
              try {
                runSucceeded(info);
              } finally {
                launchPromotedChain(releaseSlot());
              }
            }
          });
    }

    @Override
    public void onFailed(
        UrlRequest urlRequest, final UrlResponseInfo urlResponseInfo, final CronetException e) {
      if (options.discardBuffersOnCancel()) {
        discardBuilder();
      }
      executeOrReleaseSlot(
          new PriorityRunnable(completionPriority(/* expedite= */ true)) {
            @Override
            public void run() {
              onRequestFinished(urlResponseInfo, e, /* wasCancelled= */ false, /* buffer= */ null);
            }
          });
    }

    @Override
    public void onCanceled(UrlRequest urlRequest, @Nullable final UrlResponseInfo urlResponseInfo) {
      if (options.discardBuffersOnCancel()) {
        discardBuilder();
      }
      executeOrReleaseSlot(
          new PriorityRunnable(completionPriority(/* expedite= */ true)) {
            @Override
            public void run() {
              if (options.catchBufferOutOfMemoryError()) {
                IOException failure = readFailureException();
                onRequestFinished(
                    urlResponseInfo,
                    /* e= */ failure,
                    /* wasCancelled= */ failure == null,
                    /* buffer= */ null);
                return;
              }
              onRequestFinished(
                  urlResponseInfo, /* e= */ null, /* wasCancelled= */ true, /* buffer= */ null);
            }
          });
    }

    private void recordReadFailureAndCancel(
        UrlRequest urlRequest, String message, Throwable cause) {
      BufferQueue.DiscardableBuilder builderToDiscard = null;
      synchronized (ChromiumRequestSerializer.this) {
        if (!isCancelled) {
          readFailureException = new IOException(message, cause);
        }
        if (options.discardBuffersOnCancel()) {
          builderToDiscard = discardableBuilder;
          discardableBuilder = null;
        }
      }
      builder = null;
      if (builderToDiscard != null) {
        builderToDiscard.discard();
      }
      urlRequest.cancel();
    }

    @Nullable
    private IOException readFailureException() {
      synchronized (ChromiumRequestSerializer.this) {
        return readFailureException;
      }
    }

    private void finishCoalesce(BufferQueue queue, UrlResponseInfo info) {
      if (!options.catchBufferOutOfMemoryError()) {
        onRequestFinished(info, /* e= */ null, /* wasCancelled= */ false, queue.coalesceToBuffer());
        return;
      }
      final ByteBuffer coalesced;
      try {
        coalesced = queue.coalesceToBuffer();
      } catch (RuntimeException | OutOfMemoryError error) {
        onRequestFinished(
            info,
            /* e= */ new IOException("Coalesce failed", error),
            /* wasCancelled= */ false,
            /* buffer= */ null);
        return;
      }
      onRequestFinished(info, /* e= */ null, /* wasCancelled= */ false, coalesced);
    }

    private void runSucceeded(UrlResponseInfo info) {
      if (options.discardBuffersOnCancel()) {
        BufferQueue.DiscardableBuilder localBuilder = claimBuilderForSucceeded();
        if (localBuilder == null) {
          IOException failure =
              options.catchBufferOutOfMemoryError() ? readFailureException() : null;
          onRequestFinished(
              info, /* e= */ failure, /* wasCancelled= */ failure == null, /* buffer= */ null);
          return;
        }
        finishCoalesce(localBuilder.build(), info);
        return;
      }
      if (options.catchBufferOutOfMemoryError()) {
        if (builder == null) {
          IOException failure = readFailureException();
          onRequestFinished(
              info, /* e= */ failure, /* wasCancelled= */ failure == null, /* buffer= */ null);
          return;
        }
        finishCoalesce(builder.build(), info);
        return;
      }
      onRequestFinished(
          info, /* e= */ null, /* wasCancelled= */ false, builder.build().coalesceToBuffer());
    }

    private boolean isCancelled() {
      synchronized (ChromiumRequestSerializer.this) {
        return isCancelled;
      }
    }

    private void discardBuilder() {
      BufferQueue.DiscardableBuilder toDiscard;
      synchronized (ChromiumRequestSerializer.this) {
        toDiscard = discardableBuilder;
        discardableBuilder = null;
      }
      if (toDiscard != null) {
        toDiscard.discard();
      }
    }

    private Priority priority() {
      synchronized (ChromiumRequestSerializer.this) {
        return priority;
      }
    }

    private Priority completionPriority(boolean expedite) {
      return options.discardBuffersOnCancel() && expedite ? Priority.IMMEDIATE : priority();
    }

    @Nullable
    private BufferQueue.DiscardableBuilder claimBuilderForSucceeded() {
      synchronized (ChromiumRequestSerializer.this) {
        BufferQueue.DiscardableBuilder builderToClaim = discardableBuilder;
        discardableBuilder = null;
        return builderToClaim;
      }
    }

    private void executeOrReleaseSlot(Runnable task) {
      if (options.concurrencyLimiter() == null) {
        executorSupplier.get().execute(task);
        return;
      }
      try {
        executorSupplier.get().execute(task);
      } catch (RuntimeException | Error error) {
        List<Listener> toNotify = null;
        BufferQueue.DiscardableBuilder toDiscard = null;
        PendingJob next = null;
        boolean slotReleased = false;
        try {
          synchronized (ChromiumRequestSerializer.this) {
            boolean shouldNotify = !isFinished && !isCancelled && !listeners.isEmpty();
            isFinished = true;
            request = null;
            if (jobs.get(glideUrl) == this) {
              jobs.remove(glideUrl);
            }
            toDiscard = discardableBuilder;
            discardableBuilder = null;
            try {
              if (shouldNotify) {
                toNotify = new ArrayList<>(listeners);
              }
            } finally {
              listeners.clear();
            }
          }
          if (toDiscard != null) {
            toDiscard.discard();
            toDiscard = null;
          }
          builder = null;
          next = releaseSlot();
          slotReleased = true;
          if (toNotify != null) {
            Exception failure =
                error instanceof Exception
                    ? (Exception) error
                    : new RejectedExecutionException("Failed to schedule completion", error);
            for (int i = 0, size = toNotify.size(); i < size; i++) {
              toNotify.get(i).onRequestFailed(failure);
            }
          }
        } finally {
          if (toDiscard != null) {
            toDiscard.discard();
          }
          builder = null;
          if (!slotReleased) {
            next = releaseSlot();
          }
          launchPromotedChain(next);
        }
        throw error;
      }
    }

    private void onRequestFinished(
        UrlResponseInfo info, @Nullable IOException e, boolean wasCancelled, ByteBuffer buffer) {
      if (options.concurrencyLimiter() == null) {
        finishRequest(info, e, wasCancelled, buffer);
        return;
      }
      try {
        finishRequest(info, e, wasCancelled, buffer);
      } finally {
        launchPromotedChain(releaseSlot());
      }
    }

    private void finishRequest(
        UrlResponseInfo info, @Nullable IOException e, boolean wasCancelled, ByteBuffer buffer) {
      synchronized (ChromiumRequestSerializer.this) {
        if (isolateJobLifecycle() || options.catchBufferOutOfMemoryError()) {
          isFinished = true;
          request = null;
          wasCancelled = wasCancelled || isCancelled;
        }
        // When a Job is cancelled, removeListener() removes glideUrl from jobs immediately on the
        // caller thread, while Cronet invokes onCanceled() (or a racing completion callback)
        // asynchronously later. If glideUrl was requested again in that window, jobs.get(glideUrl)
        // already points to the newer active Job and must not be evicted by this finishing Job.
        if (!guardJobIdentity() || jobs.get(glideUrl) == this) {
          jobs.remove(glideUrl);
        }
      }

      Exception exception = getExceptionIfFailed(info, e, wasCancelled);
      boolean isSuccess = exception == null && !wasCancelled;

      endTimeMs = System.currentTimeMillis();

      maybeLogResult(isSuccess, exception, wasCancelled, buffer);
      if (isSuccess) {
        notifySuccess(buffer);
      } else {
        notifyFailure(exception);
      }

      if (dataLogger != null) {
        dataLogger.logNetworkData(info, startTime, responseStartTimeMs, endTimeMs);
      }
      if (isolateJobLifecycle()) {
        discardBuilder();
        builder = null;
        return;
      }
      builder = null;

      jobPool.put(this);
    }

    private void notifySuccess(ByteBuffer buffer) {
      ByteBuffer toNotify = buffer;
      /* Locking here isn't necessary and is potentially dangerous. There's an optimization in
       * Glide that avoids re-posting results if the callback onRequestComplete triggers is called
       * on the calling thread. If that were ever to happen here (the request is cached in memory?),
       * this might block all requests for a while. Locking isn't necessary because the Job is
       * removed from the serializer's job set at the beginning of onRequestFinished. After that
       * point, whatever thread we're on is the only one that has access to the Job. Subsequent
       * requests for the same image would trigger an additional RPC/Job. */
      for (int i = 0, size = listeners.size(); i < size; i++) {
        Listener listener = listeners.get(i);
        listener.onRequestComplete(toNotify);
        toNotify = (ByteBuffer) toNotify.asReadOnlyBuffer().position(0);
      }
    }

    private void notifyFailure(Exception exception) {
      /* Locking here isn't necessary and is potentially dangerous. There's an optimization in
       * Glide that avoids re-posting results if the callback onRequestComplete triggers is called
       * on the calling thread. If that were ever to happen here (the request is cached in memory?),
       * this might block all requests for a while. Locking isn't necessary because the Job is
       * removed from the serializer's job set at the beginning of onRequestFinished. After that
       * point, whatever thread we're on is the only one that has access to the Job. Subsequent
       * requests for the same image would trigger an additional RPC/Job. */
      for (int i = 0, size = listeners.size(); i < size; i++) {
        Listener listener = listeners.get(i);
        listener.onRequestFailed(exception);
      }
    }

    private void maybeLogResult(
        boolean isSuccess, Exception exception, boolean wasCancelled, ByteBuffer buffer) {
      if (isSuccess && Log.isLoggable(TAG, Log.VERBOSE)) {
        Log.v(
            TAG,
            "Successfully completed request"
                + ", url: "
                + glideUrl
                + ", duration: "
                + (System.currentTimeMillis() - startTime)
                + ", file size: "
                + (buffer.limit() / 1024)
                + "kb");
      } else if (!isSuccess && Log.isLoggable(TAG, Log.WARN) && !wasCancelled) {
        Log.w(TAG, "Request failed, url: " + glideUrl, exception);
      }
    }

    /**
     * Resets state when {@link JobPool#put(Job)} returns this {@link Job} to the pool for reuse.
     */
    private void clearListeners() {
      synchronized (ChromiumRequestSerializer.this) {
        generation++;
        listeners.clear();
        request = null;
        isCancelled = false;
        if (options.catchBufferOutOfMemoryError()) {
          isFinished = false;
          readFailureException = null;
        }
      }
    }
  }

  private class JobPool {
    private static final int MAX_POOL_SIZE = 50;
    private final ArrayDeque<Job> pool = new ArrayDeque<>();
    private final Supplier<Executor> executorSupplier;

    public JobPool(Supplier<Executor> executorSupplier) {
      this.executorSupplier = executorSupplier;
    }

    Job createUnpooled(GlideUrl glideUrl) {
      Job job = new Job(executorSupplier);
      job.init(glideUrl);
      return job;
    }

    public synchronized Job get(GlideUrl glideUrl) {
      Job job = pool.poll();
      if (job == null) {
        job = new Job(executorSupplier);
      }
      job.init(glideUrl);
      return job;
    }

    public void put(Job job) {
      job.clearListeners();
      synchronized (this) {
        if (pool.size() < MAX_POOL_SIZE) {
          pool.offer(job);
        }
      }
    }
  }

  interface Listener {
    void onRequestComplete(ByteBuffer byteBuffer);

    void onRequestFailed(@Nullable Exception e);
  }
}
