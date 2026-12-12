/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.tasks;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.ApprovalStep;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.NodeThresholds;
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.Votes;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.CreateTask;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.ApprovalAssigneeRules;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Who an open approval step asks now: its node's assignee rule applied to the entity as it is,
 * without the requester and without anyone who already voted, and the thresholds that keep the step
 * closable by them. When the rule finds nobody, the node's empty-assignee strategy decides, as it
 * did when the step opened (ADR:2026-11-25-an-approval-never-goes-to-its-requester).
 */
record DerivedAssignees(List<String> links, Votes thresholds, Outcome outcome) {
  // A change request that counts agreement in its catalog closes its step on each resolution.
  private static final int CATALOG_COUNTS = 1;

  /** What the refresh does with the step. */
  enum Outcome {
    // Write the derived list.
    REASSIGN,
    // Nobody is left and the node's strategy is none: approve as at opening.
    APPROVE_AUTOMATICALLY,
    // Nobody is left, but a rejection already cast decides the step: leave it as it is, so the
    // assignees it has can still act.
    KEEP
  }

  static DerivedAssignees of(final Task task, final ApprovalStep step) {
    final Set<String> excluded = new LinkedHashSet<>(step.requesterEntityLinks());
    excluded.addAll(step.voterEntityLinks());
    final List<String> fromRule = without(ruleAssignees(task, step), excluded);
    final EmptyAssigneeStrategy strategy = step.rule().emptyStrategy();
    final List<String> links =
        fromRule.isEmpty() && strategy == EmptyAssigneeStrategy.ASSIGN_ADMINS
            ? without(ApprovalAssigneeRules.adminsStrictly(), excluded)
            : fromRule;
    return new DerivedAssignees(
        List.copyOf(links), thresholds(links, step), outcome(links, strategy, step.votes()));
  }

  /**
   * A step under the {@code none} strategy with nobody left to ask is approved, as it would have
   * been had it opened with nobody to ask, unless a rejection already cast decides it: then it is
   * left as it is. Any other step takes the derived list.
   */
  static Outcome outcome(
      final List<String> links, final EmptyAssigneeStrategy strategy, final Votes votes) {
    final Outcome outcome;
    if (links.isEmpty() && strategy == EmptyAssigneeStrategy.NONE) {
      outcome = votes.rejections() == 0 ? Outcome.APPROVE_AUTOMATICALLY : Outcome.KEEP;
    } else {
      outcome = Outcome.REASSIGN;
    }
    return outcome;
  }

  private static Set<String> ruleAssignees(final Task task, final ApprovalStep step) {
    return ApprovalAssigneeRules.fromEntityStrictly(
        step.rule(),
        new MessageParser.EntityLink(
            task.getAbout().getType(), task.getAbout().getFullyQualifiedName()),
        step.taskReviewers(),
        step.requesterEntityLinks(),
        step.ownersAssignable());
  }

  private static List<String> without(final Iterable<String> links, final Set<String> excluded) {
    final List<String> kept = new ArrayList<>();
    links.forEach(
        link -> {
          if (!excluded.contains(link) && !kept.contains(link)) {
            kept.add(link);
          }
        });
    return kept;
  }

  /** The thresholds the step closes at with these assignees, as a step opened now would set them. */
  static Votes thresholds(final List<String> links, final ApprovalStep step) {
    return thresholds(links, step.configured(), step.votes(), step.catalogCounts());
  }

  /**
   * Recomputed from the node's configured thresholds, as at creation, so a threshold lowered when
   * reviewers left comes back when reviewers return: never above the users able to vote, those
   * asked now plus those who already voted. A vote either way keeps its voter counted, so a
   * rejection never lowers the approvals still needed. Links are users, every team expanded; an
   * empty list is not capped, as at creation. A step whose change request counts agreement in its
   * catalog closes on its first resolution
   * (ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters).
   */
  static Votes thresholds(
      final List<String> links,
      final NodeThresholds node,
      final Votes votes,
      final boolean catalogCounts) {
    final int ableToVote = ableToVote(links, votes);
    final int approval =
        CreateTask.modeApprovalThreshold(node.approvalMode(), node.approvalThreshold(), ableToVote);
    final boolean cappable = !links.isEmpty();
    return new Votes(
        catalogCounts
            ? CATALOG_COUNTS
            : cappable ? CreateTask.capAtUsersAbleToVote(approval, ableToVote) : approval,
        catalogCounts
            ? CATALOG_COUNTS
            : cappable
                ? CreateTask.capAtUsersAbleToVote(node.rejectionThreshold(), ableToVote)
                : node.rejectionThreshold(),
        votes.approvals(),
        votes.rejections());
  }

  /**
   * The thresholds the change request's own policy decides by with these assignees: the node's
   * configured ones capped at the users able to reach them, as {@code CreateTask.reviewPolicy} sets
   * them when the review opens.
   */
  static Votes requestThresholds(final List<String> links, final ApprovalStep step) {
    final NodeThresholds node = step.configured();
    final Votes votes = step.votes();
    final int ableToVote = ableToVote(links, votes);
    return new Votes(
        CreateTask.capAtUsersAbleToVote(node.approvalThreshold(), ableToVote),
        CreateTask.capAtUsersAbleToVote(node.rejectionThreshold(), ableToVote),
        votes.approvals(),
        votes.rejections());
  }

  // Those asked now plus everyone who already voted, either way: the users the step was put to.
  private static int ableToVote(final List<String> links, final Votes votes) {
    return links.size() + votes.approvals() + votes.rejections();
  }
}
