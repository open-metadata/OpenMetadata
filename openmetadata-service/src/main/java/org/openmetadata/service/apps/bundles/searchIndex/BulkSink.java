package org.openmetadata.service.apps.bundles.searchIndex;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.service.apps.bundles.searchIndex.stats.StageStatsTracker;

public interface BulkSink {
  void write(List<?> entities, Map<String, Object> contextData) throws Exception;

  void updateStats(int currentSuccess, int currentFailed);

  StepStats getStats();

  void close();

  /**
   * Flush any pending bulk requests and wait for them to complete. Unlike close(), this does not
   * shut down the sink - it can still be used for more writes after flush.
   *
   * @param timeoutSeconds Maximum time to wait for pending requests to complete
   * @return true if all requests completed within timeout, false otherwise
   */
  default boolean flushAndAwait(int timeoutSeconds) {
    // Default implementation does nothing - subclasses should override
    return true;
  }

  /** Callback interface for receiving failure notifications when documents fail to index. */
  @FunctionalInterface
  interface FailureCallback {
    /**
     * Called when a document fails to index.
     *
     * @param entityType The type of entity that failed
     * @param entityId The ID of the entity (from document ID), may be null for build failures
     * @param entityFqn The FQN of the entity, may be null if not available
     * @param errorMessage The error message describing the failure
     * @param stage The pipeline stage where the failure occurred (PROCESS or SINK)
     */
    void onFailure(
        String entityType,
        String entityId,
        String entityFqn,
        String errorMessage,
        IndexingFailureRecorder.FailureStage stage);
  }

  /**
   * Set a callback to be notified when documents fail to index. The callback will be called for
   * each failed document in a bulk response.
   *
   * @param callback The failure callback, or null to clear
   */
  default void setFailureCallback(FailureCallback callback) {
    // Default implementation does nothing - subclasses should override
  }

  /**
   * Asks to be told, once and off the sink's I/O threads, when the cluster refuses this sink's
   * writes because of a write block: a search node past the flood-stage disk watermark, or a block
   * set by hand. From then on the sink fails its bulks without sending them, so a reindex can stop
   * at once instead of spending two minutes per bulk on writes that cannot succeed. A sink with no
   * listener keeps sending once the block is lifted.
   */
  default void setWriteBlockListener(Consumer<String> listener) {}

  /**
   * The write block that stopped this sink, or null while it may still write. Set before the refused
   * writes are counted, so a worker waiting on those counts sees it.
   */
  default String writeBlockReason() {
    return null;
  }

  /**
   * Returns the vector indexing statistics. This is used for tracking vector embedding
   * indexing separately from the main search index stats.
   *
   * @return StepStats with vector indexing success/failed counts, or null if not supported
   */
  default StepStats getVectorStats() {
    return null;
  }

  /**
   * Retries once the embeddings and chunk documents this sink missed for the partition tracked by
   * {@code partition}, and counts each in the vector stats. Called once that partition's writes are
   * flushed and before it completes.
   */
  default void retryMissedChunks(StageStatsTracker partition) {}

  /**
   * Returns the process stage statistics. This tracks document building/transformation
   * separately from the actual sink (bulk indexing) stats.
   *
   * @return StepStats with process success/failed counts, or null if not supported
   */
  default StepStats getProcessStats() {
    return null;
  }

  /**
   * Wait for all pending vector embedding tasks to complete. This is important for ensuring
   * no vector tasks are lost when the job completes. The sink's close() method should also
   * call this, but this method allows explicit waiting before close if needed.
   *
   * @param timeoutSeconds Maximum time to wait for vector tasks to complete
   * @return true if all tasks completed within timeout, false otherwise
   */
  default boolean awaitVectorCompletion(int timeoutSeconds) {
    // Default: no async vector tasks, nothing to wait for
    return true;
  }

  /**
   * Get the count of pending vector embedding tasks.
   *
   * @return Number of vector tasks still in progress
   */
  default int getPendingVectorTaskCount() {
    return 0;
  }

  /**
   * Returns the number of currently active (in-flight) bulk requests.
   *
   * @return Number of active bulk requests
   */
  default int getActiveBulkRequestCount() {
    return 0;
  }

  /**
   * Returns the column indexing statistics. Columns are indexed as a side effect of table
   * processing, so their stats are tracked separately.
   *
   * @return StepStats with column indexing success/failed counts, or null if not supported
   */
  default StepStats getColumnStats() {
    return null;
  }

  /** Key for passing StageStatsTracker through context data to the sink. */
  String STATS_TRACKER_CONTEXT_KEY = "stageStatsTracker";

  String SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY = "scriptedPartialUpdates";

  String RELATIONSHIP_REVISIONS_CONTEXT_KEY = "relationshipRevisions";

  /**
   * Key whose {@code true} value makes the sink replace the relationship field of every test case
   * and logical suite in the batch with its value at the entity's relationship revision, whatever
   * the entity's last change was. A rebuild from the database writes this after the document.
   */
  String FENCED_RELATIONSHIPS_CONTEXT_KEY = "fencedRelationships";

  /**
   * Key for the epoch millis at which a batch bound for the live index was read. Its presence makes
   * the sink write version-guarded upserts, so a document a live write refreshed after the read
   * keeps the newer content.
   */
  String SOURCE_READ_AT_CONTEXT_KEY = "sourceReadAt";

  /**
   * Key for passing a {@code Map<UUID, DocBuildContext>} through context data. Producers (the
   * reindex worker / retry worker / bulk update path) prepare per-entity doc-build context —
   * pre-fetched lineage today, additional batch-fetched fields in the future — and stuff it under
   * this key. Sinks just look the per-entity entry up and hand it to {@code buildSearchIndexDoc(ctx)};
   * they remain transport-only and stay ignorant of what the context carries.
   */
  String DOC_BUILD_CONTEXT_KEY = "docBuildContextByEntityId";
}
