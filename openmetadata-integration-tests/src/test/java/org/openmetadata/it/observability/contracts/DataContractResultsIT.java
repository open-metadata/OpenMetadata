package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    // Short schema and table names keep the FQN of a table's test suite inside its name column.
    schema =
        DatabaseSchemaTestFactory.createSimpleWithName(
            "sc" + classNs.uniqueShortId(), classNs, service);
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  @Test
  void testUpdateDataContractResult(TestNamespace ns) {
    DataContract contract = createContract(ns, "update_result");
    long timestamp = System.currentTimeMillis();
    DataContractResult created =
        SdkClients.adminClient()
            .dataContracts()
            .addResult(
                contract.getId(),
                new DataContractResult()
                    .withDataContractFQN(contract.getFullyQualifiedName())
                    .withTimestamp(timestamp)
                    .withContractExecutionStatus(ContractExecutionStatus.Running)
                    .withResult("Starting validation")
                    .withExecutionTime(0L));
    UUID createdId = created.getId();

    SdkClients.adminClient()
        .dataContracts()
        .addResult(
            contract.getId(),
            created
                .withContractExecutionStatus(ContractExecutionStatus.Success)
                .withResult("Validation completed")
                .withExecutionTime(5000L));

    List<DataContractResult> stored =
        listExecutionResults(contract, 10, timestamp, timestamp).getData();
    assertEquals(1, stored.size(), "one result at the re-posted timestamp: " + stored);
    assertEquals(createdId, stored.getFirst().getId());
    assertEquals(ContractExecutionStatus.Success, stored.getFirst().getContractExecutionStatus());
    assertEquals("Validation completed", stored.getFirst().getResult());
    assertEquals(5000L, stored.getFirst().getExecutionTime());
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

    SdkClients.adminClient().dataContracts().deleteResult(contract.getId(), timestamp);

    assertNull(
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId()),
        "no latest result once the only result is deleted");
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

    SdkClients.adminClient().dataContracts().deleteResultsBefore(contract.getId(), now - 50000);

    assertEquals(
        List.of("New result"),
        listExecutionResults(contract, 10, now - 100000, now).getData().stream()
            .map(DataContractResult::getResult)
            .toList());
  }

  @Test
  void testListDataContractResults(TestNamespace ns) {
    final DataContract contract = createContract(ns, "list_results");
    // Added out of order, so newest-first is the server's ordering, not the insertion order.
    addExecutionResult(contract, 1_765_000_000_000L, ContractExecutionStatus.Success);
    addExecutionResult(contract, 1_765_000_000_003L, ContractExecutionStatus.Success);
    addExecutionResult(contract, 1_765_000_000_001L, ContractExecutionStatus.Success);
    addExecutionResult(contract, 1_765_000_000_002L, ContractExecutionStatus.Success);

    final ContractExecutionResultList newest =
        listExecutionResults(contract, 2, 1_765_000_000_001L, 1_765_000_000_003L);
    assertEquals(
        List.of(1_765_000_000_003L, 1_765_000_000_002L),
        newest.getData().stream().map(DataContractResult::getTimestamp).toList());
    assertEquals(
        "1765000000001",
        new String(
            Base64.getUrlDecoder().decode(newest.getPaging().getBefore()), StandardCharsets.UTF_8));
    assertEquals(
        "1765000000003",
        new String(
            Base64.getUrlDecoder().decode(newest.getPaging().getAfter()), StandardCharsets.UTF_8));

    assertEquals(
        List.of(1_765_000_000_003L, 1_765_000_000_002L, 1_765_000_000_001L),
        listExecutionResults(contract, 10_000, 1_765_000_000_001L, 1_765_000_000_003L)
            .getData()
            .stream()
            .map(DataContractResult::getTimestamp)
            .toList());

    assertEquals(
        List.of(1_765_000_000_003L, 1_765_000_000_002L, 1_765_000_000_001L, 1_765_000_000_000L),
        listExecutionResults(contract, 0, 1_765_000_000_000L, 1_765_000_000_003L).getData().stream()
            .map(DataContractResult::getTimestamp)
            .toList());
  }

  @Test
  void testGetContractResultUsesRequestedExecution(TestNamespace ns) {
    final DataContract contract = createContract(ns, "execution_identity");
    final long timestamp = System.currentTimeMillis();
    final DataContractResult earlier =
        addExecutionResult(contract, timestamp, ContractExecutionStatus.Failed);
    final DataContractResult latest =
        addExecutionResult(contract, timestamp + 1, ContractExecutionStatus.Success);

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

  /** The newest result is the latest whichever order the two results are added in. */
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "older result added first, 1765000000000, 1765000010000",
    "newer result added first, 1765000010000, 1765000000000"
  })
  void testLatestResultOnlyUpdatedForNewerResults(
      String order, long firstAdded, long secondAdded, TestNamespace ns) {
    DataContract contract = createContract(ns, "latest_result_test");
    addExecutionResult(contract, firstAdded, ContractExecutionStatus.Success);
    addExecutionResult(contract, secondAdded, ContractExecutionStatus.Success);

    assertEquals(
        1_765_000_010_000L,
        SdkClients.adminClient().dataContracts().getLatestResult(contract.getId()).getTimestamp());
    assertEquals(
        1_765_000_010_000L,
        SdkClients.adminClient()
            .dataContracts()
            .get(contract.getId().toString())
            .getLatestResult()
            .getTimestamp(),
        "the contract's latestResult");
  }

  private static class ContractExecutionResultList extends ResultList<DataContractResult> {}

  private DataContract createContract(TestNamespace ns, String name) {
    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.shortPrefix("t" + ns.uniqueShortId()))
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
