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

package org.openmetadata.service.mcp;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.annotations.VisibleForTesting;
import jakarta.json.JsonException;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import jakarta.validation.ConstraintViolation;
import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.source.SettingsChangeAnnouncer;
import org.openmetadata.service.config.source.SettingsChangeWatcher;
import org.openmetadata.service.config.source.SettingsWriteGuard;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.util.ValidatorUtil;

/**
 * Persists {@code mcpConfiguration} with compare-and-set writes, {@link SettingsWriteGuard}
 * enforcement, optional client version preconditions ({@link McpConfigurationVersion}), and
 * transactional {@link ChangeEvent} auditing so concurrent server settings and tool-control updates
 * cannot overwrite each other. See ADR:2026-11-25-mcp-configuration-writes-are-cas-guarded-and-audited.
 */
public final class McpConfigurationStore {
  static final String WILDCARD_ORIGIN = "*";
  private static final String CONFIG_KEY = SettingsType.MCP_CONFIGURATION.value();
  private static final String READ_ONLY_FIELD = "readOnly";
  private static final String DISABLED_TOOLS_FIELD = "disabledTools";
  private static final String OFFERED_TOOLS_FIELD = "offeredTools";
  private static final String EXTENSIONS_FIELD = "extensions";
  private static final Pattern HTTP_SCHEME = Pattern.compile("https?");
  private static final int MAX_WRITE_ATTEMPTS = 5;
  private static final String CONCURRENT_CHANGE_MESSAGE =
      "MCP configuration changed concurrently; please retry the update";
  private static final String STALE_VERSION_MESSAGE =
      "MCP configuration was changed by another user; reload it and apply your changes again";
  private final Jdbi jdbi;

  /** The stored row (null when never written) and the value writes start from. */
  public record Snapshot(MCPConfiguration stored, MCPConfiguration current) {
    public String generalSettingsVersion() {
      return McpConfigurationVersion.ofGeneralSettings(current);
    }

    public String toolPolicyVersion() {
      return McpConfigurationVersion.ofToolPolicy(current);
    }

    /** The effective tool policy, including deployment defaults when nothing is stored yet. */
    public MCPToolPolicy toolPolicy() {
      return new MCPToolPolicy()
          .withReadOnly(Boolean.TRUE.equals(current.getReadOnly()))
          .withDisabledTools(new TreeSet<>(normalizeToolSet(current.getDisabledTools())));
    }
  }

  /**
   * A general-settings save. A null {@code readOnly} or {@code disabledTools} and a false {@code
   * includes*} flag mean the request omitted that field, so the stored value is kept.
   */
  private record ConfigurationUpdate(
      MCPConfiguration requested,
      Boolean readOnly,
      Set<String> disabledTools,
      boolean includesOfferedTools,
      boolean includesExtensions) {

    static ConfigurationUpdate of(final JsonNode requestNode, final MCPConfiguration requested) {
      return new ConfigurationUpdate(
          requested,
          hasNonNullField(requestNode, READ_ONLY_FIELD)
              ? Boolean.TRUE.equals(requested.getReadOnly())
              : null,
          hasNonNullField(requestNode, DISABLED_TOOLS_FIELD)
              ? validateAndNormalizeDisabledTools(requested.getDisabledTools())
              : null,
          hasNonNullField(requestNode, OFFERED_TOOLS_FIELD),
          hasNonNullField(requestNode, EXTENSIONS_FIELD));
    }

    MCPConfiguration mergeOnto(final MCPConfiguration persisted) {
      final MCPConfiguration merged = JsonUtils.convertValue(requested, MCPConfiguration.class);
      merged.setReadOnly(
          readOnly != null ? readOnly : Boolean.TRUE.equals(persisted.getReadOnly()));
      merged.setDisabledTools(
          disabledTools != null
              ? new LinkedHashSet<>(disabledTools)
              : normalizeToolSet(persisted.getDisabledTools()));
      if (!includesOfferedTools && persisted.getOfferedTools() != null) {
        merged.setOfferedTools(normalizeToolSet(persisted.getOfferedTools()));
      }
      if (!includesExtensions && persisted.getExtensions() != null) {
        merged.setExtensions(new LinkedHashMap<String, Object>(persisted.getExtensions()));
      }
      return merged;
    }
  }

