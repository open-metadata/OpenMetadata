package org.openmetadata.service.governance.workflows.elements;

import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.governance.workflows.TriggerType;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.NoOpTriggerDefinition;
import org.openmetadata.schema.governance.workflows.elements.triggers.PeriodicBatchEntityTriggerDefinition;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan;
import org.openmetadata.service.governance.workflows.SinkEntityTypeRule;
import org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger;
import org.openmetadata.service.governance.workflows.elements.triggers.NoOpTrigger;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;

@Slf4j
public class TriggerFactory {
  private static final String ENTITY_TRIGGER_SEPARATOR = "Trigger-";

  public static TriggerInterface createTrigger(WorkflowDefinition workflow) {
    String triggerWorkflowId = getTriggerWorkflowId(workflow.getFullyQualifiedName());
    Set<String> excludedEntityTypes = excludedEntityTypes(workflow);

    return switch (TriggerType.fromValue(workflow.getTrigger().getType())) {
      case EVENT_BASED_ENTITY -> new EventBasedEntityTrigger(
          workflow.getName(),
          triggerWorkflowId,
          (EventBasedEntityTriggerDefinition) workflow.getTrigger(),
          GovernanceApprovalRegistry.holdsChanges(workflow),
          excludedEntityTypes,
          workflow.getConfig() != null && workflow.getConfig().getLifecycle() != null);
      case NO_OP -> new NoOpTrigger(
          workflow.getName(), triggerWorkflowId, (NoOpTriggerDefinition) workflow.getTrigger());
      case PERIODIC_BATCH_ENTITY -> new PeriodicBatchEntityTrigger(
          workflow.getName(),
          triggerWorkflowId,
          (PeriodicBatchEntityTriggerDefinition) workflow.getTrigger(),
          batchRun(BatchExecutionPlan.of(workflow)),
          excludedEntityTypes);
    };
  }

  private static PeriodicBatchEntityTrigger.BatchRun batchRun(BatchExecutionPlan plan) {
    PeriodicBatchEntityTrigger.BatchRun batchRun = PeriodicBatchEntityTrigger.BatchRun.PER_ENTITY;
    if (plan.runsBatchesSideBySide()) {
      batchRun = PeriodicBatchEntityTrigger.BatchRun.SIDE_BY_SIDE;
    } else if (plan.runsOncePerBatch()) {
      batchRun = PeriodicBatchEntityTrigger.BatchRun.ONE_BATCH_AT_A_TIME;
    }
    return batchRun;
  }

  /** Excludes unsupported types from legacy definitions that predate a provider restriction. */
  private static Set<String> excludedEntityTypes(WorkflowDefinition workflow) {
    Set<String> unsupported = SinkEntityTypeRule.unsupportedTriggerEntityTypes(workflow);
    if (!unsupported.isEmpty()) {
      LOG.warn(
          "Workflow '{}' has sinks that cannot sync entity types {}; its trigger excludes them",
          workflow.getName(),
          unsupported);
    }
    return SinkEntityTypeRule.excludedTriggerEntityTypes(workflow);
  }

  public static String getTriggerWorkflowId(String workflowFQN) {
    return String.format("%sTrigger", workflowFQN);
  }

  public static String getMainWorkflowDefinitionNameFromTrigger(
      String triggerWorkflowDefinitionName) {
    return triggerWorkflowDefinitionName.replaceFirst("Trigger$", "");
  }

  /**
   * The main workflow of a deployed trigger process, including a periodic trigger's per entity type
   * process ({@code wfTrigger-table}); the key itself when it is not a trigger process. Only a known
   * entity type counts as that suffix, so a workflow named like {@code OnTrigger-v2} keeps its name.
   */
  public static String getMainWorkflowDefinitionNameFromTriggerProcess(String processKey) {
    int suffix = processKey.lastIndexOf(ENTITY_TRIGGER_SEPARATOR);
    String triggerKey = processKey;
    if (suffix >= 0
        && Entity.getEntityList()
            .contains(processKey.substring(suffix + ENTITY_TRIGGER_SEPARATOR.length()))) {
      triggerKey = processKey.substring(0, suffix + "Trigger".length());
    }
    return getMainWorkflowDefinitionNameFromTrigger(triggerKey);
  }
}
