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
package org.openmetadata.it.tests.migration.v210;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v210.SentChangeEventMigration;

/**
 * The 2.1.0 rewrite of the change events alerts have already sent: a user's {@code
 * authenticationMechanism} and a marketplace app's {@code eventSubscriptions} leave the entity an
 * event carries, stored as an object or as a string of JSON. Runs on a scratch database holding the
 * server's own table definition.
 */
class SentChangeEventMigrationIT {
  private static final String USER = "user";
  private static final String APP = "appMarketPlaceDefinition";
  private static final String USER_ENTITY =
      "{\"name\":\"amy\",\"authenticationMechanism\":{\"authType\":\"BASIC\"}}";
  private static final String APP_ENTITY = "{\"name\":\"app\",\"eventSubscriptions\":[]}";

  @Test
  void removesTheTwoFieldsFromBothStoredFormsAndLeavesOtherEventsAlone() {
    withTable(
        handle -> {
          String userObject = insertEvent(handle, objectEvent(USER, USER_ENTITY));
          String userString = insertEvent(handle, stringEvent(USER, USER_ENTITY));
          String appObject = insertEvent(handle, objectEvent(APP, APP_ENTITY));
          String appString = insertEvent(handle, stringEvent(APP, APP_ENTITY));
          List<String> untouched =
              List.of(
                  objectEvent("table", USER_ENTITY),
                  objectEvent(USER, APP_ENTITY),
                  objectEvent(APP, USER_ENTITY),
                  stringEvent(USER, "not json"),
                  "{\"entityType\":\"user\"}",
                  "{\"id\":\"no type\"}");
          List<String> untouchedIds = untouched.stream().map(e -> insertEvent(handle, e)).toList();

          assertEquals(4, migrate(handle));

          assertEvent(handle, userObject, objectEvent(USER, "{\"name\":\"amy\"}"));
          assertEntityString(handle, userString, "{\"name\":\"amy\"}");
          assertEvent(handle, appObject, objectEvent(APP, "{\"name\":\"app\"}"));
          assertEntityString(handle, appString, "{\"name\":\"app\"}");
          for (int index = 0; index < untouched.size(); index++) {
            assertEvent(handle, untouchedIds.get(index), untouched.get(index));
          }
          assertEquals(0, migrate(handle), "a second run finds nothing left to rewrite");
        });
  }

  /**
   * One event is stored once per alert it was sent to. Four rows per event do not divide a page of
   * 500 into whole events after the first row is taken away, so events straddle the page edge.
   */
  @Test
  void walksEveryRowInPagesThatMaySplitAnEventsRows() {
    withTable(
        handle -> {
          insertEvents(handle, 1, 1);
          insertEvents(handle, 300, 4);
          List<String> reads = recordPageReads(handle);

          migrate(handle);

          assertEquals(0, rowsWithTheField(handle), "no row keeps the field");
          assertEquals(3, reads.size(), "1201 rows are read in three pages of at most 500");
        });
  }

  private static void withTable(Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, "successful_sent_change_events");
          body.accept(handle);
        });
  }

  private static int migrate(Handle handle) {
    return SentChangeEventMigration.migrate(handle, ScratchDatabase.dialect());
  }

  private static String objectEvent(String entityType, String entity) {
    return "{\"entityType\":\"%s\",\"entity\":%s}".formatted(entityType, entity);
  }

  private static String stringEvent(String entityType, String entity) {
    return objectEvent(entityType, JsonUtils.pojoToJson(entity));
  }

  private static String insertEvent(Handle handle, String json) {
    String id = UUID.randomUUID().toString();
    PreparedBatch batch = handle.prepareBatch(insertSql());
    addRow(batch, id, json);
    batch.execute();
    return id;
  }

  private static void insertEvents(Handle handle, int events, int rowsPerEvent) {
    PreparedBatch batch = handle.prepareBatch(insertSql());
    for (int event = 0; event < events; event++) {
      String id = UUID.randomUUID().toString();
      for (int row = 0; row < rowsPerEvent; row++) {
        addRow(batch, id, objectEvent(USER, USER_ENTITY));
      }
    }
    batch.execute();
  }

  private static void addRow(PreparedBatch batch, String eventId, String json) {
    batch
        .bind("event", eventId)
        .bind("subscription", UUID.randomUUID().toString())
        .bind("json", json)
        .add();
  }

  private static String insertSql() {
    return "INSERT INTO successful_sent_change_events"
        + " (change_event_id, event_subscription_id, json, timestamp)"
        + " VALUES (:event, :subscription, "
        + (ScratchDatabase.dialect() == ConnectionType.MYSQL ? ":json" : "CAST(:json AS JSONB)")
        + ", 0)";
  }

  private static void assertEvent(Handle handle, String id, String expected) {
    assertEquals(JsonUtils.readTree(expected), JsonUtils.readTree(readEvent(handle, id)));
  }

  /** The entity stays a string of JSON; the space a database puts inside it does not matter. */
  private static void assertEntityString(Handle handle, String id, String expectedEntity) {
    var entity = JsonUtils.readTree(readEvent(handle, id)).path("entity");
    assertEquals(true, entity.isTextual(), "the entity is still stored as a string");
    assertEquals(JsonUtils.readTree(expectedEntity), JsonUtils.readTree(entity.asText()));
  }

  private static String readEvent(Handle handle, String id) {
    return handle
        .createQuery("SELECT json FROM successful_sent_change_events WHERE change_event_id = :id")
        .bind("id", id)
        .mapTo(String.class)
        .one();
  }

  private static int rowsWithTheField(Handle handle) {
    String hasField =
        ScratchDatabase.dialect() == ConnectionType.MYSQL
            ? "JSON_CONTAINS_PATH(json, 'one', '$.entity.authenticationMechanism')"
            : "json #> '{entity,authenticationMechanism}' IS NOT NULL";
    return handle
        .createQuery("SELECT COUNT(*) FROM successful_sent_change_events WHERE " + hasField)
        .mapTo(Integer.class)
        .one();
  }

  private static List<String> recordPageReads(Handle handle) {
    List<String> reads = new ArrayList<>();
    handle
        .getConfig(SqlStatements.class)
        .setSqlLogger(
            new SqlLogger() {
              @Override
              public void logAfterExecution(StatementContext context) {
                if (context.getRenderedSql().stripLeading().startsWith("SELECT")
                    && context.getRenderedSql().contains("LIMIT")) {
                  reads.add(context.getRenderedSql());
                }
              }
            });
    return reads;
  }
}
