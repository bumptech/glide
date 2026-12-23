package com.bumptech.glide.request;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.bumptech.glide.tests.Util.isADataSource;
import static com.bumptech.glide.tests.Util.mockResource;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.GlideBuilder.EnableThumbnailClearAfterPauseFix;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.GlideExperiments;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.target.ImageViewTargetFactory;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.bumptech.glide.request.transition.TransitionFactory;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.util.Executors;
import com.google.common.base.Equivalence;
import com.google.common.testing.EquivalenceTester;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestParameterInjector.class)
@Config(sdk = ROBOLECTRIC_SDK)
@SuppressWarnings("rawtypes")
public class SingleRequestTest {

  private SingleRequestBuilder builder;
  @Mock private ExperimentalRequestListener<List> listener1;
  @Mock private RequestListener<List> listener2;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
    builder = new SingleRequestBuilder();
  }

  @Test
  public void isNotCompleteBeforeReceivingResource() {
    SingleRequest<List> request = builder.build();

    assertFalse(request.isComplete());
  }

  @Test
  public void canHandleNullResources() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();

    request.onResourceReady(null, DataSource.LOCAL, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onLoadFailed(isAGlideException(), isA(Number.class), eq(builder.target), anyBoolean());
  }

  @Test
  public void canHandleEmptyResources() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    when(builder.resource.get()).thenReturn(null);

    request.onResourceReady(
        builder.resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(builder.engine).release(eq(builder.resource));
    verify(listener1)
        .onLoadFailed(isAGlideException(), any(Number.class), eq(builder.target), anyBoolean());
  }

  @Test
  public void canHandleNonConformingResources() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    when(((Resource) (builder.resource)).get())
        .thenReturn("Invalid mocked String, this should be a List");

    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ true);

    verify(builder.engine).release(eq(builder.resource));
    verify(listener1)
        .onLoadFailed(isAGlideException(), any(Number.class), eq(builder.target), anyBoolean());
  }

  @Test
  public void isCompleteAfterReceivingResource() {
    SingleRequest<List> request = builder.build();

    request.onResourceReady(
        builder.resource, DataSource.LOCAL, /* isLoadedFromAlternateCacheKey= */ false);

    assertTrue(request.isComplete());
  }

  @Test
  public void isNotCompleteAfterClear() {
    SingleRequest<List> request = builder.build();
    request.onResourceReady(
        builder.resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);
    request.clear();

    assertFalse(request.isComplete());
  }

  @Test
  public void isCancelledAfterClear() {
    SingleRequest<List> request = builder.build();
    request.clear();

    assertTrue(request.isCleared());
  }

  @Test
  public void clear_notifiesTarget() {
    SingleRequest<List> request = builder.build();
    request.clear();

    verify(builder.target).onLoadCleared(anyDrawableOrNull());
  }

  @Test
  public void doesNotNotifyTargetTwiceIfClearedTwiceInARow() {
    SingleRequest<List> request = builder.build();
    request.clear();
    request.clear();

    verify(builder.target, times(1)).onLoadCleared(anyDrawableOrNull());
  }

  @Test
  public void clear_doesNotNotifyTarget_ifRequestCoordinatorReturnsFalseForCanClear() {
    when(builder.requestCoordinator.canNotifyCleared(any(Request.class))).thenReturn(false);
    SingleRequest<List> request = builder.build();
    request.clear();

    verify(builder.target, never()).onLoadCleared(any(Drawable.class));
  }

  @Test
  public void clear_afterSuppressedClear(@TestParameter boolean enableFix) {
    when(builder.requestCoordinator.canNotifyCleared(any(Request.class)))
        .thenReturn(false)
        .thenReturn(true);
    if (enableFix) {
      builder.setExperiments(
          GlideExperimentsTestUtil.withExperiment(
              ApplicationProvider.getApplicationContext(),
              new EnableThumbnailClearAfterPauseFix()));
    }
    SingleRequest<List> request = builder.build();

    request.clear();
    assertThat(request.isCleared()).isTrue();
    verify(builder.target, never()).onLoadCleared(anyDrawableOrNull());

    int expectedCalls = enableFix ? 1 : 0;
    request.clear();
    verify(builder.target, times(expectedCalls)).onLoadCleared(anyDrawableOrNull());

    request.clear();
    verify(builder.target, times(expectedCalls)).onLoadCleared(anyDrawableOrNull());
  }

  @Test
  public void resourceIsNotCompleteWhenAskingCoordinatorIfCanSetImage() {
    RequestCoordinator requestCoordinator = mock(RequestCoordinator.class);
    when(requestCoordinator.getRoot()).thenReturn(requestCoordinator);
    doAnswer(
            new Answer() {
              @Override
              public Object answer(InvocationOnMock invocation) {
                Request request = (Request) invocation.getArguments()[0];
                assertFalse(request.isComplete());
                return true;
              }
            })
        .when(requestCoordinator)
        .canSetImage(any(Request.class));

    SingleRequest<List> request = builder.setRequestCoordinator(requestCoordinator).build();

    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(requestCoordinator).canSetImage(eq(request));
  }

  @Test
  public void pause_whenRequestIsWaitingForASize_clearsRequest() {
    SingleRequest<List> request = builder.build();

    request.begin();
    request.pause();
    assertThat(request.isRunning()).isFalse();
    assertThat(request.isCleared()).isTrue();
  }

  @Test
  public void pause_whenRequestIsWaitingForAResource_clearsRequest() {
    SingleRequest<List> request = builder.build();

    request.begin();
    request.onSizeReady(100, 100);
    request.pause();
    assertThat(request.isRunning()).isFalse();
    assertThat(request.isCleared()).isTrue();
  }

  @Test
  public void pause_whenComplete_doesNotClearRequest() {
    SingleRequest<List> request = builder.build();

    request.onResourceReady(
        builder.resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);
    request.pause();
    assertThat(request.isComplete()).isTrue();
  }

  @Test
  public void pause_whenCleared_doesNotClearRequest() {
    SingleRequest<List> request = builder.build();

    request.clear();
    request.pause();

    verify(builder.target, times(1)).onLoadCleared(anyDrawableOrNull());
  }

  @Test
  public void ignoresOnSizeReadyIfNotWaitingForSize() {
    SingleRequest<List> request = builder.build();
    request.begin();
    request.onSizeReady(100, 100);
    request.onSizeReady(100, 100);

    verify(builder.engine, times(1))
        .load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            eq(100),
            eq(100),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            anyBoolean(),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor());
  }

  @Test
  public void engineLoadCancelledOnCancel() {
    Engine.LoadStatus loadStatus = mock(Engine.LoadStatus.class);

    when(builder.engine.load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            anyInt(),
            anyInt(),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor()))
        .thenReturn(loadStatus);

    SingleRequest<List> request = builder.build();
    request.begin();

    request.onSizeReady(100, 100);
    request.clear();

    verify(loadStatus).cancel();
  }

  @Test
  public void resourceIsRecycledOnClear() {
    SingleRequest<List> request = builder.build();

    request.onResourceReady(
        builder.resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);
    request.clear();

    verify(builder.engine).release(eq(builder.resource));
  }

  @Test
  public void placeholderDrawableIsSet() {
    Drawable expected = new ColorDrawable(Color.RED);

    MockTarget target = new MockTarget();

    SingleRequest<List> request =
        builder.setPlaceholderDrawable(expected).setTarget(target).build();
    request.begin();

    assertThat(target.currentPlaceholder).isEqualTo(expected);
  }

  @Test
  public void errorDrawableIsSetOnLoadFailed() {
    Drawable expected = new ColorDrawable(Color.RED);

    MockTarget target = new MockTarget();

    SingleRequest<List> request = builder.setErrorDrawable(expected).setTarget(target).build();

    request.onLoadFailed(new GlideException("test"));

    assertThat(target.currentPlaceholder).isEqualTo(expected);
  }

  @Test
  public void placeholderDrawableSetOnNullModelWithNoErrorDrawable() {
    Drawable placeholder = new ColorDrawable(Color.RED);

    MockTarget target = new MockTarget();

    SingleRequest<List> request =
        builder.setErrorDrawable(placeholder).setTarget(target).setModel(null).build();

    request.begin();

    assertThat(target.currentPlaceholder).isEqualTo(placeholder);
  }

  @Test
  public void errorDrawableSetOnNullModelWithErrorDrawable() {
    Drawable placeholder = new ColorDrawable(Color.RED);
    Drawable errorPlaceholder = new ColorDrawable(Color.GREEN);

    MockTarget target = new MockTarget();

    SingleRequest<List> request =
        builder
            .setPlaceholderDrawable(placeholder)
            .setErrorDrawable(errorPlaceholder)
            .setTarget(target)
            .setModel(null)
            .build();

    request.begin();

    assertThat(target.currentPlaceholder).isEqualTo(errorPlaceholder);
  }

  @Test
  public void fallbackDrawableSetOnNullModelWithErrorAndFallbackDrawables() {
    Drawable placeholder = new ColorDrawable(Color.RED);
    Drawable errorPlaceholder = new ColorDrawable(Color.GREEN);
    Drawable fallback = new ColorDrawable(Color.BLUE);

    MockTarget target = new MockTarget();
    SingleRequest<List> request =
        builder
            .setPlaceholderDrawable(placeholder)
            .setErrorDrawable(errorPlaceholder)
            .setFallbackDrawable(fallback)
            .setTarget(target)
            .setModel(null)
            .build();
    request.begin();

    assertThat(target.currentPlaceholder).isEqualTo(fallback);
  }

  @Test
  public void isNotRunningBeforeRunCalled() {
    assertFalse(builder.build().isRunning());
  }

  @Test
  public void isRunningAfterRunCalled() {
    Request request = builder.build();
    request.begin();
    assertTrue(request.isRunning());
  }

  @Test
  public void isNotRunningAfterComplete() {
    SingleRequest<List> request = builder.build();
    request.begin();
    request.onResourceReady(
        builder.resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);

    assertFalse(request.isRunning());
  }

  @Test
  public void isNotRunningAfterFailing() {
    SingleRequest<List> request = builder.build();
    request.begin();
    request.onLoadFailed(new GlideException("test"));

    assertFalse(request.isRunning());
  }

  @Test
  public void isNotRunningAfterClear() {
    SingleRequest<List> request = builder.build();
    request.begin();
    request.clear();

    assertFalse(request.isRunning());
  }

  @Test
  public void callsTargetOnResourceReadyIfNoRequestListener() {
    SingleRequest<List> request = builder.build();
    request.onResourceReady(
        builder.resource, DataSource.LOCAL, /* isLoadedFromAlternateCacheKey= */ false);

    verify(builder.target).onResourceReady(eq(builder.result), anyTransition());
  }

  @Test
  public void callsTargetOnResourceReadyIfAllRequestListenersReturnFalse() {
    SingleRequest<List> request =
        builder.addRequestListener(listener1).addRequestListener(listener2).build();

    when(listener1.onResourceReady(
            any(List.class), any(Number.class), eq(builder.target), isADataSource(), anyBoolean()))
        .thenReturn(false);
    when(listener2.onResourceReady(
            any(List.class), any(Number.class), eq(builder.target), isADataSource(), anyBoolean()))
        .thenReturn(false);
    request.onResourceReady(
        builder.resource, DataSource.LOCAL, /* isLoadedFromAlternateCacheKey= */ false);

    verify(builder.target).onResourceReady(eq(builder.result), anyTransition());
  }

  @Test
  public void doesNotCallTargetOnResourceReadyIfAnyRequestListenerReturnsTrue() {
    SingleRequest<List> request =
        builder.addRequestListener(listener1).addRequestListener(listener2).build();

    when(listener1.onResourceReady(
            any(List.class), any(Number.class), eq(builder.target), isADataSource(), anyBoolean()))
        .thenReturn(false);
    when(listener1.onResourceReady(
            any(List.class), any(Number.class), eq(builder.target), isADataSource(), anyBoolean()))
        .thenReturn(true);
    request.onResourceReady(
        builder.resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(builder.target, never()).onResourceReady(any(List.class), anyTransition());
  }

  @Test
  public void callsTargetOnExceptionIfNoRequestListener() {
    SingleRequest<List> request = builder.build();
    request.onLoadFailed(new GlideException("test"));

    verify(builder.target).onLoadFailed(eq(builder.errorDrawable));
  }

  @Test
  public void callsTargetOnExceptionIfAllRequestListenersReturnFalse() {
    SingleRequest<List> request =
        builder.addRequestListener(listener1).addRequestListener(listener2).build();

    when(listener1.onLoadFailed(
            isAGlideException(), any(Number.class), eq(builder.target), anyBoolean()))
        .thenReturn(false);
    when(listener2.onLoadFailed(
            isAGlideException(), any(Number.class), eq(builder.target), anyBoolean()))
        .thenReturn(false);
    request.onLoadFailed(new GlideException("test"));

    verify(builder.target).onLoadFailed(eq(builder.errorDrawable));
  }

  @Test
  public void doesNotCallTargetOnExceptionIfAnyRequestListenerReturnsTrue() {
    SingleRequest<List> request =
        builder.addRequestListener(listener1).addRequestListener(listener2).build();

    when(listener1.onLoadFailed(
            isAGlideException(), any(Number.class), eq(builder.target), anyBoolean()))
        .thenReturn(false);
    when(listener2.onLoadFailed(
            isAGlideException(), any(Number.class), eq(builder.target), anyBoolean()))
        .thenReturn(true);

    request.onLoadFailed(new GlideException("test"));

    verify(builder.target, never()).onLoadFailed(any(Drawable.class));
  }

  @Test
  public void requestListenerIsCalledWithResourceResult() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    boolean isLoadedFromAlternateCacheKey = true;
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, isLoadedFromAlternateCacheKey);

    verify(listener1)
        .onResourceReady(
            eq(builder.result), any(Number.class), isAListTarget(), isADataSource(), anyBoolean());
    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            isADataSource(),
            anyBoolean(),
            eq(isLoadedFromAlternateCacheKey));
  }

  @Test
  public void requestListenerIsCalledWithModel() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(
            any(List.class), eq(builder.model), isAListTarget(), isADataSource(), anyBoolean());
  }

  @Test
  public void requestListenerIsCalledWithTarget() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(
            any(List.class), any(Number.class), eq(builder.target), isADataSource(), anyBoolean());
  }

  @Test
  public void requestListenerIsCalledWithLoadedFromMemoryIfLoadCompletesSynchronously() {
    final SingleRequest<List> request = builder.addRequestListener(listener1).build();

    when(builder.engine.load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            anyInt(),
            anyInt(),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            anyBoolean(),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor()))
        .thenAnswer(
            new Answer<Object>() {
              @Override
              public Object answer(InvocationOnMock invocation) {
                request.onResourceReady(
                    builder.resource,
                    DataSource.MEMORY_CACHE,
                    /* isLoadedFromAlternateCacheKey= */ false);
                return null;
              }
            });

    request.begin();
    request.onSizeReady(100, 100);
    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            eq(DataSource.MEMORY_CACHE),
            anyBoolean());
  }

  @Test
  public void requestListenerIsCalledWithNotLoadedFromMemoryCacheIfLoadCompletesAsynchronously() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    request.onSizeReady(100, 100);
    request.onResourceReady(
        builder.resource, DataSource.LOCAL, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            eq(DataSource.LOCAL),
            anyBoolean());
  }

  @Test
  public void requestListenerIsCalledWithIsFirstResourceIfNoRequestCoordinator() {
    SingleRequest<List> request =
        builder.setRequestCoordinator(null).addRequestListener(listener1).build();
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(
            eq(builder.result), any(Number.class), isAListTarget(), isADataSource(), eq(true));
    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            isADataSource(),
            eq(true),
            eq(false));
  }

  @Test
  public void requestListenerIsCalledWithFirstImageIfRequestCoordinatorReturnsNoResourceSet() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    when(builder.requestCoordinator.isAnyResourceSet()).thenReturn(false);
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(
            eq(builder.result), any(Number.class), isAListTarget(), isADataSource(), eq(true));
    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            isADataSource(),
            eq(true),
            eq(false));
  }

  @Test
  public void requestListenerIsCalledWithNotIsFirstRequestIfRequestCoordinatorReturnsResourceSet() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    when(builder.requestCoordinator.isAnyResourceSet()).thenReturn(true);
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(
            eq(builder.result), any(Number.class), isAListTarget(), isADataSource(), eq(false));
    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            isADataSource(),
            eq(false),
            eq(false));
  }

  @Test
  public void onResourceReady_notifiesRequestCoordinator_beforeCallingRequestListeners() {
    AtomicBoolean isRequestCoordinatorVerified = new AtomicBoolean();
    SingleRequest<List> request =
        builder
            .setTarget(new DoNothingTarget())
            .addRequestListener(
                new RequestListener<>() {
                  @Override
                  public boolean onLoadFailed(
                      @Nullable GlideException e,
                      Object model,
                      @NonNull Target<List> target,
                      boolean isFirstResource) {
                    return false;
                  }

                  @Override
                  public boolean onResourceReady(
                      @NonNull List resource,
                      @NonNull Object model,
                      Target<List> target,
                      @NonNull DataSource dataSource,
                      boolean isFirstResource) {
                    verify(builder.requestCoordinator).onRequestSuccess(target.getRequest());
                    isRequestCoordinatorVerified.set(true);
                    return false;
                  }
                })
            .build();
    builder.target.setRequest(request);
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    assertThat(isRequestCoordinatorVerified.get()).isTrue();
  }

  @Test
  public void onLoadFailed_notifiesRequestCoordinator_beforeCallingRequestListeners() {
    AtomicBoolean isRequestCoordinatorVerified = new AtomicBoolean();
    SingleRequest<List> request =
        builder
            .setTarget(new DoNothingTarget())
            .addRequestListener(
                new RequestListener<>() {
                  @Override
                  public boolean onLoadFailed(
                      @Nullable GlideException e,
                      Object model,
                      @NonNull Target<List> target,
                      boolean isFirstResource) {
                    verify(builder.requestCoordinator).onRequestFailed(target.getRequest());
                    isRequestCoordinatorVerified.set(true);
                    return false;
                  }

                  @Override
                  public boolean onResourceReady(
                      @NonNull List resource,
                      @NonNull Object model,
                      Target<List> target,
                      @NonNull DataSource dataSource,
                      boolean isFirstResource) {
                    return false;
                  }
                })
            .build();
    builder.target.setRequest(request);
    request.onLoadFailed(new GlideException("test"));

    assertThat(isRequestCoordinatorVerified.get()).isTrue();
  }

  // We don't need to clear a resource since we're not using it to being with.
  private static final class DoNothingTarget extends CustomTarget<List> {
    @Override
    public void onResourceReady(
        @NonNull List resource, @Nullable Transition<? super List> transition) {}

    @Override
    public void onLoadCleared(@Nullable Drawable placeholder) {}
  }

  @Test
  public void
      requestListenerIsCalledWithNotIsFirstRequestIfRequestCoordinatorParentReturnsResourceSet() {
    SingleRequest<List> request = builder.addRequestListener(listener1).build();
    RequestCoordinator rootRequestCoordinator = mock(RequestCoordinator.class);
    when(rootRequestCoordinator.isAnyResourceSet()).thenReturn(true);
    when(builder.requestCoordinator.isAnyResourceSet()).thenReturn(false);
    when(builder.requestCoordinator.getRoot()).thenReturn(rootRequestCoordinator);
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ true);

    verify(listener1)
        .onResourceReady(
            eq(builder.result), any(Number.class), isAListTarget(), isADataSource(), eq(false));
    verify(listener1)
        .onResourceReady(
            eq(builder.result),
            any(Number.class),
            isAListTarget(),
            isADataSource(),
            eq(false),
            eq(true));
  }

  @Test
  public void targetIsCalledWithAnimationFromFactory() {
    SingleRequest<List> request = builder.build();
    Transition<List> transition = mockTransition();
    when(builder.transitionFactory.build(any(DataSource.class), anyBoolean()))
        .thenReturn(transition);
    request.onResourceReady(
        builder.resource, DataSource.DATA_DISK_CACHE, /* isLoadedFromAlternateCacheKey= */ false);

    verify(builder.target).onResourceReady(eq(builder.result), eq(transition));
  }

  @Test
  public void callsGetSizeIfOverrideWidthIsLessThanZero() {
    SingleRequest<List> request = builder.setOverrideWidth(-1).setOverrideHeight(100).build();
    request.begin();

    verify(builder.target).getSize(any(SizeReadyCallback.class));
  }

  @Test
  public void callsGetSizeIfOverrideHeightIsLessThanZero() {
    SingleRequest<List> request = builder.setOverrideWidth(100).setOverrideHeight(-1).build();
    request.begin();

    verify(builder.target).getSize(any(SizeReadyCallback.class));
  }

  @Test
  public void doesNotCallGetSizeIfOverrideWidthAndHeightAreSet() {
    SingleRequest<List> request = builder.setOverrideWidth(100).setOverrideHeight(100).build();
    request.begin();

    verify(builder.target, never()).getSize(any(SizeReadyCallback.class));
  }

  @Test
  public void callsEngineWithOverrideWidthAndHeightIfSet() {
    SingleRequest<List> request = builder.setOverrideWidth(1).setOverrideHeight(2).build();
    request.begin();

    verify(builder.engine)
        .load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            anyInt(),
            anyInt(),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            anyBoolean(),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor());
  }

  @Test
  public void doesNotSetErrorDrawableIfRequestCoordinatorDoesntAllowIt() {
    SingleRequest<List> request = builder.setErrorDrawable(new ColorDrawable(Color.RED)).build();
    when(builder.requestCoordinator.canNotifyStatusChanged(any(Request.class))).thenReturn(false);
    request.onLoadFailed(new GlideException("test"));

    verify(builder.target, never()).onLoadFailed(any(Drawable.class));
  }

  @Test
  public void canReRunClearedRequests() {
    doAnswer(new CallSizeReady(100, 100))
        .when(builder.target)
        .getSize(any(SizeReadyCallback.class));

    when(builder.engine.load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            eq(100),
            eq(100),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            anyBoolean(),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor()))
        .thenAnswer(new CallResourceCallback(builder.resource));
    SingleRequest<List> request = builder.build();

    request.begin();
    request.clear();
    request.begin();

    verify(builder.target, times(2)).onResourceReady(eq(builder.result), anyTransition());
  }

  @Test
  public void resourceOnlyReceivesOneGetOnResourceReady() {
    SingleRequest<List> request = builder.build();
    request.onResourceReady(
        builder.resource, DataSource.LOCAL, /* isLoadedFromAlternateCacheKey= */ false);

    verify(builder.resource, times(1)).get();
  }

  @Test
  public void doesNotStartALoadIfOnSizeReadyIsCalledAfterClear() {
    SingleRequest<List> request = builder.build();
    request.clear();
    request.onSizeReady(100, 100);

    verify(builder.engine, never())
        .load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            anyInt(),
            anyInt(),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            anyBoolean(),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor());
  }

  @Test
  public void callsSourceUnlimitedExecutorEngineIfOptionsIsSet() {
    doAnswer(new CallSizeReady(100, 100))
        .when(builder.target)
        .getSize(any(SizeReadyCallback.class));

    SingleRequest<List> request = builder.setUseUnlimitedSourceGeneratorsPool(true).build();
    request.begin();

    verify(builder.engine)
        .load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            anyInt(),
            anyInt(),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            eq(true),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor());
  }

  @Test
  public void callsSourceExecutorEngineIfOptionsIsSet() {
    doAnswer(new CallSizeReady(100, 100))
        .when(builder.target)
        .getSize(any(SizeReadyCallback.class));

    SingleRequest<List> request = builder.setUseUnlimitedSourceGeneratorsPool(false).build();
    request.begin();

    verify(builder.engine)
        .load(
            eq(builder.glideContext),
            eq(builder.model),
            eq(builder.signature),
            anyInt(),
            anyInt(),
            eq(Object.class),
            eq(List.class),
            any(Priority.class),
            any(DiskCacheStrategy.class),
            eq(builder.transformations),
            anyBoolean(),
            anyBoolean(),
            any(Options.class),
            anyBoolean(),
            eq(false),
            /* useAnimationPool= */ anyBoolean(),
            anyBoolean(),
            any(ResourceCallback.class),
            anyExecutor());
  }

  @Test
  public void isEquivalentTo() {
    EquivalenceTester<SingleRequestBuilder> tester =
        EquivalenceTester.of(
            new Equivalence<SingleRequestBuilder>() {
              @Override
              protected boolean doEquivalent(
                  @NonNull SingleRequestBuilder a, @NonNull SingleRequestBuilder b) {
                return a.build().isEquivalentTo(b.build()) && b.build().isEquivalentTo(a.build());
              }

              @Override
              protected int doHash(@NonNull SingleRequestBuilder listSingleRequest) {
                return 0;
              }
            });
    tester
        .addEquivalenceGroup(
            // Non-null request listeners are treated as equivalent, even if they're not equal.
            new SingleRequestBuilder().addRequestListener(listener1),
            new SingleRequestBuilder().addRequestListener(listener2))
        .addEquivalenceGroup(
            new SingleRequestBuilder().setOverrideHeight(500),
            new SingleRequestBuilder().setOverrideHeight(500))
        .addEquivalenceGroup(
            new SingleRequestBuilder().setOverrideWidth(500),
            new SingleRequestBuilder().setOverrideWidth(500))
        .addEquivalenceGroup(
            new SingleRequestBuilder().setModel(12345), new SingleRequestBuilder().setModel(12345))
        .addEquivalenceGroup(
            new SingleRequestBuilder().setModel(null), new SingleRequestBuilder().setModel(null))
        .addEquivalenceGroup(
            new SingleRequestBuilder().setPriority(Priority.LOW),
            new SingleRequestBuilder().setPriority(Priority.LOW))
        .test();
  }

  static final class SingleRequestBuilder {
    private Engine engine = mock(Engine.class);
    private Number model = 123456;

    @SuppressWarnings("unchecked")
    private Target<List> target = mock(Target.class);

    private Resource<List> resource = mockResource();
    private RequestCoordinator requestCoordinator = mock(RequestCoordinator.class);
    private Drawable placeholderDrawable = null;
    private Drawable errorDrawable = null;
    private Drawable fallbackDrawable = null;

    private List<RequestListener<List>> requestListeners = new ArrayList<>();

    @SuppressWarnings("unchecked")
    private final TransitionFactory<List> transitionFactory = mock(TransitionFactory.class);

    private int overrideWidth = -1;
    private int overrideHeight = -1;
    private List<?> result = new ArrayList<>();
    private GlideContext glideContext =
        newGlideContext(
            GlideExperimentsTestUtil.empty(ApplicationProvider.getApplicationContext()));
    private final Key signature = new ObjectKey(12345);
    private Priority priority = Priority.HIGH;
    private boolean useUnlimitedSourceGeneratorsPool = false;
    private final Class<List> transcodeClass = List.class;
    private final Map<Class<?>, Transformation<?>> transformations = new HashMap<>();

    SingleRequestBuilder() {
      when(requestCoordinator.getRoot()).thenReturn(requestCoordinator);
      when(requestCoordinator.canSetImage(any(Request.class))).thenReturn(true);
      when(requestCoordinator.canNotifyCleared(any(Request.class))).thenReturn(true);
      when(requestCoordinator.canNotifyStatusChanged(any(Request.class))).thenReturn(true);
      when(resource.get()).thenReturn(result);
    }

    SingleRequestBuilder setEngine(Engine engine) {
      this.engine = engine;
      return this;
    }

    SingleRequestBuilder setModel(Number model) {
      this.model = model;
      return this;
    }

    SingleRequestBuilder setTarget(Target<List> target) {
      this.target = target;
      return this;
    }

    SingleRequestBuilder setResource(Resource<List> resource) {
      this.resource = resource;
      return this;
    }

    SingleRequestBuilder setRequestCoordinator(RequestCoordinator requestCoordinator) {
      this.requestCoordinator = requestCoordinator;
      return this;
    }

    SingleRequestBuilder setPlaceholderDrawable(Drawable placeholderDrawable) {
      this.placeholderDrawable = placeholderDrawable;
      return this;
    }

    SingleRequestBuilder setErrorDrawable(Drawable errorDrawable) {
      this.errorDrawable = errorDrawable;
      return this;
    }

    SingleRequestBuilder setFallbackDrawable(Drawable fallbackDrawable) {
      this.fallbackDrawable = fallbackDrawable;
      return this;
    }

    SingleRequestBuilder addRequestListener(RequestListener<List> requestListener) {
      this.requestListeners.add(requestListener);
      return this;
    }

    SingleRequestBuilder setOverrideWidth(int overrideWidth) {
      this.overrideWidth = overrideWidth;
      return this;
    }

    SingleRequestBuilder setOverrideHeight(int overrideHeight) {
      this.overrideHeight = overrideHeight;
      return this;
    }

    SingleRequestBuilder setResult(List<?> result) {
      this.result = result;
      return this;
    }

    SingleRequestBuilder setPriority(Priority priority) {
      this.priority = priority;
      return this;
    }

    SingleRequestBuilder setUseUnlimitedSourceGeneratorsPool(
        boolean useUnlimitedSourceGeneratorsPool) {
      this.useUnlimitedSourceGeneratorsPool = useUnlimitedSourceGeneratorsPool;
      return this;
    }

    SingleRequestBuilder setExperiments(GlideExperiments experiments) {
      this.glideContext = newGlideContext(experiments);
      return this;
    }

    private GlideContext newGlideContext(GlideExperiments experiments) {
      return new GlideContext(
          /* context= */ ApplicationProvider.getApplicationContext(),
          /* arrayPool= */ new LruArrayPool(),
          /* registry= */ Registry::new,
          /* imageViewTargetFactory= */ new ImageViewTargetFactory(),
          /* defaultRequestOptionsFactory= */ RequestOptions::new,
          /* defaultTransitionOptions= */ Collections.emptyMap(),
          /* defaultRequestListeners= */ Collections.emptyList(),
          /* engine= */ engine,
          /* experiments= */ experiments,
          /* logLevel= */ Log.DEBUG);
    }

    SingleRequest<List> build() {
      RequestOptions requestOptions =
          new RequestOptions()
              .error(errorDrawable)
              .placeholder(placeholderDrawable)
              .fallback(fallbackDrawable)
              .override(overrideWidth, overrideHeight)
              .priority(priority)
              .signature(signature)
              .useUnlimitedSourceGeneratorsPool(useUnlimitedSourceGeneratorsPool);
      return SingleRequest.obtain(
          /* context= */ glideContext,
          /* glideContext= */ glideContext,
          /* requestLock= */ new Object(),
          model,
          transcodeClass,
          requestOptions,
          overrideWidth,
          overrideHeight,
          priority,
          target,
          /* targetListener= */ null,
          requestListeners,
          requestCoordinator,
          engine,
          transitionFactory,
          Executors.directExecutor());
    }
  }

  private static Drawable anyDrawableOrNull() {
    return any();
  }

  // TODO do we want to move these to Util?
  @SuppressWarnings("unchecked")
  private static <T> Transition<T> mockTransition() {
    return mock(Transition.class);
  }

  @SuppressWarnings("unchecked")
  private static Target<List> isAListTarget() {
    return isA(Target.class);
  }

  private static GlideException isAGlideException() {
    return isA(GlideException.class);
  }

  private static <T> Transition<T> anyTransition() {
    return any();
  }

  private static Executor anyExecutor() {
    return any(Executor.class);
  }

  private static class CallResourceCallback implements Answer {

    private final Resource resource;

    CallResourceCallback(Resource resource) {
      this.resource = resource;
    }

    @Override
    public Object answer(InvocationOnMock invocationOnMock) throws Throwable {
      ResourceCallback cb =
          (ResourceCallback)
              invocationOnMock.getArguments()[invocationOnMock.getArguments().length - 2];
      cb.onResourceReady(resource, DataSource.REMOTE, /* isLoadedFromAlternateCacheKey= */ false);
      return null;
    }
  }

  private static class CallSizeReady implements Answer {

    private final int width;
    private final int height;

    CallSizeReady(int width, int height) {
      this.width = width;
      this.height = height;
    }

    @Override
    public Object answer(InvocationOnMock invocationOnMock) throws Throwable {
      SizeReadyCallback cb = (SizeReadyCallback) invocationOnMock.getArguments()[0];
      cb.onSizeReady(width, height);
      return null;
    }
  }

  private static class MockTarget implements Target<List> {

    private Drawable currentPlaceholder;

    @Override
    public void onLoadCleared(@Nullable Drawable placeholder) {
      currentPlaceholder = placeholder;
    }

    @Override
    public void onLoadStarted(@Nullable Drawable placeholder) {
      currentPlaceholder = placeholder;
    }

    @Override
    public void onLoadFailed(@Nullable Drawable errorDrawable) {
      currentPlaceholder = errorDrawable;
    }

    @Override
    public void onResourceReady(
        @NonNull List resource, @Nullable Transition<? super List> transition) {
      currentPlaceholder = null;
    }

    @Override
    public void getSize(@NonNull SizeReadyCallback cb) {}

    @Override
    public void removeCallback(@NonNull SizeReadyCallback cb) {
      // Do nothing.
    }

    @Override
    public void setRequest(@Nullable Request request) {}

    @Nullable
    @Override
    public Request getRequest() {
      return null;
    }

    @Override
    public void onStart() {}

    @Override
    public void onStop() {}

    @Override
    public void onDestroy() {}
  }
}
