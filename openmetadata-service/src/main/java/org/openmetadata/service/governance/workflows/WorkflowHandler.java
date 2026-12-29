package org.openmetadata.service.governance.workflows;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.FlowableWrongDbException;
import org.flowable.common.engine.impl.el.DefaultExpressionManager;
import org.flowable.engine.ManagementService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.ProcessEngines;
import org.flowable.engine.ProcessMigrationService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.impl.cfg.StandaloneProcessEngineConfiguration;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.job.service.impl.asyncexecutor.AbstractAsyncExecutor;
import org.flowable.job.service.impl.asyncexecutor.AsyncExecutor;
import org.flowable.task.api.Task;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.configuration.WorkflowSettings;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.governance.workflows.batchapproval.BatchApprovalService;
import org.openmetadata.service.governance.workflows.bpmn.DeployedBpmnInspector;
import org.openmetadata.service.governance.workflows.deploy.WorkflowDeployer;
import org.openmetadata.service.governance.workflows.deploy.WorkflowRemover;
import org.openmetadata.service.governance.workflows.engine.ProcessEngineAccess;
import org.openmetadata.service.governance.workflows.flowable.sql.SqlMapper;
import org.openmetadata.service.governance.workflows.flowable.sql.UnlockExecutionSql;
import org.openmetadata.service.governance.workflows.flowable.sql.UnlockJobSql;
import org.openmetadata.service.governance.workflows.instance.WorkflowInstanceControl;
import org.openmetadata.service.governance.workflows.task.FlowableTaskLookup;
import org.openmetadata.service.governance.workflows.task.WorkflowTaskBridge;
import org.openmetadata.service.governance.workflows.trigger.WorkflowTriggerService;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.PriorStart;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory.PoolWorkload;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineMapper;

/**
 * Owns the Flowable engine and its lifecycle, and is the single entry point the rest of the server
 * uses for workflows. Deployment, triggering, instance control, task resolution and BPMN inspection
 * live in focused collaborators that this class delegates to; each reads the engine through {@link
 * ProcessEngineAccess}, so a settings save that replaces the engine reaches all of them at once.
 */
@Slf4j
public class WorkflowHandler {
  private ProcessEngine processEngine;
  private HikariDataSource migrationPool;
  private HikariDataSource runtimePool;
  private final Map<Object, Object> expressionMap = new HashMap<>();
  private static WorkflowHandler instance;
  @Getter private static volatile boolean initialized = false;
  private final boolean isMigrationContext;
  // Both engine pools are built from the yaml-bound factory so they inherit driver tuning,
  // timeouts and AWS RDS IAM per-connection token minting from the request pool's configuration.
  private final HikariCPDataSourceFactory dataSourceFactory;

  private final DeployedBpmnInspector bpmnInspector;
  private final WorkflowTaskBridge taskBridge;
  private final WorkflowInstanceControl instanceControl;
  private final WorkflowTriggerService triggerService;
  private final WorkflowDeployer deployer;
  private final FlowableTaskLookup taskLookup;

  // Bounded pool for Flowable's migration ProcessEngine. Flowable opens a fresh connection per
  // command in migration context; without a pool that becomes one physical TCP+auth per command,
  // which on a cloud Postgres with a session-count-throttling pooler in front (pgbouncer / RDS
  // Proxy) stalls the redeploy loop. The pool caps concurrent physical sessions and lets Flowable
  // reuse them across commands. Kept small — migration runs single-threaded and the async executor
  // is disabled in this context (see setAsyncExecutorActivate(!isMigrationContext) below).
  private static final int MIGRATION_POOL_MAX_SIZE = 10;
  private static final String MIGRATION_POOL_NAME = "flowable-migration-pool";

  private static final String RUNTIME_POOL_NAME = "flowable-runtime-pool";

  // Headroom above the async executor's worker pool for Flowable's three standing background
  // threads (async job acquisition, timer job acquisition, reset-expired-jobs) plus the history
  // cleanup job. Under-sizing here is what MAX_CONCURRENT_TASK_RESOLUTIONS in WorkflowTaskBridge
  // had to defend against: Flowable's own default is 10 connections for a 20-worker executor, so a
  // burst blocked in MyBatis popConnection past the client timeout and stranded tasks in review.
  private static final int RUNTIME_POOL_HEADROOM = 4;

