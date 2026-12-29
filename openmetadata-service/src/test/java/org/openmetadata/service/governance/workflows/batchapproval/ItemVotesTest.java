package org.openmetadata.service.governance.workflows.batchapproval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.type.BatchItemDecision;

class ItemVotesTest {

  private static final ItemVotes.Thresholds SINGLE = new ItemVotes.Thresholds(1, 1);
  private static final ItemVotes.Thresholds TWO_TO_APPROVE = new ItemVotes.Thresholds(2, 1);

  @Test
  void oneApprovalDecidesAnItemWithTheDefaultThresholds() {
    BatchApprovalItem item = ItemVotes.vote(pending(), "alice", BatchItemDecision.Approve, SINGLE);

    assertEquals(BatchApprovalItemStatus.Approved, item.getStatus());
    assertEquals(List.of("alice"), item.getApprovals());
  }

  @Test
  void anItemStaysPendingUntilItReachesTheApprovalThreshold() {
    BatchApprovalItem once =
        ItemVotes.vote(pending(), "alice", BatchItemDecision.Approve, TWO_TO_APPROVE);
    BatchApprovalItem twice =
        ItemVotes.vote(once, "bob", BatchItemDecision.Approve, TWO_TO_APPROVE);

    assertEquals(BatchApprovalItemStatus.Pending, once.getStatus());
    assertEquals(BatchApprovalItemStatus.Approved, twice.getStatus());
  }

  @Test
  void aReviewersNewVoteReplacesTheirEarlierOne() {
    BatchApprovalItem approved =
        ItemVotes.vote(pending(), "alice", BatchItemDecision.Approve, TWO_TO_APPROVE);
    BatchApprovalItem changed =
        ItemVotes.vote(approved, "alice", BatchItemDecision.Reject, TWO_TO_APPROVE);

    assertEquals(List.of(), changed.getApprovals());
    assertEquals(List.of("alice"), changed.getRejections());
    assertEquals(BatchApprovalItemStatus.Rejected, changed.getStatus());
  }

  @Test
  void aReviewerVotingTwiceTheSameWayCountsOnce() {
    BatchApprovalItem once =
        ItemVotes.vote(pending(), "alice", BatchItemDecision.Approve, TWO_TO_APPROVE);
    BatchApprovalItem again =
        ItemVotes.vote(once, "alice", BatchItemDecision.Approve, TWO_TO_APPROVE);

    assertEquals(List.of("alice"), again.getApprovals());
    assertEquals(BatchApprovalItemStatus.Pending, again.getStatus());
  }

  @Test
  void rejectionWinsWhenBothThresholdsAreReached() {
    BatchApprovalItem approved =
        ItemVotes.vote(pending(), "alice", BatchItemDecision.Approve, SINGLE);
    BatchApprovalItem rejected = ItemVotes.vote(approved, "bob", BatchItemDecision.Reject, SINGLE);

    assertEquals(BatchApprovalItemStatus.Rejected, rejected.getStatus());
  }

  @Test
  void thresholdsBelowOneCountAsOne() {
    assertEquals(new ItemVotes.Thresholds(1, 1), ItemVotes.Thresholds.of(0, null));
  }

  private static BatchApprovalItem pending() {
    return new BatchApprovalItem()
        .withId(UUID.randomUUID())
        .withTaskId(UUID.randomUUID())
        .withStatus(BatchApprovalItemStatus.Pending);
  }
}
