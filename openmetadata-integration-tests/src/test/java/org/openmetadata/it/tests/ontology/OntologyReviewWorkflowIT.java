package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrate;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrateRepositoryTables;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withDatabase;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withRepositories;

import java.net.URI;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.ProcessEngines;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.governance.workflows.OntologyReviewReconciler;
import org.openmetadata.service.governance.workflows.OntologyWorkflowDecision;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowHandler.TaskResolutionOutcome;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.OntologyReview;
import org.openmetadata.service.tasks.TaskReviewVotes;

/**
 * Ontology review votes resolve through the workflow engine, and a cancelled review leaves the
 * record its reconciler acts on only when the cancellation commits.
 *
 * <p>The voting test replaces the server's {@link WorkflowHandler} singleton with one bound to a
 * scratch workflow engine, which every concurrent workflow on the server would use. The
 * cancellation test asserts on the review-execution record that the server's own review reconciler
 * deletes on its next pass, so on the server's database that pass races the assertion. Both run on
 * a scratch database, with the static entity registry swapped to it, and the class runs alone.
 */
@Tag(TestLane.SERIAL)
class OntologyReviewWorkflowIT {
  private static final URI NAMESPACE = URI.create("https://example.org/sales/");

  @Test
  void existingWorkflowEngineCountsDistinctVotesAndFailsClosed() {
    ConnectionType dialect = ScratchDatabase.dialect();
    final WorkflowHandler serverWorkflow = WorkflowHandler.getInstance();
    final var serverEngine = ProcessEngines.getDefaultProcessEngine();
    withDatabase(handle -> assertWorkflowVoting(handle, dialect));
    assertSame(serverWorkflow, WorkflowHandler.getInstance());
    assertSame(serverEngine, ProcessEngines.getDefaultProcessEngine());
  }

  @Test
  void closingTheScratchReviewRestoresTheTaskRepository() {
    final Object serverTasks = Entity.getEntityRepository(Entity.TASK);
    withScratchReview(
        ScratchDatabase.dialect(),
        fixture -> assertSame(fixture.tasks(), Entity.getEntityRepository(Entity.TASK)));
    assertSame(serverTasks, Entity.getEntityRepository(Entity.TASK));
  }

