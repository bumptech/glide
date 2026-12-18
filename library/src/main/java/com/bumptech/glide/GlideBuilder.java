package com.bumptech.glide;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.ArrayMap;
import com.bumptech.glide.Glide.RequestOptionsFactory;
import com.bumptech.glide.GlideExperiments.Experiment;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.manager.ConnectivityMonitorFactory;
import com.bumptech.glide.manager.DefaultConnectivityMonitorFactory;
import com.bumptech.glide.manager.RequestManagerRetriever;
import com.bumptech.glide.manager.RequestManagerRetriever.RequestManagerFactory;
import com.bumptech.glide.module.AppGlideModule;
import com.bumptech.glide.module.GlideModule;
import com.bumptech.glide.request.BaseRequestOptions;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.Preconditions;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** A builder class for setting default structural classes for Glide to use. */
@SuppressWarnings("PMD.ImmutableField")
public final class GlideBuilder {
  private static final String TAG = "Glide";

  private final Map<Class<?>, TransitionOptions<?, ?>> defaultTransitionOptions = new ArrayMap<>();
  private final GlideExperiments.Builder glideExperimentsBuilder =
      new GlideExperiments.Builder().add(new StripSensitiveHeadersOnCrossOriginRedirects());
  @Nullable private Engine engine;
  @Nullable private BitmapPool bitmapPool;
  @Nullable private ArrayPool arrayPool;
  @Nullable private MemoryCache memoryCache;
  @Nullable private GlideExecutor sourceExecutor;
  @Nullable private GlideExecutor diskCacheExecutor;
  @Nullable private GlideExecutor sourceUnlimitedExecutor;
  @Nullable private DiskCache.Factory diskCacheFactory;
  @Nullable private MemorySizeCalculator memorySizeCalculator;
  @Nullable private ConnectivityMonitorFactory connectivityMonitorFactory;
  private int logLevel = Log.INFO;
  private RequestOptionsFactory defaultRequestOptionsFactory =
      new RequestOptionsFactory() {
        @NonNull
        @Override
        public RequestOptions build() {
          return new RequestOptions();
        }
      };
  @Nullable private RequestManagerFactory requestManagerFactory;
  @Nullable private GlideExecutor animationExecutor;
  private boolean isActiveResourceRetentionAllowed;
  @Nullable private List<RequestListener<Object>> defaultRequestListeners;

  /**
   * Sets the {@link com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool} implementation to use
   * to store and retrieve reused {@link android.graphics.Bitmap}s.
   *
   * @param bitmapPool The pool to use.
   * @return This builder.
   */
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setBitmapPool(@Nullable BitmapPool bitmapPool) {
    this.bitmapPool = bitmapPool;
    return this;
  }

  /**
   * Sets the {@link ArrayPool} implementation to allow variable sized arrays to be stored and
   * retrieved as needed.
   *
   * @param arrayPool The pool to use.
   * @return This builder.
   */
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setArrayPool(@Nullable ArrayPool arrayPool) {
    this.arrayPool = arrayPool;
    return this;
  }

  /**
   * Sets the {@link com.bumptech.glide.load.engine.cache.MemoryCache} implementation to store
   * {@link com.bumptech.glide.load.engine.Resource}s that are not currently in use.
   *
   * @param memoryCache The cache to use.
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setMemoryCache(@Nullable MemoryCache memoryCache) {
    this.memoryCache = memoryCache;
    return this;
  }

  /**
   * Sets the {@link com.bumptech.glide.load.engine.cache.DiskCache.Factory} implementation to use
   * to construct the {@link com.bumptech.glide.load.engine.cache.DiskCache} to use to store {@link
   * com.bumptech.glide.load.engine.Resource} data on disk.
   *
   * @param diskCacheFactory The disk cache factory to use.
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setDiskCache(@Nullable DiskCache.Factory diskCacheFactory) {
    this.diskCacheFactory = diskCacheFactory;
    return this;
  }

  /**
   * Sets the {@link GlideExecutor} to use when retrieving {@link
   * com.bumptech.glide.load.engine.Resource}s that are not already in the cache.
   *
   * <p>The thread count defaults to the number of cores available on the device, with a maximum of
   * 4.
   *
   * <p>Use the {@link GlideExecutor#newSourceExecutor()} methods if you'd like to specify options
   * for the source executor.
   *
   * @param service The ExecutorService to use.
   * @return This builder.
   * @see #setDiskCacheExecutor(GlideExecutor)
   * @see GlideExecutor
   * @deprecated Use {@link #setSourceExecutor(GlideExecutor)}
   */
  @Deprecated
  @CanIgnoreReturnValue
  public GlideBuilder setResizeExecutor(@Nullable GlideExecutor service) {
    return setSourceExecutor(service);
  }

