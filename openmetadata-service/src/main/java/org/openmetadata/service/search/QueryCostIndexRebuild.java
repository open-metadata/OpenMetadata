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
 * Rebuilds the query cost index from the database after an upgrade. Its documents copy their
 * query's access fields, and an index built before that either holds documents without them or
 * maps them with types the search access filters do not match, which an in-place mapping update
 * cannot change (ADR:2026-11-19-query-cost-documents-inherit-query-access-fields).
 */
@Slf4j
public final class QueryCostIndexRebuild {
  /** Cost records read per page; each page is written as one bulk request. */
  public static final int BATCH_SIZE = 500;

  private QueryCostIndexRebuild() {}

  private record Written(long indexed, long leftOut) {}

  /**
   * Rebuilds the index unless it was last rebuilt with the mapping this server ships. A rebuild that
   * fails leaves the live index serving and is not recorded, so the next migrate runs it again.
   */
  public static void rebuildIfStale(
      SearchRepository searchRepository, CollectionDAO collectionDAO) {
    try {
      if (isStale(searchRepository, collectionDAO)) {
        rebuild(searchRepository);
      }
    } catch (IOException | RuntimeException e) {
      // Search being unreachable must not fail the database migration around this step.
      LOG.error(
          "Could not rebuild the query cost index; the next migrate runs it again, or run Search"
              + " Indexing for queryCostRecord with Recreate Indexes on",
          e);
    }
  }

  private static boolean isStale(SearchRepository searchRepository, CollectionDAO collectionDAO)
      throws IOException {
    return searchRepository.getIndexMapping(Entity.QUERY_COST_RECORD) != null
        && !IndexMappingVersionTracker.create(collectionDAO).isCurrent(Entity.QUERY_COST_RECORD);
  }

  /**
   * Fills a staged index with the current mapping and promotes it the way a recreate reindex does:
   * the live index keeps serving until the aliases swap to the staged one in a single step, and the
   * promotion records the mapping as current.
   */
  static void rebuild(SearchRepository searchRepository) throws IOException {
    if (!searchRepository.getSearchClient().isClientAvailable()) {
      throw new IOException("The search engine is not reachable");
    }
    RecreateIndexHandler handler = searchRepository.createReindexHandler();
    ReindexContext context = handler.reCreateIndexes(Set.of(Entity.QUERY_COST_RECORD));
    String stagedIndex =
        context
            .getStagedIndex(Entity.QUERY_COST_RECORD)
            .orElseThrow(() -> new IOException("The query cost index could not be staged"));
    Written written = fillOrDiscard(searchRepository, stagedIndex);
    EntityReindexContext promotion =
        SearchRepository.entityReindexContext(context, Entity.QUERY_COST_RECORD);
    if (!handler.finalizeReindex(promotion, true)) {
      throw new IOException("The rebuilt query cost index could not be promoted");
    }
    LOG.info(
        "Rebuilt the query cost index with {} cost records; left out {} without a query",
        written.indexed(),
        written.leftOut());
  }

  /**
   * A recreate reindex that fails promotes what it staged. A rebuild that fails deletes it instead,
   * so the live index keeps serving and nothing records the new mapping as current.
   */
  private static Written fillOrDiscard(SearchRepository searchRepository, String stagedIndex)
      throws IOException {
    Written written;
    try {
      written = indexEveryCostRecord(searchRepository, stagedIndex);
      requireEveryDocumentLanded(searchRepository, stagedIndex, written.indexed());
    } catch (IOException | RuntimeException e) {
      discard(searchRepository, stagedIndex, e);
      throw e;
    }
    return written;
  }

  private static void discard(SearchRepository searchRepository, String stagedIndex, Exception e) {
    try {
      searchRepository.getSearchClient().deleteIndex(stagedIndex);
    } catch (RuntimeException deleteFailure) {
      e.addSuppressed(deleteFailure);
    } finally {
      searchRepository.unregisterStagedIndex(Entity.QUERY_COST_RECORD, stagedIndex);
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
          String.format("Only %d of %d cost records reached the rebuilt index", landed, written));
    }
  }

  private static Written indexEveryCostRecord(SearchRepository searchRepository, String index)
      throws IOException {
    EntityTimeSeriesRepository<?> records =
        Entity.getEntityTimeSeriesRepository(Entity.QUERY_COST_RECORD);
    long indexed = 0;
    long leftOut = 0;
    String cursor = null;
    do {
      ResultList<? extends EntityTimeSeriesInterface> page = nextPage(records, cursor);
      List<Map<String, String>> documents = documentsOf(searchRepository, page.getData());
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
   * A cost record whose query no longer exists, or that never had one, is left out, as it is when it
   * is written: there is no query to take its access fields from. Any other failure stops the
   * rebuild, which then runs again at the next migrate.
   */
  private static List<Map<String, String>> documentsOf(
      SearchRepository searchRepository, List<? extends EntityTimeSeriesInterface> records) {
    List<Map<String, String>> documents = new ArrayList<>();
    for (EntityTimeSeriesInterface record : records) {
      try {
        Map<String, Object> document =
            searchRepository
                .getSearchIndexFactory()
                .buildIndex(Entity.QUERY_COST_RECORD, record)
                .buildSearchIndexDoc();
        documents.add(Map.of(record.getId().toString(), JsonUtils.pojoToJson(document)));
      } catch (EntityNotFoundException e) {
        LOG.debug("Left out cost record {}: {}", record.getId(), e.getMessage());
      }
    }
    return documents;
  }
}