  @Test
  void cancellationRollsBackWithItsTaskAndRejectsStaleTaskWrites() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withScratchReview(
        dialect,
        fixture -> {
          assertThrows(
              IllegalStateException.class,
              () ->
                  fixture
                      .tasks()
                      .executeInTransaction(
                          () -> {
                            fixture.cancel();
                            throw new IllegalStateException("Roll back task cancellation");
                          }));
          assertEquals(TaskEntityStatus.Open, fixture.storedTask().getStatus());
          assertEquals(EntityStatus.IN_REVIEW, fixture.definition().getEntityStatus());
          assertNull(
              Entity.getCollectionDAO()
                  .entityExtensionDAO()
                  .getExtension(fixture.task().getId(), OntologyReviewReconciler.EXTENSION));
          fixture.cancel();
          assertNotNull(
              Entity.getCollectionDAO()
                  .entityExtensionDAO()
                  .getExtension(fixture.task().getId(), OntologyReviewReconciler.EXTENSION));
          assertThrows(
              PreconditionFailedException.class,
              () ->
                  fixture
                      .tasks()
                      .update(
                          null,
                          fixture.task(),
                          JsonUtils.deepCopy(fixture.task(), Task.class)
                              .withDescription("Late task edit"),
                          "admin"));
          assertEquals(TaskEntityStatus.Cancelled, fixture.storedTask().getStatus());
        });
  }

  /**
   * A review on a scratch database, with the static entity registry swapped to it, so the server's
   * own review reconciler, which reads the server's database, never sees it.
   */
  private static void withScratchReview(
      ConnectionType dialect, Consumer<OntologyReviewFixture> assertion) {
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          migrateRepositoryTables(handle, dialect);
          withRepositories(
              handle,
              () -> {
                new OntologyRepository();
                new OntologyReleaseRepository();
                assertion.accept(
                    OntologyReviewFixture.create(new TaskRepository(), "Sales", UUID.randomUUID()));
              });
        });
  }

  private static void assertWorkflowVoting(Handle handle, ConnectionType dialect) {
    migrateRepositoryTables(handle, dialect);
    withRepositories(handle, () -> assertWorkflowVoting(workflowConfig(handle, dialect)));
  }

  private static void assertWorkflowVoting(OpenMetadataApplicationConfig config) {
    new UserRepository();
    new TaskRepository();
    createVoter("alice");
    createVoter("bob");
    final WorkflowHandler serverWorkflow = WorkflowHandler.getInstance();
    final var serverEngine = ProcessEngines.getDefaultProcessEngine();
    // The suite already owns a running engine. Give the voting test its own scratch engine.
    bindWorkflowHandler(null);
    try {
      WorkflowHandler.initialize(config, true);
      WorkflowHandler workflow = WorkflowHandler.getInstance();
      ProcessEngineConfiguration engine = workflow.getProcessEngineConfiguration();
      engine
          .getRepositoryService()
          .createDeployment()
          .addString("ontology-vote-test.bpmn20.xml", votingProcess())
          .deploy();
      UUID taskId = createVotingTask();
      engine
          .getRuntimeService()
          .startProcessInstanceByKey(
              "ontologyVoteTest",
              Map.of(
                  "customTaskId",
                  taskId.toString(),
                  "approvalThreshold",
                  2,
                  "rejectionThreshold",
                  1));

      assertEquals(
          TaskResolutionOutcome.WAITING_FOR_VOTES,
          workflow.resolveTaskOutcome(taskId, vote("alice")));
      assertEquals(List.of("alice"), workflow.approvalTaskContext(taskId).voters());
      assertEquals("Review", workflow.approvalTaskContext(taskId).nodeName());
      assertTrue(workflow.hasVoted(taskId, "alice"));
      assertFalse(workflow.hasVoted(taskId, "bob"));
      assertThrows(
          TaskStateConflictException.class,
          () -> workflow.resolveTaskOutcome(taskId, vote("alice")));
      assertEquals(List.of("alice"), workflow.approvalTaskContext(taskId).voters());
      assertEquals(
          TaskResolutionOutcome.COMPLETED, workflow.resolveTaskOutcome(taskId, vote("bob")));
      assertEquals(
          0,
          engine
              .getTaskService()
              .createTaskQuery()
              .processVariableValueEquals("customTaskId", taskId.toString())
              .count());
      assertFalse(workflow.hasVoted(taskId, "alice"));
      assertEquals(
          TaskResolutionOutcome.RESOLUTION_FAILED,
          workflow.resolveTaskOutcome(taskId, vote("bob")));
      assertContinuingWorkflowIsNotComplete(workflow, engine);
      assertFailedWorkflowIsNotComplete(workflow, engine);
      assertLegacyApprovalCompletesWhenTheProcessFails(workflow, engine);
      assertDecisionSurvivesAsyncCompletion(workflow, engine);
    } finally {
      try {
        WorkflowHandler.shutDown();
      } finally {
        bindWorkflowHandler(serverWorkflow);
        ProcessEngines.registerProcessEngine(serverEngine);
      }
    }
  }

  private static void bindWorkflowHandler(WorkflowHandler handler) {
    synchronized (WorkflowHandler.class) {
      try {
        FieldUtils.writeStaticField(WorkflowHandler.class, "instance", handler, true);
        FieldUtils.writeStaticField(WorkflowHandler.class, "initialized", handler != null, true);
      } catch (IllegalAccessException e) {
        throw new AssertionError("Cannot bind the ontology fixture workflow handler", e);
      }
    }
  }

  private static void createVoter(String name) {
    var users = Entity.getCollectionDAO().userDAO();
    if (users.findEntityByNames(List.of(name), Include.NON_DELETED).isEmpty()) {
      users.insert(
          new User()
              .withId(UUID.randomUUID())
              .withName(name)
              .withFullyQualifiedName(name)
              .withEmail(name + "@example.org")
              .withIsBot(false)
              .withVersion(0.1)
              .withUpdatedAt(1L)
              .withUpdatedBy("admin"),
          name);
    }
  }

  private static UUID createVotingTask() {
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    UUID taskId = UUID.randomUUID();
    Task task =
        new Task()
            .withId(taskId)
            .withName("Vote" + taskId)
            .withTaskId("TASK-" + taskId.toString().substring(0, 8))
            .withType(TaskEntityType.RequestApproval)
            .withCategory(TaskCategory.Approval)
            .withStatus(TaskEntityStatus.Open)
            .withVersion(0.1)
            .withCreatedAt(1L)
            .withUpdatedAt(1L)
            .withUpdatedBy("admin");
    tasks.setFullyQualifiedName(task);
    Entity.getCollectionDAO()
        .taskDAO()
        .insertTask(taskId.toString(), JsonUtils.pojoToJson(task), task.getFullyQualifiedName());
    for (String name : List.of("alice", "bob")) {
      User voter = Entity.getCollectionDAO().userDAO().findEntityByName(name);
      tasks.addRelationship(
          voter.getId(), taskId, Entity.USER, Entity.TASK, Relationship.ASSIGNED_TO);
    }
    return taskId;
  }

  private static Set<String> persistedAssignees(UUID taskId) {
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    return Set.copyOf(
        tasks
            .get(null, taskId, tasks.getFields("assignees"), Include.NON_DELETED, false)
            .getAssignees()
            .stream()
            .map(EntityReference::getName)
            .toList());
  }

  private static void assertDecisionSurvivesAsyncCompletion(
      WorkflowHandler workflow, ProcessEngineConfiguration engine) {
    String process =
        votingProcess()
            .replace("ontologyVoteTest", "ontologyAsyncReview")
            .replace("targetRef=\"end\"", "targetRef=\"afterReview\"")
            .replace(
                "<endEvent id=\"end\"/>",
                "<receiveTask id=\"afterReview\"/><sequenceFlow id=\"finish\" sourceRef=\"afterReview\" targetRef=\"end\"/><endEvent id=\"end\"/>");
    engine
        .getRepositoryService()
        .createDeployment()
        .addString("ontology-async-review.bpmn20.xml", process)
        .deploy();
    UUID taskId = createVotingTask();
    OntologyWorkflowDecision decision =
        new OntologyWorkflowDecision(
            taskId,
            OntologyReview.target(
                new OntologyRelease()
                    .withId(UUID.randomUUID())
                    .withOntology(reference(ontology()))
                    .withVersion(0.1)
                    .withReviewAuthor("author")),
            TaskResolutionType.Approved,
            "bob",
            List.of("bob"),
            null,
            "Approved before async work");
    String processId =
        engine
            .getRuntimeService()
            .startProcessInstanceByKey(
                "ontologyAsyncReview",
                Map.of("customTaskId", taskId.toString(), "approvalThreshold", 2))
            .getId();
    Map<String, Object> firstVote = vote("alice");
    firstVote.put(
        TaskReviewVotes.variable(taskId), durableVote("alice", "Original first comment", 1L));
    assertEquals(Set.of("alice", "bob"), persistedAssignees(taskId));
    assertEquals(
        TaskResolutionOutcome.WAITING_FOR_VOTES, workflow.resolveTaskOutcome(taskId, firstVote));
    assertEquals(Set.of("bob"), persistedAssignees(taskId));
    assertEquals(
        List.of("Original first comment"),
        workflow.recordedReviewVotes(processId, taskId).stream()
            .map(TaskReviewVote::getComment)
            .toList());
    Map<String, Object> variables = vote("bob");
    variables.put(TaskReviewVotes.variable(taskId), durableVote("bob", "Final comment", 2L));
    variables.put(OntologyWorkflowDecision.VARIABLE, JsonUtils.pojoToJson(decision));
    assertEquals(
        TaskResolutionOutcome.STAGE_ADVANCED, workflow.resolveTaskOutcome(taskId, variables));
    assertTrue(workflow.completedOntologyDecision(processId).isEmpty());

    String executionId =
        engine
            .getRuntimeService()
            .createExecutionQuery()
            .processInstanceId(processId)
            .activityId("afterReview")
            .singleResult()
            .getId();
    engine.getRuntimeService().trigger(executionId);
    OntologyWorkflowDecision committed =
        workflow.completedOntologyDecision(processId).orElseThrow();
    assertEquals(taskId, committed.taskId());
    assertEquals(decision.target(), committed.target());
    assertEquals(Set.of("alice", "bob"), Set.copyOf(committed.voters()));
    assertEquals(
        List.of("Original first comment", "Final comment"),
        committed.reviewVotes().stream().map(TaskReviewVote::getComment).toList());

    workflow.initializeNewProcessEngine(engine);
    assertEquals(committed, workflow.completedOntologyDecision(processId).orElseThrow());
    assertEquals(committed, workflow.completedOntologyDecision(processId).orElseThrow());
  }

  private static String durableVote(String user, String comment, long timestamp) {
    EntityReference voter = new EntityReference().withType(Entity.USER).withName(user);
    return JsonUtils.pojoToJson(
        List.of(
            new TaskReviewVote()
                .withVoter(voter)
                .withAssignee(voter)
                .withDecision(TaskReviewVoteDecision.Approved)
                .withComment(comment)
                .withTimestamp(timestamp)));
  }

  private static void assertContinuingWorkflowIsNotComplete(
      WorkflowHandler workflow, ProcessEngineConfiguration engine) {
    String process =
        votingProcess()
            .replace("ontologyVoteTest", "ontologyContinuedReview")
            .replace("targetRef=\"end\"", "targetRef=\"additionalReview\"")
            .replace(
                "<endEvent id=\"end\"/>",
                "<userTask id=\"additionalReview\"/><sequenceFlow id=\"finish\" sourceRef=\"additionalReview\" targetRef=\"end\"/><endEvent id=\"end\"/>");
    engine
        .getRepositoryService()
        .createDeployment()
        .addString("ontology-continued-review.bpmn20.xml", process)
        .deploy();
    UUID taskId = UUID.randomUUID();
    engine
        .getRuntimeService()
        .startProcessInstanceByKey(
            "ontologyContinuedReview", Map.of("customTaskId", taskId.toString()));

    assertEquals(
        TaskResolutionOutcome.STAGE_ADVANCED, workflow.resolveTaskOutcome(taskId, vote("alice")));
    assertEquals(
        1,
        engine
            .getTaskService()
            .createTaskQuery()
            .processVariableValueEquals("customTaskId", taskId.toString())
            .count());
  }

  private static Map<String, Object> vote(String user) {
    return new HashMap<>(Map.of("Review_updatedBy", user, "Review_result", "approve"));
  }

  private static void assertFailedWorkflowIsNotComplete(
      WorkflowHandler workflow, ProcessEngineConfiguration engine) {
    for (String failureVariable :
        List.of("failure", "global_failure", "exception", "global_exception")) {
      UUID taskId = UUID.randomUUID();
      engine
          .getRuntimeService()
          .startProcessInstanceByKey(
              "ontologyVoteTest", Map.of("customTaskId", taskId.toString(), failureVariable, true));
      assertEquals(
          TaskResolutionOutcome.PROCESS_FAILED,
          workflow.resolveTaskOutcome(taskId, vote("alice")),
          failureVariable);
    }
    engine
        .getRepositoryService()
        .createDeployment()
        .addString(
            "ontology-error-review.bpmn20.xml",
            votingProcess()
                .replace("ontologyVoteTest", "ontologyErrorReview")
                .replace("\"end\"", "\"Error\""))
        .deploy();
    UUID taskId = UUID.randomUUID();
    engine
        .getRuntimeService()
        .startProcessInstanceByKey(
            "ontologyErrorReview", Map.of("customTaskId", taskId.toString()));
    assertEquals(
        TaskResolutionOutcome.PROCESS_FAILED, workflow.resolveTaskOutcome(taskId, vote("alice")));
  }

  private static void assertLegacyApprovalCompletesWhenTheProcessFails(
      WorkflowHandler workflow, ProcessEngineConfiguration engine) {
    for (int threshold : List.of(1, 2)) {
      UUID taskId = createVotingTask();
      String processId =
          engine
              .getRuntimeService()
              .startProcessInstanceByKey(
                  "ontologyErrorReview",
                  Map.of("customTaskId", taskId.toString(), "approvalThreshold", threshold))
              .getId();
      assertTrue(workflow.resolveTask(taskId, vote("alice")));
      if (threshold == 2) {
        assertTrue(workflow.resolveTask(taskId, vote("bob")));
      }
      assertEquals(
          0, engine.getTaskService().createTaskQuery().processInstanceId(processId).count());
      assertTrue(workflow.completedOntologyDecision(processId).isEmpty());
    }
  }

  private static OpenMetadataApplicationConfig workflowConfig(
      Handle handle, ConnectionType dialect) {
    HikariCPDataSourceFactory dataSource = new HikariCPDataSourceFactory();
    dataSource.setDriverClass(dialect.label);
    try {
      dataSource.setUrl(handle.getConnection().getMetaData().getURL());
    } catch (SQLException exception) {
      throw new IllegalStateException("Cannot configure workflow test database", exception);
    }
    if (dialect == ConnectionType.MYSQL) {
      // Flowable asks JDBC for tables without a catalog. Only the scratch schema belongs to it.
      dataSource.setProperties(Map.of("nullDatabaseMeansCurrent", "true"));
    }
    dataSource.setUser(OntologyTestDatabase.user());
    dataSource.setPassword(OntologyTestDatabase.password());
    OpenMetadataApplicationConfig config = new OpenMetadataApplicationConfig();
    config.setDataSourceFactory(dataSource);
    return config;
  }

  private static String votingProcess() {
    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="ontology-tests">
          <process id="ontologyVoteTest" isExecutable="true">
            <startEvent id="start"/>
            <sequenceFlow id="enterReview" sourceRef="start" targetRef="Review"/>
            <subProcess id="Review">
              <startEvent id="reviewStart"/>
              <sequenceFlow id="enterVote" sourceRef="reviewStart" targetRef="vote"/>
              <userTask id="vote" name="Review ontology"/>
              <sequenceFlow id="leaveVote" sourceRef="vote" targetRef="reviewEnd"/>
              <endEvent id="reviewEnd"/>
            </subProcess>
            <sequenceFlow id="leaveReview" sourceRef="Review" targetRef="end"/>
            <endEvent id="end"/>
          </process>
        </definitions>
        """;
  }

  private static Ontology ontology() {
    return new Ontology()
        .withId(UUID.randomUUID())
        .withName("Sales")
        .withFullyQualifiedName("Sales")
        .withIri(URI.create("https://example.org/sales"))
        .withNamespace(NAMESPACE)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin");
  }

  private static EntityReference reference(Ontology ontology) {
    return new EntityReference()
        .withId(ontology.getId())
        .withType("ontology")
        .withName(ontology.getName());
  }
}
