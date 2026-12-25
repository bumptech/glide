package com.bumptech.glide;

import android.content.Context;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.Synthetic;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.Objects;

/**
 * Keeps track of a set of Experimental features that may be enabled in Glide, simplifying the
 * process of adding and removing them.
 *
 * <p>This is an experimental API, it may be removed at any point without deprecation or other
 * notice.
 */
// non-final for mocking
public class GlideExperiments {

  // Read when evaluating external flag defaults.
  @SuppressWarnings("PMD.UnusedPrivateField")
  private final Context context;

  @Nullable private final Boolean logRequestOrigins;
  @Nullable private final Boolean enableImageDecoderForBitmaps;
  @Nullable private final Boolean enableUriImageDecoder;
  @Nullable private final Boolean prioritizeFileDescriptorOverInputStream;
  @Nullable private final Boolean useHeapBufferForImageDecoderWithInputStream;
  @Nullable private final Boolean useArrayPoolForImageDecoderByteBufferAllocation;
  @Nullable private final Boolean enableDirectByteBufferDecoding;
  @Nullable private final Boolean enableRgb565DownsamplerFix;
  @Nullable private final Boolean respectExifOrientationInImageDecoder;
  @Nullable private final Boolean useBitmapFactoryForInputStreamsWithImageDecoder;
  @Nullable private final Boolean overrideGlideThreadPriority;
  @Nullable private final Boolean useMediaStoreOpenFileApisIfPossible;
  @Nullable private final Boolean enableTrimMemoryOnUiHidden;
  @Nullable private final Boolean trimMemoryWithoutOsUiHidden;
  @Nullable private final Boolean enableBitmapPoolRefillAfterTrimFix;
  @Nullable private final Boolean enableActiveResourceReleaseRaceFix;
  @Nullable private final Boolean enableThumbnailClearAfterPauseFix;
  @Nullable private final Boolean releaseEngineJobLockBeforeCallbacks;
  @Nullable private final Boolean clearGlidePainterOnStop;
  @Nullable private final Boolean useTypedLoadForInMemoryObjects;
  @Nullable private final Boolean peekResourceForDecoding;
  @Nullable private final MemoryCategory memoryCategoryInBackground;

  @Synthetic
  GlideExperiments(Builder builder, Context context) {
    this.context = Objects.requireNonNull(context.getApplicationContext());
    this.logRequestOrigins = builder.logRequestOrigins;
    this.enableImageDecoderForBitmaps = builder.enableImageDecoderForBitmaps;
    this.enableUriImageDecoder = builder.enableUriImageDecoder;
    this.prioritizeFileDescriptorOverInputStream = builder.prioritizeFileDescriptorOverInputStream;
    this.useHeapBufferForImageDecoderWithInputStream =
        builder.useHeapBufferForImageDecoderWithInputStream;
    this.useArrayPoolForImageDecoderByteBufferAllocation =
        builder.useArrayPoolForImageDecoderByteBufferAllocation;
    this.enableDirectByteBufferDecoding = builder.enableDirectByteBufferDecoding;
    this.enableRgb565DownsamplerFix = builder.enableRgb565DownsamplerFix;
    this.respectExifOrientationInImageDecoder = builder.respectExifOrientationInImageDecoder;
    this.useBitmapFactoryForInputStreamsWithImageDecoder =
        builder.useBitmapFactoryForInputStreamsWithImageDecoder;
    this.overrideGlideThreadPriority = builder.overrideGlideThreadPriority;
    this.useMediaStoreOpenFileApisIfPossible = builder.useMediaStoreOpenFileApisIfPossible;
    this.enableTrimMemoryOnUiHidden = builder.enableTrimMemoryOnUiHidden;
    this.trimMemoryWithoutOsUiHidden = builder.trimMemoryWithoutOsUiHidden;
    this.enableBitmapPoolRefillAfterTrimFix = builder.enableBitmapPoolRefillAfterTrimFix;
    this.enableActiveResourceReleaseRaceFix = builder.enableActiveResourceReleaseRaceFix;
    this.enableThumbnailClearAfterPauseFix = builder.enableThumbnailClearAfterPauseFix;
    this.releaseEngineJobLockBeforeCallbacks = builder.releaseEngineJobLockBeforeCallbacks;
    this.clearGlidePainterOnStop = builder.clearGlidePainterOnStop;
    this.useTypedLoadForInMemoryObjects = builder.useTypedLoadForInMemoryObjects;
    this.peekResourceForDecoding = builder.peekResourceForDecoding;
    this.memoryCategoryInBackground = builder.memoryCategoryInBackground;
  }

