package com.bumptech.glide.load.resource.bitmap;

import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.exifinterface.media.ExifInterface;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.ImageHeaderParserUtils;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.util.ByteBufferUtil;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Uses {@link ExifInterface} to parse orientation data.
 *
 * <p>ExifInterface supports the HEIF format on OMR1+. Glide's {@link DefaultImageHeaderParser}
 * doesn't currently support HEIF. In the future we should reconcile these two classes, but for now
 * this is a simple way to ensure that HEIF files are oriented correctly on platforms where they're
 * supported.
 */
@RequiresApi(Build.VERSION_CODES.O_MR1)
public final class ExifInterfaceImageHeaderParser implements ImageHeaderParser {

  private static final long EOF = -1L;
  private static final long WEBP_HEADER_BYTES = 12L;
  private static final int JPEG_MARKER_PREFIX = 0xFF;
  private static final int JPEG_SOI = 0xD8;
  private static final int JPEG_EOI = 0xD9;
  private static final int JPEG_SOS = 0xDA;
  private static final int JPEG_APP1 = 0xE1;
  private static final int JPEG_EXIF_PREAMBLE_LENGTH = 6;
  private static final int PNG_SIGNATURE_FIRST_BYTE = 0x89;
  private static final long PNG_CHUNK_IHDR = 0x49484452L;
  private static final long PNG_CHUNK_EXIF = 0x65584966L;
  private static final long PNG_CHUNK_IEND = 0x49454E44L;
  private static final long PNG_CHUNK_CRC_BYTES = 4L;
  // Cap InputStream sniffing at RecyclableBufferedInputStream's default 64 KiB buffer so fast-skip
  // never forces buffer growth or invalidates ImageHeaderParserUtils.MARK_READ_LIMIT (5 MiB).
  // ByteBuffer inputs are already random-access in memory and pass byteBuffer.remaining().
  private static final long MAX_STREAM_SCAN_BYTES = ArrayPool.STANDARD_BUFFER_SIZE_BYTES;

  @NonNull
  @Override
  public ImageType getType(@NonNull InputStream is) {
    return ImageType.UNKNOWN;
  }

  @NonNull
  @Override
  public ImageType getType(@NonNull ByteBuffer byteBuffer) {
    return ImageType.UNKNOWN;
  }

  @Override
  public int getOrientation(@NonNull InputStream is, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    return getOrientation(is, MAX_STREAM_SCAN_BYTES);
  }

  @Override
  public int getOrientation(@NonNull ByteBuffer byteBuffer, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    return getOrientation(ByteBufferUtil.toStream(byteBuffer), byteBuffer.remaining());
  }

  private int getOrientation(@NonNull InputStream is, long maxScanBytes) throws IOException {
    if (canSkipExifInterface(is, maxScanBytes)) {
      return ImageHeaderParser.UNKNOWN_ORIENTATION;
    }
    ExifInterface exifInterface = new ExifInterface(is);
    int result =
        exifInterface.getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
    if (result == ExifInterface.ORIENTATION_UNDEFINED) {
      return ImageHeaderParser.UNKNOWN_ORIENTATION;
    }
    return result;
  }

  @Override
  public boolean hasJpegMpf(@NonNull InputStream is, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    return false;
  }

  @Override
  public boolean hasJpegMpf(@NonNull ByteBuffer byteBuffer, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    return false;
  }

  /**
   * Returns true when the header proves {@link ExifInterface} cannot find an orientation tag,
   * avoiding transient {@code ExifInterface} allocations on GIF, EXIF-less WebP, EXIF-less JPEG,
   * and EXIF-less PNG inputs (up to {@code maxScanBytes}, which is {@code byteBuffer.remaining()}
   * for {@link ByteBuffer} inputs and 64 KiB for {@link InputStream} inputs).
   *
   * <p>Always resets {@code is} back to its original position when {@code is.markSupported()} is
   * true. Unmarkable streams are never consumed and always delegate to {@link ExifInterface}.
   */
  @VisibleForTesting
  static boolean canSkipExifInterface(@NonNull InputStream is) throws IOException {
    return canSkipExifInterface(is, MAX_STREAM_SCAN_BYTES);
  }

