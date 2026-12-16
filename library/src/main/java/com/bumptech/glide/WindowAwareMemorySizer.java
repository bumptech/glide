package com.bumptech.glide;

import android.app.Activity;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator;
import com.bumptech.glide.util.Synthetic;
import com.bumptech.glide.util.Util;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Computes a multiplier for the maximum sizes of Glide's memory cache and bitmap pool from the
 * pixel area of the app's currently started windows.
 *
 * <p>On Android 11 (API level 30) and higher, the effective window area is the exact geometric
 * union of the {@link android.view.WindowMetrics#getBounds()} of all started non-picture-in-picture
 * windows on each display, summed across displays. Using the union handles side-by-side windows
 * (such as Activity embedding on tablets and foldables) without undercounting, and handles
 * overlapping translucent Activities without double-counting. On older Android versions, window
 * coordinates are unavailable from {@link Configuration}, so the area of the largest started
 * non-picture-in-picture window is used instead.
 *
 * <p>The effective window area is divided by the display area from the Application's {@link
 * DisplayMetrics} when Glide was initialized (the same screen size that {@link
 * MemorySizeCalculator} uses by default). That ratio scales the calculator's unclamped screen-based
 * target ({@link MemorySizeCalculator#getTargetMemoryCacheAndBitmapPoolSize()}) first and then
 * clamps the result to {@link MemorySizeCalculator#getMemoryCacheAndBitmapPoolSizeLimit()}, so
 * shrinking a window on a memory-class-limited device produces the same size that {@link
 * MemorySizeCalculator} would compute for that window area. The multiplier is kept while no regular
 * window is started, and only changed when it differs from the current multiplier by at least
 * {@link #MIN_RELATIVE_CHANGE}.
 *
 * <p>The multiplier is re-computed when an Activity starts or stops (via {@link
 * StartedActivityTracker}, including Activities that started before Glide was initialized once
 * first used with Glide), and after configuration changes: those of the application, which {@link
 * Glide} forwards, and, on Android 12 (API level 31) and higher for apps that target it, those of
 * each started Activity.
 */
final class WindowAwareMemorySizer implements StartedActivityTracker.Listener {
  private static final String TAG = "Glide";
  private static final Comparator<Rect> RECT_TOP_COMPARATOR =
      new Comparator<Rect>() {
        @Override
        public int compare(Rect a, Rect b) {
          return Integer.compare(a.top, b.top);
        }
      };

  /**
   * The minimum relative change of the multiplier that is applied to the caches.
   *
   * <p>Besides limiting cache churn while a window is resized, this must stay larger than the
   * measurement difference described in {@link #getWindowAreaPixels(Activity)}, so that a window
   * that fills the display does not resize the caches by itself.
   */
  @VisibleForTesting static final float MIN_RELATIVE_CHANGE = 0.1f;

  /** Computes the effective combined pixel area of the currently started non-PiP windows. */
  interface WindowAreaCalculator {
    long getEffectiveWindowAreaPixels(@NonNull Iterable<Activity> startedNonPipActivities);
  }

  /** Notified on the main thread when the window based size multiplier changes. */
  interface Listener {
    void onWindowSizeMultiplierChanged(float multiplier);
  }

  private final long initialScreenAreaPixels;
  private final float maxMultiplier;
  private final float targetScaleFactor;
  private final WindowAreaCalculator windowAreaCalculator;
  private final Set<Activity> configCallbackActivities =
      Collections.newSetFromMap(new WeakHashMap<Activity, Boolean>());
  private final Runnable updateMultiplierRunnable = this::updateMultiplier;
  private final ComponentCallbacks activityConfigurationCallbacks =
      new ComponentCallbacks() {
        @Override
        public void onConfigurationChanged(@NonNull Configuration newConfig) {
          scheduleUpdate();
        }

        @Override
        public void onLowMemory() {
          // Do nothing.
        }
      };
  @Nullable private StartedActivityTracker startedActivityTracker;
  @Nullable private Listener listener;
  private float multiplier = 1f;

  @VisibleForTesting
  WindowAwareMemorySizer(
      long initialScreenAreaPixels,
      float maxMultiplier,
      float targetScaleFactor,
      WindowAreaCalculator windowAreaCalculator) {
    this.initialScreenAreaPixels = initialScreenAreaPixels;
    this.maxMultiplier = maxMultiplier;
    this.targetScaleFactor = targetScaleFactor;
    this.windowAreaCalculator = windowAreaCalculator;
  }

  /**
   * Returns a sizer for a memory cache and bitmap pool that the given {@link MemorySizeCalculator}
   * sized, or {@code null} if the initial display area or sizes are not positive.
   */
  @Nullable
  static WindowAwareMemorySizer create(
      @NonNull Context context, @NonNull MemorySizeCalculator calculator) {
    DisplayMetrics displayMetrics = context.getResources().getDisplayMetrics();
    long initialScreenAreaPixels = (long) displayMetrics.widthPixels * displayMetrics.heightPixels;
    long initialSize = (long) calculator.getMemoryCacheSize() + calculator.getBitmapPoolSize();
    long unclampedTargetSize = calculator.getTargetMemoryCacheAndBitmapPoolSize();
    if (initialScreenAreaPixels <= 0 || initialSize <= 0 || unclampedTargetSize <= 0) {
      if (Log.isLoggable(TAG, Log.WARN)) {
        Log.w(
            TAG,
            "Window aware memory sizing is disabled, initial display area: "
                + initialScreenAreaPixels
                + " pixels, initial memory cache and bitmap pool size: "
                + initialSize
                + " bytes, target size: "
                + unclampedTargetSize
                + " bytes");
      }
      return null;
    }
    // MemorySizeCalculator rounds the memory cache and bitmap pool sizes separately, so their sum
    // can exceed the limit by a byte. Never let that cap the multiplier below 1.
    float maxMultiplier =
        Math.max(1f, calculator.getMemoryCacheAndBitmapPoolSizeLimit() / (float) initialSize);
    // Scale the unclamped screen-based target before clamping to the memory-class limit, so
    // shrinking a window on a memory-class-limited device produces min(limit, areaRatio * target)
    // instead of under-sizing relative to MemorySizeCalculator's own formula.
    float targetScaleFactor = Math.max(1f, unclampedTargetSize / (float) initialSize);
    return new WindowAwareMemorySizer(
        initialScreenAreaPixels,
        maxMultiplier,
        targetScaleFactor,
        WindowAwareMemorySizer::getEffectiveWindowAreaPixels);
  }

  void register(@NonNull StartedActivityTracker tracker, @NonNull Listener listener) {
    this.startedActivityTracker = tracker;
    this.listener = listener;
    tracker.addListener(this);
    for (Activity activity : tracker.getStartedActivities()) {
      registerActivityConfigCallbacks(activity);
    }
    if (tracker.hasStartedActivities()) {
      updateMultiplier();
    }
  }

  void unregister() {
    if (startedActivityTracker != null) {
      startedActivityTracker.removeListener(this);
      startedActivityTracker = null;
    }
    for (Activity activity : new ArrayList<>(configCallbackActivities)) {
      unregisterActivityConfigCallbacks(activity);
    }
    Util.removeCallbacksOnUiThread(updateMultiplierRunnable);
    listener = null;
  }

  /**
   * Re-computes the multiplier after the application's {@link Configuration} changed.
   *
   * <p>The update runs in a later main thread message, because an Activity's own configuration,
   * which determines its window bounds, can be applied after the application's. Configuration
   * changes of a single Activity, such as a multi-window resize of an Activity that handles it
   * itself, are reported through per-Activity callbacks on Android 12 (API level 31) and higher. On
   * older versions they take effect when an Activity starts or stops.
   */
  void onConfigurationChanged() {
    scheduleUpdate();
  }

  @Override
  public void onActivityStarted(@NonNull Activity activity) {
    registerActivityConfigCallbacks(activity);
    updateMultiplier();
  }

  @Override
  public void onActivityStopped(@NonNull Activity activity) {
    unregisterActivityConfigCallbacks(activity);
    updateMultiplier();
  }

  private void registerActivityConfigCallbacks(@NonNull Activity activity) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && configCallbackActivities.add(activity)) {
      // For apps that target Android 12 or higher, callbacks registered with an Activity receive
      // that Activity's own configuration changes, for example when its window is resized without
      // recreating it. For older targets they are registered with the Application instead.
      activity.registerComponentCallbacks(activityConfigurationCallbacks);
    }
  }

  private void unregisterActivityConfigCallbacks(@NonNull Activity activity) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        && configCallbackActivities.remove(activity)) {
      activity.unregisterComponentCallbacks(activityConfigurationCallbacks);
    }
  }

  @Synthetic
  void scheduleUpdate() {
    Util.removeCallbacksOnUiThread(updateMultiplierRunnable);
    Util.postOnUiThread(updateMultiplierRunnable);
  }

  private void updateMultiplier() {
    if (startedActivityTracker == null) {
      return;
    }
    List<Activity> nonPipActivities = new ArrayList<>();
    for (Activity activity : startedActivityTracker.getStartedActivities()) {
      if (!isInPictureInPictureMode(activity)) {
        nonPipActivities.add(activity);
      }
    }
    // Keep the current sizes while no regular window is started, for example while the app is in
    // the background or only shows a picture-in-picture window. Background trimming is handled
    // separately.
    if (nonPipActivities.isEmpty()) {
      return;
    }
    long effectiveWindowAreaPixels =
        windowAreaCalculator.getEffectiveWindowAreaPixels(nonPipActivities);
    if (effectiveWindowAreaPixels <= 0) {
      return;
    }
    float areaRatio = effectiveWindowAreaPixels / (float) initialScreenAreaPixels;
    float target = Math.min(maxMultiplier, areaRatio * targetScaleFactor);
    if (Math.abs(target - multiplier) < MIN_RELATIVE_CHANGE * multiplier) {
      return;
    }
    multiplier = target;
    if (listener != null) {
      listener.onWindowSizeMultiplierChanged(target);
    }
  }

  private static int getDisplayId(@NonNull Activity activity) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      try {
        Display display = activity.getDisplay();
        if (display != null) {
          return display.getDisplayId();
        }
      } catch (UnsupportedOperationException e) {
        // Fall back to DEFAULT_DISPLAY if the Activity's context is not associated with a display.
      }
    }
    return Display.DEFAULT_DISPLAY;
  }

  private static boolean isInPictureInPictureMode(@NonNull Activity activity) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode();
  }

  /**
   * Computes the effective pixel area of {@code startedNonPipActivities}.
   *
   * <p>On Android 11 (API level 30) and higher, window bounds are grouped by display and combined
   * via exact geometric union per display, then summed across displays. On older versions, window
   * coordinates are unavailable, so the maximum single window area is returned instead.
   */
  @VisibleForTesting
  static long getEffectiveWindowAreaPixels(@NonNull Iterable<Activity> startedNonPipActivities) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      SparseArray<List<Rect>> boundsByDisplay = new SparseArray<>();
      for (Activity activity : startedNonPipActivities) {
        Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
        if (bounds.width() <= 0 || bounds.height() <= 0) {
          continue;
        }
        int displayId = getDisplayId(activity);
        List<Rect> rects = boundsByDisplay.get(displayId);
        if (rects == null) {
          rects = new ArrayList<>();
          boundsByDisplay.put(displayId, rects);
        }
        rects.add(bounds);
      }
      long totalArea = 0;
      for (int i = 0; i < boundsByDisplay.size(); i++) {
        totalArea += computeUnionAreaPixels(boundsByDisplay.valueAt(i));
      }
      return totalArea;
    }
    long maxWindowAreaPixels = 0;
    for (Activity activity : startedNonPipActivities) {
      maxWindowAreaPixels = Math.max(maxWindowAreaPixels, getWindowAreaPixels(activity));
    }
    return maxWindowAreaPixels;
  }

  /**
   * Returns the exact area in pixels of the union of axis-aligned {@code rects} on a single
   * display.
   *
   * <p>Handles side-by-side windows (exact sum), overlapping windows (no double-counting), and
   * diagonally disjoint freeform windows (no bounding-box over-counting).
   */
  @VisibleForTesting
  static long computeUnionAreaPixels(@NonNull List<Rect> rects) {
    int count = rects.size();
    if (count == 0) {
      return 0L;
    }
    if (count == 1) {
      Rect rect = rects.get(0);
      return rect.width() > 0 && rect.height() > 0 ? (long) rect.width() * rect.height() : 0L;
    }
    int[] xs = new int[count * 2];
    int xCount = 0;
    for (int i = 0; i < count; i++) {
      Rect rect = rects.get(i);
      if (rect.width() <= 0 || rect.height() <= 0) {
        continue;
      }
      xs[xCount++] = rect.left;
      xs[xCount++] = rect.right;
    }
    if (xCount == 0) {
      return 0L;
    }
    Arrays.sort(xs, 0, xCount);

    long totalArea = 0;
    List<Rect> covering = new ArrayList<>(count);
    for (int i = 0; i < xCount - 1; i++) {
      int xLeft = xs[i];
      int xRight = xs[i + 1];
      if (xLeft == xRight) {
        continue;
      }
      covering.clear();
      for (int j = 0; j < count; j++) {
        Rect rect = rects.get(j);
        if (rect.width() > 0 && rect.height() > 0 && rect.left <= xLeft && rect.right >= xRight) {
          covering.add(rect);
        }
      }
      if (covering.isEmpty()) {
        continue;
      }
      Collections.sort(covering, RECT_TOP_COMPARATOR);
      long coveredHeight = 0;
      int currentTop = covering.get(0).top;
      int currentBottom = covering.get(0).bottom;
      for (int j = 1; j < covering.size(); j++) {
        Rect rect = covering.get(j);
        if (rect.top <= currentBottom) {
          currentBottom = Math.max(currentBottom, rect.bottom);
        } else {
          coveredHeight += (long) currentBottom - currentTop;
          currentTop = rect.top;
          currentBottom = rect.bottom;
        }
      }
      coveredHeight += (long) currentBottom - currentTop;
      totalArea += ((long) xRight - xLeft) * coveredHeight;
    }
    return totalArea;
  }

  /**
   * Returns the estimated area in pixels of {@code activity}'s window on Android versions prior to
   * Android 11 (API level 30), using {@link Configuration#screenWidthDp} and {@link
   * Configuration#screenHeightDp}.
   *
   * <p>These dimensions can exclude system bars and are rounded to whole dp, whereas on Android 11+
   * {@link android.view.WindowMetrics#getBounds()} includes system bars, and the initial display
   * area from the Application's {@link DisplayMetrics} can exclude system bars depending on the
   * Android version and the app's target SDK. A window that fills the display can therefore measure
   * a few percent more or less than the initial display area, which {@link #MIN_RELATIVE_CHANGE}
   * absorbs.
   */
  @VisibleForTesting
  static long getWindowAreaPixels(@NonNull Activity activity) {
    Configuration configuration = activity.getResources().getConfiguration();
    float density = configuration.densityDpi / (float) DisplayMetrics.DENSITY_DEFAULT;
    return (long) Math.round(configuration.screenWidthDp * density)
        * Math.round(configuration.screenHeightDp * density);
  }
}
