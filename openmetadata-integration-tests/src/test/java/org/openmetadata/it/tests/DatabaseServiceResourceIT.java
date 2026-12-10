package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.EntityRulesUtil;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.connections.TestConnectionResult;
import org.openmetadata.schema.entity.services.connections.TestConnectionResultStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.services.connections.database.ConnectionArguments;
import org.openmetadata.schema.services.connections.database.ConnectionOptions;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.services.connections.database.RedshiftConnection;
import org.openmetadata.schema.services.connections.database.SnowflakeConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;

/**
 * Integration tests for DatabaseService entity operations.
 *
 * <p>Extends BaseServiceIT to inherit common service tests.
 */
@Execution(ExecutionMode.CONCURRENT)
public class DatabaseServiceResourceIT
    extends BaseServiceIT<DatabaseService, CreateDatabaseService> {

  {
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected CreateDatabaseService createMinimalRequest(TestNamespace ns) {
    PostgresConnection conn =
        new PostgresConnection().withHostPort("localhost:5432").withUsername("test");

    return new CreateDatabaseService()
        .withName(ns.prefix("dbservice"))
        .withServiceType(DatabaseServiceType.Postgres)
        .withConnection(new DatabaseConnection().withConfig(conn))
        .withDescription("Test database service");
  }

  @Override
  protected CreateDatabaseService createRequest(String name, TestNamespace ns) {
    PostgresConnection conn =
        new PostgresConnection().withHostPort("localhost:5432").withUsername("test");

    return new CreateDatabaseService()
        .withName(name)
        .withServiceType(DatabaseServiceType.Postgres)
        .withConnection(new DatabaseConnection().withConfig(conn));
  }

  @Override
  protected DatabaseService createEntity(CreateDatabaseService createRequest) {
    return SdkClients.adminClient().databaseServices().create(createRequest);
  }

  @Override
  protected DatabaseService getEntity(String id) {
    return SdkClients.adminClient().databaseServices().get(id);
  }

  @Override
  protected DatabaseService getEntityByName(String fqn) {
    return SdkClients.adminClient().databaseServices().getByName(fqn);
  }

  @Override
  protected DatabaseService patchEntity(String id, DatabaseService entity) {
    return SdkClients.adminClient().databaseServices().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().databaseServices().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().databaseServices().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    SdkClients.adminClient().databaseServices().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "databaseService";
  }

  @Override
  protected void validateCreatedEntity(
      DatabaseService entity, CreateDatabaseService createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertEquals(createRequest.getServiceType(), entity.getServiceType());

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }
  }

  @Override
  protected ListResponse<DatabaseService> listEntities(ListParams params) {
    return SdkClients.adminClient().databaseServices().list(params);
  }

  @Override
  protected DatabaseService getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().databaseServices().get(id, fields);
  }

  @Override
  protected DatabaseService getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().databaseServices().getByName(fqn, fields);
  }

  @Override
  protected DatabaseService getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().databaseServices().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().databaseServices().getVersionList(id);
  }

  @Override
  protected DatabaseService getVersion(UUID id, Double version) {
    return SdkClients.adminClient().databaseServices().getVersion(id.toString(), version);
  }

  // ===================================================================
  // DATABASE SERVICE-SPECIFIC TESTS
  // ===================================================================

  @Test
  void csvImportAuditLogOmitsConnectionSecretsForNonAdmin(TestNamespace ns)
      throws IOException, InterruptedException {
    String password = "csv-audit-secret-" + UUID.randomUUID();
    DatabaseService service =
        ns.trackRoot(
            getEntityType(),
            createEntity(
                createMinimalRequest(ns)
                    .withConnection(
                        new DatabaseConnection()
                            .withConfig(
                                new PostgresConnection()
                                    .withHostPort("localhost:5432")
                                    .withUsername("test")
                                    .withAuthType(new basicAuth().withPassword(password))))));
    for (String name : List.of("first", "second")) {
      SdkClients.adminClient()
          .databases()
          .create(new CreateDatabase().withName(name).withService(service.getFullyQualifiedName()));
    }

    // An unchanged re-import writes nothing and records no version, so both databases are
    // described to make this a bulk import the audit log records.
    String describedDatabases =
        exportCsvRecursive(service.getFullyQualifiedName())
            .replaceAll("(?m)^(first|second),,", "$1,,Audited database");
    CsvImportResult result =
        importCsvRecursive(service.getFullyQualifiedName(), describedDatabases, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertTrue(result.getNumberOfRowsPassed() >= 2);

    await("bulk import audit entry")
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertBulkImportAuditHasNoSecrets(service, password));
    assertEquals(
        PASSWORD_MASK,
        JsonUtils.valueToTree(getEntity(service.getId().toString()))
            .at("/connection/config/authType/password")
            .asText());
    DatabaseService reloaded =
        SdkClients.botClient().databaseServices().get(service.getId().toString());
    assertEquals(
        password,
        JsonUtils.valueToTree(reloaded).at("/connection/config/authType/password").asText());
  }

  private void assertBulkImportAuditHasNoSecrets(DatabaseService service, String password) {
    String response =
        SdkClients.testUserClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/audit/logs",
                null,
                RequestOptions.builder()
                    .queryParam("entityType", getEntityType())
                    .queryParam("entityFQN", service.getFullyQualifiedName())
                    .queryParam("eventType", "entityUpdated")
                    .build());
    JsonNode entries = JsonUtils.readTree(response).path("data");
    assertEquals(1, entries.size());
    JsonNode changeEvent = entries.get(0).path("changeEvent");
    assertEquals("bulkImport", changeEvent.at("/changeDescription/fieldsUpdated/0/name").asText());
    assertEquals(service.getId().toString(), changeEvent.path("entityId").asText());
    assertFalse(response.contains(password));
    assertFalse(response.contains("fernet:"));
    JsonNode payload = JsonUtils.readTree(changeEvent.path("entity").asText());
    assertFalse(payload.path("connection").has("config"));
  }

  @Test
  void post_databaseServiceWithPostgresConnection_200_OK(TestNamespace ns) {
    PostgresConnection conn =
        new PostgresConnection()
            .withHostPort("localhost:5432")
            .withUsername("test_user")
            .withAuthType(new basicAuth().withPassword("test_password"))
            .withDatabase("test_db");

    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("postgres_service"))
            .withServiceType(DatabaseServiceType.Postgres)
            .withConnection(new DatabaseConnection().withConfig(conn))
            .withDescription("Test Postgres service");

    DatabaseService service = createEntity(request);
    assertNotNull(service);
    assertEquals(DatabaseServiceType.Postgres, service.getServiceType());
  }

  @Test
  void post_databaseServiceWithSnowflakeConnection_200_OK(TestNamespace ns) {
    SnowflakeConnection conn =
        new SnowflakeConnection()
            .withAccount("test-account")
            .withUsername("test_user")
            .withWarehouse("test_warehouse");

    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("snowflake_service"))
            .withServiceType(DatabaseServiceType.Snowflake)
            .withConnection(new DatabaseConnection().withConfig(conn))
            .withDescription("Test Snowflake service");

    DatabaseService service = createEntity(request);
    assertNotNull(service);
    assertEquals(DatabaseServiceType.Snowflake, service.getServiceType());
  }

  @Test
  void serviceAcceptsAnEncryptedPasswordOnlyAsItsOwnStoredValue(TestNamespace ns) {
    DatabaseService source = createEntity(mysqlService(ns.prefix("cipher_source"), "source-pw"));
    String sourceToken = storedPassword(source.getId());
    assertTrue(sourceToken.startsWith("fernet:"), "The test server must encrypt secrets at rest");

    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> createEntity(mysqlService(ns.prefix("cipher_copy"), sourceToken)))
            .getStatusCode());

    putService(mysqlService(source.getName(), sourceToken));
    assertEquals("source-pw", Fernet.getInstance().decrypt(storedPassword(source.getId())));
    putService(mysqlService(source.getName(), PASSWORD_MASK));
    assertEquals("source-pw", Fernet.getInstance().decrypt(storedPassword(source.getId())));

    DatabaseService target = createEntity(mysqlService(ns.prefix("cipher_target"), "target-pw"));
    String targetToken = storedPassword(target.getId());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> putService(mysqlService(target.getName(), sourceToken)))
            .getStatusCode());
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/connection/config/authType/password")
        .put("value", sourceToken);
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    SdkClients.adminClient()
                        .databaseServices()
                        .patch(target.getId().toString(), patch))
            .getStatusCode());
    assertEquals(targetToken, storedPassword(target.getId()));
  }

  /**
   * The edit-connection form shows a stored password as the mask the server returns, and clearing
   * it sends a JSON-patch remove: the stored secret must go, not be kept or saved as "".
   */
  @Test
  void mysqlPassword_isMaskedOnRead_andRemovedByPatch(TestNamespace ns) {
    DatabaseService service = createEntity(mysqlService(ns.prefix("mask_remove"), "stored-pw"));
    String passwordPath = "/connection/config/authType/password";

    assertEquals(
        PASSWORD_MASK,
        JsonUtils.valueToTree(
                SdkClients.adminClient()
                    .databaseServices()
                    .getByName(service.getFullyQualifiedName()))
            .at(passwordPath)
            .asText());

    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch.addObject().put("op", "remove").put("path", passwordPath);
    SdkClients.adminClient().databaseServices().patch(service.getId().toString(), patch);

    assertTrue(
        storedJson(service.getId()).at(passwordPath).isMissingNode(),
        "The stored password must be gone, not saved as \"\"");
    assertTrue(
        JsonUtils.valueToTree(getEntity(service.getId().toString()))
            .at(passwordPath)
            .isMissingNode(),
        "Admin GET after remove must not show a mask");
  }

  @Test
  void serviceWithNoStoredConnectionAcceptsOnlySecretsAsTyped(TestNamespace ns) {
    DatabaseService source = createEntity(mysqlService(ns.prefix("cipher_origin"), "origin-pw"));
    String sourceToken = storedPassword(source.getId());

    DatabaseService bare =
        createEntity(
            new CreateDatabaseService()
                .withName(ns.prefix("cipher_bare"))
                .withServiceType(DatabaseServiceType.Mysql));
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> patchConnection(bare, mysqlService(bare.getName(), sourceToken)))
            .getStatusCode());
    assertEquals("", storedPassword(bare.getId()));
    patchConnection(bare, mysqlService(bare.getName(), "typed-pw"));
    assertEquals("typed-pw", Fernet.getInstance().decrypt(storedPassword(bare.getId())));
  }

  private static void patchConnection(DatabaseService service, CreateDatabaseService request) {
    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "add")
        .put("path", "/connection")
        .set("value", JsonUtils.valueToTree(request.getConnection()));
    SdkClients.adminClient().databaseServices().patch(service.getId().toString(), patch);
  }

  private static CreateDatabaseService mysqlService(String name, String password) {
    return new CreateDatabaseService()
        .withName(name)
        .withServiceType(DatabaseServiceType.Mysql)
        .withConnection(
            new DatabaseConnection()
                .withConfig(
                    new MysqlConnection()
                        .withHostPort("localhost:3306")
                        .withUsername("test_user")
                        .withAuthType(new basicAuth().withPassword(password))));
  }

  private static void putService(CreateDatabaseService request) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/services/databaseServices", request, DatabaseService.class);
  }

  private static String storedPassword(UUID id) {
    return storedJson(id).at("/connection/config/authType/password").asText();
  }

  private static JsonNode storedJson(UUID id) {
    String json =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery("SELECT json FROM dbservice_entity WHERE id = :id")
                        .bind("id", id.toString())
                        .mapTo(String.class)
                        .one());
    return JsonUtils.readTree(json);
  }

  @Test
  void post_databaseServiceWithMysqlConnection_200_OK(TestNamespace ns) {
    MysqlConnection conn =
        new MysqlConnection()
            .withHostPort("localhost:3306")
            .withUsername("test_user")
            .withAuthType(new basicAuth().withPassword("test_password"));

    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("mysql_service"))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(new DatabaseConnection().withConfig(conn))
            .withDescription("Test MySQL service");

    DatabaseService service = createEntity(request);
    assertNotNull(service);
    assertEquals(DatabaseServiceType.Mysql, service.getServiceType());
  }

  @Test
  void post_mysqlServiceWithUnknownSslConfigField_400(TestNamespace ns) {
    MysqlConnection conn =
        new MysqlConnection()
            .withHostPort("localhost:3306")
            .withUsername("test_user")
            .withSslConfig(Map.of("sslMode", "require"));
    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("mysql_bad_ssl"))
            .withServiceType(DatabaseServiceType.Mysql)
            .withConnection(new DatabaseConnection().withConfig(conn));

    OpenMetadataException e =
        assertThrows(OpenMetadataException.class, () -> createEntity(request));
    assertEquals(400, e.getStatusCode());
    assertTrue(e.getMessage().contains("[sslMode]"), e.getMessage());
  }

  @Test
  void post_mysqlServiceWithValidSslConfig_200_OK(TestNamespace ns) {
    MysqlConnection conn =
        new MysqlConnection()
            .withHostPort("localhost:3306")
            .withUsername("test_user")
            .withSslConfig(Map.of("caCertificate", "ca-pem"));

    DatabaseService service =
        createEntity(
            new CreateDatabaseService()
                .withName(ns.prefix("mysql_ssl"))
                .withServiceType(DatabaseServiceType.Mysql)
                .withConnection(new DatabaseConnection().withConfig(conn)));
    assertNotNull(service.getConnection());
  }

  @Test
  void put_databaseServiceDescription_200_OK(TestNamespace ns) {
    CreateDatabaseService request = createMinimalRequest(ns);
    request.setName(ns.prefix("service_update_desc"));
    request.setDescription("Initial description");

    DatabaseService service = createEntity(request);
    assertEquals("Initial description", service.getDescription());

    // Update description
    service.setDescription("Updated description");
    DatabaseService updated = patchEntity(service.getId().toString(), service);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void put_updateWithoutConnection_preservesExistingConnection_200(TestNamespace ns) {
    CreateDatabaseService request = createMinimalRequest(ns);
    request.setName(ns.prefix("service_unmask_null_conn"));

    DatabaseService service = createEntity(request);
    assertNotNull(service.getConnection());

    CreateDatabaseService updateRequest =
        new CreateDatabaseService()
            .withName(service.getName())
            .withServiceType(DatabaseServiceType.Postgres)
            .withDescription("Updated via PUT without connection");

    HttpResponse<String> response = putAs(updateRequest, SdkClients.getAdminToken());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 201,
        "PUT omitting connection on an existing service with a connection must not NPE: "
            + response.statusCode()
            + " "
            + response.body());

    DatabaseService reFetched = getEntity(service.getId().toString());
    assertEquals("Updated via PUT without connection", reFetched.getDescription());
    assertNotNull(reFetched.getConnection(), "Existing connection must be preserved, not wiped");
  }

  @Test
  void put_updateWithoutConnection_whenNoExistingConnection_200(TestNamespace ns) {
    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("service_no_conn_at_all"))
            .withServiceType(DatabaseServiceType.Postgres)
            .withDescription("Initial description");

    DatabaseService service = createEntity(request);
    assertNull(service.getConnection());

    CreateDatabaseService updateRequest =
        new CreateDatabaseService()
            .withName(service.getName())
            .withServiceType(DatabaseServiceType.Postgres)
            .withDescription("Updated description, still no connection");

    HttpResponse<String> response = putAs(updateRequest, SdkClients.getAdminToken());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 201,
        "PUT with no connection on either side must not NPE: "
            + response.statusCode()
            + " "
            + response.body());
  }

  @Test
  void test_databaseServiceVersionHistory(TestNamespace ns) {
    CreateDatabaseService request = createMinimalRequest(ns);
    request.setName(ns.prefix("service_version"));
    request.setDescription("Initial description");

    DatabaseService service = createEntity(request);
    Double initialVersion = service.getVersion();

    // Update to create new version
    service.setDescription("Updated description");
    DatabaseService updated = patchEntity(service.getId().toString(), service);
    assertTrue(updated.getVersion() > initialVersion);

    // Check version history
    EntityHistory history = getVersionHistory(service.getId());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 1);
  }

  @Test
  void test_databaseServiceSoftDeleteRestore(TestNamespace ns) {
    CreateDatabaseService request = createMinimalRequest(ns);
    request.setName(ns.prefix("service_delete"));

    DatabaseService service = createEntity(request);
    assertNotNull(service.getId());

    // Soft delete
    deleteEntity(service.getId().toString());

    // Should still be retrievable with include=deleted
    DatabaseService deleted = getEntityIncludeDeleted(service.getId().toString());
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(service.getId().toString());

    // Should be back to normal
    DatabaseService restored = getEntity(service.getId().toString());
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_databaseServiceNameUniqueness(TestNamespace ns) {
    String serviceName = ns.prefix("unique_service");
    CreateDatabaseService request1 = createMinimalRequest(ns);
    request1.setName(serviceName);

    DatabaseService service1 = createEntity(request1);
    assertNotNull(service1);

    // Attempt to create duplicate
    CreateDatabaseService request2 = createMinimalRequest(ns);
    request2.setName(serviceName);

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate database service should fail");
  }

  @Test
  void test_listDatabaseServices(TestNamespace ns) {
    // Create multiple services
    for (int i = 0; i < 3; i++) {
      CreateDatabaseService request = createMinimalRequest(ns);
      request.setName(ns.prefix("list_service_" + i));
      createEntity(request);
    }

    // List and verify
    ListParams params = new ListParams();
    params.setLimit(10);
    ListResponse<DatabaseService> response = listEntities(params);
    assertNotNull(response);
    assertTrue(response.getData().size() >= 3);
  }

  @Test
  void list_databaseServiceWithPipelinesField_populatesPipelines(TestNamespace ns) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("svc_pipe_dom"))
                    .withDescription("Isolates list query for pipelines-field test")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));

    CreateDatabaseService createRequest =
        createMinimalRequest(ns)
            .withName(ns.prefix("svc_pipe"))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService service = createEntity(createRequest);

    CreateIngestionPipeline pipelineRequest =
        new CreateIngestionPipeline()
            .withName(ns.prefix("ingestion_pipe"))
            .withPipelineType(PipelineType.METADATA)
            .withService(service.getEntityReference())
            .withSourceConfig(
                new SourceConfig()
                    .withConfig(new DatabaseServiceMetadataPipeline().withMarkDeletedTables(true)))
            .withAirflowConfig(new AirflowConfig());
    IngestionPipeline pipeline =
        SdkClients.adminClient().ingestionPipelines().create(pipelineRequest);

    ListParams params = new ListParams().withDomain(domain.getFullyQualifiedName()).withLimit(1000);
    params.setFields("pipelines");
    ListResponse<DatabaseService> response = listEntities(params);

    DatabaseService listed =
        response.getData().stream()
            .filter(s -> s.getId().equals(service.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(listed, "Created service should be present in list response");
    assertNotNull(
        listed.getPipelines(), "fields=pipelines must populate pipelines on the service endpoint");
    assertTrue(
        listed.getPipelines().stream().anyMatch(p -> p.getId().equals(pipeline.getId())),
        "Service should include the ingestion pipeline when fields=pipelines");
  }

  @Test
  void post_validDatabaseService_as_admin_200_ok(TestNamespace ns) {
    CreateDatabaseService request1 = createMinimalRequest(ns);
    request1.setName(ns.prefix("service_1"));
    request1.setDescription(null);
    DatabaseService service1 = createEntity(request1);
    assertNotNull(service1);
    assertNull(service1.getDescription());

    CreateDatabaseService request2 = createMinimalRequest(ns);
    request2.setName(ns.prefix("service_2"));
    request2.setDescription("Test description");
    DatabaseService service2 = createEntity(request2);
    assertNotNull(service2);
    assertEquals("Test description", service2.getDescription());

    CreateDatabaseService request3 = createMinimalRequest(ns);
    request3.setName(ns.prefix("service_3"));
    request3.setConnection(null);
    DatabaseService service3 = createEntity(request3);
    assertNotNull(service3);
    assertNull(service3.getConnection());
  }

  @Test
  @org.junit.jupiter.api.Disabled(
      "Entity already exists conflict - needs test isolation investigation")
  void put_updateDatabaseService_as_admin_2xx(TestNamespace ns) {
    CreateDatabaseService request = createMinimalRequest(ns);
    request.setName(ns.prefix("update_service"));
    request.setDescription(null);
    DatabaseService service = createEntity(request);
    assertNull(service.getDescription());

    service.setDescription("Updated description");
    DatabaseService updated = patchEntity(service.getId().toString(), service);
    assertEquals("Updated description", updated.getDescription());

    SnowflakeConnection snowflakeConnection =
        new SnowflakeConnection().withUsername("test").withPassword("test12");
    DatabaseConnection databaseConnection =
        new DatabaseConnection().withConfig(snowflakeConnection);

    CreateDatabaseService updateRequest =
        new CreateDatabaseService()
            .withName(service.getName())
            .withServiceType(DatabaseServiceType.Snowflake)
            .withConnection(databaseConnection);

    DatabaseService updatedService =
        SdkClients.adminClient().databaseServices().create(updateRequest);
    assertNotNull(updatedService.getConnection());

    ConnectionArguments connectionArguments =
        new ConnectionArguments()
            .withAdditionalProperty("credentials", "/tmp/creds.json")
            .withAdditionalProperty("client_email", "ingestion-bot@domain.com");
    ConnectionOptions connectionOptions =
        new ConnectionOptions()
            .withAdditionalProperty("key1", "value1")
            .withAdditionalProperty("key2", "value2");
    snowflakeConnection
        .withConnectionArguments(connectionArguments)
        .withConnectionOptions(connectionOptions);

    updatedService.getConnection().setConfig(snowflakeConnection);
    DatabaseService finalService = patchEntity(updatedService.getId().toString(), updatedService);
    assertNotNull(finalService.getConnection());
  }

  @Test
  void post_put_invalidConnection_as_admin_4xx(TestNamespace ns) {
    RedshiftConnection redshiftConnection =
        new RedshiftConnection().withHostPort("localhost:3300").withUsername("test");
    DatabaseConnection dbConn = new DatabaseConnection().withConfig(redshiftConnection);

    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix("invalid_connection"))
            .withServiceType(DatabaseServiceType.Snowflake)
            .withConnection(dbConn);

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating service with mismatched connection type should fail");

    CreateDatabaseService validRequest = createMinimalRequest(ns);
    validRequest.setName(ns.prefix("valid_for_invalid_update"));
    DatabaseService service = createEntity(validRequest);

    MysqlConnection mysqlConnection =
        new MysqlConnection().withHostPort("localhost:3300").withUsername("test");
    DatabaseConnection invalidConnection = new DatabaseConnection().withConfig(mysqlConnection);
    service.setConnection(invalidConnection);

    DatabaseService finalService = service;
    assertThrows(
        Exception.class,
        () -> patchEntity(finalService.getId().toString(), finalService),
        "Updating service with incompatible connection type should fail");
  }

  @Test
  void put_testConnectionResult_200(TestNamespace ns) {
    CreateDatabaseService request = createMinimalRequest(ns);
    request.setName(ns.prefix("test_connection_result"));
    DatabaseService service = createEntity(request);
    assertNull(service.getTestConnectionResult());

    TestConnectionResult testResult =
        new TestConnectionResult()
            .withStatus(TestConnectionResultStatus.SUCCESSFUL)
            .withLastUpdatedAt(System.currentTimeMillis());

    // Use dedicated SDK method for adding test connection result
    DatabaseService updated =
        SdkClients.adminClient()
            .databaseServices()
            .addTestConnectionResult(service.getId(), testResult);

    assertNotNull(updated.getTestConnectionResult());
    assertEquals(
        TestConnectionResultStatus.SUCCESSFUL, updated.getTestConnectionResult().getStatus());

    // testConnectionResult requires explicit field request
    DatabaseService storedService =
        getEntityWithFields(service.getId().toString(), "testConnectionResult");
    assertNotNull(
        storedService.getTestConnectionResult(), "Test connection result should be persisted");
    assertEquals(
        TestConnectionResultStatus.SUCCESSFUL, storedService.getTestConnectionResult().getStatus());
  }

  /**
   * Builds service → database → schema → table so the shared recursive-hard-delete regression
   * ({@link BaseServiceIT#recursiveHardDelete_serviceSubtree_leavesNoOrphansAndSearchClean}) can
   * verify the bulk-delete optimization for the database hierarchy (Table / DatabaseSchema /
   * Database carry {@code descendantsCoveredByAncestorCascade=true}).
   */
  @Override
  protected DeletableSubtree createDeletableSubtree(TestNamespace ns) {
    DatabaseService service =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("del_subtree_svc")));
    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db1"))
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("s1"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("t1"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("c1").withDataType(ColumnDataType.INT))));
    // The column_search_index cleanup on recursive hard delete is covered by the unit test
    // SearchRepositoryBehaviorTest and the scale IT ServiceDeleteSearchCleanupScaleIT. It is not
    // asserted here: under the full concurrent IT suite the per-delete column delete-by-query
    // contends on the shared column_search_index, delaying visibility of a freshly indexed column
    // doc past the precondition timeout and flaking this otherwise-unrelated regression.
    return new DeletableSubtree(
        service.getId().toString(),
        List.of(database.getId().toString(), schema.getId().toString(), table.getId().toString()),
        List.of(new SearchDoc("table_search_index", table.getId().toString())));
  }

  @Test
  void test_importExportRecursive_withColumnTagsAndGlossaryTerms(TestNamespace ns)
      throws IOException, InterruptedException {
    String serviceName = ns.prefix("import_export_recursive_tags_service");

    DatabaseService service = createEntity(createMinimalRequest(ns).withName(serviceName));

    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db1"))
                    .withService(service.getFullyQualifiedName()));

    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema1"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withDescription("Test schema for column tags"));

    Column column1 =
        new Column()
            .withName("sensitive_column")
            .withDataType(ColumnDataType.VARCHAR)
            .withDataLength(255)
            .withDescription("Column with PII tag");

    Column column2 =
        new Column()
            .withName("business_column")
            .withDataType(ColumnDataType.INT)
            .withDescription("Column with glossary term");

    Column nestedColumn =
        new Column()
            .withName("address")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(
                List.of(
                    new Column()
                        .withName("street")
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(255)
                        .withDescription("Street address - should get tags")));

    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("test_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(List.of(column1, column2, nestedColumn))
                    .withDescription("Test table for column tags and glossary terms"));

    SharedEntities shared = SharedEntities.get();

    String exportedCsv = exportCsvRecursive(service.getFullyQualifiedName());
    assertNotNull(exportedCsv);
    assertTrue(
        exportedCsv.contains("sensitive_column"), "Exported CSV should contain column names");
    assertTrue(exportedCsv.contains("business_column"), "Exported CSV should contain column names");
    assertTrue(
        exportedCsv.contains("address.street"), "Exported CSV should contain nested column names");

    String[] lines = exportedCsv.split("\n");
    String header = lines[0];
    StringBuilder modifiedCsv = new StringBuilder();
    modifiedCsv.append(header).append("\n");

    for (int i = 1; i < lines.length; i++) {
      String line = lines[i];
      if (line.contains("sensitive_column") && line.contains("column")) {
        line = addColumnTags(line, shared.PERSONAL_DATA_TAG_LABEL.getTagFQN());
      } else if (line.contains("business_column") && line.contains("column")) {
        line = addColumnGlossaryTerms(line, shared.GLOSSARY1_TERM1_LABEL.getTagFQN());
      } else if (line.contains("address.street") && line.contains("column")) {
        line = addColumnTags(line, shared.PERSONAL_DATA_TAG_LABEL.getTagFQN());
        line = addColumnGlossaryTerms(line, shared.GLOSSARY1_TERM1_LABEL.getTagFQN());
      }
      modifiedCsv.append(line).append("\n");
    }

    CsvImportResult result =
        importCsvRecursive(service.getFullyQualifiedName(), modifiedCsv.toString(), false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns,tags");
    assertNotNull(updatedTable);
    assertNotNull(updatedTable.getColumns());

    Column sensitiveColumn =
        updatedTable.getColumns().stream()
            .filter(c -> "sensitive_column".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(sensitiveColumn, "Sensitive column should exist");
    assertNotNull(sensitiveColumn.getTags(), "Sensitive column should have tags");
    assertTrue(
        sensitiveColumn.getTags().stream()
            .anyMatch(tag -> tag.getTagFQN().contains("PersonalData")),
        "Sensitive column should have PersonalData tag");

    Column businessColumn =
        updatedTable.getColumns().stream()
            .filter(c -> "business_column".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(businessColumn, "Business column should exist");
    assertNotNull(businessColumn.getTags(), "Business column should have tags");
    assertTrue(
        businessColumn.getTags().stream()
            .anyMatch(tag -> tag.getSource() == TagLabel.TagSource.GLOSSARY),
        "Business column should have glossary term");

    Column addressColumn =
        updatedTable.getColumns().stream()
            .filter(c -> "address".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(addressColumn, "Address column should exist");
    assertNotNull(addressColumn.getChildren(), "Address column should have children");

    Column streetColumn =
        addressColumn.getChildren().stream()
            .filter(c -> "street".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(streetColumn, "Street nested column should exist");
    assertNotNull(streetColumn.getTags(), "Street nested column should have tags");
    assertTrue(
        streetColumn.getTags().stream().anyMatch(tag -> tag.getTagFQN().contains("PersonalData")),
        "Street nested column should have PersonalData tag");
    assertTrue(
        streetColumn.getTags().stream()
            .anyMatch(tag -> tag.getSource() == TagLabel.TagSource.GLOSSARY),
        "Street nested column should have glossary term");

    // Phase 2: Test tag REMOVAL via CSV import
    // Export the CSV again (now with tags)
    String exportedCsvWithTags = exportCsvRecursive(service.getFullyQualifiedName());
    assertNotNull(exportedCsvWithTags);

    // Remove tags from sensitive_column and glossary term from business_column
    String[] linesWithTags = exportedCsvWithTags.split("\n");
    String headerWithTags = linesWithTags[0];
    StringBuilder csvWithRemovedTags = new StringBuilder();
    csvWithRemovedTags.append(headerWithTags).append("\n");

    for (int i = 1; i < linesWithTags.length; i++) {
      String line = linesWithTags[i];
      if (line.contains("sensitive_column") && line.contains("column")) {
        // Remove the classification tag from sensitive_column
        line = removeColumnTags(line);
      } else if (line.contains("business_column") && line.contains("column")) {
        // Remove the glossary term from business_column
        line = removeColumnGlossaryTerms(line);
      }
      // Keep address.street tags intact to verify partial removal works
      csvWithRemovedTags.append(line).append("\n");
    }

    // Import CSV with removed tags
    CsvImportResult removalResult =
        importCsvRecursive(service.getFullyQualifiedName(), csvWithRemovedTags.toString(), false);
    assertEquals(ApiStatus.SUCCESS, removalResult.getStatus());

    // Verify tags were removed
    Table tableAfterRemoval =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns,tags");
    assertNotNull(tableAfterRemoval);

    // Verify sensitive_column no longer has classification tag
    Column sensitiveColumnAfterRemoval =
        tableAfterRemoval.getColumns().stream()
            .filter(c -> "sensitive_column".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(sensitiveColumnAfterRemoval, "Sensitive column should still exist");
    assertTrue(
        sensitiveColumnAfterRemoval.getTags() == null
            || sensitiveColumnAfterRemoval.getTags().stream()
                .noneMatch(tag -> tag.getTagFQN().contains("PersonalData")),
        "Sensitive column should NOT have PersonalData tag after removal");

    // Verify business_column no longer has glossary term
    Column businessColumnAfterRemoval =
        tableAfterRemoval.getColumns().stream()
            .filter(c -> "business_column".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(businessColumnAfterRemoval, "Business column should still exist");
    assertTrue(
        businessColumnAfterRemoval.getTags() == null
            || businessColumnAfterRemoval.getTags().stream()
                .noneMatch(tag -> tag.getSource() == TagLabel.TagSource.GLOSSARY),
        "Business column should NOT have glossary term after removal");

    // Verify address.street STILL has its tags (we didn't remove them)
    Column addressColumnAfterRemoval =
        tableAfterRemoval.getColumns().stream()
            .filter(c -> "address".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(addressColumnAfterRemoval, "Address column should still exist");
    Column streetColumnAfterRemoval =
        addressColumnAfterRemoval.getChildren().stream()
            .filter(c -> "street".equals(c.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(streetColumnAfterRemoval, "Street nested column should still exist");
    assertNotNull(streetColumnAfterRemoval.getTags(), "Street column should still have tags");
    assertTrue(
        streetColumnAfterRemoval.getTags().stream()
            .anyMatch(tag -> tag.getTagFQN().contains("PersonalData")),
        "Street column should STILL have PersonalData tag (not removed)");
    assertTrue(
        streetColumnAfterRemoval.getTags().stream()
            .anyMatch(tag -> tag.getSource() == TagLabel.TagSource.GLOSSARY),
        "Street column should STILL have glossary term (not removed)");
  }

  @Test
  void test_importExportRecursive_escapesFormulaCellsOnce(TestNamespace ns)
      throws IOException, InterruptedException {
    DatabaseService service =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("formula_service")));
    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db"))
                    .withService(service.getFullyQualifiedName())
                    .withDescription("=HYPERLINK(\"http://example.com\")"));
    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withDescription("- schema bullet"));
    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withDescription("'=already quoted")
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));

    String exportedCsv = exportCsvRecursive(service.getFullyQualifiedName());
    // Schema and table rows come from the nested database export; each cell is escaped once.
    assertTrue(exportedCsv.contains(",'- schema bullet,"), exportedCsv);
    assertFalse(exportedCsv.contains("''- schema bullet"), exportedCsv);
    assertTrue(exportedCsv.contains(",''=already quoted,"), exportedCsv);
    assertFalse(exportedCsv.contains("'''=already quoted"), exportedCsv);

    CsvImportResult result =
        importCsvRecursive(service.getFullyQualifiedName(), exportedCsv, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());

    OpenMetadataClient client = SdkClients.adminClient();
    assertEquals(
        "=HYPERLINK(\"http://example.com\")",
        client.databases().getByName(database.getFullyQualifiedName()).getDescription());
    assertEquals(
        "- schema bullet",
        client.databaseSchemas().getByName(schema.getFullyQualifiedName()).getDescription());
    assertEquals(
        "'=already quoted",
        client.tables().getByName(table.getFullyQualifiedName()).getDescription());
  }

  @Test
  void test_importExportRecursive_preservesTableConstraints(TestNamespace ns)
      throws IOException, InterruptedException {
    String serviceName = ns.prefix("import_export_recursive_constraints_service");
    DatabaseService service = createEntity(createMinimalRequest(ns).withName(serviceName));

    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db1"))
                    .withService(service.getFullyQualifiedName()));

    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema1"))
                    .withDatabase(database.getFullyQualifiedName()));

    // Referenced table for the FOREIGN_KEY (exercises the table-to-table RELATED_TO edge path).
    Table refTable =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("ref_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column().withName("ref_id").withDataType(ColumnDataType.BIGINT))));
    String refIdFqn = refTable.getFullyQualifiedName() + ".ref_id";

    List<TableConstraint> constraints =
        List.of(
            new TableConstraint()
                .withConstraintType(TableConstraint.ConstraintType.PRIMARY_KEY)
                .withColumns(List.of("id")),
            new TableConstraint()
                .withConstraintType(TableConstraint.ConstraintType.UNIQUE)
                .withColumns(List.of("email")),
            new TableConstraint()
                .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                .withColumns(List.of("ref_fk"))
                .withReferredColumns(List.of(refIdFqn)));

    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("constrained_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                            new Column()
                                .withName("email")
                                .withDataType(ColumnDataType.VARCHAR)
                                .withDataLength(255),
                            new Column().withName("ref_fk").withDataType(ColumnDataType.BIGINT)))
                    .withTableConstraints(constraints));

    assertEquals(
        3, table.getTableConstraints().size(), "Table should start with 3 table constraints");

    // Recursive export then re-import unchanged: this is the whole-tree path the UI uses when
    // importing at service/database/schema level. The recursive CSV has no column for table
    // constraints, so a round trip must not drop them.
    String exportedCsv = exportCsvRecursive(service.getFullyQualifiedName());
    assertNotNull(exportedCsv);

    CsvImportResult result =
        importCsvRecursive(service.getFullyQualifiedName(), exportedCsv, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus());

    Table reloaded =
        SdkClients.adminClient()
            .tables()
            .getByName(table.getFullyQualifiedName(), "tableConstraints");
    assertNotNull(
        reloaded.getTableConstraints(),
        "Table constraints must survive a recursive CSV round trip");
    assertEquals(
        3,
        reloaded.getTableConstraints().size(),
        "PRIMARY_KEY, UNIQUE and FOREIGN_KEY constraints must all be preserved after recursive import");
    assertTrue(
        reloaded.getTableConstraints().stream()
            .anyMatch(c -> c.getConstraintType() == TableConstraint.ConstraintType.PRIMARY_KEY),
        "PRIMARY_KEY constraint must be preserved after a recursive import");
    assertTrue(
        reloaded.getTableConstraints().stream()
            .anyMatch(c -> c.getConstraintType() == TableConstraint.ConstraintType.UNIQUE),
        "UNIQUE constraint must be preserved after a recursive import");
    // FOREIGN_KEY carries the referenced-table linkage (referredColumns); it must survive intact.
    TableConstraint fk =
        reloaded.getTableConstraints().stream()
            .filter(c -> c.getConstraintType() == TableConstraint.ConstraintType.FOREIGN_KEY)
            .findFirst()
            .orElse(null);
    assertNotNull(fk, "FOREIGN_KEY constraint must be preserved after a recursive import");
    assertEquals(
        List.of(refIdFqn),
        fk.getReferredColumns(),
        "FOREIGN_KEY referredColumns (referenced-table linkage) must be preserved");

    // The FOREIGN_KEY also materializes a RELATED_TO relationship edge (the ER/graph link between
    // the two tables). The recursive/bulk import path clears and rebuilds relationships, so assert
    // the edge itself survives -- not just the tableConstraints JSON. Reading it from the DAO keeps
    // this deterministic (the search-backed ER endpoint is eventually consistent).
    List<CollectionDAO.EntityRelationshipRecord> fkEdges =
        Entity.getCollectionDAO()
            .relationshipDAO()
            .findTo(table.getId(), Entity.TABLE, Relationship.RELATED_TO.ordinal());
    assertTrue(
        fkEdges.stream().anyMatch(r -> refTable.getId().equals(r.getId())),
        "FOREIGN_KEY RELATED_TO edge (table -> referenced table) must survive a recursive import");
  }

  @Test
  void test_importExportRecursive_preservesColumnCustomProperties(TestNamespace ns)
      throws Exception {
    String serviceName = ns.prefix("import_export_recursive_col_ext_service");
    DatabaseService service = createEntity(createMinimalRequest(ns).withName(serviceName));

    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db1"))
                    .withService(service.getFullyQualifiedName()));

    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema1"))
                    .withDatabase(database.getFullyQualifiedName()));

    // A table-level custom property is defined and set alongside column-level custom properties.
    // This is the realistic governance scenario AND the regression trigger: the bulk import update
    // path used to blanket-delete every entity_extension row for a table that carried table-level
    // extension, which also wiped the column-level custom properties.
    OpenMetadataClient client = SdkClients.adminClient();
    String tableProp = "csvRoundTripGovOwner";
    addStringCustomPropertyToEntityType(client, "table", tableProp);

    // Columns carry free-form custom properties (column.extension).
    Column idColumn =
        new Column()
            .withName("id")
            .withDataType(ColumnDataType.BIGINT)
            .withExtension(Map.of("colGovOwner", "id-col@example.com"));
    Column emailColumn =
        new Column()
            .withName("email")
            .withDataType(ColumnDataType.VARCHAR)
            .withDataLength(255)
            .withExtension(Map.of("colGovOwner", "email-col@example.com"));

    Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("col_ext_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(List.of(idColumn, emailColumn))
                    .withExtension(Map.of(tableProp, "table-gov-owner@example.com")));

    // Precondition: table-level and column-level custom properties persisted on create.
    Table created =
        SdkClients.adminClient()
            .tables()
            .getByName(table.getFullyQualifiedName(), "columns,extension");
    assertNotNull(created.getExtension(), "Table custom property should persist on create");
    assertNotNull(
        columnByName(created, "id").getExtension(),
        "Column custom properties should persist on create");

    // Recursive export then re-import unchanged (the whole-tree path the UI uses at
    // service/database/schema level). The recursive CSV has no column for column custom
    // properties, so a round trip must not drop them.
    String exportedCsv = exportCsvRecursive(service.getFullyQualifiedName());
    assertNotNull(exportedCsv);

    CsvImportResult result =
        importCsvRecursive(service.getFullyQualifiedName(), exportedCsv, false);
    assertEquals(ApiStatus.SUCCESS, result.getStatus());

    Table reloaded =
        SdkClients.adminClient()
            .tables()
            .getByName(table.getFullyQualifiedName(), "columns,extension");
    // Table-level custom property must survive (and must not take column-level ones down with it).
    assertNotNull(
        reloaded.getExtension(), "Table custom property must survive a recursive CSV round trip");
    assertTrue(
        reloaded.getExtension().toString().contains("table-gov-owner@example.com"),
        "Table custom property value must be preserved after a recursive import");
    assertNotNull(
        columnByName(reloaded, "id").getExtension(),
        "Column 'id' custom properties must survive a recursive CSV round trip");
    assertTrue(
        columnByName(reloaded, "id").getExtension().toString().contains("id-col@example.com"),
        "Column 'id' custom property value must be preserved after a recursive import");
    assertNotNull(
        columnByName(reloaded, "email").getExtension(),
        "Column 'email' custom properties must survive a recursive CSV round trip");
    assertTrue(
        columnByName(reloaded, "email").getExtension().toString().contains("email-col@example.com"),
        "Column 'email' custom property value must be preserved after a recursive import");
  }

  private Column columnByName(Table table, String name) {
    return table.getColumns().stream()
        .filter(c -> name.equals(c.getName()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Column not found: " + name));
  }

  /** Idempotently defines a String custom property on an entity type (e.g. "table"). */
  private void addStringCustomPropertyToEntityType(
      OpenMetadataClient client, String entityTypeName, String propertyName) throws Exception {
    Type stringType =
        JsonUtils.readValue(
            client
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/metadata/types/name/string", null),
            Type.class);
    Type entityType =
        JsonUtils.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/metadata/types/name/" + entityTypeName, null),
            Type.class);
    CustomProperty customProperty =
        new CustomProperty()
            .withName(propertyName)
            .withDescription("CSV round-trip test custom property: " + propertyName)
            .withPropertyType(stringType.getEntityReference());
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + entityType.getId().toString(),
            customProperty,
            Type.class);
  }

  private String addColumnTags(String csvLine, String tagFQN) {
    String[] parts = splitCsvRow(csvLine);
    if (parts.length >= 5) {
      if (parts[4] == null || parts[4].trim().isEmpty() || parts[4].equals("\"\"")) {
        parts[4] = "\"" + tagFQN + "\"";
      } else {
        String existingTags = parts[4].replaceAll("\"", "");
        parts[4] = "\"" + existingTags + ";" + tagFQN + "\"";
      }
    }
    return String.join(",", parts);
  }

  private String addColumnGlossaryTerms(String csvLine, String glossaryTermFQN) {
    String[] parts = splitCsvRow(csvLine);
    if (parts.length >= 6) {
      if (parts[5] == null || parts[5].trim().isEmpty() || parts[5].equals("\"\"")) {
        parts[5] = "\"" + glossaryTermFQN + "\"";
      } else {
        String existingTerms = parts[5].replaceAll("\"", "");
        parts[5] = "\"" + existingTerms + ";" + glossaryTermFQN + "\"";
      }
    }
    return String.join(",", parts);
  }

  private String removeColumnTags(String csvLine) {
    String[] parts = splitCsvRow(csvLine);
    if (parts.length >= 5) {
      parts[4] = "";
    }
    return String.join(",", parts);
  }

  private String removeColumnGlossaryTerms(String csvLine) {
    String[] parts = splitCsvRow(csvLine);
    if (parts.length >= 6) {
      parts[5] = "";
    }
    return String.join(",", parts);
  }

  private String exportCsvRecursive(String entityName) throws IOException, InterruptedException {
    String serverUrl = SdkClients.getServerUrl();
    String token = SdkClients.getAdminToken();

    HttpClient client = HttpClient.newHttpClient();
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    serverUrl
                        + "/v1/services/databaseServices/name/"
                        + entityName
                        + "/export?recursive=true"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .GET()
            .build();

    HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

    if (response.statusCode() != 200) {
      throw new RuntimeException(
          "Failed to export CSV. Status: " + response.statusCode() + ", Body: " + response.body());
    }

    return response.body();
  }

  @Test
  void test_recursiveImportCannotEditEntitiesOutsideCallerPermissions(TestNamespace ns)
      throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("csvOwner");
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    DatabaseService ownedService =
        createEntity(
            createMinimalRequest(ns)
                .withName(ns.prefix("owned_svc"))
                .withOwners(List.of(owner.getEntityReference())));

    DatabaseService otherService =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("other_svc")));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("db"))
                    .withService(otherService.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                    .withDescription("Original table description"));

    String foreignRows =
        exportCsvRecursive(otherService.getFullyQualifiedName())
            .replace("Original table description", "Rewritten by another service import");
    CsvImportResult result =
        importCsvRecursive(ownedService.getFullyQualifiedName(), foreignRows, false, ownerToken);

    assertTrue(result.getNumberOfRowsFailed() > 0, result.getImportResultsCsv());
    assertEquals(
        "Original table description",
        admin.tables().get(table.getId().toString()).getDescription());
  }

  @Test
  void test_recursiveImportChecksEachNewRowAgainstItsOwnType(TestNamespace ns)
      throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    // Owns the service but may not create tables: creating the database must not cover them
    Rule denyTables =
        new Rule()
            .withName("denyCreateTable")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.CREATE));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("denyTablePolicy"))
                    .withRules(List.of(denyTables)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("denyTableRole"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = ns.shortPrefix("csvNoTables");
    User owner =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    DatabaseService service =
        createEntity(
            createMinimalRequest(ns)
                .withName(ns.prefix("notables_svc"))
                .withOwners(List.of(owner.getEntityReference())));
    Database newDb = createDatabaseHierarchy(admin, service, ns.prefix("new_db"), owner);
    String exported = exportCsvRecursive(service.getFullyQualifiedName());
    admin
        .databases()
        .delete(newDb.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    String tableFqn = newDb.getFullyQualifiedName() + ".schema.table";

    for (boolean dryRun : List.of(true, false)) {
      CsvImportResult result =
          importCsvRecursive(service.getFullyQualifiedName(), exported, dryRun, ownerToken);
      assertTrue(result.getNumberOfRowsFailed() > 0, result.getImportResultsCsv());
    }
    assertNotNull(admin.databases().getByName(newDb.getFullyQualifiedName()));
    assertThrows(OpenMetadataException.class, () -> admin.tables().getByName(tableFqn));
  }

  // The rows edit a column's display name: the caller, with the default DataConsumer role, may edit
  // any description, as over REST, but not a display name. An unchanged row fails too: it names a
  // column, and passing it would tell the caller which guesses match a table they cannot edit.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_recursiveImportCannotEditColumnsOfTableOutsideCallerPermissions(
      boolean rewritten, TestNamespace ns) throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    String run = rewritten ? "rewritten" : "unchanged";
    String userName = ns.shortPrefix("csvColOwner" + run);
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    DatabaseService ownedService =
        createEntity(
            createMinimalRequest(ns)
                .withName(ns.prefix("col_owned_svc_" + run))
                .withOwners(List.of(owner.getEntityReference())));
    DatabaseService otherService =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("col_other_svc_" + run)));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("col_db"))
                    .withService(otherService.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("col_schema"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("col_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("id")
                                .withDataType(ColumnDataType.INT)
                                .withDisplayName("Original column name"))));

    // Only the column rows of the foreign table, so the table-level check does not run
    String exported = exportCsvRecursive(otherService.getFullyQualifiedName());
    String displayName = rewritten ? "Rewritten column name" : "Original column name";
    List<String> lines = exported.replace("Original column name", displayName).lines().toList();
    String columnRows =
        lines.getFirst()
            + "\n"
            + String.join(
                "\n", lines.stream().skip(1).filter(line -> line.contains(displayName)).toList());
    for (boolean dryRun : List.of(true, false)) {
      CsvImportResult result =
          importCsvRecursive(ownedService.getFullyQualifiedName(), columnRows, dryRun, ownerToken);
      assertTrue(result.getNumberOfRowsFailed() > 0, result.getImportResultsCsv());
    }
    assertEquals(
        "Original column name",
        admin
            .tables()
            .get(table.getId().toString(), "columns")
            .getColumns()
            .getFirst()
            .getDisplayName());
  }

  // One file hands a table to a team and renames one of its columns, which the default role may
  // not do but the table's owner may. The column row is checked against the table as the import
  // found it, in the dry run and the real run alike, not as the file's own table row left it.
  @Test
  void test_recursiveImportChecksColumnRowsAgainstTheTableAsItWasFound(TestNamespace ns)
      throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("csvHandover");
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.shortPrefix("csvHandoverTeam"))
                    .withTeamType(CreateTeam.TeamType.GROUP));
    // The file is imported into a service the user owns; the table it names is in another one.
    DatabaseService ownedService =
        createEntity(
            createMinimalRequest(ns)
                .withName(ns.prefix("handover_owned_svc"))
                .withOwners(List.of(owner.getEntityReference())));
    DatabaseService service =
        createEntity(createMinimalRequest(ns).withName(ns.prefix("handover_svc")));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("handover_db"))
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("handover_schema"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("handover_table"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withOwners(List.of(owner.getEntityReference()))
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("id")
                                .withDataType(ColumnDataType.INT)
                                .withDisplayName("Original column name"))));

    // Only the table's own rows, so no other entity's check runs
    List<String> lines = exportCsvRecursive(service.getFullyQualifiedName()).lines().toList();
    String rows =
        lines.getFirst()
            + "\n"
            + String.join(
                "\n",
                lines.stream()
                    .skip(1)
                    .filter(line -> line.contains(table.getFullyQualifiedName()))
                    .map(
                        line ->
                            line.replace("user:" + owner.getName(), "team:" + team.getName())
                                .replace("Original column name", "Rewritten column name"))
                    .toList());

    CsvImportResult dryRun =
        importCsvRecursive(ownedService.getFullyQualifiedName(), rows, true, ownerToken);
    CsvImportResult result =
        importCsvRecursive(ownedService.getFullyQualifiedName(), rows, false, ownerToken);

    assertEquals(0, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertEquals(dryRun.getImportResultsCsv(), result.getImportResultsCsv());
    Table stored = admin.tables().get(table.getId().toString(), "owners,columns");
    assertEquals(team.getId(), stored.getOwners().getFirst().getId());
    assertEquals("Rewritten column name", stored.getColumns().getFirst().getDisplayName());
  }

  @Test
  void test_recursiveImportChecksChildOfNewDatabaseAgainstTheDatabaseOwners(TestNamespace ns)
      throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("csvNewDbOwner");
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    DatabaseService service =
        createEntity(
            createMinimalRequest(ns)
                .withName(ns.prefix("newdb_svc"))
                .withOwners(List.of(owner.getEntityReference())));
    // A database does not inherit its service's owners, so over REST the service owner may create
    // it but not a schema in it
    Database newDb = createDatabaseHierarchy(admin, service, ns.prefix("unowned_db"), null);
    // Only the database and schema rows; table and column rows need their schema to exist
    String exported =
        String.join(
            "\n",
            exportCsvRecursive(service.getFullyQualifiedName())
                .lines()
                .filter(line -> !line.contains(",table,") && !line.contains(",column,"))
                .toList());
    admin
        .databases()
        .delete(newDb.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    for (boolean dryRun : List.of(true, false)) {
      CsvImportResult result =
          importCsvRecursive(service.getFullyQualifiedName(), exported, dryRun, ownerToken);
      assertTrue(result.getNumberOfRowsFailed() > 0, result.getImportResultsCsv());
    }
    assertNotNull(admin.databases().getByName(newDb.getFullyQualifiedName()));
    assertThrows(
        OpenMetadataException.class,
        () -> admin.databaseSchemas().getByName(newDb.getFullyQualifiedName() + ".schema"));
  }

  @Test
  void test_recursiveImportChecksColumnRowsOfTableSharingStoredProcedureFqn(TestNamespace ns)
      throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule denyColumnEdits =
        new Rule()
            .withName("denyEditTableDescription")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.EDIT_DESCRIPTION));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("denyTableDescPolicy"))
                    .withRules(List.of(denyColumnEdits)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("denyTableDescRole"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = ns.shortPrefix("csvSchemaOwner");
    User owner =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    DatabaseService service = createEntity(createMinimalRequest(ns).withName(ns.prefix("sp_svc")));
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("sp_db"))
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("sp_schema"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withOwners(List.of(owner.getEntityReference())));
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName("orders")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withOwners(List.of(admin.users().getByName("admin").getEntityReference()))
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("id")
                                .withDataType(ColumnDataType.INT)
                                .withDescription("Original column description"))));

    // A new stored procedure with the table's FQN, then column rows for that table
    String csv =
        String.join(
            "\n",
            "name*,displayName,description,owner,tags,glossaryTerms,tiers,certification,"
                + "retentionPeriod,sourceUrl,domains,extension,entityType*,fullyQualifiedName,"
                + "column.dataTypeDisplay,column.dataType,column.arrayDataType,column.dataLength,"
                + "storedProcedure.code,storedProcedure.language",
            "orders,,,,,,,,,,,,storedProcedure,"
                + table.getFullyQualifiedName()
                + ",,,,,select 1,SQL",
            "id,,Rewritten column,,,,,,,,,,column,"
                + table.getFullyQualifiedName()
                + ".id,int,INT,,,,");
    for (boolean dryRun : List.of(true, false)) {
      CsvImportResult result =
          importCsvRecursive(
              "databaseSchemas", schema.getFullyQualifiedName(), csv, dryRun, ownerToken);
      List<String> rows = result.getImportResultsCsv().lines().skip(1).toList();
      assertTrue(
          rows.stream()
              .anyMatch(row -> row.startsWith("success") && row.contains("storedProcedure")),
          result.getImportResultsCsv());
      assertTrue(
          rows.stream().anyMatch(row -> row.startsWith("failure") && row.contains(",column,")),
          result.getImportResultsCsv());
    }
    assertEquals(
        "Original column description",
        admin
            .tables()
            .get(table.getId().toString(), "columns")
            .getColumns()
            .getFirst()
            .getDescription());
  }

  @Test
  void test_recursiveImportByServiceOwnerCreatesAndUpdatesOwnHierarchy(TestNamespace ns)
      throws IOException, InterruptedException {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("csvSvcOwner");
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    String ownerToken =
        JwtAuthProvider.tokenFor(owner.getEmail(), owner.getEmail(), new String[] {}, 3600);
    DatabaseService service =
        createEntity(
            createMinimalRequest(ns)
                .withName(ns.prefix("own_svc"))
                .withOwners(List.of(owner.getEntityReference())));
    // Databases do not inherit their service's owners, so the user owns them directly.
    Database existingDb = createDatabaseHierarchy(admin, service, ns.prefix("existing_db"), owner);
    Database newDb = createDatabaseHierarchy(admin, service, ns.prefix("new_db"), owner);
    String exported = exportCsvRecursive(service.getFullyQualifiedName());
    admin
        .databases()
        .delete(newDb.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    for (boolean dryRun : List.of(true, false)) {
      CsvImportResult result =
          importCsvRecursive(service.getFullyQualifiedName(), exported, dryRun, ownerToken);
      assertEquals(0, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    }
    assertNotNull(admin.databases().getByName(newDb.getFullyQualifiedName()));
    assertNotNull(admin.tables().getByName(newDb.getFullyQualifiedName() + ".schema.table"));
    assertNotNull(admin.databases().get(existingDb.getId().toString()));
  }

  private Database createDatabaseHierarchy(
      OpenMetadataClient admin, DatabaseService service, String databaseName, User owner) {
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(databaseName)
                    .withService(service.getFullyQualifiedName())
                    .withOwners(owner == null ? null : List.of(owner.getEntityReference())));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("schema")
                    .withDatabase(database.getFullyQualifiedName()));
    admin
        .tables()
        .create(
            new CreateTable()
                .withName("table")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
    return database;
  }

  private CsvImportResult importCsvRecursive(String entityName, String csvData, boolean dryRun)
      throws IOException, InterruptedException {
    return importCsvRecursive(entityName, csvData, dryRun, SdkClients.getAdminToken());
  }

  private CsvImportResult importCsvRecursive(
      String entityName, String csvData, boolean dryRun, String token)
      throws IOException, InterruptedException {
    return importCsvRecursive("services/databaseServices", entityName, csvData, dryRun, token);
  }

  private CsvImportResult importCsvRecursive(
      String collection, String entityName, String csvData, boolean dryRun, String token)
      throws IOException, InterruptedException {
    String serverUrl = SdkClients.getServerUrl();

    HttpClient client = HttpClient.newHttpClient();
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    serverUrl
                        + "/v1/"
                        + collection
                        + "/name/"
                        + entityName
                        + "/import?recursive=true&dryRun="
                        + dryRun))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "text/plain")
            .PUT(HttpRequest.BodyPublishers.ofString(csvData))
            .build();

    HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

    if (response.statusCode() != 200) {
      throw new RuntimeException(
          "Failed to import CSV. Status: " + response.statusCode() + ", Body: " + response.body());
    }

    try {
      com.fasterxml.jackson.databind.ObjectMapper mapper =
          new com.fasterxml.jackson.databind.ObjectMapper();
      return mapper.readValue(response.body(), CsvImportResult.class);
    } catch (Exception e) {
      throw new RuntimeException("Failed to parse import result: " + e.getMessage(), e);
    }
  }

  @Test
  @ResourceLock("MULTI_DOMAIN_RULE")
  void test_csvImportEntityRuleValidation(TestNamespace ns)
      throws IOException, InterruptedException {

    // Check if rule is currently enabled and store original state
    boolean originalRuleState = EntityRulesUtil.isMultiDomainRuleEnabled(SdkClients.adminClient());

    try {
      // Enable the multi-domain rule for testing
      EntityRulesUtil.toggleMultiDomainRule(SdkClients.adminClient(), true);

      String serviceName = ns.prefix("rule_validation_service");
      DatabaseService service = createEntity(createMinimalRequest(ns).withName(serviceName));

      // Create test entities first
      Database database =
          SdkClients.adminClient()
              .databases()
              .create(
                  new CreateDatabase()
                      .withName(ns.prefix("rule_test_db"))
                      .withService(service.getFullyQualifiedName()));

      DatabaseSchema schema =
          SdkClients.adminClient()
              .databaseSchemas()
              .create(
                  new CreateDatabaseSchema()
                      .withName(ns.prefix("rule_test_schema"))
                      .withDatabase(database.getFullyQualifiedName()));

      Table table =
          SdkClients.adminClient()
              .tables()
              .create(
                  new CreateTable()
                      .withName(ns.prefix("rule_test_table"))
                      .withDatabaseSchema(schema.getFullyQualifiedName())
                      .withColumns(
                          List.of(
                              new Column()
                                  .withName("test_column")
                                  .withDataType(ColumnDataType.VARCHAR)
                                  .withDataLength(255))));

      // Create second domain for testing multiple domains
      CreateDomain domain2Request =
          new CreateDomain()
              .withName(ns.prefix("TestDomain2"))
              .withDescription("Second domain for CSV rule testing")
              .withDomainType(CreateDomain.DomainType.AGGREGATE);

      Domain domain2 = SdkClients.adminClient().domains().create(domain2Request);

      // Export current CSV
      String originalCsv = exportCsvRecursive(service.getFullyQualifiedName());
      assertNotNull(originalCsv);

      // Modify CSV to include multiple domains (violates the rule)
      String[] lines = originalCsv.split("\n");
      String header = lines[0];
      int domainsIndex = getDomainColumnIndex(header);
      StringBuilder modifiedCsv = new StringBuilder();
      modifiedCsv.append(header).append("\n");

      for (int i = 1; i < lines.length; i++) {
        String line = lines[i];
        if (line.contains(table.getName()) && line.contains("table")) {
          // Add multiple domains to the table row (semicolon-separated)
          // Using SharedEntities domain and the new domain to violate the rule
          SharedEntities shared = SharedEntities.get();
          String multipleDomains = shared.DOMAIN.getName() + ";" + domain2.getName();
          line = addDomainsToTableRow(line, domainsIndex, multipleDomains);
        }
        modifiedCsv.append(line).append("\n");
      }

      // Test with dry run first - should catch validation errors without applying changes
      try {
        CsvImportResult dryRunResult =
            importCsvRecursive(service.getFullyQualifiedName(), modifiedCsv.toString(), true);

        // Dry run should either fail entirely or report validation errors
        if (dryRunResult.getStatus() == ApiStatus.SUCCESS) {
          // Should not succeed - there should be validation failures
          assertTrue(
              dryRunResult.getNumberOfRowsFailed() > 0,
              "Dry run should have validation failures for multiple domains");

          // Check that the failure CSV contains the specific rule violation
          String resultsCsv = dryRunResult.getImportResultsCsv();
          assertNotNull(resultsCsv, "Should have results CSV with failure details");
          assertTrue(
              resultsCsv.contains("Rule [Multiple Domains are not allowed] validation failed"),
              "Should contain exact rule validation failure message: " + resultsCsv);
        } else {
          // Dry run failed entirely, which is also acceptable
          assertEquals(
              ApiStatus.PARTIAL_SUCCESS,
              dryRunResult.getStatus(),
              "Dry run should fail due to rule validation");
        }

      } catch (RuntimeException e) {
        // HTTP error is also acceptable - rule validation should prevent even dry run
        assertTrue(
            e.getMessage().contains("Rule [Multiple Domains are not allowed] validation failed"),
            "Should get exact rule validation error in dry run: " + e.getMessage());
      }

      // Also test actual import (not dry run) should fail
      try {
        CsvImportResult actualResult =
            importCsvRecursive(service.getFullyQualifiedName(), modifiedCsv.toString(), false);

        // The import should either fail entirely or report validation errors
        if (actualResult.getStatus() == ApiStatus.SUCCESS) {
          // Should not succeed - there should be validation failures
          assertTrue(
              actualResult.getNumberOfRowsFailed() > 0,
              "Import should have validation failures for multiple domains");

          // Check that the failure CSV contains the specific rule violation
          String resultsCsv = actualResult.getImportResultsCsv();
          assertNotNull(resultsCsv, "Should have results CSV with failure details");
          assertTrue(
              resultsCsv.contains("Rule [Multiple Domains are not allowed] validation failed"),
              "Should contain exact rule validation failure message: " + resultsCsv);
        } else {
          // Import failed entirely, which is also acceptable
          assertEquals(
              ApiStatus.PARTIAL_SUCCESS,
              actualResult.getStatus(),
              "Import should fail due to rule validation");
        }

      } catch (RuntimeException e) {
        // HTTP error is also acceptable - rule validation should prevent the import
        assertTrue(
            e.getMessage().contains("Rule [Multiple Domains are not allowed] validation failed"),
            "Should get exact rule validation error: " + e.getMessage());
      }

      // Verify the table still has only one domain (import should not have succeeded)
      Table verifyTable =
          SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "domains");

      if (verifyTable.getDomains() != null) {
        assertTrue(
            verifyTable.getDomains().size() <= 1,
            "Table should not have multiple domains due to rule validation");
      }

    } finally {
      // Restore the original rule state
      EntityRulesUtil.toggleMultiDomainRule(SdkClients.adminClient(), originalRuleState);
    }
  }

  private int getDomainColumnIndex(String header) {
    String[] columns = splitCsvRow(header);
    for (int i = 0; i < columns.length; i++) {
      String column = columns[i].replaceAll("\"", "").trim();
      if ("domains".equals(column)) {
        return i;
      }
    }
    // Based on CSV documentation, domains is at index 10 (0-based)
    return 10;
  }

  private String addDomainsToTableRow(String csvLine, int domainsIndex, String newDomains) {
    String[] parts = splitCsvRow(csvLine);
    if (parts.length > domainsIndex) {
      parts[domainsIndex] = "\"" + newDomains + "\"";
    }
    return String.join(",", parts);
  }

  private String[] splitCsvRow(String row) {
    // Split on commas not enclosed in quotes.
    return row.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
  }

  @Test
  void test_recursiveImportCustomPropertyExtension(TestNamespace ns)
      throws IOException, InterruptedException {
    String propName = ns.prefix("potato");
    String serverUrl = SdkClients.getServerUrl();
    String token = SdkClients.getAdminToken();
    com.fasterxml.jackson.databind.ObjectMapper mapper =
        new com.fasterxml.jackson.databind.ObjectMapper();
    HttpClient client = HttpClient.newHttpClient();

    HttpRequest getStringTypeReq =
        HttpRequest.newBuilder()
            .uri(URI.create(serverUrl + "/v1/metadata/types/name/string"))
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();
    HttpResponse<String> stringTypeResp =
        client.send(getStringTypeReq, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, stringTypeResp.statusCode(), "Should fetch string type");

    HttpRequest getTableTypeReq =
        HttpRequest.newBuilder()
            .uri(URI.create(serverUrl + "/v1/metadata/types/name/table"))
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();
    HttpResponse<String> tableTypeResp =
        client.send(getTableTypeReq, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, tableTypeResp.statusCode(), "Should fetch table type");

    com.fasterxml.jackson.databind.JsonNode stringTypeNode = mapper.readTree(stringTypeResp.body());
    com.fasterxml.jackson.databind.JsonNode tableTypeNode = mapper.readTree(tableTypeResp.body());
    String tableTypeId = tableTypeNode.get("id").asText();

    java.util.Map<String, Object> propertyTypeRef =
        java.util.Map.of(
            "id", stringTypeNode.get("id").asText(),
            "type", "type",
            "name", stringTypeNode.get("name").asText(),
            "fullyQualifiedName", stringTypeNode.get("fullyQualifiedName").asText());
    String customPropertyBody =
        mapper.writeValueAsString(
            java.util.Map.of(
                "name",
                propName,
                "description",
                "Test extension property for recursive import",
                "propertyType",
                propertyTypeRef));

    HttpRequest registerPropReq =
        HttpRequest.newBuilder()
            .uri(URI.create(serverUrl + "/v1/metadata/types/" + tableTypeId))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(customPropertyBody))
            .build();
    HttpResponse<String> registerResp =
        client.send(registerPropReq, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, registerResp.statusCode(), "Should register custom property on table type");

    try {
      DatabaseService service =
          createEntity(createMinimalRequest(ns).withName(ns.prefix("ext_svc")));
      Database database =
          SdkClients.adminClient()
              .databases()
              .create(
                  new CreateDatabase()
                      .withName(ns.prefix("ext_db"))
                      .withService(service.getFullyQualifiedName()));
      DatabaseSchema schema =
          SdkClients.adminClient()
              .databaseSchemas()
              .create(
                  new CreateDatabaseSchema()
                      .withName(ns.prefix("ext_schema"))
                      .withDatabase(database.getFullyQualifiedName()));

      String tableName = ns.prefix("ext_tbl");
      String tableFqn = schema.getFullyQualifiedName() + "." + tableName;

      // Positive case: registered custom property on table row → should succeed
      String validCsv =
          buildRecursiveCsv(
              database, schema, tableName, tableFqn, "", propName + ":s3://bucket/file.csv");
      CsvImportResult validResult =
          importCsvRecursive(service.getFullyQualifiedName(), validCsv, true);
      assertEquals(ApiStatus.SUCCESS, validResult.getStatus(), validResult.getImportResultsCsv());
      assertEquals(0, validResult.getNumberOfRowsFailed());
      assertEquals(3, validResult.getNumberOfRowsProcessed());
      assertEquals(3, validResult.getNumberOfRowsPassed());

      // Negative case: unknown custom property on table row → 1 failed row
      String badExtCsv =
          buildRecursiveCsv(
              database, schema, tableName, tableFqn, "", "unknown_prop_xyz_test:somevalue");
      CsvImportResult badResult =
          importCsvRecursive(service.getFullyQualifiedName(), badExtCsv, true);
      assertEquals(ApiStatus.PARTIAL_SUCCESS, badResult.getStatus());
      assertEquals(1, badResult.getNumberOfRowsFailed());
      assertEquals(3, badResult.getNumberOfRowsProcessed());
      assertEquals(2, badResult.getNumberOfRowsPassed());

      // Dedup case: malformed owner AND unknown extension on same row → failed=1, not 2
      String dedupCsv =
          buildRecursiveCsv(
              database,
              schema,
              tableName,
              tableFqn,
              "invalidownerformat",
              "unknown_prop_xyz_test:somevalue");
      CsvImportResult dedupResult =
          importCsvRecursive(service.getFullyQualifiedName(), dedupCsv, true);
      assertEquals(
          1,
          dedupResult.getNumberOfRowsFailed(),
          "Multi-field failure on one row must count as 1 failed row");

    } finally {
      removeCustomPropertyFromType(tableTypeId, propName, token);
    }
  }

  private String buildRecursiveCsv(
      Database database,
      DatabaseSchema schema,
      String tableName,
      String tableFqn,
      String tableOwner,
      String tableExtension) {
    String header =
        "name*,displayName,description,owner,tags,glossaryTerms,tiers,certification,"
            + "retentionPeriod,sourceUrl,domains,extension,entityType*,fullyQualifiedName,"
            + "column.dataTypeDisplay,column.dataType,column.arrayDataType,column.dataLength,"
            + "storedProcedure.code,storedProcedure.language";
    String dbRow =
        csvRow(
            database.getName(),
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "database",
            database.getFullyQualifiedName(),
            "",
            "",
            "",
            "",
            "",
            "");
    String schemaRow =
        csvRow(
            schema.getName(),
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "databaseSchema",
            schema.getFullyQualifiedName(),
            "",
            "",
            "",
            "",
            "",
            "");
    String tableRow =
        csvRow(
            tableName,
            "",
            "",
            tableOwner,
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            tableExtension,
            "table",
            tableFqn,
            "",
            "",
            "",
            "",
            "",
            "");
    return header + "\n" + dbRow + "\n" + schemaRow + "\n" + tableRow + "\n";
  }

  private void removeCustomPropertyFromType(String typeId, String propName, String token)
      throws IOException, InterruptedException {
    com.fasterxml.jackson.databind.ObjectMapper localMapper =
        new com.fasterxml.jackson.databind.ObjectMapper();
    HttpClient client = HttpClient.newHttpClient();
    String baseUrl = SdkClients.getServerUrl();
    String getUrl = baseUrl + "/v1/metadata/types/" + typeId + "?fields=customProperties";
    HttpRequest getReq =
        HttpRequest.newBuilder()
            .uri(URI.create(getUrl))
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();
    HttpResponse<String> getResp = client.send(getReq, HttpResponse.BodyHandlers.ofString());
    if (getResp.statusCode() != 200) {
      return;
    }
    com.fasterxml.jackson.databind.JsonNode typeNode = localMapper.readTree(getResp.body());
    com.fasterxml.jackson.databind.JsonNode customProps = typeNode.get("customProperties");
    if (customProps == null || !customProps.isArray()) {
      return;
    }
    for (int i = 0; i < customProps.size(); i++) {
      if (propName.equals(customProps.get(i).path("name").asText())) {
        String patchBody = "[{\"op\":\"remove\",\"path\":\"/customProperties/" + i + "\"}]";
        HttpRequest patchReq =
            HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/v1/metadata/types/" + typeId))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json-patch+json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(patchBody))
                .build();
        client.send(patchReq, HttpResponse.BodyHandlers.ofString());
        break;
      }
    }
  }

  private String csvRow(String... fields) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < fields.length; i++) {
      if (i > 0) sb.append(",");
      String field = fields[i];
      if (field.contains(",") || field.contains("\"") || field.contains("\n")) {
        sb.append('"').append(field.replace("\"", "\"\"")).append('"');
      } else {
        sb.append(field);
      }
    }
    return sb.toString();
  }
}
