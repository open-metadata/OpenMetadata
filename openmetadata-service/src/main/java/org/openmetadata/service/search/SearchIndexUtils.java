package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.search.IndexMapping.INDEX_NAME_SEPARATOR;
import static org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchInterface.getStringWithClusterAlias;
import static org.openmetadata.service.jdbi3.DataInsightSystemChartRepository.DI_SEARCH_INDEX_PREFIX;
import static org.openmetadata.service.search.SearchClient.DATA_ASSET_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchUtils.getAggregationBuckets;
import static org.openmetadata.service.search.SearchUtils.getAggregationObject;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.util.RawValue;
import com.google.common.base.Utf8;
import jakarta.json.JsonArray;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.openmetadata.schema.ColumnsEntityInterface;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.SearchIndex;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.Datum;
import org.openmetadata.schema.tests.type.DataQualityReportMetadata;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeSummaryMap;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.MlFeatureSource;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.change.ChangeSummary;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.TypeRegistry;
import org.openmetadata.service.util.Utilities;

@Slf4j
public final class SearchIndexUtils {

  // Keeping the bots list static so we can call this from anywhere in the codebase.
  // Bots whose changes count as AI-generated. The agent-app bots are still listed because
  // fields they changed carry their name.
  public static final List<String> AI_BOTS =
      List.of(
          "aiautomationapplicationbot",
          "collateaiapplicationbot",
          "collateaiqualityagentapplicationbot");

  // Match the editor's isDescriptionContentEmpty for elements whose content is not a text node.
  private static final String DESCRIPTION_CONTENT =
      "img, video, audio, iframe, hr, block-math-equation:not([math_equation='']), "
          + "[data-type=mention], [data-type=file-attachment]";

  private SearchIndexUtils() {}

  public static boolean hasDescription(String description) {
    boolean present = description != null && !description.isBlank();
    if (present
        && (description.indexOf('<') >= 0
            || description.indexOf('&') >= 0
            || description.indexOf('\u00a0') >= 0)) {
      Element body = Jsoup.parseBodyFragment(description).body();
      present = !body.text().isBlank() || body.selectFirst(DESCRIPTION_CONTENT) != null;
    }
    return present;
  }

  /** Keep visible markup for display. A null value clears a previous description on update. */
  public static void putDescription(Map<String, Object> doc, String description) {
    boolean present = hasDescription(description);
    doc.put(Entity.FIELD_DESCRIPTION, present ? description : null);
    doc.put("descriptionStatus", present ? "COMPLETE" : "INCOMPLETE");
  }

  /**
   * Resolve the supplied index alias into the actual Elasticsearch / OpenSearch index name to
   * query. Handles these shapes:
   *
   * <ul>
   *   <li><b>Entity-specific alias</b> (e.g. {@code "table"}): looked up in
   *       {@code entityIndexMap} and resolved to the canonical {@code *_search_index} name.
   *       This is the bug fix — without resolving, ES would treat {@code "table"} as an alias
   *       and expand it to every index that has that alias attached, including
   *       {@code column_search_index} (because {@code tableColumn} declares {@code "table"} as
   *       a {@code parentAlias}). Resolving here bypasses ES's alias expansion entirely so a
   *       query for tables only hits the table index.
   *   <li><b>Compound alias</b> (e.g. {@code "all"}, {@code "dataAsset"}): no entry in
   *       {@code entityIndexMap}, no canonical index, so the alias passes through and ES
   *       resolves it natively across the entities that have registered the alias. This is the
   *       intended behavior — searching {@code dataAsset} should surface every data-asset
   *       entity.
   *   <li><b>Canonical / legacy index name</b> (e.g. {@code "table_search_index"}): not a key
   *       in {@code entityIndexMap}, falls through to the prefix-and-pass branch, identical to
   *       the legacy behavior.
   *   <li><b>Already cluster-prefixed token</b>: idempotent — returned unchanged so that
   *       internal code paths that hand back a resolved value don't double-prefix.
   *   <li><b>Data Insights index or wildcard</b>: uses the hyphen-separated cluster prefix
   *       used by DI data streams and aliases.
   * </ul>
   *
   * Comma-separated tokens are resolved independently. Empty tokens (from {@code "table,"} or
   * {@code ","}) are dropped instead of materializing as a bare cluster prefix; if every token
   * is empty the original input is returned unchanged so downstream ES surfaces a normal
   * "unknown index" error instead of an empty-target failure.
   */
  public static String getIndexOrAliasName(
      String name,
      Map<String, IndexMapping> entityIndexMap,
      Map<String, IndexMapping> aliasIndexMap,
      String clusterAlias) {
    if (nullOrEmpty(name)) {
      return name;
    }
    String prefix =
        clusterAlias == null || clusterAlias.isEmpty() ? null : clusterAlias + INDEX_NAME_SEPARATOR;
    String resolved =
        Arrays.stream(name.split(","))
            .map(String::trim)
            .filter(t -> !t.isEmpty())
            .map(
                t ->
                    resolveSingleAliasToken(t, prefix, entityIndexMap, aliasIndexMap, clusterAlias))
            .collect(Collectors.joining(","));
    return resolved.isEmpty() ? name : resolved;
  }

  private static String resolveSingleAliasToken(
      String token,
      String clusterPrefix,
      Map<String, IndexMapping> entityIndexMap,
      Map<String, IndexMapping> aliasIndexMap,
      String clusterAlias) {
    if (clusterPrefix != null
        && (token.startsWith(clusterPrefix)
            || token.startsWith(getStringWithClusterAlias(clusterAlias, DI_SEARCH_INDEX_PREFIX)))) {
      return token;
    }
    if (token.startsWith(DI_SEARCH_INDEX_PREFIX)) {
      return getStringWithClusterAlias(clusterAlias, token);
    }
    IndexMapping mapping = entityIndexMap == null ? null : entityIndexMap.get(token);
    if (mapping == null && aliasIndexMap != null) {
      mapping = aliasIndexMap.get(token);
    }
    if (mapping != null) {
      return mapping.getIndexName(clusterAlias);
    }
    return clusterPrefix == null ? token : clusterPrefix + token;
  }

  /**
   * Every name, without cluster prefix, that resolves to an index or alias OpenMetadata manages:
   * entity types, canonical index names and their aliases.
   */
  public static Set<String> knownIndexNames(Map<String, IndexMapping> entityIndexMap) {
    if (entityIndexMap == null) {
      return Set.of();
    }
    Set<String> names = new HashSet<>(entityIndexMap.keySet());
    entityIndexMap.values().forEach(mapping -> addMappingNames(names, mapping));
    names.remove(null);
    return Set.copyOf(names);
  }

