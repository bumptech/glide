package com.bumptech.glide.load.engine;

import androidx.annotation.NonNull;

/**
 * A {@link Resource} that supports read-only inspection without claiming ownership via {@link
 * #get()}.
 *
 * <p>Useful for resources where {@link #get()} creates a new copy per consumer.
 *
 * <p>This is an experimental API that may be changed or removed in a future version without
 * warning.
 *
 * @param <Z> The type of resource wrapped by this class.
 */
public interface ExperimentalPeekableResource<Z> extends Resource<Z> {

  /**
   * Returns an instance for read-only inspection before {@link #get()} delivers it to a target.
   *
   * <p>The returned instance must have the same runtime class as {@link #get()} (and, for {@link
   * android.graphics.drawable.Drawable}s, equivalent {@code getCurrent()} animatability). Callers
   * must not retain, mutate, or pass the returned instance to a target.
   */
  @NonNull
  Z peek();
}
