package com.bumptech.glide.integration.cronet;

import androidx.annotation.GuardedBy;
import androidx.annotation.IntRange;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.util.ByteBufferUtil;
import com.google.common.base.Preconditions;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import com.google.errorprone.annotations.ThreadSafe;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Comparator;
import java.util.PriorityQueue;

/**
 * A {@link com.bumptech.glide.load.model.ModelLoader} for loading urls using cronet.
 *
 * <p>You can optionally pass an executor to the constructor for handling cronet callbacks in {@link
 * ChromiumRequestSerializer}. If the executor is not provided, it will be created for you.
 *
 * @param <T> The type of data this loader will load.
 */
public final class ChromiumUrlLoader<T> implements ModelLoader<GlideUrl, T> {

  /**
   * Priority-ordered limiter bounding simultaneous in-flight Cronet requests across loaders.
   *
   * <p>Create an instance via {@link #create(int)} and pass it to {@link
   * Options.Builder#setConcurrencyLimiter(ConcurrencyLimiter)} so multiple loaders (for example
   * {@link ByteBufferFactory} and {@link StreamFactory}) share one concurrency budget. Its internal
   * slot-scheduling methods are package-private so {@link ChromiumRequestSerializer} exclusively
   * manages acquire, promotion, cancellation, and release transitions.
   *
   * <p>This class is thread-safe.
   */
  @ThreadSafe
  public static final class ConcurrencyLimiter {
    private static final Comparator<PendingJob> PENDING_JOB_COMPARATOR =
        (a, b) -> {
          int diff = a.priority.compareTo(b.priority);
          return diff != 0 ? diff : Long.compare(a.sequenceNumber, b.sequenceNumber);
        };

    private final int maxConcurrentRequests;

    // A single monitor guards pendingJobs, inFlightRequests, nextSequenceNumber, and PendingJob
    // queue state together so compound transitions stay atomic: (1) tryAcquireOrEnqueue vs
    // releaseAndPollNext cannot strand a pending job with inFlightRequests == 0, and
    // (2) maybePromote's remove/re-priority/offer cannot race with removePending or poll.
    @GuardedBy("this")
    private final PriorityQueue<PendingJob> pendingJobs =
        new PriorityQueue<>(/* initialCapacity= */ 11, PENDING_JOB_COMPARATOR);

    @GuardedBy("this")
    private int inFlightRequests;

    @GuardedBy("this")
    private long nextSequenceNumber;

    private ConcurrencyLimiter(int max) {
      Preconditions.checkArgument(max > 0, "maxConcurrentRequests must be > 0, got: %s", max);
      this.maxConcurrentRequests = max;
    }

    /**
     * Creates a limiter allowing at most {@code maxConcurrentRequests} simultaneous requests.
     *
     * @param maxConcurrentRequests Positive maximum number of simultaneous in-flight requests.
     * @throws IllegalArgumentException if {@code maxConcurrentRequests} is less than 1.
     */
    public static ConcurrencyLimiter create(@IntRange(from = 1) int maxConcurrentRequests) {
      return new ConcurrencyLimiter(maxConcurrentRequests);
    }

    /**
     * Attempts to acquire an in-flight slot immediately for {@code job}, or enqueues {@code job} in
     * {@code initialPriority} order (FIFO within a priority) if all slots are occupied.
     *
     * @return {@code true} if a slot was acquired immediately, or {@code false} if {@code job} was
     *     enqueued to wait for a future {@link #releaseAndPollNext()} handoff.
     */
    synchronized boolean tryAcquireOrEnqueue(PendingJob job, Priority initialPriority) {
      job.priority = initialPriority;
      job.sequenceNumber = nextSequenceNumber++;
      if (inFlightRequests < maxConcurrentRequests) {
        inFlightRequests++;
        return true;
      }
      job.enqueued = true;
      pendingJobs.offer(job);
      return false;
    }

    /**
     * Promotes {@code job} in the pending queue if it is still queued and {@code newPriority} is
     * higher (lower ordinal) than its current queued priority.
     */
    synchronized void maybePromote(PendingJob job, Priority newPriority) {
      if (job.enqueued && newPriority.compareTo(job.priority) < 0) {
        pendingJobs.remove(job);
        job.priority = newPriority;
        pendingJobs.offer(job);
      }
    }

