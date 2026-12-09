package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;

import android.os.Build;
import android.os.ParcelFileDescriptor;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.Options;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBuild;

@RunWith(RobolectricTestParameterInjector.class)
@Config(sdk = Build.VERSION_CODES.Q)
public final class ImageDecoderSupportTest {

  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  private Options options;

  @Before
  public void setUp() {
    options = new Options();
  }

  @Test
  public void hasExplicitVideoFrame_withoutTargetFrame_returnsFalse() {
    assertThat(ImageDecoderSupport.hasExplicitVideoFrame(options)).isFalse();
  }

  @Test
  public void hasExplicitVideoFrame_withDefaultFrame_returnsFalse() {
    options.set(VideoDecoder.TARGET_FRAME, VideoDecoder.DEFAULT_FRAME);
    assertThat(ImageDecoderSupport.hasExplicitVideoFrame(options)).isFalse();
  }

  @Test
  public void hasExplicitVideoFrame_withZeroFrame_returnsFalse() {
    options.set(VideoDecoder.TARGET_FRAME, 0L);
    assertThat(ImageDecoderSupport.hasExplicitVideoFrame(options)).isFalse();
  }

  @Test
  public void hasExplicitVideoFrame_withPositiveFrame_returnsTrue() {
    options.set(VideoDecoder.TARGET_FRAME, 1000L);
    assertThat(ImageDecoderSupport.hasExplicitVideoFrame(options)).isTrue();
  }

  @Test
  public void isSupportedImageType_withUnknown_returnsFalse() {
    assertThat(ImageDecoderSupport.isSupportedImageType(ImageType.UNKNOWN)).isFalse();
  }

  @Test
  public void isSupportedImageType_withJpeg_returnsTrue() {
    assertThat(ImageDecoderSupport.isSupportedImageType(ImageType.JPEG)).isTrue();
  }

  @Test
  public void isSafeToTryDecoding_onNonHuaweiOrHonorDeviceWithLargeFile_returnsTrue()
      throws IOException {
    ShadowBuild.setManufacturer("Google");
    File file = createFileOfSize(512L * 1024 * 1024 + 1);
    try (ParcelFileDescriptor pfd =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
      assertThat(ImageDecoderSupport.isSafeToTryDecoding(pfd)).isTrue();
    }
  }

  @Test
  public void isSafeToTryDecoding_onHonorDeviceWithinLimit_returnsTrue() throws IOException {
    ShadowBuild.setManufacturer("HONOR");
    File file = createFileOfSize(512L * 1024 * 1024);
    try (ParcelFileDescriptor pfd =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
      assertThat(ImageDecoderSupport.isSafeToTryDecoding(pfd)).isTrue();
    }
  }

  @Test
  public void isSafeToTryDecoding_onHonorDeviceAboveLimit_returnsFalse() throws IOException {
    ShadowBuild.setManufacturer("HONOR");
    File file = createFileOfSize(512L * 1024 * 1024 + 1);
    try (ParcelFileDescriptor pfd =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
      assertThat(ImageDecoderSupport.isSafeToTryDecoding(pfd)).isFalse();
    }
  }

  @Test
  public void isSafeToTryDecoding_onHuaweiDeviceAboveLimit_returnsFalse() throws IOException {
    ShadowBuild.setManufacturer("HUAWEI");
    File file = createFileOfSize(512L * 1024 * 1024 + 1);
    try (ParcelFileDescriptor pfd =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) {
      assertThat(ImageDecoderSupport.isSafeToTryDecoding(pfd)).isFalse();
    }
  }

