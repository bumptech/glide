package com.bumptech.glide.integration.avif;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.integration.avif.test.R;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.request.target.Target;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class AvifByteBufferBitmapDecoderTest {
  private final Context context = ApplicationProvider.getApplicationContext();
  private final AvifByteBufferBitmapDecoder decoder =
      new AvifByteBufferBitmapDecoder(new BitmapPoolAdapter());

  @Test
  public void decode_withOpaqueImage_returnsBitmapWithoutAlpha() throws IOException {
    Bitmap bitmap = decode(R.raw.opaque_avif);

    assertThat(bitmap.hasAlpha()).isFalse();
  }

  @Test
  public void decode_withTransparentImage_returnsBitmapWithAlpha() throws IOException {
    Bitmap bitmap = decode(R.raw.transparent_avif);

    assertThat(bitmap.hasAlpha()).isTrue();
    assertThat(Color.alpha(bitmap.getPixel(0, 0))).isEqualTo(0);
    assertThat(Color.alpha(bitmap.getPixel(bitmap.getWidth() - 1, 0))).isEqualTo(255);
  }

  private Bitmap decode(int resourceId) throws IOException {
    Resource<Bitmap> resource =
        decoder.decode(
            ByteBuffer.wrap(readResource(resourceId)),
            Target.SIZE_ORIGINAL,
            Target.SIZE_ORIGINAL,
            new Options());
    assertThat(resource).isNotNull();
    return resource.get();
  }

  private byte[] readResource(int resourceId) throws IOException {
    try (InputStream is = context.getResources().openRawResource(resourceId)) {
      ByteArrayOutputStream os = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = is.read(buffer)) != -1) {
        os.write(buffer, 0, read);
      }
      return os.toByteArray();
    }
  }
}
