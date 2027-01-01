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

import com.fasterxml.jackson.core.type.TypeReference;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.audit.AuditLogRepository;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.ImpersonationContext;

/**
 * Writes an Audit Logs entry for each saved change to {@code mcpConfiguration}. It is a setting,
 * not an entity, so it is written to the audit log directly instead of through a change event that
 * event subscriptions would also read. ADR:2026-12-10-mcp-configuration-changes-are-audit-logged
 */
@Slf4j
public final class McpConfigurationAudit {
  private static final String CONFIG_TYPE = SettingsType.MCP_CONFIGURATION.value();
  private static final UUID CONFIG_ID =
      UUID.nameUUIDFromBytes(CONFIG_TYPE.getBytes(StandardCharsets.UTF_8));
  private static final String WILDCARD_ORIGIN = "*";
  private static final Set<String> URI_FIELDS =
      Set.of("baseUrl", "originHeaderUri", "allowedOrigins");
  // Sets where a missing list means the same as an empty one, so only the members that changed
  // are listed, whatever the order they were sent in.
  private static final Set<String> SET_FIELDS =
      Set.of("disabledTools", "offeredTools", "allowedRedirectHosts");

  private final SystemDAO systemDao;
  private final AuditLogRepository auditLog;

  /** {@code auditLog} is null on a server whose audit log is not set up; nothing is recorded. */
  public McpConfigurationAudit(final SystemDAO systemDao, final AuditLogRepository auditLog) {
    this.systemDao = systemDao;
    this.auditLog = auditLog;
  }

  /**
   * Runs {@code write} and records what it changed in the stored configuration. A write that throws
   * stored nothing and is not recorded. The setting is already stored when the entry is written, so
   * a failure to read it or to write the entry is logged and never fails the write.
   */
  public <T> T recordChange(final String userName, final Supplier<T> write) {
    final Snapshot before = readStored();
    final T result = write.get();
    record(before, readStored(), userName);
    return result;
  }

  /** Empty when the two configurations are the same. */
  static Optional<ChangeEvent> eventFor(
      final MCPConfiguration before, final MCPConfiguration after, final String userName) {
    final ChangeDescription changes = describeChanges(before, after);
    return hasChanges(changes)
        ? Optional.of(createEvent(before == null, changes, userName))
        : Optional.empty();
  }

  private void record(final Snapshot before, final Snapshot after, final String userName) {
    if (isRecordable(before, after)) {
      try {
        eventFor(before.value(), after.value(), userName).ifPresent(auditLog::write);
      } catch (JsonParsingException exception) {
        LOG.warn("Skipped the Audit Logs entry for an MCP configuration change", exception);
      }
    }
  }

  /** A read that failed is not a missing setting: it would describe a create or a delete. */
  private boolean isRecordable(final Snapshot before, final Snapshot after) {
    final boolean recordable =
        auditLog != null && before.readable() && after.readable() && after.value() != null;
    if (!recordable) {
      LOG.warn(
          "Skipped the Audit Logs entry for an MCP configuration change: audit log set up {}, "
              + "read before {}, read after {}",
          auditLog != null,
          before.readable(),
          after.value() != null);
    }
    return recordable;
  }

  private Snapshot readStored() {
    Snapshot snapshot;
    try {
      snapshot =
          new Snapshot(
              true,
              JsonUtils.readValueLenient(
                  systemDao.getConfigJsonWithKey(CONFIG_TYPE), MCPConfiguration.class));
    } catch (JdbiException | JsonParsingException exception) {
      LOG.warn("Could not read {} for its Audit Logs entry", CONFIG_TYPE, exception);
      snapshot = Snapshot.UNREADABLE;
    }
    return snapshot;
  }

  private static ChangeEvent createEvent(
      final boolean created, final ChangeDescription changes, final String userName) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(created ? EventType.ENTITY_CREATED : EventType.ENTITY_UPDATED)
        .withEntityType(CONFIG_TYPE)
        .withEntityId(CONFIG_ID)
        .withEntityFullyQualifiedName(CONFIG_TYPE)
        .withUserName(Objects.requireNonNull(userName, "MCP configuration audit actor is required"))
        .withImpersonatedBy(ImpersonationContext.getImpersonatedBy())
        .withTimestamp(System.currentTimeMillis())
        .withChangeDescription(changes);
  }

  private static boolean hasChanges(final ChangeDescription description) {
    return !description.getFieldsAdded().isEmpty()
        || !description.getFieldsUpdated().isEmpty()
        || !description.getFieldsDeleted().isEmpty();
  }

  private static ChangeDescription describeChanges(
      final MCPConfiguration before, final MCPConfiguration after) {
    final ChangeDescription description = new ChangeDescription();
    final Map<String, Object> oldFields = fields(before);
    final Map<String, Object> newFields = fields(after);
    final Set<String> names = new TreeSet<>(oldFields.keySet());
    names.addAll(newFields.keySet());
    names.forEach(
        name -> describeField(description, name, oldFields.get(name), newFields.get(name)));
    return description;
  }

  private static Map<String, Object> fields(final MCPConfiguration configuration) {
    return configuration == null
        ? Map.of()
        : JsonUtils.readValue(
            JsonUtils.pojoToMaskedJson(configuration), new TypeReference<Map<String, Object>>() {});
  }

  private static void describeField(
      final ChangeDescription description,
      final String name,
      final Object before,
      final Object after) {
    if (SET_FIELDS.contains(name)) {
      describeSetChanges(description, name, members(before), members(after));
    } else if (!Objects.equals(before, after)) {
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

  /** Lists the members added and the members removed, rather than both whole sets. */
  private static void describeSetChanges(
      final ChangeDescription description,
      final String name,
      final Set<String> before,
      final Set<String> after) {
    final Set<String> added = new TreeSet<>(after);
    added.removeAll(before);
    final Set<String> removed = new TreeSet<>(before);
    removed.removeAll(after);
    if (!added.isEmpty()) {
      description.getFieldsAdded().add(new FieldChange().withName(name).withNewValue(added));
    }
    if (!removed.isEmpty()) {
      description.getFieldsDeleted().add(new FieldChange().withName(name).withOldValue(removed));
    }
  }

  private static Set<String> members(final Object value) {
    final Set<String> result = new TreeSet<>();
    if (value instanceof Collection<?> collection) {
      collection.stream().filter(Objects::nonNull).map(String::valueOf).forEach(result::add);
    }
    return result;
  }

  /** URIs can carry credentials or tokens in their user info, query or fragment. */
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
      if (WILDCARD_ORIGIN.equals(value)) {
        result = value;
      } else if (uri.getHost() != null) {
        result =
            new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null)
                .toString();
      }
    } catch (URISyntaxException exception) {
      LOG.debug("Masking an invalid URI in an MCP configuration audit entry");
    }
    return result;
  }

  /** The stored configuration, or null when there is none; unreadable when the read failed. */
  private record Snapshot(boolean readable, MCPConfiguration value) {
    private static final Snapshot UNREADABLE = new Snapshot(false, null);
  }
}
