package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.ai.Env;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.automations.TestServiceConnectionRequest;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.MetricGroup;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.DbtPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtGCSConfig;
import org.openmetadata.schema.security.credentials.GCPCredentials;
import org.openmetadata.schema.security.credentials.GCPValues;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.TestSuiteConnection;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.Permission.Access;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableJoins;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.AbstractNativeApplication;
import org.openmetadata.service.jdbi3.DatabaseServiceRepository;
import org.openmetadata.service.jdbi3.TestSuiteRepository;
import org.openmetadata.service.resources.ai.AISkillVisibility;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class McpResponseUtilsTest {

  @Test
  void anEntityTypeWithoutItsOwnMaskerHasItsStoredSecretValuesMasked() {
    App app =
        new App()
            .withName("probe-app")
            .withDescription("Calls an external service")
            .withPrivateConfiguration(
                Map.of(
                    "token",
                    "fernet:gAAAAABstoredCiphertext",
                    "nested",
                    Map.of("reference", "secret:/cluster/app/probe-app/key"),
                    "headers",
                    List.of("fernet:gAAAAABheader", "secret:cluster-app-probe-key"),
                    "plain",
                    "visible",
                    "note",
                    "secret: see the policy page",
                    "label",
                    "fernet: not a token"));

    Map<String, Object> masked = JsonUtils.getMap(McpResponseUtils.maskSecrets(app));

    Map<?, ?> config = (Map<?, ?>) masked.get("privateConfiguration");
    assertEquals("*********", config.get("token"));
    assertEquals("*********", ((Map<?, ?>) config.get("nested")).get("reference"));
    assertEquals(List.of("*********", "*********"), config.get("headers"));
    assertEquals("visible", config.get("plain"));
    assertEquals("secret: see the policy page", config.get("note"));
    assertEquals("fernet: not a token", config.get("label"));
    assertEquals("Calls an external service", masked.get("description"));
  }

  @Test
  void anEntityWithNoStoredSecretValueIsReturnedAsIs() {
    Glossary glossary = new Glossary().withName("finance").withDescription("Plain text");

    assertSame(glossary, McpResponseUtils.maskSecrets(glossary));
  }

  private static final String STORED_SECRET = "fernet:stored-ciphertext";
  private static final String MUST_NOT_MUTATE =
      "masking must not mutate the entity the repository returned";

  @Test
  void readsMaskMcpServerConnectionsWithoutMutatingStoredEntities() {
    final McpServer server =
        new McpServer()
            .withName("mcp")
            .withConnectionConfig(
                new McpConnectionConfig()
                    .withUrl(STORED_SECRET)
                    .withArgs(List.of(STORED_SECRET))
                    .withEnv(new Env().withAdditionalProperty("SETTING", STORED_SECRET)))
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName("connectionConfig")
                                .withOldValue(STORED_SECRET)
                                .withNewValue(STORED_SECRET))));
    final String original = JsonUtils.pojoToJson(server);

    final McpServer masked = (McpServer) McpResponseUtils.maskSecrets(server);

    assertFalse(JsonUtils.pojoToJson(masked).contains(STORED_SECRET));
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, masked.getConnectionConfig().getUrl());
    assertEquals(original, JsonUtils.pojoToJson(server), MUST_NOT_MUTATE);
  }

  private static Glossary buildGlossary() {
    Glossary glossary = new Glossary();
    glossary.setName("BusinessGlossary");
    glossary.setVersion(1.0);
    glossary.setUpdatedBy("x");
    glossary.setDeleted(false);
    return glossary;
  }

  private static Glossary patchedGlossary() {
    Glossary glossary = buildGlossary();
    glossary.setVersion(1.3);
    glossary.setChangeDescription(
        new ChangeDescription()
            .withFieldsUpdated(List.of(new FieldChange().withName("description")))
            .withFieldsAdded(List.of(new FieldChange().withName("tags"))));
    return glossary;
  }

  @Test
  void skillPatchConfirmationReportsOnlySchemaFieldNamesAndVisibleValues() {
    final var caller = mock(SecurityContext.class);
    final var admin = new SubjectContext(new User().withName("admin").withIsAdmin(true), null);
    final var history =
        new ChangeDescription()
            .withFieldsAdded(
                List.of(new FieldChange().withName("files.private-path").withNewValue("file-body")))
            .withFieldsUpdated(
                List.of(
                    new FieldChange().withName("description").withOldValue("old-description"),
                    new FieldChange().withName("instructions").withOldValue("former-body")))
            .withFieldsDeleted(List.of(new FieldChange().withName("unrecognized-private-field")));
    final var skill =
        new AISkill()
            .withName("review")
            .withId(UUID.randomUUID())
            .withDescription("Revised metadata")
            .withInstructions("working-body")
            .withFiles(List.of(new AISkillFile().withPath("private-path").withContent("file-body")))
            .withChangeDescription(history)
            .withIncrementalChangeDescription(history);
    try (var auth = mockStatic(DefaultAuthorizer.class)) {
      auth.when(() -> DefaultAuthorizer.getSubjectContext(caller)).thenReturn(admin);
      final var visible = CommonUtils.withVisibleEvidence(skill, mock(Authorizer.class), caller);
      final var confirmation =
          McpResponseUtils.compactPatch(visible, Entity.AI_SKILL, EventType.ENTITY_UPDATED);
      assertEquals(List.of("files", "description", "instructions"), confirmation.get("changed"));
      assertEquals("Revised metadata", confirmation.get("description"));
      assertFalse(confirmation.containsKey("instructions"));
      assertFalse(confirmation.containsKey("files"));
      final var serialized = JsonUtils.pojoToJson(visible);
      for (final String value :
          List.of(
              "former-body",
              "working-body",
              "old-description",
              "private-path",
              "file-body",
              "unrecognized-private-field")) {
        assertFalse(serialized.contains(value), serialized);
      }
      assertFalse(
          McpResponseUtils.compactPatch(visible, Entity.AI_SKILL, EventType.ENTITY_NO_CHANGE)
              .containsKey("changed"));
      final var editor = new SubjectContext(new User().withName("editor").withIsAdmin(false), null);
      auth.when(() -> DefaultAuthorizer.getSubjectContext(caller)).thenReturn(editor);
      final var restricted =
          AISkillVisibility.metadataCopy(skill, mock(ViewPermissionFilter.class), caller);
      assertEquals(
          List.of("description"),
          McpResponseUtils.compactPatch(restricted, Entity.AI_SKILL, EventType.ENTITY_UPDATED)
              .get("changed"));
      assertSame(history, skill.getChangeDescription());
      assertEquals("working-body", skill.getInstructions());
    }
  }

  @Test
  void writeResponsesMaskWorkflowSinkSecrets() {
    var workflow = GetEntityToolTest.gitSinkWorkflow("gitExport");
    workflow.setChangeDescription(
        new ChangeDescription().withFieldsUpdated(List.of(new FieldChange().withName("nodes"))));

    Map<String, Object> doc =
        McpResponseUtils.compactPatch(
            workflow, Entity.WORKFLOW_DEFINITION, EventType.ENTITY_UPDATED);

    var sinkConfig = JsonUtils.valueToTree(doc).at("/nodes/0/config/sinkConfig");
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, sinkConfig.at("/credentials/token").asText());
    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK, sinkConfig.at("/signingKey/privateKey").asText());
    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK, sinkConfig.at("/signingKey/passphrase").asText());
    assertTrue(
        JsonUtils.pojoToJson(workflow).contains(GetEntityToolTest.GIT_TOKEN),
        "masking must not mutate the entity the repository returned");
  }

  @Test
  void readsMaskServiceConnectionPasswords() {
    String storedPassword = "fernet:stored-ciphertext";
    DatabaseService service =
        new DatabaseService()
            .withName("mysqlService")
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new MysqlConnection()
                            .withHostPort("localhost:3306")
                            .withUsername("test")
                            .withAuthType(new basicAuth().withPassword(storedPassword))));
    DatabaseServiceRepository repository = mock(DatabaseServiceRepository.class);
    when(repository.getServiceType()).thenReturn(ServiceType.DATABASE);
    EntityMaskerFactory.createEntityMasker();
    EntityInterface<?> masked;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities
          .when(() -> Entity.getEntityTypeFromObject(service))
          .thenReturn(Entity.DATABASE_SERVICE);
      entities
          .when(() -> Entity.getEntityRepository(Entity.DATABASE_SERVICE))
          .thenReturn(repository);
      masked = McpResponseUtils.maskSecrets(service);
    }

    var config = JsonUtils.valueToTree(masked).at("/connection/config");
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, config.at("/authType/password").asText());
    assertEquals("localhost:3306", config.at("/hostPort").asText());
    assertTrue(
        JsonUtils.pojoToJson(service).contains(storedPassword),
        "masking must not mutate the entity the repository returned");
  }

  @Test
  void readsMaskIngestionPipelineSourceConfigSecrets() {
    IngestionPipeline pipeline =
        new IngestionPipeline()
            .withName("dbtPipeline")
            .withPipelineType(PipelineType.DBT)
            .withSourceConfig(
                new SourceConfig()
                    .withConfig(
                        new DbtPipeline()
                            .withDbtConfigSource(
                                new DbtGCSConfig()
                                    .withDbtSecurityConfig(
                                        new GCPCredentials()
                                            .withGcpConfig(
                                                new GCPValues().withPrivateKey(STORED_SECRET))))));
    EntityMaskerFactory.createEntityMasker();

    var masked = JsonUtils.valueToTree(McpResponseUtils.maskSecrets(pipeline));

    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        masked
            .at("/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/gcpConfig/privateKey")
            .asText());
    assertTrue(JsonUtils.pojoToJson(pipeline).contains(STORED_SECRET), MUST_NOT_MUTATE);
  }

  @Test
  void readsLeaveOutApplicationPipelineConfig() {
    IngestionPipeline pipeline =
        new IngestionPipeline()
            .withName("exporter")
            .withPipelineType(PipelineType.APPLICATION)
            .withSourceConfig(
                new SourceConfig()
                    .withConfig(
                        new ApplicationPipeline()
                            .withSourcePythonClass("exporter.App")
                            .withAppConfig(Map.of("password", STORED_SECRET))
                            .withAppPrivateConfig(Map.of("token", STORED_SECRET))));
    EntityMaskerFactory.createEntityMasker();

    JsonNode masked = JsonUtils.valueToTree(McpResponseUtils.maskSecrets(pipeline));

    assertEquals("exporter.App", masked.at("/sourceConfig/config/sourcePythonClass").asText());
    assertTrue(masked.at("/sourceConfig/config/appConfig").isMissingNode(), masked.toString());
    assertTrue(
        masked.at("/sourceConfig/config/appPrivateConfig").isMissingNode(), masked.toString());
    assertTrue(JsonUtils.pojoToJson(pipeline).contains(STORED_SECRET), MUST_NOT_MUTATE);
  }

  @Test
  void readsMaskApplicationConfigurationSecrets() {
    App app =
        new App()
            .withName("exporter")
            .withClassName(AbstractNativeApplication.class.getName())
            .withAppConfiguration(
                Map.of("connectionConfig", Map.of("account", "acme", "password", STORED_SECRET)));

    JsonNode masked = JsonUtils.valueToTree(McpResponseUtils.maskSecrets(app));

    assertEquals("acme", masked.at("/appConfiguration/connectionConfig/account").asText());
    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        masked.at("/appConfiguration/connectionConfig/password").asText());
    assertTrue(JsonUtils.pojoToJson(app).contains(STORED_SECRET), MUST_NOT_MUTATE);
  }

  @Test
  void readsMaskEveryValueOfAnAppThatCannotBeBuilt() {
    App app =
        new App()
            .withName("exporter")
            .withClassName("org.example.ExporterApp")
            .withAppConfiguration(Map.of("connectionConfig", Map.of("account", "acme")));

    JsonNode masked = JsonUtils.valueToTree(McpResponseUtils.maskSecrets(app));

    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        masked.at("/appConfiguration/connectionConfig/account").asText());
  }

  @Test
  void dropsMetricGroupMembers() {
    MetricGroup group =
        new MetricGroup()
            .withName("revenue")
            .withMetrics(
                List.of(
                    new EntityReference()
                        .withId(UUID.randomUUID())
                        .withType("metric")
                        .withName("hidden_margin")));

    MetricGroup masked = (MetricGroup) McpResponseUtils.maskSecrets(group);

    assertNull(masked.getMetrics());
    assertNotNull(group.getMetrics(), MUST_NOT_MUTATE);
  }

  @Test
  void readsDropUserAuthenticationMechanism() {
    User bot =
        new User()
            .withName("ingestion-bot")
            .withIsBot(true)
            .withAuthenticationMechanism(
                new AuthenticationMechanism()
                    .withAuthType(AuthenticationMechanism.AuthType.JWT)
                    .withConfig(new JWTAuthMechanism().withJWTToken(STORED_SECRET)));

    User masked = (User) McpResponseUtils.maskSecrets(bot);

    assertNull(masked.getAuthenticationMechanism());
    assertNotNull(bot.getAuthenticationMechanism(), MUST_NOT_MUTATE);
  }

  @Test
  void readsMaskAutomationsWorkflowRequest() {
    Workflow workflow =
        new Workflow()
            .withName("testConnection")
            .withRequest(
                new TestServiceConnectionRequest()
                    .withConnection(
                        new DatabaseConnection()
                            .withConfig(
                                new MysqlConnection()
                                    .withAuthType(new basicAuth().withPassword(STORED_SECRET))))
                    .withServiceType(ServiceType.DATABASE)
                    .withConnectionType("Mysql"));
    EntityMaskerFactory.createEntityMasker();

    var masked = JsonUtils.valueToTree(McpResponseUtils.maskSecrets(workflow));

    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        masked.at("/request/connection/config/authType/password").asText());
    assertTrue(JsonUtils.pojoToJson(workflow).contains(STORED_SECRET), MUST_NOT_MUTATE);
  }

  @Test
  void readsMaskAlertWebhookCredentials() {
    EventSubscription alert =
        new EventSubscription()
            .withName("alert")
            .withDestinations(
                List.of(
                    new SubscriptionDestination()
                        .withType(SubscriptionDestination.SubscriptionType.WEBHOOK)
                        .withConfig(
                            Map.of(
                                "endpoint",
                                "https://hooks.example.com",
                                "authType",
                                Map.of("type", "bearer", "secretKey", STORED_SECRET)))));

    var masked = JsonUtils.valueToTree(McpResponseUtils.maskSecrets(alert));

    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        masked.at("/destinations/0/config/authType/secretKey").asText());
    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        masked.at("/destinations/0/config/endpoint").asText(),
        "an incoming-webhook URL is a credential");
    assertTrue(JsonUtils.pojoToJson(alert).contains(STORED_SECRET), MUST_NOT_MUTATE);
    assertTrue(JsonUtils.pojoToJson(alert).contains("https://hooks.example.com"), MUST_NOT_MUTATE);
  }

  @Test
  void readsPassTestSuitePlaceholderConnectionThrough() {
    TestSuite suite = new TestSuite().withName("suite").withConnection(new TestSuiteConnection());
    TestSuiteRepository repository = mock(TestSuiteRepository.class);
    EntityInterface<?> masked;

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(() -> Entity.getEntityTypeFromObject(suite)).thenReturn(Entity.TEST_SUITE);
      entities.when(() -> Entity.getEntityRepository(Entity.TEST_SUITE)).thenReturn(repository);
      masked = McpResponseUtils.maskSecrets(suite);
    }

    assertSame(suite, masked);
  }

  @Test
  void compactPatchKeepsWhatOnlyAnUpdateCanAnswer() {
    Map<String, Object> doc =
        McpResponseUtils.compactPatch(patchedGlossary(), Entity.GLOSSARY, EventType.ENTITY_UPDATED);

    // compact() strips both of these because they are meaningless on a create. On a patch they are
    // the confirmation the caller wrote for, so aligning the response must not drop them.
    assertEquals(1.3, doc.get("version"), "the new version must survive the slimming");
    // Order is added-then-updated-then-deleted, which is not a contract - the set is.
    assertEquals(
        Set.of("description", "tags"),
        Set.copyOf((List<?>) doc.get("changed")),
        "which fields actually changed is the answer to 'did my update land'");
    assertEquals("updated", doc.get("_operation"));
  }

  @Test
  void compactPatchStillDropsTheNoise() {
    Map<String, Object> doc =
        McpResponseUtils.compactPatch(patchedGlossary(), Entity.GLOSSARY, EventType.ENTITY_UPDATED);

    assertFalse(doc.containsKey("updatedBy"));
    assertFalse(
        doc.containsKey("changeDescription"),
        "the full object carries old and new values for every field - the names are enough");
  }

  @Test
  void compactPatchOmitsChangedWhenNothingIsRecorded() {
    Map<String, Object> doc =
        McpResponseUtils.compactPatch(buildGlossary(), Entity.GLOSSARY, EventType.ENTITY_UPDATED);

    assertFalse(doc.containsKey("changed"), "an empty list would read as 'nothing changed'");
  }

  @Test
  void testCompactCreated() {
    Glossary glossary = buildGlossary();

    Map<String, Object> doc = McpResponseUtils.compact(glossary, EventType.ENTITY_CREATED);

    assertEquals("created", doc.get("_operation"));
    assertTrue(doc.containsKey("name"));
    assertFalse(doc.containsKey("version"));
    assertFalse(doc.containsKey("updatedBy"));
    assertFalse(doc.containsKey("deleted"));
  }

  @Test
  void testCompactUpdated() {
    Glossary glossary = buildGlossary();

    Map<String, Object> doc = McpResponseUtils.compact(glossary, EventType.ENTITY_UPDATED);

    assertEquals("updated", doc.get("_operation"));
  }

  @Test
  void testCompactKeepsDeletedWhenTrue() {
    Glossary glossary = buildGlossary();
    glossary.setDeleted(true);

    Map<String, Object> doc = McpResponseUtils.compact(glossary, EventType.ENTITY_CREATED);

    assertTrue(doc.containsKey("deleted"));
    assertEquals(Boolean.TRUE, doc.get("deleted"));
  }

  @Test
  void compactPatchEchoesChangedFieldsButNotTheWideOnes() {
    final Table table =
        wideTable()
            .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))
            .withExtension(Map.of("costCenter", "finance"))
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsAdded(
                        List.of(
                            new FieldChange().withName("tags"),
                            new FieldChange().withName("columns"),
                            new FieldChange().withName("extension"))));

    final Map<String, Object> doc =
        McpResponseUtils.compactPatch(table, Entity.TABLE, EventType.ENTITY_UPDATED);

    assertEquals(table.getId().toString(), doc.get("id"));
    assertEquals("shop.db.sales.orders", doc.get("fullyQualifiedName"));
    assertEquals(Entity.TABLE, doc.get("entityType"));
    assertEquals(0.2, doc.get("version"));
    assertEquals(1_700_000_000_000L, doc.get("updatedAt"));
    assertEquals(Set.of("tags", "columns", "extension"), Set.copyOf((List<?>) doc.get("changed")));
    assertNotNull(doc.get("tags"));
    // Adding one column or custom property records the whole field: named, never echoed.
    assertFalse(doc.containsKey("columns"));
    assertFalse(doc.containsKey("extension"));
    assertFalse(doc.containsKey("tableConstraints"));
    assertFalse(doc.containsKey("owners"), "a field the patch did not change is not echoed");
  }

  @Test
  void compactPatchNamesANestedChangeWithoutEchoingItsParent() {
    final Table table =
        wideTable()
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(new FieldChange().withName("columns.col_0.description"))));

    final Map<String, Object> doc =
        McpResponseUtils.compactPatch(table, Entity.TABLE, EventType.ENTITY_UPDATED);

    assertEquals(List.of("columns.col_0.description"), doc.get("changed"));
    assertFalse(doc.containsKey("columns"));
  }

  @Test
  void compactPatchReportsNothingChangedOnAHeldOrNoOpWrite() {
    // A held write returns the stored entity, whose change description is the previous version's.
    final Table table =
        wideTable()
            .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(List.of(new FieldChange().withName("tags"))));

    final Map<String, Object> doc =
        McpResponseUtils.compactPatch(table, Entity.TABLE, EventType.ENTITY_NO_CHANGE);

    assertFalse(doc.containsKey("changed"));
    assertFalse(doc.containsKey("tags"));
  }

  private static Table wideTable() {
    final List<Column> columns = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      columns.add(
          new Column()
              .withName("col_" + i)
              .withDataType(ColumnDataType.VARCHAR)
              .withDescription("Description for column " + i));
    }
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withFullyQualifiedName("shop.db.sales.orders")
        .withVersion(0.2)
        .withUpdatedAt(1_700_000_000_000L)
        .withColumns(columns)
        .withTableConstraints(
            List.of(
                new TableConstraint()
                    .withConstraintType(TableConstraint.ConstraintType.PRIMARY_KEY)
                    .withColumns(List.of("col_0"))))
        .withJoins(new TableJoins())
        .withOwners(
            List.of(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.USER)
                    .withName("owner1")));
  }

  @Test
  void maskSecretsForCallerDropsTheConnectionForAViewer() {
    Map<String, Object> doc = hideConnectionAs(Access.NOT_ALLOW);

    assertFalse(doc.containsKey("connection"));
    assertEquals("mysqlService", doc.get("name"));
  }

  @Test
  void maskSecretsForCallerKeepsTheConnectionForAnEditor() {
    Map<String, Object> doc = hideConnectionAs(Access.ALLOW);

    assertTrue(doc.containsKey("connection"));
  }

  @Test
  void maskSecretsForCallerLeavesATestSuitePlaceholderAlone() {
    TestSuite suite = new TestSuite().withName("suite").withConnection(new TestSuiteConnection());
    Authorizer authorizer = mock(Authorizer.class);
    Map<String, Object> doc = JsonUtils.getMap(suite);

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(() -> Entity.getEntityTypeFromObject(suite)).thenReturn(Entity.TEST_SUITE);
      entities
          .when(() -> Entity.getEntityRepository(Entity.TEST_SUITE))
          .thenReturn(mock(TestSuiteRepository.class));
      doc =
          JsonUtils.getMap(
              McpResponseUtils.maskSecretsForCaller(
                  suite,
                  authorizer,
                  mock(SecurityContext.class),
                  mock(ResourceContextInterface.class)));
    }

    assertEquals(JsonUtils.getMap(suite), doc);
    verifyNoInteractions(authorizer);
  }

  @Test
  void connectionlessServiceDoesNotEvaluateEditPermission() {
    final DatabaseService service = mysqlService().withConnection(null);
    final Authorizer authorizer = mock(Authorizer.class);
    final EntityInterface<?> result =
        McpResponseUtils.maskSecretsForCaller(
            service, authorizer, mock(SecurityContext.class), mock(ResourceContextInterface.class));

    assertEquals("mysqlService", result.getName());
    assertNull(((DatabaseService) result).getConnection());
    verifyNoInteractions(authorizer);
  }

  private static Map<String, Object> hideConnectionAs(Access editAll) {
    DatabaseService service = mysqlService();
    EntityMaskerFactory.createEntityMasker();
    Map<String, Object> result;
    try (MockedStatic<Entity> entities = mockServiceLookups(databaseServiceRepository())) {
      result =
          JsonUtils.getMap(
              McpResponseUtils.maskSecretsForCaller(
                  service,
                  authorizerWithEditAll(editAll),
                  mock(SecurityContext.class),
                  mock(ResourceContextInterface.class)));
    }
    return result;
  }

  static DatabaseService mysqlService() {
    return new DatabaseService()
        .withId(UUID.randomUUID())
        .withName("mysqlService")
        .withFullyQualifiedName("mysqlService")
        .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
        .withConnection(
            new DatabaseConnection()
                .withConfig(
                    new MysqlConnection()
                        .withHostPort("localhost:3306")
                        .withUsername("test")
                        .withAuthType(new basicAuth().withPassword(STORED_SECRET))));
  }

  static DatabaseServiceRepository databaseServiceRepository() {
    DatabaseServiceRepository repository = mock(DatabaseServiceRepository.class);
    when(repository.getServiceType()).thenReturn(ServiceType.DATABASE);
    return repository;
  }

  /** The lookups maskSecrets and maskSecretsForCaller make for a database service. */
  static MockedStatic<Entity> mockServiceLookups(DatabaseServiceRepository repository) {
    MockedStatic<Entity> entities = mockStatic(Entity.class);
    entities.when(() -> Entity.getEntityTypeFromObject(any())).thenReturn(Entity.DATABASE_SERVICE);
    entities.when(() -> Entity.getEntityRepository(Entity.DATABASE_SERVICE)).thenReturn(repository);
    return entities;
  }

  /** An authorizer whose answer to "may the caller EditAll this resource" is {@code editAll}. */
  static Authorizer authorizerWithEditAll(Access editAll) {
    Authorizer authorizer = mock(Authorizer.class);
    when(authorizer.getPermission(any(), isNull(), any(ResourceContextInterface.class)))
        .thenReturn(
            new ResourcePermission()
                .withPermissions(
                    List.of(
                        new Permission()
                            .withOperation(MetadataOperation.EDIT_ALL)
                            .withAccess(editAll))));
    return authorizer;
  }
}