  /**
   * Message name used by the Collate Policy Agent node's await event. The batch coordinator delivers
   * this message (via {@link #signalPolicyAgentResult}) to wake a parked DAR the moment its clubbed
   * run's per-policy outcomes are written — push, not poll. Shared so the BPMN builder and the
   * signal agree on the name.
   */
  public static final String POLICY_AGENT_RESULT_MESSAGE = "policyAgentResult";

  private WorkflowHandler(OpenMetadataApplicationConfig config, boolean isMigrationContext) {
    this.isMigrationContext = isMigrationContext;
    this.dataSourceFactory = config.getDataSourceFactory();
    // Collaborators read the field on every call, never a captured engine: the engine is replaced
    // whenever initializeNewProcessEngine runs.
    ProcessEngineAccess engine = () -> processEngine;
    this.taskLookup = new FlowableTaskLookup(engine);
    this.bpmnInspector = new DeployedBpmnInspector(engine, this.taskLookup);
    this.taskBridge = new WorkflowTaskBridge(engine, this.taskLookup, bpmnInspector);
    this.instanceControl = new WorkflowInstanceControl(engine, this.taskLookup);
    this.triggerService = new WorkflowTriggerService(engine);
    this.deployer =
        new WorkflowDeployer(
            engine, isMigrationContext, new WorkflowRemover(engine, this.instanceControl));
    // Carries only the database dialect: initializeNewProcessEngine builds every other setting
    // itself, and takes the connection from a pool rather than from raw JDBC settings.
    StandaloneProcessEngineConfiguration processEngineConfiguration =
        new StandaloneProcessEngineConfiguration();
    if (ConnectionType.MYSQL.label.equals(config.getDataSourceFactory().getDriverClass())) {
      processEngineConfiguration.setDatabaseType(ProcessEngineConfiguration.DATABASE_TYPE_MYSQL);
    } else {
      processEngineConfiguration.setDatabaseType(ProcessEngineConfiguration.DATABASE_TYPE_POSTGRES);
    }

    if (!isMigrationContext) {
      initializeExpressionMap(config);
    }
    initializeNewProcessEngine(processEngineConfiguration);
  }

  public void initializeExpressionMap(OpenMetadataApplicationConfig config) {
    expressionMap.put("IngestionPipelineMapper", new IngestionPipelineMapper(config));
    expressionMap.put(
        "PipelineServiceClient",
        PipelineServiceClientFactory.createPipelineServiceClient(
            config.getPipelineServiceClientConfiguration()));
  }

  private DataSource migrationDataSource(ProcessEngineConfiguration config) {
    DataSource result;
    if (config.getDataSource() != null) {
      result = config.getDataSource();
    } else {
      closeMigrationPool();
      migrationPool =
          dataSourceFactory.buildSubsystemPool(
              MIGRATION_POOL_NAME, MIGRATION_POOL_MAX_SIZE, null, PoolWorkload.LONG_STATEMENTS);
      result = migrationPool;
    }
    return result;
  }

  /**
   * Bounded pool for the runtime engine, replacing the MyBatis {@code PooledDataSource} Flowable
   * would otherwise build from raw JDBC settings. That default pool captured a static password
   * (fatal once an AWS RDS IAM token expires), reported no metrics, was never closed on shutdown,
   * and defaulted to 10 connections regardless of how many workers the executor was configured to
   * run.
   */
  private DataSource runtimeDataSource(String databaseType, int asyncExecutorMaxPoolSize) {
    int maxPoolSize = asyncExecutorMaxPoolSize + RUNTIME_POOL_HEADROOM;
    if (runtimePool == null || runtimePool.isClosed()) {
      runtimePool =
          dataSourceFactory.buildSubsystemPool(
              RUNTIME_POOL_NAME,
              maxPoolSize,
              mysqlIsolationLevel(databaseType),
              PoolWorkload.LONG_CHECKOUTS);
    } else if (runtimePool.getHikariConfigMXBean().getMaximumPoolSize() != maxPoolSize) {
      // Resized rather than rebuilt. A settings save rebuilds the engine, and closing the pool
      // underneath it would abort connections the outgoing engine is still using — and strand the
      // new engine if the rebuild then failed. Size is the only thing a settings change can move;
      // the isolation level follows the database type, which cannot change at runtime.
      LOG.info(
          "Resizing '{}' from {} to {}",
          RUNTIME_POOL_NAME,
          runtimePool.getHikariConfigMXBean().getMaximumPoolSize(),
          maxPoolSize);
      runtimePool.getHikariConfigMXBean().setMaximumPoolSize(maxPoolSize);
    }
    return runtimePool;
  }

