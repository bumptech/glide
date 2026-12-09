package com.bumptech.glide.load.resource.bitmap;

import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.ImageDecoder.Source;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.ImageHeaderParserUtils;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.util.ByteBufferUtil;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * {@link InputStream} specific implementation of {@link BitmapImageDecoderResourceDecoder}.
 *
 * <p>{@link ImageDecoder} has no streaming {@link Source}, so this decoder must copy the entire
 * stream into a {@link ByteBuffer} before decoding. Callers that want to avoid that copy should
 * enable {@link com.bumptech.glide.GlideBuilder#setUseBitmapFactoryForInputStreamsWithImageDecoder}
 * so that streams are decoded by {@link StreamBitmapDecoder} and {@link ImageDecoder} is reserved
 * for sources it can read in place ({@link java.io.File}, {@link android.os.ParcelFileDescriptor},
 * {@link android.net.Uri} and {@link ByteBuffer}).
 */
@RequiresApi(api = 28)
public final class InputStreamBitmapImageDecoderResourceDecoder
    implements ResourceDecoder<InputStream, Bitmap> {
  private final BitmapImageDecoderResourceDecoder wrapped;
  private final List<ImageHeaderParser> parsers;
  private final boolean useHeapBuffer;
  @Nullable private final ArrayPool arrayPool;
  private final boolean useArrayPool;
  @Nullable private final ExifOrientationOptionsApplier exifOrientationOptionsApplier;
  private final boolean rejectExplicitVideoFrames;

  public InputStreamBitmapImageDecoderResourceDecoder(
      List<ImageHeaderParser> parsers,
      boolean useHeapBuffer,
      @Nullable ArrayPool arrayPool,
      boolean useArrayPool) {
    this(parsers, useHeapBuffer, arrayPool, useArrayPool, /* respectExifOrientation= */ false);
  }

  public InputStreamBitmapImageDecoderResourceDecoder(
      List<ImageHeaderParser> parsers,
      boolean useHeapBuffer,
      @Nullable ArrayPool arrayPool,
      boolean useArrayPool,
      boolean respectExifOrientation) {
    this(
        parsers,
        useHeapBuffer,
        arrayPool,
        useArrayPool,
        respectExifOrientation,
        /* rejectExplicitVideoFrames= */ false);
  }

  /**
   * @param rejectExplicitVideoFrames {@code true} to return {@code false} from {@link #handles} for
   *     requests with a positive {@link VideoDecoder#TARGET_FRAME}. See {@link
   *     com.bumptech.glide.GlideBuilder#setPrioritizeFileDescriptorOverInputStream(boolean)}.
   */
  public InputStreamBitmapImageDecoderResourceDecoder(
      List<ImageHeaderParser> parsers,
      boolean useHeapBuffer,
      @Nullable ArrayPool arrayPool,
      boolean useArrayPool,
      boolean respectExifOrientation,
      boolean rejectExplicitVideoFrames) {
    this.rejectExplicitVideoFrames = rejectExplicitVideoFrames;
    this.parsers = parsers;
    this.useHeapBuffer = useHeapBuffer;
    this.arrayPool = arrayPool;
    this.useArrayPool = useArrayPool;
    this.exifOrientationOptionsApplier =
        respectExifOrientation ? new ExifOrientationOptionsApplier(parsers, arrayPool) : null;
    this.wrapped =
        new BitmapImageDecoderResourceDecoder(
            /* floorTargetSizeToOnePixel= */ respectExifOrientation);
  }

  @Override
  public boolean handles(@NonNull InputStream source, @NonNull Options options) throws IOException {
    if (rejectExplicitVideoFrames && ImageDecoderSupport.hasExplicitVideoFrame(options)) {
      return false;
    }
    // Decline only when confirmed RAW; null means the stream does not support mark and could not
    // be inspected.
    Boolean hasRawImageHeader = ImageDecoderSupport.hasRawImageHeader(source);
    if (hasRawImageHeader != null && hasRawImageHeader) {
      return false;
    }
    if (!useArrayPool) {
      return true;
    }
    if (arrayPool == null) {
      return false;
    }
    ImageType type = ImageHeaderParserUtils.getType(parsers, source, arrayPool);
    return type != ImageType.UNKNOWN;
  }

  @Override
  public Resource<Bitmap> decode(
      @NonNull InputStream stream, int width, int height, @NonNull Options options)
      throws IOException {
    ByteBuffer buffer =
        useArrayPool && arrayPool != null
            ? ByteBufferUtil.fromStream(stream, useHeapBuffer, arrayPool)
            : ByteBufferUtil.fromStream(stream, useHeapBuffer);
    if (exifOrientationOptionsApplier != null) {
      options = exifOrientationOptionsApplier.apply(buffer, options);
    }
    Source source = ImageDecoder.createSource(buffer);
    return wrapped.decode(source, width, height, options);
  }
}
