package com.bumptech.glide.integration.cronet;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.ConcurrencyLimiter;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.ConcurrencyLimiter.PendingJob;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.Options;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.DataFetcher.DataCallback;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.GlideExecutor.UncaughtThrowableStrategy;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.Headers;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.load.model.LazyHeaders.Builder;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.util.concurrent.MoreExecutors;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.chromium.net.CronetEngine;
import org.chromium.net.CronetException;
import org.chromium.net.UrlRequest;
import org.chromium.net.UrlRequest.Callback;
import org.chromium.net.UrlResponseInfo;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.mockito.stubbing.Answer;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLog;

/** Tests for {@link ChromiumUrlFetcher}. */
@RunWith(RobolectricTestRunner.class)
public class ChromiumUrlFetcherTest {

  @Rule public final MockitoRule mocks = MockitoJUnit.rule();
  @Mock private DataCallback<ByteBuffer> callback;
  @Mock private CronetEngine cronetEngine;
  @Mock private UrlRequest request;
  @Mock private UrlRequest.Builder mockUrlRequestBuilder;
  @Mock private ByteBufferParser<ByteBuffer> parser;
  @Mock private CronetRequestFactory cronetRequestFactory;
  @Mock private DataCallback<ByteBuffer> firstCallback;
  @Mock private DataCallback<ByteBuffer> secondCallback;
  @Mock private DataCallback<InputStream> streamCallback;

  private UrlRequest.Builder builder;
  private GlideUrl glideUrl;
  private ChromiumUrlFetcher<ByteBuffer> fetcher;
  private ChromiumRequestSerializer serializer;
  private ArgumentCaptor<UrlRequest.Callback> urlRequestListenerCaptor;
  @Nullable private GlideExecutor managedExecutor;

  @After
  public void tearDown() {
    if (managedExecutor != null) {
      managedExecutor.shutdownNow();
      managedExecutor = null;
    }
  }

