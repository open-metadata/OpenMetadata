package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/** Data contract results: add, update, list, get, delete and latest. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataContractResultsIT {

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
  void testUpdateDataContractResult(TestNamespace ns) {
    DataContract contract = createContract(ns, "update_result");

    // Create initial result
    long timestamp = System.currentTimeMillis();
    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(timestamp)
            .withContractExecutionStatus(ContractExecutionStatus.Running)
            .withResult("Starting validation")
            .withExecutionTime(0L);

    DataContractResult created =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    // Update the result
    created
        .withContractExecutionStatus(ContractExecutionStatus.Success)
        .withResult("Validation completed")
        .withExecutionTime(5000L);

    DataContractResult updated =
        SdkClients.adminClient().dataContracts().addResult(contract.getId(), created);

    assertEquals(ContractExecutionStatus.Success, updated.getContractExecutionStatus());
    assertEquals("Validation completed", updated.getResult());
    assertEquals(5000L, updated.getExecutionTime());
  }

  @Test
  void testDeleteDataContractResult(TestNamespace ns) {
    DataContract contract = createContract(ns, "delete_result");

    long timestamp = System.currentTimeMillis();
    DataContractResult result =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(timestamp)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Test result to delete")
            .withExecutionTime(100L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), result);

    // Delete the result
    SdkClients.adminClient().dataContracts().deleteResult(contract.getId(), timestamp);

    // Verify deletion by trying to get contract's latest result
    // Either throws an exception or returns null - deletion is successful
    try {
      DataContractResult latest =
          SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());
      // If it doesn't throw, the result should be from a different timestamp or null
      assertNull(latest, "Latest result should be null after deletion");
    } catch (Exception e) {
      // Expected - no results exist
      assertTrue(true);
    }
  }

  @Test
  void testDataContractDeleteResultsBefore(TestNamespace ns) {
    DataContract contract = createContract(ns, "delete_before");

    long now = System.currentTimeMillis();

    // Add old result
    DataContractResult oldResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now - 100000)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Old result")
            .withExecutionTime(100L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), oldResult);

    // Add new result
    DataContractResult newResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("New result")
            .withExecutionTime(200L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), newResult);

    // Delete results before the new result's timestamp
    SdkClients.adminClient().dataContracts().deleteResultsBefore(contract.getId(), now - 50000);

    // Latest should still be the new result
    DataContractResult latest =
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());

    assertEquals("New result", latest.getResult());
  }

  @Test
  void testListDataContractResults(TestNamespace ns) {
    final DataContract contract = createContract(ns, "list_results");
    final long start = System.currentTimeMillis() - 10_000;
    for (long offset : List.of(0L, 3L, 1L, 4L, 2L, 11L, 10L, 9L, 8L, 7L, 6L, 5L)) {
      addExecutionResult(contract, start + offset, ContractExecutionStatus.Success);
    }

    final ContractExecutionResultList newest =
        listExecutionResults(contract, 2, start + 1, start + 3);
    assertEquals(
        List.of(start + 3, start + 2),
        newest.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(2, newest.getPaging().getTotal());
    assertEquals(
        String.valueOf(start + 1),
        new String(
            Base64.getUrlDecoder().decode(newest.getPaging().getBefore()), StandardCharsets.UTF_8));
    assertEquals(
        String.valueOf(start + 3),
        new String(
            Base64.getUrlDecoder().decode(newest.getPaging().getAfter()), StandardCharsets.UTF_8));

    final ContractExecutionResultList fewer =
        listExecutionResults(contract, 10_000, start + 1, start + 3);
    assertEquals(
        List.of(start + 3, start + 2, start + 1),
        fewer.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(3, fewer.getPaging().getTotal());

    final ContractExecutionResultList unlimited =
        listExecutionResults(contract, 0, start, start + 11);
    assertEquals(
        List.of(
            start + 11,
            start + 10,
            start + 9,
            start + 8,
            start + 7,
            start + 6,
            start + 5,
            start + 4,
            start + 3,
            start + 2,
            start + 1,
            start),
        unlimited.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(12, unlimited.getPaging().getTotal());
  }

  @Test
  void testGetContractResultUsesRequestedExecution(TestNamespace ns) {
    final DataContract contract = createContract(ns, "execution_identity");
    final long timestamp = System.currentTimeMillis();
    final DataContractResult earlier =
        addExecutionResult(contract, timestamp, ContractExecutionStatus.Failed);
    final DataContractResult latest =
        addExecutionResult(contract, timestamp + 1, ContractExecutionStatus.Success);

    assertEquals(
        latest.getId(),
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId()).getId());
    final DataContractResult requested = getExecutionResult(contract.getId(), earlier.getId());
    assertEquals(earlier.getId(), requested.getId());
    assertEquals(ContractExecutionStatus.Failed, requested.getContractExecutionStatus());
    assertEquals(latest.getId(), getExecutionResult(contract.getId(), latest.getId()).getId());
  }

  @Test
  void testGetContractResultRejectsUnknownOrOtherContractExecution(TestNamespace ns) {
    final DataContract contract = createContract(ns, "result_scope");
    final DataContract otherContract = createContract(ns, "other_result_scope");
    final DataContractResult result =
        addExecutionResult(contract, System.currentTimeMillis(), ContractExecutionStatus.Success);
    addExecutionResult(otherContract, System.currentTimeMillis(), ContractExecutionStatus.Success);

    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> getExecutionResult(contract.getId(), UUID.randomUUID()))
            .getStatusCode());
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> getExecutionResult(otherContract.getId(), result.getId()))
            .getStatusCode());
  }

  @Test
  void testLatestResultOnlyUpdatedForNewerResults(TestNamespace ns) {
    DataContract contract = createContract(ns, "latest_result_test");

    long now = System.currentTimeMillis();

    // Add newer result first
    DataContractResult newerResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now)
            .withContractExecutionStatus(ContractExecutionStatus.Success)
            .withResult("Newer result")
            .withExecutionTime(100L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), newerResult);

    // Try to add an older result
    DataContractResult olderResult =
        new DataContractResult()
            .withDataContractFQN(contract.getFullyQualifiedName())
            .withTimestamp(now - 10000)
            .withContractExecutionStatus(ContractExecutionStatus.Failed)
            .withResult("Older result")
            .withExecutionTime(50L);

    SdkClients.adminClient().dataContracts().addResult(contract.getId(), olderResult);

    // Latest should still be the newer result
    DataContractResult latest =
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId());

    assertEquals("Newer result", latest.getResult());
    assertEquals(ContractExecutionStatus.Success, latest.getContractExecutionStatus());
  }

  private static class ContractExecutionResultList extends ResultList<DataContractResult> {}

  private DataContract createContract(TestNamespace ns, String name) {
    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("table_" + ns.uniqueShortId()))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
    return SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix(name))
                .withEntity(table.getEntityReference()));
  }

  private DataContractResult addExecutionResult(
      DataContract contract, long timestamp, ContractExecutionStatus status) {
    return SdkClients.adminClient()
        .dataContracts()
        .addResult(
            contract.getId(),
            new DataContractResult()
                .withId(UUID.randomUUID())
                .withDataContractFQN(contract.getFullyQualifiedName())
                .withTimestamp(timestamp)
                .withContractExecutionStatus(status));
  }

  private ContractExecutionResultList listExecutionResults(
      DataContract contract, int limit, long start, long end) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataContracts/" + contract.getId() + "/results",
            null,
            ContractExecutionResultList.class,
            RequestOptions.builder()
                .queryParam("limit", String.valueOf(limit))
                .queryParam("startTs", String.valueOf(start))
                .queryParam("endTs", String.valueOf(end))
                .build());
  }

  private DataContractResult getExecutionResult(UUID contractId, UUID resultId) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataContracts/" + contractId + "/results/" + resultId,
            null,
            DataContractResult.class);
  }
}
