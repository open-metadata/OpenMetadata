package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.awaitility.Awaitility;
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
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityReference;

/** The data contract search document: what owner and result writes leave in it. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataContractSearchIndexIT {

  private static final String CONTRACT_INDEX = "data_contract_search_index";
  private static final Duration INDEXED_WITHIN = Duration.ofSeconds(120);
  private static final Duration INDEX_POLL = Duration.ofMillis(250);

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
  void patchOwners_reindexesContract(TestNamespace ns) throws Exception {
    DataContract contract = createContract(ns);
    String ownerName = ("dc_owner_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    User owner =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(ownerName)
                    .withEmail(ownerName + "@test.openmetadata.org"));
    EntityReference ownerRef = owner.getEntityReference();

    contract.setOwners(List.of(ownerRef));
    SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    Awaitility.await("search document of contract " + contract.getId() + " holds its new owner")
        .pollDelay(Duration.ZERO)
        .pollInterval(INDEX_POLL)
        .atMost(INDEXED_WITHIN)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(
                    searchDocumentOf(contract).contains(ownerRef.getId().toString()),
                    "owner id indexed"));
  }

  @Test
  void addResult_keepsOwnersInSearchDoc(TestNamespace ns) throws Exception {
    DataContract contract = createContract(ns);
    String ownerName = ("dc_result_owner_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    User owner =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(ownerName)
                    .withEmail(ownerName + "@test.openmetadata.org"));
    String ownerId = owner.getId().toString();
    contract.setOwners(List.of(owner.getEntityReference()));
    SdkClients.adminClient().dataContracts().update(contract.getId().toString(), contract);

    String marker = "keep-owners-" + ns.uniqueShortId();
    SdkClients.adminClient()
        .dataContracts()
        .addResult(
            contract.getId(),
            new DataContractResult()
                .withDataContractFQN(contract.getFullyQualifiedName())
                .withTimestamp(System.currentTimeMillis())
                .withContractExecutionStatus(ContractExecutionStatus.Failed)
                .withResult(marker)
                .withExecutionTime(1L));

    Awaitility.await("search document of contract " + contract.getId() + " holds its new result")
        .pollDelay(Duration.ZERO)
        .pollInterval(INDEX_POLL)
        .atMost(INDEXED_WITHIN)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertTrue(
                    searchDocumentOf(contract).contains(marker), "result " + marker + " indexed"));
    assertTrue(
        searchDocumentOf(contract).contains(ownerId),
        "recording a result must not drop owners from the search doc");
  }

  private static String searchDocumentOf(DataContract contract) {
    return SdkClients.adminClient()
        .search()
        .query("id:" + contract.getId())
        .index(CONTRACT_INDEX)
        .size(1)
        .execute();
  }

  private DataContract createContract(TestNamespace ns) {
    return SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("datacontract"))
                .withEntity(
                    SdkClients.adminClient()
                        .tables()
                        .create(
                            new CreateTable()
                                .withName(ns.prefix("table_" + ns.uniqueShortId()))
                                .withDatabaseSchema(schema.getFullyQualifiedName())
                                .withColumns(
                                    List.of(
                                        new Column()
                                            .withName("id")
                                            .withDataType(ColumnDataType.BIGINT))))
                        .getEntityReference())
                .withDescription("Data contract for integration test"));
  }
}