  private static void addMappingNames(Set<String> names, IndexMapping mapping) {
    names.add(mapping.getIndexName());
    names.add(mapping.getAlias());
    names.addAll(listOrEmpty(mapping.getParentAliases()));
    names.addAll(listOrEmpty(mapping.getChildAliases()));
    names.addAll(listOrEmpty(mapping.getDataInsightAliases()));
  }

  /**
   * Names in an index expression, already resolved by {@link #getIndexOrAliasName}, that
   * OpenMetadata does not manage, as the caller typed them. Wildcards, exclusions and Data Insights
   * names never count as unknown. An empty result means every name is managed, so a missing index
   * is a server fault rather than the caller's mistake.
   */
  public static List<String> unknownIndexNames(
      String resolvedIndex, Set<String> knownIndexNames, String clusterAlias) {
    if (nullOrEmpty(resolvedIndex) || nullOrEmpty(knownIndexNames)) {
      return List.of();
    }
    return Arrays.stream(resolvedIndex.split(","))
        .map(String::trim)
        .filter(token -> isPlainIndexName(token, clusterAlias))
        .map(token -> withoutClusterPrefix(token, clusterAlias))
        .filter(name -> !knownIndexNames.contains(name))
        .distinct()
        .toList();
  }

  private static boolean isPlainIndexName(String token, String clusterAlias) {
    return !token.isEmpty()
        && !token.contains("*")
        && !token.startsWith("-")
        && !token.startsWith(DI_SEARCH_INDEX_PREFIX)
        && !token.startsWith(getStringWithClusterAlias(clusterAlias, DI_SEARCH_INDEX_PREFIX));
  }

  private static String withoutClusterPrefix(String token, String clusterAlias) {
    if (nullOrEmpty(clusterAlias)) {
      return token;
    }
    String prefix = clusterAlias + INDEX_NAME_SEPARATOR;
    return token.startsWith(prefix) && token.length() > prefix.length()
        ? token.substring(prefix.length())
        : token;
  }

  /**
   * Resolves comma-separated entity names, canonical indexes, and {@code all}/{@code dataAsset}
   * aliases to sorted, distinct registered entity types. Unknown or empty targets have no members.
   * Entity-specific targets select their canonical index only, without RBAC child expansion.
   */
  public static List<String> getEntityTypesForIndex(
      String index,
      Map<String, IndexMapping> entityIndexMap,
      Map<String, IndexMapping> aliasIndexMap,
      String clusterAlias) {
    if (nullOrEmpty(index) || nullOrEmpty(entityIndexMap)) {
      return List.of();
    }
    UnaryOperator<String> normalize =
        name -> getIndexOrAliasName(name, entityIndexMap, aliasIndexMap, clusterAlias);
    List<String> targets =
        Arrays.stream(index.split(",")).map(String::trim).map(normalize).toList();
    return entityIndexMap.entrySet().stream()
        .filter(entry -> matchesIndexTarget(targets, entry.getKey(), entry.getValue(), normalize))
        .map(Map.Entry::getKey)
        .sorted()
        .toList();
  }

  private static boolean matchesIndexTarget(
      List<String> targets, String type, IndexMapping mapping, UnaryOperator<String> normalize) {
    return targets.stream()
        .anyMatch(
            target ->
                target.equals(normalize.apply(type))
                    || ((target.equals(normalize.apply(GLOBAL_SEARCH_ALIAS))
                            || target.equals(normalize.apply(DATA_ASSET_SEARCH_ALIAS))
                            || target.equals(normalize.apply(OntologyTermSearch.ALIAS)))
                        && mapping.getParentAliases() != null
                        && mapping.getParentAliases().stream()
                            .map(normalize)
                            .anyMatch(target::equals)));
  }

  /**
   * Deduplicates identical SQL queries across lineage edges in-place.
   *
   * <p>Each unique SQL text is assigned a sequential integer key ("1", "2", …). Every edge that
   * carries that SQL has its {@code sqlQuery} cleared and {@code sqlQueryKey} set to the shared
   * key. The returned map contains {@code key → sqlText} for all unique SQLs found.
   *
   * <p>Edges with no SQL are left untouched.
   */
  public static Map<String, String> deduplicateSqlAcrossEdges(List<EsLineageData> edges) {
    Map<String, String> sqlTextToKey = new LinkedHashMap<>();
    Map<String, String> sqlQueries = new LinkedHashMap<>();
    int[] counter = {0};

    for (EsLineageData edge : edges) {
      String sql = edge.getSqlQuery();
      if (sql != null && !sql.isEmpty()) {
        String key =
            sqlTextToKey.computeIfAbsent(
                sql,
                k -> {
                  String newKey = String.valueOf(++counter[0]);
                  sqlQueries.put(newKey, sql);
                  return newKey;
                });
        edge.setSqlQueryKey(key);
        edge.setSqlQuery(null);
      }
    }

    return sqlQueries;
  }

  public record Utf8Text(String text, int bytes, boolean wellFormed) {
    public Object jsonValue() {
      // Jackson rejects lone surrogates in raw UTF-8 but escapes them when serializing a map.
      return wellFormed ? new RawValue(text) : JsonUtils.getMapFromJson(text);
    }
  }

  public static Utf8Text measureUtf8(String text) {
    Utf8Text measured;
    try {
      measured = new Utf8Text(text, Utf8.encodedLength(text), true);
    } catch (IllegalArgumentException malformed) {
      measured = new Utf8Text(text, text.getBytes(StandardCharsets.UTF_8).length, false);
    }
    return measured;
  }

  /**
   * Progressively strips oversized fields from a search document JSON to bring it under maxBytes.
   *
   * <p>Stripping order: lineageSqlQueries first (retains topology), then upstreamLineage, then — if
   * still oversized — the nested column tree (column {@code children} plus the derived {@code
   * columnNames}/{@code columnNamesFuzzy}) via {@link #stripColumnTreeForSize}. Returns the
   * (possibly stripped) JSON — caller must re-check size and handle the still-oversized case.
   */
  public static String stripLineageForSize(
      String json, long maxBytes, String docId, String entityType) {
    int size = measureUtf8(json).bytes();
    if (size <= maxBytes) {
      return json;
    }
    TypeReference<Map<String, Object>> mapType = new TypeReference<>() {};
    Map<String, Object> doc = JsonUtils.readValue(json, mapType);
    if (doc.remove("lineageSqlQueries") != null) {
      stripSqlQueryKeysFromEdges(doc);
      json = JsonUtils.pojoToJson(doc);
      size = measureUtf8(json).bytes();
      LOG.warn(
          "Document {} ({}) too large, stripped lineageSqlQueries (size now {} bytes)",
          docId,
          entityType,
          size);
      if (size <= maxBytes) {
        return json;
      }
    }
    if (doc.remove("upstreamLineage") != null) {
      json = JsonUtils.pojoToJson(doc);
      size = measureUtf8(json).bytes();
      LOG.warn(
          "Document {} ({}) still too large, stripped upstreamLineage (size now {} bytes)",
          docId,
          entityType,
          size);
    }
    if (size > maxBytes) {
      stripColumnTreeForSize(doc);
      json = JsonUtils.pojoToJson(doc);
      size = measureUtf8(json).bytes();
      LOG.warn(
          "Document {} ({}) still too large, stripped column children, columnNames and columnNamesFuzzy (size now {} bytes)",
          docId,
          entityType,
          size);
    }
    return json;
  }

