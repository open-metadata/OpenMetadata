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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.AIApplications;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Integration tests for {@link CollectionDAO} per-type orphan time-series cleanup queries used by
 * {@code DataRetention.cleanOrphanedTimeSeriesRows()}.
 *
 * <p>Each test inserts one valid row (referencing a real parent entity) and one orphan row
 * (referencing a non-existent parent), invokes {@code deleteOrphanedRecords(limit)} on the
 * corresponding DAO, and verifies that only the orphan is deleted.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class OrphanedTimeSeriesCleanupIT {

  private static final int BATCH = 10_000;
  private static final String MCP_SERVICE_NAME = "mcp-orphan-cleanup-svc";
  private static final String TABLE_PROFILE_EXTENSION = "table.tableProfile";
  private static final String SYSTEM_PROFILE_EXTENSION = "table.systemProfile";
  private static final String COLUMN_PROFILE_EXTENSION = "table.columnProfile";
  private static final String PROFILER_TABLE = "profiler_data_time_series";
  private static final String PROFILER_PATTERN_INDEX =
      "idx_profiler_data_time_series_fqnhash_pattern";
  private static final String POSTGRES_PRODUCT_NAME = "PostgreSQL";

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  @BeforeAll
  public static void setup() throws Exception {
    AIApplications.setDefaultClient(SdkClients.adminClient());

    CreateMcpService createService =
        new CreateMcpService()
            .withName(MCP_SERVICE_NAME)
            .withServiceType(CreateMcpService.McpServiceType.Mcp);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/services/mcpServices",
            createService,
            RequestOptions.builder().build());
  }

  @Test
  void expiredSystemScansRespectLatestActivityAndReceiptRetention() {
    var store = Entity.getCollectionDAO().entityExtensionTimeSeriesDao();
    String table = UUID.randomUUID().toString();
    String active = "systemProfile.scan." + UUID.randomUUID();
    String expired = "systemProfile.scan." + UUID.randomUUID();
    String receipt = "systemProfile.scan." + UUID.randomUUID();
    String oldReceipt = "systemProfile.scan." + UUID.randomUUID();
    long now = Duration.ofDays(7).toMillis() + 2;
    // The API timestamps batches on arrival, so only seeded rows can span retention windows.
    try {
      store.insert(table, active + ".0", "systemProfileScan", "{\"timestamp\":1}");
      store.insert(table, active + ".1", "systemProfileScan", "{\"timestamp\":" + now + "}");
      store.insert(table, expired + ".0", "systemProfileScan", "{\"timestamp\":2}");
      store.insert(table, expired + ".1", "systemProfileScan", "{\"timestamp\":3}");
      store.insert(table, receipt, "systemProfileScan", "{\"timestamp\":2}");
      store.insert(table, oldReceipt, "systemProfileScan", "{\"timestamp\":1}");

      assertEquals(1, store.expireSystemProfileScans(table, now, 1));
      assertNotNull(store.getLatestExtension(table, expired + ".0"));
      assertEquals(2, store.expireSystemProfileScans(table, now, 1));
      assertNull(store.getLatestExtension(table, expired + ".1"));
      assertNull(store.getLatestExtension(table, expired + ".0"));
      assertNull(store.getLatestExtension(table, oldReceipt));
      assertNotNull(store.getLatestExtension(table, active + ".0"));
      assertNotNull(store.getLatestExtension(table, active + ".1"));
      assertNotNull(store.getLatestExtension(table, receipt));
    } finally {
      store.deleteSystemProfileScans(table);
    }
    assertNull(store.getLatestExtension(table, active + ".0"));
    assertNull(store.getLatestExtension(table, receipt));
  }

  @Test
  void agentExecutionOrphans(TestNamespace ns) {
    AIApplication app =
        AIApplications.create()
            .name("agentExecOrph_" + ns.uniqueShortId())
            .withApplicationType(ApplicationType.Chatbot)
            .withDescription("Parent app for orphan cleanup test")
            .execute();
    assertNotNull(app.getId());

    UUID validId = UUID.randomUUID();
    UUID orphanId = UUID.randomUUID();
    UUID orphanAgentId = UUID.randomUUID();

    insertAgentExecution(validId, app.getId());
    insertAgentExecution(orphanId, orphanAgentId);

    int deleted = Entity.getCollectionDAO().agentExecutionDAO().deleteOrphanedRecords(BATCH);

    assertTrue(deleted >= 1, "Expected at least the inserted orphan row to be deleted");
    assertEquals(0, countRowsById("agent_execution_entity", orphanId.toString()));
    assertEquals(1, countRowsById("agent_execution_entity", validId.toString()));
  }

  @Test
  void mcpExecutionOrphans(TestNamespace ns) throws Exception {
    CreateMcpServer createServer =
        new CreateMcpServer()
            .withName("mcpOrph-" + ns.uniqueShortId())
            .withService(MCP_SERVICE_NAME)
            .withServerType(McpServerType.DataAccess)
            .withTransportType(McpTransportType.Stdio)
            .withDescription("Parent MCP server for orphan cleanup test");
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/mcpServers", createServer, RequestOptions.builder().build());
    McpServer server = MAPPER.readValue(response, McpServer.class);
    assertNotNull(server.getId());

    UUID validId = UUID.randomUUID();
    UUID orphanId = UUID.randomUUID();
    UUID orphanServerId = UUID.randomUUID();

    insertMcpExecution(validId, server.getId());
    insertMcpExecution(orphanId, orphanServerId);

    int deleted = Entity.getCollectionDAO().mcpExecutionDAO().deleteOrphanedRecords(BATCH);

    assertTrue(deleted >= 1, "Expected at least the inserted orphan row to be deleted");
    assertEquals(0, countRowsById("mcp_execution_entity", orphanId.toString()));
    assertEquals(1, countRowsById("mcp_execution_entity", validId.toString()));
  }

  @Test
  void testCaseResolutionStatusOrphans(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, "tcrs");
    TestCase testCase = createTestCase(table, "tcrsCase_" + ns.uniqueShortId());

    CreateTestCaseResolutionStatus createStatus =
        new CreateTestCaseResolutionStatus()
            .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
            .withTestCaseReference(testCase.getFullyQualifiedName());
    TestCaseResolutionStatus validStatus = client.testCaseResolutionStatuses().create(createStatus);
    assertNotNull(validStatus.getId());

    UUID orphanId = UUID.randomUUID();
    UUID orphanStateId = UUID.randomUUID();
    insertResolutionStatus(orphanId, orphanStateId, testCase);

    int deleted =
        Entity.getCollectionDAO()
            .testCaseResolutionStatusTimeSeriesDao()
            .deleteOrphanedRecords(BATCH);

    assertTrue(deleted >= 1, "Expected at least the inserted orphan row to be deleted");
    assertEquals(0, countRowsById("test_case_resolution_status_time_series", orphanId.toString()));
    assertEquals(
        1,
        countRowsById("test_case_resolution_status_time_series", validStatus.getId().toString()));
  }

  @Test
  void testCaseIncidentOrphans(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, "tci");
    TestCase testCase = createTestCase(table, "tciCase_" + ns.uniqueShortId());

    CreateTestCaseResolutionStatus createStatus =
        new CreateTestCaseResolutionStatus()
            .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
            .withTestCaseReference(testCase.getFullyQualifiedName());
    TestCaseResolutionStatus validStatus = client.testCaseResolutionStatuses().create(createStatus);
    assertEquals(1, countIncidentRows(validStatus.getStateId()));

    UUID orphanStateId = UUID.randomUUID();
    insertIncidentWithoutRecords(orphanStateId);

    int deleted =
        Entity.getCollectionDAO()
            .testCaseResolutionStatusTimeSeriesDao()
            .deleteOrphanedIncidents(BATCH);

    assertTrue(deleted >= 1, "Expected at least the inserted orphan incident to be deleted");
    assertEquals(0, countIncidentRows(orphanStateId));
    assertEquals(1, countIncidentRows(validStatus.getStateId()));
  }

  private void insertIncidentWithoutRecords(UUID stateId) {
    long now = System.currentTimeMillis();
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "INSERT INTO test_case_incident (stateId, entityFQNHash, "
                            + "testCaseResolutionStatusType, createdAt, updatedAt, latestRecordId) "
                            + "VALUES (:stateId, :fqnHash, 'New', :now, :now, :recordId)")
                    .bind("stateId", stateId.toString())
                    .bind("fqnHash", "orphan-" + stateId)
                    .bind("now", now)
                    .bind("recordId", UUID.randomUUID().toString())
                    .execute());
  }

  private int countIncidentRows(UUID stateId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM test_case_incident WHERE stateId = :stateId")
                    .bind("stateId", stateId.toString())
                    .mapTo(Integer.class)
                    .one());
  }

  /**
   * Covers all three profiler extensions. Column profiles are keyed by the <i>column</i> FQN, whose
   * hash carries one more segment than {@code table_entity.fqnHash}, so a predicate that compares
   * the raw hash treats every column profile of a live table as an orphan (issue #27041).
   */
  @Test
  void profilerDataOrphans(TestNamespace ns) throws Exception {
    Table table = createTable(ns, "prof");
    String validTableFqn = table.getFullyQualifiedName();
    String validColumnFqn = table.getColumns().get(0).getFullyQualifiedName();
    String validNestedColumnFqn = validColumnFqn + ".child";
    String orphanTableFqn = "orphanSvc_" + ns.uniqueShortId() + ".db.sch.tbl";
    String orphanColumnFqn = orphanTableFqn + ".id";

    insertProfilerRow(validTableFqn, TABLE_PROFILE_EXTENSION, 42);
    insertProfilerRow(validTableFqn, SYSTEM_PROFILE_EXTENSION, 43);
    insertProfilerRow(validColumnFqn, COLUMN_PROFILE_EXTENSION, 44);
    insertProfilerRow(validNestedColumnFqn, COLUMN_PROFILE_EXTENSION, 45);
    insertProfilerRow(orphanTableFqn, TABLE_PROFILE_EXTENSION, 7);
    insertProfilerRow(orphanColumnFqn, COLUMN_PROFILE_EXTENSION, 8);

    int deleted =
        Entity.getCollectionDAO().profilerDataTimeSeriesDao().deleteOrphanedRecords(BATCH);

    assertTrue(deleted >= 2, "Expected at least the two inserted orphan rows to be deleted");
    assertEquals(
        0,
        countProfilerRows(orphanTableFqn, TABLE_PROFILE_EXTENSION),
        "Table profile of a non-existent table must be swept");
    assertEquals(
        0,
        countProfilerRows(orphanColumnFqn, COLUMN_PROFILE_EXTENSION),
        "Column profile of a non-existent table must be swept");
    assertTrue(
        countProfilerRows(validTableFqn, TABLE_PROFILE_EXTENSION) >= 1,
        "Table profile of a live table must be preserved");
    assertTrue(
        countProfilerRows(validTableFqn, SYSTEM_PROFILE_EXTENSION) >= 1,
        "System profile of a live table must be preserved");
    assertTrue(
        countProfilerRows(validColumnFqn, COLUMN_PROFILE_EXTENSION) >= 1,
        "Column profile of a live table must be preserved");
    assertTrue(
        countProfilerRows(validNestedColumnFqn, COLUMN_PROFILE_EXTENSION) >= 1,
        "Nested column profile of a live table must be preserved");
  }

  @Test
  void queryCostOrphans(TestNamespace ns) throws Exception {
    Query query = createQuery(ns, "qc");
    String validFqn = query.getFullyQualifiedName();
    String orphanFqn = "orphanQc_" + ns.uniqueShortId();

    String validJson =
        String.format(
            "{\"id\":\"%s\",\"timestamp\":%d,\"cost\":1.5,\"count\":3}",
            UUID.randomUUID(), System.currentTimeMillis());
    UUID orphanRowId = UUID.randomUUID();
    String orphanJson =
        String.format(
            "{\"id\":\"%s\",\"timestamp\":%d,\"cost\":2.5,\"count\":1}",
            orphanRowId, System.currentTimeMillis());

    Entity.getCollectionDAO()
        .queryCostRecordTimeSeriesDAO()
        .insert(validFqn, "queryCostRecord", validJson);
    Entity.getCollectionDAO()
        .queryCostRecordTimeSeriesDAO()
        .insert(orphanFqn, "queryCostRecord", orphanJson);

    int deleted =
        Entity.getCollectionDAO().queryCostRecordTimeSeriesDAO().deleteOrphanedRecords(BATCH);

    assertTrue(deleted >= 1, "Expected at least the inserted orphan row to be deleted");
    assertEquals(0, countRowsById("query_cost_time_series", orphanRowId.toString()));
    assertTrue(
        countRowsByFqnHash("query_cost_time_series", FullyQualifiedName.buildHash(validFqn)) >= 1,
        "Valid query-cost row must be preserved");
  }

  private void insertAgentExecution(UUID id, UUID agentId) {
    String json =
        String.format(
            "{\"id\":\"%s\",\"agentId\":\"%s\",\"timestamp\":%d,\"status\":\"Success\","
                + "\"agent\":{\"id\":\"%s\",\"type\":\"aiApplication\"}}",
            id, agentId, System.currentTimeMillis(), agentId);
    Entity.getCollectionDAO().agentExecutionDAO().insertWithoutExtension(null, "", "", json);
  }

  private void insertMcpExecution(UUID id, UUID serverId) {
    String json =
        String.format(
            "{\"id\":\"%s\",\"serverId\":\"%s\",\"timestamp\":%d,\"status\":\"Success\","
                + "\"server\":{\"id\":\"%s\",\"type\":\"mcpServer\"}}",
            id, serverId, System.currentTimeMillis(), serverId);
    Entity.getCollectionDAO()
        .mcpExecutionDAO()
        .insertWithoutExtension("mcp_execution_entity", "", "", json);
  }

  private void insertResolutionStatus(UUID id, UUID stateId, TestCase testCase) {
    String json =
        String.format(
            "{\"id\":\"%s\",\"stateId\":\"%s\",\"timestamp\":%d,"
                + "\"testCaseResolutionStatusType\":\"New\","
                + "\"testCaseReference\":{\"id\":\"%s\",\"type\":\"testCase\","
                + "\"fullyQualifiedName\":\"%s\"}}",
            id,
            stateId,
            System.currentTimeMillis(),
            testCase.getId(),
            testCase.getFullyQualifiedName());
    Entity.getCollectionDAO()
        .testCaseResolutionStatusTimeSeriesDao()
        .insert(testCase.getFullyQualifiedName(), Entity.TEST_CASE_RESOLUTION_STATUS, json);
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

  private Query createQuery(TestNamespace ns, String prefix) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns, prefix);
    return client
        .queries()
        .create(
            new CreateQuery()
                .withName(prefix + "Q_" + ns.uniqueShortId())
                .withQuery("SELECT 1")
                .withService(SharedEntities.get().MYSQL_SERVICE.getFullyQualifiedName())
                .withQueryUsedIn(List.of(table.getEntityReference())));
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

  /**
   * The hard-delete profiler purge matches an entityFQNHash prefix, and the 2.0.0 migration is what
   * keeps that off a sequential scan. PostgreSQL needs a dedicated text_pattern_ops index because
   * the column's default collation disqualifies the unique index for LIKE-prefix; MySQL needs no
   * migration precisely because entityFQNHash is ascii_bin and leads that unique index. This pins
   * both halves — including the premise that makes the MySQL script legitimately statement-free.
   */
  @Test
  void profilerPrefixIndexIsAvailable() throws Exception {
    String databaseProduct =
        TestSuiteBootstrap.getJdbi()
            .withHandle(handle -> handle.getConnection().getMetaData().getDatabaseProductName());
    if (POSTGRES_PRODUCT_NAME.equalsIgnoreCase(databaseProduct)) {
      assertEquals(
          Optional.of(Boolean.TRUE),
          postgresPatternIndexValidity(),
          "Migration 2.0.0 must leave a valid " + PROFILER_PATTERN_INDEX);
    } else {
      assertEquals(
          Optional.of("entityFQNHash"),
          mysqlUniqueIndexLeadingColumn(),
          "MySQL relies on entityFQNHash leading the unique index instead of a new index");
      assertEquals(
          Optional.of("ascii_bin"),
          mysqlEntityFqnHashCollation(),
          "MySQL prefix scans depend on the binary collation of entityFQNHash");
    }
  }

  private Optional<Boolean> postgresPatternIndexValidity() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT i.indisvalid FROM pg_class c "
                            + "JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname = :name")
                    .bind("name", PROFILER_PATTERN_INDEX)
                    .mapTo(Boolean.class)
                    .findOne());
  }

  private Optional<String> mysqlUniqueIndexLeadingColumn() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COLUMN_NAME FROM information_schema.STATISTICS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :table "
                            + "AND INDEX_NAME = :index AND SEQ_IN_INDEX = 1")
                    .bind("table", PROFILER_TABLE)
                    .bind("index", "profiler_data_time_series_unique_hash_extension_ts")
                    .mapTo(String.class)
                    .findOne());
  }

  private Optional<String> mysqlEntityFqnHashCollation() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COLLATION_NAME FROM information_schema.COLUMNS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :table "
                            + "AND COLUMN_NAME = 'entityFQNHash'")
                    .bind("table", PROFILER_TABLE)
                    .mapTo(String.class)
                    .findOne());
  }

  private void insertProfilerRow(String entityFqn, String extension, int rowCount) {
    String json =
        String.format("{\"timestamp\":%d,\"rowCount\":%d}", System.currentTimeMillis(), rowCount);
    Entity.getCollectionDAO()
        .profilerDataTimeSeriesDao()
        .insert(entityFqn, extension, "profileData", json);
  }

  private int countProfilerRows(String entityFqn, String extension) {
    String fqnHash = FullyQualifiedName.buildHash(entityFqn);
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM "
                            + PROFILER_TABLE
                            + " WHERE entityFQNHash = :h AND extension = :e")
                    .bind("h", fqnHash)
                    .bind("e", extension)
                    .mapTo(Integer.class)
                    .one());
  }

  private int countRowsByFqnHash(String table, String fqnHash) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM " + table + " WHERE entityFQNHash = :h")
                    .bind("h", fqnHash)
                    .mapTo(Integer.class)
                    .one());
  }
}
