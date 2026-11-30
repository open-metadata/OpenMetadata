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
  static final int BATCH_SIZE = 500;

  private QueryCostIndexRebuild() {}

  /**
   * Rebuilds the index unless it was last rebuilt with the mapping this server ships. A rebuild that
   * fails before its index is promoted is not recorded, so the next migrate tries again.
   */
  public static void rebuildIfStale(
      SearchRepository searchRepository, CollectionDAO collectionDAO) {
    try {
      if (isStale(searchRepository, collectionDAO)) {
        LOG.info("Rebuilt the query cost index with {} cost records", rebuild(searchRepository));
      }
    } catch (IOException | RuntimeException e) {
      // Search being unreachable must not fail the database migration around this step.
      LOG.error(
          "Could not rebuild the query cost index; run Search Indexing for queryCostRecord with"
              + " Recreate Indexes on if the next migrate does not",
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
  static long rebuild(SearchRepository searchRepository) throws IOException {
    if (!searchRepository.getSearchClient().isClientAvailable()) {
      throw new IOException("The search engine is not reachable");
    }
    RecreateIndexHandler handler = searchRepository.createReindexHandler();
    ReindexContext context = handler.reCreateIndexes(Set.of(Entity.QUERY_COST_RECORD));
    String stagedIndex =
        context
            .getStagedIndex(Entity.QUERY_COST_RECORD)
            .orElseThrow(() -> new IOException("The query cost index could not be staged"));
    EntityReindexContext promotion =
        SearchRepository.entityReindexContext(context, Entity.QUERY_COST_RECORD);
    long indexed;
    try {
      indexed = indexEveryCostRecord(searchRepository, stagedIndex);
    } catch (IOException | RuntimeException e) {
      handler.finalizeReindex(promotion, false);
      throw e;
    }
    if (!handler.finalizeReindex(promotion, true)) {
      throw new IOException("The rebuilt query cost index could not be promoted");
    }
    return indexed;
  }

  private static long indexEveryCostRecord(SearchRepository searchRepository, String index)
      throws IOException {
    EntityTimeSeriesRepository<?> records =
        Entity.getEntityTimeSeriesRepository(Entity.QUERY_COST_RECORD);
    long indexed = 0;
    String cursor = null;
    do {
      TimeSeriesCursor position = TimeSeriesCursor.parse(cursor);
      ResultList<? extends EntityTimeSeriesInterface> page =
          records.listAfterKeyset(
              new ListFilter(Include.ALL),
              BATCH_SIZE,
              position.afterTs(),
              position.afterFQNHash(),
              0,
              true);
      List<Map<String, String>> documents = documentsOf(searchRepository, page.getData());
      if (!documents.isEmpty()) {
        searchRepository.getSearchClient().createEntities(index, documents);
        indexed += documents.size();
      }
      cursor = page.getPaging() == null ? null : page.getPaging().getAfter();
    } while (cursor != null);
    return indexed;
  }

  /**
   * The cost record of a deleted query is left out, as it is when it is written: there is no
   * query left to take its access fields from.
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
        LOG.debug("Skipped cost record {} of a deleted query", record.getId());
      }
    }
    return documents;
  }
}
