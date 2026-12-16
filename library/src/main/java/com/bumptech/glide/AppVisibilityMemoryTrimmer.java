package com.bumptech.glide;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.Util;

/**
 * Tracks started {@link Activity} instances and Glide-managed lifecycles to trim memory caches and
 * switch {@link MemoryCategory} when all UI stops or when Glide initializes without visible UI,
 * including when Android suppresses {@link ComponentCallbacks2#TRIM_MEMORY_UI_HIDDEN} due to an
 * active foreground service keeping the process above {@code PROCESS_STATE_IMPORTANT_BACKGROUND}.
 */
final class AppVisibilityMemoryTrimmer implements StartedActivityTracker.Listener {
  private final Glide glide;
  private final Runnable initialBackgroundCheckRunnable = this::runInitialBackgroundCheck;
  private final Runnable trimIfBackgroundedRunnable = this::trimIfBackgrounded;
  @Nullable private StartedActivityTracker startedActivityTracker;
  private boolean isTrimRunnableScheduled;
  private volatile boolean pendingInitialBackgroundCheck;
  private volatile boolean isTrimPending;

  AppVisibilityMemoryTrimmer(Glide glide) {
    this.glide = glide;
  }

  void register(@NonNull StartedActivityTracker tracker) {
    this.startedActivityTracker = tracker;
    boolean isBackgroundAtInit = !isProcessInForegroundOrVisible();
    boolean onMainThread = Util.isOnMainThread();
    if (isBackgroundAtInit && !onMainThread) {
      pendingInitialBackgroundCheck = true;
    }
    tracker.addListener(this);
    if (isBackgroundAtInit) {
      if (onMainThread) {
        if (!hasVisibleUi()) {
          glide.setMemoryCategoryWhenInBackground();
        }
      } else {
        Util.postOnUiThread(initialBackgroundCheckRunnable);
      }
    }
  }

  void unregister() {
    if (startedActivityTracker != null) {
      startedActivityTracker.removeListener(this);
      startedActivityTracker = null;
    }
    pendingInitialBackgroundCheck = false;
    isTrimPending = false;
  }

  @Override
  public void onActivityStarted(@NonNull Activity activity) {
    onUiVisible();
  }

  @Override
  public void onActivityStopped(@NonNull Activity activity) {
    // FragmentActivity.onStop() invokes super.onStop() (this callback) before calling
    // markFragmentsCreated(), so defer the full hasVisibleUi() check to the posted runnable.
    if (!activity.isChangingConfigurations()
        && (startedActivityTracker == null || !startedActivityTracker.hasStartedActivities())) {
      isTrimPending = true;
      if (!isTrimRunnableScheduled) {
        isTrimRunnableScheduled = true;
        Util.postOnUiThread(trimIfBackgroundedRunnable);
      }
    }
  }

  private void onUiVisible() {
    pendingInitialBackgroundCheck = false;
    isTrimPending = false;
    glide.setMemoryCategoryWhenInForeground();
  }

  private void runInitialBackgroundCheck() {
    if (pendingInitialBackgroundCheck && !hasVisibleUi()) {
      pendingInitialBackgroundCheck = false;
      glide.setMemoryCategoryWhenInBackground();
    }
  }

  private void trimIfBackgrounded() {
    isTrimRunnableScheduled = false;
    if (!isTrimPending || hasVisibleUi()) {
      isTrimPending = false;
      return;
    }
    isTrimPending = false;
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    glide.setMemoryCategoryWhenInBackground();
  }

  private boolean hasVisibleUi() {
    return (startedActivityTracker != null && startedActivityTracker.hasStartedActivities())
        || glide.getRequestManagerRetriever().hasStartedLifecycle();
  }

  private static boolean isProcessInForegroundOrVisible() {
    ActivityManager.RunningAppProcessInfo processInfo = new ActivityManager.RunningAppProcessInfo();
    ActivityManager.getMyMemoryState(processInfo);
    return processInfo.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        || processInfo.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
  }
}
