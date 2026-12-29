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

package org.openmetadata.service.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.lineage.LineageSceneMapper.SERVICE_ENTITY_TYPES;
import static org.openmetadata.service.lineage.LineageSceneMapper.rootParticipantSourceFields;
import static org.openmetadata.service.lineage.LineageSceneMapper.sourceFieldList;
import static org.openmetadata.service.lineage.LineageSceneQuery.assetFieldQuery;
import static org.openmetadata.service.lineage.LineageSceneQuery.assetTermsQuery;
import static org.openmetadata.service.lineage.LineageSceneQuery.containerQuery;
import static org.openmetadata.service.lineage.LineageSceneQuery.rootLineageParticipantQuery;
import static org.openmetadata.service.lineage.LineageSceneSearchResponse.parseSearchPage;
import static org.openmetadata.service.search.SearchClient.DATA_ASSET_SEARCH_ALIAS;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.core5.http.ContentTooLongException;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageSceneSearchResponse.SearchPage;
import org.openmetadata.service.search.SearchRepository;

@Slf4j
final class LineageSceneSearch {
  private final SearchRepository repository;
  private final LineageSceneRequest request;

  LineageSceneSearch(SearchRepository repository, LineageSceneRequest request) {
    this.repository = repository;
    this.request = request;
  }

  static final List<String> ROOT_ASSET_ENTITY_TYPES =
      List.of(
          Entity.TABLE,
          Entity.TOPIC,
          Entity.DASHBOARD,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.PIPELINE,
          Entity.STORED_PROCEDURE,
          Entity.MLMODEL,
          Entity.CONTAINER,
          Entity.SEARCH_INDEX,
          Entity.API_ENDPOINT,
          Entity.METRIC,
          Entity.DIRECTORY,
          Entity.FILE,
          Entity.SPREADSHEET,
          Entity.WORKSHEET);

  static final String SERVICE_FQN_KEYWORD_FIELD = "service.fullyQualifiedName.keyword";

  static final String DATABASE_FQN_KEYWORD_FIELD = "database.fullyQualifiedName.keyword";

  static final String DATABASE_SCHEMA_FQN_KEYWORD_FIELD =
      "databaseSchema.fullyQualifiedName.keyword";

  static final String DOMAINS_FQN_FIELD = "domains.fullyQualifiedName";

  private static final String DATA_PRODUCTS_FQN_FIELD = "dataProducts.fullyQualifiedName";

  static final String ENTITY_FQN_FIELD = "fullyQualifiedName";

  static final String UPSTREAM_LINEAGE_DOC_ID_FIELD = "upstreamLineage.docId";

  static final String UPSTREAM_LINEAGE_FROM_FQN_FIELD =
      "upstreamLineage.fromEntity.fullyQualifiedName.keyword";

  // Bounds for non-admin root participant paging; see
  // ADR:2026-12-28-non-admin-root-lineage-scene-pages-with-source-projection-and-size-budget.
  static final int MAX_ROOT_PARTICIPANTS = 10_000;

  static final long MAX_ROOT_RESPONSE_BYTES = 64L * 1024 * 1024;

  static final long ROOT_PARTICIPANT_RESPONSE_BUDGET_BYTES = 48L * 1024 * 1024;

  static final long ROOT_HYDRATION_MIN_BUDGET_BYTES =
      MAX_ROOT_RESPONSE_BYTES - ROOT_PARTICIPANT_RESPONSE_BUDGET_BYTES;

  static final int ROOT_PARTICIPANT_PAGE_SIZE = 500;

  static final int FIELD_ROOT_PARTICIPANT_PAGE_SIZE = 100;

  static final String ID_KEYWORD_SORT_FIELD = "id.keyword";

  static final String SORT_ORDER_ASC = "asc";

  private static final List<String> FEEDER_SOURCE_FIELDS =
      List.of("upstreamLineage.fromEntity.fullyQualifiedName");

  static String normalizedKey(String value) {
    return value == null ? "" : value.toLowerCase(Locale.ROOT);
  }

