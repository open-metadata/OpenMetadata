package org.openmetadata.service.search.opensearch;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_ENTITY_RELATIONSHIP_KEY;
import static org.openmetadata.service.search.SearchUtils.getLineageDirectionAggregationField;
import static org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder.MAX_SEARCH_HITS;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.util.Pair;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.entityRelationship.EntityRelationshipDirection;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.lineage.MissingLineageEntityException;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.util.LineageUtil;
import os.org.opensearch.client.json.JsonData;
import os.org.opensearch.client.json.jackson.JacksonJsonpMapper;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.opensearch._types.FieldValue;
import os.org.opensearch.client.opensearch._types.OpenSearchException;
import os.org.opensearch.client.opensearch._types.SortOrder;
import os.org.opensearch.client.opensearch._types.aggregations.Aggregation;
import os.org.opensearch.client.opensearch._types.mapping.FieldType;
import os.org.opensearch.client.opensearch._types.mapping.Property;
import os.org.opensearch.client.opensearch._types.query_dsl.BoolQuery;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;
import os.org.opensearch.client.opensearch.core.SearchRequest;
import os.org.opensearch.client.opensearch.core.SearchResponse;
import os.org.opensearch.client.opensearch.core.search.Hit;

@Slf4j
public class OsUtils {
  static final String EMBEDDING_FIELD = "embedding";
  static final String FINGERPRINT_FIELD = "fingerprint";
  private static final List<String> LINEAGE_HIT_SORT_FIELDS =
      List.of("name.keyword", FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD);

  // Keep vectors in _source to avoid prematurely closed readers (opensearch-project/k-NN#3138).
  private static final String VECTOR_INDEX_MAPPING =
      "/elasticsearch/opensearch_vector_index_mapping.json";

  private static final ContextMemorySearchVisibility MEMORY_VISIBILITY =
      new ContextMemorySearchVisibility(new OpenSearchQueryBuilderFactory());

  /**
   * ANDs the org-wide-only ContextMemory filter into a query built on a raw {@code
   * SearchRequest.Builder}. Non-memory documents are unaffected.
   */
  static Query restrictToOrgWideMemories(Query query) {
    Query memoryFilter =
        ((OpenSearchQueryBuilder) MEMORY_VISIBILITY.buildOrgWideOnlyFilter()).buildV2();
    return query == null
        ? memoryFilter
        : Query.of(q -> q.bool(b -> b.must(query).filter(memoryFilter)));
  }

  public static Map<String, Object> jsonDataToMap(JsonData jsonData) {
    try {
      // Convert JsonData to JSON string, then parse it with Jackson
      String jsonString = jsonData.toJson().toString();
      return JsonUtils.readValue(jsonString, new TypeReference<>() {});
    } catch (Exception e) {
      LOG.error("Failed to convert JsonData to Map", e);
      return new HashMap<>();
    }
  }

  public static JsonData toJsonData(String doc) {
    Map<String, Object> docMap;
    try {
      docMap = mapper.readValue(doc, new TypeReference<>() {});
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalArgumentException("Invalid JSON input", e);
    }
    return JsonData.of(docMap, jsonpMapper);
  }

  public static String parseJsonQuery(String jsonQuery) throws JsonProcessingException {
    JsonNode rootNode = mapper.readTree(jsonQuery);
    String queryToProcess = jsonQuery;
    try {
      if (rootNode.has("query")) {
        queryToProcess = rootNode.get("query").toString();
      }
    } catch (Exception e) {
      LOG.debug("Query does not contain outer 'query' wrapper, using as-is");
    }
    return Base64.getEncoder().encodeToString(queryToProcess.getBytes());
  }

  private static final ObjectMapper mapper;
  private static final JacksonJsonpMapper jsonpMapper;

  static {
    mapper = new ObjectMapper();
    jsonpMapper = new JacksonJsonpMapper(mapper);
  }

  public static String getEntityRelationshipAggregationField(
      EntityRelationshipDirection direction) {
    return direction == EntityRelationshipDirection.UPSTREAM
        ? FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD
        : DOWNSTREAM_ENTITY_RELATIONSHIP_KEY;
  }

