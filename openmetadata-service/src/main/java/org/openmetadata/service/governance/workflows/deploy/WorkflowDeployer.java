package org.openmetadata.service.governance.workflows.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.impl.cmd.SuspendProcessDefinitionCmd;
import org.flowable.engine.impl.persistence.entity.DeploymentEntity;
import org.flowable.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.repository.ProcessDefinitionQuery;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowHandler.WorkflowBpmn;
import org.openmetadata.service.governance.workflows.bpmn.DeployedBpmnInspector;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Deploys, redeploys and removes a workflow's main and trigger process definitions. */
public class WorkflowDeployer {
  // Logs under WorkflowHandler's category, so log routing and DEBUG toggles set for it still apply.
  private static final Logger LOG = LoggerFactory.getLogger(WorkflowHandler.class);

  // Page size for draining stale ACT_RE_PROCDEF versions during runtime redeploy. Each
  // save-workflow
  // touches at most two keys (trigger + main), and each key can have thousands of accumulated
  // versions on long-lived deployments. Fetching them one page at a time keeps memory bounded and
  // lets the loop stop cleanly the moment the backlog for THIS key is fully drained.
  private static final int CLEANUP_BATCH_SIZE = 100;

  private final ProcessEngineAccess engine;
  private final boolean isMigrationContext;
  private final WorkflowRemover remover;

  public WorkflowDeployer(
      ProcessEngineAccess engine, boolean isMigrationContext, WorkflowRemover remover) {
    this.engine = engine;
    this.isMigrationContext = isMigrationContext;
    this.remover = remover;
  }

  public static WorkflowBpmn toBpmn(Workflow workflow) {
    BpmnXMLConverter bpmnXMLConverter = new BpmnXMLConverter();
    return new WorkflowBpmn(
        bpmnXMLConverter.convertToXML(workflow.getMainWorkflow().getModel()),
        bpmnXMLConverter.convertToXML(workflow.getTriggerWorkflow().getModel()));
  }

  public void deploy(Workflow workflow) {
    deploy(workflow, toBpmn(workflow), !isMigrationContext);
  }

  /**
   * Deploys each workflow whose BPMN, built by this server from its stored definition, differs from
   * its latest deployment. A migration changes only rows, so changes to a stored workflow or to how
   * a workflow is built reach Flowable here, on the first start after an upgrade
   * (ADR:2026-11-23-a-changed-workflow-is-deployed-when-the-server-starts).
   *
   * @return the names of the workflows deployed
   */
  public List<String> deployChanged(List<WorkflowDefinition> workflowDefinitions) {
    final List<String> deployed = new ArrayList<>();
    for (final WorkflowDefinition workflowDefinition : workflowDefinitions) {
      if (deployIfChanged(workflowDefinition)) {
        deployed.add(workflowDefinition.getName());
      }
    }
    return List.copyOf(deployed);
  }

  /** A workflow that cannot be built or deployed keeps its deployment, so the others still start. */
  private boolean deployIfChanged(WorkflowDefinition workflowDefinition) {
    boolean deployed = false;
    try {
      final Workflow workflow = new Workflow(workflowDefinition);
      final WorkflowBpmn bpmn = toBpmn(workflow);
      if (!isDeployedAs(workflow, bpmn)) {
        deploy(workflow, bpmn, false);
        deployed = true;
      }
    } catch (RuntimeException e) {
      LOG.error(
          "Workflow '{}' could not be deployed and keeps its current deployment",
          workflowDefinition.getName(),
          e);
    }
    return deployed;
  }

  private boolean isDeployedAs(Workflow workflow, WorkflowBpmn bpmn) {
    return latestDeploymentHolds(workflow.getMainWorkflow().getWorkflowName(), bpmn.main())
        && latestDeploymentHolds(workflow.getTriggerWorkflow().getWorkflowName(), bpmn.trigger());
  }