  /**
   * MySQL defaults to REPEATABLE_READ, whose gap / next-key locks deadlock Flowable's concurrent
   * ACT_RU_* runtime writes — insert-intention locks (timer/variable inserts on a workflow advance)
   * against range locks from PROC_INST_ID_ cleanup deletes and timer-job sweeps. READ_COMMITTED
   * drops those gap locks (record locks on non-matching rows are released after the WHERE),
   * removing the cycle. It is Flowable's recommended level for MySQL and Postgres's default (which
   * this stack already runs deadlock-free); Flowable's concurrency control is optimistic (REV_
   * version columns), so it is correct at READ_COMMITTED.
   *
   * <p>Set on the pool rather than via {@code setJdbcDefaultTransactionIsolationLevel}, which
   * Flowable only applies to a pool of its own making and ignores once handed a DataSource.
   */
  private static String mysqlIsolationLevel(String databaseType) {
    return ProcessEngineConfiguration.DATABASE_TYPE_MYSQL.equals(databaseType)
        ? "TRANSACTION_READ_COMMITTED"
        : null;
  }

  /**
   * Shut the engine down, stopping its async job and async history executors.
   *
   * <p>{@code ProcessEngines.destroy()} cannot do this. It is guarded by {@code
   * ProcessEngines.isInitialized()}, which only becomes true via {@code ProcessEngines.init()};
   * these engines are built straight from a {@link StandaloneProcessEngineConfiguration}, so the
   * static registry never considers itself initialized and {@code destroy()} returns having
   * touched nothing. Closing the engine explicitly is what stops the acquisition threads — leave
   * them running and they keep polling a pool that has already been closed, logging a
   * "HikariDataSource has been closed" stack trace on every cycle.
   *
   * <p>Engine close only force-closes a MyBatis {@code PooledDataSource}, so the pool handed to it
   * here outlives this call and stays ours to close.
   */
  private void closeProcessEngine() {
    if (processEngine != null) {
      try {
        processEngine.close();
      } catch (Exception e) {
        LOG.warn("Failed to close the Flowable process engine cleanly", e);
      }
      processEngine = null;
    }
  }

  /**
   * Close the engine being replaced, once its successor is live.
   *
   * <p>Re-registering afterwards is not optional: {@code ProcessEngineImpl.close()} calls {@code
   * ProcessEngines.unregister(this)}, which removes by {@code getName()}. Both engines are named
   * {@code default}, so closing the old one evicts the entry the new one just claimed, and {@link
   * WorkflowFailureListener} — which resolves the engine via {@code
   * ProcessEngines.getDefaultProcessEngine()} — would get null from then on.
   */
  private void retireEngine(ProcessEngine previousEngine, ProcessEngine newEngine) {
    if (previousEngine == null || previousEngine == newEngine) {
      return;
    }
    keepOwnedJobsLocked(previousEngine.getProcessEngineConfiguration().getAsyncExecutor());
    keepOwnedJobsLocked(previousEngine.getProcessEngineConfiguration().getAsyncHistoryExecutor());
    try {
      previousEngine.close();
    } catch (Exception e) {
      LOG.warn("Failed to close the previous Flowable process engine cleanly", e);
    }
    ProcessEngines.registerProcessEngine(newEngine);
  }

