package org.openmetadata.service.search.opensearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.opensearch.aggregations.OpenTopHitsAggregations;
import org.openmetadata.service.search.security.FieldVisibility;

class OpenSearchSourceFilterTest {
  private static final String REFERENCE = "usedByAgents";

  @Test
  void laterExclusionsRemoveOnlyIdenticalIncludesAndRetainCallerExclusions() {
    final var builder =
        new OpenSearchRequestBuilder()
            .fetchSource(new String[] {"name", "usedBy*", REFERENCE}, new String[] {"description"});
    final var source = builder.mergeSourceExcludes(List.of(REFERENCE)).fetchSource().filter();
    assertEquals(List.of("name", "usedBy*"), source.includes());
    assertEquals(List.of("description", REFERENCE), source.excludes());
  }

  @Test
  void fullyExcludedProjectionKeepsAnEmptySourceEvenAfterAnotherMerge() {
    final var builder =
        new OpenSearchRequestBuilder()
            .fetchSource(new String[] {REFERENCE}, new String[] {REFERENCE});
    final var source = builder.mergeSourceExcludes(List.of("description")).fetchSource().filter();
    assertEquals(List.of(), source.includes());
    assertEquals(List.of("*", "description"), source.excludes());
  }

  @Test
  void noExplicitIncludesStillFetchesAllPermittedFields() {
    final var builder = new OpenSearchRequestBuilder().mergeSourceExcludes(List.of(REFERENCE));
    assertEquals(List.of(), builder.fetchSource().filter().includes());
    assertEquals(List.of(REFERENCE), builder.fetchSource().filter().excludes());
    assertFalse(
        builder.fetchSource(false).mergeSourceExcludes(List.of(REFERENCE)).fetchSource().fetch());
  }

  @Test
  void nestedTopHitsCombineRequestedAndMandatoryExclusions() {
    final var aggregation = new OpenTopHitsAggregations(List.of(REFERENCE));
    final var node =
        SearchAggregation.topHits(
            "sample", 1, "name", "asc", List.of(REFERENCE, "name", "usedBy*", "details.*"));
    node.getValue().put(FieldVisibility.TOP_HITS_SOURCE_EXCLUDES_PARAM, "details.*");
    aggregation.createAggregation(node);
    final var source = aggregation.getAggregation().topHits().source().filter();
    assertEquals(List.of("name", "usedBy*"), source.includes());
    assertEquals(List.of("details.*", REFERENCE), source.excludes());
  }

  @Test
  void unprojectedTopHitsKeepTheirDefaultSource() {
    final var aggregation = new OpenTopHitsAggregations();
    aggregation.createAggregation(SearchAggregation.topHits("sample", 1, "name", "asc"));
    assertNull(aggregation.getAggregation().topHits().source());
  }
}
