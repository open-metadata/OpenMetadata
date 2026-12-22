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
 * <p>The step walks data product ids in pages (ADR:2026-10-09-data-migration-backfills-walk-ids-
 * in-batches). Each page's snapshots are reached through the {@code entity_extension} primary key
 * {@code (id, extension)}, so the version rows of every other entity are never read; a prefix
 * {@code LIKE} on {@code extension} alone cannot use an index on PostgreSQL. Every statement
 * commits on its own and skips rows that no longer carry the key, so a run cut short resumes where
 * it stopped.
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
      WHERE id IN (<ids>) AND extension LIKE :prefix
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
      WHERE id IN (<ids>) AND extension LIKE :prefix
        AND json::jsonb #> '{lifecycleStage}' IS NOT NULL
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
    final int live =
        handle.createUpdate(mysql ? MYSQL_LIVE : POSTGRES_LIVE).bindList("ids", ids).execute();
    final int versions =
        handle
            .createUpdate(mysql ? MYSQL_VERSIONS : POSTGRES_VERSIONS)
            .bindList("ids", ids)
            .bind("prefix", VERSION_PREFIX)
            .execute();
    return live + versions;
  }
}