  boolean isDatabaseKeywordFieldMapped() throws IOException {
    return repository.isFieldMappedInIndex(Entity.TABLE, DATABASE_FQN_KEYWORD_FIELD);
  }

  static void logDatabaseReindexRequired() {
    LOG.warn(
        "Field {} is not mapped. Run Search Reindex to enable database-focused lineage scenes "
            + "and per-database lineage counts.",
        DATABASE_FQN_KEYWORD_FIELD);
  }

  static String focusedAssetFieldName(String entityType) {
    if (nullOrEmpty(entityType)) {
      return null;
    }
    if (SERVICE_ENTITY_TYPES.contains(entityType)) {
      return SERVICE_FQN_KEYWORD_FIELD;
    }
    return switch (entityType) {
      case Entity.DOMAIN -> DOMAINS_FQN_FIELD;
      case Entity.DATA_PRODUCT -> DATA_PRODUCTS_FQN_FIELD;
      case Entity.DATABASE -> DATABASE_FQN_KEYWORD_FIELD;
      case Entity.DATABASE_SCHEMA -> DATABASE_SCHEMA_FQN_KEYWORD_FIELD;
      default -> null;
    };
  }

  static String rootAssetFieldName(LineageLens lens) {
    return switch (lens) {
      case DOMAIN -> DOMAINS_FQN_FIELD;
      case DATA_PRODUCT -> DATA_PRODUCTS_FQN_FIELD;
      case SERVICE -> SERVICE_FQN_KEYWORD_FIELD;
    };
  }

  SearchRootAssetsResult searchRootAssets(
      String fieldName, String fieldValue, String index, int size) throws IOException {
    return search(
        index,
        size,
        sourceFieldList(request.band()),
        assetFieldQuery(fieldName, fieldValue, null, List.of(), request));
  }

  SearchRootAssetsResult searchFocusedAssets(
      String fieldName, String fieldValue, int size, String requiredExistsField)
      throws IOException {
    return search(
        DATA_ASSET_SEARCH_ALIAS,
        size,
        sourceFieldList(request.band()),
        assetFieldQuery(
            fieldName, fieldValue, requiredExistsField, ROOT_ASSET_ENTITY_TYPES, request));
  }

  SearchRootAssetsResult searchFeederDocuments(String focusFqn, int size) throws IOException {
    return search(
        DATA_ASSET_SEARCH_ALIAS,
        size,
        FEEDER_SOURCE_FIELDS,
        assetFieldQuery(
            UPSTREAM_LINEAGE_FROM_FQN_FIELD, focusFqn + ".*", null, List.of(), request));
  }

  SearchRootAssetsResult searchAssetsByTerms(
      String fieldName, List<String> fieldValues, String index, int size) throws IOException {
    return search(
        index,
        size,
        sourceFieldList(request.band()),
        assetTermsQuery(fieldName, fieldValues, request));
  }

  RootParticipantsResult searchRootLineageParticipants(int maxParticipants, long maxResponseBytes)
      throws IOException {
    requirePositiveBudget(maxParticipants, maxResponseBytes);
    RootParticipantQuery query =
        new RootParticipantQuery(
            repository.getIndexOrAliasName(DATA_ASSET_SEARCH_ALIAS),
            rootParticipantSourceFields(request.band()),
            rootLineageParticipantQuery(request));
    List<Map<String, Object>> assets = new ArrayList<>();
    PageAccumulator state = new PageAccumulator(initialRootParticipantPageSize());
    while (state.keepPaging) {
      int remaining = maxParticipants - assets.size();
      AdaptivePage fetched =
          fetchPageWithAdaptiveSize(
              query, state.searchAfter, state.pageSize, remaining, state.firstPage);
      state.consumePage(fetched, assets, maxParticipants, maxResponseBytes, request);
    }
    return new RootParticipantsResult(assets, state.totalHits, state.totalBytes, state.truncated);
  }

