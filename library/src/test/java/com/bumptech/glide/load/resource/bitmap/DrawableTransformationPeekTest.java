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
        new FakePeekableDrawableResource(
            new AnimatedVectorDrawable(), new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ true),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isSameInstanceAs(resource);
    assertThat(resource.peekCount).isEqualTo(1);
    assertThat(resource.getCount).isEqualTo(0);
  }

  @Test
  public void transform_optionalAnimatable_whenPeekDisabled_usesGet() {
    FakePeekableDrawableResource resource =
        new FakePeekableDrawableResource(
            new AnimatedVectorDrawable(), new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ false);

    Resource<Drawable> result =
        transformation.transform(
            newGlideContext(/* peekEnabled= */ false),
            resource,
            /* outWidth= */ 10,
            /* outHeight= */ 10);

    assertThat(result).isSameInstanceAs(resource);
    assertThat(resource.peekCount).isEqualTo(0);
    assertThat(resource.getCount).isEqualTo(1);
  }

  @Test
  public void
      transform_optionalAnimationDrawableWithBitmapFrame_whenPeekEnabled_transformsViaGet() {
    // Distinct colors verify FitCenter transforms the get() bitmap, not peek().
    Bitmap peekedFrameBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
    peekedFrameBitmap.eraseColor(Color.RED);
    Bitmap ownedFrameBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
    ownedFrameBitmap.eraseColor(Color.BLUE);
    AnimationDrawable peekedAnimation = new AnimationDrawable();
    peekedAnimation.addFrame(new BitmapDrawable(context.getResources(), peekedFrameBitmap), 100);
    peekedAnimation.selectDrawable(0);
    AnimationDrawable ownedAnimation = new AnimationDrawable();
    ownedAnimation.addFrame(new BitmapDrawable(context.getResources(), ownedFrameBitmap), 100);
    ownedAnimation.selectDrawable(0);
    FakePeekableDrawableResource resource =
        new FakePeekableDrawableResource(peekedAnimation, ownedAnimation);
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
    assertThat(output.getHeight()).isEqualTo(10);
    assertThat(output.getPixel(0, 0)).isEqualTo(Color.BLUE);
    assertThat(resource.peekCount).isEqualTo(1);
    assertThat(resource.getCount).isEqualTo(1);
  }

  @Test
  public void transform_optionalAnimatableBitmapDrawable_whenPeekEnabled_transformsViaGet() {
    // Distinct colors verify FitCenter transforms the get() bitmap, not peek().
    Bitmap peekedBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
    peekedBitmap.eraseColor(Color.RED);
    Bitmap ownedBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
    ownedBitmap.eraseColor(Color.BLUE);
    FakePeekableDrawableResource resource =
        new FakePeekableDrawableResource(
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
    assertThat(output.getHeight()).isEqualTo(10);
    assertThat(output.getPixel(0, 0)).isEqualTo(Color.BLUE);
    assertThat(resource.peekCount).isEqualTo(1);
    assertThat(resource.getCount).isEqualTo(1);
  }

  @Test
  public void transform_optionalColorDrawable_whenPeekEnabled_drawsGetCopyWithoutMutatingPeeked() {
    ColorDrawable peekedTemplate = new ColorDrawable(Color.RED);
    ColorDrawable ownedCopy = new ColorDrawable(Color.RED);
    FakePeekableDrawableResource resource =
        new FakePeekableDrawableResource(peekedTemplate, ownedCopy);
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
    assertThat(resource.peekCount).isEqualTo(1);
    assertThat(resource.getCount).isEqualTo(1);
  }

  @Test
  public void transform_requiredAnimatable_whenPeekEnabled_skipsPeekAndThrows() {
    FakePeekableDrawableResource resource =
        new FakePeekableDrawableResource(
            new AnimatedVectorDrawable(), new AnimatedVectorDrawable());
    DrawableTransformation transformation =
        new DrawableTransformation(new CenterCrop(), /* isRequired= */ true);
    GlideContext glideContext = newGlideContext(/* peekEnabled= */ true);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            transformation.transform(
                glideContext, resource, /* outWidth= */ 10, /* outHeight= */ 10));
    assertThat(resource.peekCount).isEqualTo(0);
    assertThat(resource.getCount).isEqualTo(1);
  }

  @Test
  public void transform_optionalBitmapDrawable_withNonGlideContext_transformsViaGet() {
    Bitmap sourceBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
    BitmapDrawable drawable = new BitmapDrawable(context.getResources(), sourceBitmap);
    FakePeekableDrawableResource resource = new FakePeekableDrawableResource(drawable, drawable);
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
    assertThat(resource.peekCount).isEqualTo(0);
    assertThat(resource.getCount).isEqualTo(1);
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
            ? GlideExperimentsTestUtil.withExperiment(context, new PeekResourceForDecoding())
            : GlideExperimentsTestUtil.empty(context),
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
    private final Drawable peeked;
    private final Drawable owned;
    int peekCount;
    int getCount;

    FakePeekableDrawableResource(Drawable peeked, Drawable owned) {
      this.peeked = peeked;
      this.owned = owned;
    }

    @Override
    public Class<Drawable> getResourceClass() {
      return Drawable.class;
    }

    @Override
    public Drawable peek() {
      peekCount++;
      return peeked;
    }

    @Override
    public Drawable get() {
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
