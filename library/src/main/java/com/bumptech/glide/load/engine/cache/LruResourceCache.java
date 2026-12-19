package com.bumptech.glide.load.engine.cache;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.engine.ExperimentalPeekableResource;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.util.LruCache;
import com.bumptech.glide.util.Util;

/** An LRU in memory cache for {@link com.bumptech.glide.load.engine.Resource}s. */
public class LruResourceCache extends LruCache<Key, Resource<?>> implements MemoryCache {
  private final boolean accountForKeyModelSize;
  private ResourceRemovedListener listener;

  /**
   * Constructor for LruResourceCache.
   *
   * @param size The maximum size in bytes the in memory cache can use.
   */
  public LruResourceCache(long size) {
    this(size, /* accountForKeyModelSize= */ false);
  }

  /**
   * Constructor for LruResourceCache.
   *
   * @param size The maximum size in bytes the in memory cache can use.
   * @param accountForKeyModelSize If {@code true}, {@link #getSize(Key, Resource)} also counts the
   *     allocated byte size of non-recycled {@link Bitmap} and {@link BitmapDrawable} models
   *     exposed via {@link MemoryCache.KeyWithModel} when the cached {@link Resource} does not wrap
   *     the same {@link Bitmap} instance.
   */
  public LruResourceCache(long size, boolean accountForKeyModelSize) {
    super(size);
    this.accountForKeyModelSize = accountForKeyModelSize;
  }

  @Override
  public void setResourceRemovedListener(@NonNull ResourceRemovedListener listener) {
    this.listener = listener;
  }

  @Override
  protected void onItemEvicted(@NonNull Key key, @Nullable Resource<?> item) {
    if (listener != null && item != null) {
      listener.onResourceRemoved(item);
    }
  }

  @Override
  protected int getSize(@Nullable Resource<?> item) {
    if (item == null) {
      return super.getSize(null);
    } else {
      return item.getSize();
    }
  }

  @Override
  protected int getSize(@NonNull Key key, @Nullable Resource<?> item) {
    int itemSize = getSize(item);
    if (!accountForKeyModelSize || item == null) {
      return itemSize;
    }
    int keySize = getKeyModelSize(key, item);
    if (keySize <= 0) {
      return itemSize;
    }
    long totalSize = (long) Math.max(0, itemSize) + keySize;
    return (int) Math.min(Integer.MAX_VALUE, totalSize);
  }

  private static int getKeyModelSize(@NonNull Key key, @NonNull Resource<?> item) {
    if (!(key instanceof KeyWithModel)) {
      return 0;
    }
    Bitmap modelBitmap = extractBitmapFromObject(((KeyWithModel) key).getModel());
    if (modelBitmap == null || modelBitmap.isRecycled()) {
      return 0;
    }
    if (extractBitmapFromResource(item) == modelBitmap) {
      return 0;
    }
    try {
      return Util.getBitmapByteSize(modelBitmap);
    } catch (IllegalStateException ignored) {
      // Caller-owned model bitmaps may be recycled concurrently on another thread.
      return 0;
    }
  }

  @Nullable
  private static Bitmap extractBitmapFromResource(@NonNull Resource<?> item) {
    Class<?> resourceClass = item.getResourceClass();
    if (resourceClass != null
        && !Bitmap.class.isAssignableFrom(resourceClass)
        && !BitmapDrawable.class.isAssignableFrom(resourceClass)
        && !resourceClass.isAssignableFrom(Bitmap.class)
        && !resourceClass.isAssignableFrom(BitmapDrawable.class)) {
      return null;
    }
    Object resourceData =
        item instanceof ExperimentalPeekableResource
            ? ((ExperimentalPeekableResource<?>) item).peek()
            : item.get();
    return extractBitmapFromObject(resourceData);
  }

  @Nullable
  private static Bitmap extractBitmapFromObject(@Nullable Object value) {
    if (value instanceof Bitmap) {
      return (Bitmap) value;
    }
    if (value instanceof BitmapDrawable) {
      return ((BitmapDrawable) value).getBitmap();
    }
    return null;
  }

  @SuppressLint("InlinedApi")
  @Override
  public void trimMemory(int level) {
    if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
      // Entering list of cached background apps
      // Evict our entire bitmap cache
      clearMemory();
    } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        || level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
      // The app's UI is no longer visible, or app is in the foreground but system is running
      // critically low on memory
      // Evict oldest half of our bitmap cache
      trimToSize(getMaxSize() / 2);
    }
  }
}
