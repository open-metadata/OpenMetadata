package org.openmetadata.service.search.elasticsearch;

import static jakarta.ws.rs.core.Response.Status.OK;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.FieldValue;
import es.co.elastic.clients.elasticsearch._types.aggregations.Aggregation;
import es.co.elastic.clients.elasticsearch._types.aggregations.CalendarInterval;
import es.co.elastic.clients.elasticsearch._types.mapping.Property;
import es.co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.indices.GetMappingResponse;
import es.co.elastic.clients.json.JsonData;
import io.micrometer.core.instrument.Timer;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.text.WordUtils;
import org.openmetadata.schema.dataInsight.DataInsightChartResult;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.dataInsight.custom.FormulaHolder;
import org.openmetadata.schema.entity.data.QueryCostSearchResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.dataInsight.DataInsightAggregatorInterface;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.jdbi3.DataInsightChartRepository;
import org.openmetadata.service.jdbi3.DataInsightSystemChartRepository;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.search.DataInsightAggregatorClient;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchPolicyRenderer;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchAggregatedUnusedAssetsCountAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchAggregatedUnusedAssetsSizeAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchAggregatedUsedvsUnusedAssetsCountAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchAggregatedUsedvsUnusedAssetsSizeAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchDailyActiveUsersAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchDynamicChartAggregatorFactory;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchDynamicChartAggregatorInterface;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchLineChartAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchMostActiveUsersAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchMostViewedEntitiesAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchPageViewsByEntitiesAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.ElasticSearchUnusedAssetsAggregator;
import org.openmetadata.service.search.elasticsearch.dataInsightAggregators.QueryCostRecordsAggregator;
import org.openmetadata.service.search.security.RBACConditionEvaluator;

@Slf4j
public class ElasticSearchDataInsightAggregatorManager implements DataInsightAggregatorClient {
  private final ElasticsearchClient client;
  private final boolean isClientAvailable;
  private final RBACConditionEvaluator rbacConditionEvaluator;

  public ElasticSearchDataInsightAggregatorManager(ElasticsearchClient client) {
    this(client, null);
  }

  public ElasticSearchDataInsightAggregatorManager(
      ElasticsearchClient client, RBACConditionEvaluator rbacConditionEvaluator) {
    this.client = client;
    this.isClientAvailable = client != null;
    this.rbacConditionEvaluator = rbacConditionEvaluator;
  }

