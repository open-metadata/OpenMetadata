package org.openmetadata.service.governance.workflows.batchapproval;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.type.BatchItemDecision;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * A reviewer's vote on one item, and where the item stands after it, as a new item. The rules are those of a
 * change request's changes ({@code ChangeSelection}): a reviewer has one vote per item, which a new
 * vote replaces; rejection is checked first, so an item that reaches the rejection threshold is
 * rejected even if it also reached the approval threshold.
 */
final class ItemVotes {
  private ItemVotes() {}

  record Thresholds(int approval, int rejection) {
    static Thresholds of(Integer approval, Integer rejection) {
      return new Thresholds(atLeastOne(approval), atLeastOne(rejection));
    }

    private static int atLeastOne(Integer threshold) {
      return threshold == null ? 1 : Math.max(1, threshold);
    }
  }

  static BatchApprovalItem vote(
      BatchApprovalItem item, String reviewer, BatchItemDecision decision, Thresholds thresholds) {
    List<String> approvals = withoutReviewer(item.getApprovals(), reviewer);
    List<String> rejections = withoutReviewer(item.getRejections(), reviewer);
    (decision == BatchItemDecision.Approve ? approvals : rejections).add(reviewer);
    return JsonUtils.deepCopy(item, BatchApprovalItem.class)
        .withApprovals(approvals)
        .withRejections(rejections)
        .withStatus(statusOf(approvals.size(), rejections.size(), thresholds));
  }

  private static BatchApprovalItemStatus statusOf(
      int approvals, int rejections, Thresholds thresholds) {
    BatchApprovalItemStatus status = BatchApprovalItemStatus.Pending;
    if (rejections >= thresholds.rejection()) {
      status = BatchApprovalItemStatus.Rejected;
    } else if (approvals >= thresholds.approval()) {
      status = BatchApprovalItemStatus.Approved;
    }
    return status;
  }

  private static List<String> withoutReviewer(List<String> reviewers, String reviewer) {
    List<String> kept = new ArrayList<>(reviewers == null ? List.of() : reviewers);
    kept.remove(reviewer);
    return kept;
  }
}
