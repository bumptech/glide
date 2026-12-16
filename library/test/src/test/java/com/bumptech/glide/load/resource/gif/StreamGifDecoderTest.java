package com.bumptech.glide.load.resource.gif;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.GlideExperiments;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.StreamLocalUriFetcher;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.load.resource.bitmap.RecyclableBufferedInputStream;
import com.bumptech.glide.tests.ContentResolverShadow;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = ROBOLECTRIC_SDK,
    shadows = {ContentResolverShadow.class})
public class StreamGifDecoderTest {
  private static final byte[] GIF_HEADER = new byte[] {0x47, 0x49, 0x46};

  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  @Mock private ResourceDecoder<ByteBuffer, GifDrawable> byteBufferDecoder;
  private StreamGifDecoder decoder;
  private Options options;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);

    List<ImageHeaderParser> parsers = new ArrayList<>();
    parsers.add(new DefaultImageHeaderParser());

    decoder = new StreamGifDecoder(parsers, byteBufferDecoder, new LruArrayPool());
    options = new Options();
  }

  @Test
  public void doesNotHandleStreamIfEnabledButNotAGif() throws IOException {
    assertThat(decoder.handles(new ByteArrayInputStream(new byte[0]), options)).isFalse();
  }

  @Test
  public void handlesStreamIfContainsGifHeaderAndDisabledIsNotSet() throws IOException {
    assertThat(decoder.handles(new ByteArrayInputStream(GIF_HEADER), options)).isTrue();
  }

  @Test
  public void handlesStreamIfContainsGifHeaderAndDisabledIsFalse() throws IOException {
    options.set(GifOptions.DISABLE_ANIMATION, false);
    assertThat(decoder.handles(new ByteArrayInputStream(GIF_HEADER), options)).isTrue();
  }

  @Test
  public void doesNotHandleStreamIfDisabled() throws IOException {
    options.set(GifOptions.DISABLE_ANIMATION, true);
    assertThat(decoder.handles(new ByteArrayInputStream(GIF_HEADER), options)).isFalse();
  }

  @Test
  public void decode_withExperimentDisabled_usesLegacyHeapByteBuffer() throws IOException {
    byte[] payload = new byte[128 * 1024];
    System.arraycopy(GIF_HEADER, 0, payload, 0, GIF_HEADER.length);
    for (int i = GIF_HEADER.length; i < payload.length; i++) {
      payload[i] = (byte) (i & 0xFF);
    }
    File file = tempFolder.newFile("legacy.gif");
    try (FileOutputStream fos = new FileOutputStream(file)) {
      fos.write(payload);
    }

    try (FileInputStream fis = new FileInputStream(file);
        RecyclableBufferedInputStream rbis =
            new RecyclableBufferedInputStream(fis, new LruArrayPool())) {
      rbis.mark(5 * 1024 * 1024);
      assertThat(decoder.handles(rbis, options)).isTrue();
      rbis.reset();

      decoder.decode(rbis, 100, 100, options);
    }

    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(byteBufferDecoder).decode(captor.capture(), anyInt(), anyInt(), any(Options.class));
    ByteBuffer decoded = captor.getValue();
    assertThat(decoded.isDirect()).isFalse();
    assertThat(decoded.isReadOnly()).isFalse();
    byte[] actual = new byte[decoded.remaining()];
    decoded.get(actual);
    assertThat(actual).isEqualTo(payload);
  }

  @Test
  public void decode_withMemoryOptimization_fromSeekableFile_usesWritableDirectByteBuffer()
      throws IOException {
    StreamGifDecoder optimizedDecoder =
        newDecoder(
            GlideExperimentsTestUtil.withExperiment(
                new GlideBuilder.EnableStreamGifMemoryOptimization()));
    byte[] payload = new byte[128 * 1024];
    System.arraycopy(GIF_HEADER, 0, payload, 0, GIF_HEADER.length);
    for (int i = GIF_HEADER.length; i < payload.length; i++) {
      payload[i] = (byte) (i & 0xFF);
    }
    File file = tempFolder.newFile("direct_only.gif");
    try (FileOutputStream fos = new FileOutputStream(file)) {
      fos.write(payload);
    }

    try (FileInputStream fis = new FileInputStream(file);
        RecyclableBufferedInputStream rbis =
            new RecyclableBufferedInputStream(fis, new LruArrayPool())) {
      rbis.mark(5 * 1024 * 1024);
      assertThat(optimizedDecoder.handles(rbis, options)).isTrue();
      rbis.reset();

      optimizedDecoder.decode(rbis, 100, 100, options);
    }

    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(byteBufferDecoder).decode(captor.capture(), anyInt(), anyInt(), any(Options.class));
    ByteBuffer decoded = captor.getValue();
    assertThat(decoded.isDirect()).isTrue();
    assertThat(decoded.isReadOnly()).isFalse();
    byte[] actual = new byte[decoded.remaining()];
    decoded.get(actual);
    assertThat(actual).isEqualTo(payload);
  }

  @Test
  public void decode_fromNonSeekableStream_withMemoryOptimization_growsDirectByteBuffer()
      throws IOException {
    StreamGifDecoder optimizedDecoder =
        newDecoder(
            GlideExperimentsTestUtil.withExperiment(
                new GlideBuilder.EnableStreamGifMemoryOptimization()));
    byte[] payload = new byte[200 * 1024];
    System.arraycopy(GIF_HEADER, 0, payload, 0, GIF_HEADER.length);
    for (int i = GIF_HEADER.length; i < payload.length; i++) {
      payload[i] = (byte) ((i * 31) & 0xFF);
    }

    optimizedDecoder.decode(new ByteArrayInputStream(payload), 100, 100, options);

    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(byteBufferDecoder).decode(captor.capture(), anyInt(), anyInt(), any(Options.class));
    ByteBuffer decoded = captor.getValue();
    assertThat(decoded.isDirect()).isTrue();
    byte[] actual = new byte[decoded.remaining()];
    decoded.get(actual);
    assertThat(actual).isEqualTo(payload);
  }

  @Test
  public void decode_whenStreamCancelled_returnsNullWithoutDelegating() throws IOException {
    StreamGifDecoder optimizedDecoder =
        newDecoder(
            GlideExperimentsTestUtil.withExperiment(
                new GlideBuilder.EnableStreamGifMemoryOptimization()));
    Context context = ApplicationProvider.getApplicationContext();
    Uri uri = Uri.parse("file://cancelled.gif");
    ContentResolver contentResolver = context.getContentResolver();
    ContentResolverShadow shadow = Shadow.extract(contentResolver);
    shadow.registerInputStream(uri, new ByteArrayInputStream(GIF_HEADER));

    StreamLocalUriFetcher fetcher =
        new StreamLocalUriFetcher(
            contentResolver,
            uri,
            /* useMediaStoreApisIfAvailable= */ false,
            /* enableCancellation= */ true);
    AtomicReference<InputStream> loaded = new AtomicReference<>();
    fetcher.loadData(
        Priority.NORMAL,
        new DataFetcher.DataCallback<InputStream>() {
          @Override
          public void onDataReady(InputStream data) {
            loaded.set(data);
          }

          @Override
          public void onLoadFailed(Exception e) {}
        });
    fetcher.cancel();

    assertThat(optimizedDecoder.decode(loaded.get(), 100, 100, options)).isNull();
    try (RecyclableBufferedInputStream wrapped =
        new RecyclableBufferedInputStream(loaded.get(), new LruArrayPool())) {
      assertThat(optimizedDecoder.decode(wrapped, 100, 100, options)).isNull();
    }
    verify(byteBufferDecoder, never()).decode(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void decode_withMmapEnabled_mapsReadOnlyDirectByteBuffer() throws IOException {
    StreamGifDecoder mmapDecoder =
        newDecoder(
            GlideExperimentsTestUtil.withExperiments(
                new GlideBuilder.EnableStreamGifMemoryOptimization(),
                new GlideBuilder.EnableStreamGifFileMmap()));
    byte[] payload = new byte[128 * 1024];
    System.arraycopy(GIF_HEADER, 0, payload, 0, GIF_HEADER.length);
    for (int i = GIF_HEADER.length; i < payload.length; i++) {
      payload[i] = (byte) (i & 0xFF);
    }
    File file = tempFolder.newFile("sample.gif");
    try (FileOutputStream fos = new FileOutputStream(file)) {
      fos.write(payload);
    }

    try (FileInputStream fis = new FileInputStream(file);
        RecyclableBufferedInputStream rbis =
            new RecyclableBufferedInputStream(fis, new LruArrayPool())) {
      rbis.mark(5 * 1024 * 1024);
      assertThat(mmapDecoder.handles(rbis, options)).isTrue();
      rbis.reset();

      mmapDecoder.decode(rbis, 100, 100, options);
    }

    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(byteBufferDecoder).decode(captor.capture(), anyInt(), anyInt(), any(Options.class));
    ByteBuffer decoded = captor.getValue();
    assertThat(decoded.isDirect()).isTrue();
    assertThat(decoded.isReadOnly()).isTrue();
    byte[] actual = new byte[decoded.remaining()];
    decoded.get(actual);
    assertThat(actual).isEqualTo(payload);
  }

  @Test
  public void decode_fromNonSeekableStream_withMmapOnly_fallsBackToLegacyHeapByteBuffer()
      throws IOException {
    StreamGifDecoder mmapOnlyDecoder =
        newDecoder(
            GlideExperimentsTestUtil.withExperiment(new GlideBuilder.EnableStreamGifFileMmap()));
    byte[] payload = new byte[64 * 1024];
    System.arraycopy(GIF_HEADER, 0, payload, 0, GIF_HEADER.length);
    for (int i = GIF_HEADER.length; i < payload.length; i++) {
      payload[i] = (byte) ((i * 17) & 0xFF);
    }

    mmapOnlyDecoder.decode(new ByteArrayInputStream(payload), 100, 100, options);

    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(byteBufferDecoder).decode(captor.capture(), anyInt(), anyInt(), any(Options.class));
    ByteBuffer decoded = captor.getValue();
    assertThat(decoded.isDirect()).isFalse();
    byte[] actual = new byte[decoded.remaining()];
    decoded.get(actual);
    assertThat(actual).isEqualTo(payload);
  }

  private StreamGifDecoder newDecoder(GlideExperiments experiments) {
    List<ImageHeaderParser> parsers = new ArrayList<>();
    parsers.add(new DefaultImageHeaderParser());
    return new StreamGifDecoder(parsers, byteBufferDecoder, new LruArrayPool(), experiments);
  }
}
