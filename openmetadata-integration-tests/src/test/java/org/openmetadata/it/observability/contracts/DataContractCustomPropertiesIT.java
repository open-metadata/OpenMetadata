package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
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

  private final ObjectMapper json = new ObjectMapper();
  private final YAMLMapper yaml = new YAMLMapper();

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

  /** Registered custom property values export as ODCS custom properties of their JSON types. */
  @Test
  void testNativeCustomPropertiesExportAsValidOdcsWithTheirJsonTypes(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String costCenter = ns.prefix("exportCostCenter");
    String retentionDays = ns.prefix("exportRetentionDays");
    String qualityTarget = ns.prefix("exportQualityTarget");
    try {
      CustomPropertyTestSupport.registerProperty(client, "dataContract", costCenter, "string");
      CustomPropertyTestSupport.registerProperty(client, "dataContract", retentionDays, "integer");
      CustomPropertyTestSupport.registerProperty(client, "dataContract", qualityTarget, "number");
      DataContract created =
          client
              .dataContracts()
              .create(
                  minimalRequest(ns)
                      .withExtension(
                          Map.of(
                              costCenter,
                              "ANALYTICS-042",
                              retentionDays,
                              90,
                              qualityTarget,
                              99.5)));

      JsonNode exported =
          json.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET, "/v1/dataContracts/" + created.getId() + "/odcs", null));

      assertEquals(List.of(), ODCSPublishedSchema.validate(exported));
      assertEquals(
          Map.of(
              costCenter,
              TextNode.valueOf("ANALYTICS-042"),
              retentionDays,
              IntNode.valueOf(90),
              qualityTarget,
              DoubleNode.valueOf(99.5)),
          customPropertyValues(exported));
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "dataContract", costCenter);
      CustomPropertyTestSupport.removeProperty(client, "dataContract", retentionDays);
      CustomPropertyTestSupport.removeProperty(client, "dataContract", qualityTarget);
    }
  }

  /** A PUT that clears the native custom property values keeps a property an ODCS import added. */
  @Test
  void testPutClearingNativeValuesKeepsAnImportedExternalProperty(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String costCenter = ns.prefix("exportCostCenter");
    String externalProperty = ns.prefix("externalOnly");
    try {
      CustomPropertyTestSupport.registerProperty(client, "dataContract", costCenter, "string");
      CreateDataContract request =
          minimalRequest(ns).withExtension(Map.of(costCenter, "ANALYTICS-042"));
      DataContract created = client.dataContracts().create(request);
      ObjectNode reimport =
          (ObjectNode) yaml.readTree(client.dataContracts().exportToODCSYaml(created.getId()));
      reimport
          .withArray("customProperties")
          .addObject()
          .put("property", externalProperty)
          .put("value", "preserved external value");
      client
          .dataContracts()
          .createOrUpdateFromODCSYaml(
              yaml.writeValueAsString(reimport),
              created.getEntity().getId(),
              "table",
              "merge",
              false);

      client.dataContracts().createOrUpdate(request.withExtension(Map.of()));

      assertEquals(
          Map.of(externalProperty, TextNode.valueOf("preserved external value")),
          customPropertyValues(
              yaml.readTree(client.dataContracts().exportToODCSYaml(created.getId()))));
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "dataContract", costCenter);
    }
  }

  /** The ODCS export answers 400 to a version it does not publish. */
  @Test
  void testOdcsExportRejectsAnUnknownVersion(TestNamespace ns) {
    DataContract created = SdkClients.adminClient().dataContracts().create(minimalRequest(ns));

    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    SdkClients.adminClient()
                        .getHttpClient()
                        .executeForString(
                            HttpMethod.GET,
                            "/v1/dataContracts/" + created.getId() + "/odcs?odcsVersion=v99.0.0",
                            null))
            .getStatusCode());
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

  // Each exported custom property's value by property name.
  private static Map<String, JsonNode> customPropertyValues(JsonNode document) {
    Map<String, JsonNode> values = new HashMap<>();
    document
        .path("customProperties")
        .forEach(
            property -> values.put(property.path("property").asText(), property.path("value")));
    return values;
  }

  private Table createTable(TestNamespace ns) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix("t" + ns.uniqueShortId()))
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
