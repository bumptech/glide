package com.bumptech.glide.load.resource.gif;

import android.content.res.AssetFileDescriptor;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.GlideExperiments;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.ImageHeaderParserUtils;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.data.StreamLocalUriFetcher;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.resource.bitmap.RecyclableBufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.List;

/**
 * Decoder for {@link com.bumptech.glide.load.resource.gif.GifDrawable} that converts {@link
 * java.io.InputStream}s to {@link java.nio.ByteBuffer}s and passes the buffer to a wrapped decoder.
 * Supports experimental read-only file memory mapping ({@link
 * GlideBuilder.EnableStreamGifFileMmap}) and direct {@link java.nio.ByteBuffer} streaming ({@link
 * GlideBuilder.EnableStreamGifMemoryOptimization}).
 */
public class StreamGifDecoder implements ResourceDecoder<InputStream, GifDrawable> {
  private static final String TAG = "StreamGifDecoder";
  private static final int INITIAL_DIRECT_BUFFER_BYTES = ArrayPool.STANDARD_BUFFER_SIZE_BYTES;

  private final List<ImageHeaderParser> parsers;
  private final ResourceDecoder<ByteBuffer, GifDrawable> byteBufferDecoder;
  private final ArrayPool byteArrayPool;
  private final boolean enableStreamGifMemoryOptimization;
  private final boolean enableStreamGifFileMmap;

  public StreamGifDecoder(
      List<ImageHeaderParser> parsers,
      ResourceDecoder<ByteBuffer, GifDrawable> byteBufferDecoder,
      ArrayPool byteArrayPool) {
    this(parsers, byteBufferDecoder, byteArrayPool, /* experiments= */ null);
  }

  public StreamGifDecoder(
      List<ImageHeaderParser> parsers,
      ResourceDecoder<ByteBuffer, GifDrawable> byteBufferDecoder,
      ArrayPool byteArrayPool,
      @Nullable GlideExperiments experiments) {
    this.parsers = parsers;
    this.byteBufferDecoder = byteBufferDecoder;
    this.byteArrayPool = byteArrayPool;
    this.enableStreamGifMemoryOptimization =
        experiments != null
            && experiments.isEnabled(GlideBuilder.EnableStreamGifMemoryOptimization.class);
    this.enableStreamGifFileMmap =
        experiments != null && experiments.isEnabled(GlideBuilder.EnableStreamGifFileMmap.class);
  }

  @Override
  public boolean handles(@NonNull InputStream source, @NonNull Options options) throws IOException {
    return !options.get(GifOptions.DISABLE_ANIMATION)
        && ImageHeaderParserUtils.getType(parsers, source, byteArrayPool) == ImageType.GIF;
  }

  @Override
  @Nullable
  public Resource<GifDrawable> decode(
      @NonNull InputStream source, int width, int height, @NonNull Options options)
      throws IOException {
    if (!enableStreamGifMemoryOptimization && !enableStreamGifFileMmap) {
      byte[] data = inputStreamToBytes(source);
      if (data == null) {
        return null;
      }
      ByteBuffer byteBuffer = ByteBuffer.wrap(data);
      return byteBufferDecoder.decode(byteBuffer, width, height, options);
    }

    if (Thread.currentThread().isInterrupted()) {
      return null;
    }
    if (source instanceof RecyclableBufferedInputStream) {
      // Prevent InputStreamRewinder's 5 MiB mark limit from inflating RBIS.buf during full read.
      ((RecyclableBufferedInputStream) source).fixMarkLimit();
    }
    ByteBuffer byteBuffer = null;
    if (enableStreamGifFileMmap) {
      try {
        byteBuffer = tryMapFile(source);
      } catch (StreamLocalUriFetcher.CancelledIoException e) {
        return null;
      }
    }
    if (byteBuffer == null) {
      if (enableStreamGifMemoryOptimization) {
        byteBuffer = inputStreamToDirectByteBuffer(source, byteArrayPool);
      } else {
        byte[] data = inputStreamToBytes(source);
        if (data != null) {
          byteBuffer = ByteBuffer.wrap(data);
        }
      }
    }
    if (byteBuffer == null) {
      return null;
    }
    return byteBufferDecoder.decode(byteBuffer, width, height, options);
  }

  @Nullable
  private static byte[] inputStreamToBytes(InputStream is) {
    final int bufferSize = 16384;
    ByteArrayOutputStream buffer = new ByteArrayOutputStream(bufferSize);
    try {
      int nRead;
      byte[] data = new byte[bufferSize];
      while ((nRead = is.read(data)) != -1) {
        buffer.write(data, 0, nRead);
      }
      buffer.flush();
    } catch (IOException e) {
      if (Log.isLoggable(TAG, Log.WARN)) {
        Log.w(TAG, "Error reading data from stream", e);
      }
      return null;
    }
    return buffer.toByteArray();
  }

