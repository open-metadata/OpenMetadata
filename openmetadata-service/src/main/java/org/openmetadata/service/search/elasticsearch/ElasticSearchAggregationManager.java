package org.openmetadata.service.search.elasticsearch;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.SortOrder;
import es.co.elastic.clients.elasticsearch._types.aggregations.Aggregation;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.JsonpMapper;
import es.co.elastic.clients.util.NamedValue;
import io.micrometer.core.instrument.Timer;
import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringReader;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.AggregationManagementClient;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.SearchSourceBuilderFactory;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.elasticsearch.aggregations.ElasticAggregationsBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.AuditReportSearchVisibility;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

@Slf4j
public class ElasticSearchAggregationManager implements AggregationManagementClient {
  private static final ContextMemorySearchVisibility MEMORY_VISIBILITY =
      new ContextMemorySearchVisibility(new ElasticQueryBuilderFactory());
  private static final AuditReportSearchVisibility REPORT_VISIBILITY =
      new AuditReportSearchVisibility(new ElasticQueryBuilderFactory());
  private static final String MATCH_ALL_TEXT = "*";

  private final ElasticsearchClient client;
  private final boolean isClientAvailable;
  private final ObjectMapper mapper;
  private RBACConditionEvaluator rbacConditionEvaluator;

  public ElasticSearchAggregationManager(ElasticsearchClient client) {
    this.client = client;
    this.isClientAvailable = client != null;
    mapper = new ObjectMapper();
  }

  public ElasticSearchAggregationManager(
      ElasticsearchClient client, RBACConditionEvaluator rbacConditionEvaluator) {
    this.client = client;
    this.isClientAvailable = client != null;
    this.rbacConditionEvaluator = rbacConditionEvaluator;
    mapper = new ObjectMapper();
  }

  /**
   * Resolves ContextMemory visibility for {@code subjectContext} so the counts match what that
   * caller sees in the listing. Leaving the request unresolved (no identifiable subject) lets
   * {@code ElasticSearchRequestBuilder#build} apply its org-wide-only default instead.
   */
  private void applyContextMemoryVisibility(
      SubjectContext subjectContext,
      ElasticSearchRequestBuilder requestBuilder,
      String queryFilter) {
    requestBuilder
        .filter(
            ((ElasticQueryBuilder) REPORT_VISIBILITY.buildVisibilityFilter(subjectContext))
                .buildV2())
        .auditReportVisibilityResolved();
    OMQueryBuilder visibilityBuilder =
        MEMORY_VISIBILITY.buildVisibilityFilter(
            subjectContext,
            ContextMemorySearchVisibility.SEARCHABLE_STATUSES,
            ContextMemoryAnchorPins.ofQueryFilters(queryFilter));
    if (visibilityBuilder != null) {
      requestBuilder.filter(((ElasticQueryBuilder) visibilityBuilder).buildV2());
    }
    if (MEMORY_VISIBILITY.isSubjectResolvable(subjectContext)) {
      requestBuilder.contextMemoryVisibilityResolved();
    }
  }

  private Query applyRbacQuery(Query query, SubjectContext subjectContext) {
    return ElasticRbacQueries.withAccessPolicies(query, subjectContext, rbacConditionEvaluator);
  }

  /**
   * ANDs the org-wide-only ContextMemory filter into an aggregation query run without an
   * identifiable subject. Such a query cannot tell whose restricted memory a document is and must
   * fail closed: only memories everyone may read are aggregated. Non-memory documents are
   * unaffected.
   */
  private Query restrictToOrgWideMemories(Query query) {
    Query memoryFilter =
        ((ElasticQueryBuilder) MEMORY_VISIBILITY.buildOrgWideOnlyFilter()).buildV2();
    return query == null
        ? memoryFilter
        : Query.of(q -> q.bool(b -> b.must(query).filter(memoryFilter)));
  }

