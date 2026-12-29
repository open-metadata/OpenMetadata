/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.entity.ai.Env;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.DataMigrationStep;
import org.openmetadata.service.migration.utils.v213.McpServerConnectionMaskMigration;

/**
 * Runs the 2.1.3 step on both databases: a server saved before it, and its version, end up holding
 * only the mask. ADR:2026-12-15-an-mcp-servers-connection-is-stored-masked
 *
 * <p>The step names its tables, so it runs on a scratch database holding tables of the same names,
 * seeded with the row the API stored for this test's server and the plaintext connection a server
 * before 2.1.3 saved. The server's own tables are only read, for this test's row.
 */
class McpServerConnectionMaskMigrationIT {
  private static final String SERVICE = "mcp-it-mask-migration-svc";
  private static final String VERSION_EXTENSION = "mcpServer.version.0.1";
  private static final List<String> SECRETS =
      List.of("migration-env-secret", "migration-arg-secret", "migration-url-secret");
  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  @Test
  void theStepMasksAServerSavedBeforeItAndItsVersionOnce() throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Reads the embedded server's database");
    final McpServer server = createServer("mcp-mask-migration-" + UUID.randomUUID());
    final String plaintext = withPlaintextConnection(storedJson(server.getId()));

    ScratchDatabase.withDatabase(
        handle -> {
          createTables(handle);
          seed(handle, server.getId(), plaintext);
          assertTrue(
              storedRows(handle, server.getId()).contains("migration-env-secret"),
              "the seeded row is plaintext");

          McpServerConnectionMaskMigration.migrate(handle, ScratchDatabase.dialect());
          final String once = storedRows(handle, server.getId());
          McpServerConnectionMaskMigration.migrate(handle, ScratchDatabase.dialect());

          SECRETS.forEach(secret -> assertFalse(once.contains(secret), secret));
          assertTrue(once.contains("GITHUB_TOKEN"), "env names stay");
          assertEquals(once, storedRows(handle, server.getId()), "a second run changes nothing");
        });
  }

  /** The server runs the step in 2.1.3, the version a 2.1 database runs it in. */
  @Test
  void theServerRunsTheStepIn213() {
    assumeFalse(OssTestServer.isExternalMode(), "Reads the embedded server's database");
    final String marker =
        DataMigrationStep.markerFor("2.1.3", McpServerConnectionMaskMigration.STEP_NAME);

    assertNotNull(
        TestSuiteBootstrap.getJdbi().onDemand(MigrationDAO.class).getSqlQuery("2.1.3", marker),
        marker);
  }

  private static McpServer createServer(String name) throws Exception {
    final var client = SdkClients.adminClient().getHttpClient();
    client.executeForString(
        HttpMethod.PUT,
        "/v1/services/mcpServices",
        new CreateMcpService()
            .withName(SERVICE)
            .withServiceType(CreateMcpService.McpServiceType.Mcp),
        RequestOptions.builder().build());
    final CreateMcpServer create =
        new CreateMcpServer()
            .withName(name)
            .withService(SERVICE)
            .withServerType(McpServerType.Custom)
            .withTransportType(McpTransportType.Stdio);
    return MAPPER.readValue(
        client.executeForString(
            HttpMethod.POST, "/v1/mcpServers", create, RequestOptions.builder().build()),
        McpServer.class);
  }

  private static String storedJson(UUID id) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT json FROM mcp_server_entity WHERE id = :id")
                    .bind("id", id.toString())
                    .mapTo(String.class)
                    .one());
  }

  /** The stored server with the connection a server before 2.1.3 saved as it was given. */
  private static String withPlaintextConnection(String json) {
    final ObjectNode server = (ObjectNode) JsonUtils.readTree(json);
    server.set(
        "connectionConfig",
        JsonUtils.valueToTree(
            new McpConnectionConfig()
                .withCommand("npx")
                .withArgs(List.of("--token=migration-arg-secret"))
                .withEnv(new Env().withAdditionalProperty("GITHUB_TOKEN", "migration-env-secret"))
                .withUrl("https://user:migration-url-secret@example.com/mcp")));
    return server.toString();
  }

  /** The columns the step reads and writes, in each dialect's JSON type. */
  private static void createTables(Handle handle) {
    final String json = ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "JSONB" : "JSON";
    handle.execute(
        "CREATE TABLE mcp_server_entity (id VARCHAR(36) NOT NULL PRIMARY KEY, json "
            + json
            + " NOT NULL)");
    handle.execute(
        "CREATE TABLE entity_extension (id VARCHAR(36) NOT NULL, extension VARCHAR(256) NOT NULL,"
            + " jsonSchema VARCHAR(256) NOT NULL, json "
            + json
            + " NOT NULL, PRIMARY KEY (id, extension))");
  }

  /** The row and a version, the way a server before 2.1.3 saved them. */
  private static void seed(Handle handle, UUID id, String json) {
    final String value =
        ScratchDatabase.dialect() == ConnectionType.POSTGRES ? "CAST(:json AS JSONB)" : ":json";
    handle
        .createUpdate("INSERT INTO mcp_server_entity (id, json) VALUES (:id, " + value + ")")
        .bind("id", id.toString())
        .bind("json", json)
        .execute();
    handle
        .createUpdate(
            "INSERT INTO entity_extension (id, extension, jsonSchema, json) VALUES (:id,"
                + " :extension, 'mcpServer', "
                + value
                + ")")
        .bind("id", id.toString())
        .bind("extension", VERSION_EXTENSION)
        .bind("json", json)
        .execute();
  }

  private static String storedRows(Handle handle, UUID id) {
    return handle
            .createQuery("SELECT json FROM mcp_server_entity WHERE id = :id")
            .bind("id", id.toString())
            .mapTo(String.class)
            .one()
        + handle
            .createQuery(
                "SELECT json FROM entity_extension WHERE id = :id "
                    + "AND extension LIKE 'mcpServer.version.%'")
            .bind("id", id.toString())
            .mapTo(String.class)
            .list();
  }
}