  BoundedAssetsResult searchAssetsByTermsBounded(
      String fieldName,
      List<String> fieldValues,
      String index,
      int batchSize,
      long maxResponseBytes)
      throws IOException {
    requirePositiveBudget(batchSize, maxResponseBytes);
    Deque<List<String>> queue = chunkedQueue(fieldValues, batchSize);
    List<Map<String, Object>> assets = new ArrayList<>();
    long bytesUsed = 0L;
    boolean truncated = false;
    String resolvedIndex = repository.getIndexOrAliasName(index);
    while (!queue.isEmpty() && !truncated) {
      List<String> batch = queue.removeFirst();
      SearchPage page = fetchTermsBatchOrSplit(resolvedIndex, fieldName, batch, queue);
      if (page != null) {
        assets.addAll(page.assets());
        bytesUsed += page.responseBytes();
        truncated = evaluateHydrationStop(page, bytesUsed, maxResponseBytes, queue);
      }
    }
    return new BoundedAssetsResult(assets, bytesUsed, truncated);
  }

  private SearchPage fetchTermsBatchOrSplit(
      String resolvedIndex, String fieldName, List<String> batch, Deque<List<String>> queue)
      throws IOException {
    SearchPage page = null;
    try {
      page =
          executePage(
              sceneAssetSearchRequest(
                      resolvedIndex,
                      request.includeDeleted(),
                      batch.size(),
                      sourceFieldList(request.band()),
                      assetTermsQuery(fieldName, batch, request))
                  .withTrackTotalHits(false)
                  .withIncludeHighlights(false));
    } catch (IOException | RuntimeException error) {
      if (isBufferLimitExceeded(error) && batch.size() > 1) {
        splitBatch(batch, queue);
      } else {
        throw error;
      }
    }
    return page;
  }

  private void splitBatch(List<String> batch, Deque<List<String>> queue) {
    int midpoint = batch.size() / 2;
    LOG.warn(
        "Root lineage hydration batch of size {} exceeded client buffer limit; splitting into {} +"
            + " {}",
        batch.size(),
        midpoint,
        batch.size() - midpoint);
    queue.addFirst(batch.subList(midpoint, batch.size()));
    queue.addFirst(batch.subList(0, midpoint));
  }

  private boolean evaluateHydrationStop(
      SearchPage page, long bytesUsed, long maxResponseBytes, Deque<List<String>> queue) {
    boolean stop = false;
    if (page.partialShardFailure()) {
      LOG.warn(
          "Root lineage hydration received partial or timed-out shard response for lens {} band {}",
          request.lens(),
          request.band());
      stop = true;
    } else if (bytesUsed >= maxResponseBytes && !queue.isEmpty()) {
      LOG.warn(
          "Root lineage hydration hit response byte budget ({} >= {} bytes) for lens {} band {};"
              + " {} batches remaining",
          bytesUsed,
          maxResponseBytes,
          request.lens(),
          request.band(),
          queue.size());
      stop = true;
    }
    return stop;
  }

  private AdaptivePage fetchPageWithAdaptiveSize(
      RootParticipantQuery query,
      List<Object> searchAfter,
      int initialPageSize,
      int remainingParticipants,
      boolean trackTotalHits)
      throws IOException {
    int effectivePageSize = initialPageSize;
    AdaptivePage fetched = null;
    while (fetched == null) {
      int requestedSize = Math.min(effectivePageSize, remainingParticipants);
      try {
        SearchPage page =
            executePage(
                rootParticipantPageRequest(query, searchAfter, requestedSize, trackTotalHits));
        fetched = new AdaptivePage(page, effectivePageSize, requestedSize);
      } catch (IOException | RuntimeException error) {
        if (isBufferLimitExceeded(error) && requestedSize > 1) {
          effectivePageSize = Math.max(1, requestedSize / 2);
          LOG.warn(
              "Root lineage participant page of size {} exceeded client buffer limit for lens {}"
                  + " band {}; retrying with page size {}",
              requestedSize,
              request.lens(),
              request.band(),
              effectivePageSize);
        } else {
          throw error;
        }
      }
    }
    return fetched;
  }

