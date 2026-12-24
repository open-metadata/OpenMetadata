package org.openmetadata.service.lineage.model;

import java.util.Set;

/**
 * Which edges a walk follows. An empty set follows them all, and so does a null time.
 *
 * <p>An edge was there during a window when it was created before the window ended and was last seen
 * after it began.
 */
public record EdgeFilter(Set<Integer> sources, Set<Integer> pipelines, Long seenFrom, Long seenTo) {
  public static final EdgeFilter ALL = new EdgeFilter(Set.of(), Set.of(), null, null);

  public static EdgeFilter seenBetween(final Long from, final Long to) {
    return new EdgeFilter(Set.of(), Set.of(), from, to);
  }

  public boolean follows(final LineageEdge edge) {
    return (sources.isEmpty() || sources.contains(edge.source()))
        && (pipelines.isEmpty() || pipelines.contains(edge.viaKey()))
        && (seenTo == null || edge.createdAt() <= seenTo)
        && (seenFrom == null || edge.lastSeenAt() >= seenFrom);
  }
}