  /**
   * One page of {@code index}, sorted by name. {@code callerAccess} wraps the whole query, the
   * query filter included, so the offset, the page and the total count the same documents, and a
   * query filter that cannot be parsed never drops it.
   */
  public static SearchResponse<JsonData> searchEntitiesWithLimitOffset(
      os.org.opensearch.client.opensearch.OpenSearchClient client,
      String index,
      String queryFilter,
      int offset,
      int limit,
      boolean deleted,
      UnaryOperator<Query> callerAccess)
      throws IOException {
    Query baseQuery =
        Query.of(
            q ->
                q.term(
                    t ->
                        t.field("deleted")
                            .value(FieldValue.of(!CommonUtil.nullOrEmpty(deleted) && deleted))));

    SearchRequest.Builder searchRequestBuilder =
        new SearchRequest.Builder()
            .index(index)
            .from(offset)
            .size(limit)
            .query(callerAccess.apply(withQueryFilter(baseQuery, queryFilter)))
            .sort(
                s ->
                    s.field(
                        f ->
                            f.field("name.keyword")
                                .order(SortOrder.Asc)
                                .unmappedType(FieldType.Keyword)));

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    try {
      return client.search(
          searchRequestBuilder.build(), os.org.opensearch.client.json.JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
  }

  private static Query withQueryFilter(Query baseQuery, String queryFilter) {
    Query query = baseQuery;
    if (!nullOrEmpty(queryFilter) && !queryFilter.equals("{}")) {
      try {
        Query filterQuery;
        if (queryFilter.trim().startsWith("{")) {
          String queryToProcess = parseJsonQuery(queryFilter);
          filterQuery = Query.of(q -> q.wrapper(w -> w.query(queryToProcess)));
        } else {
          filterQuery = Query.of(q -> q.queryString(qs -> qs.query(queryFilter)));
        }
        query = Query.of(q -> q.bool(b -> b.must(baseQuery).filter(filterQuery)));
      } catch (Exception ex) {
        LOG.warn("Error parsing query_filter from query parameters, ignoring filter", ex);
      }
    }
    return query;
  }

  public static Map<String, Object> searchEREntityByKey(
      OpenSearchClient client,
      EntityRelationshipDirection direction,
      String indexAlias,
      String keyName,
      Pair<String, String> hasToFqnPair,
      List<String> fieldsToRemove)
      throws IOException {
    Map<String, Object> result =
        searchEREntitiesByKey(
            client,
            direction,
            indexAlias,
            keyName,
            Set.of(hasToFqnPair.getLeft()),
            0,
            1,
            fieldsToRemove);
    if (result.size() == 1) {
      return (Map<String, Object>) result.get(hasToFqnPair.getRight());
    } else {
      throw new SearchException(
          String.format(
              "Issue in Search Entity By Key: %s, Value Fqn: %s , Number of Hits: %s",
              keyName, hasToFqnPair.getRight(), result.size()));
    }
  }

  public static Map<String, Object> searchEREntitiesByKey(
      OpenSearchClient client,
      EntityRelationshipDirection direction,
      String indexAlias,
      String keyName,
      Set<String> keyValues,
      int from,
      int size,
      List<String> fieldsToRemove)
      throws IOException {
    Map<String, Object> result = new HashMap<>();
    SearchRequest searchRequest =
        getSearchRequest(
            direction,
            indexAlias,
            null,
            null,
            Map.of(keyName, keyValues),
            from,
            size,
            null,
            null,
            fieldsToRemove);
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
        Map<String, Object> esDoc = jsonDataToMap(hit.source());
        String fqn = esDoc.get(FQN_FIELD).toString();
        result.put(fqn, esDoc);
      }
    }
    return result;
  }