  public boolean logRequestOrigins() {
    return isTrue(logRequestOrigins);
  }

  public boolean enableImageDecoderForBitmaps() {
    return isTrue(enableImageDecoderForBitmaps);
  }

  public boolean enableUriImageDecoder() {
    return isTrue(enableUriImageDecoder);
  }

  public boolean prioritizeFileDescriptorOverInputStream() {
    return isTrue(prioritizeFileDescriptorOverInputStream);
  }

  public boolean useHeapBufferForImageDecoderWithInputStream() {
    return isTrue(useHeapBufferForImageDecoderWithInputStream);
  }

  public boolean useArrayPoolForImageDecoderByteBufferAllocation() {
    return isTrue(useArrayPoolForImageDecoderByteBufferAllocation);
  }

  public boolean enableDirectByteBufferDecoding() {
    return isTrue(enableDirectByteBufferDecoding);
  }

  public boolean enableRgb565DownsamplerFix() {
    return isTrue(enableRgb565DownsamplerFix);
  }

  public boolean respectExifOrientationInImageDecoder() {
    return isTrue(respectExifOrientationInImageDecoder);
  }

  public boolean useBitmapFactoryForInputStreamsWithImageDecoder() {
    return isTrue(useBitmapFactoryForInputStreamsWithImageDecoder);
  }

  public boolean overrideGlideThreadPriority() {
    return isTrue(overrideGlideThreadPriority);
  }

  public boolean useMediaStoreOpenFileApisIfPossible() {
    return isTrue(useMediaStoreOpenFileApisIfPossible);
  }

  public boolean enableTrimMemoryOnUiHidden() {
    return isTrue(enableTrimMemoryOnUiHidden);
  }

  public boolean trimMemoryWithoutOsUiHidden() {
    return isTrue(trimMemoryWithoutOsUiHidden);
  }

  public boolean enableBitmapPoolRefillAfterTrimFix() {
    return isTrue(enableBitmapPoolRefillAfterTrimFix);
  }

  public boolean enableActiveResourceReleaseRaceFix() {
    return isTrue(enableActiveResourceReleaseRaceFix);
  }

  public boolean enableThumbnailClearAfterPauseFix() {
    return isTrue(enableThumbnailClearAfterPauseFix);
  }

  public boolean releaseEngineJobLockBeforeCallbacks() {
    return isTrue(releaseEngineJobLockBeforeCallbacks);
  }

  public boolean clearGlidePainterOnStop() {
    return isTrue(clearGlidePainterOnStop);
  }

  public boolean useTypedLoadForInMemoryObjects() {
    return isTrue(useTypedLoadForInMemoryObjects);
  }

  public boolean peekResourceForDecoding() {
    return isTrue(peekResourceForDecoding);
  }

  @Nullable
  public MemoryCategory memoryCategoryInBackground() {
    return memoryCategoryInBackground;
  }

  // Deliberately avoids Objects.equals so that optimizers perform constant-folding.
  private static boolean isTrue(@Nullable Boolean value) {
    return value != null && value;
  }

