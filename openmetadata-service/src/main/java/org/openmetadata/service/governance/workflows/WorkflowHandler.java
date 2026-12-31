package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.governance.workflows.Workflow.APPROVE_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.LEGACY_APPROVE_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.LEGACY_REJECT_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.REJECTED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.REJECTION_COMMENT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.REJECT_CONDITION;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_INSTANCE_EXECUTION_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getMainWorkflowDefinitionNameFromTriggerProcess;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import com.zaxxer.hikari.HikariDataSource;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.exceptions.PersistenceException;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.api.FlowableWrongDbException;
import org.flowable.common.engine.impl.el.DefaultExpressionManager;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.HistoryService;
import org.flowable.engine.ManagementService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.ProcessEngines;
import org.flowable.engine.ProcessMigrationService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.engine.impl.cfg.StandaloneProcessEngineConfiguration;
import org.flowable.engine.impl.cmd.SuspendProcessDefinitionCmd;
import org.flowable.engine.impl.persistence.entity.DeploymentEntity;
import org.flowable.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.repository.ProcessDefinitionQuery;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.NativeProcessInstanceQuery;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.job.service.impl.asyncexecutor.AbstractAsyncExecutor;
import org.flowable.job.service.impl.asyncexecutor.AsyncExecutor;
import org.flowable.task.api.Task;
import org.flowable.task.api.TaskQuery;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.configuration.WorkflowSettings;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.WorkflowTriggerInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.governance.workflows.flowable.MainWorkflow;
import org.openmetadata.service.governance.workflows.flowable.sql.SqlMapper;
import org.openmetadata.service.governance.workflows.flowable.sql.UnlockExecutionSql;
import org.openmetadata.service.governance.workflows.flowable.sql.UnlockJobSql;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.PriorStart;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle.ReviewedRange;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory.PoolWorkload;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineMapper;
import org.openmetadata.service.tasks.TaskReviewVotes;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;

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
  // cleanup job. Under-sizing here is what MAX_CONCURRENT_TASK_RESOLUTIONS below had to defend
  // against: Flowable's own default is 10 connections for a 20-worker executor, so a burst blocked
  // in MyBatis popConnection past the client timeout and stranded tasks in review.
  private static final int RUNTIME_POOL_HEADROOM = 4;

  // Page size for draining stale ACT_RE_PROCDEF versions during runtime redeploy. Each
  // save-workflow
  // touches at most two keys (trigger + main), and each key can have thousands of accumulated
  // versions on long-lived deployments. Fetching them one page at a time keeps memory bounded and
  // lets the loop stop cleanly the moment the backlog for THIS key is fully drained.
  private static final int CLEANUP_BATCH_SIZE = 100;

  // Max entity ids per native lookup when cancelling running instances during a bulk hard-delete.
  // Keeps the IN list inside driver parameter limits (Postgres caps at 32767 bind params).
  private static final int CANCEL_BATCH_SIZE = 100;

  /** Why the runs and tasks of a redeployed workflow ended; takes the workflow name. */
  static final String RUN_ENDED_BY_REDEPLOY = "Workflow '%s' was redeployed, which ended this run";

  private static final String STEP_ROLLED_BACK =
      "The workflow step that opened this task was rolled back";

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

  /** Why the runs and tasks of a deleted workflow ended; takes the workflow name. */
  static final String RUN_ENDED_BY_DELETE = "Workflow '%s' was deleted, which ended this run";

  /**
   * Message name used by the Collate Policy Agent node's await event. The batch coordinator delivers
   * this message (via {@link #signalPolicyAgentResult}) to wake a parked DAR the moment its clubbed
   * run's per-policy outcomes are written — push, not poll. Shared so the BPMN builder and the
   * signal agree on the name.
   */
  public static final String POLICY_AGENT_RESULT_MESSAGE = "policyAgentResult";

  // Admission control for synchronous task resolutions. Flowable runs its own bounded connection
  // pool; an unbounded approval burst calling taskService.complete() concurrently stampedes that
  // pool — excess threads block in MyBatis popConnection past the client timeout and strand tasks
  // in
  // review. A fair semaphore sized BELOW the Flowable pool lets excess approvals queue efficiently
  // (in-JVM, FIFO) and drain in order, so the pool is never exhausted and other workflows keep
  // their
  // connections. This bounds the failure mode from catastrophic pool-stampede to graceful queueing;
  // it does not add capacity (a finite pool always has a ceiling) — it makes the existing capacity
  // usable without the popConnection pathology.
  private static final int MAX_CONCURRENT_TASK_RESOLUTIONS = 8;
  private final Semaphore taskResolutionPermits =
      new Semaphore(MAX_CONCURRENT_TASK_RESOLUTIONS, true);

  private WorkflowHandler(OpenMetadataApplicationConfig config, boolean isMigrationContext) {
    this.isMigrationContext = isMigrationContext;
    this.dataSourceFactory = config.getDataSourceFactory();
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
    final RepositoryService repositoryService = processEngine.getRepositoryService();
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
    String reason = RUN_ENDED_BY_REDEPLOY.formatted(workflowDefinition.getName());
    EndedRuns endedRuns = deleteDeployments(workflowDefinition, reason);
    try {
      deploy(workflow, bpmn, !isMigrationContext);
    } finally {
      // After the deploy, so closing the tasks does not widen the window with no live trigger; and
      // even when the deploy fails, since the runs behind those tasks are already gone.
      ChangeRequestService.redeliverReviewsEnded(closeTasksOfEndedRuns(endedRuns, reason));
    }
  }

  private void deploy(Workflow workflow, WorkflowBpmn bpmn, boolean drainOldVersions) {
    RepositoryService repositoryService = processEngine.getRepositoryService();
    ManagementService managementService = processEngine.getManagementService();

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
            final String jobKey = deployedProcessDefinitionKey(repositoryService, processDefId);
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
   * (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started). They are suspended by entity, as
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
    RepositoryService repositoryService = processEngine.getRepositoryService();
    List<ProcessDefinition> processDefinitions =
        repositoryService.createProcessDefinitionQuery().processDefinitionKey(wf.getName()).list();
    return !processDefinitions.isEmpty();
  }

  /**
   * Deletes every deployment and running process of the workflow. The runs those processes belong
   * to are recorded as CANCELLED, and the tasks they had open and still undecided are closed, so no
   * open task is left waiting on a process that no longer exists
   * (ADR:2026-12-18-a-workflow-redeploy-closes-the-tasks-of-the-runs-it-ends).
   */
  public void deleteWorkflowDefinition(WorkflowDefinition wf) {
    String reason = RUN_ENDED_BY_DELETE.formatted(wf.getName());
    closeTasksOfEndedRuns(deleteDeployments(wf, reason), reason);
  }

  /**
   * Deletes every deployment and running process of the workflow, recording the runs those processes
   * belong to as CANCELLED with {@code reason}. Returns the ended runs, whose tasks the caller closes.
   */
  private EndedRuns deleteDeployments(WorkflowDefinition wf, String reason) {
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
    RepositoryService repositoryService = processEngine.getRepositoryService();
    ManagementService managementService = processEngine.getManagementService();

    List<ProcessDefinition> processDefinitions =
        repositoryService.createProcessDefinitionQuery().processDefinitionKey(wf.getName()).list();

    String triggerWorkflowId = getTriggerWorkflowId(wf.getName());
    List<ProcessDefinition> triggerProcessDefinitions =
        repositoryService
            .createProcessDefinitionQuery()
            .processDefinitionKeyLike(triggerWorkflowId + "%")
            .list();

    // For workflow deletion: Force delete ALL instances and cleanup everything. The triggers go
    // first: deleting a main process on its own completes the trigger's call to it, and the trigger
    // would carry on, a periodic batch to its next batch.
    RuntimeService runtimeService = processEngine.getRuntimeService();
    Set<String> deploymentsToDelete = new HashSet<>();
    boolean deleted = true;
    try {
      for (ProcessDefinition pd : triggerProcessDefinitions) {
        List<ProcessInstance> runningInstances =
            runtimeService.createProcessInstanceQuery().processDefinitionId(pd.getId()).list();
        if (!runningInstances.isEmpty()) {
          LOG.info(
              "Force deleting {} running instances for trigger workflow {} (deletion requested)",
              runningInstances.size(),
              pd.getKey());
        }
        deleted &= deleteRuntimeJobs(managementService, pd.getId(), job -> true);
        deleted &= deleteProcessInstances(runningInstances, reason, endedRuns);
        deploymentsToDelete.add(pd.getDeploymentId());
      }
      for (ProcessDefinition pd : processDefinitions) {
        List<ProcessInstance> runningInstances =
            runtimeService.createProcessInstanceQuery().processDefinitionId(pd.getId()).list();
        if (!runningInstances.isEmpty()) {
          LOG.info(
              "Force deleting {} running instances for workflow definition {} (deletion requested)",
              runningInstances.size(),
              pd.getKey());
        }
        deleted &= deleteRuntimeJobs(managementService, pd.getId(), job -> true);
        deleted &= deleteProcessInstances(runningInstances, reason, endedRuns);
        deploymentsToDelete.add(pd.getDeploymentId());
      }
    } catch (Exception e) {
      deleted = false;
      LOG.warn("Error cleaning up runtime jobs for workflow {}: {}", wf.getName(), e.getMessage());
    }

    // Second: Delete deployments (with individual error handling)
    for (String deploymentId : deploymentsToDelete) {
      try {
        LOG.info("Deleting deployment: {}", deploymentId);
        repositoryService.deleteDeployment(deploymentId, false);
      } catch (Exception e) {
        deleted = false;
        LOG.warn(
            "Error deleting deployment {} for workflow {}: {}",
            deploymentId,
            wf.getName(),
            e.getMessage());
      }
    }
    return deleted;
  }

  /**
   * Closes a task whose Flowable command rolled back: the user task that would wait on it was never
   * saved. When the run itself is not there, because its start rolled back or a redeploy ended it,
   * the run is recorded as CANCELLED and the change request it reviewed is handed back to the
   * workflow. A run that is there repeats the step and opens a task of its own.
   */
  public void closeTaskOfRolledBackStep(UUID taskId, UUID workflowInstanceId) {
    boolean runEnded = workflowInstanceId != null && !hasLiveProcess(workflowInstanceId.toString());
    LOG.info("Closing task {} of run {}, whose step rolled back", taskId, workflowInstanceId);
    workflowTaskCloser()
        .closeUndecidedTasks(
            List.of(taskId), WorkflowEventConsumer.GOVERNANCE_BOT, STEP_ROLLED_BACK);
    if (runEnded) {
      endWorkflowInstance(
          workflowInstanceId, WorkflowInstance.WorkflowStatus.CANCELLED, STEP_ROLLED_BACK);
      ChangeRequestService.redeliverReviewsEnded(List.of(taskId));
    }
  }

  /**
   * The tasks each process a delete ends has open, keyed by process instance id so only the tasks of
   * processes the delete actually removed are closed.
   */
  private record EndedRuns(Map<String, List<UUID>> openTaskIdsByProcess) {}

  /**
   * Deletes {@code processes} one at a time, each with the trigger that called it and right after its
   * open tasks were read, and records its run as CANCELLED once it is gone. A process that finished
   * meanwhile keeps its own end. One that cannot be deleted, such as a process another thread is
   * moving on, stays as it is and does not stop the others. Returns false when one was left.
   */
  private boolean deleteProcessInstances(
      List<ProcessInstance> processes, String reason, EndedRuns endedRuns) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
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
    WorkflowTaskCloser taskCloser = workflowTaskCloser();
    Stream.concat(
            Stream.of(processInstanceId),
            processEngine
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
    if (businessKey != null && !hasLiveProcess(businessKey)) {
      endWorkflowInstanceForBusinessKey(
          businessKey, WorkflowInstance.WorkflowStatus.CANCELLED, reason);
    }
  }

  private boolean hasLiveProcess(String businessKey) {
    return processEngine
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processInstanceBusinessKey(businessKey)
            .count()
        > 0;
  }

  // Closed only once the processes are gone, so a process a failed delete left running keeps its
  // tasks open and approvable. Best effort: the workflow is already deleted or deployed by now, and
  // a failure here must not undo that.
  private List<UUID> closeTasksOfEndedRuns(EndedRuns endedRuns, String reason) {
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
      workflowTaskCloser()
          .closeUndecidedTasks(openTaskIds, WorkflowEventConsumer.GOVERNANCE_BOT, reason);
    }
    return openTaskIds;
  }

  private Set<String> processesStillRunning(Set<String> processInstanceIds) {
    Set<String> running = new HashSet<>();
    if (!processInstanceIds.isEmpty()) {
      processEngine
          .getRuntimeService()
          .createProcessInstanceQuery()
          .processInstanceIds(processInstanceIds)
          .list()
          .forEach(process -> running.add(process.getId()));
    }
    return running;
  }

  private WorkflowTaskCloser workflowTaskCloser() {
    return new WorkflowTaskCloser(
        processEngine.getTaskService(), (TaskRepository) Entity.getEntityRepository(Entity.TASK));
  }

  /** Deletes the jobs of the definition that {@code included} takes; false when one was left. */
  private static boolean deleteRuntimeJobs(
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

  /** Drains inactive Flowable deployments for a workflow key in bounded pages. */
  private void drainOldDeploymentsForKey(
      RepositoryService repositoryService,
      ManagementService managementService,
      String key,
      boolean useKeyLike,
      Map<String, Integer> deployedVersions) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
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
          deleteRuntimeJobs(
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

  public ProcessInstance triggerByKey(
      String processDefinitionKey, String businessKey, Map<String, Object> variables) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    RepositoryService repositoryService = processEngine.getRepositoryService();
    LOG.debug(
        "[WorkflowTrigger] START: processKey='{}' businessKey='{}' variables={}",
        processDefinitionKey,
        businessKey,
        variables);
    try {
      // Always use the latest version of the process definition
      ProcessDefinition latestDefinition =
          repositoryService
              .createProcessDefinitionQuery()
              .processDefinitionKey(processDefinitionKey)
              .latestVersion()
              .singleResult();

      if (latestDefinition == null) {
        throw new IllegalStateException(
            String.format("No process definition found for key: %s", processDefinitionKey));
      }

      LOG.debug(
          "[WorkflowTrigger] Using latest version {} of process '{}'",
          latestDefinition.getVersion(),
          processDefinitionKey);
      // The trigger stays active while its workflow is suspended, so a manual start is refused
      // here, as Flowable refused it when the trigger itself was suspended.
      String mainWorkflow = getMainWorkflowDefinitionNameFromTriggerProcess(processDefinitionKey);
      if (!mainWorkflow.equals(processDefinitionKey) && isMainWorkflowSuspended(mainWorkflow)) {
        throw new FlowableException(
            "Cannot start process instance. Workflow %s is suspended".formatted(mainWorkflow));
      }

      // Start process instance using the specific process definition ID (ensures latest version).
      // Flowable bulk-inserts process variables into ACT_RU_VARIABLE in its own transaction; under
      // concurrent workflow starts these inserts can lose a deadlock race on InnoDB. The start is a
      // self-contained Flowable command, so DeadlockRetry safely replays it in a fresh transaction.
      // Each attempt gets a fresh copy of the variables so a retry never inherits in-memory
      // mutations from a rolled-back attempt.
      ProcessInstance instance =
          DeadlockRetry.execute(
              () ->
                  runtimeService.startProcessInstanceById(
                      latestDefinition.getId(), businessKey, new LinkedHashMap<>(variables)));
      LOG.debug(
          "[WorkflowTrigger] SUCCESS: processKey='{}' version='{}' instanceId='{}' businessKey='{}'",
          processDefinitionKey,
          latestDefinition.getVersion(),
          instance.getId(),
          businessKey);
      return instance;
    } catch (Exception e) {
      LOG.error(
          "[WorkflowTrigger] FAILED: processKey='{}' businessKey='{}' error='{}'",
          processDefinitionKey,
          businessKey,
          e.getMessage(),
          e);
      throw e;
    }
  }

  /**
   * Signals are delivered synchronously, so the whole workflow — filters, attribute gates, status
   * transitions — runs inline on the caller's thread. Those gates decide whether an entity gets an
   * approval task at all, so they read fresh rather than trusting an in-process cache that a write on
   * another node may not have invalidated.
   */
  /**
   * Sends {@code signal} to the one workflow that listens for it. Flowable treats a signal nobody
   * listens for as delivered, so a missing listener (workflow not yet deployed with this signal) is
   * reported as a failure the caller can retry. So is a redeploy that deletes the workflow's version
   * during the delivery and has not deployed the new one yet.
   */
  public void triggerWithRequiredSignal(String signal, Map<String, Object> variables) {
    if (activeSignalListeners(signal) == 0) {
      throw new IllegalStateException("No active workflow listens for signal %s".formatted(signal));
    }
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      signalDispatcher().dispatchRequired(signal, variables);
    }
  }

  // A suspended workflow keeps its start subscription but starts nothing from it, so only
  // subscriptions that take the signal count, and a request sent meanwhile is retried until resume.
  private long activeSignalListeners(String signal) {
    RepositoryService repositoryService = processEngine.getRepositoryService();
    return processEngine
        .getRuntimeService()
        .createEventSubscriptionQuery()
        .eventType("signal")
        .eventName(signal)
        .list()
        .stream()
        .filter(
            subscription -> {
              ProcessDefinition definition =
                  repositoryService
                      .createProcessDefinitionQuery()
                      .processDefinitionId(subscription.getProcessDefinitionId())
                      .singleResult();
              return definition != null
                  && WorkflowSignalDispatcher.takesSignal(
                      repositoryService, subscription, definition);
            })
        .count();
  }

  public void triggerWithSignal(String signal, Map<String, Object> variables) {
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      signalDispatcher().dispatch(signal, variables);
    }
  }

  private WorkflowSignalDispatcher signalDispatcher() {
    return new WorkflowSignalDispatcher(
        processEngine.getRuntimeService(), processEngine.getRepositoryService());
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
    TaskService taskService = processEngine.getTaskService();
    taskService.setVariable(taskId, "customTaskId", customTaskId.toString());
  }

  /**
   * Set a workflow variable at process instance scope with its raw (non-namespaced)
   * name, matching the convention used by {@link
   * org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver#buildWorkflowStartVariables}.
   *
   * <p>Used for cross-stage inputs like {@code taskAssignees} and {@code taskReviewers}
   * that {@code SetApprovalAssigneesImpl} reads via {@code execution.getVariable(name)}.
   * Variables passed through {@link #transformToNodeVariables(UUID, Map)} are prefixed
   * with the current stage name and become invisible to that reader, so this method
   * provides a separate path for setting them during a mid-workflow transition.
   */
  public void setProcessVariable(UUID customTaskId, String name, Object value) {
    Optional<Task> oTask = Optional.ofNullable(getTaskFromCustomTaskId(customTaskId));
    if (oTask.isPresent()) {
      processEngine.getTaskService().setVariable(oTask.get().getId(), name, value);
      LOG.debug(
          "[WorkflowHandler] setProcessVariable: customTaskId='{}', name='{}', value='{}'",
          customTaskId,
          name,
          value);
    } else {
      LOG.warn(
          "[WorkflowHandler] setProcessVariable: no Flowable task for customTaskId='{}'",
          customTaskId);
    }
  }

  /**
   * Snapshot of every running process instance keyed by its id, with its process variables. Lets
   * callers (e.g. one-time migrations) inspect or repair instance state without exposing the
   * Flowable engine.
   */
  public Map<String, Map<String, Object>> getRunningInstanceVariables() {
    final RuntimeService runtimeService = processEngine.getRuntimeService();
    final List<ProcessInstance> instances =
        runtimeService.createProcessInstanceQuery().includeProcessVariables().list();
    final Map<String, Map<String, Object>> instanceVariables = new LinkedHashMap<>();
    for (final ProcessInstance instance : instances) {
      instanceVariables.put(instance.getId(), instance.getProcessVariables());
    }
    return instanceVariables;
  }

  public void setProcessInstanceVariable(String instanceId, String variableName, Object value) {
    processEngine.getRuntimeService().setVariable(instanceId, variableName, value);
  }

  public String getParentActivityId(String executionId) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    String activityId = null;

    Execution execution =
        runtimeService.createExecutionQuery().executionId(executionId).singleResult();

    if (execution != null && execution.getParentId() != null) {
      Execution parentExecution =
          runtimeService.createExecutionQuery().executionId(execution.getParentId()).singleResult();

      if (parentExecution != null) {
        activityId = parentExecution.getActivityId();
      }
    }

    return activityId;
  }

  /** The workflow node an OM task belongs to, or null when no runtime task waits on it. */
  public String getTaskNode(UUID customTaskId) {
    Task task = getTaskFromCustomTaskId(customTaskId);
    return task == null ? null : getParentActivityId(task.getExecutionId());
  }

  /**
   * The Flowable tasks of an OpenMetadata task, matched by its customTaskId process variable.
   * ACT_RU_VARIABLE has no index on NAME_ or TEXT_, so that match alone scans the whole table on
   * every lookup. The OpenMetadata task's run is the business key of the process holding its
   * Flowable task, and narrowing by it uses ACT_IDX_EXEC_BUSKEY. A task without a recorded run,
   * one whose process carries no business key, or one whose run cannot be read is found by the
   * variable match alone.
   */
  private List<Task> findFlowableTasks(UUID customTaskId) {
    UUID workflowInstanceId = findRunOfTask(customTaskId);
    List<Task> tasks = List.of();
    if (workflowInstanceId != null) {
      tasks =
          customTaskIdQuery(customTaskId)
              .processInstanceBusinessKey(workflowInstanceId.toString())
              .list();
    }
    if (tasks.isEmpty()) {
      tasks = customTaskIdQuery(customTaskId).list();
    }
    return tasks;
  }

  // The run only narrows the lookup, so a run that cannot be read (no task store, or a failed
  // read) costs the index, never the lookup.
  private static UUID findRunOfTask(UUID customTaskId) {
    UUID workflowInstanceId = null;
    if (Entity.hasEntityRepository(Entity.TASK)) {
      try {
        workflowInstanceId =
            ((TaskRepository) Entity.getEntityRepository(Entity.TASK))
                .findWorkflowInstanceId(customTaskId);
      } catch (JdbiException e) {
        LOG.debug(
            "Run of task {} unreadable; lookup not narrowed: {}", customTaskId, e.getMessage());
      }
    }
    return workflowInstanceId;
  }

  private TaskQuery customTaskIdQuery(UUID customTaskId) {
    return processEngine
        .getTaskService()
        .createTaskQuery()
        .processVariableValueEquals("customTaskId", customTaskId.toString());
  }

  /**
   * The process instances whose Flowable tasks belong to an OM task. Usually one; a periodic batch
   * runs one process per entity, and its approval tasks share the run's OM task.
   */
  public List<String> findTaskProcessInstanceIds(UUID customTaskId) {
    return findFlowableTasks(customTaskId).stream()
        .map(Task::getProcessInstanceId)
        .distinct()
        .toList();
  }

  /** Only the active registration workflow can bind this task to its target asset. */
  public boolean isActiveRegistryReview(UUID taskId, UUID runId, UUID assetId) {
    return customTaskIdQuery(taskId)
            .active()
            .processDefinitionKey(AIAssetApprovalWorkflow.NAME)
            .processInstanceBusinessKey(runId.toString())
            .processVariableValueEquals(
                getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE),
                assetId.toString())
            .processVariableNotExists(
                getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGE_REQUEST_ID_VARIABLE))
            .count()
        > 0;
  }

  /** The runtime task that holds the OM task, or null when no runtime task waits on it. */
  Task flowableTaskOf(UUID customTaskId) {
    return getTaskFromCustomTaskId(customTaskId);
  }

  private Task getTaskFromCustomTaskId(UUID customTaskId) {
    List<Task> tasks = findFlowableTasks(customTaskId);

    if (tasks.isEmpty()) {
      return null;
    }

    if (tasks.size() == 1) {
      return tasks.get(0);
    }

    // Multiple tasks found with same customTaskId - this shouldn't happen but provide fallback
    LOG.warn(
        "[WorkflowTask] Found {} tasks with customTaskId '{}'. This indicates duplicate workflow instances. Returning most recent active task.",
        tasks.size(),
        customTaskId);

    // Sort by create time descending and return the most recent active task
    return tasks.stream()
        .filter(task -> !task.isSuspended())
        .sorted(
            (t1, t2) -> {
              // Sort by creation time in descending order (most recent first)
              if (t2.getCreateTime() != null && t1.getCreateTime() != null) {
                return t2.getCreateTime().compareTo(t1.getCreateTime());
              }
              return 0;
            })
        .findFirst()
        .orElse(tasks.get(0)); // Fallback to first task if all are suspended
  }

  public boolean validateWorkflowDefinition(String workflowDefinition) {
    try {
      // Parse and validate the BPMN XML without deploying
      // This avoids creating and deleting deployments just for validation
      BpmnXMLConverter bpmnXMLConverter = new BpmnXMLConverter();
      byte[] bpmnBytes = workflowDefinition.getBytes();
      javax.xml.stream.XMLInputFactory xif = javax.xml.stream.XMLInputFactory.newInstance();
      xif.setProperty(javax.xml.stream.XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
      xif.setProperty(javax.xml.stream.XMLInputFactory.SUPPORT_DTD, false);

      try (java.io.ByteArrayInputStream inputStream = new java.io.ByteArrayInputStream(bpmnBytes)) {
        javax.xml.stream.XMLStreamReader xtr = xif.createXMLStreamReader(inputStream);
        org.flowable.bpmn.model.BpmnModel bpmnModel = bpmnXMLConverter.convertToBpmnModel(xtr);

        // Basic validation checks
        if (bpmnModel == null || bpmnModel.getProcesses().isEmpty()) {
          LOG.error("Invalid BPMN: No processes found in the model");
          return false;
        }

        // Check for at least one start event
        for (org.flowable.bpmn.model.Process process : bpmnModel.getProcesses()) {
          if (process.findFlowElementsOfType(org.flowable.bpmn.model.StartEvent.class).isEmpty()) {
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

  public Map<String, Object> transformToNodeVariables(
      UUID customTaskId, Map<String, Object> variables) {
    LOG.debug(
        "[WorkflowVariable] transformToNodeVariables: customTaskId='{}' inputVars={}",
        customTaskId,
        variables);
    Map<String, Object> namespacedVariables = null;
    Optional<Task> oTask = Optional.ofNullable(getTaskFromCustomTaskId(customTaskId));

    if (oTask.isPresent()) {
      Task task = oTask.get();
      String namespace = getParentActivityId(task.getExecutionId());
      LOG.debug(
          "[WorkflowVariable] Found task namespace: taskId='{}' executionId='{}' namespace='{}'",
          task.getId(),
          task.getExecutionId(),
          namespace);
      namespacedVariables = new HashMap<>();
      for (Map.Entry<String, Object> entry : variables.entrySet()) {
        String namespacedVar = getNamespacedVariableName(namespace, entry.getKey());
        namespacedVariables.put(namespacedVar, entry.getValue());
        LOG.debug(
            "[WorkflowVariable] Transformed: '{}' -> '{}' = '{}'",
            entry.getKey(),
            namespacedVar,
            entry.getValue());
      }
      LOG.debug(
          "[WorkflowVariable] transformToNodeVariables complete: outputVars={}",
          namespacedVariables);
    } else {
      LOG.warn("[WorkflowVariable] Task not found for customTaskId='{}'", customTaskId);
    }
    return namespacedVariables;
  }

  public boolean resolveTask(UUID taskId) {
    return resolveTask(taskId, null);
  }

  public boolean resolveTask(UUID customTaskId, Map<String, Object> variables) {
    return resolveTaskOutcome(customTaskId, variables, false)
        != TaskResolutionOutcome.RESOLUTION_FAILED;
  }

  public enum TaskResolutionOutcome {
    COMPLETED,
    STAGE_ADVANCED,
    WAITING_FOR_VOTES,
    RESOLUTION_FAILED,
    PROCESS_FAILED
  }

  public record ApprovalTaskContext(
      String processInstanceId, String nodeName, List<String> voters) {}

  /**
   * Where a prior approval task's cycle began, from its run's runtime state: the range it recorded,
   * or, for a task opened by a server that recorded none, the version before its run's triggering
   * edit, so that edit stays in the new task's cycle. A run that carries neither (opened on 1.13)
   * leaves the start unknown. A change request run records neither by design.
   */
  public PriorStart priorApprovalStart(UUID customTaskId, EntityInterface<?> entity) {
    final Task task = getTaskFromCustomTaskId(customTaskId);
    PriorStart start = PriorStart.NONE;
    if (task != null) {
      TaskService taskService = processEngine.getTaskService();
      String node = getParentActivityId(task.getExecutionId());
      String variable = getNamespacedVariableName(node, ApprovalCycle.REVIEWED_RANGE_VARIABLE);
      Object recorded = variable == null ? null : taskService.getVariable(task.getId(), variable);
      Object triggeringVersion =
          taskService.getVariable(
              task.getId(),
              getNamespacedVariableName(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE));
      if (recorded != null) {
        start =
            new PriorStart(
                ApprovalCycle.rangeFor(recorded, entity.getId()).stream()
                    .mapToDouble(ReviewedRange::base)
                    .findFirst(),
                true);
      } else if (triggeringVersion != null) {
        start = new PriorStart(TriggeringChange.baseVersion(entity, triggeringVersion), true);
      } else if (taskService.getVariable(
              task.getId(), getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGE_REQUEST_ID_VARIABLE))
          == null) {
        start = PriorStart.UNKNOWN;
      }
    }
    return start;
  }

  public ApprovalTaskContext approvalTaskContext(UUID customTaskId) {
    final Task task = getTaskFromCustomTaskId(customTaskId);
    if (task == null) {
      throw new IllegalStateException("The approval workflow task is unavailable");
    }
    final List<String> voters = new ArrayList<>();
    final TaskService taskService = processEngine.getTaskService();
    for (final String variable : List.of("approversList", "rejectersList")) {
      final Object value = taskService.getVariable(task.getId(), variable);
      if (value instanceof List<?> recordedVoters) {
        recordedVoters.forEach(voter -> voters.add((String) voter));
      } else if (value != null) {
        throw new IllegalStateException("Invalid workflow approval vote history");
      }
    }
    return new ApprovalTaskContext(
        task.getProcessInstanceId(),
        getParentActivityId(task.getExecutionId()),
        List.copyOf(voters));
  }

  public boolean hasVoted(UUID customTaskId, String userName) {
    return hasMultiApprovalSupport(customTaskId)
        && approvalTaskContext(customTaskId).voters().contains(userName);
  }

  public TaskResolutionOutcome resolveTaskOutcome(
      UUID customTaskId, Map<String, Object> variables) {
    return resolveTaskOutcome(customTaskId, variables, true);
  }

  private TaskResolutionOutcome resolveTaskOutcome(
      UUID customTaskId, Map<String, Object> variables, boolean inspectProcess) {
    // Completing a user task continues the workflow inline, re-running the attribute gates that
    // decide the entity's next status — same freshness requirement as triggerWithSignal.
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      return resolveTaskWithFreshReads(customTaskId, variables, inspectProcess);
    }
  }

  private TaskResolutionOutcome resolveTaskWithFreshReads(
      UUID customTaskId, Map<String, Object> variables, boolean inspectProcess) {
    TaskService taskService = processEngine.getTaskService();
    LOG.debug("[WorkflowTask] RESOLVE: customTaskId='{}' variables={}", customTaskId, variables);
    // Admission control: bound how many resolutions touch Flowable at once so an approval burst
    // queues here (fair FIFO) instead of stampeding the Flowable connection pool. A permit is held
    // only for this resolution's Flowable work.
    try {
      taskResolutionPermits.acquire();
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      LOG.error(
          "[WorkflowTask] Interrupted while awaiting resolution permit for '{}'", customTaskId);
      return TaskResolutionOutcome.RESOLUTION_FAILED;
    }
    try {
      Optional<Task> oTask = Optional.ofNullable(getTaskFromCustomTaskId(customTaskId));
      if (oTask.isPresent()) {
        Task task = oTask.get();
        LOG.debug(
            "[WorkflowTask] Found task: flowableTaskId='{}' processInstanceId='{}' name='{}'",
            task.getId(),
            task.getProcessInstanceId(),
            task.getName());

        // Check if this is a multi-approval task
        Integer approvalThreshold =
            parseThresholdValue(taskService.getVariable(task.getId(), "approvalThreshold"));
        Integer rejectionThreshold =
            parseThresholdValue(taskService.getVariable(task.getId(), "rejectionThreshold"));
        if ((approvalThreshold != null && approvalThreshold > 1)
            || (rejectionThreshold != null && rejectionThreshold > 1)) {
          // This is a multi-reviewer approval task
          boolean taskCompleted =
              resolveMultiApprovalTask(
                  customTaskId, task, variables, approvalThreshold, rejectionThreshold);
          if (taskCompleted) {
            LOG.debug(
                "[WorkflowTask] SUCCESS: Multi-approval task '{}' completed with threshold met",
                customTaskId);
          } else {
            LOG.debug(
                "[WorkflowTask] SUCCESS: Multi-approval task '{}' recorded vote, waiting for more votes",
                customTaskId);
            removeTaskFromVoterFeedForTaskEntity(task, customTaskId, variables);
            return TaskResolutionOutcome.WAITING_FOR_VOTES;
          }
        } else {
          // Single approval - original behavior
          Optional.ofNullable(variables)
              .ifPresentOrElse(
                  variablesValue -> {
                    LOG.debug(
                        "[WorkflowTask] Completing with variables: taskId='{}' vars={}",
                        task.getId(),
                        variablesValue);
                    DeadlockRetry.run(() -> taskService.complete(task.getId(), variablesValue));
                  },
                  () -> {
                    LOG.debug(
                        "[WorkflowTask] Completing without variables: taskId='{}'", task.getId());
                    DeadlockRetry.run(() -> taskService.complete(task.getId()));
                  });
          LOG.debug("[WorkflowTask] SUCCESS: Task '{}' resolved", customTaskId);
        }
        return inspectProcess
            ? taskResolutionOutcome(task.getProcessInstanceId())
            : TaskResolutionOutcome.COMPLETED;
      } else {
        LOG.warn("[WorkflowTask] NOT_FOUND: No Flowable task for customTaskId='{}'", customTaskId);
        return TaskResolutionOutcome.RESOLUTION_FAILED;
      }
    } catch (TaskStateConflictException conflict) {
      throw conflict;
    } catch (FlowableObjectNotFoundException ex) {
      LOG.error(
          "[WorkflowTask] ERROR: Flowable task not found for customTaskId='{}': {}",
          customTaskId,
          ex.getMessage());
      return TaskResolutionOutcome.RESOLUTION_FAILED;
    } catch (Exception e) {
      LOG.error(
          "[WorkflowTask] ERROR: Failed to resolve task '{}': {}", customTaskId, e.getMessage(), e);
      return TaskResolutionOutcome.RESOLUTION_FAILED;
    } finally {
      taskResolutionPermits.release();
    }
  }

  public TaskResolutionOutcome taskResolutionOutcome(final String processInstanceId) {
    if (processEngine
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .count()
        != 0) {
      return TaskResolutionOutcome.STAGE_ADVANCED;
    }
    final HistoricProcessInstance completed =
        processEngine
            .getHistoryService()
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    return completed != null
            && completed.getEndTime() != null
            && completed.getDeleteReason() == null
            && !MainWorkflow.ERROR_END_EVENT_ID.equals(completed.getEndActivityId())
            && !hasWorkflowFailure(completed.getProcessVariables())
        ? TaskResolutionOutcome.COMPLETED
        : TaskResolutionOutcome.PROCESS_FAILED;
  }

  public List<TaskReviewVote> recordedReviewVotes(
      final String processInstanceId, final UUID taskId) {
    final var running =
        processEngine
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    if (running != null) {
      return TaskReviewVotes.read(
          running.getProcessVariables().get(TaskReviewVotes.variable(taskId)));
    }
    final var completed =
        processEngine
            .getHistoryService()
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    return completed == null
        ? List.of()
        : TaskReviewVotes.read(
            completed.getProcessVariables().get(TaskReviewVotes.variable(taskId)));
  }

  public Optional<OntologyWorkflowDecision> completedOntologyDecision(
      final String processInstanceId) {
    if (taskResolutionOutcome(processInstanceId) != TaskResolutionOutcome.COMPLETED) {
      return Optional.empty();
    }
    final HistoricProcessInstance completed =
        processEngine
            .getHistoryService()
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .includeProcessVariables()
            .singleResult();
    final Object receipt = completed.getProcessVariables().get(OntologyWorkflowDecision.VARIABLE);
    if (!(receipt instanceof String json)) {
      return Optional.empty();
    }
    final OntologyWorkflowDecision decision =
        JsonUtils.readValue(json, OntologyWorkflowDecision.class);
    return Optional.of(
        decision.withReviewVotes(
            TaskReviewVotes.read(
                completed.getProcessVariables().get(TaskReviewVotes.variable(decision.taskId())))));
  }

  private static boolean hasWorkflowFailure(final Map<String, Object> variables) {
    return Boolean.TRUE.equals(variables.get(FAILURE_VARIABLE))
        || Boolean.TRUE.equals(
            variables.get(getNamespacedVariableName(GLOBAL_NAMESPACE, FAILURE_VARIABLE)))
        || variables.get(EXCEPTION_VARIABLE) != null
        || variables.get(getNamespacedVariableName(GLOBAL_NAMESPACE, EXCEPTION_VARIABLE)) != null;
  }

  private String extractCurrentUser(Map<String, Object> variables) {
    if (variables == null || variables.isEmpty()) {
      return null;
    }

    // Try direct key first
    String currentUser = (String) variables.get("updatedBy");
    if (currentUser != null) {
      return currentUser;
    }

    // Try namespaced versions
    for (String key : variables.keySet()) {
      if (key.endsWith("_updatedBy")) {
        currentUser = (String) variables.get(key);
        if (currentUser != null) {
          return currentUser;
        }
      }
    }

    return null;
  }

  /**
   * Update Task entity to reflect that a user has voted (for multi-approval tasks).
   *
   * <p>This method handles the new Task entity system. It removes the voting user from the
   * assignees list so they no longer see the task in their pending tasks.
   */
  private void removeTaskFromVoterFeedForTaskEntity(
      Task flowableTask, UUID customTaskId, Map<String, Object> variables) {
    try {
      String currentUser = extractCurrentUser(variables);
      if (currentUser == null) {
        LOG.warn("[WorkflowTask] Could not determine current user to remove from task feed");
        return;
      }

      LOG.info(
          "[WorkflowTask] Removing Task entity '{}' from feed for user '{}'",
          customTaskId,
          currentUser);

      TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
      org.openmetadata.schema.entity.tasks.Task taskEntity =
          taskRepository.get(
              null,
              customTaskId,
              taskRepository.getFields(
                  "assignees,reviewers,watchers,about,domains,comments,createdBy,payload,resolution"));

      if (taskEntity != null && taskEntity.getAssignees() != null) {
        List<EntityReference> currentAssignees = new ArrayList<>(taskEntity.getAssignees());

        boolean removed =
            currentAssignees.removeIf(
                assignee -> {
                  if (assignee.getName() != null && assignee.getName().equals(currentUser)) {
                    return true;
                  }
                  if (Entity.USER.equals(assignee.getType())) {
                    try {
                      User user =
                          Entity.getEntity(Entity.USER, assignee.getId(), "", Include.NON_DELETED);
                      return user.getName().equals(currentUser);
                    } catch (Exception ex) {
                      LOG.debug("Could not fetch user entity for assignee: {}", ex.getMessage());
                    }
                  }
                  return false;
                });

        if (removed) {
          taskEntity.setAssignees(currentAssignees);
          taskEntity.setUpdatedBy(currentUser);
          taskEntity.setUpdatedAt(System.currentTimeMillis());

          taskRepository.createOrUpdate(null, taskEntity, currentUser);

          LOG.info(
              "[WorkflowTask] Successfully removed user '{}' from Task '{}' assignees. "
                  + "Remaining assignees: {}",
              currentUser,
              taskEntity.getId(),
              currentAssignees.size());
        } else {
          LOG.debug(
              "[WorkflowTask] User '{}' was not in the assignees list for Task '{}'",
              currentUser,
              taskEntity.getId());
        }
      }
      updateFlowableVoteTracking(flowableTask, currentUser);
    } catch (Exception e) {
      LOG.error(
          "[WorkflowTask] Failed to update task voter information for Task entity '{}': {}",
          customTaskId,
          e.getMessage(),
          e);
    }
  }

  private void updateFlowableVoteTracking(Task flowableTask, String currentUser) {
    if (flowableTask == null || currentUser == null || currentUser.isBlank()) {
      return;
    }

    TaskService taskService = processEngine.getTaskService();
    @SuppressWarnings("unchecked")
    List<String> votedUsers =
        (List<String>) taskService.getVariable(flowableTask.getId(), "votedUsers");
    if (votedUsers == null) {
      votedUsers = new ArrayList<>();
    }

    if (!votedUsers.contains(currentUser)) {
      votedUsers.add(currentUser);
      taskService.setVariable(flowableTask.getId(), "votedUsers", votedUsers);
      LOG.debug(
          "[WorkflowTask] Added user '{}' to voted users list for Flowable task", currentUser);
    }

    try {
      String candidateUser = flowableCandidateUserId(currentUser);
      String currentAssignee = flowableTask.getAssignee();
      if (candidateUser.equals(currentAssignee) || currentUser.equals(currentAssignee)) {
        taskService.unclaim(flowableTask.getId());
      }
      taskService.deleteCandidateUser(flowableTask.getId(), candidateUser);
    } catch (Exception e) {
      LOG.debug("[WorkflowTask] Could not update Flowable task assignees: {}", e.getMessage());
    }
  }

  /**
   * Formats a user name into the Flowable candidate entity-link identifier written by
   * {@code SetApprovalAssigneesImpl} and {@code SetCandidateUsersImpl} (canonicalized and
   * FQN-quoted to match {@link UserRepository#setFullyQualifiedName}).
   */
  private static String flowableCandidateUserId(String userName) {
    if (userName.startsWith("<#E::")) {
      return userName;
    }
    String userFqn = FullyQualifiedName.quoteName(UserRepository.canonicalUserName(userName));
    return new MessageParser.EntityLink(Entity.USER, userFqn).getLinkString();
  }

  private boolean resolveMultiApprovalTask(
      final UUID customTaskId,
      final Task task,
      final Map<String, Object> variables,
      final Integer approvalThreshold,
      final Integer rejectionThreshold) {
    return DeadlockRetry.execute(
        () ->
            processEngine
                .getManagementService()
                .executeCommand(
                    context ->
                        handleMultiApproval(
                            customTaskId,
                            lockActiveApprovalTask(task.getId(), customTaskId),
                            new HashMap<>(variables),
                            approvalThreshold,
                            rejectionThreshold)));
  }

  private Task lockActiveApprovalTask(final String flowableTaskId, final UUID customTaskId) {
    // An optimistic conflict at flush would come after the next workflow step had already run.
    // Lock the runtime row before reading votes, in the same command that records the decision.
    final Task task =
        processEngine
            .getTaskService()
            .createNativeTaskQuery()
            .sql("SELECT * FROM ACT_RU_TASK WHERE ID_ = #{taskId} FOR UPDATE")
            .parameter("taskId", flowableTaskId)
            .singleResult();
    if (task == null) {
      throw TaskStateConflictException.of(
          "Workflow task '%s' advanced while it was being resolved".formatted(customTaskId));
    }
    return task;
  }

  private boolean handleMultiApproval(
      UUID customTaskId,
      Task task,
      Map<String, Object> variables,
      Integer approvalThreshold,
      Integer rejectionThreshold) {
    TaskService taskService = processEngine.getTaskService();

    // Default thresholds to 1 if not set
    if (approvalThreshold == null) {
      approvalThreshold = 1;
    }
    if (rejectionThreshold == null) {
      rejectionThreshold = 1;
    }

    @SuppressWarnings("unchecked")
    List<String> approversList =
        (List<String>) taskService.getVariable(task.getId(), "approversList");
    if (approversList == null) {
      approversList = new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    List<String> rejectersList =
        (List<String>) taskService.getVariable(task.getId(), "rejectersList");
    if (rejectersList == null) {
      rejectersList = new ArrayList<>();
    }

    // Get the current user and approval decision
    String nodeName = getParentActivityId(task.getExecutionId());
    String updatedByVariable = getNamespacedVariableName(nodeName, "updatedBy");
    String resultVariable = getNamespacedVariableName(nodeName, "result");
    String currentUser = (String) variables.get(updatedByVariable);
    Boolean approved = parseApprovalDecision(variables.get(resultVariable));

    if (currentUser == null || approved == null) {
      LOG.warn(
          "[MultiApproval] Cannot process approval - missing required variables. "
              + "updatedBy: {}, result: {}. Task remains open.",
          currentUser,
          approved);
      // DON'T complete the task, DON'T increment counts
      return false;
    }

    if (approversList.contains(currentUser) || rejectersList.contains(currentUser)) {
      throw TaskStateConflictException.of(
          CatalogExceptionMessage.alreadyVoted(currentUser, customTaskId));
    }

    storeRejectionDetails(taskService, task.getId(), variables);
    if (approved) {
      approversList.add(currentUser);
    } else {
      rejectersList.add(currentUser);
    }

    // Commit vote details with the count so a delayed task-row write cannot lose a comment.
    final String voteVariable = TaskReviewVotes.variable(customTaskId);
    if (variables.containsKey(voteVariable)) {
      final String votes =
          JsonUtils.pojoToJson(
              TaskReviewVotes.merge(
                  TaskReviewVotes.read(taskService.getVariable(task.getId(), voteVariable)),
                  TaskReviewVotes.read(variables.get(voteVariable))));
      taskService.setVariable(task.getId(), voteVariable, votes);
      variables.put(voteVariable, votes);
    }
    taskService.setVariable(task.getId(), "approversList", approversList);
    taskService.setVariable(task.getId(), "rejectersList", rejectersList);
    if (variables.get(OntologyWorkflowDecision.VARIABLE) instanceof String json) {
      OntologyWorkflowDecision decision = JsonUtils.readValue(json, OntologyWorkflowDecision.class);
      List<String> voters = new ArrayList<>(decision.voters());
      voters.addAll(approversList);
      voters.addAll(rejectersList);
      variables.put(
          OntologyWorkflowDecision.VARIABLE,
          JsonUtils.pojoToJson(
              new OntologyWorkflowDecision(
                  decision.taskId(),
                  decision.target(),
                  decision.resolution(),
                  decision.user(),
                  voters.stream().distinct().toList(),
                  decision.transition(),
                  decision.comment())));
    }

    int approvalCount = approversList.size();
    int rejectionCount = rejectersList.size();

    LOG.debug(
        "[MultiApproval] Task '{}' - Approvals: {}/{}, Rejections: {}/{}",
        task.getId(),
        approvalCount,
        approvalThreshold,
        rejectionCount,
        rejectionThreshold);

    // Check if rejection threshold is met (rejection takes precedence)
    if (rejectionCount >= rejectionThreshold) {
      LOG.debug(
          "[MultiApproval] Rejection threshold met ({}/{}), rejecting task",
          rejectionCount,
          rejectionThreshold);
      // Write the condition value the deployed BPMN's outbound flow expects, falling back to the
      // legacy boolean when the process definition cannot be inspected.
      Object rejectValue =
          resolveMultiApprovalResult(task.getProcessDefinitionId(), nodeName, false, Boolean.FALSE);
      variables.put(resultVariable, rejectValue);
      taskService.complete(task.getId(), variables);
      return true;
    }

    // Check if approval threshold is met
    if (approvalCount >= approvalThreshold) {
      LOG.debug(
          "[MultiApproval] Approval threshold met ({}/{}), approving task",
          approvalCount,
          approvalThreshold);
      Object approveValue =
          resolveMultiApprovalResult(task.getProcessDefinitionId(), nodeName, true, Boolean.TRUE);
      variables.put(resultVariable, approveValue);
      taskService.complete(task.getId(), variables);
      return true;
    }

    // Task remains open for more votes
    LOG.debug(
        "[MultiApproval] Task '{}' remains open. Need {} more approvals or {} more rejections",
        task.getId(),
        approvalThreshold - approvalCount,
        rejectionThreshold - rejectionCount);
    return false;
  }

  private static void storeRejectionDetails(
      final TaskService taskService, final String taskId, final Map<String, Object> variables) {
    final String commentKey =
        getNamespacedVariableName(GLOBAL_NAMESPACE, REJECTION_COMMENT_VARIABLE);
    final String reviewerKey = getNamespacedVariableName(GLOBAL_NAMESPACE, REJECTED_BY_VARIABLE);
    if (variables.containsKey(commentKey)) {
      // A rejection without a comment intentionally clears the preceding reason.
      taskService.setVariable(taskId, commentKey, variables.get(commentKey));
      taskService.setVariable(taskId, reviewerKey, variables.get(reviewerKey));
    }
  }

  private Object resolveMultiApprovalResult(
      String processDefinitionId, String sourceElementId, boolean positive, Object legacyFallback) {
    String scheme = getExpectedResultForSubprocess(processDefinitionId, sourceElementId, positive);
    return scheme != null ? scheme : legacyFallback;
  }

  private Boolean parseApprovalDecision(Object value) {
    final TaskReviewVoteDecision decision = TaskReviewVotes.decisionForResult(value);
    return decision == null ? null : decision == TaskReviewVoteDecision.Approved;
  }

  public boolean isTaskStillOpen(UUID customTaskId) {
    try {
      Task task = getTaskFromCustomTaskId(customTaskId);
      return task != null && !task.isSuspended();
    } catch (Exception e) {
      LOG.debug("Task {} not found or already completed", customTaskId);
      return false;
    }
  }

  /**
   * Returns true when there is an active Flowable runtime task for the given custom task ID.
   * This is used during migration cutover where legacy tasks might be converted to Task entities
   * before `workflowInstanceId` is backfilled.
   */
  public boolean hasActiveRuntimeTask(UUID customTaskId) {
    return isTaskStillOpen(customTaskId);
  }

  public boolean isAwaitingAdditionalVotes(UUID customTaskId) {
    try {
      Task task = getTaskFromCustomTaskId(customTaskId);
      if (task == null || task.isSuspended()) {
        return false;
      }

      TaskService taskService = processEngine.getTaskService();
      Integer approvalThreshold =
          parseThresholdValue(taskService.getVariable(task.getId(), "approvalThreshold"));
      Integer rejectionThreshold =
          parseThresholdValue(taskService.getVariable(task.getId(), "rejectionThreshold"));

      int effectiveApprovalThreshold = approvalThreshold != null ? approvalThreshold : 1;
      int effectiveRejectionThreshold = rejectionThreshold != null ? rejectionThreshold : 1;
      if (effectiveApprovalThreshold <= 1 && effectiveRejectionThreshold <= 1) {
        return false;
      }

      @SuppressWarnings("unchecked")
      List<String> approversList =
          (List<String>) taskService.getVariable(task.getId(), "approversList");
      @SuppressWarnings("unchecked")
      List<String> rejectersList =
          (List<String>) taskService.getVariable(task.getId(), "rejectersList");

      int approvalCount = approversList != null ? approversList.size() : 0;
      int rejectionCount = rejectersList != null ? rejectersList.size() : 0;
      return approvalCount < effectiveApprovalThreshold
          && rejectionCount < effectiveRejectionThreshold;
    } catch (Exception e) {
      LOG.warn("Could not determine multi-approval vote state for task {}", customTaskId, e);
      return false;
    }
  }

  /**
   * Returns workflow instance ID for an active task. Reads the modern task-scoped
   * {@code workflowInstanceId} variable when present. Pre-2.0 umbrella workflows never
   * set that variable — for those, fall back to the {@code workflowInstanceExecutionId}
   * process variable and resolve the OM WorkflowInstance UUID via the state DAO.
   * Returns null if the task is not active or neither variable is present.
   */
  public UUID getRuntimeWorkflowInstanceId(UUID customTaskId) {
    UUID resolvedId = null;
    try {
      Task task = getTaskFromCustomTaskId(customTaskId);
      if (task != null) {
        Object workflowInstanceId =
            processEngine.getTaskService().getVariable(task.getId(), "workflowInstanceId");
        if (workflowInstanceId != null) {
          resolvedId = UUID.fromString(workflowInstanceId.toString());
        } else {
          resolvedId = resolveInstanceIdViaExecutionVariable(task);
        }
      }
    } catch (Exception e) {
      LOG.debug(
          "Could not fetch runtime workflowInstanceId for customTaskId '{}': {}",
          customTaskId,
          e.getMessage());
    }
    return resolvedId;
  }

  private UUID resolveInstanceIdViaExecutionVariable(Task task) {
    UUID resolvedId = null;
    Object executionId =
        processEngine
            .getRuntimeService()
            .getVariable(task.getExecutionId(), WORKFLOW_INSTANCE_EXECUTION_ID_VARIABLE);
    if (executionId != null) {
      CollectionDAO.WorkflowInstanceStateTimeSeriesDAO dao =
          Entity.getCollectionDAO().workflowInstanceStateTimeSeriesDAO();
      String instanceIdStr = dao.findWorkflowInstanceIdByExecutionId(executionId.toString());
      if (instanceIdStr != null) {
        resolvedId = UUID.fromString(instanceIdStr);
      }
    }
    return resolvedId;
  }

  /**
   * Check if a task has multi-approval support by checking for approval threshold variables.
   * Tasks deployed with the new multi-approval feature will have these variables.
   * Legacy tasks won't have them.
   */
  public boolean hasMultiApprovalSupport(UUID customTaskId) {
    try {
      Task task = getTaskFromCustomTaskId(customTaskId);
      if (task == null) {
        return false;
      }

      TaskService taskService = processEngine.getTaskService();
      // Check if the task has approval threshold variable
      // This variable is only present in workflows deployed with multi-approval support
      Object approvalThreshold = taskService.getVariable(task.getId(), "approvalThreshold");
      return approvalThreshold != null;
    } catch (Exception e) {
      LOG.debug(
          "Error checking multi-approval support for task {}: {}", customTaskId, e.getMessage());
      return false;
    }
  }

  public void terminateTaskProcessInstance(UUID customTaskId, String reason) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    try {
      List<Task> tasks = findFlowableTasks(customTaskId);
      for (Task task : tasks) {
        terminateTask(runtimeService, task, customTaskId);
      }
    } catch (FlowableObjectNotFoundException ex) {
      LOG.debug("Flowable Task for Task ID {} not found.", customTaskId);
    }
  }

  /**
   * Cancel every running MainWorkflow process instance whose relatedEntityId variable matches
   * the given entity id. Called from EntityRepository.hardDelete so downstream nodes do not
   * hit EntityNotFoundException on an entity that no longer exists.
   */
  public void cancelInstancesForEntity(UUID entityId, String reason) {
    if (entityId != null) {
      cancelInstancesForEntities(List.of(entityId), reason);
    }
  }

  /**
   * Batch variant of {@link #cancelInstancesForEntity}. The count() gate short-circuits when the
   * engine has zero running instances, which is the common case on tenants that don't use
   * governance workflows.
   *
   * <p>One native {@code IN} lookup per chunk: Flowable's {@code or().variableValueEquals(...)}
   * emits one EXISTS per id, which Postgres plans as a hashed subplan over all of ACT_RU_VARIABLE,
   * so at ~10k running instances a 100-id chunk took 15-18s on Postgres and MySQL alike.
   */
  public void cancelInstancesForEntities(Collection<UUID> entityIds, String reason) {
    if (entityIds == null || entityIds.isEmpty()) {
      return;
    }
    RuntimeService runtimeService = processEngine.getRuntimeService();
    if (runtimeService.createProcessInstanceQuery().count() == 0) {
      return;
    }
    String namespacedVar = getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_ID_VARIABLE);
    List<UUID> ids = new ArrayList<>(entityIds.size());
    for (UUID id : entityIds) {
      if (id != null) {
        ids.add(id);
      }
    }
    for (int i = 0; i < ids.size(); i += CANCEL_BATCH_SIZE) {
      List<UUID> subChunk = ids.subList(i, Math.min(i + CANCEL_BATCH_SIZE, ids.size()));
      List<ProcessInstance> instances =
          findProcessInstancesByVariable(runtimeService, namespacedVar, subChunk);
      for (ProcessInstance pi : instances) {
        endWorkflowInstanceForBusinessKey(
            pi.getBusinessKey(), WorkflowInstance.WorkflowStatus.CANCELLED, reason);
        try {
          runtimeService.deleteProcessInstance(pi.getId(), reason);
        } catch (FlowableException ignored) {
          // Instance already ending or gone; deleteProcessInstance is idempotent enough here.
        }
      }
    }
  }

  private static List<ProcessInstance> findProcessInstancesByVariable(
      RuntimeService runtimeService, String variableName, List<UUID> values) {
    StringJoiner placeholders = new StringJoiner(", ");
    NativeProcessInstanceQuery query = runtimeService.createNativeProcessInstanceQuery();
    for (int i = 0; i < values.size(); i++) {
      placeholders.add("#{v" + i + "}");
      query.parameter("v" + i, values.get(i).toString());
    }
    return query
        .sql(
            "SELECT RES.* FROM ACT_RU_EXECUTION RES WHERE RES.ID_ = RES.PROC_INST_ID_"
                + " AND RES.ID_ IN (SELECT V.PROC_INST_ID_ FROM ACT_RU_VARIABLE V"
                + " WHERE V.NAME_ = #{name} AND V.TEXT_ IN ("
                + placeholders
                + "))")
        .parameter("name", variableName)
        .list();
  }

  /**
   * Deliver the Policy Agent "result ready" message to a parked DAR process instance, waking its
   * PolicyAgent node so it resolves immediately instead of waiting for the safety timer. No-op if the
   * instance is not currently waiting on that message (already resolved, not yet parked, or the timer
   * already fired) — the node re-reads the authoritative DB rows on wake, so a missed signal still
   * self-corrects at the deadline.
   *
   * <p>Queries by {@code list()} (not {@code singleResult()}): the message name is shared across all
   * PolicyAgent nodes, so a single instance could in principle hold more than one parked node — wake
   * every matching subscription. Each delivery is isolated so one consumed/raced subscription does
   * not block the others.
   */
  public void signalPolicyAgentResult(String processInstanceId) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    List<Execution> executions =
        runtimeService
            .createExecutionQuery()
            .processInstanceId(processInstanceId)
            .messageEventSubscriptionName(POLICY_AGENT_RESULT_MESSAGE)
            .list();
    for (Execution execution : executions) {
      try {
        runtimeService.messageEventReceived(POLICY_AGENT_RESULT_MESSAGE, execution.getId());
      } catch (FlowableException ex) {
        // Subscription consumed/removed between query and delivery (timer won the race, or a
        // concurrent signal): safe to ignore — the node resolves from the DB rows regardless.
        LOG.debug(
            "PolicyAgent result signal no-op for execution {}: {}",
            execution.getId(),
            ex.getMessage());
      }
    }
  }

  private void terminateTask(RuntimeService runtimeService, Task task, UUID customTaskId) {
    try {
      String taskDefinitionKey = task.getTaskDefinitionKey();
      int lastDot = taskDefinitionKey.lastIndexOf('.');
      if (lastDot < 0) {
        LOG.warn(
            "Task definition key '{}' has no '.' separator; cannot derive termination message",
            taskDefinitionKey);
        return;
      }
      String messageName = taskDefinitionKey.substring(0, lastDot) + ".terminateProcess";
      Execution execution =
          runtimeService
              .createExecutionQuery()
              .processInstanceId(task.getProcessInstanceId())
              .messageEventSubscriptionName(messageName)
              .singleResult();
      if (execution != null) {
        runtimeService.messageEventReceived(messageName, execution.getId());
        LOG.debug("Terminated task {} using message '{}'", customTaskId, messageName);
      } else {
        LOG.warn(
            "No termination message subscription '{}' found for task {} (definition key '{}')",
            messageName,
            task.getId(),
            taskDefinitionKey);
      }
    } catch (Exception e) {
      LOG.error("Error terminating task {}", task.getId(), e);
    }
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
  public static String getProcessDefinitionKeyFromId(final String processDefinitionId) {
    final ProcessEngine engine = runningProcessEngine();
    return engine != null && processDefinitionId != null
        ? deployedProcessDefinitionKey(engine.getRepositoryService(), processDefinitionId)
        : keyEmbeddedIn(processDefinitionId);
  }

  static String deployedProcessDefinitionKey(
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

  /** Null before the engine starts, and between closing one engine and starting the next. */
  private static ProcessEngine runningProcessEngine() {
    final WorkflowHandler handler = initialized ? instance : null;
    return handler == null ? null : handler.processEngine;
  }

  private static String keyEmbeddedIn(final String processDefinitionId) {
    return processDefinitionId == null ? null : processDefinitionId.split(":")[0];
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
      flowableTask = getTaskFromCustomTaskId(customTaskId);
    } catch (FlowableObjectNotFoundException e) {
      LOG.debug("[WorkflowTask] Flowable task not found for {}: {}", customTaskId, e.getMessage());
    }
    return flowableTask;
  }

  private Set<String> loadOutboundConditions(String processDefinitionId, String sourceElementId) {
    Set<String> conditionValues = new HashSet<>();
    if (processDefinitionId != null && sourceElementId != null) {
      try {
        BpmnModel model = processEngine.getRepositoryService().getBpmnModel(processDefinitionId);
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

  // Match the single-quoted RHS of an equality expression such as ${var == 'approve'}.
  // {@link org.openmetadata.service.governance.workflows.elements.Edge#getFlowableCondition}
  // is the sole writer of edge condition expressions and always emits this exact shape
  // — including for the legacy boolean conditions ({@code == 'true'} / {@code == 'false'})
  // — so no unquoted-boolean form (${var == true}) can appear in a deployed BPMN.
  private static final Pattern CONDITION_VALUE_PATTERN = Pattern.compile("==\\s*'([^']+)'");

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

  public void updateBusinessKey(String processInstanceId, UUID workflowInstanceBusinessKey) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    runtimeService.updateBusinessKey(processInstanceId, workflowInstanceBusinessKey.toString());
  }

  /** The business key of a running process instance, which an OM workflow run uses as its id. */
  public String getProcessBusinessKey(String processInstanceId) {
    String businessKey = null;
    if (processInstanceId != null && !processInstanceId.isBlank()) {
      ProcessInstance processInstance =
          processEngine
              .getRuntimeService()
              .createProcessInstanceQuery()
              .processInstanceId(processInstanceId)
              .singleResult();
      businessKey = processInstance != null ? processInstance.getBusinessKey() : null;
    }
    return businessKey;
  }

  public boolean hasProcessInstanceFinished(String processInstanceId) {
    HistoryService historyService = processEngine.getHistoryService();
    boolean hasFinished = false;

    HistoricProcessInstance historicProcessInstance =
        historyService
            .createHistoricProcessInstanceQuery()
            .processInstanceId(processInstanceId)
            .singleResult();

    if (historicProcessInstance != null && historicProcessInstance.getEndTime() != null) {
      hasFinished = true;
    }

    return hasFinished;
  }

  public boolean isActivityWithVariableExecuting(
      String activityName, String variableName, Object expectedValue) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    List<Execution> executions =
        runtimeService.createExecutionQuery().activityId(activityName).list();

    for (Execution execution : executions) {
      Object variableValue = runtimeService.getVariable(execution.getId(), variableName);
      if (expectedValue.equals(variableValue)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Starts the workflow's trigger processes, as its stored definition configures them. A failure
   * to read the definition propagates before any process is started, so no trigger process an
   * older deployment left for an entity type the trigger is now deployed without is started.
   */
  public boolean triggerWorkflow(String workflowName) {
    // The trigger stays active while its workflow is suspended, so a manual start is refused here
    // as triggerByKey refuses it.
    if (isMainWorkflowSuspended(workflowName)) {
      throw new FlowableException(
          "Cannot start process instance. Workflow %s is suspended".formatted(workflowName));
    }
    RuntimeService runtimeService = processEngine.getRuntimeService();
    String baseProcessKey = getTriggerWorkflowId(workflowName);
    WorkflowDefinition workflowDefinition = getStoredWorkflowDefinition(workflowName);

    // Prefer the current workflow definition config to avoid triggering stale process keys left
    // behind by older deployments.
    List<String> triggerKeys =
        getConfiguredPeriodicTriggerProcessKeys(workflowDefinition, baseProcessKey);
    if (triggerKeys.isEmpty()) {
      triggerKeys = getDeployedTriggerProcessKeys(workflowDefinition, baseProcessKey);
    }
    return triggerKeys.isEmpty()
        ? startTriggerProcess(runtimeService, baseProcessKey)
        : triggerProcessDefinitions(runtimeService, triggerKeys);
  }

  private static WorkflowDefinition getStoredWorkflowDefinition(String workflowName) {
    WorkflowDefinitionRepository repository =
        (WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
    return repository.getByName(
        null, workflowName, repository.getFields("trigger"), Include.NON_DELETED, true);
  }

  /** Fallback for non-periodic trigger types, which deploy one process under the base key. */
  private static boolean startTriggerProcess(RuntimeService runtimeService, String baseProcessKey) {
    boolean isStarted = true;
    try {
      // Trigger BPMN's CallActivity has inheritBusinessKey=true; passing a businessKey
      // here ensures the spawned MainWorkflow inherits a non-null WorkflowInstance UUID.
      runtimeService.startProcessInstanceByKey(baseProcessKey, UUID.randomUUID().toString());
    } catch (FlowableObjectNotFoundException ex) {
      LOG.error("No process definition found for key: {}", baseProcessKey);
      isStarted = false;
    }
    return isStarted;
  }

  private boolean triggerProcessDefinitions(
      RuntimeService runtimeService, List<String> processKeys) {
    boolean anyStarted = false;
    for (String processKey : processKeys) {
      try {
        LOG.info("Triggering process with key: {}", processKey);
        runtimeService.startProcessInstanceByKey(processKey, UUID.randomUUID().toString());
        anyStarted = true;
      } catch (Exception e) {
        LOG.error("Failed to start process: {}", processKey, e);
      }
    }
    return anyStarted;
  }

  /**
   * The deployed trigger process of each entity type a periodic trigger lists, except the types the
   * trigger is deployed without: a process an older deployment left for one is not started.
   */
  private List<String> getConfiguredPeriodicTriggerProcessKeys(
      WorkflowDefinition workflowDefinition, String baseProcessKey) {
    WorkflowTriggerInterface trigger = workflowDefinition.getTrigger();
    List<String> processKeys = List.of();
    if (trigger != null && "periodicBatchEntity".equals(trigger.getType())) {
      Set<String> excludedEntityTypes =
          SinkEntityTypeRule.excludedTriggerEntityTypes(workflowDefinition);
      processKeys =
          getConfiguredEntityTypes(trigger).stream()
              .filter(entityType -> !excludedEntityTypes.contains(entityType))
              .map(
                  entityType ->
                      PeriodicBatchEntityTrigger.getTriggerProcessKey(baseProcessKey, entityType))
              .distinct()
              .filter(this::hasProcessDefinition)
              .toList();
    }
    return processKeys;
  }

  private boolean hasProcessDefinition(String processKey) {
    return processEngine
            .getRepositoryService()
            .createProcessDefinitionQuery()
            .processDefinitionKey(processKey)
            .latestVersion()
            .singleResult()
        != null;
  }

  /**
   * Every trigger process deployed under the workflow's prefix, except one an older deployment
   * left for an entity type the trigger is now deployed without, see {@link
   * SinkEntityTypeRule#excludedTriggerEntityTypes}.
   */
  private List<String> getDeployedTriggerProcessKeys(
      WorkflowDefinition workflowDefinition, String baseProcessKey) {
    Set<String> excludedKeys =
        SinkEntityTypeRule.excludedTriggerEntityTypes(workflowDefinition).stream()
            .map(
                entityType ->
                    PeriodicBatchEntityTrigger.getTriggerProcessKey(baseProcessKey, entityType))
            .collect(Collectors.toUnmodifiableSet());
    return processEngine
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKeyLike(baseProcessKey + "-%")
        .latestVersion()
        .list()
        .stream()
        .map(ProcessDefinition::getKey)
        .filter(processKey -> !excludedKeys.contains(processKey))
        .toList();
  }

  @SuppressWarnings("unchecked")
  private List<String> getConfiguredEntityTypes(WorkflowTriggerInterface trigger) {
    Object configObject = trigger.getConfig();
    if (configObject == null) {
      return List.of();
    }
    Map<String, Object> configMap = JsonUtils.getMap(configObject);
    Object entityTypesObject = configMap.get("entityTypes");

    if (entityTypesObject instanceof List<?> entityTypes) {
      return entityTypes.stream()
          .filter(Objects::nonNull)
          .map(Object::toString)
          .filter(entityType -> !entityType.isBlank())
          .toList();
    }

    if (entityTypesObject instanceof String entityType && !entityType.isBlank()) {
      return List.of(entityType);
    }

    return List.of();
  }

  public boolean isWorkflowSuspended(String workflowName) {
    List<ProcessDefinition> triggers = triggerDefinitions(workflowName);
    if (triggers.isEmpty()) {
      throw new IllegalArgumentException(
          "Process Definition not found for workflow: " + workflowName);
    }
    // Earlier servers suspended the trigger definitions instead of the main one.
    return isMainWorkflowSuspended(workflowName)
        || triggers.stream().allMatch(ProcessDefinition::isSuspended);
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
    return WorkflowSignalDispatcher.isSuspended(processEngine.getRepositoryService(), workflowName);
  }

  /**
   * Stops new runs and lets the open ones finish. An approval run is a call activity of its trigger
   * run, and Flowable refuses to end a call activity whose parent run or parent definition is
   * suspended, so the trigger stays active and the main definition is suspended instead; the
   * trigger's filter starts nothing while it is
   * (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
   */
  public void suspendWorkflow(String workflowName) {
    RepositoryService repositoryService = processEngine.getRepositoryService();
    List<ProcessDefinition> triggers = triggerDefinitions(workflowName);
    if (triggers.isEmpty()) {
      throw new IllegalArgumentException(
          "Process Definition not found for workflow: " + workflowName);
    }
    for (ProcessDefinition main : mainDefinitions(workflowName)) {
      if (!main.isSuspended()) {
        repositoryService.suspendProcessDefinitionById(main.getId(), false, null);
        LOG.debug(
            "Suspended process definition: {} (version {})", main.getKey(), main.getVersion());
      }
    }
    activateTriggers(triggers);
    activateSuspendedRuns(workflowName);
    LOG.info("Successfully suspended workflow '{}'", workflowName);
  }

  public void resumeWorkflow(String workflowName) {
    RepositoryService repositoryService = processEngine.getRepositoryService();
    List<ProcessDefinition> triggers = triggerDefinitions(workflowName);
    if (triggers.isEmpty()) {
      throw new IllegalArgumentException(
          "Process Definition not found for workflow: " + workflowName);
    }
    for (ProcessDefinition main : mainDefinitions(workflowName)) {
      if (main.isSuspended()) {
        repositoryService.activateProcessDefinitionById(main.getId(), false, null);
        LOG.debug(
            "Activated process definition: {} (version {})", main.getKey(), main.getVersion());
      }
    }
    activateTriggers(triggers);
    activateSuspendedRuns(workflowName);
    LOG.info("Successfully resumed workflow '{}'", workflowName);
  }

  /** Whether the workflow has a run in progress, in its main process or in one of its triggers. */
  public boolean hasOpenRuns(String workflowName) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    return runtimeService.createProcessInstanceQuery().processDefinitionKey(workflowName).count()
            > 0
        || runtimeService
                .createProcessInstanceQuery()
                .processDefinitionKeyLike(getTriggerWorkflowId(workflowName) + "%")
                .count()
            > 0;
  }

  private List<ProcessDefinition> triggerDefinitions(String workflowName) {
    return processEngine
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKeyLike(getTriggerWorkflowId(workflowName) + "%")
        .latestVersion()
        .list();
  }

  private List<ProcessDefinition> mainDefinitions(String workflowName) {
    return processEngine
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKey(workflowName)
        .latestVersion()
        .list();
  }

  // Earlier servers suspended the trigger definitions with their runs, which left open tasks
  // unable to finish; the triggers stay active now.
  private void activateTriggers(List<ProcessDefinition> triggers) {
    RepositoryService repositoryService = processEngine.getRepositoryService();
    for (ProcessDefinition trigger : triggers) {
      if (trigger.isSuspended()) {
        repositoryService.activateProcessDefinitionById(trigger.getId(), false, null);
        LOG.info(
            "Reactivated trigger definition {} (version {})",
            trigger.getKey(),
            trigger.getVersion());
      }
    }
  }

  private void activateSuspendedRuns(String workflowName) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    List<ProcessInstance> suspended = new ArrayList<>();
    suspended.addAll(
        runtimeService
            .createProcessInstanceQuery()
            .processDefinitionKeyLike(getTriggerWorkflowId(workflowName) + "%")
            .suspended()
            .list());
    suspended.addAll(
        runtimeService
            .createProcessInstanceQuery()
            .processDefinitionKey(workflowName)
            .suspended()
            .list());
    for (ProcessInstance run : suspended) {
      runtimeService.activateProcessInstanceById(run.getId());
      LOG.info("Reactivated suspended run {} of {}", run.getId(), run.getProcessDefinitionKey());
    }
  }

  public void terminateWorkflow(String workflowName) {
    RuntimeService runtimeService = processEngine.getRuntimeService();
    String triggerWorkflowId = getTriggerWorkflowId(workflowName);
    runtimeService
        .createProcessInstanceQuery()
        .processDefinitionKeyLike(triggerWorkflowId + "%")
        .list()
        .forEach(
            instance ->
                runtimeService.deleteProcessInstance(
                    instance.getId(), "Terminating all instances due to user request."));
  }

  /**
   * Terminates a single, specific workflow instance that has been superseded by a newer run.
   *
   * <p>Invoked from {@code CreateTask} when a fresh approval run produces a new task for an entity
   * that already had an open approval task from an earlier run. Only the superseded run's main
   * process instance (matched by business key = workflow instance id and the main process
   * definition key) is deleted, and the corresponding {@link WorkflowInstance} record is marked
   * SUPERSEDED while it is still running: a run that ended on its own meanwhile, such as a run a
   * reviewer just approved, keeps the status it ended with. Failures are swallowed: this is
   * best-effort cleanup of an orphaned Flowable process and must never propagate into — or roll
   * back — the caller's transaction.
   */
  /** Returns whether the run's process is gone: deleted now, or already ended before. */
  public boolean terminateWorkflowInstance(
      UUID workflowInstanceId, String mainWorkflowName, String reason) {
    // Marked before the delete: the end the deleted process records keeps a status set from
    // outside its run. Reason string is whitelisted in WorkflowFailureListener so PROCESS_CANCELLED
    // stays silent.
    endWorkflowInstance(workflowInstanceId, WorkflowInstance.WorkflowStatus.SUPERSEDED, reason);
    return deleteMainProcessInstanceQuietly(workflowInstanceId, mainWorkflowName, reason);
  }

  private boolean deleteMainProcessInstanceQuietly(
      UUID workflowInstanceId, String mainWorkflowName, String reason) {
    boolean isGone = true;
    try {
      ProcessInstance mainInstance =
          getRuntimeService()
              .createProcessInstanceQuery()
              .processInstanceBusinessKey(workflowInstanceId.toString())
              .processDefinitionKey(mainWorkflowName)
              .singleResult();
      if (mainInstance != null) {
        getRuntimeService().deleteProcessInstance(mainInstance.getId(), reason);
      }
    } catch (FlowableObjectNotFoundException e) {
      LOG.debug("Process instance for workflow {} already gone", workflowInstanceId);
    } catch (Exception e) {
      isGone = false;
      LOG.warn(
          "Failed to delete Flowable process for superseded workflow instance {}: {}",
          workflowInstanceId,
          e.getMessage());
    }
    return isGone;
  }

  /**
   * Records how a still-running workflow instance was ended from outside its run (superseded or
   * cancelled), with the reason, on the instance and its stage states. Best effort: a failure is
   * logged and never reaches the caller.
   */
  public void endWorkflowInstance(
      UUID workflowInstanceId, WorkflowInstance.WorkflowStatus status, String reason) {
    try {
      WorkflowInstanceRepository workflowInstanceRepository =
          (WorkflowInstanceRepository)
              Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE);
      if (workflowInstanceRepository.endRunningInstance(workflowInstanceId, status, reason)) {
        ((WorkflowInstanceStateRepository)
                Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE_STATE))
            .markInstanceStatesAs(workflowInstanceId, status, reason);
      }
    } catch (Exception e) {
      LOG.warn(
          "Failed to mark workflow instance {} as {}: {}",
          workflowInstanceId,
          status,
          e.getMessage());
    }
  }

  // The OM workflow instance id is the business key of every process the trigger starts.
  private void endWorkflowInstanceForBusinessKey(
      String businessKey, WorkflowInstance.WorkflowStatus status, String reason) {
    if (businessKey != null && !businessKey.isBlank()) {
      try {
        endWorkflowInstance(UUID.fromString(businessKey), status, reason);
      } catch (IllegalArgumentException e) {
        LOG.debug("Process business key {} is not a workflow instance id", businessKey);
      }
    }
  }

  public RuntimeService getRuntimeService() {
    return processEngine.getRuntimeService();
  }

  TaskService getTaskService() {
    return processEngine.getTaskService();
  }

  static Integer parseThresholdValue(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof Integer integerValue) {
      return integerValue;
    }
    if (value instanceof Number numericValue) {
      return numericValue.intValue();
    }
    if (value instanceof String stringValue && !stringValue.isBlank()) {
      try {
        return Integer.parseInt(stringValue.trim());
      } catch (NumberFormatException e) {
        LOG.warn("Invalid threshold value '{}'", stringValue);
      }
    }
    return null;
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