  private File createFileOfSize(long sizeBytes) throws IOException {
    File file = temporaryFolder.newFile();
    try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
      raf.setLength(sizeBytes);
    }
    return file;
  }

  @Test
  public void hasRawImageHeader_byteBuffer_rawSignatures_returnsTrue(
      @TestParameter RawSignature signature) {
    assertThat(ImageDecoderSupport.hasRawImageHeader(ByteBuffer.wrap(signature.toPaddedBytes())))
        .isTrue();
  }

  @Test
  public void hasRawImageHeader_byteBuffer_otherSignatures_returnsFalse(
      @TestParameter NonRawSignature signature) {
    assertThat(ImageDecoderSupport.hasRawImageHeader(ByteBuffer.wrap(signature.toPaddedBytes())))
        .isFalse();
  }

  @Test
  public void hasRawImageHeader_byteBuffer_littleEndianOrder_returnsTrue() {
    ByteBuffer buffer =
        ByteBuffer.wrap(withPadding(new byte[] {'I', 'I', '*', 0})).order(ByteOrder.LITTLE_ENDIAN);

    assertThat(ImageDecoderSupport.hasRawImageHeader(buffer)).isTrue();
    assertThat(buffer.order()).isEqualTo(ByteOrder.LITTLE_ENDIAN);
  }

  @Test
  public void hasRawImageHeader_byteBuffer_readsFromPositionWithoutMovingIt() {
    ByteBuffer buffer = ByteBuffer.wrap(new byte[] {0, 0, 'I', 'I', '*', 0, 1, 2});
    buffer.position(2);

    assertThat(ImageDecoderSupport.hasRawImageHeader(buffer)).isTrue();
    assertThat(buffer.position()).isEqualTo(2);
  }

  @Test
  public void hasRawImageHeader_byteBuffer_tooShort_returnsFalse() {
    assertThat(ImageDecoderSupport.hasRawImageHeader(ByteBuffer.wrap(new byte[] {'I', 'I', '*'})))
        .isFalse();
  }

  @Test
  public void hasRawImageHeader_inputStream_rawSignature_returnsTrueAndResetsStream()
      throws IOException {
    InputStream stream = new ByteArrayInputStream(withPadding(new byte[] {'M', 'M', 0, '*'}));

    assertThat(ImageDecoderSupport.hasRawImageHeader(stream)).isTrue();
    assertThat(stream.read()).isEqualTo('M');
  }

  @Test
  public void hasRawImageHeader_inputStream_otherSignature_returnsFalseAndResetsStream()
      throws IOException {
    InputStream stream = new ByteArrayInputStream(withPadding(new byte[] {'G', 'I', 'F', '8'}));

    assertThat(ImageDecoderSupport.hasRawImageHeader(stream)).isFalse();
    assertThat(stream.read()).isEqualTo('G');
  }

  @Test
  public void hasRawImageHeader_inputStream_tooShort_returnsFalseAndResetsStream()
      throws IOException {
    InputStream stream = new ByteArrayInputStream(new byte[] {'I', 'I'});

    assertThat(ImageDecoderSupport.hasRawImageHeader(stream)).isFalse();
    assertThat(stream.read()).isEqualTo('I');
  }

  @Test
  public void hasRawImageHeader_inputStream_withoutMarkSupport_returnsNullWithoutReading()
      throws IOException {
    InputStream stream =
        new FilterInputStream(new ByteArrayInputStream(new byte[] {'I', 'I', '*', 0})) {
          @Override
          public boolean markSupported() {
            return false;
          }
        };

    assertThat(ImageDecoderSupport.hasRawImageHeader(stream)).isNull();
    assertThat(stream.read()).isEqualTo('I');
  }

  @Test
  public void isRawImageMimeType_rawTypes_returnsTrue() {
    assertThat(ImageDecoderSupport.isRawImageMimeType("image/x-adobe-dng")).isTrue();
    assertThat(ImageDecoderSupport.isRawImageMimeType("image/X-Sony-ARW")).isTrue();
  }

  @Test
  public void isRawImageMimeType_otherTypes_returnsFalse() {
    assertThat(ImageDecoderSupport.isRawImageMimeType("image/jpeg")).isFalse();
    assertThat(ImageDecoderSupport.isRawImageMimeType("image/heic")).isFalse();
  }

  private enum RawSignature {
    INTEL_TIFF('I', 'I', '*', 0),
    MOTOROLA_TIFF('M', 'M', 0, '*'),
    INTEL_ORF('I', 'I', 'R', 'O'),
    INTEL_ORF_ALTERNATE('I', 'I', 'R', 'S'),
    MOTOROLA_ORF('M', 'M', 'O', 'R'),
    RW2('I', 'I', 'U', 0),
    RAF('F', 'U', 'J', 'I');

    private final byte b0;
    private final byte b1;
    private final byte b2;
    private final byte b3;

    RawSignature(int b0, int b1, int b2, int b3) {
      this.b0 = (byte) b0;
      this.b1 = (byte) b1;
      this.b2 = (byte) b2;
      this.b3 = (byte) b3;
    }

    byte[] toPaddedBytes() {
      return withPadding(new byte[] {b0, b1, b2, b3});
    }
  }

  private enum NonRawSignature {
    JPEG(0xFF, 0xD8, 0xFF, 0xE1),
    PNG(0x89, 'P', 'N', 'G'),
    GIF('G', 'I', 'F', '8'),
    WEBP('R', 'I', 'F', 'F'),
    // HEIF and AVIF start with a box size.
    ISOBMFF(0, 0, 0, 0x1C),
    BMP('B', 'M', 0, 0);

    private final byte b0;
    private final byte b1;
    private final byte b2;
    private final byte b3;

    NonRawSignature(int b0, int b1, int b2, int b3) {
      this.b0 = (byte) b0;
      this.b1 = (byte) b1;
      this.b2 = (byte) b2;
      this.b3 = (byte) b3;
    }

    byte[] toPaddedBytes() {
      return withPadding(new byte[] {b0, b1, b2, b3});
    }
  }

  private static byte[] withPadding(byte[] signature) {
    return Arrays.copyOf(signature, signature.length + 16);
  }
}