  /**
   * The document a scripted update stores when its target doc is missing. It must hold plain values:
   * the {@code JsonData}-wrapped script params serialize as {@code {}} per field when used as the
   * upsert, and scripts that preserve existing fields (e.g. a logical test suite's {@code tests})
   * then keep those empty objects (#33492).
   */
  public static Map<String, Object> toUpsertDocument(Map<String, Object> doc) {
    Map<String, Object> upsert = JsonUtils.getMap(doc);
    upsert.values().removeIf(Objects::isNull);
    upsert.remove(SearchClient.FIELDS_TO_REMOVE);
    return upsert;
  }

  /**
   * The fields an update document lists under {@code fieldsToRemove}. A scripted update removes
   * them along with the fields of {@link SearchClient#FIELDS_TO_REMOVE_WHEN_NULL} it sets to null.
   */
  public static List<String> listedFieldsToRemove(Map<String, Object> doc) {
    return doc.get(SearchClient.FIELDS_TO_REMOVE) instanceof Collection<?> fields
        ? fields.stream().map(String::valueOf).toList()
        : List.of();
  }

  public static Map<String, Object> stripDocMapIfOversized(
      Map<String, Object> doc, long maxBytes, String docId, String entityType) {
    int size = JsonUtils.pojoToJson(doc).getBytes(StandardCharsets.UTF_8).length;
    if (size <= maxBytes) {
      return doc;
    }
    if (doc.remove("lineageSqlQueries") != null) {
      stripSqlQueryKeysFromEdges(doc);
      size = JsonUtils.pojoToJson(doc).getBytes(StandardCharsets.UTF_8).length;
      LOG.warn(
          "Live index doc {} ({}) too large, stripped lineageSqlQueries ({} bytes)",
          docId,
          entityType,
          size);
      if (size <= maxBytes) {
        return doc;
      }
    }
    if (doc.remove("upstreamLineage") != null) {
      size = JsonUtils.pojoToJson(doc).getBytes(StandardCharsets.UTF_8).length;
      LOG.warn(
          "Live index doc {} ({}) still too large, stripped upstreamLineage ({} bytes)",
          docId,
          entityType,
          size);
    }
    if (size > maxBytes) {
      stripColumnTreeForSize(doc);
      size = JsonUtils.pojoToJson(doc).getBytes(StandardCharsets.UTF_8).length;
      LOG.warn(
          "Live index doc {} ({}) still too large, stripped column children, columnNames and columnNamesFuzzy ({} bytes)",
          docId,
          entityType,
          size);
    }
    return doc;
  }

  @SuppressWarnings("unchecked")
  private static void stripSqlQueryKeysFromEdges(Map<String, Object> doc) {
    Object lineage = doc.get("upstreamLineage");
    if (lineage instanceof List<?> edges) {
      for (Object edge : edges) {
        if (edge instanceof Map<?, ?> edgeMap) {
          ((Map<String, Object>) edgeMap).remove("sqlQueryKey");
        }
      }
    }
  }

  /**
   * Last-resort size reduction for pathological column schemas. Drops the nested column {@code
   * children} (mapped {@code enabled:false} — stored in _source but never indexed/searchable) and
   * the flattened {@code columnNames}/{@code columnNamesFuzzy} derived from them. Reached only after
   * lineage stripping leaves the doc still over the cap — e.g. a container whose columns each carry
   * tens of thousands of children, where the column tree dwarfs the rest of the document and would
   * otherwise OOM the serializer on read. Top-level columns are kept, so column search and the
   * column grid still work; the full schema remains available via the entity API.
   */
  @SuppressWarnings("unchecked")
  static void stripColumnTreeForSize(Map<String, Object> doc) {
    stripChildrenFromColumns(doc.get("columns"));
    if (doc.get("dataModel") instanceof Map<?, ?> dataModel) {
      stripChildrenFromColumns(((Map<String, Object>) dataModel).get("columns"));
    }
    doc.remove("columnNames");
    doc.remove("columnNamesFuzzy");
  }

  @SuppressWarnings("unchecked")
  private static void stripChildrenFromColumns(Object columns) {
    if (columns instanceof List<?> columnList) {
      for (Object column : columnList) {
        if (column instanceof Map<?, ?> columnMap) {
          ((Map<String, Object>) columnMap).remove("children");
        }
      }
    }
  }

  public static List<String> parseFollowers(List<EntityReference> followersRef) {
    if (followersRef == null) {
      return Collections.emptyList();
    }
    return followersRef.stream().map(item -> item.getId().toString()).toList();
  }

  /**
   * Search documents store {@code followers} as a flat list of user-id strings (see {@link
   * #parseFollowers}). When a search hit is converted back into an entity, that string list cannot
   * be deserialized into the entity's {@code List<EntityReference> followers} field. This rebuilds
   * each id into a user {@link EntityReference} so the entity deserializes cleanly.
   */
  public static void normalizeFollowers(Map<String, Object> sourceAsMap) {
    Object followers = sourceAsMap.get(EntityBuilderConstant.FIELD_FOLLOWERS);
    if (followers instanceof List<?> followerList && !followerList.isEmpty()) {
      sourceAsMap.put(EntityBuilderConstant.FIELD_FOLLOWERS, expandFollowerIds(followerList));
    }
  }

  private static List<Object> expandFollowerIds(List<?> followerList) {
    List<Object> followers = new ArrayList<>();
    for (Object follower : followerList) {
      if (follower instanceof String followerId) {
        followers.add(
            new EntityReference().withId(UUID.fromString(followerId)).withType(Entity.USER));
      } else {
        followers.add(follower);
      }
    }
    return followers;
  }

  public static List<String> parseOwners(List<EntityReference> ownersRef) {
    if (ownersRef == null) {
      return Collections.emptyList();
    }
    return ownersRef.stream().map(item -> item.getId().toString()).toList();
  }

