package com.bumptech.glide.integration.avif;

import android.graphics.Bitmap;
import android.graphics.Bitmap.Config;
import android.util.Log;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.ImageHeaderParserUtils;
import com.bumptech.glide.load.Option;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy;
import com.bumptech.glide.load.resource.bitmap.Downsampler;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.Preconditions;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;
import org.aomedia.avif.android.AvifDecoder;
import org.aomedia.avif.android.AvifDecoder.Info;

/** A Glide {@link ResourceDecoder} capable of decoding Avif images. */
public final class AvifByteBufferBitmapDecoder implements ResourceDecoder<ByteBuffer, Bitmap> {
  private static final String TAG = "AvifBitmapDecoder";

  /**
   * Whether to decode images at the size Glide requests, scaled by {@link
   * DownsampleStrategy#OPTION} as {@link Downsampler} does for other formats, instead of at their
   * full encoded size. Images are only scaled down, never up. libavif scales the YUV planes before
   * converting them to RGB, so the full-size {@link Bitmap} is never allocated.
   *
   * <p>Defaults to {@code false}.
   */
  public static final Option<Boolean> DOWNSAMPLE =
      Option.memory(
          "com.bumptech.glide.integration.avif.AvifByteBufferBitmapDecoder.Downsample", false);

  // avifImageScale() can't scale images wider or taller than this.
  private static final int MAX_SCALABLE_DIMENSION = 16384;

  private final List<ImageHeaderParser> parsers;
  private final BitmapPool bitmapPool;

  public AvifByteBufferBitmapDecoder(BitmapPool bitmapPool) {
    this(Collections.singletonList(new DefaultImageHeaderParser()), bitmapPool);
  }

  public AvifByteBufferBitmapDecoder(List<ImageHeaderParser> parsers, BitmapPool bitmapPool) {
    this.parsers = Preconditions.checkNotNull(parsers);
    this.bitmapPool = Preconditions.checkNotNull(bitmapPool);
  }

  private ByteBuffer maybeCopyBuffer(ByteBuffer source) {
    // Native calls can only access ByteBuffer if isDirect() is true and read from base address 0.
    // Slice direct buffers with non-zero position so JNI receives the offset base address, and copy
    // remaining bytes for non-direct buffers.
    if (source.isDirect()) {
      return source.position() == 0 ? source : source.slice();
    }
    ByteBuffer sourceCopy = ByteBuffer.allocateDirect(source.remaining());
    sourceCopy.put(source.slice());
    sourceCopy.flip();
    return sourceCopy;
  }

  @Override
  @Nullable
  public Resource<Bitmap> decode(ByteBuffer source, int width, int height, Options options) {
    ByteBuffer sourceCopy = maybeCopyBuffer(source);
    Info info = new Info();
    if (!AvifDecoder.getInfo(sourceCopy, sourceCopy.remaining(), info)) {
      if (Log.isLoggable(TAG, Log.ERROR)) {
        Log.e(TAG, "Requested to decode byte buffer which cannot be handled by AvifDecoder");
      }
      return null;
    }
    Bitmap.Config config;
    if (options.get(Downsampler.DECODE_FORMAT) == DecodeFormat.PREFER_RGB_565) {
      config = Config.RGB_565;
    } else {
      config = (info.depth == 8) ? Config.ARGB_8888 : Config.RGBA_F16;
    }
    int outWidth = info.width;
    int outHeight = info.height;
    if (Boolean.TRUE.equals(options.get(DOWNSAMPLE))) {
      float scaleFactor =
          getDownsampleScaleFactor(
              info.width, info.height, width, height, options.get(DownsampleStrategy.OPTION));
      if (scaleFactor < 1f) {
        outWidth = Math.max(1, round(scaleFactor * info.width));
        outHeight = Math.max(1, round(scaleFactor * info.height));
      }
    }
    Bitmap bitmap = bitmapPool.get(outWidth, outHeight, config);
    if (!AvifDecoder.decode(sourceCopy, sourceCopy.remaining(), bitmap)) {
      if (Log.isLoggable(TAG, Log.ERROR)) {
        Log.e(TAG, "Failed to decode ByteBuffer as Avif.");
      }
      bitmapPool.put(bitmap);
      return null;
    }
    return BitmapResource.obtain(bitmap, bitmapPool);
  }

  /**
   * Returns the factor to scale a {@code sourceWidth} x {@code sourceHeight} image by for a {@code
   * requestedWidth} x {@code requestedHeight} target, or 1 if it should not be scaled, following
   * the rules of {@link #DOWNSAMPLE}. Public so that other AVIF decoders can apply the same rules.
   */
  public static float getDownsampleScaleFactor(
      int sourceWidth,
      int sourceHeight,
      int requestedWidth,
      int requestedHeight,
      @Nullable DownsampleStrategy strategy) {
    int targetWidth = requestedWidth == Target.SIZE_ORIGINAL ? sourceWidth : requestedWidth;
    int targetHeight = requestedHeight == Target.SIZE_ORIGINAL ? sourceHeight : requestedHeight;
    if (strategy == null
        || sourceWidth <= 0
        || sourceHeight <= 0
        || sourceWidth > MAX_SCALABLE_DIMENSION
        || sourceHeight > MAX_SCALABLE_DIMENSION
        || targetWidth <= 0
        || targetHeight <= 0) {
      return 1f;
    }
    float scaleFactor =
        strategy.getScaleFactor(sourceWidth, sourceHeight, targetWidth, targetHeight);
    return scaleFactor > 0f && scaleFactor < 1f ? scaleFactor : 1f;
  }

  // Matches Downsampler's rounding.
  private static int round(double value) {
    return (int) (value + 0.5d);
  }

  @Override
  public boolean handles(ByteBuffer source, Options options) throws IOException {
    ImageType type = ImageHeaderParserUtils.getType(parsers, source.slice());
    return type.equals(ImageType.AVIF) || type.equals(ImageType.ANIMATED_AVIF);
  }
}
