package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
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
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config.ApprovalMode;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.security.AuthorizationException;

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
}
