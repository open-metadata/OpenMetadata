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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.BadRequestException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.HandleCallback;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.invocation.InvocationOnMock;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.source.SettingsChangeAnnouncer;
import org.openmetadata.service.config.source.SettingsChangeWatcher;
import org.openmetadata.service.config.source.SettingsWriteGuard;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.SettingsManagedByEnvironmentException;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;

class McpConfigurationStoreTest {
  private static final String KEY = SettingsType.MCP_CONFIGURATION.value();
  private final AtomicInteger openTransactions = new AtomicInteger();
  private MockedStatic<SettingsCache> cache;
  private MockedStatic<SecurityConfigurationManager> security;
  private MockedStatic<SettingsWriteGuard> writeGuard;
  private Jdbi jdbi;
  private SystemDAO dao;
  private ChangeEventDAO eventDao;
  private McpConfigurationStore store;

  @BeforeEach
  void setUp() {
    cache = mockStatic(SettingsCache.class);
    security = mockStatic(SecurityConfigurationManager.class);
    writeGuard = mockStatic(SettingsWriteGuard.class);
    final Handle handle = mock(Handle.class);
    dao = mock(SystemDAO.class);
    eventDao = mock(ChangeEventDAO.class);
    when(handle.attach(SystemDAO.class)).thenReturn(dao);
    when(handle.attach(ChangeEventDAO.class)).thenReturn(eventDao);
    jdbi = mock(Jdbi.class);
    when(jdbi.withHandle(any())).thenAnswer(invocation -> callback(invocation).withHandle(handle));
    when(jdbi.inTransaction(any()))
        .thenAnswer(invocation -> inTransaction(callback(invocation), handle));
    store = new McpConfigurationStore(jdbi);
  }

  @AfterEach
  void tearDown() {
    writeGuard.close();
    security.close();
    cache.close();
  }

