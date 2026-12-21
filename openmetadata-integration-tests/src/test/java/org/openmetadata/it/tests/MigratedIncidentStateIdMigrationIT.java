/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.core.type.TypeReference;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.Payload;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseFailureReasonType;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.MigratedIncidentStateIdMerge;

/**
 * An incident migrated from a legacy thread has a task whose id differs from the stateId its
 * earlier history lives under ({@code payload.testCaseResolutionStatusId}), while the server writes
 * its later statuses under the task id. The 2.2.0 merge makes the task id its only stateId, so its
 * Ack and Resolve join one history (ADR:2026-12-21-an-incident-stateid-is-its-task-id).
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class MigratedIncidentStateIdMigrationIT {

  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final String VERSION_EXTENSION = "task.version.999.0";

  @BeforeAll
  static void setup() {
    SharedEntities.get();
  }

  @Test
  void mergedIncidentKeepsOneHistoryThroughAckAndResolve(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    TestCase testCase = createTestCase(client, ns, "migrated-inc");
    UUID legacyStateId = openLegacyIncident(client, testCase);
    UUID taskId = createIncidentTask(testCase);
    awaitStatuses(client, taskId, List.of(TestCaseResolutionStatusTypes.New));
    List<TestCaseResolutionStatusTypes> merged =
        List.of(TestCaseResolutionStatusTypes.New, TestCaseResolutionStatusTypes.New);

    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              ConnectionType database = TestSuiteBootstrap.getConnectionType();
              pointPayloadAt(handle, database, taskId, legacyStateId);
              insertVersionSnapshot(handle, database, taskId, legacyStateId);
              try {
                MigratedIncidentStateIdMerge.migrate(handle, database);
                assertMerged(client, handle, taskId, legacyStateId, merged);
                MigratedIncidentStateIdMerge.migrate(handle, database);
                assertMerged(client, handle, taskId, legacyStateId, merged);
              } finally {
                handle.execute(
                    "DELETE FROM entity_extension WHERE id = ? AND extension = ?",
                    taskId.toString(),
                    VERSION_EXTENSION);
              }
            });

    client.tasks().resolve(taskId.toString(), new ResolveTask().withTransitionId("ack"));
    resolve(client, taskId, TaskEntityStatus.InProgress);
    awaitStatuses(
        client,
        taskId,
        List.of(
            TestCaseResolutionStatusTypes.New,
            TestCaseResolutionStatusTypes.New,
            TestCaseResolutionStatusTypes.Ack,
            TestCaseResolutionStatusTypes.Resolved));
    assertEquals(List.of(), statuses(client, legacyStateId));
  }

  @Test
  void historyOfAnotherTestCaseIsLeftAlone(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    UUID foreignStateId = openLegacyIncident(client, createTestCase(client, ns, "foreign-inc"));
    UUID taskId = createIncidentTask(createTestCase(client, ns, "own-inc"));
    awaitStatuses(client, taskId, List.of(TestCaseResolutionStatusTypes.New));

    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              ConnectionType database = TestSuiteBootstrap.getConnectionType();
              pointPayloadAt(handle, database, taskId, foreignStateId);
              MigratedIncidentStateIdMerge.migrate(handle, database);
              assertEquals(foreignStateId.toString(), payloadStateId(handle, database, taskId));
            });
    assertEquals(List.of(TestCaseResolutionStatusTypes.New), statuses(client, foreignStateId));
    assertEquals(List.of(TestCaseResolutionStatusTypes.New), statuses(client, taskId));
  }

  private void assertMerged(
      OpenMetadataClient client,
      Handle handle,
      UUID taskId,
      UUID legacyStateId,
      List<TestCaseResolutionStatusTypes> expected) {
    ConnectionType database = TestSuiteBootstrap.getConnectionType();
    assertEquals(expected, statuses(client, taskId));
    assertEquals(List.of(), statuses(client, legacyStateId));
    assertEquals(taskId.toString(), payloadStateId(handle, database, taskId));
    assertNull(incidentStatus(handle, legacyStateId), "the legacy incident row is removed");
    assertEquals("New", incidentStatus(handle, taskId));
    long firstTimestamp = timeline(client, taskId).getFirst().getTimestamp();
    assertEquals(
        firstTimestamp,
        handle
            .createQuery("SELECT createdAt FROM test_case_incident WHERE stateId = :stateId")
            .bind("stateId", taskId.toString())
            .mapTo(Long.class)
            .one(),
        "the incident is as old as its first legacy record");
    assertEquals(
        taskId.toString(),
        jsonPayloadStateId(
            handle,
            database,
            "entity_extension WHERE id = :taskId AND extension = '" + VERSION_EXTENSION + "'",
            taskId),
        "the task's version snapshot names the task id");
    assertEquals(
        List.of(firstTimestamp + "|open"),
        handle
            .createQuery(
                "SELECT openedAt, closedAt FROM test_case_incident_open_interval "
                    + "WHERE stateId = :stateId")
            .bind("stateId", taskId.toString())
            .map(
                (row, ctx) ->
                    row.getLong("openedAt")
                        + "|"
                        + (row.getObject("closedAt") == null ? "open" : "closed"))
            .list(),
        "the merged history has one open period from its first record");
  }

  private static String payloadStateId(Handle handle, ConnectionType database, UUID taskId) {
    return jsonPayloadStateId(handle, database, "task_entity WHERE id = :taskId", taskId);
  }

  private static String jsonPayloadStateId(
      Handle handle, ConnectionType database, String rowSource, UUID taskId) {
    String field =
        database == ConnectionType.MYSQL
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.testCaseResolutionStatusId'))"
            : "json -> 'payload' ->> 'testCaseResolutionStatusId'";
    return handle
        .createQuery("SELECT " + field + " FROM " + rowSource)
        .bind("taskId", taskId.toString())
        .mapTo(String.class)
        .one();
  }

  /** A version snapshot of the migrated task, still naming the legacy stateId. */
  private static void insertVersionSnapshot(
      Handle handle, ConnectionType database, UUID taskId, UUID legacyStateId) {
    String json =
        JsonUtils.pojoToJson(
            Map.of(
                "id",
                taskId.toString(),
                "payload",
                Map.of("testCaseResolutionStatusId", legacyStateId.toString())));
    handle
        .createUpdate(
            "INSERT INTO entity_extension (id, extension, jsonSchema, json) VALUES "
                + "(:taskId, :extension, 'task', "
                + (database == ConnectionType.MYSQL ? ":json)" : "CAST(:json AS jsonb))"))
        .bind("taskId", taskId.toString())
        .bind("extension", VERSION_EXTENSION)
        .bind("json", json)
        .execute();
  }

  private static String incidentStatus(Handle handle, UUID stateId) {
    return handle
        .createQuery(
            "SELECT testCaseResolutionStatusType FROM test_case_incident WHERE stateId = :stateId")
        .bind("stateId", stateId.toString())
        .mapTo(String.class)
        .findOne()
        .orElse(null);
  }

  /** Gives the task the payload the v200 migration gives a task built from a legacy thread. */
  private static void pointPayloadAt(
      Handle handle, ConnectionType database, UUID taskId, UUID stateId) {
    handle
        .createUpdate(
            database == ConnectionType.MYSQL
                ? "UPDATE task_entity SET json = JSON_SET(json, '$.payload', "
                    + "JSON_OBJECT('testCaseResolutionStatusId', :stateId)) WHERE id = :taskId"
                : "UPDATE task_entity SET json = jsonb_set(json, '{payload}', "
                    + "jsonb_build_object('testCaseResolutionStatusId', CAST(:stateId AS text))) "
                    + "WHERE id = :taskId")
        .bind("stateId", stateId.toString())
        .bind("taskId", taskId.toString())
        .execute();
  }

  /** A pre-upgrade incident: a New record under a random stateId, with no task. */
  private static UUID openLegacyIncident(OpenMetadataClient client, TestCase testCase) {
    return client
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New))
        .getStateId();
  }

  private static UUID createIncidentTask(TestCase testCase) throws Exception {
    CreateTask create =
        new CreateTask()
            .withName("Incident: " + testCase.getName())
            .withCategory(TaskCategory.Incident)
            .withType(TaskEntityType.TestCaseResolution)
            .withAbout("<#E::testCase::" + testCase.getFullyQualifiedName() + ">");
    HttpResponse<String> response =
        ChangeRequestITSupport.sendAsAdmin(
            "POST", "/v1/tasks", "application/json", JsonUtils.pojoToJson(create));
    assertEquals(201, response.statusCode(), response.body());
    return JsonUtils.readValue(response.body(), Task.class).getId();
  }

  private static void resolve(OpenMetadataClient client, UUID taskId, TaskEntityStatus from) {
    await()
        .atMost(TIMEOUT)
        .untilAsserted(
            () -> assertEquals(from, client.tasks().get(taskId.toString(), "status").getStatus()));
    client
        .tasks()
        .resolve(
            taskId.toString(),
            new ResolveTask()
                .withTransitionId("resolve")
                .withResolutionType(TaskResolutionType.Completed)
                .withComment("Resolved after the upgrade")
                .withPayload(
                    new Payload()
                        .withAdditionalProperty(
                            "testCaseFailureReason",
                            TestCaseFailureReasonType.FalsePositive.value())));
  }

  private static void awaitStatuses(
      OpenMetadataClient client, UUID stateId, List<TestCaseResolutionStatusTypes> expected) {
    await().atMost(TIMEOUT).untilAsserted(() -> assertEquals(expected, statuses(client, stateId)));
  }

  private static List<TestCaseResolutionStatusTypes> statuses(
      OpenMetadataClient client, UUID stateId) {
    return timeline(client, stateId).stream()
        .map(TestCaseResolutionStatus::getTestCaseResolutionStatusType)
        .toList();
  }

  /** The stateId's records, oldest first. */
  private static List<TestCaseResolutionStatus> timeline(OpenMetadataClient client, UUID stateId) {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/" + stateId,
                null,
                RequestOptions.builder().build());
    List<TestCaseResolutionStatus> records =
        JsonUtils.convertValue(JsonUtils.readTree(response).path("data"), new TypeReference<>() {});
    return records.stream()
        .sorted(
            Comparator.comparing(TestCaseResolutionStatus::getTimestamp)
                .thenComparing(TestCaseResolutionStatus::getId))
        .toList();
  }

  private static TestCase createTestCase(
      OpenMetadataClient client, TestNamespace ns, String prefix) {
    String id = ns.shortPrefix();
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(prefix + "-svc-" + id, ns);
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName(prefix + "-sch-" + id, ns, service);
    Table table =
        TableTestFactory.createSimpleWithName(
            prefix + "-tbl-" + id, ns, schema.getFullyQualifiedName());
    return TestCaseBuilder.create(client)
        .name(prefix + "-tc-" + id)
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }
}