  private boolean latestDeploymentHolds(String workflowName, byte[] bpmn) {
    final RepositoryService repositoryService = engine.current().getRepositoryService();
    return repositoryService
        .createDeploymentQuery()
        .deploymentName(workflowName)
        .orderByDeploymentTime()
        .desc()
        .listPage(0, 1)
        .stream()
        .anyMatch(
            deployment ->
                Arrays.equals(
                    bpmn, deployedBpmn(repositoryService, deployment.getId(), workflowName)));
  }

  private static byte[] deployedBpmn(
      RepositoryService repositoryService, String deploymentId, String workflowName) {
    try (InputStream bpmn =
        repositoryService.getResourceAsStream(deploymentId, bpmnResourceName(workflowName))) {
      return bpmn.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(
          "Cannot read the deployed BPMN of workflow '%s'".formatted(workflowName), e);
    }
  }

  private static String bpmnResourceName(String workflowName) {
    return "%s-workflow.bpmn20.xml".formatted(workflowName);
  }

  /**
   * Removes every deployment and running instance of the workflow, then deploys it again. The BPMN is
   * built first, so a definition that cannot be built leaves the current deployment in place.
   * The change requests the ended runs reviewed are handed back to the workflow, also when the deploy
   * fails: they then stay due until a version is deployed.
   */
  public void redeploy(WorkflowDefinition workflowDefinition) {
    Workflow workflow = new Workflow(workflowDefinition);
    WorkflowBpmn bpmn = toBpmn(workflow);
    String reason = WorkflowRemover.RUN_ENDED_BY_REDEPLOY.formatted(workflowDefinition.getName());
    WorkflowRemover.EndedRuns endedRuns = remover.deleteDeployments(workflowDefinition, reason);
    try {
      deploy(workflow, bpmn, !isMigrationContext);
    } finally {
      // After the deploy, so closing the tasks does not widen the window with no live trigger; and
      // even when the deploy fails, since the runs behind those tasks are already gone.
      ChangeRequestService.redeliverReviewsEnded(remover.closeTasksOfEndedRuns(endedRuns, reason));
    }
  }

  private void deploy(Workflow workflow, WorkflowBpmn bpmn, boolean drainOldVersions) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    ManagementService managementService = engine.current().getManagementService();

    // Before deploying, check if this is an update and handle timer jobs
    String triggerWorkflowKey = workflow.getTriggerWorkflow().getWorkflowName();
    String workflowName = workflow.getWorkflowDefinition().getName();

    // For scheduled workflows (periodicBatchEntity), cancel timer jobs to prevent duplicates
    if (workflow.getWorkflowDefinition().getTrigger() != null
        && "periodicBatchEntity".equals(workflow.getWorkflowDefinition().getTrigger().getType())) {

      try {
        // Cancel old timer jobs to prevent duplicate scheduled executions
        List<Job> timerJobs =
            managementService.createTimerJobQuery().processDefinitionKey(triggerWorkflowKey).list();

        for (Job timerJob : timerJobs) {
          LOG.info(
              "Cancelling old timer job {} for workflow {}", timerJob.getId(), triggerWorkflowKey);
          managementService.deleteJob(timerJob.getId());
        }

        // Also check for entity-specific timer jobs (e.g.,
        // TableEntityCertificationWorkflowTrigger-table)
        // These are created when workflows target specific entity types
        List<Job> allTimerJobs = managementService.createTimerJobQuery().list();
        for (Job timerJob : allTimerJobs) {
          // Get the process definition ID and extract the key
          String processDefId = timerJob.getProcessDefinitionId();
          if (processDefId != null) {
            final String jobKey =
                DeployedBpmnInspector.deployedProcessDefinitionKey(repositoryService, processDefId);
            if (jobKey.startsWith(triggerWorkflowKey + "-")) {
              LOG.info(
                  "Cancelling old entity-specific timer job {} for workflow {}",
                  timerJob.getId(),
                  jobKey);
              managementService.deleteJob(timerJob.getId());
            }
          }
        }
      } catch (Exception e) {
        LOG.warn(
            "Error cancelling old timer jobs for workflow {}: {}",
            triggerWorkflowKey,
            e.getMessage());
      }
    }

