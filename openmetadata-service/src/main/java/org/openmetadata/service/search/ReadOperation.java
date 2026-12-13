/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search;

import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Objects;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;

/**
 * Closed set of search read operations executed through {@link SearchGateway} and {@link
 * SearchEngine}. Each record carries its target index, whether exact row evaluation is required
 * (for counts and aggregations), and any context-memory scoping parameters.
 */
public sealed interface ReadOperation<R> {

  String index();

  default boolean needsExactRows() {
    return false;
  }

  default List<ContextMemoryStatus> memoryStatuses() {
    return ContextMemorySearchVisibility.SEARCHABLE_STATUSES;
  }

  default List<String> pinnedMemoryAnchors() {
    return List.of();
  }

  /** The fields whose values this read returns outside {@code _source}. */
  default ValueReads valueReads() {
    return ValueReads.NONE;
  }

  /** Offset/size page specification. */
  record Page(int from, int size) {}

  /** Deep-pagination cursor specification. */
  record Cursor(int size, Object[] searchAfter) {}

  /** Optional field/terms lookup filters and projection settings. */
  record FieldOptions(
      Boolean deleted,
      List<String> sourceIncludes,
      String requiredExistsField,
      boolean trackTotalHits) {
    public FieldOptions {
      sourceIncludes = sourceIncludes == null ? List.of() : List.copyOf(sourceIncludes);
    }

    public static FieldOptions simple(Boolean deleted) {
      return new FieldOptions(deleted, List.of(), null, false);
    }
  }

  /** Offset pagination query parameters. */
  record OffsetSpec(
      int limit, int offset, SearchSortFilter sort, List<ContextMemoryStatus> memoryStatuses) {
    public OffsetSpec {
      memoryStatuses =
          memoryStatuses == null
              ? ContextMemorySearchVisibility.SEARCHABLE_STATUSES
              : List.copyOf(memoryStatuses);
    }
  }

  /** Deep pagination sort and cursor parameters. */
  record DeepSpec(SearchSortFilter sort, Cursor cursor) {}

  record Search(SearchRequest request, SearchAccessDecision searchAccessDecision)
      implements ReadOperation<Response> {
    public Search(SearchRequest request) {
      this(request, null);
    }

    @Override
    public ValueReads valueReads() {
      return ValueReads.ofFields(request.getSortFieldParam());
    }

    public Search {
      Objects.requireNonNull(request, "request");
    }

    @Override
    public String index() {
      return request.getIndex();
    }

    @Override
    public List<String> pinnedMemoryAnchors() {
      return ContextMemoryAnchorPins.of(request);
    }
  }

  record SearchForExport(SearchRequest request) implements ReadOperation<SearchResultListMapper> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofFields(request.getSortFieldParam());
    }

    public SearchForExport {
      Objects.requireNonNull(request, "request");
    }

    @Override
    public String index() {
      return request.getIndex();
    }

    @Override
    public List<String> pinnedMemoryAnchors() {
      return ContextMemoryAnchorPins.of(request);
    }
  }

  record PreviewSearch(SearchRequest request, SearchSettings searchSettings)
      implements ReadOperation<Response> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofFields(request.getSortFieldParam());
    }

    public PreviewSearch {
      Objects.requireNonNull(request, "request");
    }

    @Override
    public String index() {
      return request.getIndex();
    }

    @Override
    public List<String> pinnedMemoryAnchors() {
      return ContextMemoryAnchorPins.of(request);
    }
  }

  record SourceUrlLookup(String sourceUrl) implements ReadOperation<Response> {
    @Override
    public String index() {
      return SearchClient.GLOBAL_SEARCH_ALIAS;
    }
  }

  record FieldLookup(String field, String value, String index, Page page, FieldOptions options)
      implements ReadOperation<Response> {
    public FieldLookup {
      Objects.requireNonNull(page, "page");
      Objects.requireNonNull(options, "options");
    }
  }

  record TermsLookup(
      String field, List<String> values, String index, Page page, FieldOptions options)
      implements ReadOperation<Response> {
    public TermsLookup {
      values = values == null ? List.of() : List.copyOf(values);
      Objects.requireNonNull(page, "page");
      Objects.requireNonNull(options, "options");
    }
  }

  record OffsetPage(String index, String query, String queryString, String filter, OffsetSpec spec)
      implements ReadOperation<SearchResultListMapper> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofSort(spec.sort());
    }

    public OffsetPage {
      Objects.requireNonNull(spec, "spec");
    }

    @Override
    public List<ContextMemoryStatus> memoryStatuses() {
      return spec.memoryStatuses();
    }

    @Override
    public List<String> pinnedMemoryAnchors() {
      return ContextMemoryAnchorPins.ofQueryFilters(filter);
    }
  }

  record DeepPage(String index, String query, String filter, String[] fields, DeepSpec spec)
      implements ReadOperation<SearchResultListMapper> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofSort(spec.sort());
    }

    public DeepPage {
      Objects.requireNonNull(spec, "spec");
    }

    @Override
    public List<String> pinnedMemoryAnchors() {
      return ContextMemoryAnchorPins.ofQueryFilters(filter);
    }
  }

  record Aggregate(AggregationRequest request) implements ReadOperation<Response> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofFields(request.getFieldName());
    }

    public Aggregate {
      Objects.requireNonNull(request, "request");
    }

    @Override
    public String index() {
      return request.getIndex();
    }

    @Override
    public boolean needsExactRows() {
      return true;
    }
  }

  record RawAggregate(String query, String index, SearchAggregation aggregation, String filter)
      implements ReadOperation<JsonObject> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofAggregation(aggregation);
    }

    @Override
    public boolean needsExactRows() {
      return true;
    }
  }

  record GenericAggregate(String query, String index, SearchAggregation aggregation)
      implements ReadOperation<DataQualityReport> {
    @Override
    public ValueReads valueReads() {
      return ValueReads.ofAggregation(aggregation);
    }

    @Override
    public boolean needsExactRows() {
      return true;
    }
  }

  record CountByType(SearchRequest request, String index) implements ReadOperation<Response> {
    public CountByType {
      Objects.requireNonNull(request, "request");
    }

    @Override
    public boolean needsExactRows() {
      return true;
    }

    @Override
    public List<String> pinnedMemoryAnchors() {
      return ContextMemoryAnchorPins.of(request);
    }
  }

  record DataInsightChart(DataInsightChartQuery chartQuery)
      implements ReadOperation<DataInsightCustomChartResultList> {
    public DataInsightChart {
      Objects.requireNonNull(chartQuery, "chartQuery");
    }

    @Override
    public String index() {
      return chartQuery.index();
    }

    /**
     * A chart reports counts, so live and snapshot charts alike refuse a policy they cannot apply
     * exactly rather than undercount.
     */
    @Override
    public boolean needsExactRows() {
      return true;
    }
  }
}
