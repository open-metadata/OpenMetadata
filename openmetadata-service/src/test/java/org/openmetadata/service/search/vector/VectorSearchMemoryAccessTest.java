package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class VectorSearchMemoryAccessTest {
  private static final String INDEX = "memory-index";
  private static final String SEARCH_PATH = "/" + INDEX + "/_search";
  private static final SubjectContext READER =
      new SubjectContext(new User().withName("reader").withId(UUID.randomUUID()), null);

  @Test
  void fileMemorySearchUsesTheEngineCursorToFindReadableAnchorsOnTheNextPage() {
    final VectorIndexService index = mock(VectorIndexService.class);
    final List<String> firstPage =
        IntStream.rangeClosed(1, 100).mapToObj(id -> new UUID(0, id).toString()).toList();
    final String cursor = new UUID(0, 101).toString();
    final String nextAnchor = new UUID(0, 102).toString();
    final Set<String> readable = Set.of(firstPage.getFirst(), nextAnchor);

    when(index.executeGenericRequest(eq("POST"), eq(SEARCH_PATH), anyString()))
        .thenReturn(page(firstPage, cursor))
        .thenAnswer(
            request -> {
              assertEquals(
                  JsonUtils.valueToTree(Map.of("anchorId", cursor)),
                  JsonUtils.readTree(request.getArgument(2)).at("/aggs/anchors/composite/after"));
              return page(List.of(nextAnchor), null);
            })
        .thenThrow(new AssertionError("The search continued after the final anchor page"));

    try (MockedStatic<ContextMemoryVisibility> access = fixtureFileAccess(readable)) {
      assertEquals(
          readable, VectorSearchMemoryAccess.readableFileMemoryAnchors(index, INDEX, READER));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"timed_out\": true", "\"_shards\": {\"failed\": 1}"})
  void fileMemorySearchRejectsAnIncompletePageEvenAfterFindingAReadableAnchor(String failure) {
    final VectorIndexService index = mock(VectorIndexService.class);
    final String anchor = new UUID(0, 1).toString();
    final String incompletePage =
        """
        {%s, "aggregations": {"anchors": {"buckets": []}}}
        """
            .formatted(failure);
    when(index.executeGenericRequest(eq("POST"), eq(SEARCH_PATH), anyString()))
        .thenReturn(page(List.of(anchor), anchor), incompletePage);

    try (MockedStatic<ContextMemoryVisibility> access = fixtureFileAccess(Set.of(anchor))) {
      assertThrows(
          IllegalStateException.class,
          () -> VectorSearchMemoryAccess.readableFileMemoryAnchors(index, INDEX, READER));
    }
  }

  private static String page(List<String> anchors, String cursor) {
    final Map<String, Object> page = new HashMap<>();
    page.put("buckets", anchors.stream().map(id -> Map.of("key", Map.of("anchorId", id))).toList());
    if (cursor != null) {
      page.put("after_key", Map.of("anchorId", cursor));
    }
    return JsonUtils.pojoToJson(Map.of("aggregations", Map.of("anchors", page)));
  }

  private static MockedStatic<ContextMemoryVisibility> fixtureFileAccess(Set<String> readable) {
    final MockedStatic<ContextMemoryVisibility> access = mockStatic(ContextMemoryVisibility.class);
    access
        .when(() -> ContextMemoryVisibility.readableListingAnchorIds(eq("reader"), anyCollection()))
        .thenAnswer(
            request -> {
              final Collection<String> candidates = request.getArgument(1);
              return candidates.stream().filter(readable::contains).collect(Collectors.toSet());
            });
    return access;
  }
}
