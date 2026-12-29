package org.openmetadata.service.governance.workflows.batchapproval;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1.EmptyAssigneeStrategy;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.ApprovalAssigneeRules;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl.AssigneeRule;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Who may decide one entity's item: the approval node's assignee rule applied to the entity as the
 * per-entity approval applies it ({@link ApprovalAssigneeRules}), with the same admin fallback. An
 * item nobody may decide under the {@code none} strategy is approved at once, as a per-entity
 * approval that resolves no assignee approves automatically.
 */
final class ItemApprovers {
  private ItemApprovers() {}

  /** The users who may decide an item, and whether it needs no decision at all. */
  record Resolution(List<String> approvers, boolean approvedAtOnce) {}

  /**
   * A periodic run has no requester for an entity, so none is left out; the per-entity approval of
   * a periodic run leaves out none either.
   */
  static Resolution of(
      MessageParser.EntityLink entity, AssigneeRule rule, boolean ownersAssignable) {
    List<String> userLinks =
        new ArrayList<>(
            ApprovalAssigneeRules.fromEntity(rule, entity, List.of(), Set.of(), ownersAssignable));
    if (userLinks.isEmpty() && rule.fallsBackToAdmins()) {
      userLinks.addAll(ApprovalAssigneeRules.admins());
    }
    List<String> approvers = userLinks.stream().map(ItemApprovers::userName).distinct().toList();
    return new Resolution(
        approvers, approvers.isEmpty() && rule.emptyStrategy() == EmptyAssigneeStrategy.NONE);
  }

  private static String userName(String userLink) {
    return FullyQualifiedName.unquoteName(MessageParser.EntityLink.parse(userLink).getEntityFQN());
  }
}
