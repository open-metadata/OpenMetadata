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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ServiceUnavailableException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.resources.settings.SettingsCache;

class DataProductMembershipApprovalTest {
  private static final UUID ASSET = UUID.randomUUID();
  private static final UUID PRODUCT = UUID.randomUUID();
  private static final UUID WORKFLOW = UUID.randomUUID();
  private static final String REQUESTER = "requester";
  private static final String OWNER = "asset-owner";

  private static EntityReference ref(String type) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type);
  }

  private static ChangeRequest request() {
    return new ChangeRequest()
        .withDataProductId(PRODUCT)
        .withEntityType(Entity.TABLE)
        .withEntityId(ASSET)
        .withRequestedBy(REQUESTER)
        .withWorkflowDefinitionId(WORKFLOW);
  }

  @Test
  void defaultSettingDoesNotBlockCreationButEnabledRuleRequiresASeparateRequest() {
    Table table = new Table().withDataProducts(List.of(ref(Entity.DATA_PRODUCT)));
    var setting = new EntityRulesSettings();
    try (var entities = mockStatic(Entity.class);
        var settings = mockStatic(SettingsCache.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(mock(CollectionDAO.class));
      settings
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenReturn(setting);

      assertFalse(DataProductMembershipApproval.isEnabled());
      assertDoesNotThrow(() -> DataProductMembershipApproval.requireCreateWithoutMembership(table));
      setting.setRequireDataProductMembershipApproval(true);
      assertTrue(DataProductMembershipApproval.isEnabled());
      assertDoesNotThrow(
          () -> DataProductMembershipApproval.requireCreateWithoutMembership(new Table()));
      assertThrows(
          BadRequestException.class,
          () -> DataProductMembershipApproval.requireCreateWithoutMembership(table));
    }
  }

  @Test
  void membershipChangesCompareProductIdsRatherThanReferenceLabels() {
    EntityReference first = ref(Entity.DATA_PRODUCT);
    EntityReference sameProduct = new EntityReference().withId(first.getId()).withName("renamed");
    Table original = new Table().withDataProducts(List.of(first));

    assertFalse(DataProductMembershipApproval.hasAddition(original, new Table()));
    assertFalse(
        DataProductMembershipApproval.hasAddition(
            original, new Table().withDataProducts(List.of(sameProduct))));
    assertTrue(
        DataProductMembershipApproval.hasAddition(
            original, new Table().withDataProducts(List.of(first, ref(Entity.DATA_PRODUCT)))));
  }

  @Test
  void onlyAnEligibleTeamMemberCanDecideBuiltInRequests() {
    EntityReference team = ref(Entity.TEAM);
    EntityReference requester = ref(Entity.USER);
    EntityReference owner = ref(Entity.USER);
    EntityReference bot = ref(Entity.USER);
    EntityReference missing = ref(Entity.USER);
    Table asset = new Table().withId(ASSET).withOwners(List.of(team));
    WorkflowDefinition workflow =
        new WorkflowDefinition()
            .withId(WORKFLOW)
            .withName(DataProductMembershipApproval.WORKFLOW_NAME);
    try (var entity = mockStatic(Entity.class)) {
      entity
          .when(
              () -> Entity.getEntity(Entity.TABLE, ASSET, Entity.FIELD_OWNERS, Include.NON_DELETED))
          .thenReturn(asset);
      entity
          .when(
              () -> Entity.getEntityOrNull(Entity.TEAM, team.getId(), "users", Include.NON_DELETED))
          .thenReturn(new Team().withUsers(List.of(requester, bot, missing, owner)));
      entity
          .when(
              () -> Entity.getEntityOrNull(Entity.USER, requester.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName(REQUESTER));
      entity
          .when(() -> Entity.getEntityOrNull(Entity.USER, owner.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName(OWNER));
      entity
          .when(() -> Entity.getEntityOrNull(Entity.USER, bot.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName("service-bot").withIsBot(true));
      entity
          .when(() -> Entity.getEntityOrNull(Entity.WORKFLOW_DEFINITION, WORKFLOW, "", Include.ALL))
          .thenReturn(workflow);
      entity
          .when(
              () ->
                  Entity.findByNameOrNull(
                      Entity.WORKFLOW_DEFINITION,
                      DataProductMembershipApproval.WORKFLOW_NAME,
                      Include.NON_DELETED))
          .thenReturn(workflow);

      ChangeRequest request = request();
      assertEquals(
          WORKFLOW, DataProductMembershipApproval.workflowFor(asset, Entity.TABLE, REQUESTER));
      assertDoesNotThrow(() -> DataProductMembershipApproval.requireOwnerDecision(request, OWNER));
      for (String actor : List.of(REQUESTER, "service-bot", "administrator")) {
        assertThrows(
            ForbiddenException.class,
            () -> DataProductMembershipApproval.requireOwnerDecision(request, actor));
      }
      assertThrows(
          ForbiddenException.class,
          () -> DataProductMembershipApproval.rejectAdminOverride(request));
      workflow.setSuspended(true);
      assertThrows(
          ServiceUnavailableException.class,
          () -> DataProductMembershipApproval.workflowFor(asset, Entity.TABLE, REQUESTER));
    }
  }

  @Test
  void legacyAndCustomWorkflowsKeepTheirOwnDecisionRules() {
    try (var entity = mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityOrNull(Entity.WORKFLOW_DEFINITION, WORKFLOW, "", Include.ALL))
          .thenReturn(new WorkflowDefinition().withName("CustomApproval"));

      for (ChangeRequest request : List.of(request().withDataProductId(null), request())) {
        assertDoesNotThrow(
            () -> DataProductMembershipApproval.requireOwnerDecision(request, "reviewer"));
        assertDoesNotThrow(() -> DataProductMembershipApproval.rejectAdminOverride(request));
      }
    }
  }

  @Test
  void deliveryDoesNotStartAWorkflowWhenTheOwnerIsNoLongerEligible() {
    Table asset = new Table().withId(ASSET);
    var flow = mock(WorkflowHandler.class);
    try (var entity = mockStatic(Entity.class);
        var handler = mockStatic(WorkflowHandler.class)) {
      entity
          .when(
              () -> Entity.getEntity(Entity.TABLE, ASSET, Entity.FIELD_OWNERS, Include.NON_DELETED))
          .thenReturn(asset);
      handler.when(WorkflowHandler::getInstance).thenReturn(flow);
      assertThrows(
          BadRequestException.class,
          () -> DataProductMembershipApproval.workflowFor(asset, Entity.TABLE, REQUESTER));
      assertThrows(
          IllegalStateException.class,
          () -> DataProductMembershipApproval.deliver(request(), Map.of()));
      verifyNoInteractions(flow);

      EntityReference owner = ref(Entity.USER);
      asset.setOwners(List.of(owner));
      entity
          .when(() -> Entity.getEntityOrNull(Entity.USER, owner.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName(OWNER));
      Map<String, Object> variables = Map.of("request", "membership");
      DataProductMembershipApproval.deliver(request(), variables);
      verify(flow)
          .triggerByKey(
              eq(getTriggerWorkflowId(DataProductMembershipApproval.WORKFLOW_NAME)),
              anyString(),
              eq(variables));
    }
  }
}