  /**
   * ANDs the caller's RBAC policy and per-subject ContextMemory visibility into the aggregation
   * query, mirroring {@code ElasticSearchSearchManager#applyRbacCondition}. A {@code null} or exempt
   * subject (admin, or access control disabled) is left unfiltered by RBAC. An identifiable subject
   * gets its own memory visibility filter (admins are limited to searchable statuses only); a
   * {@code null} or unidentifiable subject falls back to the org-wide-only memory filter so the
   * aggregation never leaks private memories.
   */
  private Query applySubjectFilters(Query query, SubjectContext subjectContext) {
    Query rbacFiltered = applyRbacQuery(query, subjectContext);
    OMQueryBuilder visibilityBuilder = MEMORY_VISIBILITY.buildVisibilityFilter(subjectContext);
    if (visibilityBuilder != null) {
      Query memoryFilter = ((ElasticQueryBuilder) visibilityBuilder).buildV2();
      return rbacFiltered == null
          ? memoryFilter
          : Query.of(q -> q.bool(b -> b.must(rbacFiltered).filter(memoryFilter)));
    }
    return restrictToOrgWideMemories(rbacFiltered);
  }

  /**
   * A bare query_string searches every field in the mapping, which on large data-asset mappings can
   * exceed the cluster's max_clause_count, so data-asset text goes through the configured fields
   * instead. So does text from a caller who may not match on private fields, which every field
   * includes. {@code *} and other indexes keep the bare query_string.
   */
  private static Query plainTextQuery(String index, String text, boolean matchesPrivateFields) {
    String indexName = Entity.getSearchRepository().getIndexNameWithoutAlias(index);
    boolean configuredFields =
        SearchUtils.usesDataAssetSearchBuilder(indexName) || !matchesPrivateFields;
    if (!MATCH_ALL_TEXT.equals(text.trim()) && configuredFields) {
      return configuredFieldsQuery(index, text, matchesPrivateFields);
    }
    return Query.of(q -> q.queryString(qs -> qs.query(text)));
  }

  private static Query configuredFieldsQuery(
      String index, String text, boolean matchesPrivateFields) {
    SearchSettings searchSettings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    return new ElasticSearchSourceBuilderFactory(searchSettings, matchesPrivateFields)
        .getSearchSourceBuilderV2(index, text, 0, 0, false, false)
        .query();
  }

  private String praseJsonQuery(String jsonQuery) throws JsonProcessingException {
    JsonNode rootNode = mapper.readTree(jsonQuery);
    String queryToProcess = jsonQuery;
    try {
      if (rootNode.has("query")) {
        queryToProcess = rootNode.get("query").toString();
      }
    } catch (Exception e) {
      LOG.debug("Query does not contain outer 'query' wrapper, using as-is");
    }
    return queryToProcess;
  }

  @Override
  public Response aggregate(AggregationRequest request) throws IOException {
    return aggregate(request, (SubjectContext) null);
  }

  @Override
  public Response aggregate(AggregationRequest request, SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot perform aggregation.");
      throw new IOException("ElasticSearch client is not available");
    }

