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
package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.governance.EntityStatusAdapter;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.governance.approval.MutationPlanner;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContextFactory;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.ReviewedRange;
import org.openmetadata.service.governance.workflows.util.ApprovalCycleHistory;
import org.openmetadata.service.governance.workflows.util.ApprovedBaseline;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.util.EntityETag;

@Slf4j
public class RollbackEntityImpl implements JavaDelegate {
  private static final String GOVERNANCE_BOT = "governance-bot";
  private static final String ROLLBACK_ACTION_VARIABLE = "rollbackAction";
  private static final String ROLLBACK_FROM_VERSION_VARIABLE = "rollbackFromVersion";
  private static final String ROLLBACK_TO_VERSION_VARIABLE = "rollbackToVersion";
  private static final String ROLLBACK_ENTITY_ID_VARIABLE = "rollbackEntityId";
  private static final String ROLLBACK_ENTITY_TYPE_VARIABLE = "rollbackEntityType";
  private static final String ROLLBACK_ACTION = "rollback";
  private static final String REJECT_ACTION = "reject";

  private Expression inputNamespaceMapExpr;
  private Expression batchExecutionExpr;

  @Deprecated
  @SuppressWarnings("unused")
  private Expression rollbackToStatus;

  @Override
  public void execute(DelegateExecution execution) {
    // This step writes the related entity: later steps read what it wrote.
    WorkflowReadContextFactory.forget(execution);
    WorkflowVariableHandler variableHandler = new WorkflowVariableHandler(execution);
    InputNamespaces namespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
    String updatedBy = updatedBy(variableHandler, namespaces);
    BatchEntities.applyAction(
        new BatchEntities.NodeExecution(batchExecutionExpr, execution, variableHandler, namespaces),
        entityLink -> rejectEntity(entityLink, updatedBy),
        () -> rejectRelatedEntity(execution));
  }

