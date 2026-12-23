package org.openmetadata.service.lineage.model;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** One stored reason for an edge: what one source said about it, last. */
public record EdgeFact(Key key, Times times, Payload payload, Set<ColumnMapping> mappings) {

  /** {@code pipelineId} is null when the edge runs through none. */
  public record Key(UUID pipelineId, LineageSource source) {}

  public record Times(long createdAt, long lastSeenAt) {
    /** Unchanged lineage sent again costs a read; only this often is it worth a write. */
    private static final long SEEN_AGAIN_MS = TimeUnit.HOURS.toMillis(1);

    boolean needNoUpdateTo(final Times later) {
      return createdAt == later.createdAt && later.lastSeenAt - lastSeenAt < SEEN_AGAIN_MS;
    }
  }

  /** What is shown for the edge and never searched. Null stands for anything not given. */
  public record Payload(
      String sql, String description, String tempTables, String createdBy, String updatedBy) {
    boolean showsTheSameAs(final Payload other) {
      return Objects.equals(sql, other.sql)
          && Objects.equals(description, other.description)
          && Objects.equals(tempTables, other.tempTables)
          && Objects.equals(createdBy, other.createdBy);
    }
  }

  /** Whether storing {@code reported} over this fact would change nothing worth a write. */
  public boolean covers(final EdgeFact reported) {
    return says(reported) && times.needNoUpdateTo(reported.times);
  }

  /** Whether both say the same about the edge, whenever they said it. */
  public boolean says(final EdgeFact other) {
    return key.equals(other.key) && reads(other);
  }

  /** Whether a reader who was shown {@code row} may have been shown this fact. */
  public boolean mayBe(final EdgeFact row) {
    return Objects.equals(key.pipelineId, row.key.pipelineId)
        && key.source.isShownLike(row.key.source);
  }

  /** Whether both show the same content, whoever said it. */
  public boolean reads(final EdgeFact other) {
    return payload.showsTheSameAs(other.payload) && mappings.equals(other.mappings);
  }

  public EdgeFact createdNoLaterThan(final EdgeFact stored) {
    final long createdAt = Math.min(times.createdAt(), stored.times.createdAt());
    return new EdgeFact(key, new Times(createdAt, times.lastSeenAt()), payload, mappings);
  }

  public EdgeFact without(final Set<ColumnMapping> removed) {
    final Set<ColumnMapping> kept =
        mappings.stream()
            .filter(mapping -> !removed.contains(mapping))
            .collect(Collectors.toUnmodifiableSet());
    return new EdgeFact(key, times, payload, kept);
  }
}
