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

package org.openmetadata.service.governance.approval;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.isWorkflowAutomation;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ServiceUnavailableException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.resources.settings.SettingsCache;

/** The opt-in owner review for additions, independent of user-defined Enforce workflows. */
public final class DataProductMembershipApproval {
  public static final String WORKFLOW_NAME = "DataProductMembershipApprovalWorkflow";

  private DataProductMembershipApproval() {}

  public static boolean isEnabled() {
    return Entity.getCollectionDAO() != null
        && Boolean.TRUE.equals(
            SettingsCache.getSetting(SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class)
                .getRequireDataProductMembershipApproval());
  }

  static boolean hasAddition(EntityInterface<?> original, EntityInterface<?> updated) {
    var existingIds =
        listOrEmpty(original.getDataProducts()).stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet());
    return listOrEmpty(updated.getDataProducts()).stream()
        .anyMatch(product -> !existingIds.contains(product.getId()));
  }

  public static void requireCreateWithoutMembership(EntityInterface<?> entity) {
    if (!listOrEmpty(entity.getDataProducts()).isEmpty() && isEnabled()) {
      throw new BadRequestException(
          "Create the asset without data product memberships, then submit each membership for owner approval.");
    }
  }

  // Check stored ownership, never the proposed owners, and accept consent only from a human
  // acting as themselves. A bot impersonating an owner cannot supply that owner's consent.
  static boolean hasDirectOwnerConsent(
      String entityType, UUID entityId, String actor, String impersonatedBy) {
    return actor != null
        && impersonatedBy == null
        && !isWorkflowAutomation(actor, null)
        && activeHumanOwners(entityType, entityId).anyMatch(user -> actor.equals(user.getName()));
  }

  static UUID workflowFor(EntityInterface<?> original, String entityType, String requester) {
    if (eligibleOwners(entityType, original.getId(), requester).findAny().isEmpty()) {
      throw new BadRequestException(
          "Assign an active asset owner other than the requester before proposing this membership.");
    }
    WorkflowDefinition definition =
        Entity.findByNameOrNull(Entity.WORKFLOW_DEFINITION, WORKFLOW_NAME, Include.NON_DELETED);
    if (definition == null || Boolean.TRUE.equals(definition.getSuspended())) {
      throw new ServiceUnavailableException("The asset-owner approval workflow is unavailable.");
    }
    return definition.getId();
  }

  static void deliver(ChangeRequest request, Map<String, Object> variables) {
    requireEligibleOwners(request);
    WorkflowHandler.getInstance()
        .triggerByKey(getTriggerWorkflowId(WORKFLOW_NAME), UUID.randomUUID().toString(), variables);
  }

  private static void requireEligibleOwners(ChangeRequest request) {
    if (eligibleOwners(request.getEntityType(), request.getEntityId(), request.getRequestedBy())
        .findAny()
        .isEmpty()) {
      throw new IllegalStateException("The asset has no eligible owner for membership approval.");
    }
  }

  static void requireOwnerDecision(ChangeRequest request, String actor) {
    if (usesBuiltInWorkflow(request)
        && eligibleOwners(request.getEntityType(), request.getEntityId(), request.getRequestedBy())
            .noneMatch(actor::equals)) {
      throw new ForbiddenException(
          "Only a current asset owner other than the requester can decide this membership.");
    }
  }

  static void rejectAdminOverride(ChangeRequest request) {
    if (usesBuiltInWorkflow(request)) {
      throw new ForbiddenException(
          "This data product membership requires an asset owner's decision.");
    }
  }

  private static boolean usesBuiltInWorkflow(ChangeRequest request) {
    WorkflowDefinition definition =
        request.getDataProductId() == null
            ? null
            : Entity.getEntityOrNull(
                Entity.WORKFLOW_DEFINITION, request.getWorkflowDefinitionId(), "", Include.ALL);
    return definition != null && WORKFLOW_NAME.equals(definition.getName());
  }

  /** Resolve the same eligible people for initial assignment, handoff, and decision. */
  public static List<EntityReference> eligibleAssignees(ChangeRequest request) {
    return eligibleUsers(request.getEntityType(), request.getEntityId(), request.getRequestedBy())
        .map(User::getEntityReference)
        .distinct()
        .toList();
  }

  private static Stream<String> eligibleOwners(String entityType, UUID entityId, String requester) {
    return eligibleUsers(entityType, entityId, requester).map(User::getName);
  }

  private static Stream<User> eligibleUsers(String entityType, UUID entityId, String requester) {
    return activeHumanOwners(entityType, entityId)
        .filter(user -> user.getName() != null && !requester.equals(user.getName()));
  }

  private static Stream<User> activeHumanOwners(String entityType, UUID entityId) {
    EntityInterface<?> asset =
        Entity.getEntity(entityType, entityId, Entity.FIELD_OWNERS, Include.NON_DELETED);
    return listOrEmpty(asset.getOwners()).stream()
        .flatMap(DataProductMembershipApproval::usersOfOwner)
        .filter(user -> user != null && !Boolean.TRUE.equals(user.getIsBot()));
  }

  private static Stream<User> usersOfOwner(EntityReference owner) {
    return switch (owner.getType()) {
      case Entity.USER -> Stream.of(activeUser(owner));
      case Entity.TEAM -> teamUsers(owner);
      default -> Stream.empty();
    };
  }

  private static Stream<User> teamUsers(EntityReference owner) {
    Team team = Entity.getEntityOrNull(Entity.TEAM, owner.getId(), "users", Include.NON_DELETED);
    List<EntityReference> members = team == null ? List.of() : listOrEmpty(team.getUsers());
    return members.stream().map(DataProductMembershipApproval::activeUser);
  }

  private static User activeUser(EntityReference reference) {
    return Entity.getEntityOrNull(Entity.USER, reference.getId(), "", Include.NON_DELETED);
  }
}
