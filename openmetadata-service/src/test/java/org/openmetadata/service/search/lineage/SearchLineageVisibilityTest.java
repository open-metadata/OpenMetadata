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

package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LayerPaging;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Which lineage nodes an entity-count page and the lineage counts are taken over, for a caller who
 * may not view every node: in each direction, the nodes the root reaches through nodes the caller
 * can view. A caller who may view every node, and an admin, are counted over everything.
 */
class SearchLineageVisibilityTest {
  private static final String ROOT = "svc.db.schema.root";
  private static final String VISIBLE = "svc.db.schema.visible";
  private static final String HIDDEN = "svc.db.schema.hidden";
  private static final String BEHIND_HIDDEN = "svc.db.schema.behind_hidden";
  private static final SecurityContext SECURITY = mock(SecurityContext.class);
  private static final SubjectContext ADMIN =
      new SubjectContext(
          new User().withId(UUID.randomUUID()).withName("a").withIsAdmin(true), null);
  private static final SubjectContext CALLER =
      new SubjectContext(
          new User().withId(UUID.randomUUID()).withName("u").withEmail("u@x.org"), null);

  private SearchRepository previous;
  private SearchRepository search;

  @BeforeEach
  void walkTheFixture() throws Exception {
    previous = Entity.getSearchRepository();
    search = mock(SearchRepository.class);
    when(search.searchLineage(any(SearchLineageRequest.class), any()))
        .thenAnswer(
            call -> lineage(call.getArgument(0, SearchLineageRequest.class).getDirection()));
    Entity.setSearchRepository(search);
  }

  @AfterEach
  void restore() {
    Entity.setSearchRepository(previous);
  }

  @Test
  void anAdminIsCountedOverEverythingWithoutAWalk() throws Exception {
    LineageVisibility visibility =
        filterHiding(HIDDEN).visibilityOf(SECURITY, ADMIN, page(LineageDirection.UPSTREAM, 1));

    assertSame(LineageVisibility.EVERYTHING, visibility);
    verify(search, never()).searchLineage(any(SearchLineageRequest.class), any());
  }

