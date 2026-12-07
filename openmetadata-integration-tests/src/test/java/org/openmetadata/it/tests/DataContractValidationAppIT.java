package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.search.ReindexHelpers;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;

/**
 * The nightly data contract validation app validates every contract, including the ones it
 * materializes for assets that inherit a Data Product contract. It runs over every contract on the
 * server, so it runs isolated from other tests.
 */
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class DataContractValidationAppIT {
  private static final String APP = "DataContractValidationApplication";
  private static final Duration RUN_TIMEOUT = Duration.ofMinutes(5);
  private static final SemanticsRule HAS_ONE_OWNER =
      new SemanticsRule()
          .withName("Has one owner")
          .withDescription("The asset has exactly one owner")
          .withRule("{\"==\":[{\"size\":{\"var\":\"owners\"}},1]}")
          .withEnabled(true);

  private static ServerHandle server;

  @BeforeAll
  static void setup() {
    server = OssTestServer.defaultHandle();
  }

  /** The app stores no configuration, so a trigger payload has nothing to be merged into. */
  @Test
  void aTriggerWithAConfigurationPayloadRunsTheApp() {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    awaitNoRunInProgress();
    long triggeredAt = System.currentTimeMillis();
    // Only a run still holding the app's lock is retried; any other failure fails the test.
    Awaitility.await(APP + " trigger with a payload to be accepted")
        .atMost(RUN_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreException(ConflictException.class)
        .until(
            () -> {
              ReindexHelpers.triggerAppWithConfig(server, APP, Map.of());
              return true;
            });

    AppRunRecord run = awaitRunTriggeredAfter(triggeredAt);

    assertEquals(AppRunRecord.Status.SUCCESS, run.getStatus(), "run should succeed");
  }

  @Test
  void assetsDoNotGetAContractFromADataProductContractThatIsNotApproved(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table asset = assetOfDataProductWithContract(ns, EntityStatus.DRAFT);

    runApp();

    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().dataContracts().getByEntityId(asset.getId(), "table"));
    assertEquals(404, missing.getStatusCode());
  }

  @Test
  void assetsInheritTheApprovedStatusOfTheDataProductContract(TestNamespace ns) {
    Table asset = assetOfDataProductWithContract(ns, EntityStatus.APPROVED);

    DataContract inherited =
        SdkClients.adminClient().dataContracts().getByEntityId(asset.getId(), "table");

    assertTrue(inherited.getInherited());
    assertEquals(EntityStatus.APPROVED, inherited.getEntityStatus());
  }

  @Test
  void laterRunsStillApplyTheInheritedRules(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table asset = assetOfDataProductWithContract(ns, EntityStatus.APPROVED);

    runApp();
    runApp();

    DataContract materialized =
        SdkClients.adminClient().dataContracts().getByEntityId(asset.getId(), "table");
    assertNotEquals(
        Boolean.TRUE, materialized.getInherited(), "the app stores a contract for the results");
    assertEquals(
        ContractExecutionStatus.Failed,
        SdkClients.adminClient()
            .dataContracts()
            .getLatestResult(materialized.getId())
            .getContractExecutionStatus(),
        "The second run must still check the Data Product's rule the asset breaks");
    assertEquals(
        EntityStatus.APPROVED,
        materialized.getEntityStatus(),
        "The empty contract the app stores must not hide the Data Product contract's status");
  }

  @Test
  void successRunStatsIncludeTheDataProductPhaseTwoMaterialization(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");

    assetOfDataProductWithContract(ns, EntityStatus.APPROVED);
    int existingContracts = SdkClients.adminClient().dataContracts().list().getTotal();

    AppRunRecord run = runApp();
    assertEquals(AppRunRecord.Status.SUCCESS, run.getStatus(), "run should succeed");

    Stats stats = run.getSuccessContext().getStats();
    assertNotNull(stats, "success context must carry stats");
    StepStats jobStats = stats.getJobStats();
    assertNotNull(jobStats, "stats must carry job stats");
    int processed = jobStats.getSuccessRecords() + jobStats.getFailedRecords();

    assertTrue(
        processed >= existingContracts + 1,
        "SUCCESS stats must include the Phase 2 materialization of the inherited contract (Phase 1"
            + " validates "
            + existingContracts
            + " contracts, so processed must be >= "
            + (existingContracts + 1)
            + ", got "
            + processed
            + ")");
  }

  @Test
  void tablesInheritingASchemaContractAreValidatedIntoOneStoredContract(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    schemaContract(ns, table, EntityStatus.APPROVED);

    assertEquals(AppRunRecord.Status.SUCCESS, runApp().getStatus());
    DataContract first =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    assertEquals(AppRunRecord.Status.SUCCESS, runApp().getStatus());
    DataContract second =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");

    assertNotEquals(Boolean.TRUE, first.getInherited(), "the run stores a contract for results");
    assertEquals(first.getId(), second.getId(), "a later run reuses the stored contract");
    assertEquals(
        ContractExecutionStatus.Failed,
        SdkClients.adminClient()
            .dataContracts()
            .getLatestResult(second.getId())
            .getContractExecutionStatus(),
        "the table breaks the schema contract's rule");
  }

  @Test
  void aTableInADataProductIsValidatedAgainstTheProductContractNotItsSchemas(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table asset = assetOfDataProductWithContract(ns, EntityStatus.APPROVED);
    schemaContract(ns, asset, EntityStatus.APPROVED);

    assertEquals(AppRunRecord.Status.SUCCESS, runApp().getStatus());

    DataContract stored =
        SdkClients.adminClient().dataContracts().getByEntityId(asset.getId(), "table");
    assertTrue(
        stored.getName().startsWith(ns.prefix("product_contract")),
        "the Data Product contract takes precedence, got " + stored.getName());
  }

  @Test
  void aTableWithItsOwnContractKeepsItUnderAnApprovedSchemaContract(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    schemaContract(ns, table, EntityStatus.APPROVED);
    DataContract own =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("table_contract"))
                    .withEntity(table.getEntityReference())
                    .withSemantics(List.of(HAS_ONE_OWNER)));

    assertEquals(AppRunRecord.Status.SUCCESS, runApp().getStatus());

    assertEquals(
        own.getId(),
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table").getId());
  }

  @Test
  void anApprovedContractOnASchemaWithNoTablesDoesNotFailTheRun(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    schemaContract(ns, table, EntityStatus.APPROVED);
    SdkClients.adminClient()
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertEquals(AppRunRecord.Status.SUCCESS, runApp().getStatus());
  }

  /** An approved contract on the table's schema that requires one owner; the table has none. */
  private static void schemaContract(TestNamespace ns, Table table, EntityStatus status) {
    SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("schema_contract"))
                .withEntity(table.getDatabaseSchema())
                .withEntityStatus(status)
                .withSemantics(List.of(HAS_ONE_OWNER)));
  }

  /** A table in a Data Product whose contract requires one owner; the table has none. */
  private static Table assetOfDataProductWithContract(TestNamespace ns, EntityStatus status) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("contract_app_domain"))
                    .withDescription("Domain for nightly contract validation tests")
                    .withDomainType(DomainType.AGGREGATE));
    DataProduct dataProduct =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("contract_app_product"))
                    .withDescription("Data product whose contract its assets inherit")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("product_contract"))
                .withEntity(dataProduct.getEntityReference())
                .withEntityStatus(status)
                .withSemantics(List.of(HAS_ONE_OWNER)));
    Table table = ShortStackFactory.table(ns);
    Table withProduct =
        SdkClients.adminClient().tables().get(table.getId().toString(), "domains,dataProducts");
    withProduct.setDomains(List.of(domain.getEntityReference()));
    withProduct.setDataProducts(List.of(dataProduct.getEntityReference()));
    return SdkClients.adminClient().tables().update(table.getId().toString(), withProduct);
  }

  private static AppRunRecord runApp() {
    awaitNoRunInProgress();
    long triggeredAt = System.currentTimeMillis();
    Awaitility.await(APP + " trigger to be accepted")
        .atMost(RUN_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              ReindexHelpers.triggerApp(server, APP);
              return true;
            });
    return awaitRunTriggeredAfter(triggeredAt);
  }

  private static void awaitNoRunInProgress() {
    Awaitility.await("previous " + APP + " run to finish")
        .atMost(RUN_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () ->
                ReindexHelpers.latestRunStatus(server, APP) == null
                    || ReindexHelpers.latestRunIsTerminal(server, APP));
  }

  private static AppRunRecord awaitRunTriggeredAfter(long triggeredAt) {
    Awaitility.await(APP + " run to finish")
        .atMost(RUN_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> ReindexHelpers.freshRunIsTerminal(server, APP, triggeredAt));
    return ReindexHelpers.fetchLatestRun(server, APP);
  }
}
