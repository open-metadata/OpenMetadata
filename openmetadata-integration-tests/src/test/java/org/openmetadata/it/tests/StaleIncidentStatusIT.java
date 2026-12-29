/*
 *  Copyright 2025 Collate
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.JdbiSqlLoggerRegistry;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestRequestScope;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseResolutionStatusRepository;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

/**
 * Regression tests for stale {@code testCaseResolutionStatus} incident state.
 *
 * <p>A {@code testCaseResolutionStatus} row whose {@code parentOf} relationship to its test case is
 * missing made {@code GET /dataQuality/testCases/testCaseIncidentStatus/stateId/{stateId}} fail with
 * {@code EntityRelationshipNotFoundException}, and deleting the rows left both the relationship and
 * the stale {@code incidentId} on the test case behind.
 *
 * <p>The by-id sibling has the same exposure from the other direction: an id with no row at all —
 * from a stale {@code incidentId}, or from a caller passing a stateId where a record id belongs —
 * must answer 404 rather than dereferencing a null record into a 500.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class StaleIncidentStatusIT {

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  @Test
  void deleteByIdRemovesParentRelationship(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, "delRel");
    TestCase testCase = createTestCase(table, "delRelCase_" + ns.uniqueShortId());

    TestCaseResolutionStatus status =
        client
            .testCaseResolutionStatuses()
            .create(
                new CreateTestCaseResolutionStatus()
                    .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
                    .withTestCaseReference(testCase.getFullyQualifiedName()));
    assertNotNull(status.getId());
    assertEquals(1, countRelationshipsTo(status.getId()), "parentOf relationship should exist");

    resolutionStatusRepository().deleteById(status.getId(), true);

    assertEquals(
        0,
        countRowsById("test_case_resolution_status_time_series", status.getId().toString()),
        "time series row should be deleted");
    assertEquals(
        0,
        countRelationshipsTo(status.getId()),
        "parentOf relationship must be deleted with the row, otherwise it is left orphaned");
  }

  @Test
  void stateIdEndpointSkipsOrphanedRows(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "stateId");
    TestCase testCase = createTestCase(table, "stateIdCase_" + ns.uniqueShortId());

    UUID stateId = createIncident(testCase);
    orphanResolutionStatusRows(stateId);

    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/" + stateId,
                null,
                RequestOptions.builder().build());

    assertEquals(0, historyPage(stateId, "1", null).get("data").size());
    assertEquals(null, resolutionStatusRepository().getLatestRecordForStateId(stateId));
    JsonNode data = readData(response);
    assertEquals(
        0,
        data.size(),
        "every row for this stateId is orphaned, so all must be skipped rather than 500: "
            + response);
  }

  /** A listing reads its rows first and each row's test case after, so a delete can land between. */
  @Test
  void incidentListingLeavesOutATestCaseDeletedWhileItReads(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "listing");
    TestCase kept = createTestCase(table, "keptCase_" + ns.uniqueShortId());
    TestCase deleted = createTestCase(table, "deletedCase_" + ns.uniqueShortId());
    TestCase keptToo = createTestCase(table, "keptTooCase_" + ns.uniqueShortId());
    TestCaseResolutionStatus older = createIncidentRecord(kept);
    TestCaseResolutionStatus middle = createIncidentRecord(deleted);
    TestCaseResolutionStatus newer = createIncidentRecord(keptToo);
    Set<String> remaining = Set.of(older.getId().toString(), newer.getId().toString());
    Set<String> all = new HashSet<>(remaining);
    all.add(middle.getId().toString());
    assertEquals(all, listedIncidentIds(table, older, newer));

    AtomicInteger deletes = new AtomicInteger();
    Set<String> listed;
    try (var scope = TestRequestScope.open();
        var ignored =
            JdbiSqlLoggerRegistry.register(
                Entity.getJdbi(),
                afterIncidentRowsAreRead(
                    scope.id(),
                    () -> {
                      if (deletes.getAndIncrement() == 0) {
                        SdkClients.adminClient()
                            .testCases()
                            .delete(
                                deleted.getId().toString(),
                                Map.of("recursive", "true", "hardDelete", "true"));
                      }
                    }))) {
      listed = listedIncidentIds(table, older, newer);
    }

    assertEquals(1, deletes.get(), "the listing reads its rows once");
    assertEquals(remaining, listed);
  }

  private static SqlLogger afterIncidentRowsAreRead(String scopeId, Runnable action) {
    return new SqlLogger() {
      @Override
      public void logAfterExecution(StatementContext context) {
        if (TestRequestScope.matchesCurrentRequest(scopeId)
            && context
                .getRenderedSql()
                .contains("SELECT json FROM test_case_resolution_status_time_series")) {
          action.run();
        }
      }
    };
  }

  private Set<String> listedIncidentIds(
      Table table, TestCaseResolutionStatus first, TestCaseResolutionStatus last) throws Exception {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus",
                null,
                RequestOptions.builder()
                    .queryParam("originEntityFQN", table.getFullyQualifiedName())
                    .queryParam("startTs", String.valueOf(first.getTimestamp()))
                    .queryParam("endTs", String.valueOf(last.getTimestamp()))
                    .build());
    Set<String> ids = new HashSet<>();
    readData(response).forEach(row -> ids.add(row.get("id").asText()));
    return ids;
  }

  /**
   * The guard added for orphaned rows must not swallow healthy ones: a valid incident still has to
   * come back with its parent test case resolved.
   */
  @Test
  void stateIdEndpointReturnsHealthyIncident(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "healthy");
    TestCase testCase = createTestCase(table, "healthyCase_" + ns.uniqueShortId());

    UUID stateId = createIncident(testCase);

    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/" + stateId,
                null,
                RequestOptions.builder().build());

    JsonNode data = readData(response);
    assertTrue(data.size() >= 1, "a healthy incident must return its rows, got: " + response);
    JsonNode testCaseReference = data.get(0).get("testCaseReference");
    assertNotNull(testCaseReference, "testCaseReference must be resolved for healthy rows");
    assertEquals(
        testCase.getId().toString(),
        testCaseReference.get("id").asText(),
        "testCaseReference must point at the owning test case");
  }

  @Test
  void historyLimitAndCursorKeepOlderEventsReachable(TestNamespace ns) throws Exception {
    TestCase testCase = createTestCase(createTable(ns, "paged"), "pagedCase_" + ns.uniqueShortId());
    TestCaseResolutionStatus first = createIncidentRecord(testCase);
    UUID stateId = first.getStateId();
    long timestamp = first.getTimestamp() + 1000;
    UUID middle = new UUID(stateId.getMostSignificantBits(), 2);
    UUID newest = new UUID(stateId.getMostSignificantBits(), 3);
    insertHistoryRecord(testCase, first, middle, timestamp, true);
    insertHistoryRecord(testCase, first, newest, timestamp, true);
    // The newest stored event is orphaned; it must not hide the newest valid event.
    insertHistoryRecord(testCase, first, UUID.randomUUID(), timestamp + 1, false);

    JsonNode page = historyPage(stateId, "2", null);
    assertEquals(2, page.get("data").size());
    assertEquals(newest.toString(), page.get("data").get(0).get("id").asText());
    assertEquals(middle.toString(), page.get("data").get(1).get("id").asText());
    String after = page.get("paging").get("after").asText();
    assertEquals(timestamp + "|" + middle, RestUtil.decodeCursor(after));
    JsonNode older = historyPage(stateId, "2", after);
    assertEquals(1, older.get("data").size());
    assertEquals(first.getId().toString(), older.get("data").get(0).get("id").asText());
    assertTrue(
        older.get("paging").path("after").isNull()
            || older.get("paging").path("after").isMissingNode());
    assertEquals(3, historyPage(stateId, null, null).get("data").size());
    assertEquals(newest, resolutionStatusRepository().getLatestRecordForStateId(stateId).getId());
    assertEquals(
        newest.toString(), historyPage(stateId, "1", null).get("data").get(0).get("id").asText());
    assertEquals(0, historyPage(UUID.randomUUID(), "1", null).get("data").size());
    for (String invalid : List.of("0", "-1", "1000001")) {
      assertThrows(OpenMetadataException.class, () -> historyPage(stateId, invalid, null));
    }
    assertThrows(OpenMetadataException.class, () -> historyPage(stateId, "2", "invalid"));
    assertThrows(OpenMetadataException.class, () -> historyPage(stateId, null, after));
  }

  private JsonNode historyPage(UUID stateId, String limit, String after) throws Exception {
    RequestOptions.Builder options = RequestOptions.builder();
    if (limit != null) {
      options.queryParam("limit", limit);
    }
    if (after != null) {
      options.queryParam("after", after);
    }
    return MAPPER.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/" + stateId,
                null,
                options.build()));
  }

  private void insertHistoryRecord(
      TestCase testCase,
      TestCaseResolutionStatus template,
      UUID id,
      long timestamp,
      boolean healthy) {
    TestCaseResolutionStatus record =
        JsonUtils.readValue(JsonUtils.pojoToJson(template), TestCaseResolutionStatus.class)
            .withId(id)
            .withTimestamp(timestamp)
            .withTestCaseReference(null);
    Entity.getCollectionDAO()
        .testCaseResolutionStatusTimeSeriesDao()
        .insert(
            testCase.getFullyQualifiedName(),
            Entity.TEST_CASE_RESOLUTION_STATUS,
            JsonUtils.pojoToJson(record));
    if (healthy) {
      Entity.getCollectionDAO()
          .relationshipDAO()
          .insert(
              testCase.getId(),
              id,
              Entity.TEST_CASE,
              Entity.TEST_CASE_RESOLUTION_STATUS,
              Relationship.PARENT_OF.ordinal());
    }
  }

  @Test
  void softDeleteLeavesRowAndRelationshipIntact(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, "softDel");
    TestCase testCase = createTestCase(table, "softDelCase_" + ns.uniqueShortId());

    TestCaseResolutionStatus status =
        client
            .testCaseResolutionStatuses()
            .create(
                new CreateTestCaseResolutionStatus()
                    .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
                    .withTestCaseReference(testCase.getFullyQualifiedName()));

    resolutionStatusRepository().deleteById(status.getId(), false);

    assertEquals(
        1,
        countRowsById("test_case_resolution_status_time_series", status.getId().toString()),
        "time series rows are immutable and must survive a soft delete");
    assertEquals(
        1, countRelationshipsTo(status.getId()), "soft delete must not touch the relationship");
  }

  @Test
  void deleteByIdIgnoresUnknownId() {
    resolutionStatusRepository().deleteById(UUID.randomUUID(), true);
  }

  @Test
  void byIdEndpointReturnsNotFoundForUnknownId() {
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().testCaseResolutionStatuses().get(UUID.randomUUID()));
    assertEquals(
        404, error.getStatusCode(), "an id with no row must be a 404, not a NullPointerException");
  }

  /**
   * The production trigger: {@code TestCase.incidentId} carries the incident's stateId, so a client
   * that feeds it to the by-id endpoint always misses the record table.
   */
  @Test
  void byIdEndpointReturnsNotFoundForStateId(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "byIdState");
    TestCase testCase = createTestCase(table, "byIdStateCase_" + ns.uniqueShortId());
    TestCaseResolutionStatus incident = createIncidentRecord(testCase);

    assertNotEquals(
        incident.getId(), incident.getStateId(), "stateId and record id must be distinct ids");
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().testCaseResolutionStatuses().get(incident.getStateId()));
    assertEquals(404, error.getStatusCode(), "a stateId is not a record id, so it must 404");
  }

  /** The not-found guard must not swallow a record that does exist. */
  @Test
  void byIdEndpointReturnsHealthyRecord(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "byIdOk");
    TestCase testCase = createTestCase(table, "byIdOkCase_" + ns.uniqueShortId());
    TestCaseResolutionStatus incident = createIncidentRecord(testCase);

    TestCaseResolutionStatus fetched =
        SdkClients.adminClient().testCaseResolutionStatuses().get(incident.getId());

    assertEquals(incident.getId(), fetched.getId());
    assertNotNull(fetched.getTestCaseReference(), "testCaseReference must be resolved");
    assertEquals(testCase.getId(), fetched.getTestCaseReference().getId());
  }

  /**
   * The write path shares the same guard, and regressing it would 500 rather than 404 exactly as the
   * read path did. The record is resolved before the patch is applied, so an empty patch is enough.
   */
  @Test
  void patchByIdReturnsNotFoundForUnknownId() {
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .testCaseResolutionStatuses()
                    .patch(UUID.randomUUID(), MAPPER.createArrayNode()));
    assertEquals(
        404, error.getStatusCode(), "an id with no row must be a 404, not a NullPointerException");
  }

  @Test
  void patchByIdReturnsNotFoundForStateId(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "patchState");
    TestCase testCase = createTestCase(table, "patchStateCase_" + ns.uniqueShortId());
    TestCaseResolutionStatus incident = createIncidentRecord(testCase);

    assertNotEquals(
        incident.getId(), incident.getStateId(), "stateId and record id must be distinct ids");
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .testCaseResolutionStatuses()
                    .patch(incident.getStateId(), MAPPER.createArrayNode()));
    assertEquals(404, error.getStatusCode(), "a stateId is not a record id, so it must 404");
  }

  @Test
  void hardDeleteCleansUnlinkedAndHistoryPrunedIncidents(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "deleteOrphans");
    TestCase unlinked = createTestCase(table, "unlinked_" + ns.uniqueShortId());
    TestCase pruned = createTestCase(table, "pruned_" + ns.uniqueShortId());
    TestCaseResolutionStatus unlinkedRecord = createIncidentRecord(unlinked);
    UUID unlinkedState = unlinkedRecord.getStateId();
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> indexedStatusCount(unlinkedRecord.getId()) == 1);
    UUID prunedState = createIncident(pruned);
    orphanResolutionStatusRows(unlinkedState);
    orphanResolutionStatusRows(prunedState);
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "DELETE FROM test_case_resolution_status_time_series WHERE stateId = :id")
                    .bind("id", prunedState.toString())
                    .execute());
    assertEquals(1, countIncidentRows("test_case_incident_open_interval", prunedState));
    SdkClients.adminClient()
        .tables()
        .delete(table.getId().toString(), Map.of("recursive", "true", "hardDelete", "true"));
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              assertIncidentRemoved(unlinkedState);
              assertIncidentRemoved(prunedState);
              assertEquals(0, indexedStatusCount(unlinkedRecord.getId()));
            });
  }

  @Test
  void testSoftDeleteAndRestoreRetainIncidentIntervals(TestNamespace ns) throws Exception {
    TestCase testCase =
        createTestCase(createTable(ns, "restoreIntervals"), "restoreCase_" + ns.uniqueShortId());
    UUID stateId = createIncident(testCase);
    SdkClients.adminClient()
        .testCases()
        .delete(testCase.getId().toString(), Map.of("recursive", "true"));
    assertEquals(1, countIncidentRows("test_case_incident", stateId));
    assertEquals(1, countIncidentRows("test_case_incident_open_interval", stateId));
    SdkClients.adminClient().testCases().restore(testCase.getId().toString());
    assertEquals(1, countIncidentRows("test_case_incident_open_interval", stateId));
    SdkClients.adminClient()
        .testCases()
        .delete(testCase.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertIncidentRemoved(stateId));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void deletionRespectsStableOwnerWithStaleIncidentFqn(boolean pruneHistory, TestNamespace ns)
      throws Exception {
    Table original = createTable(ns, "beforeMove");
    Table destination = createTable(ns, "afterMove");
    String name = "movedCase_" + ns.uniqueShortId();
    TestCase owner = createTestCase(destination, name);
    UUID stateId = createIncident(owner);
    TestCase replacement = createTestCase(original, name);
    UUID replacementState = createIncident(replacement);
    // Reproduce legacy stale names while retaining the authoritative owner relationship.
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              for (String table :
                  List.of("test_case_resolution_status_time_series", "test_case_incident")) {
                handle
                    .createUpdate(
                        "UPDATE " + table + " SET entityFQNHash = :hash WHERE stateId = :id")
                    .bind("hash", FullyQualifiedName.buildHash(replacement.getFullyQualifiedName()))
                    .bind("id", stateId.toString())
                    .execute();
              }
            });
    if (pruneHistory) {
      TestSuiteBootstrap.getJdbi()
          .useHandle(
              handle ->
                  handle
                      .createUpdate(
                          "DELETE FROM test_case_resolution_status_time_series WHERE stateId = :id")
                      .bind("id", stateId.toString())
                      .execute());
    }
    SdkClients.adminClient()
        .testCases()
        .delete(replacement.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertIncidentRemoved(replacementState));
    assertEquals(1, countIncidentRows("test_case_incident", stateId));
    assertEquals(1, countIncidentRows("test_case_incident_open_interval", stateId));
    SdkClients.adminClient()
        .testCases()
        .delete(owner.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertIncidentRemoved(stateId));
  }

  private int indexedStatusCount(UUID recordId) throws Exception {
    String response =
        SdkClients.adminClient()
            .search()
            .query("id:" + recordId)
            .index("test_case_resolution_status_search_index")
            .size(1)
            .execute();
    JsonNode hits = MAPPER.readTree(response).path("hits").path("hits");
    assertTrue(hits.isArray(), response);
    return hits.size();
  }

  private void assertIncidentRemoved(UUID stateId) {
    for (String table :
        List.of(
            "test_case_resolution_status_time_series",
            "test_case_incident",
            "test_case_incident_open_interval")) {
      assertEquals(0, countIncidentRows(table, stateId), table);
    }
  }

  private int countIncidentRows(String table, UUID stateId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM " + table + " WHERE stateId = :id")
                    .bind("id", stateId.toString())
                    .mapTo(Integer.class)
                    .one());
  }

  private JsonNode readData(String response) throws Exception {
    assertNotNull(response, "endpoint must not fail");
    JsonNode data = MAPPER.readTree(response).get("data");
    assertNotNull(data, "expected a result list rather than an error, got: " + response);
    return data;
  }

  /** Creates a real incident by ingesting a failing result, and returns its stateId. */
  private UUID createIncident(TestCase testCase) {
    return createIncidentRecord(testCase).getStateId();
  }

  /** Creates a real incident by ingesting a failing result, and returns the opened record. */
  private TestCaseResolutionStatus createIncidentRecord(TestCase testCase) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateTestCaseResult result =
        new CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis())
            .withTestCaseStatus(TestCaseStatus.Failed)
            .withResult("Test failed");
    client.testCaseResults().create(testCase.getFullyQualifiedName(), result);

    TestCaseResolutionStatus latest =
        resolutionStatusRepository().getLatestRecord(testCase.getFullyQualifiedName());
    assertNotNull(latest, "a failing result should have opened an incident");
    assertNotNull(latest.getId());
    assertNotNull(latest.getStateId());
    return latest;
  }

  /** Simulates the production corruption: rows survive but lose their parentOf relationship. */
  private void orphanResolutionStatusRows(UUID stateId) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "DELETE FROM entity_relationship WHERE toEntity = 'testCaseResolutionStatus' "
                            + "AND toId IN (SELECT id FROM test_case_resolution_status_time_series "
                            + "WHERE stateId = :stateId)")
                    .bind("stateId", stateId.toString())
                    .execute());
  }

  private TestCaseResolutionStatusRepository resolutionStatusRepository() {
    return (TestCaseResolutionStatusRepository)
        Entity.getEntityTimeSeriesRepository(Entity.TEST_CASE_RESOLUTION_STATUS);
  }

  private int countRelationshipsTo(UUID toId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM entity_relationship WHERE toId = :id")
                    .bind("id", toId.toString())
                    .mapTo(Integer.class)
                    .one());
  }

  private int countRowsById(String table, String id) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM " + table + " WHERE id = :id")
                    .bind("id", id)
                    .mapTo(Integer.class)
                    .one());
  }

  private TestCase createTestCase(Table table, String name) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // A definition that supports the BIGINT `id` column: the server rejects a column type the
    // definition does not list, and the first definition the listing returns need not list it.
    CreateTestCase createTestCase =
        new CreateTestCase()
            .withName(name)
            .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + "::columns::id>")
            .withTestDefinition("columnValuesToBeNotNull");
    return client.testCases().create(createTestCase);
  }

  private Table createTable(TestNamespace ns, String prefix) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String id = ns.uniqueShortId();
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(prefix + "Db_" + id)
                    .withService(SharedEntities.get().MYSQL_SERVICE.getFullyQualifiedName()));
    DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(prefix + "Sc_" + id)
                    .withDatabase(database.getFullyQualifiedName()));
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(prefix + "Tb_" + id)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
  }
}
