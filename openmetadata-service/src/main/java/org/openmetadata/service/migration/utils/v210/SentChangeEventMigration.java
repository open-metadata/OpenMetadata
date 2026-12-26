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
package org.openmetadata.service.migration.utils.v210;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;

/**
 * Removes two fields from the change events alerts have already sent: a user's {@code
 * authenticationMechanism} and a marketplace app's {@code eventSubscriptions}. New events no longer
 * carry either.
 *
 * <p>{@code successful_sent_change_events} has no index on the entity type, so finding these events
 * reads every row. This reads the table once, a page of its two-column primary key at a time, and
 * rewrites only the events of the two types on that page, so no statement grows with the table
 * (ADR:2026-10-09-data-migration-backfills-walk-ids-in-batches).
 */
@Slf4j
public final class SentChangeEventMigration {
  public static final String STEP_NAME = "sent-change-event-field-removal";

  /** The primary key of a stored event, and the type of the entity it carries. */
  private record SentEvent(String eventId, String subscriptionId, String entityType) {}

  /** A field that leaves the entity carried by every sent event about {@code entityType}. */
  public record RetiredField(String entityType, String name) {}

  private static final List<RetiredField> RETIRED_FIELDS =
      List.of(
          new RetiredField("user", "authenticationMechanism"),
          new RetiredField("appMarketPlaceDefinition", "eventSubscriptions"));

  private static final SentEvent BEFORE_FIRST = new SentEvent("", "", null);

  // The lower bound on change_event_id alone is what lets both databases seek the primary key.
  private static final String NEXT_PAGE =
      """
      SELECT change_event_id, event_subscription_id, <entityType> AS entity_type
      FROM successful_sent_change_events
      WHERE change_event_id >= :eventId
        AND (change_event_id > :eventId OR event_subscription_id > :subscriptionId)
      ORDER BY change_event_id, event_subscription_id LIMIT :limit
      """;

  // JDBI fills no placeholder inside a quoted SQL string, so the field name is put in beforehand.
  private static final String FIELD = "@field@";

  // An event holds its entity either as an object or as a string of JSON.
  private static final List<String> MYSQL_UPDATES =
      List.of(
          """
          UPDATE successful_sent_change_events
          SET json = JSON_REMOVE(json, '$.entity.@field@')
          WHERE change_event_id IN (<eventIds>)
            AND CASE WHEN JSON_TYPE(JSON_EXTRACT(json, '$.entity')) = 'OBJECT'
              THEN JSON_CONTAINS_PATH(json, 'one', '$.entity.@field@')
              ELSE 0 END = 1
          """,
          """
          UPDATE successful_sent_change_events
          SET json = JSON_SET(json, '$.entity', CAST(JSON_REMOVE(
            CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.entity')) AS JSON), '$.@field@') AS CHAR))
          WHERE change_event_id IN (<eventIds>)
            AND CASE WHEN JSON_TYPE(JSON_EXTRACT(json, '$.entity')) = 'STRING'
              THEN CASE WHEN JSON_VALID(JSON_UNQUOTE(JSON_EXTRACT(json, '$.entity')))
                THEN JSON_CONTAINS_PATH(
                  CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.entity')) AS JSON), 'one', '$.@field@')
                ELSE 0 END
              ELSE 0 END = 1
          """);

  private static final List<String> POSTGRES_UPDATES =
      List.of(
          """
          UPDATE successful_sent_change_events
          SET json = json #- '{entity,@field@}'
          WHERE change_event_id IN (<eventIds>)
            AND CASE WHEN jsonb_typeof(json -> 'entity') = 'object'
              THEN json -> 'entity' -> '@field@' IS NOT NULL
              ELSE false END
          """,
          """
          UPDATE successful_sent_change_events
          SET json = jsonb_set(json, '{entity}',
            to_jsonb(((json ->> 'entity')::jsonb - '@field@')::text))
          WHERE change_event_id IN (<eventIds>)
            AND CASE WHEN jsonb_typeof(json -> 'entity') = 'string'
              THEN CASE WHEN (json ->> 'entity') LIKE '{%'
                THEN (json ->> 'entity')::jsonb -> '@field@' IS NOT NULL
                ELSE false END
              ELSE false END
          """);

  private SentChangeEventMigration() {}

  /** Returns the number of events rewritten; a second run rewrites none. */
  public static int migrate(final Handle handle, final ConnectionType connectionType) {
    return removeFields(handle, connectionType, RETIRED_FIELDS);
  }

  /** Removes {@code fields}, reading the table once however many there are. */
  public static int removeFields(
      final Handle handle, final ConnectionType connectionType, final List<RetiredField> fields) {
    int rewritten = 0;
    SentEvent last = BEFORE_FIRST;
    boolean hasMore = true;
    while (hasMore) {
      final List<SentEvent> page = nextPage(handle, connectionType, last);
      rewritten += rewrite(handle, connectionType, fields, page);
      hasMore = page.size() == IdBatches.BATCH_SIZE;
      last = hasMore ? page.getLast() : last;
    }
    LOG.info("Removed retired entity fields from {} sent change events", rewritten);
    return rewritten;
  }

  private static List<SentEvent> nextPage(
      final Handle handle, final ConnectionType connectionType, final SentEvent last) {
    final boolean mysql = connectionType == ConnectionType.MYSQL;
    return handle
        .createQuery(NEXT_PAGE)
        .define("entityType", mysql ? "json ->> '$.entityType'" : "json ->> 'entityType'")
        .bind("eventId", last.eventId())
        .bind("subscriptionId", last.subscriptionId())
        .bind("limit", IdBatches.BATCH_SIZE)
        .map(
            (row, context) ->
                new SentEvent(
                    row.getString("change_event_id"),
                    row.getString("event_subscription_id"),
                    row.getString("entity_type")))
        .list();
  }

  private static int rewrite(
      final Handle handle,
      final ConnectionType connectionType,
      final List<RetiredField> fields,
      final List<SentEvent> page) {
    int rewritten = 0;
    for (final RetiredField field : fields) {
      final List<String> eventIds =
          page.stream()
              .filter(event -> field.entityType().equals(event.entityType()))
              .map(SentEvent::eventId)
              .distinct()
              .toList();
      rewritten += eventIds.isEmpty() ? 0 : remove(handle, connectionType, field, eventIds);
    }
    return rewritten;
  }

  private static int remove(
      final Handle handle,
      final ConnectionType connectionType,
      final RetiredField field,
      final List<String> eventIds) {
    return (connectionType == ConnectionType.MYSQL ? MYSQL_UPDATES : POSTGRES_UPDATES)
        .stream()
            .mapToInt(
                update ->
                    handle
                        .createUpdate(update.replace(FIELD, field.name()))
                        .bindList("eventIds", eventIds)
                        .execute())
            .sum();
  }
}
