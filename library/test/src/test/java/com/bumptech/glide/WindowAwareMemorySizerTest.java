package com.bumptech.glide;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build.VERSION_CODES;
import androidx.fragment.app.FragmentActivity;
import androidx.test.core.app.ApplicationProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = ROBOLECTRIC_SDK)
public final class WindowAwareMemorySizerTest {
  private static final long SCREEN_AREA_PIXELS = 1_000_000L;
  private static final float MAX_MULTIPLIER = 3f;

  private final Map<Activity, Long> windowAreas = new HashMap<>();
  private final List<Float> multipliers = new ArrayList<>();
  private Context context;
  private StartedActivityTracker tracker;
  private WindowAwareMemorySizer sizer;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    tracker = new StartedActivityTracker();
    tracker.register(context);
    sizer = newSizer(/* maxMultiplier= */ MAX_MULTIPLIER, /* targetScaleFactor= */ 1f);
    sizer.register(tracker, multipliers::add);
  }

  @After
  public void tearDown() {
    sizer.unregister();
    tracker.unregister(context);
  }

  private WindowAwareMemorySizer newSizer(float maxMultiplier, float targetScaleFactor) {
    return new WindowAwareMemorySizer(
        SCREEN_AREA_PIXELS,
        maxMultiplier,
        targetScaleFactor,
        activities -> {
          long maxArea = 0;
          for (Activity activity : activities) {
            maxArea = Math.max(maxArea, windowAreas.getOrDefault(activity, 0L));
          }
          return maxArea;
        });
  }

  private ActivityController<Activity> startActivityWithWindowArea(long windowAreaPixels) {
    ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).create();
    windowAreas.put(controller.get(), windowAreaPixels);
    return controller.start();
  }

  private void changeWindowAreaAndConfiguration(Activity activity, long windowAreaPixels) {
    windowAreas.put(activity, windowAreaPixels);
    sizer.onConfigurationChanged();
    ShadowLooper.idleMainLooper();
  }

  @Test
  public void activityStarted_withLargerWindow_scalesUp() {
    startActivityWithWindowArea(2 * SCREEN_AREA_PIXELS);

    assertThat(multipliers).containsExactly(2f);
  }

  @Test
  public void activityStarted_withSmallerWindow_scalesDown() {
    startActivityWithWindowArea(SCREEN_AREA_PIXELS / 2);

    assertThat(multipliers).containsExactly(0.5f);
  }

  @Test
  public void activityStarted_withWindowChangeBelowMinRelativeChange_keepsMultiplier() {
    startActivityWithWindowArea(
        Math.round(SCREEN_AREA_PIXELS * (1 + WindowAwareMemorySizer.MIN_RELATIVE_CHANGE / 2)));

    assertThat(multipliers).isEmpty();
  }

  @Test
  public void configurationChanged_withChangeOfExactlyMinRelativeChange_updatesMultiplier() {
    ActivityController<Activity> controller =
        startActivityWithWindowArea(Math.round(SCREEN_AREA_PIXELS * 2.5));

    // 2.75 - 2.5 is exactly MIN_RELATIVE_CHANGE * 2.5 in float arithmetic.
    changeWindowAreaAndConfiguration(controller.get(), Math.round(SCREEN_AREA_PIXELS * 2.75));

    assertThat(multipliers).containsExactly(2.5f, 2.75f).inOrder();
  }

  @Test
  public void configurationChanged_withChangeJustBelowMinRelativeChange_keepsMultiplier() {
    ActivityController<Activity> controller =
        startActivityWithWindowArea(Math.round(SCREEN_AREA_PIXELS * 2.5));

    changeWindowAreaAndConfiguration(controller.get(), Math.round(SCREEN_AREA_PIXELS * 2.74));

    assertThat(multipliers).containsExactly(2.5f);
  }

  @Test
  public void activityStarted_withVeryLargeWindow_isLimitedToMaxMultiplier() {
    startActivityWithWindowArea(10 * SCREEN_AREA_PIXELS);

    assertThat(multipliers).containsExactly(MAX_MULTIPLIER);
  }

  @Test
  public void clampedInitialCalculator_scalesUnclampedTargetBeforeClampingToLimit() {
    sizer.unregister();
    // Simulate a memory-class-limited device where unclamped target is 1.5x the clamped initial
    // size (so maxMultiplier == 1f and targetScaleFactor == 1.5f).
    sizer = newSizer(/* maxMultiplier= */ 1f, /* targetScaleFactor= */ 1.5f);
    sizer.register(tracker, multipliers::add);

    // At 80% window area, 0.8 * 1.5 = 1.2 -> still clamped at 1.0 (no change from initial 1.0).
    ActivityController<Activity> controller =
        startActivityWithWindowArea(Math.round(SCREEN_AREA_PIXELS * 0.8));
    assertThat(multipliers).isEmpty();

    // At 50% window area, 0.5 * 1.5 = 0.75 (matching MemorySizeCalculator for the smaller window,
    // instead of under-sizing to 0.5).
    changeWindowAreaAndConfiguration(controller.get(), SCREEN_AREA_PIXELS / 2);
    assertThat(multipliers).containsExactly(0.75f);
  }

  @Test
  public void multipleStartedActivities_usesCalculatorResult() {
    startActivityWithWindowArea(SCREEN_AREA_PIXELS / 2);
    ActivityController<Activity> large = startActivityWithWindowArea(2 * SCREEN_AREA_PIXELS);

    large.stop();

    assertThat(multipliers).containsExactly(0.5f, 2f, 0.5f).inOrder();
  }

  @Test
  public void allActivitiesStopped_keepsMultiplier() {
    ActivityController<Activity> controller = startActivityWithWindowArea(2 * SCREEN_AREA_PIXELS);

    controller.stop();
    sizer.onConfigurationChanged();
    ShadowLooper.idleMainLooper();

    assertThat(multipliers).containsExactly(2f);
  }

  @Test
  public void configurationChanged_updatesMultiplierInLaterMainThreadMessage() {
    ActivityController<Activity> controller = startActivityWithWindowArea(SCREEN_AREA_PIXELS / 2);
    // For example, unfolding a device for an Activity that handles configuration changes itself.
    windowAreas.put(controller.get(), 2 * SCREEN_AREA_PIXELS);

    sizer.onConfigurationChanged();
    sizer.onConfigurationChanged();

    assertThat(multipliers).containsExactly(0.5f);

    ShadowLooper.idleMainLooper();

    assertThat(multipliers).containsExactly(0.5f, 2f).inOrder();
  }

  @Test
  public void configurationChanged_withPictureInPictureWindow_keepsMultiplier() {
    ActivityController<Activity> controller = startActivityWithWindowArea(2 * SCREEN_AREA_PIXELS);
    controller.get().enterPictureInPictureMode();

    changeWindowAreaAndConfiguration(controller.get(), SCREEN_AREA_PIXELS / 20);

    assertThat(multipliers).containsExactly(2f);
  }

  @Test
  public void contextInUse_ofActivityStartedBeforeRegister_tracksActivity() {
    sizer.unregister();
    tracker.unregister(context);
    ActivityController<FragmentActivity> controller =
        Robolectric.buildActivity(FragmentActivity.class).create().start().resume();
    windowAreas.put(controller.get(), SCREEN_AREA_PIXELS / 2);
    tracker = new StartedActivityTracker();
    tracker.register(context);
    sizer = newSizer(/* maxMultiplier= */ MAX_MULTIPLIER, /* targetScaleFactor= */ 1f);
    sizer.register(tracker, multipliers::add);

    tracker.onContextInUse(controller.get());
    windowAreas.put(controller.get(), 2 * SCREEN_AREA_PIXELS);
    sizer.onConfigurationChanged();
    ShadowLooper.idleMainLooper();

    assertThat(multipliers).containsExactly(0.5f, 2f).inOrder();
  }

  @Test
  public void contextInUse_ofActivityThatIsNotStarted_doesNotTrackActivity() {
    ActivityController<FragmentActivity> controller =
        Robolectric.buildActivity(FragmentActivity.class).create();
    windowAreas.put(controller.get(), SCREEN_AREA_PIXELS / 2);

    tracker.onContextInUse(controller.get());
    sizer.onConfigurationChanged();
    ShadowLooper.idleMainLooper();

    assertThat(multipliers).isEmpty();
  }

  @Test
  public void unregister_stopsUpdates() {
    sizer.unregister();

    startActivityWithWindowArea(2 * SCREEN_AREA_PIXELS);

    assertThat(multipliers).isEmpty();
  }

  @Test
  @Config(sdk = VERSION_CODES.S)
  public void activityStartedAndStopped_onS_tracksActivity() {
    startActivityWithWindowArea(SCREEN_AREA_PIXELS / 2);
    ActivityController<Activity> large = startActivityWithWindowArea(2 * SCREEN_AREA_PIXELS);

    large.stop();

    assertThat(multipliers).containsExactly(0.5f, 2f, 0.5f).inOrder();
  }

  @Test
  @Config(sdk = VERSION_CODES.S)
  public void activityStarted_onS_doesNotRegisterDuplicateApplicationConfigCallback() {
    ActivityController<Activity> controller = startActivityWithWindowArea(SCREEN_AREA_PIXELS / 2);
    windowAreas.put(controller.get(), 2 * SCREEN_AREA_PIXELS);

    // Before API 33, Activity#registerComponentCallbacks delegates to Application. Glide already
    // listens on Application, so registering per-Activity callbacks would add a duplicate callback.
    ((Application) context).onConfigurationChanged(new Configuration());
    ShadowLooper.idleMainLooper();

    assertThat(multipliers).containsExactly(0.5f);
  }

  @Test
  @Config(sdk = VERSION_CODES.TIRAMISU)
  public void activityConfigurationChanged_onTiramisu_updatesMultiplier() {
    ActivityController<Activity> controller = startActivityWithWindowArea(SCREEN_AREA_PIXELS / 2);
    windowAreas.put(controller.get(), 2 * SCREEN_AREA_PIXELS);

    controller.get().onConfigurationChanged(new Configuration());
    ShadowLooper.idleMainLooper();

    assertThat(multipliers).containsExactly(0.5f, 2f).inOrder();
  }

  @Test
  @Config(sdk = VERSION_CODES.Q, qualifiers = "w400dp-h600dp-xhdpi")
  public void getWindowAreaPixels_beforeR_usesConfigurationScreenSize() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();

    assertThat(WindowAwareMemorySizer.getWindowAreaPixels(activity)).isEqualTo(800L * 1200L);
  }

  @Test
  @Config(sdk = VERSION_CODES.R, qualifiers = "w400dp-h600dp-xhdpi")
  public void getEffectiveWindowAreaPixels_onR_unionsTwoStartedActivitiesWithoutDoubleCounting() {
    Activity first = Robolectric.buildActivity(Activity.class).setup().get();
    Activity second = Robolectric.buildActivity(Activity.class).setup().get();

    assertThat(WindowAwareMemorySizer.getEffectiveWindowAreaPixels(Arrays.asList(first, second)))
        .isEqualTo(800L * 1200L);
  }

  @Test
  @Config(sdk = VERSION_CODES.R, qualifiers = "w400dp-h600dp-xhdpi")
  public void realAreaCalculator_onR_twoStartedActivities_scalesWithoutDoubleCounting() {
    sizer.unregister();
    // Initial screen area is 2x the 800x1200 window so a single/overlapping window scales to 0.5f.
    sizer =
        new WindowAwareMemorySizer(
            /* initialScreenAreaPixels= */ 2L * 800L * 1200L,
            MAX_MULTIPLIER,
            /* targetScaleFactor= */ 1f,
            WindowAwareMemorySizer::getEffectiveWindowAreaPixels);
    sizer.register(tracker, multipliers::add);

    Robolectric.buildActivity(Activity.class).create().start();
    Robolectric.buildActivity(Activity.class).create().start();

    assertThat(multipliers).containsExactly(0.5f);
  }

  @Test
  public void computeUnionAreaPixels_empty_returnsZero() {
    assertThat(WindowAwareMemorySizer.computeUnionAreaPixels(Collections.emptyList()))
        .isEqualTo(0L);
  }

  @Test
  public void computeUnionAreaPixels_sideBySideEmbeddedWindows_sumsBothPanes() {
    Rect leftPane = new Rect(0, 0, 500, 1000);
    Rect rightPane = new Rect(500, 0, 1000, 1000);

    assertThat(WindowAwareMemorySizer.computeUnionAreaPixels(Arrays.asList(leftPane, rightPane)))
        .isEqualTo(1_000_000L);
  }

  @Test
  public void computeUnionAreaPixels_overlappingTranslucentActivity_doesNotDoubleCount() {
    Rect fullScreen = new Rect(0, 0, 1000, 1000);
    Rect dialogOverlay = new Rect(100, 100, 900, 900);

    assertThat(
            WindowAwareMemorySizer.computeUnionAreaPixels(Arrays.asList(fullScreen, dialogOverlay)))
        .isEqualTo(1_000_000L);
  }

  @Test
  public void computeUnionAreaPixels_partiallyOverlappingFreeformWindows_subtractsOverlap() {
    Rect first = new Rect(0, 0, 600, 600);
    Rect second = new Rect(400, 400, 1000, 1000);

    // 360_000 + 360_000 - (200 * 200) = 680_000.
    assertThat(WindowAwareMemorySizer.computeUnionAreaPixels(Arrays.asList(first, second)))
        .isEqualTo(680_000L);
  }

  @Test
  public void computeUnionAreaPixels_diagonallyDisjointWindows_doesNotUseBoundingBox() {
    Rect topLeft = new Rect(0, 0, 400, 400);
    Rect bottomRight = new Rect(600, 600, 1000, 1000);

    assertThat(WindowAwareMemorySizer.computeUnionAreaPixels(Arrays.asList(topLeft, bottomRight)))
        .isEqualTo(320_000L);
  }
}
