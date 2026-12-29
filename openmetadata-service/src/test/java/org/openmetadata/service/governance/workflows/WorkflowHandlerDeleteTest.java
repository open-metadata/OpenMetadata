package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ManagementService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.repository.ProcessDefinitionQuery;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.flowable.job.api.DeadLetterJobQuery;
import org.flowable.job.api.JobQuery;
import org.flowable.job.api.SuspendedJobQuery;
import org.flowable.job.api.TimerJobQuery;
import org.flowable.task.api.TaskQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.governance.workflows.WorkflowInstanceState;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;

/** What {@link WorkflowHandler#deleteWorkflowDefinition} records on a run Flowable may not delete. */
class WorkflowHandlerDeleteTest {

  private static final String WORKFLOW_NAME = "approval";
  private static final String PROCESS_ID = "process-1";

  private final UUID runId = UUID.randomUUID();
  private final RuntimeService runtimeService = mock(RuntimeService.class);
  private final List<ProcessInstance> liveProcesses = new ArrayList<>();
  private final List<WorkflowStatus> recordedEnds = new ArrayList<>();
  private final List<String> deletedProcessIds = new ArrayList<>();
  private final ProcessInstance process = mock(ProcessInstance.class);
  private int refusedDeletes;
  private boolean deletedElsewhere;
  private WorkflowHandler workflowHandler;

  @BeforeEach
  void setUp() throws ReflectiveOperationException {
    when(process.getId()).thenReturn(PROCESS_ID);
    when(process.getBusinessKey()).thenReturn(runId.toString());
    liveProcesses.add(process);
    when(runtimeService.createProcessInstanceQuery()).thenAnswer(ignored -> liveProcessQuery());
    doAnswer(
            invocation -> {
              deletedProcessIds.add(invocation.getArgument(0));
              if (refusedDeletes > 0) {
                refusedDeletes--;
                throw new FlowableOptimisticLockingException("another thread moved the process on");
              }
              liveProcesses.clear();
              if (deletedElsewhere) {
                throw new FlowableObjectNotFoundException("no process instance found");
              }
              return null;
            })
        .when(runtimeService)
        .deleteProcessInstance(anyString(), anyString());

    ProcessEngine processEngine = engine();
    workflowHandler = mock(WorkflowHandler.class, withSettings().defaultAnswer(CALLS_REAL_METHODS));
    Field processEngineField = WorkflowHandler.class.getDeclaredField("processEngine");
    processEngineField.setAccessible(true);
    processEngineField.set(workflowHandler, processEngine);

    WorkflowInstanceRepository runs = mock(WorkflowInstanceRepository.class);
    when(runs.endRunningInstance(any(), any(), anyString()))
        .thenAnswer(invocation -> recordedEnds.add(invocation.getArgument(1)));
    Entity.registerEntity(WorkflowInstance.class, Entity.WORKFLOW_INSTANCE, runs);
    Entity.registerEntity(
        WorkflowInstanceState.class,
        Entity.WORKFLOW_INSTANCE_STATE,
        mock(WorkflowInstanceStateRepository.class));
    Entity.registerEntity(Task.class, Entity.TASK, mock(TaskRepository.class));
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
  }

  @Test
  void aRunWhoseProcessCouldNotBeDeletedIsNotRecordedAsEnded() {
    refusedDeletes = Integer.MAX_VALUE;

    workflowHandler.deleteWorkflowDefinition(new WorkflowDefinition().withName(WORKFLOW_NAME));

    assertEquals(1, liveProcesses.size(), "processes left running");
    assertEquals(List.of(), recordedEnds);
  }

  @Test
  void aRunDeletedOnALaterAttemptIsRecordedAsCancelledOnce() {
    refusedDeletes = 1;

    workflowHandler.deleteWorkflowDefinition(new WorkflowDefinition().withName(WORKFLOW_NAME));

    assertEquals(0, liveProcesses.size(), "processes left running");
    assertEquals(List.of(WorkflowStatus.CANCELLED), recordedEnds);
  }

