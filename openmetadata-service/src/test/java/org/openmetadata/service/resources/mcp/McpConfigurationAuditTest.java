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

package org.openmetadata.service.resources.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jdbi.v3.core.ConnectionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.audit.AuditLogRepository;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.ImpersonationContext;

class McpConfigurationAuditTest {
  private static final String CONFIG_TYPE = SettingsType.MCP_CONFIGURATION.value();
  private static final String SAVED = "saved";

  private final SystemDAO systemDao = mock(SystemDAO.class);
  private final AuditLogRepository auditLog = mock(AuditLogRepository.class);
  private final McpConfigurationAudit audit = new McpConfigurationAudit(systemDao, auditLog);

  @AfterEach
  void clearImpersonation() {
    ImpersonationContext.clear();
  }

  @Test
  void aSaveThatChangesTheConfigurationWritesOneEntry() {
    storedBeforeAndAfter(
        new MCPConfiguration().withReadOnly(false), new MCPConfiguration().withReadOnly(true));

    assertThat(audit.recordChange("admin", () -> SAVED)).isEqualTo(SAVED);

    final ChangeEvent event = writtenEvent();
    assertThat(event.getUserName()).isEqualTo("admin");
    assertThat(event.getEventType()).isEqualTo(EventType.ENTITY_UPDATED);
    assertThat(event.getChangeDescription().getFieldsUpdated())
        .extracting(FieldChange::getName)
        .containsExactly("readOnly");
  }

  @Test
  void theFirstSaveIsRecordedAsCreated() {
    storedBeforeAndAfter(null, new MCPConfiguration().withReadOnly(true));

    audit.recordChange("admin", () -> SAVED);

    assertThat(writtenEvent().getEventType()).isEqualTo(EventType.ENTITY_CREATED);
  }

  @Test
  void aSaveThatChangesNothingWritesNoEntry() {
    final MCPConfiguration stored = new MCPConfiguration().withReadOnly(true);
    storedBeforeAndAfter(stored, stored);

    audit.recordChange("admin", () -> SAVED);

    verify(auditLog, never()).write(any());
  }

  @Test
  void aWriteThatThrowsIsNotRecorded() {
    storedBeforeAndAfter(new MCPConfiguration(), new MCPConfiguration().withReadOnly(true));

    assertThatThrownBy(
            () ->
                audit.recordChange(
                    "admin",
                    () -> {
                      throw new IllegalStateException("refused");
                    }))
        .hasMessage("refused");
    verify(auditLog, never()).write(any());
  }

  @Test
  void aFailedReadBeforeTheSaveIsNotRecordedAsACreate() {
    when(systemDao.getConfigJsonWithKey(CONFIG_TYPE))
        .thenThrow(new ConnectionException(new SQLException("database down")))
        .thenReturn(JsonUtils.pojoToJson(new MCPConfiguration().withReadOnly(true)));

    assertThat(audit.recordChange("admin", () -> SAVED)).isEqualTo(SAVED);

    verify(auditLog, never()).write(any());
  }

  @Test
  void aFailedReadAfterTheSaveIsNotRecordedAsADelete() {
    when(systemDao.getConfigJsonWithKey(CONFIG_TYPE))
        .thenReturn(JsonUtils.pojoToJson(new MCPConfiguration().withReadOnly(false)))
        .thenThrow(new ConnectionException(new SQLException("database down")));

    assertThat(audit.recordChange("admin", () -> SAVED)).isEqualTo(SAVED);

    verify(auditLog, never()).write(any());
  }

  @Test
  void aStoredPropertyTheSchemaDoesNotKnowDoesNotStopTheEntry() {
    when(systemDao.getConfigJsonWithKey(CONFIG_TYPE))
        .thenReturn("{\"readOnly\":false,\"legacyFlag\":true}")
        .thenReturn("{\"readOnly\":true,\"legacyFlag\":true}");

    audit.recordChange("admin", () -> SAVED);

    assertThat(writtenEvent().getChangeDescription().getFieldsUpdated())
        .extracting(FieldChange::getName)
        .containsExactly("readOnly");
  }