  public static Map<String, Object> toEntityRefMap(EntityReference ref) {
    if (ref == null) {
      return null;
    }
    Map<String, Object> map = new HashMap<>();
    map.put("id", ref.getId() != null ? ref.getId().toString() : null);
    map.put("name", ref.getName());
    map.put(
        "displayName",
        ref.getDisplayName() != null && !ref.getDisplayName().isBlank()
            ? ref.getDisplayName()
            : ref.getName());
    map.put("fullyQualifiedName", ref.getFullyQualifiedName());
    map.put("description", ref.getDescription());
    map.put("deleted", ref.getDeleted());
    map.put("type", ref.getType());
    return map;
  }

  public static void removeNonIndexableFields(Map<String, Object> doc, Set<String> fields) {
    for (String key : fields) {
      if (key.contains(".")) {
        removeFieldByPath(doc, key);
      } else {
        doc.remove(key);
      }
    }
  }

  public static void removeFieldByPath(Map<String, Object> jsonMap, String path) {
    String[] pathElements = path.split("\\.");
    if (pathElements.length == 1) {
      jsonMap.remove(pathElements[0]);
      return;
    }
    Map<String, Object> currentMap = jsonMap;

    String key = pathElements[0];
    Object value = currentMap.get(key);
    if (value instanceof Map) {
      currentMap = (Map<String, Object>) value;
    } else if (value instanceof List) {
      List<?> list = (List<Map<String, Object>>) value;
      for (Object obj : list) {
        @SuppressWarnings("unchecked")
        Map<String, Object> item =
            obj instanceof Map ? (Map<String, Object>) obj : JsonUtils.getMap(obj);
        removeFieldByPath(
            item,
            Arrays.stream(pathElements, 1, pathElements.length).collect(Collectors.joining(".")));
      }
      return;
    } else {
      return;
    }

    // Remove the field at the last path element
    String lastKey = pathElements[pathElements.length - 1];
    currentMap.remove(lastKey);
  }

  private static void handleLeafTermsAggregation(
      JsonObject aggregationResults, List<Datum> reportData, Map<String, String> nodeData) {
    Optional<String> docCount = Optional.ofNullable(aggregationResults.get("doc_count").toString());
    docCount.ifPresentOrElse(
        s -> nodeData.put("document_count", s), () -> nodeData.put("document_count", null));

    Datum datum = new Datum();
    for (Map.Entry<String, String> entry : nodeData.entrySet()) {
      datum.withAdditionalProperty(entry.getKey(), entry.getValue());
    }

    reportData.add(datum);
  }

  private static void handleLeafMetricsAggregation(
      JsonObject aggregationResults,
      List<Datum> reportData,
      Map<String, String> nodeData,
      String metric) {
    String valueStr = null;
    if (aggregationResults.containsKey("value")) {
      JsonNumber value = aggregationResults.getJsonNumber("value");
      if (value != null) valueStr = value.toString();
    } else {
      valueStr = aggregationResults.getString("value_as_string", null);
    }

    nodeData.put(metric, valueStr);
    Datum datum = new Datum();
    for (Map.Entry<String, String> entry : nodeData.entrySet()) {
      datum.withAdditionalProperty(entry.getKey(), entry.getValue());
    }

    reportData.add(datum);
  }

  /*
   * Traverse the aggregation results and build the report data. Note that the method supports
   * n levels of nested aggregations, but does not support sibling aggregations.
   *
   * @Param aggregationResults the aggregation results
   * @Param reportData the report data
   * @Param nodeData the node data
   * @Param keys the keys to traverse the aggregation tree
   * @Param metric the metric to add to the report data
   * @Param dimensions the dimensions to add to the report data
   * @return the report data
   */
  private static void traverseAggregationResults(
      JsonObject aggregationResults,
      List<Datum> reportData,
      Map<String, String> nodeData,
      List<String> keys,
      String metric,
      List<String> dimensions) {

    if (keys.isEmpty()) {
      // We are in the leaf of the term aggregation. We'll add the count of documents as the metric
      handleLeafTermsAggregation(aggregationResults, reportData, nodeData);
      return;
    }

    // The current key represent the node in the aggregation tree (i.e. the current bucket)
    String currentKey = keys.get(0);
    Optional<JsonObject> aggregation =
        Optional.ofNullable(getAggregationObject(aggregationResults, currentKey));

    aggregation.ifPresent(
        agg -> {
          Optional<JsonArray> buckets = Optional.ofNullable(getAggregationBuckets(agg));
          if (buckets.isEmpty()) {
            if ((keys.size() > 1) && (agg.containsKey(keys.get(1)))) {
              // If the current node in the aggregation tree does not have further buckets
              // but contains the next level of aggregation, it means we are in the nested
              // aggregation. Nested aggregations are structural and don't produce bucket
              // keys, so we pass dimensions through unchanged.
              traverseAggregationResults(
                  agg, reportData, nodeData, keys.subList(1, keys.size()), metric, dimensions);
            } else {
              // If the current node in the aggregation tree does not have further bucket
              // it means we are in the leaf of the metric aggregation. We'll add the metric
              handleLeafMetricsAggregation(agg, reportData, nodeData, metric);
            }
          } else {
            buckets
                .get()
                .forEach(
                    bucket -> {
                      JsonObject bucketObject = (JsonObject) bucket;
                      Optional<JsonValue> val = Optional.of(bucketObject.get("key"));

                      val.ifPresentOrElse(
                          s -> {
                            switch (s.getValueType()) {
                              case NUMBER -> nodeData.put(dimensions.get(0), String.valueOf(s));
                              default -> nodeData.put(
                                  dimensions.get(0), ((JsonString) s).getString());
                            }
                          },
                          () -> nodeData.put(dimensions.get(0), null));

                      // Traverse the next level of the aggregation tree.
                      // Dimensions and keys represent the same level in the tree.
                      // They are used for different purpose (i.e. dimensions are used to
                      // generate the report while the keys are used to traverse the aggregation
                      // tree)
                      traverseAggregationResults(
                          bucketObject,
                          reportData,
                          nodeData,
                          keys.subList(1, keys.size()),
                          metric,
                          dimensions.subList(1, dimensions.size()));
                    });
          }
        });
  }

  public static DataQualityReport parseAggregationResults(
      Optional<JsonObject> aggregationResults, DataQualityReportMetadata metadata) {
    List<Datum> reportData = new ArrayList<>();

    aggregationResults.ifPresent(
        jsonObject ->
            traverseAggregationResults(
                jsonObject,
                reportData,
                new HashMap<>(),
                metadata.getKeys(),
                metadata.getMetrics().get(0),
                metadata.getDimensions()));

    DataQualityReport report = new DataQualityReport();
    return report.withMetadata(metadata).withData(reportData);
  }

  public static List<TagLabel> parseTags(List<TagLabel> tags) {
    if (tags == null) {
      return Collections.emptyList();
    }
    return tags;
  }