  private SearchRequest rootParticipantPageRequest(
      RootParticipantQuery query, List<Object> searchAfter, int size, boolean trackTotalHits) {
    return sceneAssetSearchRequest(
            query.index(),
            request.includeDeleted(),
            size,
            query.sourceIncludes(),
            query.queryFilter())
        .withSortFieldParam(ID_KEYWORD_SORT_FIELD)
        .withSortOrder(SORT_ORDER_ASC)
        .withTrackTotalHits(trackTotalHits)
        .withIncludeHighlights(false)
        .withSearchAfter(searchAfter);
  }

  private SearchPage executePage(SearchRequest searchRequest) throws IOException {
    try (Response response = repository.search(searchRequest, request.subjectContext())) {
      return parseSearchPage(response);
    }
  }

  private int initialRootParticipantPageSize() {
    return request.band() == LineageBand.FIELD
        ? FIELD_ROOT_PARTICIPANT_PAGE_SIZE
        : ROOT_PARTICIPANT_PAGE_SIZE;
  }

  private static void requirePositiveBudget(int maxParticipants, long maxResponseBytes) {
    if (maxParticipants <= 0 || maxResponseBytes <= 0) {
      throw new IllegalArgumentException(
          "Root lineage participant bounds must be positive: maxParticipants="
              + maxParticipants
              + ", maxResponseBytes="
              + maxResponseBytes);
    }
  }

  private static Deque<List<String>> chunkedQueue(List<String> values, int batchSize) {
    Deque<List<String>> queue = new ArrayDeque<>();
    int chunkSize = Math.max(1, batchSize);
    if (!nullOrEmpty(values)) {
      for (int offset = 0; offset < values.size(); offset += chunkSize) {
        queue.addLast(values.subList(offset, Math.min(offset + chunkSize, values.size())));
      }
    }
    return queue;
  }

  static boolean isBufferLimitExceeded(Throwable error) {
    boolean exceeded = false;
    for (Throwable cause = error; cause != null && !exceeded; cause = cause.getCause()) {
      exceeded = cause instanceof ContentTooLongException;
    }
    return exceeded;
  }

  SearchRootAssetsResult lookupContainers(
      String fieldName, String fieldValue, String index, int size) throws IOException {
    // Container documents provide labels for filtered descendant counts; asset predicates such
    // as a column tag must not be applied to the database/schema document itself.
    return search(
        index,
        size,
        sourceFieldList(LineageBand.ASSET),
        containerQuery(fieldName, fieldValue, request));
  }

  private SearchRootAssetsResult search(
      String index, int size, List<String> sourceIncludes, String queryFilter) throws IOException {
    try (Response response =
        repository.search(
            sceneAssetSearchRequest(
                repository.getIndexOrAliasName(index),
                request.includeDeleted(),
                size,
                sourceIncludes,
                queryFilter),
            request.subjectContext())) {
      return parseSearchAssets(response);
    }
  }

  static SearchRequest sceneAssetSearchRequest(
      String index,
      boolean includeDeleted,
      int size,
      List<String> sourceIncludes,
      String queryFilter) {
    return new SearchRequest()
        .withQuery("*")
        .withIndex(index)
        .withFrom(0)
        .withSize(size)
        .withQueryFilter(queryFilter)
        .withFetchSource(true)
        .withTrackTotalHits(true)
        .withDeleted(includeDeleted)
        .withIncludeSourceFields(sourceIncludes)
        .withIncludeAggregations(false);
  }

  private static SearchRootAssetsResult parseSearchAssets(Response response) {
    SearchPage page = parseSearchPage(response);
    return new SearchRootAssetsResult(page.assets(), page.total());
  }

  private static final class PageAccumulator {
    private int pageSize;
    private int totalHits;
    private boolean totalLowerBound;
    private long totalBytes;
    private List<Object> searchAfter;
    private boolean firstPage = true;
    private boolean truncated;
    private boolean keepPaging = true;

