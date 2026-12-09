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
import org.openmetadata.service.governance.workflows.ApprovalStepRuntime.Votes;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.ApprovalAssigneeRules;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Who an open approval step asks now: its node's assignee rule applied to the entity as it is,
 * without the requester and without anyone who already voted, and the thresholds that keep the step
 * closable by them. When the rule finds nobody, the node's empty-assignee strategy decides, as it
 * did when the step opened (ADR:2026-11-25-an-approval-never-goes-to-its-requester).
 */
record DerivedAssignees(List<String> links, Votes thresholds, boolean approvesAutomatically) {

  static DerivedAssignees of(final Task task, final ApprovalStep step) {
    final Set<String> excluded = new LinkedHashSet<>(step.requesterEntityLinks());
    excluded.addAll(step.voterEntityLinks());
    final List<String> fromRule = without(ruleAssignees(task, step), excluded);
    final EmptyAssigneeStrategy strategy = step.rule().emptyStrategy();
    final List<String> links =
        fromRule.isEmpty() && strategy == EmptyAssigneeStrategy.ASSIGN_ADMINS
            ? without(ApprovalAssigneeRules.admins(), excluded)
            : fromRule;
    return new DerivedAssignees(
        List.copyOf(links),
        cappedThresholds(links, step.votes()),
        approvesAutomatically(
            links,
            strategy,
            step.votes(),
            TaskWorkflowLifecycleResolver.isEntityEventWorkflow(task.getWorkflowDefinitionId())));
  }

  /**
   * An entity workflow's step under the {@code none} strategy with nobody left to ask is approved,
   * as it would have been had it opened with nobody to ask. A rejection already cast is a decision
   * nobody is left to overturn, so such a step is not approved for want of reviewers.
   */
  static boolean approvesAutomatically(
      final List<String> links,
      final EmptyAssigneeStrategy strategy,
      final Votes votes,
      final boolean entityEventWorkflow) {
    return links.isEmpty()
        && strategy == EmptyAssigneeStrategy.NONE
        && votes.rejections() == 0
        && entityEventWorkflow;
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

  /**
   * A threshold never exceeds the users still able to reach it: those asked now plus those who
   * already voted that way. Links are users, every team expanded; an empty list is not capped, as at creation
   * (ADR:2026-11-12-approval-threshold-never-exceeds-eligible-voters). A refresh only ever lowers a
   * threshold.
   */
  static Votes cappedThresholds(final List<String> links, final Votes votes) {
    final boolean cappable = !links.isEmpty();
    return new Votes(
        cappable
            ? cap(votes.approvalThreshold(), links.size() + votes.approvals())
            : votes.approvalThreshold(),
        cappable
            ? cap(votes.rejectionThreshold(), links.size() + votes.rejections())
            : votes.rejectionThreshold(),
        votes.approvals(),
        votes.rejections());
  }

  private static Integer cap(final Integer threshold, final int ableToVote) {
    return threshold == null ? null : Math.max(1, Math.min(threshold, ableToVote));
  }
}
