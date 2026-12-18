package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.json.Json;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/** Data contract writes: what create, PUT, PATCH and an asset's delete store or reject. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataContractWritesIT {

  private TestNamespace classNs;
  private DatabaseService service;
  private DatabaseSchema schema;

  @BeforeAll
  void createSharedSchema() {
    classNs = new TestNamespace(getClass().getSimpleName());
    service = DatabaseServiceTestFactory.createPostgres(classNs);
    schema = DatabaseSchemaTestFactory.createSimple(classNs, service);
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  @Test
  void testMinuteRefreshFrequencyCreateReadAndPatch(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient client = SdkClients.adminClient();
    DataContract contract =
        client
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("minute_refresh"))
                    .withEntity(table.getEntityReference())
                    .withSla(new ContractSLA().withRefreshFrequency(minuteFrequency(15))));

    String contractId = contract.getId().toString();
    ContractSLA initialSla = client.dataContracts().get(contractId, "sla").getSla();
    assertEquals(minuteFrequency(15), initialSla.getRefreshFrequency());
    assertNull(initialSla.getColumnName());

    JsonNode patch =
        JsonUtils.readTree(
            Json.createPatchBuilder()
                .replace("/sla/refreshFrequency/interval", 0)
                .add("/sla/columnName", "id")
                .build()
                .toJsonArray()
                .toString());
    client.dataContracts().patch(contract.getId(), patch);
    ContractSLA edit = client.dataContracts().get(contractId, "sla").getSla();
    assertEquals(minuteFrequency(0), edit.getRefreshFrequency());
    assertEquals("id", edit.getColumnName());
  }

  /**
   * Each native write route rejects a lossy interval with 400 and leaves the stored SLA alone.
   * Every lossy value, unit and reader is covered by RefreshFrequencyDeserializerTest; this test
   * proves the routes use it.
   */
  @Test
  void testInvalidRefreshIntervalIsRejectedByNativeRequests(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.prefix("invalid_refresh");
    String json =
        """
        {
          "name": "%s",
          "entity": {"id": "%s", "type": "table"},
          "sla": {"refreshFrequency": {"unit": "minute", "interval": 15.5}}
        }
        """
            .formatted(name, table.getId());
    assertInvalidRefreshRequest(
        client, HttpMethod.POST, "/v1/dataContracts", json, "application/json");
    String yaml =
        """
        name: %s
        entity: {id: %s, type: table}
        sla:
          refreshFrequency:
            interval: 15.5
            unit: hour
        """
            .formatted(name, table.getId());
    assertInvalidRefreshRequest(
        client, HttpMethod.PUT, "/v1/dataContracts", yaml, "application/yaml");

    DataContract contract =
        client
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(name)
                    .withEntity(table.getEntityReference())
                    .withSla(new ContractSLA().withRefreshFrequency(minuteFrequency(15))));
    assertInvalidRefreshRequest(
        client,
        HttpMethod.PATCH,
        "/v1/dataContracts/" + contract.getId(),
        "[{\"op\": \"replace\", \"path\": \"/sla/refreshFrequency/interval\", \"value\": 15.5}]",
        "application/json-patch+json");

    assertEquals(
        minuteFrequency(15),
        client
            .dataContracts()
            .get(contract.getId().toString(), "sla")
            .getSla()
            .getRefreshFrequency());
  }

  @Test
  void testDataContractWithInvalidFields(TestNamespace ns) {
    Table table = createTable(ns);

    // Create schema with field that doesn't exist in the table
    List<Column> columns =
        List.of(
            new Column()
                .withName("non_existent_field")
                .withDescription("This field doesn't exist")
                .withDataType(ColumnDataType.STRING));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("invalid_fields"))
            .withEntity(table.getEntityReference())
            .withSchema(columns);

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().dataContracts().create(request));
    assertEquals(400, error.getStatusCode());
    assertTrue(
        error.getMessage().contains("non_existent_field"),
        "the error names the missing column: " + error.getMessage());
  }

  @Test
  void testPatchDataContractRemoveReviewers(TestNamespace ns) {
    Table table = createTable(ns);

    // Create contract with reviewers
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("remove_reviewers"))
            .withEntity(table.getEntityReference())
            .withReviewers(List.of(SharedEntities.get().USER1_REF));

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);
    assertNotNull(contract.getReviewers());
    assertEquals(1, contract.getReviewers().size());

    // Remove reviewers via patch
    contract.setReviewers(List.of());
    DataContract updated =
        SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    assertEquals(List.of(), listOrEmpty(updated.getReviewers()), "reviewers after removing them");
  }

  @Test
  void testDataContractIsDeletedWhenTableIsDeleted(TestNamespace ns) {
    Table table = createTable(ns);

    // Create a data contract for the table
    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("cascade_delete"))
            .withEntity(table.getEntityReference());

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    // Verify the data contract was created
    assertNotNull(contract);
    DataContract retrieved =
        SdkClients.adminClient().dataContracts().get(contract.getId().toString());
    assertNotNull(retrieved);

    // Delete the table (hard delete)
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    SdkClients.adminClient().tables().delete(table.getId().toString(), params);

    // Verify that the data contract is also deleted
    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().get(contract.getId().toString()),
        "Contract should be deleted when table is deleted");
  }

  private static void assertInvalidRefreshRequest(
      OpenMetadataClient client, HttpMethod method, String path, String body, String contentType) {
    RequestOptions options = RequestOptions.builder().header("Content-Type", contentType).build();
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> client.getHttpClient().execute(method, path, body, DataContract.class, options));

    assertEquals(400, error.getStatusCode());
  }

  private static RefreshFrequency minuteFrequency(int interval) {
    return new RefreshFrequency().withInterval(interval).withUnit(RefreshFrequency.Unit.MINUTE);
  }

  private Table createTable(TestNamespace ns) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix("table_" + ns.uniqueShortId()))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(
                        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                        new Column()
                            .withName("name")
                            .withDataType(ColumnDataType.VARCHAR)
                            .withDataLength(255),
                        new Column()
                            .withName("email")
                            .withDataType(ColumnDataType.VARCHAR)
                            .withDataLength(255))));
  }
}
