package org.openmetadata.service.lineage.model;

import org.openmetadata.schema.api.lineage.LineageDirection;

/**
 * One stored reason for an edge, as a walk reads it. {@code viaKey} is the pipeline it runs through,
 * or 0. {@code source} is the code of a {@link LineageSource}.
 */
public record LineageEdge(
    long edgeKey, int fromKey, int toKey, int viaKey, int source, long createdAt, long lastSeenAt) {

  /** The end a walk in this direction comes from. */
  public int near(final LineageDirection direction) {
    return direction == LineageDirection.DOWNSTREAM ? fromKey : toKey;
  }

  /** The end a walk in this direction gets to. */
  public int far(final LineageDirection direction) {
    return direction == LineageDirection.DOWNSTREAM ? toKey : fromKey;
  }
}
