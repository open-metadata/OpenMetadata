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
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry.GatingRule;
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
  void admissionStagesExactlyOneProductAndRejectsBulkMembershipOrCompetingWorkflow() {
    final Table original =
        new Table().withId(ASSET).withFullyQualifiedName("catalog.schema.asset").withVersion(1.0);
    final Table updated =
        new Table().withId(ASSET).withFullyQualifiedName(original.getFullyQualifiedName());
    final EntityReference product = ref(Entity.DATA_PRODUCT);
    final EntityReference owner = ref(Entity.USER);
    updated.setDataProducts(List.of(product));
    final var edit = ApprovalGate.Edit.patch(Set.of(Entity.FIELD_DATA_PRODUCTS));
    final var setting = new EntityRulesSettings();

    try (var entities = mockStatic(Entity.class);
        var registry = mockStatic(GovernanceApprovalRegistry.class);
        var settings = mockStatic(SettingsCache.class)) {
      entities.when(() -> Entity.getEntityTypeFromObject(updated)).thenReturn(Entity.TABLE);
      registry
          .when(() -> GovernanceApprovalRegistry.gatingRules(Entity.TABLE))
          .thenReturn(List.of());
      stubAdmissionDependencies(entities, settings, setting, owner);

      assertTrue(ApprovalGate.admit(original, updated, REQUESTER, null, edit).isEmpty());
      setting.setRequireDataProductMembershipApproval(true);
      var staged = ApprovalGate.admit(original, updated, REQUESTER, null, edit).orElseThrow();
      assertEquals(ASSET, staged.entityId());
      assertEquals(1.0, staged.baseVersion());
      assertEquals(REQUESTER, staged.requestedBy());
      assertEquals(WORKFLOW, staged.workflowDefinitionId());
      assertEquals(product.getId(), ChangeRequestKeys.dataProductScope(staged.ops()));
      assertEquals(MutationOpType.ADD, staged.ops().getFirst().getOp());

      updated.setDataProducts(List.of(product, ref(Entity.DATA_PRODUCT)));
      assertTrue(
          assertThrows(
                  BadRequestException.class,
                  () -> ApprovalGate.admit(original, updated, REQUESTER, null, edit))
              .getMessage()
              .contains("each data product membership change on its own"));

      updated.setDataProducts(List.of(product));
      final var customRule =
          new GatingRule(
              UUID.randomUUID(),
              "custom",
              List.of(Entity.FIELD_DATA_PRODUCTS),
              List.of(),
              null,
              Set.of());
      registry
          .when(() -> GovernanceApprovalRegistry.gatingRules(Entity.TABLE))
          .thenReturn(List.of(customRule));
      assertTrue(
          assertThrows(
                  BadRequestException.class,
                  () -> ApprovalGate.admit(original, updated, REQUESTER, null, edit))
              .getMessage()
              .contains("custom approval workflow"));
    }
  }

  @Test
  void directOwnerConsentSkipsOnlyTheBuiltInReview() {
    Table original = new Table().withId(ASSET).withFullyQualifiedName("catalog.schema.asset");
    Table updated =
        new Table()
            .withId(ASSET)
            .withFullyQualifiedName(original.getFullyQualifiedName())
            .withDataProducts(List.of(ref(Entity.DATA_PRODUCT)));
    EntityReference owner = ref(Entity.USER);
    var edit = ApprovalGate.Edit.patch(Set.of(Entity.FIELD_DATA_PRODUCTS));
    var setting = new EntityRulesSettings().withRequireDataProductMembershipApproval(true);

    try (var entities = mockStatic(Entity.class);
        var registry = mockStatic(GovernanceApprovalRegistry.class);
        var settings = mockStatic(SettingsCache.class)) {
      entities.when(() -> Entity.getEntityTypeFromObject(updated)).thenReturn(Entity.TABLE);
      registry
          .when(() -> GovernanceApprovalRegistry.gatingRules(Entity.TABLE))
          .thenReturn(List.of());
      stubAdmissionDependencies(entities, settings, setting, owner);

      assertTrue(ApprovalGate.admit(original, updated, OWNER, null, edit).isEmpty());

      EntityReference proposedOwner = ref(Entity.USER).withName(REQUESTER);
      entities
          .when(
              () ->
                  Entity.getEntityOrNull(
                      Entity.USER, proposedOwner.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName(REQUESTER));
      updated.setOwners(List.of(proposedOwner));
      assertThrows(
          BadRequestException.class,
          () ->
              ApprovalGate.admit(
                  original,
                  updated,
                  REQUESTER,
                  null,
                  ApprovalGate.Edit.patch(
                      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DATA_PRODUCTS))));
      updated.setOwners(null);

      UUID custom = UUID.randomUUID();
      registry
          .when(() -> GovernanceApprovalRegistry.gatingRules(Entity.TABLE))
          .thenReturn(
              List.of(
                  new GatingRule(
                      custom,
                      "custom",
                      List.of(Entity.FIELD_DATA_PRODUCTS),
                      List.of(),
                      null,
                      Set.of())));
      assertEquals(
          custom,
          ApprovalGate.admit(original, updated, OWNER, null, edit)
              .orElseThrow()
              .workflowDefinitionId());
    }
  }

  @Test
  void onlyDirectHumanOwnersCanGiveConsent() {
    EntityReference team = ref(Entity.TEAM);
    EntityReference member = ref(Entity.USER);
    EntityReference bot = ref(Entity.USER);
    EntityReference missing = ref(Entity.USER);
    try (var entities = mockStatic(Entity.class)) {
      entities
          .when(
              () -> Entity.getEntity(Entity.TABLE, ASSET, Entity.FIELD_OWNERS, Include.NON_DELETED))
          .thenReturn(new Table().withOwners(List.of(team, bot, missing)));
      entities
          .when(
              () -> Entity.getEntityOrNull(Entity.TEAM, team.getId(), "users", Include.NON_DELETED))
          .thenReturn(new Team().withUsers(List.of(member)));
      entities
          .when(() -> Entity.getEntityOrNull(Entity.USER, member.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName(OWNER));
      entities
          .when(() -> Entity.getEntityOrNull(Entity.USER, bot.getId(), "", Include.NON_DELETED))
          .thenReturn(new User().withName("sync-bot").withIsBot(true));

      assertTrue(
          DataProductMembershipApproval.hasDirectOwnerConsent(Entity.TABLE, ASSET, OWNER, null));
      assertFalse(
          DataProductMembershipApproval.hasDirectOwnerConsent(
              Entity.TABLE, ASSET, OWNER, "sync-bot"));
      assertFalse(
          DataProductMembershipApproval.hasDirectOwnerConsent(
              Entity.TABLE, ASSET, "sync-bot", null));
      assertFalse(
          DataProductMembershipApproval.hasDirectOwnerConsent(
              Entity.TABLE, ASSET, REQUESTER, null));
    }
  }

  private static void stubAdmissionDependencies(
      MockedStatic<Entity> entities,
      MockedStatic<SettingsCache> settings,
      EntityRulesSettings setting,
      EntityReference owner) {
    entities.when(Entity::getCollectionDAO).thenReturn(mock(CollectionDAO.class));
    entities
        .when(() -> Entity.getEntity(Entity.TABLE, ASSET, Entity.FIELD_OWNERS, Include.NON_DELETED))
        .thenReturn(new Table().withOwners(List.of(owner)));
    entities
        .when(() -> Entity.getEntityOrNull(Entity.USER, owner.getId(), "", Include.NON_DELETED))
        .thenReturn(new User().withName(OWNER));
    entities
        .when(
            () ->
                Entity.findByNameOrNull(
                    Entity.WORKFLOW_DEFINITION,
                    DataProductMembershipApproval.WORKFLOW_NAME,
                    Include.NON_DELETED))
        .thenReturn(new WorkflowDefinition().withId(WORKFLOW));
    settings
        .when(
            () ->
                SettingsCache.getSetting(
                    SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
        .thenReturn(setting);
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
          .thenReturn(new User().withId(owner.getId()).withName(OWNER));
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
      assertEquals(
          List.of(owner.getId()),
          DataProductMembershipApproval.eligibleAssignees(request).stream()
              .map(EntityReference::getId)
              .toList());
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
