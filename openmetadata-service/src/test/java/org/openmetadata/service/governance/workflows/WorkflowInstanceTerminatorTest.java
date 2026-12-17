package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityManager;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.flowable.job.api.JobQuery;
import org.jdbi.v3.core.transaction.TransactionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.WorkflowInstanceConflictException;
import org.openmetadata.service.governance.workflows.WorkflowInstanceTerminator.Engine;
import org.openmetadata.service.governance.workflows.WorkflowInstanceTerminator.TerminationOutcome;
import org.openmetadata.service.governance.workflows.WorkflowInstanceTerminator.TerminationRequest;
import org.openmetadata.service.governance.workflows.elements.triggers.impl.FetchEntitiesImpl;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository.StopRequest;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

class WorkflowInstanceTerminatorTest {

  private static final String SERVER_LOCK_OWNER = "this-server-executor";
  private static final String ROOT_ID = "trigger-root";
  private static final String CHILD_ID = "main-child";
  private static final String GRANDCHILD_ID = "nested-child";
  private static final String ROOT_DEFINITION_ID = "trigger-root-definition:1:1";

  private final UUID workflowInstanceId = UUID.randomUUID();
  private final RuntimeService runtimeService = mock(RuntimeService.class);
  private final ManagementService managementService = mock(ManagementService.class);
  private final RepositoryService repositoryService = mock(RepositoryService.class);
  private final WorkflowTaskCloser taskCloser = mock(WorkflowTaskCloser.class);
  private final WorkflowInstanceRepository instanceRepository =
      mock(WorkflowInstanceRepository.class);
  private final WorkflowInstanceStateRepository stateRepository =
      mock(WorkflowInstanceStateRepository.class);

  private final List<String> runningProcessInstanceIds = new ArrayList<>();
  private final List<String> deletedProcessInstanceIds = new ArrayList<>();
  private final List<String> deleteReasons = new ArrayList<>();
  private final AtomicReference<WorkflowInstance> storedInstance = new AtomicReference<>();
  private final AtomicReference<String> failedStagesReason = new AtomicReference<>();
  private final AtomicReference<StopRequest> recordedStopRequest = new AtomicReference<>();
  private Map<String, List<String>> childIdsBySuperId = Map.of();
  private Map<String, Long> jobsLockedHereByProcessInstanceId = Map.of();
  private boolean isStopRecordable = true;
  private boolean isRootAPeriodicBatchTrigger = true;

  private final TaskRepository taskRepository = mock(TaskRepository.class);
  private final Set<String> endedBeforeTheDelete = new HashSet<>();
  private MockedStatic<WorkflowTransaction> workflowTransaction;
  private MockedStatic<Entity> entity;

  private WorkflowInstanceTerminator terminator;
  private MockedStatic<CommandContextUtil> commandContextUtil;

