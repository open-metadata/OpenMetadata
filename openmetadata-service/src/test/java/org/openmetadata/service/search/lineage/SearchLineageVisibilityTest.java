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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Collections;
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

  /** Names the id of the asset of another type that shares {@link #VISIBLE}'s FQN. */
  private static final String SAME_FQN_OTHER_TYPE = "dashboard:" + VISIBLE;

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
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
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
    verify(search, never()).walkLineage(any(SearchLineageRequest.class), any(), anyInt());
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
    verify(search, times(2)).walkLineage(walks.capture(), any(), anyInt());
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

    verify(search, times(1)).walkLineage(any(SearchLineageRequest.class), any(), anyInt());
  }

  @Test
  void paginationInfoWalksEachDirectionWithinItsDepth() throws Exception {
    LineageVisibility visibility =
        filterHiding(HIDDEN)
            .visibilityOf(
                SECURITY,
                CALLER,
                new SearchLineageRequest()
                    .withFqn(ROOT)
                    .withEntityType(Entity.TABLE)
                    .withRootId(UUID.randomUUID())
                    .withUpstreamDepth(2)
                    .withDownstreamDepth(0)
                    .withIncludeDeleted(false)
                    .withIsConnectedVia(false));

    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.UPSTREAM));
    assertNull(visibility.reachableIn(LineageDirection.DOWNSTREAM), "depth 0 is not walked");
    verify(search, times(1)).walkLineage(any(SearchLineageRequest.class), any(), anyInt());
  }

  @Test
  void aPageIsCutOnTheWalkItsVisibilityMadeWithoutWalkingAgain() throws Exception {
    SearchLineagePermissionFilter filter = filterHiding(HIDDEN);
    EntityCountLineageRequest request = page(LineageDirection.UPSTREAM, 1);
    LineageVisibility visibility = filter.visibilityOf(SECURITY, CALLER, request);
    SearchLineageResult page = lineage(LineageDirection.UPSTREAM);

    filter.filterPage(SECURITY, CALLER, page, request, visibility);

    assertEquals(Set.of(ROOT, VISIBLE), page.getNodes().keySet());
    verify(search, times(1)).walkLineage(any(SearchLineageRequest.class), any(), anyInt());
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

  @Test
  void graphVisibilityKeepsEveryNearRootNodeWhenWalkExceedsCeiling() {
    SearchLineagePermissionFilter filter = filterHiding();
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> upstreamEdges = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    List<String> nearNodes = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      String near = "svc.db.schema.near_" + i;
      nearNodes.add(near);
      nodes.put(near, new NodeInformation().withEntity(document(near)).withNodeDepth(-1));
      upstreamEdges.put("near_" + i, edge(near, ROOT, true));
    }
    String anchor = nearNodes.getFirst();
    for (int i = 0; i < 1500; i++) {
      String far = "svc.db.schema.far_" + i;
      nodes.put(far, new NodeInformation().withEntity(document(far)).withNodeDepth(-2));
      upstreamEdges.put("far_" + i, edge(far, anchor, true));
    }
    SearchLineageResult walk =
        new SearchLineageResult()
            .withNodes(nodes)
            .withUpstreamEdges(upstreamEdges)
            .withDownstreamEdges(new HashMap<>());

    LineageVisibility visibility = filter.visibilityOfGraph(SECURITY, CALLER, walk, ROOT);

    assertTrue(
        visibility.graphNodes().containsAll(nearNodes),
        "Every near-root node must be decided before distant depth-2 nodes; missing: "
            + nearNodes.stream().filter(fqn -> !visibility.graphNodes().contains(fqn)).toList());
  }

  @Test
  void graphVisibilityAlwaysDecidesPageNodesEvenPastThousandWalkNodes() {
    SearchLineagePermissionFilter filter = filterHiding();
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> upstreamEdges = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    for (int i = 0; i < 1200; i++) {
      String offPage = "svc.db.schema.offpage_" + i;
      nodes.put(offPage, new NodeInformation().withEntity(document(offPage)).withNodeDepth(-1));
      upstreamEdges.put("off_" + i, edge(offPage, ROOT, true));
    }
    String pageMid = "svc.db.schema.page_mid";
    String pageLeaf = "svc.db.schema.page_leaf";
    nodes.put(pageMid, new NodeInformation().withEntity(document(pageMid)).withNodeDepth(-1));
    nodes.put(pageLeaf, new NodeInformation().withEntity(document(pageLeaf)).withNodeDepth(-2));
    upstreamEdges.put("mid", edge(pageMid, ROOT, true));
    upstreamEdges.put("leaf", edge(pageLeaf, pageMid, true));
    SearchLineageResult walk =
        new SearchLineageResult()
            .withNodes(nodes)
            .withUpstreamEdges(upstreamEdges)
            .withDownstreamEdges(new HashMap<>());

    LineageVisibility visibility =
        filter.visibilityOfGraph(SECURITY, CALLER, walk, ROOT, Set.of(ROOT, pageMid, pageLeaf));

    assertTrue(visibility.graphNodes().containsAll(Set.of(ROOT, pageMid, pageLeaf)));
    assertEquals(1001, visibility.graphNodes().size(), "Non-page ceiling stays 1,000 + root");
  }

  @Test
  void graphVisibilityDecidesWidePageOverThousandWithoutDroppingPageNodes() {
    SearchLineagePermissionFilter filter = filterHiding();
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> upstreamEdges = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    Set<String> pageNodes = new HashSet<>();
    pageNodes.add(ROOT);
    for (int i = 0; i < 1200; i++) {
      String pageNode = "svc.db.schema.page_" + i;
      pageNodes.add(pageNode);
      nodes.put(pageNode, new NodeInformation().withEntity(document(pageNode)).withNodeDepth(-1));
      upstreamEdges.put("p_" + i, edge(pageNode, ROOT, true));
    }
    for (int i = 0; i < 300; i++) {
      String offPage = "svc.db.schema.off_" + i;
      nodes.put(offPage, new NodeInformation().withEntity(document(offPage)).withNodeDepth(-1));
      upstreamEdges.put("o_" + i, edge(offPage, ROOT, true));
    }
    SearchLineageResult walk =
        new SearchLineageResult()
            .withNodes(nodes)
            .withUpstreamEdges(upstreamEdges)
            .withDownstreamEdges(new HashMap<>());

    LineageVisibility visibility =
        filter.visibilityOfGraph(SECURITY, CALLER, walk, ROOT, pageNodes);

    assertTrue(visibility.graphNodes().containsAll(pageNodes));
  }

  /**
   * root ← hub ← 1,500 nodes, and root ← pageNode ← 5 nodes; the page holds the root and pageNode.
   * By distance alone the hub's nodes come first and fill the ceiling; pageNode's neighbours are
   * decided before them, so its count covers all five.
   */
  @Test
  void graphCountsOfAPageNodeCoverItsNeighboursPastTheCeiling() {
    SearchLineagePermissionFilter filter = filterHiding();
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> upstreamEdges = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    String hub = "svc.db.schema.a_hub";
    nodes.put(hub, new NodeInformation().withEntity(document(hub)).withNodeDepth(-1));
    upstreamEdges.put("hub", edge(hub, ROOT, true));
    for (int i = 0; i < 1500; i++) {
      String offPage = "svc.db.schema.offpage_" + i;
      nodes.put(offPage, new NodeInformation().withEntity(document(offPage)).withNodeDepth(-2));
      upstreamEdges.put("off_" + i, edge(offPage, hub, true));
    }
    String pageNode = "svc.db.schema.page_node";
    NodeInformation onPage =
        new NodeInformation()
            .withEntity(document(pageNode))
            .withNodeDepth(-1)
            .withPaging(new LayerPaging().withEntityUpstreamCount(5));
    nodes.put(pageNode, onPage);
    upstreamEdges.put("page", edge(pageNode, ROOT, true));
    for (int i = 0; i < 5; i++) {
      String beyond = "svc.db.schema.beyond_" + i;
      nodes.put(beyond, new NodeInformation().withEntity(document(beyond)).withNodeDepth(-2));
      upstreamEdges.put("beyond_" + i, edge(beyond, pageNode, true));
    }
    SearchLineageResult walk =
        new SearchLineageResult()
            .withNodes(nodes)
            .withUpstreamEdges(upstreamEdges)
            .withDownstreamEdges(new HashMap<>());
    SearchLineageResult page =
        new SearchLineageResult()
            .withNodes(
                new HashMap<>(
                    Map.of(
                        ROOT,
                        new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0),
                        pageNode,
                        onPage)));

    LineageVisibility visibility =
        filter.visibilityOfGraph(SECURITY, CALLER, walk, ROOT, page.getNodes().keySet());
    AbstractLineageGraphBuilder.countVisiblePaging(page, walk, visibility);

    assertTrue(visibility.graphNodes().containsAll(Set.of(ROOT, hub, pageNode)));
    assertEquals(5, onPage.getPaging().getEntityUpstreamCount());
  }

  @Test
  void theCeilingAuthorizesAtMostAThousandNodesBeyondThePage() {
    ViewPermissionFilter decisions = mock(ViewPermissionFilter.class);
    when(decisions.viewableIds(any(), anyList())).thenReturn(Set.of());
    SearchLineagePermissionFilter filter = new SearchLineagePermissionFilter(decisions);
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> upstreamEdges = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    for (int i = 0; i < 1500; i++) {
      String node = "svc.db.schema.node_" + i;
      nodes.put(node, new NodeInformation().withEntity(document(node)).withNodeDepth(-1));
      upstreamEdges.put("n_" + i, edge(node, ROOT, true));
    }
    SearchLineageResult walk =
        new SearchLineageResult()
            .withNodes(nodes)
            .withUpstreamEdges(upstreamEdges)
            .withDownstreamEdges(new HashMap<>());

    filter.visibilityOfGraph(SECURITY, CALLER, walk, ROOT, Set.of(ROOT));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<EntityReference>> checked = ArgumentCaptor.forClass(List.class);
    verify(decisions, times(1)).viewableIds(any(), checked.capture());
    assertEquals(1000, checked.getValue().size());
  }

  @Test
  void domainOnlyUserWithRootOutsideDomainsGetsEmptyGraphVisibility() {
    SearchLineagePermissionFilter filter = filterHiding();
    SubjectContext domainCaller =
        new SubjectContext(
            new User()
                .withId(UUID.randomUUID())
                .withName("domain_user")
                .withEmail("d@x.org")
                .withRoles(List.of(new EntityReference().withName("DomainOnlyAccessRole")))
                .withDomains(List.of(new EntityReference().withFullyQualifiedName("allowed"))),
            null);
    SearchLineageResult walk = lineage(LineageDirection.UPSTREAM);
    walk.getNodes()
        .get(ROOT)
        .getEntity()
        .put("domains", List.of(Map.of("fullyQualifiedName", "foreign")));
    SearchLineageResult page =
        new SearchLineageResult().withNodes(new HashMap<>(Map.of(ROOT, walk.getNodes().get(ROOT))));

    LineageVisibility visibility =
        filter.visibilityOfGraph(SECURITY, domainCaller, walk, ROOT, page.getNodes().keySet());
    filter.filterGraph(SECURITY, new LineageVisibility.Graph(page, visibility));

    assertTrue(visibility.graphNodes().isEmpty());
    assertTrue(page.getNodes().isEmpty());
  }

  /**
   * The root has 1,300 direct consumers and the caller may not view the last 300. The count
   * traversals read up to 10,000 nodes a hop, so a walk that read fewer, all viewable, must not be
   * taken as the caller seeing every node there.
   */
  @Test
  void aWalkCutByItsPerHopLimitDoesNotCountNodesItNeverDecided() throws Exception {
    List<String> consumers = consumers(1300);
    List<String> hidden = consumers.subList(1000, consumers.size());
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> walkReadingOneHop(call.getArgument(0), consumers));
    SearchLineagePermissionFilter filter = filterHiding(hidden.toArray(String[]::new));

    Set<String> pageCounts =
        filter
            .visibilityOf(SECURITY, CALLER, page(LineageDirection.DOWNSTREAM, 1))
            .countedIn(LineageDirection.DOWNSTREAM);
    Set<String> paginationInfoCounts =
        filter
            .visibilityOf(SECURITY, CALLER, countedDownstream(1))
            .countedIn(LineageDirection.DOWNSTREAM);

    assertNotNull(pageCounts, "an entity-count page must be counted over decided nodes only");
    assertTrue(Collections.disjoint(pageCounts, hidden));
    assertNotNull(paginationInfoCounts, "pagination info must be counted over decided nodes only");
    assertTrue(Collections.disjoint(paginationInfoCounts, hidden));
  }

  /**
   * A walk holding as many nodes past its root as it reads in one hop may have been cut there, so
   * it is not taken as the caller seeing every node, even when the ceiling authorizes them all.
   */
  @Test
  void aWalkAsLargeAsItsPerHopLimitIsCountedOverItsDecidedNodes() throws Exception {
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(
            call -> {
              SearchLineageRequest walk = call.getArgument(0);
              return walkReadingOneHop(walk, consumers(walk.getLayerSize()));
            });

    LineageVisibility visibility =
        SearchLineagePermissionFilter.forWholeLineage(viewingEverything())
            .visibilityOf(SECURITY, CALLER, page(LineageDirection.DOWNSTREAM, 1));

    assertNotNull(visibility.countedIn(LineageDirection.DOWNSTREAM));
    assertFalse(visibility.isEverything());
  }

  /**
   * The walks read as many nodes a hop as the counts, with only the fields deciding needs, and stop
   * once they hold more nodes than the ceiling decides.
   */
  @Test
  void visibilityWalksReadAsManyNodesAHopAsTheCountsWithSlimDocuments() throws Exception {
    List<SearchLineageRequest> walks = new ArrayList<>();
    List<Integer> limits = new ArrayList<>();
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(
            call -> {
              SearchLineageRequest walk = call.getArgument(0);
              walks.add(walk);
              limits.add(call.getArgument(2));
              return lineage(walk.getDirection());
            });
    Set<String> slimFields = new HashSet<>(AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS);
    slimFields.add("domains.fullyQualifiedName");

    filterHiding(HIDDEN).visibilityOf(SECURITY, CALLER, page(LineageDirection.DOWNSTREAM, 1));
    filterHiding(HIDDEN).visibilityOf(SECURITY, CALLER, countedDownstream(1));

    assertEquals(2, walks.size());
    for (SearchLineageRequest walk : walks) {
      assertEquals(0, walk.getLayerFrom());
      assertEquals(AbstractLineageGraphBuilder.MAX_SEARCH_HITS, walk.getLayerSize());
      assertEquals(slimFields, walk.getIncludeSourceFields());
    }
    assertEquals(
        List.of(
            SearchLineagePermissionFilter.MAX_WHOLE_LINEAGE_REFERENCES,
            SearchLineagePermissionFilter.MAX_WHOLE_LINEAGE_REFERENCES),
        limits);
  }

  /**
   * A walk stops on the most nodes the ceiling decides, and is taken as partial because it then
   * holds as many nodes as one hop reads: that holds while the ceiling is no lower than a hop.
   */
  @Test
  void theCeilingDecidesAtLeastAsManyNodesAsAWalkReadsInOneHop() {
    assertTrue(
        SearchLineagePermissionFilter.MAX_WHOLE_LINEAGE_REFERENCES
            >= AbstractLineageGraphBuilder.MAX_SEARCH_HITS);
  }

  /**
   * A filtered graph page draws cross links whose far end is a node on another page. When the walk
   * decided that node and the caller may view it, the link stays, as it does for an admin.
   */
  @Test
  void aGraphPageKeepsALinkToADecidedNodeOnAnotherPage() {
    SearchLineagePermissionFilter filter = filterHiding();
    LineageVisibility visibility =
        filter.visibilityOfGraph(
            SECURITY, CALLER, lineage(LineageDirection.UPSTREAM), ROOT, Set.of(ROOT));
    SearchLineageResult page = rootOnlyPage();
    page.setCrossEdges(new HashMap<>(Map.of("x", identifiedEdge(VISIBLE, ROOT, ROOT))));

    filter.filterGraph(SECURITY, new LineageVisibility.Graph(page, visibility));

    assertEquals(Set.of("x"), page.getCrossEdges().keySet());
  }

  /**
   * An entity-count page holds a slice of one depth; its nodes' links to the depth before end at
   * nodes on other pages. A decided node the caller may view keeps its link.
   */
  @Test
  void anEntityCountPageKeepsALinkToADecidedNodeOnAnotherPage() {
    SearchLineagePermissionFilter filter = filterHiding();
    EntityCountLineageRequest request = page(LineageDirection.UPSTREAM, 2);
    LineageVisibility visibility = filter.visibilityOf(SECURITY, CALLER, request);
    SearchLineageResult page =
        pageOfBehindHiddenLinkedTo(identifiedEdge(BEHIND_HIDDEN, HIDDEN, HIDDEN));

    filter.filterPage(SECURITY, CALLER, page, request, visibility);

    assertEquals(Set.of(ROOT, BEHIND_HIDDEN), page.getNodes().keySet());
    assertEquals(Set.of("link"), page.getUpstreamEdges().keySet());
  }

  /**
   * A link whose far end, on another page, is an asset other than the one decided under its FQN
   * (assets of different types can share one) is dropped: that asset was never decided.
   */
  @Test
  void anEntityCountPageDropsALinkToAnotherAssetUnderADecidedFqn() {
    SearchLineagePermissionFilter filter = filterHiding();
    EntityCountLineageRequest request = page(LineageDirection.UPSTREAM, 2);
    LineageVisibility visibility = filter.visibilityOf(SECURITY, CALLER, request);
    SearchLineageResult page =
        pageOfBehindHiddenLinkedTo(identifiedEdge(BEHIND_HIDDEN, HIDDEN, "dashboard:" + HIDDEN));

    filter.filterPage(SECURITY, CALLER, page, request, visibility);

    assertEquals(Set.of(ROOT, BEHIND_HIDDEN), page.getNodes().keySet());
    assertTrue(page.getUpstreamEdges().isEmpty());
  }

  /**
   * An entity-count request whose node depth lies past its max depth pages and counts to its node
   * depth, so its walk decides to that depth too: a node the caller may not view there is not
   * counted.
   */
  @Test
  void anEntityCountPageDeeperThanItsMaxDepthIsDecidedToItsNodeDepth() throws Exception {
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> downstreamChainTo(call.getArgument(0, SearchLineageRequest.class)));
    EntityCountLineageRequest request =
        page(LineageDirection.DOWNSTREAM, 2).withMaxDepth(1).withUpstreamDepth(0);

    LineageVisibility visibility = filterHiding(HIDDEN).visibilityOf(SECURITY, CALLER, request);

    assertEquals(Set.of(ROOT, VISIBLE), visibility.countedIn(LineageDirection.DOWNSTREAM));
  }

  /**
   * Upstream counts of a pipeline or stored procedure also search, at every depth, for lineage
   * that runs through that depth's nodes as an edge's pipeline; the walk does so at the root only.
   * A pipeline the walk holds within its depth, past the root, can bring lineage the walk never
   * read into the counts, so the walk is counted over its decided nodes.
   */
  @Test
  void aConnectedViaWalkHoldingAPipelineWithinItsDepthIsCountedOverItsDecidedNodes()
      throws Exception {
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> upstreamWalkThroughPipeline());

    LineageVisibility visibility =
        filterHiding().visibilityOf(SECURITY, CALLER, pipelineCountedUpstream(2, true));

    assertEquals(Set.of(ROOT, PIPELINE_PARENT), visibility.countedIn(LineageDirection.UPSTREAM));
  }

  @Test
  void aWalkHoldingAPipelineOnlyAtItsDeepestDepthOrNotConnectedViaIsCountedAsItIs()
      throws Exception {
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> upstreamWalkThroughPipeline());
    SearchLineagePermissionFilter filter = filterHiding();

    assertTrue(
        filter.visibilityOf(SECURITY, CALLER, pipelineCountedUpstream(1, true)).isEverything());
    assertTrue(
        filter.visibilityOf(SECURITY, CALLER, pipelineCountedUpstream(2, false)).isEverything());
  }

  private static final String PIPELINE_PARENT = "svc.pipeline_parent";

  /** The root and, upstream of it at depth 1, a pipeline. */
  private static SearchLineageResult upstreamWalkThroughPipeline() {
    Map<String, Object> pipeline = document(PIPELINE_PARENT);
    pipeline.put("entityType", Entity.PIPELINE);
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    nodes.put(PIPELINE_PARENT, new NodeInformation().withEntity(pipeline).withNodeDepth(-1));
    Map<String, EsLineageData> edges = new HashMap<>();
    edges.put("1", edge(PIPELINE_PARENT, ROOT, true));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(edges)
        .withDownstreamEdges(new HashMap<>());
  }

  /** What {@code getPaginationInfo} counts upstream of a pipeline root, to {@code depth}. */
  private static SearchLineageRequest pipelineCountedUpstream(int depth, boolean connectedVia) {
    return countedUpstream(depth).withEntityType(Entity.PIPELINE).withIsConnectedVia(connectedVia);
  }

  /** ROOT → VISIBLE → HIDDEN downstream, as deep as {@code walk} reads. */
  private static SearchLineageResult downstreamChainTo(SearchLineageRequest walk) {
    List<String> chain = List.of(ROOT, VISIBLE, HIDDEN);
    int depth = Math.min(walk.getDownstreamDepth(), chain.size() - 1);
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> edges = new HashMap<>();
    for (int i = 0; i <= depth; i++) {
      nodes.put(
          chain.get(i), new NodeInformation().withEntity(document(chain.get(i))).withNodeDepth(i));
      if (i > 0) {
        edges.put(chain.get(i), edge(chain.get(i), chain.get(i - 1), false));
      }
    }
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(edges);
  }

  /** A graph page holding only the root. */
  private static SearchLineageResult rootOnlyPage() {
    return new SearchLineageResult()
        .withNodes(new HashMap<>(Map.of(ROOT, new NodeInformation().withEntity(document(ROOT)))))
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(new HashMap<>());
  }

  /**
   * An upstream entity-count page at depth 2 holding the root and {@link #BEHIND_HIDDEN}, with
   * {@code link} to a node of depth 1 on another page.
   */
  private static SearchLineageResult pageOfBehindHiddenLinkedTo(EsLineageData link) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)));
    nodes.put(BEHIND_HIDDEN, new NodeInformation().withEntity(document(BEHIND_HIDDEN)));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(new HashMap<>(Map.of("link", link)))
        .withDownstreamEdges(new HashMap<>());
  }

  /**
   * An upstream edge from {@code from} to {@code to} whose ends carry their asset ids; {@code to}'s
   * is the id of the asset named {@code toAsset}.
   */
  private static EsLineageData identifiedEdge(String from, String to, String toAsset) {
    return linkBetween(from, from, to, toAsset);
  }

  /**
   * An edge whose ends are named by FQN and carry the ids of the assets {@code fromAsset} and
   * {@code toAsset}, which need not be the assets that FQN names on the page.
   */
  private static EsLineageData linkBetween(
      String from, String fromAsset, String to, String toAsset) {
    return new EsLineageData()
        .withFromEntity(new RelationshipRef().withFullyQualifiedName(from).withId(idOf(fromAsset)))
        .withToEntity(new RelationshipRef().withFullyQualifiedName(to).withId(idOf(toAsset)));
  }

  /**
   * A link from the asset that holds {@link #VISIBLE}'s FQN on the page, and one from another asset
   * (of another type) that shares it, both to the root. Only the first was decided.
   */
  private static Map<String, EsLineageData> linksFromAssetsSharingTheFqnOfAPageNode() {
    return new HashMap<>(
        Map.of(
            "held", linkBetween(VISIBLE, VISIBLE, ROOT, ROOT),
            "shared", linkBetween(VISIBLE, SAME_FQN_OTHER_TYPE, ROOT, ROOT)));
  }

  /** The root and {@link #VISIBLE}, as a page holds them, drawing {@code links} upstream. */
  private static SearchLineageResult pageOfRootAndVisibleDrawing(Map<String, EsLineageData> links) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)));
    nodes.put(VISIBLE, new NodeInformation().withEntity(document(VISIBLE)));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(links)
        .withDownstreamEdges(new HashMap<>());
  }

  /**
   * A link's end that names an asset other than the one the page holds under its FQN is dropped,
   * though the FQN is a node of the page: its id was never decided.
   */
  @Test
  void anEntityCountPageDropsALinkToAnotherAssetUnderAPageNodesFqn() {
    SearchLineagePermissionFilter filter = filterHiding();
    EntityCountLineageRequest request = page(LineageDirection.UPSTREAM, 1);
    LineageVisibility visibility = filter.visibilityOf(SECURITY, CALLER, request);
    SearchLineageResult page =
        pageOfRootAndVisibleDrawing(linksFromAssetsSharingTheFqnOfAPageNode());

    filter.filterPage(SECURITY, CALLER, page, request, visibility);

    assertEquals(Set.of(ROOT, VISIBLE), page.getNodes().keySet());
    assertEquals(Set.of("held"), page.getUpstreamEdges().keySet());
  }

  @Test
  void aGraphPageDropsALinkToAnotherAssetUnderAPageNodesFqn() {
    SearchLineagePermissionFilter filter = filterHiding();
    LineageVisibility visibility =
        filter.visibilityOfGraph(
            SECURITY, CALLER, lineage(LineageDirection.UPSTREAM), ROOT, Set.of(ROOT, VISIBLE));
    SearchLineageResult page =
        pageOfRootAndVisibleDrawing(linksFromAssetsSharingTheFqnOfAPageNode());

    filter.filterGraph(SECURITY, new LineageVisibility.Graph(page, visibility));

    assertEquals(Set.of("held"), page.getUpstreamEdges().keySet());
  }

  /**
   * Two assets of different types can share an FQN, and lineage nodes are keyed by FQN, so a graph
   * page searched apart from its walk can hold the other asset under a key the walk decided.
   */
  @Test
  void aGraphPageDropsAnAssetThatSharesADecidedFqnButIsHiddenFromTheCaller() {
    SearchLineagePermissionFilter filter = filterHiding(HIDDEN, SAME_FQN_OTHER_TYPE);
    LineageVisibility visibility =
        filter.visibilityOfGraph(
            SECURITY, CALLER, lineage(LineageDirection.UPSTREAM), ROOT, Set.of(ROOT, VISIBLE));
    SearchLineageResult page = pageWithOtherAssetUnder(VISIBLE);

    filter.filterGraph(SECURITY, new LineageVisibility.Graph(page, visibility));

    assertEquals(Set.of(ROOT), page.getNodes().keySet());
  }

  @Test
  void aGraphPageKeepsAnAssetThatSharesADecidedFqnWhenTheCallerMayViewIt() {
    SearchLineagePermissionFilter filter = filterHiding(HIDDEN);
    LineageVisibility visibility =
        filter.visibilityOfGraph(
            SECURITY, CALLER, lineage(LineageDirection.UPSTREAM), ROOT, Set.of(ROOT, VISIBLE));
    SearchLineageResult page = pageWithOtherAssetUnder(VISIBLE);

    filter.filterGraph(SECURITY, new LineageVisibility.Graph(page, visibility));

    assertEquals(Set.of(ROOT, VISIBLE), page.getNodes().keySet());
  }

  @Test
  void anEntityCountPageDropsAnAssetThatSharesADecidedFqnButIsHiddenFromTheCaller() {
    SearchLineagePermissionFilter filter = filterHiding(HIDDEN, SAME_FQN_OTHER_TYPE);
    EntityCountLineageRequest request = page(LineageDirection.UPSTREAM, 1);
    LineageVisibility visibility = filter.visibilityOf(SECURITY, CALLER, request);
    SearchLineageResult page = pageWithOtherAssetUnder(VISIBLE);

    filter.filterPage(SECURITY, CALLER, page, request, visibility);

    assertEquals(Set.of(ROOT), page.getNodes().keySet());
  }

  /** The root, and under {@code key} an asset of another type that shares that FQN. */
  private static SearchLineageResult pageWithOtherAssetUnder(String key) {
    Map<String, Object> other = document(key);
    other.put("id", idOf(SAME_FQN_OTHER_TYPE).toString());
    other.put("entityType", Entity.DASHBOARD);
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)));
    nodes.put(key, new NodeInformation().withEntity(other));
    Map<String, EsLineageData> edges = new HashMap<>();
    edges.put("1", edge(key, ROOT, true));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(edges)
        .withDownstreamEdges(new HashMap<>());
  }

  /**
   * A filtered lineage (the CSV export's) is cut from a walk as an entity-count page is, so it holds
   * a node only when its asset is the one decided under its FQN, or another the caller can view.
   */
  @Test
  void aFilteredLineageDropsAnAssetThatSharesADecidedFqnButIsHiddenFromTheCaller()
      throws Exception {
    when(search.lineageWalkedForPage(any(), any()))
        .thenAnswer(call -> lineage(LineageDirection.UPSTREAM));
    SearchLineageResult page = pageWithOtherAssetUnder(VISIBLE);

    filterHiding(SAME_FQN_OTHER_TYPE)
        .filterLineagePage(SECURITY, CALLER, page, filteredLineageRequest(false));

    assertEquals(Set.of(ROOT), page.getNodes().keySet());
  }

  @Test
  void aFilteredLineageDropsALinkToAnotherAssetUnderADecidedFqn() throws Exception {
    when(search.lineageWalkedForPage(any(), any()))
        .thenAnswer(call -> lineage(LineageDirection.UPSTREAM));
    SearchLineageResult page =
        pageOfRootAndVisibleDrawing(linksFromAssetsSharingTheFqnOfAPageNode());

    filterHiding().filterLineagePage(SECURITY, CALLER, page, filteredLineageRequest(false));

    assertEquals(Set.of(ROOT, VISIBLE), page.getNodes().keySet());
    assertEquals(Set.of("held"), page.getUpstreamEdges().keySet());
  }

  @Test
  void aFilteredGraphPageDecidedOnItselfDropsALinkToAnotherAssetUnderAPageNodesFqn() {
    SearchLineageResult page =
        pageOfRootAndVisibleDrawing(linksFromAssetsSharingTheFqnOfAPageNode());

    filterHiding().filterLineagePage(SECURITY, CALLER, page, filteredLineageRequest(true));

    assertEquals(Set.of("held"), page.getUpstreamEdges().keySet());
  }

  private static SearchLineageRequest filteredLineageRequest(boolean graphPage) {
    return new SearchLineageRequest().withFqn(ROOT).withGraphPage(graphPage);
  }

  /**
   * The root's upstream entries name a parent the walk could not fetch: soft-deleted, or left out by
   * the request's structural filter. Upstream counts count entries, so the walk must not be taken as
   * the caller seeing every node, or that parent would be counted unchecked.
   */
  @Test
  void anUpstreamWalkMissingASoftDeletedParentIsCountedOverItsDecidedNodes() throws Exception {
    assertUnfetchedParentIsNotCounted("svc.db.schema.soft_deleted_parent");
  }

  @Test
  void anUpstreamWalkMissingAParentItsStructuralFilterLeavesOutIsCountedOverItsDecidedNodes()
      throws Exception {
    assertUnfetchedParentIsNotCounted("svc.db.schema.view_left_out_by_the_filter");
  }

  /** A parent of the walk's deepest nodes lies past the requested depth: nothing is missing. */
  @Test
  void parentsPastTheRequestedDepthDoNotMakeAWalkPartial() throws Exception {
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> upstreamWalkNaming("svc.db.schema.beyond", VISIBLE));

    LineageVisibility visibility =
        filterHiding().visibilityOf(SECURITY, CALLER, page(LineageDirection.UPSTREAM, 1));

    assertTrue(visibility.isEverything());
  }

  private void assertUnfetchedParentIsNotCounted(String unfetched) throws Exception {
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> upstreamWalkNaming(unfetched, ROOT));
    SearchLineagePermissionFilter filter = filterHiding();

    Set<String> pageCounts =
        filter
            .visibilityOf(SECURITY, CALLER, page(LineageDirection.UPSTREAM, 1))
            .countedIn(LineageDirection.UPSTREAM);
    Set<String> paginationInfoCounts =
        filter
            .visibilityOf(SECURITY, CALLER, countedUpstream(1))
            .countedIn(LineageDirection.UPSTREAM);

    assertEquals(Set.of(ROOT, VISIBLE), pageCounts);
    assertEquals(Set.of(ROOT, VISIBLE), paginationInfoCounts);
  }

  /**
   * An upstream walk of depth 1 as the search returns it: the root and {@link #VISIBLE}, its
   * parent, are nodes, and {@code child}'s upstream entries also name {@code unfetched}, which the
   * walk holds no node for.
   */
  private static SearchLineageResult upstreamWalkNaming(String unfetched, String child) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    nodes.put(VISIBLE, new NodeInformation().withEntity(document(VISIBLE)).withNodeDepth(-1));
    Map<String, EsLineageData> edges = new HashMap<>();
    edges.put("1", edge(VISIBLE, ROOT, true));
    edges.put("2", edge(unfetched, child, true));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(edges)
        .withDownstreamEdges(new HashMap<>());
  }

  /** What {@code getPaginationInfo} counts upstream of the root, to {@code depth}. */
  private static SearchLineageRequest countedUpstream(int depth) {
    return countedDownstream(0).withUpstreamDepth(depth);
  }

  /** {@code count} direct consumers of the root, in FQN order. */
  private static List<String> consumers(int count) {
    List<String> consumers = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      consumers.add(String.format("svc.db.schema.consumer_%05d", i));
    }
    return consumers;
  }

  /**
   * A downstream walk of depth 1 as the search reads it: the root and the consumers its one hop
   * returns, at most the walk's layer size of them.
   */
  private static SearchLineageResult walkReadingOneHop(
      SearchLineageRequest walk, List<String> consumers) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> edges = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)).withNodeDepth(0));
    int from = Math.min(walk.getLayerFrom(), consumers.size());
    int to = Math.min(from + walk.getLayerSize(), consumers.size());
    for (String consumer : consumers.subList(from, to)) {
      nodes.put(consumer, new NodeInformation().withEntity(document(consumer)).withNodeDepth(1));
      edges.put(consumer, edge(consumer, ROOT, false));
    }
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(edges);
  }

  /** What {@code getPaginationInfo} counts downstream of the root, to {@code depth}. */
  private static SearchLineageRequest countedDownstream(int depth) {
    return new SearchLineageRequest()
        .withFqn(ROOT)
        .withEntityType(Entity.TABLE)
        .withRootId(UUID.randomUUID())
        .withUpstreamDepth(0)
        .withDownstreamDepth(depth)
        .withIncludeDeleted(false)
        .withIsConnectedVia(false);
  }

  private static ViewPermissionFilter viewingEverything() {
    ViewPermissionFilter decisions = mock(ViewPermissionFilter.class);
    when(decisions.viewableIds(any(), anyList()))
        .thenAnswer(
            call -> {
              List<EntityReference> refs = call.getArgument(1);
              Set<UUID> ids = new HashSet<>();
              refs.forEach(ref -> ids.add(ref.getId()));
              return ids;
            });
    return decisions;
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
