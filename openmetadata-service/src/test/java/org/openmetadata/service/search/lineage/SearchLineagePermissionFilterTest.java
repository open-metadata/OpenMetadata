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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;

class SearchLineagePermissionFilterTest {
  private static final String ROOT = "svc.db.schema.root";
  private static final String HIDDEN = "svc.db.schema.hidden";

  @Test
  void aCallersViewKeepsOnlyTheNodesAndEdgesItCanView() {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);

    SearchLineageResult view =
        new SearchLineagePermissionFilter(mock(Authorizer.class))
            .filter(mock(SecurityContext.class), restricted, graph(), ROOT);

    assertEquals(Set.of(ROOT), view.getNodes().keySet());
    assertEquals(0, view.getUpstreamEdges().size());
  }

  @Test
  void aKeptNodesUpstreamEntryKeepsAPipelineTheCallerCanView() {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    UUID rootId = UUID.randomUUID();
    UUID upstreamId = UUID.randomUUID();
    UUID viewablePipeline = UUID.randomUUID();
    UUID hiddenPipeline = UUID.randomUUID();
    ViewPermissionFilter decisions = mock(ViewPermissionFilter.class);
    when(decisions.viewableIds(any(), anyList()))
        .thenReturn(Set.of(rootId, upstreamId, viewablePipeline));
    Map<String, Object> root =
        new HashMap<>(
            Map.of("id", rootId.toString(), "entityType", "table", "fullyQualifiedName", ROOT));
    root.put(
        "upstreamLineage",
        new ArrayList<>(
            List.of(
                UpstreamLineageEntriesTest.entry(upstreamId, viewablePipeline),
                UpstreamLineageEntriesTest.entry(upstreamId, hiddenPipeline))));
    SearchLineageResult lineage =
        new SearchLineageResult()
            .withNodes(new HashMap<>(Map.of(ROOT, new NodeInformation().withEntity(root))))
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    new SearchLineagePermissionFilter(decisions)
        .filter(mock(SecurityContext.class), restricted, lineage, ROOT);

    List<?> entries = (List<?>) root.get("upstreamLineage");
    assertEquals(2, entries.size());
    assertTrue(((Map<?, ?>) entries.get(0)).containsKey("pipeline"));
    assertFalse(((Map<?, ?>) entries.get(1)).containsKey("pipeline"));
  }

  /**
   * The table repository is registered here, as {@code LineagePermissionFilterTest} does, rather
   * than borrowed from whatever ran first: {@code Entity}'s type map is static.
   */
  @BeforeAll
  static void registerRepository() {
    Entity.registerEntity(Table.class, Entity.TABLE, viewableTables());
  }

  @Test
  void aWholeLineageRequestChecksUpToTenThousandNodesAndAPageRequestUpToOneThousand() {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    Authorizer authorizer = mock(Authorizer.class);

    SearchLineageResult page =
        new SearchLineagePermissionFilter(authorizer)
            .filter(mock(SecurityContext.class), restricted, wideGraph(1500), ROOT);
    SearchLineageResult whole =
        SearchLineagePermissionFilter.forWholeLineage(authorizer)
            .filter(mock(SecurityContext.class), restricted, wideGraph(1500), ROOT);

    // The root is always kept; at most 1,000 of the 1,501 references are checked on a page.
    assertTrue(page.getNodes().size() <= 1001, "a page request checks at most 1,000 nodes");
    assertEquals(1501, whole.getNodes().size());
  }

  /** A lineage export covers the whole lineage within its depths, never one page of it. */
  @Test
  void aLineageExportChecksUpToTenThousandNodes() {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    when(restricted.user()).thenReturn(new User().withName("consumer").withEmail("c@x.org"));
    Authorizer previous = Entity.getAuthorizer();
    try {
      Entity.setAuthorizer(mock(Authorizer.class));
      SearchLineageResult exported =
          SearchLineagePermissionFilter.filterLineageFor(
              restricted, wideGraph(1500), new SearchLineageRequest().withFqn(ROOT));

      assertEquals(1501, exported.getNodes().size());
    } finally {
      Entity.setAuthorizer(previous);
    }
  }

  /**
   * An Impact Analysis export reads one whole depth, so the graph its page is checked against is
   * read and authorized up to 10,000 nodes; the paged Impact Analysis view keeps 1,000.
   */
  @Test
  void anImpactAnalysisExportChecksItsPageAgainstUpToTenThousandNodes() throws Exception {
    SearchLineageResult exported = filterEntityCountPage(true);
    SearchLineageResult viewed = filterEntityCountPage(false);

    assertEquals(1501, exported.getNodes().size());
    assertTrue(viewed.getNodes().size() <= 1001, "a page request checks at most 1,000 nodes");
  }

  @Test
  void theGraphAPageIsCheckedAgainstIsReadAsFarAsTheFilterChecks() {
    EntityCountLineageRequest page =
        new EntityCountLineageRequest()
            .withFqn(ROOT)
            .withDirection(LineageDirection.DOWNSTREAM)
            .withMaxDepth(2);

    assertEquals(
        AbstractLineageGraphBuilder.MAX_SEARCH_HITS,
        SearchLineagePermissionFilter.wholeGraphRequest(
                page, AbstractLineageGraphBuilder.MAX_SEARCH_HITS)
            .getLayerSize());
    assertEquals(
        2, SearchLineagePermissionFilter.wholeGraphRequest(page, 1000).getDownstreamDepth());
  }

  /**
   * A filtered page whose nodes the root reaches on the page itself is decided there: the whole
   * lineage is walked only when a node the caller can view is cut off from the root on the page, as
   * on a page of a node's children, which leaves the root out.
   */
  @Test
  void aFilteredPageWalksTheWholeLineageOnlyWhenANodeIsCutOffOnThePage() throws Exception {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    SearchRepository previous = Entity.getSearchRepository();
    SearchRepository search = mock(SearchRepository.class);
    when(search.lineageWalkedForPage(any(), any())).thenReturn(wideGraph(3));
    SearchLineageRequest rootPage = filteredPage(null);
    SearchLineageRequest parentPage = filteredPage("svc.db.schema.t0");
    SearchLineagePermissionFilter filter =
        SearchLineagePermissionFilter.forWholeLineage(mock(Authorizer.class));
    try {
      Entity.setSearchRepository(search);

      filter.filterLineagePage(mock(SecurityContext.class), restricted, wideGraph(3), rootPage);
      verify(search, never()).lineageWalkedForPage(any(), any());

      filter.filterLineagePage(
          mock(SecurityContext.class), restricted, childrenOf("svc.db.schema.t0"), parentPage);
      verify(search, times(1)).lineageWalkedForPage(any(), any());
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  /**
   * The whole filtered lineage draws every edge between its nodes, here X to V, which the walk from
   * the root never followed: X is reached only through H, which the caller cannot view. A graph
   * page and the whole filtered lineage keep the same nodes, the ones the walk keeps.
   */
  @Test
  void aFilteredLineageKeepsWhatTheWalkKeepsWhateverEdgesItDraws() throws Exception {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    SearchRepository previous = Entity.getSearchRepository();
    SearchRepository search = mock(SearchRepository.class);
    when(search.lineageWalkedForPage(any(), any()))
        .thenAnswer(invocation -> lineage(List.of("R->V", "R->H", "H->X")));
    SearchLineagePermissionFilter filter =
        SearchLineagePermissionFilter.forWholeLineage(mock(Authorizer.class));
    try {
      Entity.setSearchRepository(search);

      SearchLineageResult graphPage =
          filter.filterLineagePage(
              mock(SecurityContext.class),
              restricted,
              lineage(List.of("R->V", "R->H", "H->X")),
              filteredLineage("R", true));
      SearchLineageResult whole =
          filter.filterLineagePage(
              mock(SecurityContext.class),
              restricted,
              lineage(List.of("R->V", "R->H", "H->X", "X->V")),
              filteredLineage("R", false));

      assertEquals(Set.of("R", "V"), graphPage.getNodes().keySet());
      assertEquals(Set.of("R", "V"), whole.getNodes().keySet());
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  /**
   * A cross link names a node on another page, which only the walk can decide: the link from Y,
   * which the caller can view, is kept; the one from H, which it cannot, goes with its node's name.
   */
  @Test
  void aFilteredPageWithACrossLinkToAnotherPageIsDecidedOnTheWalk() throws Exception {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    SearchRepository previous = Entity.getSearchRepository();
    SearchRepository search = mock(SearchRepository.class);
    when(search.lineageWalkedForPage(any(), any()))
        .thenAnswer(invocation -> lineage(List.of("R->V", "R->Y", "R->H")));
    SearchLineageResult page = lineage(List.of("R->V"));
    page.setCrossEdges(lineage(List.of("Y->V", "H->V")).getDownstreamEdges());
    SearchLineagePermissionFilter filter =
        SearchLineagePermissionFilter.forWholeLineage(mock(Authorizer.class));
    try {
      Entity.setSearchRepository(search);

      SearchLineageResult shown =
          filter.filterLineagePage(
              mock(SecurityContext.class), restricted, page, filteredLineage("R", true));

      verify(search, times(1)).lineageWalkedForPage(any(), any());
      assertEquals(Set.of("R", "V"), shown.getNodes().keySet());
      assertEquals(Set.of("Y->V"), shown.getCrossEdges().keySet());
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  private static SearchLineageRequest filteredLineage(String rootFqn, boolean graphPage) {
    return filteredPage(null).withFqn(rootFqn).withGraphPage(graphPage);
  }

  /** Tables joined by {@code from->to} edges; H carries no id, so the caller cannot view it. */
  private static SearchLineageResult lineage(List<String> edgeNames) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    Map<String, EsLineageData> edges = new HashMap<>();
    for (String name : edgeNames) {
      String[] ends = name.split("->");
      for (String end : ends) {
        nodes.put(end, "H".equals(end) ? node(end) : tableNode(end));
      }
      edges.put(
          name,
          new EsLineageData()
              .withFromEntity(new RelationshipRef().withFullyQualifiedName(ends[0]))
              .withToEntity(new RelationshipRef().withFullyQualifiedName(ends[1])));
    }
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(edges);
  }

  private static SearchLineageRequest filteredPage(String parentFqn) {
    return new SearchLineageRequest()
        .withFqn(ROOT)
        .withGraphPage(true)
        .withPreservePaths(true)
        .withParentFqn(parentFqn)
        .withQueryFilter(
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"serviceType\":\"Mysql\"}}]}}}");
  }

  /** A page of {@code parentFqn}'s children: it holds the parent and a child, not the root. */
  private static SearchLineageResult childrenOf(String parentFqn) {
    String child = parentFqn + "_child";
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(parentFqn, tableNode(parentFqn));
    nodes.put(child, tableNode(child));
    Map<String, EsLineageData> edges = new HashMap<>();
    edges.put(
        parentFqn + "->" + child,
        new EsLineageData()
            .withFromEntity(new RelationshipRef().withFullyQualifiedName(parentFqn))
            .withToEntity(new RelationshipRef().withFullyQualifiedName(child)));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(edges);
  }

  // This registration is global and never torn down, so the stand-in answers the indexing policy
  // hooks the way the real repository does, as LineagePermissionFilterTest's does.
  private static TableRepository viewableTables() {
    TableRepository tables = mock(TableRepository.class);
    when(tables.isSearchIndexable(any())).thenReturn(true);
    when(tables.isVectorEmbeddable(any())).thenReturn(true);
    when(tables.getEntityType()).thenReturn(Entity.TABLE);
    when(tables.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(tables.get(isNull(), anyList(), any(Fields.class), any(Include.class)))
        .thenAnswer(
            invocation -> {
              List<UUID> ids = invocation.getArgument(1);
              return ids.stream()
                  .map(
                      id ->
                          new Table()
                              .withId(id)
                              .withName("t_" + id)
                              .withFullyQualifiedName("svc.db.sch.t_" + id))
                  .toList();
            });
    return tables;
  }

  /** The root with {@code count} downstream tables, each identifiable by id and type. */
  /**
   * A 1,501-node entity-count page filtered for a non-admin, as an export ({@code exported}) or as
   * the paged view, against a whole graph of the same nodes.
   */
  private static SearchLineageResult filterEntityCountPage(boolean exported) throws Exception {
    SubjectContext restricted = mock(SubjectContext.class);
    when(restricted.isAdmin()).thenReturn(false);
    when(restricted.user()).thenReturn(new User().withName("consumer").withEmail("c@x.org"));
    EntityCountLineageRequest request =
        new EntityCountLineageRequest()
            .withFqn(ROOT)
            .withDirection(LineageDirection.DOWNSTREAM)
            .withMaxDepth(1);
    SearchRepository previousSearch = Entity.getSearchRepository();
    Authorizer previousAuthorizer = Entity.getAuthorizer();
    SearchRepository search = mock(SearchRepository.class);
    when(search.searchLineage(any(), any())).thenAnswer(invocation -> wideGraph(1500));
    try {
      Entity.setSearchRepository(search);
      Entity.setAuthorizer(mock(Authorizer.class));
      return exported
          ? SearchLineagePermissionFilter.filterPageFor(restricted, wideGraph(1500), request)
          : new SearchLineagePermissionFilter(mock(Authorizer.class))
              .filterPage(mock(SecurityContext.class), restricted, wideGraph(1500), request);
    } finally {
      Entity.setSearchRepository(previousSearch);
      Entity.setAuthorizer(previousAuthorizer);
    }
  }

  private static SearchLineageResult wideGraph(int count) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, tableNode(ROOT));
    Map<String, EsLineageData> edges = new HashMap<>();
    for (int i = 0; i < count; i++) {
      String fqn = "svc.db.schema.t" + i;
      nodes.put(fqn, tableNode(fqn));
      edges.put(
          ROOT + "->" + fqn,
          new EsLineageData()
              .withFromEntity(new RelationshipRef().withFullyQualifiedName(ROOT))
              .withToEntity(new RelationshipRef().withFullyQualifiedName(fqn)));
    }
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(edges);
  }

  private static NodeInformation tableNode(String fqn) {
    return new NodeInformation()
        .withEntity(
            new HashMap<>(
                Map.of(
                    "fullyQualifiedName",
                    fqn,
                    "id",
                    UUID.nameUUIDFromBytes(fqn.getBytes()).toString(),
                    "entityType",
                    Entity.TABLE)));
  }

  // HIDDEN carries no id, so the filter cannot identify it and leaves it out without asking the
  // authorizer: the test decides visibility without stubbing a policy.
  private static SearchLineageResult graph() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, node(ROOT));
    nodes.put(HIDDEN, node(HIDDEN));
    Map<String, EsLineageData> edges = new HashMap<>();
    edges.put(
        HIDDEN + "->" + ROOT,
        new EsLineageData()
            .withFromEntity(new RelationshipRef().withFullyQualifiedName(HIDDEN))
            .withToEntity(new RelationshipRef().withFullyQualifiedName(ROOT)));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(edges)
        .withDownstreamEdges(new HashMap<>());
  }

  private static NodeInformation node(String fqn) {
    return new NodeInformation().withEntity(new HashMap<>(Map.of("fullyQualifiedName", fqn)));
  }
}