    /**
     * Removes {@code job} from the pending queue if it has not yet been dequeued for execution.
     *
     * @return {@code true} if {@code job} was still queued and removed without occupying a slot.
     */
    synchronized boolean removePending(PendingJob job) {
      boolean wasEnqueued = job.enqueued;
      job.enqueued = false;
      return wasEnqueued && pendingJobs.remove(job);
    }

    /**
     * Releases one occupied in-flight slot: if a pending job is waiting, hands the slot directly to
     * the highest-priority pending job and returns it; otherwise decrements the in-flight count and
     * returns {@code null}.
     */
    @Nullable
    synchronized PendingJob releaseAndPollNext() {
      PendingJob next = pendingJobs.poll();
      if (next != null) {
        next.enqueued = false;
        return next;
      }
      inFlightRequests--;
      return null;
    }

    /** Callback invoked outside the limiter monitor after a {@link PendingJob} receives a slot. */
    interface DequeueCallback {
      /**
       * @return the next pending job to promote if the job immediately releases the slot again (for
       *     example because it was cancelled before starting), or {@code null} otherwise.
       */
      @Nullable
      PendingJob onDequeued();
    }

    /** Internal queue entry representing a serializer job waiting for a concurrency slot. */
    static final class PendingJob {
      private final DequeueCallback dequeueCallback;
      private Priority priority = Priority.NORMAL;
      private long sequenceNumber;
      private boolean enqueued;

      PendingJob(DequeueCallback dequeueCallback) {
        this.dequeueCallback = Preconditions.checkNotNull(dequeueCallback);
      }

      @Nullable
      PendingJob onDequeuedWithSlot() {
        return dequeueCallback.onDequeued();
      }
    }
  }

  /**
   * Opt-in behavioral configuration for {@link ChromiumUrlLoader} factories.
   *
   * <p>All opt-in options are disabled or unbounded by default (boolean flags default to {@code
   * false}, concurrency defaults to unbounded/{@code null}) so existing callers retain legacy
   * behavior unless explicitly enabled. Configuration is fixed after building, while any configured
   * {@link ConcurrencyLimiter} holds shared runtime state.
   */
  public static final class Options {
    static final Options DEFAULT = builder().build();

    private final boolean guardActiveJobEviction;
    private final boolean discardBuffersOnCancel;
    private final boolean catchBufferOutOfMemoryError;
    @Nullable private final ConcurrencyLimiter concurrencyLimiter;

    private Options(Builder builder) {
      this.guardActiveJobEviction = builder.guardActiveJobEviction;
      this.discardBuffersOnCancel = builder.discardBuffersOnCancel;
      this.catchBufferOutOfMemoryError = builder.catchBufferOutOfMemoryError;
      this.concurrencyLimiter =
          builder.concurrencyLimiter != null
              ? builder.concurrencyLimiter
              : (builder.maxConcurrentRequests > 0
                  ? ConcurrencyLimiter.create(builder.maxConcurrentRequests)
                  : null);
    }

    /** Creates a new {@link Builder} with all opt-in options disabled by default. */
    public static Builder builder() {
      return new Builder();
    }

    boolean guardActiveJobEviction() {
      return guardActiveJobEviction;
    }

    boolean discardBuffersOnCancel() {
      return discardBuffersOnCancel;
    }

    boolean catchBufferOutOfMemoryError() {
      return catchBufferOutOfMemoryError;
    }

    @Nullable
    ConcurrencyLimiter concurrencyLimiter() {
      return concurrencyLimiter;
    }

    /** Builder for {@link Options}. */
    public static final class Builder {
      private boolean guardActiveJobEviction;
      private boolean discardBuffersOnCancel;
      private boolean catchBufferOutOfMemoryError;
      private int maxConcurrentRequests;
      @Nullable private ConcurrencyLimiter concurrencyLimiter;

      private Builder() {}

      /**
       * When enabled, {@link ChromiumRequestSerializer} verifies job identity before removing a URL
       * entry from its active-request map on cancellation or completion, preventing a delayed
       * callback from a cancelled request from evicting a newly started request for the same URL.
       */
      public Builder setGuardActiveJobEviction(boolean enabled) {
        this.guardActiveJobEviction = enabled;
        return this;
      }

