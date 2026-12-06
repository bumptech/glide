package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.google.common.collect.ImmutableList;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class InputStreamBitmapImageDecoderResourceDecoderTest {

  private Options options;
  private ImmutableList<ImageHeaderParser> parsers;

  @Before
  public void setUp() {
    options = new Options();
    parsers = ImmutableList.of(new DefaultImageHeaderParser());
  }

  @Test
  public void decode_withHeapBuffer_readsFullStream() throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        new InputStreamBitmapImageDecoderResourceDecoder(
            parsers, /* useHeapBuffer= */ true, /* arrayPool= */ null, /* useArrayPool= */ false);
    byte[] data = new byte[] {1, 2, 3, 4};
    InputStream stream = new ByteArrayInputStream(data);

    try {
      decoder.decode(stream, 100, 100, options);
    } catch (Exception e) {
      // Expecting potential failure due to missing shadows in unit test environment,
      // but the stream should still be read.
    }

    // Verify that the stream was fully read
    assertThat(stream.read()).isEqualTo(-1);
  }

  @Test
  public void decode_withDirectBuffer_readsFullStream() throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        new InputStreamBitmapImageDecoderResourceDecoder(
            parsers, /* useHeapBuffer= */ false, /* arrayPool= */ null, /* useArrayPool= */ false);
    byte[] data = new byte[] {1, 2, 3, 4};
    InputStream stream = new ByteArrayInputStream(data);

    try {
      decoder.decode(stream, 100, 100, options);
    } catch (Exception e) {
      // Expecting potential failure due to missing shadows in unit test environment.
    }

    // Verify that the stream was fully read
    assertThat(stream.read()).isEqualTo(-1);
  }

  @Test
  public void decode_withArrayPool_readsFullStream() throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        new InputStreamBitmapImageDecoderResourceDecoder(
            parsers,
            /* useHeapBuffer= */ true,
            new LruArrayPool(1024 * 1024),
            /* useArrayPool= */ true);
    byte[] data = new byte[] {1, 2, 3, 4};
    InputStream stream = new ByteArrayInputStream(data);

    try {
      decoder.decode(stream, 100, 100, options);
    } catch (Exception e) {
      // Expecting potential failure due to missing shadows in unit test environment.
    }

    // Verify that the stream was fully read
    assertThat(stream.read()).isEqualTo(-1);
  }

  @Test
  public void decode_withMalformedStream_returnsNull() throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        new InputStreamBitmapImageDecoderResourceDecoder(
            parsers,
            /* useHeapBuffer= */ true,
            new LruArrayPool(1024 * 1024),
            /* useArrayPool= */ true);
    byte[] corruptData = new byte[] {0, 1, 2, 3, 4, 5};
    InputStream stream = new ByteArrayInputStream(corruptData);

    assertThat(decoder.decode(stream, 100, 100, options)).isNull();
  }

  @Test
  public void handles_withRejectExplicitVideoFrames_positiveTargetFrame_returnsFalse()
      throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        newDecoder(/* rejectExplicitVideoFrames= */ true);
    options.set(VideoDecoder.TARGET_FRAME, 1000L);
    assertThat(decoder.handles(new ByteArrayInputStream(new byte[] {1, 2, 3, 4}), options))
        .isFalse();
  }

  @Test
  public void handles_withRejectExplicitVideoFrames_zeroTargetFrame_returnsTrue()
      throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        newDecoder(/* rejectExplicitVideoFrames= */ true);
    options.set(VideoDecoder.TARGET_FRAME, 0L);
    assertThat(decoder.handles(new ByteArrayInputStream(new byte[] {1, 2, 3, 4}), options))
        .isTrue();
  }

  @Test
  public void handles_withoutRejectExplicitVideoFrames_positiveTargetFrame_returnsTrue()
      throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        newDecoder(/* rejectExplicitVideoFrames= */ false);
    options.set(VideoDecoder.TARGET_FRAME, 1000L);
    assertThat(decoder.handles(new ByteArrayInputStream(new byte[] {1, 2, 3, 4}), options))
        .isTrue();
  }

  private InputStreamBitmapImageDecoderResourceDecoder newDecoder(
      boolean rejectExplicitVideoFrames) {
    return new InputStreamBitmapImageDecoderResourceDecoder(
        parsers,
        /* useHeapBuffer= */ true,
        /* arrayPool= */ null,
        /* useArrayPool= */ false,
        /* respectExifOrientation= */ false,
        rejectExplicitVideoFrames);
  }

  @Test
  public void handles_withoutArrayPool_rawImage_returnsFalse() throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        new InputStreamBitmapImageDecoderResourceDecoder(
            parsers, /* useHeapBuffer= */ true, /* arrayPool= */ null, /* useArrayPool= */ false);
    InputStream stream = new ByteArrayInputStream(new byte[] {'I', 'I', '*', 0, 8, 0, 0, 0});

    assertThat(decoder.handles(stream, options)).isFalse();
  }

  @Test
  public void handles_withoutArrayPool_otherImage_returnsTrueAndLeavesStreamAtStart()
      throws IOException {
    InputStreamBitmapImageDecoderResourceDecoder decoder =
        new InputStreamBitmapImageDecoderResourceDecoder(
            parsers, /* useHeapBuffer= */ true, /* arrayPool= */ null, /* useArrayPool= */ false);
    InputStream stream = new ByteArrayInputStream(new byte[] {'G', 'I', 'F', '8', '9', 'a'});

    assertThat(decoder.handles(stream, options)).isTrue();
    assertThat(stream.read()).isEqualTo('G');
  }
}
