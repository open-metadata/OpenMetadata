package org.openmetadata.service.search.elasticsearch.aggregations;

import es.co.elastic.clients.elasticsearch._types.SortOrder;
import es.co.elastic.clients.elasticsearch._types.aggregations.Aggregation;
import es.co.elastic.clients.elasticsearch._types.aggregations.TopHitsAggregation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchSourceBuilderFactory;
import org.openmetadata.service.search.security.PrivateSearchFields;

@Setter
@Getter
public class ElasticTopHitsAggregations implements ElasticAggregations {
  static final String aggregationType = "top_hits";
  private final List<String> defaultSourceExcludes;
  private String aggregationName;
  private Aggregation aggregation;
  private Map<String, Aggregation> subAggregations = new HashMap<>();

  public ElasticTopHitsAggregations() {
    this(List.of());
  }

  public ElasticTopHitsAggregations(List<String> defaultSourceExcludes) {
    this.defaultSourceExcludes =
        defaultSourceExcludes == null ? List.of() : List.copyOf(defaultSourceExcludes);
  }

  @Override
  public void createAggregation(SearchAggregationNode node) {
    Map<String, String> params = node.getValue();
    this.aggregationName = node.getName();

    int size = Integer.parseInt(params.get("size"));
    String sortField =
        SearchSourceBuilderFactory.resolveFieldForSortOrAggregation(params.get("sort_field"));
    String sortOrderParam = params.get("sort_order");
    SortOrder sortOrder = sortOrderParam.equalsIgnoreCase("desc") ? SortOrder.Desc : SortOrder.Asc;
    String sourceFields = params.get("source_fields");
    List<String> sourceExcludes =
        mergeExcludes(
            params.get(PrivateSearchFields.TOP_HITS_SOURCE_EXCLUDES_PARAM), defaultSourceExcludes);

    this.aggregation =
        Aggregation.of(
            a ->
                a.topHits(
                    TopHitsAggregation.of(
                        th ->
                            addSourceFilter(
                                th.size(size)
                                    .sort(s -> s.field(f -> f.field(sortField).order(sortOrder))),
                                sourceFields,
                                sourceExcludes))));
  }

  private static TopHitsAggregation.Builder addSourceFilter(
      TopHitsAggregation.Builder builder, String sourceFields, List<String> sourceExcludes) {
    List<String> includes = splitCsv(sourceFields);
    if (!includes.isEmpty() || !sourceExcludes.isEmpty()) {
      builder.source(
          source ->
              source.filter(
                  filter -> {
                    if (!includes.isEmpty()) {
                      filter.includes(includes);
                    }
                    if (!sourceExcludes.isEmpty()) {
                      filter.excludes(sourceExcludes);
                    }
                    return filter;
                  }));
    }
    return builder;
  }

  private static List<String> mergeExcludes(String paramExcludes, List<String> defaults) {
    Set<String> merged = new LinkedHashSet<>(splitCsv(paramExcludes));
    merged.addAll(defaults);
    return new ArrayList<>(merged);
  }

  private static List<String> splitCsv(String csv) {
    List<String> values = new ArrayList<>();
    if (csv != null && !csv.isBlank()) {
      Arrays.stream(csv.split(","))
          .map(String::trim)
          .filter(value -> !value.isEmpty())
          .forEach(values::add);
    }
    return values;
  }

  @Override
  public void setSubAggregations(Map<String, Aggregation> subAggregations) {
    this.subAggregations = subAggregations;
  }
}
