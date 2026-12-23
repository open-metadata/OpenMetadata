package org.openmetadata.service.search.opensearch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.security.AuditReportSearchVisibility;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.security.FieldVisibility;
import os.org.opensearch.client.opensearch._types.FieldSort;
import os.org.opensearch.client.opensearch._types.FieldValue;
import os.org.opensearch.client.opensearch._types.NestedSortValue;
import os.org.opensearch.client.opensearch._types.SearchType;
import os.org.opensearch.client.opensearch._types.SortMode;
import os.org.opensearch.client.opensearch._types.SortOptions;
import os.org.opensearch.client.opensearch._types.SortOrder;
import os.org.opensearch.client.opensearch._types.aggregations.Aggregation;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;
import os.org.opensearch.client.opensearch.core.SearchRequest;
import os.org.opensearch.client.opensearch.core.search.Highlight;
import os.org.opensearch.client.opensearch.core.search.SourceConfig;

public class OpenSearchRequestBuilder {
  private Query query;
  private Query postFilterQuery;
  private final List<SortOptions> sortOptions = new ArrayList<>();
  private final Map<String, Aggregation> aggregations = new ConcurrentHashMap<>();
  private Highlight highlight;
  private SourceConfig sourceConfig;
  private Integer from;
  private Integer size;
  private Boolean trackTotalHits;
  private Integer trackTotalHitsUpTo;
  private String timeout;
  private Boolean explain;
  private List<FieldValue> searchAfter;
  private SearchType searchType;
  private String preference;
  private boolean contextMemoryVisibilityResolved;
  private boolean auditReportVisibilityResolved;

  private static final ContextMemorySearchVisibility MEMORY_VISIBILITY =
      new ContextMemorySearchVisibility(new OpenSearchQueryBuilderFactory());
  private static final AuditReportSearchVisibility REPORT_VISIBILITY =
      new AuditReportSearchVisibility(new OpenSearchQueryBuilderFactory());

  public OpenSearchRequestBuilder() {}

  public OpenSearchRequestBuilder query(Query query) {
    this.query = query;
    return this;
  }

  public Query query() {
    return this.query;
  }

  /** ANDs {@code filterQuery} into the current query as a non-scoring filter clause. */
  public OpenSearchRequestBuilder filter(Query filterQuery) {
    if (query == null) {
      query = filterQuery;
    } else {
      Query existingQuery = query;
      query =
          Query.of(
              qb ->
                  qb.bool(
                      b -> {
                        b.must(existingQuery);
                        b.filter(filterQuery);
                        return b;
                      }));
    }
    return this;
  }

  /**
   * Records that the caller evaluated ContextMemory visibility for this request's subject, so
   * {@link #build} leaves the query alone instead of applying its org-wide-only default.
   */
  public OpenSearchRequestBuilder contextMemoryVisibilityResolved() {
    this.contextMemoryVisibilityResolved = true;
    return this;
  }

  public OpenSearchRequestBuilder auditReportVisibilityResolved() {
    this.auditReportVisibilityResolved = true;
    return this;
  }

  public OpenSearchRequestBuilder postFilter(Query postFilterQuery) {
    this.postFilterQuery = postFilterQuery;
    return this;
  }

  public Query postFilter() {
    return this.postFilterQuery;
  }

  public OpenSearchRequestBuilder from(int from) {
    this.from = from;
    return this;
  }

  public Integer from() {
    return this.from;
  }

  public OpenSearchRequestBuilder size(int size) {
    this.size = size;
    return this;
  }

  public Integer size() {
    return this.size;
  }

  public OpenSearchRequestBuilder sort(SortOptions sortOptions) {
    this.sortOptions.add(sortOptions);
    return this;
  }

  public OpenSearchRequestBuilder sort(String field, SortOrder order) {
    this.sortOptions.add(
        SortOptions.of(s -> s.field(FieldSort.of(f -> f.field(field).order(order)))));
    return this;
  }

