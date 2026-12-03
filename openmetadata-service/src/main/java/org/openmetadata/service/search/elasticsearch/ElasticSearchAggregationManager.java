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
import java.util.ArrayList;
import java.util.Collections;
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
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.SearchSourceBuilderFactory;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.elasticsearch.aggregations.ElasticAggregationsBuilder;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;

@Slf4j
public class ElasticSearchAggregationManager implements AggregationManagementClient {
  private static final String MATCH_ALL_TEXT = "*";
  private static final String DEFAULT_TIMEOUT = "30s";

  private final ElasticsearchClient client;
  private final boolean isClientAvailable;
  private final ObjectMapper mapper;
  private final RBACConditionEvaluator rbacConditionEvaluator;

  public ElasticSearchAggregationManager(ElasticsearchClient client) {
    this(client, null);
  }

  public ElasticSearchAggregationManager(
      ElasticsearchClient client, RBACConditionEvaluator rbacConditionEvaluator) {
    this.client = client;
    this.isClientAvailable = client != null;
    this.rbacConditionEvaluator = rbacConditionEvaluator;
    this.mapper = new ObjectMapper();
  }

  @Override
  public Response aggregate(AggregationRequest request, AccessScope scope) throws IOException {
    ReadOperation.Aggregate op = new ReadOperation.Aggregate(request);
    return executeAggregate(op, policyFor(scope, op));
  }