  @Test
  void withoutAnAuditLogTheSaveStillSucceeds() {
    storedBeforeAndAfter(new MCPConfiguration(), new MCPConfiguration().withReadOnly(true));

    assertThat(new McpConfigurationAudit(systemDao, null).recordChange("admin", () -> SAVED))
        .isEqualTo(SAVED);
  }

  @Test
  void recordsActorImpersonationAndStableConfigurationIdentity() {
    final long start = System.currentTimeMillis();
    ImpersonationContext.setImpersonatedBy("automation-bot");
    final ChangeEvent first = eventFor(null, new MCPConfiguration().withReadOnly(true));
    final ChangeEvent second = eventFor(null, new MCPConfiguration().withReadOnly(true));

    assertThat(first.getUserName()).isEqualTo("admin");
    assertThat(first.getImpersonatedBy()).isEqualTo("automation-bot");
    assertThat(first.getTimestamp()).isBetween(start, System.currentTimeMillis());
    assertThat(first.getId()).isNotEqualTo(second.getId());
    assertThat(first.getEntityId()).isEqualTo(second.getEntityId());
    assertThat(first.getEntityType()).isEqualTo(CONFIG_TYPE);
    assertThat(first.getEntityFullyQualifiedName()).isEqualTo(CONFIG_TYPE);
    assertThat(first.getEntity()).isNull();
  }

  @Test
  void describesAddedRemovedAndUpdatedConfigurationFields() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withBaseUrl("https://old.example")
            .withConnectTimeout(100)
            .withReadOnly(false);
    final MCPConfiguration after =
        new MCPConfiguration()
            .withBaseUrl(null)
            .withConnectTimeout(200)
            .withMcpServerVersion(null)
            .withReadOnly(true);

    final ChangeEvent event = eventFor(before, after);

