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

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchRepository.DeferredSearchWrite;

/**
 * Captures the per-entity search writes that single-entity writes (such as {@code UserCsv} and
 * {@code TestCaseCsv}) queue within one CSV batch, and folds those of one entity into the single
 * write the import queues when it flushes.
 */
@Slf4j
public final class CsvSearchBatch {
  private static final String OPERATION = "csvImportEntityWrite";

  private final boolean ownsScope;
  private final String entityType;
  private final Map<String, ImportedEntity> writtenEntities = new LinkedHashMap<>();

  private CsvSearchBatch(final boolean ownsScope, final String entityType) {
    this.ownsScope = ownsScope;
    this.entityType = entityType;
  }

  /** Opens a search deferral batch for {@code entityType} on the current thread. */
  public static CsvSearchBatch open(final String entityType) {
    return new CsvSearchBatch(SearchRepository.beginSearchWriteDeferral(), entityType);
  }

  /**
   * Executes {@code write} for {@code entity}, rolling back any captured search writes on failure
   * and recording the persisted entity for bulk indexing on success.
   */
  public <R> R execute(
      final EntityInterface<?> entity,
      final Supplier<R> write,
      final Function<R, EntityInterface<?>> resultEntityExtractor) {
    final int checkpoint = SearchRepository.searchWriteCheckpoint();
    final R result;
    try {
      result = write.get();
    } catch (RuntimeException e) {
      discardSince(checkpoint, entity, e);
      throw e;
    }
    final EntityInterface<?> persisted = resultEntityExtractor.apply(result);
    if (persisted != null && persisted.getId() != null) {
      writtenEntities.put(persisted.getId().toString(), ImportedEntity.readNow(persisted));
    }
    return result;
  }

  /**
   * Drains captured writes: hands every other write to its lane and returns the persisted entities
   * whose own documents the import still has to queue.
   */
  public List<ImportedEntity> close() {
    final List<DeferredSearchWrite> writes =
        ownsScope ? SearchRepository.drainSearchWriteDeferred() : List.of();
    final Set<ImportedEntity> toIndex = new LinkedHashSet<>();
    for (DeferredSearchWrite write : writes) {
      final ImportedEntity entity = rewrittenEntity(write);
      if (entity == null) {
        run(write);
      } else {
        toIndex.add(entity);
      }
    }
    return List.copyOf(toIndex);
  }

  private ImportedEntity rewrittenEntity(final DeferredSearchWrite write) {
    final boolean isEntityDocument =
        SearchRepository.UPDATE_ENTITY_INDEX_OPERATION.equals(write.operation())
            && entityType.equals(write.entityType());
    return isEntityDocument ? writtenEntities.get(write.entityId()) : null;
  }

  private void discardSince(
      final int checkpoint, final EntityInterface<?> entity, final RuntimeException failure) {
    final boolean madeWrites = SearchRepository.searchWriteCheckpoint() > checkpoint;
    SearchRepository.rollbackSearchWriteToCheckpoint(checkpoint);
    if (madeWrites && entity != null && entity.getId() != null) {
      SearchIndexRetryQueue.enqueue(
          entity.getId().toString(),
          entity.getFullyQualifiedName(),
          entityType,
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