  /**
   * Stops a retiring executor from releasing its jobs when it shuts down. The executor runs its jobs
   * on the engine's shared thread pool, so its shutdown does not wait for them: it clears the lock
   * on every job it owns at once, including jobs still running. Another server or the new engine
   * then acquires such a job and runs it a second time while the first run continues. A job left
   * locked here finishes on the retiring engine's threads, and the close waits for it, since clearing
   * the process-instance locks blocks on the rows the job holds. Server shutdown keeps the default,
   * so a stopping server still hands its jobs to the others.
   */
  static void keepOwnedJobsLocked(AsyncExecutor asyncExecutor) {
    // AsyncExecutor exposes no executor configuration; Flowable's own executors extend
    // AbstractAsyncExecutor, which holds the unlockOwnedJobs flag in a per-engine configuration.
    if (asyncExecutor instanceof AbstractAsyncExecutor executor) {
      executor.getConfiguration().setUnlockOwnedJobs(false);
    }
  }

  private void closeMigrationPool() {
    migrationPool = closePool(migrationPool);
  }

  private void closeRuntimePool() {
    runtimePool = closePool(runtimePool);
  }

  private static HikariDataSource closePool(HikariDataSource pool) {
    if (pool != null && !pool.isClosed()) {
      pool.close();
    }
    return null;
  }

  public synchronized void initializeNewProcessEngine(
      ProcessEngineConfiguration currentProcessEngineConfiguration) {
    ProcessEngine previousEngine = processEngine;
    SystemRepository systemRepository = Entity.getSystemRepository();
    WorkflowSettings workflowSettings = systemRepository.getWorkflowSettingsOrDefault();

    StandaloneProcessEngineConfiguration processEngineConfiguration =
        new StandaloneProcessEngineConfiguration();

    if (isMigrationContext) {
      processEngineConfiguration.setDataSource(
          new IdempotentDdlDataSource(migrationDataSource(currentProcessEngineConfiguration)));
    } else {
      processEngineConfiguration.setDataSource(
          runtimeDataSource(
              currentProcessEngineConfiguration.getDatabaseType(),
              workflowSettings.getExecutorConfiguration().getMaxPoolSize()));
    }
    processEngineConfiguration.setDatabaseType(currentProcessEngineConfiguration.getDatabaseType());
    processEngineConfiguration.setDatabaseSchemaUpdate(
        isMigrationContext
            ? ProcessEngineConfiguration.DB_SCHEMA_UPDATE_TRUE
            : ProcessEngineConfiguration.DB_SCHEMA_UPDATE_FALSE);
    processEngineConfiguration.setAsyncExecutorActivate(!isMigrationContext);
    processEngineConfiguration.setAsyncExecutorCorePoolSize(
        workflowSettings.getExecutorConfiguration().getCorePoolSize());
    processEngineConfiguration.setAsyncExecutorMaxPoolSize(
        workflowSettings.getExecutorConfiguration().getMaxPoolSize());
    processEngineConfiguration.setAsyncExecutorThreadPoolQueueSize(
        workflowSettings.getExecutorConfiguration().getQueueSize());
    processEngineConfiguration.setAsyncExecutorAsyncJobLockTimeInMillis(
        workflowSettings.getExecutorConfiguration().getJobLockTimeInMillis());
    processEngineConfiguration.setAsyncExecutorMaxAsyncJobsDuePerAcquisition(
        workflowSettings.getExecutorConfiguration().getTasksDuePerAcquisition());
    processEngineConfiguration.setAsyncExecutorDefaultAsyncJobAcquireWaitTime(
        workflowSettings.getExecutorConfiguration().getAsyncJobAcquisitionInterval());
    processEngineConfiguration.setAsyncExecutorDefaultTimerJobAcquireWaitTime(
        workflowSettings.getExecutorConfiguration().getTimerJobAcquisitionInterval());
    processEngineConfiguration.setAsyncHistoryEnabled(true);
    processEngineConfiguration.setEnableHistoryCleaning(!isMigrationContext);
    processEngineConfiguration.setCleanInstancesEndedAfter(
        Duration.ofDays(
            workflowSettings.getHistoryCleanUpConfiguration().getCleanAfterNumberOfDays()));
    processEngineConfiguration.setHistoryCleaningTimeCycleConfig(
        workflowSettings.getHistoryCleanUpConfiguration().getTimeCycleConfig());

    // Add Expression Manager
    processEngineConfiguration.setExpressionManager(new DefaultExpressionManager(expressionMap));

    // Add Global Failure Listener + per-job ThreadLocal cleanup for the async executor pool
    processEngineConfiguration.setEventListeners(
        List.of(new WorkflowFailureListener(), new WorkflowThreadCleanupListener()));

    boolean engineBuilt = false;
    try {
      // Into a local, published only once it is actually usable. Assigning the field up front
      // meant a failed rebuild (a brief database failover is enough) left processEngine null, and
      // since getProcessEngineConfiguration() then returns null, every later save failed too —
      // the pod stayed broken until restart where previously the old engine had kept serving.
      ProcessEngine newEngine = processEngineConfiguration.buildProcessEngine();
      this.processEngine = newEngine;
      engineBuilt = true;
      retireEngine(previousEngine, newEngine);
    } catch (FlowableWrongDbException e) {
      String hint =
          isMigrationContext
              ? String.format(
                  "Flowable schema version mismatch during migration: DB has '%s', library expects '%s'. "
                      + "Re-running migrate should auto-heal any partial upgrade.",
                  e.getDbVersion(), e.getLibraryVersion())
              : String.format(
                  "Flowable schema not initialized or at unexpected version (DB: '%s', expected: '%s'). "
                      + "Run `openmetadata-ops.sh migrate` before starting the server.",
                  e.getDbVersion(), e.getLibraryVersion());
      throw new IllegalStateException(hint, e);
    } finally {
      // If buildProcessEngine() throws (FlowableWrongDbException or any other runtime failure),
      // the migration pool created by migrationDataSource() above owns Hikari housekeeping threads
      // and any physical connections it has already opened. Release them before the exception
      // propagates so a failed migrate CLI does not linger with open sessions.
      if (!engineBuilt) {
        closeMigrationPool();
        // Only when nothing is left serving. On a rebuild the outgoing engine is still running
        // and still borrowing from this pool.
        if (previousEngine == null) {
          closeRuntimePool();
        }
      }
    }

    // Add SqlMapper
    processEngine
        .getProcessEngineConfiguration()
        .getDbSqlSessionFactory()
        .getSqlSessionFactory()
        .getConfiguration()
        .addMapper(SqlMapper.class);
  }

