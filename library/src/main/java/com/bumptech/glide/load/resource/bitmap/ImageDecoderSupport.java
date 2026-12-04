package com.bumptech.glide.load.resource.bitmap;

import android.os.Build;
import android.os.ParcelFileDescriptor;
import androidx.annotation.NonNull;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.Options;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Shared helper methods for file-descriptor and {@link android.graphics.ImageDecoder} decoders. */
final class ImageDecoderSupport {

  /** Camera RAW MIME types whose orientation {@code ExifInterface} can read. */
  private static final Set<String> RAW_IMAGE_MIME_TYPES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "image/x-adobe-dng",
                  "image/x-canon-cr2",
                  "image/x-fuji-raf",
                  "image/x-nikon-nef",
                  "image/x-nikon-nrw",
                  "image/x-olympus-orf",
                  "image/x-panasonic-rw2",
                  "image/x-pentax-pef",
                  "image/x-samsung-srw",
                  "image/x-sony-arw")));

  private static final int RAW_SIGNATURE_LENGTH = 4;
  // "II*\0" and "MM\0*": TIFF, which DNG, CR2, NEF, NRW, ARW, PEF and SRW files are built on.
  private static final int INTEL_TIFF_SIGNATURE = 0x49492A00;
  private static final int MOTOROLA_TIFF_SIGNATURE = 0x4D4D002A;
  // "IIRO", "IIRS" and "MMOR": Olympus ORF.
  private static final int INTEL_ORF_SIGNATURE = 0x4949524F;
  private static final int INTEL_ORF_ALTERNATE_SIGNATURE = 0x49495253;
  private static final int MOTOROLA_ORF_SIGNATURE = 0x4D4D4F52;
  // "IIU\0": Panasonic RW2.
  private static final int RW2_SIGNATURE = 0x49495500;
  // "FUJI", the start of "FUJIFILMCCD-RAW": Fujifilm RAF.
  private static final int RAF_SIGNATURE = 0x46554A49;

  /**
   * Maximum file size (512MB) that is decoded from a file descriptor on Huawei and Honor devices.
   *
   * <p>While I don't have data on the number of valid image files > 512mb, I have determined that
   * virtually all crashes related to Huawei/Honor's DRM checker go away when we don't attempt to
   * decode files larger than this. We could increase this to 1GB safely, but it seems like 512MB
   * might be a little better from a crash reduction perspective. See b/201464175.
   */
  private static final int MAXIMUM_FILE_BYTE_SIZE_FOR_FILE_DESCRIPTOR_DECODER = 512 * 1024 * 1024;

  /**
   * Returns {@code true} if {@link VideoDecoder#TARGET_FRAME} is set to a strictly positive frame
   * timestamp ({@code > 0}).
   */
  static boolean hasExplicitVideoFrame(@NonNull Options options) {
    Long targetFrame = options.get(VideoDecoder.TARGET_FRAME);
    return targetFrame != null && targetFrame > 0;
  }

  /**
   * Returns {@code true} if the given {@link ParcelFileDescriptor} is within the safe file size
   * bound for file-descriptor decoding on Huawei and Honor devices.
   */
  static boolean isSafeToTryDecoding(@NonNull ParcelFileDescriptor source) {
    if ("HUAWEI".equalsIgnoreCase(Build.MANUFACTURER)
        || "HONOR".equalsIgnoreCase(Build.MANUFACTURER)) {
      return source.getStatSize() <= MAXIMUM_FILE_BYTE_SIZE_FOR_FILE_DESCRIPTOR_DECODER;
    }
    return true;
  }

  /**
   * Returns {@code true} if the given {@link ImageType} is a recognized image format supported by
   * {@link android.graphics.ImageDecoder} (rejecting {@link ImageType#UNKNOWN}, such as video
   * containers).
   */
  static boolean isSupportedImageType(@NonNull ImageType type) {
    return type != ImageType.UNKNOWN;
  }

  /**
   * Returns whether {@code mimeType} is a camera RAW format, such as DNG.
   *
   * <p>See {@link #hasRawImageHeader(ByteBuffer)} for why these are not decoded with {@link
   * android.graphics.ImageDecoder}.
   */
  static boolean isRawImageMimeType(@NonNull String mimeType) {
    return RAW_IMAGE_MIME_TYPES.contains(mimeType.toLowerCase(Locale.ROOT));
  }

  /**
   * Returns whether the data at the current position of {@code buffer} starts with the signature of
   * a camera RAW file. The position of {@code buffer} is not modified.
   *
   * <p>For these files {@link android.graphics.ImageDecoder} decodes the embedded JPEG preview
   * without applying the orientation stored in the RAW file, so portrait photos come out sideways.
   * Declining them lets Glide fall back to {@link Downsampler}, which reads the orientation and
   * rotates the bitmap.
   *
   * <p>RAW formats built on TIFF share its signature, so plain TIFF files are reported too.
   */
  // TODO(b/505398796): Decode RAW files with ImageDecoder on Android releases that include the
  // platform fix for the orientation.
  static boolean hasRawImageHeader(@NonNull ByteBuffer buffer) {
    if (buffer.remaining() < RAW_SIGNATURE_LENGTH) {
      return false;
    }
    int position = buffer.position();
    int signature = 0;
    for (int i = 0; i < RAW_SIGNATURE_LENGTH; i++) {
      signature = (signature << 8) | (buffer.get(position + i) & 0xFF);
    }
    return isRawImageSignature(signature);
  }

  /**
   * Returns whether {@code is} starts with the signature of a camera RAW file, leaving {@code is}
   * at its current position. Returns {@code false} if {@code is} does not support {@link
   * InputStream#mark}, because the signature cannot be read without consuming it.
   *
   * @see #hasRawImageHeader(ByteBuffer)
   */
  static boolean hasRawImageHeader(@NonNull InputStream is) throws IOException {
    if (!is.markSupported()) {
      return false;
    }
    is.mark(RAW_SIGNATURE_LENGTH);
    try {
      int signature = 0;
      for (int i = 0; i < RAW_SIGNATURE_LENGTH; i++) {
        int next = is.read();
        if (next == -1) {
          return false;
        }
        signature = (signature << 8) | next;
      }
      return isRawImageSignature(signature);
    } finally {
      is.reset();
    }
  }

  private static boolean isRawImageSignature(int signature) {
    return signature == INTEL_TIFF_SIGNATURE
        || signature == MOTOROLA_TIFF_SIGNATURE
        || signature == INTEL_ORF_SIGNATURE
        || signature == INTEL_ORF_ALTERNATE_SIGNATURE
        || signature == MOTOROLA_ORF_SIGNATURE
        || signature == RW2_SIGNATURE
        || signature == RAF_SIGNATURE;
  }

  private ImageDecoderSupport() {}
}
