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
 * Captures synchronous per-table search writes produced by {@code TableRepository.patch} during one
 * CSV batch and replaces them with a single bulk search index update ({@code refresh=false}).
 *
 * <p>A single table PATCH normally executes three synchronous {@code refresh=true} search calls
 * (table doc update + column delete-by-query + column bulk upsert). Deferring table document
 * rewrites inside the existing {@link SearchRepository} deferral scope and flushing them via {@code
 * updateEntitiesBulk} eliminates per-table Lucene refreshes while running any non-table side
 * effects post-commit as usual.
 */
@Slf4j
final class TableSearchBatch {
  private static final String OPERATION = "csvImportTablePatch";

  private final boolean ownsScope;
  private final Map<String, Table> patchedTables = new HashMap<>();

  private TableSearchBatch(final boolean ownsScope) {
    this.ownsScope = ownsScope;
  }

  /**
   * Opens a batch on the current thread. If an outer deferral scope is already active, captures
   * nothing of its own so the outer owner drains writes cleanly.
   */
  static TableSearchBatch open() {
    return new TableSearchBatch(SearchRepository.beginSearchWriteDeferral());
  }

  /**
   * Executes {@code patch} for {@code table}. If the PATCH throws, discards any search writes it
   * captured and enqueues a search retry if any had already been recorded.
   */
  PatchResponse<Table> patch(final Table table, final Supplier<PatchResponse<Table>> patch) {
    final int checkpoint = SearchRepository.searchWriteCheckpoint();
    final PatchResponse<Table> response;
    try {
      response = patch.get();
    } catch (RuntimeException e) {
      discardSince(checkpoint, table, e);
      throw e;
    }
    if (response != null && response.entity() != null && table.getId() != null) {
      patchedTables.put(table.getId().toString(), response.entity());
    }
    return response;
  }

  /**
   * Drains captured writes: executes non-table writes inline and returns the patched tables whose
   * search documents (and column documents) should be indexed together in bulk.
   */
  List<Table> close() {
    final List<DeferredSearchWrite> writes =
        ownsScope ? SearchRepository.drainSearchWriteDeferred() : List.of();
    final List<Table> toIndex = new ArrayList<>();
    for (DeferredSearchWrite write : writes) {
      final Table table = rewrittenTable(write);
      if (table == null) {
        run(write);
      } else {
        toIndex.add(table);
      }
    }
    return toIndex;
  }

  private Table rewrittenTable(final DeferredSearchWrite write) {
    final boolean isTableDocument =
        SearchRepository.UPDATE_ENTITY_INDEX_OPERATION.equals(write.operation())
            && Entity.TABLE.equals(write.entityType());
    return isTableDocument ? patchedTables.get(write.entityId()) : null;
  }

  private static void discardSince(
      final int checkpoint, final Table table, final RuntimeException failure) {
    final boolean madeWrites = SearchRepository.searchWriteCheckpoint() > checkpoint;
    SearchRepository.rollbackSearchWriteToCheckpoint(checkpoint);
    if (madeWrites && table.getId() != null) {
      SearchIndexRetryQueue.enqueue(
          table.getId().toString(),
          table.getFullyQualifiedName(),
          Entity.TABLE,
          SearchIndexRetryQueue.failureReason(OPERATION, failure));
    }
  }

  private static void run(final DeferredSearchWrite write) {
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
