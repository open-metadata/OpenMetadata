package org.openmetadata.service.governance.workflows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.SequenceFlow;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.service.governance.workflows.flowable.MainWorkflow;
import org.openmetadata.service.governance.workflows.flowable.TriggerWorkflow;

@Slf4j
@Getter
public class Workflow {
  public static final String INGESTION_PIPELINE_ID_VARIABLE = "ingestionPipelineId";
  public static final String RELATED_ENTITY_VARIABLE = "relatedEntity";
  public static final String RELATED_ENTITY_ID_VARIABLE = "relatedEntityId";
  // Carries the single edit's approval-gated change (a ChangeDescription-shaped diff) on the signal
  // that the gate raises when it holds a change. The trigger filter reads it to evaluate the fields
  // and the proposed entity for exactly that edit, rather than the requester's accumulated hold.
  public static final String PENDING_HELD_CHANGE_VARIABLE = "pendingHeldChange";
  // The entity version the triggering event produced. Its change, read from the entity's history,
  // is the edit the run judges, even when a later edit has replaced the entity's current change.
  public static final String TRIGGERING_VERSION_VARIABLE = "triggeringVersion";
  // The type of the change event that started the run. Only a create may carry no change to judge.
  public static final String TRIGGERING_EVENT_TYPE_VARIABLE = "triggeringEventType";
  // Set on the run a lifecycle starts after an approved status request moved its entity.
  public static final String LIFECYCLE_RESTART_VARIABLE = "lifecycleRestart";
  // The user of the one bot that made the triggering change, set only when some workflow on the
  // entity type lists that bot in triggeringBots. Each workflow's trigger filter starts the run
  // only
  // if its own triggeringBots list contains this bot.
  public static final String CHANGED_BY_BOT_VARIABLE = "changedByBot";
  // Set only on a run started because a field the entity inherits changed on a parent: the
  // parent and the fields, as an InheritedChange. The run judges that change instead of the
  // entity's own stored one, which the parent's edit never touched.
  public static final String INHERITED_CHANGE_VARIABLE = "inheritedChange";
  public static final String ENTITY_LIST_VARIABLE = "entityList";
  public static final String BATCH_SINK_PROCESSED_VARIABLE = "batchSinkProcessed";
  public static final String TRIGGERING_OBJECT_ID_VARIABLE = "triggeringObjectId";
  public static final String RECOGNIZER_FEEDBACK = "recognizerFeedback";
  public static final String RESULT_VARIABLE = "result";
  public static final String UPDATED_BY_VARIABLE = "updatedBy";
  // Global variables a rejected approval leaves for the steps after it: the reviewer's comment and
  // who rejected
  // (ADR:2026-10-21-a-rejected-lifecycle-approval-asks-for-a-revision-and-the-next-edit-resubmits-it).
  public static final String REJECTION_COMMENT_VARIABLE = "rejectionComment";
  public static final String REJECTED_BY_VARIABLE = "rejectedBy";
  public static final String CHANGE_REQUEST_ID_VARIABLE = "changeRequestId";
  public static final String CHANGE_REQUEST_REVISION_VARIABLE = "changeRequestRevision";
  public static final String CHANGE_REQUEST_WORKFLOW_VARIABLE = "changeRequestWorkflow";
  public static final String STAGE_INSTANCE_STATE_ID_VARIABLE = "stageInstanceStateId";
  public static final String WORKFLOW_INSTANCE_EXECUTION_ID_VARIABLE =
      "workflowInstanceExecutionId";
  public static final String WORKFLOW_RUNTIME_EXCEPTION = "workflowRuntimeException";
  public static final String EXCEPTION_VARIABLE = "exception";
  public static final String FAILURE_VARIABLE = "failure";
  public static final String GLOBAL_NAMESPACE = "global";
  public static final String SUCCESSFUL_RESULT = "success";
  public static final String FAILURE_RESULT = "failure";
  // Cause string passed to deleteProcessInstance when a newer approval run replaces an older one.
  // Whitelisted in WorkflowFailureListener so PROCESS_CANCELLED stays silent for supersede.
  public static final String SUPERSEDED_BY_NEWER_RUN =
      "Superseded by a newer approval workflow run for the same entity";
  // Cause string passed to deleteProcessInstance when an administrator terminates a workflow
  // instance. Whitelisted in WorkflowFailureListener; the admin's own reason lives on the
  // WorkflowInstance record, so this string stays fixed for the whitelist match.
  public static final String TERMINATED_BY_ADMIN =
      "Workflow instance terminated by an administrator";
  // Cause string passed to deleteProcessInstance when a user closes the task the process waits on.
  // Whitelisted in WorkflowFailureListener so PROCESS_CANCELLED stays silent for it.
  public static final String TASK_CLOSED_BY_USER =
      "Workflow process ended because its task was closed";
  // Cause string passed to deleteProcessInstance, and the comment closing its task, when a newer
  // run finds the asset's review decided, or being decided, by a reviewer of an earlier run.
  // Whitelisted in WorkflowFailureListener so PROCESS_CANCELLED stays silent for it.
  public static final String YIELDED_TO_REVIEW_DECISION =
      "A reviewer of an earlier run decided the asset's review first";
  public static final String APPROVE_CONDITION = "approve";
  public static final String REJECT_CONDITION = "reject";
  public static final String LEGACY_APPROVE_CONDITION = "true";
  public static final String LEGACY_REJECT_CONDITION = "false";
  // Flowable's ACT_ID_ columns, which hold an activity's element id.
  private static final int MAX_ACTIVITY_ID_LENGTH = 255;
  private final TriggerWorkflow triggerWorkflow;
  private final MainWorkflow mainWorkflow;
  private final WorkflowDefinition workflowDefinition;

