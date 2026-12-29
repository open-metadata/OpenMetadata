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

package org.openmetadata.service.migration.utils.v213;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;

/**
 * Masks the connection values an MCP server and its versions were saved with, as the server now
 * masks them when it saves one: every {@code env} value, every argument and the URL, also where a
 * change description recorded them
 * (ADR:2026-12-15-an-mcp-servers-connection-is-stored-masked).
 */
@Slf4j
public final class McpServerConnectionMaskMigration {
  public static final String STEP_NAME = "maskStoredMcpServerConnections";

  static final String MASK = "*********";
  static final String CONNECTION_CONFIG = "connectionConfig";
  static final String ENV = "env";
  static final String ARGS = "args";
  static final String URL = "url";
  static final String NAME = "name";
  static final String OLD_VALUE = "oldValue";
  static final String NEW_VALUE = "newValue";
  static final List<String> CHANGE_DESCRIPTIONS =
      List.of("changeDescription", "incrementalChangeDescription");
  static final List<String> FIELD_CHANGES =
      List.of("fieldsAdded", "fieldsUpdated", "fieldsDeleted");

  private static final String TABLE = "mcp_server_entity";
  private static final String VERSION_TABLE = "entity_extension";
  private static final String VERSION_PREFIX = "mcpServer.version.%";

  private McpServerConnectionMaskMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    final int masked =
        IdBatches.fold(
            handle, TABLE, 0, (count, ids) -> count + maskBatch(handle, connectionType, ids));
    LOG.info("Masked the stored connection of {} MCP server rows and versions", masked);
  }

  private static int maskBatch(
      final Handle handle, final ConnectionType connectionType, final List<String> ids) {
    return maskRows(handle, connectionType, servers(handle, ids))
        + maskRows(handle, connectionType, versions(handle, ids));
  }

  private static List<StoredRow> servers(final Handle handle, final List<String> ids) {
    return handle
        .createQuery("SELECT id, json FROM " + TABLE + " WHERE id IN (<ids>)")
        .bindList("ids", ids)
        .map((rs, ctx) -> new StoredRow(rs.getString("id"), null, rs.getString("json")))
        .list();
  }

  // The primary key of entity_extension starts with id, so this is an index seek per batch.
  private static List<StoredRow> versions(final Handle handle, final List<String> ids) {
    return handle
        .createQuery(
            "SELECT id, extension, json FROM "
                + VERSION_TABLE
                + " WHERE id IN (<ids>) AND extension LIKE :prefix")
        .bindList("ids", ids)
        .bind("prefix", VERSION_PREFIX)
        .map(
            (rs, ctx) ->
                new StoredRow(rs.getString("id"), rs.getString("extension"), rs.getString("json")))
        .list();
  }

  private static int maskRows(
      final Handle handle, final ConnectionType connectionType, final List<StoredRow> rows) {
    int masked = 0;
    for (StoredRow row : rows) {
      final JsonNode server = JsonUtils.readTree(row.json());
      if (server instanceof ObjectNode object && maskServer(object)) {
        update(handle, connectionType, row, object.toString());
        masked++;
      }
    }
    return masked;
  }

  private static void update(
      final Handle handle,
      final ConnectionType connectionType,
      final StoredRow row,
      final String json) {
    final boolean version = row.extension() != null;
    final String value = connectionType == ConnectionType.MYSQL ? ":json" : "CAST(:json AS JSONB)";
    final String sql =
        "UPDATE "
            + (version ? VERSION_TABLE : TABLE)
            + " SET json = "
            + value
            + " WHERE id = :id"
            + (version ? " AND extension = :extension" : "");
    handle
        .createUpdate(sql)
        .bindMap(
            version
                ? Map.of("id", row.id(), "json", json, "extension", row.extension())
                : Map.of("id", row.id(), "json", json))
        .execute();
  }

  /** Masks a stored server in place; whether anything was not masked yet. */
  static boolean maskServer(final ObjectNode server) {
    boolean masked = maskConnection(server.path(CONNECTION_CONFIG));
    for (String description : CHANGE_DESCRIPTIONS) {
      masked |= maskFieldChanges(server.path(description));
    }
    return masked;
  }

  private static boolean maskConnection(final JsonNode connection) {
    boolean masked = false;
    if (connection instanceof ObjectNode config) {
      masked = maskValues(config.path(ENV));
      masked |= maskValues(config.path(ARGS));
      masked |= maskField(config, URL);
    }
    return masked;
  }

  private static boolean maskValues(final JsonNode values) {
    boolean masked = false;
    if (values instanceof ObjectNode object) {
      for (Map.Entry<String, JsonNode> entry : object.properties()) {
        masked |= maskSlot(entry.getValue(), entry::setValue);
      }
    } else if (values instanceof ArrayNode array) {
      for (int index = 0; index < array.size(); index++) {
        final int slot = index;
        masked |= maskSlot(array.get(slot), value -> array.set(slot, value));
      }
    }
    return masked;
  }

  private static boolean maskFieldChanges(final JsonNode changeDescription) {
    boolean masked = false;
    for (String list : FIELD_CHANGES) {
      for (JsonNode change : changeDescription.path(list)) {
        if (change instanceof ObjectNode fieldChange && isConnectionField(fieldChange)) {
          masked |= maskField(fieldChange, OLD_VALUE);
          masked |= maskField(fieldChange, NEW_VALUE);
        }
      }
    }
    return masked;
  }

  private static boolean isConnectionField(final ObjectNode fieldChange) {
    final String name = fieldChange.path(NAME).asText("");
    return name.equals(CONNECTION_CONFIG) || name.startsWith(CONNECTION_CONFIG + ".");
  }

  private static boolean maskField(final ObjectNode object, final String field) {
    return maskSlot(object.get(field), value -> object.set(field, value));
  }

  private static boolean maskSlot(final JsonNode value, final Consumer<JsonNode> replace) {
    final boolean plain = value != null && !value.isNull() && !MASK.equals(value.asText(null));
    if (plain) {
      replace.accept(TextNode.valueOf(MASK));
    }
    return plain;
  }

  private record StoredRow(String id, String extension, String json) {}
}
