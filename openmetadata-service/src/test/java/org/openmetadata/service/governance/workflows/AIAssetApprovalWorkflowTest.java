package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config.ApprovalMode;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class AIAssetApprovalWorkflowTest {
  @Test
  void seededOwnerAcceptsReviewRequestButCannotHideAnotherOwner() {
    final StageOwnership owners = mock(StageOwnership.class, CALLS_REAL_METHODS);
    final AISkill skill =
        new AISkill()
            .withFullyQualifiedName("documentation")
            .withReviewers(
                List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    when(owners.owningStageOf(Entity.AI_SKILL, skill))
        .thenReturn(List.of(AIAssetApprovalWorkflow.NAME))
        .thenReturn(List.of(AIAssetApprovalWorkflow.NAME, "SecurityReview"));

    assertDoesNotThrow(
        () -> AIAssetApprovalWorkflow.validateSubmission(Entity.AI_SKILL, skill, owners));
    final AuthorizationException error =
        assertThrows(
            AuthorizationException.class,
            () -> AIAssetApprovalWorkflow.validateSubmission(Entity.AI_SKILL, skill, owners));
    assertTrue(error.getMessage().contains("SecurityReview"));
  }

  @Test
  void onlyAnInReviewRequestWithAssignedReviewersCanEnterTheSeededWorkflow() {
    final AISkill skill = new AISkill().withEntityStatus(EntityStatus.IN_REVIEW);
    assertNull(AIAssetApprovalWorkflow.permittedStageOwner(Entity.AI_SKILL, skill));
    skill.setReviewers(
        List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    assertEquals(
        AIAssetApprovalWorkflow.NAME,
        AIAssetApprovalWorkflow.permittedStageOwner(Entity.AI_SKILL, skill));
    skill.setEntityStatus(EntityStatus.APPROVED);
    assertNull(AIAssetApprovalWorkflow.permittedStageOwner(Entity.AI_SKILL, skill));
  }

  @Test
  void updateMustMatchTheWorkflowTrigger() throws IOException {
    final WorkflowDefinition workflow;
    try (InputStream seed =
        getClass()
            .getResourceAsStream("/json/data/governance/workflows/AIAssetApprovalWorkflow.json")) {
      workflow =
          JsonUtils.readValue(
              new String(seed.readAllBytes(), StandardCharsets.UTF_8), WorkflowDefinition.class);
    }
    final AISkill skill = new AISkill().withEntityStatus(EntityStatus.IN_REVIEW);
    final Set<String> fields = Set.of(Entity.FIELD_ENTITY_STATUS);
    assertTrue(AIAssetApprovalWorkflow.acceptsUpdate(workflow, Entity.AI_SKILL, skill, fields));
    final var config = ((EventBasedEntityTriggerDefinition) workflow.getTrigger()).getConfig();
    config.setApprovalMode(ApprovalMode.ENFORCE);
    assertFalse(AIAssetApprovalWorkflow.acceptsUpdate(workflow, Entity.AI_SKILL, skill, fields));
    config.setApprovalMode(ApprovalMode.DEFAULT);
    skill.setImpersonatedBy(WorkflowEventConsumer.GOVERNANCE_BOT);
    assertFalse(AIAssetApprovalWorkflow.acceptsUpdate(workflow, Entity.AI_SKILL, skill, fields));
    skill.setImpersonatedBy(null);
    config.setExclude(List.of(Entity.FIELD_ENTITY_STATUS));
    assertFalse(AIAssetApprovalWorkflow.acceptsUpdate(workflow, Entity.AI_SKILL, skill, fields));
    config.setExclude(List.of());
    config.setEvents(Set.of(Event.CREATED));
    assertFalse(AIAssetApprovalWorkflow.acceptsUpdate(workflow, Entity.AI_SKILL, skill, fields));
  }

  @Test
  void queuedDraftEventCannotStartTheRegistryReviewAfterTheAssetIsSubmitted() {
    final Map<String, Object> signal = new HashMap<>();
    final DelegateExecution execution = mock(DelegateExecution.class);
    when(execution.getVariable(anyString())).thenAnswer(call -> signal.get(call.getArgument(0)));
    final var variables = new WorkflowVariableHandler(execution);
    final var asset = new AIApplication().withEntityStatus(EntityStatus.DRAFT);
    final var event = new ChangeEvent().withEntityType(Entity.AI_APPLICATION).withEntity(asset);
    assertTrue(
        AIAssetApprovalWorkflow.acceptsEvent(
            AIAssetApprovalWorkflow.NAME, Entity.AI_APPLICATION, variables));
    AIAssetApprovalWorkflow.recordEventStatus(event, signal);
    asset.setEntityStatus(EntityStatus.IN_REVIEW);
    assertFalse(
        AIAssetApprovalWorkflow.acceptsEvent(
            AIAssetApprovalWorkflow.NAME, Entity.AI_APPLICATION, variables));
    assertTrue(
        AIAssetApprovalWorkflow.acceptsEvent("OtherWorkflow", Entity.AI_APPLICATION, variables));
    AIAssetApprovalWorkflow.recordEventStatus(
        event.withEntity(Map.of("name", "discovered")), signal);
    assertFalse(
        AIAssetApprovalWorkflow.acceptsEvent(
            AIAssetApprovalWorkflow.NAME, Entity.AI_APPLICATION, variables));
    AIAssetApprovalWorkflow.recordEventStatus(
        event.withEntity(JsonUtils.pojoToJson(asset)), signal);
    assertTrue(
        AIAssetApprovalWorkflow.acceptsEvent(
            AIAssetApprovalWorkflow.NAME, Entity.AI_APPLICATION, variables));
  }

  @Test
  void aHeldEditOfASkillKeepsItsChangeRequestApprovalPolicy() {
    final var execution = mock(DelegateExecution.class);
    when(execution.getProcessDefinitionId())
        .thenReturn(AIAssetApprovalWorkflow.NAME + ":1:definition");
    assertTrue(AIAssetApprovalWorkflow.requiresSkillReview(execution, Entity.AI_SKILL));
    when(execution.getVariable("global_changeRequestId")).thenReturn(UUID.randomUUID().toString());
    when(execution.getVariable("global_changeRequestRevision")).thenReturn(1);
    assertFalse(AIAssetApprovalWorkflow.requiresSkillReview(execution, Entity.AI_SKILL));
  }

  @Test
  void requiresAssignedReviewer() {
    assertThrows(
        BadRequestException.class,
        () ->
            AIAssetApprovalWorkflow.validateSubmission(
                Entity.AI_SKILL, new AISkill(), mock(StageOwnership.class)));
  }

  @Test
  void anAssignedHumanReviewerRecordsTheSkillDecisionForASoftDeletedRegistryWorkflow() {
    // The registry definition is soft-deleted, so only an Include.ALL lookup returns it; an
    // Include.NON_DELETED lookup returns null (the default for an unstubbed static call), mirroring
    // a soft-deleted row. The fix must look the definition up with Include.ALL so the
    // assigned-human
    // gate runs and reviewedSkill is recorded.
    final UUID definitionId = UUID.randomUUID();
    final UUID skillId = UUID.randomUUID();
    final EntityReference reviewer =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("reviewer");
    final Task task = skillReviewTask(skillId, definitionId, List.of(reviewer));
    final WorkflowDefinition registry =
        new WorkflowDefinition().withId(definitionId).withName(AIAssetApprovalWorkflow.NAME);
    final Map<String, Object> variables = new HashMap<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<SubjectContext> subjects = mockStatic(SubjectContext.class)) {
      entities
          .when(
              () ->
                  Entity.findByNameOrNull(
                      eq(Entity.WORKFLOW_DEFINITION),
                      eq(AIAssetApprovalWorkflow.NAME),
                      eq(Include.ALL)))
          .thenReturn(registry);
      subjects
          .when(() -> SubjectContext.getSubjectContext("reviewer"))
          .thenReturn(new SubjectContext(new User().withName("reviewer"), null));
      AIAssetApprovalWorkflow.recordSkillReview(task, "reviewer", variables);
    }
    assertEquals(skillId.toString(), variables.get(AIAssetApprovalWorkflow.REVIEWED_SKILL));
  }

  @Test
  void anAssignedBotCannotDecideASkillReviewForASoftDeletedRegistryWorkflow() {
    // After the registry workflow is soft-deleted the dedicated "only an assigned human may decide"
    // gate must still fire for a bot that is among the assignees; the Include.ALL lookup keeps the
    // gate active rather than silently no-oping.
    final UUID definitionId = UUID.randomUUID();
    final UUID skillId = UUID.randomUUID();
    final EntityReference botAssignee =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.USER)
            .withName("ingestion-bot");
    final Task task = skillReviewTask(skillId, definitionId, List.of(botAssignee));
    final WorkflowDefinition registry =
        new WorkflowDefinition().withId(definitionId).withName(AIAssetApprovalWorkflow.NAME);
    final Map<String, Object> variables = new HashMap<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<SubjectContext> subjects = mockStatic(SubjectContext.class)) {
      entities
          .when(
              () ->
                  Entity.findByNameOrNull(
                      eq(Entity.WORKFLOW_DEFINITION),
                      eq(AIAssetApprovalWorkflow.NAME),
                      eq(Include.ALL)))
          .thenReturn(registry);
      subjects
          .when(() -> SubjectContext.getSubjectContext("ingestion-bot"))
          .thenReturn(
              new SubjectContext(new User().withName("ingestion-bot").withIsBot(true), null));
      final AuthorizationException error =
          assertThrows(
              AuthorizationException.class,
              () -> AIAssetApprovalWorkflow.recordSkillReview(task, "ingestion-bot", variables));
      assertTrue(error.getMessage().contains("assigned human reviewer"));
    }
    assertFalse(variables.containsKey(AIAssetApprovalWorkflow.REVIEWED_SKILL));
  }

  @Test
  void aNonAssigneeHumanCannotDecideASkillReviewEvenForALiveRegistryWorkflow() {
    final UUID definitionId = UUID.randomUUID();
    final UUID skillId = UUID.randomUUID();
    final EntityReference reviewer =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("reviewer");
    final Task task = skillReviewTask(skillId, definitionId, List.of(reviewer));
    final WorkflowDefinition registry =
        new WorkflowDefinition().withId(definitionId).withName(AIAssetApprovalWorkflow.NAME);
    final Map<String, Object> variables = new HashMap<>();
    try (MockedStatic<Entity> entities = mockStatic(Entity.class);
        MockedStatic<SubjectContext> subjects = mockStatic(SubjectContext.class)) {
      entities
          .when(() -> Entity.findByNameOrNull(any(), anyString(), any(Include.class)))
          .thenReturn(registry);
      subjects
          .when(() -> SubjectContext.getSubjectContext(anyString()))
          .thenAnswer(
              invocation ->
                  new SubjectContext(new User().withName(invocation.getArgument(0)), null));
      final AuthorizationException error =
          assertThrows(
              AuthorizationException.class,
              () -> AIAssetApprovalWorkflow.recordSkillReview(task, "outsider", variables));
      assertTrue(error.getMessage().contains("assigned human reviewer"));
    }
    assertFalse(variables.containsKey(AIAssetApprovalWorkflow.REVIEWED_SKILL));
  }

  private static Task skillReviewTask(
      UUID skillId, UUID definitionId, List<EntityReference> assignees) {
    return new Task()
        .withId(UUID.randomUUID())
        .withType(TaskEntityType.RequestApproval)
        .withAssignees(assignees)
        .withWorkflowDefinitionId(definitionId)
        .withAbout(
            new EntityReference().withId(skillId).withType(Entity.AI_SKILL).withName("skill"));
  }
}