      /**
       * Sets whether cancelled requests eagerly discard queued response chunks, skip response
       * coalescing, expedite cancel and failure cleanup to immediate priority, use unpooled job
       * lifecycles, and implicitly guard active job eviction.
       */
      @CanIgnoreReturnValue
      public Builder setDiscardBuffersOnCancel(boolean enabled) {
        this.discardBuffersOnCancel = enabled;
        return this;
      }

      /**
       * Sets whether {@link OutOfMemoryError} and {@link RuntimeException} thrown during Cronet
       * request creation or start, {@link BufferQueue} allocation, or response coalescing are
       * caught instead of crashing the callback or executor thread. When enabled, queued buffers
       * are discarded, the in-flight request is cancelled, active job tracking is cleaned up (with
       * active job eviction guarding enabled), and listeners are notified via {@code
       * onRequestFailed} with an {@link java.io.IOException}.
       */
      @CanIgnoreReturnValue
      public Builder setCatchBufferOutOfMemoryError(boolean enabled) {
        this.catchBufferOutOfMemoryError = enabled;
        return this;
      }

      /**
       * Sets a positive cap on simultaneous in-flight Cronet requests by creating a {@link
       * ConcurrencyLimiter} shared by loaders built from this {@link Options} instance (use {@link
       * #setConcurrencyLimiter} to share across {@link Options} instances). Excess requests queue
       * in Glide {@link Priority} order (FIFO within a priority), promote when a higher-priority
       * request arrives for the same URL, are removed immediately on cancel, use unpooled job
       * lifecycles, and implicitly guard active job eviction.
       *
       * @param maxConcurrentRequests Positive maximum number of simultaneous in-flight requests.
       * @throws IllegalArgumentException if {@code maxConcurrentRequests} is less than 1.
       */
      @CanIgnoreReturnValue
      public Builder setMaxConcurrentRequests(@IntRange(from = 1) int maxConcurrentRequests) {
        Preconditions.checkArgument(
            maxConcurrentRequests > 0,
            "maxConcurrentRequests must be > 0, got: %s",
            maxConcurrentRequests);
        this.maxConcurrentRequests = maxConcurrentRequests;
        this.concurrencyLimiter = null;
        return this;
      }

      /**
       * Sets a shared {@link ConcurrencyLimiter} (or {@code null} for unbounded concurrency). When
       * non-null, excess requests queue in Glide {@link Priority} order (FIFO within a priority),
       * promote on higher-priority callers for the same URL, are removed immediately on cancel, use
       * unpooled job lifecycles, and implicitly guard active job eviction.
       */
      @CanIgnoreReturnValue
      public Builder setConcurrencyLimiter(@Nullable ConcurrencyLimiter concurrencyLimiter) {
        this.concurrencyLimiter = concurrencyLimiter;
        this.maxConcurrentRequests = 0;
        return this;
      }

      /**
       * Builds an {@link Options} instance with fixed configuration (any configured {@link
       * ConcurrencyLimiter} holds shared runtime state).
       */
      public Options build() {
        return new Options(this);
      }
    }
  }

  private final ChromiumRequestSerializer requestSerializer;
  private final ByteBufferParser<T> parser;

  ChromiumUrlLoader(CronetRequestFactory requestFactory, ByteBufferParser<T> parser) {
    this(parser, requestFactory, null /*dataLogger*/);
  }

  ChromiumUrlLoader(
      ByteBufferParser<T> parser,
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger) {
    this(parser, requestFactory, dataLogger, /* executor= */ null, Options.DEFAULT);
  }

  ChromiumUrlLoader(
      ByteBufferParser<T> parser,
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable GlideExecutor executor) {
    this(parser, requestFactory, dataLogger, executor, Options.DEFAULT);
  }

  ChromiumUrlLoader(
      ByteBufferParser<T> parser,
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable GlideExecutor executor,
      Options options) {
    this.parser = parser;
    requestSerializer =
        new ChromiumRequestSerializer(
            requestFactory, dataLogger, executor, Preconditions.checkNotNull(options));
  }

