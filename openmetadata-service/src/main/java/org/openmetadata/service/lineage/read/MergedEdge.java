package org.openmetadata.service.lineage.read;

import static java.util.Comparator.comparing;
import static java.util.Comparator.comparingInt;
import static java.util.Comparator.comparingLong;

import java.util.Comparator;
import java.util.List;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageSource;

/**
 * The one edge a reader is shown for a pair of assets, whatever number of sources reported it. The
 * first fact gives it its SQL, description, pipeline and source: a person's if there is one, then
 * the connector's that was seen last, then what a bot sent as Manual.
 */
public record MergedEdge(int fromKey, int toKey, List<LineageEdge> facts) {
  private static final Comparator<LineageEdge> RANK =
      comparingInt(MergedEdge::rank)
          .thenComparing(comparingLong(LineageEdge::lastSeenAt).reversed())
          .thenComparing(comparing(LineageEdge::edgeKey).reversed());

  public MergedEdge(final int fromKey, final int toKey, final List<LineageEdge> facts) {
    this.fromKey = fromKey;
    this.toKey = toKey;
    this.facts = facts.stream().sorted(RANK).toList();
  }

  public LineageEdge primary() {
    return facts.getFirst();
  }

  public long createdAt() {
    return facts.stream().mapToLong(LineageEdge::createdAt).min().orElseThrow();
  }

  public long updatedAt() {
    return facts.stream().mapToLong(LineageEdge::lastSeenAt).max().orElseThrow();
  }

  private static int rank(final LineageEdge fact) {
    final LineageSource source = LineageSource.ofCode(fact.source());
    final int reported = source.isConnector() ? 1 : 2;
    return source == LineageSource.MANUAL ? 0 : reported;
  }
}
