package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class McpToolsValidationIT extends McpTestBase {

  private static Table testTable;
  private static Table wideTable;
  private static DatabaseSchema testSchema;
  private static String testGlossaryName;
  private static String createdTestCaseName;

  private static final String CREATE_TEST_CASE_TOOL = "create_test_case";
  private static final int WIDE_TABLE_COLUMN_COUNT = 400;
  private static final int WIDE_COLUMN_DESCRIPTION_CHARS = 400;

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
    createTestEntities();
  }

  private static void createTestEntities() throws Exception {
    String serviceName = "mcp_val_service_" + UUID.randomUUID().toString().substring(0, 8);
    DatabaseConnection connection =
        new DatabaseConnection()
            .withConfig(
                new MysqlConnection()
                    .withHostPort("localhost:3306")
                    .withUsername("test")
                    .withAuthType(new basicAuth().withPassword("test")));

    CreateDatabaseService createDatabaseService =
        new CreateDatabaseService()
            .withName(serviceName)
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(connection);

    DatabaseService databaseService =
        post("services/databaseServices", createDatabaseService, DatabaseService.class);

    CreateDatabase createDatabase =
        new CreateDatabase()
            .withName("mcp_val_database_" + UUID.randomUUID().toString().substring(0, 8))
            .withDescription("Test database for MCP validation")
            .withService(databaseService.getFullyQualifiedName());

    Database testDatabase = post("databases", createDatabase, Database.class);

    CreateDatabaseSchema createSchema =
        new CreateDatabaseSchema()
            .withName("mcp_val_schema")
            .withDescription("Test schema for MCP validation")
            .withDatabase(testDatabase.getFullyQualifiedName());

    testSchema = post("databaseSchemas", createSchema, DatabaseSchema.class);

    List<Column> columns =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(50)
                .withDescription("Entity name"),
            new Column()
                .withName("created_at")
                .withDataType(ColumnDataType.TIMESTAMP)
                .withDescription("Creation timestamp"));

    CreateTable createTable =
        new CreateTable()
            .withName("mcp_val_table")
            .withDescription("Test table for MCP validation")
            .withDatabaseSchema(testSchema.getFullyQualifiedName())
            .withColumns(columns);

    testTable = post("tables", createTable, Table.class);

    wideTable = post("tables", createWideTable(), Table.class);

    testGlossaryName = "McpValidationGlossary" + System.currentTimeMillis();
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(testGlossaryName)
            .withDescription("Test glossary for MCP validation");
    post("glossaries", createGlossary, Glossary.class);
  }

  private static CreateTable createWideTable() {
    List<Column> columns = new ArrayList<>();
    String description = "w".repeat(WIDE_COLUMN_DESCRIPTION_CHARS);
    for (int i = 0; i < WIDE_TABLE_COLUMN_COUNT; i++) {
      columns.add(
          new Column()
              .withName("col_" + i)
              .withDataType(ColumnDataType.VARCHAR)
              .withDataLength(64)
              .withDescription(description));
    }
    return new CreateTable()
        .withName("mcp_val_wide_table")
        .withDescription("Wide table for MCP column pagination validation")
        .withDatabaseSchema(testSchema.getFullyQualifiedName())
        .withColumns(columns);
  }

  private JsonNode executeToolCall(Map<String, Object> toolCallRequest) throws Exception {
    JsonNode responseJson = executeMcpRequest(toolCallRequest);
    assertThat(responseJson.has("result")).isTrue();
    return responseJson.get("result");
  }

  @Test
  @Order(1)
  void testSearchMetadataTool() throws Exception {
    Awaitility.await("MCP search should find the newly indexed validation table")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              Map<String, Object> toolCall =
                  McpTestUtils.createSearchMetadataToolCall("mcp_val_table", 5, Entity.TABLE);
              JsonNode result = executeToolCall(toolCall);
              validateSearchMetadataResponse(result, "mcp_val_table");
            });
  }

  @Test
  @Order(2)
  void testGetEntityDetailsTool() throws Exception {
    Map<String, Object> toolCall =
        McpTestUtils.createGetEntityToolCall("table", testTable.getFullyQualifiedName());
    JsonNode result = executeToolCall(toolCall);
    validateGetEntityDetailsResponse(result, testTable.getFullyQualifiedName());
  }

  @Test
  @Order(21)
  void testGetEntityDetailsWideTableIsPaginatedNotDiscarded() throws Exception {
    String fqn = wideTable.getFullyQualifiedName();

    Map<String, Object> firstPageCall = McpTestUtils.createGetEntityToolCall("table", fqn);
    JsonNode firstPage = readEntityText(executeToolCall(firstPageCall));

    assertThat(firstPage.has("id")).isTrue();
    assertThat(firstPage.get("fullyQualifiedName").asText()).isEqualTo(fqn);
    assertThat(firstPage.get("columnsTruncated").asBoolean()).isTrue();
    assertThat(firstPage.get("totalColumns").asInt()).isEqualTo(WIDE_TABLE_COLUMN_COUNT);
    assertThat(firstPage.get("hasMoreColumns").asBoolean()).isTrue();
    assertThat(firstPage.get("columns").isArray()).isTrue();
    int firstReturned = firstPage.get("returnedColumns").asInt();
    assertThat(firstReturned).isGreaterThan(0).isLessThan(WIDE_TABLE_COLUMN_COUNT);
    assertThat(firstPage.get("columns").size()).isEqualTo(firstReturned);

    Map<String, Object> explicitPageCall =
        McpTestUtils.createGetEntityToolCall("table", fqn, firstReturned, 25);
    JsonNode explicitPage = readEntityText(executeToolCall(explicitPageCall));

    assertThat(explicitPage.get("columnOffset").asInt()).isEqualTo(firstReturned);
    assertThat(explicitPage.get("returnedColumns").asInt()).isEqualTo(25);
    assertThat(explicitPage.get("columns").get(0).get("name").asText())
        .isEqualTo("col_" + firstReturned);
  }

  @Test
  @Order(3)
  void testCreateGlossaryTool() throws Exception {
    String randomGlossaryName = "randomGlossary_" + UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> toolCall =
        McpTestUtils.createGlossaryToolCall(
            randomGlossaryName, "Test glossary created for validation testing");
    JsonNode result = executeToolCall(toolCall);
    validateCreateGlossaryResponse(result, randomGlossaryName);
  }

  @Test
  @Order(4)
  void testCreateGlossaryTermTool() throws Exception {
    Map<String, Object> toolCall =
        McpTestUtils.createGlossaryTermToolCall(
            testGlossaryName, "ValidationTestTerm", "Test term created for validation testing");
    JsonNode result = executeToolCall(toolCall);
    validateCreateGlossaryTermResponse(result, "ValidationTestTerm", testGlossaryName);
  }

  @Test
  @Order(5)
  void testPatchEntityTool() throws Exception {
    String patchJson =
        "[{\"op\": \"add\", \"path\": \"/description\", \"value\": \"Updated description via MCP patch tool\"}]";
    Map<String, Object> toolCall =
        McpTestUtils.createPatchEntityToolCall(
            "table", testTable.getFullyQualifiedName(), patchJson);

    JsonNode result = executeToolCall(toolCall);
    validatePatchEntityResponse(result, testTable.getFullyQualifiedName());
  }

  @Test
  @Order(6)
  void testGetEntityLineageTool() throws Exception {
    Map<String, Object> toolCall =
        McpTestUtils.createGetLineageToolCall("table", testTable.getFullyQualifiedName(), 2, 2);

    JsonNode result = executeToolCall(toolCall);
    validateLineageResponse(result, testTable.getFullyQualifiedName());
  }

  @Test
  @Order(7)
  void testAllToolsValidation() throws Exception {
    Map<String, Object> searchCall =
        McpTestUtils.createSearchMetadataToolCall("mcp_val", 10, Entity.TABLE);
    JsonNode searchResult = executeToolCall(searchCall);
    validateSearchMetadataResponse(searchResult, "mcp_val");

    Map<String, Object> tableDetailsCall =
        McpTestUtils.createGetEntityToolCall("table", testTable.getFullyQualifiedName());
    JsonNode tableResult = executeToolCall(tableDetailsCall);
    validateGetEntityDetailsResponse(tableResult, testTable.getFullyQualifiedName());
  }

  @Test
  @Order(8)
  void testCreateLineage() throws Exception {
    CreateTable createTable2 =
        new CreateTable()
            .withName("mcp_lineage_target_table")
            .withDescription("Target table for lineage test")
            .withDatabaseSchema(testSchema.getFullyQualifiedName())
            .withColumns(testTable.getColumns());
    Table targetTable = post("tables", createTable2, Table.class);

    String sourceColumn = FullyQualifiedName.add(testTable.getFullyQualifiedName(), "id");
    String targetColumn = FullyQualifiedName.add(targetTable.getFullyQualifiedName(), "id");
    Map<String, Object> arguments =
        Map.of(
            "fromEntity", testTable.getEntityReference(),
            "toEntity", targetTable.getEntityReference(),
            "description", "Copy order IDs",
            "lineageDetails",
                Map.of(
                    "sqlQuery", "SELECT id FROM orders",
                    "source", "ViewLineage",
                    "columnsLineage",
                        List.of(
                            Map.of(
                                "fromColumns", List.of(sourceColumn), "toColumn", targetColumn))));
    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest("create_lineage", arguments));

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("result")).isTrue();
    assertThat(response.get("result").asText()).contains("successfully");

    LineageDetails saved = storedLineage(testTable, targetTable);
    assertThat(saved.getDescription()).isEqualTo("Copy order IDs");
    assertThat(saved.getSqlQuery()).isEqualTo("SELECT id FROM orders");
    assertThat(saved.getSource()).isEqualTo(LineageDetails.Source.VIEW_LINEAGE);
    assertThat(saved.getColumnsLineage())
        .singleElement()
        .satisfies(
            mapping -> {
              assertThat(mapping.getFromColumns()).containsExactly(sourceColumn);
              assertThat(mapping.getToColumn()).isEqualTo(targetColumn);
            });

    JsonNode updated =
        executeToolCall(
            McpTestUtils.createToolCallRequest(
                "create_lineage",
                Map.of(
                    "fromEntity",
                    testTable.getEntityReference(),
                    "toEntity",
                    targetTable.getEntityReference(),
                    "lineageDetails",
                    Map.of("description", "Copy the primary key"))));
    assertThat(updated.path("isError").asBoolean()).as(updated.toString()).isFalse();
    LineageDetails revised = storedLineage(testTable, targetTable);
    assertThat(revised.getDescription()).isEqualTo("Copy the primary key");
    assertThat(revised.getColumnsLineage()).isEqualTo(saved.getColumnsLineage());

    Map<String, Object> getLineageCall =
        McpTestUtils.createGetLineageToolCall("table", testTable.getFullyQualifiedName(), 1, 1);
    JsonNode lineageResult = executeToolCall(getLineageCall);
    validateLineageResponse(lineageResult, testTable.getFullyQualifiedName());
  }

  @Test
  void testCreateLineageRequiresPipelineVisibility(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    String name = ns.shortPrefix("lineage_writer").toLowerCase(Locale.ROOT);
    var service = PipelineServiceTestFactory.createAirflow(ns);
    var pipeline =
        client
            .pipelines()
            .create(
                new CreatePipeline().withName(name).withService(service.getFullyQualifiedName()));
    var policy =
        client
            .policies()
            .create(
                new CreatePolicy()
                    .withName(name)
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("editLineage")
                                .withResources(List.of(Entity.TABLE))
                                .withOperations(List.of(MetadataOperation.EDIT_LINEAGE))
                                .withEffect(Rule.Effect.ALLOW),
                            new Rule()
                                .withName("denyPipelineView")
                                .withResources(List.of(Entity.PIPELINE))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.DENY))));
    var role =
        client
            .roles()
            .create(
                new CreateRole()
                    .withName(name)
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    var user =
        client
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    try {
      Map<String, Object> arguments =
          Map.of(
              "fromEntity",
              testTable.getEntityReference(),
              "toEntity",
              wideTable.getEntityReference(),
              "lineageDetails",
              new LineageDetails().withPipeline(pipeline.getEntityReference()));
      JsonNode result =
          executeMcpRequest(
                  McpTestUtils.createToolCallRequest("create_lineage", arguments),
                  "Bearer " + tokenFor(name))
              .path("result");
      assertThat(result.path("isError").asBoolean()).as(result.toString()).isTrue();
      assertThat(result.path("structuredContent").path("statusCode").asInt()).isEqualTo(403);
      EntityLineage lineage =
          get(
              "lineage/table/" + testTable.getId() + "?upstreamDepth=0&downstreamDepth=1",
              EntityLineage.class);
      assertThat(lineage.getDownstreamEdges())
          .noneMatch(edge -> wideTable.getId().equals(edge.getToEntity()));
    } finally {
      client.users().delete(user.getId());
      client.roles().delete(role.getId());
      client.policies().delete(policy.getId());
    }
  }

  private static LineageDetails storedLineage(Table from, Table to) throws Exception {
    EntityLineage lineage =
        get(
            "lineage/table/" + from.getId() + "?upstreamDepth=0&downstreamDepth=1",
            EntityLineage.class);
    return lineage.getDownstreamEdges().stream()
        .filter(edge -> to.getId().equals(edge.getToEntity()))
        .findFirst()
        .map(Edge::getLineageDetails)
        .orElseThrow();
  }

  @Test
  @Order(9)
  void testCreateLineageMissingParams() throws Exception {
    Map<String, Object> arguments = new HashMap<>();
    Map<String, Object> toolCall = McpTestUtils.createToolCallRequest("create_lineage", arguments);

    JsonNode result = executeToolCall(toolCall);
    assertThat(result.has("content")).isTrue();
    assertThat(result.has("isError")).isTrue();
    assertThat(result.get("isError").asBoolean()).isTrue();
  }

  @Test
  @Order(10)
  void testGetTestDefinitions() throws Exception {
    Map<String, Object> toolCall = McpTestUtils.createGetTestDefinitionsToolCall("TABLE");
    JsonNode result = executeToolCall(toolCall);

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("data")).isTrue();
    assertThat(response.get("data").isArray()).isTrue();
    assertThat(response.get("data").size()).isGreaterThan(0);
  }

  @Test
  @Order(11)
  void testGetTestDefinitionsForColumn() throws Exception {
    Map<String, Object> toolCall = McpTestUtils.createGetTestDefinitionsToolCall("COLUMN");
    JsonNode result = executeToolCall(toolCall);

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("data")).isTrue();
    assertThat(response.get("data").isArray()).isTrue();
  }

  /**
   * The MCP door reaches the same DAO as the REST door, so it must canonicalize {@code entityType}
   * the same way — see issue #29542. An LLM caller naturally writes {@code "Column"}, which matched
   * nothing on PostgreSQL before the fix.
   */
  @Test
  @Order(22)
  void testGetTestDefinitionsForMixedCaseEntityType() throws Exception {
    Map<String, Object> toolCall = McpTestUtils.createGetTestDefinitionsToolCall("Column");
    JsonNode result = executeToolCall(toolCall);

    JsonNode response = OBJECT_MAPPER.readTree(result.get("content").get(0).get("text").asText());
    JsonNode definitions = response.get("data");
    assertThat(definitions).isNotEmpty();
    for (JsonNode definition : definitions) {
      assertThat(definition.get("entityType").asText()).isEqualTo("COLUMN");
    }
  }

  @Test
  @Order(12)
  void testCreateTestCase() throws Exception {
    createdTestCaseName = "mcp_test_case_" + System.currentTimeMillis();
    String testCaseName = createdTestCaseName;
    List<Map<String, String>> parameterValues =
        List.of(
            Map.of("name", "minValue", "value", "0"), Map.of("name", "maxValue", "value", "100"));

    Map<String, Object> toolCall =
        McpTestUtils.createTestCaseToolCall(
            testCaseName,
            testTable.getFullyQualifiedName(),
            "tableRowCountToBeBetween",
            parameterValues);
    JsonNode result = executeToolCall(toolCall);

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("name")).isTrue();
    assertThat(response.get("name").asText()).isEqualTo(testCaseName);
    assertThat(response.path("displayName").asText()).isEqualTo(testCaseName);
  }

  @Test
  void testCreateTestCaseWithDisplayNameAndTags(TestNamespace ns) throws Exception {
    String testCaseName = ns.prefix("row_count_check");
    String displayName = "Orders row count";
    TagLabel tag = SharedEntities.get().PII_SENSITIVE_TAG_LABEL;
    String tableFqn = testTable.getFullyQualifiedName();
    Map<String, Object> arguments = rowCountTestCaseArguments(testCaseName, tableFqn);
    arguments.put("displayName", displayName);
    arguments.put("tags", List.of(tag, "Tier.Tier1"));

    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();

    TestCase created =
        SdkClients.adminClient()
            .testCases()
            .getByName(FullyQualifiedName.add(tableFqn, testCaseName), "tags");
    assertThat(created.getDisplayName()).isEqualTo(displayName);
    assertThat(created.getTags())
        .extracting(TagLabel::getTagFQN)
        .containsExactlyInAnyOrder(tag.getTagFQN(), "Tier.Tier1");
  }

  @Test
  void testCreateTestCaseOverwritePreservesOmittedText(TestNamespace ns) throws Exception {
    String name = ns.prefix("preserve_test_case_text");
    String tableFqn = testTable.getFullyQualifiedName();
    String displayName = "Orders row count";
    String description = "The row count expected after ingesting orders";
    Map<String, Object> arguments = rowCountTestCaseArguments(name, tableFqn);
    arguments.put("displayName", displayName);
    arguments.put("description", description);
    JsonNode created =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(created.path("isError").asBoolean()).as(created.toString()).isFalse();

    Map<String, Object> update = rowCountTestCaseArguments(name, tableFqn);
    update.put("parameterValues", List.of(Map.of("name", "value", "value", "101")));
    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, update));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
    assertThat(result.path("structuredContent").path("_operation").asText()).isEqualTo("updated");
    TestCase stored =
        SdkClients.adminClient().testCases().getByName(FullyQualifiedName.add(tableFqn, name));
    assertThat(stored.getDisplayName()).isEqualTo(displayName);
    assertThat(stored.getDescription()).isEqualTo(description);
    assertThat(stored.getParameterValues().getFirst().getValue()).isEqualTo("101");
  }

  @Test
  void testCreateTestCaseOverwriteRestoresSoftDeletedCase(TestNamespace ns) throws Exception {
    final String name = ns.prefix("restore_row_count");
    final String tableFqn = testTable.getFullyQualifiedName();
    final Map<String, Object> arguments = rowCountTestCaseArguments(name, tableFqn);
    final JsonNode created =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(created.path("isError").asBoolean()).as(created.toString()).isFalse();

    final var testCases = SdkClients.adminClient().testCases();
    final String testCaseFqn = FullyQualifiedName.add(tableFqn, name);
    final String id = testCases.getByName(testCaseFqn).getId().toString();
    testCases.delete(id);
    final TestCase deleted = testCases.get(id, null, "deleted");
    assertThat(deleted.getDeleted()).isTrue();

    arguments.put("description", "Updated check after soft deletion");
    arguments.put("parameterValues", List.of(Map.of("name", "value", "value", "101")));
    final JsonNode restored =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(restored.path("isError").asBoolean()).as(restored.toString()).isFalse();
    assertThat(restored.path("structuredContent").path("_operation").asText()).isEqualTo("updated");

    final TestCase stored = testCases.getByName(testCaseFqn);
    assertThat(stored.getId().toString()).isEqualTo(id);
    assertThat(stored.getDeleted()).isFalse();
    assertThat(stored.getDescription()).isEqualTo("Updated check after soft deletion");
    assertThat(stored.getParameterValues().getFirst().getValue()).isEqualTo("101");

    final TestCase restoreVersion =
        testCases.getVersion(id, EntityUtil.nextVersion(deleted.getVersion()));
    assertThat(stored.getUpdatedAt()).isGreaterThanOrEqualTo(restoreVersion.getUpdatedAt());
    assertThat(restoreVersion.getChangeDescription().getFieldsUpdated())
        .anySatisfy(
            change -> {
              assertThat(change.getName()).isEqualTo(Entity.FIELD_DELETED);
              assertThat(change.getOldValue()).isEqualTo(true);
              assertThat(change.getNewValue()).isEqualTo(false);
            });
  }

  @Test
  void testFailedTestCaseOverwriteRollsBackRestore(TestNamespace ns) throws Exception {
    final String name = ns.prefix("reject_restore");
    final String tableFqn = testTable.getFullyQualifiedName();
    final Map<String, Object> arguments = rowCountTestCaseArguments(name, tableFqn);
    arguments.put("tags", List.of("Tier.Tier1"));
    final JsonNode created =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(created.path("isError").asBoolean()).as(created.toString()).isFalse();

    final var testCases = SdkClients.adminClient().testCases();
    final String testCaseFqn = FullyQualifiedName.add(tableFqn, name);
    final String id = testCases.getByName(testCaseFqn).getId().toString();
    testCases.delete(id);
    final TestCase deleted = testCases.get(id, null, "deleted");
    arguments.put("tags", List.of("Tier.Tier2"));
    final JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isTrue();
    assertThat(result.path("structuredContent").path("error").asText())
        .contains("mutually exclusive");
    assertNotFound(
        () -> testCases.getByName(testCaseFqn),
        "The failed overwrite must not restore the test case");

    final TestCase stored = testCases.get(id, "tags", "deleted");
    assertThat(stored.getVersion()).isEqualTo(deleted.getVersion());
    assertThat(stored.getTags()).extracting(TagLabel::getTagFQN).containsExactly("Tier.Tier1");
  }

  @Test
  void testCreateTestCasePersistsRestOptions(TestNamespace ns) throws Exception {
    String name = ns.prefix("row_count_options");
    String fqn = testTable.getFullyQualifiedName();
    EntityReference owner = SharedEntities.get().USER1.getEntityReference();
    EntityReference reviewer = SharedEntities.get().USER2.getEntityReference();
    Map<String, Object> arguments = rowCountTestCaseArguments(name, fqn);
    arguments.put("testDefinitionName", "tableRowCountToBeBetween");
    arguments.put(
        "parameterValues",
        List.of(
            Map.of("name", "minValue", "value", "0"), Map.of("name", "maxValue", "value", "100")));
    arguments.put("owners", List.of(owner));
    arguments.put("reviewers", List.of(reviewer));
    arguments.put("computePassedFailedRowCount", true);
    arguments.put("useDynamicAssertion", true);
    arguments.put("dimensionColumns", List.of("id"));
    arguments.put("topDimensions", 3);

    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
    TestCase created =
        SdkClients.adminClient()
            .testCases()
            .getByName(FullyQualifiedName.add(fqn, name), "owners,reviewers");
    assertThat(created.getOwners())
        .extracting(EntityReference::getId)
        .containsExactly(owner.getId());
    assertThat(created.getReviewers())
        .extracting(EntityReference::getId)
        .containsExactly(reviewer.getId());
    assertThat(created.getComputePassedFailedRowCount()).isTrue();
    assertThat(created.getUseDynamicAssertion()).isTrue();
    assertThat(created.getDimensionColumns()).containsExactly("id");
    assertThat(created.getTopDimensions()).isEqualTo(3);
  }

  @Test
  void testCreateEntityRejectsUnknownTopLevelArgument(TestNamespace ns) throws Exception {
    String name = ns.shortPrefix("unknown_glossary_argument");
    JsonNode result =
        executeToolCall(
            McpTestUtils.createToolCallRequest(
                "create_entity",
                Map.of(
                    "entityType",
                    "glossary",
                    "name",
                    name,
                    "description",
                    "Regression glossary",
                    "displayname",
                    "Ignored")));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isTrue();
    assertThat(result.path("structuredContent").path("statusCode").asInt()).isEqualTo(400);
    assertThat(result.path("structuredContent").path("error").asText()).contains("displayname");
    assertNotFound(
        () -> SdkClients.adminClient().glossaries().getByName(name),
        "An unsupported argument must prevent the write");
  }

  @Test
  void testCreateEntityAcceptsRestReferencesAndLabels(TestNamespace ns) throws Exception {
    var shared = SharedEntities.get();
    var client = SdkClients.adminClient();
    DataProduct product =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.shortPrefix("data_product"))
                    .withDescription("MCP create test product")
                    .withDomains(List.of(shared.DOMAIN.getFullyQualifiedName())));
    String name = ns.shortPrefix("labels_glossary");
    TagLabel tag = shared.GLOSSARY1_TERM1_LABEL;
    Map<String, Object> arguments =
        Map.of(
            "entityType", "glossary",
            "name", name,
            "description", "Glossary with a direct owner, reviewer and tag label",
            "owners", List.of(shared.USER1.getEntityReference()),
            "reviewers", List.of(shared.USER2.getEntityReference()),
            "domains", List.of(shared.DOMAIN.getFullyQualifiedName()),
            "tags", List.of(tag),
            "attributes", Map.of("dataProducts", List.of(product.getFullyQualifiedName())));

    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest("create_entity", arguments));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
    Glossary saved = client.glossaries().getByName(name, "owners,reviewers,tags,dataProducts");
    assertThat(saved.getOwners())
        .extracting(EntityReference::getId)
        .containsExactly(shared.USER1.getId());
    assertThat(saved.getReviewers())
        .extracting(EntityReference::getId)
        .containsExactly(shared.USER2.getId());
    assertThat(saved.getTags())
        .anySatisfy(
            label -> {
              assertThat(label.getTagFQN()).isEqualTo(tag.getTagFQN());
              assertThat(label.getSource()).isEqualTo(TagLabel.TagSource.GLOSSARY);
            });
    assertThat(saved.getDataProducts())
        .extracting(EntityReference::getId)
        .containsExactly(product.getId());
  }

  @Test
  void testCreateDatabaseSchemaUsesParentServiceAndDomain(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    var domain = SharedEntities.get().DOMAIN;
    String domainFqn = domain.getFullyQualifiedName();
    String name = ns.shortPrefix("schema_with_derived_service");
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.shortPrefix("parent_database"))
                    .withService(testSchema.getService().getFullyQualifiedName())
                    .withDomains(List.of(domainFqn)));
    DataProduct product =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.shortPrefix("inherited_product"))
                    .withDescription("Product in the parent's domain")
                    .withDomains(List.of(domainFqn)));
    Map<String, Object> arguments =
        Map.of(
            "entityType",
            "databaseSchema",
            "name",
            name,
            "attributes",
            Map.of(
                "database",
                database.getEntityReference(),
                "dataProducts",
                List.of(
                    Map.of(
                        "type",
                        Entity.DATA_PRODUCT,
                        "fullyQualifiedName",
                        product.getFullyQualifiedName()))));

    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest("create_entity", arguments));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
    DatabaseSchema saved =
        SdkClients.adminClient()
            .databaseSchemas()
            .getByName(
                FullyQualifiedName.add(database.getFullyQualifiedName(), name),
                "domains,dataProducts");
    assertThat(saved.getService().getId()).isEqualTo(testSchema.getService().getId());
    assertThat(saved.getDomains()).extracting(EntityReference::getId).contains(domain.getId());
    assertThat(saved.getDataProducts())
        .extracting(EntityReference::getId)
        .contains(product.getId());
  }

  @Test
  void testCreateTestCaseRejectsUnknownArgument(TestNamespace ns) throws Exception {
    String testCaseName = ns.prefix("invalid_row_count_check");
    String tableFqn = testTable.getFullyQualifiedName();
    Map<String, Object> arguments = rowCountTestCaseArguments(testCaseName, tableFqn);
    arguments.put("displayname", "Orders row count");

    assertTestCaseRejected(
        arguments, FullyQualifiedName.add(tableFqn, testCaseName), "displayname");
  }

  @Test
  void testCreateTestCaseRejectsMutuallyExclusiveTags(TestNamespace ns) throws Exception {
    Table table =
        post(
            "tables",
            new CreateTable()
                .withName(ns.shortPrefix("tag_conflicts"))
                .withDatabaseSchema(testSchema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))),
            Table.class);
    String tableFqn = table.getFullyQualifiedName();
    String testCaseName = ns.prefix("conflicting_tags_check");
    Map<String, Object> arguments = rowCountTestCaseArguments(testCaseName, tableFqn);
    arguments.put("tags", List.of(Map.of("tagFQN", "Tier.Tier1"), Map.of("tagFQN", "Tier.Tier2")));

    assertTestCaseRejected(
        arguments, FullyQualifiedName.add(tableFqn, testCaseName), "mutually exclusive");
    assertNotFound(
        () ->
            SdkClients.adminClient()
                .testSuites()
                .getByName(FullyQualifiedName.add(tableFqn, Entity.TEST_SUITE)),
        "The rejected MCP call must leave no test suite behind");
  }

  private void assertTestCaseRejected(
      Map<String, Object> arguments, String testCaseFqn, String expectedError) throws Exception {
    JsonNode result =
        executeToolCall(McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments));
    assertThat(result.path("isError").asBoolean()).as(result.toString()).isTrue();
    assertThat(result.path("structuredContent").path("statusCode").asInt()).isEqualTo(400);
    assertThat(result.path("structuredContent").path("error").asText()).contains(expectedError);
    assertNotFound(
        () -> SdkClients.adminClient().testCases().getByName(testCaseFqn),
        "The rejected MCP call must leave no test case behind");
  }

  private static void assertNotFound(Executable request, String message) {
    ApiException failure = assertThrows(ApiException.class, request, message);
    assertEquals(404, failure.getStatusCode(), message);
  }

  private static Map<String, Object> rowCountTestCaseArguments(
      String testCaseName, String tableFqn) {
    return new HashMap<>(
        Map.of(
            "name",
            testCaseName,
            "fqn",
            tableFqn,
            "testDefinitionName",
            "tableRowCountToEqual",
            "parameterValues",
            List.of(Map.of("name", "value", "value", "100"))));
  }

  @Test
  @Order(13)
  void testCreateTestCaseMissingDefinition() throws Exception {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("name", "some_test");
    arguments.put("fqn", testTable.getFullyQualifiedName());
    arguments.put("parameterValues", List.of());
    Map<String, Object> toolCall =
        McpTestUtils.createToolCallRequest(CREATE_TEST_CASE_TOOL, arguments);

    JsonNode result = executeToolCall(toolCall);
    assertThat(result.has("isError")).isTrue();
    assertThat(result.get("isError").asBoolean()).isTrue();
  }

  @Test
  @Order(14)
  void testRootCauseAnalysis() throws Exception {
    Map<String, Object> toolCall =
        McpTestUtils.createRootCauseAnalysisToolCall(
            testTable.getFullyQualifiedName(), "table", 3, 3);
    JsonNode result = executeToolCall(toolCall);

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("status")).isTrue();
    assertThat(response.has("upstreamAnalysis")).isTrue();
    assertThat(response.has("downstreamAnalysis")).isTrue();
  }

  @Test
  @Order(15)
  void testRootCauseAnalysisDepthClamping() throws Exception {
    Map<String, Object> toolCall =
        McpTestUtils.createRootCauseAnalysisToolCall(
            testTable.getFullyQualifiedName(), "table", 50, 50);
    JsonNode result = executeToolCall(toolCall);

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("upstreamDepth")).isTrue();
    assertThat(response.get("upstreamDepth").asInt()).isEqualTo(10);
    assertThat(response.has("downstreamDepth")).isTrue();
    assertThat(response.get("downstreamDepth").asInt()).isEqualTo(10);
  }

  @Test
  @Order(16)
  void testCreateMetric() throws Exception {
    String metricName = "mcp_metric_" + System.currentTimeMillis();
    Map<String, Object> toolCall =
        McpTestUtils.createMetricToolCall(
            metricName, "Test metric created via MCP tool", "SQL", "SELECT COUNT(*) FROM orders");
    JsonNode result = executeToolCall(toolCall);

    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
    assertThat(response.has("name")).isTrue();
    assertThat(response.get("name").asText()).isEqualTo(metricName);
  }

  @Test
  @Order(17)
  void testCreateMetricMissingExpression() throws Exception {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("entityType", "metric");
    arguments.put("name", "incomplete_metric");
    Map<String, Object> toolCall = McpTestUtils.createToolCallRequest("create_entity", arguments);

    JsonNode result = executeToolCall(toolCall);
    assertThat(result.has("isError")).isTrue();
    assertThat(result.get("isError").asBoolean()).isTrue();
  }

  @Test
  @Order(18)
  void testSearchMetadataIncludesDeletedField() throws Exception {
    String deletionTestTableName = "mcp_deletion_test_table_" + System.currentTimeMillis();
    CreateTable createDeletionTestTable =
        new CreateTable()
            .withName(deletionTestTableName)
            .withDescription("Test table for deletion testing")
            .withDatabaseSchema(testSchema.getFullyQualifiedName())
            .withColumns(testTable.getColumns());

    Table deletionTestTable = post("tables", createDeletionTestTable, Table.class);

    Map<String, Object> searchActive =
        McpTestUtils.createSearchMetadataToolCall(deletionTestTableName, 5, Entity.TABLE);
    JsonNode activeResult = executeToolCall(searchActive);
    validateDeletedFieldPresence(activeResult, false);

    delete("tables/" + deletionTestTable.getId());

    Map<String, Object> searchWithDeleted =
        createSearchToolCallWithDeletedParam(deletionTestTableName, 5, Entity.TABLE, true);
    JsonNode deletedResult = executeToolCall(searchWithDeleted);
    validateDeletedFieldPresence(deletedResult, true);

    Map<String, Object> searchDefault =
        McpTestUtils.createSearchMetadataToolCall(deletionTestTableName, 5, Entity.TABLE);
    JsonNode defaultResult = executeToolCall(searchDefault);
    validateNoDeletedEntities(defaultResult);
  }

  @Test
  @Order(19)
  void testSearchTestCasesByEntityType() throws Exception {
    assertThat(createdTestCaseName).isNotNull();

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              Map<String, Object> toolCall =
                  McpTestUtils.createSearchMetadataToolCall(
                      createdTestCaseName, 10, Entity.TEST_CASE);
              JsonNode result = executeToolCall(toolCall);
              JsonNode response =
                  OBJECT_MAPPER.readTree(result.get("content").get(0).get("text").asText());

              JsonNode match = findResultByName(response, createdTestCaseName);
              assertThat(match)
                  .withFailMessage(
                      "Expected test case '%s' in search results: %s",
                      createdTestCaseName, response.get("results"))
                  .isNotNull();
              assertThat(match.get("entityType").asText()).isEqualTo(Entity.TEST_CASE);
              assertThat(match.has("entityFQN"))
                  .withFailMessage("Test case search result must include 'entityFQN'")
                  .isTrue();
              assertThat(match.get("entityFQN").asText())
                  .isEqualTo(testTable.getFullyQualifiedName());
            });
  }

  @Test
  @Order(20)
  void testSearchTestSuitesByEntityType() throws Exception {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              Map<String, Object> toolCall =
                  McpTestUtils.createSearchMetadataToolCall("mcp_val_table", 10, Entity.TEST_SUITE);
              JsonNode result = executeToolCall(toolCall);
              JsonNode response =
                  OBJECT_MAPPER.readTree(result.get("content").get(0).get("text").asText());

              boolean hasSuite = false;
              for (JsonNode r : response.get("results")) {
                if (Entity.TEST_SUITE.equals(r.get("entityType").asText())) {
                  hasSuite = true;
                }
              }
              assertThat(hasSuite)
                  .withFailMessage(
                      "Expected at least one testSuite in search results: %s",
                      response.get("results"))
                  .isTrue();
            });
  }

  private JsonNode findResultByName(JsonNode response, String name) {
    for (JsonNode r : response.get("results")) {
      if (name.equals(r.get("name").asText())) {
        return r;
      }
    }
    return null;
  }

  private Map<String, Object> createSearchToolCallWithDeletedParam(
      String query, int limit, String entityType, boolean includeDeleted) {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("query", query);
    arguments.put("limit", limit);
    arguments.put("entityType", entityType);
    arguments.put("includeDeleted", includeDeleted);

    return McpTestUtils.createToolCallRequest("search_metadata", arguments);
  }

  private void validateSearchMetadataResponse(JsonNode result, String expectedQuery)
      throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content).isNotEmpty();
    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());

    assertThat(response.has("query")).isTrue();
    assertEquals(response.get("query").asText(), expectedQuery);

    Set<String> matchingEntities = new HashSet<>();
    response
        .get("results")
        .forEach(
            r -> {
              assertThat(r.has("name")).isTrue();
              assertThat(r.has("fullyQualifiedName")).isTrue();
              assertThat(r.has("entityType")).isTrue();
              assertThat(r.has("deleted"))
                  .withFailMessage("Missing 'deleted' field in search result for: " + r.get("name"))
                  .isTrue();
              matchingEntities.add(r.get("name").asText());
            });

    assertThat(matchingEntities.stream().anyMatch(name -> name.contains(expectedQuery)))
        .withFailMessage(
            "Expected at least one entity name containing '%s' but got: %s",
            expectedQuery, matchingEntities)
        .isTrue();
  }

  private JsonNode readEntityText(JsonNode result) throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    return OBJECT_MAPPER.readTree(firstResult.get("text").asText());
  }

  private void validateGetEntityDetailsResponse(JsonNode result, String expectedFqn)
      throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    String responseText = firstResult.get("text").asText();

    JsonNode entityData = OBJECT_MAPPER.readTree(responseText);
    assertThat(entityData.has("id")).isTrue();
    assertThat(entityData.has("name")).isTrue();
    assertThat(entityData.has("fullyQualifiedName")).isTrue();
    assertThat(entityData.get("fullyQualifiedName").asText()).isEqualTo(expectedFqn);

    if (entityData.has("columns")) {
      JsonNode columns = entityData.get("columns");
      assertThat(columns.isArray()).isTrue();
      if (columns.size() > 0) {
        JsonNode column = columns.get(0);
        assertThat(column.has("name")).isTrue();
        assertThat(column.has("dataType")).isTrue();
      }
    }
  }

  private void validateCreateGlossaryResponse(JsonNode result, String expectedName)
      throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    String responseText = firstResult.get("text").asText();

    JsonNode glossaryData = OBJECT_MAPPER.readTree(responseText);
    assertThat(glossaryData.has("id")).isTrue();
    assertThat(glossaryData.has("name")).isTrue();
    assertThat(glossaryData.get("name").asText()).isEqualTo(expectedName);
    assertThat(glossaryData.has("fullyQualifiedName")).isTrue();
  }

  private void validateCreateGlossaryTermResponse(
      JsonNode result, String expectedTermName, String expectedGlossaryName) throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    String responseText = firstResult.get("text").asText();

    JsonNode termData = OBJECT_MAPPER.readTree(responseText);
    assertThat(termData.has("id")).isTrue();
    assertThat(termData.has("name")).isTrue();
    assertThat(termData.get("name").asText()).isEqualTo(expectedTermName);
    assertThat(termData.has("glossary")).isTrue();

    JsonNode glossary = termData.get("glossary");
    assertThat(glossary.has("name")).isTrue();
    assertThat(glossary.get("name").asText()).isEqualTo(expectedGlossaryName);
  }

  private void validatePatchEntityResponse(JsonNode result, String patchedEntity) throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    String responseText = firstResult.get("text").asText();

    // The patched entity is returned flat, the same shape the create_* tools return. It used to be
    // wrapped in an "entity" key because the raw PatchResponse was serialized as-is.
    JsonNode entityData = OBJECT_MAPPER.readTree(responseText);
    assertThat(entityData.has("id")).isTrue();
    assertThat(entityData.has("description")).isTrue();
    assertThat(entityData.get("description").asText())
        .contains("Updated description via MCP patch tool");
    assertThat(entityData.has("fullyQualifiedName")).isTrue();
    assertThat(entityData.get("fullyQualifiedName").asText()).isEqualTo(patchedEntity);
    assertThat(entityData.path("_operation").asText())
        .withFailMessage("Patch response payload: %s", responseText)
        .isEqualTo("updated");
    assertThat(entityData.has("version")).isTrue();
  }

  private void validateLineageResponse(JsonNode result, String expectedEntityFqn) throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.size()).isGreaterThan(0);

    JsonNode firstResult = content.get(0);
    assertThat(firstResult.has("text")).isTrue();
    String responseText = firstResult.get("text").asText();

    JsonNode lineageData = OBJECT_MAPPER.readTree(responseText);
    assertThat(lineageData.has("root"))
        .withFailMessage("Lineage response payload: %s", responseText)
        .isTrue();
    assertThat(lineageData.get("root").asText()).isEqualTo(expectedEntityFqn);
    assertThat(lineageData.has("rootId")).isTrue();
    assertThat(lineageData.has("rootType")).isTrue();

    assertThat(lineageData.has("upstream")).isTrue();
    assertThat(lineageData.get("upstream").isArray()).isTrue();
    assertThat(lineageData.has("downstream")).isTrue();
    assertThat(lineageData.get("downstream").isArray()).isTrue();
  }

  private void validateDeletedFieldPresence(JsonNode result, boolean expectedDeleted)
      throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");
    assertThat(content.isArray()).isTrue();

    if (content.size() > 0) {
      JsonNode firstResult = content.get(0);
      JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
      JsonNode results = response.get("results");

      assertThat(results).isNotNull();
      assertThat(results.size()).isGreaterThan(0);

      results.forEach(
          entity -> {
            assertThat(entity.has("deleted"))
                .withFailMessage(
                    "Missing 'deleted' field for entity: %s (entityType: %s)",
                    entity.has("name") ? entity.get("name").asText() : "unknown",
                    entity.has("entityType") ? entity.get("entityType").asText() : "unknown")
                .isTrue();

            assertThat(entity.get("deleted").asBoolean())
                .withFailMessage(
                    "Expected deleted=%s but got deleted=%s for entity: %s",
                    expectedDeleted, entity.get("deleted").asBoolean(), entity.get("name").asText())
                .isEqualTo(expectedDeleted);
          });
    }
  }

  private void validateNoDeletedEntities(JsonNode result) throws Exception {
    assertThat(result.has("content")).isTrue();
    JsonNode content = result.get("content");

    if (content.size() > 0) {
      JsonNode firstResult = content.get(0);
      JsonNode response = OBJECT_MAPPER.readTree(firstResult.get("text").asText());
      JsonNode results = response.get("results");

      if (results != null && results.size() > 0) {
        results.forEach(
            entity -> {
              if (entity.has("deleted")) {
                assertThat(entity.get("deleted").asBoolean())
                    .withFailMessage(
                        "Found soft-deleted entity in default search: %s",
                        entity.get("name").asText())
                    .isFalse();
              }
            });
      }
    }
  }
}