  @Override
  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata, AccessScope scope)
      throws IOException {
    ReadOperation.GenericAggregate op =
        new ReadOperation.GenericAggregate(query, index, aggregationMetadata);
    return executeGenericAggregate(op, policyFor(scope, op));
  }

  @Override
  public JsonObject aggregate(
      String query,
      String index,
      SearchAggregation searchAggregation,
      String filter,
      AccessScope scope)
      throws IOException {
    ReadOperation.RawAggregate op =
        new ReadOperation.RawAggregate(query, index, searchAggregation, filter);
    return executeRawAggregate(op, policyFor(scope, op));
  }

  @Override
  public Response getEntityTypeCounts(
      org.openmetadata.schema.search.SearchRequest request, String index, AccessScope scope)
      throws IOException {
    ReadOperation.CountByType op = new ReadOperation.CountByType(request, index);
    return executeCountByType(op, policyFor(scope, op));
  }

  Response executeAggregate(ReadOperation.Aggregate operation, ReadPolicy policy)
      throws IOException {
    requireClientAvailable();
    AggregationRequest request = operation.request();
    try {
      String indexName = Entity.getSearchRepository().getIndexOrAliasName(request.getIndex());
      String aggregationField =
          SearchSourceBuilderFactory.resolveFieldForSortOrAggregation(request.getFieldName());
      if (aggregationField == null || aggregationField.isBlank()) {
        throw new IllegalArgumentException("Aggregation field (fieldName) cannot be null or empty");
      }
      Query query = buildAggregationQuery(indexName, request);
      int bucketSize = request.getSize();
      String includeValue = request.getFieldValue().toLowerCase();
      boolean isSearchPattern = SearchUtils.isBestMatchSearchPattern(includeValue);
      List<String> sourceExcludes = new ArrayList<>(policy.hiddenFields());
      Map<String, Aggregation> aggregations =
          isSearchPattern
              ? bestMatchAggregations(
                  aggregationField, includeValue, bucketSize, request, sourceExcludes)
              : Map.of(
                  aggregationField,
                  buildSingleAgg(
                      aggregationField, includeValue, bucketSize, request, sourceExcludes));

      SearchRequest searchRequest =
          new SearchRequest.Builder()
              .index(indexName)
              .query(ElasticRbacQueries.applyPolicy(query, policy))
              .aggregations(aggregations)
              .size(0)
              .timeout(DEFAULT_TIMEOUT)
              .build();
      SearchResponse<JsonData> searchResponse = executeTimedSearch(searchRequest);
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

  DataQualityReport executeGenericAggregate(
      ReadOperation.GenericAggregate operation, ReadPolicy policy) throws IOException {
    requireClientAvailable();
    try {
      SearchAggregation safeAggregation =
          FieldVisibility.withTopHitsExcludes(policy.hiddenFields(), operation.aggregation());
      List<String> sourceExcludes = new ArrayList<>(policy.hiddenFields());
      Map<String, Aggregation> aggregations =
          new ElasticAggregationsBuilder(client._transport().jsonpMapper(), sourceExcludes)
              .buildAggregations(safeAggregation.getAggregationTree());
      String indexName = Entity.getSearchRepository().getIndexOrAliasName(operation.index());
      Query parsedQuery = parseTextOrJsonQuery(indexName, operation.query());

      SearchRequest searchRequest =
          new SearchRequest.Builder()
              .index(indexName)
              .query(ElasticRbacQueries.applyPolicy(parsedQuery, policy))
              .aggregations(aggregations)
              .size(0)
              .timeout(DEFAULT_TIMEOUT)
              .build();
      SearchResponse<JsonData> searchResponse = executeTimedSearch(searchRequest);
      JsonObject jsonResponse =
          JsonUtils.readJson(serializeSearchResponse(searchResponse)).asJsonObject();
      Optional<JsonObject> aggregationResults =
          Optional.ofNullable(jsonResponse.getJsonObject("aggregations"));
      return SearchIndexUtils.parseAggregationResults(
          aggregationResults, operation.aggregation().getAggregationMetadata());
    } catch (Exception e) {
      LOG.error("Failed to execute generic aggregation", e);
      throw new IOException("Failed to execute generic aggregation: " + e.getMessage(), e);
    }
  }

  JsonObject executeRawAggregate(ReadOperation.RawAggregate operation, ReadPolicy policy)
      throws IOException {
    requireClientAvailable();
    JsonObject result = null;
    if (operation.aggregation() != null) {
      try {
        SearchAggregation safeAggregation =
            FieldVisibility.withTopHitsExcludes(policy.hiddenFields(), operation.aggregation());
        List<String> sourceExcludes = new ArrayList<>(policy.hiddenFields());
        Map<String, Aggregation> aggregations =
            new ElasticAggregationsBuilder(client._transport().jsonpMapper(), sourceExcludes)
                .buildAggregations(safeAggregation.getAggregationTree());
        String indexName = Entity.getSearchRepository().getIndexOrAliasName(operation.index());
        Query combinedQuery =
            combineQueryAndFilter(
                parseTextOrJsonQuery(indexName, operation.query()),
                parseFilterQuery(indexName, operation.filter()));

        SearchRequest searchRequest =
            new SearchRequest.Builder()
                .index(indexName)
                .query(ElasticRbacQueries.applyPolicy(combinedQuery, policy))
                .aggregations(aggregations)
                .size(0)
                .timeout(DEFAULT_TIMEOUT)
                .build();
        SearchResponse<JsonData> searchResponse = executeTimedSearch(searchRequest);
        JsonObject jsonResponse =
            JsonUtils.readJson(serializeSearchResponse(searchResponse)).asJsonObject();
        result = jsonResponse.getJsonObject("aggregations");
      } catch (Exception e) {
        LOG.error("Failed to execute aggregation", e);
        throw new IOException("Failed to execute aggregation: " + e.getMessage(), e);
      }
    }
    return result;
  }

  Response executeCountByType(ReadOperation.CountByType operation, ReadPolicy policy)
      throws IOException {
    requireClientAvailable();
    org.openmetadata.schema.search.SearchRequest request = operation.request();
    String index = operation.index();
    try {
      SearchSettings searchSettings =
          SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
      ElasticSearchRequestBuilder requestBuilder =
          new ElasticSearchSourceBuilderFactory(searchSettings)
              .getSearchSourceBuilderV2(
                  index,
                  request.getQuery() != null ? request.getQuery() : MATCH_ALL_TEXT,
                  0,
                  0,
                  false);
      appendCountFilters(request, requestBuilder);
      requestBuilder.query(ElasticRbacQueries.applyPolicy(requestBuilder.query(), policy));
      requestBuilder.auditReportVisibilityResolved();
      requestBuilder.contextMemoryVisibilityResolved();
      requestBuilder.from(0).size(0).trackTotalHits(true);

      String resolvedIndex =
          Entity.getSearchRepository()
              .getIndexOrAliasName(index != null ? index : SearchClient.GLOBAL_SEARCH_ALIAS);
      SearchResponse<JsonData> searchResponse =
          executeTimedSearch(requestBuilder.build(resolvedIndex));
      return Response.status(Response.Status.OK)
          .entity(serializeSearchResponse(searchResponse))
          .build();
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

  private ReadPolicy policyFor(AccessScope scope, ReadOperation<?> op) {
    return new ReadPolicyFactory(rbacConditionEvaluator, FieldVisibility.defaults())
        .forRead(scope, op.index(), op.memoryStatuses(), op.pinnedMemoryAnchors());
  }

  private void requireClientAvailable() throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot perform aggregation.");
      throw new IOException("ElasticSearch client is not available");
    }
  }

  private Query buildAggregationQuery(String indexName, AggregationRequest request)
      throws IOException {
    Query query = null;
    if (!CommonUtil.nullOrEmpty(request.getQuery())) {
      query = parseTextOrJsonQuery(indexName, request.getQuery());
    }
    if (!CommonUtil.nullOrEmpty(request.getQueryText())) {
      Query textQuery = configuredFieldsQuery(indexName, request.getQueryText());
      if (textQuery != null) {
        query = andMust(query, textQuery);
      }
    }
    if (request.getDeleted() != null) {
      Query deletedQuery =
          Query.of(q -> q.term(t -> t.field("deleted").value(request.getDeleted())));
      query = andMust(query, deletedQuery);
    }
    return query;
  }

  private void appendCountFilters(
      org.openmetadata.schema.search.SearchRequest request,
      ElasticSearchRequestBuilder requestBuilder) {
    if (Boolean.TRUE.equals(request.getDeleted())) {
      Query deletedQuery =
          Query.of(q -> q.term(t -> t.field("deleted").value(request.getDeleted())));
      requestBuilder.query(andMust(requestBuilder.query(), deletedQuery));
    }
    if (!CommonUtil.nullOrEmpty(request.getQueryFilter())
        && !"{}".equals(request.getQueryFilter())) {
      try {
        String queryToProcess = EsUtils.parseJsonQuery(request.getQueryFilter());
        Query filter = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
        requestBuilder.query(andMust(requestBuilder.query(), filter));
      } catch (Exception ex) {
        LOG.error(
            "Error parsing query_filter from query parameters, ignoring filter: {}",
            request.getQueryFilter(),
            ex);
      }
    }
  }

  private Query parseTextOrJsonQuery(String indexName, String text) throws IOException {
    Query parsed = null;
    if (text != null) {
      if (text.trim().startsWith("{")) {
        String queryToProcess = extractInnerJsonQuery(text);
        parsed = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
      } else {
        parsed = plainTextQuery(indexName, text);
      }
    }
    return parsed;
  }

  private Query parseFilterQuery(String indexName, String filter) throws IOException {
    Query parsed = null;
    if (!CommonUtil.nullOrEmpty(filter) && !"{}".equals(filter)) {
      parsed = parseTextOrJsonQuery(indexName, filter);
    }
    return parsed;
  }

  private static Query combineQueryAndFilter(Query query, Query filter) {
    Query combined = query;
    if (filter != null) {
      combined =
          query != null
              ? Query.of(q -> q.bool(b -> b.must(query).filter(filter)))
              : Query.of(q -> q.bool(b -> b.filter(filter)));
    }
    return combined;
  }

  private static Query andMust(Query existing, Query added) {
    return existing == null ? added : Query.of(q -> q.bool(b -> b.must(existing).must(added)));
  }

  private static Query plainTextQuery(String index, String text) {
    String indexName = Entity.getSearchRepository().getIndexNameWithoutAlias(index);
    return !MATCH_ALL_TEXT.equals(text.trim()) && SearchUtils.usesDataAssetSearchBuilder(indexName)
        ? configuredFieldsQuery(index, text)
        : Query.of(q -> q.queryString(qs -> qs.query(text)));
  }

  private static Query configuredFieldsQuery(String index, String text) {
    SearchSettings searchSettings =
        SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
    return new ElasticSearchSourceBuilderFactory(searchSettings)
        .getSearchSourceBuilderV2(index, text, 0, 0, false, false)
        .query();
  }

  private String extractInnerJsonQuery(String jsonQuery) throws JsonProcessingException {
    JsonNode rootNode = mapper.readTree(jsonQuery);
    return rootNode.has("query") ? rootNode.get("query").toString() : jsonQuery;
  }

  private SearchResponse<JsonData> executeTimedSearch(SearchRequest searchRequest)
      throws IOException {
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    try {
      return client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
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
    Aggregation agg;
    if (request.getSourceFields() != null && !request.getSourceFields().isEmpty()) {
      List<String> topHitFields = request.getSourceFields();
      int topHitSize = request.getTopHits() != null ? request.getTopHits().getSize() : 10;
      agg =
          Aggregation.of(
              a ->
                  a.terms(
                          t ->
                              t.field(field)
                                  .size(size)
                                  .order(
                                      Collections.singletonList(
                                          NamedValue.of("_key", SortOrder.Asc)))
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
    } else {
      agg =
          Aggregation.of(
              a ->
                  a.terms(
                      t ->
                          t.field(field)
                              .size(size)
                              .order(
                                  Collections.singletonList(NamedValue.of("_key", SortOrder.Asc)))
                              .include(tb -> tb.regexp(includePattern))));
    }
    return agg;
  }

  private String serializeSearchResponse(SearchResponse<JsonData> searchResponse) {
    JsonpMapper jsonpMapper = client._transport().jsonpMapper();
    jakarta.json.spi.JsonProvider provider = jsonpMapper.jsonProvider();
    java.io.StringWriter stringWriter = new java.io.StringWriter();
    jakarta.json.stream.JsonGenerator generator = provider.createGenerator(stringWriter);
    String serialized;
    try {
      searchResponse.serialize(generator, jsonpMapper);
      generator.close();
      serialized = stringWriter.toString();
    } catch (Exception e) {
      LOG.warn("Failed to serialize SearchResponse directly, using fallback", e);
      serialized = serializeSearchResponseFallback(searchResponse, jsonpMapper);
    }
    return serialized;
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
    gen.writeStartArray("hits").writeEnd().writeEnd();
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
}
