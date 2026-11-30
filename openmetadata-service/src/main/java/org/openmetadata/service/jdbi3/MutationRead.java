package org.openmetadata.service.jdbi3;

/** The loaded mutation original and its private, immutable policy at that read. */
public record MutationRead<T>(T entity, Snapshot snapshot) {
  public interface Snapshot {}

  private enum Empty implements Snapshot {
    INSTANCE
  }

  public static <T> MutationRead<T> ordinary(T entity) {
    return new MutationRead<>(entity, Empty.INSTANCE);
  }

  /** One invocation retains its first policy even when an outer transaction recreates updaters. */
  public static final class Replay {
    private Snapshot first;

    public <T> MutationRead<T> retain(MutationRead<T> read) {
      if (first == null) {
        first = read.snapshot();
      }
      return new MutationRead<>(read.entity(), first);
    }
  }
}
