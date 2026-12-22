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

package org.openmetadata.service.migration.utils.v220;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Moves {@code searchSettings.globalSettings.enableAccessControl} to {@code
 * rbacPreferences.policyEnforcement.search.enabled} and removes it from the search settings, so an
 * instance keeps the search enforcement it had
 * (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
 */
@Slf4j
public final class RbacPreferencesMigration {
  public static final String STEP_NAME = "moveSearchAccessControlToRbacPreferences";

  static final String SEARCH_SETTINGS = "searchSettings";
  static final String RBAC_PREFERENCES = "rbacPreferences";
  static final String GLOBAL_SETTINGS = "globalSettings";
  static final String ENABLE_ACCESS_CONTROL = "enableAccessControl";
  static final String POLICY_ENFORCEMENT = "policyEnforcement";
  static final String SEARCH = "search";
  static final String ENABLED = "enabled";

  private static final String SELECT_SETTINGS =
      "SELECT json FROM openmetadata_settings WHERE configType = :configType";
  private static final String UPDATE_SETTINGS_MYSQL =
      "UPDATE openmetadata_settings SET json = :json WHERE configType = :configType";
  private static final String UPDATE_SETTINGS_POSTGRES =
      "UPDATE openmetadata_settings SET json = CAST(:json AS JSONB) WHERE configType = :configType";
  private static final String UPSERT_SETTINGS_MYSQL =
      "INSERT INTO openmetadata_settings (configType, json) VALUES (:configType, :json) "
          + "ON DUPLICATE KEY UPDATE json = :json";
  private static final String UPSERT_SETTINGS_POSTGRES =
      "INSERT INTO openmetadata_settings (configType, json) "
          + "VALUES (:configType, CAST(:json AS JSONB)) "
          + "ON CONFLICT (configType) DO UPDATE SET json = EXCLUDED.json";

  private RbacPreferencesMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    final Optional<ObjectNode> searchSettings = read(handle, SEARCH_SETTINGS);
    final Optional<Boolean> searchEnforced = searchSettings.flatMap(RbacPreferencesMigration::take);
    if (searchEnforced.isPresent()) {
      final ObjectNode preferences =
          withSearch(read(handle, RBAC_PREFERENCES).orElse(null), searchEnforced.get());
      write(handle, connectionType, RBAC_PREFERENCES, preferences, true);
      write(handle, connectionType, SEARCH_SETTINGS, searchSettings.get(), false);
      LOG.info(
          "Moved search access control ({}) from searchSettings to rbacPreferences",
          searchEnforced.get());
    }
  }

  /** Removes the legacy flag from {@code searchSettings} and returns its value, if it was set. */
  static Optional<Boolean> take(final ObjectNode searchSettings) {
    Optional<Boolean> value = Optional.empty();
    if (searchSettings.path(GLOBAL_SETTINGS) instanceof ObjectNode global
        && global.has(ENABLE_ACCESS_CONTROL)) {
      value = Optional.of(global.remove(ENABLE_ACCESS_CONTROL).asBoolean(false));
    }
    return value;
  }

  /**
   * The stored preferences with the search toggle set to {@code enabled}, unless they already hold
   * one: a value saved through the new endpoint wins over the legacy flag.
   */
  static ObjectNode withSearch(final ObjectNode stored, final boolean enabled) {
    final ObjectNode preferences =
        stored == null ? JsonNodeFactory.instance.objectNode() : stored.deepCopy();
    final ObjectNode enforcement = objectField(preferences, POLICY_ENFORCEMENT);
    if (!enforcement.has(SEARCH)) {
      enforcement.set(SEARCH, JsonNodeFactory.instance.objectNode().put(ENABLED, enabled));
    }
    return preferences;
  }

  private static ObjectNode objectField(final ObjectNode parent, final String name) {
    final ObjectNode child =
        parent.path(name) instanceof ObjectNode existing
            ? existing
            : JsonNodeFactory.instance.objectNode();
    parent.set(name, child);
    return child;
  }

  private static Optional<ObjectNode> read(final Handle handle, final String configType) {
    return handle
        .createQuery(SELECT_SETTINGS)
        .bind("configType", configType)
        .mapTo(String.class)
        .findOne()
        .map(JsonUtils::readTree)
        .filter(ObjectNode.class::isInstance)
        .map(ObjectNode.class::cast);
  }

  private static void write(
      final Handle handle,
      final ConnectionType connectionType,
      final String configType,
      final JsonNode json,
      final boolean upsert) {
    final boolean mysql = connectionType == ConnectionType.MYSQL;
    final String sql =
        upsert
            ? (mysql ? UPSERT_SETTINGS_MYSQL : UPSERT_SETTINGS_POSTGRES)
            : (mysql ? UPDATE_SETTINGS_MYSQL : UPDATE_SETTINGS_POSTGRES);
    handle.createUpdate(sql).bind("configType", configType).bind("json", json.toString()).execute();
  }
}