  public static void initialize(OpenMetadataApplicationConfig config) {
    initialize(config, false);
  }

  public static synchronized void initialize(
      OpenMetadataApplicationConfig config, boolean isMigrationContext) {
    if (!initialized) {
      instance = new WorkflowHandler(config, isMigrationContext);
      initialized = true;
    } else if (initialized && instance.isMigrationContext && !isMigrationContext) {
      // Transitioning from migration mode to runtime mode
      LOG.info("Transitioning WorkflowHandler from migration mode to runtime mode");
      instance.closeProcessEngine();
      instance.closeMigrationPool();
      instance.closeRuntimePool();
      instance = new WorkflowHandler(config, false);
    } else {
      LOG.info("WorkflowHandler already initialized in correct mode.");
    }
  }

  public static WorkflowHandler getInstance() {
    if (initialized) {
      return instance;
    }
    throw new UnhandledServerException("WorkflowHandler is not initialized.");
  }

  /**
   * Stop the engine and release its connection pool. Without this the async executor's threads and
   * every connection the engine holds outlive a graceful shutdown, which leaks a pool per restart
   * in embedded and test contexts and holds database sessions open past the point the process
   * claims to have stopped.
   */
  public static synchronized void shutDown() {
    if (instance != null) {
      instance.closeProcessEngine();
      instance.closeMigrationPool();
      instance.closeRuntimePool();
      instance = null;
      initialized = false;
    }
  }

  /** Whether this process is running a database migration rather than serving the application. */
  public static boolean isMigrationContext() {
    return initialized && instance.isMigrationContext;
  }

  public ProcessEngineConfiguration getProcessEngineConfiguration() {
    if (processEngine != null) {
      return processEngine.getProcessEngineConfiguration();
    } else {
      return null;
    }
  }

  /** The main and trigger BPMN documents of a workflow, built before anything is undeployed. */
  public record WorkflowBpmn(byte[] main, byte[] trigger) {}