    // The new versions are deployed before the old ones are drained. Deploying a version replaces
    // the trigger's start-signal subscription with one on the new version; draining first deleted
    // the version that held the subscription before its replacement existed, so an entity event
    // handled in between started no workflow at all
    // (ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains).
    // Deploy Main Workflow
    byte[] bpmnMainWorkflowBytes = bpmn.main();
    Deployment mainDeployment =
        managementService.executeCommand(
            commandContext -> {
              DeploymentEntity deployed =
                  (DeploymentEntity)
                      repositoryService
                          .createDeployment()
                          .addBytes(
                              bpmnResourceName(workflow.getMainWorkflow().getWorkflowName()),
                              bpmnMainWorkflowBytes)
                          .name(workflow.getMainWorkflow().getWorkflowName())
                          .deploy();
              keepSuspended(workflow.getWorkflowDefinition(), deployed, commandContext);
              return deployed;
            });

    // Deploy Trigger Workflow
    byte[] bpmnTriggerWorkflowBytes = bpmn.trigger();
    Deployment triggerDeployment =
        managementService.executeCommand(
            commandContext -> {
              DeploymentEntity deployed =
                  (DeploymentEntity)
                      repositoryService
                          .createDeployment()
                          .addBytes(
                              bpmnResourceName(workflow.getTriggerWorkflow().getWorkflowName()),
                              bpmnTriggerWorkflowBytes)
                          .name(workflow.getTriggerWorkflow().getWorkflowName())
                          .deploy();
              return deployed;
            });