  /** A process another delete removed records no end of its own, so its run would stay RUNNING. */
  @Test
  void aRunWhoseProcessWasDeletedMeanwhileIsRecordedAsCancelled() {
    deletedElsewhere = true;

    workflowHandler.deleteWorkflowDefinition(new WorkflowDefinition().withName(WORKFLOW_NAME));

    assertEquals(List.of(WorkflowStatus.CANCELLED), recordedEnds);
  }

  /**
   * Deleting a called process on its own completes the call, so its trigger would carry on and
   * record the run as FINISHED.
   */
  @Test
  void aProcessCalledByATriggerIsDeletedThroughThatTrigger() {
    when(process.getRootProcessInstanceId()).thenReturn("trigger-1");

    workflowHandler.deleteWorkflowDefinition(new WorkflowDefinition().withName(WORKFLOW_NAME));

    assertEquals(List.of("trigger-1"), deletedProcessIds);
  }

  /** Answers from {@link #liveProcesses}; the process has no parent and calls no other. */
  private ProcessInstanceQuery liveProcessQuery() {
    ProcessInstanceQuery query = mock(ProcessInstanceQuery.class, RETURNS_SELF);
    when(query.list()).thenAnswer(ignored -> List.copyOf(liveProcesses));
    when(query.count()).thenAnswer(ignored -> (long) liveProcesses.size());
    ProcessInstanceQuery calledProcesses = mock(ProcessInstanceQuery.class, RETURNS_SELF);
    when(query.superProcessInstanceId(anyString())).thenReturn(calledProcesses);
    return query;
  }

  /** An engine with one deployed version of the workflow, no trigger and no jobs. */
  private ProcessEngine engine() {
    ProcessDefinition definition = mock(ProcessDefinition.class);
    when(definition.getId()).thenReturn("approval:1:1");
    when(definition.getKey()).thenReturn(WORKFLOW_NAME);
    when(definition.getDeploymentId()).thenReturn("deployment-1");
    ProcessDefinitionQuery mainDefinitions = mock(ProcessDefinitionQuery.class);
    when(mainDefinitions.list()).thenReturn(List.of(definition));
    ProcessDefinitionQuery definitions = mock(ProcessDefinitionQuery.class, RETURNS_SELF);
    when(definitions.processDefinitionKey(WORKFLOW_NAME)).thenReturn(mainDefinitions);
    RepositoryService repositoryService = mock(RepositoryService.class);
    when(repositoryService.createProcessDefinitionQuery()).thenReturn(definitions);

    ManagementService jobs = mock(ManagementService.class);
    DeadLetterJobQuery deadLetterJobs = mock(DeadLetterJobQuery.class, RETURNS_SELF);
    TimerJobQuery timerJobs = mock(TimerJobQuery.class, RETURNS_SELF);
    SuspendedJobQuery suspendedJobs = mock(SuspendedJobQuery.class, RETURNS_SELF);
    JobQuery readyJobs = mock(JobQuery.class, RETURNS_SELF);
    when(jobs.createDeadLetterJobQuery()).thenReturn(deadLetterJobs);
    when(jobs.createTimerJobQuery()).thenReturn(timerJobs);
    when(jobs.createSuspendedJobQuery()).thenReturn(suspendedJobs);
    when(jobs.createJobQuery()).thenReturn(readyJobs);

    TaskService taskService = mock(TaskService.class);
    TaskQuery openTasks = mock(TaskQuery.class, RETURNS_SELF);
    when(taskService.createTaskQuery()).thenReturn(openTasks);

    ProcessEngine processEngine = mock(ProcessEngine.class);
    when(processEngine.getRuntimeService()).thenReturn(runtimeService);
    when(processEngine.getRepositoryService()).thenReturn(repositoryService);
    when(processEngine.getManagementService()).thenReturn(jobs);
    when(processEngine.getTaskService()).thenReturn(taskService);
    return processEngine;
  }
}