  @Test
  void aHiddenNodeAndWhatLiesOnlyBehindItAreNotCounted() {
    LineageVisibility visibility =
        filterHiding(HIDDEN).visibilityOf(SECURITY, CALLER, page(LineageDirection.UPSTREAM, 1));

    assertFalse(visibility.isEverything());
    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.UPSTREAM));
    assertEquals(Set.of(ROOT, VISIBLE), visibility.reachableIn(LineageDirection.UPSTREAM));
    assertNull(visibility.countedIn(LineageDirection.DOWNSTREAM), "not walked, not counted");
  }

  @Test
  void aCallerWhoViewsEveryNodeIsCountedOverEverything() {
    LineageVisibility visibility =
        filterHiding().visibilityOf(SECURITY, CALLER, page(LineageDirection.UPSTREAM, 1));

    assertTrue(visibility.isEverything());
    assertNull(visibility.countedIn(LineageDirection.UPSTREAM));
    assertEquals(
        Set.of(ROOT, VISIBLE, HIDDEN, BEHIND_HIDDEN),
        visibility.reachableIn(LineageDirection.UPSTREAM));
  }

  @Test
  void pageCountsOfTheOtherDirectionAreDecidedOnTheirOwnWalk() throws Exception {
    LineageVisibility visibility =
        filterHiding(HIDDEN)
            .visibilityOf(
                SECURITY, CALLER, page(LineageDirection.UPSTREAM, 1).withDownstreamDepth(3));

    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.UPSTREAM));
    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.DOWNSTREAM));
    ArgumentCaptor<SearchLineageRequest> walks =
        ArgumentCaptor.forClass(SearchLineageRequest.class);
    verify(search, times(2)).searchLineage(walks.capture(), any());
    SearchLineageRequest downstream = walks.getAllValues().get(1);
    assertEquals(LineageDirection.DOWNSTREAM, downstream.getDirection());
    assertEquals(3, downstream.getDownstreamDepth());
    assertEquals(0, downstream.getUpstreamDepth());
  }

  @Test
  void aPageWithoutPaginationInfoWalksOnlyItsOwnDirection() throws Exception {
    filterHiding(HIDDEN)
        .visibilityOf(
            SECURITY,
            CALLER,
            page(LineageDirection.UPSTREAM, 1)
                .withDownstreamDepth(3)
                .withIncludePaginationInfo(false));

    verify(search, times(1)).searchLineage(any(SearchLineageRequest.class), any());
  }

  @Test
  void paginationInfoWalksEachDirectionWithinItsDepth() throws Exception {
    LineageVisibility visibility =
        filterHiding(HIDDEN)
            .visibilityOf(
                SECURITY,
                CALLER,
                ROOT,
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE),
                2,
                0,
                null,
                false,
                false,
                null,
                null);

    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.UPSTREAM));
    assertNull(visibility.reachableIn(LineageDirection.DOWNSTREAM), "depth 0 is not walked");
    verify(search, times(1)).searchLineage(any(SearchLineageRequest.class), any());
  }

  @Test
  void aPageIsCutOnTheWalkItsVisibilityMadeWithoutWalkingAgain() throws Exception {
    SearchLineagePermissionFilter filter = filterHiding(HIDDEN);
    EntityCountLineageRequest request = page(LineageDirection.UPSTREAM, 1);
    LineageVisibility visibility = filter.visibilityOf(SECURITY, CALLER, request);
    SearchLineageResult page = lineage(LineageDirection.UPSTREAM);

    filter.filterPage(SECURITY, CALLER, page, request, visibility);

    assertEquals(Set.of(ROOT, VISIBLE), page.getNodes().keySet());
    verify(search, times(1)).searchLineage(any(SearchLineageRequest.class), any());
  }

  @Test
  void countedSetsAreLeftOutForDirectionsThatHideNothing() {
    LineageVisibility visibility =
        LineageVisibility.EVERYTHING
            .with(LineageDirection.UPSTREAM, Set.of(ROOT, VISIBLE), true)
            .with(LineageDirection.DOWNSTREAM, Set.of(ROOT), false);

    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.UPSTREAM));
    assertNull(visibility.countedIn(LineageDirection.DOWNSTREAM));
    assertTrue(LineageVisibility.counts(null, HIDDEN));
    assertFalse(LineageVisibility.counts(Set.of(ROOT), HIDDEN));
    assertTrue(LineageVisibility.EVERYTHING.isEverything());
  }

  @Test
  void graphCountsUseVisibleNeighboursOutsideThePage() {
    SearchLineagePermissionFilter filter = filterHiding(HIDDEN);
    SearchLineageResult walk = lineage(LineageDirection.UPSTREAM);
    walk.setDownstreamEdges(lineage(LineageDirection.DOWNSTREAM).getDownstreamEdges());
    LineageVisibility visibility = filter.visibilityOfGraph(SECURITY, CALLER, walk, ROOT);
    NodeInformation root =
        new NodeInformation()
            .withEntity(document(ROOT))
            .withPaging(new LayerPaging().withEntityUpstreamCount(2).withEntityDownstreamCount(2));
    SearchLineageResult page =
        new SearchLineageResult().withNodes(new HashMap<>(Map.of(ROOT, root)));

    AbstractLineageGraphBuilder.countVisiblePaging(page, walk, visibility);
    filter.filterGraph(SECURITY, new LineageVisibility.Graph(page, visibility));

    assertEquals(Set.of(ROOT, VISIBLE), visibility.graphNodes());
    assertEquals(Set.of(ROOT), page.getNodes().keySet());
    assertEquals(1, root.getPaging().getEntityUpstreamCount());
    assertEquals(1, root.getPaging().getEntityDownstreamCount());
  }

  @Test
  void graphCountsAreLeftAsTheyAreWhenEverythingIsVisible() {
    SearchLineageResult walk = lineage(LineageDirection.UPSTREAM);
    NodeInformation root =
        new NodeInformation()
            .withEntity(document(ROOT))
            .withPaging(new LayerPaging().withEntityUpstreamCount(2).withEntityDownstreamCount(2));
    SearchLineageResult page =
        new SearchLineageResult().withNodes(new HashMap<>(Map.of(ROOT, root)));

    AbstractLineageGraphBuilder.countVisiblePaging(page, walk, LineageVisibility.EVERYTHING);

    assertEquals(2, root.getPaging().getEntityUpstreamCount());
    assertEquals(2, root.getPaging().getEntityDownstreamCount());
  }

  private static EntityCountLineageRequest page(LineageDirection direction, int depth) {
    return new EntityCountLineageRequest()
        .withFqn(ROOT)
        .withEntityType(Entity.TABLE)
        .withDirection(direction)
        .withNodeDepth(depth)
        .withMaxDepth(depth)
        .withIncludePaginationInfo(true);
  }

  /** Decides as a caller who may view every node but {@code hidden}. */
  private static SearchLineagePermissionFilter filterHiding(String... hidden) {
    Set<UUID> hiddenIds = new HashSet<>();
    for (String fqn : hidden) {
      hiddenIds.add(idOf(fqn));
    }
    Predicate<UUID> viewable = id -> !hiddenIds.contains(id);
    ViewPermissionFilter decisions = mock(ViewPermissionFilter.class);
    when(decisions.viewableIds(any(), anyList()))
        .thenAnswer(
            call -> {
              List<EntityReference> refs = call.getArgument(1);
              Set<UUID> ids = new HashSet<>();
              refs.stream().map(EntityReference::getId).filter(viewable).forEach(ids::add);
              return ids;
            });
    return new SearchLineagePermissionFilter(decisions);
  }

  /**
   * In {@code direction}: the root, one visible neighbour, one hidden neighbour, and one node
   * reached only through the hidden one.
   */
  private static SearchLineageResult lineage(LineageDirection direction) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    for (String fqn : List.of(ROOT, VISIBLE, HIDDEN, BEHIND_HIDDEN)) {
      nodes.put(fqn, new NodeInformation().withEntity(document(fqn)));
    }
    Map<String, EsLineageData> edges = new HashMap<>();
    boolean upstream = direction == LineageDirection.UPSTREAM;
    edges.put("1", edge(VISIBLE, ROOT, upstream));
    edges.put("2", edge(HIDDEN, ROOT, upstream));
    edges.put("3", edge(BEHIND_HIDDEN, HIDDEN, upstream));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(upstream ? edges : new HashMap<>())
        .withDownstreamEdges(upstream ? new HashMap<>() : edges);
  }

  /** An edge between {@code far} and {@code near}, drawn the way {@code upstream} runs. */
  private static EsLineageData edge(String far, String near, boolean upstream) {
    return new EsLineageData()
        .withFromEntity(new RelationshipRef().withFullyQualifiedName(upstream ? far : near))
        .withToEntity(new RelationshipRef().withFullyQualifiedName(upstream ? near : far));
  }

  private static Map<String, Object> document(String fqn) {
    return new HashMap<>(
        Map.of("fullyQualifiedName", fqn, "id", idOf(fqn).toString(), "entityType", Entity.TABLE));
  }

  private static UUID idOf(String fqn) {
    return UUID.nameUUIDFromBytes(fqn.getBytes());
  }
}
