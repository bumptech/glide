package com.bumptech.glide.load.resource.bitmap;

import android.graphics.Bitmap;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Option;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceEncoder;
import com.bumptech.glide.load.data.BufferedOutputStream;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.util.LogTime;
import com.bumptech.glide.util.Util;
import com.bumptech.glide.util.pool.GlideTrace;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * An {@link com.bumptech.glide.load.ResourceEncoder} that writes {@link android.graphics.Bitmap}s
 * to {@link java.io.OutputStream}s.
 *
 * <p>{@link android.graphics.Bitmap}s that return true from {@link android.graphics.Bitmap#hasAlpha
 * ()}} are written using {@link android.graphics.Bitmap.CompressFormat#PNG} to preserve alpha and
 * all other bitmaps are written using {@link android.graphics.Bitmap.CompressFormat#JPEG}.
 *
 * @see android.graphics.Bitmap#compress(android.graphics.Bitmap.CompressFormat, int,
 *     java.io.OutputStream)
 */
public class BitmapEncoder implements ResourceEncoder<Bitmap> {
  /**
   * An integer option between 0 and 100 that is used as the compression quality.
   *
   * <p>Defaults to 90.
   */
  public static final Option<Integer> COMPRESSION_QUALITY =
      Option.memory("com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionQuality", 90);

  /**
   * An {@link android.graphics.Bitmap.CompressFormat} option used as the format to encode the
   * {@link android.graphics.Bitmap}.
   *
   * <p>Defaults to {@link android.graphics.Bitmap.CompressFormat#JPEG} for images without alpha and
   * {@link android.graphics.Bitmap.CompressFormat#PNG} for images with alpha.
   */
  public static final Option<Bitmap.CompressFormat> COMPRESSION_FORMAT =
      Option.memory("com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionFormat");

  private static final String TAG = "BitmapEncoder";
  private static final int MIN_PIXELS_FOR_OPAQUE_CHECK = 65536;
  private static final int ALPHA_MASK = 0xFF000000;
  @Nullable private final ArrayPool arrayPool;

  public BitmapEncoder(@NonNull ArrayPool arrayPool) {
    this.arrayPool = arrayPool;
  }

  /**
   * @deprecated Use {@link #BitmapEncoder(ArrayPool)} instead.
   */
  @Deprecated
  public BitmapEncoder() {
    arrayPool = null;
  }

  @Override
  public boolean encode(
      @NonNull Resource<Bitmap> resource, @NonNull File file, @NonNull Options options) {
    final Bitmap bitmap = resource.get();
    Bitmap.CompressFormat format = getFormat(bitmap, options);
    GlideTrace.beginSectionFormat(
        "encode: [%dx%d] %s", bitmap.getWidth(), bitmap.getHeight(), format);
    try {
      long start = LogTime.getLogTime();
      int quality = options.get(COMPRESSION_QUALITY);

      boolean success = false;
      OutputStream os = null;
      try {
        os = new FileOutputStream(file);
        if (arrayPool != null) {
          os = new BufferedOutputStream(os, arrayPool);
        }
        bitmap.compress(format, quality, os);
        os.close();
        success = true;
      } catch (IOException e) {
        if (Log.isLoggable(TAG, Log.DEBUG)) {
          Log.d(TAG, "Failed to encode Bitmap", e);
        }
      } finally {
        if (os != null) {
          try {
            os.close();
          } catch (IOException e) {
            // Do nothing.
          }
        }
      }

      if (Log.isLoggable(TAG, Log.VERBOSE)) {
        Log.v(
            TAG,
            "Compressed with type: "
                + format
                + " of size "
                + Util.getBitmapByteSize(bitmap)
                + " in "
                + LogTime.getElapsedMillis(start)
                + ", options format: "
                + options.get(COMPRESSION_FORMAT)
                + ", hasAlpha: "
                + bitmap.hasAlpha());
      }
      return success;
    } finally {
      GlideTrace.endSection();
    }
  }

  private Bitmap.CompressFormat getFormat(Bitmap bitmap, Options options) {
    Bitmap.CompressFormat format = options.get(COMPRESSION_FORMAT);
    if (format != null) {
      return format;
    } else if (bitmap.hasAlpha()) {
      return isOpaqueArgb8888(bitmap) ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
    } else {
      return Bitmap.CompressFormat.JPEG;
    }
  }

  /**
   * Read-only opacity verification for large software ARGB_8888 bitmaps that report {@code
   * hasAlpha() == true}. Avoids 15-20x slower lossless PNG disk-cache compression when every pixel
   * has alpha == 0xFF while remaining strictly read-only on the shared {@link Bitmap}.
   */
  private boolean isOpaqueArgb8888(Bitmap bitmap) {
    if (bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
      return false;
    }
    int width = bitmap.getWidth();
    int height = bitmap.getHeight();
    if (width <= 0 || height <= 0 || (long) width * height < MIN_PIXELS_FOR_OPAQUE_CHECK) {
      return false;
    }
    // Fast 5-pixel corner + center probe exits in <1 us for genuinely transparent assets.
    if ((bitmap.getPixel(0, 0) & ALPHA_MASK) != ALPHA_MASK
        || (bitmap.getPixel(width - 1, 0) & ALPHA_MASK) != ALPHA_MASK
        || (bitmap.getPixel(0, height - 1) & ALPHA_MASK) != ALPHA_MASK
        || (bitmap.getPixel(width - 1, height - 1) & ALPHA_MASK) != ALPHA_MASK
        || (bitmap.getPixel(width >>> 1, height >>> 1) & ALPHA_MASK) != ALPHA_MASK) {
      return false;
    }
    int chunkRows = Math.min(height, Math.max(1, 32768 / width));
    int bufferLen = width * chunkRows;
    int[] pixels = arrayPool != null ? arrayPool.get(bufferLen, int[].class) : new int[bufferLen];
    try {
      for (int y = 0; y < height; y += chunkRows) {
        int rows = Math.min(chunkRows, height - y);
        bitmap.getPixels(pixels, 0, width, 0, y, width, rows);
        int count = width * rows;
        int alphaAnd = ALPHA_MASK;
        for (int i = 0; i < count; i++) {
          alphaAnd &= pixels[i];
        }
        if ((alphaAnd & ALPHA_MASK) != ALPHA_MASK) {
          return false;
        }
      }
      return true;
    } finally {
      if (arrayPool != null) {
        arrayPool.put(pixels);
      }
    }
  }

  @NonNull
  @Override
  public EncodeStrategy getEncodeStrategy(@NonNull Options options) {
    return EncodeStrategy.TRANSFORMED;
  }
}
