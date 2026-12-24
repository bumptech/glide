package com.bumptech.glide;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build.VERSION_CODES;
import android.os.Process;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.tests.TearDownGlide;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/** Integration tests for Glide Experiments. */
@RunWith(RobolectricTestParameterInjector.class)
@Config(sdk = ROBOLECTRIC_SDK)
public final class GlideExperimentsTest {

  @Rule public TearDownGlide tearDownGlide = new TearDownGlide();

  private Context context;
  private static final int INITIAL_CACHE_SIZE = 1000;
  private static final int INITIAL_POOL_SIZE = 1000;
  private static final int INITIAL_ARRAY_POOL_SIZE = 1000;
  private static final int DISPLAY_WIDTH_DP = 400;
  private static final String DISPLAY_QUALIFIERS = "w400dp-h600dp-mdpi";
  private MemoryCache memoryCache;
  private BitmapPool bitmapPool;
  private LruArrayPool arrayPool;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    memoryCache = new LruResourceCache(INITIAL_CACHE_SIZE);
    bitmapPool = new LruBitmapPool(INITIAL_POOL_SIZE);
    arrayPool = new LruArrayPool(INITIAL_ARRAY_POOL_SIZE);
  }

  private Glide createGlide(
      boolean enableTrimMemoryOnUiHidden, @Nullable MemoryCategory memoryCategoryInBackground) {
    return new GlideBuilder()
        .setBitmapPool(bitmapPool)
        .setMemoryCache(memoryCache)
        .setMemoryCategoryInBackground(memoryCategoryInBackground)
        .experimentalSetEnableTrimMemoryOnUiHidden(enableTrimMemoryOnUiHidden)
        .build(context, Collections.emptyList(), /* annotationGeneratedGlideModule= */ null);
  }

  @Test
  public void trimMemoryOnUiHidden_experimentEnabled_setsMemoryCategory() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ true, MemoryCategory.ZERO);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);

    assertThat(memoryCache.getMaxSize()).isEqualTo(0);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0);
  }

  @Test
  public void trimMemoryOnUiHidden_experimentDisabled_doesNotSetMemoryCategory() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ false, MemoryCategory.ZERO);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);

    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryBackground_experimentDisabled_setsMemoryCategory() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ false, MemoryCategory.ZERO);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);

    assertThat(memoryCache.getMaxSize()).isEqualTo(0);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0);
  }

  @Test
  public void trimMemoryBackground_experimentEnabled_setsMemoryCategory() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ true, MemoryCategory.ZERO);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);

    assertThat(memoryCache.getMaxSize()).isEqualTo(0);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0);
  }

  @Test
  public void trimMemoryRunningCritical_experimentEnabled_doesNotChangeMultiplier() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ true, MemoryCategory.ZERO);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);

    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryOnUiHidden_withoutMemoryCategory_doesNotChangeMultiplier() {
    Glide glide =
        createGlide(/* enableTrimMemoryOnUiHidden= */ true, /* memoryCategoryInBackground= */ null);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);

    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryOnUiHidden_foregroundRestoresMemoryCategory() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ true, MemoryCategory.LOW);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    assertThat(memoryCache.getMaxSize())
        .isEqualTo(Math.round(INITIAL_CACHE_SIZE * MemoryCategory.LOW.getMultiplier()));
    assertThat(bitmapPool.getMaxSize())
        .isEqualTo(Math.round(INITIAL_POOL_SIZE * MemoryCategory.LOW.getMultiplier()));

    glide.setMemoryCategoryWhenInForeground();
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemory_withoutRefillFix_refillsBitmapPoolWithEvictedBitmap(
      @TestParameter EvictingTrimLevel trimLevel) {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ false);
    Bitmap evictedBitmap = putBitmapInMemoryCache();

    glide.trimMemory(trimLevel.level);

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);

    // The evicted resource is recycled into the pool in a later main thread message.
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) evictedBitmap.getAllocationByteCount());
    assertThat(evictedBitmap.isRecycled()).isFalse();
  }

  @Test
  public void trimMemory_withRefillFix_keepsBitmapPoolEmpty(
      @TestParameter EvictingTrimLevel trimLevel) {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    Bitmap evictedBitmap = putBitmapInMemoryCache();

    glide.trimMemory(trimLevel.level);
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
    assertThat(evictedBitmap.isRecycled()).isTrue();
  }

  @Test
  public void clearMemory_withoutRefillFix_refillsBitmapPoolWithEvictedBitmap() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ false);
    Bitmap evictedBitmap = putBitmapInMemoryCache();

    glide.clearMemory();
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) evictedBitmap.getAllocationByteCount());
    assertThat(evictedBitmap.isRecycled()).isFalse();
  }

  @Test
  public void clearMemory_withRefillFix_keepsBitmapPoolEmpty() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    Bitmap evictedBitmap = putBitmapInMemoryCache();

    glide.clearMemory();
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
    assertThat(evictedBitmap.isRecycled()).isTrue();
  }

  @Test
  public void trimMemory_runningCritical_withRefillFix_trimsBitmapPoolToHalfAfterRecycles() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    Bitmap pooledBitmap = Bitmap.createBitmap(10, 5, Bitmap.Config.ARGB_8888);
    bitmapPool.put(pooledBitmap);
    // Larger than half of the cache, so trimming the cache to half of its maximum size evicts it.
    Bitmap evictedBitmap = putBitmapInMemoryCache("evicted", /* width= */ 15, /* height= */ 10);

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
    ShadowLooper.idleMainLooper();

    // The second trim halves the pool rather than clearing it. LruBitmapPool evicts the size it
    // received most recently first, so only the evicted Bitmap is removed.
    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) pooledBitmap.getAllocationByteCount());
    assertThat(pooledBitmap.isRecycled()).isFalse();
    assertThat(evictedBitmap.isRecycled()).isTrue();
  }

  @Test
  public void trimMemory_runningModerate_withRefillFix_keepsPooledBitmaps() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    Bitmap pooledBitmap = Bitmap.createBitmap(15, 15, Bitmap.Config.ARGB_8888);
    bitmapPool.put(pooledBitmap);

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE);
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) pooledBitmap.getAllocationByteCount());
    assertThat(pooledBitmap.isRecycled()).isFalse();
  }

  @Test
  public void onTrimMemory_uiHiddenWithBackgroundCategory_withRefillFix_keepsBitmapPoolEmpty() {
    Glide glide =
        newBuilderWithRefillFix(/* isEnabled= */ true)
            .setMemoryCategoryInBackground(MemoryCategory.LOW)
            .experimentalSetEnableTrimMemoryOnUiHidden(true)
            .build(context, Collections.emptyList(), /* annotationGeneratedGlideModule= */ null);
    glide.setMemoryCategory(MemoryCategory.HIGH);
    // Oldest first. Trimming to half of the HIGH cache size evicts the first Bitmap. Switching to
    // the LOW background category then evicts the second one, which fits in the LOW pool.
    putBitmapInMemoryCache("first", /* width= */ 15, /* height= */ 10);
    Bitmap evictedByCategory = putBitmapInMemoryCache("second", /* width= */ 15, /* height= */ 5);
    Bitmap kept = putBitmapInMemoryCache("third", /* width= */ 15, /* height= */ 5);

    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo((long) kept.getAllocationByteCount());
    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
    assertThat(evictedByCategory.isRecycled()).isTrue();
  }

  @Test
  public void trimMemory_withoutRefillFix_refillsArrayPoolWithArrayFromEvictedResource() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ false);
    byte[] array = new byte[100];
    memoryCache.put(new ObjectKey("gif"), new ArrayReturningResource(arrayPool, array));

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
    ShadowLooper.idleMainLooper();

    assertThat(arrayPool.getExact(array.length, byte[].class)).isSameInstanceAs(array);
  }

  @Test
  public void trimMemory_withRefillFix_clearsArrayFromEvictedResourceFromArrayPool() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    byte[] array = new byte[100];
    memoryCache.put(new ObjectKey("gif"), new ArrayReturningResource(arrayPool, array));

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
    ShadowLooper.idleMainLooper();

    assertThat(arrayPool.getExact(array.length, byte[].class)).isNotSameInstanceAs(array);
  }

  @Test
  public void consecutiveTrims_withRefillFix_coalesceAtStrongestLevel() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    Bitmap evictedBitmap = putBitmapInMemoryCache();
    byte[] array = new byte[100];
    memoryCache.put(new ObjectKey("gif"), new ArrayReturningResource(arrayPool, array));

    // A weaker trim followed by clearMemory() must clear both pools; a subsequent weaker trim
    // before the looper runs must not downgrade the pending clear.
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE);
    glide.clearMemory();
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE);
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
    assertThat(evictedBitmap.isRecycled()).isTrue();
    assertThat(arrayPool.getExact(array.length, byte[].class)).isNotSameInstanceAs(array);
  }

  @Test
  public void tearDown_withPendingRefillFixTrim_cancelsPendingTrim() {
    Glide.init(context, newBuilderWithRefillFix(/* isEnabled= */ true));
    Glide glide = Glide.get(context);
    Bitmap evictedBitmap = putBitmapInMemoryCache();

    glide.clearMemory();
    Glide.tearDown();
    ShadowLooper.idleMainLooper();

    // The evicted bitmap was recycled into the pool, and the cancelled follow-up trim did not run.
    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) evictedBitmap.getAllocationByteCount());
    assertThat(evictedBitmap.isRecycled()).isFalse();
  }

  @Test
  public void enableBitmapPoolRefillAfterTrimFix_disabledByDefault() {
    Glide.tearDown();
    Glide.init(context, new GlideBuilder());

    assertThat(
            Glide.get(context)
                .getGlideContext()
                .getExperiments()
                .isEnabled(GlideBuilder.EnableBitmapPoolRefillAfterTrimFix.class))
        .isFalse();
  }

  @Test
  public void trimMemory_thenPublicSetMemoryCategoryLow_withRefillFix_keepsBitmapPoolEmpty() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    glide.setMemoryCategory(MemoryCategory.HIGH);
    // Oldest first. Trimming to half of the HIGH cache size evicts the first Bitmap. Calling public
    // setMemoryCategory(LOW) then evicts the second Bitmap, which fits in the LOW pool.
    putBitmapInMemoryCache("first", /* width= */ 15, /* height= */ 10);
    Bitmap evictedByCategory = putBitmapInMemoryCache("second", /* width= */ 15, /* height= */ 5);
    Bitmap kept = putBitmapInMemoryCache("third", /* width= */ 15, /* height= */ 5);

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    glide.setMemoryCategory(MemoryCategory.LOW);
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo((long) kept.getAllocationByteCount());
    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
    assertThat(evictedByCategory.isRecycled()).isTrue();
  }

  @Test
  public void clearMemory_thenLaterRunningModerateTrim_withRefillFix_keepsRepopulatedPools() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    putBitmapInMemoryCache();
    glide.clearMemory();
    ShadowLooper.idleMainLooper();

    Bitmap repopulatedBitmap = Bitmap.createBitmap(15, 15, Bitmap.Config.ARGB_8888);
    bitmapPool.put(repopulatedBitmap);
    byte[] repopulatedArray = new byte[100];
    arrayPool.put(repopulatedArray);

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE);
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize())
        .isEqualTo((long) repopulatedBitmap.getAllocationByteCount());
    assertThat(repopulatedBitmap.isRecycled()).isFalse();
    assertThat(arrayPool.getExact(repopulatedArray.length, byte[].class))
        .isSameInstanceAs(repopulatedArray);
  }

  @Test
  public void tearDown_fromBackgroundThreadWithPendingRefillFixTrim_cancelsPendingTrim()
      throws Exception {
    Glide.init(context, newBuilderWithRefillFix(/* isEnabled= */ true));
    Glide glide = Glide.get(context);
    Bitmap evictedBitmap = putBitmapInMemoryCache();

    glide.clearMemory();
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      executor.submit(Glide::tearDown).get();
    } finally {
      executor.shutdown();
    }
    ShadowLooper.idleMainLooper();

    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) evictedBitmap.getAllocationByteCount());
    assertThat(evictedBitmap.isRecycled()).isFalse();
  }

  @Test
  public void respectExifOrientationInImageDecoder_experimentEnabled_isRecorded() {
    Glide.tearDown();
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    GlideBuilder builder =
        new GlideBuilder()
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setAnimationExecutor(executor)
            .setRespectExifOrientationInImageDecoder(true);
    Glide.init(context, builder);

    assertThat(
            Glide.get(context)
                .getGlideContext()
                .getExperiments()
                .isEnabled(GlideBuilder.RespectExifOrientationInImageDecoder.class))
        .isTrue();
  }

  @Test
  public void useBitmapFactoryForInputStreamsWithImageDecoder_experimentEnabled_isRecorded() {
    Glide.tearDown();
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    GlideBuilder builder =
        new GlideBuilder()
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setAnimationExecutor(executor)
            .setUseBitmapFactoryForInputStreamsWithImageDecoder(true);
    Glide.init(context, builder);

    assertThat(
            Glide.get(context)
                .getGlideContext()
                .getExperiments()
                .isEnabled(GlideBuilder.UseBitmapFactoryForInputStreamsWithImageDecoder.class))
        .isTrue();
  }

  @Test
  public void enableThumbnailClearAfterPauseFix_disabledByDefault() {
    Glide.tearDown();
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    GlideBuilder builder =
        new GlideBuilder()
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setAnimationExecutor(executor);
    Glide.init(context, builder);

    assertThat(
            Glide.get(context)
                .getGlideContext()
                .getExperiments()
                .isEnabled(GlideBuilder.EnableThumbnailClearAfterPauseFix.class))
        .isFalse();
  }

  @Test
  public void enableThumbnailClearAfterPauseFix_isRecorded(@TestParameter boolean isEnabled) {
    Glide.tearDown();
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    GlideBuilder builder =
        new GlideBuilder()
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setAnimationExecutor(executor)
            .experimentalSetEnableThumbnailClearAfterPauseFix(true)
            .experimentalSetEnableThumbnailClearAfterPauseFix(isEnabled);
    Glide.init(context, builder);

    assertThat(
            Glide.get(context)
                .getGlideContext()
                .getExperiments()
                .isEnabled(GlideBuilder.EnableThumbnailClearAfterPauseFix.class))
        .isEqualTo(isEnabled);
  }

  @Test
  public void releaseEngineJobLockBeforeCallbacks_reflectsLastSetValue(
      @TestParameter boolean isEnabled) {
    Glide.tearDown();
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    GlideBuilder builder =
        new GlideBuilder()
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setAnimationExecutor(executor)
            .experimentalSetReleaseEngineJobLockBeforeCallbacks(true)
            .experimentalSetReleaseEngineJobLockBeforeCallbacks(isEnabled);
    Glide.init(context, builder);

    assertThat(
            Glide.get(context)
                .getGlideContext()
                .getExperiments()
                .isEnabled(GlideBuilder.ReleaseEngineJobLockBeforeCallbacks.class))
        .isEqualTo(isEnabled);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_activityStopped_trimsOnlyWhenEnabled(
      @TestParameter boolean isEnabled) {
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(isEnabled));
    seedCachesWithBitmap();
    assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
    assertThat(((LruBitmapPool) bitmapPool).getCurrentSize()).isGreaterThan(0L);
    ActivityController<Activity> controller =
        Robolectric.buildActivity(Activity.class).create().start();

    controller.stop();
    ShadowLooper.idleMainLooper();

    if (isEnabled) {
      assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
      assertThat(((LruBitmapPool) bitmapPool).getCurrentSize()).isEqualTo(0L);
      assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
      assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
    } else {
      assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
      assertThat(((LruBitmapPool) bitmapPool).getCurrentSize()).isGreaterThan(0L);
      assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
      assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
    }
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_configurationChange_doesNotTrimOnStop() {
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    seedCachesWithBitmap();
    ActivityController<ConfigChangingActivity> controller =
        Robolectric.buildActivity(ConfigChangingActivity.class).create().start();

    controller.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
    assertThat(((LruBitmapPool) bitmapPool).getCurrentSize()).isGreaterThan(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_multipleActivities_trimsOnlyAfterLastActivityStops() {
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    seedCachesWithBitmap();
    ActivityController<Activity> first = Robolectric.buildActivity(Activity.class).create().start();
    ActivityController<Activity> second =
        Robolectric.buildActivity(Activity.class).create().start();

    first.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);

    second.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_lazyInitAfterActivityStarted_trimsWhenActivityStops() {
    ActivityController<Activity> controller =
        Robolectric.buildActivity(Activity.class).create().start().resume();
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    seedCachesWithBitmap();

    controller.pause().stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
  }

  @Test
  public void
      trimMemoryWithoutOsUiHidden_lazyInitAfterActivityStartedThenNavigate_doesNotTrimOnFirstStop() {
    ActivityController<Activity> first =
        Robolectric.buildActivity(Activity.class).create().start().resume();
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    seedCachesWithBitmap();

    ActivityController<Activity> second =
        Robolectric.buildActivity(Activity.class).create().start().resume();
    first.pause().stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);

    second.pause().stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
  }

  @Test
  public void
      trimMemoryWithoutOsUiHidden_coldStartForegroundService_startsTrimmedAndRestoresOnStart() {
    ActivityManager activityManager =
        (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    ActivityManager.RunningAppProcessInfo processInfo = new ActivityManager.RunningAppProcessInfo();
    processInfo.pid = Process.myPid();
    processInfo.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE;
    Shadows.shadowOf(activityManager).setProcesses(ImmutableList.of(processInfo));

    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));

    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);

    Robolectric.buildActivity(Activity.class).create().start();

    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_backgroundThreadColdStartFgs_setsBackgroundCategory()
      throws Exception {
    ActivityManager activityManager =
        (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    ActivityManager.RunningAppProcessInfo processInfo = new ActivityManager.RunningAppProcessInfo();
    processInfo.pid = Process.myPid();
    processInfo.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE;
    Shadows.shadowOf(activityManager).setProcesses(ImmutableList.of(processInfo));
    GlideBuilder builder = newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      executor.submit(() -> Glide.init(context, builder)).get();
    } finally {
      executor.shutdown();
    }
    ShadowLooper.idleMainLooper();

    assertThat(Glide.isInitialized()).isTrue();
    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
  }

  @Test
  public void
      trimMemoryWithoutOsUiHidden_backgroundThreadColdStartFgsThenActivityStarts_cancelsInitialTrim()
          throws Exception {
    ActivityManager activityManager =
        (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    ActivityManager.RunningAppProcessInfo processInfo = new ActivityManager.RunningAppProcessInfo();
    processInfo.pid = Process.myPid();
    processInfo.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE;
    Shadows.shadowOf(activityManager).setProcesses(ImmutableList.of(processInfo));
    GlideBuilder builder = newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      executor.submit(() -> Glide.init(context, builder)).get();
    } finally {
      executor.shutdown();
    }
    Robolectric.buildActivity(Activity.class).create().start();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_immediateActivityTransition_doesNotTrimCaches() {
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    seedCachesWithBitmap();
    ActivityController<Activity> first = Robolectric.buildActivity(Activity.class).create().start();

    first.stop();
    Robolectric.buildActivity(Activity.class).create().start();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
    assertThat(((LruBitmapPool) bitmapPool).getCurrentSize()).isGreaterThan(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void
      trimMemoryWithoutOsUiHidden_lazyInitWithStartedFragmentActivity_doesNotTrimUntilFragmentActivityStops() {
    ActivityController<FragmentActivity> startedFragmentActivity =
        Robolectric.buildActivity(FragmentActivity.class).create().start();
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    Glide.with(startedFragmentActivity.get());
    seedCachesWithBitmap();
    ActivityController<Activity> transientActivity =
        Robolectric.buildActivity(Activity.class).create().start();

    transientActivity.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isGreaterThan(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);

    startedFragmentActivity.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_fragmentBoundViaGlideWith_trimsWhenHostActivityStops() {
    ActivityController<FragmentActivity> hostActivity =
        Robolectric.buildActivity(FragmentActivity.class).create().start();
    Fragment fragment = new Fragment();
    hostActivity
        .get()
        .getSupportFragmentManager()
        .beginTransaction()
        .add(fragment, "tag")
        .commitNow();
    Glide.init(context, newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true));
    Glide.with(fragment);
    seedCachesWithBitmap();

    hostActivity.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(((LruBitmapPool) bitmapPool).getCurrentSize()).isEqualTo(0L);
    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_withoutBackgroundMemoryCategory_trimsCachesOnUiHidden() {
    GlideBuilder builder =
        newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true)
            .setMemoryCategoryInBackground(/* memoryCategory= */ null);
    Glide.init(context, builder);
    seedCachesWithBitmap();
    long seededCacheSize = memoryCache.getCurrentSize();
    assertThat(seededCacheSize).isGreaterThan(INITIAL_CACHE_SIZE / 2L);
    ActivityController<Activity> controller =
        Robolectric.buildActivity(Activity.class).create().start();

    controller.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isAtMost(INITIAL_CACHE_SIZE / 2L);
    assertThat(memoryCache.getCurrentSize()).isLessThan(seededCacheSize);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_withoutRefillFix_refillsBitmapPoolWithEvictedBitmap() {
    Glide.init(
        context, newTrimMemoryWithoutOsUiHiddenBuilderWithoutCategory(/* isFixEnabled= */ false));
    Bitmap evictedBitmap = putBitmapInMemoryCache();
    bitmapPool.put(Bitmap.createBitmap(15, 15, Bitmap.Config.ARGB_8888));
    ActivityController<Activity> controller =
        Robolectric.buildActivity(Activity.class).create().start();

    controller.stop();
    ShadowLooper.idleMainLooper();

    // The UI hidden trim clears the pool, then the cache entry it evicted is recycled into it.
    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(getBitmapPoolCurrentSize()).isEqualTo((long) evictedBitmap.getAllocationByteCount());
  }

  @Test
  public void trimMemoryWithoutOsUiHidden_withRefillFix_keepsBitmapPoolEmpty() {
    Glide.init(
        context, newTrimMemoryWithoutOsUiHiddenBuilderWithoutCategory(/* isFixEnabled= */ true));
    seedCachesWithBitmap();
    ActivityController<Activity> controller =
        Robolectric.buildActivity(Activity.class).create().start();

    controller.stop();
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
  }

  private GlideBuilder newTrimMemoryWithoutOsUiHiddenBuilderWithoutCategory(boolean isFixEnabled) {
    return newTrimMemoryWithoutOsUiHiddenBuilder(/* isEnabled= */ true)
        .setMemoryCategoryInBackground(/* memoryCategory= */ null)
        .experimentalSetEnableBitmapPoolRefillAfterTrimFix(isFixEnabled);
  }

  @Test
  public void windowSizeMultiplier_composesWithMemoryCategory() {
    Glide glide =
        createGlide(
            /* enableTrimMemoryOnUiHidden= */ false, /* memoryCategoryInBackground= */ null);

    glide.setWindowSizeMultiplier(3f);

    assertThat(memoryCache.getMaxSize()).isEqualTo(3L * INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(3L * INITIAL_POOL_SIZE);

    glide.setMemoryCategory(MemoryCategory.LOW);

    assertThat(memoryCache.getMaxSize())
        .isEqualTo(Math.round(INITIAL_CACHE_SIZE * MemoryCategory.LOW.getMultiplier() * 3f));
    assertThat(bitmapPool.getMaxSize())
        .isEqualTo(Math.round(INITIAL_POOL_SIZE * MemoryCategory.LOW.getMultiplier() * 3f));
  }

  @Test
  public void windowSizeMultiplier_inBackgroundWithZeroCategory_doesNotReexpandCaches() {
    Glide glide = createGlide(/* enableTrimMemoryOnUiHidden= */ true, MemoryCategory.ZERO);
    glide.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);

    glide.setWindowSizeMultiplier(2f);

    assertThat(memoryCache.getMaxSize()).isEqualTo(0L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(0L);

    glide.setMemoryCategoryWhenInForeground();

    assertThat(memoryCache.getMaxSize()).isEqualTo(2L * INITIAL_CACHE_SIZE);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(2L * INITIAL_POOL_SIZE);
  }

  @Test
  public void trimMemory_thenShrinkWindowSizeMultiplier_withRefillFix_keepsBitmapPoolEmpty() {
    Glide glide = createGlideWithRefillFix(/* isEnabled= */ true);
    glide.setWindowSizeMultiplier(1.5f);
    // Oldest first. Trimming to half of the 1.5x cache size evicts the first Bitmap. Shrinking the
    // window multiplier to 0.5x then evicts the second Bitmap, which fits in the 0.5x pool.
    putBitmapInMemoryCache("first", /* width= */ 15, /* height= */ 10);
    Bitmap evictedByWindow = putBitmapInMemoryCache("second", /* width= */ 15, /* height= */ 5);
    Bitmap kept = putBitmapInMemoryCache("third", /* width= */ 15, /* height= */ 5);

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    glide.setWindowSizeMultiplier(0.5f);
    ShadowLooper.idleMainLooper();

    assertThat(memoryCache.getCurrentSize()).isEqualTo((long) kept.getAllocationByteCount());
    assertThat(getBitmapPoolCurrentSize()).isEqualTo(0L);
    assertThat(evictedByWindow.isRecycled()).isTrue();
  }

  /** Sets a large memory class so MemorySizeCalculator is not memory-class clamped. */
  private void setUnclampedMemoryClass() {
    ActivityManager activityManager =
        (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    Shadows.shadowOf(activityManager).setMemoryClass(128);
  }

  /** Starts an Activity whose window is half as wide as the display Glide was initialized with. */
  private static void startActivityWithHalfWidthWindow() {
    RuntimeEnvironment.setQualifiers("+w" + (DISPLAY_WIDTH_DP / 2) + "dp");
    Robolectric.buildActivity(Activity.class).create().start();
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_enabled_smallerStartedWindow_shrinksBitmapPool() {
    setUnclampedMemoryClass();
    Glide.init(context, new GlideBuilder().experimentalSetEnableWindowAwareMemorySizing(true));
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    startActivityWithHalfWidthWindow();

    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(Math.round(initialMaxSize * 0.5f));
  }

  @Test
  @Config(sdk = VERSION_CODES.R, qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_onR_smallerStartedWindow_shrinksBitmapPool() {
    setUnclampedMemoryClass();
    Glide.init(context, new GlideBuilder().experimentalSetEnableWindowAwareMemorySizing(true));
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    startActivityWithHalfWidthWindow();

    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(Math.round(initialMaxSize * 0.5f));
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_onMemoryClassLimitedDevice_clampsAfterWindowScaling() {
    // Robolectric's default 16 MiB memory class clamps the initial 400x600dp calculator sizes.
    Glide.init(context, new GlideBuilder().experimentalSetEnableWindowAwareMemorySizing(true));
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    // At 50% window area, the unclamped target still exceeds the memory-class limit, so caches
    // stay at the limit rather than under-sizing to half of the clamped initial size.
    ActivityController<Activity> halfWidth = Robolectric.buildActivity(Activity.class).create();
    RuntimeEnvironment.setQualifiers("+w" + (DISPLAY_WIDTH_DP / 2) + "dp");
    halfWidth.start();
    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(initialMaxSize);

    // At 25% window area, the scaled unclamped target falls below the limit and shrinks.
    halfWidth.stop();
    RuntimeEnvironment.setQualifiers("+w" + (DISPLAY_WIDTH_DP / 4) + "dp");
    Robolectric.buildActivity(Activity.class).create().start();
    assertThat(glideBitmapPool.getMaxSize()).isLessThan(initialMaxSize);
    assertThat(glideBitmapPool.getMaxSize()).isGreaterThan(Math.round(initialMaxSize * 0.25f));
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_disabled_keepsBitmapPoolSize() {
    setUnclampedMemoryClass();
    Glide.init(context, new GlideBuilder());
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    startActivityWithHalfWidthWindow();

    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(initialMaxSize);
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_withCustomMemoryCache_keepsBitmapPoolSize() {
    setUnclampedMemoryClass();
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .experimentalSetEnableWindowAwareMemorySizing(true));
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    startActivityWithHalfWidthWindow();

    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(initialMaxSize);
    assertThat(memoryCache.getMaxSize()).isEqualTo(INITIAL_CACHE_SIZE);
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_withCustomBitmapPool_keepsBitmapPoolSize() {
    setUnclampedMemoryClass();
    Glide.init(
        context,
        new GlideBuilder()
            .setBitmapPool(bitmapPool)
            .experimentalSetEnableWindowAwareMemorySizing(true));

    startActivityWithHalfWidthWindow();

    assertThat(bitmapPool.getMaxSize()).isEqualTo(INITIAL_POOL_SIZE);
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_afterTearDown_keepsBitmapPoolSize() {
    setUnclampedMemoryClass();
    Glide.init(context, new GlideBuilder().experimentalSetEnableWindowAwareMemorySizing(true));
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    Glide.tearDown();
    startActivityWithHalfWidthWindow();

    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(initialMaxSize);
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_withTrimMemoryWithoutOsUiHidden_shrinksBitmapPool() {
    setUnclampedMemoryClass();
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCategoryInBackground(MemoryCategory.ZERO)
            .experimentalSetTrimMemoryWithoutOsUiHidden(true)
            .experimentalSetEnableWindowAwareMemorySizing(true));
    BitmapPool glideBitmapPool = Glide.get(context).getBitmapPool();
    long initialMaxSize = glideBitmapPool.getMaxSize();

    ActivityController<Activity> full = Robolectric.buildActivity(Activity.class).create().start();
    full.stop();
    ShadowLooper.idleMainLooper();
    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(0L);

    startActivityWithHalfWidthWindow();

    assertThat(glideBitmapPool.getMaxSize()).isEqualTo(Math.round(initialMaxSize * 0.5f));
  }

  @Test
  @Config(qualifiers = DISPLAY_QUALIFIERS)
  public void windowAwareMemorySizing_activityStartedBeforeInit_isTrackedOnceUsedWithGlide() {
    setUnclampedMemoryClass();
    ActivityController<FragmentActivity> controller =
        Robolectric.buildActivity(FragmentActivity.class).setup();
    Glide.init(context, new GlideBuilder().experimentalSetEnableWindowAwareMemorySizing(true));
    Glide glide = Glide.get(context);
    long initialMaxSize = glide.getBitmapPool().getMaxSize();

    Glide.with(controller.get());
    // For example, the window of an Activity that handles configuration changes itself shrinks.
    RuntimeEnvironment.setQualifiers("+w" + (DISPLAY_WIDTH_DP / 2) + "dp");
    glide.onConfigurationChanged(context.getResources().getConfiguration());
    ShadowLooper.idleMainLooper();

    assertThat(glide.getBitmapPool().getMaxSize()).isEqualTo(Math.round(initialMaxSize * 0.5f));
  }

  private GlideBuilder newTrimMemoryWithoutOsUiHiddenBuilder(boolean isEnabled) {
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    return new GlideBuilder()
        .setBitmapPool(bitmapPool)
        .setMemoryCache(memoryCache)
        .setSourceExecutor(executor)
        .setDiskCacheExecutor(executor)
        .setAnimationExecutor(executor)
        .setMemoryCategoryInBackground(MemoryCategory.ZERO)
        .experimentalSetTrimMemoryWithoutOsUiHidden(isEnabled);
  }

  private void seedCachesWithBitmap() {
    putBitmapInMemoryCache();
    bitmapPool.put(Bitmap.createBitmap(15, 15, Bitmap.Config.ARGB_8888));
  }

  private GlideBuilder newBuilderWithRefillFix(boolean isEnabled) {
    return new GlideBuilder()
        .setBitmapPool(bitmapPool)
        .setMemoryCache(memoryCache)
        .setArrayPool(arrayPool)
        .experimentalSetEnableBitmapPoolRefillAfterTrimFix(isEnabled);
  }

  private Glide createGlideWithRefillFix(boolean isEnabled) {
    return newBuilderWithRefillFix(isEnabled)
        .build(context, Collections.emptyList(), /* annotationGeneratedGlideModule= */ null);
  }

  /**
   * Puts a Bitmap larger than half of the memory cache's initial maximum size in the memory cache,
   * so that trimming at {@link ComponentCallbacks2#TRIM_MEMORY_UI_HIDDEN} or higher evicts it.
   */
  private Bitmap putBitmapInMemoryCache() {
    Bitmap bitmap = putBitmapInMemoryCache("cached", /* width= */ 15, /* height= */ 15);
    assertThat(bitmap.getAllocationByteCount()).isGreaterThan(INITIAL_CACHE_SIZE / 2);
    return bitmap;
  }

  private Bitmap putBitmapInMemoryCache(String key, int width, int height) {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    memoryCache.put(new ObjectKey(key), BitmapResource.obtain(bitmap, bitmapPool));
    return bitmap;
  }

  private long getBitmapPoolCurrentSize() {
    return ((LruBitmapPool) bitmapPool).getCurrentSize();
  }

  /** Trim levels at which the memory cache evicts the Bitmap from putBitmapInMemoryCache(). */
  enum EvictingTrimLevel {
    UI_HIDDEN(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN),
    BACKGROUND(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);

    final int level;

    EvictingTrimLevel(int level) {
      this.level = level;
    }
  }

  /** A memory cache entry that returns an array to the ArrayPool when recycled, like a GIF. */
  private static final class ArrayReturningResource implements Resource<byte[]> {
    private final ArrayPool arrayPool;
    private final byte[] array;

    ArrayReturningResource(ArrayPool arrayPool, byte[] array) {
      this.arrayPool = arrayPool;
      this.array = array;
    }

    @NonNull
    @Override
    public Class<byte[]> getResourceClass() {
      return byte[].class;
    }

    @NonNull
    @Override
    public byte[] get() {
      return array;
    }

    @Override
    public int getSize() {
      return array.length;
    }

    @Override
    public void recycle() {
      arrayPool.put(array);
    }
  }

  private static final class ConfigChangingActivity extends Activity {
    @Override
    public boolean isChangingConfigurations() {
      return true;
    }
  }
}
