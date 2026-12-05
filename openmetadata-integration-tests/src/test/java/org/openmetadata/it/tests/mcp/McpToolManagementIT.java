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

package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;
import org.openmetadata.schema.api.mcp.MCPToolStatus;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.mcp.McpConfigurationStore;

@Isolated
@Execution(ExecutionMode.SAME_THREAD)
class McpToolManagementIT extends McpTestBase {
  private static final String MCP_CONFIGURATION_TYPE = SettingsType.MCP_CONFIGURATION.value();
  private static final String SEARCH_TOOL = "search_metadata";
  private static final String PATCH_TOOL = "patch_entity";
  private static final String ETAG = "ETag";
  private static final String IF_MATCH = "If-Match";

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
    final HttpResponse<String> response = getResponse("system/mcp/config", authToken);
    if (response.statusCode() == 404) {
      put("system/mcp/config", new MCPConfiguration(), MCPConfiguration.class);
    } else {
      assertThat(response.statusCode()).isEqualTo(200);
    }
  }

  @Test
  void adminCanInspectStatusesAndUpdatePolicyWhileNonAdminIsDenied() throws Exception {
    final MCPConfiguration original = get("system/mcp/config", MCPConfiguration.class);
    try {
      final MCPToolStatus[] statuses = get("system/mcp/tools/status", MCPToolStatus[].class);
      assertThat(statuses).isNotEmpty();
      assertThat(Arrays.stream(statuses).map(MCPToolStatus::getName))
          .contains(SEARCH_TOOL, PATCH_TOOL);

      final MCPToolPolicy readOnlyPolicy =
          new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of("unknown_future_tool"));
      final MCPToolPolicy saved =
          put("system/mcp/tools/policy", readOnlyPolicy, MCPToolPolicy.class);

      assertThat(saved.getReadOnly()).isTrue();
      assertThat(saved.getDisabledTools()).containsExactly("unknown_future_tool");
      assertThat(enabledToolNames())
          .contains(SEARCH_TOOL)
          .doesNotContain(PATCH_TOOL, "describe_entity_type");

      put(
          "system/mcp/config",
          JsonUtils.convertValue(original, MCPConfiguration.class)
              .withOfferedTools(Set.of(SEARCH_TOOL))
              .withReadOnly(false)
              .withDisabledTools(Set.of()),
          MCPConfiguration.class);
      assertThat(
              Arrays.stream(get("system/mcp/tools/status", MCPToolStatus[].class))
                  .map(MCPToolStatus::getName))
          .containsExactly(SEARCH_TOOL);
      put("system/mcp/config", original, MCPConfiguration.class);

      assertThatExceptionOfType(OpenMetadataException.class)
          .isThrownBy(
              () ->
                  SdkClients.user2Client()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/system/mcp/tools/status",
                          null,
                          RequestOptions.builder().build()))
          .satisfies(exception -> assertThat(exception.getStatusCode()).isEqualTo(403));

      assertThatExceptionOfType(OpenMetadataException.class)
          .isThrownBy(
              () ->
                  SdkClients.user2Client()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/system/mcp/tools/policy",
                          null,
                          RequestOptions.builder().build()))
          .satisfies(exception -> assertThat(exception.getStatusCode()).isEqualTo(403));

      assertThatExceptionOfType(OpenMetadataException.class)
          .isThrownBy(
              () ->
                  SdkClients.user2Client()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.PUT,
                          "/v1/system/mcp/tools/policy",
                          new MCPToolPolicy().withReadOnly(false),
                          RequestOptions.builder().build()))
          .satisfies(exception -> assertThat(exception.getStatusCode()).isEqualTo(403));
    } finally {
      put("system/mcp/config", original, MCPConfiguration.class);
    }
  }

  @Test
  void protocolDiscoveryAndInvocationFollowPolicyChangesImmediately() throws Exception {
    final MCPConfiguration original = get("system/mcp/config", MCPConfiguration.class);
    try {
      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(false).withDisabledTools(Set.of(SEARCH_TOOL)),
          MCPToolPolicy.class);
      assertThat(listAdvertisedTools())
          .noneMatch(tool -> tool.path("name").asText().equals(SEARCH_TOOL));
      final JsonNode blockedCall = executeMcpRequest(searchCall());
      assertThat(blockedCall.has("error") || blockedCall.path("result").path("isError").asBoolean())
          .isTrue();

      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()),
          MCPToolPolicy.class);
      final JsonNode advertised = listAdvertisedTools();
      assertThat(advertised).anyMatch(tool -> tool.path("name").asText().equals(SEARCH_TOOL));
      assertThat(advertised).noneMatch(tool -> tool.path("name").asText().equals(PATCH_TOOL));
      final JsonNode allowedCall = executeMcpRequest(searchCall());
      assertThat(allowedCall.path("result").path("isError").asBoolean()).isFalse();
    } finally {
      put("system/mcp/config", original, MCPConfiguration.class);
    }
  }

  @Test
  void concurrentConfigAndPolicyRequestsPreserveBothChangesWhileSustainedConflictsAnswer412()
      throws Exception {
    final MCPConfiguration original = get("system/mcp/config", MCPConfiguration.class);
    try {
      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(false).withDisabledTools(Set.of()),
          MCPToolPolicy.class);
      final int committedEvents = mcpChangeEvents().size();
      final ObjectNode edited = (ObjectNode) JsonUtils.valueToTree(original);
      edited.put("baseUrl", "https://concurrent.example.com");
      edited.putArray("allowedOrigins").add("https://concurrent.example.com");
      edited.remove("readOnly");
      edited.remove("disabledTools");
      final MCPToolPolicy policy =
          new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of(SEARCH_TOOL));
      final CountDownLatch start = new CountDownLatch(1);
      try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
        final Future<MCPConfiguration> configSave =
            executor.submit(
                () -> {
                  start.await();
                  return put("system/mcp/config", edited, MCPConfiguration.class);
                });
        final Future<MCPToolPolicy> policySave =
            executor.submit(
                () -> {
                  start.await();
                  return put("system/mcp/tools/policy", policy, MCPToolPolicy.class);
                });
        start.countDown();
        assertThat(configSave.get(30, TimeUnit.SECONDS).getBaseUrl())
            .isEqualTo("https://concurrent.example.com");
        assertThat(policySave.get(30, TimeUnit.SECONDS)).isEqualTo(policy);
      }

      final MCPConfiguration persisted = get("system/mcp/config", MCPConfiguration.class);
      assertThat(persisted.getBaseUrl()).isEqualTo("https://concurrent.example.com");
      assertThat(persisted.getReadOnly()).isTrue();
      assertThat(persisted.getDisabledTools()).containsExactly(SEARCH_TOOL);
      assertThat(mcpChangeEvents()).hasSize(committedEvents + 2);

      try (CompetingWriteInjector injector = CompetingWriteInjector.install(Entity.getJdbi())) {
        assertThatThrownBy(
                () ->
                    put(
                        "system/mcp/tools/policy",
                        new MCPToolPolicy().withReadOnly(false),
                        MCPToolPolicy.class))
            .hasMessageContaining("HTTP 412");
        assertThat(injector.injectedWrites()).isGreaterThan(1);
      }
      assertThat(get("system/mcp/config", MCPConfiguration.class).getReadOnly()).isTrue();
    } finally {
      put("system/mcp/config", original, MCPConfiguration.class);
    }
  }

  @Test
  void auditsCommittedChangesRedactsCredentialsRejectsGenericSettingsAndRollsBackOnAuditFailure()
      throws Exception {
    final MCPConfiguration original = get("system/mcp/config", MCPConfiguration.class);
    try {
      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(false).withDisabledTools(Set.of()),
          MCPToolPolicy.class);
      final List<ChangeEvent> before = mcpChangeEvents();
      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of(SEARCH_TOOL)),
          MCPToolPolicy.class);
      final List<ChangeEvent> after = mcpChangeEvents();
      assertThat(after).hasSize(before.size() + 1);
      final ChangeEvent policyEvent =
          after.stream()
              .filter(e -> before.stream().noneMatch(old -> old.getId().equals(e.getId())))
              .findFirst()
              .orElseThrow();
      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of(SEARCH_TOOL)),
          MCPToolPolicy.class);
      assertThat(mcpChangeEvents()).hasSize(after.size());

      final MCPConfiguration withSecrets =
          JsonUtils.convertValue(original, MCPConfiguration.class)
              .withBaseUrl(
                  "https://audit-user:audit-secret@audit.example/mcp?token=audit-secret#private");
      put("system/mcp/config", withSecrets, MCPConfiguration.class);
      assertThat(JsonUtils.pojoToJson(mcpChangeEvents()))
          .contains("https://audit.example/mcp")
          .doesNotContain("audit-secret", "audit-user", "#private");

      final int eventsBeforeValidation = mcpChangeEvents().size();
      assertThatThrownBy(
              () ->
                  put(
                      "system/mcp/config",
                      JsonUtils.convertValue(original, MCPConfiguration.class)
                          .withMaxResponseChars(100),
                      MCPConfiguration.class))
          .hasMessageContaining("HTTP 400");
      assertThat(mcpChangeEvents()).hasSize(eventsBeforeValidation);

      final Settings genericSetting =
          new Settings()
              .withConfigType(SettingsType.MCP_CONFIGURATION)
              .withConfigValue(
                  JsonUtils.convertValue(original, MCPConfiguration.class).withReadOnly(false));
      put("system/settings", genericSetting, Settings.class);
      final HttpRequest patch =
          HttpRequest.newBuilder()
              .uri(
                  URI.create(
                      TestSuiteBootstrap.getBaseUrl()
                          + "/api/v1/system/settings/"
                          + MCP_CONFIGURATION_TYPE))
              .header("Authorization", authToken)
              .header("Content-Type", "application/json-patch+json")
              .method(
                  "PATCH",
                  HttpRequest.BodyPublishers.ofString(
                      "[{\"op\":\"replace\",\"path\":\"/readOnly\",\"value\":true}]"))
              .timeout(Duration.ofSeconds(30))
              .build();
      assertThat(HTTP_CLIENT.send(patch, HttpResponse.BodyHandlers.ofString()).statusCode())
          .isEqualTo(200);
      assertThat(mcpChangeEvents()).hasSizeGreaterThan(eventsBeforeValidation);

      final HttpRequest invalidPatch =
          HttpRequest.newBuilder()
              .uri(
                  URI.create(
                      TestSuiteBootstrap.getBaseUrl()
                          + "/api/v1/system/settings/"
                          + MCP_CONFIGURATION_TYPE))
              .header("Authorization", authToken)
              .header("Content-Type", "application/json-patch+json")
              .method(
                  "PATCH",
                  HttpRequest.BodyPublishers.ofString(
                      "[{\"op\":\"replace\",\"path\":\"/maxResponseChars\",\"value\":100}]"))
              .timeout(Duration.ofSeconds(30))
              .build();
      assertThat(HTTP_CLIENT.send(invalidPatch, HttpResponse.BodyHandlers.ofString()).statusCode())
          .isEqualTo(400);

      final SystemDAO dao = Entity.getCollectionDAO().systemDAO();
      final String storedBeforeRollback = dao.getConfigJsonWithKey(MCP_CONFIGURATION_TYPE);
      final String candidate =
          JsonUtils.pojoToJson(
              JsonUtils.readValue(storedBeforeRollback, MCPConfiguration.class)
                  .withBaseUrl("https://rollback.example"));
      assertThatThrownBy(
              () ->
                  McpConfigurationStore.create()
                      .writeWithAudit(
                          MCP_CONFIGURATION_TYPE, storedBeforeRollback, candidate, "not-json"))
          .isInstanceOf(RuntimeException.class);
      assertThat(dao.getConfigJsonWithKey(MCP_CONFIGURATION_TYPE)).isEqualTo(storedBeforeRollback);

      final String newKey = "mcpCfg-" + UUID.randomUUID().toString().substring(0, 20);
      try {
        assertThatThrownBy(
                () ->
                    McpConfigurationStore.create()
                        .writeWithAudit(
                            newKey, null, JsonUtils.pojoToJson(new MCPConfiguration()), "not-json"))
            .isInstanceOf(RuntimeException.class);
        assertThat(dao.getConfigJsonWithKey(newKey)).isNull();
      } finally {
        dao.delete(newKey);
      }

      assertThat(
              getResponse(
                      "audit/logs?entityType="
                          + MCP_CONFIGURATION_TYPE
                          + "&entityFQN="
                          + MCP_CONFIGURATION_TYPE,
                      authToken)
                  .statusCode())
          .isEqualTo(200);
      assertThat(
              getResponse(
                      "audit/logs?entityType="
                          + MCP_CONFIGURATION_TYPE
                          + "&serviceName="
                          + MCP_CONFIGURATION_TYPE,
                      authToken)
                  .statusCode())
          .isEqualTo(200);
      assertThatExceptionOfType(OpenMetadataException.class)
          .isThrownBy(
              () ->
                  SdkClients.user2Client()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/audit/logs?entityType="
                              + MCP_CONFIGURATION_TYPE
                              + "&entityFQN="
                              + MCP_CONFIGURATION_TYPE,
                          null,
                          RequestOptions.builder().build()))
          .satisfies(exception -> assertThat(exception.getStatusCode()).isEqualTo(403));

      Awaitility.await()
          .atMost(Duration.ofSeconds(45))
          .untilAsserted(
              () ->
                  assertThat(
                          get("audit/logs?entityType=" + MCP_CONFIGURATION_TYPE, JsonNode.class)
                              .path("data"))
                      .anyMatch(
                          entry ->
                              entry
                                  .path("changeEventId")
                                  .asText()
                                  .equals(policyEvent.getId().toString())));
    } finally {
      put("system/mcp/config", original, MCPConfiguration.class);
    }
  }

  @Test
  void staleIfMatchAnswers412WhileEachPanelsTokenSurvivesTheOtherPanelsSave() throws Exception {
    final MCPConfiguration original = get("system/mcp/config", MCPConfiguration.class);
    try {
      final String policyETag =
          getResponse("system/mcp/tools/status", authToken)
              .headers()
              .firstValue(ETAG)
              .orElseThrow();
      final String configETag =
          getResponse("system/mcp/config", authToken).headers().firstValue(ETAG).orElseThrow();

      final HttpResponse<String> policySave =
          putWithIfMatch(
              "system/mcp/tools/policy", "{\"readOnly\":true,\"disabledTools\":[]}", policyETag);
      assertThat(policySave.statusCode()).isEqualTo(200);
      assertThat(policySave.headers().firstValue(ETAG)).isPresent().get().isNotEqualTo(policyETag);
      final HttpResponse<String> policyRead = getResponse("system/mcp/tools/policy", authToken);
      assertThat(policyRead.headers().firstValue(ETAG))
          .isEqualTo(policySave.headers().firstValue(ETAG));
      assertThat(JsonUtils.readValue(policyRead.body(), MCPToolPolicy.class).getReadOnly())
          .isTrue();

      final ObjectNode edited = (ObjectNode) JsonUtils.valueToTree(original);
      edited.put("baseUrl", "https://if-match.example.com");
      edited.putArray("allowedOrigins").add("https://if-match.example.com");
      edited.remove("readOnly");
      edited.remove("disabledTools");
      final HttpResponse<String> configSave =
          putWithIfMatch("system/mcp/config", edited.toString(), configETag);
      assertThat(configSave.statusCode()).isEqualTo(200);
      assertThat(get("system/mcp/config", MCPConfiguration.class).getReadOnly()).isTrue();

      assertThat(putWithIfMatch("system/mcp/config", edited.toString(), configETag).statusCode())
          .isEqualTo(412);
      assertThat(
              putWithIfMatch(
                      "system/mcp/tools/policy",
                      "{\"readOnly\":false,\"disabledTools\":[]}",
                      policyETag)
                  .statusCode())
          .isEqualTo(412);
      assertThat(get("system/mcp/config", MCPConfiguration.class).getReadOnly()).isTrue();
    } finally {
      put("system/mcp/config", original, MCPConfiguration.class);
    }
  }

  @Test
  void policyWithoutReadOnlyIsRejectedAndOmittedDisabledToolsKeepsTheStoredList() throws Exception {
    final MCPConfiguration original = get("system/mcp/config", MCPConfiguration.class);
    try {
      put(
          "system/mcp/tools/policy",
          new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of(SEARCH_TOOL)),
          MCPToolPolicy.class);

      assertThat(
              putWithIfMatch("system/mcp/tools/policy", "{\"disabledTools\":[]}", null)
                  .statusCode())
          .isEqualTo(400);
      final HttpResponse<String> keepList =
          putWithIfMatch("system/mcp/tools/policy", "{\"readOnly\":false}", null);

      assertThat(keepList.statusCode()).isEqualTo(200);
      final MCPConfiguration persisted = get("system/mcp/config", MCPConfiguration.class);
      assertThat(persisted.getReadOnly()).isFalse();
      assertThat(persisted.getDisabledTools()).containsExactly(SEARCH_TOOL);
    } finally {
      put("system/mcp/config", original, MCPConfiguration.class);
    }
  }

  private static HttpResponse<String> putWithIfMatch(
      final String path, final String jsonBody, final String ifMatch) throws Exception {
    final HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + "/api/v1/" + path))
            .header("Content-Type", "application/json")
            .header("Authorization", authToken)
            .PUT(HttpRequest.BodyPublishers.ofString(jsonBody))
            .timeout(Duration.ofSeconds(30));
    if (ifMatch != null) {
      request.header(IF_MATCH, ifMatch);
    }
    return HTTP_CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private List<String> enabledToolNames() throws Exception {
    return Arrays.stream(get("system/mcp/tools/status", MCPToolStatus[].class))
        .filter(MCPToolStatus::getEnabled)
        .map(MCPToolStatus::getName)
        .toList();
  }

  private JsonNode listAdvertisedTools() throws Exception {
    final JsonNode response =
        executeMcpRequest(McpTestUtils.createJsonRpcRequest("tools/list", null));
    return response.path("result").path("tools");
  }

  private Map<String, Object> searchCall() {
    return McpTestUtils.createSearchMetadataToolCall("mcp_policy_it", 1, "table");
  }

  private List<ChangeEvent> mcpChangeEvents() {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT json FROM change_event WHERE entityType = :entityType")
                    .bind("entityType", MCP_CONFIGURATION_TYPE)
                    .mapTo(String.class)
                    .list())
        .stream()
        .map(json -> JsonUtils.readValue(json, ChangeEvent.class))
        .toList();
  }

  private static final class CompetingWriteInjector implements SqlLogger, AutoCloseable {
    private static final Pattern MCP_CONFIGURATION_COMPARE_AND_SET =
        Pattern.compile(
            "UPDATE\\s+openmetadata_settings\\s+SET\\s+json\\s*=.*"
                + "WHERE\\s+configType\\s*=\\s*(:configType|\\?)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final int COMPETING_READ_TIMEOUT_BASE = 40_000;
    private static final long COMPETING_WRITE_TIMEOUT_SECONDS = 30L;

    private final Jdbi jdbi;
    private final SqlLogger delegate;
    private final ExecutorService competingWriter = Executors.newSingleThreadExecutor();
    private final AtomicInteger injectedWrites = new AtomicInteger();

    private CompetingWriteInjector(final Jdbi jdbi, final SqlLogger delegate) {
      this.jdbi = jdbi;
      this.delegate = delegate;
    }

    static CompetingWriteInjector install(final Jdbi jdbi) {
      final CompetingWriteInjector injector =
          new CompetingWriteInjector(jdbi, jdbi.getConfig(SqlStatements.class).getSqlLogger());
      jdbi.setSqlLogger(injector);
      return injector;
    }

    int injectedWrites() {
      return injectedWrites.get();
    }

    @Override
    public void close() {
      jdbi.setSqlLogger(delegate);
      competingWriter.shutdownNow();
    }

    @Override
    public void logBeforeExecution(final StatementContext context) {
      delegate.logBeforeExecution(context);
      final String sql = context.getRenderedSql();
      if (sql != null && MCP_CONFIGURATION_COMPARE_AND_SET.matcher(sql).find()) {
        commitCompetingWrite();
      }
    }

    @Override
    public void logAfterExecution(final StatementContext context) {
      delegate.logAfterExecution(context);
    }

    @Override
    public void logException(final StatementContext context, final SQLException exception) {
      delegate.logException(context, exception);
    }

    private void commitCompetingWrite() {
      try {
        competingWriter
            .submit(this::overwriteStoredConfiguration)
            .get(COMPETING_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } catch (ExecutionException | TimeoutException exception) {
        throw new IllegalStateException("Competing MCP configuration write failed", exception);
      } catch (InterruptedException exception) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted during competing MCP write", exception);
      }
    }

    private void overwriteStoredConfiguration() {
      final SystemDAO dao = Entity.getCollectionDAO().systemDAO();
      final MCPConfiguration stored =
          JsonUtils.readValue(
              dao.getConfigJsonWithKey(MCP_CONFIGURATION_TYPE), MCPConfiguration.class);
      final int sequence = injectedWrites.incrementAndGet();
      dao.insertSettings(
          MCP_CONFIGURATION_TYPE,
          JsonUtils.pojoToJson(stored.withReadTimeout(COMPETING_READ_TIMEOUT_BASE + sequence)));
    }
  }
}