  public static SearchAggregation buildAggregationTree(String aggregationString) {
    List<List<Map<String, String>>> aggregationsMetadata = new ArrayList<>();
    SearchAggregationNode root = new SearchAggregationNode("root", "root", null);
    String[] siblings = aggregationString.split(";");
    for (String sibling : siblings) {
      List<Map<String, String>> siblingAggregationsMetadata = new ArrayList<>();
      SearchAggregationNode currentNode = root;
      String[] nestedAggregations = sibling.split(Utilities.doubleQuoteRegexEscape(","), -1);
      for (String aggregation : nestedAggregations) {
        SearchAggregationNode bucketNode = new SearchAggregationNode();
        String[] nestedAggregationSiblings = aggregation.split("::");
        for (int j = 0; j < nestedAggregationSiblings.length; j++) {
          Map<String, String> nestedAggregationMetadata = new HashMap<>();

          String nestedAggregationSibling = nestedAggregationSiblings[j];
          String[] parts =
              nestedAggregationSibling.split(Utilities.doubleQuoteRegexEscape(":(?!:)"));
          for (String part : parts) {
            if (part.contains("&")) {
              String[] subParts = part.split("&");
              Map<String, String> params = new HashMap<>();
              for (String subPart : subParts) {
                String[] kvPairs = subPart.split(Utilities.doubleQuoteRegexEscape("="), -1);
                params.put(kvPairs[0], Utilities.cleanUpDoubleQuotes(kvPairs[1]));
                nestedAggregationMetadata.put(
                    kvPairs[0], Utilities.cleanUpDoubleQuotes(kvPairs[1]));
              }
              bucketNode.setValue(params);
            } else {
              String[] kvPairs = part.split(Utilities.doubleQuoteRegexEscape("="), -1);
              switch (kvPairs[0]) {
                case "aggType":
                  bucketNode.setType(Utilities.cleanUpDoubleQuotes(kvPairs[1]));
                  nestedAggregationMetadata.put(
                      kvPairs[0], Utilities.cleanUpDoubleQuotes(kvPairs[1]));
                  break;
                case "bucketName":
                  bucketNode.setName(Utilities.cleanUpDoubleQuotes(kvPairs[1]));
                  nestedAggregationMetadata.put(
                      kvPairs[0], Utilities.cleanUpDoubleQuotes(kvPairs[1]));
                  break;
                default:
                  nestedAggregationMetadata.put(
                      kvPairs[0], Utilities.cleanUpDoubleQuotes(kvPairs[1]));
                  bucketNode.setValue(
                      Map.of(kvPairs[0], Utilities.cleanUpDoubleQuotes(kvPairs[1])));
              }
            }
          }
          currentNode.addChild(bucketNode);
          if (j < nestedAggregationSiblings.length - 1) {
            bucketNode = new SearchAggregationNode();
          }
          siblingAggregationsMetadata.add(nestedAggregationMetadata);
        }
        currentNode = bucketNode;
      }
      aggregationsMetadata.add(siblingAggregationsMetadata);
    }
    return new SearchAggregation(root, aggregationsMetadata);
  }

  public static String getDescriptionSource(
      String description, Map<String, ChangeSummary> changeSummaryMap, String changeSummaryKey) {
    if (description == null) {
      return null;
    }

    String descriptionSource = ChangeSource.INGESTED.value();

    if (changeSummaryMap != null) {
      if (changeSummaryMap.containsKey(changeSummaryKey)
          && changeSummaryMap.get(changeSummaryKey).getChangeSource() != null) {
        if (AI_BOTS.contains(changeSummaryMap.get(changeSummaryKey).getChangedBy())) {
          // If bot is directly PATCHing and not suggesting, we need to still consider it's a
          // suggested change
          descriptionSource = ChangeSource.SUGGESTED.value();
        } else {
          // Otherwise, use the change summary source
          descriptionSource = changeSummaryMap.get(changeSummaryKey).getChangeSource().value();
        }
      }
    }
    return descriptionSource;
  }

  private static void processTagAndTierSources(
      List<TagLabel> tagList, TagAndTierSources tagAndTierSources) {
    if (tagList == null) {
      return;
    }
    for (TagLabel tag : tagList) {
      // Defensive: tags deserialized from historical entity_extension rows may have null
      // labelType or null tagFQN. Skip the malformed tag entirely.
      if (tag == null) {
        continue;
      }
      String tagFQN = tag.getTagFQN();
      TagLabel.LabelType labelType = tag.getLabelType();
      if (tagFQN == null || labelType == null) {
        continue;
      }
      String tagSource = resolveTagSource(tag, labelType);
      Map<String, Integer> bucket =
          tagFQN.startsWith("Tier.")
              ? tagAndTierSources.getTierSources()
              : tagAndTierSources.getTagSources();
      bucket.merge(tagSource, 1, Integer::sum);
    }
  }

  // AI-bot-applied tags count as Generated regardless of labelType, mirroring
  // getDescriptionSource. Applier is recorded per-tag in appliedBy (set server-side).
  private static String resolveTagSource(TagLabel tag, TagLabel.LabelType labelType) {
    String tagSource = labelType.value();
    if (tag.getAppliedBy() != null && AI_BOTS.contains(tag.getAppliedBy())) {
      tagSource = TagLabel.LabelType.GENERATED.value();
    }
    return tagSource;
  }

  private static void processEntityTagSources(
      EntityInterface<?> entity, TagAndTierSources tagAndTierSources) {
    processTagAndTierSources(entity.getTags(), tagAndTierSources);
  }

  private static void processColumnTagSources(
      ColumnsEntityInterface entity, TagAndTierSources tagAndTierSources) {
    for (Column column : entity.getColumns()) {
      processTagAndTierSources(column.getTags(), tagAndTierSources);
    }
  }

  public static TagAndTierSources processTagAndTierSources(EntityInterface<?> entity) {
    TagAndTierSources tagAndTierSources = new TagAndTierSources();
    processEntityTagSources(entity, tagAndTierSources);
    if (SearchIndexUtils.hasColumns(entity)) {
      processColumnTagSources((ColumnsEntityInterface) entity, tagAndTierSources);
    }
    return tagAndTierSources;
  }

  public static void processDescriptionSource(
      EntityInterface<?> entity,
      Map<String, ChangeSummary> changeSummaryMap,
      Map<String, Integer> descriptionSources) {
    Optional.ofNullable(
            getDescriptionSource(entity.getDescription(), changeSummaryMap, "description"))
        .ifPresent(
            source ->
                descriptionSources.put(source, descriptionSources.getOrDefault(source, 0) + 1));
  }

