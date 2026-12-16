package com.bumptech.glide.load.engine;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Registry;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.load.resource.bitmap.Downsampler;
import com.bumptech.glide.request.FutureTarget;
import java.nio.ByteBuffer;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests {@link ExperimentalPeekableResource} inspection in {@link DecodeJob}. */
@RunWith(RobolectricTestRunner.class)
public final class DecodeJobPeekTest {
  // Skip disk-cache reads so the synchronous test executor runs DecodeJob once and rethrows.
  private static final DiskCacheStrategy WRITE_ONLY_RESOURCE =
      new DiskCacheStrategy() {
        @Override
        public boolean isDataCacheable(DataSource dataSource) {
          return false;
        }

        @Override
        public boolean isResourceCacheable(
            boolean isFromAlternateCacheKey, DataSource dataSource, EncodeStrategy encodeStrategy) {
          return true;
        }

        @Override
        public boolean decodeCachedResource() {
          return false;
        }

        @Override
        public boolean decodeCachedData() {
          return false;
        }
      };

  private final Context context = ApplicationProvider.getApplicationContext();

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void load_whenPeekEnabled_callsGetOnlyOnceForDelivery() throws Exception {
    Asset peekedAsset = new Asset();
    Asset deliveredAsset = new Asset();
    FakePeekableResource resource = new FakePeekableResource(peekedAsset, deliveredAsset);
    initWithResource(resource, /* peekEnabled= */ true);

    FutureTarget<Asset> target = await(load(DiskCacheStrategy.NONE));

    assertThat(target.get()).isSameInstanceAs(deliveredAsset);
    assertThat(resource.peekCount).isAtLeast(1);
    assertThat(resource.getCount).isEqualTo(1);
    Glide.with(context).clear(target);
  }

  @Test
  public void load_whenPeekDisabledByDefault_skipsPeek() throws Exception {
    Asset deliveredAsset = new Asset();
    FakePeekableResource resource = new FakePeekableResource(new Asset(), deliveredAsset);
    initWithResource(resource, /* peekEnabled= */ false);

    FutureTarget<Asset> target = await(load(DiskCacheStrategy.NONE));

    assertThat(target.get()).isSameInstanceAs(deliveredAsset);
    assertThat(resource.peekCount).isEqualTo(0);
    Glide.with(context).clear(target);
  }

  @Test
  public void load_whenEncoderMissingAndPeekEnabled_peeksWithoutCallingGet() {
    FakePeekableResource resource = new FakePeekableResource(new Asset(), new Asset());
    initWithResource(resource, /* peekEnabled= */ true);
    RequestBuilder<Asset> request = load(WRITE_ONLY_RESOURCE);

    Registry.NoResultEncoderAvailableException thrown =
        assertThrows(
            Registry.NoResultEncoderAvailableException.class, () -> request.submit(10, 10));

    assertThat(thrown).hasMessageThat().contains(Asset.class.getName());
    assertThat(resource.getCount).isEqualTo(0);
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.O)
  public void load_whenHardwareBitmapBypassEnabledAndPeekEnabled_peeksDuringBypassCheck()
      throws Exception {
    Asset peekedAsset = new Asset();
    Asset deliveredAsset = new Asset();
    FakePeekableResource resource = new FakePeekableResource(peekedAsset, deliveredAsset);
    initWithResource(resource, /* peekEnabled= */ true);

    FutureTarget<Asset> target =
        await(
            load(DiskCacheStrategy.NONE)
                .set(Downsampler.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS, true)
                .set(Downsampler.ALLOW_HARDWARE_CONFIG, true));

    assertThat(target.get()).isSameInstanceAs(deliveredAsset);
    assertThat(resource.peekCount).isAtLeast(2);
    assertThat(resource.getCount).isEqualTo(1);
    Glide.with(context).clear(target);
  }