  @Test
  void createUsesApplicationJdbiAndReadEffectiveFallsBackToCurrentConfig() {
    final MCPConfiguration fallback = configuration("https://fallback.example");
    security.when(SecurityConfigurationManager::getCurrentMcpConfig).thenReturn(fallback);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getJdbi).thenReturn(jdbi);
      assertThat(McpConfigurationStore.create().read()).isNull();
      assertThat(McpConfigurationStore.create().readEffective()).isEqualTo(fallback);
    }
  }

  @Test
  void policyWriteUpdatesPersistedRowAndRetriesAgainstConcurrentBaseUrlUpdate() {
    final MCPConfiguration first =
        configuration("https://first.example").withDisabledTools(Set.of("patch_entity"));
    final MCPConfiguration latest =
        configuration("https://latest.example").withDisabledTools(Set.of("patch_entity"));
    final String firstJson = JsonUtils.pojoToJson(first);
    final String latestJson = JsonUtils.pojoToJson(latest);
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(firstJson, latestJson);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(firstJson), anyString())).thenReturn(0);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(latestJson), anyString())).thenReturn(1);

    final MCPToolPolicy saved =
        store.updateToolPolicy(
            new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of("semantic_search")),
            "admin");

    assertThat(saved.getReadOnly()).isTrue();
    assertThat(saved.getDisabledTools()).containsExactly("semantic_search");
    final ArgumentCaptor<String> updatedJson = ArgumentCaptor.forClass(String.class);
    final ArgumentCaptor<String> eventJson = ArgumentCaptor.forClass(String.class);
    verify(dao).updateSettingsIfCurrent(eq(KEY), eq(latestJson), updatedJson.capture());
    assertThat(JsonUtils.readValue(updatedJson.getValue(), MCPConfiguration.class).getBaseUrl())
        .isEqualTo("https://latest.example");
    verify(eventDao).insert(eventJson.capture());
    final ChangeEvent event = JsonUtils.readValue(eventJson.getValue(), ChangeEvent.class);
    assertThat(event.getChangeDescription().getFieldsDeleted())
        .singleElement()
        .satisfies(change -> assertThat(change.getOldValue()).isEqualTo(List.of("patch_entity")));
  }

  @Test
  void generalSaveOmittingToolFieldsPreservesStoredAndConcurrentToolPolicy() {
    final MCPConfiguration baseline =
        configuration("https://old.example")
            .withReadOnly(true)
            .withDisabledTools(Set.of("search_metadata"));
    final MCPConfiguration concurrentToolSave =
        configuration("https://old.example")
            .withReadOnly(true)
            .withDisabledTools(Set.of("patch_entity"));
    final String baselineJson = JsonUtils.pojoToJson(baseline);
    final String concurrentJson = JsonUtils.pojoToJson(concurrentToolSave);
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(baselineJson, baselineJson, concurrentJson);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(baselineJson), anyString())).thenReturn(0);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(concurrentJson), anyString())).thenReturn(1);

    final ObjectNode requestNode = JsonUtils.getObjectMapper().createObjectNode();
    requestNode.put("baseUrl", "https://new.example");
    requestNode.putArray("allowedOrigins").add("https://new.example");
    final MCPConfiguration deserialized =
        JsonUtils.convertValue(requestNode, MCPConfiguration.class);

    final MCPConfiguration saved = store.updateConfiguration(requestNode, deserialized, "admin");

    assertThat(saved.getBaseUrl()).isEqualTo("https://new.example");
    assertThat(saved.getReadOnly()).isTrue();
    assertThat(saved.getDisabledTools()).containsExactly("patch_entity");
  }

  @Test
  void generalSaveWithExplicitToolFieldsAppliesThem() {
    final MCPConfiguration baseline =
        configuration("https://old.example")
            .withReadOnly(true)
            .withDisabledTools(Set.of("patch_entity"));
    final String baselineJson = JsonUtils.pojoToJson(baseline);
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(baselineJson, baselineJson);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(baselineJson), anyString())).thenReturn(1);

    final MCPConfiguration requested =
        configuration("https://new.example")
            .withReadOnly(false)
            .withDisabledTools(Set.of("semantic_search"));
    final MCPConfiguration saved = store.updateConfiguration(requested, "admin");

    assertThat(saved.getReadOnly()).isFalse();
    assertThat(saved.getDisabledTools()).containsExactly("semantic_search");
  }

  @Test
  void rejectsNullOrBlankDisabledToolNamesWithBadRequest() {
    final Set<String> withNull = new LinkedHashSet<>(Collections.singletonList(null));
    assertThatThrownBy(
            () ->
                store.updateToolPolicy(
                    new MCPToolPolicy().withReadOnly(false).withDisabledTools(withNull), "admin"))
        .isInstanceOf(BadRequestException.class);
    assertThatThrownBy(
            () ->
                store.updateToolPolicy(
                    new MCPToolPolicy().withReadOnly(false).withDisabledTools(Set.of("   ")),
                    "admin"))
        .isInstanceOf(BadRequestException.class);
    verify(eventDao, never()).insert(anyString());
  }

  @Test
  void replaceIfCurrentAuditsAdoptedDeploymentValueAndRejectsStaleRow() {
    final MCPConfiguration stored = configuration("https://stored.example");
    final MCPConfiguration adopted = configuration("https://deployed.example");
    final String storedJson = JsonUtils.pojoToJson(stored);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(storedJson), anyString())).thenReturn(1, 0);

    store.replaceIfCurrent(adopted, storedJson, "admin");

    verify(eventDao).insert(anyString());
    cache.verify(() -> SettingsCache.invalidateSettings(KEY));

    assertThatThrownBy(() -> store.replaceIfCurrent(adopted, storedJson, "admin"))
        .isInstanceOf(PreconditionFailedException.class);
  }

  @Test
  void generalSaveConflictsWhenConcurrentWriterChangedServerSettings() {
    final MCPConfiguration baseline = configuration("https://old.example");
    final MCPConfiguration conflicting = configuration("https://other-admin.example");
    when(dao.getConfigJsonWithKey(KEY))
        .thenReturn(JsonUtils.pojoToJson(baseline), JsonUtils.pojoToJson(conflicting));

    assertThatThrownBy(
            () -> store.updateConfiguration(configuration("https://mine.example"), "admin"))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessageContaining("changed by another user");
    verify(eventDao, never()).insert(anyString());
  }

  @Test
  void firstPolicyWriteSeedsFromFallbackWhenNoRowExists() {
    final MCPConfiguration fallback = configuration("https://initial.example");
    security.when(SecurityConfigurationManager::getCurrentMcpConfig).thenReturn(fallback);
    when(dao.insertSettingsIfAbsent(eq(KEY), anyString(), isNull())).thenReturn(1);

    final MCPToolPolicy saved =
        store.updateToolPolicy(
            new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()), "admin");

    assertThat(saved.getReadOnly()).isTrue();
    final ArgumentCaptor<String> storedJson = ArgumentCaptor.forClass(String.class);
    verify(dao).insertSettingsIfAbsent(eq(KEY), storedJson.capture(), isNull());
    assertThat(JsonUtils.readValue(storedJson.getValue(), MCPConfiguration.class).getBaseUrl())
        .isEqualTo("https://initial.example");
    verify(eventDao).insert(anyString());
  }

  @Test
  void unchangedPolicySucceedsWithoutDatabaseWriteOrAudit() {
    final MCPConfiguration current =
        configuration("https://same.example")
            .withReadOnly(true)
            .withDisabledTools(Set.of("patch_entity"));
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));

    final MCPToolPolicy saved =
        store.updateToolPolicy(
            new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of("patch_entity")),
            "admin");

    assertThat(saved.getReadOnly()).isTrue();
    verify(dao, never()).updateSettingsIfCurrent(eq(KEY), anyString(), anyString());
    verify(eventDao, never()).insert(anyString());
    cache.verifyNoInteractions();
  }

  @Test
  void deploymentOwnedFieldRejectionAbortsBeforeTransaction() {
    writeGuard
        .when(
            () ->
                SettingsWriteGuard.assertWritable(eq(SettingsType.MCP_CONFIGURATION), any(), any()))
        .thenThrow(
            new SettingsManagedByEnvironmentException(
                SettingsType.MCP_CONFIGURATION, "MCP_CONFIG_SOURCE", List.of("/readOnly")));

    assertThatThrownBy(
            () ->
                store.updateToolPolicy(
                    new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()), "admin"))
        .isInstanceOf(SettingsManagedByEnvironmentException.class);
    verify(jdbi, never()).inTransaction(any());
    verify(eventDao, never()).insert(anyString());
  }

  @Test
  void repeatedCasLossesFailWithPreconditionFailedAndNoAudit() {
    final MCPConfiguration current = configuration("https://current.example");
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));

    assertThatThrownBy(
            () ->
                store.updateToolPolicy(
                    new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()), "admin"))
        .isInstanceOf(PreconditionFailedException.class);
    verify(dao, times(5)).updateSettingsIfCurrent(eq(KEY), anyString(), anyString());
    verify(eventDao, never()).insert(anyString());
  }

  @Test
  void settingsWriteAndAuditCommitInOneTransactionAndAuditFailureSkipsCacheInvalidation() {
    final MCPConfiguration current = configuration("https://current.example");
    final AtomicBoolean settingsInTx = new AtomicBoolean();
    final AtomicBoolean eventInTx = new AtomicBoolean();
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    when(dao.updateSettingsIfCurrent(eq(KEY), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              settingsInTx.set(openTransactions.get() == 1);
              return 1;
            });
    doAnswer(
            invocation -> {
              eventInTx.set(openTransactions.get() == 1);
              return null;
            })
        .when(eventDao)
        .insert(anyString());

    store.updateToolPolicy(
        new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()), "admin");

    assertThat(settingsInTx).isTrue();
    assertThat(eventInTx).isTrue();
    cache.verify(() -> SettingsCache.invalidateSettings(KEY));

    cache.clearInvocations();
    doThrow(new IllegalStateException("Audit persistence unavailable"))
        .when(eventDao)
        .insert(anyString());
    assertThatThrownBy(
            () ->
                store.updateToolPolicy(
                    new MCPToolPolicy()
                        .withReadOnly(false)
                        .withDisabledTools(Set.of("patch_entity")),
                    "admin"))
        .hasMessageContaining("Audit persistence unavailable");
    cache.verifyNoInteractions();
  }

  @Test
  void rejectsInvalidMaxResponseCharsAndUrisAcrossStoreWritePaths() {
    assertThatThrownBy(
            () ->
                store.updateConfiguration(
                    configuration("https://valid.example").withMaxResponseChars(100), "admin"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("maxResponseChars");
    assertThatThrownBy(
            () -> store.replaceViaSettingsApi(configuration("ftp://invalid.example"), "admin"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("HTTP or HTTPS");
    verify(eventDao, never()).insert(anyString());
  }

  @Test
  void settingsApiReplaceAndPatchAuditWithoutAcknowledgingLocalWrite() {
    final MCPConfiguration current =
        configuration("https://current.example")
            .withOfferedTools(Set.of("search_metadata"))
            .withExtensions(Map.of("kg", Map.of("enabled", true)));
    final String currentJson = JsonUtils.pojoToJson(current);
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(currentJson);
    when(dao.updateSettingsIfCurrent(eq(KEY), eq(currentJson), anyString())).thenReturn(1);

    try (MockedStatic<SettingsChangeWatcher> watcher = mockStatic(SettingsChangeWatcher.class);
        MockedStatic<SettingsChangeAnnouncer> announcer =
            mockStatic(SettingsChangeAnnouncer.class)) {
      final MCPConfiguration replaced =
          store.replaceViaSettingsApi(current.withReadOnly(true), "admin");
      assertThat(replaced.getReadOnly()).isTrue();
      watcher.verify(
          () -> SettingsChangeWatcher.acknowledgeLocalWrite(SettingsType.MCP_CONFIGURATION),
          never());
      announcer.verify(() -> SettingsChangeAnnouncer.announce(SettingsType.MCP_CONFIGURATION));
    }

    final jakarta.json.JsonPatch patch =
        jakarta.json.Json.createPatchBuilder().replace("/readOnly", true).build();
    final MCPConfiguration patched = store.patchViaSettingsApi(patch, "admin");
    assertThat(patched.getReadOnly()).isTrue();
    verify(eventDao, times(2)).insert(anyString());

    final jakarta.json.JsonPatch invalidPatch =
        jakarta.json.Json.createPatchBuilder().replace("/maxResponseChars", 100).build();
    assertThatThrownBy(() -> store.patchViaSettingsApi(invalidPatch, "admin"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("maxResponseChars");
  }

  @Test
  void omittedOfferedToolsAndExtensionsSurvivePartialConfigurationUpdate() {
    final MCPConfiguration current =
        configuration("https://current.example")
            .withOfferedTools(Set.of("search_metadata"))
            .withExtensions(Map.of("kg", Map.of("enabled", true)));
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    when(dao.updateSettingsIfCurrent(eq(KEY), anyString(), anyString())).thenReturn(1);

    final JsonNode partialNode =
        JsonUtils.readTree("{\"baseUrl\":\"https://updated.example\",\"allowedOrigins\":[\"*\"]}");
    final MCPConfiguration requested = JsonUtils.convertValue(partialNode, MCPConfiguration.class);

    final MCPConfiguration saved = store.updateConfiguration(partialNode, requested, "admin");
    assertThat(saved.getBaseUrl()).isEqualTo("https://updated.example");
    assertThat(saved.getOfferedTools()).containsExactly("search_metadata");
    assertThat(saved.getExtensions()).containsKey("kg");
  }

  @Test
  void toolPolicySaveWithStaleVersionIsRejectedBeforeAnyWrite() {
    final MCPConfiguration current =
        configuration("https://current.example").withDisabledTools(Set.of("patch_entity"));
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    final String staleVersion =
        McpConfigurationVersion.ofToolPolicy(configuration("https://current.example"));

    assertThatThrownBy(
            () ->
                store.updateToolPolicy(
                    new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()),
                    staleVersion,
                    "admin"))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessageContaining("changed by another user");
    verify(jdbi, never()).inTransaction(any());
  }

  @Test
  void toolPolicyVersionIgnoresGeneralSettingsSavedMeanwhile() {
    final MCPConfiguration readByClient =
        configuration("https://old.example").withDisabledTools(Set.of("patch_entity"));
    final MCPConfiguration current =
        configuration("https://new.example").withDisabledTools(Set.of("patch_entity"));
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    when(dao.updateSettingsIfCurrent(eq(KEY), anyString(), anyString())).thenReturn(1);

    final MCPToolPolicy saved =
        store.updateToolPolicy(
            new MCPToolPolicy().withReadOnly(true).withDisabledTools(Set.of()),
            McpConfigurationVersion.ofToolPolicy(readByClient),
            "admin");

    assertThat(saved.getReadOnly()).isTrue();
    assertThat(saved.getDisabledTools()).isEmpty();
    verify(eventDao).insert(anyString());
  }

  @Test
  void generalSaveWithStaleVersionIsRejectedBeforeAnyWrite() {
    final MCPConfiguration readByClient = configuration("https://old.example");
    final MCPConfiguration current = configuration("https://other-admin.example");
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    final MCPConfiguration requested = configuration("https://mine.example");

    assertThatThrownBy(
            () ->
                store.updateConfiguration(
                    JsonUtils.valueToTree(requested),
                    requested,
                    McpConfigurationVersion.ofGeneralSettings(readByClient),
                    "admin"))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessageContaining("changed by another user");
    verify(jdbi, never()).inTransaction(any());
  }

  @Test
  void generalSaveVersionIgnoresToolPolicySavedMeanwhile() {
    final MCPConfiguration readByClient = configuration("https://old.example");
    final MCPConfiguration current =
        configuration("https://old.example")
            .withReadOnly(true)
            .withDisabledTools(Set.of("patch_entity"));
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    when(dao.updateSettingsIfCurrent(eq(KEY), anyString(), anyString())).thenReturn(1);
    final JsonNode requestNode =
        JsonUtils.readTree(
            "{\"baseUrl\":\"https://mine.example\",\"allowedOrigins\":[\"https://mine.example\"]}");

    final MCPConfiguration saved =
        store.updateConfiguration(
            requestNode,
            JsonUtils.convertValue(requestNode, MCPConfiguration.class),
            McpConfigurationVersion.ofGeneralSettings(readByClient),
            "admin");

    assertThat(saved.getBaseUrl()).isEqualTo("https://mine.example");
    assertThat(saved.getReadOnly()).isTrue();
    assertThat(saved.getDisabledTools()).containsExactly("patch_entity");
  }

  @Test
  void toolPolicyBodyRequiresReadOnlyAndOmittedDisabledToolsKeepsStoredList() {
    assertThatThrownBy(() -> McpConfigurationStore.parseToolPolicy(null))
        .isInstanceOf(BadRequestException.class);
    assertThatThrownBy(
            () ->
                McpConfigurationStore.parseToolPolicy(
                    JsonUtils.readTree("{\"disabledTools\":[\"patch_entity\"]}")))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("boolean readOnly");
    final MCPConfiguration current =
        configuration("https://current.example").withDisabledTools(Set.of("patch_entity"));
    when(dao.getConfigJsonWithKey(KEY)).thenReturn(JsonUtils.pojoToJson(current));
    when(dao.updateSettingsIfCurrent(eq(KEY), anyString(), anyString())).thenReturn(1);

    final MCPToolPolicy parsed =
        McpConfigurationStore.parseToolPolicy(JsonUtils.readTree("{\"readOnly\":true}"));
    final MCPToolPolicy saved = store.updateToolPolicy(parsed, "admin");

    assertThat(parsed.getDisabledTools()).isNull();
    assertThat(saved.getReadOnly()).isTrue();
    assertThat(saved.getDisabledTools()).containsExactly("patch_entity");
  }

  @Test
  void toolPolicyWithoutReadOnlyIsRejected() {
    assertThatThrownBy(() -> store.updateToolPolicy(new MCPToolPolicy(), "admin"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("readOnly");
    verify(jdbi, never()).withHandle(any());
  }

  private static MCPConfiguration configuration(final String baseUrl) {
    return new MCPConfiguration().withBaseUrl(baseUrl).withAllowedOrigins(List.of(baseUrl));
  }

  private static HandleCallback<Object, RuntimeException> callback(
      final InvocationOnMock invocation) {
    return invocation.getArgument(0);
  }

  private Object inTransaction(
      final HandleCallback<Object, RuntimeException> callback, final Handle handle) {
    openTransactions.incrementAndGet();
    try {
      return callback.withHandle(handle);
    } finally {
      openTransactions.decrementAndGet();
    }
  }
}
