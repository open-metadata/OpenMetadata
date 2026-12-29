package org.openmetadata.service.governance.workflows.batchapproval;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Ids derived from what they stand for, so a batch that runs its approval node again after a
 * failure finds the task and the items it already created instead of adding new ones.
 */
final class BatchApprovalIds {
  private BatchApprovalIds() {}

  /** The one batch approval task of an approval node in one run. */
  static UUID taskId(String runId, String nodeName) {
    return nameUuid("batchApproval|%s|%s".formatted(runId, nodeName));
  }

  /** An entity's item in a batch approval task. */
  static UUID itemId(UUID taskId, UUID entityId) {
    return nameUuid("batchApprovalItem|%s|%s".formatted(taskId, entityId));
  }

  private static UUID nameUuid(String name) {
    return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
  }
}