  public McpConfigurationStore(final Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  public static McpConfigurationStore create() {
    return new McpConfigurationStore(Entity.getJdbi());
  }

  public static void validateConfiguration(final MCPConfiguration candidate) {
    if (candidate == null) {
      throw new BadRequestException("MCP configuration must not be null.");
    }
    validateBeanConstraints(candidate);
    validateAndNormalizeDisabledTools(candidate.getDisabledTools());
    validateBaseUrl(candidate.getBaseUrl());
    listOrEmpty(candidate.getAllowedOrigins()).forEach(McpConfigurationStore::validateOrigin);
  }

  /**
   * Reads a tool-policy request body. The generated POJO starts {@code disabledTools} as an empty
   * set, so omission is detected on the raw JSON: an omitted list comes back null, which {@link
   * #updateToolPolicy} treats as "keep the stored list". {@code readOnly} must be a boolean.
   */
  public static MCPToolPolicy parseToolPolicy(final JsonNode requestBody) {
    if (requestBody == null
        || !requestBody.isObject()
        || !requestBody.path(READ_ONLY_FIELD).isBoolean()) {
      throw new BadRequestException(
          "MCP tool policy must be a JSON object with a boolean readOnly.");
    }
    final MCPToolPolicy policy;
    try {
      policy = JsonUtils.convertValue(requestBody, MCPToolPolicy.class);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException("Invalid MCP tool policy: " + e.getMessage(), e);
    }
    if (!hasNonNullField(requestBody, DISABLED_TOOLS_FIELD)) {
      policy.setDisabledTools(null);
    }
    return policy;
  }

  public MCPConfiguration read() {
    return parseStored(readJson());
  }

  public MCPConfiguration readEffective() {
    final MCPConfiguration stored = read();
    return stored != null ? stored : SecurityConfigurationManager.getCurrentMcpConfig();
  }

  public Snapshot readSnapshot() {
    final String json = readJson();
    return new Snapshot(parseStored(json), currentOrDefault(json));
  }

  private static MCPConfiguration parseStored(final String json) {
    return json == null ? null : JsonUtils.readValue(json, MCPConfiguration.class);
  }

  public MCPToolPolicy updateToolPolicy(final MCPToolPolicy toolPolicy, final String updatedBy) {
    return updateToolPolicy(toolPolicy, null, updatedBy);
  }

  /**
   * Sets {@code readOnly} and, when present, {@code disabledTools} (an omitted list keeps the
   * stored one). A non-null {@code expectedVersion} must match the stored tool-policy version.
   */
  public MCPToolPolicy updateToolPolicy(
      final MCPToolPolicy toolPolicy, final String expectedVersion, final String updatedBy) {
    if (toolPolicy == null || toolPolicy.getReadOnly() == null) {
      throw new BadRequestException("MCP tool policy must include readOnly.");
    }
    final boolean isReadOnly = toolPolicy.getReadOnly();
    final Set<String> requestedDisabled =
        toolPolicy.getDisabledTools() == null
            ? null
            : validateAndNormalizeDisabledTools(toolPolicy.getDisabledTools());
    final MCPConfiguration saved =
        update(
            persisted -> {
              assertExpectedVersion(
                  expectedVersion, McpConfigurationVersion.ofToolPolicy(persisted));
              return withToolPolicy(persisted, isReadOnly, requestedDisabled);
            },
            updatedBy,
            true);
    return new MCPToolPolicy()
        .withReadOnly(Boolean.TRUE.equals(saved.getReadOnly()))
        .withDisabledTools(normalizeToolSet(saved.getDisabledTools()));
  }

  /**
   * Treats every field of {@code requested} as provided, so it replaces the stored tool policy and
   * allowlist with the POJO's values (generated defaults included). Callers that need omitted
   * fields preserved pass the raw request with {@link #updateConfiguration(JsonNode,
   * MCPConfiguration, String, String)}.
   */
  public MCPConfiguration updateConfiguration(
      final MCPConfiguration requested, final String updatedBy) {
    return updateConfiguration(JsonUtils.valueToTree(requested), requested, null, updatedBy);
  }

  public MCPConfiguration updateConfiguration(
      final JsonNode requestNode, final MCPConfiguration requested, final String updatedBy) {
    return updateConfiguration(requestNode, requested, null, updatedBy);
  }

  /**
   * Saves general settings on top of the latest stored row, keeping fields the request omits. The
   * general-settings version must still equal {@code expectedVersion}, or the version read when the
   * request arrived if the client sent none; otherwise it answers 412.
   */
  public MCPConfiguration updateConfiguration(
      final JsonNode requestNode,
      final MCPConfiguration requested,
      final String expectedVersion,
      final String updatedBy) {
    validateConfiguration(requested);
    final ConfigurationUpdate configurationUpdate = ConfigurationUpdate.of(requestNode, requested);
    final String expectedGeneralVersion =
        expectedVersion != null ? expectedVersion : readSnapshot().generalSettingsVersion();
    return update(
        persisted -> {
          assertExpectedVersion(
              expectedGeneralVersion, McpConfigurationVersion.ofGeneralSettings(persisted));
          return configurationUpdate.mergeOnto(persisted);
        },
        updatedBy,
        true);
  }

  public MCPConfiguration replaceViaSettingsApi(
      final MCPConfiguration requested, final String updatedBy) {
    validateConfiguration(requested);
    final MCPConfiguration normalized = withNormalizedDisabledTools(requested);
    return update(persisted -> normalized, updatedBy, false);
  }

  public MCPConfiguration patchViaSettingsApi(final JsonPatch patch, final String updatedBy) {
    MCPConfiguration result = null;
    for (int attempt = 0; attempt < MAX_WRITE_ATTEMPTS && result == null; attempt++) {
      result = tryPatch(patch, updatedBy);
    }
    if (result == null) {
      throw new PreconditionFailedException(CONCURRENT_CHANGE_MESSAGE);
    }
    return result;
  }

  public void replaceIfCurrent(
      final MCPConfiguration updated, final String expectedJson, final String updatedBy) {
    validateConfiguration(updated);
    final MCPConfiguration normalized = withNormalizedDisabledTools(updated);
    assertDeploymentFieldsWritable(expectedJson, normalized);
    final MCPConfiguration before = currentOrDefault(expectedJson);
    if (expectedJson == null || !before.equals(normalized)) {
      if (!write(expectedJson, normalized, updatedBy)) {
        throw new PreconditionFailedException(CONCURRENT_CHANGE_MESSAGE);
      }
      notifySettingUpdated(true);
    }
  }

  @VisibleForTesting
  public int writeWithAudit(
      final String configType,
      final String expectedJson,
      final String updatedJson,
      final String changeEventJson) {
    return jdbi.inTransaction(
        handle ->
            writeInTransaction(handle, configType, expectedJson, updatedJson, changeEventJson));
  }

  private static void validateBeanConstraints(final MCPConfiguration candidate) {
    final Set<ConstraintViolation<MCPConfiguration>> violations =
        ValidatorUtil.VALIDATOR.validate(candidate);
    if (!violations.isEmpty()) {
      final String details =
          violations.stream()
              .map(violation -> violation.getPropertyPath() + " " + violation.getMessage())
              .sorted()
              .collect(Collectors.joining(", "));
      throw new BadRequestException("Invalid MCP configuration: " + details);
    }
  }

  private static void validateBaseUrl(final String baseUrl) {
    if (!nullOrEmpty(baseUrl)) {
      try {
        final String scheme = new URI(baseUrl).getScheme();
        if (scheme == null || !HTTP_SCHEME.matcher(scheme).matches()) {
          throw new BadRequestException("baseUrl must use HTTP or HTTPS scheme");
        }
      } catch (URISyntaxException e) {
        throw new BadRequestException("Invalid baseUrl: " + e.getMessage(), e);
      }
    }
  }

  private static void validateOrigin(final String origin) {
    if (origin == null || origin.isBlank()) {
      throw new BadRequestException("allowedOrigins entries must not be blank");
    }
    if (!WILDCARD_ORIGIN.equals(origin)) {
      if (origin.contains(WILDCARD_ORIGIN)) {
        throw new BadRequestException(
            "Wildcard origins must be exactly '*', not partial wildcards like '" + origin + "'");
      }
      try {
        new URI(origin);
      } catch (URISyntaxException e) {
        throw new BadRequestException("Invalid origin URL '" + origin + "': " + e.getMessage(), e);
      }
    }
  }

  private static void assertExpectedVersion(final String expected, final String actual) {
    if (expected != null && !expected.equals(actual)) {
      throw new PreconditionFailedException(STALE_VERSION_MESSAGE);
    }
  }

  private static MCPConfiguration withToolPolicy(
      final MCPConfiguration persisted,
      final boolean isReadOnly,
      final Set<String> requestedDisabled) {
    final Set<String> disabledTools =
        requestedDisabled != null
            ? requestedDisabled
            : normalizeToolSet(persisted.getDisabledTools());
    return JsonUtils.convertValue(persisted, MCPConfiguration.class)
        .withReadOnly(isReadOnly)
        .withDisabledTools(disabledTools);
  }

  private static MCPConfiguration withNormalizedDisabledTools(final MCPConfiguration source) {
    final Set<String> normalizedDisabled =
        validateAndNormalizeDisabledTools(source.getDisabledTools());
    return JsonUtils.convertValue(source, MCPConfiguration.class)
        .withDisabledTools(normalizedDisabled);
  }

  private static boolean hasNonNullField(final JsonNode node, final String fieldName) {
    return node != null && node.has(fieldName) && !node.get(fieldName).isNull();
  }

  private static Set<String> validateAndNormalizeDisabledTools(final Set<String> disabledTools) {
    final Set<String> normalized = new LinkedHashSet<>();
    if (disabledTools != null) {
      for (final String toolName : disabledTools) {
        if (toolName == null || toolName.isBlank()) {
          throw new BadRequestException("disabledTools entries must be non-blank tool names.");
        }
        normalized.add(toolName);
      }
    }
    return normalized;
  }

  private static Set<String> normalizeToolSet(final Set<String> toolNames) {
    final Set<String> normalized = new LinkedHashSet<>();
    if (toolNames != null) {
      toolNames.stream().filter(Objects::nonNull).forEach(normalized::add);
    }
    return normalized;
  }

  private MCPConfiguration tryPatch(final JsonPatch patch, final String updatedBy) {
    final String currentJson = readJson();
    if (currentJson == null) {
      throw EntityNotFoundException.byName(CONFIG_KEY);
    }
    final MCPConfiguration candidate = applyPatch(currentJson, patch);
    validateConfiguration(candidate);
    candidate.setDisabledTools(validateAndNormalizeDisabledTools(candidate.getDisabledTools()));
    assertDeploymentFieldsWritable(currentJson, candidate);
    MCPConfiguration result = null;
    if (currentOrDefault(currentJson).equals(candidate)) {
      result = candidate;
    } else if (write(currentJson, candidate, updatedBy)) {
      notifySettingUpdated(false);
      result = candidate;
    }
    return result;
  }

  private static MCPConfiguration applyPatch(final String currentJson, final JsonPatch patch) {
    final JsonValue patched = applyJsonPatch(currentJson, patch);
    final MCPConfiguration candidate;
    try {
      candidate = JsonUtils.readValue(patched.toString(), MCPConfiguration.class);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException(
          "The patched mcpConfiguration is invalid: " + e.getMessage(), e);
    }
    return candidate;
  }

  private static JsonValue applyJsonPatch(final String currentJson, final JsonPatch patch) {
    final JsonValue patched;
    try {
      patched = JsonUtils.applyPatch(JsonUtils.readValue(currentJson, Object.class), patch);
    } catch (JsonException | IllegalArgumentException e) {
      throw new BadRequestException("Invalid JSON Patch: " + e.getMessage(), e);
    }
    return patched;
  }

  private int writeInTransaction(
      final Handle handle,
      final String configType,
      final String expectedJson,
      final String updatedJson,
      final String changeEventJson) {
    final SystemDAO systemDao = handle.attach(SystemDAO.class);
    final ChangeEventDAO eventDao = handle.attach(ChangeEventDAO.class);
    final int rows =
        expectedJson == null
            ? systemDao.insertSettingsIfAbsent(configType, updatedJson, null)
            : systemDao.updateSettingsIfCurrent(configType, expectedJson, updatedJson);
    if (rows > 0) {
      eventDao.insert(changeEventJson);
    }
    return rows;
  }

  private MCPConfiguration update(
      final UnaryOperator<MCPConfiguration> change,
      final String updatedBy,
      final boolean acknowledgeLocalWrite) {
    MCPConfiguration result = null;
    for (int attempt = 0; attempt < MAX_WRITE_ATTEMPTS && result == null; attempt++) {
      result = tryUpdate(change, updatedBy, acknowledgeLocalWrite);
    }
    if (result == null) {
      throw new PreconditionFailedException(CONCURRENT_CHANGE_MESSAGE);
    }
    return result;
  }

  private MCPConfiguration tryUpdate(
      final UnaryOperator<MCPConfiguration> change,
      final String updatedBy,
      final boolean acknowledgeLocalWrite) {
    final String currentJson = readJson();
    final MCPConfiguration current = currentOrDefault(currentJson);
    final MCPConfiguration updated = change.apply(current);
    validateConfiguration(updated);
    assertDeploymentFieldsWritable(currentJson, updated);
    MCPConfiguration result = null;
    if (currentJson != null && current.equals(updated)) {
      result = updated;
    } else if (write(currentJson, updated, updatedBy)) {
      notifySettingUpdated(acknowledgeLocalWrite);
      result = updated;
    }
    return result;
  }

  private static void notifySettingUpdated(final boolean acknowledgeLocalWrite) {
    SettingsCache.invalidateSettings(CONFIG_KEY);
    // Direct MCP endpoints (/mcp/config, /mcp/tools/policy) reload the saving server immediately;
    // generic /system/settings writes leave the local write unacknowledged so SettingsChangeWatcher
    // applies and retries the reload on every server (ADR:2026-11-12-mcp-turns-off-at-request-time
    // v3).
    if (acknowledgeLocalWrite) {
      SettingsChangeWatcher.acknowledgeLocalWrite(SettingsType.MCP_CONFIGURATION);
    }
    SettingsChangeAnnouncer.announce(SettingsType.MCP_CONFIGURATION);
  }

  private static void assertDeploymentFieldsWritable(
      final String currentJson, final MCPConfiguration updated) {
    final JsonNode storedTree = currentJson == null ? null : JsonUtils.readTree(currentJson);
    SettingsWriteGuard.assertWritable(
        SettingsType.MCP_CONFIGURATION, storedTree, JsonUtils.valueToTree(updated));
  }

  private boolean write(
      final String expectedJson, final MCPConfiguration updated, final String updatedBy) {
    final MCPConfiguration before =
        expectedJson == null ? null : JsonUtils.readValue(expectedJson, MCPConfiguration.class);
    final ChangeEvent event = McpConfigurationAudit.createEvent(before, updated, updatedBy);
    return writeWithAudit(
            CONFIG_KEY, expectedJson, JsonUtils.pojoToJson(updated), JsonUtils.pojoToJson(event))
        > 0;
  }

  private String readJson() {
    return jdbi.withHandle(
        handle -> handle.attach(SystemDAO.class).getConfigJsonWithKey(CONFIG_KEY));
  }

  private static MCPConfiguration currentOrDefault(final String currentJson) {
    final MCPConfiguration fallback = SecurityConfigurationManager.getCurrentMcpConfig();
    final MCPConfiguration defaultConfig =
        fallback == null
            ? new MCPConfiguration()
            : JsonUtils.convertValue(fallback, MCPConfiguration.class);
    return currentJson == null
        ? defaultConfig
        : JsonUtils.readValue(currentJson, MCPConfiguration.class);
  }
}
