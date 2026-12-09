package org.openmetadata.service.search.elasticsearch.aggregations;

import es.co.elastic.clients.elasticsearch._types.SortOrder;
import es.co.elastic.clients.elasticsearch._types.aggregations.Aggregation;
import es.co.elastic.clients.elasticsearch._types.aggregations.TopHitsAggregation;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchSourceBuilderFactory;
import org.openmetadata.service.search.security.FieldVisibility;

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
    SortOrder sortOrder =
        "desc".equalsIgnoreCase(params.get("sort_order")) ? SortOrder.Desc : SortOrder.Asc;
    List<String> includes = FieldVisibility.splitCsv(params.get("source_fields"));
    List<String> excludes =
        FieldVisibility.mergeExcludes(
            params.get(FieldVisibility.TOP_HITS_SOURCE_EXCLUDES_PARAM), defaultSourceExcludes);
    this.aggregation =
        Aggregation.of(
            a ->
                a.topHits(
                    TopHitsAggregation.of(
                        th ->
                            addSourceFilter(
                                th.size(size)
                                    .sort(s -> s.field(f -> f.field(sortField).order(sortOrder))),
                                includes,
                                excludes))));
  }

  private static TopHitsAggregation.Builder addSourceFilter(
      TopHitsAggregation.Builder builder, List<String> includes, List<String> excludes) {
    if (!includes.isEmpty() || !excludes.isEmpty()) {
      builder.source(
          source ->
              source.filter(
                  filter -> {
                    if (!includes.isEmpty()) {
                      filter.includes(includes);
                    }
                    if (!excludes.isEmpty()) {
                      filter.excludes(excludes);
                    }
                    return filter;
                  }));
    }
    return builder;
  }
}