    assertThat(event.getChangeDescription().getFieldsUpdated())
        .extracting(FieldChange::getName)
        .containsExactly("connectTimeout", "readOnly");
    assertThat(event.getChangeDescription().getFieldsDeleted())
        .extracting(FieldChange::getName)
        .containsExactly("baseUrl", "mcpServerVersion");
  }

  @Test
  void listsTheToolsTurnedOffAndBackOn() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withReadOnly(false)
            .withDisabledTools(Set.of("patch_entity", "create_lineage"));
    final MCPConfiguration after =
        new MCPConfiguration()
            .withReadOnly(true)
            .withDisabledTools(Set.of("create_lineage", "semantic_search"));

    final ChangeEvent event = eventFor(before, after);

    assertThat(event.getChangeDescription().getFieldsAdded())
        .singleElement()
        .satisfies(
            change -> {
              assertThat(change.getName()).isEqualTo("disabledTools");
              assertThat(change.getNewValue()).isEqualTo(Set.of("semantic_search"));
            });
    assertThat(event.getChangeDescription().getFieldsDeleted())
        .singleElement()
        .satisfies(
            change -> {
              assertThat(change.getName()).isEqualTo("disabledTools");
              assertThat(change.getOldValue()).isEqualTo(Set.of("patch_entity"));
            });
    assertThat(event.getChangeDescription().getFieldsUpdated())
        .singleElement()
        .satisfies(
            change -> {
              assertThat(change.getName()).isEqualTo("readOnly");
              assertThat(change.getOldValue()).isEqualTo(false);
              assertThat(change.getNewValue()).isEqualTo(true);
            });
  }

  @Test
  void listsTheRedirectHostsAndOfferedToolsAddedAndRemoved() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withAllowedRedirectHosts(Set.of("a.example"))
            .withOfferedTools(Set.of("search_metadata"));
    final MCPConfiguration after =
        new MCPConfiguration()
            .withAllowedRedirectHosts(Set.of("b.example"))
            .withOfferedTools(Set.of("search_metadata", "get_entity_details"));

    final ChangeEvent event = eventFor(before, after);

    assertThat(event.getChangeDescription().getFieldsAdded())
        .extracting(FieldChange::getName, FieldChange::getNewValue)
        .containsExactlyInAnyOrder(
            tuple("allowedRedirectHosts", Set.of("b.example")),
            tuple("offeredTools", Set.of("get_entity_details")));
    assertThat(event.getChangeDescription().getFieldsDeleted())
        .extracting(FieldChange::getName, FieldChange::getOldValue)
        .containsExactly(tuple("allowedRedirectHosts", Set.of("a.example")));
  }

  @Test
  void theOrderOfASetAndAMissingSetAreNotChanges() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withOfferedTools(new LinkedHashSet<>(List.of("a_tool", "b_tool")))
            .withDisabledTools(null);
    final MCPConfiguration after =
        new MCPConfiguration()
            .withOfferedTools(new LinkedHashSet<>(List.of("b_tool", "a_tool")))
            .withDisabledTools(Set.of());

    assertThat(McpConfigurationAudit.eventFor(before, after, "admin")).isEmpty();
  }

  @Test
  void redactsUriCredentialsQueriesAndFragmentsWithoutChangingSettings() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withBaseUrl("https://old:password@old.example/path?secret=old#fragment");
    final MCPConfiguration after =
        new MCPConfiguration()
            .withBaseUrl("https://user:credential@new.example:443/path?token=private#sensitive")
            .withOriginHeaderUri("https://origin:credential@origin.example?key=private")
            .withAllowedOrigins(List.of("https://user:credential@cors.example?token=private", "*"));

    final String json = JsonUtils.pojoToJson(eventFor(before, after));

    assertThat(json)
        .contains(
            "https://old.example/path", "https://new.example:443/path", "https://cors.example")
        .doesNotContain("password", "credential", "private", "secret", "fragment", "sensitive");
    assertThat(after.getBaseUrl()).contains("credential", "private");
    assertThat(before.getBaseUrl()).contains("password");
  }

  @Test
  void fullyMasksMalformedOrOpaqueUrisAndToleratesNullOrigins() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withAllowedOrigins(
                Arrays.asList("https://user:password@old.example?secret=value", null));
    final MCPConfiguration after =
        new MCPConfiguration()
            .withBaseUrl("https://user:secret@invalid host")
            .withOriginHeaderUri("opaque:secret")
            .withAllowedOrigins(List.of("https://valid.example", "not-a-uri"));

    assertThat(JsonUtils.pojoToJson(eventFor(before, after)))
        .contains(
            PasswordEntityMasker.PASSWORD_MASK, "https://valid.example", "https://old.example")
        .doesNotContain("secret", "password", "invalid host", "not-a-uri");
  }

  @Test
  void identicalConfigurationHasNoEvent() {
    final MCPConfiguration configuration =
        new MCPConfiguration().withReadOnly(true).withDisabledTools(Set.of("patch_entity"));

    assertThat(McpConfigurationAudit.eventFor(configuration, configuration, "admin")).isEmpty();
  }

  @Test
  void rejectsMissingActor() {
    assertThatThrownBy(
            () ->
                McpConfigurationAudit.eventFor(
                    null, new MCPConfiguration().withReadOnly(true), null))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("actor is required");
  }

  private static ChangeEvent eventFor(final MCPConfiguration before, final MCPConfiguration after) {
    return McpConfigurationAudit.eventFor(before, after, "admin").orElseThrow();
  }

  private void storedBeforeAndAfter(final MCPConfiguration before, final MCPConfiguration after) {
    when(systemDao.getConfigJsonWithKey(CONFIG_TYPE))
        .thenReturn(before == null ? null : JsonUtils.pojoToJson(before))
        .thenReturn(JsonUtils.pojoToJson(after));
  }

  private ChangeEvent writtenEvent() {
    final ArgumentCaptor<ChangeEvent> written = ArgumentCaptor.forClass(ChangeEvent.class);
    verify(auditLog).write(written.capture());
    return written.getValue();
  }
}
