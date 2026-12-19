package com.bumptech.glide.load.engine.cache;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.engine.ExperimentalPeekableResource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.cache.MemoryCache.KeyWithModel;
import com.bumptech.glide.load.engine.cache.MemoryCache.ResourceRemovedListener;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.load.resource.bitmap.BitmapDrawableResource;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.load.resource.bitmap.LazyBitmapDrawableResource;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.Util;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public final class LruResourceCacheKeyModelSizeTest {

  private static final long LARGE_CACHE_BYTES = 1024 * 1024;

  private Context context;
  private BitmapPoolAdapter bitmapPool;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    bitmapPool = new BitmapPoolAdapter();
  }

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void defaultConstructor_ignoresKeyModelBitmapSizeAndDoesNotInspectResource() {
    LruResourceCache cache = new LruResourceCache(LARGE_CACHE_BYTES);
    Bitmap modelBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    // Safe: Mockito returns an empty mock matching the parameterized Resource type in this test.
    @SuppressWarnings("unchecked")
    Resource<Bitmap> resource = mock(Resource.class);
    when(resource.getSize()).thenReturn(64);

    cache.put(new ModelKey(modelBitmap), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(64);
    verify(resource, never()).get();
    verify(resource, never()).getResourceClass();
  }

  @Test
  public void disabled_ignoresKeyModelBitmapSize() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ false);
    Bitmap modelBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    Bitmap outputBitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
    Resource<Bitmap> resource = new BitmapResource(outputBitmap, bitmapPool);

    cache.put(new ModelKey(modelBitmap), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(Util.getBitmapByteSize(outputBitmap));
  }

  @Test
  public void enabled_addsUnsharedBitmapModelSize() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    Bitmap outputBitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
    Resource<Bitmap> resource = new BitmapResource(outputBitmap, bitmapPool);

    cache.put(new ModelKey(modelBitmap), resource);

    assertThat(cache.getCurrentSize())
        .isEqualTo(
            (long) Util.getBitmapByteSize(outputBitmap) + Util.getBitmapByteSize(modelBitmap));
  }

  @Test
  public void enabled_addsUnsharedBitmapDrawableModelSize() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888);
    BitmapDrawable modelDrawable = new BitmapDrawable(context.getResources(), modelBitmap);
    Bitmap outputBitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
    Resource<Bitmap> resource = new BitmapResource(outputBitmap, bitmapPool);

    cache.put(new ModelKey(modelDrawable), resource);

    assertThat(cache.getCurrentSize())
        .isEqualTo(
            (long) Util.getBitmapByteSize(outputBitmap) + Util.getBitmapByteSize(modelBitmap));
  }

  @Test
  public void enabled_ignoresNonBitmapAndNullModelsAndPlainKeys() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Resource<Bitmap> r1 = newFixedSizeBitmapResource(32);
    Resource<Bitmap> r2 = newFixedSizeBitmapResource(48);
    Resource<Bitmap> r3 = newFixedSizeBitmapResource(64);
    BitmapDrawable emptyDrawable = new BitmapDrawable(context.getResources(), (Bitmap) null);
    Resource<Bitmap> r4 = newFixedSizeBitmapResource(16);

    cache.put(new ModelKey("https://example.com/a.png"), r1);
    cache.put(new ModelKey(null), r2);
    cache.put(new PlainKey(), r3);
    cache.put(new ModelKey(emptyDrawable), r4);

    assertThat(cache.getCurrentSize()).isEqualTo(32 + 48 + 64 + 16);
  }

  @Test
  public void enabled_sameBitmapInBitmapResource_doesNotDoubleCount() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    Resource<Bitmap> resource = new BitmapResource(bitmap, bitmapPool);

    cache.put(new ModelKey(bitmap), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(Util.getBitmapByteSize(bitmap));
  }

  @Test
  public void enabled_sameBitmapInBitmapDrawableResource_doesNotDoubleCount() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    BitmapDrawable drawable = new BitmapDrawable(context.getResources(), bitmap);
    Resource<BitmapDrawable> resource = new BitmapDrawableResource(drawable, bitmapPool);

    cache.put(new ModelKey(drawable), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(Util.getBitmapByteSize(bitmap));
  }

  @Test
  public void enabled_sameBitmapInLazyBitmapDrawableResource_doesNotDoubleCount() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    Resource<BitmapDrawable> resource =
        LazyBitmapDrawableResource.obtain(
            context.getResources(), new BitmapResource(bitmap, bitmapPool));
    assertThat(resource).isNotNull();

    cache.put(new ModelKey(bitmap), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(Util.getBitmapByteSize(bitmap));
  }

  @Test
  public void enabled_peekableResource_usesPeekWithoutCallingGet() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888);
    Bitmap otherBitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    AtomicBoolean sameGetCalled = new AtomicBoolean(false);
    AtomicBoolean otherGetCalled = new AtomicBoolean(false);
    Resource<Bitmap> sameResource =
        new PeekableBitmapResource(modelBitmap, Util.getBitmapByteSize(modelBitmap), sameGetCalled);
    Resource<Bitmap> otherResource =
        new PeekableBitmapResource(
            otherBitmap, Util.getBitmapByteSize(otherBitmap), otherGetCalled);

    cache.put(new ModelKey(modelBitmap), sameResource);
    long afterSame = cache.getCurrentSize();
    cache.put(new ModelKey(modelBitmap), otherResource);

    assertThat(sameGetCalled.get()).isFalse();
    assertThat(otherGetCalled.get()).isFalse();
    assertThat(afterSame).isEqualTo(Util.getBitmapByteSize(modelBitmap));
    assertThat(cache.getCurrentSize())
        .isEqualTo(
            (long) Util.getBitmapByteSize(modelBitmap)
                + Util.getBitmapByteSize(otherBitmap)
                + Util.getBitmapByteSize(modelBitmap));
  }

  @Test
  public void enabled_nonBitmapResourceClass_skipsGetCallAndCountsModelBitmap() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
    // Safe: Mockito returns an empty mock matching the parameterized Resource type in this test.
    @SuppressWarnings("unchecked")
    Resource<String> resource = mock(Resource.class);
    when(resource.getResourceClass()).thenReturn(String.class);
    when(resource.getSize()).thenReturn(12);

    cache.put(new ModelKey(modelBitmap), resource);

    verify(resource, never()).get();
    assertThat(cache.getCurrentSize()).isEqualTo(12L + Util.getBitmapByteSize(modelBitmap));
  }

  @Test
  public void enabled_recycledBitmapModel_isIgnoredSafely() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    modelBitmap.recycle();
    Resource<Bitmap> resource = newFixedSizeBitmapResource(64);

    cache.put(new ModelKey(modelBitmap), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(64);
  }

  @Test
  public void enabled_bitmapRecycledBeforeByteSizeLookup_returnsItemSizeSafely() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    Bitmap outputBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    // Simulate a caller recycling modelBitmap after the initial isRecycled() check passes.
    Resource<Bitmap> resource =
        new Resource<Bitmap>() {
          @NonNull
          @Override
          public Class<Bitmap> getResourceClass() {
            return Bitmap.class;
          }

          @NonNull
          @Override
          public Bitmap get() {
            modelBitmap.recycle();
            return outputBitmap;
          }

          @Override
          public int getSize() {
            return 64;
          }

          @Override
          public void recycle() {}
        };

    cache.put(new ModelKey(modelBitmap), resource);

    assertThat(cache.getCurrentSize()).isEqualTo(64);
  }

  @Test
  public void enabled_bitmapRecycledAfterPut_keepsCurrentSizeExactOnRemoveAndEvict() {
    Bitmap modelA = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888);
    Bitmap modelB = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888);
    int modelBytes = Util.getBitmapByteSize(modelA);
    LruResourceCache cache =
        new LruResourceCache(modelBytes * 3L, /* accountForKeyModelSize= */ true);
    Key keyA = new ModelKey(modelA);
    Key keyB = new ModelKey(modelB);
    cache.put(keyA, newFixedSizeBitmapResource(100));
    cache.put(keyB, newFixedSizeBitmapResource(200));
    assertThat(cache.getCurrentSize()).isEqualTo(modelBytes * 2L + 300L);

    modelA.recycle();
    modelB.recycle();

    assertThat(cache.remove(keyA)).isNotNull();
    assertThat(cache.getCurrentSize()).isEqualTo(modelBytes + 200L);

    cache.clearMemory();
    assertThat(cache.getCurrentSize()).isEqualTo(0);
  }

  @Test
  public void enabled_overflowClampsToIntegerMaxValue() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    Resource<Bitmap> resource = newFixedSizeBitmapResource(Integer.MAX_VALUE - 10);

    assertThat(cache.getSize(new ModelKey(modelBitmap), resource)).isEqualTo(Integer.MAX_VALUE);
  }

  @Test
  public void enabled_negativeItemSizeWithModelBitmap_clampsItemSizeToZero() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    Resource<Bitmap> resource = newFixedSizeBitmapResource(-50);

    assertThat(cache.getSize(new ModelKey(modelBitmap), resource))
        .isEqualTo(Util.getBitmapByteSize(modelBitmap));
  }

  @Test
  public void enabled_entryAtOrAboveMaxSize_evictsImmediatelyWithoutDriftingCurrentSize() {
    Bitmap modelBitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    int modelBytes = Util.getBitmapByteSize(modelBitmap);
    int outputBytes = 64;
    int exactTotal = modelBytes + outputBytes;
    LruResourceCache cache = new LruResourceCache(exactTotal, /* accountForKeyModelSize= */ true);
    ResourceRemovedListener listener = mock(ResourceRemovedListener.class);
    cache.setResourceRemovedListener(listener);

    Key smallKey = new PlainKey();
    Resource<Bitmap> smallResource = newFixedSizeBitmapResource(100);
    cache.put(smallKey, smallResource);

    Key exactKey = new ModelKey(modelBitmap);
    Resource<Bitmap> exactResource = newFixedSizeBitmapResource(outputBytes);
    cache.put(exactKey, exactResource);

    Key oversizedKey = new ModelKey(modelBitmap);
    Resource<Bitmap> oversizedResource = newFixedSizeBitmapResource(outputBytes + 100);
    cache.put(oversizedKey, oversizedResource);

    assertThat(cache.contains(smallKey)).isTrue();
    assertThat(cache.contains(exactKey)).isFalse();
    assertThat(cache.contains(oversizedKey)).isFalse();
    assertThat(cache.getCurrentSize()).isEqualTo(100);
    verify(listener).onResourceRemoved(exactResource);
    verify(listener).onResourceRemoved(oversizedResource);
  }

  @Test
  public void enabled_trimMemoryUiHidden_evictsUsingKeyModelSize() {
    Bitmap modelA = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
    Bitmap modelB = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
    int modelBytes = Util.getBitmapByteSize(modelA);
    long maxSize = (modelBytes + 16L) * 2L + 100L;
    LruResourceCache cache = new LruResourceCache(maxSize, /* accountForKeyModelSize= */ true);
    ResourceRemovedListener listener = mock(ResourceRemovedListener.class);
    cache.setResourceRemovedListener(listener);

    Resource<Bitmap> first = newFixedSizeBitmapResource(16);
    Resource<Bitmap> second = newFixedSizeBitmapResource(16);
    Key firstKey = new ModelKey(modelA);
    Key secondKey = new ModelKey(modelB);
    cache.put(firstKey, first);
    cache.put(secondKey, second);

    cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);

    assertThat(cache.contains(firstKey)).isFalse();
    assertThat(cache.contains(secondKey)).isTrue();
    assertThat(cache.getCurrentSize()).isEqualTo(modelBytes + 16L);
    verify(listener).onResourceRemoved(first);
    verify(listener, never()).onResourceRemoved(second);
  }

  @Test
  public void enabled_trimMemoryRunningCritical_evictsUsingKeyModelSize() {
    Bitmap modelA = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
    Bitmap modelB = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
    int modelBytes = Util.getBitmapByteSize(modelA);
    long maxSize = (modelBytes + 16L) * 2L + 100L;
    LruResourceCache cache = new LruResourceCache(maxSize, /* accountForKeyModelSize= */ true);
    Key firstKey = new ModelKey(modelA);
    Key secondKey = new ModelKey(modelB);
    cache.put(firstKey, newFixedSizeBitmapResource(16));
    cache.put(secondKey, newFixedSizeBitmapResource(16));

    cache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);

    assertThat(cache.contains(firstKey)).isFalse();
    assertThat(cache.contains(secondKey)).isTrue();
    assertThat(cache.getCurrentSize()).isEqualTo(modelBytes + 16L);
  }

  @Test
  public void enabled_nullItem_preservesDefaultNullSizeBehavior() {
    LruResourceCache cache =
        new LruResourceCache(LARGE_CACHE_BYTES, /* accountForKeyModelSize= */ true);
    Bitmap modelBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);

    assertThat(cache.getSize(new ModelKey(modelBitmap), null)).isEqualTo(1);
    cache.put(new ModelKey(modelBitmap), null);
    assertThat(cache.getCurrentSize()).isEqualTo(0);
  }

  @Test
  public void glideBuilder_experimentDisabled_cachesSmallOutputOfOversizedBitmapModel()
      throws Exception {
    int maxCacheBytes = initGlideWithSmallCache(/* accountForKeyModelSize= */ false);
    Bitmap largeBitmap = createBitmapLargerThan(maxCacheBytes);

    DataSource secondLoadSource = loadTwiceAsTinyThumbnail(largeBitmap);

    assertThat(secondLoadSource).isEqualTo(DataSource.MEMORY_CACHE);
  }

  @Test
  public void glideBuilder_experimentEnabled_evictsSmallOutputOfOversizedBitmapModel()
      throws Exception {
    int maxCacheBytes = initGlideWithSmallCache(/* accountForKeyModelSize= */ true);
    Bitmap largeBitmap = createBitmapLargerThan(maxCacheBytes);

    DataSource secondLoadSource = loadTwiceAsTinyThumbnail(largeBitmap);

    assertThat(secondLoadSource).isEqualTo(DataSource.LOCAL);
  }

  @Test
  public void glideBuilder_experimentEnabled_evictsSmallOutputOfOversizedBitmapDrawableModel()
      throws Exception {
    int maxCacheBytes = initGlideWithSmallCache(/* accountForKeyModelSize= */ true);
    Bitmap largeBitmap = createBitmapLargerThan(maxCacheBytes);
    BitmapDrawable largeDrawable = new BitmapDrawable(context.getResources(), largeBitmap);

    FutureTarget<Drawable> first =
        Glide.with(context).load(largeDrawable).override(2, 2).centerCrop().submit();
    Drawable unusedFirst = first.get();
    Glide.with(context).clear(first);

    AtomicReference<DataSource> source = new AtomicReference<>();
    FutureTarget<Drawable> second =
        Glide.with(context)
            .load(largeDrawable)
            .override(2, 2)
            .centerCrop()
            .listener(captureSource(source))
            .submit();
    Drawable unusedSecond = second.get();
    Glide.with(context).clear(second);

    assertThat(source.get()).isEqualTo(DataSource.LOCAL);
  }

  @Test
  public void glideBuilder_experimentEnabled_keepsUntransformedBitmapOverHalfCacheSize()
      throws Exception {
    int maxCacheBytes = initGlideWithSmallCache(/* accountForKeyModelSize= */ true);
    // Larger than half of maxCacheBytes so double-counting would exceed maxCacheBytes and evict it.
    int side = (int) Math.sqrt((maxCacheBytes * 0.6) / 4.0);
    Bitmap mediumBitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
    assertThat(Util.getBitmapByteSize(mediumBitmap)).isGreaterThan(maxCacheBytes / 2);
    assertThat(Util.getBitmapByteSize(mediumBitmap)).isLessThan(maxCacheBytes);

    FutureTarget<Drawable> first =
        Glide.with(context).load(mediumBitmap).dontTransform().submit(side, side);
    Drawable unusedFirst = first.get();
    Glide.with(context).clear(first);

    AtomicReference<DataSource> source = new AtomicReference<>();
    FutureTarget<Drawable> second =
        Glide.with(context)
            .load(mediumBitmap)
            .dontTransform()
            .listener(captureSource(source))
            .submit(side, side);
    Drawable unusedSecond = second.get();
    Glide.with(context).clear(second);

    assertThat(source.get()).isEqualTo(DataSource.MEMORY_CACHE);
  }

  private int initGlideWithSmallCache(boolean accountForKeyModelSize) {
    MemorySizeCalculator calculator =
        new MemorySizeCalculator.Builder(context)
            .setArrayPoolSize(0)
            .setBitmapPoolScreens(0.05f)
            .setMemoryCacheScreens(0.05f)
            .build();
    int maxCacheBytes = calculator.getMemoryCacheSize();
    assertThat(maxCacheBytes).isGreaterThan(1024);

    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    Glide.init(
        context,
        new GlideBuilder()
            .setMemorySizeCalculator(calculator)
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setAnimationExecutor(executor)
            .experimentalSetAccountForKeyModelSize(accountForKeyModelSize));
    return maxCacheBytes;
  }

  private static Bitmap createBitmapLargerThan(int minBytes) {
    int side = (int) Math.ceil(Math.sqrt((minBytes + 4096.0) / 4.0));
    Bitmap bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
    assertThat(Util.getBitmapByteSize(bitmap)).isGreaterThan(minBytes);
    return bitmap;
  }

  @Nullable
  private DataSource loadTwiceAsTinyThumbnail(Bitmap largeBitmap) throws Exception {
    FutureTarget<Drawable> first =
        Glide.with(context).load(largeBitmap).override(2, 2).centerCrop().submit();
    Drawable unusedFirst = first.get();
    Glide.with(context).clear(first);

    AtomicReference<DataSource> source = new AtomicReference<>();
    FutureTarget<Drawable> second =
        Glide.with(context)
            .load(largeBitmap)
            .override(2, 2)
            .centerCrop()
            .listener(captureSource(source))
            .submit();
    Drawable unusedSecond = second.get();
    Glide.with(context).clear(second);
    return source.get();
  }

  private static <T> RequestListener<T> captureSource(AtomicReference<DataSource> out) {
    return new RequestListener<T>() {
      @Override
      public boolean onLoadFailed(
          @Nullable GlideException e,
          @Nullable Object model,
          @NonNull Target<T> target,
          boolean isFirstResource) {
        return false;
      }

      @Override
      public boolean onResourceReady(
          @NonNull T resource,
          @NonNull Object model,
          Target<T> target,
          @NonNull DataSource dataSource,
          boolean isFirstResource) {
        out.set(dataSource);
        return false;
      }
    };
  }

  private static Resource<Bitmap> newFixedSizeBitmapResource(int size) {
    Bitmap output = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    // Safe: Mockito returns an empty mock matching the parameterized Resource type in this test.
    @SuppressWarnings("unchecked")
    Resource<Bitmap> resource = mock(Resource.class);
    when(resource.getResourceClass()).thenReturn(Bitmap.class);
    when(resource.get()).thenReturn(output);
    when(resource.getSize()).thenReturn(size);
    return resource;
  }

  private static class PlainKey implements Key {
    @Override
    public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
      messageDigest.update(toString().getBytes(CHARSET));
    }
  }

  private static final class ModelKey extends PlainKey implements KeyWithModel {
    @Nullable private final Object model;

    ModelKey(@Nullable Object model) {
      this.model = model;
    }

    @Nullable
    @Override
    public Object getModel() {
      return model;
    }
  }

  private static final class PeekableBitmapResource
      implements ExperimentalPeekableResource<Bitmap> {
    private final Bitmap bitmap;
    private final int size;
    private final AtomicBoolean getCalled;

    PeekableBitmapResource(Bitmap bitmap, int size, AtomicBoolean getCalled) {
      this.bitmap = bitmap;
      this.size = size;
      this.getCalled = getCalled;
    }

    @NonNull
    @Override
    public Class<Bitmap> getResourceClass() {
      return Bitmap.class;
    }

    @NonNull
    @Override
    public Bitmap get() {
      getCalled.set(true);
      return bitmap;
    }

    @NonNull
    @Override
    public Bitmap peek() {
      return bitmap;
    }

    @Override
    public int getSize() {
      return size;
    }

    @Override
    public void recycle() {}
  }
}
