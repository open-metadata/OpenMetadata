/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.csv;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchRepository.DeferredSearchWrite;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/**
 * The search writes of one batch of a CSV import's table PATCHes. A PATCH rewrites its table's
 * search document and column documents with requests that refresh the index before they return,
 * which made those writes most of an import's time, and slower as the import went on. While a batch
 * is open, the search writes of its PATCHes are captured in the deferral scope a PATCH's own
 * transaction already uses. Closing the batch runs every captured write except the patched tables'
 * documents, which it returns for the import's bulk index request. Each write still happens after
 * the commit of the PATCH that made it.
 * See ADR:2026-12-03-csv-column-rows-patch-each-table-once-and-index-in-bulk.
 */
@Slf4j
final class TableSearchBatch {
  private static final String OPERATION = "csvImportTablePatch";

  private final boolean ownsScope;
  private final Map<String, Table> patchedTables = new HashMap<>();

  private TableSearchBatch(boolean ownsScope) {
    this.ownsScope = ownsScope;
  }

  /**
   * Opens a batch on this thread. Inside a deferral scope someone else opened, the batch captures
   * nothing of its own, and that scope's owner runs the writes one by one, as before.
   */
  static TableSearchBatch open() {
    return new TableSearchBatch(SearchRepository.beginSearchWriteDeferral());
  }

  /**
   * Runs {@code patch} of {@code table}. A PATCH that throws keeps none of the search writes it
   * made: they may describe a change its transaction rolled back. The table is queued for a
   * search retry instead, which rebuilds its documents from what was stored.
   */
  PatchResponse<Table> patch(Table table, Supplier<PatchResponse<Table>> patch) {
    int checkpoint = SearchRepository.searchWriteCheckpoint();
    PatchResponse<Table> response;
    try {
      response = patch.get();
    } catch (RuntimeException e) {
      discardSince(checkpoint, table, e);
      throw e;
    }
    patchedTables.put(table.getId().toString(), response.entity());
    return response;
  }

  /** Runs the captured writes, and returns the tables whose documents are to be indexed in bulk. */
  List<Table> close() {
    List<DeferredSearchWrite> writes =
        ownsScope ? SearchRepository.drainSearchWriteDeferred() : List.of();
    List<Table> toIndex = new ArrayList<>();
    for (DeferredSearchWrite write : writes) {
      Table table = rewrittenTable(write);
      if (table == null) {
        run(write);
      } else {
        toIndex.add(table);
      }
    }
    return toIndex;
  }

  private Table rewrittenTable(DeferredSearchWrite write) {
    boolean isTableDocument =
        SearchRepository.UPDATE_ENTITY_INDEX_OPERATION.equals(write.operation())
            && Entity.TABLE.equals(write.entityType());
    return isTableDocument ? patchedTables.get(write.entityId()) : null;
  }

  private static void discardSince(int checkpoint, Table table, RuntimeException failure) {
    boolean madeWrites = SearchRepository.searchWriteCheckpoint() > checkpoint;
    SearchRepository.rollbackSearchWriteToCheckpoint(checkpoint);
    if (madeWrites) {
      SearchIndexRetryQueue.enqueue(
          table.getId().toString(),
          table.getFullyQualifiedName(),
          Entity.TABLE,
          SearchIndexRetryQueue.failureReason(OPERATION, failure));
    }
  }

  private static void run(DeferredSearchWrite write) {
    try {
      write.run();
    } catch (RuntimeException e) {
      LOG.warn("Search write {} of a CSV import failed; enqueuing retry", write.operation(), e);
      SearchIndexRetryQueue.enqueue(
          write.entityId(),
          write.entityFqn(),
          Objects.toString(write.entityType(), ""),
          SearchIndexRetryQueue.failureReason(write.operation(), e));
    }
  }
}