  public Workflow(WorkflowDefinition workflowDefinition) {
    this.workflowDefinition = workflowDefinition;
    this.triggerWorkflow = new TriggerWorkflow(workflowDefinition);
    this.mainWorkflow = new MainWorkflow(workflowDefinition);
  }

  public static String getFlowableElementId(String parentName, String elementName) {
    String fullId = String.format("%s.%s", parentName, elementName);

    // After migration 1.10.0, ACTIVITY_ID_ supports up to 255 chars
    // But we still want to keep IDs reasonable for debugging
    if (fullId.length() <= 250) {
      return fullId;
    }

    // For extremely long IDs (user-defined nodes can have any name),
    // create a truncated but still meaningful ID
    String truncated =
        truncateWithMeaning(parentName, 100) + "." + truncateWithMeaning(elementName, 140);
    LOG.warn(
        "Truncated workflow element ID from {} chars to {}: {} -> {}",
        fullId.length(),
        truncated.length(),
        fullId,
        truncated);
    return truncated;
  }

  /**
   * Flowable records a sequence flow without an id under {@code _flow_<source>__<target>}, and a
   * long workflow name puts that past the 255 characters of the activity id column: the history
   * insert then fails every command that takes the flow. Each such flow gets a short id of its own.
   * A flow whose recorded id fits keeps none, so a workflow that deployed before builds the same
   * BPMN and is not deployed again.
   */
  public static void fitSequenceFlowIds(BpmnModel model) {
    model.getProcesses().forEach(Workflow::fitSequenceFlowIds);
  }

  private static void fitSequenceFlowIds(FlowElementsContainer container) {
    final List<FlowElement> elements = List.copyOf(container.getFlowElements());
    for (int position = 0; position < elements.size(); position++) {
      final FlowElement element = elements.get(position);
      if (element instanceof SequenceFlow flow && flow.getId() == null) {
        final String recordedId =
            "_flow_%s__%s".formatted(flow.getSourceRef(), flow.getTargetRef());
        if (recordedId.length() > MAX_ACTIVITY_ID_LENGTH) {
          // The position keeps two flows between the same two elements apart.
          final String key = recordedId + "#" + position;
          flow.setId("_flow_" + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)));
        }
      }
      if (element instanceof FlowElementsContainer nested) {
        fitSequenceFlowIds(nested);
      }
    }
  }

  private static String truncateWithMeaning(String text, int maxLength) {
    if (text.length() <= maxLength) {
      return text;
    }

    // Keep first part and last part for context
    int keepStart = (maxLength - 3) * 2 / 3; // Keep 2/3 at start
    int keepEnd = (maxLength - 3) - keepStart; // Rest at end

    return text.substring(0, keepStart) + "..." + text.substring(text.length() - keepEnd);
  }

  public static String getResultFromBoolean(boolean result) {
    return result ? SUCCESSFUL_RESULT : FAILURE_RESULT;
  }
}
