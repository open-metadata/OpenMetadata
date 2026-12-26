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
 * Drops the fields 2.1.0 retired from the version snapshots of glossaries, glossary terms and
 * context memories. Their schemas no longer have the fields, so a snapshot that still carries one
 * cannot be read.
 *
 * <p>Snapshots are found by the id of the entity they belong to, the leading column of the {@code
 * entity_extension} primary key. A filter on {@code jsonSchema} alone has no index: it reads the
 * whole version history, and PostgreSQL unpacks every JSON before it compares the type.
 */
@Slf4j
public final class RetiredVersionFieldMigration {
  public static final String STEP_NAME = "retired-version-field-removal";

  /** The snapshots of one entity type, found through the ids in {@code entityTable}. */
  private record History(String entityTable, String mysqlUpdate, String postgresUpdate) {
    String update(final ConnectionType connectionType) {
      return connectionType == ConnectionType.MYSQL ? mysqlUpdate : postgresUpdate;
    }
  }

  private static final History GLOSSARY =
      new History(
          "glossary_entity",
          """
          UPDATE entity_extension SET json = JSON_REMOVE(json, '$.ontologyConfiguration')
          WHERE id IN (<ids>) AND jsonSchema = 'glossary'
            AND JSON_CONTAINS_PATH(json, 'one', '$.ontologyConfiguration')
          """,
          """
          UPDATE entity_extension SET json = json - 'ontologyConfiguration'
          WHERE id IN (<ids>) AND jsonSchema = 'glossary'
            AND jsonb_exists(json, 'ontologyConfiguration')
          """);

  private static final History GLOSSARY_TERM =
      new History(
          "glossary_term_entity",
          """
          UPDATE entity_extension SET json = JSON_REMOVE(json, '$.attributes',
            '$.effectiveAttributes', '$.realizedIn', '$.conceptType', '$.ontologySource',
            '$.sourceMemoryIds')
          WHERE id IN (<ids>) AND jsonSchema = 'glossaryTerm'
            AND JSON_CONTAINS_PATH(json, 'one', '$.attributes', '$.effectiveAttributes',
              '$.realizedIn', '$.conceptType', '$.ontologySource', '$.sourceMemoryIds')
          """,
          """
          UPDATE entity_extension SET json = json - ARRAY['attributes', 'effectiveAttributes',
            'realizedIn', 'conceptType', 'ontologySource', 'sourceMemoryIds']
          WHERE id IN (<ids>) AND jsonSchema = 'glossaryTerm'
            AND jsonb_exists_any(json, ARRAY['attributes', 'effectiveAttributes', 'realizedIn',
              'conceptType', 'ontologySource', 'sourceMemoryIds'])
          """);

  /** A memory's own {@code status} becomes the {@code entityStatus} every entity type shares. */
  private static final History CONTEXT_MEMORY =
      new History(
          "context_memory",
          """
          UPDATE entity_extension SET json = JSON_REMOVE(
            JSON_SET(json, '$.entityStatus',
              CASE JSON_UNQUOTE(JSON_EXTRACT(json, '$.status'))
                WHEN 'Draft' THEN 'Draft' WHEN 'Archived' THEN 'Archived' ELSE 'Approved' END),
            '$.status')
          WHERE id IN (<ids>) AND jsonSchema = 'contextMemory'
            AND JSON_CONTAINS_PATH(json, 'one', '$.status')
          """,
          """
          UPDATE entity_extension SET json = (json - 'status') || jsonb_build_object(
            'entityStatus',
            CASE json ->> 'status'
              WHEN 'Draft' THEN 'Draft' WHEN 'Archived' THEN 'Archived' ELSE 'Approved' END)
          WHERE id IN (<ids>) AND jsonSchema = 'contextMemory' AND json -> 'status' IS NOT NULL
          """);

  private RetiredVersionFieldMigration() {}

  /** Returns the number of snapshots rewritten; a second run rewrites none. */
  public static int migrate(final Handle handle, final ConnectionType connectionType) {
    final int rewritten =
        List.of(GLOSSARY, GLOSSARY_TERM, CONTEXT_MEMORY).stream()
            .mapToInt(history -> rewrite(handle, history, connectionType))
            .sum();
    LOG.info("Removed the fields 2.1.0 retired from {} version snapshots", rewritten);
    return rewritten;
  }

  private static int rewrite(
      final Handle handle, final History history, final ConnectionType connectionType) {
    final String update = history.update(connectionType);
    return IdBatches.fold(
        handle,
        history.entityTable(),
        0,
        (rewritten, ids) -> rewritten + handle.createUpdate(update).bindList("ids", ids).execute());
  }
}