  /**
   * Sets the {@link GlideExecutor} to use when retrieving {@link
   * com.bumptech.glide.load.engine.Resource}s that are not already in the cache.
   *
   * <p>The thread count defaults to the number of cores available on the device, with a maximum of
   * 4.
   *
   * <p>Use the {@link GlideExecutor#newSourceExecutor()} methods if you'd like to specify options
   * for the source executor.
   *
   * @param service The ExecutorService to use.
   * @return This builder.
   * @see #setDiskCacheExecutor(GlideExecutor)
   * @see GlideExecutor
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setSourceExecutor(@Nullable GlideExecutor service) {
    this.sourceExecutor = service;
    return this;
  }

  /**
   * Sets the {@link GlideExecutor} to use when retrieving {@link
   * com.bumptech.glide.load.engine.Resource}s that are currently in Glide's disk caches.
   *
   * <p>Defaults to a single thread which is usually the best combination of memory usage, jank, and
   * performance, even on high end devices.
   *
   * <p>Use the {@link GlideExecutor#newDiskCacheExecutor()} if you'd like to specify options for
   * the disk cache executor.
   *
   * @param service The {@link GlideExecutor} to use.
   * @return This builder.
   * @see #setSourceExecutor(GlideExecutor)
   * @see GlideExecutor
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setDiskCacheExecutor(@Nullable GlideExecutor service) {
    this.diskCacheExecutor = service;
    return this;
  }

  /**
   * Sets the {@link GlideExecutor} to use when loading frames of animated images and particularly
   * of {@link com.bumptech.glide.load.resource.gif.GifDrawable}s.
   *
   * <p>Defaults to one or two threads, depending on the number of cores available.
   *
   * <p>Use the {@link GlideExecutor#newAnimationExecutor()} methods if you'd like to specify
   * options for the animation executor.
   *
   * @param service The {@link GlideExecutor} to use.
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setAnimationExecutor(@Nullable GlideExecutor service) {
    this.animationExecutor = service;
    return this;
  }

  /**
   * Sets the {@link GlideExecutor} to use when retrieving {@link
   * com.bumptech.glide.load.engine.Resource}s that are not already in the cache using the unlimited
   * source generators pool.
   *
   * @param service The ExecutorService to use.
   * @return This builder.
   * @see #setSourceExecutor(GlideExecutor)
   * @see GlideExecutor#newUnlimitedSourceExecutor()
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setSourceUnlimitedExecutor(@Nullable GlideExecutor service) {
    this.sourceUnlimitedExecutor = service;
    return this;
  }

  /**
   * Sets the default {@link RequestOptions} to use for all loads across the app.
   *
   * <p>Applying additional options with {@link RequestBuilder#apply(BaseRequestOptions)} will
   * override defaults set here.
   *
   * @see #setDefaultRequestOptions(RequestOptionsFactory)
   * @param requestOptions The options to use by default.
   * @return This builder.
   */
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setDefaultRequestOptions(@Nullable final RequestOptions requestOptions) {
    return setDefaultRequestOptions(
        new RequestOptionsFactory() {
          @NonNull
          @Override
          public RequestOptions build() {
            return requestOptions != null ? requestOptions : new RequestOptions();
          }
        });
  }

  /**
   * Sets a factory for the default {@link RequestOptions} to use for all loads across the app and
   * returns this {@code GlideBuilder}.
   *
   * <p>This factory will <em>NOT</em> be called once per load. Instead it will be called a handful
   * of times and memoized. It's not safe to assume that this factory will be called again for every
   * new load.
   *
   * <p>Applying additional options with {@link RequestBuilder#apply(BaseRequestOptions)} will
   * override defaults set here.
   *
   * @see #setDefaultRequestOptions(RequestOptionsFactory)
   */
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setDefaultRequestOptions(@NonNull RequestOptionsFactory factory) {
    this.defaultRequestOptionsFactory = Preconditions.checkNotNull(factory);
    return this;
  }

  /**
   * Sets the default {@link TransitionOptions} to use when starting a request that will load a
   * resource with the given {@link Class}.
   *
   * <p>It's preferable but not required for the requested resource class to match the resource
   * class applied here as long as the resource class applied here is assignable from the requested
   * resource class. For example you can set a default transition for {@link
   * android.graphics.drawable.Drawable} and that default transition will be used if you
   * subsequently start requests for specific {@link android.graphics.drawable.Drawable} types like
   * {@link com.bumptech.glide.load.resource.gif.GifDrawable} or {@link
   * android.graphics.drawable.BitmapDrawable}. Specific types are always preferred so if you
   * register a default transition for both {@link android.graphics.drawable.Drawable} and {@link
   * android.graphics.drawable.BitmapDrawable} and then start a request for {@link
   * android.graphics.drawable.BitmapDrawable}s, the transition you registered for {@link
   * android.graphics.drawable.BitmapDrawable}s will be used.
   */
  // Public API.
  @SuppressWarnings("unused")
  @NonNull
  @CanIgnoreReturnValue
  public <T> GlideBuilder setDefaultTransitionOptions(
      @NonNull Class<T> clazz, @Nullable TransitionOptions<?, T> options) {
    defaultTransitionOptions.put(clazz, options);
    return this;
  }

