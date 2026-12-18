package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.network.HttpMethod;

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
          .withRule("{\"==\":[{\"length\":{\"var\":\"owners\"}},1]}")
          .withEnabled(true);

  private static ServerHandle server;

  @BeforeAll
  static void setup() {
    server = OssTestServer.defaultHandle();
  }

  @Test
  void allAssetsInAMultiPageDataProductGetContracts(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    // Create infrastructure: domain, data product, approved contract
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("multipage_domain"))
                    .withDescription("Domain for multi-page pagination test")
                    .withDomainType(DomainType.AGGREGATE));
    EntityReference domainRef = domain.getEntityReference();
    DataProduct dataProduct =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("multipage_product"))
                    .withDescription("Data product with > 100 assets spanning 2 search pages")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    EntityReference productRef = dataProduct.getEntityReference();
    SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("multipage_contract"))
                .withEntity(productRef)
                .withEntityStatus(EntityStatus.APPROVED)
                .withSemantics(List.of(HAS_ONE_OWNER)));

    // Create 120 tables sharing one schema and attach each to the data product.
    // Page size is 100, so 120 spans at least 2 search pages.
    String tag = ns.uniqueShortId();
    PostgresConnection conn =
        DatabaseServices.postgresConnection().hostPort("localhost:5432").username("test").build();
    DatabaseService service =
        DatabaseServices.builder()
            .name("svc_" + tag)
            .connection(conn)
            .description("multi-page")
            .create();
    Database database =
        Databases.create().name("db_" + tag).in(service.getFullyQualifiedName()).execute();
    DatabaseSchema schema =
        DatabaseSchemas.create().name("sch_" + tag).in(database.getFullyQualifiedName()).execute();
    List<UUID> assetIds = new ArrayList<>();
    String schemaFqn = schema.getFullyQualifiedName();
    for (int i = 0; i < 120; i++) {
      Table table =
          Tables.create()
              .name("tbl_" + tag + "_" + i)
              .inSchema(schemaFqn)
              .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.STRING)))
              .execute();
      // Attach the table to the domain + data product, same as assetOfDataProductWithContract does
      Table withProduct =
          SdkClients.adminClient().tables().get(table.getId().toString(), "domains,dataProducts");
      withProduct.setDomains(List.of(domainRef));
      withProduct.setDataProducts(List.of(productRef));
      SdkClients.adminClient().tables().update(table.getId().toString(), withProduct);
      assetIds.add(table.getId());
    }

    int totalAssets = assetIds.size();

    // Wait for ES to index all assets as part of the data product (search returns total)
    Awaitility.await("all " + totalAssets + " assets indexed against the data product via search")
        .atMost(Duration.ofMinutes(5))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              @SuppressWarnings("unchecked")
              org.openmetadata.schema.utils.ResultList<EntityReference> assets =
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.GET,
                          "/v1/dataProducts/" + dataProduct.getId() + "/assets?limit=1&offset=0",
                          null,
                          org.openmetadata.schema.utils.ResultList.class);
              assertNotNull(assets.getPaging(), "search returns paging");
              assertTrue(
                  assets.getPaging().getTotal() >= totalAssets,
                  "expected >= " + totalAssets + " assets, got " + assets.getPaging().getTotal());
            });

    // Run the app
    AppRunRecord run = runApp();
    assertEquals(AppRunRecord.Status.SUCCESS, run.getStatus(), "run should succeed");

    // Verify a table from the first page (index 0) and from the second page (index 110) both
    // have a materialized data contract. Before the fix, tables on the second page would be
    // skipped because the loop stopped after the first full page.
    UUID firstPageAssetId = assetIds.get(0);
    UUID secondPageAssetId = assetIds.get(110);
    for (UUID assetId : List.of(firstPageAssetId, secondPageAssetId)) {
      DataContract materialized =
          SdkClients.adminClient().dataContracts().getByEntityId(assetId, "table");
      assertNotNull(materialized, "asset " + assetId + " should have a materialized contract");
      assertNotEquals(
          Boolean.TRUE, materialized.getInherited(), "the app stores a contract for results");
    }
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

  @Test
  void aLaterRunLeavesAnUnchangedTablesResultAloneAndReRunsAChangedOne(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    schemaContract(ns, table, EntityStatus.APPROVED);
    runApp();
    DataContract stored = storedContractOf(table);
    String firstResult = latestResultIdOf(stored);

    runApp();
    assertEquals(firstResult, latestResultIdOf(stored), "nothing changed, so no new result");

    SdkClients.adminClient()
        .tables()
        .update(
            table.getId().toString(),
            SdkClients.adminClient()
                .tables()
                .get(table.getId().toString())
                .withDescription("Changed after the last run"));
    runApp();
    assertNotEquals(firstResult, latestResultIdOf(stored), "a changed table is re-checked");
  }

  @Test
  void deletingTheSchemaContractRemovesTheResultsContractsOfItsTables(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    DataContract parent = schemaContract(ns, table, EntityStatus.APPROVED);
    runApp();
    storedContractOf(table);

    SdkClients.adminClient()
        .dataContracts()
        .delete(parent.getId().toString(), Map.of("hardDelete", "true"));

    awaitNoContractOn(table);
  }

  @Test
  void movingTheSchemaContractOutOfApprovedRemovesTheResultsContractsOfItsTables(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    DataContract parent = schemaContract(ns, table, EntityStatus.APPROVED);
    runApp();
    storedContractOf(table);

    SdkClients.adminClient()
        .dataContracts()
        .update(
            parent.getId().toString(),
            SdkClients.adminClient()
                .dataContracts()
                .get(parent.getId().toString())
                .withEntityStatus(EntityStatus.DRAFT));

    awaitNoContractOn(table);
  }

  @Test
  void aResultsContractGivenRulesOfItsOwnIsKeptWhenTheSchemaContractGoes(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    DataContract parent = schemaContract(ns, table, EntityStatus.APPROVED);
    runApp();
    DataContract stored = storedContractOf(table);
    SdkClients.adminClient()
        .dataContracts()
        .update(
            stored.getId().toString(),
            SdkClients.adminClient()
                .dataContracts()
                .get(stored.getId().toString())
                .withSemantics(List.of(HAS_ONE_OWNER)));

    SdkClients.adminClient()
        .dataContracts()
        .delete(parent.getId().toString(), Map.of("hardDelete", "true"));
    runApp();

    assertEquals(stored.getId(), storedContractOf(table).getId());
  }

  @Test
  void aResultsContractGivenADescriptionIsKeptWhenTheSchemaContractGoes(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    DataContract parent = schemaContract(ns, table, EntityStatus.APPROVED);
    runApp();
    DataContract stored = storedContractOf(table);
    SdkClients.adminClient()
        .dataContracts()
        .update(
            stored.getId().toString(),
            SdkClients.adminClient()
                .dataContracts()
                .get(stored.getId().toString())
                .withDescription("Written by the table's owner"));

    SdkClients.adminClient()
        .dataContracts()
        .delete(parent.getId().toString(), Map.of("hardDelete", "true"));
    runApp();

    assertEquals(stored.getId(), storedContractOf(table).getId());
  }

  /**
   * Edits one user makes within a session are merged into one version; when they cancel out, the
   * table keeps its old updatedAt although a result was recorded in between. The run must still
   * see that the table no longer has an owner.
   */
  @Test
  void aTableEditedBackWithinOneSessionIsStillReChecked(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    schemaContract(ns, table, EntityStatus.APPROVED);
    EntityReference admin =
        SdkClients.adminClient().users().getByName("admin").getEntityReference();
    setOwners(table, List.of(admin));
    runApp();
    DataContract stored = storedContractOf(table);
    assertEquals(ContractExecutionStatus.Success, latestStatusOf(stored), "one owner passes");

    setOwners(table, List.of());
    runApp();

    assertEquals(
        ContractExecutionStatus.Failed,
        latestStatusOf(stored),
        "the owner was removed again, so the table no longer passes");
  }

  @Test
  void aTableWithAVeryLongNameGetsAContractForItsResults(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table sibling = ShortStackFactory.table(ns);
    schemaContract(ns, sibling, EntityStatus.APPROVED);
    Table longNamed =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName("long_%s".formatted("n".repeat(240)))
                    .withDatabaseSchema(sibling.getDatabaseSchema().getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));

    runApp();

    assertTrue(storedContractOf(longNamed).getName().length() <= 256, "fits the name column");
  }

  private static void setOwners(Table table, List<EntityReference> owners) {
    Table current = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    current.setOwners(owners);
    SdkClients.adminClient().tables().update(table.getId().toString(), current);
  }

  private static ContractExecutionStatus latestStatusOf(DataContract stored) {
    return SdkClients.adminClient()
        .dataContracts()
        .getLatestResult(stored.getId())
        .getContractExecutionStatus();
  }

  @Test
  void anAssetRemovedFromItsDataProductLosesItsResultsContractOnTheNextRun(TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table asset = assetOfDataProductWithContract(ns, EntityStatus.APPROVED);
    runApp();
    storedContractOf(asset);

    Table withoutProduct =
        SdkClients.adminClient().tables().get(asset.getId().toString(), "domains,dataProducts");
    withoutProduct.setDataProducts(List.of());
    SdkClients.adminClient().tables().update(asset.getId().toString(), withoutProduct);
    runApp();

    awaitNoContractOn(asset);
  }

  /** The contract stored on {@code table} to hold its results; fails if there is none. */
  private static DataContract storedContractOf(Table table) {
    DataContract contract =
        SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table");
    assertNotEquals(Boolean.TRUE, contract.getInherited(), "the run stores a contract for results");
    return contract;
  }

  private static String latestResultIdOf(DataContract stored) {
    return SdkClients.adminClient()
        .dataContracts()
        .getLatestResult(stored.getId())
        .getId()
        .toString();
  }

  private static void awaitNoContractOn(Table table) {
    Awaitility.await("no contract left on " + table.getName())
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              OpenMetadataException missing =
                  assertThrows(
                      OpenMetadataException.class,
                      () ->
                          SdkClients.adminClient()
                              .dataContracts()
                              .getByEntityId(table.getId(), "table"));
              assertEquals(404, missing.getStatusCode());
            });
  }

  /** An approved contract on the table's schema that requires one owner; the table has none. */
  private static DataContract schemaContract(TestNamespace ns, Table table, EntityStatus status) {
    return SdkClients.adminClient()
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
