package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.AnimationDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.GlideBuilder.PeekResourceForDecoding;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.ExperimentalPeekableResource;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.ImageViewTargetFactory;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Tests {@link ExperimentalPeekableResource} inspection in {@link DrawableTransformation}. */
@RunWith(RobolectricTestRunner.class)
public final class DrawableTransformationPeekTest {
  private final Context context = ApplicationProvider.getApplicationContext();

  @Before
  public void setUp() {
    Glide.init(context, new GlideBuilder().setBitmapPool(new BitmapPoolAdapter()));
  }

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void transform_optionalAnimatable_whenPeekEnabled_skipsGet() {
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.peekOnly(new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ true),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isSameInstanceAs(resource);
  }

  @Test
  public void transform_optionalAnimatable_whenPeekDisabled_usesGet() {
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.getOnly(new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ false),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isSameInstanceAs(resource);
  }

  @Test
  public void
      transform_optionalAnimationDrawableWithBitmapFrame_whenPeekEnabled_transformsViaGet() {
    Bitmap peekedFrameBitmap = Bitmap.createBitmap(2, 4, Bitmap.Config.ARGB_8888);
    Bitmap ownedFrameBitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888);
    AnimationDrawable peekedAnimation = new AnimationDrawable();
    peekedAnimation.addFrame(new BitmapDrawable(context.getResources(), peekedFrameBitmap), 100);
    peekedAnimation.selectDrawable(0);
    AnimationDrawable ownedAnimation = new AnimationDrawable();
    ownedAnimation.addFrame(new BitmapDrawable(context.getResources(), ownedFrameBitmap), 100);
    ownedAnimation.selectDrawable(0);
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.peekAndGet(peekedAnimation, ownedAnimation);
    DrawableTransformation transformation =
        new DrawableTransformation(new FitCenter(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ true),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isNotSameInstanceAs(resource);
    Drawable transformed = result.get();
    assertThat(transformed).isInstanceOf(BitmapDrawable.class);
    Bitmap output = ((BitmapDrawable) transformed).getBitmap();
    assertThat(output.getWidth()).isEqualTo(10);
    assertThat(output.getHeight()).isEqualTo(5);
  }

  @Test
  public void transform_optionalAnimatableBitmapDrawable_whenPeekEnabled_transformsViaGet() {
    Bitmap peekedBitmap = Bitmap.createBitmap(2, 4, Bitmap.Config.ARGB_8888);
    Bitmap ownedBitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888);
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.peekAndGet(
            new AnimatableBitmapDrawable(context.getResources(), peekedBitmap),
            new AnimatableBitmapDrawable(context.getResources(), ownedBitmap));
    DrawableTransformation transformation =
        new DrawableTransformation(new FitCenter(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ true),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isNotSameInstanceAs(resource);
    Drawable transformed = result.get();
    assertThat(transformed).isInstanceOf(BitmapDrawable.class);
    Bitmap output = ((BitmapDrawable) transformed).getBitmap();
    assertThat(output.getWidth()).isEqualTo(10);
    assertThat(output.getHeight()).isEqualTo(5);
  }

  @Test
  public void transform_optionalColorDrawable_whenPeekEnabled_drawsGetCopyWithoutMutatingPeeked() {
    ColorDrawable peekedTemplate = new ColorDrawable(Color.RED);
    ColorDrawable ownedCopy = new ColorDrawable(Color.RED);
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.peekAndGet(peekedTemplate, ownedCopy);
    DrawableTransformation transformation =
        new DrawableTransformation(new CircleCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ true),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isNotSameInstanceAs(resource);
    Drawable transformed = result.get();
    assertThat(transformed).isInstanceOf(BitmapDrawable.class);
    Bitmap output = ((BitmapDrawable) transformed).getBitmap();
    assertThat(output.getWidth()).isEqualTo(10);
    assertThat(output.getHeight()).isEqualTo(10);
    assertThat(peekedTemplate.getBounds().isEmpty()).isTrue();
    assertThat(ownedCopy.getBounds().isEmpty()).isFalse();
  }

  @Test
  public void transform_requiredAnimatable_whenPeekEnabled_skipsPeekAndThrows() {
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.getOnly(new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ true);
    GlideContext glideContext = newGlideContext(/* peekEnabled= */ true);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            transformation.transform(
                glideContext, resource, /* outWidth= */ 10, /* outHeight= */ 10));
  }

  @Test
  public void transform_optionalBitmapDrawable_withNonGlideContext_transformsViaGet() {
    Bitmap sourceBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
    FakePeekableDrawableResource resource =
        FakePeekableDrawableResource.getOnly(
            new BitmapDrawable(context.getResources(), sourceBitmap));
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(context, resource, /* outWidth= */ 10, /* outHeight= */ 10);

    assertThat(result).isNotSameInstanceAs(resource);
    Drawable transformed = result.get();
    assertThat(transformed).isInstanceOf(BitmapDrawable.class);
    Bitmap output = ((BitmapDrawable) transformed).getBitmap();
    assertThat(output.getWidth()).isEqualTo(10);
    assertThat(output.getHeight()).isEqualTo(10);
  }

  @Test
  public void transform_nonPeekableAnimatableResource_whenPeekEnabled_returnsOriginalResource() {
    Resource<Drawable> resource = new SimpleResource<>(new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ true),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isSameInstanceAs(resource);
  }

  // DrawableTransformation reads the experiment flag from the passed GlideContext, because
  // Glide.getGlideContext() is package-private.
  private GlideContext newGlideContext(boolean peekEnabled) {
    return new GlideContext(
        context,
        new LruArrayPool(),
        Registry::new,
        new ImageViewTargetFactory(),
        RequestOptions::new,
        Collections.emptyMap(),
        Collections.emptyList(),
        mock(Engine.class),
        peekEnabled
            ? GlideExperimentsTestUtil.withExperiment(new PeekResourceForDecoding())
            : GlideExperimentsTestUtil.empty(),
        Log.DEBUG);
  }

  private static final class AnimatableBitmapDrawable extends BitmapDrawable implements Animatable {
    AnimatableBitmapDrawable(Resources resources, Bitmap bitmap) {
      super(resources, bitmap);
    }

    @Override
    public void start() {}

    @Override
    public void stop() {}

    @Override
    public boolean isRunning() {
      return false;
    }
  }

  private static final class FakePeekableDrawableResource
      implements ExperimentalPeekableResource<Drawable> {
    @Nullable private final Drawable peeked;
    @Nullable private final Drawable owned;

    private FakePeekableDrawableResource(@Nullable Drawable peeked, @Nullable Drawable owned) {
      this.peeked = peeked;
      this.owned = owned;
    }

    static FakePeekableDrawableResource peekOnly(Drawable peeked) {
      return new FakePeekableDrawableResource(peeked, /* owned= */ null);
    }

    static FakePeekableDrawableResource getOnly(Drawable owned) {
      return new FakePeekableDrawableResource(/* peeked= */ null, owned);
    }

    static FakePeekableDrawableResource peekAndGet(Drawable peeked, Drawable owned) {
      return new FakePeekableDrawableResource(peeked, owned);
    }

    @Override
    public Class<Drawable> getResourceClass() {
      return Drawable.class;
    }

    @Override
    public Drawable peek() {
      if (peeked == null) {
        throw new AssertionError("peek() should not be called");
      }
      return peeked;
    }

    @Override
    public Drawable get() {
      if (owned == null) {
        throw new AssertionError("get() should not be called");
      }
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
