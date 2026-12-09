package com.bumptech.glide;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoader.LoadData;
import com.bumptech.glide.load.model.UnitModelLoader;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.load.resource.gif.GifDrawable;
import com.bumptech.glide.module.AppGlideModule;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.tests.TearDownGlide;
import com.bumptech.glide.util.GlideSuppliers.GlideSupplier;
import com.google.common.collect.ImmutableList;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

@RunWith(AndroidJUnit4.class)
@Config(sdk = Build.VERSION_CODES.Q)
public class RegistryFactoryTest {
  @Rule public final TearDownGlide tearDownGlide = new TearDownGlide();
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
  private final Context context = ApplicationProvider.getApplicationContext();

  private static final class TestException extends RuntimeException {
    private static final long serialVersionUID = 2334956185897161236L;
  }

  @Test
  public void create_whenCalledTwiceWithThrowingModule_throwsOriginalException() {
    AppGlideModule throwingAppGlideModule =
        new AppGlideModule() {
          @Override
          public void registerComponents(
              @NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {
            throw new TestException();
          }
        };

    Glide glide = Glide.get(context);
    GlideSupplier<Registry> registrySupplier =
        RegistryFactory.lazilyCreateAndInitializeRegistry(
            glide, /* manifestModules= */ ImmutableList.of(), throwingAppGlideModule);

    assertThrows(
        TestException.class,
        new ThrowingRunnable() {
          @Override
          public void run() {
            registrySupplier.get();
          }
        });

    assertThrows(
        TestException.class,
        new ThrowingRunnable() {
          @Override
          public void run() {
            registrySupplier.get();
          }
        });
  }

  @Test
  public void lazilyCreate_whenImageDecoderEnabled_localGifLoadsAsAnimated() throws Exception {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return;
    }
    GlideBuilder builder = new GlideBuilder();
    builder.setImageDecoderEnabledForBitmaps(true);
    builder.setUriImageDecoderEnabled(true);
    Glide.init(context, builder);

    ContentValues values = new ContentValues();
    values.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
    Uri gifUri =
        context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    try (OutputStream os = context.getContentResolver().openOutputStream(gifUri)) {
      os.write(TINY_GIF);
    }

    // Load the GIF as a Drawable on a background thread.
    Future<Drawable> future =
        Executors.newSingleThreadExecutor()
            .submit(() -> Glide.with(context).asDrawable().load(gifUri).submit().get());

    Drawable drawable = future.get(5, TimeUnit.SECONDS);

    assertThat(drawable).isInstanceOf(GifDrawable.class);
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.VANILLA_ICE_CREAM)
  public void uriImageDecoderEnabled_api35_localRawImageIsDecodedWithBitmapFactory()
      throws Exception {
    InBitmapRecordingBitmapPool bitmapPool = new InBitmapRecordingBitmapPool();
    initGlideWithUriImageDecoder(bitmapPool);
    // Robolectric cannot decode a RAW file, so a BMP stands in for it: like a RAW file, Glide does
    // not recognise its header and BitmapFactory can decode it. The MIME type marks it as RAW.
    Uri rawUri = insertIntoMediaStore("image/x-adobe-dng", createTenByTenBmp());

    Bitmap bitmap = loadBitmapOnBackgroundThread(rawUri);

    assertThat(bitmap).isNotNull();
    assertThat(bitmapPool.wasInBitmapRequested()).isTrue();
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.VANILLA_ICE_CREAM)
  public void uriImageDecoderEnabled_api35_localBmpIsDecodedWithImageDecoder() throws Exception {
    InBitmapRecordingBitmapPool bitmapPool = new InBitmapRecordingBitmapPool();
    initGlideWithUriImageDecoder(bitmapPool);
    Uri bmpUri = insertIntoMediaStore("image/bmp", createTenByTenBmp());

    Bitmap bitmap = loadBitmapOnBackgroundThread(bmpUri);

    assertThat(bitmap).isNotNull();
    assertThat(bitmapPool.wasInBitmapRequested()).isFalse();
  }

