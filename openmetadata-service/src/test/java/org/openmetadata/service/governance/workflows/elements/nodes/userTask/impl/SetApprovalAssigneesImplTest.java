/*
 *  Copyright 2024 Collate.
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

package org.openmetadata.service.governance.workflows.elements.nodes.userTask.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SetApprovalAssigneesImplTest {

  @Test
  void resolvesCandidateByIdUsingItsCurrentName() {
    final EntityReference reference =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    mockedEntity
        .when(() -> Entity.getEntityReference(reference, Include.NON_DELETED))
        .thenReturn(
            new EntityReference()
                .withId(reference.getId())
                .withType(Entity.USER)
                .withFullyQualifiedName("renamed-reviewer"));
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            JsonUtils.pojoToJson(
                Map.of(
                    "candidateIds",
                    List.of(reference),
                    "addReviewers",
                    false,
                    "emptyAssigneeStrategy",
                    "wait")));
    delegate.execute(execution);
    assertEquals("[\"<#E::user::renamed-reviewer>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void waitStrategyKeepsAnUnassignedTaskWithoutSelfApprovalOrAdminFallback() {
    when(mockEntity.getOwners())
        .thenReturn(
            List.of(new EntityReference().withType("user").withFullyQualifiedName("requester")));
    when(execution.getVariable("global_updatedBy")).thenReturn("requester");
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":false,\"addOwners\":true,\"emptyAssigneeStrategy\":\"wait\"}");
    delegate.execute(execution);
    assertEquals("[]", capturedVars.get("ApprovalTask_assignees"));
    assertEquals(true, capturedVars.get("hasAssignees"));
  }

  @Test
  void resolvesStewardsFromCurrentDomainOwners() {
    final UUID domainId = UUID.randomUUID();
    final EntityReference steward =
        new EntityReference().withType("user").withFullyQualifiedName("steward");
    when(mockEntity.getDomains())
        .thenReturn(List.of(new EntityReference().withId(domainId).withType("domain")));
    mockedEntity
        .when(() -> Entity.getEntity(Entity.DOMAIN, domainId, "owners", Include.NON_DELETED))
        .thenReturn(new Domain().withOwners(List.of(steward)));
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":false,\"addDomainOwners\":true,\"emptyAssigneeStrategy\":\"wait\"}");
    delegate.execute(execution);
    assertEquals("[\"<#E::user::steward>\"]", capturedVars.get("ApprovalTask_assignees"));
    assertEquals(true, capturedVars.get("hasAssignees"));
  }

  @Test
  void cascadeAssignsServiceOwnersWhenTheAssetHasNone() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::svc_owner>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void cascadeFallsBackToDomainOwnersWhenTheServiceTeamHasNoMembers() {
    givenUnownedTable(
        List.of(new EntityReference().withType(Entity.TEAM).withFullyQualifiedName("empty_team")),
        List.of(user("steward")));
    mockedEntity
        .when(
            () ->
                Entity.getEntity(
                    any(MessageParser.EntityLink.class), eq("users"), any(Include.class)))
        .thenReturn(new Team().withUsers(List.of()));
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::steward>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void cascadeLeavesAnOwnedAssetToItsOwners() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    when(mockEntity.getOwners()).thenReturn(List.of(user("table_owner")));
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::table_owner>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void cascadeIsSkippedWhenOwnerAutoAssignmentIsOff() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    when(execution.getVariable("autoAssignOwners")).thenReturn(false);
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::root>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void withTheAdminStrategyTheServiceAndDomainAreNeverAsked() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    givenAdmins("root");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"emptyAssigneeStrategy\":\"assignAdmins\"}");
    delegate.execute(execution);
    assertEquals("[\"<#E::user::root>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void cascadeLooksPastOwnersWhoAreTheRequester() {
    givenUnownedTable(List.of(user("dana")), List.of(user("steward")));
    when(mockEntity.getOwners()).thenReturn(List.of(user("dana")));
    when(execution.getVariable("global_updatedBy")).thenReturn("dana");
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::steward>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void cascadeOnATypeWithoutDomainsStillAssignsItsOwners() {
    when(execution.getVariable("global_relatedEntity"))
        .thenReturn("<#E::dataContract::orders_contract>");
    when(mockRepository.isSupportsReviewers()).thenReturn(false);
    when(mockEntity.getOwners()).thenReturn(List.of(user("contract_owner")));
    mockedEntity
        .when(
            () ->
                Entity.getEntity(
                    any(MessageParser.EntityLink.class), eq("owners,domains"), any(Include.class)))
        .thenThrow(new IllegalArgumentException("Invalid field name domains"));
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::contract_owner>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void serviceAndDomainOwnersStrategyFallsBackToDomainOwners() {
    givenUnownedTable(List.of(), List.of(user("steward")));
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::steward>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void serviceAndDomainOwnersStrategyFallsBackToAdminsWhenNoOwnerResolves() {
    givenUnownedTable(List.of(), List.of());
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(CASCADE);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::root>\"]", capturedVars.get("ApprovalTask_assignees"));
    assertEquals(true, capturedVars.get("hasAssignees"));
  }

  @Test
  void domainOwnersStrategySkipsTheServiceOwners() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(DOMAIN_OWNERS);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::steward>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void domainOwnersStrategyFallsBackToAdminsWhenTheDomainHasNoOwner() {
    givenUnownedTable(List.of(user("svc_owner")), List.of());
    givenAdmins("root");
    when(assigneesExpr.getValue(execution)).thenReturn(DOMAIN_OWNERS);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::root>\"]", capturedVars.get("ApprovalTask_assignees"));
    assertEquals(true, capturedVars.get("hasAssignees"));
  }

  @Test
  void domainOwnersStrategyLeavesAnOwnedAssetToItsOwners() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    when(mockEntity.getOwners()).thenReturn(List.of(user("table_owner")));
    when(assigneesExpr.getValue(execution)).thenReturn(DOMAIN_OWNERS);
    delegate.execute(execution);
    assertEquals("[\"<#E::user::table_owner>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void aProcessDeployedWithTheRemovedCascadeFlagStillAsksOwners() {
    givenUnownedTable(List.of(user("svc_owner")), List.of(user("steward")));
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"cascadeOwners\":true,\"emptyAssigneeStrategy\":\"assignAdmins\"}");
    delegate.execute(execution);
    assertEquals("[\"<#E::user::svc_owner>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  private static final String CASCADE =
      "{\"addReviewers\":true,\"emptyAssigneeStrategy\":\"serviceAndDomainOwners\"}";

  private static final String DOMAIN_OWNERS =
      "{\"addReviewers\":true,\"emptyAssigneeStrategy\":\"domainOwners\"}";

  @Mock private DelegateExecution execution;
  @Mock private Expression assigneesExpr;
  @Mock private Expression assigneesVarNameExpr;
  @Mock private Expression inputNamespaceMapExpr;
  @Mock private EntityInterface<?> mockEntity;

  @SuppressWarnings("rawtypes")
  @Mock
  private EntityRepository mockRepository;

  private SetApprovalAssigneesImpl delegate;
  private MockedStatic<Entity> mockedEntity;
  private Map<String, Object> capturedVars;

  @BeforeEach
  void setUp() throws Exception {
    delegate = new SetApprovalAssigneesImpl();
    injectField(delegate, "assigneesExpr", assigneesExpr);
    injectField(delegate, "assigneesVarNameExpr", assigneesVarNameExpr);
    injectField(delegate, "inputNamespaceMapExpr", inputNamespaceMapExpr);

    when(inputNamespaceMapExpr.getValue(execution)).thenReturn("{\"relatedEntity\":\"global\"}");
    when(assigneesVarNameExpr.getValue(execution)).thenReturn("ApprovalTask_assignees");
    when(execution.getProcessDefinitionId()).thenReturn("sample:1:1");
    when(execution.getVariable("global_relatedEntity"))
        .thenReturn("<#E::classification::test_classification>");
    when(mockRepository.isSupportsReviewers()).thenReturn(true);
    when(mockEntity.getOwners()).thenReturn(List.of());

    mockedEntity = mockStatic(Entity.class);
    mockedEntity.when(() -> Entity.getEntityRepository(anyString())).thenReturn(mockRepository);
    mockedEntity
        .when(
            () ->
                Entity.getEntity(
                    any(MessageParser.EntityLink.class), anyString(), any(Include.class)))
        .thenReturn(mockEntity);

    capturedVars = new HashMap<>();
    doAnswer(
            inv -> {
              capturedVars.put(inv.getArgument(0), inv.getArgument(1));
              return null;
            })
        .when(execution)
        .setVariable(anyString(), any());
  }

  @AfterEach
  void tearDown() {
    mockedEntity.close();
  }

  /**
   * Regression test for FQN quoting mismatch: a user whose name contains a dot (e.g. "ram.balaji")
   * has their FQN stored as {@code "ram.balaji"} (with literal quotes) in the assignees list, but
   * {@code event.getUserName()} returns the raw unquoted value. Without {@code
   * FullyQualifiedName.quoteName()} the {@code remove()} call never matches and the user still
   * receives the task they triggered.
   */
  @Test
  void testSelfApprovalPrevention_dottedUsername_removedFromAssignees() {
    // Reviewer FQN is quoted because the name contains a dot
    EntityReference dottedUserRef =
        new EntityReference().withType("user").withFullyQualifiedName("\"ram.balaji\"");
    EntityReference otherUserRef =
        new EntityReference().withType("user").withFullyQualifiedName("john");

    when(mockEntity.getReviewers()).thenReturn(List.of(dottedUserRef, otherUserRef));
    // updatedBy arrives unquoted from event.getUserName()
    when(execution.getVariable("global_updatedBy")).thenReturn("ram.balaji");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertFalse(
        assigneesJson.contains("ram.balaji"),
        "Dotted username should have been removed by self-approval prevention");
    assertTrue(assigneesJson.contains("john"), "Other reviewer should remain as assignee");
  }

  /**
   * Regression test for the task-managed workflow (DAR) self-approval leak. {@code
   * TaskWorkflowLifecycleResolver.WorkflowStartVariables} publishes the requester as {@code
   * taskUpdatedBy}, not {@code global_updatedBy}. Reading only the global variant left every Data
   * Access Request assigning the requester to their own approval task (verified against
   * sandbox-beta task {@code 0e013ae4-e4b6-4f3c-bc7c-3f66c120693e}).
   */
  @Test
  void testSelfApprovalPrevention_taskManagedWorkflow_readsTaskUpdatedBy() {
    EntityReference requesterRef =
        new EntityReference().withType("user").withFullyQualifiedName("\"ram.balaji\"");
    EntityReference otherReviewerRef =
        new EntityReference().withType("user").withFullyQualifiedName("john");

    when(mockEntity.getReviewers()).thenReturn(List.of(requesterRef, otherReviewerRef));
    when(execution.getVariable("global_updatedBy")).thenReturn(null);
    when(execution.getVariable("taskUpdatedBy")).thenReturn("ram.balaji");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertFalse(
        assigneesJson.contains("ram.balaji"),
        "DAR requester (task-managed workflow) must be removed via taskUpdatedBy");
    assertTrue(assigneesJson.contains("john"), "Other reviewer should remain as assignee");
  }

  /**
   * Both variables are checked every invocation — no fallback. If task-managed and entity workflow
   * variables ever end up populated in the same execution with different usernames, both users are
   * treated as requester candidates and removed from the assignees list.
   */
  @Test
  void testSelfApprovalPrevention_bothUpdatedByVariablesRemoveRequester() {
    EntityReference taskRequesterRef =
        new EntityReference().withType("user").withFullyQualifiedName("\"ram.balaji\"");
    EntityReference globalRequesterRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    EntityReference otherReviewerRef =
        new EntityReference().withType("user").withFullyQualifiedName("john");

    when(mockEntity.getReviewers())
        .thenReturn(List.of(taskRequesterRef, globalRequesterRef, otherReviewerRef));
    when(execution.getVariable("taskUpdatedBy")).thenReturn("ram.balaji");
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertFalse(assigneesJson.contains("ram.balaji"), "taskUpdatedBy user must be removed");
    assertFalse(
        assigneesJson.contains("<#E::user::alice>"), "global_updatedBy user must be removed");
    assertTrue(assigneesJson.contains("john"), "Other reviewer should remain as assignee");
  }

  @Test
  void requesterIsStillLeftOutAfterSomeoneElseCompletesAStep() {
    EntityReference requester =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    EntityReference firstApprover =
        new EntityReference().withType("user").withFullyQualifiedName("bob");
    when(mockEntity.getReviewers()).thenReturn(List.of(requester, firstApprover));
    when(execution.getVariable("taskUpdatedBy")).thenReturn("alice");
    when(execution.getVariable("taskTransitionedBy")).thenReturn("bob");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    assertEquals("[\"<#E::user::bob>\"]", capturedVars.get("ApprovalTask_assignees"));
  }

  @Test
  void testSelfApprovalPrevention_globalUpdatedByOnly_stillRemoved() {
    EntityReference requesterRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    EntityReference otherReviewerRef =
        new EntityReference().withType("user").withFullyQualifiedName("bob");

    when(mockEntity.getReviewers()).thenReturn(List.of(requesterRef, otherReviewerRef));
    when(execution.getVariable("taskUpdatedBy")).thenReturn(null);
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertFalse(
        assigneesJson.contains("<#E::user::alice>"),
        "Entity workflow requester (global_updatedBy only) must be removed");
    assertTrue(assigneesJson.contains("bob"), "Other reviewer should remain as assignee");
  }

  @Test
  void testSelfApprovalPrevention_simpleUsername_removedFromAssignees() {
    EntityReference simpleUserRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    EntityReference dottedUserRef =
        new EntityReference().withType("user").withFullyQualifiedName("\"ram.balaji\"");

    when(mockEntity.getReviewers()).thenReturn(List.of(simpleUserRef, dottedUserRef));
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertFalse(
        assigneesJson.contains("<#E::user::alice>"),
        "Updater (simple name) should be removed from assignees");
    assertTrue(assigneesJson.contains("ram.balaji"), "Other reviewer should remain as assignee");
  }

  @Test
  void testSelfApprovalPrevention_nullUpdatedBy_allReviewersRetained() {
    EntityReference reviewerRef =
        new EntityReference().withType("user").withFullyQualifiedName("\"ram.balaji\"");

    when(mockEntity.getReviewers()).thenReturn(List.of(reviewerRef));
    when(execution.getVariable("global_updatedBy")).thenReturn(null);
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    assertDoesNotThrow(() -> delegate.execute(execution));

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(
        assigneesJson.contains("ram.balaji"),
        "All reviewers should be retained when updatedBy is null");
  }

  @Test
  void testSelfApprovalPrevention_workflowManagedTaskRemovesCreatorAndLeavesTaskUnassigned() {
    EntityReference creatorRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");

    when(mockEntity.getReviewers()).thenReturn(List.of(creatorRef));
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(execution.getVariable("taskWorkflowManaged")).thenReturn(true);
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertFalse(
        assigneesJson.contains("<#E::user::alice>"),
        "Workflow-managed approvals should not assign the creator as approver");
    assertEquals("[]", assigneesJson);
    assertTrue((Boolean) capturedVars.get("hasAssignees"));
  }

  @Test
  void testSelfApprovalPrevention_eventDrivenSoleRequester_neverAssignedAndAutoApproved() {
    // Event-driven approval whose only reviewer is the requester: the requester is never their own
    // approver (as filer they could not resolve it), so under "none" the node approves.
    EntityReference creatorRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");

    when(mockEntity.getReviewers()).thenReturn(List.of(creatorRef));
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    assertEquals("[]", capturedVars.get("ApprovalTask_assignees"));
    assertFalse((Boolean) capturedVars.get("hasAssignees"));
  }

  @Test
  void testSecondApprovalStepOfEntityWorkflow_withNoApproverStillApproves() {
    // An earlier step's CreateTask leaves taskEntityId at process scope. That does not make this
    // entity-workflow step a task workflow's: with nobody to ask under "none", it approves.
    when(mockEntity.getReviewers()).thenReturn(List.of());
    UUID firstStepTaskId = UUID.randomUUID();
    UUID entityWorkflowId = UUID.randomUUID();
    TaskRepository tasks = mock(TaskRepository.class);
    when(tasks.get(isNull(), eq(firstStepTaskId), any()))
        .thenReturn(new Task().withId(firstStepTaskId).withWorkflowDefinitionId(entityWorkflowId));
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.TASK)).thenReturn(tasks);
    mockedEntity
        .when(
            () ->
                Entity.getEntity(
                    Entity.WORKFLOW_DEFINITION, entityWorkflowId, "nodes", Include.ALL))
        .thenReturn(new WorkflowDefinition().withTrigger(new EventBasedEntityTriggerDefinition()));
    when(execution.getVariable("taskEntityId")).thenReturn(firstStepTaskId.toString());
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    assertEquals("[]", capturedVars.get("ApprovalTask_assignees"));
    assertFalse((Boolean) capturedVars.get("hasAssignees"));
  }

  @Test
  void testSelfApprovalPrevention_eventDrivenSoleRequester_routedToOtherAdmins() {
    EntityReference creatorRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    when(mockEntity.getReviewers()).thenReturn(List.of(creatorRef));
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    givenAdmins("alice", "platform_admin");
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertTrue(assigneesJson.contains("platform_admin"), assigneesJson);
    assertFalse(assigneesJson.contains("<#E::user::alice>"), assigneesJson);
    assertTrue((Boolean) capturedVars.get("hasAssignees"));
  }

  @Test
  void testChangeRequestSoleRequester_routedToAdminsWithAssignAdminsStrategy() {
    EntityReference creatorRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    when(mockEntity.getReviewers()).thenReturn(List.of(creatorRef));
    givenChangeRequestBy("alice");
    givenAdmins("alice", "platform_admin");
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(assigneesJson.contains("platform_admin"), "admins review the change request");
    assertFalse(assigneesJson.contains("<#E::user::alice>"), "never assigned to its requester");
  }

  @Test
  void testChangeRequestSoleRequester_leftUnassignedWithoutStrategy() {
    EntityReference creatorRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    when(mockEntity.getReviewers()).thenReturn(List.of(creatorRef));
    givenChangeRequestBy("alice");
    givenAdmins("alice", "platform_admin");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    assertEquals(
        "[]",
        capturedVars.get("ApprovalTask_assignees"),
        "with no strategy, no one but the requester is eligible and the change approves itself");
  }

  @Test
  void testChangeRequestWithNoReviewersOrOwners_leftUnassignedWithoutStrategy() {
    when(mockEntity.getReviewers()).thenReturn(List.of());
    givenChangeRequestBy("alice");
    givenAdmins("platform_admin");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    assertEquals(
        "[]",
        capturedVars.get("ApprovalTask_assignees"),
        "admins are added only when the node asks for them");
  }

  @Test
  void testChangeRequestWhoseOnlyAdminIsTheRequester_staysUnassigned() {
    EntityReference creatorRef =
        new EntityReference().withType("user").withFullyQualifiedName("alice");
    when(mockEntity.getReviewers()).thenReturn(List.of(creatorRef));
    givenChangeRequestBy("alice");
    givenAdmins("alice");
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    delegate.execute(execution);

    assertEquals(
        "[]",
        capturedVars.get("ApprovalTask_assignees"),
        "self-approval is never possible, even through the admin fallback");
  }

  @Test
  void testChangeRequestWithReviewers_doesNotAddAdmins() {
    when(mockEntity.getReviewers())
        .thenReturn(List.of(new EntityReference().withType("user").withFullyQualifiedName("bob")));
    givenChangeRequestBy("alice");
    givenAdmins("platform_admin");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertTrue(assigneesJson.contains("bob"));
    assertFalse(assigneesJson.contains("platform_admin"), "admins are only a fallback");
  }

  private void givenChangeRequestBy(String requester) {
    when(execution.getVariable("global_updatedBy")).thenReturn(requester);
    when(execution.getVariable("global_changeRequestId")).thenReturn(UUID.randomUUID().toString());
    when(execution.getVariable("global_changeRequestRevision")).thenReturn(1);
  }

  private static EntityReference user(String name) {
    return new EntityReference().withType(Entity.USER).withFullyQualifiedName(name);
  }

  private void givenUnownedTable(
      List<EntityReference> serviceOwners, List<EntityReference> domainOwners) {
    EntityReference service =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SERVICE);
    UUID domainId = UUID.randomUUID();
    when(execution.getVariable("global_relatedEntity"))
        .thenReturn("<#E::table::svc.db.sch.orders>");
    when(mockRepository.isSupportsReviewers()).thenReturn(false);
    when(mockRepository.isSupportsDomains()).thenReturn(true);
    when(mockEntity.getService()).thenReturn(service);
    when(mockEntity.getDomains())
        .thenReturn(List.of(new EntityReference().withId(domainId).withType(Entity.DOMAIN)));
    mockedEntity
        .when(() -> Entity.getEntity(service, "owners", Include.ALL))
        .thenReturn(new DatabaseService().withOwners(serviceOwners));
    mockedEntity
        .when(() -> Entity.getEntity(Entity.DOMAIN, domainId, "owners", Include.NON_DELETED))
        .thenReturn(new Domain().withOwners(domainOwners));
  }

  private void givenAdmins(String... names) {
    UserRepository mockUserRepository = mock(UserRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(mockUserRepository);
    List<User> admins = new ArrayList<>();
    for (String name : names) {
      admins.add(new User().withName(name).withFullyQualifiedName(name));
    }
    @SuppressWarnings("unchecked")
    ResultList<User> page = mock(ResultList.class);
    when(page.getData()).thenReturn(admins);
    when(page.getPaging()).thenReturn(new Paging());
    when(mockUserRepository.listAfter(isNull(), any(), any(), anyInt(), isNull())).thenReturn(page);
  }

  @Test
  void testTagReviewerResolutionLoadsClassificationForInheritedReviewers() {
    when(execution.getVariable("global_relatedEntity")).thenReturn("<#E::tag::PII.Sensitive>");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    EntityReference classificationRef =
        new EntityReference()
            .withType(Entity.CLASSIFICATION)
            .withFullyQualifiedName("test_classification");
    Tag tag =
        new Tag()
            .withClassification(classificationRef)
            .withReviewers(List.of())
            .withOwners(List.of());
    Classification classification =
        new Classification()
            .withReviewers(
                List.of(
                    new EntityReference()
                        .withType(Entity.USER)
                        .withFullyQualifiedName("classificationReviewer")));

    mockedEntity
        .when(
            () ->
                Entity.getEntity(
                    any(MessageParser.EntityLink.class),
                    org.mockito.ArgumentMatchers.eq("reviewers,owners,classification"),
                    any(Include.class)))
        .thenReturn(tag);
    mockedEntity
        .when(() -> Entity.getEntity(classificationRef, "reviewers", Include.NON_DELETED))
        .thenReturn(classification);

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(
        assigneesJson.contains("classificationReviewer"),
        "Classification reviewers should be used when tags inherit reviewers");
  }

  @Test
  void testGlossaryTermReviewerResolutionFallsBackToGlossaryReviewers() {
    when(execution.getVariable("global_relatedEntity"))
        .thenReturn("<#E::glossaryTerm::sample_glossary.sample_term>");
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    EntityReference glossaryRef =
        new EntityReference().withType(Entity.GLOSSARY).withFullyQualifiedName("sample_glossary");
    GlossaryTerm glossaryTerm =
        new GlossaryTerm().withGlossary(glossaryRef).withReviewers(List.of()).withOwners(List.of());
    Glossary glossary =
        new Glossary()
            .withReviewers(
                List.of(
                    new EntityReference()
                        .withType(Entity.USER)
                        .withFullyQualifiedName("reviewer1")));

    mockedEntity
        .when(
            () ->
                Entity.getEntity(
                    any(MessageParser.EntityLink.class),
                    org.mockito.ArgumentMatchers.eq("reviewers,owners,parent,glossary"),
                    any(Include.class)))
        .thenReturn(glossaryTerm);
    mockedEntity
        .when(() -> Entity.getEntity(glossaryRef, "reviewers", Include.NON_DELETED))
        .thenReturn(glossary);

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(
        assigneesJson.contains("reviewer1"),
        "Glossary reviewers should be used when glossary terms inherit reviewers");
  }

  /**
   * The reason the repository-level reviewer→task-assignee sync was removed (#31692): an approval
   * task's assignees are chosen by the userApprovalTask rule, not by the entity's reviewers. When
   * the rule is owners-only, the entity's reviewers must NOT leak into the task's assignees — the
   * exact case the removed sync would have corrupted.
   */
  @Test
  void testOwnersOnlyRule_ignoresReviewers() {
    when(mockEntity.getOwners())
        .thenReturn(
            List.of(new EntityReference().withType("user").withFullyQualifiedName("ownerUser")));
    when(mockEntity.getReviewers())
        .thenReturn(
            List.of(new EntityReference().withType("user").withFullyQualifiedName("reviewerUser")));
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":false,\"addOwners\":true,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(
        assigneesJson.contains("ownerUser"),
        "Owner must be assigned when the userApprovalTask rule adds owners");
    assertFalse(
        assigneesJson.contains("reviewerUser"),
        "Reviewers must not be assigned to an owners-only approval task");
  }

  /**
   * A userApprovalTask configured with an explicit user list assigns exactly those users; the
   * entity's reviewers have no bearing on the task's assignees.
   */
  @Test
  void testExplicitUsersRule_ignoresReviewers() {
    when(mockEntity.getReviewers())
        .thenReturn(
            List.of(new EntityReference().withType("user").withFullyQualifiedName("reviewerUser")));
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":false,\"addOwners\":false,\"users\":[\"fixedUser\"],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(assigneesJson.contains("fixedUser"), "Explicit user must be assigned");
    assertFalse(
        assigneesJson.contains("reviewerUser"),
        "Reviewers must not leak into a task with an explicit user list");
  }

  @Test
  void testAdminFallbackAssignsAdminsWhenNoReviewersOrOwnersAndStrategyAssignAdmins() {
    when(mockEntity.getReviewers()).thenReturn(List.of());
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    UserRepository mockUserRepository = mock(UserRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(mockUserRepository);
    User adminUser = new User().withName("platform_admin").withFullyQualifiedName("platform_admin");
    @SuppressWarnings("unchecked")
    ResultList<User> page = mock(ResultList.class);
    when(page.getData()).thenReturn(List.of(adminUser));
    when(page.getPaging()).thenReturn(new Paging());
    when(mockUserRepository.listAfter(isNull(), any(), any(), anyInt(), isNull())).thenReturn(page);

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(
        assigneesJson.contains("platform_admin"),
        "Admin fallback must assign platform admins when no reviewers/owners resolve and the flag is enabled");
  }

  @Test
  void testAdminFallbackSkippedWhenReviewersPresent() {
    when(mockEntity.getReviewers())
        .thenReturn(List.of(new EntityReference().withType("user").withFullyQualifiedName("bob")));
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(assigneesJson.contains("bob"), "Reviewer should be assigned");
    assertFalse(
        assigneesJson.contains("platform_admin"),
        "Admin fallback must not trigger when reviewers are present");
  }

  @Test
  void testAdminFallbackSkippedWhenStrategyNone() {
    when(mockEntity.getReviewers()).thenReturn(List.of());
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[]}");

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertEquals("[]", assigneesJson, "Without the flag, an empty resolution stays unassigned");
    assertFalse(
        (Boolean) capturedVars.get("hasAssignees"), "Legacy automatic approval remains unchanged");
  }

  @Test
  void testAdminFallbackWithNoEligibleAdminsKeepsAnOpenTaskForEntityWorkflows() {
    when(mockEntity.getReviewers()).thenReturn(List.of());
    when(assigneesExpr.getValue(execution))
        .thenReturn("{\"addReviewers\":true,\"emptyAssigneeStrategy\":\"assignAdmins\"}");
    UserRepository users = mock(UserRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(users);
    @SuppressWarnings("unchecked")
    ResultList<User> page = mock(ResultList.class);
    when(page.getData()).thenReturn(List.of());
    when(page.getPaging()).thenReturn(new Paging());
    when(users.listAfter(isNull(), any(), any(), anyInt(), isNull())).thenReturn(page);

    delegate.execute(execution);

    assertEquals("[]", capturedVars.get("ApprovalTask_assignees"));
    assertTrue(
        (Boolean) capturedVars.get("hasAssignees"),
        "An explicit approval requirement must not auto-approve");
  }

  @Test
  void testAdminFallbackWhenSoleAssigneeIsRequesterAndStrategyAssignAdmins() {
    when(mockEntity.getReviewers())
        .thenReturn(
            List.of(new EntityReference().withType("user").withFullyQualifiedName("alice")));
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(execution.getVariable("taskWorkflowManaged")).thenReturn(true);
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    UserRepository mockUserRepository = mock(UserRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(mockUserRepository);
    User adminUser = new User().withName("platform_admin").withFullyQualifiedName("platform_admin");
    @SuppressWarnings("unchecked")
    ResultList<User> page = mock(ResultList.class);
    when(page.getData()).thenReturn(List.of(adminUser));
    when(page.getPaging()).thenReturn(new Paging());
    when(mockUserRepository.listAfter(isNull(), any(), any(), anyInt(), isNull())).thenReturn(page);

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(
        assigneesJson.contains("platform_admin"),
        "When the only assignee was the requester, admins must be assigned after self-approval removal");
    assertFalse(
        assigneesJson.contains("<#E::user::alice>"),
        "Requester must not be assigned to their own task");
  }

  @Test
  void testAdminFallbackExcludesRequesterEvenWhenRequesterIsAdmin() {
    when(mockEntity.getReviewers()).thenReturn(List.of());
    when(execution.getVariable("global_updatedBy")).thenReturn("alice");
    when(execution.getVariable("taskWorkflowManaged")).thenReturn(true);
    when(assigneesExpr.getValue(execution))
        .thenReturn(
            "{\"addReviewers\":true,\"addOwners\":false,\"users\":[],\"teams\":[],\"emptyAssigneeStrategy\":\"assignAdmins\"}");

    UserRepository mockUserRepository = mock(UserRepository.class);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(mockUserRepository);
    User requesterAdmin = new User().withName("alice").withFullyQualifiedName("alice");
    User otherAdmin =
        new User().withName("platform_admin").withFullyQualifiedName("platform_admin");
    @SuppressWarnings("unchecked")
    ResultList<User> page = mock(ResultList.class);
    when(page.getData()).thenReturn(List.of(requesterAdmin, otherAdmin));
    when(page.getPaging()).thenReturn(new Paging());
    when(mockUserRepository.listAfter(isNull(), any(), any(), anyInt(), isNull())).thenReturn(page);

    delegate.execute(execution);

    String assigneesJson = (String) capturedVars.get("ApprovalTask_assignees");
    assertNotNull(assigneesJson);
    assertTrue(assigneesJson.contains("platform_admin"), "Other admins must be assigned");
    assertFalse(
        assigneesJson.contains("<#E::user::alice>"),
        "Requester who is also an admin must be excluded so self-approval can never happen");
  }

  private static void injectField(Object target, String fieldName, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }
}
