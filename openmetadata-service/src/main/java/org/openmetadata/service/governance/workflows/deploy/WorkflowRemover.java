package org.openmetadata.service.governance.workflows.deploy;

import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.governance.workflows.instance.WorkflowInstanceControl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Removes a workflow's deployments and running processes, records the runs they belonged to as
 * CANCELLED and closes the tasks those runs had open
 * (ADR:2026-12-18-a-workflow-redeploy-closes-the-tasks-of-the-runs-it-ends).
 */
public class WorkflowRemover {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  /** Why the runs and tasks of a redeployed workflow ended; takes the workflow name. */
  static final String RUN_ENDED_BY_REDEPLOY = "Workflow '%s' was redeployed, which ended this run";

  /** Why the runs and tasks of a deleted workflow ended; takes the workflow name. */
  static final String RUN_ENDED_BY_DELETE = "Workflow '%s' was deleted, which ended this run";

  /**
   * The delete of a workflow lists its processes again after a pass that left something: a run that
   * committed meanwhile, or a process or job another thread was working on.
   */
  private static final Retry DELETE_RETRY =
      Retry.of(
          "workflow-delete",
          RetryConfig.<Boolean>custom()
              .maxAttempts(3)
              .waitDuration(Duration.ofMillis(200))
              .retryOnResult(deleted -> !deleted)
              .failAfterMaxAttempts(false)
              .build());

  private final ProcessEngineAccess engine;
  private final WorkflowInstanceControl instanceControl;

  public WorkflowRemover(ProcessEngineAccess engine, WorkflowInstanceControl instanceControl) {
    this.engine = engine;
    this.instanceControl = instanceControl;
  }

  /**
   * The tasks each process a delete ends has open, keyed by process instance id so only the tasks of
   * processes the delete actually removed are closed.
   */
  record EndedRuns(Map<String, List<UUID>> openTaskIdsByProcess) {}

  /** Deletes every deployment and running process of the workflow and closes their open tasks. */
  public void deleteWorkflowDefinition(WorkflowDefinition wf) {
    String reason = RUN_ENDED_BY_DELETE.formatted(wf.getName());
    closeTasksOfEndedRuns(deleteDeployments(wf, reason), reason);
  }

  /**
   * Deletes every deployment and running process of the workflow, recording the runs those processes
   * belong to as CANCELLED with {@code reason}. Returns the ended runs, whose tasks the caller closes.
   */
  EndedRuns deleteDeployments(WorkflowDefinition wf, String reason) {
    EndedRuns endedRuns = new EndedRuns(new LinkedHashMap<>());
    boolean deleted =
        DELETE_RETRY.executeSupplier(() -> deleteProcessesAndDeployments(wf, reason, endedRuns));
    if (!deleted) {
      LOG.warn("Part of workflow {} could not be deleted; its runs stay live", wf.getName());
    }
    return endedRuns;
  }

  /**
   * One pass of the delete. Returns false when it left something. A run that commits after the
   * processes were listed keeps its deployment through the foreign key, so the next pass ends it.
   */
  private boolean deleteProcessesAndDeployments(
      WorkflowDefinition wf, String reason, EndedRuns endedRuns) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    List<ProcessDefinition> processDefinitions =
        repositoryService.createProcessDefinitionQuery().processDefinitionKey(wf.getName()).list();
    List<ProcessDefinition> triggerProcessDefinitions =
        repositoryService
            .createProcessDefinitionQuery()
            .processDefinitionKeyLike(getTriggerWorkflowId(wf.getName()) + "%")
            .list();