  public OpenSearchRequestBuilder sort(String field, SortOrder order, String unmappedType) {
    this.sortOptions.add(
        SortOptions.of(
            s ->
                s.field(
                    FieldSort.of(
                        f -> {
                          f.field(field).order(order);
                          if (unmappedType != null) {
                            f.unmappedType(
                                os.org.opensearch.client.opensearch._types.mapping.FieldType
                                    ._DESERIALIZER
                                    .parse(unmappedType));
                          }
                          return f;
                        }))));
    return this;
  }

  public OpenSearchRequestBuilder sortWithNested(
      String field, SortOrder order, String unmappedType, String nestedPath, SortMode sortMode) {
    this.sortOptions.add(
        SortOptions.of(
            s ->
                s.field(
                    FieldSort.of(
                        f -> {
                          f.field(field)
                              .order(order)
                              .nested(NestedSortValue.of(n -> n.path(nestedPath)))
                              .mode(sortMode);
                          if (unmappedType != null) {
                            f.unmappedType(
                                os.org.opensearch.client.opensearch._types.mapping.FieldType
                                    ._DESERIALIZER
                                    .parse(unmappedType));
                          }
                          return f;
                        }))));
    return this;
  }

  public List<SortOptions> sorts() {
    return this.sortOptions;
  }

  public OpenSearchRequestBuilder aggregation(String name, Aggregation aggregation) {
    this.aggregations.put(name, aggregation);
    return this;
  }

  public Map<String, Aggregation> aggregations() {
    return this.aggregations;
  }

  public OpenSearchRequestBuilder highlighter(Highlight highlight) {
    this.highlight = highlight;
    return this;
  }

  public Highlight highlighter() {
    return this.highlight;
  }

  public OpenSearchRequestBuilder fetchSource(boolean fetch) {
    this.sourceConfig = SourceConfig.of(s -> s.fetch(fetch));
    return this;
  }

  public OpenSearchRequestBuilder fetchSource(String[] includes, String[] excludes) {
    List<String> includeList = includes != null ? Arrays.asList(includes) : List.of();
    List<String> excludeList = excludes != null ? Arrays.asList(excludes) : List.of();
    this.sourceConfig = sourceFilter(includeList, excludeList);
    return this;
  }

  public OpenSearchRequestBuilder mergeSourceExcludes(Collection<String> requiredExcludes) {
    if (requiredExcludes != null && !requiredExcludes.isEmpty() && !isFetchDisabled()) {
      List<String> includes = currentSourceIncludes();
      List<String> excludes =
          FieldVisibility.mergeExcludes(currentSourceExcludes(), requiredExcludes);
      this.sourceConfig = sourceFilter(includes, excludes);
    }
    return this;
  }

  /** OpenSearch rejects identical include and exclude expressions, even in top hits. */
  public static SourceConfig sourceFilter(
      final List<String> includes, final List<String> excludes) {
    final List<String> visibleIncludes =
        includes.stream().filter(field -> !excludes.contains(field)).toList();
    // An empty include list means all fields. Preserve an empty source object for each matching
    // hit.
    final List<String> effectiveExcludes =
        !includes.isEmpty() && visibleIncludes.isEmpty() ? List.of("*") : excludes;
    return SourceConfig.of(
        s -> s.filter(f -> f.includes(visibleIncludes).excludes(effectiveExcludes)));
  }

  private boolean isFetchDisabled() {
    return sourceConfig != null
        && sourceConfig.isFetch()
        && Boolean.FALSE.equals(sourceConfig.fetch());
  }

  private List<String> currentSourceIncludes() {
    return hasSourceFilter() && sourceConfig.filter().includes() != null
        ? new ArrayList<>(sourceConfig.filter().includes())
        : List.of();
  }

  private List<String> currentSourceExcludes() {
    return hasSourceFilter() && sourceConfig.filter().excludes() != null
        ? sourceConfig.filter().excludes()
        : List.of();
  }