  private static boolean isCancelled(InputStream is) {
    if (is instanceof RecyclableBufferedInputStream) {
      return ((RecyclableBufferedInputStream) is).isUnderlyingStreamCancelled();
    }
    return is instanceof StreamLocalUriFetcher.CancellableInputStream
        && ((StreamLocalUriFetcher.CancellableInputStream) is).isCancelled();
  }

  @Nullable
  private static ByteBuffer tryMapFile(InputStream is)
      throws StreamLocalUriFetcher.CancelledIoException {
    try {
      if (is instanceof RecyclableBufferedInputStream) {
        return ((RecyclableBufferedInputStream) is).tryMapFileAsReadOnlyByteBuffer();
      }
      InputStream raw = is;
      if (raw instanceof StreamLocalUriFetcher.CancellableInputStream) {
        StreamLocalUriFetcher.CancellableInputStream cancellable =
            (StreamLocalUriFetcher.CancellableInputStream) raw;
        if (cancellable.isCancelled()) {
          throw new StreamLocalUriFetcher.CancelledIoException();
        }
        raw = cancellable.getWrappedStream();
      }
      if (raw instanceof FileInputStream
          && !(raw instanceof AssetFileDescriptor.AutoCloseInputStream)) {
        FileChannel channel = ((FileInputStream) raw).getChannel();
        long size = channel.size();
        if (size > 0 && size <= Integer.MAX_VALUE && channel.position() == 0) {
          return channel.map(FileChannel.MapMode.READ_ONLY, 0, size);
        }
      }
    } catch (StreamLocalUriFetcher.CancelledIoException e) {
      throw e;
    } catch (IOException | IllegalArgumentException e) {
      return null;
    }
    return null;
  }

  private static long getExpectedSize(InputStream is) {
    if (is instanceof RecyclableBufferedInputStream) {
      return ((RecyclableBufferedInputStream) is).getRemainingFileSizeIfSeekable();
    }
    InputStream raw =
        is instanceof StreamLocalUriFetcher.CancellableInputStream
            ? ((StreamLocalUriFetcher.CancellableInputStream) is).getWrappedStream()
            : is;
    if (raw instanceof FileInputStream
        && !(raw instanceof AssetFileDescriptor.AutoCloseInputStream)) {
      try {
        FileChannel channel = ((FileInputStream) raw).getChannel();
        long size = channel.size();
        long pos = channel.position();
        if (size > 0 && pos >= 0 && size >= pos) {
          return size - pos;
        }
      } catch (IOException | IllegalArgumentException e) {
        return -1L;
      }
    }
    return -1L;
  }

  @Nullable
  private static ByteBuffer inputStreamToDirectByteBuffer(InputStream is, ArrayPool byteArrayPool) {
    if (Thread.currentThread().isInterrupted() || isCancelled(is)) {
      return null;
    }
    long expectedSize = getExpectedSize(is);
    int initialCapacity =
        (expectedSize > 0 && expectedSize <= Integer.MAX_VALUE)
            ? (int) expectedSize
            : INITIAL_DIRECT_BUFFER_BYTES;

    byte[] chunk = byteArrayPool.get(ArrayPool.STANDARD_BUFFER_SIZE_BYTES, byte[].class);
    try {
      ByteBuffer out = ByteBuffer.allocateDirect(initialCapacity);
      int nRead;
      while ((nRead = is.read(chunk)) != -1) {
        if (Thread.currentThread().isInterrupted()) {
          return null;
        }
        if (out.remaining() < nRead) {
          long needed = (long) out.position() + nRead;
          if (needed > Integer.MAX_VALUE) {
            return null;
          }
          long grownCap = Math.max(needed, (long) out.capacity() + (out.capacity() >> 1));
          int newCapacity = (int) Math.min(Integer.MAX_VALUE, grownCap);
          ByteBuffer grown = ByteBuffer.allocateDirect(newCapacity);
          out.flip();
          grown.put(out);
          out = grown;
        }
        out.put(chunk, 0, nRead);
      }
      out.flip();
      return out;
    } catch (StreamLocalUriFetcher.CancelledIoException e) {
      return null;
    } catch (IOException e) {
      if (Log.isLoggable(TAG, Log.WARN)) {
        Log.w(TAG, "Error reading data from stream", e);
      }
      return null;
    } finally {
      byteArrayPool.put(chunk);
    }
  }
}