    // The triggers go first: deleting a main process on its own completes the trigger's call to
    // it, and the trigger would carry on, a periodic batch to its next batch.
    Set<String> deploymentsToDelete = new HashSet<>();
    boolean deleted = true;
    try {
      deleted &= deleteRunsOf(triggerProcessDefinitions, reason, endedRuns, deploymentsToDelete);
      deleted &= deleteRunsOf(processDefinitions, reason, endedRuns, deploymentsToDelete);
    } catch (Exception e) {
      deleted = false;
      LOG.warn("Error cleaning up runtime jobs for workflow {}: {}", wf.getName(), e.getMessage());
    }
    return deleteDeploymentIds(repositoryService, deploymentsToDelete, wf.getName()) && deleted;
  }

  private boolean deleteRunsOf(
      List<ProcessDefinition> definitions,
      String reason,
      EndedRuns endedRuns,
      Set<String> deploymentsToDelete) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    ManagementService managementService = engine.current().getManagementService();
    boolean deleted = true;
    for (ProcessDefinition pd : definitions) {
      List<ProcessInstance> runningInstances =
          runtimeService.createProcessInstanceQuery().processDefinitionId(pd.getId()).list();
      if (!runningInstances.isEmpty()) {
        LOG.info(
            "Force deleting {} running instances of {} (deletion requested)",
            runningInstances.size(),
            pd.getKey());
      }
      deleted &= deleteRuntimeJobs(managementService, pd.getId(), job -> true);
      deleted &= deleteProcessInstances(runningInstances, reason, endedRuns);
      deploymentsToDelete.add(pd.getDeploymentId());
    }
    return deleted;
  }

  private static boolean deleteDeploymentIds(
      RepositoryService repositoryService, Set<String> deploymentIds, String workflowName) {
    boolean deleted = true;
    for (String deploymentId : deploymentIds) {
      try {
        LOG.info("Deleting deployment: {}", deploymentId);
        repositoryService.deleteDeployment(deploymentId, false);
      } catch (Exception e) {
        deleted = false;
        LOG.warn(
            "Error deleting deployment {} for workflow {}: {}",
            deploymentId,
            workflowName,
            e.getMessage());
      }
    }
    return deleted;
  }

  /**
   * Deletes {@code processes} one at a time, each with the trigger that called it and right after its
   * open tasks were read, and records its run as CANCELLED once it is gone. A process that finished
   * meanwhile keeps its own end. One that cannot be deleted, such as a process another thread is
   * moving on, stays as it is and does not stop the others. Returns false when one was left.
   */
  private boolean deleteProcessInstances(
      List<ProcessInstance> processes, String reason, EndedRuns endedRuns) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    boolean deleted = true;
    for (ProcessInstance process : processes) {
      try {
        // A trigger that committed after the triggers were listed still waits on this process.
        // Deleting only this one would complete that call, and the trigger would carry on.
        String topProcessId =
            Objects.requireNonNullElse(process.getRootProcessInstanceId(), process.getId());
        addOpenTasks(topProcessId, endedRuns);
        runtimeService.deleteProcessInstance(topProcessId, "Workflow definition deleted");
        recordRunCancelled(process.getBusinessKey(), reason);
      } catch (FlowableObjectNotFoundException e) {
        LOG.info("Process instance {} ended before it was deleted", process.getId());
        // A process that finished recorded its own end, which this keeps; one that another delete
        // removed did not, and its run would stay RUNNING.
        recordRunCancelled(process.getBusinessKey(), reason);
      } catch (FlowableException e) {
        deleted = false;
        LOG.warn("Could not delete process instance {}: {}", process.getId(), e.getMessage());
      }
    }
    return deleted;
  }

  /**
   * Adds the open tasks of the process, and of those it called, to {@code endedRuns}. They are read
   * while the process exists, as the delete removes what links them, and for the very process deleted
   * next: a run that commits after an earlier listing would be deleted without its task being closed.
   */
  private void addOpenTasks(String processInstanceId, EndedRuns endedRuns) {
    // Deleting a trigger deletes the main process it called, which holds the tasks.
    var taskCloser = instanceControl.taskCloser();
    Stream.concat(
            Stream.of(processInstanceId),
            engine
                .current()
                .getRuntimeService()
                .createProcessInstanceQuery()
                .superProcessInstanceId(processInstanceId)
                .list()
                .stream()
                .map(ProcessInstance::getId))
        .forEach(
            endedId ->
                endedRuns
                    .openTaskIdsByProcess()
                    .put(endedId, taskCloser.findTaskIds(List.of(endedId))));
  }

  // A trigger and the process it called share the run, which goes on while either is left.
  private void recordRunCancelled(String businessKey, String reason) {
    if (businessKey != null && !instanceControl.hasLiveProcess(businessKey)) {
      instanceControl.endWorkflowInstanceForBusinessKey(
          businessKey, WorkflowInstance.WorkflowStatus.CANCELLED, reason);
    }
  }

  // Closed only once the processes are gone, so a process a failed delete left running keeps its
  // tasks open and approvable. Best effort: the workflow is already deleted or deployed by now, and
  // a failure here must not undo that.
  List<UUID> closeTasksOfEndedRuns(EndedRuns endedRuns, String reason) {
    List<UUID> endedTaskIds = List.of();
    try {
      endedTaskIds = closeUndecidedTasksOfRemovedProcesses(endedRuns, reason);
    } catch (RuntimeException e) {
      LOG.warn("Could not close the open tasks of the workflow runs ended: {}", reason, e);
    }
    return endedTaskIds;
  }

  // A task a reviewer is resolving right now is closed when that resolution ends, if it leaves the
  // task undecided. A decided task (an access request Granted at its source) keeps its status.
  private List<UUID> closeUndecidedTasksOfRemovedProcesses(EndedRuns endedRuns, String reason) {
    Set<String> survivors = processesStillRunning(endedRuns.openTaskIdsByProcess().keySet());
    if (!survivors.isEmpty()) {
      LOG.warn(
          "Workflow delete left {} processes running; their tasks stay open: {}",
          survivors.size(),
          survivors);
    }
    List<UUID> openTaskIds =
        endedRuns.openTaskIdsByProcess().entrySet().stream()
            .filter(entry -> !survivors.contains(entry.getKey()))
            .flatMap(entry -> entry.getValue().stream())
            .distinct()
            .toList();
    if (!openTaskIds.isEmpty()) {
      LOG.info("Closing {} open tasks of the workflow runs ended: {}", openTaskIds.size(), reason);
      instanceControl
          .taskCloser()
          .closeUndecidedTasks(openTaskIds, WorkflowEventConsumer.GOVERNANCE_BOT, reason);
    }
    return openTaskIds;
  }

  private Set<String> processesStillRunning(Set<String> processInstanceIds) {
    Set<String> running = new HashSet<>();
    if (!processInstanceIds.isEmpty()) {
      engine
          .current()
          .getRuntimeService()
          .createProcessInstanceQuery()
          .processInstanceIds(processInstanceIds)
          .list()
          .forEach(process -> running.add(process.getId()));
    }
    return running;
  }

  /** Deletes the jobs of the definition that {@code included} takes; false when one was left. */
  static boolean deleteRuntimeJobs(
      ManagementService managementService, String processDefinitionId, Predicate<Job> included) {
    return deleteJobs(
            managementService
                .createDeadLetterJobQuery()
                .processDefinitionId(processDefinitionId)
                .list(),
            included,
            managementService::deleteDeadLetterJob)
        & deleteJobs(
            managementService.createTimerJobQuery().processDefinitionId(processDefinitionId).list(),
            included,
            managementService::deleteTimerJob)
        & deleteJobs(
            managementService
                .createSuspendedJobQuery()
                .processDefinitionId(processDefinitionId)
                .list(),
            included,
            managementService::deleteSuspendedJob)
        & deleteJobs(
            managementService.createJobQuery().processDefinitionId(processDefinitionId).list(),
            included,
            managementService::deleteJob);
  }

  private static boolean deleteJobs(
      List<Job> jobs, Predicate<Job> included, Consumer<String> delete) {
    boolean deleted = true;
    for (Job job : jobs.stream().filter(included).toList()) {
      try {
        delete.accept(job.getId());
      } catch (FlowableObjectNotFoundException e) {
        LOG.debug("Job {} ended before it was deleted", job.getId());
      } catch (FlowableException e) {
        deleted = false;
        LOG.warn("Could not delete job {}: {}", job.getId(), e.getMessage());
      }
    }
    return deleted;
  }
}