  @BeforeEach
  void setUp() {
    terminator =
        new WorkflowInstanceTerminator(
            new Engine(runtimeService, managementService, repositoryService, SERVER_LOCK_OWNER),
            taskCloser,
            instanceRepository,
            stateRepository);
    when(runtimeService.createProcessInstanceQuery()).thenAnswer(invocation -> processQuery());
    when(managementService.createJobQuery()).thenAnswer(invocation -> jobQuery());
    when(taskRepository.lockAllAsListedOnceHeld(any())).thenCallRealMethod();
    // The transaction's boundary is covered by WorkflowTransactionTest; here it runs the work only.
    workflowTransaction = mockStatic(WorkflowTransaction.class);
    workflowTransaction
        .when(() -> WorkflowTransaction.run(any()))
        .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
    entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityRepository(Entity.TASK)).thenReturn(taskRepository);
    when(repositoryService.getBpmnModel(ROOT_DEFINITION_ID))
        .thenAnswer(
            invocation ->
                triggerModel(
                    isRootAPeriodicBatchTrigger
                        ? FetchEntitiesImpl.class.getName()
                        : "org.example.FilterEntityImpl"));
    doAnswer(
            invocation -> {
              // Flowable cascades the delete of a root into its call-activity children.
              String rootId = invocation.getArgument(0);
              deletedProcessInstanceIds.add(rootId);
              deleteReasons.add(invocation.getArgument(1));
              runningProcessInstanceIds.removeAll(
                  WorkflowInstanceTerminator.collectProcessTree(List.of(rootId), this::childIdsOf));
              return null;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());
    // A delete checks the run is still there in the command that deletes it.
    ExecutionEntityManager executions = mock(ExecutionEntityManager.class);
    when(executions.findById(anyString()))
        .thenAnswer(
            invocation ->
                runningProcessInstanceIds.contains(invocation.<String>getArgument(0))
                        && !endedBeforeTheDelete.contains(invocation.<String>getArgument(0))
                    ? mock(ExecutionEntity.class)
                    : null);
    commandContextUtil = mockStatic(CommandContextUtil.class);
    commandContextUtil
        .when(() -> CommandContextUtil.getExecutionEntityManager(any()))
        .thenReturn(executions);
    when(managementService.executeCommand(any(Command.class)))
        .thenAnswer(
            invocation ->
                invocation.<Command<?>>getArgument(0).execute(mock(CommandContext.class)));
    when(instanceRepository.getByIdOrNotFound(workflowInstanceId))
        .thenAnswer(invocation -> storedInstance.get());
    doAnswer(
            invocation -> {
              storedInstance.set(
                  storedInstance
                      .get()
                      .withStatus(WorkflowStatus.FAILURE)
                      .withException(invocation.getArgument(1)));
              return null;
            })
        .when(instanceRepository)
        .markInstanceAsFailed(any(UUID.class), anyString());
    doAnswer(
            invocation -> {
              failedStagesReason.set(invocation.getArgument(1));
              return null;
            })
        .when(stateRepository)
        .markRunningStatesAsFailed(any(UUID.class), anyString());
    doAnswer(
            invocation -> {
              if (isStopRecordable) {
                recordedStopRequest.set(invocation.getArgument(1));
              }
              return isStopRecordable;
            })
        .when(instanceRepository)
        .requestStop(any(UUID.class), any(StopRequest.class));
  }

  @AfterEach
  void tearDown() {
    workflowTransaction.close();
    entity.close();
    commandContextUtil.close();
  }

  @Test
  void collectProcessTreeListsRootsBeforeEveryDescendant() {
    Map<String, List<String>> children =
        Map.of(
            "root-a", List.of("a-child-1", "a-child-2"),
            "a-child-1", List.of("a-grandchild"),
            "root-b", List.of("b-child"));

    List<String> tree =
        WorkflowInstanceTerminator.collectProcessTree(
            List.of("root-a", "root-b"), id -> children.getOrDefault(id, List.of()));

    assertEquals(
        List.of("root-a", "root-b", "a-child-1", "a-child-2", "b-child", "a-grandchild"), tree);
  }

  @Test
  void collectProcessTreeVisitsEachInstanceOnce() {
    Map<String, List<String>> children =
        Map.of("root", List.of("child", "child"), "child", List.of("root"));

    List<String> tree =
        WorkflowInstanceTerminator.collectProcessTree(
            List.of("root"), id -> children.getOrDefault(id, List.of()));

    assertEquals(List.of("root", "child"), tree);
  }

  @Test
  void onlyARunningProcessOrARunningRecordCanBeTerminated() {
    assertTrue(WorkflowInstanceTerminator.isTerminable(WorkflowStatus.FINISHED, true));
    assertTrue(WorkflowInstanceTerminator.isTerminable(WorkflowStatus.RUNNING, false));
    assertFalse(WorkflowInstanceTerminator.isTerminable(WorkflowStatus.FINISHED, false));
    assertFalse(WorkflowInstanceTerminator.isTerminable(WorkflowStatus.FAILURE, false));
  }

  @Test
  void terminateDeletesOnlyTheRootAndNeverAChild() {
    givenRunningTree();

    TerminationOutcome outcome = terminator.terminate(request("pod died"));
    WorkflowInstance terminated = outcome.workflowInstance();

    assertFalse(outcome.stopRequested());
    assertEquals(
        "Terminated by admin: pod died",
        recordedStopRequest.get().reason(),
        "a job of the instance executing on another server stops at its next batch boundary");
    assertEquals(List.of(ROOT_ID), deletedProcessInstanceIds);
    assertEquals(List.of(Workflow.TERMINATED_BY_ADMIN), deleteReasons);
    assertTrue(runningProcessInstanceIds.isEmpty());
    assertEquals(WorkflowStatus.FAILURE, terminated.getStatus());
    assertEquals("Terminated by admin: pod died", terminated.getException());
    assertEquals("Terminated by admin: pod died", failedStagesReason.get());
  }