  public static void processColumnDescriptionSources(
      ColumnsEntityInterface entity,
      Map<String, ChangeSummary> changeSummaryMap,
      Map<String, Integer> descriptionSources) {
    for (Column column : entity.getColumns()) {
      Optional.ofNullable(
              getDescriptionSource(
                  column.getDescription(),
                  changeSummaryMap,
                  String.format("columns.%s.description", column.getName())))
          .ifPresent(
              source ->
                  descriptionSources.put(source, descriptionSources.getOrDefault(source, 0) + 1));
    }
  }

  public static boolean hasColumns(EntityInterface<?> entity) {
    return List.of(entity.getClass().getInterfaces()).contains(ColumnsEntityInterface.class);
  }

  public static Map<String, Integer> processDescriptionSources(
      EntityInterface<?> entity, Map<String, ChangeSummary> changeSummaryMap) {
    Map<String, Integer> descriptionSources = new HashMap<>();
    processDescriptionSource(entity, changeSummaryMap, descriptionSources);
    if (hasColumns(entity)) {
      processColumnDescriptionSources(
          (ColumnsEntityInterface) entity, changeSummaryMap, descriptionSources);
    }
    return descriptionSources;
  }

  public static Map<String, ChangeSummary> getChangeSummaryMap(EntityInterface<?> entity) {
    return Optional.ofNullable(entity.getChangeDescription())
        .map(ChangeDescription::getChangeSummary)
        .map(ChangeSummaryMap::getAdditionalProperties)
        .orElse(null);
  }

  @Getter
  public static class TagAndTierSources {
    private final Map<String, Integer> tagSources;
    private final Map<String, Integer> tierSources;

    public TagAndTierSources() {
      this.tagSources = new HashMap<>();
      this.tierSources = new HashMap<>();
    }
  }

  /**
   * Flattens a custom property value into a searchable string.
   * Handles various types: String, Number, Boolean, List, Map (entityReference, timeInterval, etc.)
   */
  private static String flattenValue(Object value) {
    if (value == null) {
      return "";
    }
    if (value instanceof String) {
      return (String) value;
    }
    if (value instanceof Number || value instanceof Boolean) {
      return value.toString();
    }
    if (value instanceof List<?> list) {
      return list.stream().map(SearchIndexUtils::flattenValue).collect(Collectors.joining(" "));
    }
    if (value instanceof Map<?, ?> map) {
      return flattenMapValue(map);
    }
    return value.toString();
  }

  /**
   * Extracts searchable text from Map-based custom property values.
   * Handles entityReference, timeInterval, hyperlink, table-cp, and other complex types.
   */
  private static String flattenMapValue(Map<?, ?> map) {
    List<String> parts = new ArrayList<>();

    // EntityReference: extract displayName, name, or fullyQualifiedName
    if (map.containsKey("type") && map.containsKey("id")) {
      // This looks like an entityReference
      extractIfPresent(map, "displayName", parts);
      extractIfPresent(map, "name", parts);
      extractIfPresent(map, "fullyQualifiedName", parts);
      if (!parts.isEmpty()) {
        return String.join(" ", parts);
      }
    }

    // TimeInterval: extract start and end
    if (map.containsKey("start") || map.containsKey("end")) {
      extractIfPresent(map, "start", parts);
      extractIfPresent(map, "end", parts);
      if (!parts.isEmpty()) {
        return String.join(" ", parts);
      }
    }

    // Hyperlink: extract url and displayText
    if (map.containsKey("url")) {
      extractIfPresent(map, "displayText", parts);
      extractIfPresent(map, "url", parts);
      if (!parts.isEmpty()) {
        return String.join(" ", parts);
      }
    }

    // Table-cp (rows): flatten nested row data
    if (map.containsKey("rows")) {
      Object rows = map.get("rows");
      if (rows instanceof List) {
        return flattenValue(rows);
      }
    }

    // Generic fallback: extract all string/number values from the map
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      Object v = entry.getValue();
      if (v instanceof String || v instanceof Number) {
        parts.add(v.toString());
      }
    }

    if (!parts.isEmpty()) {
      return String.join(" ", parts);
    }

