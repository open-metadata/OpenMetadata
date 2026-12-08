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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.tests.MetricMigrationSqlFixture.currentConnectionType;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestTags;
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
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.migration.utils.v220.McpServerConnectionMaskMigration;
import org.openmetadata.service.util.EntityUtil;

/**
 * Runs the 2.2.0 step on the shared database: a server saved before it, and its version, end up
 * holding only the mask. ADR:2026-12-15-an-mcp-servers-connection-is-stored-masked
 *
 * <p>Serial: the step rewrites every row of the server's MCP server and version tables, including
 * the rows other classes are writing, and cannot be pointed at this class's rows only.
 */
@Tag(TestTags.SERIAL)
class McpServerConnectionMaskMigrationIT {
  private static final String SERVICE = "mcp-it-mask-migration-svc";
  private static final List<String> SECRETS =
      List.of("migration-env-secret", "migration-arg-secret", "migration-url-secret");
  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  @Test
  void theStepMasksAServerSavedBeforeItAndItsVersionOnce() throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Runs the step on the embedded server's database");
    final McpServer server = createServer("mcp-mask-migration-" + UUID.randomUUID());
    seedPlaintext(server);
    assertTrue(storedRows(server).contains("migration-env-secret"), "the seeded row is plaintext");

    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> McpServerConnectionMaskMigration.migrate(handle, currentConnectionType()));
    final String once = storedRows(server);
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> McpServerConnectionMaskMigration.migrate(handle, currentConnectionType()));

    SECRETS.forEach(secret -> assertFalse(once.contains(secret), secret));
    assertTrue(once.contains("GITHUB_TOKEN"), "env names stay");
    assertEquals(once, storedRows(server), "a second run changes nothing");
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

  /** Writes the row and a version the way a server before 2.2.0 saved them. */
  private static void seedPlaintext(McpServer server) {
    server.setConnectionConfig(
        new McpConnectionConfig()
            .withCommand("npx")
            .withArgs(List.of("--token=migration-arg-secret"))
            .withEnv(new Env().withAdditionalProperty("GITHUB_TOKEN", "migration-env-secret"))
            .withUrl("https://user:migration-url-secret@example.com/mcp"));
    Entity.getCollectionDAO()
        .entityExtensionDAO()
        .insert(
            server.getId(),
            EntityUtil.getVersionExtension(Entity.MCP_SERVER, server.getVersion()),
            Entity.MCP_SERVER,
            JsonUtils.pojoToJson(server));
    Entity.getCollectionDAO().mcpServerDAO().update(server.withVersion(0.2));
    EntityRepository.invalidateCacheForEntity(
        Entity.MCP_SERVER, server.getId(), server.getFullyQualifiedName());
  }

  private static String storedRows(McpServer server) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            (Handle handle) ->
                handle
                        .createQuery("SELECT json FROM mcp_server_entity WHERE id = :id")
                        .bind("id", server.getId().toString())
                        .mapTo(String.class)
                        .one()
                    + handle
                        .createQuery(
                            "SELECT json FROM entity_extension WHERE id = :id "
                                + "AND extension LIKE 'mcpServer.version.%'")
                        .bind("id", server.getId().toString())
                        .mapTo(String.class)
                        .list());
  }
}