  private boolean hasSourceFilter() {
    return sourceConfig != null && sourceConfig.isFilter() && sourceConfig.filter() != null;
  }

  public SourceConfig fetchSource() {
    return this.sourceConfig;
  }

  public OpenSearchRequestBuilder trackTotalHits(boolean trackTotalHits) {
    this.trackTotalHits = trackTotalHits;
    return this;
  }

  public OpenSearchRequestBuilder trackTotalHitsUpTo(int trackTotalHitsUpTo) {
    this.trackTotalHitsUpTo = trackTotalHitsUpTo;
    return this;
  }

  public Boolean trackTotalHits() {
    return this.trackTotalHits;
  }

  public Integer trackTotalHitsUpTo() {
    return this.trackTotalHitsUpTo;
  }

  public OpenSearchRequestBuilder timeout(String timeout) {
    this.timeout = timeout;
    return this;
  }

  public String timeout() {
    return this.timeout;
  }

  public OpenSearchRequestBuilder explain(boolean explain) {
    this.explain = explain;
    return this;
  }

  public Boolean explain() {
    return this.explain;
  }

  public OpenSearchRequestBuilder searchAfter(List<FieldValue> searchAfter) {
    this.searchAfter = searchAfter;
    return this;
  }

  public List<FieldValue> searchAfter() {
    return this.searchAfter;
  }

  public OpenSearchRequestBuilder searchType(SearchType searchType) {
    this.searchType = searchType;
    return this;
  }

  public SearchType searchType() {
    return this.searchType;
  }

  public OpenSearchRequestBuilder preference(String preference) {
    this.preference = preference;
    return this;
  }

  public String preference() {
    return this.preference;
  }

  /**
   * Builds the request, defaulting to org-wide-only ContextMemory visibility unless the caller
   * resolved it for a concrete subject via {@link #contextMemoryVisibilityResolved()}. Memory
   * privacy is enforced per query rather than by keeping restricted memories out of the index, so a
   * search path that forgets to evaluate the subject must fail closed rather than leak.
   */
  public SearchRequest build(String... indices) {
    if (!auditReportVisibilityResolved) {
      filter(((OpenSearchQueryBuilder) REPORT_VISIBILITY.buildVisibilityFilter(null)).buildV2());
      auditReportVisibilityResolved = true;
    }
    if (!contextMemoryVisibilityResolved) {
      filter(((OpenSearchQueryBuilder) MEMORY_VISIBILITY.buildOrgWideOnlyFilter()).buildV2());
      contextMemoryVisibilityResolved = true;
    }
    return SearchRequest.of(
        s -> {
          s.index(Arrays.asList(indices));

          if (query != null) {
            s.query(query);
          }

          if (postFilterQuery != null) {
            s.postFilter(postFilterQuery);
          }

          if (!sortOptions.isEmpty()) {
            s.sort(sortOptions);
          }

          if (!aggregations.isEmpty()) {
            s.aggregations(aggregations);
          }

          if (highlight != null) {
            s.highlight(highlight);
          }

          if (sourceConfig != null) {
            s.source(sourceConfig);
          }

          if (from != null) {
            s.from(from);
          }

          if (size != null) {
            s.size(size);
          }

          if (trackTotalHits != null) {
            s.trackTotalHits(th -> th.enabled(trackTotalHits));
          } else if (trackTotalHitsUpTo != null) {
            s.trackTotalHits(th -> th.count(trackTotalHitsUpTo));
          }

          if (timeout != null) {
            s.timeout(timeout);
          }

          if (explain != null) {
            s.explain(explain);
          }

          if (searchAfter != null && !searchAfter.isEmpty()) {
            s.searchAfter(searchAfter);
          }

          if (searchType != null) {
            s.searchType(searchType);
          }

          if (preference != null && !preference.isEmpty()) {
            s.preference(preference);
          }

          return s;
        });
  }

  public SearchRequest build(List<String> indices) {
    return build(indices.toArray(new String[0]));
  }
}