    // Last resort: JSON representation
    return JsonUtils.pojoToJson(map);
  }

  private static void extractIfPresent(Map<?, ?> map, String key, List<String> parts) {
    Object value = map.get(key);
    if (value != null) {
      String str = value.toString();
      if (!str.isEmpty()) {
        parts.add(str);
      }
    }
  }

  /**
   * Builds typed custom properties for ES nested array indexing.
   * This enables range queries, exact matches, and structured queries on custom properties
   * while keeping the field count bounded.
   *
   * @param extension The extension object containing custom properties
   * @param entityType The entity type (e.g., "table", "dashboard") to look up property types
   * @return List of typed custom property maps for ES nested indexing
   */
  public static List<Map<String, Object>> buildTypedCustomProperties(
      Object extension, String entityType) {
    if (extension == null) {
      return Collections.emptyList();
    }

    List<Map<String, Object>> typedProperties = new ArrayList<>();

    try {
      Map<String, Object> extensionMap = JsonUtils.getMap(extension);
      if (extensionMap == null || extensionMap.isEmpty()) {
        return Collections.emptyList();
      }

      for (Map.Entry<String, Object> entry : extensionMap.entrySet()) {
        String propertyName = entry.getKey();
        Object value = entry.getValue();

        if (value == null) {
          continue;
        }

        String propertyType = getPropertyTypeSafe(entityType, propertyName);
        List<Map<String, Object>> propertyEntries =
            buildTypedPropertyEntries(propertyName, propertyType, value);
        typedProperties.addAll(propertyEntries);
      }
    } catch (Exception e) {
      LOG.warn("Failed to build typed custom properties for entity type {}", entityType, e);
      return Collections.emptyList();
    }

    return typedProperties;
  }

  private static String getPropertyTypeSafe(String entityType, String propertyName) {
    return findPropertyType(entityType, propertyName).orElse("unknown");
  }

  /**
   * The property's current type name, or empty when it is not defined. Empty is kept apart from any
   * name because a user-created field type may itself be called "unknown".
   */
  public static Optional<String> findPropertyType(
      final String entityType, final String propertyName) {
    try {
      return Optional.ofNullable(TypeRegistry.getCustomPropertyType(entityType, propertyName));
    } catch (final Exception e) {
      LOG.debug("Could not find property type for {}.{}", entityType, propertyName);
      return Optional.empty();
    }
  }

  private static List<Map<String, Object>> buildTypedPropertyEntries(
      String propertyName, String propertyType, Object value) {
    List<Map<String, Object>> entries = new ArrayList<>();

    switch (propertyType) {
      case "integer", "number" -> entries.add(buildNumericEntry(propertyName, propertyType, value));
      case "timestamp" -> entries.add(buildTimestampEntry(propertyName, propertyType, value));
      case "timeInterval" -> entries.add(buildTimeIntervalEntry(propertyName, propertyType, value));
      case "date-cp", "dateTime-cp", "time-cp" -> entries.add(
          buildDateStringEntry(propertyName, propertyType, value));
      case "entityReference" -> entries.add(
          buildEntityReferenceEntry(propertyName, propertyType, value));
      case "entityReferenceList" -> entries.addAll(
          buildEntityReferenceListEntries(propertyName, propertyType, value));
      case "enum" -> entries.addAll(buildEnumEntries(propertyName, propertyType, value));
      case "markdown", "sqlQuery" -> entries.add(buildTextEntry(propertyName, propertyType, value));
      case "table-cp" -> entries.addAll(buildTableEntries(propertyName, propertyType, value));
      case "hyperlink-cp" -> entries.addAll(
          buildHyperlinkEntries(propertyName, propertyType, value));
      default -> entries.add(buildStringEntry(propertyName, propertyType, value));
    }

    return entries;
  }

  private static Map<String, Object> buildNumericEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    if (value instanceof Number num) {
      if (value instanceof Double || value instanceof Float) {
        entry.put("doubleValue", num.doubleValue());
      } else {
        entry.put("longValue", num.longValue());
      }
    } else if (value instanceof String str) {
      try {
        if (str.contains(".")) {
          entry.put("doubleValue", Double.parseDouble(str));
        } else {
          entry.put("longValue", Long.parseLong(str));
        }
      } catch (NumberFormatException e) {
        entry.put("stringValue", str);
      }
    }
    return entry;
  }

  private static Map<String, Object> buildTimestampEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    if (value instanceof Number num) {
      entry.put("longValue", num.longValue());
    } else if (value instanceof String str) {
      try {
        entry.put("longValue", Long.parseLong(str));
      } catch (NumberFormatException e) {
        entry.put("stringValue", str);
      }
    }
    return entry;
  }

  private static Map<String, Object> buildTimeIntervalEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    if (value instanceof Map<?, ?> map) {
      Object start = map.get("start");
      Object end = map.get("end");
      if (start instanceof Number num) {
        entry.put("start", num.longValue());
      }
      if (end instanceof Number num) {
        entry.put("end", num.longValue());
      }
    }
    return entry;
  }

  private static Map<String, Object> buildDateStringEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    entry.put("stringValue", value.toString());
    return entry;
  }

  private static Map<String, Object> buildEntityReferenceEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    if (value instanceof Map<?, ?> map) {
      populateEntityRefFields(entry, map);
    }
    return entry;
  }

  private static List<Map<String, Object>> buildEntityReferenceListEntries(
      String name, String propertyType, Object value) {
    List<Map<String, Object>> entries = new ArrayList<>();
    if (value instanceof List<?> list) {
      for (Object item : list) {
        if (item instanceof Map<?, ?> map) {
          Map<String, Object> entry = createBaseEntry(name, propertyType);
          populateEntityRefFields(entry, map);
          entries.add(entry);
        }
      }
    }
    if (entries.isEmpty()) {
      entries.add(createBaseEntry(name, propertyType));
    }
    return entries;
  }

  private static void populateEntityRefFields(Map<String, Object> entry, Map<?, ?> map) {
    if (map.get("id") != null) {
      entry.put("refId", map.get("id").toString());
    }
    if (map.get("type") != null) {
      entry.put("refType", map.get("type").toString());
    }
    if (map.get("name") != null) {
      entry.put("refName", map.get("name").toString());
    }
    if (map.get("fullyQualifiedName") != null) {
      entry.put("refFqn", map.get("fullyQualifiedName").toString());
    }
    if (map.get("displayName") != null) {
      entry.put("stringValue", map.get("displayName").toString());
    }
  }

  private static List<Map<String, Object>> buildEnumEntries(
      String name, String propertyType, Object value) {
    List<Map<String, Object>> entries = new ArrayList<>();
    if (value instanceof List<?> list) {
      for (Object item : list) {
        Map<String, Object> entry = createBaseEntry(name, propertyType);
        entry.put("stringValue", item.toString());
        entries.add(entry);
      }
    } else if (value instanceof String str) {
      Map<String, Object> entry = createBaseEntry(name, propertyType);
      entry.put("stringValue", str);
      entries.add(entry);
    }
    if (entries.isEmpty()) {
      entries.add(createBaseEntry(name, propertyType));
    }
    return entries;
  }

  private static Map<String, Object> buildTextEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    entry.put("textValue", value.toString());
    entry.put("stringValue", value.toString());
    return entry;
  }

  private static List<Map<String, Object>> buildTableEntries(
      String name, String propertyType, Object value) {
    List<Map<String, Object>> entries = new ArrayList<>();
    if (value instanceof Map<?, ?> map && map.containsKey("rows")) {
      Object rowsObj = map.get("rows");
      if (rowsObj instanceof List<?> rows) {
        for (Object rowObj : rows) {
          if (rowObj instanceof Map<?, ?> row) {
            for (Map.Entry<?, ?> cell : row.entrySet()) {
              String columnName = cell.getKey().toString();
              String cellValue = cell.getValue() != null ? cell.getValue().toString() : "";
              Map<String, Object> entry =
                  createBaseEntry(name + ".rows." + columnName, propertyType);
              entry.put("stringValue", cellValue);
              entry.put("textValue", cellValue);
              entries.add(entry);
            }
          }
        }
      }
    }
    return entries;
  }

  private static List<Map<String, Object>> buildHyperlinkEntries(
      String name, String propertyType, Object value) {
    List<Map<String, Object>> entries = new ArrayList<>();
    if (value instanceof Map<?, ?> map) {
      // Create separate entries for URL and displayText with distinct names
      // This allows wildcard search on each field independently
      if (map.get("url") != null) {
        Map<String, Object> urlEntry = createBaseEntry(name + ".url", propertyType);
        String urlValue = map.get("url").toString();
        urlEntry.put("stringValue", urlValue);
        urlEntry.put("textValue", urlValue);
        entries.add(urlEntry);
      }
      if (map.get("displayText") != null) {
        Map<String, Object> displayTextEntry = createBaseEntry(name + ".displayText", propertyType);
        String displayTextValue = map.get("displayText").toString();
        displayTextEntry.put("stringValue", displayTextValue);
        displayTextEntry.put("textValue", displayTextValue);
        entries.add(displayTextEntry);
      }
    }
    return entries;
  }

  private static Map<String, Object> buildStringEntry(
      String name, String propertyType, Object value) {
    Map<String, Object> entry = createBaseEntry(name, propertyType);
    String strValue = flattenValue(value);
    entry.put("stringValue", strValue);
    entry.put("textValue", strValue);
    return entry;
  }

  private static Map<String, Object> createBaseEntry(String name, String propertyType) {
    Map<String, Object> entry = new HashMap<>();
    entry.put("name", name);
    entry.put("propertyType", propertyType);
    return entry;
  }

  /**
   * Transforms column extensions to typed custom properties within the search document.
   * This modifies the columns in-place to add customPropertiesTyped for each column
   * that has an extension, keeping the field count bounded.
   *
   * @param doc The search document containing columns
   * @param columnEntityType The entity type for column custom properties (e.g., "tableColumn")
   */
  @SuppressWarnings("unchecked")
  public static void transformColumnExtensions(Map<String, Object> doc, String columnEntityType) {
    transformColumnExtensionsAtPath(doc, "columns", columnEntityType);
  }

  /**
   * Transforms column extensions to typed custom properties at a nested path.
   * This is useful for entities like Container where columns are at "dataModel.columns".
   *
   * @param doc The search document
   * @param path The path to the columns (e.g., "columns" or "dataModel.columns")
   * @param columnEntityType The entity type for column custom properties
   */
  @SuppressWarnings("unchecked")
  public static void transformColumnExtensionsAtPath(
      Map<String, Object> doc, String path, String columnEntityType) {
    String[] pathParts = path.split("\\.");
    Object current = doc;

    // Navigate to the parent of the columns
    for (int i = 0; i < pathParts.length - 1; i++) {
      if (current instanceof Map) {
        current = ((Map<String, Object>) current).get(pathParts[i]);
      } else {
        return;
      }
    }

    if (current instanceof Map) {
      Object columnsObj = ((Map<String, Object>) current).get(pathParts[pathParts.length - 1]);
      if (columnsObj instanceof List) {
        List<Map<String, Object>> columns = (List<Map<String, Object>>) columnsObj;
        transformColumnExtensionsRecursive(columns, columnEntityType);
      }
    }
  }

  @SuppressWarnings("unchecked")
  private static void transformColumnExtensionsRecursive(
      List<Map<String, Object>> columns, String columnEntityType) {
    if (columns == null || columns.isEmpty()) {
      return;
    }

    for (Map<String, Object> column : columns) {
      // Transform extension to customPropertiesTyped
      Object extensionObj = column.get("extension");
      if (extensionObj != null) {
        List<Map<String, Object>> typedProps =
            buildTypedCustomProperties(extensionObj, columnEntityType);
        if (!typedProps.isEmpty()) {
          column.put("customPropertiesTyped", typedProps);
        }
      }

      // Process nested children recursively
      Object childrenObj = column.get("children");
      if (childrenObj instanceof List) {
        List<Map<String, Object>> children = (List<Map<String, Object>>) childrenObj;
        transformColumnExtensionsRecursive(children, columnEntityType);
      }
    }
  }

  /**
   * The complete tag-FQN set search access control matches tag conditions against, mirroring each
   * repository's canonical {@code getAllTags(entity)} across root and child structures (table/data
   * model/container/worksheet columns, pipeline tasks, topic & API endpoint schema fields, ML model
   * features & sources, and search index fields).
   */
  public static List<String> policyTagFqns(EntityInterface<?> entity) {
    Set<String> fqns = new LinkedHashSet<>();
    if (entity != null) {
      addTagFqns(fqns, entity.getTags());
      addNestedPolicyTagFqns(fqns, entity);
    }
    return List.copyOf(fqns);
  }

  /**
   * The tag FQNs search access control matches a tag condition on a table or its columns against:
   * every tag the table's own endpoints decide on.
   */
  public static List<String> policyTagFqns(Table table) {
    return policyTagFqns((EntityInterface<?>) table);
  }

  private static void addNestedPolicyTagFqns(Set<String> fqns, EntityInterface<?> entity) {
    switch (entity) {
      case Table table -> {
        addColumnTagFqns(fqns, table.getColumns());
        if (table.getDataModel() != null) {
          addTagFqns(fqns, table.getDataModel().getTags());
          addColumnTagFqns(fqns, table.getDataModel().getColumns());
        }
      }
      case Pipeline pipeline -> {
        for (Task task : listOrEmpty(pipeline.getTasks())) {
          addTagFqns(fqns, task.getTags());
        }
      }
      case Topic topic -> {
        if (topic.getMessageSchema() != null) {
          addFieldTagFqns(fqns, topic.getMessageSchema().getSchemaFields());
        }
      }
      case Container container -> {
        if (container.getDataModel() != null) {
          addColumnTagFqns(fqns, container.getDataModel().getColumns());
        }
      }
      case DashboardDataModel model -> addColumnTagFqns(fqns, model.getColumns());
      case MlModel mlModel -> {
        for (MlFeature feature : listOrEmpty(mlModel.getMlFeatures())) {
          addTagFqns(fqns, feature.getTags());
          for (MlFeatureSource source : listOrEmpty(feature.getFeatureSources())) {
            addTagFqns(fqns, source.getTags());
          }
        }
      }
      case SearchIndex searchIndex -> addSearchIndexFieldTagFqns(fqns, searchIndex.getFields());
      case APIEndpoint endpoint -> {
        if (endpoint.getResponseSchema() != null) {
          addFieldTagFqns(fqns, endpoint.getResponseSchema().getSchemaFields());
        }
        if (endpoint.getRequestSchema() != null) {
          addFieldTagFqns(fqns, endpoint.getRequestSchema().getSchemaFields());
        }
      }
      case Worksheet worksheet -> addColumnTagFqns(fqns, worksheet.getColumns());
      default -> {
        // Entity types without child tag containers carry all policy tags on entity.getTags().
      }
    }
  }

  private static void addColumnTagFqns(Set<String> fqns, List<Column> columns) {
    for (Column column : listOrEmpty(columns)) {
      addTagFqns(fqns, column.getTags());
      addColumnTagFqns(fqns, column.getChildren());
    }
  }

  private static void addFieldTagFqns(Set<String> fqns, List<Field> fields) {
    for (Field field : listOrEmpty(fields)) {
      addTagFqns(fqns, field.getTags());
      addFieldTagFqns(fqns, field.getChildren());
    }
  }

  private static void addSearchIndexFieldTagFqns(Set<String> fqns, List<SearchIndexField> fields) {
    for (SearchIndexField field : listOrEmpty(fields)) {
      addTagFqns(fqns, field.getTags());
      addSearchIndexFieldTagFqns(fqns, field.getChildren());
    }
  }

  private static void addTagFqns(Set<String> fqns, List<TagLabel> tags) {
    for (TagLabel tag : listOrEmpty(tags)) {
      if (tag.getTagFQN() != null) {
        fqns.add(tag.getTagFQN());
      }
    }
  }
}
