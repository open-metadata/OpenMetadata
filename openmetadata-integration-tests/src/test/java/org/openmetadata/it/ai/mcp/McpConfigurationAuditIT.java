package org.openmetadata.it.ai.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.util.SharedResourceLocks;

/**
 * Every saved change to the MCP configuration leaves an Audit Logs entry naming who made it and
 * what changed (ADR:2026-12-10-mcp-configuration-changes-are-audit-logged). The configuration is
 * one server-wide setting, so the class holds {@link SharedResourceLocks#MCP_AVAILABILITY} for
 * writing: no other class reads or saves it meanwhile, and its own tests run one at a time.
 */
@ResourceLock(value = SharedResourceLocks.MCP_AVAILABILITY, mode = ResourceAccessMode.READ_WRITE)
class McpConfigurationAuditIT extends McpTestBase {

  private static final String CONFIG_TYPE = "mcpConfiguration";
  private static final String CONFIG_PATH = "system/mcp/config";
  private static final String SETTINGS_PATH = "system/settings";
  private static final String AUDIT_PATH = "audit/logs?entityType=" + CONFIG_TYPE;
  // The newest entries come first; more than enough for the saves of one test.
  private static final String RECENT_ENTRIES_PATH =
      AUDIT_PATH + "&entityFQN=" + CONFIG_TYPE + "&limit=50";
  private static final String CHANGED_FIELD = "maxResponseChars";
  private static final int STORED_VALUE = 90001;
  private static final int SAVED_VALUE = 90002;

  private ObjectNode original;
  private ObjectNode stored;

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
  }

  @BeforeEach
  void storeKnownConfiguration() throws Exception {
    original = currentConfiguration();
    stored = original.deepCopy().put(CHANGED_FIELD, STORED_VALUE);
    put(CONFIG_PATH, stored, JsonNode.class);
  }

  @AfterEach
  void restoreConfiguration() throws Exception {
    put(CONFIG_PATH, original, JsonNode.class);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("savePaths")
  void aChangeSavedThroughAnyEndpointIsAuditLogged(final SavePath savePath) throws Exception {
    final long lastEntryBeforeSave = latestAuditId();

    savePath.save().with(stored.deepCopy().put(CHANGED_FIELD, SAVED_VALUE));

    final List<JsonNode> entries = auditEntriesAfter(lastEntryBeforeSave);
    assertThat(entries).hasSize(1);
    assertThat(entries.getFirst().path("userName").asText()).isEqualTo("admin");
    final JsonNode updated = entries.getFirst().at("/changeEvent/changeDescription/fieldsUpdated");
    assertThat(updated).hasSize(1);
    assertThat(updated.get(0).path("name").asText()).isEqualTo(CHANGED_FIELD);
    assertThat(updated.get(0).path("oldValue").asInt()).isEqualTo(90001);
    assertThat(updated.get(0).path("newValue").asInt()).isEqualTo(90002);
  }

  /** A setting is not an entity, so only the audit-log permission can authorize these filters. */
  @ParameterizedTest
  @ValueSource(strings = {"&entityFQN=", "&serviceName="})
  void onlyTheAuditLogPermissionReadsMcpConfigurationEntries(final String filter) throws Exception {
    final String path = AUDIT_PATH + filter + CONFIG_TYPE;
    final String nonAdmin =
        "Bearer "
            + JwtAuthProvider.tokenFor(
                "test@open-metadata.org", "test@open-metadata.org", new String[] {}, 3600);

    assertThat(getResponse(path, nonAdmin).statusCode()).as(path).isEqualTo(403);
    assertThat(getResponse(path, authToken).statusCode()).as(path).isEqualTo(200);
  }

  private static Stream<SavePath> savePaths() {
    return Stream.of(
        new SavePath("PUT /system/mcp/config", config -> put(CONFIG_PATH, config, JsonNode.class)),
        new SavePath(
            "PUT /system/settings",
            config ->
                put(
                    SETTINGS_PATH,
                    Map.of("config_type", CONFIG_TYPE, "config_value", config),
                    JsonNode.class)),
        new SavePath(
            "PATCH /system/settings/mcpConfiguration",
            config ->
                patch(
                    SETTINGS_PATH + "/" + CONFIG_TYPE,
                    "[{\"op\":\"add\",\"path\":\"/%s\",\"value\":%d}]"
                        .formatted(CHANGED_FIELD, config.path(CHANGED_FIELD).asInt()))));
  }

  /** By row id, which orders entries strictly; two saves can share a millisecond. */
  private static List<JsonNode> auditEntriesAfter(final long entryId) throws Exception {
    return recentAuditEntries().filter(entry -> entry.path("id").asLong() > entryId).toList();
  }

  private static long latestAuditId() throws Exception {
    return recentAuditEntries().mapToLong(entry -> entry.path("id").asLong()).max().orElse(0);
  }

  private static Stream<JsonNode> recentAuditEntries() throws Exception {
    final JsonNode entries = get(RECENT_ENTRIES_PATH, JsonNode.class).path("data");
    return StreamSupport.stream(entries.spliterator(), false);
  }

  // A server that never saved the setting answers 404, which means the defaults.
  private static ObjectNode currentConfiguration() throws Exception {
    final HttpResponse<String> response = getResponse(CONFIG_PATH, authToken);
    assertThat(response.statusCode()).as(CONFIG_PATH).isIn(200, 404);
    return response.statusCode() == 404
        ? OBJECT_MAPPER.createObjectNode().put("enabled", true)
        : (ObjectNode) OBJECT_MAPPER.readTree(response.body());
  }

  private record SavePath(String endpoint, Save save) {
    @Override
    public String toString() {
      return endpoint;
    }
  }

  @FunctionalInterface
  private interface Save {
    void with(ObjectNode config) throws Exception;
  }
}
