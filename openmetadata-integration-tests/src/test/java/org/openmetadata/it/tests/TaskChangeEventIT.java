package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.tasks.BulkTaskOperation;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.Resolved;
import org.openmetadata.schema.tests.type.TestCaseFailureReasonType;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.BulkTaskOperationParams;
import org.openmetadata.schema.type.BulkTaskOperationResult;
import org.openmetadata.schema.type.BulkTaskOperationType;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskPriority;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * A task lifecycle change (resolve, close, reopen, workflow transition) records exactly one
 * {@code entityUpdated} change event whose diff names the status and resolution change, whichever
 * caller made it: the REST API, a bulk operation, the legacy incident status API or an automatic
 * close.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TaskChangeEventIT {

  private static final String EVENTS_PATH = "/v1/events";

  /**
   * Approval tasks, workflow binding and the Cancelled event of a superseded run all wait on the
   * one WorkflowEventConsumer the whole parallel lane shares; it has been seen 77 seconds behind.
   */
  private static final Duration EVENT_TIMEOUT = Duration.ofMinutes(3);

  private static final Duration QUIET_PERIOD = Duration.ofSeconds(5);
  private static final String STATUS = "status";
  private static final String RESOLUTION = "resolution";
  private static final String COMMENTS = "comments";
  private static final String RESOLUTION_NOTE = "not a real failure";
  private static final String NEW_STAGE = "new";

  @Test
  void resolvingAWorkflowTaskRecordsItsStatusAndResolution(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    long createdAt = System.currentTimeMillis();
    Task task = client().tasks().create(descriptionUpdateTask(ns, table));
    awaitWorkflowBound(task.getId());
    assertUpdatedEventCount(task.getId(), createdAt, 0);
    WorkflowHandler workflow = WorkflowHandler.getInstance();
    String processId = workflow.approvalTaskContext(task.getId()).processInstanceId();
    String comment = "Keep the original approval comment";

    long resolvedAt = System.currentTimeMillis();
    client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Approved)
                .withNewValue("approved description")
                .withComment(comment));

    ChangeEvent event = awaitUpdatedEvents(task.getId(), resolvedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Approved);
    assertTrue(names(event.getChangeDescription().getFieldsAdded()).contains(RESOLUTION));
    assertTrue(event.getCurrentVersion() > event.getPreviousVersion());
    assertCountedVotes(event, processId, task.getId(), comment);
    assertEquals(
        "approved description", client().tables().get(table.getId().toString()).getDescription());
  }

  @Test
  void approvingOntologyReviewRecordsItsVotesAndResolution(TestNamespace ns) throws Exception {
    OntologyRelease release =
        BaseOntologyApprovalIT.capture(BaseOntologyApprovalIT.createOntology(ns));
    try {
      Task task =
          BaseOntologyApprovalIT.submit(
              ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
      String processId =
          WorkflowHandler.getInstance().approvalTaskContext(task.getId()).processInstanceId();
      String comment = "Keep the ontology approval comment";
      long resolvedAt = System.currentTimeMillis();

      SdkClients.user1Client()
          .tasks()
          .resolve(
              task.getId().toString(),
              new ResolveTask()
                  .withResolutionType(TaskResolutionType.Approved)
                  .withComment(comment));

      ChangeEvent event = awaitUpdatedEvents(task.getId(), resolvedAt, 1).getFirst();
      assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Approved);
      assertTrue(names(event.getChangeDescription().getFieldsAdded()).contains(RESOLUTION));
      assertCountedVotes(event, processId, task.getId(), comment);
      assertEquals(
          EntityStatus.APPROVED, BaseOntologyApprovalIT.current(release).getEntityStatus());
    } finally {
      BaseOntologyIT.deleteRoots(ns);
    }
  }

  @Test
  void finalWorkflowDecisionKeepsPreviouslyProjectedVotes(TestNamespace ns) {
    Task task = client().tasks().create(descriptionUpdateTask(ns, createTable(ns)));
    awaitWorkflowBound(task.getId());
    TaskReviewVote earlierVote =
        new TaskReviewVote()
            .withVoter(SharedEntities.get().USER1.getEntityReference())
            .withAssignee(SharedEntities.get().USER1.getEntityReference())
            .withDecision(TaskReviewVoteDecision.Approved)
            .withComment("An earlier stage approved")
            .withTimestamp(1L);
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    tasks.recordReviewVotes(task.getId(), List.of(earlierVote), "admin");

    Task resolved =
        client()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withComment("Final approval"));

    assertEquals(2, resolved.getReviewVotes().size());
    assertEquals(earlierVote, resolved.getReviewVotes().getFirst());
    assertEquals("Final approval", resolved.getReviewVotes().getLast().getComment());
    assertEquals(
        resolved.getReviewVotes(), client().tasks().get(task.getId().toString()).getReviewVotes());
  }

  private static void assertCountedVotes(
      ChangeEvent event, String processId, UUID taskId, String comment) {
    List<TaskReviewVote> countedVotes =
        WorkflowHandler.getInstance().recordedReviewVotes(processId, taskId);
    assertEquals(1, countedVotes.size());
    assertEquals(TaskReviewVoteDecision.Approved, countedVotes.getFirst().getDecision());
    assertEquals(comment, countedVotes.getFirst().getComment());
    assertNotNull(countedVotes.getFirst().getTimestamp());
    FieldChange votes =
        event.getChangeDescription().getFieldsUpdated().stream()
            .filter(change -> "reviewVotes".equals(change.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals(
        countedVotes,
        JsonUtils.convertValue(votes.getNewValue(), new TypeReference<List<TaskReviewVote>>() {}));
    assertEquals(countedVotes, client().tasks().get(taskId.toString()).getReviewVotes());
    assertEquals(
        countedVotes,
        client().tasks().getVersion(taskId.toString(), event.getCurrentVersion()).getReviewVotes());
  }

  @Test
  void closingATaskRecordsItsCancellation(TestNamespace ns) throws Exception {
    Task task = client().tasks().create(standaloneTask(ns, "close"));

    long closedAt = System.currentTimeMillis();
    client().tasks().close(task.getId().toString(), "no longer needed");

    ChangeEvent event = awaitUpdatedEvents(task.getId(), closedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Cancelled);
    assertTrue(names(event.getChangeDescription().getFieldsAdded()).contains(RESOLUTION));
  }

  /**
   * Approving runs the workflow step that moves the entity out of review. That status change must
   * not first close the task being approved as Cancelled: subscribers would hear a Cancelled update
   * before the Approved one.
   */
  @Test
  void approvingAnEntityApprovalTaskRecordsOnlyTheApproval(TestNamespace ns) throws Exception {
    Metric metric = createMetricUnderReview(ns, "approve");
    Task task = awaitOpenApprovalTask(metric);

    long resolvedAt = System.currentTimeMillis();
    resolveAsReviewer(task, TaskResolutionType.Approved);

    ChangeEvent event = awaitUpdatedEvents(task.getId(), resolvedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Approved);
    assertEntityStatus(metric, EntityStatus.APPROVED);
  }

  @Test
  void rejectingAnEntityApprovalTaskRecordsOnlyTheRejection(TestNamespace ns) throws Exception {
    Metric metric = createMetricUnderReview(ns, "reject");
    Task task = awaitOpenApprovalTask(metric);

    long resolvedAt = System.currentTimeMillis();
    resolveAsReviewer(task, TaskResolutionType.Rejected);

    ChangeEvent event = awaitUpdatedEvents(task.getId(), resolvedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Rejected);
    assertEntityStatus(metric, EntityStatus.REJECTED);
  }

  /** Rejecting an update rolls the entity back to its approved version, out of review. */
  @Test
  void rejectingAnEntityUpdateRecordsOnlyTheRejection(TestNamespace ns) throws Exception {
    Metric metric = createMetricUnderReview(ns, "rollback");
    resolveAsReviewer(awaitOpenApprovalTask(metric), TaskResolutionType.Approved);
    assertEntityStatus(metric, EntityStatus.APPROVED);
    Metric update = client().metrics().get(metric.getId().toString());
    update.setDescription("an update the reviewer rejects");
    client().metrics().update(metric.getId().toString(), update);
    Task task = awaitOpenApprovalTask(metric);

    long resolvedAt = System.currentTimeMillis();
    resolveAsReviewer(task, TaskResolutionType.Rejected);

    ChangeEvent event = awaitUpdatedEvents(task.getId(), resolvedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Rejected);
    assertEntityStatus(metric, EntityStatus.APPROVED);
  }

  /**
   * An edit that sends the entity back to Draft runs a newer workflow run. The task of the run it
   * leaves behind is not being resolved by anyone, so it is still closed as Cancelled.
   */
  @Test
  void sendingAnEntityBackToDraftCancelsItsOpenApprovalTask(TestNamespace ns) throws Exception {
    Metric metric = createMetricUnderReview(ns, "draft");
    Task task = awaitOpenApprovalTask(metric);

    long editedAt = System.currentTimeMillis();
    Metric update = client().metrics().get(metric.getId().toString());
    update.setDescription(null);
    client().metrics().update(metric.getId().toString(), update);

    ChangeEvent event = awaitUpdatedEvents(task.getId(), editedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Cancelled);
    assertEntityStatus(metric, EntityStatus.DRAFT);
  }

  @Test
  void resolvingACommentedTaskDescribesOnlyTheResolution(TestNamespace ns) throws Exception {
    Task task = client().tasks().create(standaloneTask(ns, "comment"));
    long commentedAt = System.currentTimeMillis();
    client().tasks().addComment(task.getId().toString(), "a comment before resolving");
    awaitUpdatedEvents(task.getId(), commentedAt, 1);

    long resolvedAt = System.currentTimeMillis();
    client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    ChangeEvent event = awaitUpdatedEvents(task.getId(), resolvedAt, 1).getFirst();
    assertFalse(allNames(event.getChangeDescription()).contains(COMMENTS));
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Approved);
    Task storedVersion =
        client().tasks().getVersion(task.getId().toString(), event.getCurrentVersion());
    assertEquals(
        allNames(event.getChangeDescription()), allNames(storedVersion.getChangeDescription()));
  }

  @Test
  void bulkOperationsRecordOneEventPerTask(TestNamespace ns) throws Exception {
    List<Task> cancelled = createStandaloneTasks(ns, "bulk-cancel");
    List<Task> approved = createStandaloneTasks(ns, "bulk-approve");
    List<Task> reprioritised = createStandaloneTasks(ns, "bulk-priority");

    long operatedAt = System.currentTimeMillis();
    runBulk(cancelled, BulkTaskOperationType.Cancel, new BulkTaskOperationParams());
    runBulk(approved, BulkTaskOperationType.Approve, new BulkTaskOperationParams());
    runBulk(
        reprioritised,
        BulkTaskOperationType.UpdatePriority,
        new BulkTaskOperationParams().withPriority(TaskPriority.High));

    for (Task task : cancelled) {
      assertStatusChange(
          awaitUpdatedEvents(task.getId(), operatedAt, 1).getFirst(),
          TaskEntityStatus.Open,
          TaskEntityStatus.Cancelled);
    }
    for (Task task : approved) {
      assertStatusChange(
          awaitUpdatedEvents(task.getId(), operatedAt, 1).getFirst(),
          TaskEntityStatus.Open,
          TaskEntityStatus.Approved);
    }
    for (Task task : reprioritised) {
      ChangeEvent event = awaitUpdatedEvents(task.getId(), operatedAt, 1).getFirst();
      assertTrue(names(event.getChangeDescription().getFieldsUpdated()).contains("priority"));
    }
  }

  @Test
  void legacyIncidentStatusUpdatesRecordTaskEvents(TestNamespace ns) throws Exception {
    TestCase testCase = createTestCase(ns);
    Task incident = openIncident(testCase);

    long ackedAt = System.currentTimeMillis();
    createIncidentStatus(testCase, TestCaseResolutionStatusTypes.Ack);
    assertStatusChange(
        awaitUpdatedEvents(incident.getId(), ackedAt, 1).getFirst(),
        TaskEntityStatus.Open,
        TaskEntityStatus.InProgress);

    long resolvedAt = System.currentTimeMillis();
    createResolvedIncidentStatus(testCase);
    // The resolution note is also posted as a task comment, with its own event so mentions in it
    // notify: one event for the status change, one for the comment.
    List<ChangeEvent> resolution = awaitUpdatedEvents(incident.getId(), resolvedAt, 2);
    assertStatusChange(
        resolution.stream()
            .filter(
                event ->
                    event.getChangeDescription() != null
                        && names(event.getChangeDescription().getFieldsUpdated()).contains(STATUS))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no status change in " + resolution)),
        TaskEntityStatus.InProgress,
        TaskEntityStatus.Completed);
    assertTrue(
        resolution.stream()
            .filter(event -> event.getChangeDescription() != null)
            .flatMap(event -> event.getChangeDescription().getFieldsAdded().stream())
            .anyMatch(
                change ->
                    COMMENTS.equals(change.getName())
                        && RESOLUTION_NOTE.equals(String.valueOf(change.getNewValue()))),
        () -> "no comment event for the resolution note in " + resolution);

    // ADR:2026-11-17-resolved-incidents-are-final: a legacy status write cannot reopen it.
    assertThrows(
        InvalidRequestException.class,
        () -> createIncidentStatus(testCase, TestCaseResolutionStatusTypes.Ack));
    assertEquals(
        TaskEntityStatus.Completed, client().tasks().get(incident.getId().toString()).getStatus());
  }

  @Test
  void nonTerminalTransitionOverRestRecordsOneEvent(TestNamespace ns) throws Exception {
    Task incident = openIncident(createTestCase(ns));

    long ackedAt = System.currentTimeMillis();
    client()
        .tasks()
        .resolve(incident.getId().toString(), new ResolveTask().withTransitionId("ack"));

    assertStatusChange(
        awaitUpdatedEvents(incident.getId(), ackedAt, 1).getFirst(),
        TaskEntityStatus.Open,
        TaskEntityStatus.InProgress);
  }

  @Test
  void acknowledgingAnIncidentRecordsWhoAcknowledgedIt(TestNamespace ns) throws Exception {
    Task incident = openIncident(SdkClients.ingestionBotClient(), createTestCase(ns));
    assertEquals("ingestion-bot", incident.getUpdatedBy());

    long ackedAt = System.currentTimeMillis();
    client()
        .tasks()
        .resolve(incident.getId().toString(), new ResolveTask().withTransitionId("ack"));

    ChangeEvent event = awaitUpdatedEvents(incident.getId(), ackedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.InProgress);
    assertEquals("admin", event.getUserName());
    assertEquals("admin", client().tasks().get(incident.getId().toString()).getUpdatedBy());
  }

  @Test
  void autoClosingAnIncidentRecordsItsResolution(TestNamespace ns) throws Exception {
    TestCase testCase = createTestCase(ns);
    enableAutoCloseIncident(testCase);
    Task incident = openIncident(testCase);

    long closedAt = System.currentTimeMillis();
    createTestResult(testCase, TestCaseStatus.Success);

    ChangeEvent event = awaitUpdatedEvents(incident.getId(), closedAt, 1).getFirst();
    assertStatusChange(event, TaskEntityStatus.Open, TaskEntityStatus.Completed);
    assertEquals("governance-bot", event.getUserName());
    Task resolved = client().tasks().get(incident.getId().toString(), "comments,resolution");
    assertTrue(resolved.getComments() == null || resolved.getComments().isEmpty());
    assertEquals("AutoResolved", resolved.getResolution().getComment());
  }

  // ---------------------------------------------------------------- change events

  private List<ChangeEvent> awaitUpdatedEvents(UUID taskId, long since, int expected)
      throws Exception {
    Awaitility.await("%d entityUpdated event(s) for task %s".formatted(expected, taskId))
        .atMost(EVENT_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .until(() -> updatedEvents(taskId, since).size() >= expected);
    assertUpdatedEventCount(taskId, since, expected);
    return updatedEvents(taskId, since);
  }

  /**
   * Keeps asserting the count for a while: events are read back asynchronously, so a single read
   * straight after the write would pass simply by being early.
   */
  private void assertUpdatedEventCount(UUID taskId, long since, int expected) {
    Awaitility.await("exactly %d entityUpdated event(s) for task %s".formatted(expected, taskId))
        .during(QUIET_PERIOD)
        .atMost(QUIET_PERIOD.plusSeconds(10))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(() -> assertEquals(expected, updatedEvents(taskId, since).size()));
  }

  private List<ChangeEvent> updatedEvents(UUID taskId, long since) throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityUpdated", Entity.TASK)
            .queryParam("timestamp", Long.toString(since))
            .queryParam("limit", "1000")
            .build();
    String json =
        client().getHttpClient().executeForString(HttpMethod.GET, EVENTS_PATH, null, options);
    ListResponse<ChangeEvent> events =
        JsonUtils.readValue(json, new TypeReference<ListResponse<ChangeEvent>>() {});
    return events.getData().stream()
        .filter(event -> taskId.equals(event.getEntityId()))
        .filter(event -> event.getEventType() == EventType.ENTITY_UPDATED)
        .toList();
  }

  private static void assertStatusChange(
      ChangeEvent event, TaskEntityStatus from, TaskEntityStatus to) {
    assertNotNull(event.getChangeDescription(), "no changeDescription in " + event);
    FieldChange status =
        event.getChangeDescription().getFieldsUpdated().stream()
            .filter(change -> STATUS.equals(change.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no status change in " + event));
    assertEquals(from.value(), String.valueOf(status.getOldValue()));
    assertEquals(to.value(), String.valueOf(status.getNewValue()));
  }

  private static List<String> names(List<FieldChange> changes) {
    return changes.stream().map(FieldChange::getName).toList();
  }

  private static List<String> allNames(ChangeDescription change) {
    return List.of(
            names(change.getFieldsAdded()),
            names(change.getFieldsUpdated()),
            names(change.getFieldsDeleted()))
        .stream()
        .flatMap(List::stream)
        .sorted()
        .toList();
  }

  // ---------------------------------------------------------------- tasks

  private static OpenMetadataClient client() {
    return SdkClients.adminClient();
  }

  /**
   * A task with no target entity runs no workflow. Same shape as the suite's minimal task, so no
   * custom form schema another test registers for a task type can reject it.
   */
  private static CreateTask standaloneTask(TestNamespace ns, String name) {
    return new CreateTask()
        .withName(ns.prefix(name))
        .withCategory(TaskCategory.Approval)
        .withType(TaskEntityType.GlossaryApproval);
  }

  private static List<Task> createStandaloneTasks(TestNamespace ns, String name) {
    return List.of(
        client().tasks().create(standaloneTask(ns, name + "-1")),
        client().tasks().create(standaloneTask(ns, name + "-2")));
  }

  private static CreateTask descriptionUpdateTask(TestNamespace ns, Table table) {
    return new CreateTask()
        .withName(ns.prefix("description-update"))
        .withCategory(TaskCategory.MetadataUpdate)
        .withType(TaskEntityType.DescriptionUpdate)
        .withAbout("<#E::table::%s>".formatted(table.getFullyQualifiedName()))
        .withPayload(
            new DescriptionUpdatePayload()
                .withFieldPath("description")
                .withCurrentDescription(table.getDescription())
                .withNewDescription("approved description"));
  }

  // ---------------------------------------------------------------- entity approval workflow

  /** The seeded MetricApprovalWorkflow puts a described Metric with reviewers in review. */
  private static Metric createMetricUnderReview(TestNamespace ns, String name) {
    return client()
        .metrics()
        .create(
            new CreateMetric()
                .withName(ns.prefix("approval-" + name))
                .withDescription("A metric awaiting review")
                .withReviewers(List.of(SharedEntities.get().USER1_REF)));
  }

  private static Task awaitOpenApprovalTask(Metric metric) {
    AtomicReference<Task> task = new AtomicReference<>();
    Awaitility.await("open approval task for " + metric.getFullyQualifiedName())
        .atMost(EVENT_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .until(() -> openApprovalTask(metric, task));
    return task.get();
  }

  private static boolean openApprovalTask(Metric metric, AtomicReference<Task> task) {
    client()
        .tasks()
        .listWithFilters(
            Map.of(
                "status", TaskEntityStatus.Open.value(),
                "category", TaskCategory.Approval.value(),
                "aboutEntity", metric.getFullyQualifiedName()))
        .getData()
        .stream()
        .findFirst()
        .ifPresent(task::set);
    return task.get() != null
        && WorkflowHandler.getInstance().hasActiveRuntimeTask(task.get().getId());
  }

  private static void resolveAsReviewer(Task task, TaskResolutionType resolution) {
    SdkClients.user1Client()
        .tasks()
        .resolve(task.getId().toString(), new ResolveTask().withResolutionType(resolution));
  }

  private static void assertEntityStatus(Metric metric, EntityStatus expected) {
    Awaitility.await("%s is %s".formatted(metric.getFullyQualifiedName(), expected))
        .atMost(EVENT_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () ->
                assertEquals(
                    expected, client().metrics().get(metric.getId().toString()).getEntityStatus()));
  }

  private static void awaitWorkflowBound(UUID taskId) {
    Awaitility.await("task %s bound to its workflow".formatted(taskId))
        .atMost(EVENT_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .until(
            () ->
                client().tasks().get(taskId.toString()).getWorkflowInstanceId() != null
                    && WorkflowHandler.getInstance().hasActiveRuntimeTask(taskId));
  }

  private static void runBulk(
      List<Task> tasks, BulkTaskOperationType operation, BulkTaskOperationParams params) {
    BulkTaskOperation request =
        new BulkTaskOperation()
            .withTaskIds(tasks.stream().map(task -> task.getId().toString()).toList())
            .withOperation(operation)
            .withParams(params);
    BulkTaskOperationResult result =
        client()
            .getHttpClient()
            .execute(HttpMethod.POST, "/v1/tasks/bulk", request, BulkTaskOperationResult.class);
    assertEquals(tasks.size(), result.getSuccessful(), "bulk " + operation + ": " + result);
  }

  // ---------------------------------------------------------------- incidents

  /** Short names: a test case's suite FQN nests every parent name and must fit 256 characters. */
  private static Table createTable(TestNamespace ns) {
    String id = ns.uniqueShortId();
    DatabaseService service = DatabaseServiceTestFactory.createPostgresWithName("sv" + id, ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimpleWithName("sc" + id, ns, service);
    return TableTestFactory.createSimpleWithName("tb" + id, ns, schema.getFullyQualifiedName());
  }

  private static TestCase createTestCase(TestNamespace ns) {
    return TestCaseBuilder.create(client())
        .name("tc" + ns.uniqueShortId())
        .forTable(createTable(ns))
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private static Task openIncident(TestCase testCase) {
    return openIncident(client(), testCase);
  }

  private static Task openIncident(OpenMetadataClient reporter, TestCase testCase) {
    createTestResult(reporter, testCase, TestCaseStatus.Failed);
    AtomicReference<Task> incident = new AtomicReference<>();
    Awaitility.await("incident task for " + testCase.getFullyQualifiedName())
        .atMost(EVENT_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .until(() -> incidentAtNewStage(testCase, incident));
    return incident.get();
  }

  private static boolean incidentAtNewStage(TestCase testCase, AtomicReference<Task> incident) {
    UUID incidentId =
        client()
            .testCases()
            .getByName(testCase.getFullyQualifiedName(), "incidentId")
            .getIncidentId();
    if (incidentId != null) {
      incident.set(client().tasks().get(incidentId.toString()));
    }
    return incident.get() != null && NEW_STAGE.equals(incident.get().getWorkflowStageId());
  }

  private static void createTestResult(TestCase testCase, TestCaseStatus status) {
    createTestResult(client(), testCase, status);
  }

  private static void createTestResult(
      OpenMetadataClient reporter, TestCase testCase, TestCaseStatus status) {
    reporter
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(status)
                .withResult(status.value()));
  }

  private static void enableAutoCloseIncident(TestCase testCase) {
    client()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/dataQuality/testCases/" + testCase.getId(),
            "[{\"op\":\"add\",\"path\":\"/autoCloseIncident\",\"value\":true}]",
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  private static void createIncidentStatus(
      TestCase testCase, TestCaseResolutionStatusTypes statusType) {
    client()
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(statusType));
  }

  private static void createResolvedIncidentStatus(TestCase testCase) {
    client()
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Resolved)
                .withTestCaseResolutionStatusDetails(
                    new Resolved()
                        .withTestCaseFailureReason(TestCaseFailureReasonType.FalsePositive)
                        .withTestCaseFailureComment(RESOLUTION_NOTE)));
  }
}
