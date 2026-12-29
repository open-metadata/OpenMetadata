package org.openmetadata.service.governance.workflows.bpmn;

import static org.openmetadata.service.governance.workflows.Workflow.APPROVE_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.LEGACY_APPROVE_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.LEGACY_REJECT_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.REJECT_CONDITION;

import java.io.ByteArrayInputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import org.apache.ibatis.exceptions.PersistenceException;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RepositoryService;
import org.flowable.task.api.Task;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.governance.workflows.task.FlowableTaskLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads deployed process definitions: their keys and the conditions on their outbound flows. */
public class DeployedBpmnInspector {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  // Match the single-quoted RHS of an equality expression such as ${var == 'approve'}.
  // {@link org.openmetadata.service.governance.workflows.elements.Edge#getFlowableCondition}
  // is the sole writer of edge condition expressions and always emits this exact shape
  // — including for the legacy boolean conditions ({@code == 'true'} / {@code == 'false'})
  // — so no unquoted-boolean form (${var == true}) can appear in a deployed BPMN.
  private static final Pattern CONDITION_VALUE_PATTERN = Pattern.compile("==\\s*'([^']+)'");

  private final ProcessEngineAccess engine;
  private final FlowableTaskLookup taskLookup;

  public DeployedBpmnInspector(ProcessEngineAccess engine, FlowableTaskLookup taskLookup) {
    this.engine = engine;
    this.taskLookup = taskLookup;
  }

  /**
   * The key of a deployed process definition. Flowable embeds the key in the ID only while
   * "key:version:generatedId" fits its 64-character ID column, so the key is read from the deployed
   * definition (ADR:2026-11-16-a-process-definition-key-is-read-from-its-deployed-definition).
   *
   * <p>When the engine is not running or the definition cannot be read, it falls back to the part
   * of the ID before the first ':', which is the whole bare generated ID when the ID embeds no key.
   * It returns null for a null ID and never throws: most callers use it while logging an error.
   */
  public static String processDefinitionKey(
      final ProcessEngine runningEngine, final String processDefinitionId) {
    return runningEngine != null && processDefinitionId != null
        ? deployedProcessDefinitionKey(runningEngine.getRepositoryService(), processDefinitionId)
        : keyEmbeddedIn(processDefinitionId);
  }

  public static String deployedProcessDefinitionKey(
      final RepositoryService repositoryService, final String processDefinitionId) {
    try {
      return repositoryService.getProcessDefinition(processDefinitionId).getKey();
    } catch (final FlowableException | PersistenceException e) {
      // Callers log from catch blocks; a lookup failure must not replace the error they report.
      // Outside a Flowable command a database error escapes as MyBatis' own exception, unwrapped.
      LOG.debug(
          "Process definition '{}' could not be read: {}", processDefinitionId, e.getMessage());
      return keyEmbeddedIn(processDefinitionId);
    }
  }

  private static String keyEmbeddedIn(final String processDefinitionId) {
    return processDefinitionId == null ? null : processDefinitionId.split(":")[0];
  }

  public static boolean validateWorkflowDefinition(String workflowDefinition) {
    try {
      // Parse and validate the BPMN XML without deploying
      // This avoids creating and deleting deployments just for validation
      BpmnXMLConverter bpmnXMLConverter = new BpmnXMLConverter();
      byte[] bpmnBytes = workflowDefinition.getBytes();
      XMLInputFactory xif = XMLInputFactory.newInstance();
      xif.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
      xif.setProperty(XMLInputFactory.SUPPORT_DTD, false);

      try (ByteArrayInputStream inputStream = new ByteArrayInputStream(bpmnBytes)) {
        XMLStreamReader xtr = xif.createXMLStreamReader(inputStream);
        BpmnModel bpmnModel = bpmnXMLConverter.convertToBpmnModel(xtr);

        // Basic validation checks
        if (bpmnModel == null || bpmnModel.getProcesses().isEmpty()) {
          LOG.error("Invalid BPMN: No processes found in the model");
          return false;
        }

        // Check for at least one start event
        for (Process process : bpmnModel.getProcesses()) {
          if (process.findFlowElementsOfType(StartEvent.class).isEmpty()) {
            LOG.error("Invalid BPMN: Process '{}' has no start event", process.getId());
            return false;
          }
        }

        return true;
      }
    } catch (Exception e) {
      LOG.error("Workflow definition validation failed: {}", e.getMessage());
      return false;
    }
  }

