package org.openmetadata.service.search.elasticsearch;

import static jakarta.ws.rs.core.Response.Status.OK;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.GLOSSARY_TERM;
import static org.openmetadata.service.Entity.TABLE;
import static org.openmetadata.service.search.EntityBuilderConstant.MAX_RESULT_HITS;
import static org.openmetadata.service.search.SearchClient.DATA_ASSET_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.ENTITY_RELATIONSHIP_DIRECTION_ENTITY;
import static org.openmetadata.service.search.SearchClient.ENTITY_RELATIONSHIP_DIRECTION_RELATED_ENTITY;
import static org.openmetadata.service.search.SearchClient.FIELDS_TO_REMOVE_ENTITY_RELATIONSHIP;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchUtils.shouldApplyRbacConditions;
import static org.openmetadata.service.util.FullyQualifiedName.getParentFQN;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import es.co.elastic.clients.elasticsearch._types.ErrorCause;
import es.co.elastic.clients.elasticsearch._types.FieldValue;
import es.co.elastic.clients.elasticsearch._types.SortMode;
import es.co.elastic.clients.elasticsearch._types.SortOrder;
import es.co.elastic.clients.elasticsearch._types.aggregations.Aggregate;
import es.co.elastic.clients.elasticsearch._types.aggregations.Aggregation;
import es.co.elastic.clients.elasticsearch._types.aggregations.CompositeAggregate;
import es.co.elastic.clients.elasticsearch._types.aggregations.CompositeAggregationSource;
import es.co.elastic.clients.elasticsearch._types.aggregations.StringTermsBucket;
import es.co.elastic.clients.elasticsearch._types.mapping.Property;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Operator;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch._types.query_dsl.TextQueryType;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.Hit;
import es.co.elastic.clients.elasticsearch.indices.GetMappingResponse;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.JsonpDeserializer;
import es.co.elastic.clients.json.JsonpMapper;
import es.co.elastic.clients.util.NamedValue;
import io.micrometer.core.instrument.Timer;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.json.spi.JsonProvider;
import jakarta.json.stream.JsonGenerator;
import jakarta.json.stream.JsonParser;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.search.AssetTypeConfiguration;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.data.EntityHierarchy;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.QueryFilterShape;
import org.openmetadata.service.search.SearchEngineErrors;
import org.openmetadata.service.search.SearchEntityTypeCounts;
import org.openmetadata.service.search.SearchManagementClient;
import org.openmetadata.service.search.SearchRankingHelper;
import org.openmetadata.service.search.SearchResultListMapper;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.SearchSourceBuilderFactory;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.lineage.LineageDomainFilter;
import org.openmetadata.service.search.lineage.SearchLineagePermissionFilter;
import org.openmetadata.service.search.nlq.NLQService;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.AuditReportSearchVisibility;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * ElasticSearch implementation of search management operations.
 * This class handles all search-related operations for ElasticSearch using the new Java API client.
 */
@Slf4j
public class ElasticSearchSearchManager implements SearchManagementClient {
  private static final String EMPTY_JSON_OBJECT = "{}";

  private final ElasticsearchClient client;
  private final boolean isClientAvailable;
  private final String clusterAlias;
  private final RBACConditionEvaluator rbacConditionEvaluator;
  private final ContextMemorySearchVisibility contextMemoryVisibility =
      new ContextMemorySearchVisibility(new ElasticQueryBuilderFactory());
  private final AuditReportSearchVisibility auditReportVisibility =
      new AuditReportSearchVisibility(new ElasticQueryBuilderFactory());
  private final NLQService nlqService;
  private static final String SORT_FIELD_SCORE = "_score";
  private static final String SORT_TYPE_KEYWORD = "keyword";
  private static final String SORT_FIELD_NAME_KEYWORD = "name.keyword";
  private static final String SORT_FIELD_ID_KEYWORD = "id.keyword";
  private static final int EXPORT_SEARCH_MAX_ATTEMPTS = 3;
  private static final long EXPORT_SEARCH_RETRY_DELAY_MILLIS = 100L;
  private static final Set<String> FIELDS_TO_REMOVE =
      Set.of(
          "suggest",
          "service_suggest",
          "column_suggest",
          "schema_suggest",
          "database_suggest",
          "lifeCycle",
          "fqnParts",
          "chart_suggest",
          "field_suggest");

  public ElasticSearchSearchManager(
      ElasticsearchClient client,
      RBACConditionEvaluator rbacConditionEvaluator,
      String clusterAlias,
      NLQService nlqService) {
    this.client = client;
    this.isClientAvailable = client != null;
    this.rbacConditionEvaluator = rbacConditionEvaluator;
    this.clusterAlias = clusterAlias;
    this.nlqService = nlqService;
  }

  @Override
  public Response search(
      org.openmetadata.schema.search.SearchRequest request, SubjectContext subjectContext)
      throws IOException {
    SearchSettings searchSettings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    return doSearch(request, subjectContext, searchSettings, clusterAlias);
  }

  @Override
  public Response previewSearch(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      SearchSettings searchSettings)
      throws IOException {
    return doSearch(request, subjectContext, searchSettings, clusterAlias);
  }

  @Override
  public Response searchBySourceUrl(String sourceUrl, SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    Query sourceUrlQuery =
        Query.of(q -> q.bool(b -> b.must(m -> m.term(t -> t.field("sourceUrl").value(sourceUrl)))));
    SearchRequest searchRequest =
        SearchRequest.of(
            s ->
                s.index(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS))
                    .query(
                        restrictToOrgWideMemories(
                            ElasticRbacQueries.withAccessPolicies(
                                sourceUrlQuery, subjectContext, rbacConditionEvaluator),
                            subjectContext)));

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> response;
    try {
      response = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
    String responseJson = serializeSearchResponse(response);
    return Response.status(OK).entity(responseJson).build();
  }