  public enum TaskResolutionOutcome {
    COMPLETED,
    STAGE_ADVANCED,
    WAITING_FOR_VOTES,
    RESOLUTION_FAILED,
    PROCESS_FAILED
  }

  public record ApprovalTaskContext(
      String processInstanceId, String nodeName, List<String> voters) {}

  public static WorkflowBpmn toBpmn(Workflow workflow) {
    return WorkflowDeployer.toBpmn(workflow);
  }

  public void deploy(Workflow workflow) {
    deployer.deploy(workflow);
  }

  /**
   * Deploys each workflow whose BPMN, built by this server from its stored definition, differs from
   * its latest deployment (ADR:2026-11-23-a-changed-workflow-is-deployed-when-the-server-starts).
   *
   * @return the names of the workflows deployed
   */
  public List<String> deployChanged(List<WorkflowDefinition> workflowDefinitions) {
    return deployer.deployChanged(workflowDefinitions);
  }

  public void redeploy(WorkflowDefinition workflowDefinition) {
    deployer.redeploy(workflowDefinition);
  }

  public boolean isDeployed(WorkflowDefinition wf) {
    return deployer.isDeployed(wf);
  }

  public void deleteWorkflowDefinition(WorkflowDefinition wf) {
    deployer.deleteWorkflowDefinition(wf);
  }

  public boolean validateWorkflowDefinition(String workflowDefinition) {
    return DeployedBpmnInspector.validateWorkflowDefinition(workflowDefinition);
  }

  public ProcessInstance triggerByKey(
      String processDefinitionKey, String businessKey, Map<String, Object> variables) {
    return triggerService.triggerByKey(processDefinitionKey, businessKey, variables);
  }

  public void triggerWithRequiredSignal(String signal, Map<String, Object> variables) {
    triggerService.triggerWithRequiredSignal(signal, variables);
  }

  public void triggerWithSignal(String signal, Map<String, Object> variables) {
    triggerService.triggerWithSignal(signal, variables);
  }

  public boolean triggerWorkflow(String workflowName) {
    return triggerService.triggerWorkflow(workflowName);
  }

  /**
   * Not wired, deliberately. Added by #20421 to free, on startup, the jobs of a server that died
   * mid-job once their lock time was raised to 15 days; #20984 removed the call. It clears the lock
   * of every job in the cluster, including jobs running right now on healthy servers, which another
   * server then runs a second time. Wiring it needs it narrowed to the locks of servers known dead.
   */
  private void unlockJobsOnStartup() {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    ManagementService managementService = processEngine.getManagementService();

    List<Execution> executions = runtimeService.createExecutionQuery().list();
    for (Execution execution : executions) {
      processEngine
          .getManagementService()
          .executeCustomSql(new UnlockExecutionSql(execution.getId()));
    }
    List<Job> jobs = managementService.createJobQuery().locked().list();
    for (Job job : jobs) {
      processEngine.getManagementService().executeCustomSql(new UnlockJobSql(job.getId()));
    }
  }

  public void setCustomTaskId(String taskId, UUID customTaskId) {
    taskBridge.setCustomTaskId(taskId, customTaskId);
  }

  public void setProcessVariable(UUID customTaskId, String name, Object value) {
    taskBridge.setProcessVariable(customTaskId, name, value);
  }

  public Map<String, Map<String, Object>> getRunningInstanceVariables() {
    return taskBridge.getRunningInstanceVariables();
  }

  public void setProcessInstanceVariable(String instanceId, String variableName, Object value) {
    taskBridge.setProcessInstanceVariable(instanceId, variableName, value);
  }

  public String getParentActivityId(String executionId) {
    return taskBridge.getParentActivityId(executionId);
  }

  public String getTaskNode(UUID customTaskId) {
    return taskBridge.getTaskNode(customTaskId);
  }

  /**
   * The processes waiting on a task: those holding its Flowable user task, or, for a batch approval
   * task, which has none, the batches that added its items.
   */
  public List<String> findTaskProcessInstanceIds(UUID customTaskId) {
    List<String> processes = taskBridge.findTaskProcessInstanceIds(customTaskId);
    return processes.isEmpty()
        ? new BatchApprovalService().waitingBatches(customTaskId)
        : processes;
  }