  @Override
  public LoadData<T> buildLoadData(
      GlideUrl glideUrl, int width, int height, com.bumptech.glide.load.Options options) {
    DataFetcher<T> fetcher = new ChromiumUrlFetcher<>(requestSerializer, parser, glideUrl);
    return new LoadData<>(glideUrl, fetcher);
  }

  @Override
  public boolean handles(GlideUrl glideUrl) {
    return true;
  }

  /** Loads {@link InputStream}s for {@link GlideUrl}s using cronet. */
  public static final class StreamFactory
      implements ModelLoaderFactory<GlideUrl, InputStream>, ByteBufferParser<InputStream> {

    private final CronetRequestFactory requestFactory;
    @Nullable private final DataLogger dataLogger;
    @Nullable private final GlideExecutor executor;
    private final Options options;

    public StreamFactory(CronetRequestFactory requestFactory, @Nullable DataLogger dataLogger) {
      this(requestFactory, dataLogger, /* executor= */ null, Options.DEFAULT);
    }

    /**
     * @param executor See {@link ChromiumUrlLoader} for details.
     */
    public StreamFactory(
        CronetRequestFactory requestFactory,
        @Nullable DataLogger dataLogger,
        @Nullable GlideExecutor executor) {
      this(requestFactory, dataLogger, executor, Options.DEFAULT);
    }

    /**
     * @param executor See {@link ChromiumUrlLoader} for details.
     * @param options Opt-in behavioral options for request serialization.
     */
    public StreamFactory(
        CronetRequestFactory requestFactory,
        @Nullable DataLogger dataLogger,
        @Nullable GlideExecutor executor,
        Options options) {
      this.requestFactory = requestFactory;
      this.dataLogger = dataLogger;
      this.executor = executor;
      this.options = Preconditions.checkNotNull(options);
    }

    @Override
    public ModelLoader<GlideUrl, InputStream> build(MultiModelLoaderFactory multiFactory) {
      return new ChromiumUrlLoader<>(
          /* parser= */ this, requestFactory, dataLogger, executor, options);
    }

    @Override
    public void teardown() {}

    @Override
    public InputStream parse(ByteBuffer byteBuffer) {
      return ByteBufferUtil.toStream(byteBuffer);
    }

    @Override
    public Class<InputStream> getDataClass() {
      return InputStream.class;
    }
  }

  /** Loads {@link ByteBuffer}s for {@link GlideUrl}s using cronet. */
  public static final class ByteBufferFactory
      implements ModelLoaderFactory<GlideUrl, ByteBuffer>, ByteBufferParser<ByteBuffer> {

    private final CronetRequestFactory requestFactory;
    @Nullable private final DataLogger dataLogger;
    @Nullable private final GlideExecutor executor;
    private final Options options;

    public ByteBufferFactory(CronetRequestFactory requestFactory, @Nullable DataLogger dataLogger) {
      this(requestFactory, dataLogger, /* executor= */ null, Options.DEFAULT);
    }

    /**
     * @param executor See {@link ChromiumUrlLoader} for details.
     */
    public ByteBufferFactory(
        CronetRequestFactory requestFactory,
        @Nullable DataLogger dataLogger,
        @Nullable GlideExecutor executor) {
      this(requestFactory, dataLogger, executor, Options.DEFAULT);
    }

    /**
     * @param executor See {@link ChromiumUrlLoader} for details.
     * @param options Opt-in behavioral options for request serialization.
     */
    public ByteBufferFactory(
        CronetRequestFactory requestFactory,
        @Nullable DataLogger dataLogger,
        @Nullable GlideExecutor executor,
        Options options) {
      this.requestFactory = requestFactory;
      this.dataLogger = dataLogger;
      this.executor = executor;
      this.options = Preconditions.checkNotNull(options);
    }

    @Override
    public ModelLoader<GlideUrl, ByteBuffer> build(MultiModelLoaderFactory multiFactory) {
      return new ChromiumUrlLoader<>(
          /* parser= */ this, requestFactory, dataLogger, executor, options);
    }

    @Override
    public void teardown() {
      // Do nothing.
    }

    @Override
    public ByteBuffer parse(ByteBuffer byteBuffer) {
      return byteBuffer;
    }

    @Override
    public Class<ByteBuffer> getDataClass() {
      return ByteBuffer.class;
    }
  }
}