    private PageAccumulator(int initialPageSize) {
      this.pageSize = initialPageSize;
    }

    private void consumePage(
        AdaptivePage fetched,
        List<Map<String, Object>> assets,
        int maxParticipants,
        long maxResponseBytes,
        LineageSceneRequest request) {
      SearchPage page = fetched.page();
      pageSize = fetched.effectivePageSize();
      if (firstPage) {
        totalHits = page.total();
        totalLowerBound = page.totalLowerBound();
        firstPage = false;
      }
      assets.addAll(page.assets());
      totalBytes += page.responseBytes();
      updatePagingState(fetched, assets.size(), maxParticipants, maxResponseBytes, request);
    }

    private void updatePagingState(
        AdaptivePage fetched,
        int fetchedCount,
        int maxParticipants,
        long maxResponseBytes,
        LineageSceneRequest request) {
      SearchPage page = fetched.page();
      if (page.partialShardFailure()) {
        stopTruncated(
            "partial or timed-out shard response", request, fetchedCount, maxResponseBytes);
      } else if (page.hitCount() == 0 || page.hitCount() < fetched.requestedSize()) {
        keepPaging = false;
      } else {
        advanceOrStop(page, fetchedCount, maxParticipants, maxResponseBytes, request);
      }
    }

    private void advanceOrStop(
        SearchPage page,
        int fetchedCount,
        int maxParticipants,
        long maxResponseBytes,
        LineageSceneRequest request) {
      String budgetReason = budgetStopReason(fetchedCount, maxParticipants, maxResponseBytes);
      if (budgetReason != null) {
        stopAtBudget(budgetReason, request, fetchedCount);
      } else if (nullOrEmpty(page.lastSortValues()) || page.lastSortValues().equals(searchAfter)) {
        stopTruncated("missing or unchanged sort cursor", request, fetchedCount, maxResponseBytes);
      } else {
        searchAfter = page.lastSortValues();
      }
    }

    private String budgetStopReason(int fetchedCount, int maxParticipants, long maxResponseBytes) {
      String reason = null;
      if (fetchedCount >= maxParticipants) {
        reason = "participant cap (" + maxParticipants + ")";
      } else if (totalBytes >= maxResponseBytes) {
        reason = "response byte budget (" + maxResponseBytes + " bytes)";
      }
      return reason;
    }

    private void stopAtBudget(String reason, LineageSceneRequest request, int fetchedCount) {
      keepPaging = false;
      boolean hasMoreHits = totalLowerBound || totalHits > fetchedCount || totalHits <= 0;
      if (hasMoreHits) {
        truncated = true;
        LOG.warn(
            "Root lineage participant search stopped at {} for lens {} band {} (fetched={},"
                + " totalHits={}, bytesRead={})",
            reason,
            request.lens(),
            request.band(),
            fetchedCount,
            totalHits,
            totalBytes);
      }
    }

    private void stopTruncated(
        String reason, LineageSceneRequest request, int fetchedCount, long maxResponseBytes) {
      keepPaging = false;
      truncated = true;
      LOG.warn(
          "Root lineage participant search stopped due to {} for lens {} band {} (fetched={},"
              + " totalHits={}, bytesRead={}, budgetBytes={})",
          reason,
          request.lens(),
          request.band(),
          fetchedCount,
          totalHits,
          totalBytes,
          maxResponseBytes);
    }
  }

  private record RootParticipantQuery(
      String index, List<String> sourceIncludes, String queryFilter) {}

  private record AdaptivePage(SearchPage page, int effectivePageSize, int requestedSize) {}

  record RootParticipantsResult(
      List<Map<String, Object>> assets, int total, long responseBytes, boolean truncated) {}

  record BoundedAssetsResult(
      List<Map<String, Object>> assets, long responseBytes, boolean truncated) {}

  record SearchRootAssetsResult(List<Map<String, Object>> assets, int total) {}
}
