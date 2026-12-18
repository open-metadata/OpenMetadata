package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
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
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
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
            .createOrUpdateFromODCSYaml(yaml, table.getId(), "table", "merge", true);
    JsonNode preserved = imported.getOdcsPreservedFields().deepCopy();
    YAMLMapper mapper = new YAMLMapper();
    for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0", "v2.2.2", "v2.2.1")) {
      for (String route :
          List.of(
              "/v1/dataContracts/" + imported.getId() + "/odcs",
              "/v1/dataContracts/" + imported.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs/yaml")) {
        JsonNode document =
            mapper.readTree(
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, route + "?odcsVersion=" + version, null));
        assertEquals(version, document.path("apiVersion").asText());
        assertTrue(document.toString().contains("retained source metadata"));
        if (version.startsWith("v2")) {
          assertEquals(table.getName(), document.at("/dataset/0/table").asText());
          assertEquals(1, document.at("/dataset/0/columns").size());
          assertEquals(2, document.at("/dataset/0/quality").size());
          JsonNode description = document.at("/dataset/0/description");
          assertEquals(version.equals("v2.2.1"), description.isArray());
          assertEquals(
              "Imported customer dataset description",
              description.isArray() ? description.get(0).asText() : description.asText());
        } else {
          assertEquals(table.getName(), document.at("/schema/0/name").asText());
          assertEquals(1, document.at("/schema/0/properties").size());
          assertEquals(1, document.at("/schema/0/quality").size());
          assertEquals(1, document.at("/schema/0/properties/0/quality").size());
          assertEquals(
              version.equals("v3.1.0") ? "metric" : "rule",
              document.at("/schema/0/quality/0").has("metric") ? "metric" : "rule");
        }
      }
    }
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
    YAMLMapper mapper = new YAMLMapper();
    mapper.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    JsonNode expected = mapper.readTree(yaml).at("/schema/0/quality");
    for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0", "v2.2.2", "v2.2.1")) {
      for (String route :
          List.of(
              "/v1/dataContracts/" + imported.getId() + "/odcs",
              "/v1/dataContracts/" + imported.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + imported.getFullyQualifiedName() + "/odcs/yaml")) {
        JsonNode document =
            mapper.readTree(
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, route + "?odcsVersion=" + version, null));
        boolean legacy = version.startsWith("v2");
        JsonNode rules = document.at(legacy ? "/dataset/0/quality" : "/schema/0/quality");
        assertEquals(legacy ? 3 : 2, rules.size());
        for (int index = 0; index < 2; index++) {
          JsonNode rule = rules.get(index);
          if (legacy) {
            for (JsonNode property : rule.path("customProperties"))
              if ("odcsRule".equals(property.path("property").asText()))
                rule = property.path("value");
          } else if ("custom".equals(rule.path("type").asText())) {
            rule = mapper.readTree(rule.path("implementation").asText()).path("odcsRule");
          }
          assertEquals(expected.get(index).path("mustBe"), rule.path("mustBe"), version);
        }
        JsonNode columns = document.at(legacy ? "/dataset/0/columns" : "/schema/0/properties");
        assertEquals(1, columns.size());
        assertEquals(
            legacy ? "\"customer.id\"" : "customer.id",
            columns.get(0).path(legacy ? "column" : "name").asText());
        if (legacy) assertEquals("\"customer.id\"", rules.get(2).path("column").asText());
        else assertEquals(1, columns.get(0).path("quality").size());
      }
    }
    DataContract stored = client.dataContracts().get(imported.getId().toString());
    // The import stores a rule whose assertion no native number holds as a custom odcs wrapper,
    // and the export embeds such a wrapper whole, so the edit replaces it with a native SQL rule.
    ODCSQualityRule edited =
        new ODCSQualityRule()
            .withName("precise_response")
            .withType(ODCSQualityRule.Type.SQL)
            .withQuery("SELECT ratio")
            .withMustBe(7.0);
    client
        .dataContracts()
        .createOrUpdate(
            new CreateDataContract()
                .withName(stored.getName())
                .withEntity(table.getEntityReference())
                .withSchema(stored.getSchema())
                .withOdcsQualityRules(List.of(edited)));
    JsonNode updated = mapper.readTree(client.dataContracts().exportToODCSYaml(stored.getId()));
    assertEquals(1, updated.at("/schema/0/quality").size());
    assertEquals(7, updated.at("/schema/0/quality/0/mustBe").asInt());
    assertFalse(updated.toString().contains("sql_response"));
  }

  @Test
  void testGenericODCSMetadataSurvivesImportUpdateAndBothYamlExports(TestNamespace ns)
      throws Exception {
    Table table = table(ns);
    String yaml =
        """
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
    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yaml, table.getId(), "table", false);
    assertNotNull(imported.getOdcsPreservedFields());
    DataContract edited = editDescriptionAsNonODCSClient(table, imported);
    assertNotNull(edited.getOdcsPreservedFields());
    assertTrue(edited.getVersion() > imported.getVersion());

    YAMLMapper mapper = new YAMLMapper();
    JsonNode original = mapper.readTree(yaml);
    String yamlById = SdkClients.adminClient().dataContracts().exportToODCSYaml(edited.getId());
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
                .exportToODCSYamlByFqn(edited.getFullyQualifiedName()));
    assertEquals(original.get("customProperties"), byId.get("customProperties"));
    assertEquals(
        original.at("/schema/0/properties/0/customProperties"),
        byId.at("/schema/0/properties/0/customProperties"));
    assertEquals("Description edited outside of ODCS", byId.at("/description/purpose").asText());
    assertEquals(byId, byName);
    ODCSDataContract jsonById =
        SdkClients.adminClient().dataContracts().exportToODCS(edited.getId());
    ODCSDataContract jsonByName =
        SdkClients.adminClient().dataContracts().exportToODCSByFqn(edited.getFullyQualifiedName());
    assertEquals(jsonById.getAdditionalProperties(), jsonByName.getAdditionalProperties());
    assertEquals(
        original.at("/schema/0/properties/0/customProperties"),
        mapper.valueToTree(jsonById).at("/schema/0/properties/0/customProperties"));

    CreateDataContract clear =
        new CreateDataContract()
            .withName(edited.getName())
            .withEntity(table.getEntityReference())
            .withSchema(edited.getSchema())
            .withOdcsPreservedFields(mapper.createObjectNode());
    DataContract cleared = SdkClients.adminClient().dataContracts().createOrUpdate(clear);
    JsonNode exported =
        mapper.readTree(SdkClients.adminClient().dataContracts().exportToODCSYaml(cleared.getId()));
    assertFalse(exported.has("futureSection"));
    assertFalse(exported.has("customProperties"));
  }

  @Test
  void testIncompatibleStoredRuleBlocksAllExportRoutesWithoutLosingIt(TestNamespace ns) {
    Table table = table(ns);
    // Unknown imported fields travel in a source-metadata annotation and never block export
    // (ADR:2026-11-09-odcs-imports-validate-declared-published-profiles); a native rule v3.1.0
    // cannot express, on a contract with no import metadata, blocks every route.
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
    for (String route :
        List.of(
            "/v1/dataContracts/" + contract.getId() + "/odcs",
            "/v1/dataContracts/" + contract.getId() + "/odcs/yaml",
            "/v1/dataContracts/name/" + contract.getFullyQualifiedName() + "/odcs",
            "/v1/dataContracts/name/" + contract.getFullyQualifiedName() + "/odcs/yaml")) {
      OpenMetadataException error =
          assertThrows(
              OpenMetadataException.class,
              () -> client.getHttpClient().executeForString(HttpMethod.GET, route, null));
      assertEquals(400, error.getStatusCode());
      assertTrue(error.getMessage().contains("Cannot export ODCS"), error.getMessage());
      assertTrue(error.getMessage().contains("metric"), error.getMessage());
    }
    DataContract stored = client.dataContracts().get(contract.getId().toString());
    assertEquals(
        ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES,
        stored.getOdcsQualityRules().getFirst().getMetric());
  }

  @Test
  void testExportODCSForNonExistentContract(TestNamespace ns) {
    UUID nonExistentId = UUID.randomUUID();

    assertThrows(
        Exception.class,
        () -> SdkClients.adminClient().dataContracts().exportToODCS(nonExistentId),
        "Export should fail for non-existent contract");
  }

  @Test
  void testExportODCSYamlByFqn(TestNamespace ns) {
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

    assertNotNull(yamlContent);
    assertTrue(yamlContent.contains("apiVersion:"));
    assertTrue(yamlContent.contains("v3.1.0"));
    assertTrue(yamlContent.contains("kind:"));
    assertTrue(yamlContent.contains("DataContract"));
    assertTrue(yamlContent.contains("name:"));
    assertTrue(yamlContent.contains(contract.getName()));
  }

  @Test
  void testODCSExportIncludesTheContractsOwnTestCasesOnce(TestNamespace ns) {
    Table table = table(ns, qualityRuleColumns());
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
                odcsWithExportableQualityRules(contract.getName(), table.getName()),
                table.getId(),
                "table",
                "merge");

    String exported = SdkClients.adminClient().dataContracts().exportToODCSYaml(contract.getId());
    DataContract reimported =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(exported, table.getId(), "table", "merge");

    assertTrue(exported.contains(ownTest.getName()), "The contract's own test case is exported");
    assertEquals(7, contract.getQualityExpectations().size());
    assertEquals(
        contract.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        reimported.getQualityExpectations().stream().map(EntityReference::getId).sorted().toList(),
        "Re-importing the export must not create duplicate test cases");
  }

  /**
   * The export stays the stored contract, so importing it back never pins what the table inherits:
   * after the data product's SLA changes, the table follows it.
   */
  @Test
  void testODCSExportRoundTripKeepsInheritance(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    GovernedTable governed = governedTable(ns, "round_trip");
    Table table = governed.table();
    DataContract own = ownContract(ns, table, "round_trip");

    importOdcs(table.getEntityReference(), exportOdcs(own));
    assertNull(client.dataContracts().get(own.getId().toString()).getSla());

    DataContract productContract =
        client.dataContracts().get(governed.productContract().getId().toString());
    productContract.setSla(hourlyRefresh(48));
    client.dataContracts().update(productContract.getId().toString(), productContract);

    DataContract effective = client.dataContracts().getByEntityId(table.getId(), "table");
    assertEquals(48, effective.getSla().getRefreshFrequency().getInterval());
    assertEquals(Boolean.TRUE, effective.getSla().getInherited());
  }

  @Test
  void testODCSExportOfADataProductContractNamesTheDataProduct(TestNamespace ns) {
    GovernedTable governed = governedTable(ns, "product");

    JsonNode exported = exportOdcs(governed.productContract());

    assertEquals(governed.product().getName(), exported.path("dataProduct").asText());
    assertEquals(governed.domain().getName(), exported.path("domain").asText());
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
                .withName(ns.prefix("table"))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(columns));
  }

  private static List<Column> qualityRuleColumns() {
    return List.of(
        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
        new Column().withName("status").withDataType(ColumnDataType.VARCHAR).withDataLength(32),
        new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
        new Column().withName("updated_at").withDataType(ColumnDataType.TIMESTAMP));
  }

  private static String odcsWithExportableQualityRules(String contractName, String tableName) {
    return odcsWithQualityRules(contractName, tableName)
            .replace(
                "rule: validValues\n            validValues: [open, closed]",
                "metric: invalidValues\n            arguments:\n              validValues: [open, closed]\n            mustBe: 0")
            .replace(
                "metric: freshness\n            mustBeLessOrEqualTo: 24\n            unit: hours",
                "type: text\n            description: Freshness is defined by the contract SLA")
        + "slaProperties:\n  - property: freshness\n    value: 24\n    unit: h\n    element: updated_at\n";
  }

  private static String odcsWithQualityRules(String contractName, String tableName) {
    return """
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
              - name: No blank emails
                type: sql
                query: SELECT COUNT(*) FROM ${object} WHERE email = ''
                mustBe: 0
            properties:
              - name: id
                logicalType: integer
                quality:
                  - name: Id is set
                    metric: nullValues
                    mustBe: 0
                  - name: Id is unique
                    metric: duplicateValues
                    mustBe: 0
              - name: status
                logicalType: string
                quality:
                  - name: Known status
                    type: library
                    rule: validValues
                    validValues: [open, closed]
              - name: email
                logicalType: string
                quality:
                  - name: Email format
                    metric: invalidValues
                    arguments:
                      pattern: "^[^@]+@[^@]+$"
                    mustBeLessOrEqualTo: 5
                    unit: percent
              - name: updated_at
                logicalType: timestamp
                quality:
                  - name: Updated recently
                    metric: freshness
                    mustBeLessOrEqualTo: 24
                    unit: hours
        quality:
          - name: Steward review
            type: text
          - name: GX check
            type: custom
            engine: greatExpectations
            implementation: "type: expect_column_values_to_not_be_null"
        """
        .formatted(UUID.randomUUID(), contractName, tableName);
  }

  private DataContract editDescriptionAsNonODCSClient(Table table, DataContract imported) {
    // A non-ODCS client (for example the UI contract editor) edits the contract. It has no
    // knowledge of the ODCS passthrough fields, so its payload omits them.
    CreateDataContract edit =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withDescription("Description edited outside of ODCS")
            .withEntityStatus(imported.getEntityStatus())
            .withSchema(imported.getSchema());
    DataContract updated = SdkClients.adminClient().dataContracts().createOrUpdate(edit);

    DataContract refetched =
        SdkClients.adminClient().dataContracts().get(updated.getId().toString());
    assertEquals("Description edited outside of ODCS", refetched.getDescription());
    return refetched;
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
