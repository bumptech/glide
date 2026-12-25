package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;

import androidx.annotation.NonNull;
import androidx.exifinterface.media.ExifInterface;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.ImageHeaderParserUtils;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ExifInterfaceImageHeaderParserTest {

  private static final int VP8X_ANIMATION_FLAG = 0x02;
  private static final int VP8X_EXIF_FLAG = 0x08;
  private static final int VP8X_ALPHA_FLAG = 0x10;

  private ExifInterfaceImageHeaderParser parser;
  private ArrayPool arrayPool;

  @Before
  public void setUp() {
    parser = new ExifInterfaceImageHeaderParser();
    arrayPool = new LruArrayPool();
  }

  @Test
  public void getOrientation_gif89a_skipsExifInterfaceAndDoesNotReadPayload() throws IOException {
    byte[] gif = createGifWithPayload(16 * 1024);
    CountingInputStream stream = new CountingInputStream(new ByteArrayInputStream(gif));

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isTrue();
    assertThat(parser.getOrientation(stream, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(stream.maxBytesRead).isLessThan(32);
    assertThat(parser.getOrientation(ByteBuffer.wrap(gif), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_simpleWebpVp8_skipsExifInterfaceWithoutBufferingPayload()
      throws IOException {
    byte[] webp = createSimpleWebp("VP8 ", /* payloadSize= */ 16 * 1024);
    CountingInputStream stream = new CountingInputStream(new ByteArrayInputStream(webp));

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isTrue();
    assertThat(parser.getOrientation(stream, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(stream.maxBytesRead).isAtMost(24);
    assertThat(parser.getOrientation(ByteBuffer.wrap(webp), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_simpleWebpVp8lOddSize_skipsExifInterface() throws IOException {
    byte[] webp = createSimpleWebp("VP8L", /* payloadSize= */ 17);
    CountingInputStream stream = new CountingInputStream(new ByteArrayInputStream(webp));

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isTrue();
    assertThat(parser.getOrientation(stream, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(stream.maxBytesRead).isAtMost(24);
  }

  @Test
  public void getOrientation_malformedVp8WithTrailingExifChunk_delegatesAndReadsOrientation()
      throws IOException {
    byte[] webp = createMalformedVp8WithTrailingExif(ExifInterface.ORIENTATION_ROTATE_90);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(webp)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(parser.getOrientation(ByteBuffer.wrap(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
  }

  @Test
  public void getOrientation_webpVp8xWithoutExifFlag_skipsExifInterfaceWithoutBufferingPayload()
      throws IOException {
    byte[] webp =
        createWebpVp8xWithoutExif(VP8X_ALPHA_FLAG | VP8X_ANIMATION_FLAG, /* payloadSize= */ 16384);
    CountingInputStream stream = new CountingInputStream(new ByteArrayInputStream(webp));

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isTrue();
    assertThat(parser.getOrientation(stream, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    // Reads RIFF/WEBP (12) + VP8X header & 10-byte payload (18) + final VP8 chunk header (8) = 38.
    assertThat(stream.maxBytesRead).isAtMost(40);
    assertThat(parser.getOrientation(ByteBuffer.wrap(webp), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_malformedVp8xFlagClearWithExifChunk_delegatesAndReadsOrientation()
      throws IOException {
    byte[] webp = createWebpVp8xWithExif(/* flags= */ 0, ExifInterface.ORIENTATION_ROTATE_90);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(webp)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(parser.getOrientation(ByteBuffer.wrap(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
  }

  @Test
  public void getOrientation_webpVp8xWithExifFlag_delegatesAndReadsOrientation()
      throws IOException {
    byte[] webp =
        createWebpVp8xWithExif(
            VP8X_EXIF_FLAG | VP8X_ALPHA_FLAG, ExifInterface.ORIENTATION_ROTATE_270);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(webp)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
    assertThat(parser.getOrientation(ByteBuffer.wrap(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
  }

  @Test
  public void getOrientation_webpExifWithoutVp8x_delegatesAndReadsOrientation() throws IOException {
    byte[] webp = createWebpExifWithoutVp8x(ExifInterface.ORIENTATION_ROTATE_90);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(webp)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(parser.getOrientation(ByteBuffer.wrap(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
  }

  @Test
  public void getOrientation_jpegWithoutExif_skipsExifInterfaceWithoutReadingImageData()
      throws IOException {
    byte[] jpeg = createJpegWithoutExif(/* includeXmp= */ true, /* scanDataSize= */ 16 * 1024);
    CountingInputStream stream = new CountingInputStream(new ByteArrayInputStream(jpeg));

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isTrue();
    assertThat(parser.getOrientation(stream, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(stream.maxBytesRead).isLessThan(128);
    assertThat(parser.getOrientation(ByteBuffer.wrap(jpeg), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_jpegWithXmpBeforeExif_delegatesStandaloneAndReturnsOrientation()
      throws IOException {
    byte[] jpeg = createJpegWithXmpBeforeExif(ExifInterface.ORIENTATION_ROTATE_90);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(jpeg)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(jpeg), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(parser.getOrientation(ByteBuffer.wrap(jpeg), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
  }

  @Test
  public void getOrientation_jpegWithFillBytesBeforeExif_delegatesAndMatchesExifInterface()
      throws IOException {
    byte[] jpeg = createJpegWithFillBytesBeforeExif(ExifInterface.ORIENTATION_ROTATE_180);
    int expectedRaw =
        new ExifInterface(new ByteArrayInputStream(jpeg))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
    int expected =
        expectedRaw == ExifInterface.ORIENTATION_UNDEFINED
            ? ImageHeaderParser.UNKNOWN_ORIENTATION
            : expectedRaw;

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(jpeg)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(jpeg), arrayPool))
        .isEqualTo(expected);
  }

  @Test
  public void getOrientation_pngWithoutExif_skipsExifInterface() throws IOException {
    byte[] png = createPngWithoutExif(/* idatSize= */ 8 * 1024);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(png)))
        .isTrue();
    assertThat(parser.getOrientation(new ByteArrayInputStream(png), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(parser.getOrientation(ByteBuffer.wrap(png), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_largePngWithoutExif_byteBufferSkipsAndStreamRespectsLimit()
      throws IOException {
    byte[] largePng = createPngWithoutExif(/* idatSize= */ 128 * 1024);

    assertThat(
            ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(largePng)))
        .isFalse();
    assertThat(
            ExifInterfaceImageHeaderParser.canSkipExifInterface(
                new ByteArrayInputStream(largePng), largePng.length))
        .isTrue();
    assertThat(parser.getOrientation(ByteBuffer.wrap(largePng), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(parser.getOrientation(new ByteArrayInputStream(largePng), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_pngWithExifBeforeIdat_delegatesAndPreservesOrientation()
      throws IOException {
    byte[] png =
        createPngWithExifOrientation(ExifInterface.ORIENTATION_ROTATE_90, /* afterIdat= */ false);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(png)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(png), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(parser.getOrientation(ByteBuffer.wrap(png), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
  }

  @Test
  public void getOrientation_pngWithExifAfterIdat_delegatesAndPreservesOrientation()
      throws IOException {
    byte[] png =
        createPngWithExifOrientation(ExifInterface.ORIENTATION_ROTATE_270, /* afterIdat= */ true);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(png)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(png), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
    assertThat(parser.getOrientation(ByteBuffer.wrap(png), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
  }

  @Test
  public void getOrientation_pngWithoutIhdrFirst_delegatesAndReturnsUnknown() throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
    writePngChunk(out, "IDAT", new byte[16]);
    writePngChunk(out, "IEND", new byte[0]);
    byte[] png = out.toByteArray();

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(png)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(png), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_rawTiff_delegatesAndPreservesOrientation() throws IOException {
    byte[] tiff = createTiffWithOrientation(ExifInterface.ORIENTATION_ROTATE_270);

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(tiff)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(tiff), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
  }

  @Test
  public void getOrientation_largePngInBufferedInputStream_preservesOuterFiveMibMark()
      throws IOException {
    byte[] largePng = createPngWithoutExif(/* idatSize= */ 128 * 1024);
    BufferedInputStream stream = new BufferedInputStream(new ByteArrayInputStream(largePng));
    List<ImageHeaderParser> parsers =
        Arrays.asList(new DefaultImageHeaderParser(), new ExifInterfaceImageHeaderParser());

    assertThat(ImageHeaderParserUtils.getOrientation(parsers, stream, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(stream.read()).isEqualTo(0x89);
    assertThat(stream.read()).isEqualTo('P');
  }

  @Test
  public void getOrientation_largeWebpWithExifInBufferedInputStream_preservesOuterFiveMibMark()
      throws IOException {
    byte[] largeWebp =
        createLargeWebpWithTrailingExif(200 * 1024, ExifInterface.ORIENTATION_ROTATE_90);
    BufferedInputStream stream = new BufferedInputStream(new ByteArrayInputStream(largeWebp));
    List<ImageHeaderParser> parsers =
        Arrays.asList(new DefaultImageHeaderParser(), new ExifInterfaceImageHeaderParser());

    assertThat(ImageHeaderParserUtils.getOrientation(parsers, stream, arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(stream.read()).isEqualTo('R');
    assertThat(stream.read()).isEqualTo('I');
  }

  @Test
  public void getOrientation_largePngWithLateExifAfterIdat_delegatesForByteBufferAndStream()
      throws IOException {
    byte[] largePng =
        createPngWithExifOrientation(
            ExifInterface.ORIENTATION_ROTATE_270,
            /* afterIdat= */ true,
            /* idatSize= */ 128 * 1024);

    assertThat(parser.getOrientation(ByteBuffer.wrap(largePng), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
    assertThat(parser.getOrientation(new ByteArrayInputStream(largePng), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
  }

  @Test
  public void getOrientation_pngWithTrailingBytesAfterIend_skipsCleanly() throws IOException {
    byte[] png = concat(createPngWithoutExif(/* idatSize= */ 128), new byte[] {1, 2, 3, 4, 5});

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(png)))
        .isTrue();
    assertThat(parser.getOrientation(ByteBuffer.wrap(png), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_pngWithBadExifCrc_delegatesAndMatchesExifInterface()
      throws IOException {
    byte[] png = createPngWithExifOrientation(ExifInterface.ORIENTATION_ROTATE_90, false, 256);
    // Corrupt first byte of the eXIf chunk CRC.
    int exifPos = indexOfAscii(png, "eXIf");
    assertThat(exifPos).isGreaterThan(0);
    int exifLen = ByteBuffer.wrap(png, exifPos - 4, 4).order(ByteOrder.BIG_ENDIAN).getInt();
    png[exifPos + 4 + exifLen] ^= 0xFF;

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(new ByteArrayInputStream(png)))
        .isFalse();
    assertThat(parser.getOrientation(new ByteArrayInputStream(png), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_resetFailureOnRotatedTiff_propagatesIoExceptionInsteadOfDisplacing() {
    byte[] tiff = createTiffWithOrientation(ExifInterface.ORIENTATION_ROTATE_90);
    InputStream brokenReset =
        new FilterInputStream(new ByteArrayInputStream(tiff)) {
          @Override
          public synchronized void reset() throws IOException {
            throw new IOException("simulated reset failure");
          }
        };

    boolean threw = false;
    try {
      parser.getOrientation(brokenReset, arrayPool);
    } catch (IOException expected) {
      threw = true;
    }
    assertThat(threw).isTrue();
  }

  @Test
  public void getOrientation_slicedDirectReadOnlyByteBufferWithOffset_preservesBoundsAndSkips()
      throws IOException {
    byte[] png = createPngWithoutExif(/* idatSize= */ 1024);
    byte[] padded = new byte[16 + png.length + 16];
    System.arraycopy(png, 0, padded, 16, png.length);
    ByteBuffer direct = ByteBuffer.allocateDirect(padded.length);
    direct.put(padded);
    direct.position(16);
    direct.limit(16 + png.length);
    ByteBuffer slicedReadOnly = direct.slice().asReadOnlyBuffer();

    assertThat(parser.getOrientation(slicedReadOnly, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
    assertThat(slicedReadOnly.position()).isEqualTo(0);
    assertThat(slicedReadOnly.limit()).isEqualTo(png.length);
  }

  @Test
  public void getOrientation_ioExceptionDuringSniff_absorbsAndReturnsUnknown() throws IOException {
    InputStream failing =
        new FilterInputStream(new ByteArrayInputStream(createPngWithoutExif(128))) {
          private int calls;

          @Override
          public int read() throws IOException {
            if (++calls == 6) {
              throw new IOException("simulated read failure");
            }
            return super.read();
          }
        };

    assertThat(parser.getOrientation(failing, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_partialSkipStream_skipsPngCleanly() throws IOException {
    byte[] png = createPngWithoutExif(/* idatSize= */ 1024);
    InputStream partialSkip =
        new FilterInputStream(new ByteArrayInputStream(png)) {
          @Override
          public long skip(long n) throws IOException {
            return n <= 1 ? super.skip(n) : super.skip(Math.min(7, n));
          }
        };

    assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(partialSkip)).isTrue();
    assertThat(parser.getOrientation(partialSkip, arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void getOrientation_largePngInRecyclableStream_doesNotInvalidateMarkOrGrowPastLimit()
      throws IOException {
    byte[] largePng = createPngWithoutExif(/* idatSize= */ 128 * 1024);
    RecordingArrayPool recordingPool = new RecordingArrayPool();
    RecyclableBufferedInputStream stream =
        new RecyclableBufferedInputStream(new ByteArrayInputStream(largePng), recordingPool);
    try {
      // Sniffing alone must not grow the 64 KiB buffer.
      assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isFalse();
      assertThat(recordingPool.maxRequestedSize).isEqualTo(ArrayPool.STANDARD_BUFFER_SIZE_BYTES);
      List<ImageHeaderParser> parsers =
          Arrays.asList(new DefaultImageHeaderParser(), new ExifInterfaceImageHeaderParser());
      assertThat(ImageHeaderParserUtils.getOrientation(parsers, stream, recordingPool))
          .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
      // Stream is rewound cleanly to byte 0 (PNG signature).
      assertThat(stream.read()).isEqualTo(0x89);
      assertThat(stream.read()).isEqualTo('P');
    } finally {
      stream.release();
    }
  }

  @Test
  public void getOrientation_unmarkableStream_delegatesWithoutCallingReset() throws IOException {
    byte[] webp = createWebpVp8xWithExif(VP8X_EXIF_FLAG, ExifInterface.ORIENTATION_ROTATE_90);

    assertThat(parser.getOrientation(new UnmarkableInputStream(webp), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
  }

  @Test
  public void getOrientation_pipelineWithDefaultParser_handlesJpegAndWebpCleanly()
      throws IOException {
    List<ImageHeaderParser> parsers =
        Arrays.asList(new DefaultImageHeaderParser(), new ExifInterfaceImageHeaderParser());
    byte[] xmpThenExifJpeg = createJpegWithXmpBeforeExif(ExifInterface.ORIENTATION_ROTATE_90);
    byte[] webpExif = createWebpVp8xWithExif(VP8X_EXIF_FLAG, ExifInterface.ORIENTATION_ROTATE_270);
    byte[] webpPlain = createSimpleWebp("VP8 ", 1024);

    assertThat(
            ImageHeaderParserUtils.getOrientation(
                parsers, new ByteArrayInputStream(xmpThenExifJpeg), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_90);
    assertThat(
            ImageHeaderParserUtils.getOrientation(
                parsers, new ByteArrayInputStream(webpExif), arrayPool))
        .isEqualTo(ExifInterface.ORIENTATION_ROTATE_270);
    assertThat(
            ImageHeaderParserUtils.getOrientation(
                parsers, new ByteArrayInputStream(webpPlain), arrayPool))
        .isEqualTo(ImageHeaderParser.UNKNOWN_ORIENTATION);
  }

  @Test
  public void canSkipExifInterface_truncatedInputs_returnsFalseAndPreservesStreamPosition()
      throws IOException {
    byte[][] samples =
        new byte[][] {
          new byte[0],
          new byte[] {'G', 'I', 'F', '8'},
          new byte[] {'R', 'I', 'F', 'F', 0x10, 0, 0, 0, 'W', 'E', 'B', 'P'},
          new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1},
        };
    for (byte[] sample : samples) {
      ByteArrayInputStream stream = new ByteArrayInputStream(sample);
      assertThat(ExifInterfaceImageHeaderParser.canSkipExifInterface(stream)).isFalse();
      assertThat(stream.available()).isEqualTo(sample.length);
    }
  }

  private static byte[] createGifWithPayload(int payloadSize) {
    byte[] out = new byte[6 + payloadSize];
    byte[] header = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    System.arraycopy(header, 0, out, 0, header.length);
    return out;
  }

  private static byte[] createSimpleWebp(String fourCc, int payloadSize) {
    int paddedPayload = (payloadSize & 1) == 1 ? payloadSize + 1 : payloadSize;
    int riffPayloadSize = 4 + 8 + paddedPayload;
    return ByteBuffer.allocate(8 + riffPayloadSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(riffPayloadSize)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put(fourCc.getBytes(StandardCharsets.US_ASCII))
        .putInt(payloadSize)
        .put(new byte[paddedPayload])
        .array();
  }

  private static byte[] createMalformedVp8WithTrailingExif(int orientation) {
    byte[] vp8Payload = new byte[16];
    byte[] tiff = createTiffWithOrientation(orientation);
    int riffPayloadSize = 4 + (8 + vp8Payload.length) + (8 + tiff.length);
    return ByteBuffer.allocate(8 + riffPayloadSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(riffPayloadSize)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put("VP8 ".getBytes(StandardCharsets.US_ASCII))
        .putInt(vp8Payload.length)
        .put(vp8Payload)
        .put("EXIF".getBytes(StandardCharsets.US_ASCII))
        .putInt(tiff.length)
        .put(tiff)
        .array();
  }

  private static byte[] createWebpVp8xWithoutExif(int flags, int payloadSize) {
    int vp8xPayloadSize = 10;
    int riffPayloadSize = 4 + (8 + vp8xPayloadSize) + (8 + payloadSize);
    return ByteBuffer.allocate(8 + riffPayloadSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(riffPayloadSize)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put("VP8X".getBytes(StandardCharsets.US_ASCII))
        .putInt(vp8xPayloadSize)
        .put((byte) flags)
        .put(new byte[9])
        .put("VP8 ".getBytes(StandardCharsets.US_ASCII))
        .putInt(payloadSize)
        .put(new byte[payloadSize])
        .array();
  }

  private static byte[] createWebpVp8xWithExif(int flags, int orientation) {
    byte[] tiff = createTiffWithOrientation(orientation);
    int vp8xPayloadSize = 10;
    int riffPayloadSize = 4 + (8 + vp8xPayloadSize) + (8 + tiff.length);
    return ByteBuffer.allocate(8 + riffPayloadSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(riffPayloadSize)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put("VP8X".getBytes(StandardCharsets.US_ASCII))
        .putInt(vp8xPayloadSize)
        .put((byte) flags)
        .put(new byte[9])
        .put("EXIF".getBytes(StandardCharsets.US_ASCII))
        .putInt(tiff.length)
        .put(tiff)
        .array();
  }

  private static byte[] createWebpExifWithoutVp8x(int orientation) {
    byte[] tiff = createTiffWithOrientation(orientation);
    int riffPayloadSize = 4 + 8 + tiff.length;
    return ByteBuffer.allocate(8 + riffPayloadSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(riffPayloadSize)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put("EXIF".getBytes(StandardCharsets.US_ASCII))
        .putInt(tiff.length)
        .put(tiff)
        .array();
  }

  private static byte[] createJpegWithoutExif(boolean includeXmp, int scanDataSize)
      throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD8});
    // APP0 JFIF
    byte[] jfif = "JFIF\0\1\1\0\0\1\0\1\0\0".getBytes(StandardCharsets.ISO_8859_1);
    writeJpegSegment(out, 0xE0, jfif);
    if (includeXmp) {
      byte[] xmp = "http://ns.adobe.com/xap/1.0/\0<x:xmpmeta/>".getBytes(StandardCharsets.US_ASCII);
      writeJpegSegment(out, 0xE1, xmp);
    }
    // SOS + scan data + EOI
    out.write(new byte[] {(byte) 0xFF, (byte) 0xDA});
    out.write(new byte[scanDataSize]);
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD9});
    return out.toByteArray();
  }

  private static byte[] createJpegWithXmpBeforeExif(int orientation) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD8});
    byte[] xmp = "http://ns.adobe.com/xap/1.0/\0<x:xmpmeta/>".getBytes(StandardCharsets.US_ASCII);
    writeJpegSegment(out, 0xE1, xmp);
    byte[] exif =
        concat(
            "Exif\0\0".getBytes(StandardCharsets.US_ASCII), createTiffWithOrientation(orientation));
    writeJpegSegment(out, 0xE1, exif);
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD9});
    return out.toByteArray();
  }

  private static byte[] createJpegWithFillBytesBeforeExif(int orientation) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xFF});
    byte[] exif =
        concat(
            "Exif\0\0".getBytes(StandardCharsets.US_ASCII), createTiffWithOrientation(orientation));
    writeJpegSegment(out, 0xE1, exif);
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD9});
    return out.toByteArray();
  }

  private static byte[] createPngWithoutExif(int idatSize) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
    writePngChunk(out, "IHDR", createMinimalPngIhdr());
    writePngChunk(out, "sBIT", new byte[] {8, 8, 8, 8});
    writePngChunk(out, "IDAT", new byte[idatSize]);
    writePngChunk(out, "IEND", new byte[0]);
    return out.toByteArray();
  }

  private static byte[] createLargeWebpWithTrailingExif(int vp8Size, int orientation) {
    byte[] vp8Payload = new byte[vp8Size];
    byte[] tiff = createTiffWithOrientation(orientation);
    int riffPayloadSize = 4 + (8 + vp8Payload.length) + (8 + tiff.length);
    return ByteBuffer.allocate(8 + riffPayloadSize)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(riffPayloadSize)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put("VP8 ".getBytes(StandardCharsets.US_ASCII))
        .putInt(vp8Payload.length)
        .put(vp8Payload)
        .put("EXIF".getBytes(StandardCharsets.US_ASCII))
        .putInt(tiff.length)
        .put(tiff)
        .array();
  }

  private static byte[] createPngWithExifOrientation(int orientation, boolean afterIdat)
      throws IOException {
    return createPngWithExifOrientation(orientation, afterIdat, /* idatSize= */ 256);
  }

  private static byte[] createPngWithExifOrientation(
      int orientation, boolean afterIdat, int idatSize) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
    writePngChunk(out, "IHDR", createMinimalPngIhdr());
    if (afterIdat) {
      writePngChunk(out, "IDAT", new byte[idatSize]);
      writePngChunk(out, "eXIf", createTiffWithOrientation(orientation));
    } else {
      writePngChunk(out, "eXIf", createTiffWithOrientation(orientation));
      writePngChunk(out, "IDAT", new byte[idatSize]);
    }
    writePngChunk(out, "IEND", new byte[0]);
    return out.toByteArray();
  }

  private static int indexOfAscii(byte[] data, String ascii) {
    byte[] needle = ascii.getBytes(StandardCharsets.US_ASCII);
    for (int i = 0; i <= data.length - needle.length; i++) {
      boolean match = true;
      for (int j = 0; j < needle.length; j++) {
        if (data[i + j] != needle[j]) {
          match = false;
          break;
        }
      }
      if (match) {
        return i;
      }
    }
    return -1;
  }

  private static final class RecordingArrayPool implements ArrayPool {
    private final LruArrayPool delegate = new LruArrayPool();
    int maxRequestedSize;

    @SuppressWarnings("deprecation")
    @Override
    public <T> void put(T array, Class<T> arrayClass) {
      delegate.put(array, arrayClass);
    }

    @Override
    public <T> void put(T array) {
      delegate.put(array);
    }

    @Override
    public <T> T get(int size, Class<T> arrayClass) {
      maxRequestedSize = Math.max(maxRequestedSize, size);
      return delegate.get(size, arrayClass);
    }

    @Override
    public <T> T getExact(int size, Class<T> arrayClass) {
      maxRequestedSize = Math.max(maxRequestedSize, size);
      return delegate.getExact(size, arrayClass);
    }

    @Override
    public void clearMemory() {
      delegate.clearMemory();
    }

    @Override
    public void trimMemory(int level) {
      delegate.trimMemory(level);
    }
  }

  private static byte[] createMinimalPngIhdr() {
    return ByteBuffer.allocate(13)
        .order(ByteOrder.BIG_ENDIAN)
        .putInt(1)
        .putInt(1)
        .put((byte) 8)
        .put((byte) 2)
        .put((byte) 0)
        .put((byte) 0)
        .put((byte) 0)
        .array();
  }

  private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data)
      throws IOException {
    byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
    CRC32 crc = new CRC32();
    crc.update(typeBytes);
    crc.update(data);
    ByteBuffer header = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN);
    header.putInt(data.length).put(typeBytes);
    out.write(header.array());
    out.write(data);
    ByteBuffer crcBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN);
    crcBuf.putInt((int) crc.getValue());
    out.write(crcBuf.array());
  }

  private static void writeJpegSegment(ByteArrayOutputStream out, int marker, byte[] payload)
      throws IOException {
    int totalLen = payload.length + 2;
    out.write(0xFF);
    out.write(marker);
    out.write((totalLen >> 8) & 0xFF);
    out.write(totalLen & 0xFF);
    out.write(payload);
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] result = new byte[first.length + second.length];
    System.arraycopy(first, 0, result, 0, first.length);
    System.arraycopy(second, 0, result, first.length, second.length);
    return result;
  }

  private static byte[] createTiffWithOrientation(int orientation) {
    return ByteBuffer.allocate(26)
        .order(ByteOrder.BIG_ENDIAN)
        .put("MM".getBytes(StandardCharsets.US_ASCII))
        .putShort((short) 0x002A)
        .putInt(8)
        .putShort((short) 1)
        .putShort((short) 0x0112)
        .putShort((short) 3)
        .putInt(1)
        .putShort((short) orientation)
        .putShort((short) 0)
        .putInt(0)
        .array();
  }

  private static final class CountingInputStream extends FilterInputStream {
    private int currentBytesRead;
    private int markedBytesRead;
    int maxBytesRead;

    CountingInputStream(InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      int b = super.read();
      if (b >= 0) {
        currentBytesRead++;
        maxBytesRead = Math.max(maxBytesRead, currentBytesRead);
      }
      return b;
    }

    @Override
    public int read(@NonNull byte[] b, int off, int len) throws IOException {
      int count = super.read(b, off, len);
      if (count > 0) {
        currentBytesRead += count;
        maxBytesRead = Math.max(maxBytesRead, currentBytesRead);
      }
      return count;
    }

    @Override
    public long skip(long n) throws IOException {
      long skipped = super.skip(n);
      if (skipped > 0) {
        currentBytesRead += (int) skipped;
        maxBytesRead = Math.max(maxBytesRead, currentBytesRead);
      }
      return skipped;
    }

    @Override
    public synchronized void mark(int readlimit) {
      super.mark(readlimit);
      markedBytesRead = currentBytesRead;
    }

    @Override
    public synchronized void reset() throws IOException {
      super.reset();
      currentBytesRead = markedBytesRead;
    }
  }

  private static final class UnmarkableInputStream extends FilterInputStream {
    UnmarkableInputStream(byte[] data) {
      super(new ByteArrayInputStream(data));
    }

    @Override
    public boolean markSupported() {
      return false;
    }

    @Override
    public synchronized void mark(int readlimit) {}

    @Override
    public synchronized void reset() {
      throw new UnsupportedOperationException("mark/reset not supported");
    }
  }
}