  @Test
  void aJobHeldByThisServerIsAskedToStopInsteadOfBeingDeleted() {
    givenRunningTree();
    jobsLockedHereByProcessInstanceId = Map.of(CHILD_ID, 1L);
    long before = System.currentTimeMillis();

    TerminationOutcome outcome = terminator.terminate(request("sink running"));

    assertTrue(outcome.stopRequested());
    assertEquals(WorkflowStatus.RUNNING, outcome.workflowInstance().getStatus());
    assertEquals(List.of(ROOT_ID, CHILD_ID, GRANDCHILD_ID), runningProcessInstanceIds);
    verify(runtimeService, never()).deleteProcessInstance(anyString(), anyString());
    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
    verify(instanceRepository, never()).markInstanceAsFailed(any(UUID.class), anyString());
    StopRequest stopRequest = recordedStopRequest.get();
    assertTrue(stopRequest.requested());
    assertEquals("Terminated by admin: sink running", stopRequest.reason());
    assertEquals("admin", stopRequest.requestedBy());
    assertTrue(stopRequest.requestedAt() >= before);
  }

  @Test
  void terminateRepairsARunningRecordWithNoProcessLeft() {
    storedInstance.set(instance(WorkflowStatus.RUNNING));

    WorkflowInstance terminated =
        terminator.terminate(request("orphaned record")).workflowInstance();

    assertTrue(deletedProcessInstanceIds.isEmpty());
    assertEquals(WorkflowStatus.FAILURE, terminated.getStatus());
  }

  @Test
  void terminateRejectsAnInstanceThatHasAlreadyEnded() {
    storedInstance.set(instance(WorkflowStatus.FINISHED));

    assertThrows(
        WorkflowInstanceConflictException.class, () -> terminator.terminate(request(null)));

    assertEquals(WorkflowStatus.FINISHED, storedInstance.get().getStatus());
  }

  @Test
  void terminateKeepsTheOutcomeOfAProcessThatEndedOnItsOwn() {
    givenRunningTree();
    storedInstance.set(instance(WorkflowStatus.FINISHED));

    WorkflowInstance terminated = terminator.terminate(request(null)).workflowInstance();

    assertTrue(runningProcessInstanceIds.isEmpty());
    assertEquals(WorkflowStatus.FINISHED, terminated.getStatus());
    verify(instanceRepository, never()).markInstanceAsFailed(any(UUID.class), anyString());
  }

  @Test
  void anInstanceMarkedExceptionByAFailedJobAttemptIsTerminatedWithTheAdminsReason() {
    givenRunningTree();
    storedInstance.set(instance(WorkflowStatus.EXCEPTION).withException("attempt failed"));

    WorkflowInstance terminated = terminator.terminate(request("retrying")).workflowInstance();

    assertTrue(runningProcessInstanceIds.isEmpty());
    assertEquals(WorkflowStatus.FAILURE, terminated.getStatus());
    assertEquals("Terminated by admin: retrying", terminated.getException());
  }

  @Test
  void anInstanceMarkedExceptionWhoseJobRunsHereIsAskedToStop() {
    givenRunningTree();
    storedInstance.set(instance(WorkflowStatus.EXCEPTION).withException("attempt failed"));
    jobsLockedHereByProcessInstanceId = Map.of(CHILD_ID, 1L);

    TerminationOutcome outcome = terminator.terminate(request("retrying"));

    assertTrue(outcome.stopRequested());
    assertEquals("Terminated by admin: retrying", recordedStopRequest.get().reason());
    verify(runtimeService, never()).deleteProcessInstance(anyString(), anyString());
  }