  /**
   * Sets the {@link MemorySizeCalculator} to use to calculate maximum sizes for default {@link
   * MemoryCache MemoryCaches} and/or default {@link BitmapPool BitmapPools}.
   *
   * @see #setMemorySizeCalculator(MemorySizeCalculator)
   * @param builder The builder to use (will not be modified).
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("unused")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setMemorySizeCalculator(@NonNull MemorySizeCalculator.Builder builder) {
    return setMemorySizeCalculator(builder.build());
  }

  /**
   * Sets the {@link MemorySizeCalculator} to use to calculate maximum sizes for default {@link
   * MemoryCache MemoryCaches} and/or default {@link BitmapPool BitmapPools}.
   *
   * <p>The given {@link MemorySizeCalculator} will not affect custom pools or caches provided via
   * {@link #setBitmapPool(BitmapPool)} or {@link #setMemoryCache(MemoryCache)}.
   *
   * @param calculator The calculator to use.
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setMemorySizeCalculator(@Nullable MemorySizeCalculator calculator) {
    this.memorySizeCalculator = calculator;
    return this;
  }

  /**
   * Sets the {@link com.bumptech.glide.manager.ConnectivityMonitorFactory} to use to notify {@link
   * com.bumptech.glide.RequestManager} of connectivity events. If not set {@link
   * com.bumptech.glide.manager.DefaultConnectivityMonitorFactory} would be used.
   *
   * @param factory The factory to use
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("unused")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setConnectivityMonitorFactory(@Nullable ConnectivityMonitorFactory factory) {
    this.connectivityMonitorFactory = factory;
    return this;
  }

  /**
   * Sets a log level constant from those in {@link Log} to indicate the desired log verbosity.
   *
   * <p>The level must be one of {@link Log#VERBOSE}, {@link Log#DEBUG}, {@link Log#INFO}, {@link
   * Log#WARN}, or {@link Log#ERROR}.
   *
   * <p>{@link Log#VERBOSE} means one or more lines will be logged per request, including timing
   * logs and failures. {@link Log#DEBUG} means at most one line will be logged per successful
   * request, including timing logs, although many lines may be logged for failures including
   * multiple complete stack traces. {@link Log#INFO} means failed loads will be logged including
   * multiple complete stack traces, but successful loads will not be logged at all. {@link
   * Log#WARN} means only summaries of failed loads will be logged. {@link Log#ERROR} means only
   * exceptional cases will be logged.
   *
   * <p>All logs will be logged using the 'Glide' tag.
   *
   * <p>Many other debugging logs are available in individual classes. The log level supplied here
   * only controls a small set of informative and well formatted logs. Users wishing to debug
   * certain aspects of the library can look for individual <code>TAG</code> variables at the tops
   * of classes and use <code>adb shell setprop log.tag.TAG</code> to enable or disable any relevant
   * tags.
   *
   * @param logLevel The log level to use from {@link Log}.
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("unused")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setLogLevel(int logLevel) {
    if (logLevel < Log.VERBOSE || logLevel > Log.ERROR) {
      throw new IllegalArgumentException(
          "Log level must be one of Log.VERBOSE, Log.DEBUG," + " Log.INFO, Log.WARN, or Log.ERROR");
    }
    this.logLevel = logLevel;
    return this;
  }

  /**
   * If set to {@code true}, allows Glide to re-capture resources that are loaded into {@link
   * com.bumptech.glide.request.target.Target}s which are subsequently de-referenced and garbage
   * collected without being cleared.
   *
   * <p>Defaults to {@code false}.
   *
   * <p>Glide's resource re-use system is permissive, which means that's acceptable for callers to
   * load resources into {@link com.bumptech.glide.request.target.Target}s and then never clear the
   * {@link com.bumptech.glide.request.target.Target}. To do so, Glide uses {@link
   * java.lang.ref.WeakReference}s to track resources that belong to {@link
   * com.bumptech.glide.request.target.Target}s that haven't yet been cleared. Setting this method
   * to {@code true} allows Glide to also maintain a hard reference to the underlying resource so
   * that if the {@link com.bumptech.glide.request.target.Target} is garbage collected, Glide can
   * return the underlying resource to its memory cache so that subsequent requests will not
   * unexpectedly re-load the resource from disk or source. As a side affect, it will take the
   * system slightly longer to garbage collect the underlying resource because the weak reference
   * has to be cleared and processed before the hard reference is removed. As a result, setting this
   * method to {@code true} may transiently increase the memory usage of an application.
   *
   * <p>Leaving this method at the default {@code false} value will allow the platform to garbage
   * collect resources more quickly, but will lead to unexpected memory cache misses if callers load
   * resources into {@link com.bumptech.glide.request.target.Target}s but never clear them.
   *
   * <p>If you set this method to {@code true} you <em>must not</em> call {@link Bitmap#recycle()}
   * or mutate any Bitmaps returned by Glide. If this method is set to {@code false}, recycling or
   * mutating Bitmaps is inefficient but safe as long as you do not clear the corresponding {@link
   * com.bumptech.glide.request.target.Target} used to load the {@link Bitmap}. However, if you set
   * this method to {@code true} and recycle or mutate any returned {@link Bitmap}s or other mutable
   * resources, Glide may recover those resources and attempt to use them later on, resulting in
   * crashes, graphical corruption or undefined behavior.
   *
   * <p>Regardless of what value this method is set to, it's always good practice to clear {@link
   * com.bumptech.glide.request.target.Target}s when you're done with the corresponding resource.
   * Clearing {@link com.bumptech.glide.request.target.Target}s allows Glide to maximize resource
   * re-use, minimize memory overhead and minimize unexpected behavior resulting from edge cases. If
   * you use {@link RequestManager#clear(Target)}, calling {@link Bitmap#recycle()} or mutating
   * {@link Bitmap}s is not only unsafe, it's also totally unnecessary and should be avoided. In all
   * cases, prefer {@link RequestManager#clear(Target)} to {@link Bitmap#recycle()}.
   *
   * @return This builder.
   */
  // Public API.
  @SuppressWarnings("unused")
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder setIsActiveResourceRetentionAllowed(
      boolean isActiveResourceRetentionAllowed) {
    this.isActiveResourceRetentionAllowed = isActiveResourceRetentionAllowed;
    return this;
  }

