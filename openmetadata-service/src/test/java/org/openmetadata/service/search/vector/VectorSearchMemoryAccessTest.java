package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.Collection;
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
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.ContextMemoryType;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemorySharedPrincipal;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class VectorSearchMemoryAccessTest {
  private static final String INDEX = "memory-index";
  private static final String SEARCH_PATH = "/" + INDEX + "/_search";
  private static final String PROBE = "{}";
  private static final SubjectContext READER =
      new SubjectContext(new User().withName("reader").withId(UUID.randomUUID()), null);

  @Test
  void admissionKeepsOtherHitsWhenAMemoryHasNoValidParent() {
    final var hits =
        JsonUtils.readTree(
            """
        [
          {"_source":{"entityType":"contextMemory","parentId":"unknown"}},
          {"_source":{"entityType":"table"}}
        ]
        """);
    assertEquals(
        List.of(hits.get(1)),
        new VectorMemoryAdmission()
            .retainAvailable(hits.valueStream().toList(), request(READER, Map.of()), Set.of()));
  }

  @Test
  void currentAnchorMustBeInTheCallersReadableScope() {
    final UUID currentAnchor = UUID.randomUUID();
    final ContextMemory memory =
        memory(MemoryVisibility.ENTITY)
            .withPrimaryEntity(new EntityReference().withId(currentAnchor));
    final var request = request(READER, Map.of());
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request, Set.of(UUID.randomUUID().toString())));
    assertTrue(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request, Set.of(currentAnchor.toString())));
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(memory, request(null, Map.of()), Set.of()));
  }

  @Test
  void ownerPendingStatusMustBeRequested() {
    final ContextMemory memory =
        memory(MemoryVisibility.PRIVATE)
            .withOwners(List.of(new EntityReference().withId(READER.user().getId())))
            .withEntityStatus(ContextMemoryStatus.DRAFT);
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(memory, request(READER, Map.of()), Set.of()));
    assertTrue(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request(READER, Map.of("entityStatus", List.of("Draft"))), Set.of()));
  }

  @Test
  void systemReadersAdmitApprovedOrgWideMemories() {
    final var request = request(null, Map.of());
    assertTrue(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory(MemoryVisibility.ENTITY), request, Set.of()));
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory(MemoryVisibility.PRIVATE), request, Set.of()));
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory(MemoryVisibility.PUBLIC).withEntityStatus(ContextMemoryStatus.ARCHIVED),
            request,
            Set.of()));
  }

  @Test
  void currentKindUsesVectorFilterValues() {
    final ContextMemory memory =
        memory(MemoryVisibility.ENTITY).withMemoryType(ContextMemoryType.NOTE);
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request(READER, Map.of("memoryType", List.of("Preference"))), Set.of()));
    assertTrue(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request(READER, Map.of("memoryType", List.of("__ANY__"))), Set.of()));
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request(READER, Map.of("memoryType", List.of("__NONE__"))), Set.of()));
  }

  @Test
  void sharingUsesTheEffectiveReaderDuringImpersonation() {
    final User bot = new User().withName("bot").withId(UUID.randomUUID()).withIsBot(true);
    final ContextMemory memory = memory(MemoryVisibility.SHARED);
    memory
        .getShareConfig()
        .withSharedWith(
            List.of(
                new MemorySharedPrincipal()
                    .withPrincipal(new EntityReference().withId(READER.user().getId()))));
    assertFalse(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request(new SubjectContext(bot, null), Map.of()), Set.of()));
    assertTrue(
        VectorSearchMemoryAccess.permitsCurrentMemory(
            memory, request(new SubjectContext(READER.user(), bot.getName()), Map.of()), Set.of()));
  }

  private static ContextMemory memory(MemoryVisibility visibility) {
    return new ContextMemory()
        .withEntityStatus(ContextMemoryStatus.APPROVED)
        .withShareConfig(new MemoryShareConfig().withVisibility(visibility));
  }

  private static VectorSearchParameters request(
      SubjectContext subject, Map<String, List<String>> filters) {
    return new VectorSearchParameters(
        "question", filters, 1, 0, 10, 0, null, subject, null, SearchAccessDecision.NOT_ENFORCED);
  }

  @ParameterizedTest
  @ValueSource(ints = {1000, 5000})
  void fileMemorySearchChecksOnlyTheFirstHundredRankedHits(int hitCount) {
    final VectorIndexService index = mock(VectorIndexService.class);
    final List<String> anchors =
        IntStream.range(0, hitCount).mapToObj(id -> new UUID(0, id).toString()).toList();
    final Set<String> allowed = Set.of(anchors.get(99), anchors.get(100));
    when(index.executeGenericRequest("POST", SEARCH_PATH, PROBE))
        .thenReturn(JsonUtils.pojoToJson(Map.of("hits", hits(anchors))));

    try (MockedStatic<ContextMemoryVisibility> access = fixtureFileAccess(allowed)) {
      assertEquals(
          Set.of(anchors.get(99)),
          VectorSearchMemoryAccess.readableFileMemoryAnchors(index, INDEX, READER, PROBE));
      access.verify(
          () ->
              ContextMemoryVisibility.readableListingAnchorIds(
                  "reader", Set.copyOf(anchors.subList(0, 100))));
      access.verifyNoMoreInteractions();
    }
    verify(index).executeGenericRequest("POST", SEARCH_PATH, PROBE);
    verifyNoMoreInteractions(index);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"timed_out\": true", "\"_shards\": {\"failed\": 1}"})
  void fileMemorySearchRejectsIncompleteRankedHits(String failure) {
    final VectorIndexService index = mock(VectorIndexService.class);
    final String anchor = new UUID(0, 1).toString();
    final String incompleteResponse =
        """
        {%s, "hits": %s}
        """
            .formatted(failure, JsonUtils.pojoToJson(hits(List.of(anchor))));
    when(index.executeGenericRequest("POST", SEARCH_PATH, PROBE)).thenReturn(incompleteResponse);

    try (MockedStatic<ContextMemoryVisibility> access = fixtureFileAccess(Set.of(anchor))) {
      assertThrows(
          IllegalStateException.class,
          () -> VectorSearchMemoryAccess.readableFileMemoryAnchors(index, INDEX, READER, PROBE));
      access.verifyNoInteractions();
    }
  }

  private static Map<String, Object> hits(List<String> anchors) {
    return Map.of(
        "hits", anchors.stream().map(id -> Map.of("_source", Map.of("anchorId", id))).toList());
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
