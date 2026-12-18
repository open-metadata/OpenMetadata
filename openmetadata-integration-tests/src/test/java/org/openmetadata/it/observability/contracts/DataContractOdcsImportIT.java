package org.openmetadata.it.observability.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.ContractValidation;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSAuthoritativeDefinition;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSDataContract;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSDescription;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportIssueSeverity;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportReport;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSQualityRule;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSQualityRuleOutcome;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSSchemaElement;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSSlaProperty;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/** ODCS import: the import routes, merge and replace, passthrough on native writes, the preview. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class DataContractOdcsImportIT {

  private TestNamespace classNs;
  private DatabaseSchema schema;

  @BeforeAll
  void createSharedSchema() {
    classNs = new TestNamespace(getClass().getSimpleName());
    schema =
        DatabaseSchemaTestFactory.createSimple(
            classNs, DatabaseServiceTestFactory.createPostgres(classNs));
  }

  @AfterAll
  void deleteSharedSchema() {
    NamespaceCleanup.deleteRoots(classNs.drainTrackedRoots());
  }

  /** The parse route lists the document's schema objects without importing anything. */
  @Test
  void testODCSParseYamlListsTheSchemaObjects() {
    String content =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: 6f1c2f7e-3c55-4c1e-9d0b-2a51b0f5c9a1
        name: parse_only
        version: 1.0.0
        status: draft
        schema:
          - name: orders
            logicalType: object
          - name: customers
            logicalType: object
        """;

    JsonNode parsed =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/dataContracts/odcs/parse/yaml",
                content,
                JsonNode.class,
                RequestOptions.builder().header("Content-Type", "application/yaml").build());

    assertEquals("[\"orders\",\"customers\"]", parsed.path("schemaObjects").toString());
  }

  /**
   * Previewing an import that would turn a rule into a test case writes neither the contract nor
   * the test case.
   */
  @Test
  void testValidateODCSYamlWithTestCasesWritesNoContractOrTestCase(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String content =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: draft
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: id
                logicalType: integer
                quality:
                  - name: id_not_null
                    type: library
                    metric: nullValues
                    mustBe: 0
        """
            .formatted(UUID.randomUUID(), ns.prefix("odcs_preview"), table.getName());

    ContractValidation preview =
        client.dataContracts().validateODCSYaml(content, table.getId(), "table");

    assertTrue(preview.getValid(), () -> preview.getOdcsImportReport().getIssues().toString());
    ODCSQualityRuleOutcome columnRule = preview.getOdcsImportReport().getQualityRules().getFirst();
    assertEquals("id_not_null", columnRule.getName());
    assertEquals(ODCSQualityRuleOutcome.Outcome.TEST_CASE, columnRule.getOutcome());
    assertNothingImported(
        client, table, table.getFullyQualifiedName() + ".id." + columnRule.getTestCaseName());
  }

  /**
   * An invalid document is blocked in the preview, rejected by the parse route and every write
   * route, and leaves no contract or test case behind. Detection in every published version is
   * covered by ODCSVersionedImportTest.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidOdcsDocuments")
  void testInvalidODCSDocumentsHaveNoSideEffects(InvalidOdcsDocument document, TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String content = document.yaml().formatted(table.getName());

    ContractValidation preview =
        client.dataContracts().validateODCSYaml(content, table.getId(), "table");

    assertFalse(preview.getValid());
    assertFalse(preview.getOdcsImportReport().getCanImport());
    assertEquals(document.odcsVersion(), preview.getOdcsImportReport().getOdcsVersion());
    assertTrue(
        preview.getOdcsImportReport().getIssues().stream()
            .anyMatch(issue -> issue.getMessage().contains(document.issue())),
        () -> preview.getOdcsImportReport().getIssues().toString());
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> parseOdcsYaml(client, content))
            .getStatusCode());
    assertEveryOdcsWriteRouteRejects(client, table, content);
    assertNothingImported(client, table, table.getFullyQualifiedName() + document.testCase());
  }

  /** An invalid document, the issue its preview reports and the test case it must not create. */
  private record InvalidOdcsDocument(
      String name, String yaml, String issue, String odcsVersion, String testCase) {
    @Override
    public String toString() {
      return name;
    }
  }

  private static Stream<InvalidOdcsDocument> invalidOdcsDocuments() {
    return Stream.of(
        new InvalidOdcsDocument(
            "missing version",
            """
            apiVersion: v3.1.0
            kind: DataContract
            id: 0b9f6a1e-7c2d-4f3a-9e8b-1d2c3b4a5f60
            name: invalid_document
            status: active
            schema:
              - name: %s
                logicalType: object
                properties:
                  - name: id
                    logicalType: integer
                quality:
                  - name: must_not_exist
                    type: library
                    metric: rowCount
                    mustBeGreaterThan: 0
            """,
            "version",
            "v3.1.0",
            ".odcs_must_not_exist"),
        new InvalidOdcsDocument(
            "missing apiVersion",
            """
            kind: DataContract
            id: 2d4e6f80-1a3b-4c5d-8e7f-9a0b1c2d3e4f
            name: invalid_document
            version: 1.0.0
            status: active
            schema:
              - name: %s
                logicalType: object
                properties:
                  - name: id
                    logicalType: integer
                quality:
                  - name: must_not_exist
                    type: library
                    metric: rowCount
                    mustBeGreaterThan: 0
            """,
            "apiVersion",
            null,
            ".odcs_must_not_exist"),
        new InvalidOdcsDocument(
            "schema-less rule with an unknown field",
            """
            apiVersion: v3.1.0
            kind: DataContract
            id: 5a7c9e1f-3b5d-4f7a-9c1e-3f5a7c9e1b3d
            name: invalid_document
            version: 1.0.0
            status: active
            quality:
              - name: must_not_exist
                type: library
                metric: nullValues
                column: id
                mustBe: 0
                unexpectedField: invalid
            """,
            "malformed",
            "v3.1.0",
            ".id.odcs_must_not_exist"));
  }

  private static JsonNode parseOdcsYaml(OpenMetadataClient client, String content) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/dataContracts/odcs/parse/yaml",
            content,
            JsonNode.class,
            RequestOptions.builder().header("Content-Type", "application/yaml").build());
  }

  /**
   * A legacy document that lists nested array children before their parents imports with native
   * types, and the item metadata survives a later export. Every column order, version and target is
   * covered by ODCSVersionedImportTest#legacyNestedArrayTypesAndItemMetadataDoNotDependOnColumnOrder.
   */
  @Test
  void testLegacyODCSChildBeforeParentArraysRetainNativeTypes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Column leaf =
        new Column().withName("sku.code").withDataType(ColumnDataType.VARCHAR).withDataLength(30);
    Column nested =
        new Column()
            .withName("nested")
            .withDataType(ColumnDataType.ARRAY)
            .withArrayDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(leaf));
    Table table =
        createTable(
            ns,
            List.of(
                new Column()
                    .withName("items")
                    .withDataType(ColumnDataType.ARRAY)
                    .withArrayDataType(ColumnDataType.STRUCT)
                    .withChildren(List.of(nested))));
    String document =
        """
        version: "0.1"
        kind: DataContract
        apiVersion: v2.2.1
        type: Tables
        status: development
        datasetName: legacy
        uuid: %s
        quantumName: %s
        dataset:
          - table: %s
            physicalType: table
            logicalType: object
            columns:
              - column: 'items.nested."sku.code"'
                physicalName: sku.code
                logicalType: string
                physicalType: VARCHAR
                logicalTypeOptions:
                  maxLength: 30
                isNullable: true
              - column: items.nested
                physicalName: nested
                logicalType: array
                physicalType: ARRAY
                isNullable: true
                items:
                  customProperties:
                    - property: itemMarker
                      value: items.nested
              - column: items
                physicalName: items
                logicalType: array
                physicalType: ARRAY
                isNullable: true
                items:
                  customProperties:
                    - property: itemMarker
                      value: items
        """
            .formatted(UUID.randomUUID(), ns.prefix("legacy_nested_arrays"), table.getName());

    DataContract imported =
        client
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/dataContracts/odcs/yaml",
                document,
                DataContract.class,
                RequestOptions.builder()
                    .queryParam("entityId", table.getId().toString())
                    .queryParam("entityType", "table")
                    .queryParam("createTestCases", "false")
                    .queryParam("mode", "replace")
                    .header("Content-Type", "application/yaml")
                    .build());

    assertNativeNestedArraySchema(imported);
    assertNativeNestedArraySchema(
        client.dataContracts().get(imported.getId().toString(), "schema"));
    String exported = client.dataContracts().exportToODCSYaml(imported.getId());
    assertTrue(exported.contains("itemMarker"), exported);
  }

  /** A merge import whose document has no team keeps the owners and reviewers already stored. */
  @Test
  void testODCSMergeWithoutTeamKeepsOwnersAndReviewers(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    EntityReference user1 = SharedEntities.get().USER1_REF;
    EntityReference user2 = SharedEntities.get().USER2_REF;

    String initialYaml =
        String.format(
            """
            apiVersion: v3.1.0
            kind: DataContract
            id: %s
            name: %s
            version: 1.0.0
            status: draft
            team:
              members:
                - username: %s
                  role: owner
                - username: %s
                  role: reviewer
            schema:
              - name: %s
                logicalType: object
                properties:
                  - name: id
                    logicalType: integer
            """,
            UUID.randomUUID(),
            ns.prefix("reviewer_odcs"),
            user1.getName(),
            user2.getName(),
            table.getName());

    DataContract imported =
        client.dataContracts().importFromODCSYaml(initialYaml, table.getId(), "table", false);
    assertEquals(
        List.of(user1.getId()), imported.getOwners().stream().map(EntityReference::getId).toList());
    assertEquals(
        List.of(user2.getId()),
        imported.getReviewers().stream().map(EntityReference::getId).toList());

    DataContract fetched =
        client.dataContracts().getByEntityId(table.getId(), "table", "owners,reviewers");
    assertEquals(
        List.of(user2.getId()),
        fetched.getReviewers().stream().map(EntityReference::getId).toList());

    // Re-import in merge mode without reviewers: existing reviewers and owners must be preserved
    String reimportWithoutTeam =
        String.format(
            """
            apiVersion: v3.1.0
            kind: DataContract
            id: %s
            name: %s
            version: 1.0.1
            status: active
            schema:
              - name: %s
                logicalType: object
                properties:
                  - name: id
                    logicalType: integer
            """,
            imported.getId(), ns.prefix("reviewer_odcs"), table.getName());

    DataContract merged =
        client
            .dataContracts()
            .createOrUpdateFromODCSYaml(
                reimportWithoutTeam, table.getId(), "table", "merge", false);
    assertEquals(
        List.of(user1.getId()), merged.getOwners().stream().map(EntityReference::getId).toList());
    assertEquals(
        List.of(user2.getId()),
        merged.getReviewers().stream().map(EntityReference::getId).toList());
  }

  /**
   * A PUT from a client that knows nothing of ODCS omits the passthrough fields, and they are
   * carried forward: the quality rules, the column extensions and the preserved document fields.
   */
  @Test
  void testODCSPassthroughSurvivesNonODCSUpdate(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: 1.0.0
        status: active
        customProperties:
          - property: externalSection
            value: preserved
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: email
                logicalType: string
                transformSourceObjects:
                  - "[cdc.cds.CONTACT].[$.data.EMAIL]"
                authoritativeDefinitions:
                  - url: http://localhost:8585/glossary/Finance-Glossary.Email
                    type: businessDefinition
                quality:
                  - name: email_not_null
                    type: library
                    metric: nullValues
                    mustBe: 0
        """
            .formatted(UUID.randomUUID(), ns.prefix("odcs_passthrough"), table.getName());
    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yaml, table.getId(), "table", false);

    DataContract edited = editDescriptionAsNonODCSClient(table, imported);

    assertEquals(
        List.of("email_not_null"),
        listOrEmpty(edited.getOdcsQualityRules()).stream().map(ODCSQualityRule::getName).toList());
    assertNotNull(edited.getOdcsPreservedFields(), "odcsPreservedFields were stripped");
    YAMLMapper mapper = new YAMLMapper();
    JsonNode exported =
        mapper.readTree(SdkClients.adminClient().dataContracts().exportToODCSYaml(edited.getId()));
    JsonNode email = exported.at("/schema/0/properties/0");
    assertEquals("email_not_null", email.at("/quality/0/name").asText(), email::toString);
    assertEquals(
        "[cdc.cds.CONTACT].[$.data.EMAIL]",
        email.at("/transformSourceObjects/0").asText(),
        email::toString);
    assertEquals(
        "http://localhost:8585/glossary/Finance-Glossary.Email",
        email.at("/authoritativeDefinitions/0/url").asText(),
        email::toString);
    assertEquals(mapper.readTree(yaml).get("customProperties"), exported.get("customProperties"));
  }

  @Test
  void testODCSQualityRuleReplacementIsPersistedAndVersioned(TestNamespace ns) {
    Table table = createTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);
    Double importedVersion = imported.getVersion();

    ODCSQualityRule replacementRule = new ODCSQualityRule();
    replacementRule.setName("email_unique");
    replacementRule.setType(ODCSQualityRule.Type.LIBRARY);
    replacementRule.setMetric(ODCSQualityRule.OdcsQualityMetric.UNIQUE_VALUES);
    replacementRule.setColumn("email");

    CreateDataContract edit =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withDescription(imported.getDescription())
            .withEntityStatus(imported.getEntityStatus())
            .withOdcsQualityRules(List.of(replacementRule));
    SdkClients.adminClient().dataContracts().createOrUpdate(edit);

    DataContract refetched =
        SdkClients.adminClient().dataContracts().getByName(imported.getFullyQualifiedName());
    assertFalse(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "Replacing odcsQualityRules over PUT wiped them instead");
    assertTrue(
        refetched.getOdcsQualityRules().stream()
            .allMatch(rule -> "email_unique".equals(rule.getName())),
        "Replacing odcsQualityRules over PUT was silently dropped");
    assertTrue(
        refetched.getVersion() > importedVersion,
        "Replacing odcsQualityRules did not bump the contract version");
    assertNotNull(refetched.getChangeDescription());
    assertTrue(
        refetched.getChangeDescription().getFieldsUpdated().stream()
            .anyMatch(field -> "odcsQualityRules".equals(field.getName())),
        "Replacing odcsQualityRules produced no change description entry");
  }

  @Test
  void testODCSReplaceModeClearsPassthrough(TestNamespace ns) {
    Table table = createTable(ns);
    ODCSDataContract document = passthroughDocument(ns, table);
    document.setSlaProperties(
        List.of(new ODCSSlaProperty().withProperty("freshness").withValue("24").withUnit("hour")));
    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCS(document, table.getId(), "table", false);
    String contractId = imported.getId().toString();
    assertNotNull(
        SdkClients.adminClient().dataContracts().get(contractId, "sla").getSla(),
        "ODCS import did not persist the SLA");
    assertFalse(
        nullOrEmpty(imported.getOdcsQualityRules()),
        "ODCS import did not persist odcsQualityRules");
    assertFalse(
        nullOrEmpty(imported.getOdcsElementExtensions()),
        "ODCS import did not persist odcsElementExtensions");

    // Re-importing in replace mode with a document that declares neither is the documented way to
    // clear the passthrough, and is the only write path that still can. The document is identical
    // to the imported one apart from the passthrough, so nothing else can drive the write.
    ODCSDataContract stripped = new ODCSDataContract();
    stripped.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    stripped.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    stripped.setId(imported.getId().toString());
    stripped.setName(imported.getName());
    stripped.setVersion("1.0.0");
    stripped.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription sameDescription = new ODCSDescription();
    sameDescription.setPurpose("Contract imported from ODCS");
    stripped.setDescription(sameDescription);

    ODCSSchemaElement plainEmail = new ODCSSchemaElement();
    plainEmail.setName("email");
    plainEmail.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);
    tableObject.setProperties(List.of(plainEmail));
    stripped.setSchema(List.of(tableObject));

    SdkClients.adminClient()
        .dataContracts()
        .createOrUpdateFromODCS(stripped, table.getId(), "table", "replace");

    DataContract refetched =
        SdkClients.adminClient().dataContracts().getByName(imported.getFullyQualifiedName());
    assertTrue(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "PUT /odcs?mode=replace did not clear odcsQualityRules");
    assertTrue(
        nullOrEmpty(refetched.getOdcsElementExtensions()),
        "PUT /odcs?mode=replace did not clear odcsElementExtensions");
    assertNull(
        SdkClients.adminClient().dataContracts().get(contractId, "sla").getSla(),
        "PUT /odcs?mode=replace did not clear the SLA");
  }

  @Test
  void testExplicitEmptyPassthroughOverPutClears(TestNamespace ns) {
    Table table = createTable(ns);
    DataContract imported = importODCSWithPassthrough(ns, table);
    assertFalse(
        nullOrEmpty(imported.getOdcsQualityRules()),
        "ODCS import did not persist odcsQualityRules");
    assertFalse(
        nullOrEmpty(imported.getOdcsElementExtensions()),
        "ODCS import did not persist odcsElementExtensions");

    // Omitting the passthrough carries it forward; sending it empty is how a client that does know
    // about it asks for it to be dropped.
    CreateDataContract clear =
        new CreateDataContract()
            .withName(imported.getName())
            .withEntity(table.getEntityReference())
            .withDescription(imported.getDescription())
            .withEntityStatus(imported.getEntityStatus())
            .withOdcsQualityRules(List.of())
            .withOdcsElementExtensions(List.of());
    SdkClients.adminClient().dataContracts().createOrUpdate(clear);

    DataContract refetched =
        SdkClients.adminClient().dataContracts().getByName(imported.getFullyQualifiedName());
    assertTrue(
        nullOrEmpty(refetched.getOdcsQualityRules()),
        "An explicitly empty odcsQualityRules did not clear the stored rules");
    assertTrue(
        nullOrEmpty(refetched.getOdcsElementExtensions()),
        "An explicitly empty odcsElementExtensions did not clear the stored extensions");
  }

  /** Malformed YAML is rejected before the target entity is looked up. */
  @Test
  void testImportFromODCSYamlInvalid() {
    String invalidYaml = "this is not valid yaml: [[[";

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(invalidYaml, UUID.randomUUID(), "table"));

    assertEquals(400, error.getStatusCode(), error::getMessage);
  }

  @Test
  void testImportODCSWithNonExistentEntity() {
    UUID nonExistentId = UUID.randomUUID();

    String validYaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: orphan-contract
        name: Orphan Contract
        version: "1.0.0"
        status: active
        """;

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(validYaml, nonExistentId, "table"));

    assertEquals(404, error.getStatusCode(), error::getMessage);
  }

  /**
   * A merge-mode PUT keeps the contract's identity and everything the update omits (the schema, its
   * quality rules and the SLA), and takes the update's description.
   */
  @Test
  void testODCSYamlMergeKeepsWhatTheUpdateOmits(TestNamespace ns) {
    Table table = createTable(ns);
    String initialYaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: '1.0.0'
        status: draft
        description:
          purpose: Initial contract
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: id
                logicalType: integer
                quality:
                  - name: id_not_null
                    type: library
                    metric: nullValues
                    mustBe: 0
        slaProperties:
          - property: freshness
            value: '12'
            unit: hour
        """
            .formatted(UUID.randomUUID(), ns.prefix("yaml_merge_test"), table.getName());
    DataContract created =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(initialYaml, table.getId(), "table", "merge", false);
    String updateYaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: '2.0.0'
        status: active
        description:
          purpose: Updated via merge mode
        """
            .formatted(UUID.randomUUID(), ns.prefix("yaml_merge_different_name"));

    DataContract merged =
        SdkClients.adminClient()
            .dataContracts()
            .createOrUpdateFromODCSYaml(updateYaml, table.getId(), "table", "merge", false);

    assertEquals(created.getId(), merged.getId());
    assertEquals(created.getName(), merged.getName());
    assertEquals(created.getFullyQualifiedName(), merged.getFullyQualifiedName());
    assertEquals("Updated via merge mode", merged.getDescription());
    assertEquals(List.of("id"), merged.getSchema().stream().map(Column::getName).toList());
    assertEquals(
        List.of("id_not_null"),
        listOrEmpty(merged.getOdcsQualityRules()).stream().map(ODCSQualityRule::getName).toList());
    assertEquals(
        new RefreshFrequency().withInterval(12).withUnit(RefreshFrequency.Unit.HOUR),
        SdkClients.adminClient()
            .dataContracts()
            .get(merged.getId().toString(), "sla")
            .getSla()
            .getRefreshFrequency());
  }

  @Test
  void testValidateODCSYamlPartiallyValidSchema(TestNamespace ns) {
    // Create table with some matching columns
    Table table =
        createTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255),
                new Column()
                    .withName("email")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // Schema has some valid and some invalid columns
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("validate_partial")
            + "\n"
            + "name: "
            + ns.prefix("validate_partial")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "  - name: name\n"
            + "    logicalType: string\n"
            + "  - name: nonexistent_field\n"
            + "    logicalType: string\n";

    ContractValidation validation =
        SdkClients.adminClient()
            .dataContracts()
            .validateODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(validation);
    assertFalse(validation.getValid());
    assertNotNull(validation.getSchemaValidation());
    assertEquals(3, validation.getSchemaValidation().getTotal());
    assertEquals(2, validation.getSchemaValidation().getPassed());
    assertEquals(1, validation.getSchemaValidation().getFailed());
    assertNotNull(validation.getSchemaValidation().getFailedFields());
    assertEquals(1, validation.getSchemaValidation().getFailedFields().size());
    assertTrue(validation.getSchemaValidation().getFailedFields().contains("nonexistent_field"));
    assertFalse(validation.getOdcsImportReport().getCanImport());
    assertTrue(
        validation.getOdcsImportReport().getIssues().stream()
            .anyMatch(
                issue ->
                    issue.getSeverity() == ODCSImportIssueSeverity.BLOCKING
                        && issue.getMessage().contains("nonexistent_field")),
        () -> validation.getOdcsImportReport().getIssues().toString());
  }

  /** The preview rejects malformed YAML with 400 rather than reporting it. */
  @Test
  void testValidateODCSYamlInvalidYamlSyntax() {
    String invalidYaml = "apiVersion: v3.1.0\n  invalid yaml: [\n";

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .validateODCSYaml(invalidYaml, UUID.randomUUID(), "table"));

    assertEquals(400, error.getStatusCode(), error::getMessage);
  }

  @Test
  void testImportODCSWithVeryLongContractName(TestNamespace ns) {
    Table table = createTable(ns);

    // Create a contract name longer than 500 characters
    StringBuilder longNameBuilder = new StringBuilder(ns.prefix("long_name_"));
    while (longNameBuilder.length() < 520) {
      longNameBuilder.append("a");
    }
    String longName = longNameBuilder.toString();

    assertTrue(longName.length() > 500, "Contract name should be longer than 500 characters");

    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(longName);
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription desc = new ODCSDescription();
    desc.setPurpose("Contract with very long name exceeding 500 characters");
    odcs.setDescription(desc);

    // This should either succeed or throw an appropriate validation error
    // Depending on the backend validation rules
    try {
      DataContract imported =
          SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

      assertNotNull(imported);
      // If import succeeds, verify the name is preserved or truncated appropriately
      assertNotNull(imported.getName());
    } catch (OpenMetadataException e) {
      // Validation for oversized names may surface as a specific field error or as a
      // generic server-side rejection depending on where the constraint is enforced.
      String msg = e.getMessage().toLowerCase();
      assertTrue(
          msg.contains("name")
              || msg.contains("length")
              || msg.contains("character")
              || msg.contains("valid")
              || msg.contains("unexpected")
              || msg.contains("request"),
          "Exception should indicate validation issue: " + e.getMessage());
    }
  }

  @Test
  void testImportODCSWithDuplicateColumnNames(TestNamespace ns) {
    Table table =
        createTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("name")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // ODCS schema with duplicate column names
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("duplicate_columns"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);

    java.util.List<ODCSSchemaElement> properties = new java.util.ArrayList<>();

    // First 'id' column
    ODCSSchemaElement idCol1 = new ODCSSchemaElement();
    idCol1.setName("id");
    idCol1.setLogicalType(ODCSSchemaElement.LogicalType.INTEGER);
    idCol1.setDescription("First ID column");
    properties.add(idCol1);

    // Duplicate 'id' column with different type
    ODCSSchemaElement idCol2 = new ODCSSchemaElement();
    idCol2.setName("id");
    idCol2.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    idCol2.setDescription("Duplicate ID column");
    properties.add(idCol2);

    // Normal column
    ODCSSchemaElement nameCol = new ODCSSchemaElement();
    nameCol.setName("name");
    nameCol.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    properties.add(nameCol);

    tableObject.setProperties(properties);
    odcs.setSchema(List.of(tableObject));

    // Import should either fail with validation error or handle duplicates appropriately
    try {
      DataContract imported =
          SdkClients.adminClient().dataContracts().importFromODCS(odcs, table.getId(), "table");

      // If import succeeds, verify how duplicates were handled
      assertNotNull(imported);
      assertNotNull(imported.getSchema());
      // Should either deduplicate or preserve all entries
      assertTrue(
          imported.getSchema().size() >= 2, "Schema should have at least the unique columns");
    } catch (OpenMetadataException e) {
      // If validation fails for duplicates, that's also acceptable behavior
      assertTrue(
          e.getMessage().toLowerCase().contains("duplicate")
              || e.getMessage().toLowerCase().contains("unique")
              || e.getMessage().toLowerCase().contains("already exists"),
          "Exception should indicate duplicate column issue: " + e.getMessage());
    }
  }

  @Test
  void testValidateODCSWithDuplicateColumnNames(TestNamespace ns) {
    Table table =
        createTable(
            ns,
            List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column()
                    .withName("email")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withDataLength(255)));

    // YAML with duplicate column names
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + ns.prefix("dup_col_validate")
            + "\n"
            + "name: "
            + ns.prefix("dup_col_validate")
            + "\n"
            + "version: '1.0.0'\n"
            + "status: active\n"
            + "schema:\n"
            + "  - name: id\n"
            + "    logicalType: integer\n"
            + "  - name: id\n"
            + "    logicalType: string\n"
            + "  - name: email\n"
            + "    logicalType: string\n";

    // Validation should handle duplicate column names
    try {
      ContractValidation validation =
          SdkClients.adminClient()
              .dataContracts()
              .validateODCSYaml(yamlContent, table.getId(), "table");

      assertNotNull(validation);
      assertNotNull(validation.getSchemaValidation());
      // The validation counts may vary based on how duplicates are handled
      assertTrue(
          validation.getSchemaValidation().getTotal() >= 2,
          "Should validate at least the unique columns");
    } catch (OpenMetadataException e) {
      // If validation rejects duplicates, that's acceptable
      assertTrue(
          e.getMessage().toLowerCase().contains("duplicate")
              || e.getMessage().toLowerCase().contains("parse")
              || e.getMessage().toLowerCase().contains("invalid"),
          "Exception should indicate validation issue: " + e.getMessage());
    }
  }

  @Test
  void testImportModifyExportRoundTrip(TestNamespace ns) {
    List<Column> tableColumns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("email").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column().withName("created_at").withDataType(ColumnDataType.TIMESTAMP));
    Table table = createTable(ns, tableColumns);

    String contractName = ns.prefix("import_modify_export");
    String yamlContent =
        "apiVersion: v3.1.0\n"
            + "kind: DataContract\n"
            + "id: "
            + UUID.randomUUID()
            + "\n"
            + "name: "
            + contractName
            + "\n"
            + "version: \"1.0.0\"\n"
            + "status: draft\n"
            + "description:\n"
            + "  purpose: Original purpose from ODCS import\n"
            + "schema:\n"
            + "  - name: "
            + table.getName()
            + "\n"
            + "    logicalType: object\n"
            + "    properties:\n"
            + "      - name: id\n"
            + "        logicalType: long\n"
            + "        description: Primary identifier\n"
            + "      - name: name\n"
            + "        logicalType: string\n"
            + "        description: User name\n";

    DataContract imported =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yamlContent, table.getId(), "table");

    assertNotNull(imported);
    assertEquals(contractName, imported.getName());
    assertEquals(EntityStatus.DRAFT, imported.getEntityStatus());
    assertEquals(2, imported.getSchema().size());

    imported.setDescription("Updated description via UI");

    imported.setEntityStatus(EntityStatus.APPROVED);

    List<Column> updatedSchema =
        List.of(
            new Column()
                .withName("id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Primary identifier - updated"),
            new Column()
                .withName("name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("User name"),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("User email address - added via UI"));
    imported.setSchema(updatedSchema);

    ContractSLA sla = new ContractSLA();
    org.openmetadata.schema.api.data.RefreshFrequency rf =
        new org.openmetadata.schema.api.data.RefreshFrequency();
    rf.setInterval(24);
    rf.setUnit(org.openmetadata.schema.api.data.RefreshFrequency.Unit.HOUR);
    sla.setRefreshFrequency(rf);

    org.openmetadata.schema.api.data.MaxLatency ml =
        new org.openmetadata.schema.api.data.MaxLatency();
    ml.setValue(2);
    ml.setUnit(org.openmetadata.schema.api.data.MaxLatency.Unit.HOUR);
    sla.setMaxLatency(ml);
    imported.setSla(sla);

    DataContract updated =
        SdkClients.adminClient().dataContracts().update(imported.getId().toString(), imported);

    assertNotNull(updated);
    assertEquals("Updated description via UI", updated.getDescription());
    assertEquals(EntityStatus.APPROVED, updated.getEntityStatus());
    assertEquals(3, updated.getSchema().size());
    assertNotNull(updated.getSla());

    String exportedYaml =
        SdkClients.adminClient().dataContracts().exportToODCSYaml(updated.getId());

    assertNotNull(exportedYaml);
    assertTrue(exportedYaml.contains("v3.1.0"));
    assertTrue(exportedYaml.contains(contractName));

    assertTrue(
        exportedYaml.contains("active"), "Export should reflect APPROVED status as 'active'");

    assertTrue(exportedYaml.contains("email"), "Export should contain newly added 'email' column");

    assertTrue(
        exportedYaml.contains("freshness") || exportedYaml.contains("slaProperties"),
        "Export should contain SLA properties added via UI");

    ODCSDataContract exportedOdcs =
        SdkClients.adminClient().dataContracts().exportToODCS(updated.getId());

    assertNotNull(exportedOdcs);
    assertEquals(ODCSDataContract.OdcsStatus.ACTIVE, exportedOdcs.getStatus());

    assertNotNull(exportedOdcs.getSchema());
    assertEquals(1, exportedOdcs.getSchema().size());
    ODCSSchemaElement tableObject = exportedOdcs.getSchema().get(0);
    assertEquals(ODCSSchemaElement.LogicalType.OBJECT, tableObject.getLogicalType());
    assertNotNull(tableObject.getProperties());
    assertEquals(3, tableObject.getProperties().size());

    boolean hasEmail =
        tableObject.getProperties().stream().anyMatch(p -> "email".equals(p.getName()));
    assertTrue(hasEmail, "Exported schema should contain 'email' column added via UI");

    assertNotNull(exportedOdcs.getSlaProperties());
    assertFalse(exportedOdcs.getSlaProperties().isEmpty(), "Export should contain SLA properties");

    boolean hasFreshness =
        exportedOdcs.getSlaProperties().stream().anyMatch(p -> "freshness".equals(p.getProperty()));
    assertTrue(hasFreshness, "Export should contain freshness SLA added via UI");

    boolean hasLatency =
        exportedOdcs.getSlaProperties().stream().anyMatch(p -> "latency".equals(p.getProperty()));
    assertTrue(hasLatency, "Export should contain latency SLA added via UI");
  }

  @Test
  void testODCSImportPointsTheSlaElementAtTheTableColumn(TestNamespace ns) {
    Table table = createTable(ns, qualityRuleColumns());
    String yaml =
        """
        apiVersion: v3.1.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        slaProperties:
          - property: freshness
            value: 1
            unit: d
            element: %s.UPDATED_AT
        """
            .formatted(
                ns.prefix("odcs_sla_element"), ns.prefix("odcs_sla_element"), table.getName());

    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .importFromODCSYaml(yaml, table.getId(), "table", false);

    assertEquals(table.getFullyQualifiedName() + ".updated_at", contract.getSla().getColumnName());
    ODCSDataContract exported =
        SdkClients.adminClient().dataContracts().exportToODCS(contract.getId());
    assertEquals("updated_at", exported.getSlaProperties().getFirst().getElement());
  }

  @Test
  void testImportODCSRejectsUnregisteredPublishedProfiles(TestNamespace ns) {
    Table table = createTable(ns, qualityRuleColumns());
    String yaml =
        """
        apiVersion: v3.2.0
        kind: DataContract
        id: %s
        name: %s
        version: "1.0.0"
        status: active
        schema:
          - name: %s
            logicalType: object
            properties:
              - name: id
                logicalType: vector
                physicalType: BIGINT
        slaProperties:
          - property: freshness
            value: 30
            unit: minutes
          - property: latency
            value: 30
            unit: minutes
        """
            .formatted(UUID.randomUUID(), ns.prefix("odcs_v32"), table.getName());

    ContractValidation validation =
        SdkClients.adminClient().dataContracts().validateODCSYaml(yaml, table.getId(), "table");
    assertFalse(validation.getOdcsImportReport().getCanImport());
    assertTrue(
        validation.getOdcsImportReport().getIssues().getFirst().getMessage().contains("v3.2.0"));
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .dataContracts()
                    .importFromODCSYaml(yaml, table.getId(), "table"));
    assertEquals(400, error.getStatusCode());
    assertThrows(
        OpenMetadataException.class,
        () -> SdkClients.adminClient().dataContracts().getByEntityId(table.getId(), "table"));
  }

  @Test
  void testValidateODCSYamlBlocksWhenTestCasesCannotBeCreated(TestNamespace ns) {
    Table table = createTable(ns, qualityRuleColumns());
    OpenMetadataClient contractAuthor = contractAuthorWithoutTestPermissions(ns);
    String yaml = odcsWithQualityRules(ns.prefix("odcs_report_perm"), table.getName());

    ODCSImportReport withTests =
        contractAuthor
            .dataContracts()
            .validateODCSYaml(yaml, table.getId(), "table")
            .getOdcsImportReport();
    ODCSImportReport withoutTests =
        contractAuthor
            .dataContracts()
            .validateODCSYaml(yaml, table.getId(), "table", false)
            .getOdcsImportReport();

    assertFalse(withTests.getCanCreateTestCases());
    assertFalse(withTests.getCanImport());
    assertEquals(ODCSImportIssueSeverity.BLOCKING, withTests.getIssues().getFirst().getSeverity());
    assertTrue(
        withTests.getQualityRules().stream()
            .noneMatch(rule -> rule.getOutcome() == ODCSQualityRuleOutcome.Outcome.TEST_CASE));
    assertTrue(withoutTests.getCanImport());
  }

  private Table createTable(TestNamespace ns) {
    return createTable(
        ns,
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
            new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255),
            new Column()
                .withName("email")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)));
  }

  /** A table of the shared schema; the short id keeps parameterized cases apart. */
  private Table createTable(TestNamespace ns, List<Column> columns) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix("table_" + ns.uniqueShortId()))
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

  private static void assertEveryOdcsWriteRouteRejects(
      OpenMetadataClient client, Table table, String yaml) throws Exception {
    JsonNode json = new YAMLMapper().readTree(yaml);
    String jsonType = "application/json";
    String yamlType = "application/yaml";
    assertOdcsWriteRejected(client, table, HttpMethod.POST, "/odcs", json, jsonType);
    assertOdcsWriteRejected(client, table, HttpMethod.PUT, "/odcs", json, jsonType);
    assertOdcsWriteRejected(client, table, HttpMethod.POST, "/odcs/yaml", yaml, yamlType);
    assertOdcsWriteRejected(client, table, HttpMethod.PUT, "/odcs/yaml", yaml, yamlType);
  }

  private static void assertOdcsWriteRejected(
      OpenMetadataClient client,
      Table table,
      HttpMethod method,
      String route,
      Object body,
      String contentType) {
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(
                        method,
                        "/v1/dataContracts" + route,
                        body,
                        DataContract.class,
                        RequestOptions.builder()
                            .queryParam("entityId", table.getId().toString())
                            .queryParam("entityType", "table")
                            .queryParam("createTestCases", "true")
                            .header("Content-Type", contentType)
                            .build()),
            method + " " + route);
    assertEquals(400, error.getStatusCode(), method + " " + route);
  }

  private static void assertNothingImported(
      OpenMetadataClient client, Table table, String testCaseFqn) {
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> client.dataContracts().getByEntityId(table.getId(), "table"))
            .getStatusCode());
    assertEquals(
        404,
        assertThrows(OpenMetadataException.class, () -> client.testCases().getByName(testCaseFqn))
            .getStatusCode());
  }

  private static void assertNativeNestedArraySchema(DataContract contract) {
    Column outer = contract.getSchema().getFirst();
    Column nested = outer.getChildren().getFirst();
    assertEquals("items", outer.getName());
    assertEquals(ColumnDataType.ARRAY, outer.getDataType());
    assertEquals(ColumnDataType.STRUCT, outer.getArrayDataType());
    assertEquals("nested", nested.getName());
    assertEquals(ColumnDataType.ARRAY, nested.getDataType());
    assertEquals(ColumnDataType.STRUCT, nested.getArrayDataType());
    assertEquals("sku.code", nested.getChildren().getFirst().getName());
    assertEquals(ColumnDataType.VARCHAR, nested.getChildren().getFirst().getDataType());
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

  private DataContract importODCSWithPassthrough(TestNamespace ns, Table table) {
    return SdkClients.adminClient()
        .dataContracts()
        .importFromODCS(passthroughDocument(ns, table), table.getId(), "table", false);
  }

  private static ODCSDataContract passthroughDocument(TestNamespace ns, Table table) {
    ODCSDataContract odcs = new ODCSDataContract();
    odcs.setApiVersion(ODCSDataContract.OdcsApiVersion.V_3_1_0);
    odcs.setKind(ODCSDataContract.OdcsKind.DATA_CONTRACT);
    odcs.setId(UUID.randomUUID().toString());
    odcs.setName(ns.prefix("odcs_passthrough"));
    odcs.setVersion("1.0.0");
    odcs.setStatus(ODCSDataContract.OdcsStatus.ACTIVE);

    ODCSDescription description = new ODCSDescription();
    description.setPurpose("Contract imported from ODCS");
    odcs.setDescription(description);

    ODCSAuthoritativeDefinition glossaryLink = new ODCSAuthoritativeDefinition();
    glossaryLink.setUrl(URI.create("http://localhost:8585/glossary/Finance-Glossary.Email"));
    glossaryLink.setType("businessDefinition");

    ODCSSchemaElement emailProperty = new ODCSSchemaElement();
    emailProperty.setName("email");
    emailProperty.setLogicalType(ODCSSchemaElement.LogicalType.STRING);
    emailProperty.setAuthoritativeDefinitions(List.of(glossaryLink));
    emailProperty.setTransformSourceObjects(List.of("[cdc.cds.CONTACT].[$.data.EMAIL]"));

    ODCSQualityRule emailNotNull = new ODCSQualityRule();
    emailNotNull.setName("email_not_null");
    emailNotNull.setType(ODCSQualityRule.Type.LIBRARY);
    emailNotNull.setMetric(ODCSQualityRule.OdcsQualityMetric.NULL_VALUES);
    emailNotNull.setMustBe(0.0);
    emailProperty.setQuality(List.of(emailNotNull));

    ODCSSchemaElement tableObject = new ODCSSchemaElement();
    tableObject.setName(table.getName());
    tableObject.setLogicalType(ODCSSchemaElement.LogicalType.OBJECT);
    tableObject.setProperties(List.of(emailProperty));
    tableObject.setPrimaryKey(null);
    tableObject.setPrimaryKeyPosition(null);
    tableObject.setRequired(null);
    tableObject.setUnique(null);
    tableObject.setPartitionKeyPosition(null);
    odcs.setSchema(List.of(tableObject));
    return odcs;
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

  private static OpenMetadataClient contractAuthorWithoutTestPermissions(TestNamespace ns) {
    return userAllowedTo(
        ns,
        "contract_author",
        allow(
            "contracts",
            "dataContract",
            MetadataOperation.CREATE,
            MetadataOperation.EDIT_ALL,
            MetadataOperation.VIEW_ALL));
  }

  private static Rule allow(String name, String resource, MetadataOperation... operations) {
    return new Rule()
        .withName(name)
        .withResources(List.of(resource))
        .withOperations(List.of(operations))
        .withEffect(Rule.Effect.ALLOW);
  }

  /** A user whose only role allows viewing everything plus the given rules. */
  private static OpenMetadataClient userAllowedTo(TestNamespace ns, String kind, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    List<Rule> policyRules = new ArrayList<>(List.of(rules));
    policyRules.add(allow("view", "all", MetadataOperation.VIEW_ALL));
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
