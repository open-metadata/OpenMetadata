package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;

/**
 * Every saved change to the MCP configuration leaves an Audit Logs entry naming who made it and
 * what changed (ADR:2026-12-10-mcp-configuration-changes-are-audit-logged). Isolated, because each
 * test rewrites the server-wide MCP configuration and puts it back.
 */
@Isolated
@Execution(ExecutionMode.SAME_THREAD)
class McpConfigurationAuditIT extends McpTestBase {

  private static final String CONFIG_TYPE = "mcpConfiguration";
  private static final String CONFIG_PATH = "system/mcp/config";
  private static final String SETTINGS_PATH = "system/settings";
  private static final String AUDIT_PATH = "audit/logs?entityType=" + CONFIG_TYPE;
  // entityFQN as well as entityType: a setting is not an entity, so only the audit-log permission
  // can authorize the filter.
  private static final String AUDIT_BY_FQN_PATH = AUDIT_PATH + "&entityFQN=" + CONFIG_TYPE;
  // The newest entries come first; more than enough for the saves of one test.
  private static final int RECENT_ENTRIES = 50;
  private static final String CHANGED_FIELD = "connectTimeout";

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
  }

  @Test
  void savingTheMcpConfigurationIsAuditLogged() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    final int timeout = changedTimeout(stored);
    final long lastEntryBeforeSave = latestAuditId();
    try {
      put(CONFIG_PATH, stored.deepCopy().put(CHANGED_FIELD, timeout), JsonNode.class);

      assertSingleTimeoutChange(auditEntriesAfter(lastEntryBeforeSave), timeout);
    } finally {
      put(CONFIG_PATH, stored, JsonNode.class);
    }
  }

  @Test
  void savingTheMcpConfigurationThroughTheSettingsApiIsAuditLogged() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    final int timeout = changedTimeout(stored);
    final long lastEntryBeforeSave = latestAuditId();
    try {
      put(
          SETTINGS_PATH,
          Map.of(
              "config_type",
              CONFIG_TYPE,
              "config_value",
              stored.deepCopy().put(CHANGED_FIELD, timeout)),
          JsonNode.class);

      assertSingleTimeoutChange(auditEntriesAfter(lastEntryBeforeSave), timeout);
    } finally {
      put(CONFIG_PATH, stored, JsonNode.class);
    }
  }

  @Test
  void patchingTheMcpConfigurationIsAuditLogged() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    final int timeout = changedTimeout(stored);
    final long lastEntryBeforeSave = latestAuditId();
    try {
      patch(
          SETTINGS_PATH + "/" + CONFIG_TYPE,
          "[{\"op\":\"add\",\"path\":\"/" + CHANGED_FIELD + "\",\"value\":" + timeout + "}]");

      assertSingleTimeoutChange(auditEntriesAfter(lastEntryBeforeSave), timeout);
    } finally {
      put(CONFIG_PATH, stored, JsonNode.class);
    }
  }

  @Test
  void savingAnUnchangedMcpConfigurationIsNotAuditLogged() throws Exception {
    final ObjectNode stored = storedMcpConfig();
    final long lastEntryBeforeSave = latestAuditId();

    put(CONFIG_PATH, stored, JsonNode.class);

    assertThat(auditEntriesAfter(lastEntryBeforeSave)).isEmpty();
  }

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

  private static void assertSingleTimeoutChange(final List<JsonNode> entries, final int timeout) {
    assertThat(entries).hasSize(1);
    final JsonNode entry = entries.getFirst();
    assertThat(entry.path("userName").asText()).isEqualTo("admin");
    assertThat(entry.path("entityType").asText()).isEqualTo(CONFIG_TYPE);
    final JsonNode updated = entry.at("/changeEvent/changeDescription/fieldsUpdated");
    assertThat(updated).hasSize(1);
    assertThat(updated.get(0).path("name").asText()).isEqualTo(CHANGED_FIELD);
    assertThat(updated.get(0).path("newValue").asText()).isEqualTo(String.valueOf(timeout));
  }

  /**
   * By row id, which orders entries strictly; two saves in the same millisecond share an
   * {@code eventTs}.
   */
  private static List<JsonNode> auditEntriesAfter(final long entryId) throws Exception {
    final List<JsonNode> entries = new ArrayList<>();
    recentAuditEntries().forEach(entry -> addIfAfter(entries, entry, entryId));
    return entries;
  }

  private static void addIfAfter(
      final List<JsonNode> entries, final JsonNode entry, final long entryId) {
    if (entry.path("id").asLong() > entryId) {
      entries.add(entry);
    }
  }

  private static long latestAuditId() throws Exception {
    long latest = 0;
    for (final JsonNode entry : recentAuditEntries()) {
      latest = Math.max(latest, entry.path("id").asLong());
    }
    return latest;
  }

  private static JsonNode recentAuditEntries() throws Exception {
    return get(AUDIT_BY_FQN_PATH + "&limit=" + RECENT_ENTRIES, JsonNode.class).path("data");
  }

  private static int changedTimeout(final ObjectNode stored) {
    return stored.path(CHANGED_FIELD).asInt(30) + 1;
  }

  // A server that never saved the setting answers 404. Store the defaults first so every update
  // test starts from a persisted row instead of getting ENTITY_CREATED on whichever test runs
  // first.
  private static ObjectNode storedMcpConfig() throws Exception {
    final HttpResponse<String> response = getResponse(CONFIG_PATH, authToken);
    assertThat(response.statusCode()).as(CONFIG_PATH).isIn(200, 404);
    return response.statusCode() == 404
        ? put(CONFIG_PATH, OBJECT_MAPPER.createObjectNode().put("enabled", true), ObjectNode.class)
        : (ObjectNode) OBJECT_MAPPER.readTree(response.body());
  }
}
