package org.openmetadata.service.governance.workflows.batchapproval;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.governance.workflows.elements.nodes.userTask.Assignees__1;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;

/**
 * The users who may decide one entity's item: the approval node's candidates, and, as its config
 * asks, the entity's reviewers and owners. Teams are expanded to their members, so a decision is
 * checked against a user name alone.
 */
final class ItemApprovers {
  private ItemApprovers() {}

  /** The entity fields the approvers are read from. */
  static String fieldsFor(Assignees__1 assignees, Set<String> allowedFields) {
    Set<String> fields = new LinkedHashSet<>();
    if (!Boolean.FALSE.equals(assignees.getAddReviewers())) {
      fields.add(Entity.FIELD_REVIEWERS);
    }
    if (Boolean.TRUE.equals(assignees.getAddOwners())) {
      fields.add(Entity.FIELD_OWNERS);
    }
    fields.retainAll(allowedFields);
    return String.join(",", fields);
  }

  static List<String> of(EntityInterface<?> entity, Assignees__1 assignees) {
    Set<String> users = new LinkedHashSet<>();
    listOrEmpty(assignees.getCandidates()).forEach(reference -> addUsers(reference, users));
    if (!Boolean.FALSE.equals(assignees.getAddReviewers())) {
      listOrEmpty(entity.getReviewers()).forEach(reference -> addUsers(reference, users));
    }
    if (Boolean.TRUE.equals(assignees.getAddOwners())) {
      listOrEmpty(entity.getOwners()).forEach(reference -> addUsers(reference, users));
    }
    return List.copyOf(users);
  }

  private static void addUsers(EntityReference reference, Set<String> users) {
    if (Entity.TEAM.equals(reference.getType())) {
      Team team = Entity.getEntity(Entity.TEAM, reference.getId(), "users", Include.NON_DELETED);
      listOrEmpty(team.getUsers()).forEach(member -> users.add(member.getName()));
    } else if (Entity.USER.equals(reference.getType())) {
      users.add(reference.getName());
    }
  }
}
