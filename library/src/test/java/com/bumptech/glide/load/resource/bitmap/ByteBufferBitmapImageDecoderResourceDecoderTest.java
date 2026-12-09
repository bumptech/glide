package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.load.Options;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class ByteBufferBitmapImageDecoderResourceDecoderTest {

  private final ByteBufferBitmapImageDecoderResourceDecoder decoder =
      new ByteBufferBitmapImageDecoderResourceDecoder();
  private final Options options = new Options();

  @Test
  public void handles_rawImage_returnsFalse() throws IOException {
    ByteBuffer buffer = ByteBuffer.wrap(new byte[] {'I', 'I', '*', 0, 8, 0, 0, 0});

    assertThat(decoder.handles(buffer, options)).isFalse();
  }

  @Test
  public void handles_otherImage_returnsTrueAndLeavesBufferAtStart() throws IOException {
    ByteBuffer buffer = ByteBuffer.wrap(new byte[] {'G', 'I', 'F', '8', '9', 'a'});

    assertThat(decoder.handles(buffer, options)).isTrue();
    assertThat(buffer.position()).isEqualTo(0);
  }
}