  /**
   * Adds a global {@link RequestListener} that will be added to every request started with Glide.
   *
   * <p>Multiple {@link RequestListener}s can be added here, in {@link RequestManager} scopes or to
   * individual {@link RequestBuilder}s. {@link RequestListener}s are called in the order they're
   * added. Even if an earlier {@link RequestListener} returns {@code true} from {@link
   * RequestListener#onLoadFailed(GlideException, Object, Target, boolean)} or {@link
   * RequestListener#onResourceReady(Object, Object, Target, DataSource, boolean)}, it will not
   * prevent subsequent {@link RequestListener}s from being called.
   *
   * <p>Because Glide requests can be started for any number of individual resource types, any
   * listener added here has to accept any generic resource type in {@link
   * RequestListener#onResourceReady(Object, Object, Target, DataSource, boolean)}. If you must base
   * the behavior of the listener on the resource type, you will need to use {@code instanceof} to
   * do so. It's not safe to cast resource types without first checking with {@code instanceof}.
   */
  @NonNull
  @CanIgnoreReturnValue
  public GlideBuilder addGlobalRequestListener(@NonNull RequestListener<Object> listener) {
    if (defaultRequestListeners == null) {
      defaultRequestListeners = new ArrayList<>();
    }
    defaultRequestListeners.add(listener);
    return this;
  }