  public static SearchRequest getSearchRequest(
      EntityRelationshipDirection direction,
      String indexAlias,
      String queryFilter,
      String aggName,
      Map<String, Set<String>> keysAndValues,
      int from,
      int size,
      Boolean deleted,
      List<String> fieldsToInclude,
      List<String> fieldsToRemove) {

    String index = Entity.getSearchRepository().getIndexOrAliasName(indexAlias);

    SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder().index(index);

    // Build source filter
    if (!listOrEmpty(fieldsToInclude).isEmpty() || !listOrEmpty(fieldsToRemove).isEmpty()) {
      searchRequestBuilder.source(
          s ->
              s.filter(
                  f ->
                      f.includes(listOrEmpty(fieldsToInclude))
                          .excludes(listOrEmpty(fieldsToRemove))));
    }

    // Build bool query with should clauses
    Query baseQuery = buildBoolQueriesWithShould(keysAndValues);

    if (!CommonUtil.nullOrEmpty(deleted)) {
      Query deletedQuery =
          Query.of(q -> q.term(t -> t.field("deleted").value(FieldValue.of(deleted))));
      final Query finalBaseQuery = baseQuery;
      baseQuery = Query.of(q -> q.bool(b -> b.must(finalBaseQuery).must(deletedQuery)));
    }

    // Lineage and entity-relationship traversals query the global alias and hand the matched hit's
    // raw _source back as the node payload, with no SubjectContext to resolve memory visibility
    // against: only org-wide memories may surface as nodes.
    searchRequestBuilder.query(restrictToOrgWideMemories(baseQuery));
    searchRequestBuilder.from(from);
    searchRequestBuilder.size(size);

    // Add aggregation if needed
    if (!nullOrEmpty(aggName)) {
      String aggField = getEntityRelationshipAggregationField(direction);
      searchRequestBuilder.aggregations(
          aggName, Aggregation.of(a -> a.terms(t -> t.field(aggField))));
    }

    // Apply query filter
    buildSearchSourceFilter(queryFilter, searchRequestBuilder);

    return searchRequestBuilder.build();
  }

  public static Map<String, Object> searchEntityByKey(
      OpenSearchClient client,
      LineageDirection direction,
      String indexAlias,
      String keyName,
      Pair<String, String> hasToFqnPair,
      List<String> fieldsToRemove)
      throws IOException {
    return searchEntityByKey(
        client, direction, indexAlias, keyName, hasToFqnPair, null, fieldsToRemove);
  }

  public static Map<String, Object> searchEntityByKey(
      OpenSearchClient client,
      LineageDirection direction,
      String indexAlias,
      String keyName,
      Pair<String, String> hasToFqnPair,
      List<String> fieldsToInclude,
      List<String> fieldsToRemove)
      throws IOException {
    Map<String, Object> result =
        searchEntitiesByKey(
            client,
            direction,
            indexAlias,
            keyName,
            Set.of(hasToFqnPair.getLeft()),
            0,
            1,
            fieldsToInclude,
            fieldsToRemove);
    if (result.isEmpty()) {
      throw new MissingLineageEntityException(hasToFqnPair.getRight());
    }
    if (result.size() == 1) {
      return (Map<String, Object>) result.get(hasToFqnPair.getRight());
    } else {
      throw new SearchException(
          String.format(
              "Issue in Search Entity By Key: %s, Value Fqn: %s , Number of Hits: %s",
              keyName, hasToFqnPair.getRight(), result.size()));
    }
  }

  public static Map<String, Object> searchEntitiesByKey(
      OpenSearchClient client,
      LineageDirection direction,
      String indexAlias,
      String keyName,
      Set<String> keyValues,
      int from,
      int size,
      List<String> fieldsToRemove)
      throws IOException {
    return searchEntitiesByKey(
        client, direction, indexAlias, keyName, keyValues, from, size, null, fieldsToRemove, null);
  }

  public static Map<String, Object> searchEntitiesByKey(
      OpenSearchClient client,
      LineageDirection direction,
      String indexAlias,
      String keyName,
      Set<String> keyValues,
      int from,
      int size,
      List<String> fieldsToInclude,
      List<String> fieldsToRemove)
      throws IOException {
    return searchEntitiesByKey(
        client,
        direction,
        indexAlias,
        keyName,
        keyValues,
        from,
        size,
        fieldsToInclude,
        fieldsToRemove,
        null);
  }

  public static Map<String, Object> searchEntitiesByKey(
      OpenSearchClient client,
      LineageDirection direction,
      String indexAlias,
      String keyName,
      Set<String> keyValues,
      int from,
      int size,
      List<String> fieldsToRemove,
      String queryFilter)
      throws IOException {
    return searchEntitiesByKey(
        client,
        direction,
        indexAlias,
        keyName,
        keyValues,
        from,
        size,
        null,
        fieldsToRemove,
        queryFilter);
  }

