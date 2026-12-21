package org.openmetadata.service.apps.bundles.searchIndex.distributed;

/**
 * The error a reindex job records when the search cluster refuses its writes. Any server's sink can
 * hit the block first, so the coordinator recognises the cause from the job record rather than from
 * its own memory, and keeps the live indexes instead of promoting the incomplete staged ones.
 * ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes
 */
public final class ReindexWriteBlock {
  static final String JOB_ERROR_PREFIX = "Search cluster refused writes";

  private ReindexWriteBlock() {}

  public static String jobError(String serverId, String blockReason) {
    return String.format(
        "%s on server %s: %s. A search node's disk is likely past the flood-stage watermark, or a"
            + " write block was set by hand: free disk space or add capacity, lift the block if it"
            + " stays, then run the reindex again. Entities not yet rebuilt keep serving their"
            + " existing index.",
        JOB_ERROR_PREFIX, serverId, blockReason);
  }

  public static boolean isWriteBlockFailure(SearchIndexJob job) {
    return job != null
        && job.getStatus() == IndexJobStatus.FAILED
        && job.getErrorMessage() != null
        && job.getErrorMessage().startsWith(JOB_ERROR_PREFIX);
  }
}