  public Map<String, Object> transformToNodeVariables(
      UUID customTaskId, Map<String, Object> variables) {
    return taskBridge.transformToNodeVariables(customTaskId, variables);
  }

  public boolean resolveTask(UUID taskId) {
    return taskBridge.resolveTask(taskId);
  }

  public boolean resolveTask(UUID customTaskId, Map<String, Object> variables) {
    return taskBridge.resolveTask(customTaskId, variables);
  }

  public ApprovalTaskContext approvalTaskContext(UUID customTaskId) {
    return taskBridge.approvalTaskContext(customTaskId);
  }

  public PriorStart priorApprovalStart(UUID customTaskId, EntityInterface<?> entity) {
    return taskBridge.priorApprovalStart(customTaskId, entity);
  }

  public TaskResolutionOutcome resolveTaskOutcome(
      UUID customTaskId, Map<String, Object> variables) {
    return taskBridge.resolveTaskOutcome(customTaskId, variables);
  }

  public TaskResolutionOutcome taskResolutionOutcome(final String processInstanceId) {
    return taskBridge.taskResolutionOutcome(processInstanceId);
  }

  public List<TaskReviewVote> recordedReviewVotes(
      final String processInstanceId, final UUID taskId) {
    return taskBridge.recordedReviewVotes(processInstanceId, taskId);
  }

  public Optional<OntologyWorkflowDecision> completedOntologyDecision(
      final String processInstanceId) {
    return taskBridge.completedOntologyDecision(processInstanceId);
  }

  public boolean isTaskStillOpen(UUID customTaskId) {
    return taskBridge.isTaskStillOpen(customTaskId);
  }

  public boolean hasActiveRuntimeTask(UUID customTaskId) {
    return taskBridge.hasActiveRuntimeTask(customTaskId);
  }

  public boolean isAwaitingAdditionalVotes(UUID customTaskId) {
    return taskBridge.isAwaitingAdditionalVotes(customTaskId);
  }

  public UUID getRuntimeWorkflowInstanceId(UUID customTaskId) {
    return taskBridge.getRuntimeWorkflowInstanceId(customTaskId);
  }

  public boolean hasMultiApprovalSupport(UUID customTaskId) {
    return taskBridge.hasMultiApprovalSupport(customTaskId);
  }

  public void terminateTaskProcessInstance(UUID customTaskId, String reason) {
    instanceControl.terminateTaskProcessInstance(customTaskId, reason);
  }

  public void cancelInstancesForEntity(UUID entityId, String reason) {
    instanceControl.cancelInstancesForEntity(entityId, reason);
  }

  public void cancelInstancesForEntities(Collection<UUID> entityIds, String reason) {
    instanceControl.cancelInstancesForEntities(entityIds, reason);
  }

  public void signalPolicyAgentResult(String processInstanceId) {
    instanceControl.signalPolicyAgentResult(processInstanceId);
  }

  /** See {@link DeployedBpmnInspector#processDefinitionKey}. */
  public static String getProcessDefinitionKeyFromId(final String processDefinitionId) {
    return DeployedBpmnInspector.processDefinitionKey(runningProcessEngine(), processDefinitionId);
  }

  static String deployedProcessDefinitionKey(
      final RepositoryService repositoryService, final String processDefinitionId) {
    return DeployedBpmnInspector.deployedProcessDefinitionKey(
        repositoryService, processDefinitionId);
  }

  /** Null before the engine starts, and between closing one engine and starting the next. */
  private static ProcessEngine runningProcessEngine() {
    final WorkflowHandler handler = initialized ? instance : null;
    return handler == null ? null : handler.processEngine;
  }

  public String getExpectedResultForSubprocess(
      String processDefinitionId, String sourceElementId, boolean positive) {
    return bpmnInspector.getExpectedResultForSubprocess(
        processDefinitionId, sourceElementId, positive);
  }

  public String getExpectedResultForActiveTask(UUID customTaskId, boolean positive) {
    return bpmnInspector.getExpectedResultForActiveTask(customTaskId, positive);
  }

  public void updateBusinessKey(String processInstanceId, UUID workflowInstanceBusinessKey) {
    instanceControl.updateBusinessKey(processInstanceId, workflowInstanceBusinessKey);
  }