  @Test
  public void imageDecoderDecodesTinyGif() throws Exception {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return;
    }
    ContentValues values = new ContentValues();
    values.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
    Uri gifUri =
        context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    try (OutputStream os = context.getContentResolver().openOutputStream(gifUri)) {
      os.write(TINY_GIF);
    }

    android.graphics.ImageDecoder.Source source =
        android.graphics.ImageDecoder.createSource(context.getContentResolver(), gifUri);
    try {
      Bitmap bitmap = android.graphics.ImageDecoder.decodeBitmap(source);
      System.out.println("ImageDecoder succeeded: " + bitmap);
    } catch (Throwable t) {
      System.out.println("ImageDecoder failed!");
      t.printStackTrace();
      throw new RuntimeException(t);
    }
  }

  @Test
  public void
      fileModelLoaders_whenPrioritizeFileDescriptorOverInputStreamDisabled_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), new File("/tmp/image.jpg"));

    assertThat(dataClasses)
        .containsExactly(
            ByteBuffer.class, InputStream.class, ParcelFileDescriptor.class, File.class)
        .inOrder();
  }

  @Test
  public void
      fileModelLoaders_whenPrioritizeFileDescriptorOverInputStreamEnabled_prefersParcelFileDescriptor() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), new File("/tmp/image.jpg"));

    assertThat(dataClasses)
        .containsExactly(
            ByteBuffer.class, ParcelFileDescriptor.class, InputStream.class, File.class)
        .inOrder();
  }

  @Test
  public void fileModelLoaders_withoutImageDecoderForBitmaps_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ false,
        /* prioritizeFileDescriptorOverInputStream= */ true);

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), new File("/tmp/image.jpg"));

    assertThat(dataClasses)
        .containsExactly(
            ByteBuffer.class, InputStream.class, ParcelFileDescriptor.class, File.class)
        .inOrder();
  }

  @Test
  public void
      stringModelLoaders_whenPrioritizeFileDescriptorOverInputStreamDisabled_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), "/tmp/image.jpg");

    assertThat(dataClasses)
        .containsExactly(InputStream.class, ParcelFileDescriptor.class, AssetFileDescriptor.class)
        .inOrder();
  }

  @Test
  public void
      stringModelLoaders_whenPrioritizeFileDescriptorOverInputStreamEnabled_prefersFileDescriptorsOverInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), "/tmp/image.jpg");

    assertThat(dataClasses)
        .containsExactly(ParcelFileDescriptor.class, AssetFileDescriptor.class, InputStream.class)
        .inOrder();
  }

  @Test
  public void
      contentUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamDisabled_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);
    Uri contentUri = Uri.parse("content://com.example.provider/images/1");

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), contentUri);

    assertThat(dataClasses)
        .containsExactly(
            InputStream.class,
            ParcelFileDescriptor.class,
            AssetFileDescriptor.class,
            contentUri.getClass())
        .inOrder();
  }

  @Test
  public void
      contentUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamEnabled_prefersFileDescriptorsOverInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Uri contentUri = Uri.parse("content://com.example.provider/images/1");

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), contentUri);

    assertThat(dataClasses)
        .containsExactly(
            ParcelFileDescriptor.class,
            AssetFileDescriptor.class,
            InputStream.class,
            contentUri.getClass())
        .inOrder();
  }

  @Test
  public void
      mediaStoreUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamDisabled_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);
    Uri mediaStoreUri =
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath("1").build();

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), mediaStoreUri);

    assertThat(dataClasses)
        .containsExactly(
            InputStream.class,
            ParcelFileDescriptor.class,
            InputStream.class,
            ParcelFileDescriptor.class,
            AssetFileDescriptor.class,
            File.class,
            mediaStoreUri.getClass())
        .inOrder();
  }

  @Test
  public void
      mediaStoreUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamEnabled_prefersFileDescriptorsOverInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Uri mediaStoreUri =
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath("1").build();

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), mediaStoreUri);

    assertThat(dataClasses)
        .containsExactly(
            ParcelFileDescriptor.class,
            InputStream.class,
            ParcelFileDescriptor.class,
            AssetFileDescriptor.class,
            InputStream.class,
            File.class,
            mediaStoreUri.getClass())
        .inOrder();
  }

  @Test
  public void
      assetUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamDisabled_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);
    Uri assetUri = Uri.parse("file:///android_asset/image.jpg");

    List<Class<?>> dataClasses = getFetcherDataClasses(Glide.get(context).getRegistry(), assetUri);

    assertThat(dataClasses).containsAtLeast(InputStream.class, AssetFileDescriptor.class).inOrder();
  }

  @Test
  public void
      assetUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamEnabled_prefersAssetFileDescriptor() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Uri assetUri = Uri.parse("file:///android_asset/image.jpg");

    List<Class<?>> dataClasses = getFetcherDataClasses(Glide.get(context).getRegistry(), assetUri);

    assertThat(dataClasses).containsAtLeast(AssetFileDescriptor.class, InputStream.class).inOrder();
  }

  @Test
  public void
      resourceUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamDisabled_prefersInputStream() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);
    Uri resourceUri = Uri.parse("android.resource://" + context.getPackageName() + "/1");

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), resourceUri);

    assertThat(dataClasses)
        .containsExactly(
            InputStream.class,
            AssetFileDescriptor.class,
            InputStream.class,
            ParcelFileDescriptor.class,
            AssetFileDescriptor.class,
            resourceUri.getClass())
        .inOrder();
  }

  @Test
  public void
      resourceUriModelLoaders_whenPrioritizeFileDescriptorOverInputStreamEnabled_prefersAssetFileDescriptor() {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Uri resourceUri = Uri.parse("android.resource://" + context.getPackageName() + "/1");

    List<Class<?>> dataClasses =
        getFetcherDataClasses(Glide.get(context).getRegistry(), resourceUri);

    assertThat(dataClasses)
        .containsExactly(
            AssetFileDescriptor.class,
            InputStream.class,
            ParcelFileDescriptor.class,
            AssetFileDescriptor.class,
            InputStream.class,
            resourceUri.getClass())
        .inOrder();
  }

  @Test
  public void
      assetFileDescriptorLoadPath_whenPrioritizeFileDescriptorOverInputStreamDisabled_usesFallbackDecoder()
          throws Exception {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);
    Bitmap decoded = decodePngAssetFileDescriptor(new RequestOptions());

    assertThat(decoded.getWidth()).isEqualTo(1);
    assertThat(decoded.getHeight()).isEqualTo(1);
  }

  @Test
  public void
      assetFileDescriptorLoadPath_whenPrioritizeFileDescriptorOverInputStreamEnabled_usesImageDecoderAheadOfFallback()
          throws Exception {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Bitmap decoded = decodePngAssetFileDescriptor(new RequestOptions());

    assertThat(decoded.getWidth()).isEqualTo(10);
    assertThat(decoded.getHeight()).isEqualTo(10);
  }

  @Test
  public void
      parcelFileDescriptorLoadPath_whenPrioritizeFileDescriptorOverInputStreamDisabled_usesFallbackDecoder()
          throws Exception {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ false);
    Bitmap decoded = decodePngParcelFileDescriptor(new RequestOptions());

    assertThat(decoded.getWidth()).isEqualTo(1);
    assertThat(decoded.getHeight()).isEqualTo(1);
  }

  @Test
  public void
      parcelFileDescriptorLoadPath_whenPrioritizeFileDescriptorOverInputStreamEnabled_usesImageDecoderAheadOfFallback()
          throws Exception {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Bitmap decoded = decodePngParcelFileDescriptor(new RequestOptions());

    assertThat(decoded.getWidth()).isEqualTo(10);
    assertThat(decoded.getHeight()).isEqualTo(10);
  }

  @Test
  public void
      parcelFileDescriptorLoadPath_whenExplicitVideoFrameRequested_fallsBackAfterImageDecoder()
          throws Exception {
    initGlide(
        /* isImageDecoderEnabledForBitmaps= */ true,
        /* prioritizeFileDescriptorOverInputStream= */ true);
    Bitmap decoded = decodePngParcelFileDescriptor(new RequestOptions().frame(1000L));

    assertThat(decoded.getWidth()).isEqualTo(1);
    assertThat(decoded.getHeight()).isEqualTo(1);
  }

  /**
   * Initialises Glide with {@link android.graphics.ImageDecoder} enabled for bitmaps and for {@link
   * Uri}s, and with {@link InputStream}s left to {@link android.graphics.BitmapFactory}.
   */
  private void initGlideWithUriImageDecoder(BitmapPool bitmapPool) {
    GlideBuilder builder = new GlideBuilder();
    builder.setImageDecoderEnabledForBitmaps(true);
    builder.setUriImageDecoderEnabled(true);
    builder.setUseBitmapFactoryForInputStreamsWithImageDecoder(true);
    builder.setBitmapPool(bitmapPool);
    Glide.init(context, builder);
  }

  /** Inserts {@code imageBytes} into MediaStore under {@code mimeType} and returns its Uri. */
  private Uri insertIntoMediaStore(String mimeType, byte[] imageBytes) throws IOException {
    ContentValues values = new ContentValues();
    values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
    Uri uri =
        context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    try (OutputStream os = context.getContentResolver().openOutputStream(uri)) {
      os.write(imageBytes);
    }
    return uri;
  }

  /**
   * Returns an uncompressed 24-bit 10x10 BMP file with all pixels black.
   *
   * <p>Layout, little-endian: a 14-byte file header ("BM", file size, 4 reserved bytes, offset of
   * the pixel data), a 40-byte BITMAPINFOHEADER (header size, width, height, 1 plane, 24 bits per
   * pixel, then 24 zero bytes for no compression and default values), and the pixel rows, each
   * padded to a multiple of 4 bytes.
   */
  private static byte[] createTenByTenBmp() {
    int size = 10;
    int headersLength = 14 + 40;
    int rowLength = (size * 3 + 3) / 4 * 4;
    int fileLength = headersLength + rowLength * size;
    return ByteBuffer.allocate(fileLength)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put((byte) 'B')
        .put((byte) 'M')
        .putInt(fileLength)
        .putInt(0)
        .putInt(headersLength)
        .putInt(40)
        .putInt(size)
        .putInt(size)
        .putShort((short) 1)
        .putShort((short) 24)
        .array();
  }

  private Bitmap loadBitmapOnBackgroundThread(Uri uri) throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      return executor
          .submit(() -> Glide.with(context).asBitmap().load(uri).submit().get())
          .get(5, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
  }

  private void initGlide(
      boolean isImageDecoderEnabledForBitmaps, boolean prioritizeFileDescriptorOverInputStream) {
    Glide.init(
        context,
        new GlideBuilder()
            .setImageDecoderEnabledForBitmaps(isImageDecoderEnabledForBitmaps)
            .setPrioritizeFileDescriptorOverInputStream(prioritizeFileDescriptorOverInputStream));
  }

  private static <T> List<Class<?>> getFetcherDataClasses(Registry registry, T model) {
    Options options = new Options();
    List<Class<?>> dataClasses = new ArrayList<>();
    for (ModelLoader<T, ?> loader : registry.getModelLoaders(model)) {
      // Use 1000x1000 so thumbnail-only MediaStore loaders do not short-circuit full-size Uris.
      LoadData<?> loadData =
          loader.buildLoadData(model, /* width= */ 1000, /* height= */ 1000, options);
      if (loadData != null) {
        dataClasses.add(loadData.fetcher.getDataClass());
      }
    }
    return dataClasses;
  }

  private Bitmap decodePngParcelFileDescriptor(RequestOptions extraOptions) throws Exception {
    File pngFile = createTenByTenPngFile();
    Glide.get(context)
        .getRegistry()
        .prepend(
            ParcelFileDescriptor.class,
            ParcelFileDescriptor.class,
            UnitModelLoader.Factory.getInstance())
        .append(
            Registry.BUCKET_BITMAP,
            ParcelFileDescriptor.class,
            Bitmap.class,
            new OneByOneFallbackBitmapDecoder<>());
    RequestOptions requestOptions =
        new RequestOptions()
            .apply(extraOptions)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .skipMemoryCache(true);
    try (ParcelFileDescriptor pfd =
        ParcelFileDescriptor.open(pngFile, ParcelFileDescriptor.MODE_READ_ONLY)) {
      return Executors.newSingleThreadExecutor()
          .submit(() ->
              Glide.with(context)
                  .asBitmap()
                  .load(pfd)
                  .apply(requestOptions)
                  .submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
                  .get())
          .get(5, TimeUnit.SECONDS);
    }
  }

  private Bitmap decodePngAssetFileDescriptor(RequestOptions extraOptions) throws Exception {
    File pngFile = createTenByTenPngFile();
    Glide.get(context)
        .getRegistry()
        .prepend(
            AssetFileDescriptor.class,
            AssetFileDescriptor.class,
            UnitModelLoader.Factory.getInstance())
        .append(
            Registry.BUCKET_BITMAP,
            AssetFileDescriptor.class,
            Bitmap.class,
            new OneByOneFallbackBitmapDecoder<>());
    RequestOptions requestOptions =
        new RequestOptions()
            .apply(extraOptions)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .skipMemoryCache(true);
    try (ParcelFileDescriptor pfd =
            ParcelFileDescriptor.open(pngFile, ParcelFileDescriptor.MODE_READ_ONLY);
        AssetFileDescriptor afd =
            new AssetFileDescriptor(pfd, /* startOffset= */ 0, pngFile.length())) {
      return Executors.newSingleThreadExecutor()
          .submit(() ->
              Glide.with(context)
                  .asBitmap()
                  .load(afd)
                  .apply(requestOptions)
                  .submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
                  .get())
          .get(5, TimeUnit.SECONDS);
    }
  }

  /**
   * A {@link BitmapPool} that records whether a decoder asked it for a bitmap to decode into.
   *
   * <p>Only {@code Downsampler} does so, to set {@link android.graphics.BitmapFactory.Options
   * #inBitmap}; {@link android.graphics.ImageDecoder} cannot decode into an existing bitmap. A
   * request therefore shows that the image was decoded with {@link android.graphics.BitmapFactory}.
   */
  private static final class InBitmapRecordingBitmapPool extends BitmapPoolAdapter {
    private final AtomicBoolean inBitmapRequested = new AtomicBoolean();

    @NonNull
    @Override
    public Bitmap getDirty(int width, int height, Bitmap.Config config) {
      inBitmapRequested.set(true);
      return super.getDirty(width, height, config);
    }

    boolean wasInBitmapRequested() {
      return inBitmapRequested.get();
    }
  }

  private static final class OneByOneFallbackBitmapDecoder<T>
      implements ResourceDecoder<T, Bitmap> {
    @Override
    public boolean handles(@NonNull T source, @NonNull Options options) {
      return true;
    }

    @Override
    public Resource<Bitmap> decode(
        @NonNull T source, int width, int height, @NonNull Options opts) {
      return BitmapResource.obtain(
          Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), new BitmapPoolAdapter());
    }
  }

  private File createTenByTenPngFile() throws IOException {
    File file = temporaryFolder.newFile("ten_by_ten.png");
    Bitmap bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(Color.BLUE);
    try (FileOutputStream out = new FileOutputStream(file)) {
      assertThat(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)).isTrue();
    }
    return file;
  }

  private static final byte[] TINY_GIF =
      new byte[] {
        0x47,
        0x49,
        0x46,
        0x38,
        0x39,
        0x61,
        0x01,
        0x00,
        0x01,
        0x00,
        (byte) 0x80,
        0x00,
        0x00,
        (byte) 0xff,
        (byte) 0xff,
        (byte) 0xff,
        0x00,
        0x00,
        0x00,
        0x21,
        (byte) 0xf9,
        0x04,
        0x01,
        0x00,
        0x00,
        0x00,
        0x00,
        0x2c,
        0x00,
        0x00,
        0x00,
        0x00,
        0x01,
        0x00,
        0x01,
        0x00,
        0x00,
        0x02,
        0x02,
        0x44,
        0x01,
        0x00,
        0x3b
      };
}