  public static Map<String, Object> searchEntitiesByKey(
      OpenSearchClient client,
      LineageDirection direction,
      String indexAlias,
      String keyName,
      Set<String> keyValues,
      int from,
      int size,
      List<String> fieldsToInclude,
      List<String> fieldsToRemove,
      String queryFilter)
      throws IOException {
    Map<String, Object> result = new HashMap<>();
    SearchRequest searchRequest =
        getSearchRequest(
            direction,
            indexAlias,
            queryFilter,
            null,
            Map.of(keyName, keyValues),
            from,
            size,
            null,
            fieldsToInclude,
            fieldsToRemove);
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }

    LineageUtil.rejectTimedOutSearch(searchResponse.timedOut(), indexAlias);
    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      if (hit.source() != null) {
        Map<String, Object> esDoc = jsonDataToMap(hit.source());
        String fqn = esDoc.get(FQN_FIELD).toString();
        result.put(fqn, esDoc);
      }
    }
    return result;
  }

  public static SearchRequest getSearchRequest(
      LineageDirection direction,
      String indexAlias,
      String queryFilter,
      String aggName,
      Map<String, Set<String>> keysAndValues,
      int from,
      int size,
      Boolean deleted,
      List<String> fieldsToInclude,
      List<String> fieldsToRemove) {

    String index = Entity.getSearchRepository().getIndexOrAliasName(indexAlias);

    SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder().index(index);

    // Build source filter
    if (!listOrEmpty(fieldsToInclude).isEmpty() || !listOrEmpty(fieldsToRemove).isEmpty()) {
      searchRequestBuilder.source(
          s ->
              s.filter(
                  f ->
                      f.includes(listOrEmpty(fieldsToInclude))
                          .excludes(listOrEmpty(fieldsToRemove))));
    }

    // Build bool query with should clauses
    Query baseQuery = buildBoolQueriesWithShould(keysAndValues);

    if (!CommonUtil.nullOrEmpty(deleted)) {
      Query deletedQuery =
          Query.of(q -> q.term(t -> t.field("deleted").value(FieldValue.of(deleted))));
      final Query finalBaseQuery = baseQuery;
      baseQuery = Query.of(q -> q.bool(b -> b.must(finalBaseQuery).must(deletedQuery)));
    }

    // Lineage and entity-relationship traversals query the global alias and hand the matched hit's
    // raw _source back as the node payload, with no SubjectContext to resolve memory visibility
    // against: only org-wide memories may surface as nodes.
    searchRequestBuilder.query(restrictToOrgWideMemories(baseQuery));
    searchRequestBuilder.from(from);
    searchRequestBuilder.size(size);
    // A node's children page by name, then fqnHash, matching the upstream slice and the UI
    // layout (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
    for (String sortField : LINEAGE_HIT_SORT_FIELDS) {
      searchRequestBuilder.sort(
          sort ->
              sort.field(
                  f -> f.field(sortField).order(SortOrder.Asc).unmappedType(FieldType.Keyword)));
    }

    // Add aggregation if needed
    if (!nullOrEmpty(aggName)) {
      searchRequestBuilder.aggregations(aggName, childCounts(direction, keysAndValues));
    }

    // Apply query filter
    buildSearchSourceFilter(queryFilter, searchRequestBuilder);

    return searchRequestBuilder.build();
  }

  /**
   * One bucket for each parent the hop asks about: a terms aggregation keeps only its 10 largest by
   * default, and the matched documents also name parents outside the hop. A root matched by its id
   * has no hash here to ask for, so its hop keeps every bucket.
   */
  private static Aggregation childCounts(
      final LineageDirection direction, final Map<String, Set<String>> keysAndValues) {
    final String field = getLineageDirectionAggregationField(direction);
    final List<String> parents = List.copyOf(keysAndValues.getOrDefault(field, Set.of()));
    return Aggregation.of(
        a ->
            a.terms(
                t ->
                    parents.isEmpty()
                        ? t.field(field).size(MAX_SEARCH_HITS)
                        : t.field(field).size(parents.size()).include(i -> i.terms(parents))));
  }

  public static SearchResponse<JsonData> searchEntities(
      OpenSearchClient client, String index, String queryFilter, Boolean deleted)
      throws IOException {
    String indexName = Entity.getSearchRepository().getIndexOrAliasName(index);

    Query deletedQuery =
        Query.of(
            q ->
                q.term(
                    t ->
                        t.field("deleted").value(FieldValue.of(!nullOrEmpty(deleted) && deleted))));

    // Platform lineage returns each hit's raw _source and runs without a SubjectContext, so it
    // cannot tell whose restricted memory a document is: only org-wide memories may come back.
    SearchRequest.Builder searchRequestBuilder =
        new SearchRequest.Builder()
            .index(indexName)
            .query(restrictToOrgWideMemories(deletedQuery))
            .size(10000);

    // Apply query filter
    buildSearchSourceFilter(queryFilter, searchRequestBuilder);

    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    try {
      return client.search(searchRequestBuilder.build(), JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
  }

  private static Query buildBoolQueriesWithShould(Map<String, Set<String>> keysAndValues) {
    BoolQuery.Builder boolQuery = new BoolQuery.Builder();

    keysAndValues.forEach(
        (key, values) -> {
          List<FieldValue> fieldValues =
              values.stream().map(FieldValue::of).collect(Collectors.toList());
          boolQuery.should(
              Query.of(q -> q.terms(t -> t.field(key).terms(tv -> tv.value(fieldValues)))));
        });

    boolQuery.minimumShouldMatch("1");
    return Query.of(q -> q.bool(boolQuery.build()));
  }

  private static void buildSearchSourceFilter(
      String queryFilter, SearchRequest.Builder searchRequestBuilder) {
    if (!nullOrEmpty(queryFilter) && !queryFilter.equals("{}")) {
      try {
        Query filterQuery;
        if (queryFilter.trim().startsWith("{")) {
          String queryToProcess = parseJsonQuery(queryFilter);
          filterQuery = Query.of(q -> q.wrapper(w -> w.query(queryToProcess)));
        } else {
          filterQuery = Query.of(q -> q.queryString(qs -> qs.query(queryFilter)));
        }
        searchRequestBuilder.postFilter(filterQuery);
      } catch (Exception ex) {
        LOG.error("Error parsing query_filter from query parameters, ignoring filter", ex);
      }
    }
  }

  public static JsonNode transformStemmerForOpenSearch(JsonNode settingsNode) {
    try {
      // Clone the settings to avoid modifying the original
      ObjectNode transformedNode = (ObjectNode) JsonUtils.readTree(settingsNode.toString());

      // Navigate to the filters section if it exists
      JsonNode analysisNode = transformedNode.path("analysis");
      if (!analysisNode.isMissingNode() && analysisNode.isObject()) {
        ObjectNode analysisObj = (ObjectNode) analysisNode;

        JsonNode filtersNode = analysisObj.path("filter");
        if (!filtersNode.isMissingNode() && filtersNode.isObject()) {
          ObjectNode filtersObj = (ObjectNode) filtersNode;

          // Transform stemmer configuration from Elasticsearch to OpenSearch format
          JsonNode omStemmerNode = filtersObj.path("om_stemmer");
          if (!omStemmerNode.isMissingNode() && omStemmerNode.has("type")) {
            String type = omStemmerNode.get("type").asText();
            if ("stemmer".equals(type) && omStemmerNode.has("name")) {
              String name = omStemmerNode.get("name").asText();
              // OpenSearch uses "language" instead of "name" for stemmer configuration
              ObjectNode newStemmerNode = JsonUtils.getObjectMapper().createObjectNode();
              newStemmerNode.put("type", "stemmer");
              newStemmerNode.put("language", name);

              // Replace the om_stemmer configuration
              filtersObj.set("om_stemmer", newStemmerNode);
            }
          } else {
            LOG.debug("No om_stemmer filter found in settings");
          }
        } else {
          LOG.debug("No filter section found in analysis settings");
        }
      } else {
        LOG.debug("No analysis section found in settings");
      }

      return transformedNode;
    } catch (Exception e) {
      LOG.warn("Failed to transform stemmer settings for OpenSearch, using original settings", e);
      return settingsNode;
    }
  }

  public static String enrichIndexMappingWithStemmer(String indexMappingContent) {
    if (nullOrEmpty(indexMappingContent)) {
      throw new IllegalArgumentException("Empty Index Mapping Content.");
    }
    JsonNode rootNode = JsonUtils.readTree(indexMappingContent);
    JsonNode settingsNode = rootNode.get("settings");

    if (settingsNode != null && !settingsNode.isNull()) {
      JsonNode transformedSettings = transformStemmerForOpenSearch(settingsNode);
      ((ObjectNode) rootNode).set("settings", transformedSettings);
    }

    return rootNode.toString();
  }

  /**
   * Transforms Elasticsearch field types to OpenSearch equivalents in mappings.
   * Currently handles: "flattened" -> "flat_object"
   *
   * @param mappingsNode The mappings JSON node
   * @return Transformed mappings node with OpenSearch-compatible types
   */
  public static JsonNode transformFieldTypesForOpenSearch(JsonNode mappingsNode) {
    try {
      ObjectNode transformedNode = (ObjectNode) JsonUtils.readTree(mappingsNode.toString());
      JsonNode propertiesNode = transformedNode.path("properties");
      if (!propertiesNode.isMissingNode() && propertiesNode.isObject()) {
        transformFieldTypesRecursive((ObjectNode) propertiesNode);
      }
      return transformedNode;
    } catch (Exception e) {
      LOG.warn(
          "Failed to transform field types for OpenSearch, using original mappings: {}",
          e.getMessage());
      return mappingsNode;
    }
  }

  private static void transformFieldTypesRecursive(ObjectNode propertiesNode) {
    propertiesNode
        .fields()
        .forEachRemaining(
            entry -> {
              JsonNode fieldDef = entry.getValue();
              if (fieldDef.isObject()) {
                ObjectNode fieldObj = (ObjectNode) fieldDef;

                // Transform "flattened" to "flat_object" for OpenSearch
                JsonNode typeNode = fieldObj.get("type");
                if (typeNode != null && "flattened".equals(typeNode.asText())) {
                  fieldObj.put("type", "flat_object");
                  // flat_object does not support the ES flattened guard parameters
                  fieldObj.remove("ignore_above");
                  fieldObj.remove("depth_limit");
                  LOG.debug(
                      "Transformed field '{}' from 'flattened' to 'flat_object'", entry.getKey());
                }
                // OpenSearch's boolean type does not support ignore_malformed (Elasticsearch does)
                if (typeNode != null && "boolean".equals(typeNode.asText())) {
                  fieldObj.remove("ignore_malformed");
                }

                // Recurse into nested properties
                JsonNode nestedProps = fieldObj.get("properties");
                if (nestedProps != null && nestedProps.isObject()) {
                  transformFieldTypesRecursive((ObjectNode) nestedProps);
                }
              }
            });
  }

  /**
   * Enriches index mapping content with OpenSearch-compatible transformations.
   * Applies both stemmer and field type transformations.
   *
   * @param indexMappingContent The original index mapping JSON content
   * @return Transformed index mapping content for OpenSearch
   */
  public static String enrichIndexMappingForOpenSearch(String indexMappingContent) {
    JsonNode root = transformIndexMapping(indexMappingContent);
    addKnnVectorSettings(root);
    return root.toString();
  }

  /** Receives the mapping to send and the mapping the caller intended before any fallback. */
  @FunctionalInterface
  interface MappingWriter {
    void write(String mapping, String intended) throws IOException;
  }

  static final class TemplateRejected extends IOException {
    private final String type;

    TemplateRejected(String type, String reason) {
      super(reason);
      this.type = type;
    }

    String type() {
      return type;
    }
  }

  // Types OpenSearch uses for an unknown setting or a field type without a handler. Anything else
  // that is a 400, such as resource_already_exists_exception, is unrelated to vector support.
  private static final Set<String> VECTOR_SETTING_REJECTIONS =
      Set.of("illegal_argument_exception", "mapper_parsing_exception", "settings_exception");

  static void provisionEntityMapping(String name, String content, MappingWriter writer)
      throws IOException {
    JsonNode root = transformIndexMapping(content);
    boolean enriched = addKnnVectorSettings(root);
    String intended = root.toString();
    try {
      writer.write(intended, intended);
    } catch (OpenSearchException | TemplateRejected rejection) {
      if (!enriched || !rejectsVectorSettings(rejection)) {
        throw rejection;
      }
      LOG.warn(
          "OpenSearch rejected {} with vector settings ({}). Retrying without vectors. Enable compatible k-NN support and recreate affected indexes.",
          name,
          rejection.getMessage());
      writer.write(transformIndexMapping(content).toString(), intended);
    }
  }

  private static boolean rejectsVectorSettings(Exception rejection) {
    String type =
        rejection instanceof OpenSearchException error
            ? (error.status() == 400 ? error.error().type() : "")
            : ((TemplateRejected) rejection).type();
    return VECTOR_SETTING_REJECTIONS.contains(type);
  }

  private static JsonNode transformIndexMapping(String indexMappingContent) {
    if (nullOrEmpty(indexMappingContent)) {
      throw new IllegalArgumentException("Empty Index Mapping Content.");
    }
    JsonNode rootNode = JsonUtils.readTree(indexMappingContent);

    // Transform settings (stemmer configuration)
    JsonNode settingsNode = rootNode.get("settings");
    if (settingsNode != null && !settingsNode.isNull()) {
      JsonNode transformedSettings = transformStemmerForOpenSearch(settingsNode);
      ((ObjectNode) rootNode).set("settings", transformedSettings);
    }

    // Transform mappings (field types like flattened -> flat_object)
    JsonNode mappingsNode = rootNode.get("mappings");
    if (mappingsNode != null && !mappingsNode.isNull()) {
      JsonNode transformedMappings = transformFieldTypesForOpenSearch(mappingsNode);
      ((ObjectNode) rootNode).set("mappings", transformedMappings);
    }

    return rootNode;
  }

  public static ObjectNode loadVectorIndexMapping() {
    try {
      return mapper.readValue(
          Objects.requireNonNull(
              OsUtils.class.getResource(VECTOR_INDEX_MAPPING), VECTOR_INDEX_MAPPING),
          ObjectNode.class);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read index mapping " + VECTOR_INDEX_MAPPING, e);
    }
  }

  static boolean addKnnVectorSettings(JsonNode rootNode) {
    boolean enriched = false;
    SearchRepository searchRepository = Entity.getSearchRepository();
    JsonNode mappings = rootNode.path("mappings");
    if (searchRepository != null
        && searchRepository.isVectorEmbeddingEnabled()
        && mappings.path("properties") instanceof ObjectNode properties
        && properties.has(FINGERPRINT_FIELD)) {
      enriched = true;
      // index.knn is final. Reserve it at creation even when the provider is unavailable.
      applyKnnIndexSettings(((ObjectNode) rootNode).withObject("/settings/index"));
      EmbeddingClient client = searchRepository.getEmbeddingClient();
      if (client != null) {
        int dimension = client.getDimension();
        checkDeclaredDimension(mappings, dimension);
        properties.set(
            EMBEDDING_FIELD, JsonUtils.readTree(embeddingProperty(dimension).toJsonString()));
      }
    }
    return enriched;
  }

  private static void applyKnnIndexSettings(ObjectNode indexSettings) {
    indexSettings.setAll((ObjectNode) loadVectorIndexMapping().path("settings").path("index"));
    indexSettings.put("knn.algo_param.ef_search", 1000);
    indexSettings.put("knn.advanced.filtered_exact_search_threshold", 0);
  }

  private static void checkDeclaredDimension(JsonNode mappings, int dimension) {
    // Index metadata can be missing on first enable and stale after a model change.
    int declaredDimension = mappings.path("_meta").path("embedding_dimension").asInt(dimension);
    if (declaredDimension != dimension) {
      LOG.error(
          "Embedding dimension mismatch: _meta says {} but embedding client reports {}. "
              + "Using embedding client dimension. A reindex may be required.",
          declaredDimension,
          dimension);
    }
  }

  static Property embeddingProperty(int dimension) {
    return Property.of(
        property ->
            property.knnVector(
                vector ->
                    vector
                        .dimension(dimension)
                        .method(
                            method ->
                                method
                                    .name("hnsw")
                                    .engine("lucene")
                                    .spaceType("cosinesimil")
                                    .parameters("m", JsonData.of(48))
                                    .parameters("ef_construction", JsonData.of(256)))));
  }
}