  static final class Builder {
    @Nullable private Boolean logRequestOrigins;
    @Nullable private Boolean enableImageDecoderForBitmaps;
    @Nullable private Boolean enableUriImageDecoder;
    @Nullable private Boolean prioritizeFileDescriptorOverInputStream;
    @Nullable private Boolean useHeapBufferForImageDecoderWithInputStream;
    @Nullable private Boolean useArrayPoolForImageDecoderByteBufferAllocation;
    @Nullable private Boolean enableDirectByteBufferDecoding;
    @Nullable private Boolean enableRgb565DownsamplerFix;
    @Nullable private Boolean respectExifOrientationInImageDecoder;
    @Nullable private Boolean useBitmapFactoryForInputStreamsWithImageDecoder;
    @Nullable private Boolean overrideGlideThreadPriority;
    @Nullable private Boolean useMediaStoreOpenFileApisIfPossible;
    @Nullable private Boolean enableTrimMemoryOnUiHidden;
    @Nullable private Boolean trimMemoryWithoutOsUiHidden;
    @Nullable private Boolean enableBitmapPoolRefillAfterTrimFix;
    @Nullable private Boolean enableActiveResourceReleaseRaceFix;
    @Nullable private Boolean enableThumbnailClearAfterPauseFix;
    @Nullable private Boolean releaseEngineJobLockBeforeCallbacks;
    @Nullable private Boolean clearGlidePainterOnStop;
    @Nullable private Boolean useTypedLoadForInMemoryObjects;
    @Nullable private Boolean peekResourceForDecoding;
    @Nullable private MemoryCategory memoryCategoryInBackground;

    @CanIgnoreReturnValue
    Builder setLogRequestOrigins(boolean isEnabled) {
      this.logRequestOrigins = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableImageDecoderForBitmaps(boolean isEnabled) {
      this.enableImageDecoderForBitmaps = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableUriImageDecoder(boolean isEnabled) {
      this.enableUriImageDecoder = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setPrioritizeFileDescriptorOverInputStream(boolean isEnabled) {
      this.prioritizeFileDescriptorOverInputStream = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setUseHeapBufferForImageDecoderWithInputStream(boolean isEnabled) {
      this.useHeapBufferForImageDecoderWithInputStream = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setUseArrayPoolForImageDecoderByteBufferAllocation(boolean isEnabled) {
      this.useArrayPoolForImageDecoderByteBufferAllocation = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableDirectByteBufferDecoding(boolean isEnabled) {
      this.enableDirectByteBufferDecoding = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableRgb565DownsamplerFix(boolean isEnabled) {
      this.enableRgb565DownsamplerFix = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setRespectExifOrientationInImageDecoder(boolean isEnabled) {
      this.respectExifOrientationInImageDecoder = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setUseBitmapFactoryForInputStreamsWithImageDecoder(boolean isEnabled) {
      this.useBitmapFactoryForInputStreamsWithImageDecoder = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setOverrideGlideThreadPriority(boolean isEnabled) {
      this.overrideGlideThreadPriority = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setUseMediaStoreOpenFileApisIfPossible(boolean isEnabled) {
      this.useMediaStoreOpenFileApisIfPossible = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableTrimMemoryOnUiHidden(boolean isEnabled) {
      this.enableTrimMemoryOnUiHidden = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setTrimMemoryWithoutOsUiHidden(boolean isEnabled) {
      this.trimMemoryWithoutOsUiHidden = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableBitmapPoolRefillAfterTrimFix(boolean isEnabled) {
      this.enableBitmapPoolRefillAfterTrimFix = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableActiveResourceReleaseRaceFix(boolean isEnabled) {
      this.enableActiveResourceReleaseRaceFix = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setEnableThumbnailClearAfterPauseFix(boolean isEnabled) {
      this.enableThumbnailClearAfterPauseFix = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setReleaseEngineJobLockBeforeCallbacks(boolean isEnabled) {
      this.releaseEngineJobLockBeforeCallbacks = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setClearGlidePainterOnStop(boolean isEnabled) {
      this.clearGlidePainterOnStop = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setUseTypedLoadForInMemoryObjects(boolean isEnabled) {
      this.useTypedLoadForInMemoryObjects = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setPeekResourceForDecoding(boolean isEnabled) {
      this.peekResourceForDecoding = isEnabled;
      return this;
    }

    @CanIgnoreReturnValue
    Builder setMemoryCategoryInBackground(@Nullable MemoryCategory memoryCategory) {
      this.memoryCategoryInBackground = memoryCategory;
      return this;
    }

    GlideExperiments build(Context context) {
      return new GlideExperiments(this, context);
    }
  }
}
