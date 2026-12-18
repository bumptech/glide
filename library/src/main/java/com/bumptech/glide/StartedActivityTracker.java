package com.bumptech.glide;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Tracks currently started {@link Activity} instances via a single {@link
 * Application.ActivityLifecycleCallbacks} registration and notifies registered listeners in
 * registration order.
 *
 * <p>Shared by {@link AppVisibilityMemoryTrimmer} and {@link WindowAwareMemorySizer} so both
 * observe the same set of started Activities without duplicating lifecycle registrations.
 */
final class StartedActivityTracker implements Application.ActivityLifecycleCallbacks {
  private static final String TAG = "Glide";

  /** Listener notified on the main thread when a tracked Activity starts or stops. */
  interface Listener {
    void onActivityStarted(@NonNull Activity activity);

    void onActivityStopped(@NonNull Activity activity);
  }

  private final Set<Activity> startedActivities =
      Collections.newSetFromMap(new WeakHashMap<Activity, Boolean>());
  private final List<Listener> listeners = new ArrayList<>();
  private boolean isRegistered;

  /**
   * Registers this tracker with the {@link Application} associated with {@code context}.
   *
   * @return {@code true} if registered (or already registered), {@code false} if {@code context}'s
   *     application context is not an {@link Application}.
   */
  boolean register(@NonNull Context context) {
    if (isRegistered) {
      return true;
    }
    Context applicationContext = context.getApplicationContext();
    if (!(applicationContext instanceof Application)) {
      if (Log.isLoggable(TAG, Log.WARN)) {
        Log.w(
            TAG,
            "Glide requires an Application Context. You passed: "
                + applicationContext
                + ". This will disable activity visibility and window-aware memory sizing.");
      }
      return false;
    }
    ((Application) applicationContext).registerActivityLifecycleCallbacks(this);
    isRegistered = true;
    return true;
  }

  void unregister(@NonNull Context context) {
    if (!isRegistered) {
      return;
    }
    Context applicationContext = context.getApplicationContext();
    if (applicationContext instanceof Application) {
      ((Application) applicationContext).unregisterActivityLifecycleCallbacks(this);
    }
    isRegistered = false;
    startedActivities.clear();
  }

  void addListener(@NonNull Listener listener) {
    if (!listeners.contains(listener)) {
      listeners.add(listener);
    }
  }

  void removeListener(@NonNull Listener listener) {
    listeners.remove(listener);
  }

  boolean hasStartedActivities() {
    return !startedActivities.isEmpty();
  }

  @NonNull
  Set<Activity> getStartedActivities() {
    return Collections.unmodifiableSet(startedActivities);
  }

  /**
   * Starts tracking the {@link Activity} of a context that is used with Glide if it is already
   * started, for example because it started before Glide was initialized.
   *
   * <p>Only {@link LifecycleOwner} Activities report whether they are started; others are tracked
   * from their next start.
   */
  void onContextInUse(@NonNull Context context) {
    if (!isRegistered) {
      return;
    }
    Activity activity = findActivity(context);
    if (activity instanceof LifecycleOwner
        && ((LifecycleOwner) activity)
            .getLifecycle()
            .getCurrentState()
            .isAtLeast(Lifecycle.State.STARTED)
        && startedActivities.add(activity)) {
      notifyActivityStarted(activity);
    }
  }

  @Override
  public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
    // Do nothing.
  }

  @Override
  public void onActivityStarted(@NonNull Activity activity) {
    if (startedActivities.add(activity)) {
      notifyActivityStarted(activity);
    }
  }

  @Override
  public void onActivityResumed(@NonNull Activity activity) {
    // Do nothing.
  }

  @Override
  public void onActivityPaused(@NonNull Activity activity) {
    // Do nothing.
  }

  @Override
  public void onActivityStopped(@NonNull Activity activity) {
    startedActivities.remove(activity);
    // Always notify listeners even if the Activity started before this tracker was registered,
    // so visibility trimmers still detect transitions to background.
    notifyActivityStopped(activity);
  }

  @Override
  public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
    // Do nothing.
  }

  @Override
  public void onActivityDestroyed(@NonNull Activity activity) {
    // Do nothing.
  }

  private void notifyActivityStarted(@NonNull Activity activity) {
    for (Listener listener : new ArrayList<>(listeners)) {
      listener.onActivityStarted(activity);
    }
  }

  private void notifyActivityStopped(@NonNull Activity activity) {
    for (Listener listener : new ArrayList<>(listeners)) {
      listener.onActivityStopped(activity);
    }
  }

  @Nullable
  private static Activity findActivity(@NonNull Context context) {
    if (context instanceof Activity) {
      return (Activity) context;
    } else if (context instanceof ContextWrapper) {
      return findActivity(((ContextWrapper) context).getBaseContext());
    } else {
      return null;
    }
  }
}
