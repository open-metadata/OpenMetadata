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

package org.openmetadata.service.migration.utils.v213;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;

/**
 * Deletes the removed {@code lifecycleStage} key from every stored data product and from each of
 * its version snapshots (issue #38967). The schema rejects unknown fields, so a live row or a
 * snapshot that still carries the key fails to load, and so does opening that version in the
 * version history. Only the key goes: its value is not copied into {@code entityStatus} or anywhere
 * else, because no feature ever set it on purpose.
 *
 * <p>No statement touches more than {@link IdBatches#BATCH_SIZE} rows, whatever the size of
 * {@code entity_extension} or of one product's history (ADR:2026-10-09-data-migration-backfills-
 * walk-ids-in-batches). Data product ids are walked in pages; each product's snapshot keys are then
 * walked through the {@code entity_extension} primary key {@code (id, extension)}, so the version
 * rows of every other entity are never read. A prefix {@code LIKE} on {@code extension} alone
 * cannot use an index on PostgreSQL. Every statement commits on its own and skips rows that no
 * longer carry the key, so a run cut short resumes where it stopped.
 */
@Slf4j
public final class DataProductLifecycleStageRemoval {
  public static final String STEP_NAME = "removeDataProductLifecycleStage";
  private static final String DATA_PRODUCT_TABLE = "data_product_entity";
  private static final String VERSION_PREFIX = "dataProduct.version.%";

  private static final String MYSQL_LIVE =
      """
      UPDATE data_product_entity SET json = JSON_REMOVE(json, '$.lifecycleStage')
      WHERE id IN (<ids>) AND JSON_CONTAINS_PATH(json, 'one', '$.lifecycleStage')
      """;
  private static final String MYSQL_VERSIONS =
      """
      UPDATE entity_extension SET json = JSON_REMOVE(json, '$.lifecycleStage')
      WHERE id = :id AND extension IN (<keys>)
        AND JSON_CONTAINS_PATH(json, 'one', '$.lifecycleStage')
      """;
  private static final String POSTGRES_LIVE =
      """
      UPDATE data_product_entity SET json = json::jsonb #- '{lifecycleStage}'
      WHERE id IN (<ids>) AND json::jsonb #> '{lifecycleStage}' IS NOT NULL
      """;
  private static final String POSTGRES_VERSIONS =
      """
      UPDATE entity_extension SET json = json::jsonb #- '{lifecycleStage}'
      WHERE id = :id AND extension IN (<keys>)
        AND json::jsonb #> '{lifecycleStage}' IS NOT NULL
      """;
  // Keyset over the primary key: one product's snapshot keys after the last one handled.
  private static final String NEXT_VERSION_KEYS =
      """
      SELECT extension FROM entity_extension
      WHERE id = :id AND extension > :after AND extension LIKE :prefix
      ORDER BY extension LIMIT :limit
      """;

  private DataProductLifecycleStageRemoval() {}

  /** Returns the number of live rows and snapshots the key was deleted from. */
  public static int removeAll(final Handle handle, final ConnectionType database) {
    final int removed =
        IdBatches.fold(
            handle,
            DATA_PRODUCT_TABLE,
            0,
            (total, ids) -> total + removeFromPage(handle, database, ids));
    LOG.info("Deleted lifecycleStage from {} data product rows and version snapshots", removed);
    return removed;
  }

  private static int removeFromPage(
      final Handle handle, final ConnectionType database, final List<String> ids) {
    final boolean mysql = database == ConnectionType.MYSQL;
    int removed =
        handle.createUpdate(mysql ? MYSQL_LIVE : POSTGRES_LIVE).bindList("ids", ids).execute();
    for (final String id : ids) {
      removed += removeFromVersions(handle, mysql ? MYSQL_VERSIONS : POSTGRES_VERSIONS, id);
    }
    return removed;
  }

  private static int removeFromVersions(
      final Handle handle, final String versionUpdate, final String id) {
    int removed = 0;
    List<String> keys = nextVersionKeys(handle, id, "");
    while (!keys.isEmpty()) {
      removed += handle.createUpdate(versionUpdate).bind("id", id).bindList("keys", keys).execute();
      keys =
          keys.size() < IdBatches.BATCH_SIZE
              ? List.of()
              : nextVersionKeys(handle, id, keys.getLast());
    }
    return removed;
  }

  private static List<String> nextVersionKeys(
      final Handle handle, final String id, final String after) {
    return handle
        .createQuery(NEXT_VERSION_KEYS)
        .bind("id", id)
        .bind("after", after)
        .bind("prefix", VERSION_PREFIX)
        .bind("limit", IdBatches.BATCH_SIZE)
        .mapTo(String.class)
        .list();
  }
}
