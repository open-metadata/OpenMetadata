package org.openmetadata.service.search.opensearch.aggregations;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchSourceBuilderFactory;
import org.openmetadata.service.search.opensearch.OpenSearchRequestBuilder;
import org.openmetadata.service.search.security.FieldVisibility;
import os.org.opensearch.client.opensearch._types.SortOrder;
import os.org.opensearch.client.opensearch._types.aggregations.Aggregation;
import os.org.opensearch.client.opensearch._types.aggregations.TopHitsAggregation;

@Setter
@Getter
public class OpenTopHitsAggregations implements OpenAggregations {
  static final String aggregationType = "top_hits";
  private final List<String> defaultSourceExcludes;
  private String aggregationName;
  private Aggregation aggregation;
  private Map<String, Aggregation> subAggregations = new HashMap<>();

  public OpenTopHitsAggregations() {
    this(List.of());
  }

  public OpenTopHitsAggregations(List<String> defaultSourceExcludes) {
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
    final var topHits =
        new TopHitsAggregation.Builder()
            .size(size)
            .sort(s -> s.field(f -> f.field(sortField).order(sortOrder)));
    if (!includes.isEmpty() || !excludes.isEmpty()) {
      topHits.source(OpenSearchRequestBuilder.sourceFilter(includes, excludes));
    }
    this.aggregation = Aggregation.of(a -> a.topHits(topHits.build()));
  }
}
