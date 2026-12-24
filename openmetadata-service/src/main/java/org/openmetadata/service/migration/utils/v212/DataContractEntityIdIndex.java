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

package org.openmetadata.service.migration.utils.v212;

import java.util.Optional;
import org.jdbi.v3.core.Handle;

/**
 * Indexes a data contract's entity id. Every asset page and every validation run looks up the
 * contract of an entity by that id, which was a scan of every stored contract; validating the tables
 * of a schema contract stores one contract per table, so the scan grew with them. Each step checks
 * first, so a rerun carries on from wherever an interrupted attempt stopped
 * (ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration).
 */
public final class DataContractEntityIdIndex {

  public static final String STEP_NAME = "addDataContractEntityIdIndex";

  private static final String MYSQL_COLUMN_EXISTS =
      """
      SELECT COUNT(*) FROM information_schema.columns
      WHERE table_schema = DATABASE() AND table_name = 'data_contract_entity'
        AND column_name = 'entityId'
      """;
  private static final String MYSQL_INDEX_EXISTS =
      """
      SELECT COUNT(*) FROM information_schema.statistics
      WHERE table_schema = DATABASE() AND table_name = 'data_contract_entity'
        AND index_name = 'idx_data_contract_entity_entity_id'
      """;
  // VIRTUAL, so adding the column only changes table metadata.
  private static final String MYSQL_ADD_COLUMN =
      """
      ALTER TABLE data_contract_entity ADD COLUMN entityId VARCHAR(36)
        GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.entity.id'))) VIRTUAL
      """;
  // InnoDB builds a secondary index in place and keeps accepting writes meanwhile.
  private static final String MYSQL_ADD_INDEX =
      "CREATE INDEX idx_data_contract_entity_entity_id ON data_contract_entity (entityId)";

  private static final String POSTGRES_INDEX_IS_VALID =
      """
      SELECT i.indisvalid FROM pg_index i
      JOIN pg_class c ON c.oid = i.indexrelid
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = current_schema() AND c.relname = 'idx_data_contract_entity_entity_id'
      """;
  private static final String POSTGRES_DROP_INVALID_INDEX =
      "DROP INDEX CONCURRENTLY IF EXISTS idx_data_contract_entity_entity_id";
  // An expression index, so the table is not rewritten. The expression matches the lookup's.
  // CONCURRENTLY takes no write lock; it needs autocommit, which the migration handle has.
  private static final String POSTGRES_ADD_INDEX =
      """
      CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_data_contract_entity_entity_id
        ON data_contract_entity ((json #>> '{entity,id}'))
      """;

  private DataContractEntityIdIndex() {}

  public static void addOnMySql(final Handle handle) {
    executeUnless(handle, MYSQL_COLUMN_EXISTS, MYSQL_ADD_COLUMN);
    executeUnless(handle, MYSQL_INDEX_EXISTS, MYSQL_ADD_INDEX);
  }

  public static void addOnPostgres(final Handle handle) {
    final Optional<Boolean> indexValidity =
        handle.createQuery(POSTGRES_INDEX_IS_VALID).mapTo(Boolean.class).findOne();
    final boolean isValid = indexValidity.orElse(false);
    if (indexValidity.isPresent() && !isValid) {
      handle.execute(POSTGRES_DROP_INVALID_INDEX);
    }
    if (!isValid) {
      handle.execute(POSTGRES_ADD_INDEX);
    }
  }

  private static void executeUnless(final Handle handle, final String exists, final String ddl) {
    final boolean alreadyDone = handle.createQuery(exists).mapTo(Integer.class).one() > 0;
    if (!alreadyDone) {
      handle.execute(ddl);
    }
  }
}