  /**
   * Set to {@code true} to make Glide populate {@link
   * com.bumptech.glide.load.engine.GlideException#setOrigin(Exception)} for failed requests.
   *
   * <p>The exception set by this method is not printed by {@link GlideException} and can only be
   * viewed via a {@link RequestListener} that reads the field via {@link
   * GlideException#getOrigin()}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setLogRequestOrigins(boolean isEnabled) {
    glideExperimentsBuilder.update(new LogRequestOrigins(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make Glide use {@link android.graphics.ImageDecoder} when decoding
   * {@link Bitmap}s on Android P and higher.
   *
   * <p>Calls to this method on versions of Android less than Q are ignored. Although ImageDecoder
   * was added in Android O a bug prevents it from scaling images with exif orientations until Q.
   * See b/136096254.
   *
   * <p>Specifically {@link android.graphics.ImageDecoder} will be used in place of {@link
   * com.bumptech.glide.load.resource.bitmap.Downsampler} and {@link android.graphics.BitmapFactory}
   * to decode {@link Bitmap}s. GIFs, resources, and all other types of {@link
   * android.graphics.drawable.Drawable}s are not affected by this flag.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   *
   * <p>When this flag is enabled, Bitmap's will not be re-used when decoding images, though they
   * may still be used as part of {@link com.bumptech.glide.load.Transformation}s because {@link
   * android.graphics.ImageDecoder} does not support Bitmap re-use.
   *
   * <p>When this flag is enabled {@link
   * com.bumptech.glide.load.resource.bitmap.Downsampler#FIX_BITMAP_SIZE_TO_REQUESTED_DIMENSIONS} is
   * ignored. All other {@link com.bumptech.glide.load.resource.bitmap.Downsampler} flags are
   * obeyed, although there may be subtle behavior differences because many options are subject to
   * the whims of {@link android.graphics.BitmapFactory} and {@link android.graphics.ImageDecoder}
   * which may not agree.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setImageDecoderEnabledForBitmaps(boolean isEnabled) {
    glideExperimentsBuilder.update(
        new EnableImageDecoderForBitmaps(),
        /* isEnabled= */ isEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
    return this;
  }

  /**
   * Set to {@code true} to make Glide use {@link android.graphics.ImageDecoder} when decoding
   * {@link Bitmap}s from local {@link android.net.Uri}s on Android Q and higher.
   *
   * <p>This functionality is also guarded by {@link #setImageDecoderEnabledForBitmaps(boolean)} and
   * will only be active if that flag is also enabled.
   *
   * <p>Calls to this method on versions of Android less than Q are ignored.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setUriImageDecoderEnabled(boolean isEnabled) {
    glideExperimentsBuilder.update(
        new EnableUriImageDecoder(),
        /* isEnabled= */ isEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
    return this;
  }

  /**
   * Set to {@code true} to prioritize {@link android.os.ParcelFileDescriptor} and {@link
   * android.content.res.AssetFileDescriptor} loaders over {@link java.io.InputStream} loaders, and
   * decode {@link Bitmap}s from {@link android.os.ParcelFileDescriptor}s and {@link
   * android.content.res.AssetFileDescriptor}s using {@link android.graphics.ImageDecoder} on
   * Android Q and higher.
   *
   * <p>When enabled, {@link android.graphics.ImageDecoder} based {@link Bitmap} decoders only
   * reject requests with a positive {@link
   * com.bumptech.glide.load.resource.bitmap.VideoDecoder#TARGET_FRAME}, so that requests with
   * {@code frame(0)} are still decoded when the source is a still image.
   *
   * <p>This functionality is also guarded by {@link #setImageDecoderEnabledForBitmaps(boolean)} and
   * will only be active if that flag is also enabled.
   *
   * <p>Calls to this method on versions of Android less than Q are ignored.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setPrioritizeFileDescriptorOverInputStream(boolean isEnabled) {
    glideExperimentsBuilder.update(
        new PrioritizeFileDescriptorOverInputStream(),
        /* isEnabled= */ isEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
    return this;
  }

  /**
   * Set to {@code true} to make Glide use a heap buffer instead of a direct buffer when decoding
   * {@link Bitmap}s from an {@link java.io.InputStream} using {@link
   * android.graphics.ImageDecoder}.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setUseHeapBufferForImageDecoderWithInputStream(boolean isEnabled) {
    glideExperimentsBuilder.update(new UseHeapBufferForImageDecoderWithInputStream(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make Glide pool intermediate reading buffers and allocate precisely one
   * tailored {@link java.nio.ByteBuffer} using {@link ArrayPool} when decoding from an {@link
   * java.io.InputStream} via {@link android.graphics.ImageDecoder}.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setUseArrayPoolForImageDecoderByteBufferAllocation(boolean isEnabled) {
    glideExperimentsBuilder.update(
        new UseArrayPoolForImageDecoderByteBufferAllocation(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to enable direct {@link java.nio.ByteBuffer} decoding instead of wrapping
   * buffers in an {@link java.io.InputStream}. Disabled by default.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setEnableDirectByteBufferDecoding(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableDirectByteBufferDecoding(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to fix allocating twice as much space as necessary for RGB_565 images.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetEnableRgb565DownsamplerFix(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableRgb565DownsamplerFix(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to inspect EXIF orientation in {@link ImageDecoder} and decode rotated
   * images in software to avoid GPU readbacks and decode overhead.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setRespectExifOrientationInImageDecoder(boolean isEnabled) {
    glideExperimentsBuilder.update(new RespectExifOrientationInImageDecoder(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to decode {@link InputStream} sources with {@link
   * android.graphics.BitmapFactory} even when {@link ImageDecoder} is enabled for bitmaps.
   *
   * <p>{@link ImageDecoder} cannot read from a stream, so decoding an {@link InputStream} with it
   * requires copying the entire encoded image into a contiguous {@link java.nio.ByteBuffer} first,
   * which can exhaust the Java heap on large images. With this flag enabled {@link ImageDecoder} is
   * used only for sources it can read in place ({@link java.io.File}, {@link
   * android.os.ParcelFileDescriptor}, {@link android.net.Uri} and {@link java.nio.ByteBuffer}) and
   * streams fall back to {@link android.graphics.BitmapFactory}, which reads incrementally in
   * native code.
   *
   * <p>This flag is experimental and may be removed without deprecation in a future version.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setUseBitmapFactoryForInputStreamsWithImageDecoder(boolean isEnabled) {
    glideExperimentsBuilder.update(
        new UseBitmapFactoryForInputStreamsWithImageDecoder(), isEnabled);
    return this;
  }

  /**
   * Override the OS thread priority of threads created in {@code
   * com.bumptech.glide.load.engine.executor.GlideExecutor.DefaultThreadFactory} with {@link
   * com.bumptech.glide.load.engine.DecodeJob#GLIDE_THREAD_PRIORITY_OVERRIDE} Glide Option.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setOverrideGlideThreadPriority(boolean isEnabled) {
    glideExperimentsBuilder.update(new OverrideGlideThreadPriority(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make Glide use {@code
   * android.provider.MediaStore#openAssetFileDescriptor(ContentResolver, Uri, String,
   * CancellationSignal)} when opening {@link android.provider.MediaStore#AUTHORITY} content URIs
   * when it is available.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setUseMediaStoreOpenFileApisIfPossible(boolean isEnabled) {
    glideExperimentsBuilder.update(new UseMediaStoreOpenFileApisIfPossible(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make Glide use {@link MemoryCategory} to set the memory category when
   * the app is in the background.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder setMemoryCategoryInBackground(MemoryCategory memoryCategory) {
    glideExperimentsBuilder.add(new MemoryCategoryInBackground(memoryCategory));
    return this;
  }

  /**
   * Sets whether Glide triggers {@link #setMemoryCategoryInBackground(MemoryCategory)} on {@link
   * android.content.ComponentCallbacks2#TRIM_MEMORY_UI_HIDDEN} (level 20) in addition to higher
   * levels.
   *
   * <p>This experimental change ensures that applications configured with {@link
   * #setMemoryCategoryInBackground(MemoryCategory)} properly reduce memory usage as soon as the app
   * moves to the background.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetEnableTrimMemoryOnUiHidden(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableTrimMemoryOnUiHidden(), isEnabled);
    return this;
  }

  /**
   * Sets whether Glide trims its {@link MemoryCache}, {@link BitmapPool}, and {@link ArrayPool} and
   * applies {@link #setMemoryCategoryInBackground(MemoryCategory)} directly from {@link
   * android.app.Application.ActivityLifecycleCallbacks} whenever all started Activities and
   * Glide-tracked lifecycles stop (not changing configurations) or when Glide initializes without a
   * foreground or visible Activity.
   *
   * <p>The trim and background memory category transition are posted to the main thread so
   * back-to-back Activity transitions in the same looper turn do not wipe caches, and are cancelled
   * if an Activity starts or resumes before execution.
   *
   * <p>Android's {@code AppProfiler} suppresses {@link
   * android.content.ComponentCallbacks2#onTrimMemory(int)} with {@link
   * android.content.ComponentCallbacks2#TRIM_MEMORY_UI_HIDDEN} while a Foreground Service keeps the
   * process state above {@code PROCESS_STATE_IMPORTANT_BACKGROUND} or when the process cold-starts
   * into a Foreground Service with zero Activities. Enabling this option allows Glide to reclaim
   * foreground-sized caches as soon as the UI is no longer started and restore normal capacity when
   * an Activity starts or resumes, independent of {@link
   * #experimentalSetEnableTrimMemoryOnUiHidden(boolean)}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetTrimMemoryWithoutOsUiHidden(boolean isEnabled) {
    glideExperimentsBuilder.update(new TrimMemoryWithoutOsUiHidden(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make Glide trim its {@link BitmapPool} and {@link ArrayPool} again after
   * the resources that {@link Glide#trimMemory(int)} or {@link Glide#clearMemory()} evicted from
   * the {@link MemoryCache} have been recycled.
   *
   * <p>Resources evicted from the {@link MemoryCache} are recycled in a later main thread message,
   * which returns their {@link Bitmap}s (and, for animated GIFs, their decoder buffers) to the
   * pools after the pools were already trimmed. Without this fix, the pools can be refilled right
   * after {@link android.content.ComponentCallbacks2#TRIM_MEMORY_RUNNING_CRITICAL}, {@link
   * android.content.ComponentCallbacks2#TRIM_MEMORY_UI_HIDDEN} or a higher level trimmed them, or
   * {@link Glide#clearMemory()} (for example from {@link
   * android.content.ComponentCallbacks#onLowMemory()}) cleared them. This includes resources
   * evicted when {@link #setMemoryCategoryInBackground(MemoryCategory)} shrinks the memory cache
   * right after such a trim.
   *
   * <p>Defaults to {@code false}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetEnableBitmapPoolRefillAfterTrimFix(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableBitmapPoolRefillAfterTrimFix(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make Glide scale the maximum sizes of its {@link MemoryCache} and {@link
   * BitmapPool} with the pixel area of the app's currently started windows.
   *
   * <p>By default {@link MemorySizeCalculator} sizes the memory cache and bitmap pool once, from
   * the Application's display metrics when Glide is initialized. With this option, Glide scales the
   * calculator's unclamped screen-based target by the effective pixel area of started
   * non-picture-in-picture windows divided by that initial display area, and then clamps the result
   * to {@link MemorySizeCalculator#getMemoryCacheAndBitmapPoolSizeLimit()}. On Android 11 (API
   * level 30) and higher, the effective area is the exact geometric union of started window bounds
   * per display, summed across displays (handling side-by-side Activity embedding without
   * undercounting and overlapping translucent Activities without double-counting). On older
   * versions, the area of the largest started window is used instead.
   *
   * <p>The multiplier is re-computed when an Activity starts or stops, when an Activity that
   * started before Glide was initialized is first used with Glide, and after configuration changes
   * of the application or, on Android 12 (API level 31) and higher for apps that target it, of a
   * started Activity. On older versions, a window resize that is only delivered to an Activity that
   * handles configuration changes itself takes effect the next time an Activity starts or stops.
   *
   * <p>Only the window multiplier is capped by {@link
   * MemorySizeCalculator#getMemoryCacheAndBitmapPoolSizeLimit()}. The current {@link
   * MemoryCategory} is applied on top, so {@link MemoryCategory#HIGH} can exceed that limit, as it
   * can without this option. Multiplier changes smaller than 10% are ignored to avoid churning the
   * caches, and the sizes are kept while no window is started.
   *
   * <p>This option has no effect if a {@link MemoryCache} or {@link BitmapPool} is set with {@link
   * #setMemoryCache(MemoryCache)} or {@link #setBitmapPool(BitmapPool)}.
   *
   * <p>Defaults to {@code false}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetEnableWindowAwareMemorySizing(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableWindowAwareMemorySizing(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make loads skip an active resource that no request holds anymore,
   * instead of acquiring it again. The load then falls through to the memory cache.
   *
   * <p>This avoids "Cannot recycle a resource while it is still acquired" crashes. See
   * https://github.com/bumptech/glide/issues/5782.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetEnableActiveResourceReleaseRaceFix(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableActiveResourceReleaseRaceFix(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to release the {@code EngineJob} lock before calling request callbacks when
   * a load finishes or fails, instead of holding it while the callbacks run.
   *
   * <p>Callbacks can start or clear other loads, which locks {@code Engine} and then an {@code
   * EngineJob}. Holding the {@code EngineJob} lock while calling them takes those locks in the
   * opposite order, which can deadlock when callbacks run on Glide's background threads, for
   * example with {@link RequestBuilder#submit()} or a direct callback executor. See
   * https://github.com/bumptech/glide/issues/5617.
   *
   * <p>Defaults to {@code false}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetReleaseEngineJobLockBeforeCallbacks(boolean isEnabled) {
    glideExperimentsBuilder.update(new ReleaseEngineJobLockBeforeCallbacks(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to clear and pause the full request before the thumbnail request in {@link
   * com.bumptech.glide.request.ThumbnailRequestCoordinator} and deliver any deferred {@link
   * com.bumptech.glide.request.target.Target#onLoadCleared(android.graphics.drawable.Drawable)}
   * notification when {@code clear()} is called after {@code pause()}.
   *
   * <p>This prevents {@code ThumbnailRequestCoordinator} from releasing or recycling a displayed
   * thumbnail resource before notifying the target.
   *
   * <p>Defaults to {@code false}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetEnableThumbnailClearAfterPauseFix(boolean isEnabled) {
    glideExperimentsBuilder.update(new EnableThumbnailClearAfterPauseFix(), isEnabled);
    return this;
  }

  /**
   * Enables clearing active requests and releasing Bitmaps in Compose {@code GlidePainter} when the
   * host {@code LifecycleOwner} transitions below {@code Lifecycle.State.STARTED} (i.e. {@code
   * ON_STOP}).
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetClearGlidePainterOnStop(boolean isEnabled) {
    glideExperimentsBuilder.update(new ClearGlidePainterOnStop(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to make {@link RequestBuilder#load(Object)} delegate to {@link
   * RequestBuilder#load(Bitmap)}, {@link RequestBuilder#load(android.graphics.drawable.Drawable)},
   * or {@link RequestBuilder#load(byte[])} when the runtime model is a {@link Bitmap}, {@link
   * android.graphics.drawable.Drawable}, or {@code byte[]}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetUseTypedLoadForInMemoryObjects(boolean isEnabled) {
    glideExperimentsBuilder.update(new UseTypedLoadForInMemoryObjects(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to strip sensitive headers ({@code Authorization}, {@code
   * Proxy-Authorization}, {@code Cookie}, {@code Cookie2}) on cross-origin redirects when {@link
   * com.bumptech.glide.load.data.HttpUrlFetcher} handles redirects manually.
   *
   * <p>Defaults to {@code true}.
   *
   * <p>This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetStripSensitiveHeadersOnCrossOriginRedirects(
      boolean isEnabled) {
    glideExperimentsBuilder.update(new StripSensitiveHeadersOnCrossOriginRedirects(), isEnabled);
    return this;
  }

  /**
   * Set to {@code true} to call {@link
   * com.bumptech.glide.load.engine.ExperimentalPeekableResource#peek()} instead of {@link
   * com.bumptech.glide.load.engine.Resource#get()} when Glide only needs to inspect a decoded
   * resource before delivering it, including in optional {@link
   * com.bumptech.glide.load.resource.bitmap.DrawableTransformation} checks.
   *
   * <p>Defaults to {@code false}. This is an experimental API that may be removed in the future.
   */
  @CanIgnoreReturnValue
  public GlideBuilder experimentalSetPeekResourceForDecoding(boolean isEnabled) {
    glideExperimentsBuilder.update(new PeekResourceForDecoding(), isEnabled);
    return this;
  }

  /**
   * @deprecated This method does nothing. It will be hard coded and removed in a future release
   *     without further warning.
   */
  @Deprecated
  @CanIgnoreReturnValue
  public GlideBuilder setPreserveGainmapAndColorSpaceForTransformations(boolean isEnabled) {
    return this;
  }

  /**
   * @deprecated This method does nothing. It will be hard coded and removed in a future release
   *     without further warning.
   */
  @Deprecated
  @CanIgnoreReturnValue
  public GlideBuilder setEnableHardwareGainmapFixOnU(boolean isEnabled) {
    return this;
  }

  /**
   * @deprecated This method does nothing. It will be hard coded and removed in a future release
   *     without further warning.
   */
  @Deprecated
  @CanIgnoreReturnValue
  public GlideBuilder setDisableHardwareBitmapsOnO(boolean disableHardwareBitmapsOnO) {
    return this;
  }

  void setRequestManagerFactory(@Nullable RequestManagerFactory factory) {
    this.requestManagerFactory = factory;
  }

  // For testing.
  @CanIgnoreReturnValue
  GlideBuilder setEngine(Engine engine) {
    this.engine = engine;
    return this;
  }

  @NonNull
  Glide build(
      @NonNull Context context,
      List<GlideModule> manifestModules,
      AppGlideModule annotationGeneratedGlideModule) {
    if (sourceExecutor == null) {
      sourceExecutor = GlideExecutor.newSourceExecutor();
    }

    if (diskCacheExecutor == null) {
      diskCacheExecutor = GlideExecutor.newDiskCacheExecutor();
    }

    if (animationExecutor == null) {
      animationExecutor = GlideExecutor.newAnimationExecutor();
    }

    if (sourceUnlimitedExecutor == null) {
      sourceUnlimitedExecutor = GlideExecutor.newUnlimitedSourceExecutor();
    }

    if (memorySizeCalculator == null) {
      memorySizeCalculator = new MemorySizeCalculator.Builder(context).build();
    }

    if (connectivityMonitorFactory == null) {
      connectivityMonitorFactory = new DefaultConnectivityMonitorFactory();
    }

    boolean isMemorySizedByCalculator = bitmapPool == null && memoryCache == null;

    if (bitmapPool == null) {
      int size = memorySizeCalculator.getBitmapPoolSize();
      if (size > 0) {
        bitmapPool = new LruBitmapPool(size);
      } else {
        bitmapPool = new BitmapPoolAdapter();
      }
    }

    if (arrayPool == null) {
      arrayPool = new LruArrayPool(memorySizeCalculator.getArrayPoolSizeInBytes());
    }

    if (memoryCache == null) {
      memoryCache = new LruResourceCache(memorySizeCalculator.getMemoryCacheSize());
    }

    if (diskCacheFactory == null) {
      diskCacheFactory = new InternalCacheDiskCacheFactory(context);
    }

    if (engine == null) {
      engine =
          new Engine(
              memoryCache,
              diskCacheFactory,
              diskCacheExecutor,
              sourceExecutor,
              sourceUnlimitedExecutor,
              animationExecutor,
              isActiveResourceRetentionAllowed);
    }

    if (defaultRequestListeners == null) {
      defaultRequestListeners = Collections.emptyList();
    } else {
      defaultRequestListeners = Collections.unmodifiableList(defaultRequestListeners);
    }

    GlideExperiments experiments = glideExperimentsBuilder.build();
    RequestManagerRetriever requestManagerRetriever =
        new RequestManagerRetriever(requestManagerFactory);

    WindowAwareMemorySizer windowAwareMemorySizer = null;
    if (experiments.isEnabled(EnableWindowAwareMemorySizing.class)) {
      if (isMemorySizedByCalculator) {
        windowAwareMemorySizer = WindowAwareMemorySizer.create(context, memorySizeCalculator);
      } else if (Log.isLoggable(TAG, Log.WARN)) {
        Log.w(
            TAG,
            "Window aware memory sizing is disabled because a custom MemoryCache or BitmapPool"
                + " was set");
      }
    }

    return new Glide(
        context,
        engine,
        memoryCache,
        bitmapPool,
        arrayPool,
        requestManagerRetriever,
        connectivityMonitorFactory,
        logLevel,
        defaultRequestOptionsFactory,
        defaultTransitionOptions,
        defaultRequestListeners,
        manifestModules,
        annotationGeneratedGlideModule,
        experiments,
        windowAwareMemorySizer);
  }

  static final class ManualOverrideHardwareBitmapMaxFdCount implements Experiment {

    final int fdCount;

    ManualOverrideHardwareBitmapMaxFdCount(int fdCount) {
      this.fdCount = fdCount;
    }
  }

  static final class EnableImageDecoderForBitmaps implements Experiment {}

  static final class EnableUriImageDecoder implements Experiment {}

  static final class PrioritizeFileDescriptorOverInputStream implements Experiment {}

  /** See {@link #setUseHeapBufferForImageDecoderWithInputStream(boolean)}. */
  public static final class UseHeapBufferForImageDecoderWithInputStream implements Experiment {}

  /** See {@link #setUseArrayPoolForImageDecoderByteBufferAllocation(boolean)}. */
  public static final class UseArrayPoolForImageDecoderByteBufferAllocation implements Experiment {}

  /** See {@link #setEnableDirectByteBufferDecoding(boolean)}. */
  public static final class EnableDirectByteBufferDecoding implements Experiment {}

  /** See {@link #experimentalSetEnableRgb565DownsamplerFix(boolean)}. */
  public static final class EnableRgb565DownsamplerFix implements Experiment {}

  /** See {@link #setRespectExifOrientationInImageDecoder(boolean)}. */
  public static final class RespectExifOrientationInImageDecoder implements Experiment {}

  /** See {@link #setUseBitmapFactoryForInputStreamsWithImageDecoder(boolean)}. */
  public static final class UseBitmapFactoryForInputStreamsWithImageDecoder implements Experiment {}

  /** See {@link #experimentalSetEnableTrimMemoryOnUiHidden(boolean)}. */
  public static final class EnableTrimMemoryOnUiHidden implements Experiment {}

  /** See {@link #experimentalSetTrimMemoryWithoutOsUiHidden(boolean)}. */
  public static final class TrimMemoryWithoutOsUiHidden implements Experiment {}

  /** See {@link #experimentalSetEnableBitmapPoolRefillAfterTrimFix(boolean)}. */
  public static final class EnableBitmapPoolRefillAfterTrimFix implements Experiment {}

  /** See {@link #experimentalSetEnableWindowAwareMemorySizing(boolean)}. */
  public static final class EnableWindowAwareMemorySizing implements Experiment {}

  /** See {@link #experimentalSetEnableActiveResourceReleaseRaceFix(boolean)}. */
  public static final class EnableActiveResourceReleaseRaceFix implements Experiment {}

  /** See {@link #experimentalSetEnableThumbnailClearAfterPauseFix(boolean)}. */
  public static final class EnableThumbnailClearAfterPauseFix implements Experiment {}

  /** See {@link #experimentalSetReleaseEngineJobLockBeforeCallbacks(boolean)}. */
  public static final class ReleaseEngineJobLockBeforeCallbacks implements Experiment {}

  /** See {@link #experimentalSetClearGlidePainterOnStop(boolean)}. */
  public static final class ClearGlidePainterOnStop implements Experiment {}

  /** See {@link #experimentalSetUseTypedLoadForInMemoryObjects(boolean)}. */
  public static final class UseTypedLoadForInMemoryObjects implements Experiment {}

  /** See {@link #experimentalSetStripSensitiveHeadersOnCrossOriginRedirects(boolean)}. */
  public static final class StripSensitiveHeadersOnCrossOriginRedirects implements Experiment {}

  /** See {@link #experimentalSetPeekResourceForDecoding(boolean)}. */
  public static final class PeekResourceForDecoding implements Experiment {}

  /** See {@link #setLogRequestOrigins(boolean)}. */
  public static final class LogRequestOrigins implements Experiment {}

  /** See {@link #setOverrideGlideThreadPriority(boolean)}. */
  public static final class OverrideGlideThreadPriority implements Experiment {}

  /** See {@link #setUseMediaStoreOpenFileApisIfPossible(boolean)}. */
  public static final class UseMediaStoreOpenFileApisIfPossible implements Experiment {}

  /** See {@link #setMemoryCategoryInBackground(MemoryCategory)}. */
  public static final class MemoryCategoryInBackground implements Experiment {
    private final MemoryCategory memoryCategory;

    MemoryCategoryInBackground(MemoryCategory memoryCategory) {
      this.memoryCategory = memoryCategory;
    }

    public MemoryCategory value() {
      return memoryCategory;
    }
  }
}