  @Test
  void aJobHeldByThisServerOfATriggerThatReadsNoStopRequestIsRefused() {
    givenRunningTree();
    isRootAPeriodicBatchTrigger = false;
    jobsLockedHereByProcessInstanceId = Map.of(CHILD_ID, 1L);

    WorkflowInstanceConflictException refused =
        assertThrows(
            WorkflowInstanceConflictException.class,
            () -> terminator.terminate(request("approval running")));

    assertTrue(refused.getMessage().contains("retry after it finishes"), refused.getMessage());
    assertNull(recordedStopRequest.get(), "no process of the instance reads a stop request");
    verify(instanceRepository, never()).requestStop(any(UUID.class), any(StopRequest.class));
    verify(runtimeService, never()).deleteProcessInstance(anyString(), anyString());
    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
    assertEquals(WorkflowStatus.RUNNING, storedInstance.get().getStatus());
  }

  @Test
  void aTriggerThatReadsNoStopRequestIsDeletedWithoutOne() {
    givenRunningTree();
    isRootAPeriodicBatchTrigger = false;

    TerminationOutcome outcome = terminator.terminate(request("pod died"));

    assertFalse(outcome.stopRequested());
    assertNull(recordedStopRequest.get());
    assertEquals(List.of(ROOT_ID), deletedProcessInstanceIds);
    assertEquals(WorkflowStatus.FAILURE, outcome.workflowInstance().getStatus());
    assertEquals("Terminated by admin: pod died", outcome.workflowInstance().getException());
  }