  @VisibleForTesting
  static boolean canSkipExifInterface(@NonNull InputStream is, long maxScanBytes)
      throws IOException {
    if (!is.markSupported() || maxScanBytes <= 0L) {
      return false;
    }
    // Preserve any outer MARK_READ_LIMIT mark on standard streams (e.g. BufferedInputStream via
    // ImageHeaderParserUtils), while avoiding enlarging RecyclableBufferedInputStream's marklimit
    // on unmarked callers (e.g. ParcelFileDescriptor); RecyclableBufferedInputStream.mark() keeps
    // Math.max(marklimit, readlimit) so outer 5 MiB marks remain intact.
    int markLimit =
        is instanceof RecyclableBufferedInputStream
            ? (int) Math.min(maxScanBytes, ImageHeaderParserUtils.MARK_READ_LIMIT)
            : ImageHeaderParserUtils.MARK_READ_LIMIT;
    is.mark(markLimit);
    try {
      return hasNoExifOrientation(is, maxScanBytes);
    } catch (IOException e) {
      // ExifInterface absorbs stream IOExceptions and falls back to ORIENTATION_UNDEFINED;
      // preserve that behavior by delegating instead of failing during sniffing.
      return false;
    } finally {
      is.reset();
    }
  }

  private static boolean hasNoExifOrientation(InputStream is, long maxScanBytes)
      throws IOException {
    int b0 = is.read();
    int b1 = is.read();
    int b2 = is.read();
    int b3 = is.read();
    if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) {
      return false;
    }
    if (b0 == 'G' && b1 == 'I' && b2 == 'F' && b3 == '8') {
      int b4 = is.read();
      int b5 = is.read();
      return (b4 == '7' || b4 == '9') && b5 == 'a';
    }
    if (b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F') {
      return isWebpWithoutExif(is, maxScanBytes);
    }
    if (b0 == JPEG_MARKER_PREFIX && b1 == JPEG_SOI && b2 == JPEG_MARKER_PREFIX) {
      return isJpegWithoutExifSegment(is, b3, maxScanBytes);
    }
    if (b0 == PNG_SIGNATURE_FIRST_BYTE && b1 == 'P' && b2 == 'N' && b3 == 'G') {
      return isPngWithoutExif(is, maxScanBytes);
    }
    return false;
  }

  private static boolean isWebpWithoutExif(InputStream is, long maxScanBytes) throws IOException {
    if (maxScanBytes < WEBP_HEADER_BYTES) {
      return false;
    }
    long riffSize = readInt32Le(is);
    if (riffSize < 4L || riffSize > Integer.MAX_VALUE - 8L) {
      return false;
    }
    if (!matchesAscii4(is, 'W', 'E', 'B', 'P')) {
      return false;
    }
    long fileSize = riffSize + 8L;
    long bytesRead = WEBP_HEADER_BYTES;
    while (bytesRead < fileSize) {
      if (maxScanBytes - bytesRead < 8L) {
        return false;
      }
      int c0 = is.read();
      int c1 = is.read();
      int c2 = is.read();
      int c3 = is.read();
      if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) {
        return false;
      }
      long chunkSize = readInt32Le(is);
      if (chunkSize < 0L || chunkSize == Integer.MAX_VALUE) {
        return false;
      }
      bytesRead += 8L;
      long paddedChunkSize = (chunkSize & 1L) == 1L ? chunkSize + 1L : chunkSize;
      if (bytesRead + paddedChunkSize > fileSize) {
        return false;
      }
      if (c0 == 'E' && c1 == 'X' && c2 == 'I' && c3 == 'F') {
        return false;
      }
      // Final RIFF chunk reaches fileSize with no EXIF chunk seen, so skip reading its payload.
      if (bytesRead + paddedChunkSize == fileSize) {
        return true;
      }
      if (paddedChunkSize > maxScanBytes - bytesRead) {
        return false;
      }
      if (!skipFully(is, paddedChunkSize)) {
        return false;
      }
      bytesRead += paddedChunkSize;
    }
    return true;
  }

  private static boolean isPngWithoutExif(InputStream is, long maxScanBytes) throws IOException {
    if (maxScanBytes < 16L) {
      return false;
    }
    if (is.read() != 0x0D || is.read() != 0x0A || is.read() != 0x1A || is.read() != 0x0A) {
      return false;
    }
    long bytesRead = 8L;
    boolean firstChunk = true;
    while (bytesRead <= maxScanBytes - 8L) {
      long length = readUInt32Be(is);
      if (length == EOF || length > Integer.MAX_VALUE) {
        return false;
      }
      long type = readUInt32Be(is);
      if (type == EOF) {
        return false;
      }
      bytesRead += 8L;
      if (firstChunk) {
        if (type != PNG_CHUNK_IHDR) {
          return false;
        }
        firstChunk = false;
      }
      if (type == PNG_CHUNK_IEND) {
        return true;
      }
      if (type == PNG_CHUNK_EXIF) {
        return false;
      }
      long skipBytes = length + PNG_CHUNK_CRC_BYTES;
      if (skipBytes > maxScanBytes - bytesRead) {
        return false;
      }
      if (!skipFully(is, skipBytes)) {
        return false;
      }
      bytesRead += skipBytes;
    }
    return false;
  }

  private static boolean isJpegWithoutExifSegment(InputStream is, int marker, long maxScanBytes)
      throws IOException {
    long bytesRead = 4L;
    while (bytesRead < maxScanBytes) {
      while (marker == JPEG_MARKER_PREFIX) {
        if (bytesRead >= maxScanBytes) {
          return false;
        }
        marker = is.read();
        if (marker < 0) {
          return false;
        }
        bytesRead++;
      }
      if (marker == JPEG_SOS || marker == JPEG_EOI) {
        return true;
      }
      if (maxScanBytes - bytesRead < 2L) {
        return false;
      }
      int hi = is.read();
      int lo = is.read();
      if (hi < 0 || lo < 0) {
        return false;
      }
      bytesRead += 2L;
      int payloadLength = ((hi << 8) | lo) - 2;
      if (payloadLength < 0 || payloadLength > maxScanBytes - bytesRead) {
        return false;
      }
      if (marker == JPEG_APP1 && payloadLength >= JPEG_EXIF_PREAMBLE_LENGTH) {
        int e0 = is.read();
        int e1 = is.read();
        int e2 = is.read();
        int e3 = is.read();
        int e4 = is.read();
        int e5 = is.read();
        if (e0 < 0 || e1 < 0 || e2 < 0 || e3 < 0 || e4 < 0 || e5 < 0) {
          return false;
        }
        bytesRead += JPEG_EXIF_PREAMBLE_LENGTH;
        if (e0 == 'E' && e1 == 'x' && e2 == 'i' && e3 == 'f' && e4 == 0 && e5 == 0) {
          return false;
        }
        int remaining = payloadLength - JPEG_EXIF_PREAMBLE_LENGTH;
        if (!skipFully(is, remaining)) {
          return false;
        }
        bytesRead += remaining;
      } else {
        if (!skipFully(is, payloadLength)) {
          return false;
        }
        bytesRead += payloadLength;
      }
      if (maxScanBytes - bytesRead < 2L) {
        return false;
      }
      int nextPrefix = is.read();
      if (nextPrefix != JPEG_MARKER_PREFIX) {
        return false;
      }
      marker = is.read();
      if (marker < 0) {
        return false;
      }
      bytesRead += 2L;
    }
    return false;
  }

  private static boolean matchesAscii4(InputStream is, int c0, int c1, int c2, int c3)
      throws IOException {
    return is.read() == c0 && is.read() == c1 && is.read() == c2 && is.read() == c3;
  }

  private static long readInt32Le(InputStream is) throws IOException {
    int b0 = is.read();
    int b1 = is.read();
    int b2 = is.read();
    int b3 = is.read();
    if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) {
      return EOF;
    }
    // Sign-extend as 32-bit int to match ExifInterface.getWebpAttributes().
    return (b0 & 0xFF) | ((b1 & 0xFF) << 8) | ((b2 & 0xFF) << 16) | ((b3 & 0xFF) << 24);
  }

  private static long readUInt32Be(InputStream is) throws IOException {
    int b0 = is.read();
    int b1 = is.read();
    int b2 = is.read();
    int b3 = is.read();
    if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) {
      return EOF;
    }
    return ((b0 & 0xFFL) << 24) | ((b1 & 0xFFL) << 16) | ((b2 & 0xFFL) << 8) | (b3 & 0xFFL);
  }

  private static boolean skipFully(InputStream is, long toSkip) throws IOException {
    long remaining = toSkip;
    while (remaining > 0L) {
      long skipped = is.skip(remaining);
      if (skipped > 0L) {
        remaining -= skipped;
      } else if (is.read() < 0) {
        return false;
      } else {
        remaining--;
      }
    }
    return true;
  }
}
