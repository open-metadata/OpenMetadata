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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.core.type.TypeReference;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.ImpersonationContext;

@Slf4j
final class McpConfigurationAudit {
  private static final String ENTITY_TYPE = SettingsType.MCP_CONFIGURATION.value();
  private static final UUID ENTITY_ID =
      UUID.nameUUIDFromBytes(ENTITY_TYPE.getBytes(StandardCharsets.UTF_8));
  private static final String DISABLED_TOOLS = "disabledTools";
  private static final Set<String> URI_FIELDS =
      Set.of("baseUrl", "originHeaderUri", "allowedOrigins");

  private McpConfigurationAudit() {}

  static ChangeEvent createEvent(
      final MCPConfiguration before, final MCPConfiguration after, final String userName) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(ENTITY_TYPE)
        .withEntityId(ENTITY_ID)
        .withEntityFullyQualifiedName(ENTITY_TYPE)
        .withUserName(Objects.requireNonNull(userName, "MCP configuration audit actor is required"))
        .withImpersonatedBy(ImpersonationContext.getImpersonatedBy())
        .withTimestamp(System.currentTimeMillis())
        .withChangeDescription(describeChanges(before, after));
  }

  private static ChangeDescription describeChanges(
      final MCPConfiguration before, final MCPConfiguration after) {
    final ChangeDescription description = new ChangeDescription();
    final Map<String, Object> oldFields = fields(before);
    final Map<String, Object> newFields = fields(after);
    final Set<String> names = new TreeSet<>(oldFields.keySet());
    names.addAll(newFields.keySet());
    names.remove(DISABLED_TOOLS);
    names.forEach(
        name -> recordChange(description, name, oldFields.get(name), newFields.get(name)));
    describeDisabledToolsChanges(description, disabledTools(before), disabledTools(after));
    return description;
  }

  private static Map<String, Object> fields(final MCPConfiguration configuration) {
    return configuration == null
        ? Map.of()
        : JsonUtils.readValue(
            JsonUtils.pojoToMaskedJson(configuration), new TypeReference<Map<String, Object>>() {});
  }

  private static void recordChange(
      final ChangeDescription description,
      final String name,
      final Object before,
      final Object after) {
    if (!Objects.equals(before, after)) {
      final FieldChange change =
          new FieldChange()
              .withName(name)
              .withOldValue(redact(name, before))
              .withNewValue(redact(name, after));
      targetBucket(description, before, after).add(change);
    }
  }

  private static List<FieldChange> targetBucket(
      final ChangeDescription description, final Object before, final Object after) {
    final List<FieldChange> bucket;
    if (before == null) {
      bucket = description.getFieldsAdded();
    } else if (after == null) {
      bucket = description.getFieldsDeleted();
    } else {
      bucket = description.getFieldsUpdated();
    }
    return bucket;
  }

  private static void describeDisabledToolsChanges(
      final ChangeDescription description, final Set<String> before, final Set<String> after) {
    final Set<String> added = new TreeSet<>(after);
    added.removeAll(before);
    final Set<String> removed = new TreeSet<>(before);
    removed.removeAll(after);
    if (!added.isEmpty()) {
      description
          .getFieldsAdded()
          .add(new FieldChange().withName(DISABLED_TOOLS).withNewValue(added));
    }
    if (!removed.isEmpty()) {
      description
          .getFieldsDeleted()
          .add(new FieldChange().withName(DISABLED_TOOLS).withOldValue(removed));
    }
  }

  private static Set<String> disabledTools(final MCPConfiguration configuration) {
    final Set<String> result = new TreeSet<>();
    if (configuration != null && !nullOrEmpty(configuration.getDisabledTools())) {
      configuration.getDisabledTools().stream().filter(Objects::nonNull).forEach(result::add);
    }
    return result;
  }

  private static Object redact(final String name, final Object value) {
    Object result = value;
    if (URI_FIELDS.contains(name)) {
      result =
          switch (value) {
            case String uri -> redactUri(uri);
            case List<?> uris -> uris.stream().map(uri -> redact(name, uri)).toList();
            case null -> null;
            default -> PasswordEntityMasker.PASSWORD_MASK;
          };
    }
    return result;
  }

  private static String redactUri(final String value) {
    String result = PasswordEntityMasker.PASSWORD_MASK;
    try {
      final URI uri = new URI(value);
      if (McpConfigurationStore.WILDCARD_ORIGIN.equals(value)) {
        result = value;
      } else if (uri.getHost() != null) {
        result =
            new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null)
                .toString();
      }
    } catch (URISyntaxException exception) {
      LOG.debug("Redacting an invalid URI in an MCP configuration audit event");
    }
    return result;
  }
}