  public String getProcessBusinessKey(String processInstanceId) {
    return instanceControl.getProcessBusinessKey(processInstanceId);
  }

  public boolean hasProcessInstanceFinished(String processInstanceId) {
    return instanceControl.hasProcessInstanceFinished(processInstanceId);
  }

  public boolean isActivityWithVariableExecuting(
      String activityName, String variableName, Object expectedValue) {
    return instanceControl.isActivityWithVariableExecuting(
        activityName, variableName, expectedValue);
  }

  public boolean isWorkflowSuspended(String workflowName) {
    return instanceControl.isWorkflowSuspended(workflowName);
  }

  /**
   * Whether a trigger may skip starting a run because the workflow is suspended. False before the
   * engine starts, so a trigger evaluated outside a running server keeps its filter result.
   */
  public static boolean stopsNewRuns(String workflowName) {
    return initialized && instance.isMainWorkflowSuspended(workflowName);
  }

  /** Whether new runs of the workflow are stopped: its latest main definition is suspended. */
  public boolean isMainWorkflowSuspended(String workflowName) {
    return instanceControl.isMainWorkflowSuspended(workflowName);
  }

  /** Whether the workflow has a run in progress, in its main process or in one of its triggers. */
  public boolean hasOpenRuns(String workflowName) {
    return instanceControl.hasOpenRuns(workflowName);
  }

  public long countWorkingBatches(String runId, String mainWorkflowName) {
    return instanceControl.countWorkingBatches(runId, mainWorkflowName);
  }

  public boolean hasEarlierOpenRun(String triggerProcessKey) {
    return instanceControl.hasEarlierOpenRun(triggerProcessKey);
  }

  public boolean isRunAddingBatches(String runId, String mainWorkflowName) {
    return instanceControl.isRunAddingBatches(runId, mainWorkflowName);
  }

  public void deliverBatchDecision(String batchProcessInstanceId) {
    instanceControl.deliverBatchDecision(batchProcessInstanceId);
  }

  public void suspendWorkflow(String workflowName) {
    instanceControl.suspendWorkflow(workflowName);
  }

  public void resumeWorkflow(String workflowName) {
    instanceControl.resumeWorkflow(workflowName);
  }

  public void terminateWorkflow(String workflowName) {
    instanceControl.terminateWorkflow(workflowName);
  }

  /** Returns whether the run's process is gone: deleted now, or already ended before. */
  public boolean terminateWorkflowInstance(
      UUID workflowInstanceId, String mainWorkflowName, String reason) {
    return instanceControl.terminateWorkflowInstance(workflowInstanceId, mainWorkflowName, reason);
  }

  public void closeTaskOfRolledBackStep(UUID taskId, UUID workflowInstanceId) {
    instanceControl.closeTaskOfRolledBackStep(taskId, workflowInstanceId);
  }

  /** Only the active registration workflow can bind this task to its target asset. */
  public boolean isActiveRegistryReview(UUID taskId, UUID runId, UUID assetId) {
    return taskLookup.isActiveReviewOf(AIAssetApprovalWorkflow.NAME, taskId, runId, assetId);
  }

  /** The runtime task that holds the OM task, or null when no runtime task waits on it. */
  Task flowableTaskOf(UUID customTaskId) {
    return taskLookup.getTaskFromCustomTaskId(customTaskId);
  }

  public void endWorkflowInstance(
      UUID workflowInstanceId, WorkflowInstance.WorkflowStatus status, String reason) {
    instanceControl.endWorkflowInstance(workflowInstanceId, status, reason);
  }

  public RuntimeService getRuntimeService() {
    return processEngine.getRuntimeService();
  }

  TaskService getTaskService() {
    return processEngine.getTaskService();
  }

  static Integer parseThresholdValue(Object value) {
    return WorkflowTaskBridge.parseThresholdValue(value);
  }

  public ManagementService getManagementService() {
    return processEngine.getManagementService();
  }

  public RepositoryService getRepositoryService() {
    return processEngine.getRepositoryService();
  }

  public ProcessMigrationService getProcessMigrationService() {
    return processEngine.getProcessMigrationService();
  }
}
