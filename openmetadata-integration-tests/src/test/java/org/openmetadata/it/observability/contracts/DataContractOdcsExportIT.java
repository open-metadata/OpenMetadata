package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSDataContract;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSQualityRule;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/** ODCS export: the export routes, governance labels from the governed asset, and round trips. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class DataContractOdcsExportIT {

  private TestNamespace classNs;
  private DatabaseSchema schema;

  @BeforeAll
  void createSharedSchema() {
    classNs = new TestNamespace(getClass().getSimpleName());
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(classNs);
    schema = DatabaseSchemaTestFactory.createSimple(classNs, service);
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  /**
   * A stored scalar column that also has children exports as a scalar, and the stored schema keeps
   * the children. The export shape in every version is covered by
   * ODCSVersionedExportTest#scalarColumnsWithChildrenRetainTheirDeclaredType.
   */
  @Test
  void testODCSExportScalarColumnWithChildren(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = table(ns);
    Column scalar =
        new Column()
            .withName("name")
            .withDataType(ColumnDataType.VARCHAR)
            .withDataLength(255)
            .withChildren(List.of(new Column().withName("child").withDataType(ColumnDataType.INT)));
    DataContract contract =
        client
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("odcs_scalar_children"))
                    .withEntity(table.getEntityReference())
                    .withSchema(List.of(scalar)));

    JsonNode property =
        JsonUtils.readTree(
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET, "/v1/dataContracts/" + contract.getId() + "/odcs", null))
            .at("/schema/0/properties/0");

    assertEquals("name", property.path("name").asText());
    assertEquals("string", property.path("logicalType").asText());
    assertEquals("VARCHAR", property.path("physicalType").asText());
    assertFalse(property.has("properties"), property::toString);
    DataContract stored = client.dataContracts().get(contract.getId().toString(), "schema");
    assertEquals(ColumnDataType.VARCHAR, stored.getSchema().getFirst().getDataType());
    assertEquals("child", stored.getSchema().getFirst().getChildren().getFirst().getName());
  }

  @Test
  void testImportedContractExportsAcrossVersionsWithRenamedTargetAndDescriptions(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = table(ns);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: active
        schema:
          - name: customers
            logicalType: object
            description: Imported customer dataset description
            properties:
              - name: id
                logicalType: integer
                physicalType: BIGINT
                quality:
                  - type: library
                    name: id_not_null
                    metric: nullValues
                    mustBe: 0
            quality:
              - type: library
                name: customers_table_not_empty
                metric: rowCount
                mustBeGreaterOrEqualTo: 1
                customProperties:
                  - property: testCaseLabel
                    value: retained source metadata
        """
            .formatted(UUID.randomUUID(), ns.prefix("imported_export"));
    DataContract imported =
        client
            .dataContracts()
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table", "merge", false);
    JsonNode preserved = imported.getOdcsPreservedFields().deepCopy();

    JsonNode current = exportOdcs(imported, "v3.1.0");
    JsonNode legacy = exportOdcs(imported, "v2.2.1");

    assertEquals("v3.1.0", current.path("apiVersion").asText());
    assertEquals(table.getName(), current.at("/schema/0/name").asText());
    assertEquals(1, current.at("/schema/0/properties").size());
    assertEquals(1, current.at("/schema/0/properties/0/quality").size());
    assertEquals("rowCount", current.at("/schema/0/quality/0/metric").asText());
    assertEquals(
        "retained source metadata",
        current.at("/schema/0/quality/0/customProperties/0/value").asText());
    assertEquals(
        "Imported customer dataset description", current.at("/schema/0/description").asText());
    assertEquals("v2.2.1", legacy.path("apiVersion").asText());
    assertEquals(table.getName(), legacy.at("/dataset/0/table").asText());
    assertEquals(1, legacy.at("/dataset/0/columns").size());
    assertEquals(2, legacy.at("/dataset/0/quality").size());
    assertEquals(
        "Imported customer dataset description", legacy.at("/dataset/0/description/0").asText());
    assertTrue(legacy.toString().contains("retained source metadata"), legacy::toString);
    assertEquals(
        preserved,
        client.dataContracts().get(imported.getId().toString()).getOdcsPreservedFields());
  }

  @Test
  void testRepairedSqlAssertionsAndDottedColumnsSurviveStoredVersionedExports(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table =
        table(
            ns, List.of(new Column().withName("customer.id").withDataType(ColumnDataType.STRING)));
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: active
        schema:
          - name: %s
            logicalType: object
            quality:
              - type: sql
                name: sql_response
                query: SELECT 'OK'
                mustBe: OK
              - type: sql
                name: precise_response
                query: SELECT ratio
                mustBe: 0.12345678901234567890123456789
            properties:
              - name: customer.id
                logicalType: string
                quality:
                  - type: library
                    name: required_id
                    metric: nullValues
                    mustBe: 0
        """
            .formatted(UUID.randomUUID(), ns.prefix("repaired_sql"), table.getName());
    DataContract imported =
        client.dataContracts().importFromODCSYaml(yaml, table.getId(), "table", false);

    JsonNode exported =
        new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .readTree(
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/dataContracts/" + imported.getId() + "/odcs?odcsVersion=v3.1.0",
                        null));

    assertEquals("OK", exported.at("/schema/0/quality/0/mustBe").asText());
    assertEquals(
        "0.12345678901234567890123456789",
        exported.at("/schema/0/quality/1/mustBe").decimalValue().toPlainString());
    assertEquals("customer.id", exported.at("/schema/0/properties/0/name").asText());
    assertEquals("required_id", exported.at("/schema/0/properties/0/quality/0/name").asText());
  }

  /** Document fields OpenMetadata does not model come back unchanged from every export route. */
  @Test
  void testGenericODCSMetadataSurvivesImportAndEveryExportRoute(TestNamespace ns) throws Exception {
    Table table = table(ns);
    String yaml = genericOdcsYaml(ns, table);
    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yaml, table.getId(), "table", false);

    YAMLMapper mapper = new YAMLMapper();
    JsonNode original = mapper.readTree(yaml);
    String yamlById = SdkClients.adminClient().dataContracts().exportToODCSYaml(imported.getId());
    JsonNode byId = mapper.readTree(yamlById);
    JsonNode precise =
        new YAMLMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .readTree(yamlById);
    assertEquals(
        "1234567890.1234567890123456789",
        precise.at("/customProperties/1/value/preciseAmount").decimalValue().toPlainString());
    JsonNode byName =
        mapper.readTree(
            SdkClients.adminClient()
                .dataContracts()
                .exportToODCSYamlByFqn(imported.getFullyQualifiedName()));
    assertEquals(original.get("customProperties"), byId.get("customProperties"));
    assertEquals(
        original.at("/schema/0/properties/0/customProperties"),
        byId.at("/schema/0/properties/0/customProperties"));
    assertEquals(byId, byName);
    ODCSDataContract jsonById =
        SdkClients.adminClient().dataContracts().exportToODCS(imported.getId());
    ODCSDataContract jsonByName =
        SdkClients.adminClient()
            .dataContracts()
            .exportToODCSByFqn(imported.getFullyQualifiedName());
    assertEquals(jsonById.getAdditionalProperties(), jsonByName.getAdditionalProperties());
    assertEquals(
        original.at("/schema/0/properties/0/customProperties"),
        mapper.valueToTree(jsonById).at("/schema/0/properties/0/customProperties"));
  }

  /** A PUT that sends empty odcsPreservedFields clears them from later exports. */
  @Test
  void testPutWithEmptyPreservedFieldsClearsThemFromTheExport(TestNamespace ns) throws Exception {
    Table table = table(ns);
    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(genericOdcsYaml(ns, table), table.getId(), "table", false);
    assertNotNull(imported.getOdcsPreservedFields(), "the import stored no preserved fields");
    YAMLMapper mapper = new YAMLMapper();
    CreateDataContract clear =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withSchema(imported.getSchema())
            .withOdcsPreservedFields(mapper.createObjectNode());
    DataContract cleared = SdkClients.adminClient().dataContracts().createOrUpdate(clear);
    JsonNode exported =
        mapper.readTree(SdkClients.adminClient().dataContracts().exportToODCSYaml(cleared.getId()));
    assertFalse(exported.has("customProperties"), exported::toString);
  }

  /** The ODCS export answers 400 to a version it does not publish. */
  @Test
  void testOdcsExportRejectsAnUnknownVersion(TestNamespace ns) {
    DataContract contract = ownContract(ns, table(ns), "unknown_version");

    OpenMetadataException error =
        assertThrows(OpenMetadataException.class, () -> exportOdcs(contract, "v99.0.0"));

    assertEquals(400, error.getStatusCode(), error::getMessage);
  }

  private static String genericOdcsYaml(TestNamespace ns, Table table) {
    return """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: '1.0.0'
        status: active
        customProperties:
          - property: enabled
            value: false
          - property: externalSection
            value:
              nested: [1, null, false, {unknown: preserved}]
              preciseAmount: 1234567890.1234567890123456789
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: email
                logicalType: string
                physicalType: VARCHAR
                primaryKeyPosition: 2
                customProperties:
                  - property: externalSettings
                    value: {settings: [true, 1.25]}
        """
        .formatted(UUID.randomUUID(), ns.prefix("generic_odcs"), table.getName());
  }

  @Test
  void testIncompatibleStoredRuleBlocksAllExportRoutesWithoutLosingIt(TestNamespace ns) {
    Table table = table(ns);
    // Unknown imported fields travel in a source-metadata annotation and never block export
    // (ADR:2026-11-09-odcs-imports-validate-declared-published-profiles); a native rule v3.1.0
    // cannot express, on a contract with no import metadata, blocks export. Every route shares
    // DataContractResource#toODCS, so one route is enough.
    OpenMetadataClient client = SdkClients.adminClient();
    DataContract contract =
        client
            .dataContracts()
            .createOrUpdate(
                new CreateDataContract()
                    .withName(ns.prefix("incompatible_odcs"))
                    .withEntity(table.getEntityReference())
                    .withOdcsQualityRules(
                        List.of(
                            new ODCSQualityRule()
                                .withName("legacy_rule")
                                .withType(ODCSQualityRule.Type.LIBRARY)
                                .withMetric(ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES)
                                .withMustBe(1.0))));
    OpenMetadataException error =
        assertThrows(OpenMetadataException.class, () -> exportOdcs(contract));

    assertEquals(400, error.getStatusCode());
    assertTrue(error.getMessage().contains("Cannot export ODCS"), error.getMessage());
    assertTrue(error.getMessage().contains("metric"), error.getMessage());
    DataContract stored = client.dataContracts().get(contract.getId().toString());
    assertEquals(
        ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES,
        stored.getOdcsQualityRules().getFirst().getMetric());
  }

  @Test
  void testExportODCSForNonExistentContract(TestNamespace ns) {
    UUID nonExistentId = UUID.randomUUID();

    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> SdkClients.adminClient().dataContracts().exportToODCS(nonExistentId))
            .getStatusCode());
  }

  @Test
  void testExportODCSYamlByFqn(TestNamespace ns) throws Exception {
    Table table = table(ns);

    List<Column> schema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary key"));

    CreateDataContract request =
        new CreateDataContract()
            .withName(ns.prefix("yaml_fqn_export"))
            .withEntity(table.getEntityReference())
            .withDescription("YAML export by FQN test")
            .withSchema(schema);

    DataContract contract = SdkClients.adminClient().dataContracts().create(request);

    String yamlContent =
        SdkClients.adminClient()
            .dataContracts()
            .exportToODCSYamlByFqn(contract.getFullyQualifiedName());

    JsonNode document = new YAMLMapper().readTree(yamlContent);
    assertEquals("v3.1.0", document.path("apiVersion").asText());
    assertEquals("DataContract", document.path("kind").asText());
    assertEquals(contract.getName(), document.path("name").asText());
  }

  @Test
  void testODCSExportIncludesTheContractsOwnTestCasesOnce(TestNamespace ns) {
    Table table = table(ns);
    TestCase ownTest =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("own_row_count"))
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("odcs_export_native"))
                    .withEntity(table.getEntityReference())
                    .withQualityExpectations(List.of(ownTest.getEntityReference())));
    contract =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                """
                apiVersion: v3.1.0
                kind: DataContract
                id: %s
                name: %s
                version: "1.0.0"
                status: active
                schema:
                  - name: %s
                    logicalType: object
                    quality:
                      - name: Row count range
                        metric: rowCount
                        mustBeBetween: [1, 1000]
                """
                    .formatted(UUID.randomUUID(), contract.getName(), table.getName()),
                table.getId(),
                "table",
                "merge");

    String exported = SdkClients.adminClient().dataContracts().exportToODCSYaml(contract.getId());
    DataContract reimported =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(exported, table.getId(), "table", "merge");

    assertTrue(exported.contains(ownTest.getName()), "The contract's own test case is exported");
    assertEquals(
        2, contract.getQualityExpectations().size(), "the own test case and the imported rule");
    assertEquals(
        contract.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        reimported.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        "Re-importing the export must not create duplicate test cases");
  }

  /**
   * The export stays the stored contract, so importing it back never pins what the table inherits:
   * the table keeps no SLA of its own and still inherits the data product's. Inheritance itself is
   * covered by DataContractInheritanceIT.
   */
  @Test
  void testODCSExportRoundTripKeepsInheritance(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    GovernedTable governed = governedTable(ns, "round_trip");
    Table table = governed.table();
    DataContract own = ownContract(ns, table, "round_trip");

    importOdcs(table.getEntityReference(), exportOdcs(own));
    assertNull(client.dataContracts().get(own.getId().toString()).getSla());

    DataContract effective = client.dataContracts().getByEntityId(table.getId(), "table");
    assertEquals(24, effective.getSla().getRefreshFrequency().getInterval());
    assertEquals(Boolean.TRUE, effective.getSla().getInherited());
  }

  @Test
  void testODCSExportOfADataProductContractNamesTheDataProduct(TestNamespace ns) {
    GovernedTable governed = governedTable(ns, "product");

    JsonNode exported = exportOdcs(governed.productContract());

    assertEquals(governed.product().getName(), exported.path("dataProduct").asText());
    assertEquals(governed.domain().getName(), exported.path("domain").asText());
  }

  /** The export routes, each with its own version and fields parameters. */
  enum ExportRoute {
    JSON_BY_ID("/%1$s/odcs"),
    YAML_BY_ID("/%1$s/odcs/yaml"),
    JSON_BY_FQN("/name/%2$s/odcs"),
    YAML_BY_FQN("/name/%2$s/odcs/yaml");

    private final String path;

    ExportRoute(String path) {
      this.path = path;
    }

    /** JSON is YAML too, so one mapper reads the document of every route. */
    JsonNode export(DataContract contract, String query) throws JsonProcessingException {
      String fqn =
          URLEncoder.encode(contract.getFullyQualifiedName(), StandardCharsets.UTF_8)
              .replace("+", "%20");
      return new YAMLMapper()
          .readTree(
              SdkClients.adminClient()
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      "/v1/dataContracts" + path.formatted(contract.getId(), fqn) + query,
                      null));
    }
  }

  /**
   * Every export route writes the requested version, not the default one, and a fields parameter
   * adds to what it loads and never narrows it: the owners, which only load when asked for, still
   * come out. What each version contains is covered by ODCSVersionedExportTest.
   */
  @ParameterizedTest(name = "{0}")
  @EnumSource(ExportRoute.class)
  void testODCSExportHonoursTheVersionAndFieldsParameters(ExportRoute route, TestNamespace ns)
      throws JsonProcessingException {
    User owner = UserTestFactory.createUser(ns, "odcs_fields_owner");
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("odcs_fields"))
                    .withEntity(table(ns).getEntityReference())
                    .withOwners(List.of(owner.getEntityReference()))
                    .withSla(hourlyRefresh(12)));

    JsonNode exported = route.export(contract, "?odcsVersion=v3.0.2&fields=schema");

    assertEquals("v3.0.2", exported.path("apiVersion").asText());
    assertTrue(exported.toString().contains(owner.getName()), exported::toString);
    assertEquals(route.export(contract, "?odcsVersion=v3.0.2"), exported);
  }

  /** Other asset types export too; a container in no data product or domain has neither label. */
  @Test
  void testODCSExportOfAContainerContract(TestNamespace ns) {
    StorageService service = StorageServiceTestFactory.createS3(ns);
    Container container =
        SdkClients.adminClient()
            .containers()
            .create(
                new CreateContainer()
                    .withName(ns.prefix("odcs_container"))
                    .withService(service.getFullyQualifiedName()));
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("odcs_container_contract"))
                    .withEntity(container.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED)
                    .withSla(hourlyRefresh(12)));

    JsonNode exported = exportOdcs(contract);

    assertEquals(12, exported.at("/slaProperties/0/value").asInt());
    assertFalse(exported.has("domain"), exported::toString);
    assertFalse(exported.has("dataProduct"), exported::toString);
  }

  /**
   * Reading the contract is enough to export it. A caller who may not view the governed table gets
   * the document without the table's data product and domain names instead of a 403.
   */
  @Test
  void testODCSExportOmitsLabelsForACallerWhoCannotViewTheAsset(TestNamespace ns) {
    GovernedTable governed = governedTable(ns, "authz");
    DataContract own = ownContract(ns, governed.table(), "authz");
    OpenMetadataClient viewer = userAllowedTo(ns, "odcs_viewer");
    OpenMetadataClient tableDenied =
        userAllowedTo(
            ns,
            "odcs_table_denied",
            new Rule()
                .withName("deny_table_view")
                .withResources(List.of("table"))
                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                .withEffect(Rule.Effect.DENY));

    JsonNode visible = exportOdcs(viewer, own);
    JsonNode hidden = exportOdcs(tableDenied, own);

    assertEquals(governed.product().getName(), visible.path("dataProduct").asText());
    assertEquals(governed.domain().getName(), visible.path("domain").asText());
    assertFalse(hidden.has("dataProduct"), hidden::toString);
    assertFalse(hidden.has("domain"), hidden::toString);
    assertEquals(own.getId().toString(), hidden.path("id").asText());
  }

  private Table table(TestNamespace ns) {
    return table(
        ns,
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
  }

  private Table table(TestNamespace ns, List<Column> columns) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                // A short name keeps the table's test suite FQN within the column's limit.
                .withName(ns.shortPrefix("table"))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(columns));
  }

  private record GovernedTable(
      Domain domain, DataProduct product, DataContract productContract, Table table) {}

  /** A table in one data product and domain whose approved contract has an SLA to inherit. */
  private GovernedTable governedTable(TestNamespace ns, String tag) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("Marketing_" + tag))
                    .withDescription("Marketing domain")
                    .withDomainType(DomainType.AGGREGATE));
    // Domain teardown also deletes its child data product.
    ns.trackRoot("domain", domain);
    DataProduct product =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("Sales_" + tag))
                    .withDescription("Sales data product")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    DataContract productContract =
        client
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("sales_dp_contract_" + tag))
                    .withEntity(product.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED)
                    .withSla(hourlyRefresh(24)));
    Table table = table(ns);
    Table governed = client.tables().get(table.getId().toString(), "domains,dataProducts");
    governed.setDomains(List.of(domain.getEntityReference()));
    governed.setDataProducts(List.of(product.getEntityReference()));
    governed = client.tables().update(table.getId().toString(), governed);
    return new GovernedTable(domain, product, productContract, governed);
  }

  private static DataContract ownContract(TestNamespace ns, Table table, String tag) {
    return SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("orders_" + tag))
                .withEntity(table.getEntityReference())
                .withEntityStatus(EntityStatus.APPROVED));
  }

  private static ContractSLA hourlyRefresh(int hours) {
    return new ContractSLA()
        .withRefreshFrequency(
            new RefreshFrequency().withInterval(hours).withUnit(RefreshFrequency.Unit.HOUR));
  }

  // Every export route reaches the same label and view checks (DataContractResource#toODCS), and
  // the labels of each ODCS version are covered by ODCSExportContextTest, so one route and one
  // version is enough here.
  private static JsonNode exportOdcs(OpenMetadataClient client, DataContract contract) {
    return JsonUtils.readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/dataContracts/" + contract.getId() + "/odcs", null));
  }

  private static JsonNode exportOdcs(DataContract contract, String version) {
    return JsonUtils.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataContracts/" + contract.getId() + "/odcs?odcsVersion=" + version,
                null));
  }

  private static JsonNode exportOdcs(DataContract contract) {
    return exportOdcs(SdkClients.adminClient(), contract);
  }

  private static DataContract importOdcs(EntityReference asset, JsonNode document) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityId", asset.getId().toString())
            .queryParam("entityType", asset.getType())
            .queryParam("createTestCases", "false")
            .queryParam("mode", "merge")
            .header("Content-Type", "application/json")
            .build();
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataContracts/odcs",
            document.toString(),
            DataContract.class,
            options);
  }

  /** A user whose only role allows viewing everything plus the given rules. */
  private static OpenMetadataClient userAllowedTo(TestNamespace ns, String kind, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    List<Rule> policyRules = new ArrayList<>(List.of(rules));
    policyRules.add(
        new Rule()
            .withName("view")
            .withResources(List.of("all"))
            .withOperations(List.of(MetadataOperation.VIEW_ALL))
            .withEffect(Rule.Effect.ALLOW));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy().withName(ns.prefix(kind + "_policy")).withRules(policyRules));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(kind + "_role"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = (kind + "_" + ns.uniqueShortId()).toLowerCase(Locale.ROOT);
    String email = userName + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser().withName(userName).withEmail(email).withRoles(List.of(role.getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }
}
