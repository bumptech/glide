package com.bumptech.glide;

import android.content.Context;

/** Builds real {@link GlideExperiments} for tests outside this package. */
public final class GlideExperimentsTestUtil {
  private GlideExperimentsTestUtil() {}

  /** Returns experiments configured on {@code builder}. */
  public static GlideExperiments fromBuilder(Context context, GlideBuilder builder) {
    return builder.glideExperimentsBuilder.build(context);
  }

  /** Returns experiments with nothing enabled. */
  public static GlideExperiments empty(Context context) {
    return new GlideExperiments.Builder().build(context);
  }
}
