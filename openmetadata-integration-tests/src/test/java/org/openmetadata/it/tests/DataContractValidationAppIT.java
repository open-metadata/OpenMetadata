package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.search.ReindexHelpers;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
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
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The nightly data contract validation app validates every contract, including the ones it
 * materializes for assets that inherit a Data Product contract. It runs over every contract on the
 * server, so it runs isolated from other tests.
 */
@Execution(ExecutionMode.SAME_THREAD)
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class DataContractValidationAppIT {
  private static final String APP = "DataContractValidationApplication";
  private static final String RESULT_WINDOW_SETTING = "index.max_result_window";
  private static final int RESULT_WINDOW = 100;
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
  void materializesContractsPastTheSearchResultWindow(final TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    assumeFalse(server.isExternal(), "Changing the result window requires direct engine access");
    final ProductAssets fixture = paginationFixture(ns);
    awaitIndexedAssets(fixture.product(), fixture.assetIds().size());

    final SearchClient search = new SearchClient(server);
    final String tableIndex = Entity.getSearchRepository().getIndexOrAliasName(Entity.TABLE);
    final String settingsPath = "/" + tableIndex + "/_settings";
    final JsonNode originalSettings = search.get(settingsPath + "?flat_settings=true");
    final JsonNode originalWindow =
        originalSettings.elements().next().path("settings").path(RESULT_WINDOW_SETTING);
    try {
      // A low window exercises the same offset rejection as the default 10,000-hit limit.
      search.put(settingsPath, "{\"%s\":%d}".formatted(RESULT_WINDOW_SETTING, RESULT_WINDOW));
      final AppRunRecord run = runApp();
      assertEquals(AppRunRecord.Status.SUCCESS, run.getStatus());
      fixture.assetIds().forEach(DataContractValidationAppIT::assertMaterializedContract);
    } finally {
      final String originalValue =
          originalWindow.isMissingNode() ? "null" : originalWindow.asText();
      search.put(settingsPath, "{\"%s\":%s}".formatted(RESULT_WINDOW_SETTING, originalValue));
    }
  }

  private record ProductAssets(DataProduct product, List<UUID> assetIds) {}

  private static ProductAssets paginationFixture(final TestNamespace ns) {
    final DatabaseSchema schema = paginationSchema(ns);
    final Domain domain = paginationDomain(ns);
    final DataProduct product;
    try {
      product = approvedPaginationProduct(ns, domain);
    } finally {
      // Namespace cleanup deletes roots in registration order. Delete assets before their product
      // or domain.
      ns.trackRoot(Entity.DOMAIN, domain);
    }
    return new ProductAssets(product, createPaginationAssets(schema, domain, product));
  }

  private static Domain paginationDomain(final TestNamespace ns) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix("multipage_domain"))
                .withDescription("Domain for Data Product pagination")
                .withDomainType(DomainType.AGGREGATE));
  }

  private static DataProduct approvedPaginationProduct(
      final TestNamespace ns, final Domain domain) {
    final DataProduct dataProduct =
        ns.trackRoot(
            Entity.DATA_PRODUCT,
            SdkClients.adminClient()
                .dataProducts()
                .create(
                    new CreateDataProduct()
                        .withName(ns.prefix("multipage_product"))
                        .withDescription("Data Product with multiple asset pages")
                        .withDomains(List.of(domain.getFullyQualifiedName()))));
    SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("multipage_contract"))
                .withEntity(dataProduct.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED)
                .withSemantics(List.of(HAS_ONE_OWNER)));
    return dataProduct;
  }

  private static List<UUID> createPaginationAssets(
      final DatabaseSchema schema, final Domain domain, final DataProduct dataProduct) {
    final String schemaFqn = schema.getFullyQualifiedName();
    final List<UUID> assetIds = new ArrayList<>();
    for (int i = 0; i <= RESULT_WINDOW; i++) {
      final Table table =
          SdkClients.adminClient()
              .tables()
              .create(
                  new CreateTable()
                      .withName("asset_" + i)
                      .withDatabaseSchema(schemaFqn)
                      .withDomains(List.of(domain.getFullyQualifiedName()))
                      .withDataProducts(List.of(dataProduct.getFullyQualifiedName()))
                      .withColumns(
                          List.of(
                              new Column().withName("id").withDataType(ColumnDataType.STRING))));
      assetIds.add(table.getId());
    }
    return List.copyOf(assetIds);
  }

  private static DatabaseSchema paginationSchema(final TestNamespace ns) {
    final String tag = ns.uniqueShortId();
    final PostgresConnection connection =
        DatabaseServices.postgresConnection().hostPort("localhost:5432").username("test").build();
    final DatabaseService service =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            DatabaseServices.builder()
                .name("svc_" + tag)
                .connection(connection)
                .description("Data Product pagination")
                .create());
    final Database database =
        Databases.create().name("db").in(service.getFullyQualifiedName()).execute();
    return DatabaseSchemas.create().name("schema").in(database.getFullyQualifiedName()).execute();
  }

  private static void awaitIndexedAssets(final DataProduct dataProduct, final int totalAssets) {
    Awaitility.await("Data Product assets indexed")
        .atMost(RUN_TIMEOUT)
        .untilAsserted(
            () -> {
              final ResultList<?> assets =
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.GET,
                          "/v1/dataProducts/" + dataProduct.getId() + "/assets?limit=1&offset=0",
                          null,
                          ResultList.class);
              assertEquals(totalAssets, assets.getPaging().getTotal());
            });
  }

  private static void assertMaterializedContract(final UUID assetId) {
    final DataContract materialized =
        SdkClients.adminClient().dataContracts().getByEntityId(assetId, Entity.TABLE);
    assertNotNull(materialized, "Expected a stored results contract for asset " + assetId);
    assertNotEquals(
        Boolean.TRUE, materialized.getInherited(), "Expected a stored results contract");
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

  /** What a user can set on a results contract that keeps it when its schema contract goes. */
  enum UserSetField {
    DESCRIPTION {
      @Override
      DataContract applyTo(DataContract contract, TestNamespace ns) {
        return contract.withDescription("Written by the table's owner");
      }
    },
    // Reviewers are a relationship, not part of the stored JSON, so the cleanup reads them apart.
    REVIEWERS {
      @Override
      DataContract applyTo(DataContract contract, TestNamespace ns) {
        return contract.withReviewers(
            List.of(UserTestFactory.createUser(ns, "reviewer").getEntityReference()));
      }
    };

    abstract DataContract applyTo(DataContract contract, TestNamespace ns);
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(UserSetField.class)
  void aResultsContractGivenSomethingByAUserIsKeptWhenTheSchemaContractGoes(
      UserSetField field, TestNamespace ns) {
    assumeFalse(TestSuiteBootstrap.isK8sEnabled(), "App trigger needs the embedded scheduler");
    Table table = ShortStackFactory.table(ns);
    DataContract parent = schemaContract(ns, table, EntityStatus.APPROVED);
    runApp();
    DataContract stored = storedContractOf(table);
    SdkClients.adminClient()
        .dataContracts()
        .update(
            stored.getId().toString(),
            field.applyTo(
                SdkClients.adminClient().dataContracts().get(stored.getId().toString()), ns));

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
