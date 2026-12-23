package com.bumptech.glide;

import android.content.Context;
import com.bumptech.glide.GlideExperiments.Experiment;

/** Builds real {@link GlideExperiments} for tests outside this package. */
public final class GlideExperimentsTestUtil {
  private GlideExperimentsTestUtil() {}

  /** Returns experiments with only {@code experiment} enabled. */
  public static GlideExperiments withExperiment(Context context, Experiment experiment) {
    return new GlideExperiments.Builder().add(experiment).build(context);
  }

  /** Returns experiments with nothing enabled. */
  public static GlideExperiments empty(Context context) {
    return new GlideExperiments.Builder().build(context);
  }
}
