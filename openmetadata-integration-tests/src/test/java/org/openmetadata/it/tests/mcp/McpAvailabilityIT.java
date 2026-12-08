package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.service.apps.bundles.mcp.McpAppConstants;

/**
 * Turning MCP off, by disabling its app or by its setting, stops every MCP route without a restart
 * (ADR:2026-11-12-mcp-turns-off-at-request-time). Each test switches MCP off for the whole server,
 * so the class holds {@link SharedResourceLocks#MCP_AVAILABILITY} for writing and its tests run one
 * at a time; every class that calls MCP holds it for reading, through {@link McpTestBase}.
 */
@ResourceLock(value = SharedResourceLocks.MCP_AVAILABILITY, mode = ResourceAccessMode.READ_WRITE)
@Execution(ExecutionMode.SAME_THREAD)
class McpAvailabilityIT extends McpTestBase {

  private static final String APP_PATH = "apps/name/" + McpAppConstants.MCP_APP_NAME;
  private static final String CONFIG_PATH = "system/mcp/config";
  private static final String SETTINGS_PATH = "system/settings";
  private static final String WRITE_TOOL = "patch_entity";
  private static final String READ_TOOL = "search_metadata";
  private static final String PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource";
  private static final List<String> GET_ROUTES =
      List.of(
          PROTECTED_RESOURCE,
          PROTECTED_RESOURCE + "/mcp",
          "/.well-known/oauth-authorization-server",
          "/.well-known/openid-configuration",
          "/mcp/callback");
  // Above the 30 second entity cache TTL, in case the change is read from a cached entry.
  private static final Duration SWITCH_TIMEOUT = Duration.ofSeconds(45);

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
  }

  @Test
  void disablingTheAppStopsMcpUntilItIsEnabled() throws Exception {
    final String appId = get(APP_PATH, JsonNode.class).get("id").asText();
    assertMcpAnswers();
    try {
      assertThat(deleteResponse(APP_PATH + "?hardDelete=false").statusCode()).isEqualTo(200);
      await().atMost(SWITCH_TIMEOUT).untilAsserted(this::assertMcpRefused);
    } finally {
      // A failed restore would leave MCP off for every suite that runs after this one.
      assertThat(putResponse("apps/restore", Map.of("id", appId), authToken).statusCode())
          .as("restore " + McpAppConstants.MCP_APP_NAME)
          .isEqualTo(200);
    }
    final long restoredAt = System.currentTimeMillis();
    await().atMost(SWITCH_TIMEOUT).untilAsserted(this::assertMcpAnswers);
    // Disable takes the app out of ApplicationContext and Enable does not put it back, so usage
    // is only still recorded and reported if neither side depends on it. Nothing GETs the app
    // after the restore on purpose: that read would put it back in the context.
    await()
        .atMost(SWITCH_TIMEOUT)
        .untilAsserted(() -> assertThat(usageCallsSince(restoredAt)).isPositive());
  }

  @Test
  void turningTheSettingOffStopsMcpUntilItIsOn() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    assertMcpAnswers();
    try {
      put(CONFIG_PATH, stored.deepCopy().put("enabled", false), JsonNode.class);
      await().atMost(SWITCH_TIMEOUT).untilAsserted(this::assertMcpRefused);
    } finally {
      put(CONFIG_PATH, stored, JsonNode.class);
    }
    await().atMost(SWITCH_TIMEOUT).untilAsserted(this::assertMcpAnswers);
  }

  /** With dynamic registration off, /mcp/register refuses a new client until it is back on. */
  @Test
  void turningRegistrationOffRefusesNewClientsUntilItIsOn() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    try {
      put(
          CONFIG_PATH,
          stored.deepCopy().put("enabled", true).put("dynamicClientRegistrationEnabled", false),
          JsonNode.class);
      await()
          .atMost(SWITCH_TIMEOUT)
          .untilAsserted(() -> assertThat(register().statusCode()).isEqualTo(403));
    } finally {
      put(
          CONFIG_PATH,
          stored.deepCopy().put("dynamicClientRegistrationEnabled", true),
          JsonNode.class);
    }
    try {
      // The positive control: the same request registers once the setting is back on.
      await()
          .atMost(SWITCH_TIMEOUT)
          .untilAsserted(() -> assertThat(register().statusCode()).isBetween(200, 201));
    } finally {
      put(CONFIG_PATH, stored, JsonNode.class);
    }
  }

  /** An MCP change saved through the generic settings API applies on the server that saved it. */
  @Test
  void readOnlySavedThroughTheSettingsApiAppliesOnThisServer() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    assertThat(toolNames()).contains(WRITE_TOOL);
    try {
      put(
          SETTINGS_PATH,
          Map.of(
              "config_type",
              "mcpConfiguration",
              "config_value",
              stored.deepCopy().put("readOnly", true)),
          JsonNode.class);
      await()
          .atMost(SWITCH_TIMEOUT)
          // The read tool proves tools/list answered, so a failed call cannot pass as "hidden".
          .untilAsserted(
              () -> assertThat(toolNames()).contains(READ_TOOL).doesNotContain(WRITE_TOOL));
    } finally {
      put(CONFIG_PATH, stored, JsonNode.class);
    }
    await()
        .atMost(SWITCH_TIMEOUT)
        .untilAsserted(() -> assertThat(toolNames()).contains(WRITE_TOOL));
  }

  private List<String> toolNames() throws Exception {
    final JsonNode tools =
        executeMcpRequest(McpTestUtils.createJsonRpcRequest("tools/list", Map.of()))
            .path("result")
            .path("tools");
    final List<String> names = new ArrayList<>();
    tools.forEach(tool -> names.add(tool.path("name").asText()));
    return names;
  }

  // A server that never saved the setting answers 404, which means the defaults: enabled. Putting
  // that back stores a row with the same defaults.
  private static ObjectNode storedMcpConfig() throws Exception {
    final HttpResponse<String> response = getResponse(CONFIG_PATH, authToken);
    assertThat(response.statusCode()).as(CONFIG_PATH).isIn(200, 404);
    return response.statusCode() == 404
        ? OBJECT_MAPPER.createObjectNode().put("enabled", true)
        : (ObjectNode) OBJECT_MAPPER.readTree(response.body());
  }

  private void assertMcpAnswers() throws Exception {
    assertThat(executeMcpRequest(McpTestUtils.createInitializeRequest()).has("result")).isTrue();
    final JsonNode toolCall =
        executeMcpRequest(McpTestUtils.createGetTestDefinitionsToolCall("table")).get("result");
    assertThat(toolCall.has("content")).isTrue();
    assertThat(toolCall.path("isError").asBoolean(false)).isFalse();
    assertThat(rootGet(PROTECTED_RESOURCE).statusCode()).isEqualTo(200);
  }

  // An empty body too: the server's 404 error page would otherwise answer with the UI page.
  private void assertMcpRefused() throws Exception {
    assertRefused("/mcp", postInitialize());
    for (String route : GET_ROUTES) {
      assertRefused(route, rootGet(route));
    }
  }

  private static void assertRefused(String route, HttpResponse<String> response) {
    assertThat(response.statusCode()).as(route).isEqualTo(404);
    assertThat(response.body()).as(route).isEmpty();
  }

  private static long usageCallsSince(long startTs) throws Exception {
    return get("mcp/usage/summary?startTs=" + startTs, JsonNode.class).path("total").asLong();
  }

  private HttpResponse<String> postInitialize() throws Exception {
    final String body = OBJECT_MAPPER.writeValueAsString(McpTestUtils.createInitializeRequest());
    return send(
        HttpRequest.newBuilder(URI.create(getMcpUrl("/mcp")))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("Authorization", authToken)
            .POST(HttpRequest.BodyPublishers.ofString(body)));
  }

  private HttpResponse<String> register() throws Exception {
    final String body =
        OBJECT_MAPPER.writeValueAsString(
            Map.of(
                "client_name", "MCP registration off IT",
                "redirect_uris", List.of("http://127.0.0.1:8123/callback"),
                "token_endpoint_auth_method", "none"));
    return send(
        HttpRequest.newBuilder(URI.create(getMcpUrl("/mcp/register")))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)));
  }

  private HttpResponse<String> rootGet(String path) throws Exception {
    return send(HttpRequest.newBuilder(URI.create(getMcpUrl(path))).GET());
  }

  private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return HTTP_CLIENT.send(
        request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
  }
}
