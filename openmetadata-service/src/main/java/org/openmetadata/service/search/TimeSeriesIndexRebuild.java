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
package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityTimeSeriesInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO.TimeSeriesCursor;
import org.openmetadata.service.jdbi3.EntityTimeSeriesRepository;
import org.openmetadata.service.jdbi3.ListFilter;

/**
 * Rebuilds a time-series index from stored records when an upgrade changes its mapping. The
 * indexer resolves current parent fields from the database while the existing index serves reads.
 */
@Slf4j
public final class TimeSeriesIndexRebuild {
  /** Records read per page; each page is written as one bulk request. */
  public static final int BATCH_SIZE = 500;

  private TimeSeriesIndexRebuild() {}

  private record Written(long indexed, long leftOut) {}

  /**
   * Rebuilds the index unless it was last rebuilt with the mapping this server ships. A rebuild that
   * fails leaves the live index serving and is not recorded, so the next migrate runs it again.
   */
  public static void rebuildIfStale(
      final SearchRepository searchRepository,
      final CollectionDAO collectionDAO,
      final String entityType) {
    try {
      if (isStale(searchRepository, collectionDAO, entityType)) {
        rebuild(searchRepository, entityType);
      }
    } catch (IOException | RuntimeException e) {
      // Search being unreachable must not fail the database migration around this step.
      LOG.error(
          "Could not rebuild the {} index. The next migrate retries it. Search Indexing can also"
              + " rebuild it with Recreate Indexes on.",
          entityType,
          e);
    }
  }

  private static boolean isStale(
      final SearchRepository searchRepository,
      final CollectionDAO collectionDAO,
      final String entityType)
      throws IOException {
    return searchRepository.getIndexMapping(entityType) != null
        && !IndexMappingVersionTracker.create(collectionDAO).isCurrent(entityType);
  }

  /**
   * Fills a staged index with the current mapping and promotes it the way a recreate reindex does:
   * the live index keeps serving until the aliases swap to the staged one in a single step, and the
   * promotion records the mapping as current.
   */
  private static void rebuild(final SearchRepository searchRepository, final String entityType)
      throws IOException {
    if (!searchRepository.getSearchClient().isClientAvailable()) {
      throw new IOException("The search engine is not reachable");
    }
    final RecreateIndexHandler handler = searchRepository.createReindexHandler();
    final ReindexContext context = handler.reCreateIndexes(Set.of(entityType));
    final String stagedIndex =
        context
            .getStagedIndex(entityType)
            .orElseThrow(() -> new IOException("Could not stage the " + entityType + " index"));
    final Written written = fillOrDiscard(searchRepository, entityType, stagedIndex);
    final EntityReindexContext promotion =
        SearchRepository.entityReindexContext(context, entityType);
    if (!handler.finalizeReindex(promotion, true)) {
      throw new IOException("Could not promote the rebuilt " + entityType + " index");
    }
    LOG.info(
        "Rebuilt the {} index with {} records. Skipped {} unreadable or orphaned records.",
        entityType,
        written.indexed(),
        written.leftOut());
  }

  /**
   * A recreate reindex that fails promotes what it staged. A rebuild that fails deletes it instead,
   * so the live index keeps serving and nothing records the new mapping as current.
   */
  private static Written fillOrDiscard(
      final SearchRepository searchRepository, final String entityType, final String stagedIndex)
      throws IOException {
    final Written written;
    try {
      written = indexEveryRecord(searchRepository, entityType, stagedIndex);
      requireEveryDocumentLanded(searchRepository, stagedIndex, written.indexed());
    } catch (IOException | RuntimeException e) {
      discard(searchRepository, entityType, stagedIndex, e);
      throw e;
    }
    return written;
  }

  private static void discard(
      final SearchRepository searchRepository,
      final String entityType,
      final String stagedIndex,
      final Exception e) {
    try {
      searchRepository.getSearchClient().deleteIndex(stagedIndex);
    } catch (RuntimeException deleteFailure) {
      e.addSuppressed(deleteFailure);
    } finally {
      searchRepository.unregisterStagedIndex(entityType, stagedIndex);
    }
  }

  /**
   * A bulk write hands a document it could not index to the retry queue instead of failing, so the
   * staged index is counted before it replaces the live one. A count the engine cannot report is
   * not held against it, as a recreate reindex does not hold it against its staged index.
   */
  private static void requireEveryDocumentLanded(
      SearchRepository searchRepository, String stagedIndex, long written) throws IOException {
    long landed = searchRepository.getSearchClient().getIndexedDocumentCount(stagedIndex);
    if (landed >= 0 && landed < written) {
      throw new IOException(
          String.format("Only %d of %d records reached the rebuilt index", landed, written));
    }
  }

  private static Written indexEveryRecord(
      final SearchRepository searchRepository, final String entityType, final String index)
      throws IOException {
    final EntityTimeSeriesRepository<?> records = Entity.getEntityTimeSeriesRepository(entityType);
    long indexed = 0;
    long leftOut = 0;
    String cursor = null;
    do {
      final ResultList<? extends EntityTimeSeriesInterface> page = nextPage(records, cursor);
      final List<Map<String, String>> documents =
          documentsOf(searchRepository, entityType, page.getData());
      leftOut += page.getData().size() - documents.size() + listOrEmpty(page.getErrors()).size();
      if (!documents.isEmpty()) {
        searchRepository.getSearchClient().createEntities(index, documents);
        indexed += documents.size();
      }
      cursor = page.getPaging() == null ? null : page.getPaging().getAfter();
    } while (cursor != null);
    return new Written(indexed, leftOut);
  }

  private static ResultList<? extends EntityTimeSeriesInterface> nextPage(
      EntityTimeSeriesRepository<?> records, String cursor) {
    TimeSeriesCursor position = TimeSeriesCursor.parse(cursor);
    return records.listAfterKeyset(
        new ListFilter(Include.ALL),
        BATCH_SIZE,
        position.afterTs(),
        position.afterFQNHash(),
        0,
        true);
  }

  /**
   * A record whose required parent is gone is left out, as it is when it is first indexed. Other
   * indexing failures stop the rebuild, which then runs again at the next migrate.
   */
  private static List<Map<String, String>> documentsOf(
      final SearchRepository searchRepository,
      final String entityType,
      final List<? extends EntityTimeSeriesInterface> records) {
    final List<Map<String, String>> documents = new ArrayList<>();
    for (final EntityTimeSeriesInterface record : records) {
      try {
        final Map<String, Object> document =
            searchRepository
                .getSearchIndexFactory()
                .buildIndex(entityType, record)
                .buildSearchIndexDoc();
        documents.add(Map.of(record.getId().toString(), JsonUtils.pojoToJson(document)));
      } catch (EntityNotFoundException e) {
        LOG.debug("Left out {} record {}: {}", entityType, record.getId(), e.getMessage());
      }
    }
    return documents;
  }
}
