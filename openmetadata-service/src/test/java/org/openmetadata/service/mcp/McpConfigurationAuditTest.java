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

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.ImpersonationContext;

class McpConfigurationAuditTest {

  @AfterEach
  void clearImpersonation() {
    ImpersonationContext.clear();
  }

  @Test
  void recordsActorImpersonationAndStableConfigurationIdentity() {
    final long start = System.currentTimeMillis();
    ImpersonationContext.setImpersonatedBy("automation-bot");
    final ChangeEvent first =
        McpConfigurationAudit.createEvent(null, new MCPConfiguration(), "admin");
    final ChangeEvent second =
        McpConfigurationAudit.createEvent(null, new MCPConfiguration(), "admin");

    assertThat(first.getUserName()).isEqualTo("admin");
    assertThat(first.getImpersonatedBy()).isEqualTo("automation-bot");
    assertThat(first.getTimestamp()).isBetween(start, System.currentTimeMillis());
    assertThat(first.getId()).isNotEqualTo(second.getId());
    assertThat(first.getEntityId()).isEqualTo(second.getEntityId());
    assertThat(first.getEntityType()).isEqualTo("mcpConfiguration");
    assertThat(first.getEntityFullyQualifiedName()).isEqualTo("mcpConfiguration");
    assertThat(first.getEventType()).isEqualTo(EventType.ENTITY_UPDATED);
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

    final ChangeEvent event = McpConfigurationAudit.createEvent(before, after, "admin");

    assertThat(event.getChangeDescription().getFieldsUpdated())
        .extracting(FieldChange::getName)
        .containsExactly("connectTimeout", "readOnly");
    assertThat(event.getChangeDescription().getFieldsDeleted())
        .extracting(FieldChange::getName)
        .containsExactly("baseUrl", "mcpServerVersion");
  }

  @Test
  void recordsDisabledToolsDifferencesAndReadOnlyModeChanges() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withReadOnly(false)
            .withDisabledTools(Set.of("patch_entity", "create_lineage"));
    final MCPConfiguration after =
        new MCPConfiguration()
            .withReadOnly(true)
            .withDisabledTools(Set.of("create_lineage", "semantic_search"));

    final ChangeEvent event = McpConfigurationAudit.createEvent(before, after, "admin");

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
  void redactsUriCredentialsQueriesAndFragmentsWithoutChangingSettings() {
    final MCPConfiguration before =
        new MCPConfiguration()
            .withBaseUrl("https://old:password@old.example/path?secret=old#fragment");
    final MCPConfiguration after =
        new MCPConfiguration()
            .withBaseUrl("https://user:credential@new.example:443/path?token=private#sensitive")
            .withOriginHeaderUri("https://origin:credential@origin.example?key=private")
            .withAllowedOrigins(List.of("https://user:credential@cors.example?token=private", "*"));

    final ChangeEvent event = McpConfigurationAudit.createEvent(before, after, "admin");
    final String json = JsonUtils.pojoToJson(event);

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

    final ChangeEvent event = McpConfigurationAudit.createEvent(before, after, "admin");

    assertThat(JsonUtils.pojoToJson(event))
        .contains(
            PasswordEntityMasker.PASSWORD_MASK, "https://valid.example", "https://old.example")
        .doesNotContain("secret", "password", "invalid host", "not-a-uri");
  }

  @Test
  void identicalConfigurationHasNoFieldChanges() {
    final MCPConfiguration configuration =
        new MCPConfiguration().withReadOnly(true).withDisabledTools(Set.of("patch_entity"));
    final ChangeEvent event =
        McpConfigurationAudit.createEvent(configuration, configuration, "admin");

    assertThat(event.getChangeDescription().getFieldsAdded()).isEmpty();
    assertThat(event.getChangeDescription().getFieldsUpdated()).isEmpty();
    assertThat(event.getChangeDescription().getFieldsDeleted()).isEmpty();
  }

  @Test
  void rejectsMissingActor() {
    assertThatThrownBy(() -> McpConfigurationAudit.createEvent(null, new MCPConfiguration(), null))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("actor is required");
  }
}