    // Cleanup path is skipped in migration context and in the deploy on start (deployChanged).
    // `redeployGovernanceWorkflows` in v1131 calls deploy() for every workflow_definition in a
    // tight loop, as the deploy on start does after a release that changes how workflows are built;
    // combined with a large ACT_RE_PROCDEF backlog (customers with long-running approval instances
    // accumulate tens of thousands of versions), running the drain per iteration turns migrate, or
    // a start, into a multi-hour job. Runtime user-CRUD deploys still trigger the drain below, so
    // the backlog is not orphaned — it is just deferred out of the critical path.
    if (drainOldVersions) {
      // Spared by version, not by deployment: a deploy of the same workflow that overlaps this one
      // may already have deployed a newer version, which this drain must not delete
      // (ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains).
      Map<String, Integer> deployedVersions =
          deployedVersionsByKey(
              repositoryService, Set.of(mainDeployment.getId(), triggerDeployment.getId()));
      try {
        drainOldDeploymentsForKey(
            repositoryService, managementService, triggerWorkflowKey, true, deployedVersions);
        drainOldDeploymentsForKey(
            repositoryService, managementService, workflowName, false, deployedVersions);
      } catch (Exception e) {
        LOG.warn(
            "Error draining old deployments for workflow {}: {}", workflowName, e.getMessage());
      }
    }
  }

  private static Map<String, Integer> deployedVersionsByKey(
      RepositoryService repositoryService, Set<String> deploymentIds) {
    Map<String, Integer> versions = new HashMap<>();
    for (String deploymentId : deploymentIds) {
      for (ProcessDefinition pd :
          repositoryService.createProcessDefinitionQuery().deploymentId(deploymentId).list()) {
        versions.put(pd.getKey(), pd.getVersion());
      }
    }
    return versions;
  }

  /**
   * Flowable deploys every new process-definition version active. A workflow stored as suspended
   * has its new main version suspended in the transaction that deploys it, so the trigger's filter
   * starts no run from it; the trigger versions stay active so runs already open can finish
   * (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started). They are suspended
   * by entity, as
   * Flowable's own deploy-with-activation-date does: the new rows are not flushed yet, so a query
   * in this transaction would not find them.
   * ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains
   */
  private static void keepSuspended(
      WorkflowDefinition workflowDefinition,
      DeploymentEntity deployment,
      CommandContext commandContext) {
    if (!Boolean.TRUE.equals(workflowDefinition.getSuspended())) {
      return;
    }
    // Only the main definition is suspended; the triggers stay active so open runs can finish.
    for (ProcessDefinitionEntity definition :
        deployment.getDeployedArtifacts(ProcessDefinitionEntity.class)) {
      if (workflowDefinition.getName().equals(definition.getKey())) {
        new SuspendProcessDefinitionCmd(definition, false, null, deployment.getTenantId())
            .execute(commandContext);
      }
    }
  }

  public boolean isDeployed(WorkflowDefinition wf) {
    RepositoryService repositoryService = engine.current().getRepositoryService();
    List<ProcessDefinition> processDefinitions =
        repositoryService.createProcessDefinitionQuery().processDefinitionKey(wf.getName()).list();
    return !processDefinitions.isEmpty();
  }

  public void deleteWorkflowDefinition(WorkflowDefinition wf) {
    remover.deleteWorkflowDefinition(wf);
  }

  /** Drains inactive Flowable deployments for a workflow key in bounded pages. */
  private void drainOldDeploymentsForKey(
      RepositoryService repositoryService,
      ManagementService managementService,
      String key,
      boolean useKeyLike,
      Map<String, Integer> deployedVersions) {
    RuntimeService runtimeService = engine.current().getRuntimeService();
    int offset = 0;
    while (true) {
      List<ProcessDefinition> batch =
          buildProcessDefinitionQuery(repositoryService, key, useKeyLike)
              .orderByProcessDefinitionVersion()
              .asc()
              .listPage(offset, CLEANUP_BATCH_SIZE);
      if (batch.isEmpty()) {
        break;
      }
      DeploymentCleanupResult cleanupResult =
          drainBatch(batch, repositoryService, runtimeService, managementService, deployedVersions);
      if (cleanupResult.deleted() == 0) {
        offset += batch.size();
      } else {
        offset += cleanupResult.preserved();
      }
    }
  }

  private ProcessDefinitionQuery buildProcessDefinitionQuery(
      RepositoryService repositoryService, String key, boolean useKeyLike) {
    ProcessDefinitionQuery query = repositoryService.createProcessDefinitionQuery();
    return useKeyLike ? query.processDefinitionKeyLike(key + "%") : query.processDefinitionKey(key);
  }

  private DeploymentCleanupResult drainBatch(
      List<ProcessDefinition> batch,
      RepositoryService repositoryService,
      RuntimeService runtimeService,
      ManagementService managementService,
      Map<String, Integer> deployedVersions) {
    int deleted = 0;
    int preserved = 0;
    for (ProcessDefinition pd : batch) {
      Integer deployedVersion = deployedVersions.get(pd.getKey());
      if (deployedVersion != null && pd.getVersion() >= deployedVersion) {
        preserved++;
        continue;
      }
      List<ProcessInstance> running =
          runtimeService.createProcessInstanceQuery().processDefinitionId(pd.getId()).list();
      if (running.isEmpty()) {
        try {
          // No process, nor a job of one, is deleted here: a run that commits after the check above
          // makes the foreign key refuse the deployment's delete, and finishes on its own version.
          WorkflowRemover.deleteRuntimeJobs(
              managementService, pd.getId(), job -> job.getProcessInstanceId() == null);
          repositoryService.deleteDeployment(pd.getDeploymentId(), false);
          deleted++;
        } catch (Exception e) {
          LOG.warn(
              "Error deleting deployment {} (key: {}): {}",
              pd.getDeploymentId(),
              pd.getKey(),
              e.getMessage());
        }
      } else {
        preserved++;
      }
    }
    return new DeploymentCleanupResult(deleted, preserved);
  }

  private record DeploymentCleanupResult(int deleted, int preserved) {}
}
