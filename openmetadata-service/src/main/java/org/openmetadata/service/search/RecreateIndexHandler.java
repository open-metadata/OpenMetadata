package org.openmetadata.service.search;

import java.util.Set;

/**
 * Interface for cleaning up resources during reindexing operations.
 * This allows for different implementations to be provided for different deployment tiers.
 */
public interface RecreateIndexHandler {
  ReindexContext reCreateIndexes(Set<String> entities);

  /**
   * Deletes the staged indexes {@link #reCreateIndexes} made for a run that will not promote them,
   * and stops routing live writes to them.
   */
  default void discardStagedIndexes(ReindexContext context) {}

  /**
   * Promote the staged index for an entity to serve live traffic.
   *
   * @return {@code true} when the entity reached a correct terminal serving state (staged index
   *     promoted, or an empty staged index intentionally discarded); {@code false} when promotion
   *     failed (e.g. the alias swap failed or threw) and the entity must be retried. Callers use
   *     this to keep the entity eligible for the finalization retry rather than silently leaving it
   *     on a stale index.
   */
  default boolean finalizeReindex(
      EntityReindexContext entityReindexContext, boolean reindexSuccess) {
    return true;
  }
}
