package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.jdbi.v3.core.transaction.TransactionException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.services.CreateMcpService.McpServiceType;
import org.openmetadata.schema.api.services.CreateMessagingService;
import org.openmetadata.schema.api.services.CreateMessagingService.MessagingServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.entity.automations.CreateWorkflow;
import org.openmetadata.schema.entity.automations.TestServiceConnectionRequest;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.automations.WorkflowType;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.metadataIngestion.DbtPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtHttpConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtHttpHeaders;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.SnowflakeConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.services.connections.mcp.McpConnection.DiscoveryMethod;
import org.openmetadata.schema.services.connections.mcp.McpServerConfig;
import org.openmetadata.schema.services.connections.mcp.McpServerConfig.TransportType;
import org.openmetadata.schema.services.connections.messaging.ConsumerConfig;
import org.openmetadata.schema.services.connections.messaging.KafkaConnection;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.McpConnection;
import org.openmetadata.schema.type.MessagingConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.jdbi3.McpServiceRepository;
import org.openmetadata.service.jdbi3.MessagingServiceRepository;
import org.openmetadata.service.jdbi3.WorkflowRepository;
import org.openmetadata.service.secrets.ExternalSecretsManager;
import org.openmetadata.service.secrets.InMemorySecretsManager;
import org.openmetadata.service.secrets.SecretMapOwnership;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RequestEntityCache;

/**
 * Reproduces issue #21259 end to end: a Snowflake service is created with both a password and a
 * private key, then saved again with the password cleared — exactly what the UI sends when a user
 * types into the password field and deletes it again. The credential must disappear from the vault
 * instead of being written there as the literal string {@code "null"}, which downstream consumers
 * (the Snowflake driver, for one) would happily use as a real password.
 *
 * <p>The suite's server runs the {@code db} secrets manager, so the class swaps in the in-memory
 * external manager for the duration of the test and restores the original afterwards. {@link
 * TestLane#SERIAL} keeps any other test class from observing the swapped singleton.
 */