  private void rejectEntity(String entityLinkValue, String updatedBy) {
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkValue);
    EntityInterface<?> entity = Entity.getEntity(entityLink, "", Include.ALL);
    applyRejection(Entity.getEntityRepository(entityLink.getEntityType()), entity, updatedBy);
  }

  private void rejectRelatedEntity(DelegateExecution execution) {
    try {
      RollbackContext context = createContext(execution);
      RejectionOutcome outcome =
          applyRejection(execution, context, reviewedRange(execution, context.currentEntity()));
      setOutcomeVariables(execution, context, outcome);
    } catch (RuntimeException exception) {
      LOG.error("[RollbackEntity] Entity rejection failed", exception);
      throw new IllegalStateException(
          "Failed to reject entity through rollback workflow", exception);
    }
  }

  private Optional<ReviewedRange> reviewedRange(
      DelegateExecution execution, EntityInterface<?> entity) {
    WorkflowVariableHandler variables = new WorkflowVariableHandler(execution);
    InputNamespaces namespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
    return ApprovalCycle.reviewedRange(
            variables, namespaces.namespaceFor(UPDATED_BY_VARIABLE), entity.getId())
        .or(() -> legacyReviewedRange(execution, variables, entity));
  }

  private Optional<ReviewedRange> legacyReviewedRange(
      DelegateExecution execution, WorkflowVariableHandler variables, EntityInterface<?> entity) {
    Object triggering =
        variables.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE);
    Object taskId = execution.getVariable("taskEntityId");
    Optional<ReviewedRange> range = Optional.empty();
    if (triggering instanceof Number version
        && taskId instanceof String id
        && ChangeRequestRun.from(variables).isEmpty()
        && isPriorApprovalTask(id, entity.getId())) {
      double base = TriggeringChange.baseVersion(entity, version).orElseThrow();
      range = Optional.of(new ReviewedRange(entity.getId(), base, version.doubleValue(), null));
    }
    return range;
  }

  private boolean isPriorApprovalTask(String taskId, UUID entityId) {
    TaskRepository repository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    Task task = repository.hydrateStoredTask(repository.findCommittedTask(UUID.fromString(taskId)));
    return task != null
        && task.getAbout() != null
        && entityId.equals(task.getAbout().getId())
        && (task.getType() == TaskEntityType.GlossaryApproval
            || task.getType() == TaskEntityType.RequestApproval)
        && (task.getPayload() == null
            || !JsonUtils.valueToTree(task.getPayload()).has("lifecycleMove"));
  }

  private RejectionOutcome applyRejection(
      DelegateExecution execution, RollbackContext context, Optional<ReviewedRange> range) {
    return range
        .map(review -> rejectReviewedChanges(execution, context, review))
        .orElseGet(
            () ->
                applyRejection(context.repository(), context.currentEntity(), context.updatedBy()));
  }

  private RejectionOutcome rejectReviewedChanges(
      DelegateExecution execution, RollbackContext context, ReviewedRange range) {
    EntityInterface<?> current =
        ApprovalCycleHistory.currentVersion(context.repository(), context.currentEntity().getId());
    ApprovalCycleHistory history =
        ApprovalCycleHistory.forWorkflow(
            context.entityType(),
            WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()),
            new WorkflowVariableHandler(execution));
    ObjectNode restored = history.undoReviewedChanges(current, range);
    String status =
        history.priorDecision(current, range.base()).orElse(EntityStatus.REJECTED.value());
    restored.put(Entity.FIELD_ENTITY_STATUS, status);
    patchReviewedChanges(context, current, restored);
    return range.base() > 0
        ? RejectionOutcome.rolledBack(current.getVersion(), range.base())
        : RejectionOutcome.rejected(current.getVersion());
  }

  private void patchReviewedChanges(
      RollbackContext context, EntityInterface<?> current, ObjectNode restored) {
    EntityRepository<?> repository = context.repository();
    EntityInterface<?> patchBase =
        repository.get(
            null, current.getId(), repository.getPatchFields(), Include.NON_DELETED, false);
    if (!Objects.equals(current.getVersion(), patchBase.getVersion())
        || !Objects.equals(current.getUpdatedAt(), patchBase.getUpdatedAt())) {
      throw new PreconditionFailedException("The entity changed while preparing approval rollback");
    }
    ObjectNode original = (ObjectNode) JsonUtils.valueToTree(patchBase);
    JsonPatch patch =
        JsonUtils.getJsonPatch(
            original.toString(),
            MutationPlanner.threeWay(JsonUtils.valueToTree(current), restored, original)
                .toString());
    repository.patch(
        null,
        current.getId(),
        ChangeActor.system(context.updatedBy(), GOVERNANCE_BOT),
        patch,
        null,
        EntityETag.generateETag(patchBase));
  }

  RejectionOutcome applyRejection(
      EntityRepository<?> repository, EntityInterface<?> currentEntity, String updatedBy) {
    Optional<ApprovedVersion> approvedVersion =
        findMostRecentApprovedVersion(currentEntity, repository);
    RejectionOutcome outcome;
    if (approvedVersion.isPresent()) {
      ApprovedVersion approved = approvedVersion.get();
      restoreToApprovedVersion(repository, currentEntity, approved.entity(), updatedBy);
      outcome = RejectionOutcome.rolledBack(currentEntity.getVersion(), approved.version());
    } else {
      rejectCurrentVersion(repository, currentEntity, updatedBy);
      outcome = RejectionOutcome.rejected(currentEntity.getVersion());
    }
    return outcome;
  }

  Optional<ApprovedVersion> findMostRecentApprovedVersion(
      EntityInterface<?> currentEntity, EntityRepository<?> repository) {
    List<Double> earlierVersions = earlierVersions(currentEntity, repository);
    Optional<ApprovedVersion> approvedVersion = Optional.empty();
    for (Double version : earlierVersions) {
      EntityInterface<?> versionEntity =
          repository.getVersion(currentEntity.getId(), version.toString());
      if (ApprovedBaseline.isApprovedBaseline(versionEntity)) {
        approvedVersion = Optional.of(new ApprovedVersion(version, versionEntity));
        break;
      }
    }
    return approvedVersion;
  }

  private RollbackContext createContext(DelegateExecution execution) {
    WorkflowVariableHandler variableHandler = new WorkflowVariableHandler(execution);
    InputNamespaces namespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
    MessageParser.EntityLink entityLink = relatedEntityLink(variableHandler, namespaces);
    EntityInterface<?> entity = variableHandler.getRelatedEntity(entityLink, "", Include.ALL);
    String updatedBy = updatedBy(variableHandler, namespaces);
    String entityType = entityLink.getEntityType();
    EntityRepository<?> repository = Entity.getEntityRepository(entityType);
    return new RollbackContext(entity, repository, entityType, updatedBy);
  }

  private MessageParser.EntityLink relatedEntityLink(
      WorkflowVariableHandler variableHandler, InputNamespaces namespaces) {
    String namespace = namespaces.namespaceFor(RELATED_ENTITY_VARIABLE);
    String value =
        (String) variableHandler.getNamespacedVariable(namespace, RELATED_ENTITY_VARIABLE);
    return MessageParser.EntityLink.parse(value);
  }

  private String updatedBy(WorkflowVariableHandler variableHandler, InputNamespaces namespaces) {
    String namespace = namespaces.namespaceFor(UPDATED_BY_VARIABLE);
    String user = (String) variableHandler.getNamespacedVariable(namespace, UPDATED_BY_VARIABLE);
    return nullOrEmpty(user) ? GOVERNANCE_BOT : user;
  }

  private List<Double> earlierVersions(
      EntityInterface<?> currentEntity, EntityRepository<?> repository) {
    EntityHistory history = repository.listVersions(currentEntity.getId());
    List<Double> versions = new ArrayList<>();
    for (Object serializedVersion : history.getVersions()) {
      parsedVersion(serializedVersion, currentEntity)
          .filter(version -> version < currentEntity.getVersion())
          .ifPresent(versions::add);
    }
    versions.sort(Comparator.reverseOrder());
    return versions;
  }

  private Optional<Double> parsedVersion(
      Object serializedVersion, EntityInterface<?> currentEntity) {
    Optional<Double> version;
    try {
      String json =
          serializedVersion instanceof String serialized
              ? serialized
              : JsonUtils.pojoToJson(serializedVersion);
      EntityInterface<?> entity = JsonUtils.readValue(json, currentEntity.getClass());
      version = Optional.ofNullable(entity.getVersion());
    } catch (RuntimeException exception) {
      LOG.warn("[RollbackEntity] Ignoring an unreadable entity version", exception);
      version = Optional.empty();
    }
    return version;
  }

  private void restoreToApprovedVersion(
      EntityRepository<?> repository,
      EntityInterface<?> currentEntity,
      EntityInterface<?> approvedEntity,
      String updatedBy) {
    EntityInterface<?> persistedCurrent = persistedCurrentVersion(repository, currentEntity);
    applyPatch(repository, persistedCurrent, approvedEntity, updatedBy);
  }

  private void rejectCurrentVersion(
      EntityRepository<?> repository, EntityInterface<?> currentEntity, String updatedBy) {
    EntityInterface<?> persistedCurrent = persistedCurrentVersion(repository, currentEntity);
    String currentJson = JsonUtils.pojoToJson(persistedCurrent);
    EntityInterface<?> rejectedEntity =
        JsonUtils.readValue(currentJson, persistedCurrent.getClass());
    setRejectedStatus(rejectedEntity);
    applyPatch(repository, persistedCurrent, rejectedEntity, updatedBy);
  }

  private EntityInterface<?> persistedCurrentVersion(
      EntityRepository<?> repository, EntityInterface<?> currentEntity) {
    return repository.getVersion(currentEntity.getId(), currentEntity.getVersion().toString());
  }

  private void setRejectedStatus(EntityInterface<?> entity) {
    EntityStatusAdapter.forEntityType(entity.getClass())
        .write(entity, EntityStatus.REJECTED.value());
    if (!EntityStatus.REJECTED
        .value()
        .equals(EntityStatusAdapter.forEntityType(entity.getClass()).read(entity))) {
      throw new IllegalStateException("Entity does not support a rejected approval status");
    }
  }

  private void applyPatch(
      EntityRepository<?> repository,
      EntityInterface<?> currentEntity,
      EntityInterface<?> targetEntity,
      String updatedBy) {
    JsonPatch patch =
        JsonUtils.getJsonPatch(
            JsonUtils.pojoToJson(currentEntity), JsonUtils.pojoToJson(targetEntity));
    // Impersonating the governance bot marks this as the workflow's own write, which may move a
    // lifecycle stage the workflow owns. It restores what was approved, so it is a system write
    // and not a move the user it records chose.
    repository.patch(
        null,
        currentEntity.getFullyQualifiedName(),
        ChangeActor.system(updatedBy, GOVERNANCE_BOT),
        patch,
        null,
        null);
  }

  private void setOutcomeVariables(
      DelegateExecution execution, RollbackContext context, RejectionOutcome outcome) {
    execution.setVariable(ROLLBACK_ACTION_VARIABLE, outcome.action());
    execution.setVariable(ROLLBACK_FROM_VERSION_VARIABLE, outcome.fromVersion());
    if (outcome.toVersion() != null) {
      execution.setVariable(ROLLBACK_TO_VERSION_VARIABLE, outcome.toVersion());
    }
    execution.setVariable(ROLLBACK_ENTITY_ID_VARIABLE, context.currentEntity().getId().toString());
    execution.setVariable(ROLLBACK_ENTITY_TYPE_VARIABLE, context.entityType());
  }

  record ApprovedVersion(Double version, EntityInterface<?> entity) {}

  record RejectionOutcome(String action, Double fromVersion, Double toVersion) {
    private static RejectionOutcome rolledBack(Double fromVersion, Double toVersion) {
      return new RejectionOutcome(ROLLBACK_ACTION, fromVersion, toVersion);
    }

    private static RejectionOutcome rejected(Double fromVersion) {
      return new RejectionOutcome(REJECT_ACTION, fromVersion, null);
    }
  }

  private record RollbackContext(
      EntityInterface<?> currentEntity,
      EntityRepository<?> repository,
      String entityType,
      String updatedBy) {}
}
