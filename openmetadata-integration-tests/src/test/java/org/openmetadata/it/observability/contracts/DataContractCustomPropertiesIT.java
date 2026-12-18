package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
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
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.datacontract.odcs.ODCSPublishedSchema;

/**
 * Data contract custom properties: their values survive results and export as ODCS.
 *
 * <p>These tests write to the seeded {@code dataContract} type, which every class on the server
 * shares (I1). A custom property exists only as a definition on its entity type; there is no
 * per-namespace copy of the type, so a test of how a registered property's value is stored and
 * exported has to register one there. Each test registers properties named under its own
 * TestNamespace, so no two tests or runs share a property, and removes them when it ends.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DataContractCustomPropertiesIT {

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
  void testContractResultsPreserveMetadata(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propertyName = ns.prefix("contractNote");
    CustomPropertyTestSupport.registerStringProperty(client, "dataContract", propertyName);
    try {
      Map<String, String> extension = Map.of(propertyName, "Keep this note");
      CreateDataContract request =
          minimalRequest(ns)
              .withExtension(extension)
              .withReviewers(List.of(SharedEntities.get().USER1_REF));
      DataContract contract = client.dataContracts().create(request);
      // A subsequent edit gives session consolidation a previous version with the extension.
      request.setDescription("Reviewed contract");
      contract = client.dataContracts().createOrUpdate(request);
      assertTrue(contract.getVersion() > 0.1, "version after the edit: " + contract.getVersion());

      DataContractResult result =
          new DataContractResult()
              .withDataContractFQN(contract.getFullyQualifiedName())
              .withTimestamp(System.currentTimeMillis())
              .withExecutionTime(100L);
      DataContractResult running =
          client
              .dataContracts()
              .addResult(
                  contract.getId(),
                  result.withContractExecutionStatus(ContractExecutionStatus.Running));
      assertMetadataKept(contract, extension, running);
      DataContractResult success =
          client
              .dataContracts()
              .addResult(
                  contract.getId(),
                  running.withContractExecutionStatus(ContractExecutionStatus.Success));
      assertMetadataKept(contract, extension, success);
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "dataContract", propertyName);
    }
  }

  @Test
  void testNativeCustomPropertiesExportAsValidOdcsAcrossAllRoutes(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String costCenter = ns.prefix("exportCostCenter");
    String retentionDays = ns.prefix("exportRetentionDays");
    String qualityTarget = ns.prefix("exportQualityTarget");
    Map<String, String> types =
        Map.of(costCenter, "string", retentionDays, "integer", qualityTarget, "number");
    try {
      for (Map.Entry<String, String> property : types.entrySet()) {
        CustomPropertyTestSupport.registerProperty(
            client, "dataContract", property.getKey(), property.getValue());
      }
      Table table = createTable(ns);
      TestCase check =
          client
              .testCases()
              .create(
                  new CreateTestCase()
                      .withName(ns.prefix("native_id_not_null"))
                      .withEntityLink(
                          "<#E::table::" + table.getFullyQualifiedName() + "::columns::id>")
                      .withTestDefinition("columnValuesToBeNotNull"));
      Map<String, Object> values =
          Map.of(costCenter, "ANALYTICS-042", retentionDays, 90, qualityTarget, 99.5);
      CreateDataContract request =
          new CreateDataContract()
              .withName(ns.prefix("native_export"))
              .withEntity(table.getEntityReference())
              .withSchema(table.getColumns())
              .withQualityExpectations(List.of(check.getEntityReference()))
              .withOwners(List.of(client.users().getByName("admin").getEntityReference()))
              .withSla(
                  new ContractSLA()
                      .withRefreshFrequency(
                          new RefreshFrequency()
                              .withInterval(24)
                              .withUnit(RefreshFrequency.Unit.HOUR)))
              .withExtension(values);
      DataContract created = client.dataContracts().create(request);
      DataContract stored =
          client
              .dataContracts()
              .get(created.getId().toString(), "extension,schema,qualityExpectations");
      assertEquals(values.keySet(), ((Map<?, ?>) stored.getExtension()).keySet());
      assertTrue(nullOrEmpty(stored.getOdcsQualityRules()));
      assertNull(stored.getOdcsPreservedFields());

      for (String route :
          List.of(
              "/v1/dataContracts/" + created.getId() + "/odcs",
              "/v1/dataContracts/" + created.getId() + "/odcs/yaml",
              "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs",
              "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs/yaml")) {
        OpenMetadataException unsupported =
            assertThrows(
                OpenMetadataException.class,
                () ->
                    client
                        .getHttpClient()
                        .executeForString(HttpMethod.GET, route + "?odcsVersion=v99.0.0", null));
        assertEquals(400, unsupported.getStatusCode());
      }

      YAMLMapper mapper = new YAMLMapper();
      List<JsonNode> exported =
          List.of(
              mapper.readTree(client.dataContracts().exportToODCSYaml(created.getId())),
              mapper.readTree(
                  client.dataContracts().exportToODCSYamlByFqn(created.getFullyQualifiedName())),
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/dataContracts/" + created.getId() + "/odcs", null)),
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs",
                          null)));
      for (JsonNode document : exported) {
        assertEquals(List.of(), ODCSPublishedSchema.validate(document));
        Map<String, JsonNode> properties = new HashMap<>();
        document
            .path("customProperties")
            .forEach(
                property ->
                    properties.put(property.path("property").asText(), property.path("value")));
        assertEquals("ANALYTICS-042", properties.get(costCenter).asText());
        assertTrue(properties.get(retentionDays).isIntegralNumber());
        assertEquals(90, properties.get(retentionDays).asInt());
        assertEquals(99.5, properties.get(qualityTarget).asDouble());
        assertFalse(document.at("/schema/0/properties/0/quality/0").has("column"));
      }
      for (String version : List.of("v3.1.0", "v3.0.2", "v3.0.1", "v3.0.0", "v2.2.2", "v2.2.1")) {
        for (String route :
            List.of(
                "/v1/dataContracts/" + created.getId() + "/odcs",
                "/v1/dataContracts/" + created.getId() + "/odcs/yaml",
                "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs",
                "/v1/dataContracts/name/" + created.getFullyQualifiedName() + "/odcs/yaml")) {
          JsonNode document =
              mapper.readTree(
                  client
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          route + "?odcsVersion=" + version + "&fields=schema",
                          null));
          assertEquals(version, document.path("apiVersion").asText());
          assertEquals(3, document.path("customProperties").size());
          for (JsonNode property : document.path("customProperties")) {
            String name = property.path("property").asText();
            if (name.equals(costCenter))
              assertEquals("ANALYTICS-042", property.path("value").asText());
            if (name.equals(retentionDays)) assertEquals(90, property.path("value").asInt());
            if (name.equals(qualityTarget)) assertEquals(99.5, property.path("value").asDouble());
          }
          assertEquals(24, document.at("/slaProperties/0/value").asInt());
          if (version.startsWith("v2")) {
            assertFalse(document.has("schema"));
            assertEquals(created.getId().toString(), document.path("uuid").asText());
            assertEquals(table.getName(), document.at("/dataset/0/table").asText());
            assertEquals("admin", document.at("/stakeholders/0/username").asText());
            assertEquals(
                "columnValuesToBeNotNull",
                document.at("/dataset/0/quality/0/templateName").asText());
          } else {
            assertEquals(
                "admin",
                version.equals("v3.1.0")
                    ? document.at("/team/members/0/username").asText()
                    : document.at("/team/0/username").asText());
            assertEquals(
                version.equals("v3.1.0") ? "nullValues" : "nullCount",
                document
                    .at(
                        version.equals("v3.1.0")
                            ? "/schema/0/properties/0/quality/0/metric"
                            : "/schema/0/properties/0/quality/0/rule")
                    .asText());
          }
        }
      }
      for (String version : List.of("v2.2.0", "v3.2.0")) {
        OpenMetadataException unsupported =
            assertThrows(
                OpenMetadataException.class,
                () ->
                    client
                        .getHttpClient()
                        .executeForString(
                            HttpMethod.GET,
                            "/v1/dataContracts/" + created.getId() + "/odcs?odcsVersion=" + version,
                            null));
        assertEquals(400, unsupported.getStatusCode());
      }
      String externalProperty = ns.prefix("externalOnly");
      ObjectNode reimportDocument = (ObjectNode) exported.getFirst().deepCopy();
      reimportDocument
          .withArray("customProperties")
          .addObject()
          .put("property", externalProperty)
          .put("value", "preserved external value");
      DataContract reimported =
          client
              .dataContracts()
              .createOrUpdateFromODCSYaml(
                  mapper.writeValueAsString(reimportDocument),
                  table.getId(),
                  "table",
                  "merge",
                  false);
      assertNotNull(reimported.getOdcsPreservedFields());
      DataContract nativeImport =
          client.dataContracts().get(reimported.getId().toString(), "extension");
      assertEquals(values, nativeImport.getExtension());
      JsonNode explicitVersion =
          mapper.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      "/v1/dataContracts/"
                          + created.getId()
                          + "/odcs?odcsVersion=v3.1.0&fields=schema",
                      null));
      assertEquals(4, explicitVersion.path("customProperties").size());

      request.setExtension(Map.of(costCenter, "UPDATED"));
      DataContract updated = client.dataContracts().createOrUpdate(request);
      JsonNode changed = mapper.readTree(client.dataContracts().exportToODCSYaml(updated.getId()));
      assertEquals(2, changed.path("customProperties").size());
      assertEquals("UPDATED", changed.at("/customProperties/0/value").asText());
      request.setExtension(Map.of());
      client.dataContracts().createOrUpdate(request);
      JsonNode cleared = mapper.readTree(client.dataContracts().exportToODCSYaml(created.getId()));
      assertEquals(1, cleared.path("customProperties").size());
      assertEquals(externalProperty, cleared.at("/customProperties/0/property").asText());
      assertEquals("preserved external value", cleared.at("/customProperties/0/value").asText());
      JsonNode jsonCleared =
          mapper.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET, "/v1/dataContracts/" + created.getId() + "/odcs", null));
      assertEquals(cleared.path("customProperties"), jsonCleared.path("customProperties"));
      assertEquals(List.of(), ODCSPublishedSchema.validate(cleared));
    } finally {
      for (String property : types.keySet()) {
        CustomPropertyTestSupport.removeProperty(client, "dataContract", property);
      }
    }
  }

  private static void assertMetadataKept(
      DataContract contract, Map<String, String> extension, DataContractResult recorded) {
    DataContract stored =
        SdkClients.adminClient()
            .dataContracts()
            .get(contract.getId().toString(), "extension,reviewers");
    assertEquals(
        extension, stored.getExtension(), "Recording a result must preserve custom properties");
    assertEquals("Reviewed contract", stored.getDescription());
    assertEquals(SharedEntities.get().USER1_REF.getId(), stored.getReviewers().getFirst().getId());
    assertEquals(recorded.getId(), stored.getLatestResult().getResultId());
    assertEquals(recorded.getContractExecutionStatus(), stored.getLatestResult().getStatus());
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

  private CreateDataContract minimalRequest(TestNamespace ns) {
    return new CreateDataContract()
        .withName(ns.prefix("datacontract"))
        .withEntity(createTable(ns).getEntityReference())
        .withDescription("Data contract for integration test");
  }
}