  /**
   * Inspect the deployed BPMN of the given process definition and return the condition value
   * ("approve" post-Task-V2, "true" on legacy deployments) that would fire the positive-outcome
   * outbound flow of the enclosing user-approval subprocess identified by {@code sourceElementId}.
   * Returns {@code null} when the BPMN cannot be loaded or no known scheme applies. Callers use
   * this from Flowable delegates (e.g. AutoApproveServiceTaskImpl) that don't yet own an OM task.
   */
  public String getExpectedResultForSubprocess(
      String processDefinitionId, String sourceElementId, boolean positive) {
    Set<String> outboundConditions = loadOutboundConditions(processDefinitionId, sourceElementId);
    return pickResultForOutcome(outboundConditions, positive);
  }

  /**
   * Inspect the deployed BPMN for the currently active user task of {@code customTaskId} and
   * return the condition value (e.g. "approve", "true") that matches the requested resolution.
   *
   * <p>Post-Task-V2 seeds use "approve"/"reject" on user-approval outbound edges, but running
   * instances deployed against a pre-migration process definition still carry BPMN with
   * "true"/"false" outbound conditions frozen in Flowable's process definition table. Rewriting
   * the WorkflowDefinition entity does not retroactively change the deployed BPMN. Callers must
   * write to {@code _result} the value the ACTIVE deployment expects — not the value the current
   * WorkflowDefinition entity uses.
   *
   * <p>Returns {@code null} when the Flowable task is missing, the BPMN cannot be loaded, or no
   * user-approval outbound condition matches. Callers must fall back to their default.
   */
  public String getExpectedResultForActiveTask(UUID customTaskId, boolean positive) {
    String result = null;
    Task flowableTask = findFlowableTask(customTaskId);
    if (flowableTask != null) {
      String subProcessId = extractSubProcessId(flowableTask.getTaskDefinitionKey());
      Set<String> outboundConditions =
          loadOutboundConditions(flowableTask.getProcessDefinitionId(), subProcessId);
      result = pickResultForOutcome(outboundConditions, positive);
    }
    return result;
  }

  private Task findFlowableTask(UUID customTaskId) {
    Task flowableTask = null;
    try {
      flowableTask = taskLookup.getTaskFromCustomTaskId(customTaskId);
    } catch (FlowableObjectNotFoundException e) {
      LOG.debug("[WorkflowTask] Flowable task not found for {}: {}", customTaskId, e.getMessage());
    }
    return flowableTask;
  }

  private Set<String> loadOutboundConditions(String processDefinitionId, String sourceElementId) {
    Set<String> conditionValues = new HashSet<>();
    if (processDefinitionId != null && sourceElementId != null) {
      try {
        BpmnModel model = engine.current().getRepositoryService().getBpmnModel(processDefinitionId);
        if (model != null) {
          collectOutboundConditionValues(model.getMainProcess(), sourceElementId, conditionValues);
        }
      } catch (FlowableObjectNotFoundException e) {
        LOG.debug(
            "[WorkflowTask] Cannot load BPMN for process def {}: {}",
            processDefinitionId,
            e.getMessage());
      }
    }
    return conditionValues;
  }

  private String pickResultForOutcome(Set<String> conditionValues, boolean positive) {
    String primary = positive ? APPROVE_CONDITION : REJECT_CONDITION;
    String legacy = positive ? LEGACY_APPROVE_CONDITION : LEGACY_REJECT_CONDITION;
    String result = null;
    if (conditionValues.contains(primary)) {
      result = primary;
    } else if (conditionValues.contains(legacy)) {
      result = legacy;
    }
    return result;
  }

  private String extractSubProcessId(String taskDefinitionKey) {
    String subProcessId = null;
    if (taskDefinitionKey != null) {
      int dot = taskDefinitionKey.indexOf('.');
      subProcessId = dot > 0 ? taskDefinitionKey.substring(0, dot) : taskDefinitionKey;
    }
    return subProcessId;
  }

  private void collectOutboundConditionValues(
      Process process, String sourceElementId, Set<String> sink) {
    if (process != null && sourceElementId != null) {
      for (FlowElement el : process.getFlowElements()) {
        // BPMN's flow element list is untyped by Flowable's API; pattern-match to isolate
        // outbound sequence flows sourced from our target user-approval subprocess.
        if (el instanceof SequenceFlow sf && sourceElementId.equals(sf.getSourceRef())) {
          extractConditionValues(sf.getConditionExpression(), sink);
        }
      }
    }
  }

  private void extractConditionValues(String conditionExpression, Set<String> sink) {
    if (conditionExpression != null && !conditionExpression.isBlank()) {
      Matcher m = CONDITION_VALUE_PATTERN.matcher(conditionExpression);
      while (m.find()) {
        sink.add(m.group(1));
      }
    }
  }
}