  @Test
  public void load_nonPeekableBitmapResource_whenPeekEnabled_transformsAndDeliversNormally()
      throws Exception {
    initGlide(/* peekEnabled= */ true);
    Glide.get(context)
        .getRegistry()
        .prepend(
            ByteBuffer.class,
            Bitmap.class,
            fixedDecoder(
                BitmapResource.obtain(
                    Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888),
                    Glide.get(context).getBitmapPool())));

    FutureTarget<Bitmap> target =
        Glide.with(context)
            .asBitmap()
            .load(newPayload())
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .centerCrop()
            .submit(10, 10);
    shadowOf(Looper.getMainLooper()).idle();
    Bitmap delivered = target.get();

    assertThat(delivered.getWidth()).isEqualTo(10);
    assertThat(delivered.getHeight()).isEqualTo(10);
    Glide.with(context).clear(target);
  }

  @Test
  public void lockedResource_wrappingExperimentalPeekableResource_forwardsPeekWithoutCallingGet() {
    Asset peekedAsset = new Asset();
    FakePeekableResource resource = new FakePeekableResource(peekedAsset, new Asset());
    LockedResource<Asset> peekLocked = LockedResource.obtain(resource);

    Asset peeked = peekLocked.peek();

    assertThat(peeked).isSameInstanceAs(peekedAsset);
    assertThat(resource.peekCount).isEqualTo(1);
    assertThat(resource.getCount).isEqualTo(0);
    peekLocked.unlock();
    peekLocked.recycle();
  }

  @Test
  public void lockedResource_wrappingNonExperimentalPeekableResource_fallsBackToGet() {
    Asset plainAsset = new Asset();
    LockedResource<Asset> plainLocked = LockedResource.obtain(new SimpleResource<>(plainAsset));

    Asset plainPeeked = plainLocked.peek();

    assertThat(plainPeeked).isSameInstanceAs(plainAsset);
    plainLocked.unlock();
    plainLocked.recycle();
  }

  private static byte[] newPayload() {
    return new byte[] {1};
  }

  private RequestBuilder<Asset> load(DiskCacheStrategy strategy) {
    return Glide.with(context).as(Asset.class).load(newPayload()).diskCacheStrategy(strategy);
  }

  private static FutureTarget<Asset> await(RequestBuilder<Asset> request) {
    FutureTarget<Asset> target = request.submit(10, 10);
    shadowOf(Looper.getMainLooper()).idle();
    return target;
  }

  private void initWithResource(Resource<Asset> resource, boolean peekEnabled) {
    initGlide(peekEnabled);
    Glide.get(context).getRegistry().append(ByteBuffer.class, Asset.class, fixedDecoder(resource));
  }

  private void initGlide(boolean peekEnabled) {
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    GlideBuilder builder =
        new GlideBuilder()
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor)
            .setDiskCache(new DiskCacheAdapter.Factory());
    if (peekEnabled) {
      builder.experimentalSetPeekResourceForDecoding(true);
    }
    Glide.init(context, builder);
  }

  private static <T> ResourceDecoder<ByteBuffer, T> fixedDecoder(Resource<T> resource) {
    return new ResourceDecoder<ByteBuffer, T>() {
      @Override
      public boolean handles(ByteBuffer source, Options options) {
        return true;
      }

      @Override
      public Resource<T> decode(ByteBuffer source, int width, int height, Options options) {
        return resource;
      }
    };
  }

  private static final class Asset {}

  private static final class FakePeekableResource implements ExperimentalPeekableResource<Asset> {
    private final Asset peeked;
    private final Asset owned;
    int peekCount;
    int getCount;

    FakePeekableResource(Asset peeked, Asset owned) {
      this.peeked = peeked;
      this.owned = owned;
    }

    @Override
    public Class<Asset> getResourceClass() {
      return Asset.class;
    }

    @Override
    public Asset peek() {
      peekCount++;
      return peeked;
    }

    @Override
    public Asset get() {
      getCount++;
      return owned;
    }

    @Override
    public int getSize() {
      return 1;
    }

    @Override
    public void recycle() {}
  }
}