  DataInsightCustomChartResultList executeBuildDIChart(
      ReadOperation.DataInsightChart operation, ReadPolicy policy) throws IOException {
    DataInsightCustomChartResultList result = null;
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot build DI chart.");
    } else {
      DataInsightChartQuery chartQuery = operation.chartQuery();
      DataInsightCustomChart diChart = chartQuery.chart();
      ElasticSearchDynamicChartAggregatorInterface aggregator =
          ElasticSearchDynamicChartAggregatorFactory.getAggregator(diChart);
      if (aggregator != null) {
        result = runChartAggregation(aggregator, chartQuery, policy);
      }
    }
    return result;
  }

  private DataInsightCustomChartResultList runChartAggregation(
      ElasticSearchDynamicChartAggregatorInterface aggregator,
      DataInsightChartQuery chartQuery,
      ReadPolicy policy)
      throws IOException {
    List<FormulaHolder> formulas = new ArrayList<>();
    Map<String, ElasticSearchLineChartAggregator.MetricFormulaHolder> metricFormulaHolder =
        new HashMap<>();
    SearchRequest searchRequest =
        aggregator.prepareSearchRequest(
            chartQuery.chart(),
            chartQuery.start(),
            chartQuery.end(),
            formulas,
            metricFormulaHolder,
            chartQuery.live());
    chartQuery.requireRequestIndex(searchRequest.index());
    SearchRequest restricted = applyChartPolicy(searchRequest, policy);
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(restricted, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
    if (restricted != searchRequest) {
      SearchPolicyRenderer.refuseIncompleteRestrictedRead(
          failedShards(searchResponse), searchResponse.timedOut(), chartQuery.index());
    }
    return aggregator.processSearchResponse(
        chartQuery.chart(), searchResponse, formulas, metricFormulaHolder);
  }

  private static int failedShards(SearchResponse<JsonData> response) {
    return response.shards() == null ? 0 : ((Number) response.shards().failed()).intValue();
  }

  /** Both live and snapshot charts read under the caller's policy, each with its own rendering. */
  static SearchRequest applyChartPolicy(SearchRequest unrestricted, ReadPolicy policy) {
    Query restricted = ElasticRbacQueries.applyPolicy(unrestricted.query(), policy);
    return restricted == unrestricted.query()
        ? unrestricted
        : SearchRequest.of(
            b ->
                b.index(unrestricted.index())
                    .size(unrestricted.size())
                    .aggregations(unrestricted.aggregations())
                    .query(restricted));
  }

  @Override
  public List<Map<String, String>> fetchDIChartFields() {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot fetch DI chart fields.");
      return new ArrayList<>();
    }

    List<Map<String, String>> fields = new ArrayList<>();
    for (String type : DataInsightSystemChartRepository.dataAssetTypes) {
      try {
        String indexName =
            DataInsightSystemChartRepository.getDataInsightsIndexPrefix()
                + "-"
                + type.toLowerCase();

        GetMappingResponse response = client.indices().getMapping(m -> m.index(indexName));

        // Iterate over all indices in the response to handle data streams
        // where the backing index name differs from the alias (e.g., .ds-di-data-assets-database-*)
        for (var entry : response.mappings().entrySet()) {
          var indexMappingRecord = entry.getValue();
          if (indexMappingRecord != null && indexMappingRecord.mappings().properties() != null) {
            getFieldNames(indexMappingRecord.mappings().properties(), "", fields, type);
          }
        }
      } catch (Exception e) {
        LOG.error("Failed to get mappings for type: {}", type, e);
      }
    }
    return fields;
  }

  @Override
  public Response listDataInsightChartResult(
      Long startTs,
      Long endTs,
      String tier,
      String team,
      DataInsightChartResult.DataInsightChartType dataInsightChartName,
      Integer size,
      Integer from,
      String queryFilter,
      String dataReportIndex)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot list DI chart result.");
      return Response.status(Response.Status.SERVICE_UNAVAILABLE)
          .entity("ElasticSearch client is not available")
          .build();
    }

    SearchRequest searchRequest =
        buildSearchRequest(
            startTs,
            endTs,
            tier,
            team,
            dataInsightChartName,
            size,
            from,
            queryFilter,
            dataReportIndex);
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
    return Response.status(OK)
        .entity(processDataInsightChartResult(searchResponse, dataInsightChartName))
        .build();
  }

  @Override
  public QueryCostSearchResult getQueryCostRecords(String serviceName) throws IOException {
    if (!isClientAvailable) {
      LOG.error("ElasticSearch client is not available. Cannot get query cost records.");
      return null;
    }

    SearchRequest searchRequest = QueryCostRecordsAggregator.getQueryCostRecords(serviceName);
    Timer.Sample searchTimerSample = RequestLatencyContext.startSearchOperation();
    SearchResponse<JsonData> searchResponse;
    try {
      searchResponse = client.search(searchRequest, JsonData.class);
    } finally {
      if (searchTimerSample != null) {
        RequestLatencyContext.endSearchOperation(searchTimerSample);
      }
    }
    return QueryCostRecordsAggregator.parseQueryCostResponse(searchResponse);
  }

  /**
   * Collects the leaf field names of one entity type's index mapping into {@code fieldList}.
   *
   * <p>The seen-set is seeded from {@code fieldList} rather than built fresh, because a datastream
   * resolves to backing indices and this runs once per index: a per-call set would stop
   * deduplicating across them. Seeding costs one pass over the accumulated list per call, where
   * scanning it per field cost a pass per leaf.
   */
  static void getFieldNames(
      Map<String, Property> properties,
      String prefix,
      List<Map<String, String>> fieldList,
      String entityType) {
    Set<String> seen = new HashSet<>();
    for (Map<String, String> field : fieldList) {
      seen.add(seenKey(field.get("entityType"), field.get("name")));
    }
    collectFieldNames(properties, prefix, fieldList, entityType, seen);
  }

  private static String seenKey(String entityType, String name) {
    return entityType + ' ' + name;
  }

  private static void collectFieldNames(
      Map<String, Property> properties,
      String prefix,
      List<Map<String, String>> fieldList,
      String entityType,
      Set<String> seen) {

    if (properties == null) {
      return;
    }

    for (Map.Entry<String, Property> entry : properties.entrySet()) {
      String fieldKey = entry.getKey();
      Property property = entry.getValue();

      if (property._kind() == null) {
        continue;
      }

      String type = property._kind().name().toLowerCase();
      String baseFieldName = prefix.isEmpty() ? fieldKey : prefix + "." + fieldKey;
      String adjustedFieldName = baseFieldName;

      if ("text".equals(type)) {
        if (property.isText()
            && property.text().fields() != null
            && property.text().fields().containsKey("keyword")) {
          adjustedFieldName = baseFieldName + ".keyword";
        }
      }

      String displayName = WordUtils.capitalize(baseFieldName.replace(".", " "));

      final String finalFieldName = adjustedFieldName;

      // Only add non-object/nested leaf fields
      if (!"object".equals(type) && !"nested".equals(type)) {
        // Deduplicate per entity type, not globally. A global dedup credits a shared field name
        // to whichever type is iterated first, and the iteration source is a Set.of whose order is
        // salted per JVM start: a type whose every field name was already claimed contributes
        // nothing, and which types those are changes on restart.
        if (seen.add(seenKey(entityType, finalFieldName))) {
          Map<String, String> fieldMap = new HashMap<>();
          fieldMap.put("name", finalFieldName);
          fieldMap.put("displayName", displayName);
          fieldMap.put("type", type);
          fieldMap.put("entityType", entityType);
          fieldList.add(fieldMap);
        }
      }

      // Recurse into object fields only. A `nested` mapping stores its children as separate hidden
      // Lucene documents, so neither a terms aggregation nor the root-level query_string a chart
      // formula's q= compiles to can reach them: every descendant of a nested field is unusable in
      // a custom chart and must not be advertised.
      if (property.isObject() && property.object().properties() != null) {
        collectFieldNames(
            property.object().properties(), baseFieldName, fieldList, entityType, seen);
      }
    }
  }

  private DataInsightChartResult processDataInsightChartResult(
      SearchResponse<JsonData> searchResponse,
      DataInsightChartResult.DataInsightChartType dataInsightChartType) {
    DataInsightAggregatorInterface processor =
        createDataAggregator(searchResponse, dataInsightChartType);
    return processor.process(dataInsightChartType);
  }

  private DataInsightAggregatorInterface createDataAggregator(
      SearchResponse<JsonData> response,
      DataInsightChartResult.DataInsightChartType dataInsightChartType)
      throws IllegalArgumentException {
    return switch (dataInsightChartType) {
      case DAILY_ACTIVE_USERS -> new ElasticSearchDailyActiveUsersAggregator(
          response.aggregations());
      case PAGE_VIEWS_BY_ENTITIES -> new ElasticSearchPageViewsByEntitiesAggregator(
          response.aggregations());
      case MOST_ACTIVE_USERS -> new ElasticSearchMostActiveUsersAggregator(response.aggregations());
      case MOST_VIEWED_ENTITIES -> new ElasticSearchMostViewedEntitiesAggregator(
          response.aggregations());
      case UNUSED_ASSETS -> new ElasticSearchUnusedAssetsAggregator(response.hits());
      case AGGREGATED_UNUSED_ASSETS_SIZE -> new ElasticSearchAggregatedUnusedAssetsSizeAggregator(
          response.aggregations());
      case AGGREGATED_UNUSED_ASSETS_COUNT -> new ElasticSearchAggregatedUnusedAssetsCountAggregator(
          response.aggregations());
      case AGGREGATED_USED_VS_UNUSED_ASSETS_COUNT -> new ElasticSearchAggregatedUsedvsUnusedAssetsCountAggregator(
          response.aggregations());
      case AGGREGATED_USED_VS_UNUSED_ASSETS_SIZE -> new ElasticSearchAggregatedUsedvsUnusedAssetsSizeAggregator(
          response.aggregations());
    };
  }

  private SearchRequest buildSearchRequest(
      Long startTs,
      Long endTs,
      String tier,
      String team,
      DataInsightChartResult.DataInsightChartType dataInsightChartName,
      Integer size,
      Integer from,
      String queryFilter,
      String dataReportIndex) {

    SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder();

    String indexName = Entity.getSearchRepository().getIndexOrAliasName(dataReportIndex);
    searchRequestBuilder.index(indexName);

    BoolQuery.Builder boolQueryBuilder = new BoolQuery.Builder();

    if (team != null
        && DataInsightChartRepository.SUPPORTS_TEAM_FILTER.contains(dataInsightChartName.value())) {
      List<String> teamArray = Arrays.asList(team.split("\\s*,\\s*"));
      List<FieldValue> teamValues =
          teamArray.stream().map(FieldValue::of).collect(Collectors.toList());

      String teamField =
          DataInsightChartRepository.USES_OWNER_FIELD_FOR_TEAM_FILTER.contains(
                  dataInsightChartName.value())
              ? DataInsightChartRepository.DATA_OWNER
              : DataInsightChartRepository.DATA_TEAM;
      Query teamQuery =
          Query.of(q -> q.terms(t -> t.field(teamField).terms(tv -> tv.value(teamValues))));
      boolQueryBuilder.must(teamQuery);
    }

    if (tier != null
        && DataInsightChartRepository.SUPPORTS_TIER_FILTER.contains(dataInsightChartName.value())) {
      List<String> tierArray = Arrays.asList(tier.split("\\s*,\\s*"));
      List<FieldValue> tierValues =
          tierArray.stream().map(FieldValue::of).collect(Collectors.toList());

      Query tierQuery =
          Query.of(
              q ->
                  q.terms(
                      t ->
                          t.field(DataInsightChartRepository.DATA_ENTITY_TIER)
                              .terms(tv -> tv.value(tierValues))));
      boolQueryBuilder.must(tierQuery);
    }

    if (!DataInsightChartRepository.SUPPORTS_NULL_DATE_RANGE.contains(
        dataInsightChartName.value())) {
      if (startTs == null || endTs == null) {
        throw new IllegalArgumentException(
            String.format(
                "Start and End date are required for chart type %s", dataInsightChartName));
      }

      Query rangeQuery =
          Query.of(
              q ->
                  q.range(
                      r ->
                          r.untyped(
                              u ->
                                  u.field(DataInsightChartRepository.TIMESTAMP)
                                      .gte(
                                          es.co.elastic.clients.json.JsonData.of(
                                              String.valueOf(startTs)))
                                      .lte(
                                          es.co.elastic.clients.json.JsonData.of(
                                              String.valueOf(endTs))))));
      boolQueryBuilder.must(rangeQuery);
    }

    if (!nullOrEmpty(queryFilter) && !queryFilter.equals("{}")) {
      try {
        Query customFilter;
        if (queryFilter.trim().startsWith("{")) {
          String queryToProcess = EsUtils.parseJsonQuery(queryFilter);
          customFilter = Query.of(q -> q.withJson(new StringReader(queryToProcess)));
        } else {
          customFilter = Query.of(q -> q.queryString(qs -> qs.query(queryFilter)));
        }
        boolQueryBuilder.filter(customFilter);
      } catch (Exception ex) {
        LOG.warn("Error parsing query_filter from query parameters, ignoring filter", ex);
      }
    }

    searchRequestBuilder.query(Query.of(q -> q.bool(boolQueryBuilder.build())));

    if (!dataInsightChartName
        .toString()
        .equalsIgnoreCase(DataInsightChartResult.DataInsightChartType.UNUSED_ASSETS.toString())) {
      Map<String, Aggregation> aggregations = buildQueryAggregation(dataInsightChartName);
      searchRequestBuilder.aggregations(aggregations);
      searchRequestBuilder.size(0);
      searchRequestBuilder.source(s -> s.fetch(false));
      searchRequestBuilder.timeout("30s");
    } else {
      searchRequestBuilder.source(s -> s.fetch(true));
      searchRequestBuilder.from(from);
      searchRequestBuilder.size(size);
      searchRequestBuilder.sort(
          so ->
              so.field(
                  f ->
                      f.field("data.lifeCycle.accessed.timestamp")
                          .order(es.co.elastic.clients.elasticsearch._types.SortOrder.Desc)));
    }

    return searchRequestBuilder.build();
  }

  private Map<String, Aggregation> buildQueryAggregation(
      DataInsightChartResult.DataInsightChartType dataInsightChartName) {
    Map<String, Aggregation> aggregations = new HashMap<>();

    switch (dataInsightChartName) {
      case DAILY_ACTIVE_USERS:
        aggregations.put(
            DataInsightChartRepository.TIMESTAMP,
            Aggregation.of(
                a ->
                    a.dateHistogram(
                        dh ->
                            dh.field(DataInsightChartRepository.TIMESTAMP)
                                .calendarInterval(CalendarInterval.Day))));
        break;

      case PAGE_VIEWS_BY_ENTITIES:
        Map<String, Aggregation> subAggs = new HashMap<>();
        subAggs.put(
            DataInsightChartRepository.ENTITY_TYPE,
            Aggregation.of(
                a ->
                    a.terms(t -> t.field(DataInsightChartRepository.DATA_ENTITY_TYPE).size(1000))
                        .aggregations(
                            Map.of(
                                DataInsightChartRepository.PAGE_VIEWS,
                                Aggregation.of(
                                    sa ->
                                        sa.sum(
                                            s ->
                                                s.field(
                                                    DataInsightChartRepository.DATA_VIEWS)))))));

        aggregations.put(
            DataInsightChartRepository.TIMESTAMP,
            Aggregation.of(
                a ->
                    a.dateHistogram(
                            dh ->
                                dh.field(DataInsightChartRepository.TIMESTAMP)
                                    .calendarInterval(CalendarInterval.Day))
                        .aggregations(subAggs)));
        break;

      case MOST_VIEWED_ENTITIES:
        Map<String, Aggregation> mostViewedSubAggs = new HashMap<>();
        mostViewedSubAggs.put(
            DataInsightChartRepository.PAGE_VIEWS,
            Aggregation.of(a -> a.sum(s -> s.field(DataInsightChartRepository.DATA_VIEWS))));
        mostViewedSubAggs.put(
            DataInsightChartRepository.OWNER,
            Aggregation.of(a -> a.terms(t -> t.field(DataInsightChartRepository.DATA_OWNER))));
        mostViewedSubAggs.put(
            DataInsightChartRepository.ENTITY_TYPE,
            Aggregation.of(
                a -> a.terms(t -> t.field(DataInsightChartRepository.DATA_ENTITY_TYPE))));
        mostViewedSubAggs.put(
            DataInsightChartRepository.ENTITY_HREF,
            Aggregation.of(
                a -> a.terms(t -> t.field(DataInsightChartRepository.DATA_ENTITY_HREF))));

        aggregations.put(
            DataInsightChartRepository.ENTITY_FQN,
            Aggregation.of(
                a ->
                    a.terms(t -> t.field(DataInsightChartRepository.DATA_ENTITY_FQN).size(10))
                        .aggregations(mostViewedSubAggs)));
        break;

      case MOST_ACTIVE_USERS:
        Map<String, Aggregation> mostActiveSubAggs = new HashMap<>();
        mostActiveSubAggs.put(
            DataInsightChartRepository.SESSIONS,
            Aggregation.of(a -> a.sum(s -> s.field(DataInsightChartRepository.DATA_SESSIONS))));
        mostActiveSubAggs.put(
            DataInsightChartRepository.PAGE_VIEWS,
            Aggregation.of(a -> a.sum(s -> s.field(DataInsightChartRepository.DATA_PAGE_VIEWS))));
        mostActiveSubAggs.put(
            DataInsightChartRepository.LAST_SESSION,
            Aggregation.of(a -> a.max(m -> m.field(DataInsightChartRepository.DATA_LAST_SESSION))));
        mostActiveSubAggs.put(
            DataInsightChartRepository.SESSION_DURATION,
            Aggregation.of(
                a -> a.sum(s -> s.field(DataInsightChartRepository.DATA_TOTAL_SESSION_DURATION))));
        mostActiveSubAggs.put(
            DataInsightChartRepository.TEAM,
            Aggregation.of(a -> a.terms(t -> t.field(DataInsightChartRepository.DATA_TEAM))));

        aggregations.put(
            DataInsightChartRepository.USER_NAME,
            Aggregation.of(
                a ->
                    a.terms(t -> t.field(DataInsightChartRepository.DATA_USER_NAME).size(10))
                        .aggregations(mostActiveSubAggs)));
        break;

      case AGGREGATED_UNUSED_ASSETS_COUNT:
      case AGGREGATED_UNUSED_ASSETS_SIZE:
        boolean isSize =
            dataInsightChartName.equals(
                DataInsightChartResult.DataInsightChartType.AGGREGATED_UNUSED_ASSETS_SIZE);
        String[] types = new String[] {"frequentlyUsedDataAssets", "unusedDataAssets"};
        String fieldType = isSize ? "size" : "count";

        Map<String, Aggregation> assetAggs = new HashMap<>();
        for (String type : types) {
          assetAggs.put(
              String.format("%sThreeDays", type),
              Aggregation.of(
                  a ->
                      a.sum(s -> s.field(String.format("data.%s.%s.threeDays", type, fieldType)))));
          assetAggs.put(
              String.format("%sSevenDays", type),
              Aggregation.of(
                  a ->
                      a.sum(s -> s.field(String.format("data.%s.%s.sevenDays", type, fieldType)))));
          assetAggs.put(
              String.format("%sFourteenDays", type),
              Aggregation.of(
                  a ->
                      a.sum(
                          s ->
                              s.field(String.format("data.%s.%s.fourteenDays", type, fieldType)))));
          assetAggs.put(
              String.format("%sThirtyDays", type),
              Aggregation.of(
                  a ->
                      a.sum(
                          s -> s.field(String.format("data.%s.%s.thirtyDays", type, fieldType)))));
          assetAggs.put(
              String.format("%sSixtyDays", type),
              Aggregation.of(
                  a ->
                      a.sum(s -> s.field(String.format("data.%s.%s.sixtyDays", type, fieldType)))));
        }

        aggregations.put(
            DataInsightChartRepository.TIMESTAMP,
            Aggregation.of(
                a ->
                    a.dateHistogram(
                            dh ->
                                dh.field(DataInsightChartRepository.TIMESTAMP)
                                    .calendarInterval(CalendarInterval.Day))
                        .aggregations(assetAggs)));
        break;

      case AGGREGATED_USED_VS_UNUSED_ASSETS_SIZE:
      case AGGREGATED_USED_VS_UNUSED_ASSETS_COUNT:
        boolean isSizeReport =
            dataInsightChartName.equals(
                DataInsightChartResult.DataInsightChartType.AGGREGATED_USED_VS_UNUSED_ASSETS_SIZE);
        String totalFieldString = isSizeReport ? "totalSize" : "totalCount";

        Map<String, Aggregation> usedVsUnusedAggs = new HashMap<>();
        usedVsUnusedAggs.put(
            "totalUnused",
            Aggregation.of(
                a ->
                    a.sum(
                        s ->
                            s.field(String.format("data.unusedDataAssets.%s", totalFieldString)))));
        usedVsUnusedAggs.put(
            "totalUsed",
            Aggregation.of(
                a ->
                    a.sum(
                        s ->
                            s.field(
                                String.format(
                                    "data.frequentlyUsedDataAssets.%s", totalFieldString)))));

        aggregations.put(
            DataInsightChartRepository.TIMESTAMP,
            Aggregation.of(
                a ->
                    a.dateHistogram(
                            dh ->
                                dh.field(DataInsightChartRepository.TIMESTAMP)
                                    .calendarInterval(CalendarInterval.Day))
                        .aggregations(usedVsUnusedAggs)));
        break;

      default:
        throw new IllegalArgumentException(
            String.format("Invalid dataInsightChartType name %s", dataInsightChartName));
    }

    return aggregations;
  }
}
