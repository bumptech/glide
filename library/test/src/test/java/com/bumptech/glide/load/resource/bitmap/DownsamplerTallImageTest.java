package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.DisplayMetrics;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Verifies that {@link Downsampler} avoids catastrophic software upscaling and division-by-zero
 * crashes on extreme-aspect-ratio images while preserving normal upscaling behavior.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownsamplerTallImageTest {

  private static final int TARGET_SIZE = 368;

  private Downsampler downsampler;
  private BitmapPool bitmapPool;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    DisplayMetrics displayMetrics = context.getResources().getDisplayMetrics();
    List<ImageHeaderParser> parsers = Collections.singletonList(new DefaultImageHeaderParser());
    bitmapPool = new BitmapPoolAdapter();
    LruArrayPool byteArrayPool = new LruArrayPool();
    downsampler = new Downsampler(parsers, displayMetrics, bitmapPool, byteArrayPool);
  }

  @Test
  public void centerOutside_extremeAspectRatio_avoidsCatastrophicUpscaleAndCropsNormally()
      throws IOException {
    // 1x7,492 PNG (1:7,492 aspect ratio) decoded for a 368x368 target.
    // Without the upscale cap, CENTER_OUTSIDE scales by 368x to 368x2,757,056 (~1935.19 MiB in
    // RGB_565) before downstream cropping.
    byte[] pngBytes = createPng(/* width= */ 1, /* height= */ 7_492);

    Options options = new Options();
    options.set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);
    options.set(Downsampler.ALLOW_HARDWARE_CONFIG, false);
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.CENTER_OUTSIDE);

    Resource<Bitmap> decoded =
        downsampler.decode(new ByteArrayInputStream(pngBytes), TARGET_SIZE, TARGET_SIZE, options);
    assertThat(decoded).isNotNull();
    Bitmap bitmap = decoded.get();
    try {
      assertThat(bitmap.getWidth()).isEqualTo(1);
      assertThat(bitmap.getHeight()).isEqualTo(7_492);
      assertThat(bitmap.getAllocationByteCount()).isLessThan(1024 * 1024);

      Bitmap cropped = TransformationUtils.centerCrop(bitmapPool, bitmap, TARGET_SIZE, TARGET_SIZE);
      try {
        assertThat(cropped.getWidth()).isEqualTo(TARGET_SIZE);
        assertThat(cropped.getHeight()).isEqualTo(TARGET_SIZE);
      } finally {
        cropped.recycle();
      }
    } finally {
      bitmap.recycle();
    }
  }

  @Test
  public void centerInside_extremeAspectRatio_downsamplesWithoutDivideByZero() throws IOException {
    // 1x7,492 PNG decoded for a 368x368 target rounds outWidth to 0 unless clamped to >= 1.
    byte[] pngBytes = createPng(/* width= */ 1, /* height= */ 7_492);

    Options options = new Options();
    options.set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);
    options.set(Downsampler.ALLOW_HARDWARE_CONFIG, false);
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.CENTER_INSIDE);

    Resource<Bitmap> decoded =
        downsampler.decode(new ByteArrayInputStream(pngBytes), TARGET_SIZE, TARGET_SIZE, options);
    assertThat(decoded).isNotNull();
    Bitmap bitmap = decoded.get();
    try {
      assertThat(bitmap.getHeight()).isAtMost(TARGET_SIZE);
      assertThat(bitmap.getAllocationByteCount()).isLessThan(1024 * 1024);
    } finally {
      bitmap.recycle();
    }
  }

  @Test
  public void centerOutside_normalAspectRatio_stillUpscalesWithinLimit() throws IOException {
    // 200x450 -> 500x500 target under CENTER_OUTSIDE: upscaled area is 500*1125 = 562,500 px
    // (2.25x target area), which stays within the cap.
    byte[] pngBytes = createPng(/* width= */ 200, /* height= */ 450);

    Options options = new Options();
    options.set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);
    options.set(Downsampler.ALLOW_HARDWARE_CONFIG, false);
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.CENTER_OUTSIDE);

    Resource<Bitmap> decoded =
        downsampler.decode(new ByteArrayInputStream(pngBytes), 500, 500, options);
    assertThat(decoded).isNotNull();
    Bitmap bitmap = decoded.get();
    try {
      assertThat(bitmap.getWidth()).isEqualTo(500);
      assertThat(bitmap.getHeight()).isEqualTo(1125);
    } finally {
      bitmap.recycle();
    }
  }

  /** Generates a valid minimal 1-bit grayscale PNG with the given dimensions. */
  private static byte[] createPng(int width, int height) throws IOException {
    ByteArrayOutputStream png = new ByteArrayOutputStream();
    png.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});

    ByteArrayOutputStream ihdr = new ByteArrayOutputStream(13);
    DataOutputStream ihdrOut = new DataOutputStream(ihdr);
    ihdrOut.writeInt(width);
    ihdrOut.writeInt(height);
    ihdrOut.writeByte(1); // bit depth
    ihdrOut.writeByte(0); // color type: grayscale
    ihdrOut.writeByte(0); // compression
    ihdrOut.writeByte(0); // filter
    ihdrOut.writeByte(0); // interlace
    writePngChunk(png, "IHDR", ihdr.toByteArray());

    int rowBytes = 1 + (width + 7) / 8;
    int batchRows = 1024;
    byte[] zeroBatch = new byte[rowBytes * batchRows];
    ByteArrayOutputStream compressed = new ByteArrayOutputStream();
    Deflater deflater = new Deflater(Deflater.BEST_SPEED);
    try (DeflaterOutputStream dos = new DeflaterOutputStream(compressed, deflater)) {
      int remaining = height;
      while (remaining >= batchRows) {
        dos.write(zeroBatch);
        remaining -= batchRows;
      }
      if (remaining > 0) {
        dos.write(zeroBatch, 0, remaining * rowBytes);
      }
    } finally {
      deflater.end();
    }
    writePngChunk(png, "IDAT", compressed.toByteArray());
    writePngChunk(png, "IEND", new byte[0]);
    return png.toByteArray();
  }

  private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data)
      throws IOException {
    DataOutputStream dos = new DataOutputStream(out);
    dos.writeInt(data.length);
    byte[] typeBytes = type.getBytes("US-ASCII");
    dos.write(typeBytes);
    dos.write(data);
    CRC32 crc = new CRC32();
    crc.update(typeBytes);
    crc.update(data);
    dos.writeInt((int) crc.getValue());
  }
}