  @Override
  public Response searchByField(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }
    Query query =
        Query.of(
            q ->
                q.bool(
                    b ->
                        b.must(m -> m.wildcard(w -> w.field(fieldName).value(fieldValue)))
                            .filter(f -> f.term(t -> t.field("deleted").value(deleted)))));
    SearchRequest.Builder request =
        new SearchRequest.Builder()
            .index(Entity.getSearchRepository().getIndexOrAliasName(index))
            .from(from)
            .size(size)
            .query(
                restrictToOrgWideMemories(
                    ElasticRbacQueries.withAccessPolicies(
                        query, subjectContext, rbacConditionEvaluator),
                    subjectContext));
    List<String> sourceExcludes = PrivateSearchFields.sourceExcludes(subjectContext, index, null);
    if (!sourceExcludes.isEmpty()) {
      request.source(source -> source.filter(filter -> filter.excludes(sourceExcludes)));
    }
    return executeSearchRequest(request.build());
  }

  @Override
  public Response searchByFieldWithOptions(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      String requiredExistsField,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    SubjectContext subject = scope.subjectOrNull();
    PrivateSearchFields.refuseFieldReference(subject, index, fieldName);
    if (!nullOrEmpty(requiredExistsField)) {
      PrivateSearchFields.refuseFieldReference(subject, index, requiredExistsField);
    }
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    List<Query> mustQueries = new ArrayList<>();
    mustQueries.add(
        Query.of(q -> q.wildcard(w -> w.field(fieldName).value(fieldValue).caseInsensitive(true))));
    if (!nullOrEmpty(requiredExistsField)) {
      mustQueries.add(Query.of(q -> q.exists(e -> e.field(requiredExistsField))));
    }
    Query query =
        Query.of(
            q ->
                q.bool(
                    b ->
                        b.must(mustQueries)
                            .filter(f -> f.term(t -> t.field("deleted").value(deleted)))));

    return executeSceneSearch(query, index, from, size, sourceIncludes, trackTotalHits, scope);
  }

  @Override
  public Response searchByTerms(
      String fieldName,
      List<String> fieldValues,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    PrivateSearchFields.refuseFieldReference(scope.subjectOrNull(), index, fieldName);
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    List<FieldValue> values = fieldValues.stream().map(FieldValue::of).toList();
    Query query =
        Query.of(
            q ->
                q.bool(
                    b ->
                        b.must(
                                m ->
                                    m.terms(
                                        t ->
                                            t.field(fieldName).terms(terms -> terms.value(values))))
                            .filter(f -> f.term(t -> t.field("deleted").value(deleted)))));

    return executeSceneSearch(query, index, from, size, sourceIncludes, trackTotalHits, scope);
  }

  private Response executeSceneSearch(
      Query query,
      String index,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    SubjectContext subject = scope.subjectOrNull();
    Query effectiveQuery =
        subject == null
            ? restrictToOrgWideMemories(query)
            : restrictToOrgWideMemories(
                ElasticRbacQueries.withAccessPolicies(query, scope, rbacConditionEvaluator),
                subject);
    ElasticSearchRequestBuilder requestBuilder =
        new ElasticSearchRequestBuilder()
            .query(effectiveQuery)
            .from(from)
            .size(size)
            .sort(SORT_FIELD_NAME_KEYWORD, SortOrder.Asc, SORT_TYPE_KEYWORD)
            .trackTotalHits(trackTotalHits);
    if (subject != null) {
      requestBuilder.auditReportVisibilityResolved();
    }
    List<String> sourceExcludes =
        subject == null ? List.of() : PrivateSearchFields.sourceExcludes(subject, index, null);
    if (!nullOrEmpty(sourceIncludes) || !sourceExcludes.isEmpty()) {
      requestBuilder.fetchSource(
          nullOrEmpty(sourceIncludes) ? new String[0] : sourceIncludes.toArray(String[]::new),
          sourceExcludes.toArray(String[]::new));
    }
    SearchRequest searchRequest =
        requestBuilder.build(Entity.getSearchRepository().getIndexOrAliasName(index));
    return executeSearchRequest(searchRequest);
  }

  private Response executeSearchRequest(SearchRequest searchRequest) throws IOException {
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> response;
    try {
      response = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
    String responseJson = serializeSearchResponse(response);
    return Response.status(OK).entity(responseJson).build();
  }

  @Override
  public boolean isFieldMappedInIndex(String index, String fieldPath) throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }
    GetMappingResponse response =
        client
            .indices()
            .getMapping(
                request -> request.index(Entity.getSearchRepository().getIndexOrAliasName(index)));
    String[] path = fieldPath.split("\\.");
    return response.mappings().values().stream()
        .anyMatch(mapping -> hasMappedField(mapping.mappings().properties(), path, 0));
  }

  private static boolean hasMappedField(
      Map<String, Property> properties, String[] path, int index) {
    if (properties == null || index >= path.length) {
      return false;
    }
    Property property = properties.get(path[index]);
    if (property == null) {
      return false;
    }
    if (index == path.length - 1) {
      return true;
    }
    Map<String, Property> children = null;
    if (property.isObject()) {
      children = property.object().properties();
    } else if (property.isNested()) {
      children = property.nested().properties();
    } else if (property.isText()) {
      children = property.text().fields();
    }
    return hasMappedField(children, path, index + 1);
  }

  @Override
  public SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    ElasticSearchRequestBuilder requestBuilder = new ElasticSearchRequestBuilder();

    // Handle query building
    if (!nullOrEmpty(q)) {
      ElasticSearchSourceBuilderFactory searchBuilderFactory = getSearchBuilderFactory();
      // freeText: the */search/list endpoints document `q` as a term to match, unlike
      // /v1/search/query whose `q` is a Lucene expression. Only the data quality branches
      // read the flag today, so this does not change any other index's behaviour.
      requestBuilder =
          searchBuilderFactory.getSearchSourceBuilderV2(index, q, offset, limit, false, true, true);
    }

    // Handle queryString parameter (raw ES query DSL)
    if (!nullOrEmpty(queryString)) {
      try {
        String queryToProcess = EsUtils.parseJsonQuery(queryString);
        Query query = Query.of(qb -> qb.withJson(new StringReader(queryToProcess)));
        requestBuilder.query(query);
      } catch (Exception e) {
        LOG.warn("Error parsing queryString parameter, ignoring: {}", e.getMessage());
      }
    }

    // Apply filter
    if (!nullOrEmpty(filter) && !filter.equals("{}")) {
      applySearchFilter(filter, requestBuilder);
    }

    return doListWithOffset(limit, offset, index, searchSortFilter, requestBuilder);
  }

  @Override
  public SearchResultListMapper listWithOffset(
      String filter,
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SubjectContext subjectContext,
      List<ContextMemoryStatus> statuses)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    ElasticSearchRequestBuilder requestBuilder = new ElasticSearchRequestBuilder();

    if (!nullOrEmpty(q)) {
      ElasticSearchSourceBuilderFactory searchBuilderFactory = getSearchBuilderFactory();
      // freeText: the */search/list endpoints document `q` as a term to match, unlike
      // /v1/search/query whose `q` is a Lucene expression. Only the data quality branches
      // read the flag today, so this does not change any other index's behaviour.
      requestBuilder =
          searchBuilderFactory.getSearchSourceBuilderV2(index, q, offset, limit, false, true, true);
    }

    if (!nullOrEmpty(queryString)) {
      try {
        String queryToProcess = EsUtils.parseJsonQuery(queryString);
        Query query = Query.of(qb -> qb.withJson(new StringReader(queryToProcess)));
        requestBuilder.query(query);
      } catch (Exception e) {
        LOG.warn("Error parsing queryString parameter, ignoring: {}", e.getMessage());
      }
    }

    if (!nullOrEmpty(filter) && !filter.equals("{}")) {
      applySearchFilter(filter, requestBuilder);
    }

    if (subjectContext != null) {
      requestBuilder.mergeSourceExcludes(
          PrivateSearchFields.sourceExcludes(subjectContext, index, null));
    }

    applyRbacCondition(
        subjectContext,
        requestBuilder,
        statuses,
        ContextMemoryAnchorPins.ofQueryFilters(filter),
        ContextMemorySearchVisibility.isMemoryListingIndex(index)
            ? matchingListingAnchors(index, requestBuilder, subjectContext, statuses)
            : null);

    return doListWithOffset(limit, offset, index, searchSortFilter, requestBuilder);
  }

  @NotNull
  private SearchResultListMapper doListWithOffset(
      int limit,
      int offset,
      String index,
      SearchSortFilter searchSortFilter,
      ElasticSearchRequestBuilder requestBuilder)
      throws IOException {
    requestBuilder.timeout("30s");
    requestBuilder.from(offset);
    requestBuilder.size(limit);

    if (Boolean.TRUE.equals(searchSortFilter.isSorted())) {
      String sortTypeCapitalized =
          searchSortFilter.getSortType().substring(0, 1).toUpperCase()
              + searchSortFilter.getSortType().substring(1).toLowerCase();
      SortOrder sortOrder = SortOrder.valueOf(sortTypeCapitalized);

      if (Boolean.TRUE.equals(searchSortFilter.isNested())) {
        String sortModeCapitalized =
            searchSortFilter.getSortNestedMode().substring(0, 1).toUpperCase()
                + searchSortFilter.getSortNestedMode().substring(1).toLowerCase();
        SortMode sortMode = SortMode.valueOf(sortModeCapitalized);
        requestBuilder.sortWithNested(
            searchSortFilter.getSortField(),
            sortOrder,
            "long",
            searchSortFilter.getSortNestedPath(),
            sortMode);
      } else {
        requestBuilder.sort(searchSortFilter.getSortField(), sortOrder, "long");
      }
      if (searchSortFilter.getThenSortField() != null) {
        requestBuilder.sort(searchSortFilter.getThenSortField(), sortOrder, "long");
      }
    }

    try {
      SearchRequest searchRequest = requestBuilder.build(index);
      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> response;
      try {
        response = client.search(searchRequest, JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      List<Map<String, Object>> results = new ArrayList<>();
      if (response.hits().hits() != null) {
        response
            .hits()
            .hits()
            .forEach(
                hit -> {
                  if (hit.source() != null) {
                    Map<String, Object> map = EsUtils.jsonDataToMap(hit.source());
                    results.add(map);
                  }
                });
      }

      long totalHits = 0;
      if (response.hits().total() != null) {
        totalHits = response.hits().total().value();
      }

      return new SearchResultListMapper(results, totalHits);
    } catch (ElasticsearchException e) {
      if (e.status() == 404) {
        throw SearchEngineErrors.indexNotFound(index);
      } else {
        throw buildSearchException(e);
      }
    }
  }

  /**
   * Applies the caller's {@code queryFilter} on top of whatever query the builder already carries.
   * Extracted so the NLQ path applies the same filter as the keyword path — it previously ran the
   * LLM-transformed query with the caller's filter silently dropped.
   */
  private void applyQueryFilter(
      ElasticSearchRequestBuilder requestBuilder,
      org.openmetadata.schema.search.SearchRequest request) {
    String queryFilter = request.getQueryFilter();
    if (nullOrEmpty(queryFilter) || EMPTY_JSON_OBJECT.equals(queryFilter)) {
      return;
    }
    Query filterQuery = fromJson(QueryFilterShape.requireQueryDsl(queryFilter));
    Query existingQuery = requestBuilder.query();
    requestBuilder.query(
        existingQuery == null ? filterQuery : filteredBy(existingQuery, filterQuery));
  }

  private static Query fromJson(String queryDsl) {
    return Query.of(q -> q.withJson(new StringReader(queryDsl)));
  }

  private static Query filteredBy(Query existingQuery, Query filterQuery) {
    return Query.of(q -> q.bool(b -> b.must(existingQuery).filter(filterQuery)));
  }

  /**
   * Applies the {@code deleted} constraint, tolerating documents that carry no {@code deleted} field
   * at all on the multi-entity aliases. Extracted for reuse by the NLQ path, which previously ignored
   * the flag entirely and so could return soft-deleted assets.
   */
  private void applyDeletedFilter(
      ElasticSearchRequestBuilder requestBuilder,
      org.openmetadata.schema.search.SearchRequest request,
      String indexName) {
    if (!nullOrEmpty(request.getDeleted())) {
      Query existingQuery = requestBuilder.query();
      Query deletedQuery;

      if (indexName.equals(GLOBAL_SEARCH_ALIAS) || indexName.equals(DATA_ASSET_SEARCH_ALIAS)) {
        deletedQuery =
            Query.of(
                q ->
                    q.bool(
                        b ->
                            b.should(
                                    s ->
                                        s.bool(
                                            bb ->
                                                bb.must(existingQuery)
                                                    .must(m -> m.exists(e -> e.field("deleted")))
                                                    .must(
                                                        m ->
                                                            m.term(
                                                                t ->
                                                                    t.field("deleted")
                                                                        .value(
                                                                            FieldValue.of(
                                                                                request
                                                                                    .getDeleted()))))))
                                .should(
                                    s ->
                                        s.bool(
                                            bb ->
                                                bb.must(existingQuery)
                                                    .mustNot(
                                                        mn ->
                                                            mn.exists(e -> e.field("deleted")))))));
      } else {
        deletedQuery =
            Query.of(
                q ->
                    q.bool(
                        b ->
                            b.must(existingQuery)
                                .must(
                                    m ->
                                        m.term(
                                            t ->
                                                t.field("deleted")
                                                    .value(FieldValue.of(request.getDeleted()))))));
      }
      requestBuilder.query(deletedQuery);
    }
  }

  /**
   * Builds the request for an NLQ search whose query the provider already transformed.
   *
   * <p>The happy path used to apply only context-memory visibility, while {@code
   * fallbackToBasicSearch} applied RBAC as well — so the same user got different results depending on
   * whether the NLQ provider answered or failed. RBAC, the caller's {@code queryFilter} (which is
   * where the Collate AI-dashboard visibility injection rides) and the {@code deleted} flag are all
   * applied here, so both paths are constrained identically.
   */
  ElasticSearchRequestBuilder buildNlqRequestBuilder(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      String transformedQuery)
      throws IOException {
    ElasticSearchRequestBuilder requestBuilder = new ElasticSearchRequestBuilder();
    String queryToProcess = EsUtils.parseJsonQuery(transformedQuery);
    requestBuilder.query(Query.of(q -> q.withJson(new StringReader(queryToProcess))));
    requestBuilder.from(request.getFrom());
    requestBuilder.size(request.getSize());

    // Applies RBAC and the ContextMemory visibility filter, as the fallback search does.
    applyMemoryVisibilityAndQueryFilter(request, subjectContext, requestBuilder, true);
    // Strip any clusterAlias prefix first, the same way doSearch does — the deleted filter compares
    // this against the dataAsset/all aliases.
    String indexName = Entity.getSearchRepository().getIndexNameWithoutAlias(request.getIndex());
    applyDeletedFilter(requestBuilder, request, indexName);
    String[] privateFields =
        toArrayOrNull(PrivateSearchFields.sourceExcludes(subjectContext, request.getIndex(), null));
    if (privateFields != null) {
      requestBuilder.fetchSource(null, privateFields);
    }
    return requestBuilder;
  }

  private static String[] toArrayOrNull(List<String> fields) {
    return nullOrEmpty(fields) ? null : fields.toArray(String[]::new);
  }

  /**
   * A search of the memory index alone checks the anchors of the memories it matches, as the Context
   * Center listing does, so a reader finds an anchored memory without pinning its anchor. Other
   * searches keep the pinned-anchor rule, and so does the memory bucket of a count over several
   * indexes ({@code listsMemoryAnchors} false), so its total matches what that search lists. The
   * query filter goes first because the anchors are collected from the memories the full query
   * matches. RBAC is applied here too, as {@code applyRbacCondition} does on every search.
   * ADR:2026-11-12-context-center-authorizes-memory-anchors-before-paging
   */
  private void applyMemoryVisibilityAndQueryFilter(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      boolean listsMemoryAnchors)
      throws IOException {
    if (listsMemoryAnchors
        && ContextMemorySearchVisibility.isMemoryOnlySearch(request.getIndex())) {
      final List<ContextMemoryStatus> statuses = ContextMemorySearchVisibility.SEARCHABLE_STATUSES;
      applyQueryFilter(requestBuilder, request);
      applyRbacCondition(
          subjectContext,
          requestBuilder,
          statuses,
          List.of(),
          matchingListingAnchors(request.getIndex(), requestBuilder, subjectContext, statuses));
    } else {
      applyRbacCondition(subjectContext, requestBuilder, ContextMemoryAnchorPins.of(request));
      applyQueryFilter(requestBuilder, request);
    }
  }

  private void applyRbacCondition(
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      Collection<String> pinnedAnchorIds) {
    applyRbacCondition(
        subjectContext,
        requestBuilder,
        ContextMemorySearchVisibility.SEARCHABLE_STATUSES,
        pinnedAnchorIds);
  }

  private void applyRbacCondition(
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      List<ContextMemoryStatus> statuses,
      Collection<String> pinnedAnchorIds) {
    applyRbacCondition(subjectContext, requestBuilder, statuses, pinnedAnchorIds, null);
  }

  private void applyRbacCondition(
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      List<ContextMemoryStatus> statuses,
      Collection<String> pinnedAnchorIds,
      Collection<String> matchingAnchorIds) {
    if (shouldApplyRbacConditions(subjectContext, rbacConditionEvaluator)) {
      Query rbacQuery = ElasticRbacQueries.cachedRbacQuery(subjectContext, rbacConditionEvaluator);
      if (rbacQuery != null) {
        Query existingQuery = requestBuilder.query();
        if (existingQuery != null) {
          Query combinedQuery =
              Query.of(
                  qb ->
                      qb.bool(
                          b -> {
                            b.must(existingQuery);
                            b.filter(rbacQuery);
                            return b;
                          }));
          requestBuilder.query(combinedQuery);
        } else {
          requestBuilder.query(rbacQuery);
        }
      }
    }
    OMQueryBuilder memoryVisibility =
        matchingAnchorIds != null
            ? contextMemoryVisibility.buildListingVisibilityFilter(
                subjectContext, statuses, matchingAnchorIds)
            : contextMemoryVisibility.buildVisibilityFilter(
                subjectContext, statuses, pinnedAnchorIds);
    applyContextMemoryVisibility(subjectContext, requestBuilder, memoryVisibility);
  }

  Set<String> matchingListingAnchors(
      String index,
      ElasticSearchRequestBuilder listing,
      SubjectContext subject,
      List<ContextMemoryStatus> statuses)
      throws IOException {
    Set<String> anchors = Set.of();
    if (contextMemoryVisibility.needsListingAnchorAccess(subject, statuses)) {
      ElasticSearchRequestBuilder candidates =
          new ElasticSearchRequestBuilder()
              .query(listing.query())
              .size(0)
              .timeout("30s")
              .contextMemoryVisibilityResolved()
              .filter(
                  ((ElasticQueryBuilder)
                          contextMemoryVisibility.buildListingAnchorCandidateFilter(statuses))
                      .buildV2());
      if (listing.postFilter() != null) {
        candidates.filter(listing.postFilter());
      }
      anchors = matchingMemoryAnchorIds(index, candidates);
    }
    return anchors;
  }

  Set<String> matchingMemoryAnchorIds(String index, ElasticSearchRequestBuilder candidates)
      throws IOException {
    Set<String> anchors = new LinkedHashSet<>();
    Map<String, FieldValue> after = Map.of();
    do {
      CompositeAggregate page = memoryAnchorPage(index, candidates, after);
      page.buckets()
          .array()
          .forEach(
              bucket ->
                  anchors.add(bucket.key().get(ContextMemoryIndex.FIELD_ANCHOR_ID).stringValue()));
      after = page.afterKey();
    } while (after != null && !after.isEmpty());
    return anchors;
  }

  private CompositeAggregate memoryAnchorPage(
      String index, ElasticSearchRequestBuilder candidates, Map<String, FieldValue> after)
      throws IOException {
    var source =
        CompositeAggregationSource.of(
            s -> s.terms(t -> t.field(ContextMemoryIndex.FIELD_ANCHOR_ID)));
    candidates.aggregation(
        ContextMemoryIndex.FIELD_ANCHOR_ID,
        Aggregation.of(
            a ->
                a.composite(
                    c -> {
                      c.sources(List.of(NamedValue.of(ContextMemoryIndex.FIELD_ANCHOR_ID, source)))
                          .size(ContextMemorySearchVisibility.LISTING_ANCHOR_PAGE_SIZE);
                      if (!after.isEmpty()) {
                        c.after(after);
                      }
                      return c;
                    })));
    SearchResponse<JsonData> response = client.search(candidates.build(index), JsonData.class);
    if (response.timedOut() || response.shards().failed().intValue() > 0) {
      throw new IOException("Incomplete memory anchor listing for " + index);
    }
    return response.aggregations().get(ContextMemoryIndex.FIELD_ANCHOR_ID).composite();
  }

  /**
   * ANDs the org-wide-only ContextMemory filter into a query built outside {@link
   * ElasticSearchRequestBuilder} (which applies the same default in its {@code build}). These paths
   * take no {@link SubjectContext}, so they cannot tell whose restricted memory a document is and
   * must fail closed. Non-memory documents are unaffected.
   */
  private Query restrictToOrgWideMemories(Query query) {
    return restrictToOrgWideMemories(query, null);
  }

  private Query restrictToOrgWideMemories(Query query, SubjectContext subjectContext) {
    Query memoryFilter =
        ((ElasticQueryBuilder)
                new ElasticQueryBuilderFactory()
                    .boolQuery()
                    .must(
                        List.of(
                            contextMemoryVisibility.buildOrgWideOnlyFilter(),
                            auditReportVisibility.buildVisibilityFilter(subjectContext))))
            .buildV2();
    return query == null
        ? memoryFilter
        : Query.of(q -> q.bool(b -> b.must(query).filter(memoryFilter)));
  }

  /**
   * Enforces ContextMemory shareConfig visibility on search results for non-admin subjects. Applied
   * independently of {@code shouldApplyRbacConditions} because memory visibility is a per-memory
   * privacy guarantee, not an RBAC policy — disabling RBAC search filtering must not expose private
   * memories. Non-memory documents are left untouched.
   */
  private void applyContextMemoryVisibility(
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      List<ContextMemoryStatus> statuses,
      Collection<String> pinnedAnchorIds) {
    OMQueryBuilder visibilityBuilder =
        contextMemoryVisibility.buildVisibilityFilter(subjectContext, statuses, pinnedAnchorIds);
    applyContextMemoryVisibility(subjectContext, requestBuilder, visibilityBuilder);
  }

  private void applyContextMemoryVisibility(
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      OMQueryBuilder visibilityBuilder) {
    requestBuilder
        .filter(
            ((ElasticQueryBuilder) auditReportVisibility.buildVisibilityFilter(subjectContext))
                .buildV2())
        .auditReportVisibilityResolved();
    if (visibilityBuilder != null) {
      requestBuilder.filter(((ElasticQueryBuilder) visibilityBuilder).buildV2());
    }
    // Admins skip visibility but keep the status filter. An unidentifiable subject is NOT
    // resolved, so ElasticSearchRequestBuilder#build falls back to its org-wide-only default
    // instead of running the search unfiltered.
    if (contextMemoryVisibility.isSubjectResolvable(subjectContext)) {
      requestBuilder.contextMemoryVisibilityResolved();
    }
  }

  @Override
  public SearchResultListMapper listWithDeepPagination(
      String index,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter,
      AccessScope scope)
      throws IOException {
    Objects.requireNonNull(scope, "scope");
    return executeListWithDeepPagination(
        index, query, filter, fields, searchSortFilter, size, searchAfter, scope.subjectOrNull());
  }

  @Override
  public SearchResultListMapper listWithDeepPagination(
      String index,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter)
      throws IOException {
    return executeListWithDeepPagination(
        index, query, filter, fields, searchSortFilter, size, searchAfter, null);
  }

  private SearchResultListMapper executeListWithDeepPagination(
      String index,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter,
      SubjectContext subjectContext)
      throws IOException {
    if (subjectContext != null) {
      PrivateSearchFields.refuseQueryReference(subjectContext, index, query);
      PrivateSearchFields.refuseQueryReference(subjectContext, index, filter);
      if (fields != null) {
        for (String field : fields) {
          PrivateSearchFields.refuseFieldReference(subjectContext, index, field);
        }
      }
      if (searchSortFilter != null) {
        PrivateSearchFields.refuseFieldReference(
            subjectContext, index, searchSortFilter.getSortField());
        PrivateSearchFields.refuseFieldReference(
            subjectContext, index, searchSortFilter.getThenSortField());
      }
    }
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    ElasticSearchRequestBuilder requestBuilder = new ElasticSearchRequestBuilder();
    boolean matchesPrivateFields = PrivateSearchFields.matchesPrivateFields(subjectContext, index);

    // Handle query building
    if (!nullOrEmpty(query)) {
      SearchSettings searchSettings =
          SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
      ElasticSearchSourceBuilderFactory searchBuilderFactory =
          new ElasticSearchSourceBuilderFactory(searchSettings, matchesPrivateFields);
      requestBuilder = searchBuilderFactory.getSearchSourceBuilderV2(index, query, 0, size);
    }

    // Handle field filtering before applying caller filter
    if (fields != null && fields.length > 0) {
      requestBuilder.fetchSource(fields, new String[0]);
    }

    // Apply filter
    if (filter != null && !filter.isEmpty()) {
      applySearchFilter(filter, requestBuilder);
    }

    // Merge mandatory private-field exclusions after applySearchFilter so caller _source overrides
    // cannot strip email / boundAssets exclusions while preserving caller includes and excludes
    if (subjectContext != null) {
      requestBuilder.mergeSourceExcludes(
          PrivateSearchFields.sourceExcludes(subjectContext, index, null));
      applyRbacCondition(subjectContext, requestBuilder, List.of());
      Query policyScoped =
          ElasticRbacQueries.withAccessPolicies(
              requestBuilder.query(), subjectContext, rbacConditionEvaluator);
      requestBuilder.query(policyScoped);
      requestBuilder.auditReportVisibilityResolved();
    }

    // Set basic parameters
    requestBuilder.timeout("30s");
    requestBuilder.from(0);
    requestBuilder.size(size);

    // Handle searchAfter for deep pagination
    if (searchAfter != null && searchAfter.length > 0) {
      List<String> searchAfterList = new ArrayList<>();
      for (Object value : searchAfter) {
        if (value instanceof FieldValue fieldValue) {
          searchAfterList.add(String.valueOf(fieldValue._get()));
        } else {
          searchAfterList.add(String.valueOf(value));
        }
      }
      requestBuilder.searchAfter(searchAfterList);
    }

    // Handle sorting
    if (Boolean.TRUE.equals(searchSortFilter.isSorted())) {
      String sortTypeCapitalized =
          searchSortFilter.getSortType().substring(0, 1).toUpperCase()
              + searchSortFilter.getSortType().substring(1).toLowerCase();
      SortOrder sortOrder = SortOrder.valueOf(sortTypeCapitalized);

      if (Boolean.TRUE.equals(searchSortFilter.isNested())) {
        String sortModeCapitalized =
            searchSortFilter.getSortNestedMode().substring(0, 1).toUpperCase()
                + searchSortFilter.getSortNestedMode().substring(1).toLowerCase();
        SortMode sortMode = SortMode.valueOf(sortModeCapitalized);
        requestBuilder.sortWithNested(
            searchSortFilter.getSortField(),
            sortOrder,
            "long",
            searchSortFilter.getSortNestedPath(),
            sortMode);
      } else {
        requestBuilder.sort(searchSortFilter.getSortField(), sortOrder, "long");
      }
      if (searchSortFilter.getThenSortField() != null) {
        requestBuilder.sort(searchSortFilter.getThenSortField(), sortOrder, "long");
      }
    }

    try {
      SearchRequest searchRequest = requestBuilder.build(index);
      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> response;
      try {
        response = client.search(searchRequest, JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      List<Map<String, Object>> results = new ArrayList<>();
      Object[] lastHitSortValues = null;
      Object[] lastDocumentsInBatch = null;

      if (response.hits().hits() != null && !response.hits().hits().isEmpty()) {
        List<Hit<JsonData>> hits = response.hits().hits();

        // Convert hits to result maps
        hits.forEach(
            hit -> {
              if (hit.source() != null) {
                Map<String, Object> map = EsUtils.jsonDataToMap(hit.source());
                results.add(map);
              }
            });

        // Get sort values from last hit only if we got a full page, indicating more results may
        // exist
        if (hits.size() == size) {
          Hit<JsonData> lastHit = hits.getLast();
          if (lastHit.sort() != null && !lastHit.sort().isEmpty()) {
            lastHitSortValues = lastHit.sort().toArray();
          }
        }

        if (hits.size() <= size) {
          Hit<JsonData> lastHit = hits.getLast();

          List<FieldValue> sortValues = lastHit.sort();
          if (sortValues != null && !sortValues.isEmpty()) {
            lastDocumentsInBatch =
                sortValues.stream()
                    .map(v -> v == null ? null : String.valueOf(v._get()))
                    .toArray(String[]::new);
          }
        }
      }

      long totalHits = 0;
      if (response.hits().total() != null) {
        totalHits = response.hits().total().value();
      }

      return new SearchResultListMapper(
          results, totalHits, lastHitSortValues, lastDocumentsInBatch);
    } catch (ElasticsearchException e) {
      if (e.status() == 404) {
        throw SearchEngineErrors.indexNotFound(index);
      } else {
        throw buildSearchException(e);
      }
    }
  }

  /**
   * Search with Natural Language Query (NLQ).
   * Transforms natural language query to Elasticsearch query using NLQ service,
   * then executes the search using the new Java API client.
   */
  @Override
  public Response searchWithNLQ(
      org.openmetadata.schema.search.SearchRequest request, SubjectContext subjectContext) {
    LOG.info("Searching with NLQ: {}", request.getQuery());

    if (nlqService != null) {
      try {
        String transformedQuery = nlqService.transformNaturalLanguageQuery(request, null);
        if (transformedQuery == null) {
          LOG.info("Failed to get Transformed NLQ query");
          return fallbackToBasicSearch(request, subjectContext);
        }
        if (PrivateSearchFields.namesPrivateField(
            subjectContext, request.getIndex(), transformedQuery)) {
          LOG.info("NLQ query names a field the caller may not search; using keyword search");
          return fallbackToBasicSearch(request, subjectContext);
        }

        LOG.debug("Transformed NLQ query: {}", transformedQuery);

        // Start search operation timing
        io.micrometer.core.instrument.Timer.Sample searchTimerSample =
            org.openmetadata.service.monitoring.RequestLatencyContext.startSearchOperation();

        ElasticSearchRequestBuilder requestBuilder =
            buildNlqRequestBuilder(request, subjectContext, transformedQuery);

        // Add aggregations for NLQ query
        addAggregationsToNLQQuery(requestBuilder, request.getIndex());

        SearchRequest searchRequest = requestBuilder.build(request.getIndex());
        SearchResponse<JsonData> response;
        try {
          response = client.search(searchRequest, JsonData.class);
        } finally {
          if (searchTimerSample != null) {
            RequestLatencyContext.endSearchOperation(searchTimerSample);
          }
        }

        // Cache successful queries
        if (response.hits() != null
            && response.hits().total() != null
            && response.hits().total().value() > 0) {
          nlqService.cacheQuery(request.getQuery(), transformedQuery);
        }

        return Response.status(Response.Status.OK)
            .entity(serializeSearchResponse(response))
            .build();
      } catch (Exception e) {
        LOG.error("Error transforming or executing NLQ query: {}", e.getMessage(), e);
        return fallbackToBasicSearch(request, subjectContext);
      }
    } else {
      return fallbackToBasicSearch(request, subjectContext);
    }
  }

  @Override
  public Response searchWithDirectQuery(
      org.openmetadata.schema.search.SearchRequest request,
      org.openmetadata.service.security.policyevaluator.SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException("ElasticSearch client is not available");
    }

    try {
      LOG.info("Executing direct ElasticSearch query: {}", request.getQueryFilter());
      ElasticSearchRequestBuilder requestBuilder = new ElasticSearchRequestBuilder();

      // Parse the direct query filter into new API Query
      String queryFilter = request.getQueryFilter();
      if (!nullOrEmpty(queryFilter) && !queryFilter.equals("{}")) {
        try {
          String queryToProcess = EsUtils.parseJsonQuery(queryFilter);
          Query filter = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
          requestBuilder.query(filter);
        } catch (Exception e) {
          LOG.error("Error parsing direct query: {}", e.getMessage(), e);
          throw new IOException("Failed to parse direct query: " + e.getMessage(), e);
        }
      }

      // Apply RBAC constraints
      if (SearchUtils.shouldApplyRbacConditions(subjectContext, rbacConditionEvaluator)) {
        Query rbacQuery =
            ElasticRbacQueries.cachedRbacQuery(subjectContext, rbacConditionEvaluator);
        if (rbacQuery != null) {
          Query existingQuery = requestBuilder.query();
          if (existingQuery != null) {
            Query combinedQuery =
                Query.of(
                    q ->
                        q.bool(
                            b -> {
                              b.must(existingQuery);
                              b.filter(rbacQuery);
                              return b;
                            }));
            requestBuilder.query(combinedQuery);
          } else {
            requestBuilder.query(rbacQuery);
          }
        }
      }

      applyContextMemoryVisibility(
          subjectContext,
          requestBuilder,
          ContextMemorySearchVisibility.SEARCHABLE_STATUSES,
          ContextMemoryAnchorPins.of(request));

      // Add aggregations if needed
      ElasticSearchSourceBuilderFactory factory = getSearchBuilderFactory();
      SearchSettings searchSettings =
          SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
      org.openmetadata.schema.api.search.AssetTypeConfiguration assetConfig =
          factory.findAssetTypeConfig(request.getIndex(), searchSettings);
      factory.addConfiguredAggregationsV2(requestBuilder, assetConfig);

      // Set pagination
      requestBuilder.from(request.getFrom());
      requestBuilder.size(request.getSize());
      requestBuilder.timeout("30s");

      // Build and execute search request
      SearchRequest searchRequest = requestBuilder.build(request.getIndex());
      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> response;
      try {
        response = client.search(searchRequest, JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      String responseJson = serializeSearchResponse(response);
      LOG.debug("Direct query search completed successfully");
      return Response.status(Response.Status.OK).entity(responseJson).build();
    } catch (Exception e) {
      LOG.error("Error executing direct query search: {}", e.getMessage(), e);
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
          .entity(String.format("Failed to execute direct query search: %s", e.getMessage()))
          .build();
    }
  }

  @Override
  public Response searchEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    java.util.Map<String, Object> responseMap =
        searchEntityRelationshipInternal(fqn, upstreamDepth, downstreamDepth, queryFilter, deleted);
    return Response.status(OK).entity(responseMap).build();
  }

  @Override
  public Response searchSchemaEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    java.util.Map<String, Object> responseMap =
        searchSchemaEntityRelationshipInternal(
            fqn, upstreamDepth, downstreamDepth, queryFilter, deleted);
    return Response.status(OK).entity(responseMap).build();
  }

  @Override
  public Response searchDataQualityLineage(
      String fqn,
      int upstreamDepth,
      String queryFilter,
      boolean deleted,
      SubjectContext subjectContext)
      throws IOException {
    Map<String, Object> responseMap = new HashMap<>();
    Set<EsLineageData> edges = new HashSet<>();
    Set<Map<String, Object>> nodes = new HashSet<>();
    searchDataQualityLineageInternal(fqn, upstreamDepth, queryFilter, deleted, edges, nodes);
    LineageDomainFilter.pruneDataQualityLineage(nodes, edges, subjectContext);
    SearchLineagePermissionFilter.filterDataQualityLineageFor(subjectContext, nodes, edges);
    responseMap.put("edges", edges);
    responseMap.put("nodes", nodes);
    return Response.status(OK).entity(responseMap).build();
  }

  private void searchDataQualityLineageInternal(
      String fqn,
      int upstreamDepth,
      String queryFilter,
      boolean deleted,
      Set<EsLineageData> edges,
      Set<Map<String, Object>> nodes)
      throws IOException {
    Map<String, Map<String, Object>> allNodes = new HashMap<>();
    Map<String, List<EsLineageData>> allEdges = new HashMap<>();
    collectNodesAndEdgesForDQ(
        fqn, upstreamDepth, queryFilter, deleted, allEdges, allNodes, new HashSet<>());
    Set<String> nodesWithFailures = SearchUtils.nodeIdsWithFailingTests(allNodes, deleted);
    for (String nodeWithFailure : nodesWithFailures) {
      traceBackDQLineage(
          nodeWithFailure, nodesWithFailures, allEdges, allNodes, nodes, edges, new HashSet<>());
    }
  }

  private void collectNodesAndEdgesForDQ(
      String fqn,
      int upstreamDepth,
      String queryFilter,
      boolean deleted,
      Map<String, List<EsLineageData>> allEdges,
      Map<String, Map<String, Object>> allNodes,
      Set<String> processedNode)
      throws IOException {
    if (upstreamDepth <= 0 || processedNode.contains(fqn)) {
      return;
    }
    processedNode.add(fqn);
    SearchResponse<JsonData> searchResponse = performLineageSearchForDQ(fqn, queryFilter, deleted);
    Optional<List> optionalDocs =
        JsonUtils.readJsonAtPath(
            serializeSearchResponse(searchResponse), "$.hits.hits[*]._source", List.class);

    if (optionalDocs.isPresent()) {
      List<Map<String, Object>> docs = (List<Map<String, Object>>) optionalDocs.get();
      for (Map<String, Object> doc : docs) {
        String nodeId = doc.get("id").toString();
        allNodes.put(nodeId, doc);

        List<EsLineageData> lineageDataList =
            JsonUtils.readOrConvertValues(doc.get("upstreamLineage"), EsLineageData.class);
        for (EsLineageData lineage : lineageDataList) {
          lineage.withToEntity(SearchUtils.getRelationshipRef(doc));
          String fromEntityId = lineage.getFromEntity().getId().toString();
          allEdges.computeIfAbsent(fromEntityId, k -> new ArrayList<>()).add(lineage);
          collectNodesAndEdgesForDQ(
              lineage.getFromEntity().getFullyQualifiedName(),
              upstreamDepth - 1,
              queryFilter,
              deleted,
              allEdges,
              allNodes,
              processedNode);
        }
      }
    }
  }

  private void traceBackDQLineage(
      String nodeFailureId,
      Set<String> nodesWithFailures,
      Map<String, List<EsLineageData>> allEdges,
      Map<String, Map<String, Object>> allNodes,
      Set<Map<String, Object>> nodes,
      Set<EsLineageData> edges,
      Set<String> processedNodes) {
    if (processedNodes.contains(nodeFailureId)) {
      return;
    }

    processedNodes.add(nodeFailureId);
    if (nodesWithFailures.contains(nodeFailureId)) {
      Map<String, Object> node = allNodes.get(nodeFailureId);
      if (node != null) {
        node.keySet().removeAll(FIELDS_TO_REMOVE);
        node.remove("upstreamLineage");
        nodes.add(node);
      }
    }
    List<EsLineageData> edgesForNode = allEdges.get(nodeFailureId);
    if (edgesForNode != null) {
      for (EsLineageData edge : edgesForNode) {
        String fromEntityId = edge.getFromEntity().getId().toString();
        if (!fromEntityId.equals(nodeFailureId)) continue;
        edges.add(edge);
        traceBackDQLineage(
            edge.getToEntity().getId().toString(),
            nodesWithFailures,
            allEdges,
            allNodes,
            nodes,
            edges,
            processedNodes);
      }
    }
  }

  private SearchResponse<JsonData> performLineageSearchForDQ(
      String fqn, String queryFilter, boolean deleted) throws IOException {
    String indexName = Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS);

    Query fqnHashQuery =
        Query.of(
            q ->
                q.term(
                    t ->
                        t.field("fqnHash.keyword")
                            .value(FieldValue.of(FullyQualifiedName.buildHash(fqn)))));

    Query deletedQuery =
        Query.of(
            q ->
                q.term(
                    t ->
                        t.field("deleted").value(FieldValue.of(!nullOrEmpty(deleted) && deleted))));

    List<Query> mustQueries = new ArrayList<>();
    mustQueries.add(fqnHashQuery);
    mustQueries.add(deletedQuery);

    List<Query> filterQueries = new ArrayList<>();

    if (!nullOrEmpty(queryFilter) && !queryFilter.equals("{}")) {
      String queryToProcess = EsUtils.parseJsonQuery(queryFilter);
      Query filterQuery = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
      filterQueries.add(filterQuery);
    }

    Query boolQuery = Query.of(q -> q.bool(b -> b.must(mustQueries).filter(filterQueries)));

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> response;
    try {
      response =
          client.search(
              s -> s.index(indexName).query(restrictToOrgWideMemories(boolQuery)).size(1000),
              JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
    return response;
  }

  private void applySearchFilter(String filter, ElasticSearchRequestBuilder requestBuilder)
      throws IOException {
    if (!filter.isEmpty()) {
      try {
        JsonReader jsonReader = Json.createReader(new java.io.StringReader(filter));
        JsonObject jsonObject = jsonReader.readObject();
        jsonReader.close();

        Query filterQuery = null;
        String[] includes = null;
        String[] excludes = null;

        if (jsonObject.containsKey("query")) {
          JsonObject queryJson = jsonObject.getJsonObject("query");
          StringReader queryReader = new StringReader(queryJson.toString());
          JsonpMapper mapper = client._transport().jsonpMapper();
          JsonParser parser = mapper.jsonProvider().createParser(queryReader);
          filterQuery = Query._DESERIALIZER.deserialize(parser, mapper);
        }

        if (jsonObject.containsKey("_source")) {
          JsonValue sourceValue = jsonObject.get("_source");
          if (sourceValue instanceof JsonObject sourceObj) {
            if (sourceObj.containsKey("include")) {
              includes =
                  sourceObj.getJsonArray("include").stream()
                      .map(v -> ((JsonString) v).getString())
                      .toArray(String[]::new);
            }
            if (sourceObj.containsKey("exclude")) {
              excludes =
                  sourceObj.getJsonArray("exclude").stream()
                      .map(v -> ((JsonString) v).getString())
                      .toArray(String[]::new);
            }
          }
        }

        if (filterQuery != null) {
          Query existingQuery = requestBuilder.query();
          if (existingQuery != null) {
            final Query finalFilterQuery = filterQuery;
            Query combinedQuery =
                Query.of(
                    q ->
                        q.bool(
                            b -> {
                              b.must(existingQuery);
                              b.filter(finalFilterQuery);
                              return b;
                            }));
            requestBuilder.query(combinedQuery);
          } else {
            requestBuilder.query(filterQuery);
          }
        }

        if (includes != null || excludes != null) {
          requestBuilder.fetchSource(includes, excludes);
        }
      } catch (Exception e) {
        throw new IOException(String.format("Failed to parse query filter: %s", e.getMessage()), e);
      }
    }
  }

  private ElasticSearchSourceBuilderFactory getSearchBuilderFactory() {
    SearchSettings searchSettings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    return new ElasticSearchSourceBuilderFactory(searchSettings);
  }

  private void addAggregationsToNLQQuery(
      ElasticSearchRequestBuilder requestBuilder, String indexName) {
    ElasticSearchSourceBuilderFactory sourceBuilderFactory = getSearchBuilderFactory();
    SearchSettings searchSettings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    AssetTypeConfiguration assetConfig =
        sourceBuilderFactory.findAssetTypeConfig(indexName, searchSettings);
    sourceBuilderFactory.addConfiguredAggregationsV2(requestBuilder, assetConfig);
  }

  /**
   * Serializes a SearchResponse to JSON string.
   *
   * @param searchResponse the SearchResponse to serialize
   * @return JSON string representation of the response
   */
  private String serializeSearchResponse(SearchResponse<JsonData> searchResponse) {
    JsonpMapper jsonpMapper = client._transport().jsonpMapper();
    JsonProvider provider = jsonpMapper.jsonProvider();
    StringWriter stringWriter = new StringWriter();
    JsonGenerator generator = provider.createGenerator(stringWriter);

    searchResponse.serialize(generator, jsonpMapper);
    generator.close();

    return stringWriter.toString();
  }

  public Response doSearch(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      SearchSettings searchSettings,
      String clusterAlias)
      throws IOException {
    LOG.debug("Executing search on index: {}, query: {}", request.getIndex(), request.getQuery());

    try {
      SearchResponse<JsonData> searchResponse =
          executeRankedSearch(request, subjectContext, searchSettings, clusterAlias);

      if (!Boolean.TRUE.equals(request.getIsHierarchy())) {
        String responseJson = serializeSearchResponse(searchResponse);
        return Response.status(OK).entity(responseJson).build();
      } else {
        List<?> response =
            buildSearchHierarchy(request, searchResponse, clusterAlias, subjectContext);
        return Response.status(OK).entity(response).build();
      }

    } catch (ElasticsearchException e) {
      if (e.status() == 404) {
        throw SearchEngineErrors.indexNotFound(request.getIndex());
      } else {
        throw buildSearchException(e);
      }
    }
  }

  public Response getEntityTypeCounts(
      org.openmetadata.schema.search.SearchRequest request,
      String index,
      SubjectContext subjectContext)
      throws IOException {
    SearchSettings settings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    try {
      return new SearchEntityTypeCounts(
              Entity.getSearchRepository(),
              (perType, configured) ->
                  prepareCountQuery(
                      perType,
                      subjectContext,
                      configured,
                      ContextMemorySearchVisibility.isMemoryOnlySearch(index)),
              (body, indexes) -> executeCountAggregation(body, indexes, subjectContext),
              hint -> doSearch(hint, subjectContext, settings, clusterAlias))
          .search(request, index, settings);
    } catch (ElasticsearchException e) {
      throw buildSearchException(e);
    }
  }

  private ObjectNode prepareCountQuery(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      SearchSettings settings,
      boolean listsMemoryAnchors)
      throws IOException {
    SearchRequest prepared =
        buildSearchRequestBuilder(
                request, subjectContext, settings, clusterAlias, listsMemoryAnchors)
            .build(request.getIndex());
    return SearchEntityTypeCounts.toJson(
        client._transport().jsonpMapper().jsonProvider(),
        generator -> prepared.serialize(generator, client._transport().jsonpMapper()));
  }

  private ObjectNode executeCountAggregation(
      ObjectNode body, String index, SubjectContext subjectContext) throws IOException {
    SearchRequest request = countRequest(body, index, subjectContext);
    Timer.Sample timer = RequestLatencyContext.startSearchOperation();
    try {
      SearchResponse<JsonData> response = client.search(request, JsonData.class);
      return SearchEntityTypeCounts.toJson(
          client._transport().jsonpMapper().jsonProvider(),
          generator -> response.serialize(generator, client._transport().jsonpMapper()));
    } finally {
      if (timer != null) {
        RequestLatencyContext.endSearchOperation(timer);
      }
    }
  }

  private SearchRequest countRequest(ObjectNode body, String index, SubjectContext subjectContext) {
    ElasticSearchRequestBuilder builder =
        new ElasticSearchRequestBuilder()
            .query(readCountJson(body.path("query"), Query._DESERIALIZER))
            .from(0)
            .size(0)
            .fetchSource(false)
            .trackTotalHits(false)
            .timeout("30s")
            .preference(SearchUtils.searchPreferenceFor(subjectContext))
            .contextMemoryVisibilityResolved()
            .auditReportVisibilityResolved();
    body.path("aggs")
        .fields()
        .forEachRemaining(
            entry ->
                builder.aggregation(
                    entry.getKey(), readCountJson(entry.getValue(), Aggregation._DESERIALIZER)));
    return builder.build(index);
  }

  private <T> T readCountJson(JsonNode node, JsonpDeserializer<T> deserializer) {
    var mapper = client._transport().jsonpMapper();
    try (var parser = mapper.jsonProvider().createParser(new StringReader(node.toString()))) {
      return deserializer.deserialize(parser, mapper);
    }
  }

  /**
   * Runs the ranked query, then re-runs it without the fuzzy stage when the query turns out to name
   * an entity exactly.
   *
   * <p>See {@link SearchRankingHelper#isExactIdentifierLookup}: the fuzzy stage admits documents
   * rather than only scoring them, so asking for an entity by its fully-qualified name also returns
   * its siblings (#31227). Whether that recall is wanted cannot be decided from the query alone — a
   * typo is "one token off" exactly as a sibling is — so it is decided from the result set, which
   * only exists once the search has run.
   *
   * <p>The widened query runs first, so an ordinary search costs one round-trip and keeps the
   * results it has today. Only an exact identifier lookup pays a second.
   */
  private SearchResponse<JsonData> executeRankedSearch(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      SearchSettings searchSettings,
      String clusterAlias)
      throws IOException {
    return SearchRankingHelper.searchWithIdentifierPrecision(
        request,
        searchSettings,
        (settings, window) ->
            executeSearchRequest(
                SearchRankingHelper.windowed(request, window),
                subjectContext,
                settings,
                clusterAlias),
        ElasticSearchSearchManager::hitIdentifiers);
  }

  /**
   * {@code name} and {@code fullyQualifiedName} of the returned hits, deserialised lazily.
   *
   * <p>This runs on every search response, so materialising every hit's source here would add a
   * full parse per request that the response serialisation then repeats. The stream stops at the
   * first hit whose identifier matches the query.
   */
  private static Stream<String> hitIdentifiers(SearchResponse<JsonData> response) {
    if (response.hits() == null || response.hits().hits() == null) {
      return Stream.empty();
    }
    return response.hits().hits().stream()
        .limit(SearchRankingHelper.identityProbeSize())
        .map(Hit::source)
        .filter(Objects::nonNull)
        .flatMap(source -> SearchRankingHelper.identifiersFrom(source.toJson().asJsonObject()));
  }

  private SearchResponse<JsonData> executeSearchRequest(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      SearchSettings searchSettings,
      String clusterAlias)
      throws IOException {
    ElasticSearchRequestBuilder requestBuilder =
        buildSearchRequestBuilder(request, subjectContext, searchSettings, clusterAlias, true);
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    try {
      return client.search(requestBuilder.build(request.getIndex()), JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
  }

  @Override
  public SearchResultListMapper searchForExport(
      org.openmetadata.schema.search.SearchRequest request, SubjectContext subjectContext)
      throws IOException {
    SearchSettings searchSettings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    ElasticSearchRequestBuilder requestBuilder =
        buildSearchRequestBuilder(request, subjectContext, searchSettings, clusterAlias, true);
    return completeResults(requestBuilder.build(request.getIndex()), request.getIndex());
  }

  @Override
  public SearchResultListMapper searchSimilarContextMemories(
      String text, String filterJson, int size) throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }
    String index = Entity.getSearchRepository().getIndexOrAliasName(Entity.CONTEXT_MEMORY);
    // The caller's filter decides which memories qualify, so the org-wide-only default stays off.
    ElasticSearchRequestBuilder requestBuilder =
        new ElasticSearchRequestBuilder()
            .query(sharedTermsQuery(text))
            .filter(fromJson(QueryFilterShape.requireQueryDsl(filterJson)))
            .fetchSource(ContextMemoryIndex.SIMILARITY_RESULT_FIELDS.toArray(String[]::new), null)
            .size(size)
            .timeout("30s")
            .contextMemoryVisibilityResolved();
    return completeResults(requestBuilder.build(index), index);
  }

  private static Query sharedTermsQuery(String text) {
    return Query.of(
        q ->
            q.multiMatch(
                m ->
                    m.query(text)
                        .fields(ContextMemoryIndex.SIMILARITY_FIELDS)
                        .type(TextQueryType.CrossFields)
                        .operator(Operator.Or)
                        .minimumShouldMatch(ContextMemoryIndex.SIMILARITY_MINIMUM_SHOULD_MATCH)));
  }

  /** A response missing hits, timed out or with a failed shard, fails instead of reading short. */
  private SearchResultListMapper completeResults(SearchRequest searchRequest, String index)
      throws IOException {
    try {
      return toResultList(searchForCompleteExportResponse(searchRequest, index));
    } catch (ElasticsearchException e) {
      if (e.status() == 404) {
        throw SearchEngineErrors.indexNotFound(index);
      } else {
        throw buildSearchException(e);
      }
    }
  }

  private static SearchResultListMapper toResultList(SearchResponse<JsonData> response) {
    List<Hit<JsonData>> hits = listOrEmpty(response.hits().hits());
    long totalHits = response.hits().total() == null ? 0 : response.hits().total().value();
    return new SearchResultListMapper(sourcesOf(hits), totalHits, lastSortValues(hits));
  }

  private static List<Map<String, Object>> sourcesOf(List<Hit<JsonData>> hits) {
    List<Map<String, Object>> results = new ArrayList<>();
    for (Hit<JsonData> hit : hits) {
      if (hit.source() != null) {
        results.add(EsUtils.jsonDataToMap(hit.source()));
      }
    }
    return results;
  }

  private static Object[] lastSortValues(List<Hit<JsonData>> hits) {
    Object[] values = null;
    if (!hits.isEmpty() && !nullOrEmpty(hits.getLast().sort())) {
      values = hits.getLast().sort().stream().map(fv -> fv == null ? null : fv._get()).toArray();
    }
    return values;
  }

  private SearchResponse<JsonData> searchForCompleteExportResponse(
      SearchRequest searchRequest, String index) throws IOException {
    for (int attempt = 1; attempt <= EXPORT_SEARCH_MAX_ATTEMPTS; attempt++) {
      SearchResponse<JsonData> response = client.search(searchRequest, JsonData.class);
      int failedShards = response.shards().failed().intValue();
      if (!response.timedOut() && failedShards == 0) {
        return response;
      }
      if (attempt == EXPORT_SEARCH_MAX_ATTEMPTS) {
        throw new IOException(
            "Incomplete search export for %s after %d attempts (timedOut=%s, failedShards=%d)"
                .formatted(index, attempt, response.timedOut(), failedShards));
      }
      LOG.warn(
          "Incomplete search export response for {} (timedOut={}, failedShards={}); retrying ({}/{})",
          index,
          response.timedOut(),
          failedShards,
          attempt,
          EXPORT_SEARCH_MAX_ATTEMPTS);
      waitBeforeExportRetry(attempt, index);
    }
    throw new IllegalStateException("Export search retry loop terminated unexpectedly");
  }

  private static void waitBeforeExportRetry(int attempt, String index) throws IOException {
    try {
      Thread.sleep(EXPORT_SEARCH_RETRY_DELAY_MILLIS * attempt);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while retrying search export for " + index, ex);
    }
  }

  private void appendDeterministicTiebreak(
      ElasticSearchRequestBuilder requestBuilder, String sortField) {
    if (!sortField.equalsIgnoreCase(SORT_FIELD_NAME_KEYWORD)) {
      requestBuilder.sort(SORT_FIELD_NAME_KEYWORD, SortOrder.Asc, SORT_TYPE_KEYWORD);
    }
    if (!sortField.equalsIgnoreCase(SORT_FIELD_ID_KEYWORD)) {
      requestBuilder.sort(SORT_FIELD_ID_KEYWORD, SortOrder.Asc, SORT_TYPE_KEYWORD);
    }
  }

  private ElasticSearchRequestBuilder buildSearchRequestBuilder(
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext,
      SearchSettings searchSettings,
      String clusterAlias,
      boolean listsMemoryAnchors)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException("Elasticsearch client is not available");
    }

    String indexName = Entity.getSearchRepository().getIndexNameWithoutAlias(request.getIndex());
    ElasticSearchSourceBuilderFactory searchBuilderFactory =
        new ElasticSearchSourceBuilderFactory(
            searchSettings,
            PrivateSearchFields.matchesPrivateFields(subjectContext, request.getIndex()));

    ElasticSearchRequestBuilder requestBuilder =
        searchBuilderFactory.getSearchSourceBuilderV2(
            request.getIndex(),
            request.getQuery(),
            request.getFrom(),
            request.getSize(),
            request.getExplain(),
            request.getIncludeAggregations() != null ? request.getIncludeAggregations() : true);
    if (Boolean.FALSE.equals(request.getIncludeHighlights())) {
      requestBuilder.highlighter(null);
    }

    requestBuilder.preference(SearchUtils.searchPreferenceFor(subjectContext));

    LOG.debug(
        "Elasticsearch query for index '{}' with sanitized query '{}': {}",
        request.getIndex(),
        request.getQuery(),
        requestBuilder.query());

    // Apply RBAC query
    applyMemoryVisibilityAndQueryFilter(
        request, subjectContext, requestBuilder, listsMemoryAnchors);

    // Apply post filter
    if (!nullOrEmpty(request.getPostFilter())) {
      try {
        String postFilterToProcess = EsUtils.parseJsonQuery(request.getPostFilter());
        Query postFilterQuery = Query.of(q -> q.withJson(new StringReader(postFilterToProcess)));
        requestBuilder.postFilter(postFilterQuery);
      } catch (Exception ex) {
        LOG.warn("Error parsing post_filter from query parameters, ignoring filter", ex);
      }
    }

    // Handle search_after for pagination
    if (!nullOrEmpty(request.getSearchAfter())) {
      List<String> searchAfterValues =
          request.getSearchAfter().stream().map(String::valueOf).collect(Collectors.toList());
      requestBuilder.searchAfter(searchAfterValues);
    }

    applyDeletedFilter(requestBuilder, request, indexName);

    // Handle sorting — always append a deterministic tiebreaker so equal-ranked docs order
    // identically across shards/replicas; without it the same query bounces between copies.
    if (!Boolean.TRUE.equals(request.getIsHierarchy())) {
      if (!nullOrEmpty(request.getSortFieldParam())) {
        String sortField =
            SearchSourceBuilderFactory.resolveFieldForSortOrAggregation(
                request.getSortFieldParam());
        String sortTypeCapitalized =
            request.getSortOrder().substring(0, 1).toUpperCase()
                + request.getSortOrder().substring(1).toLowerCase();
        SortOrder sortOrder = SortOrder.valueOf(sortTypeCapitalized);

        if (!sortField.equalsIgnoreCase(SORT_FIELD_SCORE)) {
          boolean isKeywordField =
              sortField.endsWith(".keyword")
                  || SearchSourceBuilderFactory.KEYWORD_SORT_FIELDS.contains(sortField);
          requestBuilder.sort(sortField, sortOrder, isKeywordField ? SORT_TYPE_KEYWORD : "integer");
        } else {
          requestBuilder.sort(sortField, sortOrder, null);
        }
        appendDeterministicTiebreak(requestBuilder, sortField);
      } else {
        requestBuilder.sort(SORT_FIELD_SCORE, SortOrder.Desc, null);
        appendDeterministicTiebreak(requestBuilder, SORT_FIELD_SCORE);
      }
    }

    // Build hierarchy query if needed
    if (Boolean.TRUE.equals(request.getIsHierarchy())) {
      requestBuilder = buildHierarchyQuery(request, requestBuilder, clusterAlias, subjectContext);
    }

    // Handle fetch source; a fetched source never carries a field the caller may not read
    String[] includeFields = toArrayOrNull(request.getIncludeSourceFields());
    String[] excludeFields =
        toArrayOrNull(
            PrivateSearchFields.sourceExcludes(
                subjectContext, request.getIndex(), request.getExcludeSourceFields()));

    if (Boolean.FALSE.equals(request.getFetchSource())
        && includeFields == null
        && nullOrEmpty(request.getExcludeSourceFields())) {
      requestBuilder.fetchSource(false);
    } else if (Boolean.TRUE.equals(request.getFetchSource())
        || includeFields != null
        || excludeFields != null) {
      requestBuilder.fetchSource(includeFields, excludeFields);
    }

    // Handle track total hits
    if (Boolean.TRUE.equals(request.getTrackTotalHits())) {
      requestBuilder.trackTotalHits(true);
    } else {
      requestBuilder.trackTotalHitsUpTo(MAX_RESULT_HITS);
    }

    requestBuilder.timeout("30s");
    return requestBuilder;
  }

  private static SearchException buildSearchException(ElasticsearchException e) {
    return SearchEngineErrors.searchFailure(e.status(), e.getMessage(), rootCauses(e.error()));
  }

  private static List<String> rootCauses(ErrorCause error) {
    if (error == null || error.rootCause() == null) {
      return List.of();
    }
    return error.rootCause().stream().map(c -> c.type() + ": " + c.reason()).toList();
  }

  private ElasticSearchRequestBuilder buildHierarchyQuery(
      org.openmetadata.schema.search.SearchRequest request,
      ElasticSearchRequestBuilder requestBuilder,
      String clusterAlias,
      SubjectContext subjectContext)
      throws IOException {

    String indexName = request.getIndex();
    String glossaryTermIndex =
        Entity.getSearchRepository().getIndexMapping(GLOSSARY_TERM).getIndexName(clusterAlias);
    String glossaryTermAlias =
        Entity.getSearchRepository().getIndexMapping(GLOSSARY_TERM).getAlias(clusterAlias);
    String domainIndex =
        Entity.getSearchRepository().getIndexMapping(DOMAIN).getIndexName(clusterAlias);
    String domainAlias =
        Entity.getSearchRepository().getIndexMapping(DOMAIN).getAlias(clusterAlias);

    Query existingQuery = requestBuilder.query();
    org.openmetadata.service.search.elasticsearch.ElasticQueryBuilder.BoolQueryBuilder
        baseQueryBuilder =
            org.openmetadata.service.search.elasticsearch.ElasticQueryBuilder.boolQuery()
                .should(existingQuery)
                .should(
                    Query.of(
                        q ->
                            q.matchPhrase(
                                mp -> mp.field("fullyQualifiedName").query(request.getQuery()))))
                .should(
                    Query.of(q -> q.matchPhrase(mp -> mp.field("name").query(request.getQuery()))))
                .should(
                    Query.of(
                        q ->
                            q.matchPhrase(
                                mp -> mp.field("displayName").query(request.getQuery()))));

    if (indexName.equalsIgnoreCase(glossaryTermIndex)
        || indexName.equalsIgnoreCase(glossaryTermAlias)) {
      baseQueryBuilder
          .should(
              Query.of(
                  q ->
                      q.matchPhrase(
                          mp -> mp.field("glossary.fullyQualifiedName").query(request.getQuery()))))
          .should(
              Query.of(
                  q ->
                      q.matchPhrase(
                          mp -> mp.field("glossary.displayName").query(request.getQuery()))))
          .must(Query.of(q -> q.match(m -> m.field("entityStatus").query("Approved"))));
    } else if (indexName.equalsIgnoreCase(domainIndex) || indexName.equalsIgnoreCase(domainAlias)) {
      baseQueryBuilder
          .should(
              Query.of(
                  q ->
                      q.matchPhrase(
                          mp -> mp.field("parent.fullyQualifiedName").query(request.getQuery()))))
          .should(
              Query.of(
                  q ->
                      q.matchPhrase(
                          mp -> mp.field("parent.displayName").query(request.getQuery()))));
    }

    baseQueryBuilder.minimumShouldMatch(1);
    // The subject's visibility filter was ANDed into the query this rewrite has just demoted to a
    // should clause, where minimumShouldMatch(1) lets a name/displayName phrase match satisfy the
    // query without it. Re-AND the memory guard so hierarchy search cannot become a bypass.
    Query originalQuery =
        restrictToOrgWideMemories(
            hierarchyConstrained(baseQueryBuilder.build(), request, subjectContext));
    requestBuilder.query(originalQuery);

    // Add fqnParts aggregation to fetch parent terms
    requestBuilder.aggregation(
        "fqnParts_agg", Aggregation.of(a -> a.terms(t -> t.field("fqnParts").size(1000))));

    // Execute search to get aggregations for parent terms
    SearchRequest searchRequest = requestBuilder.build(request.getIndex());
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }

    if (searchResponse.aggregations() != null
        && searchResponse.aggregations().containsKey("fqnParts_agg")) {
      Aggregate parentTermsAgg = searchResponse.aggregations().get("fqnParts_agg");
      if (parentTermsAgg.isSterms()
          && !parentTermsAgg.sterms().buckets().array().isEmpty()
          && !request.getQuery().equals("*")) {

        List<Query> parentTermQueries = new ArrayList<>();
        for (StringTermsBucket bucket : parentTermsAgg.sterms().buckets().array()) {
          String fqnPart = bucket.key().stringValue();
          Query matchQuery =
              Query.of(qt -> qt.match(m -> m.field("fullyQualifiedName").query(fqnPart)));
          parentTermQueries.add(matchQuery);
        }

        // Combine the original query with parent term queries to preserve relevance scores
        Query combinedQuery =
            Query.of(
                q ->
                    q.bool(
                        b -> {
                          // Add the original query as a should clause to preserve high scores
                          b.should(originalQuery);
                          // Add parent term queries as should clauses to fetch hierarchy
                          Query parentTerms =
                              indexName.equalsIgnoreCase(glossaryTermIndex)
                                      || indexName.equalsIgnoreCase(glossaryTermAlias)
                                  ? withZeroScore(parentTermQueries)
                                  : Query.of(
                                      pq ->
                                          pq.bool(
                                              pb ->
                                                  pb.should(parentTermQueries)
                                                      .minimumShouldMatch("1")));
                          b.should(hierarchyConstrained(parentTerms, request, subjectContext));
                          if (indexName.equalsIgnoreCase(glossaryTermIndex)) {
                            b.must(m -> m.match(ma -> ma.field("entityStatus").query("Approved")));
                          }
                          b.minimumShouldMatch("1");
                          return b;
                        }));
        requestBuilder.query(combinedQuery);
      }
    }

    // Add sorting by score first for relevance, then by fullyQualifiedName for consistent hierarchy
    // ordering
    requestBuilder.sort(SORT_FIELD_SCORE, SortOrder.Desc, null);
    requestBuilder.sort("fullyQualifiedName", SortOrder.Asc, SORT_TYPE_KEYWORD);

    return requestBuilder;
  }

  private List<?> buildSearchHierarchy(
      org.openmetadata.schema.search.SearchRequest request,
      SearchResponse<JsonData> searchResponse,
      String clusterAlias,
      SubjectContext subjectContext) {
    List<?> response = new ArrayList<>();

    String indexName = request.getIndex();
    String glossaryTermIndex =
        Entity.getSearchRepository().getIndexMapping(GLOSSARY_TERM).getIndexName(clusterAlias);
    String glossaryTermAlias =
        Entity.getSearchRepository().getIndexMapping(GLOSSARY_TERM).getAlias(clusterAlias);
    String domainIndex =
        Entity.getSearchRepository().getIndexMapping(DOMAIN).getIndexName(clusterAlias);
    String domainAlias =
        Entity.getSearchRepository().getIndexMapping(DOMAIN).getAlias(clusterAlias);

    if (indexName.equalsIgnoreCase(glossaryTermIndex)
        || indexName.equalsIgnoreCase(glossaryTermAlias)) {
      response = buildGlossaryTermSearchHierarchy(request, searchResponse, subjectContext);
    } else if (indexName.equalsIgnoreCase(domainIndex) || indexName.equalsIgnoreCase(domainAlias)) {
      response = buildDomainSearchHierarchy(searchResponse);
    }
    return response;
  }

  private List<EntityHierarchy> buildGlossaryTermSearchHierarchy(
      org.openmetadata.schema.search.SearchRequest request,
      SearchResponse<JsonData> searchResponse,
      SubjectContext subjectContext) {
    Map<String, EntityHierarchy> termMap = new LinkedHashMap<>();
    Map<String, EntityHierarchy> rootTerms = new LinkedHashMap<>();

    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() == null) continue;

      String jsonSource = hit.source().toJson().toString();

      EntityHierarchy term = JsonUtils.readValue(jsonSource, EntityHierarchy.class);
      EntityHierarchy glossaryInfo =
          JsonUtils.readTree(jsonSource).path("glossary").isMissingNode()
              ? null
              : JsonUtils.convertValue(
                  JsonUtils.readTree(jsonSource).path("glossary"), EntityHierarchy.class);

      if (glossaryInfo != null) {
        rootTerms.putIfAbsent(glossaryInfo.getFullyQualifiedName(), glossaryInfo);
      }

      term.setChildren(new ArrayList<>());
      termMap.putIfAbsent(term.getFullyQualifiedName(), term);
    }

    addMissingParents(request, termMap, subjectContext);
    termMap.putAll(rootTerms);

    termMap
        .values()
        .forEach(
            term -> {
              String parentFQN = getParentFQN(term.getFullyQualifiedName());
              String termFQN = term.getFullyQualifiedName();

              if (parentFQN != null && termMap.containsKey(parentFQN)) {
                EntityHierarchy parentTerm = termMap.get(parentFQN);
                List<EntityHierarchy> children = parentTerm.getChildren();
                children.removeIf(
                    child -> child.getFullyQualifiedName().equals(term.getFullyQualifiedName()));
                children.add(term);
                parentTerm.setChildren(children);
              } else {
                if (rootTerms.containsKey(termFQN)) {
                  EntityHierarchy rootTerm = rootTerms.get(termFQN);
                  rootTerm.setChildren(term.getChildren());
                }
              }
            });

    return new ArrayList<>(rootTerms.values());
  }

  // Parents only draw the tree, so they must not take page slots from real matches (the ones that
  // miss the page are fetched by addMissingParents)
  private static Query withZeroScore(List<Query> parentTermQueries) {
    return Query.of(
        q ->
            q.constantScore(
                c ->
                    c.filter(f -> f.bool(b -> b.should(parentTermQueries).minimumShouldMatch("1")))
                        .boost(0f)));
  }

  /**
   * The hierarchy rewrite folds the caller's query, which carried their access policies and deleted
   * flag, into one should clause among name matches, so those are applied again around each query it
   * builds. The caller's query_filter is not: it is their own filter, never an access control, and
   * the navbar sends its selected domain through it, which would leave the domain picker unable to
   * find any other domain. A policy that yields no filter matches nothing.
   */
  private Query hierarchyConstrained(
      Query query,
      org.openmetadata.schema.search.SearchRequest request,
      SubjectContext subjectContext) {
    List<Query> filters = new ArrayList<>();
    if (!nullOrEmpty(request.getDeleted())) {
      filters.add(
          Query.of(
              q -> q.term(t -> t.field("deleted").value(FieldValue.of(request.getDeleted())))));
    }
    Query filtered =
        filters.isEmpty() ? query : Query.of(q -> q.bool(b -> b.must(query).filter(filters)));
    return ElasticRbacQueries.withAccessPolicies(filtered, subjectContext, rbacConditionEvaluator);
  }

  // A hit whose parent ranked below the page cut would otherwise be dropped from the tree
  private void addMissingParents(
      org.openmetadata.schema.search.SearchRequest request,
      Map<String, EntityHierarchy> termMap,
      SubjectContext subjectContext) {
    List<FieldValue> missing =
        termMap.keySet().stream()
            .flatMap(fqn -> parentTermFqns(fqn).stream())
            .filter(fqn -> !termMap.containsKey(fqn))
            .distinct()
            .map(FieldValue::of)
            .toList();
    if (!missing.isEmpty()) {
      for (EntityHierarchy parent : fetchApprovedTermsByFqn(request, missing, subjectContext)) {
        parent.setChildren(new ArrayList<>());
        termMap.putIfAbsent(parent.getFullyQualifiedName(), parent);
      }
    }
  }

  private List<EntityHierarchy> fetchApprovedTermsByFqn(
      org.openmetadata.schema.search.SearchRequest request,
      List<FieldValue> fqns,
      SubjectContext subjectContext) {
    Query byFqn =
        Query.of(q -> q.terms(t -> t.field("fullyQualifiedName").terms(tv -> tv.value(fqns))));
    Query approved = Query.of(q -> q.match(m -> m.field("entityStatus").query("Approved")));
    Query parents =
        hierarchyConstrained(
            Query.of(q -> q.bool(b -> b.filter(List.of(byFqn, approved)))),
            request,
            subjectContext);
    try {
      return client
          .search(s -> s.index(request.getIndex()).size(fqns.size()).query(parents), JsonData.class)
          .hits()
          .hits()
          .stream()
          .filter(hit -> hit.source() != null)
          .map(hit -> JsonUtils.readValue(hit.source().toJson().toString(), EntityHierarchy.class))
          .toList();
    } catch (IOException | ElasticsearchException e) {
      LOG.warn("Could not fetch parent glossary terms for the search hierarchy", e);
      return List.of();
    }
  }

  // Term-level parents only: the glossary (single-part FQN) is the root and comes from each hit
  private static List<String> parentTermFqns(String fqn) {
    List<String> parents = new ArrayList<>();
    for (String parent = getParentFQN(fqn);
        parent != null && getParentFQN(parent) != null;
        parent = getParentFQN(parent)) {
      parents.add(parent);
    }
    return parents;
  }

  private List<EntityHierarchy> buildDomainSearchHierarchy(
      SearchResponse<JsonData> searchResponse) {
    Map<String, EntityHierarchy> entityHierarchyMap =
        searchResponse.hits().hits().stream()
            .filter(hit -> hit.source() != null)
            .map(
                hit -> JsonUtils.readValue(hit.source().toJson().toString(), EntityHierarchy.class))
            .collect(
                Collectors.toMap(
                    EntityHierarchy::getFullyQualifiedName,
                    entity -> {
                      entity.setChildren(new ArrayList<>());
                      return entity;
                    },
                    (existing, replacement) -> existing,
                    LinkedHashMap::new));

    List<EntityHierarchy> rootDomains = new ArrayList<>();

    entityHierarchyMap
        .values()
        .forEach(
            entity -> {
              String parentFqn = getParentFQN(entity.getFullyQualifiedName());
              EntityHierarchy parentEntity = entityHierarchyMap.get(parentFqn);
              if (parentEntity != null) {
                parentEntity.getChildren().add(entity);
              } else {
                rootDomains.add(entity);
              }
            });

    return rootDomains;
  }

  /**
   * Answers an NLQ request that could not be translated with the regular keyword search, so it gets
   * the configured fields, boosts, filters and clause budget of /search/query.
   */
  private Response fallbackToBasicSearch(
      org.openmetadata.schema.search.SearchRequest request, SubjectContext subjectContext) {
    try {
      LOG.debug("Falling back to keyword search for NLQ: {}", request.getQuery());
      return search(request, subjectContext);
    } catch (Exception e) {
      LOG.error("Error in fallback search: {}", e.getMessage(), e);
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
          .entity(String.format("Failed to execute natural language search: %s", e.getMessage()))
          .build();
    }
  }

  private Map<String, Object> searchEntityRelationshipInternal(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    Map<String, Object> responseMap = new HashMap<>();
    Set<Map<String, Object>> edges = new HashSet<>();
    Set<Map<String, Object>> nodes = new HashSet<>();

    Query query =
        Query.of(
            q ->
                q.term(
                    t ->
                        t.field("fullyQualifiedName")
                            .value(es.co.elastic.clients.elasticsearch._types.FieldValue.of(fqn))));

    SearchRequest searchRequest =
        SearchRequest.of(
            s ->
                s.index(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS))
                    .query(restrictToOrgWideMemories(query))
                    .size(1000));

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }

    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() != null) {
        Map<String, Object> tempMap = new HashMap<>(EsUtils.jsonDataToMap(hit.source()));
        tempMap.keySet().removeAll(FIELDS_TO_REMOVE);
        responseMap.put("entity", tempMap);
      }
    }
    getEntityRelationship(
        fqn,
        downstreamDepth,
        edges,
        nodes,
        queryFilter,
        ENTITY_RELATIONSHIP_DIRECTION_ENTITY,
        deleted);
    getEntityRelationship(
        fqn,
        upstreamDepth,
        edges,
        nodes,
        queryFilter,
        ENTITY_RELATIONSHIP_DIRECTION_RELATED_ENTITY,
        deleted);
    responseMap.put("edges", edges);
    responseMap.put("nodes", nodes);
    return responseMap;
  }

  private Map<String, Object> searchSchemaEntityRelationshipInternal(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    Map<String, Object> responseMap = new HashMap<>();
    Set<Map<String, Object>> edges = new HashSet<>();
    Set<Map<String, Object>> nodes = new HashSet<>();

    Query query =
        Query.of(q -> q.term(t -> t.field("fullyQualifiedName").value(FieldValue.of(fqn))));

    SearchRequest searchRequest =
        SearchRequest.of(
            s ->
                s.index(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS))
                    .query(restrictToOrgWideMemories(query))
                    .size(1000));

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }

    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() != null) {
        Map<String, Object> tempMap = new HashMap<>(EsUtils.jsonDataToMap(hit.source()));
        tempMap.keySet().removeAll(FIELDS_TO_REMOVE);
        responseMap.put("entity", tempMap);
      }
    }
    TableRepository repository = (TableRepository) Entity.getEntityRepository(TABLE);
    ListFilter filter = new ListFilter(Include.NON_DELETED).addQueryParam("databaseSchema", fqn);
    List<Table> tables =
        repository.listAll(repository.getFields("tableConstraints, displayName, owners"), filter);
    for (Table table : tables) {
      getEntityRelationship(
          table.getFullyQualifiedName(),
          downstreamDepth,
          edges,
          nodes,
          queryFilter,
          ENTITY_RELATIONSHIP_DIRECTION_ENTITY,
          deleted);
      getEntityRelationship(
          table.getFullyQualifiedName(),
          upstreamDepth,
          edges,
          nodes,
          queryFilter,
          ENTITY_RELATIONSHIP_DIRECTION_RELATED_ENTITY,
          deleted);
    }
    // Add the remaining tables from the list into the nodes
    // These will the one's that do not have any entity relationship
    for (Table table : tables) {
      boolean tablePresent = false;
      for (Map<String, Object> node : nodes) {
        if (table.getId().toString().equals(node.get("id"))) {
          tablePresent = true;
          break;
        }
      }
      if (!tablePresent) {
        HashMap<String, Object> tableMap = new HashMap<>(JsonUtils.getMap(table));
        tableMap.keySet().removeAll(FIELDS_TO_REMOVE_ENTITY_RELATIONSHIP);
        tableMap.put("entityType", "table");
        nodes.add(tableMap);
      }
    }

    responseMap.put("edges", edges);
    responseMap.put("nodes", nodes);
    return responseMap;
  }

  private void getEntityRelationship(
      String fqn,
      int depth,
      Set<Map<String, Object>> edges,
      Set<Map<String, Object>> nodes,
      String queryFilter,
      String direction,
      boolean deleted)
      throws IOException {
    if (depth <= 0) {
      return;
    }

    Query directionQuery =
        Query.of(
            q ->
                q.term(
                    t ->
                        t.field(direction)
                            .value(
                                es.co.elastic.clients.elasticsearch._types.FieldValue.of(
                                    FullyQualifiedName.buildHash(fqn)))));

    Query mainQuery = directionQuery;
    if (!CommonUtil.nullOrEmpty(deleted)) {
      Query deletedQuery =
          Query.of(q -> q.term(t -> t.field("deleted").value(FieldValue.of(deleted))));
      mainQuery = Query.of(q -> q.bool(b -> b.must(directionQuery).must(deletedQuery)));
    }

    if (!nullOrEmpty(queryFilter) && !queryFilter.equals("{}")) {
      try {
        String queryToProcess = EsUtils.parseJsonQuery(queryFilter);
        Query filterQuery = Query.of(q -> q.withJson(new java.io.StringReader(queryToProcess)));
        Query finalMainQueryTemp = mainQuery;
        mainQuery = Query.of(q -> q.bool(b -> b.must(finalMainQueryTemp).filter(filterQuery)));
      } catch (Exception ex) {
        LOG.warn("Error parsing query_filter from query parameters, ignoring filter", ex);
      }
    }

    Query finalMainQuery = mainQuery;
    SearchRequest searchRequest =
        SearchRequest.of(
            s ->
                s.index(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS))
                    .query(restrictToOrgWideMemories(finalMainQuery))
                    .size(1000));

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }

    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() == null) {
        continue;
      }
      Map<String, Object> sourceAsMap = EsUtils.jsonDataToMap(hit.source());
      List<Map<String, Object>> entityRelationship =
          (List<Map<String, Object>>) sourceAsMap.get("entityRelationship");
      if (entityRelationship == null) {
        continue;
      }
      HashMap<String, Object> tempMap = new HashMap<>(sourceAsMap);
      tempMap.keySet().removeAll(FIELDS_TO_REMOVE_ENTITY_RELATIONSHIP);
      nodes.add(tempMap);
      for (Map<String, Object> er : entityRelationship) {
        Map<String, String> entity = (HashMap<String, String>) er.get("entity");
        Map<String, String> relatedEntity = (HashMap<String, String>) er.get("relatedEntity");
        if (direction.equalsIgnoreCase(ENTITY_RELATIONSHIP_DIRECTION_ENTITY)) {
          if (!edges.contains(er) && entity.get("fqn").equals(fqn)) {
            edges.add(er);
            getEntityRelationship(
                relatedEntity.get("fqn"), depth - 1, edges, nodes, queryFilter, direction, deleted);
          }
        } else {
          if (!edges.contains(er) && relatedEntity.get("fqn").equals(fqn)) {
            edges.add(er);
            getEntityRelationship(
                entity.get("fqn"), depth - 1, edges, nodes, queryFilter, direction, deleted);
          }
        }
      }
    }
  }
}