    try {
      SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder();

      String indexName = Entity.getSearchRepository().getIndexOrAliasName(request.getIndex());
      searchRequestBuilder.index(indexName);
      boolean matchesPrivateFields =
          PrivateSearchFields.matchesPrivateFields(subjectContext, request.getIndex());

      Query query = null;

      if (request.getQuery() != null && !request.getQuery().isEmpty()) {
        if (request.getQuery().trim().startsWith("{")) {
          try {
            final var queryToProcess = praseJsonQuery(request.getQuery());
            query = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
          } catch (Exception e) {
            LOG.error("Failed to parse JSON query: {}", request.getQuery(), e);
            throw new IOException("Failed to parse JSON query: " + e.getMessage(), e);
          }
        } else {
          query = plainTextQuery(indexName, request.getQuery(), matchesPrivateFields);
        }
      }

      if (!CommonUtil.nullOrEmpty(request.getQueryText())) {
        Query textQuery =
            configuredFieldsQuery(indexName, request.getQueryText(), matchesPrivateFields);
        if (textQuery != null) {
          if (query != null) {
            final Query finalQuery = query;
            query = Query.of(q -> q.bool(b -> b.must(finalQuery).must(textQuery)));
          } else {
            query = textQuery;
          }
        }
      }

      if (request.getDeleted() != null) {
        Query deletedQuery =
            Query.of(q -> q.term(t -> t.field("deleted").value(request.getDeleted())));

        if (query != null) {
          final Query finalQuery = query;
          query = Query.of(q -> q.bool(b -> b.must(finalQuery).must(deletedQuery)));
        } else {
          query = deletedQuery;
        }
      }

      searchRequestBuilder.query(applySubjectFilters(query, subjectContext));

      String aggregationField =
          SearchSourceBuilderFactory.resolveFieldForSortOrAggregation(request.getFieldName());
      if (aggregationField == null || aggregationField.isBlank()) {
        throw new IllegalArgumentException("Aggregation field (fieldName) cannot be null or empty");
      }

      int bucketSize = request.getSize();
      String includeValue = request.getFieldValue().toLowerCase();
      boolean isSearchPattern = SearchUtils.isBestMatchSearchPattern(includeValue);

      List<String> sourceExcludes =
          PrivateSearchFields.sourceExcludes(subjectContext, request.getIndex(), null);
      Map<String, Aggregation> aggregations = new HashMap<>();

      if (isSearchPattern) {
        aggregations.putAll(
            bestMatchAggregations(
                aggregationField, includeValue, bucketSize, request, sourceExcludes));
      } else {
        aggregations.put(
            aggregationField,
            buildSingleAgg(aggregationField, includeValue, bucketSize, request, sourceExcludes));
      }

      searchRequestBuilder.aggregations(aggregations);
      searchRequestBuilder.size(0);
      searchRequestBuilder.timeout("30s");

      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> searchResponse;
      try {
        searchResponse = client.search(searchRequestBuilder.build(), JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      String responseJson = serializeSearchResponse(searchResponse);
      if (isSearchPattern) {
        responseJson =
            SearchUtils.mergeBestMatchAggregations(
                responseJson, aggregationField, bucketSize, mapper);
      }
      return Response.status(Response.Status.OK).entity(responseJson).build();
    } catch (Exception e) {
      LOG.error("Failed to execute aggregation", e);
      throw new IOException("Failed to execute aggregation: " + e.getMessage(), e);
    }
  }

  private Map<String, Aggregation> bestMatchAggregations(
      String field,
      String containsPattern,
      int size,
      AggregationRequest request,
      List<String> sourceExcludes) {
    SearchUtils.BestMatchPatterns patterns =
        SearchUtils.buildBestMatchIncludePatterns(containsPattern);
    return Map.of(
        SearchUtils.exactAggKey(field),
        buildSingleAgg(field, patterns.exact(), 1, request, sourceExcludes),
        SearchUtils.prefixAggKey(field),
        buildSingleAgg(field, patterns.prefix(), size, request, sourceExcludes),
        SearchUtils.containsAggKey(field),
        buildSingleAgg(field, patterns.contains(), size, request, sourceExcludes));
  }

  private Aggregation buildSingleAgg(
      String field,
      String includePattern,
      int size,
      AggregationRequest request,
      List<String> sourceExcludes) {
    if (request.getSourceFields() != null && !request.getSourceFields().isEmpty()) {
      List<String> topHitFields = request.getSourceFields();
      int topHitSize = request.getTopHits() != null ? request.getTopHits().getSize() : 10;
      return Aggregation.of(
          a ->
              a.terms(
                      t ->
                          t.field(field)
                              .size(size)
                              .order(
                                  Collections.singletonList(NamedValue.of("_key", SortOrder.Asc)))
                              .include(tb -> tb.regexp(includePattern)))
                  .aggregations(
                      "top",
                      Aggregation.of(
                          th ->
                              th.topHits(
                                  topHit ->
                                      topHit
                                          .size(topHitSize)
                                          .source(
                                              s ->
                                                  s.filter(
                                                      f ->
                                                          f.includes(topHitFields)
                                                              .excludes(sourceExcludes)))))));
    }
    return Aggregation.of(
        a ->
            a.terms(
                t ->
                    t.field(field)
                        .size(size)
                        .order(Collections.singletonList(NamedValue.of("_key", SortOrder.Asc)))
                        .include(tb -> tb.regexp(includePattern))));
  }

  @Override
  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata) throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot perform aggregation.");
      throw new IOException("ElasticSearch client is not available");
    }

    try {
      ElasticAggregationsBuilder aggregationsBuilder =
          new ElasticAggregationsBuilder(client._transport().jsonpMapper());
      Map<String, Aggregation> aggregations =
          aggregationsBuilder.buildAggregations(aggregationMetadata.getAggregationTree());

      SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder();
      String indexName = Entity.getSearchRepository().getIndexOrAliasName(index);
      searchRequestBuilder.index(indexName);

      Query parsedQuery = null;
      if (query != null) {
        // Check if query string contains outer "query" wrapper and extract inner query
        if (query.trim().startsWith("{")) {
          final var queryToProcess = praseJsonQuery(query);
          parsedQuery = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
        } else {
          parsedQuery = Query.of(q -> q.queryString(qs -> qs.query(query)));
        }
      }
      searchRequestBuilder.query(restrictToOrgWideMemories(parsedQuery));

      searchRequestBuilder.aggregations(aggregations);
      searchRequestBuilder.size(0);
      searchRequestBuilder.timeout("30s");

      SearchRequest searchRequest = searchRequestBuilder.build();
      LOG.info(
          "Generic Aggregation - Index: {}, Query: {}, Aggregations count: {}",
          indexName,
          query,
          aggregations.size());
      LOG.debug("Generic Aggregation - Full aggregations: {}", aggregations);

      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> searchResponse;
      try {
        searchResponse = client.search(searchRequest, JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      String response = serializeSearchResponse(searchResponse);
      LOG.info(
          "Generic Aggregation - Response hits total: {}",
          searchResponse.hits().total() != null ? searchResponse.hits().total().value() : 0);
      LOG.debug("Generic Aggregation - Full response: {}", response);

      JsonObject jsonResponse = JsonUtils.readJson(response).asJsonObject();
      Optional<JsonObject> aggregationResults =
          Optional.ofNullable(jsonResponse.getJsonObject("aggregations"));
      LOG.info(
          "Generic Aggregation - Aggregation results present: {}", aggregationResults.isPresent());
      aggregationResults.ifPresent(
          jsonObject -> LOG.info("Generic Aggregation - Aggregation results: {}", jsonObject));

      return SearchIndexUtils.parseAggregationResults(
          aggregationResults, aggregationMetadata.getAggregationMetadata());
    } catch (Exception e) {
      LOG.error("Failed to execute generic aggregation", e);
      throw new IOException("Failed to execute generic aggregation: " + e.getMessage(), e);
    }
  }

  @Override
  public DataQualityReport genericAggregation(
      String query,
      String index,
      SearchAggregation aggregationMetadata,
      SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot perform aggregation.");
      throw new IOException("ElasticSearch client is not available");
    }

    try {
      List<String> sourceExcludes = PrivateSearchFields.sourceExcludes(subjectContext, index, null);
      ElasticAggregationsBuilder aggregationsBuilder =
          new ElasticAggregationsBuilder(client._transport().jsonpMapper(), sourceExcludes);
      Map<String, Aggregation> aggregations =
          aggregationsBuilder.buildAggregations(aggregationMetadata.getAggregationTree());

      SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder();
      String indexName = Entity.getSearchRepository().getIndexOrAliasName(index);
      searchRequestBuilder.index(indexName);
      boolean matchesPrivateFields =
          PrivateSearchFields.matchesPrivateFields(subjectContext, index);

      Query parsedQuery = null;
      if (query != null) {
        // Check if query string contains outer "query" wrapper and extract inner query
        if (query.trim().startsWith("{")) {
          final var queryToProcess = praseJsonQuery(query);
          parsedQuery = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
        } else {
          parsedQuery = plainTextQuery(indexName, query, matchesPrivateFields);
        }
      }

      parsedQuery = applyRbacQuery(parsedQuery, subjectContext);

      searchRequestBuilder.query(restrictToOrgWideMemories(parsedQuery));

      searchRequestBuilder.aggregations(aggregations);
      searchRequestBuilder.size(0);
      searchRequestBuilder.timeout("30s");

      SearchRequest searchRequest = searchRequestBuilder.build();
      LOG.info(
          "Generic Aggregation with RBAC - Index: {}, Query: {}, Aggregations count: {}",
          indexName,
          query,
          aggregations.size());
      LOG.debug("Generic Aggregation with RBAC - Full aggregations: {}", aggregations);

      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> searchResponse;
      try {
        searchResponse = client.search(searchRequest, JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      String response = serializeSearchResponse(searchResponse);
      LOG.info(
          "Generic Aggregation with RBAC - Response hits total: {}",
          searchResponse.hits().total() != null ? searchResponse.hits().total().value() : 0);
      LOG.debug("Generic Aggregation with RBAC - Full response: {}", response);

      JsonObject jsonResponse = JsonUtils.readJson(response).asJsonObject();
      Optional<JsonObject> aggregationResults =
          Optional.ofNullable(jsonResponse.getJsonObject("aggregations"));
      LOG.info(
          "Generic Aggregation with RBAC - Aggregation results present: {}",
          aggregationResults.isPresent());
      aggregationResults.ifPresent(
          jsonObject ->
              LOG.info("Generic Aggregation with RBAC - Aggregation results: {}", jsonObject));

      return SearchIndexUtils.parseAggregationResults(
          aggregationResults, aggregationMetadata.getAggregationMetadata());
    } catch (Exception e) {
      LOG.error("Failed to execute generic aggregation with RBAC", e);
      throw new IOException(
          "Failed to execute generic aggregation with RBAC: " + e.getMessage(), e);
    }
  }

  @Override
  public JsonObject aggregate(
      String query, String index, SearchAggregation searchAggregation, String filter)
      throws IOException {
    return aggregate(query, index, searchAggregation, filter, (SubjectContext) null);
  }

  @Override
  public JsonObject aggregate(
      String query,
      String index,
      SearchAggregation searchAggregation,
      String filter,
      SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot perform aggregation.");
      throw new IOException("ElasticSearch client is not available");
    }

    if (searchAggregation == null) {
      return null;
    }

    try {
      List<String> sourceExcludes = PrivateSearchFields.sourceExcludes(subjectContext, index, null);
      ElasticAggregationsBuilder aggregationsBuilder =
          new ElasticAggregationsBuilder(client._transport().jsonpMapper(), sourceExcludes);
      Map<String, Aggregation> aggregations =
          aggregationsBuilder.buildAggregations(searchAggregation.getAggregationTree());

      SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder();
      String indexName = Entity.getSearchRepository().getIndexOrAliasName(index);
      searchRequestBuilder.index(indexName);
      boolean matchesPrivateFields =
          PrivateSearchFields.matchesPrivateFields(subjectContext, index);

      Query parsedQuery = null;
      if (query != null) {
        // Check if query string contains outer "query" wrapper and extract inner query
        if (query.trim().startsWith("{")) {
          final var queryToProcess = praseJsonQuery(query);
          parsedQuery = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
        } else {
          parsedQuery = plainTextQuery(indexName, query, matchesPrivateFields);
        }
      }

      Query filterQuery = null;
      if (filter != null && !filter.isEmpty() && !filter.equals("{}")) {
        // Check if filter string contains outer "query" wrapper and extract inner query
        if (filter.trim().startsWith("{")) {
          final var filterToProcess = praseJsonQuery(filter);
          filterQuery = Query.of(q -> q.withJson(new StringReader(filterToProcess)));
        } else {
          filterQuery = plainTextQuery(indexName, filter, matchesPrivateFields);
        }
      }

      final Query finalParsedQuery = parsedQuery;
      final Query finalFilterQuery = filterQuery;

      Query combinedQuery = finalParsedQuery;
      if (finalFilterQuery != null) {
        combinedQuery =
            finalParsedQuery != null
                ? Query.of(q -> q.bool(b -> b.must(finalParsedQuery).filter(finalFilterQuery)))
                : Query.of(q -> q.bool(b -> b.filter(finalFilterQuery)));
      }
      searchRequestBuilder.query(
          restrictToOrgWideMemories(applyRbacQuery(combinedQuery, subjectContext)));

      searchRequestBuilder.aggregations(aggregations);
      searchRequestBuilder.size(0);
      searchRequestBuilder.timeout("30s");

      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> searchResponse;
      try {
        searchResponse = client.search(searchRequestBuilder.build(), JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      String response = serializeSearchResponse(searchResponse);
      JsonObject jsonResponse = JsonUtils.readJson(response).asJsonObject();
      return jsonResponse.getJsonObject("aggregations");
    } catch (Exception e) {
      LOG.error("Failed to execute aggregation", e);
      throw new IOException("Failed to execute aggregation: " + e.getMessage(), e);
    }
  }

  private String serializeSearchResponse(SearchResponse<JsonData> searchResponse) {
    JsonpMapper jsonpMapper = client._transport().jsonpMapper();
    jakarta.json.spi.JsonProvider provider = jsonpMapper.jsonProvider();
    java.io.StringWriter stringWriter = new java.io.StringWriter();
    jakarta.json.stream.JsonGenerator generator = provider.createGenerator(stringWriter);

    try {
      searchResponse.serialize(generator, jsonpMapper);
      generator.close();
      return stringWriter.toString();
    } catch (Exception e) {
      LOG.warn("Search response serialization failed, using fallback: {}", e.getMessage());
      try {
        generator.close();
      } catch (Exception ignored) {
        // Generator may be in a bad state
      }
    }

    return serializeSearchResponseFallback(searchResponse, jsonpMapper);
  }

  private String serializeSearchResponseFallback(
      SearchResponse<JsonData> searchResponse, JsonpMapper jsonpMapper) {
    jakarta.json.spi.JsonProvider provider = jsonpMapper.jsonProvider();
    java.io.StringWriter sw = new java.io.StringWriter();
    jakarta.json.stream.JsonGenerator gen = provider.createGenerator(sw);

    gen.writeStartObject();
    gen.write("took", searchResponse.took());
    gen.write("timed_out", searchResponse.timedOut());

    gen.writeStartObject("_shards");
    gen.write("total", searchResponse.shards().total().intValue());
    gen.write("successful", searchResponse.shards().successful().intValue());
    gen.write(
        "skipped",
        searchResponse.shards().skipped() != null
            ? searchResponse.shards().skipped().intValue()
            : 0);
    gen.write("failed", searchResponse.shards().failed().intValue());
    gen.writeEnd();

    gen.writeStartObject("hits");
    if (searchResponse.hits().total() != null) {
      gen.writeStartObject("total");
      gen.write("value", searchResponse.hits().total().value());
      gen.write("relation", searchResponse.hits().total().relation().jsonValue());
      gen.writeEnd();
    }
    gen.writeStartArray("hits");
    gen.writeEnd();
    gen.writeEnd();

    if (searchResponse.aggregations() != null && !searchResponse.aggregations().isEmpty()) {
      gen.writeStartObject("aggregations");
      for (var entry : searchResponse.aggregations().entrySet()) {
        gen.writeKey(entry.getKey());
        entry.getValue().serialize(gen, jsonpMapper);
      }
      gen.writeEnd();
    }

    gen.writeEnd();
    gen.close();

    return sw.toString();
  }

  @Override
  public Response getEntityTypeCounts(
      org.openmetadata.schema.search.SearchRequest request, String index) throws IOException {
    return getEntityTypeCounts(request, index, (SubjectContext) null);
  }

  @Override
  public Response getEntityTypeCounts(
      org.openmetadata.schema.search.SearchRequest request,
      String index,
      SubjectContext subjectContext)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot perform get entity type counts");
      throw new IOException("ElasticSearch client is not available");
    }

    try {
      // Get search settings for consistency with other search operations
      SearchSettings searchSettings =
          SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);

      // Build request using the source builder factory for consistency
      ElasticSearchSourceBuilderFactory searchBuilderFactory =
          new ElasticSearchSourceBuilderFactory(searchSettings);
      ElasticSearchRequestBuilder requestBuilder =
          searchBuilderFactory.getSearchSourceBuilderV2(
              index,
              request.getQuery() != null ? request.getQuery() : "*",
              0, // from
              0, // size - we only need aggregations
              false); // explain

      // Apply deleted filter if specified
      if (request.getDeleted() != null && request.getDeleted()) {
        Query currentQuery = requestBuilder.query();
        Query deletedQuery =
            Query.of(q -> q.term(t -> t.field("deleted").value(request.getDeleted())));

        if (currentQuery != null) {
          final Query finalQuery = currentQuery;
          Query combined = Query.of(q -> q.bool(b -> b.must(finalQuery).must(deletedQuery)));
          requestBuilder.query(combined);
        } else {
          requestBuilder.query(deletedQuery);
        }
      }

      // Apply query filter if specified
      if (request.getQueryFilter() != null
          && !request.getQueryFilter().isEmpty()
          && !request.getQueryFilter().equals("{}")) {
        try {
          String queryToProcess = EsUtils.parseJsonQuery(request.getQueryFilter());
          Query filter = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
          Query currentQuery = requestBuilder.query();

          if (currentQuery != null) {
            final Query finalQuery = currentQuery;
            Query combined = Query.of(q -> q.bool(b -> b.must(finalQuery).must(filter)));
            requestBuilder.query(combined);
          } else {
            requestBuilder.query(filter);
          }
        } catch (Exception ex) {
          LOG.error(
              "Error parsing query_filter from query parameters, ignoring filter: {}",
              request.getQueryFilter(),
              ex);
        }
      }

      // Set basic parameters
      requestBuilder.from(0);
      requestBuilder.size(0);
      requestBuilder.trackTotalHits(true);

      // Resolve the index alias properly
      String resolvedIndex =
          Entity.getSearchRepository().getIndexOrAliasName(index != null ? index : "all");

      applyContextMemoryVisibility(subjectContext, requestBuilder, request.getQueryFilter());

      // Build and execute search
      SearchRequest searchRequest = requestBuilder.build(resolvedIndex);
      Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
      SearchResponse<JsonData> searchResponse;
      try {
        searchResponse = client.search(searchRequest, JsonData.class);
      } finally {
        if (searchTimerSample != null) {
          RequestLatencyContext.endSearchOperation(searchTimerSample);
        }
      }

      LOG.info("Entity type counts query for index '{}' (resolved: '{}')", index, resolvedIndex);

      // Serialize response
      String jsonResponse = serializeSearchResponse(searchResponse);
      return Response.status(Response.Status.OK).entity(jsonResponse).build();

    } catch (Exception e) {
      LOG.error(
          "Error executing entity type counts search for index: {}, query: {}",
          index,
          request.getQuery(),
          e);
      throw new SearchException(
          String.format("Failed to get entity type counts: %s", e.getMessage()));
    }
  }
}
