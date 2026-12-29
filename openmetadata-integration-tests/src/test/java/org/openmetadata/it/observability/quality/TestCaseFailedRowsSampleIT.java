package org.openmetadata.it.observability.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;

@ExtendWith(TestNamespaceExtension.class)
class TestCaseFailedRowsSampleIT {
  private static final String FAILED_ROWS_TABLE_FIELDS = "columns,tags";
  private static final String SENSITIVE_PII_TAG = "PII.Sensitive";
  private static final String MASKED_VALUE = "********";

  @Test
  void test_failedRowsCurrentColumnsAndNameReuse(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = createFailedRowsSensitiveTable(ns, admin, createSchema(ns, admin));
    String tableId = table.getId().toString();
    TableData data =
        new TableData()
            .withColumns(List.of("id", "name", "extra_column"))
            .withRows(List.of(List.of("1", "synthetic-private", "extra")));
    FailedSampleFixture fixture = createRowCountSample(ns, table, data);
    List<Object> maskedRow = List.of("1", MASKED_VALUE, MASKED_VALUE);
    assertEquals(maskedRow, fixture.readerSample().getRows().getFirst());

    Table current = admin.tables().get(tableId, FAILED_ROWS_TABLE_FIELDS);
    current.setColumns(List.of(current.getColumns().getFirst()));
    admin.tables().update(tableId, current);
    assertEquals(maskedRow, fixture.readerSample().getRows().getFirst());

    current = admin.tables().get(tableId, FAILED_ROWS_TABLE_FIELDS);
    current.getColumns().add(new Column().withName("name").withDataType(ColumnDataType.STRING));
    admin.tables().update(tableId, current);
    assertEquals(
        List.of("1", "synthetic-private", MASKED_VALUE),
        fixture.readerSample().getRows().getFirst());
    assertEquals(data, admin.testCases().getFailedRowsSample(fixture.testCaseId()));
  }

  @Test
  void test_failedRowsPlainRemoval(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table original = createTable(ns, admin, createSchema(ns, admin));
    String tableId = original.getId().toString();
    Table table = admin.tables().get(tableId, FAILED_ROWS_TABLE_FIELDS);
    TableData data =
        new TableData()
            .withColumns(List.of("id", "name"))
            .withRows(List.of(List.of("1", "ordinary")));
    FailedSampleFixture fixture = createRowCountSample(ns, table, data);
    assertEquals(data, fixture.readerSample());

    table.setColumns(List.of(table.getColumns().getFirst()));
    admin.tables().update(tableId, table);
    assertEquals(List.of("1", MASKED_VALUE), fixture.readerSample().getRows().getFirst());
    assertEquals(data, admin.testCases().getFailedRowsSample(fixture.testCaseId()));
  }

  @Test
  void test_failedRowsTableDiffChecksBothTables(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseSchema schema = createSchema(ns, admin);
    Table left = createTable(ns, admin, schema);
    Table right = createFailedRowsSensitiveTable(ns, admin, schema);
    TestCase testCase =
        TestCaseBuilder.create(admin)
            .name(ns.prefix("diff_sample"))
            .forTable(left)
            .testDefinition("tableDiff")
            .parameter("table2", right.getFullyQualifiedName())
            .parameter("keyColumns", "[\"id\"]")
            .create();
    TableData data =
        new TableData()
            .withColumns(List.of("diffType", "id", "name"))
            .withRows(
                List.of(
                    List.of("+", "1", "synthetic-private"), List.of("-", "2", "synthetic-other")));
    FailedSampleFixture fixture = uploadFailedSample(ns, testCase, data, "diff_sample_reader");
    TableData sample = fixture.readerSample();
    assertEquals(List.of("diffType", "id", "name [MASKED]"), sample.getColumns());
    assertEquals(
        List.of(List.of("+", "1", MASKED_VALUE), List.of("-", "2", MASKED_VALUE)),
        sample.getRows());
    assertEquals(data, admin.testCases().getFailedRowsSample(fixture.testCaseId()));
    admin.tables().delete(right.getId().toString());
    assertEquals(
        List.of(MASKED_VALUE, MASKED_VALUE, MASKED_VALUE),
        fixture.readerSample().getRows().getFirst());
  }

  private static Table createFailedRowsSensitiveTable(
      TestNamespace ns, OpenMetadataClient admin, DatabaseSchema schema) {
    String tableId = createTable(ns, admin, schema).getId().toString();
    Table table = admin.tables().get(tableId, FAILED_ROWS_TABLE_FIELDS);
    table
        .getColumns()
        .get(1)
        .setTags(
            List.of(
                new TagLabel().withTagFQN(SENSITIVE_PII_TAG).withSource(TagSource.CLASSIFICATION)));
    admin.tables().update(tableId, table);
    return table;
  }

  private record FailedSampleFixture(String testCaseId, OpenMetadataClient reader) {
    private TableData readerSample() {
      return reader.testCases().getFailedRowsSample(testCaseId);
    }
  }

  private static FailedSampleFixture createRowCountSample(
      TestNamespace ns, Table table, TableData data) {
    TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("failed_sample_" + ns.uniqueShortId()))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    return uploadFailedSample(ns, testCase, data, "failed_sample_reader");
  }

  private static FailedSampleFixture uploadFailedSample(
      TestNamespace ns, TestCase testCase, TableData data, String readerName) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String testCaseId = testCase.getId().toString();
    addFailedResult(admin, testCase);
    putFailedSample(admin, testCaseId, data);
    User reader = UserTestFactory.createUser(ns, readerName);
    return new FailedSampleFixture(
        testCaseId, SdkClients.createClient(reader.getEmail(), reader.getEmail(), new String[] {}));
  }

  private static void addFailedResult(OpenMetadataClient admin, TestCase testCase) {
    CreateTestCaseResult result =
        new CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis())
            .withTestCaseStatus(TestCaseStatus.Failed)
            .withFailedRows(1L);
    admin.testCaseResults().create(testCase.getFullyQualifiedName(), result);
  }

  private static void putFailedSample(OpenMetadataClient admin, String testCaseId, TableData data) {
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases/" + testCaseId + "/failedRowsSample?validate=false",
            data,
            TestCase.class);
  }

  private static DatabaseSchema createSchema(TestNamespace ns, OpenMetadataClient admin) {
    String shortId = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName("pg_" + shortId, ns);
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName("db_" + shortId)
                    .withService(service.getFullyQualifiedName()));
    return admin
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName("s_" + shortId)
                .withDatabase(database.getFullyQualifiedName()));
  }

  private static Table createTable(
      TestNamespace ns, OpenMetadataClient admin, DatabaseSchema schema) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName("t_" + ns.uniqueShortId())
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(
                        new Column().withName("id").withDataType(ColumnDataType.INT),
                        new Column()
                            .withName("name")
                            .withDataType(ColumnDataType.VARCHAR)
                            .withDataLength(255))));
  }
}