// swaps the process-wide secrets manager singleton
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class SecretsManagerNullSecretIT {

  private static final String CLUSTER_NAME = "openmetadata";
  private static final String DATABASE_SERVICES_PATH = "/v1/services/databaseServices";
  private static final String MESSAGING_SERVICES_PATH = "/v1/services/messagingServices";
  private static final String PASSWORD = "s3cr3t";
  private static final String PRIVATE_KEY = "-----BEGIN PRIVATE KEY-----";

  private static SecretsManager originalSecretsManager;
  private static InMemorySecretsManager vault;

  @BeforeAll
  static void installInMemoryVault() {
    UserTestFactory.getDataConsumer(null);
    originalSecretsManager = SecretsManagerFactory.getSecretsManager();
    vault =
        InMemorySecretsManager.getInstance(
            new SecretsManager.SecretsConfig(CLUSTER_NAME, null, List.of(), null));
    SecretsManagerFactory.setSecretsManager(vault);
  }

  @AfterAll
  static void restoreSecretsManager() {
    SecretsManagerFactory.setSecretsManager(originalSecretsManager);
    vault.getSecretsMap().clear();
  }

  @Test
  void distinctServersKeepTheirCredentialsDuringAMaskedUpdate(TestNamespace ns) {
    Map<String, String> before = Map.copyOf(vault.getSecretsMap());
    CreateMcpService request =
        new CreateMcpService()
            .withName(ns.prefix("catalog_connectors"))
            .withServiceType(McpServiceType.Mcp)
            .withConnection(
                mcpDirectConnection(
                    mcpServer("catalog", "catalog-fixture"),
                    mcpServer("calendar", "calendar-fixture")));
    McpService service = SdkClients.adminClient().mcpServices().create(request);
    ns.trackRoot(Entity.MCP_SERVICE, service);
    String serviceId = service.getId().toString();
    Map<String, String> references = mcpBotReferences(serviceId);
    assertNotEquals(references.get("catalog"), references.get("calendar"));

    request
        .withDescription("Updated connector descriptions")
        .withConnection(
            mcpDirectConnection(
                mcpServer("catalog", PasswordEntityMasker.PASSWORD_MASK),
                mcpServer("calendar", PasswordEntityMasker.PASSWORD_MASK)));
    McpService updated =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, "/v1/services/mcpServices", request, McpService.class);
    assertEquals(request.getDescription(), updated.getDescription());
    assertEquals(references, mcpBotReferences(serviceId));
    assertEquals("catalog-fixture", vault.getSecretValue(references.get("catalog")));
    assertEquals("calendar-fixture", vault.getSecretValue(references.get("calendar")));

    SdkClients.adminClient()
        .mcpServices()
        .delete(serviceId, Map.of("hardDelete", "true", "recursive", "true"));
    assertEquals(before, vault.getSecretsMap());
  }

  @Test
  void sharedCredentialRemainsAvailableUntilBothServicesAreDeleted(TestNamespace ns) {
    McpService owner = createCredentialReader(ns, "catalog_owner", "shared-fixture");
    String reference = mcpBotReferences(owner.getId().toString()).get("catalog");
    McpService reader = createCredentialReader(ns, "catalog_reader", reference);

    SdkClients.adminClient()
        .mcpServices()
        .delete(owner.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    String retained = mcpBotReferences(reader.getId().toString()).get("catalog");
    assertEquals(reference, retained);
    assertEquals("shared-fixture", vault.getSecretValue(retained));

    SdkClients.adminClient()
        .mcpServices()
        .delete(reader.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(
        vault
            .getSecretsMap()
            .containsKey(reference.substring(SecretsManager.SECRET_FIELD_PREFIX.length())));
  }

  private McpService createCredentialReader(TestNamespace ns, String name, String value) {
    McpService service =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(ns.prefix(name))
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("catalog", value))));
    ns.trackRoot(Entity.MCP_SERVICE, service);
    return service;
  }

  @ParameterizedTest
  @CsvSource({
    "entry,false",
    "map,false",
    "number,false",
    "null,false",
    "empty,false",
    "entry,true",
    "map,true",
    "number,true",
    "null,true",
    "empty,true"
  })
  void removingAMapCredentialDoesNotLeaveASecretAfterHardDelete(
      String removal, boolean patch, TestNamespace ns) {
    String serviceName = ns.prefix("kafka_map_" + removal + "_" + patch);
    String userSecretId = "/user/" + serviceName;
    vault.upsertSecret(userSecretId, "user-owned");
    KafkaConnection connection =
        new KafkaConnection()
            .withBootstrapServers("broker:9092")
            .withSaslPassword(PASSWORD)
            .withConsumerConfig(
                new ConsumerConfig()
                    .withAdditionalProperty("user.reference", "secret:" + userSecretId));
    CreateMessagingService request =
        new CreateMessagingService()
            .withName(serviceName)
            .withServiceType(MessagingServiceType.Kafka)
            .withConnection(new MessagingConnection().withConfig(connection));
    MessagingService service = SdkClients.adminClient().messagingServices().create(request);
    ns.trackRoot(Entity.MESSAGING_SERVICE, service);
    String root = entitySecretRoot("messaging", serviceName);
    String entryId = root + "/consumerconfig/additionalproperties/client_secret";
    connection.getConsumerConfig().setAdditionalProperty("client.secret", PASSWORD);
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, MESSAGING_SERVICES_PATH, request, MessagingService.class);
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));

    connection.getConsumerConfig().getAdditionalProperties().remove("user.reference");
    switch (removal) {
      case "entry" -> connection.getConsumerConfig().getAdditionalProperties().clear();
      case "map" -> connection.setConsumerConfig(null);
      case "number" -> connection.getConsumerConfig().setAdditionalProperty("client.secret", 42);
      case "null" -> connection.getConsumerConfig().setAdditionalProperty("client.secret", null);
      case "empty" -> connection.getConsumerConfig().setAdditionalProperty("client.secret", "");
      default -> throw new IllegalArgumentException(removal);
    }
    assertThrows(
        ForbiddenException.class,
        () ->
            SdkClients.dataConsumerClient()
                .getHttpClient()
                .execute(HttpMethod.PUT, MESSAGING_SERVICES_PATH, request, MessagingService.class));
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));
    if (patch) {
      ArrayNode changes = JsonUtils.getObjectMapper().createArrayNode();
      changes
          .addObject()
          .put("op", "replace")
          .put("path", "/connection/config")
          .set("value", JsonUtils.valueToTree(connection));
      SdkClients.adminClient().messagingServices().patch(service.getId(), changes);
    } else {
      SdkClients.adminClient()
          .getHttpClient()
          .execute(HttpMethod.PUT, MESSAGING_SERVICES_PATH, request, MessagingService.class);
    }
    assertFalse(vault.getSecretsMap().containsKey(entryId));
    assertEquals(PASSWORD, vault.getSecretsMap().get(root + "/saslpassword"));

    SdkClients.adminClient()
        .messagingServices()
        .delete(service.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(vault.getSecretsMap().keySet().stream().anyMatch(id -> id.startsWith(root + "/")));
    assertEquals("user-owned", vault.getSecretsMap().get(userSecretId));
  }

  @Test
  void clearingAPasswordRemovesTheSecretInsteadOfStoringNull(TestNamespace ns) {
    String serviceName = ns.prefix("snowflake_null_secret");
    SnowflakeConnection connection =
        new SnowflakeConnection()
            .withAccount("test-account")
            .withUsername("test_user")
            .withWarehouse("test_warehouse")
            .withPassword(PASSWORD)
            .withPrivateKey(PRIVATE_KEY);
    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(serviceName)
            .withServiceType(DatabaseServiceType.Snowflake)
            .withConnection(new DatabaseConnection().withConfig(connection));

    DatabaseService service = SdkClients.adminClient().databaseServices().create(request);
    ns.trackRoot(Entity.DATABASE_SERVICE, service);

    Map<String, String> secrets = vault.getSecretsMap();
    assertEquals(PASSWORD, secrets.get(secretId(serviceName, "password")));
    assertEquals(PRIVATE_KEY, secrets.get(secretId(serviceName, "privatekey")));

    // Saving an edited service is a PUT of the same create request, not a second POST — which the
    // server rejects as a duplicate. This is the call the UI makes when the user hits Save.
    connection.withPassword("");
    DatabaseService cleared =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.PUT, DATABASE_SERVICES_PATH, request, DatabaseService.class);

    assertFalse(
        secrets.containsKey(secretId(serviceName, "password")),
        "Clearing the password must remove the secret, not store it as \"null\"");
    assertEquals(
        PRIVATE_KEY,
        secrets.get(secretId(serviceName, "privatekey")),
        "Clearing one credential must leave the others untouched");
    assertNull(
        connectionOf(cleared).getPassword(),
        "The connection must not keep a reference to the removed secret");
  }

  @Test
  void removingDbtHeadersDeletesTheirExternalSecrets(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    String pipelineName = ns.prefix("dbt_header_removal");
    DbtHttpConfig config =
        new DbtHttpConfig()
            .withDbtManifestHttpPath("https://example.com/manifest.json")
            .withDbtHttpHeaders(
                new DbtHttpHeaders().withAdditionalProperty("Authorization", PASSWORD));
    CreateIngestionPipeline request =
        new CreateIngestionPipeline()
            .withName(pipelineName)
            .withPipelineType(PipelineType.DBT)
            .withService(service.getEntityReference())
            .withSourceConfig(
                new SourceConfig().withConfig(new DbtPipeline().withDbtConfigSource(config)))
            .withAirflowConfig(
                new AirflowConfig()
                    .withStartDate(Date.from(Instant.parse("2024-01-01T00:00:00Z"))));
    IngestionPipeline pipeline = SdkClients.adminClient().ingestionPipelines().create(request);
    ns.trackRoot(Entity.INGESTION_PIPELINE, pipeline);
    String entryId = dbtHeaderId(pipeline.getId());
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));

    config.setDbtHttpHeaders(null);
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/services/ingestionPipelines", request, IngestionPipeline.class);

    assertFalse(vault.getSecretsMap().containsKey(entryId));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void hardDeletingADbtPipelineCleansItsHeaders(boolean cascade, TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    String pipelineName = ns.prefix("dbt_delete_" + cascade);
    String userId = "/user/" + pipelineName;
    vault.upsertSecret(userId, "user-owned");
    IngestionPipeline pipeline =
        SdkClients.adminClient()
            .ingestionPipelines()
            .create(
                dbtRequest(
                    service,
                    pipelineName,
                    Map.of("Authorization", PASSWORD, "User", "secret:" + userId)));
    String entryId = dbtHeaderId(pipeline.getId());
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));

    if (cascade) {
      SdkClients.adminClient()
          .databaseServices()
          .delete(service.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    } else {
      SdkClients.adminClient()
          .ingestionPipelines()
          .delete(pipeline.getId().toString(), Map.of("hardDelete", "true"));
    }

    assertFalse(vault.getSecretsMap().containsKey(entryId));
    assertEquals("user-owned", vault.getSecretsMap().get(userId));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void delayedServiceCleanupSurvivesHardDelete(boolean recreate, TestNamespace ns) {
    String name = ns.prefix("delayed_service_" + recreate);
    MessagingService created =
        SdkClients.adminClient()
            .messagingServices()
            .create(kafkaRequest(name, Map.of("credential", PASSWORD)));
    MessagingServiceRepository repository =
        (MessagingServiceRepository) Entity.getEntityRepository(Entity.MESSAGING_SERVICE);
    MessagingService original = repository.get(null, created.getId(), repository.getFields("*"));
    MessagingService updated = JsonUtils.deepCopy(original, MessagingService.class);
    updated.setConnection(kafkaRequest(name, Map.of()).getConnection());
    List<Runnable> delayed = deferUpdate(repository, original, updated);
    String entryId =
        entitySecretRoot("messaging", name) + "/consumerconfig/additionalproperties/credential";
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));

    SdkClients.adminClient()
        .messagingServices()
        .delete(created.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(vault.getSecretsMap().containsKey(entryId));
    updated.setConnection(kafkaRequest(name, Map.of("credential", "stale")).getConnection());
    assertThrows(EntityNotFoundException.class, () -> repository.storeEntity(updated, true));
    if (recreate) {
      MessagingService replacement =
          SdkClients.adminClient()
              .messagingServices()
              .create(kafkaRequest(name, Map.of("credential", "replacement")));
      ns.trackRoot(Entity.MESSAGING_SERVICE, replacement);
    }
    PostCommitActionQueue.run(delayed);
    assertEquals(recreate ? "replacement" : null, vault.getSecretsMap().get(entryId));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void delayedPipelineCleanupSurvivesHardDelete(boolean recreate, TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    String name = ns.prefix("delayed_pipeline_" + recreate);
    IngestionPipeline created =
        SdkClients.adminClient()
            .ingestionPipelines()
            .create(dbtRequest(service, name, Map.of("Authorization", PASSWORD)));
    IngestionPipelineRepository repository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    IngestionPipeline original = repository.get(null, created.getId(), repository.getFields("*"));
    IngestionPipeline updated = JsonUtils.deepCopy(original, IngestionPipeline.class);
    updated.setSourceConfig(dbtRequest(service, name, Map.of()).getSourceConfig());
    List<Runnable> delayed = deferUpdate(repository, original, updated);
    String entryId = dbtHeaderId(created.getId());
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));

    SdkClients.adminClient()
        .ingestionPipelines()
        .delete(created.getId().toString(), Map.of("hardDelete", "true"));
    assertFalse(vault.getSecretsMap().containsKey(entryId));
    updated.setSourceConfig(
        dbtRequest(service, name, Map.of("Authorization", "stale")).getSourceConfig());
    assertThrows(EntityNotFoundException.class, () -> repository.storeEntity(updated, true));
    String currentEntryId = entryId;
    if (recreate) {
      IngestionPipeline replacement =
          SdkClients.adminClient()
              .ingestionPipelines()
              .create(dbtRequest(service, name, Map.of("Authorization", "replacement")));
      ns.trackRoot(Entity.INGESTION_PIPELINE, replacement);
      currentEntryId = dbtHeaderId(replacement.getId());
    }
    PostCommitActionQueue.run(delayed);
    assertFalse(vault.getSecretsMap().containsKey(entryId));
    assertEquals(recreate ? "replacement" : null, vault.getSecretsMap().get(currentEntryId));
  }

  private static <T extends EntityInterface<?>> List<Runnable> deferUpdate(
      EntityRepository<T> repository, T original, T updated) {
    assertTrue(PostCommitActionQueue.begin());
    try {
      repository.update(null, original, updated, "admin");
      return PostCommitActionQueue.drain();
    } finally {
      PostCommitActionQueue.clear();
      RequestEntityCache.clear();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void rollingBackAnEmptyMapEntryKeepsItsCredential(boolean wrapped, TestNamespace ns) {
    String name = ns.prefix("rollback_empty_map_" + wrapped);
    MessagingService created =
        SdkClients.adminClient()
            .messagingServices()
            .create(kafkaRequest(name, Map.of("credential", PASSWORD)));
    ns.trackRoot(Entity.MESSAGING_SERVICE, created);
    MessagingServiceRepository repository =
        (MessagingServiceRepository) Entity.getEntityRepository(Entity.MESSAGING_SERVICE);
    MessagingService original = repository.get(null, created.getId(), repository.getFields("*"));
    MessagingService updated = JsonUtils.deepCopy(original, MessagingService.class);
    updated.setConnection(
        kafkaRequest(name, Map.of("credential", wrapped ? Fernet.getInstance().encrypt("") : ""))
            .getConnection());
    MessagingService stored =
        Entity.getCollectionDAO()
            .messagingServiceDAO()
            .findEntityById(created.getId(), Include.ALL);
    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  repository.storeEntity(updated, true);
                  throw new IllegalStateException("Injected failure after storage, before commit");
                }));
    RequestEntityCache.clear();
    assertEquals(
        stored,
        Entity.getCollectionDAO()
            .messagingServiceDAO()
            .findEntityById(created.getId(), Include.ALL));
    assertEquals(
        PASSWORD,
        vault
            .getSecretsMap()
            .get(
                entitySecretRoot("messaging", name)
                    + "/consumerconfig/additionalproperties/credential"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anOuterCreateRetryRetainsSecretOwnership(boolean writeTwice, TestNamespace ns) {
    String name = ns.prefix("retry_owned_secret_" + writeTwice);
    MessagingService entity =
        new MessagingService()
            .withId(UUID.randomUUID())
            .withName(name)
            .withFullyQualifiedName(name)
            .withServiceType(MessagingServiceType.Kafka)
            .withConnection(kafkaRequest(name, Map.of("credential", PASSWORD)).getConnection())
            .withVersion(0.1)
            .withUpdatedBy("admin")
            .withUpdatedAt(System.currentTimeMillis())
            .withDeleted(false);
    MessagingServiceRepository repository =
        (MessagingServiceRepository) Entity.getEntityRepository(Entity.MESSAGING_SERVICE);
    AtomicInteger attempts = new AtomicInteger();
    repository.executeInTransaction(
        () -> {
          KafkaConnection input =
              JsonUtils.convertValue(entity.getConnection().getConfig(), KafkaConnection.class);
          assertEquals(
              PASSWORD, input.getConsumerConfig().getAdditionalProperties().get("credential"));
          repository.storeEntity(entity, false);
          if (writeTwice) {
            repository.storeEntity(entity, true);
          }
          if (attempts.incrementAndGet() == 1) {
            throw new TransactionException(
                "Injected deadlock after entity storage",
                new SQLException("Deadlock found when trying to get lock", "40001", 1213));
          }
          return null;
        });
    assertEquals(2, attempts.get());
    SdkClients.adminClient()
        .messagingServices()
        .delete(entity.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(
        vault
            .getSecretsMap()
            .containsKey(
                entitySecretRoot("messaging", name)
                    + "/consumerconfig/additionalproperties/credential"));
  }

  private static CreateIngestionPipeline dbtRequest(
      DatabaseService service, String name, Map<String, String> headers) {
    DbtHttpHeaders values = new DbtHttpHeaders();
    headers.forEach(values::setAdditionalProperty);
    return new CreateIngestionPipeline()
        .withName(name)
        .withPipelineType(PipelineType.DBT)
        .withService(service.getEntityReference())
        .withSourceConfig(
            new SourceConfig()
                .withConfig(
                    new DbtPipeline()
                        .withDbtConfigSource(
                            new DbtHttpConfig()
                                .withDbtManifestHttpPath("https://example.com/manifest.json")
                                .withDbtHttpHeaders(values))))
        .withAirflowConfig(
            new AirflowConfig().withStartDate(Date.from(Instant.parse("2024-01-01T00:00:00Z"))));
  }

  private static String dbtHeaderId(UUID pipelineId) {
    return entitySecretRoot("pipeline", pipelineId.toString())
        + "/sourceconfig/config/dbtconfigsource/dbthttpheaders/additionalproperties/authorization";
  }

  @Test
  void readdingACredentialWaitsForThePreviousRemoval(TestNamespace ns) throws Exception {
    BlockingVault blockingVault = new BlockingVault();
    SecretsManagerFactory.setSecretsManager(blockingVault);
    String serviceName = ns.prefix("concurrent_map_removal");
    String entryId =
        entitySecretRoot("messaging", serviceName)
            + "/consumerconfig/additionalproperties/credential";
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      MessagingService service =
          SdkClients.adminClient()
              .messagingServices()
              .create(kafkaRequest(serviceName, Map.of("credential", PASSWORD)));
      ns.trackRoot(Entity.MESSAGING_SERVICE, service);
      blockingVault.blockedSecret = entryId;
      try {
        var removal =
            executor.submit(
                () ->
                    SdkClients.adminClient()
                        .getHttpClient()
                        .execute(
                            HttpMethod.PUT,
                            MESSAGING_SERVICES_PATH,
                            kafkaRequest(serviceName, Map.of()),
                            MessagingService.class));
        assertTrue(blockingVault.deleting.await(20, TimeUnit.SECONDS));
        CountDownLatch readdStarted = new CountDownLatch(1);
        var readd =
            executor.submit(
                () -> {
                  readdStarted.countDown();
                  return SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.PUT,
                          MESSAGING_SERVICES_PATH,
                          kafkaRequest(serviceName, Map.of("credential", "replacement")),
                          MessagingService.class);
                });
        assertTrue(readdStarted.await(20, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> readd.get(1, TimeUnit.SECONDS));
        blockingVault.release.countDown();
        removal.get(20, TimeUnit.SECONDS);
        readd.get(20, TimeUnit.SECONDS);
        assertEquals("replacement", blockingVault.getSecretsMap().get(entryId));
      } finally {
        blockingVault.release.countDown();
      }
    } finally {
      SecretsManagerFactory.setSecretsManager(vault);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aliasedOwnedSecretIsDeletedWithItsLastReference(boolean hardDelete, TestNamespace ns) {
    String name = ns.prefix("owned_alias_" + hardDelete);
    MessagingService service =
        SdkClients.adminClient()
            .messagingServices()
            .create(kafkaRequest(name, Map.of("credential", PASSWORD)));
    ns.trackRoot(Entity.MESSAGING_SERVICE, service);
    String entryId =
        entitySecretRoot("messaging", name) + "/consumerconfig/additionalproperties/credential";
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            MESSAGING_SERVICES_PATH,
            kafkaRequest(name, Map.of("alias", "secret:" + entryId)),
            MessagingService.class);
    assertEquals(PASSWORD, vault.getSecretsMap().get(entryId));
    if (hardDelete) {
      SdkClients.adminClient()
          .messagingServices()
          .delete(service.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    } else {
      SdkClients.adminClient()
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              MESSAGING_SERVICES_PATH,
              kafkaRequest(name, Map.of()),
              MessagingService.class);
    }
    assertFalse(vault.getSecretsMap().containsKey(entryId));
  }

  private static CreateMessagingService kafkaRequest(String name, Map<String, String> entries) {
    return new CreateMessagingService()
        .withName(name)
        .withServiceType(MessagingServiceType.Kafka)
        .withConnection(
            new MessagingConnection()
                .withConfig(Map.of("bootstrapServers", "broker:9092", "consumerConfig", entries)));
  }

  @Test
  void aCleanupFailureDoesNotRollBackToDeletedCredentials(TestNamespace ns) {
    InMemorySecretsManager failingVault =
        new InMemorySecretsManager(
            new SecretsManager.SecretsConfig(CLUSTER_NAME, null, List.of(), null)) {
          private int deletions;

          @Override
          protected void deleteSecretInternal(String secretName) {
            if (++deletions == 2) {
              throw new IllegalStateException("Injected second-delete failure");
            }
            super.deleteSecretInternal(secretName);
          }
        };
    SecretsManagerFactory.setSecretsManager(failingVault);
    try {
      String serviceName = ns.prefix("failed_map_cleanup");
      MessagingService service =
          SdkClients.adminClient()
              .messagingServices()
              .create(kafkaRequest(serviceName, Map.of("first", PASSWORD, "second", PASSWORD)));
      ns.trackRoot(Entity.MESSAGING_SERVICE, service);

      SdkClients.adminClient()
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              MESSAGING_SERVICES_PATH,
              kafkaRequest(serviceName, Map.of()),
              MessagingService.class);

      MessagingService persisted =
          SdkClients.ingestionBotClient().messagingServices().get(service.getId());
      KafkaConnection connection =
          JsonUtils.convertValue(persisted.getConnection().getConfig(), KafkaConnection.class);
      assertTrue(connection.getConsumerConfig().getAdditionalProperties().isEmpty());
      assertEquals(1, failingVault.getSecretsMap().size());
      SdkClients.adminClient()
          .messagingServices()
          .delete(service.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      assertTrue(
          failingVault.getSecretsMap().isEmpty(),
          "Hard deletion must retry durable pending cleanup");
    } finally {
      SecretsManagerFactory.setSecretsManager(vault);
    }
  }

  private static class BlockingVault extends InMemorySecretsManager {
    private final CountDownLatch deleting = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile String blockedSecret;

    private BlockingVault() {
      super(new SecretsManager.SecretsConfig(CLUSTER_NAME, null, List.of(), null));
    }

    @Override
    protected void deleteSecretInternal(String secretName) {
      if (secretName.equals(blockedSecret)) {
        deleting.countDown();
        try {
          if (!release.await(20, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting to finish credential removal");
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(e);
        }
      }
      super.deleteSecretInternal(secretName);
    }
  }

  @Test
  void aSecretAlreadyStoredAsNullResolvesToNoValue(TestNamespace ns) {
    String secretId = secretId(ns.prefix("legacy_null_secret"), "password");
    vault.getSecretsMap().put(secretId, ExternalSecretsManager.NULL_SECRET_STRING);

    assertNull(
        vault.getSecretValue(SecretsManager.SECRET_FIELD_PREFIX + secretId),
        "A service stored before the fix must read back no credential, not the string \"null\"");
  }

  @ParameterizedTest
  @ValueSource(strings = {"replacement-password", ""})
  void aDeniedServiceUpdateLeavesStoredCredentialsUntouched(String password, TestNamespace ns) {
    String serviceName = ns.prefix("denied_secret_update");
    SnowflakeConnection connection =
        new SnowflakeConnection()
            .withAccount("test-account")
            .withUsername("test_user")
            .withPassword(PASSWORD)
            .withPrivateKey(PRIVATE_KEY);
    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(serviceName)
            .withServiceType(DatabaseServiceType.Snowflake)
            .withConnection(new DatabaseConnection().withConfig(connection));
    DatabaseService service = SdkClients.adminClient().databaseServices().create(request);
    ns.trackRoot(Entity.DATABASE_SERVICE, service);

    connection.withPassword(password);
    ForbiddenException denied =
        assertThrows(
            ForbiddenException.class,
            () ->
                SdkClients.dataConsumerClient()
                    .getHttpClient()
                    .execute(
                        HttpMethod.PUT, DATABASE_SERVICES_PATH, request, DatabaseService.class));

    assertEquals(403, denied.getStatusCode());
    assertEquals(PASSWORD, vault.getSecretsMap().get(secretId(serviceName, "password")));
    assertEquals(PRIVATE_KEY, vault.getSecretsMap().get(secretId(serviceName, "privatekey")));
    DatabaseService unchanged =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                DATABASE_SERVICES_PATH + "/" + service.getId(),
                null,
                DatabaseService.class);
    assertEquals(service.getVersion(), unchanged.getVersion());
  }

  @Test
  void anExternalPlaintextReplacementIsRecordedButAReferenceRoundTripIsNot(TestNamespace ns) {
    String serviceName = ns.prefix("external_replacement");
    CreateDatabaseService request = request(serviceName);
    DatabaseService original = SdkClients.adminClient().databaseServices().create(request);
    ns.trackRoot(Entity.DATABASE_SERVICE, original);

    DatabaseService replaced = put(request);
    assertTrue(
        replaced.getChangeDescription().getFieldsUpdated().stream()
            .anyMatch(field -> "connection".equals(field.getName())));
    assertEquals(PASSWORD, vault.getSecretsMap().get(secretId(serviceName, "password")));

    SnowflakeConnection referenceConfig =
        connectionOf(original)
            .withPassword(SecretsManager.SECRET_FIELD_PREFIX + secretId(serviceName, "password"))
            .withPrivateKey(
                SecretsManager.SECRET_FIELD_PREFIX + secretId(serviceName, "privatekey"));
    request.setConnection(new DatabaseConnection().withConfig(referenceConfig));
    assertEquals(replaced.getVersion(), put(request).getVersion());
  }

  @Test
  void identicalDatabaseCredentialsRemainANoOp(TestNamespace ns) {
    SecretsManagerFactory.setSecretsManager(originalSecretsManager);
    try {
      CreateDatabaseService request = request(ns.prefix("db_secret_noop"));
      DatabaseService original = SdkClients.adminClient().databaseServices().create(request);
      ns.trackRoot(Entity.DATABASE_SERVICE, original);

      assertEquals(original.getVersion(), put(request).getVersion());
    } finally {
      SecretsManagerFactory.setSecretsManager(vault);
    }
  }

  @Test
  void aPendingApprovalKeepsSecretsEncryptedAndLeavesTheVaultUntouched(TestNamespace ns) {
    String serviceName = ns.prefix("pending_secret_update");
    CreateDatabaseService request = request(serviceName);
    DatabaseService original = SdkClients.adminClient().databaseServices().create(request);
    ns.trackRoot(Entity.DATABASE_SERVICE, original);
    ChangeRequestITSupport.deployHookWorkflowFor(
        ns,
        Entity.DATABASE_SERVICE,
        "\"description\"",
        "",
        ChangeRequestITSupport.filterScopedTo(
            Entity.DATABASE_SERVICE, original.getFullyQualifiedName()));
    request.withDescription("proposed description");
    request.setConnection(
        new DatabaseConnection()
            .withConfig(connectionOf(original).withPassword("proposed-password")));

    DatabaseService held = put(request);
    assertEquals(original.getVersion(), held.getVersion());
    assertEquals(PASSWORD, vault.getSecretsMap().get(secretId(serviceName, "password")));
    ChangeRequest pending = ChangeRequestITSupport.onlyPendingRequest(original.getId());
    ChangeRequest response =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET, "/v1/changeRequests/" + pending.getId(), null, ChangeRequest.class);
    MutationOp connection =
        response.getActiveRevision().getOps().stream()
            .filter(op -> "connection".equals(op.getField()))
            .findFirst()
            .orElseThrow();
    SnowflakeConnection proposed =
        JsonUtils.convertValue(
            JsonUtils.readValue(connection.getValue(), DatabaseConnection.class).getConfig(),
            SnowflakeConnection.class);
    assertTrue(Fernet.isTokenized(proposed.getPassword()));
    assertEquals("proposed-password", Fernet.getInstance().decrypt(proposed.getPassword()));
    assertFalse(JsonUtils.pojoToJson(response).contains("proposed-password"));
  }

  /** A PUT that omits the connection keeps the stored one and its vault secrets (#29494). */
  @Test
  void aPutWithoutAConnectionKeepsTheStoredConnectionAndItsSecrets(TestNamespace ns) {
    String serviceName = ns.prefix("put_without_connection");
    CreateDatabaseService request = request(serviceName);
    DatabaseService original = SdkClients.adminClient().databaseServices().create(request);
    ns.trackRoot(Entity.DATABASE_SERVICE, original);
    request.withDescription("described without a connection").setConnection(null);

    DatabaseService updated = put(request);

    assertTrue(
        updated.getChangeDescription().getFieldsUpdated().stream()
            .noneMatch(field -> "connection".equals(field.getName())));
    assertEquals(PASSWORD, vault.getSecretsMap().get(secretId(serviceName, "password")));
    assertEquals(PRIVATE_KEY, vault.getSecretsMap().get(secretId(serviceName, "privatekey")));
    DatabaseService stored =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                DATABASE_SERVICES_PATH + "/" + original.getId(),
                null,
                DatabaseService.class);
    assertEquals("test-account", connectionOf(stored).getAccount());
    assertEquals("described without a connection", stored.getDescription());
  }

  /** The approval gate must not stage a PUT that omits the connection as clearing it. */
  @Test
  void aHeldPutWithoutAConnectionStagesNoConnectionChange(TestNamespace ns) {
    CreateDatabaseService request = request(ns.prefix("held_put_without_connection"));
    DatabaseService original = SdkClients.adminClient().databaseServices().create(request);
    ns.trackRoot(Entity.DATABASE_SERVICE, original);
    ChangeRequestITSupport.deployHookWorkflowFor(
        ns,
        Entity.DATABASE_SERVICE,
        "\"description\"",
        "",
        ChangeRequestITSupport.filterScopedTo(
            Entity.DATABASE_SERVICE, original.getFullyQualifiedName()));
    request.withDescription("proposed description").setConnection(null);

    DatabaseService held = put(request);

    assertEquals(original.getVersion(), held.getVersion());
    ChangeRequest pending = ChangeRequestITSupport.onlyPendingRequest(original.getId());
    List<String> stagedFields =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET, "/v1/changeRequests/" + pending.getId(), null, ChangeRequest.class)
            .getActiveRevision()
            .getOps()
            .stream()
            .map(MutationOp::getField)
            .toList();
    assertTrue(stagedFields.contains("description"), stagedFields.toString());
    assertFalse(stagedFields.contains("connection"), stagedFields.toString());
    assertFalse(stagedFields.contains("serviceAttributes"), stagedFields.toString());
  }

  /**
   * Reproduces #38241 end to end: renaming an MCP server keeps its existing secret reference, and
   * later reusing its old name or swapping names and editing a key must allocate a fresh secret id
   * instead of overwriting the other server's key — and hard delete must clean up all secrets.
   */
  @Test
  void renamedMcpServerKeepsItsApiKeyWhenOldNameIsReusedAndSwapped(TestNamespace ns) {
    String serviceName = ns.prefix("mcp_rename_reuse");
    String mcpPath = "/v1/services/mcpServices";
    CreateMcpService createRequest =
        new CreateMcpService()
            .withName(serviceName)
            .withServiceType(McpServiceType.Mcp)
            .withConnection(mcpDirectConnection(mcpServer("alpha", "alpha-key-1")));
    McpService created = SdkClients.adminClient().mcpServices().create(createRequest);
    ns.trackRoot(Entity.MCP_SERVICE, created);
    String root = entitySecretRoot("mcp", serviceName);

    // 1. Rename alpha -> beta via PATCH while keeping its existing secret: reference.
    String alphaRef = mcpBotReferences(created.getId().toString()).get("alpha");
    ArrayNode renamePatch = JsonUtils.getObjectMapper().createArrayNode();
    renamePatch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/servers/0/name")
        .put("value", "beta");
    renamePatch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/servers/0/apiKey")
        .put("value", alphaRef);
    SdkClients.adminClient().mcpServices().patch(created.getId(), renamePatch);

    // 2. Add a new server named alpha via PUT while keeping beta masked.
    CreateMcpService addAlphaRequest =
        new CreateMcpService()
            .withName(serviceName)
            .withServiceType(McpServiceType.Mcp)
            .withConnection(
                mcpDirectConnection(
                    mcpServer("beta", PasswordEntityMasker.PASSWORD_MASK),
                    mcpServer("alpha", "alpha-key-2")));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, mcpPath, addAlphaRequest, McpService.class);

    Map<String, String> afterReuse = mcpBotReferences(created.getId().toString());
    assertTrue(afterReuse.get("beta").startsWith(SecretsManager.SECRET_FIELD_PREFIX));
    assertTrue(afterReuse.get("alpha").startsWith(SecretsManager.SECRET_FIELD_PREFIX));
    assertFalse(afterReuse.get("beta").equals(afterReuse.get("alpha")));
    assertEquals("alpha-key-1", vault.getSecretValue(afterReuse.get("beta")));
    assertEquals("alpha-key-2", vault.getSecretValue(afterReuse.get("alpha")));

    // 3. Swap beta <-> alpha via PATCH carrying each server's secret: reference, then edit beta's
    // key via PUT while keeping alpha masked.
    ArrayNode swapPatch = JsonUtils.getObjectMapper().createArrayNode();
    swapPatch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/servers/0/name")
        .put("value", "alpha");
    swapPatch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/servers/0/apiKey")
        .put("value", afterReuse.get("beta"));
    swapPatch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/servers/1/name")
        .put("value", "beta");
    swapPatch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/servers/1/apiKey")
        .put("value", afterReuse.get("alpha"));
    SdkClients.adminClient().mcpServices().patch(created.getId(), swapPatch);

    CreateMcpService editAfterSwap =
        new CreateMcpService()
            .withName(serviceName)
            .withServiceType(McpServiceType.Mcp)
            .withConnection(
                mcpDirectConnection(
                    mcpServer("alpha", PasswordEntityMasker.PASSWORD_MASK),
                    mcpServer("beta", "beta-key-3")));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, mcpPath, editAfterSwap, McpService.class);

    Map<String, String> afterSwapEdit = mcpBotReferences(created.getId().toString());
    assertEquals("alpha-key-1", vault.getSecretValue(afterSwapEdit.get("alpha")));
    assertEquals("beta-key-3", vault.getSecretValue(afterSwapEdit.get("beta")));

    // 4. Hard delete cleans up every secret under this MCP service (including fresh ids).
    SdkClients.adminClient()
        .mcpServices()
        .delete(created.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(vault.getSecretsMap().keySet().stream().anyMatch(id -> id.startsWith(root + "/")));
  }

  @Test
  void rollingBackAFreshMcpSecretRemovesItAndKeepsTheExistingCredential(TestNamespace ns) {
    String serviceName = ns.prefix("mcp_rollback_fresh");
    McpService created =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(serviceName)
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("alpha", "first-key"))));
    ns.trackRoot(Entity.MCP_SERVICE, created);
    String originalSecret = entitySecretRoot("mcp", serviceName) + "/servers/alpha/apikey";
    McpService original =
        Entity.getCollectionDAO().mcpServiceDAO().findEntityById(created.getId(), Include.ALL);
    org.openmetadata.schema.services.connections.mcp.McpConnection originalConfig =
        JsonUtils.convertValue(
            original.getConnection().getConfig(),
            org.openmetadata.schema.services.connections.mcp.McpConnection.class);
    McpService updated =
        JsonUtils.deepCopy(original, McpService.class)
            .withConnection(
                mcpDirectConnection(
                    originalConfig.getServers().getFirst().withName("beta"),
                    mcpServer("alpha", "second-key")));
    McpServiceRepository repository =
        (McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE);

    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  repository.storeEntity(updated, true);
                  assertTrue(vault.getSecretsMap().containsValue("second-key"));
                  throw new IllegalStateException("Injected failure before commit");
                }));

    assertEquals(
        original,
        Entity.getCollectionDAO().mcpServiceDAO().findEntityById(created.getId(), Include.ALL));
    assertEquals("first-key", vault.getSecretsMap().get(originalSecret));
    assertFalse(
        vault.getSecretsMap().keySet().stream()
            .anyMatch(id -> id.startsWith(originalSecret + "/")));

    repository.storeEntity(updated, true);
    RequestEntityCache.clear();
    Map<String, String> refs = mcpBotReferences(created.getId().toString());
    assertEquals("first-key", vault.getSecretValue(refs.get("beta")));
    assertEquals("second-key", vault.getSecretValue(refs.get("alpha")));
  }

  @Test
  void replacingACommittedFreshReferenceStagesItsValueUntilCommit(TestNamespace ns) {
    McpService service = createMcpWithFreshReference(ns);
    Map<String, String> originalRefs = mcpBotReferences(service.getId().toString());
    String previousName =
        originalRefs.get("alpha").substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    McpService updated =
        JsonUtils.deepCopy(service, McpService.class)
            .withConnection(
                mcpDirectConnection(
                    mcpServer("beta", originalRefs.get("beta")), mcpServer("alpha", "third-key")));
    McpServiceRepository repository =
        (McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE);

    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  repository.storeEntity(updated, true);
                  throw new IllegalStateException("Reject replacement before commit");
                }));

    RequestEntityCache.clear();
    assertEquals(originalRefs, mcpBotReferences(service.getId().toString()));
    assertEquals("second-key", vault.getSecretsMap().get(previousName));
    assertFalse(vault.getSecretsMap().containsValue("third-key"));

    repository.storeEntity(updated, true);
    RequestEntityCache.clear();
    Map<String, String> committedRefs = mcpBotReferences(service.getId().toString());
    assertNotEquals(originalRefs.get("alpha"), committedRefs.get("alpha"));
    assertEquals("third-key", vault.getSecretValue(committedRefs.get("alpha")));
    assertEquals("first-key", vault.getSecretValue(committedRefs.get("beta")));
    assertFalse(vault.getSecretsMap().containsKey(previousName));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "omit", "replace"})
  void clearingARenamedFreshReferenceRetainsItUntilItsLastAliasCommits(
      String change, TestNamespace ns) {
    McpService service = createMcpWithFreshReference(ns);
    Map<String, String> refs = mcpBotReferences(service.getId().toString());
    String sharedRef = refs.get("alpha");
    String sharedName = sharedRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    McpServiceRepository repository =
        (McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE);
    McpService renamed =
        JsonUtils.deepCopy(service, McpService.class)
            .withConnection(
                mcpDirectConnection(
                    mcpServer("beta", refs.get("beta")),
                    mcpServer("gamma", sharedRef),
                    mcpServer("delta", sharedRef)));
    repository.storeEntity(renamed, true);
    renamed.setConnection(
        mcpDirectConnection(
            mcpServer("beta", refs.get("beta")),
            mcpServer("gamma", ""),
            mcpServer("delta", sharedRef)));
    repository.storeEntity(renamed, true);
    assertEquals("second-key", vault.getSecretsMap().get(sharedName));

    String externalName = "operator-managed/" + service.getId();
    String externalRef = SecretsManager.SECRET_FIELD_PREFIX + externalName;
    vault.upsertSecret(externalName, "operator-test-value");
    String replacement =
        switch (change) {
          case "omit" -> null;
          case "replace" -> externalRef;
          default -> "";
        };
    renamed.setConnection(
        mcpDirectConnection(
            mcpServer("beta", refs.get("beta")),
            mcpServer("gamma", ""),
            mcpServer("delta", replacement)));
    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  repository.storeEntity(renamed, true);
                  throw new IllegalStateException("Reject clear before commit");
                }));
    RequestEntityCache.clear();
    assertEquals(sharedRef, mcpBotReferences(service.getId().toString()).get("delta"));
    assertEquals("second-key", vault.getSecretsMap().get(sharedName));

    repository.storeEntity(renamed, true);
    RequestEntityCache.clear();
    Map<String, String> committedRefs = mcpBotReferences(service.getId().toString());
    assertEquals("replace".equals(change) ? externalRef : null, committedRefs.get("delta"));
    assertFalse(vault.getSecretsMap().containsKey(sharedName));
    assertEquals("first-key", vault.getSecretValue(committedRefs.get("beta")));
    SdkClients.adminClient()
        .mcpServices()
        .delete(service.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertEquals("operator-test-value", vault.getSecretsMap().get(externalName));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anotherServiceCanResolveTheCredentialAfterItsOwnerChanges(boolean rotate, TestNamespace ns) {
    McpService owner = createMcpWithFreshReference(ns);
    Map<String, String> refs = mcpBotReferences(owner.getId().toString());
    String shared = refs.get("alpha");
    McpService reader =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(ns.prefix("mcp_reader"))
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("reader", shared))));
    ns.trackRoot(Entity.MCP_SERVICE, reader);
    McpServiceRepository repository =
        (McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE);
    owner.setConnection(
        mcpDirectConnection(
            mcpServer("beta", refs.get("beta")), mcpServer("alpha", rotate ? "rotated" : "")));
    repository.storeEntity(owner, true);
    RequestEntityCache.clear();

    String readerRef = mcpBotReferences(reader.getId().toString()).get("reader");
    assertEquals(shared, readerRef);
    assertEquals("second-key", vault.getSecretValue(readerRef));
    if (rotate) {
      assertEquals(
          "rotated", vault.getSecretValue(mcpBotReferences(owner.getId().toString()).get("alpha")));
    }
    SdkClients.adminClient()
        .mcpServices()
        .delete(reader.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(
        vault
            .getSecretsMap()
            .containsKey(shared.substring(SecretsManager.SECRET_FIELD_PREFIX.length())));
  }

  @Test
  void clearingOrReaddingASharedListCredentialRetainsTheVaultKeyUntilReleased(TestNamespace ns) {
    final String ownerName = ns.prefix("mcp_shared_clear_owner");
    final McpService owner =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(ownerName)
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("solo", "shared-solo-value"))));
    ns.trackRoot(Entity.MCP_SERVICE, owner);
    final String sharedRef = mcpBotReferences(owner.getId().toString()).get("solo");
    final String sharedKey = sharedRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    final McpServiceRepository repository =
        (McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE);

    // 1. A rolled-back empty-string clear on a non-colliding list field keeps the committed secret.
    final McpService storedOwner =
        Entity.getCollectionDAO().mcpServiceDAO().findEntityById(owner.getId(), Include.ALL);
    final McpService cleared =
        JsonUtils.deepCopy(storedOwner, McpService.class)
            .withConnection(mcpDirectConnection(mcpServer("solo", "")));
    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  repository.storeEntity(cleared, true);
                  throw new IllegalStateException("Roll back empty list clear");
                }));
    RequestEntityCache.clear();
    assertEquals("shared-solo-value", vault.getSecretsMap().get(sharedKey));

    // 2. A committed clear keeps the secret while another service references it, and re-adding a
    // plaintext key stages a fresh secret instead of overwriting the other service's live secret.
    final McpService reader = createCredentialReader(ns, "mcp_shared_clear_reader", sharedRef);
    repository.storeEntity(JsonUtils.deepCopy(cleared, McpService.class), true);
    RequestEntityCache.clear();
    assertNull(mcpBotReferences(owner.getId().toString()).get("solo"));
    assertEquals("shared-solo-value", vault.getSecretsMap().get(sharedKey));

    final McpService readded =
        JsonUtils.deepCopy(storedOwner, McpService.class)
            .withConnection(mcpDirectConnection(mcpServer("solo", "solo-readded")));
    repository.storeEntity(readded, true);
    RequestEntityCache.clear();
    final String readdedRef = mcpBotReferences(owner.getId().toString()).get("solo");
    assertNotEquals(sharedRef, readdedRef);
    assertEquals("solo-readded", vault.getSecretValue(readdedRef));
    assertEquals("shared-solo-value", vault.getSecretsMap().get(sharedKey));

    // 3. Removing the reader's list entry retires the deferred secret while keeping the fresh key.
    final McpService storedReader =
        Entity.getCollectionDAO().mcpServiceDAO().findEntityById(reader.getId(), Include.ALL);
    storedReader.setConnection(mcpDirectConnection());
    repository.storeEntity(storedReader, true);
    RequestEntityCache.clear();
    assertFalse(vault.getSecretsMap().containsKey(sharedKey));
    assertEquals("solo-readded", vault.getSecretValue(readdedRef));

    // 4. Hard-deleting a service and recreating one with the same name while another service still
    // holds the deferred default key stages a fresh key instead of overwriting the live secret.
    final String recreatedName = ns.prefix("mcp_recreated_shared");
    final McpService originalSvc =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(recreatedName)
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("solo", "original-shared"))));
    final String originalRef = mcpBotReferences(originalSvc.getId().toString()).get("solo");
    final String originalKey = originalRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    final McpService holder = createCredentialReader(ns, "mcp_recreated_holder", originalRef);
    SdkClients.adminClient()
        .mcpServices()
        .delete(originalSvc.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertEquals("original-shared", vault.getSecretsMap().get(originalKey));

    final McpService recreatedSvc =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(recreatedName)
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("solo", "recreated-value"))));
    ns.trackRoot(Entity.MCP_SERVICE, recreatedSvc);
    final String recreatedRef = mcpBotReferences(recreatedSvc.getId().toString()).get("solo");
    assertNotEquals(originalRef, recreatedRef);
    assertEquals("recreated-value", vault.getSecretValue(recreatedRef));
    assertEquals("original-shared", vault.getSecretsMap().get(originalKey));

    SdkClients.adminClient()
        .mcpServices()
        .delete(holder.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertFalse(vault.getSecretsMap().containsKey(originalKey));
    assertEquals("recreated-value", vault.getSecretValue(recreatedRef));
  }

  @Test
  void anExistingPipelineReferenceProtectsADeletedServicesCredential(TestNamespace ns) {
    McpService owner = createMcpWithFreshReference(ns);
    String shared = mcpBotReferences(owner.getId().toString()).get("alpha");
    DatabaseService database = DatabaseServiceTestFactory.createPostgres(ns);
    String pipelineName = ns.prefix("dbt_shared_header");
    IngestionPipeline pipeline =
        SdkClients.adminClient()
            .ingestionPipelines()
            .create(dbtRequest(database, pipelineName, Map.of()));
    ns.trackRoot(Entity.INGESTION_PIPELINE, pipeline);

    // The stored alias comes from before the current ownership ledger recorded this reference.
    var pipelines = Entity.getCollectionDAO().ingestionPipelineDAO();
    IngestionPipeline legacy = pipelines.findEntityById(pipeline.getId(), Include.ALL);
    legacy.setSourceConfig(
        dbtRequest(database, pipelineName, Map.of("Authorization", shared)).getSourceConfig());
    vault.encryptIngestionPipeline(legacy);
    pipelines.update(legacy);
    SdkClients.adminClient()
        .mcpServices()
        .delete(owner.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    IngestionPipeline stored =
        Entity.getCollectionDAO()
            .ingestionPipelineDAO()
            .findEntityById(pipeline.getId(), Include.ALL);
    String key = shared.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    assertTrue(vault.secretInventory(stored).references().contains(key));
    assertEquals("second-key", vault.getSecretValue(shared));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/services/ingestionPipelines",
            dbtRequest(database, pipelineName, Map.of()),
            IngestionPipeline.class);
    assertFalse(vault.getSecretsMap().containsKey(key));
  }

  @Test
  void aStoredTestConnectionWorkflowKeepsItsCredentialUntilHardDeletion(TestNamespace ns) {
    McpService owner = createMcpWithFreshReference(ns);
    Map<String, String> refs = mcpBotReferences(owner.getId().toString());
    String shared = refs.get("alpha");
    Workflow workflow = createWorkflow(ns.shortPrefix() + "sharedWorkflow", shared);
    owner.setConnection(
        mcpDirectConnection(mcpServer("beta", refs.get("beta")), mcpServer("alpha", "rotated")));
    ((McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE))
        .storeEntity(owner, true);
    RequestEntityCache.clear();
    try {
      Workflow read = SdkClients.ingestionBotClient().workflows().get(workflow.getId().toString());
      String password =
          JsonUtils.valueToTree(read.getRequest())
              .at("/connection/config/authType/password")
              .asText();
      assertEquals(shared, password);
      assertEquals("second-key", vault.getSecretValue(password));
      SdkClients.adminClient()
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE, "/v1/automations/workflows/" + workflow.getId(), null);
      assertEquals("second-key", vault.getSecretValue(password));
    } finally {
      SdkClients.adminClient()
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              "/v1/automations/workflows/" + workflow.getId() + "?hardDelete=true",
              null);
    }
    assertFalse(
        vault
            .getSecretsMap()
            .containsKey(shared.substring(SecretsManager.SECRET_FIELD_PREFIX.length())));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void committedWorkflowReleasesSurviveLostOrFailedCleanup(boolean bulk, TestNamespace ns) {
    Set<String> failOnce = ConcurrentHashMap.newKeySet();
    InMemorySecretsManager provider =
        new InMemorySecretsManager(
            new SecretsManager.SecretsConfig(CLUSTER_NAME, null, List.of(), null)) {
          @Override
          protected void deleteSecretInternal(String name) {
            if (failOnce.remove(name)) {
              throw new IllegalStateException("Injected vault delete failure");
            }
            super.deleteSecretInternal(name);
          }
        };
    SecretsManagerFactory.setSecretsManager(provider);
    try {
      McpService owner = createMcpWithFreshReference(ns);
      String shared = mcpBotReferences(owner.getId().toString()).get("alpha");
      String key = shared.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
      Workflow first = createWorkflow(ns.shortPrefix() + "firstHolder", shared);
      Workflow last = createWorkflow(ns.shortPrefix() + "lastHolder", shared);
      SdkClients.adminClient()
          .mcpServices()
          .delete(owner.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      WorkflowRepository workflows =
          (WorkflowRepository) Entity.getEntityRepository(Entity.WORKFLOW);
      workflows.delete("admin", first.getId(), false, true);
      assertEquals("second-key", provider.getSecretValue(shared));

      Workflow own = createWorkflow(ns.shortPrefix() + "ownCredential", "workflow-owned-example");
      ns.trackRoot(Entity.WORKFLOW, own);
      String ownRef =
          JsonUtils.valueToTree(
                  SdkClients.ingestionBotClient()
                      .workflows()
                      .get(own.getId().toString())
                      .getRequest())
              .at("/connection/config/authType/password")
              .asText();
      Runnable deleteLast =
          bulk
              ? () -> workflows.bulkHardDeleteSubtree(List.of(last.getId(), own.getId()), "admin")
              : () -> workflows.delete("admin", last.getId(), false, true);
      assertThrows(
          IllegalStateException.class,
          () ->
              workflows.executeInTransaction(
                  () -> {
                    deleteLast.run();
                    throw new IllegalStateException("Roll back the workflow delete");
                  }));
      var dao = Entity.getCollectionDAO().workflowDAO();
      assertTrue(dao.exists(dao.getTableName(), last.getId()));
      assertTrue(dao.exists(dao.getTableName(), own.getId()));
      assertEquals("workflow-owned-example", provider.getSecretValue(ownRef));
      assertEquals("second-key", provider.getSecretValue(shared));

      assertTrue(PostCommitActionQueue.begin());
      List<Runnable> delayed;
      try {
        deleteLast.run();
        delayed = PostCommitActionQueue.drain();
      } finally {
        PostCommitActionQueue.clear();
      }
      assertFalse(dao.exists(dao.getTableName(), last.getId()));
      assertEquals("second-key", provider.getSecretValue(shared));
      if (bulk) {
        failOnce.add(key);
        PostCommitActionQueue.run(delayed);
        assertTrue(failOnce.isEmpty());
        assertEquals("second-key", provider.getSecretValue(shared));
      }
      // The single-delete case drops the callback as if the process stopped after commit.
      MessagingService unrelated =
          SdkClients.adminClient()
              .messagingServices()
              .create(kafkaRequest(ns.prefix("resume_workflow_cleanup"), Map.of()));
      ns.trackRoot(Entity.MESSAGING_SERVICE, unrelated);
      assertFalse(
          provider.getSecretsMap().containsKey(key),
          "A new request must recover the final release without either deleted entity");
      assertEquals(
          !bulk,
          provider
              .getSecretsMap()
              .containsKey(ownRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length())));

    } finally {
      SecretsManagerFactory.setSecretsManager(vault);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void normalWorkflowDeletionKeepsItsReleasePrivateUntilRowCommit(boolean bulk, TestNamespace ns)
      throws Exception {
    Workflow workflow = createWorkflow(ns.shortPrefix("atomicDelete"), "workflow-value");
    ns.trackRoot(Entity.WORKFLOW, workflow);
    String root = vault.secretInventory(workflow).root();
    String serviceName = ns.prefix("concurrent_secret_write");
    MessagingService unrelated =
        SdkClients.adminClient()
            .messagingServices()
            .create(kafkaRequest(serviceName, Map.of("credential", PASSWORD)));
    ns.trackRoot(Entity.MESSAGING_SERVICE, unrelated);
    CountDownLatch prepared = new CountDownLatch(1);
    CountDownLatch continueDelete = new CountDownLatch(1);
    WorkflowRepository original = (WorkflowRepository) Entity.getEntityRepository(Entity.WORKFLOW);
    WorkflowRepository pausing =
        new WorkflowRepository() {
          @Override
          protected Runnable preparePostDeleteCleanup(List<Workflow> deleting) {
            Runnable cleanup = super.preparePostDeleteCleanup(deleting);
            prepared.countDown();
            try {
              if (!continueDelete.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting to remove the workflow row");
              }
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new IllegalStateException(e);
            }
            return cleanup;
          }
        };
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var deleting =
          executor.submit(
              () -> {
                if (bulk) {
                  pausing.bulkHardDeleteSubtree(List.of(workflow.getId()), "admin");
                } else {
                  pausing.delete("admin", workflow.getId(), false, true);
                }
              });
      try {
        assertTrue(prepared.await(20, TimeUnit.SECONDS));
        var workflows = Entity.getCollectionDAO().workflowDAO();
        assertTrue(workflows.exists(workflows.getTableName(), workflow.getId()));
        assertNull(workflowCleanupMarker(root), "A cleanup worker must not see uncommitted work");
        CountDownLatch writerStarted = new CountDownLatch(1);
        var writing =
            executor.submit(
                () -> {
                  writerStarted.countDown();
                  return SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.PUT,
                          MESSAGING_SERVICES_PATH,
                          kafkaRequest(serviceName, Map.of()),
                          MessagingService.class);
                });
        assertTrue(writerStarted.await(10, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> writing.get(300, TimeUnit.MILLISECONDS));
        continueDelete.countDown();
        deleting.get(20, TimeUnit.SECONDS);
        writing.get(20, TimeUnit.SECONDS);
        assertFalse(workflows.exists(workflows.getTableName(), workflow.getId()));
        assertNull(workflowCleanupMarker(root));
      } finally {
        continueDelete.countDown();
      }
    } finally {
      Entity.registerEntity(Workflow.class, Entity.WORKFLOW, original);
    }
  }

  @Test
  void failedWorkflowRetirementDoesNotStarveOtherPendingRoots(TestNamespace ns) {
    final String marker = "secrets.pendingWorkflowCleanup";
    Set<String> unavailable = ConcurrentHashMap.newKeySet();
    AtomicInteger failedAttempts = new AtomicInteger();
    InMemorySecretsManager provider =
        new InMemorySecretsManager(
            new SecretsManager.SecretsConfig(CLUSTER_NAME, null, List.of(), null)) {
          @Override
          protected void deleteSecretInternal(String name) {
            if (unavailable.contains(name)) {
              failedAttempts.incrementAndGet();
              throw new IllegalStateException("Injected persistent vault failure");
            }
            super.deleteSecretInternal(name);
          }
        };
    SecretsManagerFactory.setSecretsManager(provider);
    // Sort by the database's marker order so the healthy workflow lies beyond the 100-row page.
    List<String> names =
        IntStream.range(0, 102)
            .mapToObj(i -> ns.shortPrefix("queued" + i))
            .sorted(
                Comparator.comparing(n -> ownershipId(entitySecretRoot("workflow", n)).toString()))
            .toList();
    var extensions = Entity.getCollectionDAO().entityExtensionDAO();
    try {
      String serviceName = ns.prefix("service_with_own_retirement");
      String currentRoot = entitySecretRoot("messaging", serviceName);
      String currentKey = currentRoot + "/consumerconfig/additionalproperties/credential";
      MessagingService current =
          SdkClients.adminClient()
              .messagingServices()
              .create(kafkaRequest(serviceName, Map.of("credential", PASSWORD)));
      ns.trackRoot(Entity.MESSAGING_SERVICE, current);
      Workflow failing = createWorkflow(names.getFirst(), "unavailable-workflow-value");
      Workflow healthy = createWorkflow(names.getLast(), "healthy-workflow-value");
      String failingRoot = provider.secretInventory(failing).root();
      String healthyRoot = provider.secretInventory(healthy).root();
      String failingKey =
          provider.getSecretsMap().keySet().stream()
              .filter(k -> k.startsWith(failingRoot + "/"))
              .findFirst()
              .orElseThrow();
      String healthyKey =
          provider.getSecretsMap().keySet().stream()
              .filter(k -> k.startsWith(healthyRoot + "/"))
              .findFirst()
              .orElseThrow();
      unavailable.add(failingKey);
      WorkflowRepository workflows =
          (WorkflowRepository) Entity.getEntityRepository(Entity.WORKFLOW);
      assertTrue(PostCommitActionQueue.begin());
      try {
        workflows.bulkHardDeleteSubtree(List.of(failing.getId(), healthy.getId()), "admin");
      } finally {
        PostCommitActionQueue.clear(); // Drop the callback as if the worker stopped after commit.
      }
      assertEquals(JsonUtils.pojoToJson(failingRoot), workflowCleanupMarker(failingRoot));
      assertEquals(JsonUtils.pojoToJson(healthyRoot), workflowCleanupMarker(healthyRoot));
      // Fill the page with committed, empty namespaces. Neither cloud calls nor live rows are
      // needed.
      workflows.executeInTransaction(
          () -> {
            for (String name : names.subList(1, names.size() - 1)) {
              String root = entitySecretRoot("workflow", name);
              extensions.insert(ownershipId(root), marker, marker, JsonUtils.pojoToJson(root));
            }
            return null;
          });
      for (int attempt = 0; attempt < 3; attempt++) {
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                MESSAGING_SERVICES_PATH,
                kafkaRequest(serviceName, Map.of()).withDescription("Recovery pass " + attempt),
                MessagingService.class);
        assertFalse(provider.getSecretsMap().containsKey(currentKey));
        String currentState =
            extensions.getExtension(ownershipId(currentRoot), "secrets.mapOwnership");
        assertFalse(
            currentState.contains(currentKey), "The current namespace's cleanup must commit");
        if (attempt == 0) {
          UUID lastMarkerOnPage = ownershipId(entitySecretRoot("workflow", names.get(99)));
          assertEquals(
              JsonUtils.pojoToJson(lastMarkerOnPage.toString()),
              extensions.getExtension(ownershipId("lock"), "secrets.workflowCleanupCursor"),
              "The retry cursor must commit even when the first marker fails");
          assertTrue(provider.getSecretsMap().containsKey(healthyKey));
        }
      }
      assertTrue(failedAttempts.get() > 0);
      assertEquals("unavailable-workflow-value", provider.getSecretsMap().get(failingKey));
      assertEquals(JsonUtils.pojoToJson(failingRoot), workflowCleanupMarker(failingRoot));
      assertFalse(provider.getSecretsMap().containsKey(healthyKey));
      assertNull(workflowCleanupMarker(healthyRoot));
    } finally {
      for (String name : names) {
        String root = entitySecretRoot("workflow", name);
        extensions.delete(ownershipId(root), marker);
        extensions.delete(ownershipId(root), "secrets.mapOwnership");
      }
      SecretsManagerFactory.setSecretsManager(vault);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 4})
  void cleanupScansPersistedConfigsOnceAcrossReleasedOwners(int releasedOwners, TestNamespace ns) {
    String sentinel = ns.shortPrefix("scanSentinel");
    AtomicInteger sentinelVisits = new AtomicInteger();
    InMemorySecretsManager provider =
        new InMemorySecretsManager(
            new SecretsManager.SecretsConfig(CLUSTER_NAME, null, List.of(), null)) {
          @Override
          public SecretInventory secretInventory(Workflow workflow) {
            if (sentinel.equals(workflow.getName())) {
              sentinelVisits.incrementAndGet();
            }
            return super.secretInventory(workflow);
          }
        };
    List<String> roots =
        IntStream.rangeClosed(0, releasedOwners)
            .mapToObj(i -> entitySecretRoot("mcp", ns.shortPrefix("cleanupOwner" + i)))
            .toList();
    String current = roots.getFirst();
    String serviceKey = current + "/service-alias";
    String workflowKey = roots.getLast() + "/workflow-alias";
    String empty = current + "/empty";
    var collection = Entity.getCollectionDAO();
    var extensions = collection.entityExtensionDAO();
    final String ledger = "secrets.mapOwnership";
    SecretsManagerFactory.setSecretsManager(provider);
    try {
      MessagingService service =
          SdkClients.adminClient()
              .messagingServices()
              .create(
                  kafkaRequest(
                      ns.shortPrefix("scanReader"), Map.of("credential", "secret:" + serviceKey)));
      ns.trackRoot(Entity.MESSAGING_SERVICE, service);
      Workflow workflow = createWorkflow(sentinel, "secret:" + workflowKey);
      ns.trackRoot(Entity.WORKFLOW, workflow);
      var repository = (WorkflowRepository) Entity.getEntityRepository(Entity.WORKFLOW);
      // Seed the durable state left by the last holder releasing keys owned by several configs.
      repository.executeInTransaction(
          () -> {
            for (String root : roots) {
              Set<String> owned = new HashSet<>(Set.of(root + "/unreferenced"));
              Set<String> released = new HashSet<>();
              if (root.equals(current)) {
                owned.add(serviceKey);
                released.addAll(roots.subList(1, roots.size()));
                released.add(empty);
              }
              if (root.equals(roots.getLast())) {
                owned.add(workflowKey);
              }
              owned.forEach(key -> provider.upsertSecret(key, "test-value"));
              extensions.insert(
                  ownershipId(root),
                  ledger,
                  ledger,
                  JsonUtils.pojoToJson(
                      Map.of("owned", owned, "owners", Map.of(), "cleanupRoots", released)));
            }
            return null;
          });
      SecretMapOwnership ownership = new SecretMapOwnership(extensions, provider);
      sentinelVisits.set(0);
      repository.executeInTransaction(
          () -> {
            ownership.lock();
            ownership.clean(empty);
            return null;
          });
      assertEquals(0, sentinelVisits.get());
      long start = System.nanoTime();
      repository.executeInTransaction(
          () -> {
            ownership.lock();
            ownership.clean(current);
            return null;
          });
      int walks = sentinelVisits.get();
      System.out.printf(
          "Credential cleanup: %d owner namespaces, %d candidates, %d full scans, %d ms%n",
          roots.size(),
          roots.size() + 2,
          walks,
          TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
      for (String root : roots) {
        assertFalse(provider.getSecretsMap().containsKey(root + "/unreferenced"));
      }
      assertEquals("test-value", provider.getSecretValue("secret:" + serviceKey));
      assertEquals("test-value", provider.getSecretValue("secret:" + workflowKey));
      // Every owner has an unreferenced key, so its scan must reach the distinctive workflow row.
      assertEquals(1, walks);
    } finally {
      roots.forEach(root -> extensions.delete(ownershipId(root), ledger));
      for (String key : List.of(serviceKey, workflowKey)) {
        String marker = "secrets.pendingSharedKey";
        extensions.delete(
            UUID.nameUUIDFromBytes((marker + ":" + key).getBytes(StandardCharsets.UTF_8)), marker);
      }
      SecretsManagerFactory.setSecretsManager(vault);
    }
  }

  private static String workflowCleanupMarker(String root) {
    return Entity.getCollectionDAO()
        .entityExtensionDAO()
        .getExtension(ownershipId(root), "secrets.pendingWorkflowCleanup");
  }

  private static UUID ownershipId(String root) {
    return UUID.nameUUIDFromBytes(
        ("secrets.mapOwnership:" + root).getBytes(StandardCharsets.UTF_8));
  }

  private static Workflow createWorkflow(String name, String credential) {
    DatabaseConnection connection =
        new DatabaseConnection()
            .withConfig(
                new MysqlConnection()
                    .withHostPort("localhost:3306")
                    .withUsername("test")
                    .withAuthType(new basicAuth().withPassword(credential)));
    return SdkClients.adminClient()
        .workflows()
        .create(
            new CreateWorkflow()
                .withName(name)
                .withWorkflowType(WorkflowType.TEST_CONNECTION)
                .withRequest(
                    new TestServiceConnectionRequest()
                        .withServiceType(ServiceType.DATABASE)
                        .withConnectionType("Mysql")
                        .withConnection(connection)));
  }

  private static McpService createMcpWithFreshReference(TestNamespace ns) {
    String name = ns.prefix("mcp_fresh_reference");
    McpService service =
        SdkClients.adminClient()
            .mcpServices()
            .create(
                new CreateMcpService()
                    .withName(name)
                    .withServiceType(McpServiceType.Mcp)
                    .withConnection(mcpDirectConnection(mcpServer("alpha", "first-key"))));
    ns.trackRoot(Entity.MCP_SERVICE, service);
    String alphaRef = mcpBotReferences(service.getId().toString()).get("alpha");
    McpService stored =
        Entity.getCollectionDAO().mcpServiceDAO().findEntityById(service.getId(), Include.ALL);
    stored.setConnection(
        mcpDirectConnection(mcpServer("beta", alphaRef), mcpServer("alpha", "second-key")));
    ((McpServiceRepository) Entity.getEntityRepository(Entity.MCP_SERVICE))
        .storeEntity(stored, true);
    RequestEntityCache.clear();
    return stored;
  }

  private static McpConnection mcpDirectConnection(McpServerConfig... servers) {
    return new McpConnection()
        .withConfig(
            new org.openmetadata.schema.services.connections.mcp.McpConnection()
                .withDiscoveryMethod(DiscoveryMethod.DirectConnection)
                .withServers(List.of(servers)));
  }

  private static McpServerConfig mcpServer(String name, String apiKey) {
    return new McpServerConfig()
        .withName(name)
        .withTransport(TransportType.StreamableHTTP)
        .withUrl("http://localhost:9000/mcp")
        .withApiKey(apiKey);
  }

  private static Map<String, String> mcpBotReferences(String serviceId) {
    McpService botView = SdkClients.ingestionBotClient().mcpServices().get(serviceId);
    org.openmetadata.schema.services.connections.mcp.McpConnection config =
        JsonUtils.convertValue(
            botView.getConnection().getConfig(),
            org.openmetadata.schema.services.connections.mcp.McpConnection.class);
    Map<String, String> references = new java.util.HashMap<>();
    for (McpServerConfig server : config.getServers()) {
      references.put(server.getName(), server.getApiKey());
    }
    return references;
  }

  private static CreateDatabaseService request(String serviceName) {
    return new CreateDatabaseService()
        .withName(serviceName)
        .withServiceType(DatabaseServiceType.Snowflake)
        .withConnection(
            new DatabaseConnection()
                .withConfig(
                    new SnowflakeConnection()
                        .withAccount("test-account")
                        .withUsername("test_user")
                        .withWarehouse("test_warehouse")
                        .withPassword(PASSWORD)
                        .withPrivateKey(PRIVATE_KEY)));
  }

  private static DatabaseService put(CreateDatabaseService request) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, DATABASE_SERVICES_PATH, request, DatabaseService.class);
  }

  private static String entitySecretRoot(String entityType, String name) {
    return String.format("/%s/%s/%s", CLUSTER_NAME, entityType, name).toLowerCase(Locale.ROOT);
  }

  private static String secretId(String serviceName, String fieldName) {
    return String.format("/%s/database/%s/%s", CLUSTER_NAME, serviceName, fieldName)
        .toLowerCase(Locale.ROOT);
  }

  private static SnowflakeConnection connectionOf(DatabaseService service) {
    return JsonUtils.convertValue(service.getConnection().getConfig(), SnowflakeConnection.class);
  }
}