  @Before
  public void setUp() {
    when(parser.getDataClass()).thenReturn(ByteBuffer.class);
    when(parser.parse(any(ByteBuffer.class)))
        .thenAnswer(
            new Answer<ByteBuffer>() {
              @Override
              public ByteBuffer answer(InvocationOnMock invocation) throws Throwable {
                return (ByteBuffer) invocation.getArguments()[0];
              }
            });
    when(cronetEngine.newUrlRequestBuilder(
            anyString(), any(UrlRequest.Callback.class), any(Executor.class)))
        .thenReturn(mockUrlRequestBuilder);
    when(mockUrlRequestBuilder.build()).thenReturn(request);

    glideUrl = new GlideUrl("http://www.google.com");

    urlRequestListenerCaptor = ArgumentCaptor.forClass(UrlRequest.Callback.class);
    serializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory, /* dataLogger= */ null, /* executor= */ null);
    fetcher = new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
    builder =
        cronetEngine.newUrlRequestBuilder(
            glideUrl.toStringUrl(),
            mock(UrlRequest.Callback.class),
            MoreExecutors.directExecutor());
    when(cronetRequestFactory.newRequest(
            anyString(), anyInt(), anyHeaders(), urlRequestListenerCaptor.capture()))
        .thenReturn(builder);
    when(builder.build()).thenReturn(request);
  }

  @Test
  public void loadData_createsAndStartsRequest() {
    when(cronetRequestFactory.newRequest(
            eq(glideUrl.toStringUrl()),
            eq(UrlRequest.Builder.REQUEST_PRIORITY_LOWEST),
            anyHeaders(),
            any(UrlRequest.Callback.class)))
        .thenReturn(builder);

    fetcher.loadData(Priority.LOW, callback);

    verify(request).start();
  }

  @Test
  public void loadData_providesHeadersFromGlideUrl() {
    LazyHeaders.Builder headersBuilder = new Builder();
    headersBuilder.addHeader("key", "value");
    LazyHeaders headers = headersBuilder.build();

    glideUrl = new GlideUrl("http://www.google.com", headers);
    fetcher = new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
    fetcher.loadData(Priority.LOW, callback);

    verify(cronetRequestFactory)
        .newRequest(
            ArgumentMatchers.eq(glideUrl.toStringUrl()),
            anyInt(),
            ArgumentMatchers.eq(headers.getHeaders()),
            any(UrlRequest.Callback.class));

    verify(request).start();
  }

  @Test
  public void loadData_withInProgressRequest_doesNotStartNewRequest() {
    ChromiumUrlFetcher<ByteBuffer> firstFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
    ChromiumUrlFetcher<ByteBuffer> secondFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);

    firstFetcher.loadData(Priority.LOW, callback);
    secondFetcher.loadData(Priority.HIGH, callback);

    verify(cronetRequestFactory, times(1))
        .newRequest(
            ArgumentMatchers.eq(glideUrl.toStringUrl()),
            anyInt(),
            ArgumentMatchers.<String, String>anyMap(),
            any(UrlRequest.Callback.class));
  }

  @Test
  public void loadData_withInProgressRequest_isNotifiedWhenRequestCompletes() throws Exception {
    ChromiumUrlFetcher<ByteBuffer> firstFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
    ChromiumUrlFetcher<ByteBuffer> secondFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);

    firstFetcher.loadData(Priority.LOW, firstCallback);
    secondFetcher.loadData(Priority.HIGH, secondCallback);

    succeed(getInfo(10, 200), urlRequestListenerCaptor.getValue(), ByteBuffer.allocateDirect(10));

    verify(firstCallback, timeout(1000)).onDataReady(isA(ByteBuffer.class));
    verify(secondCallback, timeout(1000)).onDataReady(isA(ByteBuffer.class));
  }

  @NonNull
  private UrlResponseInfo getInfo(final int contentLength, final int statusCode) {
    return new UrlResponseInfo() {

      @Override
      public String getUrl() {
        return glideUrl.toStringUrl();
      }

      @Override
      public List<String> getUrlChain() {
        return ImmutableList.of(getUrl());
      }

      @Override
      public int getHttpStatusCode() {
        return statusCode;
      }

      @Override
      public String getHttpStatusText() {
        return "OK";
      }

      @Override
      public List<Map.Entry<String, String>> getAllHeadersAsList() {
        return ImmutableList.<Map.Entry<String, String>>of(
            new SimpleImmutableEntry<>("Content-Length", Integer.toString(contentLength)));
      }

      @Override
      public Map<String, List<String>> getAllHeaders() {
        ImmutableMap.Builder<String, List<String>> builder = ImmutableMap.builder();
        for (Map.Entry<String, String> entry : getAllHeadersAsList()) {
          builder.put(entry.getKey(), ImmutableList.copyOf(entry.getValue().split(",")));
        }
        return builder.build();
      }

      @Override
      public boolean wasCached() {
        return false;
      }

      @Override
      public String getNegotiatedProtocol() {
        return "";
      }

      @Override
      public String getProxyServer() {
        return "";
      }

      @Override
      public long getReceivedByteCount() {
        return 0;
      }
    };
  }

  @Test
  public void cancel_withMultipleInProgressRequests_doesNotCancelChromiumRequest() {
    ChromiumUrlFetcher<ByteBuffer> firstFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
    ChromiumUrlFetcher<ByteBuffer> secondFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);

    firstFetcher.loadData(Priority.LOW, callback);
    secondFetcher.loadData(Priority.HIGH, callback);

    firstFetcher.cancel();

    verify(request, never()).cancel();
  }

  @Test
  public void cancel_afterCancellingAllInProgressRequests_cancelsChromiumRequest() {
    ChromiumUrlFetcher<ByteBuffer> firstFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
    ChromiumUrlFetcher<ByteBuffer> secondFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, glideUrl);

    firstFetcher.loadData(Priority.LOW, callback);
    secondFetcher.loadData(Priority.HIGH, callback);

    firstFetcher.cancel();
    secondFetcher.cancel();

    verify(request).cancel();
  }

  @Test
  public void cancel_withNoStartedRequest_doesNothing() {
    fetcher.cancel();
  }

  @Test
  public void cancel_withStartedRequest_cancelsRequest() {
    fetcher.loadData(Priority.LOW, callback);

    fetcher.cancel();

    verify(request).cancel();
  }

  @Test
  public void requestComplete_withNonNullException_callsCallbackWithException() {
    CronetException expected =
        new CronetException("test", /* cause= */ null) {
          static final long serialVersionUID = 1;
        };
    fetcher.loadData(Priority.LOW, callback);
    urlRequestListenerCaptor.getValue().onFailed(request, null, expected);

    verify(callback, timeout(1000)).onLoadFailed(eq(expected));
  }

  @Test
  public void requestComplete_withNon200StatusCode_callsCallbackWithException() throws Exception {
    UrlResponseInfo info = getInfo(0, HttpURLConnection.HTTP_INTERNAL_ERROR);
    fetcher.loadData(Priority.LOW, callback);
    UrlRequest.Callback urlCallback = urlRequestListenerCaptor.getValue();
    succeed(info, urlCallback, ByteBuffer.allocateDirect(0));
    ArgumentCaptor<HttpException> captor = ArgumentCaptor.forClass(HttpException.class);
    verify(callback, timeout(1000)).onLoadFailed(captor.capture());
    assertThat(captor.getValue())
        .hasMessageThat()
        .isEqualTo("Http request failed, status code: 500");
  }

  private void succeed(UrlResponseInfo info, Callback urlCallback, ByteBuffer byteBuffer)
      throws Exception {
    byteBuffer.position(byteBuffer.limit());
    urlCallback.onResponseStarted(request, info);
    urlCallback.onReadCompleted(request, info, byteBuffer);
    urlCallback.onSucceeded(request, info);
  }

  @Test
  public void requestComplete_withUnauthorizedStatusCode_callsCallbackWithAuthError()
      throws Exception {
    UrlResponseInfo info = getInfo(0, HttpURLConnection.HTTP_FORBIDDEN);
    fetcher.loadData(Priority.LOW, callback);
    UrlRequest.Callback urlCallback = urlRequestListenerCaptor.getValue();
    succeed(info, urlCallback, ByteBuffer.allocateDirect(0));

    verifyAuthError();
  }

  @Test
  public void requestComplete_whenCancelledAndUnauthorized_callsCallbackWithNullError()
      throws Exception {
    UrlResponseInfo info = getInfo(0, HttpURLConnection.HTTP_FORBIDDEN);
    fetcher.loadData(Priority.HIGH, callback);
    Callback urlCallback = urlRequestListenerCaptor.getValue();
    urlCallback.onResponseStarted(request, info);
    urlCallback.onCanceled(request, info);

    verify(callback, timeout(1000)).onLoadFailed(ArgumentMatchers.<Exception>isNull());
  }

  private void verifyAuthError() {
    ArgumentCaptor<Exception> exceptionArgumentCaptor = ArgumentCaptor.forClass(Exception.class);
    verify(callback, timeout(1000)).onLoadFailed(exceptionArgumentCaptor.capture());
    HttpException exception = (HttpException) exceptionArgumentCaptor.getValue();
    assertThat(exception.getStatusCode()).isEqualTo(HttpURLConnection.HTTP_FORBIDDEN);
  }

  @Test
  public void requestComplete_with200AndCancelled_callsCallbackWithNullException()
      throws Exception {
    UrlResponseInfo info = getInfo(0, 200);
    fetcher.loadData(Priority.LOW, callback);
    Callback urlCallback = urlRequestListenerCaptor.getValue();
    urlCallback.onResponseStarted(request, info);
    urlCallback.onCanceled(request, info);

    verify(callback, timeout(1000)).onLoadFailed(ArgumentMatchers.<Exception>isNull());
  }

  @Test
  public void requestComplete_with200NotCancelledMatchingLength_callsCallbackWithValidData()
      throws Exception {
    String data = "data";
    ByteBuffer expected = ByteBuffer.wrap(data.getBytes());
    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);

    fetcher.loadData(Priority.LOW, callback);
    succeed(
        getInfo(expected.remaining(), 200),
        urlRequestListenerCaptor.getValue(),
        expected.duplicate());

    verify(callback, timeout(1000)).onDataReady(captor.capture());

    ByteBuffer received = captor.getValue();

    assertThat(
            new String(
                received.array(),
                received.arrayOffset() + received.position(),
                received.remaining()))
        .isEqualTo(data);
  }

  @Test
  public void testCancelAndImmediateRestart_withGuardActiveJobEvictionEnabled_keepsSecondRequest() {
    DataLogger dataLogger = mock(DataLogger.class);
    Options options = Options.builder().setGuardActiveJobEviction(true).build();
    ModelLoader<GlideUrl, ByteBuffer> loader =
        new ChromiumUrlLoader.ByteBufferFactory(
                cronetRequestFactory, dataLogger, /* executor= */ null, options)
            .build(mock(MultiModelLoaderFactory.class));
    ModelLoader<GlideUrl, InputStream> streamLoader =
        new ChromiumUrlLoader.StreamFactory(
                cronetRequestFactory, dataLogger, /* executor= */ null, options)
            .build(mock(MultiModelLoaderFactory.class));
    assertThat(streamLoader.handles(glideUrl)).isTrue();

    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest);

    com.bumptech.glide.load.Options loadOptions = new com.bumptech.glide.load.Options();
    DataFetcher<ByteBuffer> firstFetcher =
        loader.buildLoadData(glideUrl, 10, 10, loadOptions).fetcher;
    DataFetcher<ByteBuffer> secondFetcher =
        loader.buildLoadData(glideUrl, 10, 10, loadOptions).fetcher;

    firstFetcher.loadData(Priority.HIGH, firstCallback);
    Callback firstUrlCallback = urlRequestListenerCaptor.getAllValues().get(0);

    // Cancel firstFetcher and immediately start secondFetcher for the exact same URL before
    // Cronet delivers onCanceled for firstRequest.
    firstFetcher.cancel();
    verify(firstRequest).cancel();

    secondFetcher.loadData(Priority.HIGH, secondCallback);
    verify(secondRequest).start();

    // Deliver late onCanceled for firstRequest and wait for firstJob.onRequestFinished to run.
    UrlResponseInfo canceledInfo = getInfo(100, 200);
    firstUrlCallback.onCanceled(firstRequest, canceledInfo);
    verify(dataLogger, timeout(1000))
        .logNetworkData(eq(canceledInfo), anyLong(), anyLong(), anyLong());

    // Cancelling secondFetcher must still find secondJob in jobs and cancel secondRequest.
    secondFetcher.cancel();
    verify(secondRequest).cancel();
  }

  @Test
  public void testCancelAndImmediateRestart_withDefaultOptions_leavesLegacyEvictionUnchanged() {
    DataLogger dataLogger = mock(DataLogger.class);
    Options defaultOptions = Options.builder().build();
    assertThat(defaultOptions.guardActiveJobEviction()).isFalse();
    ChromiumRequestSerializer legacySerializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory, dataLogger, /* executor= */ null, defaultOptions);

    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest);

    ChromiumUrlFetcher<ByteBuffer> firstFetcher =
        new ChromiumUrlFetcher<>(legacySerializer, parser, glideUrl);
    ChromiumUrlFetcher<ByteBuffer> secondFetcher =
        new ChromiumUrlFetcher<>(legacySerializer, parser, glideUrl);

    firstFetcher.loadData(Priority.HIGH, firstCallback);
    Callback firstUrlCallback = urlRequestListenerCaptor.getAllValues().get(0);

    firstFetcher.cancel();
    verify(firstRequest).cancel();

    secondFetcher.loadData(Priority.HIGH, secondCallback);
    verify(secondRequest).start();

    UrlResponseInfo canceledInfo = getInfo(100, 200);
    firstUrlCallback.onCanceled(firstRequest, canceledInfo);
    verify(dataLogger, timeout(1000))
        .logNetworkData(eq(canceledInfo), anyLong(), anyLong(), anyLong());

    secondFetcher.cancel();
    verify(secondRequest, never()).cancel();
  }

  @Test
  public void
      testStartRequest_whenJobPooledAndCancelledBeforePostStartCheck_cancelsWithoutNullPointerException()
          throws Exception {
    final AtomicReference<Thread> serializerWorker = new AtomicReference<>();
    DataLogger dataLogger =
        new DataLogger() {
          @Override
          public void logNetworkData(
              @Nullable UrlResponseInfo responseInfo,
              long startTimeMs,
              long responseStartTimeMs,
              long endTimeMs) {
            serializerWorker.set(Thread.currentThread());
          }
        };
    GlideExecutor customExecutor =
        GlideExecutor.newSourceExecutor(1, "test-serializer", UncaughtThrowableStrategy.THROW);
    final ChromiumRequestSerializer pooledSerializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory,
            dataLogger,
            customExecutor,
            Options.builder().setGuardActiveJobEviction(true).build());
    final GlideUrl secondGlideUrl = new GlideUrl("http://www.example.com");
    final ChromiumUrlFetcher<ByteBuffer> firstFetcher =
        new ChromiumUrlFetcher<>(pooledSerializer, parser, glideUrl);
    final ChromiumUrlFetcher<ByteBuffer> secondFetcher =
        new ChromiumUrlFetcher<>(pooledSerializer, parser, secondGlideUrl);

    final UrlRequest firstRequest = mock(UrlRequest.class);
    final UrlRequest secondRequest = mock(UrlRequest.class);
    final UrlRequest.Builder secondBuilder = mock(UrlRequest.Builder.class);
    when(builder.build()).thenReturn(firstRequest);
    when(cronetRequestFactory.newRequest(
            eq(secondGlideUrl.toStringUrl()),
            anyInt(),
            anyHeaders(),
            urlRequestListenerCaptor.capture()))
        .thenReturn(secondBuilder);

    final CountDownLatch secondBuildEntered = new CountDownLatch(1);
    final CountDownLatch allowSecondBuildToFinish = new CountDownLatch(1);
    when(secondBuilder.build())
        .thenAnswer(
            new Answer<UrlRequest>() {
              @Override
              public UrlRequest answer(InvocationOnMock invocation) throws Throwable {
                secondBuildEntered.countDown();
                assertThat(allowSecondBuildToFinish.await(2, TimeUnit.SECONDS)).isTrue();
                return secondRequest;
              }
            });

    final AtomicReference<Thread> secondThreadRef = new AtomicReference<>();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocation) throws Throwable {
                Callback firstJobCallback = urlRequestListenerCaptor.getAllValues().get(0);
                firstJobCallback.onCanceled(firstRequest, getInfo(0, 200));
                long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (serializerWorker.get() == null
                    || serializerWorker.get().getState() != Thread.State.WAITING) {
                  assertThat(System.nanoTime() < deadlineNanos).isTrue();
                  Thread.sleep(1);
                }

                Thread secondThread =
                    new Thread(
                        new Runnable() {
                          @Override
                          public void run() {
                            secondFetcher.loadData(Priority.HIGH, secondCallback);
                          }
                        });
                secondThreadRef.set(secondThread);
                secondThread.start();
                assertThat(secondBuildEntered.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(urlRequestListenerCaptor.getAllValues().get(1))
                    .isSameInstanceAs(firstJobCallback);

                // Cancelling secondFetcher while secondBuilder.build() is still blocked sets
                // job.isCancelled = true while job.request remains null on the reused pooled Job.
                secondFetcher.cancel();
                return null;
              }
            })
        .when(firstRequest)
        .start();

    try {
      firstFetcher.loadData(Priority.HIGH, firstCallback);
      verify(firstRequest, never()).cancel();

      allowSecondBuildToFinish.countDown();
      Thread secondThread = secondThreadRef.get();
      assertThat(secondThread).isNotNull();
      secondThread.join(2000);
      assertThat(secondThread.isAlive()).isFalse();
      verify(secondRequest, times(1)).cancel();
    } finally {
      allowSecondBuildToFinish.countDown();
      Thread secondThread = secondThreadRef.get();
      if (secondThread != null) {
        secondThread.join(1000);
      }
      customExecutor.shutdownNow();
    }
  }

  @Test
  public void testDuplicateCancel_withGuardActiveJobEvictionEnabled_cancelsCronetRequestOnlyOnce() {
    ChromiumRequestSerializer guardedSerializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory,
            /* dataLogger= */ null,
            /* executor= */ null,
            Options.builder().setGuardActiveJobEviction(true).build());
    ChromiumUrlFetcher<ByteBuffer> guardedFetcher =
        new ChromiumUrlFetcher<>(guardedSerializer, parser, glideUrl);

    guardedFetcher.loadData(Priority.HIGH, callback);
    guardedFetcher.cancel();
    guardedFetcher.cancel();

    verify(request, times(1)).cancel();
  }

  @Test
  public void discardableBuilder_buildAfterDiscard_throwsIllegalStateException() {
    BufferQueue.DiscardableBuilder builder = BufferQueue.discardableBuilder();
    builder.discard();
    assertThrows(IllegalStateException.class, builder::build);
  }

  @Test
  public void discardableBuilder_getNextBufferAfterDiscard_throwsIllegalStateException() {
    BufferQueue.DiscardableBuilder builder = BufferQueue.discardableBuilder();
    builder.discard();
    ByteBuffer lastBuffer = ByteBuffer.allocateDirect(1);
    assertThrows(IllegalStateException.class, () -> builder.getNextBuffer(lastBuffer));
  }

  @Test
  public void discardableBuilder_getNextBufferAfterBuild_throwsIllegalStateExceptionWithCause() {
    BufferQueue.DiscardableBuilder builder = BufferQueue.discardableBuilder();
    BufferQueue unused = builder.build();
    ByteBuffer lastBuffer = ByteBuffer.allocateDirect(1);
    IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> builder.getNextBuffer(lastBuffer));
    assertThat(thrown).hasCauseThat().isNotNull();
  }

  @Test
  public void discardableBuilder_discardDuringChunkAllocation_doesNotBlockCaller()
      throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    BufferQueue.DiscardableBuilder builder =
        BufferQueue.discardableBuilder(capacity -> {
          entered.countDown();
          assertThat(awaitUninterruptibly(release, 5, TimeUnit.SECONDS)).isTrue();
          return ByteBuffer.allocateDirect(capacity);
        });
    ByteBuffer fullChunk = ByteBuffer.allocate(0);
    FutureTask<IllegalStateException> nextBufferTask =
        new FutureTask<>(() ->
            assertThrows(IllegalStateException.class, () -> builder.getNextBuffer(fullChunk)));
    new Thread(nextBufferTask).start();
    assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
    builder.discard();
    release.countDown();
    assertThat(nextBufferTask.get(2, TimeUnit.SECONDS)).isNotNull();
  }

  private interface ThrowingConsumer<T> {
    void accept(T value) throws Exception;
  }

  private GlideExecutor createManagedSingleThreadExecutor() {
    managedExecutor = singleThreadExecutor();
    return managedExecutor;
  }

  private static void drainExecutor(GlideExecutor executor) throws InterruptedException {
    executor.shutdown();
    assertThat(executor.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
  }

  private ChromiumRequestSerializer createDiscardOnCancelSerializer() {
    return createDiscardOnCancelSerializer(/* executor= */ null);
  }

  private ChromiumRequestSerializer createDiscardOnCancelSerializer(
      @Nullable GlideExecutor executor) {
    return new ChromiumRequestSerializer(
        cronetRequestFactory,
        /* dataLogger= */ null,
        executor,
        Options.builder().setDiscardBuffersOnCancel(true).build());
  }

  private ChromiumRequestSerializer createDiscardOnCancelSerializerWithAllocator(
      BufferQueue.BufferAllocator bufferAllocator) {
    return new ChromiumRequestSerializer(
        cronetRequestFactory,
        /* dataLogger= */ null,
        /* executor= */ null,
        Options.builder().setDiscardBuffersOnCancel(true).build(),
        bufferAllocator);
  }

  private ChromiumUrlFetcher<ByteBuffer> createFetcher(ChromiumRequestSerializer serializer) {
    return new ChromiumUrlFetcher<>(serializer, parser, glideUrl);
  }

  private Callback startLoad(
      DataFetcher<ByteBuffer> targetFetcher, DataCallback<ByteBuffer> dataCallback) {
    targetFetcher.loadData(Priority.HIGH, dataCallback);
    return urlRequestListenerCaptor.getValue();
  }

  @Test
  public void onReadCompleted_afterCancelWithDiscardEnabled_doesNotIssueAdditionalReads()
      throws Exception {
    DataFetcher<ByteBuffer> discardFetcher = createFetcher(createDiscardOnCancelSerializer());
    UrlResponseInfo responseInfo = getInfo(8, HttpURLConnection.HTTP_OK);
    Callback requestCallback = startLoad(discardFetcher, callback);
    requestCallback.onResponseStarted(request, responseInfo);
    discardFetcher.cancel();
    clearInvocations(request);

    requestCallback.onReadCompleted(request, responseInfo, ByteBuffer.allocate(8));

    verify(request, never()).read(any());
    verify(request).cancel();
  }

  @Test
  public void onCanceled_fromPreviousJobWithDiscardEnabled_doesNotEvictNewerActiveJob()
      throws Exception {
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest);
    GlideExecutor executor = createManagedSingleThreadExecutor();
    ChromiumRequestSerializer discardSerializer = createDiscardOnCancelSerializer(executor);
    DataFetcher<ByteBuffer> firstFetcher = createFetcher(discardSerializer);
    DataFetcher<ByteBuffer> secondFetcher = createFetcher(discardSerializer);

    Callback firstJobCallback = startLoad(firstFetcher, firstCallback);
    firstFetcher.cancel();
    secondFetcher.loadData(Priority.HIGH, secondCallback);

    firstJobCallback.onCanceled(firstRequest, getInfo(8, HttpURLConnection.HTTP_OK));
    drainExecutor(executor);
    secondFetcher.cancel();

    verify(secondRequest).cancel();
  }

  private static GlideExecutor singleThreadExecutor() {
    return GlideExecutor.newSourceBuilder()
        .setThreadCount(1)
        .setUncaughtThrowableStrategy(UncaughtThrowableStrategy.THROW)
        .build();
  }

  private static ByteBuffer directBufferAtPosition(int capacity, int position) {
    ByteBuffer buffer = ByteBuffer.allocateDirect(capacity);
    buffer.position(position);
    return buffer;
  }

  private static ByteBuffer directBufferWithBytes(byte[] bytes) {
    ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length);
    buffer.put(bytes);
    return buffer;
  }

  private static CronetException createTestCronetException() {
    return new CronetException("test", /* cause= */ null) {
      static final long serialVersionUID = 1;
    };
  }

  private int runCancelledSucceededAndReturnSecondChunkLimit(
      Options options, int secondChunkCapacity, int secondChunkWrittenBytes) throws Exception {
    CountDownLatch gate = new CountDownLatch(1);
    GlideExecutor executor = createManagedSingleThreadExecutor();
    executor.execute(() -> awaitUninterruptibly(gate));
    ByteBuffer secondChunk = directBufferAtPosition(secondChunkCapacity, secondChunkWrittenBytes);
    try {
      ChromiumRequestSerializer requestSerializer =
          new ChromiumRequestSerializer(
              cronetRequestFactory, /* dataLogger= */ null, executor, options);
      ChromiumUrlFetcher<ByteBuffer> lowPriorityFetcher = createFetcher(requestSerializer);
      lowPriorityFetcher.loadData(Priority.LOW, callback);
      Callback requestCallback = urlRequestListenerCaptor.getValue();
      UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);
      requestCallback.onResponseStarted(request, responseInfo);
      requestCallback.onReadCompleted(request, responseInfo, directBufferAtPosition(20, 20));
      requestCallback.onReadCompleted(request, responseInfo, secondChunk);
      requestCallback.onSucceeded(request, responseInfo);
      lowPriorityFetcher.cancel();
      gate.countDown();
      drainExecutor(executor);
      return secondChunk.limit();
    } finally {
      gate.countDown();
    }
  }

  @Test
  public void onSucceeded_whenCancelledBeforeSerializerRuns_withDiscardEnabled_skipsCoalesce()
      throws Exception {
    int secondChunkCapacity = 15;
    int secondChunkWrittenBytes = 10;

    int finalLimit =
        runCancelledSucceededAndReturnSecondChunkLimit(
            Options.builder().setDiscardBuffersOnCancel(true).build(),
            secondChunkCapacity,
            secondChunkWrittenBytes);

    assertThat(finalLimit).isEqualTo(secondChunkCapacity);
  }

  @Test
  public void onSucceeded_whenCancelledBeforeSerializerRuns_withDiscardDisabled_coalescesBuffers()
      throws Exception {
    int secondChunkCapacity = 15;
    int secondChunkWrittenBytes = 10;

    int finalLimit =
        runCancelledSucceededAndReturnSecondChunkLimit(
            Options.builder().build(), secondChunkCapacity, secondChunkWrittenBytes);

    assertThat(finalLimit).isEqualTo(secondChunkWrittenBytes);
  }

  private UrlResponseInfo runGatedNormalThenCancelledLowAndReturnFirstLogged(
      Options options,
      UrlResponseInfo normalResponseInfo,
      UrlResponseInfo lowResponseInfo,
      ThrowingConsumer<Callback> completeLowCallback)
      throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch gate = new CountDownLatch(1);
    GlideExecutor executor = createManagedSingleThreadExecutor();
    executor.execute(() -> {
      started.countDown();
      awaitUninterruptibly(gate);
    });
    AtomicReference<UrlResponseInfo> firstLogged = new AtomicReference<>();
    DataLogger dataLogger =
        (info, startTimeMs, responseStartTimeMs, endTimeMs) ->
            firstLogged.compareAndSet(null, info);
    ChromiumRequestSerializer requestSerializer =
        new ChromiumRequestSerializer(cronetRequestFactory, dataLogger, executor, options);
    try {
      assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
      int baseCallbackIndex = urlRequestListenerCaptor.getAllValues().size();
      new ChromiumUrlFetcher<>(requestSerializer, parser, new GlideUrl("http://normal.example"))
          .loadData(Priority.NORMAL, firstCallback);
      succeed(
          normalResponseInfo,
          urlRequestListenerCaptor.getAllValues().get(baseCallbackIndex),
          ByteBuffer.allocate(8));

      ChromiumUrlFetcher<ByteBuffer> lowPriorityFetcher =
          new ChromiumUrlFetcher<>(requestSerializer, parser, new GlideUrl("http://low.example"));
      lowPriorityFetcher.loadData(Priority.LOW, callback);
      Callback lowPriorityCallback =
          urlRequestListenerCaptor.getAllValues().get(baseCallbackIndex + 1);
      lowPriorityCallback.onResponseStarted(request, lowResponseInfo);
      lowPriorityFetcher.cancel();
      completeLowCallback.accept(lowPriorityCallback);

      gate.countDown();
      drainExecutor(executor);
      return firstLogged.get();
    } finally {
      gate.countDown();
    }
  }

  @Test
  public void onFailed_afterCancel_withDiscardEnabled_expeditesCleanupAheadOfNormalRequest()
      throws Exception {
    UrlResponseInfo normalResponseInfo = getInfo(8, HttpURLConnection.HTTP_OK);
    UrlResponseInfo failedResponseInfo = getInfo(20, HttpURLConnection.HTTP_INTERNAL_ERROR);
    CronetException cronetException = createTestCronetException();

    UrlResponseInfo firstLogged =
        runGatedNormalThenCancelledLowAndReturnFirstLogged(
            Options.builder().setDiscardBuffersOnCancel(true).build(),
            normalResponseInfo,
            failedResponseInfo,
            lowCallback -> lowCallback.onFailed(request, failedResponseInfo, cronetException));

    assertThat(firstLogged).isSameInstanceAs(failedResponseInfo);
    verifyNoInteractions(callback);
  }

  @Test
  public void onFailed_afterCancel_withDiscardDisabled_runsInNormalPriorityOrder()
      throws Exception {
    UrlResponseInfo normalResponseInfo = getInfo(8, HttpURLConnection.HTTP_OK);
    UrlResponseInfo failedResponseInfo = getInfo(20, HttpURLConnection.HTTP_INTERNAL_ERROR);
    CronetException cronetException = createTestCronetException();

    UrlResponseInfo firstLogged =
        runGatedNormalThenCancelledLowAndReturnFirstLogged(
            Options.builder().build(),
            normalResponseInfo,
            failedResponseInfo,
            lowCallback -> lowCallback.onFailed(request, failedResponseInfo, cronetException));

    assertThat(firstLogged).isSameInstanceAs(normalResponseInfo);
    verifyNoInteractions(callback);
  }

  private void runCancelledFailure(Options options) throws Exception {
    ShadowLog.clear();
    GlideExecutor executor = createManagedSingleThreadExecutor();
    ChromiumRequestSerializer requestSerializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory, /* dataLogger= */ null, executor, options);
    DataFetcher<ByteBuffer> targetFetcher = createFetcher(requestSerializer);
    UrlResponseInfo responseInfo = getInfo(8, HttpURLConnection.HTTP_INTERNAL_ERROR);

    Callback requestCallback = startLoad(targetFetcher, callback);
    requestCallback.onResponseStarted(request, responseInfo);
    targetFetcher.cancel();
    requestCallback.onFailed(request, responseInfo, createTestCronetException());
    drainExecutor(executor);
  }

  @Test
  public void onFailed_afterCancel_withDiscardEnabled_treatsAsCancelledWithoutWarningLog()
      throws Exception {
    runCancelledFailure(Options.builder().setDiscardBuffersOnCancel(true).build());

    assertThat(
            ShadowLog.getLogsForTag("ChromiumSerializer").stream()
                .filter(logItem -> logItem.type == Log.WARN))
        .isEmpty();
    verifyNoInteractions(callback);
  }

  @Test
  public void onFailed_afterCancel_withDiscardDisabled_logsWarning() throws Exception {
    runCancelledFailure(Options.builder().build());

    assertThat(
            ShadowLog.getLogsForTag("ChromiumSerializer").stream()
                .filter(logItem -> logItem.type == Log.WARN))
        .hasSize(1);
    verifyNoInteractions(callback);
  }

  @Test
  public void onSucceeded_withDiscardEnabled_coalescesMultipleChunks() throws Exception {
    GlideExecutor executor = createManagedSingleThreadExecutor();
    byte[] firstChunkBytes = "hello".getBytes(StandardCharsets.UTF_8);
    byte[] secondChunkBytes = " world".getBytes(StandardCharsets.UTF_8);
    DataFetcher<ByteBuffer> discardFetcher =
        createFetcher(createDiscardOnCancelSerializer(executor));
    UrlResponseInfo responseInfo =
        getInfo(firstChunkBytes.length + secondChunkBytes.length, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(discardFetcher, callback);
    requestCallback.onResponseStarted(request, responseInfo);
    requestCallback.onReadCompleted(request, responseInfo, directBufferWithBytes(firstChunkBytes));
    requestCallback.onReadCompleted(request, responseInfo, directBufferWithBytes(secondChunkBytes));
    requestCallback.onSucceeded(request, responseInfo);
    drainExecutor(executor);

    ArgumentCaptor<ByteBuffer> resultCaptor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(callback).onDataReady(resultCaptor.capture());
    byte[] actualBytes = new byte[resultCaptor.getValue().remaining()];
    resultCaptor.getValue().get(actualBytes);
    assertThat(new String(actualBytes, StandardCharsets.UTF_8)).isEqualTo("hello world");
  }

  @Test
  public void onFailed_whenNotCancelledWithDiscardEnabled_deliversCronetException()
      throws Exception {
    GlideExecutor executor = createManagedSingleThreadExecutor();
    CronetException cronetException = createTestCronetException();
    DataFetcher<ByteBuffer> discardFetcher =
        createFetcher(createDiscardOnCancelSerializer(executor));
    UrlResponseInfo responseInfo = getInfo(8, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(discardFetcher, callback);
    requestCallback.onResponseStarted(request, responseInfo);
    requestCallback.onFailed(request, responseInfo, cronetException);
    drainExecutor(executor);

    verify(callback).onLoadFailed(cronetException);
  }

  @Test
  public void cancel_oneOfTwoListenersWithDiscardEnabled_keepsRequestActiveAndNotifiesRemaining()
      throws Exception {
    GlideExecutor executor = createManagedSingleThreadExecutor();
    byte[] bodyBytes = "payload".getBytes(StandardCharsets.UTF_8);
    ChromiumRequestSerializer discardSerializer = createDiscardOnCancelSerializer(executor);
    DataFetcher<ByteBuffer> firstFetcher = createFetcher(discardSerializer);
    DataFetcher<ByteBuffer> secondFetcher = createFetcher(discardSerializer);
    UrlResponseInfo responseInfo = getInfo(bodyBytes.length, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(firstFetcher, firstCallback);
    secondFetcher.loadData(Priority.HIGH, secondCallback);
    requestCallback.onResponseStarted(request, responseInfo);
    requestCallback.onReadCompleted(request, responseInfo, directBufferWithBytes(bodyBytes));
    firstFetcher.cancel();
    verify(request, never()).cancel();

    requestCallback.onSucceeded(request, responseInfo);
    drainExecutor(executor);

    verifyNoInteractions(firstCallback);
    verify(secondCallback).onDataReady(any());
  }

  @Test
  public void onRedirectReceived_whenActiveWithDiscardEnabled_followsRedirect() throws Exception {
    Callback requestCallback =
        startLoad(createFetcher(createDiscardOnCancelSerializer()), callback);

    requestCallback.onRedirectReceived(
        request, getInfo(0, HttpURLConnection.HTTP_MOVED_TEMP), "http://redirect.example");

    verify(request).followRedirect();
    verify(request, never()).cancel();
  }

  @Test
  public void onRedirectReceived_afterCancelWithDiscardEnabled_cancelsWithoutFollowingRedirect()
      throws Exception {
    DataFetcher<ByteBuffer> discardFetcher = createFetcher(createDiscardOnCancelSerializer());
    Callback requestCallback = startLoad(discardFetcher, callback);
    discardFetcher.cancel();
    clearInvocations(request);

    requestCallback.onRedirectReceived(
        request, getInfo(0, HttpURLConnection.HTTP_MOVED_TEMP), "http://redirect.example");

    verify(request).cancel();
    verify(request, never()).followRedirect();
  }

  @Test
  public void onResponseStarted_whenCancelledBeforeResponse_skipsHeaderInspectionAndCancels()
      throws Exception {
    DataFetcher<ByteBuffer> discardFetcher = createFetcher(createDiscardOnCancelSerializer());
    Callback requestCallback = startLoad(discardFetcher, callback);
    discardFetcher.cancel();
    clearInvocations(request);
    UrlResponseInfo responseInfo = spy(getInfo(16, HttpURLConnection.HTTP_OK));

    requestCallback.onResponseStarted(request, responseInfo);

    verify(responseInfo, never()).getAllHeaders();
    verify(request, never()).read(any());
    verify(request).cancel();
  }

  @Test
  public void onResponseStarted_whenCancelledDuringInitialAllocation_skipsReadAndCancels()
      throws Exception {
    DataFetcher<ByteBuffer> discardFetcher = createFetcher(createDiscardOnCancelSerializer());
    Callback requestCallback = startLoad(discardFetcher, callback);
    UrlResponseInfo responseInfo = spy(getInfo(16, HttpURLConnection.HTTP_OK));
    doAnswer(invocation -> {
          discardFetcher.cancel();
          return invocation.callRealMethod();
        })
        .when(responseInfo)
        .getAllHeaders();

    requestCallback.onResponseStarted(request, responseInfo);

    verify(request, never()).read(any());
    verify(request, times(2)).cancel();
  }

  @Test
  public void onSucceeded_afterCancelWithDiscardEnabled_expeditesCleanupAheadOfNormalRequest()
      throws Exception {
    UrlResponseInfo normalResponseInfo = getInfo(8, HttpURLConnection.HTTP_OK);
    UrlResponseInfo cancelledResponseInfo = getInfo(16, HttpURLConnection.HTTP_OK);

    UrlResponseInfo firstLogged =
        runGatedNormalThenCancelledLowAndReturnFirstLogged(
            Options.builder().setDiscardBuffersOnCancel(true).build(),
            normalResponseInfo,
            cancelledResponseInfo,
            lowCallback -> lowCallback.onSucceeded(request, cancelledResponseInfo));

    assertThat(firstLogged).isSameInstanceAs(cancelledResponseInfo);
    verifyNoInteractions(callback);
  }

  @Test
  public void onReadCompleted_whenCancelledDuringChunkAllocation_cancelsWithoutThrowing()
      throws Exception {
    AtomicInteger allocationCount = new AtomicInteger();
    AtomicReference<DataFetcher<ByteBuffer>> fetcherRef = new AtomicReference<>();
    DataFetcher<ByteBuffer> discardFetcher =
        createFetcher(
            createDiscardOnCancelSerializerWithAllocator(capacity -> {
              if (allocationCount.incrementAndGet() == 2) {
                fetcherRef.get().cancel();
              }
              return ByteBuffer.allocateDirect(capacity);
            }));
    fetcherRef.set(discardFetcher);
    UrlResponseInfo responseInfo = getInfo(8, HttpURLConnection.HTTP_OK);
    Callback requestCallback = startLoad(discardFetcher, callback);
    requestCallback.onResponseStarted(request, responseInfo);
    clearInvocations(request);

    requestCallback.onReadCompleted(request, responseInfo, directBufferAtPosition(8, 8));

    verify(request, never()).read(any());
    verify(request, times(2)).cancel();
  }

  @Test
  public void onReadCompleted_whenAllocatorThrowsIllegalStateExceptionWithoutCancel_rethrows()
      throws Exception {
    AtomicInteger allocationCount = new AtomicInteger();
    DataFetcher<ByteBuffer> discardFetcher =
        createFetcher(
            createDiscardOnCancelSerializerWithAllocator(capacity -> {
              if (allocationCount.incrementAndGet() == 2) {
                throw new IllegalStateException("unexpected state");
              }
              return ByteBuffer.allocateDirect(capacity);
            }));
    UrlResponseInfo responseInfo = getInfo(8, HttpURLConnection.HTTP_OK);
    Callback requestCallback = startLoad(discardFetcher, callback);
    requestCallback.onResponseStarted(request, responseInfo);
    ByteBuffer fullChunk = directBufferAtPosition(8, 8);

    assertThrows(
        IllegalStateException.class,
        () -> requestCallback.onReadCompleted(request, responseInfo, fullChunk));
  }

  @Test
  public void startRequest_whenCompletedSynchronouslyBeforeStartReturns_doesNotCancelRequest() {
    GlideExecutor executor = createManagedSingleThreadExecutor();
    DataFetcher<ByteBuffer> discardFetcher =
        createFetcher(createDiscardOnCancelSerializer(executor));
    doAnswer(invocation -> {
          Callback requestCallback = urlRequestListenerCaptor.getValue();
          requestCallback.onCanceled(request, getInfo(0, HttpURLConnection.HTTP_OK));
          drainExecutor(executor);
          return null;
        })
        .when(request)
        .start();

    discardFetcher.loadData(Priority.HIGH, callback);

    verify(request, never()).cancel();
  }

  @Test
  public void loadData_sequentialRequestsWithDiscardEnabled_doesNotReuseUnpooledJobs()
      throws Exception {
    GlideExecutor executor = createManagedSingleThreadExecutor();
    ChromiumRequestSerializer discardSerializer = createDiscardOnCancelSerializer(executor);
    DataFetcher<ByteBuffer> firstFetcher = createFetcher(discardSerializer);
    DataFetcher<ByteBuffer> secondFetcher = createFetcher(discardSerializer);

    Callback firstJobCallback = startLoad(firstFetcher, firstCallback);
    firstJobCallback.onCanceled(request, getInfo(0, HttpURLConnection.HTTP_OK));
    drainExecutor(executor);

    Callback secondJobCallback = startLoad(secondFetcher, secondCallback);
    assertThat(secondJobCallback).isNotSameInstanceAs(firstJobCallback);
  }

  @Test
  public void onSucceeded_whenCoalesceThrowsOomWithCatchDisabled_propagatesOomAndRetainsJob()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("coalesce OOM");
    AtomicReference<Throwable> uncaughtError = new AtomicReference<>();
    CountDownLatch uncaughtLatch = new CountDownLatch(1);
    GlideExecutor executor =
        createManagedExecutorWithStrategy(throwable -> {
          uncaughtError.set(throwable);
          uncaughtLatch.countDown();
        });
    ChromiumRequestSerializer defaultSerializer =
        createSerializerWithAllocator(
            Options.DEFAULT,
            /* dataLogger= */ null,
            executor,
            createFailingCapacityAllocator(30, simulatedOom));
    DataFetcher<ByteBuffer> firstFetcher = createFetcher(defaultSerializer);
    DataFetcher<ByteBuffer> secondFetcher = createFetcher(defaultSerializer);

    Callback requestCallback = startLoad(firstFetcher, firstCallback);
    deliverTwoChunksAndSucceed(requestCallback, getInfo(20, HttpURLConnection.HTTP_OK), 20, 10);

    assertThat(uncaughtLatch.await(2, TimeUnit.SECONDS)).isTrue();
    assertThat(uncaughtError.get()).isSameInstanceAs(simulatedOom);
    secondFetcher.loadData(Priority.HIGH, secondCallback);
    verify(request, times(1)).start();
    firstFetcher.cancel();
    secondFetcher.cancel();
    verify(request).cancel();
  }

  @Test
  public void onSucceeded_whenCoalesceThrowsOomWithCatchEnabled_failsCallbackAndCleansJob()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("coalesce OOM");
    Options catchOomOptions = Options.builder().setCatchBufferOutOfMemoryError(true).build();
    ChromiumRequestSerializer guardedSerializer =
        createSerializerWithAllocator(
            catchOomOptions,
            /* dataLogger= */ null,
            /* executor= */ null,
            createFailingCapacityAllocator(30, simulatedOom));

    Callback requestCallback = startLoad(createFetcher(guardedSerializer), callback);
    deliverTwoChunksAndSucceed(requestCallback, getInfo(20, HttpURLConnection.HTTP_OK), 20, 10);

    assertFailedWithIoException(callback, simulatedOom, "Coalesce failed");
    createFetcher(guardedSerializer).loadData(Priority.HIGH, secondCallback);
    verify(request, times(2)).start();
  }

  @Test
  public void startRequest_whenBuildThrowsOomWithCatchDisabled_rethrowsAndRetainsJob()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("start OOM");
    when(builder.build()).thenThrow(simulatedOom).thenReturn(request);

    assertThrows(OutOfMemoryError.class, () -> fetcher.loadData(Priority.HIGH, firstCallback));
    createFetcher(serializer).loadData(Priority.HIGH, secondCallback);

    verify(cronetRequestFactory).newRequest(any(), anyInt(), any(), any());
    verify(request, never()).start();
    succeed(
        getInfo(20, HttpURLConnection.HTTP_OK),
        urlRequestListenerCaptor.getValue(),
        ByteBuffer.allocateDirect(20));
    verify(firstCallback, timeout(1000)).onDataReady(any());
    verify(secondCallback, timeout(1000)).onDataReady(any());
  }

  @Test
  public void startRequest_whenBuildThrowsOomWithCatchEnabled_failsCallbackAndCleansJob() {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("start OOM");
    when(builder.build()).thenThrow(simulatedOom).thenReturn(request);
    Options catchOomOptions = Options.builder().setCatchBufferOutOfMemoryError(true).build();
    ChromiumRequestSerializer guardedSerializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory, /* dataLogger= */ null, /* executor= */ null, catchOomOptions);

    createFetcher(guardedSerializer).loadData(Priority.HIGH, firstCallback);

    assertFailedWithIoException(firstCallback, simulatedOom, /* expectedMessage= */ null);
    createFetcher(guardedSerializer).loadData(Priority.HIGH, secondCallback);
    verify(request).start();
  }

  @Test
  public void onResponseStarted_whenInitialAllocThrowsOomWithCatchDisabled_rethrows() {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("initial OOM");
    ChromiumRequestSerializer defaultSerializer =
        createSerializerWithAllocator(
            Options.DEFAULT,
            /* dataLogger= */ null,
            /* executor= */ null,
            capacity -> {
              throw simulatedOom;
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);
    Callback requestCallback = startLoad(createFetcher(defaultSerializer), callback);

    assertThrows(
        OutOfMemoryError.class, () -> requestCallback.onResponseStarted(request, responseInfo));
    verify(request, never()).cancel();
  }

  @Test
  public void onReadCompleted_whenChunkAllocThrowsOomWithCatchDisabled_rethrows() throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("chunk OOM");
    AtomicInteger allocationCount = new AtomicInteger();
    ChromiumRequestSerializer defaultSerializer =
        createSerializerWithAllocator(
            Options.DEFAULT,
            /* dataLogger= */ null,
            /* executor= */ null,
            capacity -> {
              if (allocationCount.incrementAndGet() == 2) {
                throw simulatedOom;
              }
              return ByteBuffer.allocateDirect(capacity);
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);
    Callback requestCallback = startLoad(createFetcher(defaultSerializer), callback);
    requestCallback.onResponseStarted(request, responseInfo);
    ByteBuffer fullChunk = directBufferAtPosition(20, 20);

    assertThrows(
        OutOfMemoryError.class,
        () -> requestCallback.onReadCompleted(request, responseInfo, fullChunk));
    verify(request, never()).cancel();
  }

  @Test
  public void onResponseStarted_whenInitialAllocThrowsOomWithCatchEnabled_cancelsAndFails()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("initial OOM");
    Options catchOomOptions = Options.builder().setCatchBufferOutOfMemoryError(true).build();
    ChromiumRequestSerializer guardedSerializer =
        createSerializerWithAllocator(
            catchOomOptions,
            /* dataLogger= */ null,
            /* executor= */ null,
            capacity -> {
              throw simulatedOom;
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(createFetcher(guardedSerializer), callback);
    requestCallback.onResponseStarted(request, responseInfo);
    verify(request).cancel();
    requestCallback.onCanceled(request, responseInfo);

    assertFailedWithIoException(callback, simulatedOom, "Initial buffer alloc failed");
  }

  @Test
  public void onReadCompleted_whenChunkAllocThrowsOomWithCatchEnabled_cancelsAndFails()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("chunk OOM");
    AtomicInteger allocationCount = new AtomicInteger();
    Options catchOomOptions = Options.builder().setCatchBufferOutOfMemoryError(true).build();
    ChromiumRequestSerializer guardedSerializer =
        createSerializerWithAllocator(
            catchOomOptions,
            /* dataLogger= */ null,
            /* executor= */ null,
            capacity -> {
              if (allocationCount.incrementAndGet() == 2) {
                throw simulatedOom;
              }
              return ByteBuffer.allocateDirect(capacity);
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(createFetcher(guardedSerializer), callback);
    requestCallback.onResponseStarted(request, responseInfo);
    requestCallback.onReadCompleted(request, responseInfo, directBufferAtPosition(20, 20));
    verify(request).cancel();
    requestCallback.onCanceled(request, responseInfo);

    assertFailedWithIoException(callback, simulatedOom, "Chunk buffer alloc failed");
  }

  @Test
  public void onSucceeded_whenCancelledWithCatchOomOnly_stillCoalescesResponse() throws Exception {
    Options catchOomOnlyOptions = Options.builder().setCatchBufferOutOfMemoryError(true).build();

    int finalLimit =
        runCancelledSucceededAndReturnSecondChunkLimit(
            catchOomOnlyOptions, /* secondChunkCapacity= */ 15, /* secondChunkWrittenBytes= */ 10);

    assertThat(finalLimit).isEqualTo(10);
  }

  @Test
  public void onCanceled_withCatchOomOnly_preservesNewerJobIdentityAndResetsPooledJob()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("initial OOM");
    AtomicInteger allocationCount = new AtomicInteger();
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    UrlRequest thirdRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest, thirdRequest);
    DataLogger dataLogger = mock(DataLogger.class);
    Options catchOomOnlyOptions = Options.builder().setCatchBufferOutOfMemoryError(true).build();
    ChromiumRequestSerializer guardedSerializer =
        createSerializerWithAllocator(
            catchOomOnlyOptions,
            dataLogger,
            /* executor= */ null,
            capacity -> {
              if (allocationCount.incrementAndGet() == 1) {
                throw simulatedOom;
              }
              return ByteBuffer.allocateDirect(capacity);
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);
    DataFetcher<ByteBuffer> firstFetcher = createFetcher(guardedSerializer);
    DataFetcher<ByteBuffer> secondFetcher = createFetcher(guardedSerializer);

    Callback firstJobCallback = startLoad(firstFetcher, firstCallback);
    firstJobCallback.onResponseStarted(firstRequest, responseInfo);
    verify(firstRequest).cancel();
    firstFetcher.cancel();

    Callback secondJobCallback = startLoad(secondFetcher, secondCallback);
    firstJobCallback.onCanceled(firstRequest, responseInfo);
    verify(dataLogger, timeout(1000)).logNetworkData(any(), anyLong(), anyLong(), anyLong());
    firstFetcher.cancel();
    secondFetcher.cancel();
    verify(secondRequest).cancel();
    secondJobCallback.onCanceled(secondRequest, responseInfo);
    verify(dataLogger, timeout(1000).times(2))
        .logNetworkData(any(), anyLong(), anyLong(), anyLong());

    new ChromiumUrlFetcher<>(guardedSerializer, parser, new GlideUrl("http://reused.example"))
        .loadData(Priority.HIGH, callback);
    verify(thirdRequest).start();
    verify(thirdRequest, never()).cancel();
  }

  @Test
  public void catchOomWithDiscardEnabled_whenInitialAllocThrowsOom_cancelsAndFails()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("initial OOM");
    ChromiumRequestSerializer combinedSerializer =
        createSerializerWithAllocator(
            catchOomAndDiscardOptions(),
            /* dataLogger= */ null,
            /* executor= */ null,
            capacity -> {
              throw simulatedOom;
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(createFetcher(combinedSerializer), callback);
    requestCallback.onResponseStarted(request, responseInfo);
    verify(request).cancel();
    requestCallback.onCanceled(request, responseInfo);

    assertFailedWithIoException(callback, simulatedOom, "Initial buffer alloc failed");
  }

  @Test
  public void catchOomWithDiscardEnabled_whenChunkAllocThrowsOom_cancelsAndFails()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("chunk OOM");
    AtomicInteger allocationCount = new AtomicInteger();
    ChromiumRequestSerializer combinedSerializer =
        createSerializerWithAllocator(
            catchOomAndDiscardOptions(),
            /* dataLogger= */ null,
            /* executor= */ null,
            capacity -> {
              if (allocationCount.incrementAndGet() == 2) {
                throw simulatedOom;
              }
              return ByteBuffer.allocateDirect(capacity);
            });
    UrlResponseInfo responseInfo = getInfo(20, HttpURLConnection.HTTP_OK);

    Callback requestCallback = startLoad(createFetcher(combinedSerializer), callback);
    requestCallback.onResponseStarted(request, responseInfo);
    requestCallback.onReadCompleted(request, responseInfo, directBufferAtPosition(20, 20));
    verify(request).cancel();
    requestCallback.onCanceled(request, responseInfo);

    assertFailedWithIoException(callback, simulatedOom, "Chunk buffer alloc failed");
  }

  @Test
  public void catchOomWithDiscardEnabled_whenCoalesceThrowsOom_failsCallback() throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("coalesce OOM");
    ChromiumRequestSerializer combinedSerializer =
        createSerializerWithAllocator(
            catchOomAndDiscardOptions(),
            /* dataLogger= */ null,
            /* executor= */ null,
            createFailingCapacityAllocator(30, simulatedOom));

    Callback requestCallback = startLoad(createFetcher(combinedSerializer), callback);
    deliverTwoChunksAndSucceed(requestCallback, getInfo(20, HttpURLConnection.HTTP_OK), 20, 10);

    assertFailedWithIoException(callback, simulatedOom, "Coalesce failed");
  }

  private static Options catchOomAndDiscardOptions() {
    return Options.builder()
        .setDiscardBuffersOnCancel(true)
        .setCatchBufferOutOfMemoryError(true)
        .build();
  }

  private GlideExecutor createManagedExecutorWithStrategy(UncaughtThrowableStrategy strategy) {
    GlideExecutor executor =
        GlideExecutor.newSourceBuilder()
            .setThreadCount(1)
            .setUncaughtThrowableStrategy(strategy)
            .build();
    managedExecutor = executor;
    return executor;
  }

  private ChromiumRequestSerializer createSerializerWithAllocator(
      Options options,
      @Nullable DataLogger dataLogger,
      @Nullable GlideExecutor executor,
      BufferQueue.BufferAllocator allocator) {
    return new ChromiumRequestSerializer(
        cronetRequestFactory, dataLogger, executor, options, allocator);
  }

  private static BufferQueue.BufferAllocator createFailingCapacityAllocator(
      int failingCapacity, OutOfMemoryError error) {
    return capacity -> {
      if (capacity == failingCapacity) {
        throw error;
      }
      return ByteBuffer.allocateDirect(capacity);
    };
  }

  private void deliverTwoChunksAndSucceed(
      Callback requestCallback, UrlResponseInfo responseInfo, int firstBytes, int secondBytes)
      throws Exception {
    requestCallback.onResponseStarted(request, responseInfo);
    requestCallback.onReadCompleted(
        request, responseInfo, directBufferAtPosition(firstBytes, firstBytes));
    requestCallback.onReadCompleted(
        request, responseInfo, directBufferAtPosition(secondBytes, secondBytes));
    requestCallback.onSucceeded(request, responseInfo);
  }

  private static void assertFailedWithIoException(
      DataCallback<ByteBuffer> targetCallback,
      Throwable expectedCause,
      @Nullable String expectedMessage) {
    ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
    verify(targetCallback, timeout(1000)).onLoadFailed(errorCaptor.capture());
    assertThat(errorCaptor.getValue()).isInstanceOf(IOException.class);
    assertThat(errorCaptor.getValue()).hasCauseThat().isSameInstanceAs(expectedCause);
    if (expectedMessage != null) {
      assertThat(errorCaptor.getValue()).hasMessageThat().isEqualTo(expectedMessage);
    }
  }

  @Test
  public void optionsDefault_hasNoConcurrencyLimiter() {
    assertThat(Options.DEFAULT.concurrencyLimiter()).isNull();
  }

  @Test
  @SuppressWarnings("Range") // Intentionally passing 0 to verify runtime validation.
  public void concurrencyLimiterCreate_zero_throwsWithInvalidValue() {
    IllegalArgumentException thrown =
        assertThrows(IllegalArgumentException.class, () -> ConcurrencyLimiter.create(0));

    assertThat(thrown).hasMessageThat().contains("0");
  }

  @Test
  @SuppressWarnings("Range") // Intentionally passing 0 to verify runtime validation.
  public void optionsBuilderSetMaxConcurrentRequests_zero_throwsWithInvalidValue() {
    Options.Builder optionsBuilder = Options.builder();

    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class, () -> optionsBuilder.setMaxConcurrentRequests(0));

    assertThat(thrown).hasMessageThat().contains("0");
  }

  @Test
  public void optionsBuilderSetMaxConcurrentRequests_reusedBuilder_createsDistinctLimiters() {
    Options.Builder optionsBuilder = Options.builder().setMaxConcurrentRequests(2);

    ConcurrencyLimiter firstLimiter = optionsBuilder.build().concurrencyLimiter();
    ConcurrencyLimiter secondLimiter = optionsBuilder.build().concurrencyLimiter();

    assertThat(firstLimiter).isNotNull();
    assertThat(secondLimiter).isNotSameInstanceAs(firstLimiter);
  }

  @Test
  public void optionsBuilderSetConcurrencyLimiter_reusedBuilder_sharesSameLimiter() {
    ConcurrencyLimiter sharedLimiter = ConcurrencyLimiter.create(1);
    Options.Builder optionsBuilder = Options.builder().setConcurrencyLimiter(sharedLimiter);

    assertThat(optionsBuilder.build().concurrencyLimiter()).isSameInstanceAs(sharedLimiter);
    assertThat(optionsBuilder.build().concurrencyLimiter()).isSameInstanceAs(sharedLimiter);
  }

  @Test
  public void optionsBuilderSetMaxConcurrentRequests_replacesPreviouslySetLimiter() {
    ConcurrencyLimiter sharedLimiter = ConcurrencyLimiter.create(1);

    ConcurrencyLimiter replacedLimiter =
        Options.builder()
            .setConcurrencyLimiter(sharedLimiter)
            .setMaxConcurrentRequests(3)
            .build()
            .concurrencyLimiter();

    assertThat(replacedLimiter).isNotSameInstanceAs(sharedLimiter);
  }

  @Test
  public void optionsBuilderSetConcurrencyLimiter_null_clearsLimiter() {
    Options options =
        Options.builder().setMaxConcurrentRequests(2).setConcurrencyLimiter(null).build();

    assertThat(options.concurrencyLimiter()).isNull();
  }

  @Test
  public void concurrencyLimiter_ordersPendingJobsByPriorityThenFifo() {
    ConcurrencyLimiter limiter = createSaturatedLimiter();
    PendingJob lowJob = enqueuePendingJob(limiter, Priority.LOW);
    PendingJob firstNormalJob = enqueuePendingJob(limiter, Priority.NORMAL);
    PendingJob secondNormalJob = enqueuePendingJob(limiter, Priority.NORMAL);
    PendingJob highJob = enqueuePendingJob(limiter, Priority.HIGH);

    assertThat(drainLimiter(limiter))
        .containsExactly(highJob, firstNormalJob, secondNormalJob, lowJob)
        .inOrder();
  }

  @Test
  public void concurrencyLimiter_maybePromote_promotesQueuedJobToHigherPriority() {
    ConcurrencyLimiter limiter = createSaturatedLimiter();
    PendingJob highJob = enqueuePendingJob(limiter, Priority.HIGH);
    PendingJob promotedLowJob = enqueuePendingJob(limiter, Priority.LOW);

    limiter.maybePromote(promotedLowJob, Priority.IMMEDIATE);

    assertThat(drainLimiter(limiter)).containsExactly(promotedLowJob, highJob).inOrder();
  }

  @Test
  public void concurrencyLimiter_maybePromote_lowerPriority_doesNotDemote() {
    ConcurrencyLimiter limiter = createSaturatedLimiter();
    PendingJob normalJob = enqueuePendingJob(limiter, Priority.NORMAL);
    PendingJob highJob = enqueuePendingJob(limiter, Priority.HIGH);

    limiter.maybePromote(highJob, Priority.LOW);

    assertThat(drainLimiter(limiter)).containsExactly(highJob, normalJob).inOrder();
  }

  @Test
  public void concurrencyLimiter_maybePromote_activeOrRemovedJob_doesNotReenqueue() {
    ConcurrencyLimiter limiter = ConcurrencyLimiter.create(1);
    PendingJob activeJob = new PendingJob(() -> null);
    limiter.tryAcquireOrEnqueue(activeJob, Priority.NORMAL);
    PendingJob removedJob = enqueuePendingJob(limiter, Priority.LOW);
    limiter.removePending(removedJob);

    limiter.maybePromote(activeJob, Priority.IMMEDIATE);
    limiter.maybePromote(removedJob, Priority.IMMEDIATE);

    assertThat(limiter.releaseAndPollNext()).isNull();
  }

  @Test
  public void concurrencyLimiter_removePending_activeJob_returnsFalse() {
    ConcurrencyLimiter limiter = ConcurrencyLimiter.create(1);
    PendingJob activeJob = new PendingJob(() -> null);
    limiter.tryAcquireOrEnqueue(activeJob, Priority.NORMAL);

    assertThat(limiter.removePending(activeJob)).isFalse();
  }

  @Test
  public void concurrencyLimiter_removePending_queuedJob_removesOnce() {
    ConcurrencyLimiter limiter = createSaturatedLimiter();
    PendingJob queuedJob = enqueuePendingJob(limiter, Priority.IMMEDIATE);

    assertThat(limiter.removePending(queuedJob)).isTrue();
    assertThat(limiter.removePending(queuedJob)).isFalse();
    assertThat(limiter.releaseAndPollNext()).isNull();
  }

  @Test
  public void maxConcurrentRequests_promotesQueuedUrlWithHigherPriority() throws Exception {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest promotedRequest = mock(UrlRequest.class);
    UrlRequest lowPriorityRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(activeRequest, promotedRequest, lowPriorityRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadWithSerializer("http://low.example", Priority.LOW);
    loadWithSerializer("http://promoted.example", Priority.LOW);
    loadWithSerializer("http://promoted.example", Priority.HIGH);

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(cronetRequestFactory, timeout(1000))
        .newRequest(
            eq("http://promoted.example"),
            eq(UrlRequest.Builder.REQUEST_PRIORITY_MEDIUM),
            any(),
            any());
    verify(promotedRequest, timeout(1000)).start();
    verify(lowPriorityRequest, never()).start();
  }

  @Test
  public void maxConcurrentRequests_skipsRequestCancelledWhileQueued() throws Exception {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest lowPriorityRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(activeRequest, lowPriorityRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadWithSerializer("http://cancelled-while-queued.example", Priority.IMMEDIATE).cancel();
    loadWithSerializer("http://low.example", Priority.LOW);

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(lowPriorityRequest, timeout(1000)).start();
    verify(cronetRequestFactory, never())
        .newRequest(eq("http://cancelled-while-queued.example"), anyInt(), any(), any());
  }

  @Test
  public void
      maxConcurrentRequests_whenDirectStartThrowsOomWithCatchEnabled_releasesSlotForReentrantLoad() {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    UrlRequest reentrantRequest = mock(UrlRequest.class);
    when(builder.build()).thenThrow(new OutOfMemoryError("start OOM")).thenReturn(reentrantRequest);
    doAnswer(invocation -> {
          loadWithSerializer("http://reentrant-after-sync-fail.example", Priority.NORMAL);
          return null;
        })
        .when(callback)
        .onLoadFailed(any());

    loadWithSerializer("http://sync-start-oom.example", Priority.NORMAL);

    verify(reentrantRequest).start();
  }

  @Test
  public void maxConcurrentRequests_whenPromotedStartOomListenerThrows_promotesNextRequest()
      throws Exception {
    GlideExecutor executor = createManagedExecutorWithStrategy(err -> {});
    serializer = createSingleSlotSerializer(/* catchOom= */ true, executor);
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest recoveredRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(activeRequest)
        .thenThrow(new OutOfMemoryError("start OOM"))
        .thenReturn(recoveredRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    doThrow(new IllegalStateException("listener threw")).when(callback).onLoadFailed(any());
    loadWithSerializer("http://promoted-oom-throwing-listener.example", Priority.IMMEDIATE);
    loadWithSerializer("http://recovers-after-promoted-oom.example", Priority.LOW);

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(recoveredRequest, timeout(1000)).start();
  }

  @Test
  public void maxConcurrentRequests_whenCoalesceThrowsUncaughtOom_releasesSlotForNextRequest()
      throws Exception {
    OutOfMemoryError simulatedOom = new OutOfMemoryError("coalesce OOM");
    AtomicInteger allocationCount = new AtomicInteger();
    CountDownLatch uncaughtLatch = new CountDownLatch(1);
    GlideExecutor executor = createManagedExecutorWithStrategy(err -> uncaughtLatch.countDown());
    serializer =
        createSerializerWithAllocator(
            Options.builder().setMaxConcurrentRequests(1).build(),
            /* dataLogger= */ null,
            executor,
            capacity -> {
              if (allocationCount.incrementAndGet() == 2) {
                throw simulatedOom;
              }
              return ByteBuffer.allocateDirect(capacity);
            });
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest);
    Callback firstJobCallback = startUrl("http://coalesce-oom.example", Priority.NORMAL);
    loadWithSerializer("http://after-coalesce-oom.example", Priority.NORMAL);
    UrlResponseInfo responseInfo = getInfo(4, HttpURLConnection.HTTP_OK);

    firstJobCallback.onResponseStarted(firstRequest, responseInfo);
    firstJobCallback.onSucceeded(firstRequest, responseInfo);

    assertThat(uncaughtLatch.await(2, TimeUnit.SECONDS)).isTrue();
    verify(secondRequest, timeout(1000)).start();
  }

  @Test
  public void sharedConcurrencyLimiter_acrossByteBufferAndStreamFactories_boundsCombinedRequests()
      throws Exception {
    Options options = Options.builder().setConcurrencyLimiter(ConcurrencyLimiter.create(1)).build();
    GlideExecutor executor = createManagedSingleThreadExecutor();
    MultiModelLoaderFactory multiFactory = mock(MultiModelLoaderFactory.class);
    ModelLoader<GlideUrl, ByteBuffer> byteBufferLoader =
        new ChromiumUrlLoader.ByteBufferFactory(
                cronetRequestFactory, /* dataLogger= */ null, executor, options)
            .build(multiFactory);
    ModelLoader<GlideUrl, InputStream> streamLoader =
        new ChromiumUrlLoader.StreamFactory(
                cronetRequestFactory, /* dataLogger= */ null, executor, options)
            .build(multiFactory);
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest);
    com.bumptech.glide.load.Options loadOptions = new com.bumptech.glide.load.Options();
    DataFetcher<ByteBuffer> byteBufferFetcher =
        byteBufferLoader.buildLoadData(
                new GlideUrl("http://www.google.com/shared_bytebuffer"), 100, 100, loadOptions)
            .fetcher;
    DataFetcher<InputStream> streamFetcher =
        streamLoader.buildLoadData(
                new GlideUrl("http://www.google.com/shared_stream"), 100, 100, loadOptions)
            .fetcher;
    byteBufferFetcher.loadData(Priority.NORMAL, callback);
    Callback firstRequestCallback = urlRequestListenerCaptor.getValue();
    streamFetcher.loadData(Priority.NORMAL, streamCallback);
    verify(secondRequest, never()).start();

    succeed(
        getInfo(4, HttpURLConnection.HTTP_OK), firstRequestCallback, ByteBuffer.allocateDirect(4));

    verify(secondRequest, timeout(1000)).start();
  }

  @Test
  public void cancelThenReRequestSameUrl_withLimiterOnly_preservesReplacementForPromotion() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest blockerRequest = mock(UrlRequest.class);
    UrlRequest replacementRequest = mock(UrlRequest.class);
    UrlRequest fillerRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(firstRequest, blockerRequest, replacementRequest, fillerRequest);
    loadWithSerializer("http://race.example", Priority.LOW).cancel();
    Callback firstJobCallback = urlRequestListenerCaptor.getValue();
    loadWithSerializer("http://race.example", Priority.LOW);
    loadWithSerializer("http://blocker.example", Priority.HIGH);
    loadWithSerializer("http://filler.example", Priority.NORMAL);
    firstJobCallback.onCanceled(firstRequest, /* info= */ null);
    verify(blockerRequest, timeout(1000)).start();
    Callback blockerJobCallback = urlRequestListenerCaptor.getValue();

    loadWithSerializer("http://race.example", Priority.IMMEDIATE);
    blockerJobCallback.onCanceled(blockerRequest, /* info= */ null);

    verify(replacementRequest, timeout(1000)).start();
    verify(fillerRequest, never()).start();
  }

  @Test
  public void cancelThenReRequestSameUrl_withLimiterOnly_preservesQueuedReplacementForCancel() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest fillerRequest = mock(UrlRequest.class);
    UrlRequest afterRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, fillerRequest, afterRequest);
    loadWithSerializer("http://race.example", Priority.LOW).cancel();
    Callback firstJobCallback = urlRequestListenerCaptor.getValue();
    loadWithSerializer("http://filler.example", Priority.HIGH);
    DataFetcher<ByteBuffer> queuedReplacementFetcher =
        loadWithSerializer("http://race.example", Priority.NORMAL);
    loadWithSerializer("http://after.example", Priority.LOW);
    firstJobCallback.onCanceled(firstRequest, /* info= */ null);
    verify(fillerRequest, timeout(1000)).start();
    Callback fillerJobCallback = urlRequestListenerCaptor.getValue();

    queuedReplacementFetcher.cancel();
    fillerJobCallback.onCanceled(fillerRequest, /* info= */ null);

    verify(afterRequest, timeout(1000)).start();
    verify(cronetRequestFactory, times(1))
        .newRequest(eq("http://race.example"), anyInt(), any(), any());
  }

  @Test
  public void
      maxConcurrentRequests_whenDirectStartThrowsWithCatchDisabled_rethrowsWithoutNotifyingCaller() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    RuntimeException simulatedFailure = new IllegalStateException("start failed");
    when(builder.build()).thenThrow(simulatedFailure);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl("http://direct-fail.example"));

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    assertThat(thrown).isSameInstanceAs(simulatedFailure);
    verify(firstCallback, never()).onLoadFailed(any());
  }

  @Test
  public void
      maxConcurrentRequests_whenDirectStartThrowsWithCatchDisabled_notifiesCoalescedAndPromotesQueued() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    RuntimeException simulatedFailure = new IllegalStateException("start failed");
    UrlRequest queuedRequest = mock(UrlRequest.class);
    stubStartFailureWithCoalescedAndQueued(
        "http://direct-fail.example", simulatedFailure, queuedRequest);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl("http://direct-fail.example"));

    assertThrows(
        IllegalStateException.class, () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    verify(secondCallback).onLoadFailed(simulatedFailure);
    verify(queuedRequest).start();
  }

  @Test
  public void maxConcurrentRequests_whenDirectStartThrowsWithCatchDisabled_removesJobForRetry() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest retryRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenThrow(new IllegalStateException("start failed"))
        .thenReturn(retryRequest);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl("http://direct-fail.example"));
    assertThrows(
        IllegalStateException.class, () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    loadWithSerializer("http://direct-fail.example", Priority.NORMAL);

    verify(retryRequest).start();
  }

  @Test
  public void
      maxConcurrentRequests_whenStartThrowsNonOomErrorWithCatchEnabled_rethrowsWithoutNotifyingCaller() {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    AssertionError simulatedError = new AssertionError("non-OOM error");
    when(builder.build()).thenThrow(simulatedError);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl("http://non-oom-error.example"));

    AssertionError thrown =
        assertThrows(
            AssertionError.class, () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    assertThat(thrown).isSameInstanceAs(simulatedError);
    verify(firstCallback, never()).onLoadFailed(any());
  }

  @Test
  public void
      maxConcurrentRequests_whenStartThrowsNonOomErrorWithCatchEnabled_notifiesCoalescedAndPromotesQueued() {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    AssertionError simulatedError = new AssertionError("non-OOM error");
    UrlRequest queuedRequest = mock(UrlRequest.class);
    stubStartFailureWithCoalescedAndQueued(
        "http://non-oom-error.example", simulatedError, queuedRequest);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl("http://non-oom-error.example"));

    AssertionError thrown =
        assertThrows(
            AssertionError.class, () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    assertThat(thrown).isSameInstanceAs(simulatedError);
    assertFailedWithIoException(secondCallback, simulatedError, /* expectedMessage= */ null);
    verify(queuedRequest).start();
  }

  @Test
  public void
      maxConcurrentRequests_whenStartThrowsNonOomErrorWithCatchEnabled_removesJobForRetry() {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    AssertionError simulatedError = new AssertionError("non-OOM error");
    UrlRequest retryRequest = mock(UrlRequest.class);
    when(builder.build()).thenThrow(simulatedError).thenReturn(retryRequest);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl("http://non-oom-error.example"));
    AssertionError thrown =
        assertThrows(
            AssertionError.class, () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));
    assertThat(thrown).isSameInstanceAs(simulatedError);

    loadWithSerializer("http://non-oom-error.example", Priority.NORMAL);

    verify(retryRequest).start();
  }

  @Test
  public void
      maxConcurrentRequests_whenPromotedStartThrowsRuntimeWithCatchDisabled_notifiesAndPromotesNext()
          throws Exception {
    AtomicReference<Throwable> uncaughtError = new AtomicReference<>();
    serializer =
        createSingleSlotSerializer(
            /* catchOom= */ false, createManagedExecutorWithStrategy(uncaughtError::set));
    RuntimeException simulatedFailure = new IllegalStateException("promoted runtime failure");
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest nextRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(activeRequest)
        .thenThrow(simulatedFailure)
        .thenReturn(nextRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadUrl("http://promoted-runtime.example", Priority.HIGH, firstCallback);
    loadWithSerializer("http://next.example", Priority.LOW);

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(nextRequest, timeout(1000)).start();
    verify(firstCallback).onLoadFailed(simulatedFailure);
    assertThat(uncaughtError.get()).isNull();
  }

  @Test
  public void
      maxConcurrentRequests_whenPromotedStartThrowsErrorWithCatchDisabled_notifiesAndPromotesNext()
          throws Exception {
    AtomicReference<Throwable> uncaughtError = new AtomicReference<>();
    serializer =
        createSingleSlotSerializer(
            /* catchOom= */ false, createManagedExecutorWithStrategy(uncaughtError::set));
    AssertionError simulatedError = new AssertionError("promoted non-OOM error");
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest nextRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(activeRequest)
        .thenThrow(simulatedError)
        .thenReturn(nextRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadUrl("http://promoted-error.example", Priority.HIGH, firstCallback);
    loadWithSerializer("http://next.example", Priority.LOW);

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(nextRequest, timeout(1000)).start();
    assertFailedWithIoException(firstCallback, simulatedError, /* expectedMessage= */ null);
    assertThat(uncaughtError.get()).isNull();
  }

  @Test
  public void
      maxConcurrentRequests_whenPromotedStartThrowsNonOomErrorWithCatchEnabled_notifiesAndPromotesNext()
          throws Exception {
    AtomicReference<Throwable> uncaughtError = new AtomicReference<>();
    serializer =
        createSingleSlotSerializer(
            /* catchOom= */ true, createManagedExecutorWithStrategy(uncaughtError::set));
    AssertionError simulatedError = new AssertionError("promoted non-OOM error");
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest recoveredRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(activeRequest)
        .thenThrow(simulatedError)
        .thenReturn(recoveredRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadUrl("http://promoted-non-oom.example", Priority.HIGH, firstCallback);
    loadWithSerializer("http://recovered.example", Priority.LOW);

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(recoveredRequest, timeout(1000)).start();
    assertFailedWithIoException(firstCallback, simulatedError, /* expectedMessage= */ null);
    assertThat(uncaughtError.get()).isNull();
  }

  @Test
  public void maxConcurrentRequests_whenPromotedStartFails_removesJobForRetry() throws Exception {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest retryRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(activeRequest)
        .thenThrow(new AssertionError("promoted non-OOM error"))
        .thenReturn(retryRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadUrl("http://promoted-fail.example", Priority.HIGH, firstCallback);
    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));
    verify(firstCallback, timeout(1000)).onLoadFailed(any());

    loadWithSerializer("http://promoted-fail.example", Priority.NORMAL);

    verify(retryRequest, timeout(1000)).start();
  }

  @Test
  public void maxConcurrentRequests_whenDequeuedJobCancelledBeforeStart_skipsStartAndPromotesNext()
      throws Exception {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest finalRequest = mock(UrlRequest.class);
    when(builder.build())
        .thenReturn(activeRequest)
        .thenThrow(new OutOfMemoryError("promoted start OOM"))
        .thenReturn(finalRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadUrl("http://failing-promoted.example", Priority.IMMEDIATE, firstCallback);
    DataFetcher<ByteBuffer> cancelledAfterDequeueFetcher =
        loadWithSerializer("http://cancelled-after-dequeue.example", Priority.HIGH);
    loadWithSerializer("http://final-promoted.example", Priority.LOW);
    doAnswer(invocation -> {
          cancelledAfterDequeueFetcher.cancel();
          return null;
        })
        .when(firstCallback)
        .onLoadFailed(any());

    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(finalRequest, timeout(1000)).start();
    verify(cronetRequestFactory, never())
        .newRequest(eq("http://cancelled-after-dequeue.example"), anyInt(), any(), any());
  }

  @Test
  public void maxConcurrentRequests_materializesHeadersOnceOnCallerThreadBeforeEnqueueing()
      throws Exception {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest promotedRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(activeRequest, promotedRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    ImmutableMap<String, String> expectedHeaders = ImmutableMap.of("Authorization", "Bearer token");
    AtomicInteger headerBuildCount = new AtomicInteger();
    AtomicReference<Thread> headerBuildThread = new AtomicReference<>();
    Headers nonCachingHeaders =
        () -> {
          headerBuildCount.incrementAndGet();
          headerBuildThread.set(Thread.currentThread());
          return expectedHeaders;
        };

    new ChromiumUrlFetcher<>(
            serializer, parser, new GlideUrl("http://lazy-headers.example", nonCachingHeaders))
        .loadData(Priority.HIGH, firstCallback);
    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));

    verify(cronetRequestFactory, timeout(1000))
        .newRequest(eq("http://lazy-headers.example"), anyInt(), eq(expectedHeaders), any());
    assertThat(headerBuildCount.get()).isEqualTo(1);
    assertThat(headerBuildThread.get()).isSameInstanceAs(Thread.currentThread());
  }

  @Test
  public void maxConcurrentRequests_whenCancelledDuringHeaderMaterialization_doesNotEnqueue()
      throws Exception {
    ConcurrencyLimiter limiter = ConcurrencyLimiter.create(1);
    serializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory,
            /* dataLogger= */ null,
            createManagedSingleThreadExecutor(),
            Options.builder().setConcurrencyLimiter(limiter).build());
    UrlRequest activeRequest = mock(UrlRequest.class);
    UrlRequest promotedRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(activeRequest, promotedRequest);
    Callback activeCallback = startUrl("http://active.example", Priority.NORMAL);
    loadUrl("http://high.example", Priority.HIGH, firstCallback);
    AtomicReference<DataFetcher<ByteBuffer>> selfCancellingFetcher = new AtomicReference<>();
    Headers cancellingHeaders =
        () -> {
          selfCancellingFetcher.get().cancel();
          return ImmutableMap.of("Authorization", "Bearer cancelled");
        };
    DataFetcher<ByteBuffer> cancelledFetcher =
        new ChromiumUrlFetcher<>(
            serializer,
            parser,
            new GlideUrl("http://cancelled-during-headers.example", cancellingHeaders));
    selfCancellingFetcher.set(cancelledFetcher);

    cancelledFetcher.loadData(Priority.LOW, secondCallback);
    succeed(getInfo(4, HttpURLConnection.HTTP_OK), activeCallback, ByteBuffer.allocateDirect(4));
    verify(promotedRequest, timeout(1000)).start();

    assertThat(limiter.releaseAndPollNext()).isNull();
    verify(cronetRequestFactory, never())
        .newRequest(eq("http://cancelled-during-headers.example"), anyInt(), any(), any());
  }

  @Test
  public void
      maxConcurrentRequests_whenGetHeadersThrowsWithCatchDisabled_rethrowsAndNotifiesCoalesced() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    RuntimeException simulatedFailure = new IllegalStateException("oauth token failed");
    GlideUrl failingUrl =
        createThrowingOnceUrl("http://throwing-headers.example", simulatedFailure);
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, failingUrl);

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    assertThat(thrown).isSameInstanceAs(simulatedFailure);
    verify(firstCallback, never()).onLoadFailed(any());
    verify(secondCallback).onLoadFailed(simulatedFailure);
  }

  @Test
  public void maxConcurrentRequests_whenGetHeadersThrowsWithCatchDisabled_removesJobForRetry() {
    serializer = createSingleSlotSerializer(/* catchOom= */ false);
    UrlRequest retryRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(retryRequest);
    GlideUrl failingUrl =
        createThrowingOnceUrl(
            "http://throwing-headers.example", new IllegalStateException("oauth token failed"));
    DataFetcher<ByteBuffer> failingFetcher =
        new ChromiumUrlFetcher<>(serializer, parser, failingUrl);
    assertThrows(
        IllegalStateException.class, () -> failingFetcher.loadData(Priority.NORMAL, firstCallback));

    new ChromiumUrlFetcher<>(serializer, parser, failingUrl).loadData(Priority.NORMAL, callback);

    verify(retryRequest).start();
  }

  @Test
  public void
      maxConcurrentRequests_whenGetHeadersThrowsWithCatchEnabled_notifiesAllListenersAndRemovesJob() {
    serializer = createSingleSlotSerializer(/* catchOom= */ true);
    RuntimeException simulatedFailure = new IllegalStateException("oauth token failed");
    UrlRequest retryRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(retryRequest);
    GlideUrl failingUrl =
        createThrowingOnceUrl("http://throwing-headers-caught.example", simulatedFailure);

    new ChromiumUrlFetcher<>(serializer, parser, failingUrl)
        .loadData(Priority.NORMAL, firstCallback);
    new ChromiumUrlFetcher<>(serializer, parser, failingUrl).loadData(Priority.NORMAL, callback);

    verify(firstCallback).onLoadFailed(simulatedFailure);
    verify(secondCallback).onLoadFailed(simulatedFailure);
    verify(retryRequest).start();
  }

  @Test
  public void
      maxConcurrentRequests_whenExecutorRejectsOnSucceeded_failsListenerDiscardsAndPromotes()
          throws Exception {
    serializer = createShutdownExecutorSerializer();
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest secondRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, secondRequest);
    Callback firstJobCallback = startUrl("http://rejected.example", Priority.NORMAL, firstCallback);
    loadUrl("http://queued.example", Priority.NORMAL, secondCallback);
    UrlResponseInfo responseInfo = getInfo(4, HttpURLConnection.HTTP_OK);
    firstJobCallback.onResponseStarted(firstRequest, responseInfo);
    firstJobCallback.onReadCompleted(firstRequest, responseInfo, directBufferAtPosition(4, 4));

    RejectedExecutionException rejected =
        assertThrows(
            RejectedExecutionException.class,
            () -> firstJobCallback.onSucceeded(firstRequest, responseInfo));
    firstJobCallback.onReadCompleted(firstRequest, responseInfo, directBufferAtPosition(4, 4));

    verify(firstCallback).onLoadFailed(rejected);
    verify(secondRequest).start();
    verify(firstRequest, times(2)).read(any());
    verify(firstRequest).cancel();
  }

  @Test
  public void maxConcurrentRequests_whenExecutorRejectsOnFailed_failsListenerAndRemovesJob() {
    serializer = createShutdownExecutorSerializer();
    UrlRequest firstRequest = mock(UrlRequest.class);
    UrlRequest retryRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest, retryRequest);
    Callback firstJobCallback = startUrl("http://rejected.example", Priority.NORMAL, firstCallback);
    UrlResponseInfo rejectedInfo = getInfo(4, HttpURLConnection.HTTP_INTERNAL_ERROR);

    RejectedExecutionException rejected =
        assertThrows(
            RejectedExecutionException.class,
            () -> firstJobCallback.onFailed(firstRequest, rejectedInfo, null));
    loadWithSerializer("http://rejected.example", Priority.NORMAL);

    verify(firstCallback).onLoadFailed(rejected);
    verify(retryRequest).start();
  }

  @Test
  public void
      maxConcurrentRequests_whenExecutorThrowsError_failsListenerWithRejectedExecutionException() {
    serializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory,
            /* dataLogger= */ null,
            task -> {
              throw new OutOfMemoryError("thread creation OOM");
            },
            Options.builder().setMaxConcurrentRequests(1).build(),
            ByteBuffer::allocateDirect);
    UrlRequest firstRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest);
    Callback firstJobCallback =
        startUrl("http://executor-oom.example", Priority.NORMAL, firstCallback);
    UrlResponseInfo responseInfo = getInfo(4, HttpURLConnection.HTTP_INTERNAL_ERROR);

    OutOfMemoryError thrown =
        assertThrows(
            OutOfMemoryError.class,
            () -> firstJobCallback.onFailed(firstRequest, responseInfo, null));

    ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
    verify(firstCallback).onLoadFailed(errorCaptor.capture());
    assertThat(errorCaptor.getValue()).isInstanceOf(RejectedExecutionException.class);
    assertThat(errorCaptor.getValue()).hasCauseThat().isSameInstanceAs(thrown);
  }

  @Test
  public void maxConcurrentRequests_whenInlineExecutorThrowsAfterFinish_doesNotDoubleNotify() {
    DataLogger throwingLogger = mock(DataLogger.class);
    RuntimeException loggerFailure = new IllegalStateException("logger failed");
    doThrow(loggerFailure)
        .when(throwingLogger)
        .logNetworkData(any(), anyLong(), anyLong(), anyLong());
    serializer =
        new ChromiumRequestSerializer(
            cronetRequestFactory,
            throwingLogger,
            MoreExecutors.directExecutor(),
            Options.builder().setMaxConcurrentRequests(1).build(),
            ByteBuffer::allocateDirect);
    UrlRequest firstRequest = mock(UrlRequest.class);
    when(builder.build()).thenReturn(firstRequest);
    Callback firstJobCallback =
        startUrl("http://inline-throw.example", Priority.NORMAL, firstCallback);
    UrlResponseInfo responseInfo = getInfo(4, HttpURLConnection.HTTP_INTERNAL_ERROR);

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () -> firstJobCallback.onFailed(firstRequest, responseInfo, null));

    assertThat(thrown).isSameInstanceAs(loggerFailure);
    verify(firstCallback, times(1)).onLoadFailed(any());
  }

  private ChromiumRequestSerializer createSingleSlotSerializer(boolean catchOom) {
    return createSingleSlotSerializer(catchOom, createManagedSingleThreadExecutor());
  }

  private ChromiumRequestSerializer createSingleSlotSerializer(
      boolean catchOom, GlideExecutor executor) {
    Options options =
        Options.builder()
            .setMaxConcurrentRequests(1)
            .setCatchBufferOutOfMemoryError(catchOom)
            .build();
    return new ChromiumRequestSerializer(
        cronetRequestFactory, /* dataLogger= */ null, executor, options);
  }

  private ChromiumRequestSerializer createShutdownExecutorSerializer() {
    GlideExecutor shutdownExecutor = createManagedExecutorWithStrategy(err -> {});
    shutdownExecutor.shutdownNow();
    Options options =
        Options.builder().setMaxConcurrentRequests(1).setDiscardBuffersOnCancel(true).build();
    return new ChromiumRequestSerializer(
        cronetRequestFactory, /* dataLogger= */ null, shutdownExecutor, options);
  }

  private Callback startUrl(String url, Priority priority) {
    return startUrl(url, priority, callback);
  }

  private Callback startUrl(String url, Priority priority, DataCallback<ByteBuffer> target) {
    loadUrl(url, priority, target);
    return urlRequestListenerCaptor.getValue();
  }

  private DataFetcher<ByteBuffer> loadUrl(
      String url, Priority priority, DataCallback<ByteBuffer> target) {
    DataFetcher<ByteBuffer> fetcherForUrl =
        new ChromiumUrlFetcher<>(serializer, parser, new GlideUrl(url));
    fetcherForUrl.loadData(priority, target);
    return fetcherForUrl;
  }

  private DataFetcher<ByteBuffer> loadWithSerializer(String url, Priority priority) {
    return loadUrl(url, priority, callback);
  }

  private void stubStartFailureWithCoalescedAndQueued(
      String failingUrl, Throwable failure, UrlRequest queuedRequest) {
    when(builder.build())
        .thenAnswer(invocation -> {
          loadUrl(failingUrl, Priority.NORMAL, secondCallback);
          loadWithSerializer("http://queued.example", Priority.NORMAL);
          throw failure;
        })
        .thenReturn(queuedRequest);
  }

  private GlideUrl createThrowingOnceUrl(String url, RuntimeException failure) {
    AtomicBoolean shouldThrow = new AtomicBoolean(true);
    AtomicReference<GlideUrl> urlRef = new AtomicReference<>();
    GlideUrl result =
        new GlideUrl(
            url,
            () -> {
              if (shouldThrow.getAndSet(false)) {
                new ChromiumUrlFetcher<>(serializer, parser, urlRef.get())
                    .loadData(Priority.NORMAL, secondCallback);
                throw failure;
              }
              return ImmutableMap.of();
            });
    urlRef.set(result);
    return result;
  }

  private static ConcurrencyLimiter createSaturatedLimiter() {
    ConcurrencyLimiter limiter = ConcurrencyLimiter.create(1);
    assertThat(limiter.tryAcquireOrEnqueue(new PendingJob(() -> null), Priority.NORMAL)).isTrue();
    return limiter;
  }

  private static PendingJob enqueuePendingJob(
      ConcurrencyLimiter limiter, Priority initialPriority) {
    PendingJob pendingJob = new PendingJob(() -> null);
    assertThat(limiter.tryAcquireOrEnqueue(pendingJob, initialPriority)).isFalse();
    return pendingJob;
  }

  private static ImmutableList<PendingJob> drainLimiter(ConcurrencyLimiter limiter) {
    ImmutableList.Builder<PendingJob> drained = ImmutableList.builder();
    for (PendingJob next = limiter.releaseAndPollNext();
        next != null;
        next = limiter.releaseAndPollNext()) {
      drained.add(next);
    }
    return drained.build();
  }

  private static Map<String, String> anyHeaders() {
    return anyMap();
  }
}