  @Test
  void aConcurrentChangeToTheProcessThatPersistsFailsTheWholeTerminationAsAConflict() {
    givenRunningTree();
    isRootAPeriodicBatchTrigger = false;
    // What the boundary throws once its replays are spent: the engine conflict, recorded as the
    // serialization failure that replays the unit.
    TransactionException revisionChanged =
        new TransactionException(
            "rolled back",
            new SQLTransactionRollbackException(
                "revision changed",
                "40001",
                new FlowableOptimisticLockingException("revision changed")));
    doAnswer(
            invocation -> {
              throw revisionChanged;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());

    WorkflowInstanceConflictException conflict =
        assertThrows(
            WorkflowInstanceConflictException.class, () -> terminator.terminate(request(null)));

    assertSame(revisionChanged, conflict.getCause());

    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
    verify(instanceRepository, never()).markInstanceAsFailed(any(UUID.class), anyString());
  }

  @Test
  void openTasksOfTheTreeAreLookedUpBeforeTheDeleteAndClosedOnlyAfterIt() {
    givenRunningTree();
    List<UUID> openTaskIds = List.of(UUID.randomUUID(), UUID.randomUUID());
    when(taskCloser.findTaskIds(List.of(ROOT_ID, CHILD_ID, GRANDCHILD_ID))).thenReturn(openTaskIds);

    TerminationOutcome outcome = terminator.terminate(request("pod died"));

    assertFalse(outcome.stopRequested());
    InOrder order = inOrder(taskCloser, runtimeService);
    order.verify(taskCloser, atLeastOnce()).findTaskIds(List.of(ROOT_ID, CHILD_ID, GRANDCHILD_ID));
    order.verify(runtimeService).deleteProcessInstance(ROOT_ID, Workflow.TERMINATED_BY_ADMIN);
    order.verify(taskCloser).closeTasks(openTaskIds, "admin", "Terminated by admin: pod died");
  }

  @Test
  void theOpenTasksAndTheirSubjectsAreLockedBeforeTheDelete() {
    givenRunningTree();
    List<UUID> openTaskIds = List.of(UUID.randomUUID(), UUID.randomUUID());
    when(taskCloser.findTaskIds(List.of(ROOT_ID, CHILD_ID, GRANDCHILD_ID))).thenReturn(openTaskIds);

    terminator.terminate(request("pod died"));

    InOrder order = inOrder(taskRepository, runtimeService, taskCloser);
    order.verify(taskRepository).lockAllForWorkflow(openTaskIds);
    order.verify(runtimeService).deleteProcessInstance(ROOT_ID, Workflow.TERMINATED_BY_ADMIN);
    order.verify(taskCloser).closeTasks(openTaskIds, "admin", "Terminated by admin: pod died");
  }

  // The listed task was decided while the termination waited for its subject; the resolution
  // opened the next stage's task meanwhile.
  @Test
  void aTaskOpenedWhileTheTerminationWaitedIsLockedAndClosedWithTheRun() {
    givenRunningTree();
    UUID decidedMeanwhile = UUID.randomUUID();
    UUID openedMeanwhile = UUID.randomUUID();
    when(taskCloser.findTaskIds(List.of(ROOT_ID, CHILD_ID, GRANDCHILD_ID)))
        .thenReturn(List.of(decidedMeanwhile), List.of(openedMeanwhile));

    terminator.terminate(request("pod died"));

    InOrder order = inOrder(taskRepository, runtimeService, taskCloser);
    order.verify(taskRepository).lockAllForWorkflow(List.of(decidedMeanwhile));
    order.verify(taskRepository).lockAllForWorkflow(List.of(openedMeanwhile));
    order.verify(runtimeService).deleteProcessInstance(ROOT_ID, Workflow.TERMINATED_BY_ADMIN);
    order
        .verify(taskCloser)
        .closeTasks(List.of(openedMeanwhile), "admin", "Terminated by admin: pod died");
  }

  @Test
  void aProcessThatEndedBeforeTheDeleteIsNotDeletedAndTheRunIsStillTerminated() {
    givenRunningTree();
    endedBeforeTheDelete.add(ROOT_ID);

    TerminationOutcome outcome = terminator.terminate(request("pod died"));

    verify(runtimeService, never()).deleteProcessInstance(anyString(), anyString());
    assertEquals(WorkflowStatus.FAILURE, outcome.workflowInstance().getStatus());
  }

  @Test
  void anInstanceThatEndedWhileItsJobStillRunsIsRefusedWithoutClosingAnything() {
    givenRunningTree();
    storedInstance.set(instance(WorkflowStatus.FINISHED));
    jobsLockedHereByProcessInstanceId = Map.of(CHILD_ID, 1L);
    isStopRecordable = false;

    assertThrows(
        WorkflowInstanceConflictException.class, () -> terminator.terminate(request("late")));

    assertEquals(WorkflowStatus.FINISHED, storedInstance.get().getStatus());
    verify(runtimeService, never()).deleteProcessInstance(anyString(), anyString());
    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
  }

  @Test
  void aPeriodicBatchWhoseRowsStayHeldIsAskedToStopInsteadOfBeingDeleted() {
    givenRunningTree();
    givenTheDeleteWaitsOutItsLocks();

    TerminationOutcome outcome = terminator.terminate(request("stuck"));

    assertTrue(outcome.stopRequested());
    verify(instanceRepository, never()).markInstanceAsFailed(any(UUID.class), anyString());
    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
  }

  @Test
  void aDeleteStillBlockedAfterTheBoundedWaitRefusesARunThatReadsNoStopRequest() {
    givenRunningTree();
    isRootAPeriodicBatchTrigger = false;
    FlowableException lockWait = givenTheDeleteWaitsOutItsLocks();

    WorkflowInstanceConflictException refused =
        assertThrows(
            WorkflowInstanceConflictException.class, () -> terminator.terminate(request("stuck")));

    assertSame(lockWait, refused.getCause());
    verify(instanceRepository, never()).markInstanceAsFailed(any(UUID.class), anyString());
    verify(taskCloser, never()).closeTasks(any(), anyString(), anyString());
  }

  private FlowableException givenTheDeleteWaitsOutItsLocks() {
    FlowableException lockWait =
        new FlowableException(
            "Could not flush deletes",
            new SQLTransactionRollbackException("Lock wait timeout exceeded", "40001", 1205));
    doAnswer(
            invocation -> {
              throw lockWait;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());
    return lockWait;
  }

  @Test
  void aDeleteFailureThatIsNotALockConflictPropagatesUnchanged() {
    givenRunningTree();
    IllegalStateException unrelated = new IllegalStateException("engine is closed");
    doAnswer(
            invocation -> {
              throw unrelated;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());

    IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> terminator.terminate(request(null)));

    assertSame(unrelated, thrown);
  }

  @Test
  void lockConflictsAreRecognisedAnywhereInTheCauseChain() {
    assertTrue(isLockConflict(new SQLException("lock wait timeout", "HY000", 1205)));
    assertTrue(isLockConflict(new SQLException("deadlock", "HY000", 1213)));
    assertTrue(isLockConflict(new SQLException("serialization failure", "40001")));
    assertTrue(isLockConflict(new SQLException("deadlock detected", "40P01")));
    assertTrue(isLockConflict(new SQLException("lock not available", "55P03")));
    assertFalse(isLockConflict(new SQLException("duplicate key", "23000", 1062)));
    assertFalse(isLockConflict(new IllegalStateException("engine is closed")));
    assertFalse(DeadlockRetry.isDeadlock(null));
  }

  private static boolean isLockConflict(SQLException sqlError) {
    return DeadlockRetry.isDeadlock(
        new RuntimeException("JDBI", new FlowableException("Flowable", sqlError)));
  }

  private static boolean isLockConflict(RuntimeException failure) {
    return DeadlockRetry.isDeadlock(failure);
  }

  private void givenRunningTree() {
    storedInstance.set(instance(WorkflowStatus.RUNNING));
    runningProcessInstanceIds.addAll(List.of(ROOT_ID, CHILD_ID, GRANDCHILD_ID));
    childIdsBySuperId = Map.of(ROOT_ID, List.of(CHILD_ID), CHILD_ID, List.of(GRANDCHILD_ID));
  }

  private TerminationRequest request(String reason) {
    return new TerminationRequest(workflowInstanceId, reason, "admin");
  }

  private WorkflowInstance instance(WorkflowStatus status) {
    return new WorkflowInstance().withId(workflowInstanceId).withStatus(status);
  }

  private List<String> childIdsOf(String processInstanceId) {
    return childIdsBySuperId.getOrDefault(processInstanceId, List.of());
  }

  private ProcessInstanceQuery processQuery() {
    AtomicReference<String> superId = new AtomicReference<>();
    AtomicReference<String> processInstanceId = new AtomicReference<>();
    ProcessInstanceQuery query = mock(ProcessInstanceQuery.class, RETURNS_SELF);
    when(query.processInstanceId(anyString()))
        .thenAnswer(
            invocation -> {
              processInstanceId.set(invocation.getArgument(0));
              return query;
            });
    when(query.count())
        .thenAnswer(
            invocation ->
                runningProcessInstanceIds.contains(processInstanceId.get())
                        && !endedBeforeTheDelete.contains(processInstanceId.get())
                    ? 1L
                    : 0L);
    when(query.superProcessInstanceId(anyString()))
        .thenAnswer(
            invocation -> {
              superId.set(invocation.getArgument(0));
              return query;
            });
    when(query.list())
        .thenAnswer(
            invocation ->
                runningProcessInstanceIds.stream()
                    .filter(
                        id ->
                            superId.get() == null
                                ? ROOT_ID.equals(id)
                                : isChildOf(id, superId.get()))
                    .map(this::processInstance)
                    .toList());
    return query;
  }

  private boolean isChildOf(String processInstanceId, String superId) {
    return childIdsOf(superId).contains(processInstanceId);
  }

  private ProcessInstance processInstance(String processInstanceId) {
    ProcessInstance processInstance = mock(ProcessInstance.class);
    when(processInstance.getId()).thenReturn(processInstanceId);
    when(processInstance.getProcessDefinitionId()).thenReturn(ROOT_DEFINITION_ID);
    return processInstance;
  }

  private static BpmnModel triggerModel(String fetchOrFilterImplementation) {
    ServiceTask task = new ServiceTask();
    task.setId("trigger-task");
    task.setImplementation(fetchOrFilterImplementation);
    Process process = new Process();
    process.setId("WorkflowTrigger");
    process.addFlowElement(task);
    BpmnModel model = new BpmnModel();
    model.addProcess(process);
    return model;
  }

  private JobQuery jobQuery() {
    AtomicReference<String> processInstanceId = new AtomicReference<>();
    AtomicReference<String> lockOwner = new AtomicReference<>();
    JobQuery query = mock(JobQuery.class, RETURNS_SELF);
    when(query.processInstanceId(anyString()))
        .thenAnswer(
            invocation -> {
              processInstanceId.set(invocation.getArgument(0));
              return query;
            });
    when(query.lockOwner(anyString()))
        .thenAnswer(
            invocation -> {
              lockOwner.set(invocation.getArgument(0));
              return query;
            });
    when(query.count())
        .thenAnswer(
            invocation ->
                SERVER_LOCK_OWNER.equals(lockOwner.get())
                    ? jobsLockedHereByProcessInstanceId.getOrDefault(processInstanceId.get(), 0L)
                    : 0L);
    return query;
  }
}
