package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.lineage.NodeInformation;

class FilteredLineagePageTest {

  private static final String ROOT = "svc.db.schema.root";

  @Test
  void matchBeyondTheFirstPageOfChildrenIsShown() {
    Walk walk = new Walk();
    List<String> children = names("child", 60);
    children.forEach(child -> walk.downstream(ROOT, child, 1));

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("child55"));

    assertEquals(Map.of(ROOT, 0, "child55", 1), page.select(ROOT, 0, 50).shown());
    assertEquals(1, page.downstreamCount(ROOT));
  }

  @Test
  void matchBehindANonMatchingNodeKeepsThePath() {
    Walk walk = new Walk().downstream(ROOT, "mid", 1).downstream("mid", "leaf", 2);
    walk.downstream(ROOT, "other", 1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("leaf"));

    assertEquals(Map.of(ROOT, 0, "mid", 1, "leaf", 2), page.select(ROOT, 0, 50).shown());
    assertEquals(1, page.downstreamCount(ROOT));
    assertEquals(1, page.downstreamCount("mid"));
  }

  @Test
  void nodeCountsIncludeOnlyVisibleChildrenKeptByTheGraphFilter() {
    Walk walk =
        new Walk()
            .downstream(ROOT, "visible", 1)
            .downstream(ROOT, "hidden", 1)
            .downstream(ROOT, "unmatched", 1)
            .upstream("hiddenUp", ROOT, -1);
    FilteredLineagePage page =
        FilteredLineagePage.of(walk.result, ROOT, Set.of("visible", "hidden", "hiddenUp"));
    Set<String> visible = Set.of(ROOT, "visible", "unmatched");

    assertEquals(1, page.downstreamCount(ROOT, visible));
    assertEquals(0, page.upstreamCount(ROOT, visible));
  }

  @Test
  void upstreamMatchKeepsTheNodesBetweenItAndTheRoot() {
    Walk walk = new Walk().upstream("near", ROOT, -1).upstream("far", "near", -2);
    walk.upstream("unrelated", ROOT, -1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("far"));

    assertEquals(Map.of(ROOT, 0, "near", -1, "far", -2), page.select(ROOT, 0, 50).shown());
    assertEquals(1, page.upstreamCount(ROOT));
    assertEquals(1, page.upstreamCount("near"));
  }

  @Test
  void rootChildrenArePagedInNameOrderAndCountedInFull() {
    Walk walk = new Walk();
    List<String> children = names("match", 60);
    children.forEach(child -> walk.downstream(ROOT, child, 1));

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.copyOf(children));

    assertEquals(children.subList(0, 50), shownChildren(page.select(ROOT, 0, 50).shown()));
    assertEquals(children.subList(50, 60), shownChildren(page.select(ROOT, 50, 50).shown()));
    assertEquals(60, page.downstreamCount(ROOT));
  }

  @Test
  void childrenArePagedByEntityNameNotByFqnLikeTheUnfilteredPage() {
    String zeta = "svc.db.a_schema.zeta";
    String alpha = "svc.db.b_schema.alpha";
    String mid = "svc.db.c_schema.Mid";
    Walk walk = new Walk();
    List.of(zeta, alpha, mid).forEach(child -> walk.downstream(ROOT, child, 1));

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of(zeta, alpha, mid));

    assertEquals(List.of(alpha, mid), shownChildren(page.select(ROOT, 0, 2).shown()));
    assertEquals(List.of(zeta), shownChildren(page.select(ROOT, 2, 2).shown()));
  }

  @Test
  void deeperLevelShowsAtMostSizeChildrenAndEachParentCountsAllOfIts() {
    Walk walk = new Walk().downstream(ROOT, "p1", 1).downstream(ROOT, "p2", 1);
    for (String child : List.of("x1", "x2", "x3")) {
      walk.downstream("p1", child, 2);
    }
    walk.downstream("p2", "y1", 2);

    FilteredLineagePage page =
        FilteredLineagePage.of(walk.result, ROOT, Set.of("x1", "x2", "x3", "y1"));

    assertEquals(List.of("p1", "p2", "x1", "x2"), shownChildren(page.select(ROOT, 0, 2).shown()));
    assertEquals(3, page.downstreamCount("p1"));
    assertEquals(1, page.downstreamCount("p2"));
  }

  @Test
  void nodeOnALongerRouteToAMatchIsShownAndItsEdgeIsACrossLink() {
    // b is a direct child of the root and also fed by a: a lies on a second route to the match.
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream(ROOT, "b", 1);
    walk.downstream("a", "b", 1).downstream(ROOT, "other", 1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("b"));
    FilteredLineagePage.Selection selection = page.select(ROOT, 0, 50);

    assertEquals(Map.of(ROOT, 0, "a", 1, "b", 1), selection.shown());
    assertEquals(2, page.downstreamCount(ROOT));
    assertEquals(0, page.downstreamCount("a"));
    assertFalse(selection.isLink("a", "b"));
    assertEquals(
        List.of(true, false, false),
        List.of(
            page.isCrossLink("a", "b"),
            page.isCrossLink(ROOT, "b"),
            page.isCrossLink(ROOT, "other")));
  }

  @Test
  void anEdgeTheWalkDidNotFollowIsNoCrossLink() {
    // a and b match on the walk's last level, and u upstream: a document may store an edge between
    // any two of them, but the walk followed none, so the unfiltered graph would not draw it.
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream(ROOT, "b", 1);
    walk.upstream("u", ROOT, -1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("a", "b", "u"));

    assertEquals(
        List.of(false, false), List.of(page.isCrossLink("a", "b"), page.isCrossLink("u", "a")));
  }

  @Test
  void upstreamNodeOnALongerRouteToAMatchIsShown() {
    Walk walk = new Walk().upstream("u1", ROOT, -1).upstream("u2", ROOT, -1);
    walk.upstream("u1", "u2", -1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("u1"));

    assertEquals(Map.of(ROOT, 0, "u1", -1, "u2", -1), page.select(ROOT, 0, 50).shown());
    assertEquals(2, page.upstreamCount(ROOT));
    assertTrue(page.isCrossLink("u1", "u2"));
  }

  @Test
  void edgeBackTowardTheRootKeepsNoNodeButIsACrossLinkBetweenKeptOnes() {
    // A cycle: c is a's child and feeds a back. No route from the root to a needs c.
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream("a", "c", 2);
    walk.downstream("c", "a", 1);

    FilteredLineagePage onlyA = FilteredLineagePage.of(walk.result, ROOT, Set.of("a"));
    FilteredLineagePage both = FilteredLineagePage.of(walk.result, ROOT, Set.of("a", "c"));

    assertEquals(Map.of(ROOT, 0, "a", 1), onlyA.select(ROOT, 0, 50).shown());
    assertEquals(
        List.of(true, false), List.of(both.isCrossLink("c", "a"), both.isCrossLink("a", "c")));
  }

  @Test
  void pipelineRootKeepsTheTablesItsEdgesWriteAndTheirMatchingInputs() {
    // A pipeline's walk: the table its edge writes comes back at depth 0, linked to the pipeline
    // only because the edge names it; that table's inputs are one level further upstream.
    Walk walk = new Walk().node("output", 0).upstream("input", "output", -1);
    walk.node("other_output", 0);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("input"));

    assertEquals(Map.of(ROOT, 0, "output", 0, "input", -1), page.select(ROOT, 0, 50).shown());
    assertEquals(1, page.upstreamCount(ROOT));
  }

  @Test
  void pipelineRootKeepsBothEndsOfAnEdgeItCarriesWhenOneMatches() {
    // The output matches; its input is kept too, since only the edge the root carries between them
    // connects the output to the root. An input it reads without the root is not kept.
    Walk walk = new Walk().node("output", 0).carried("input", "output", -1);
    walk.upstream("other_input", "output", -1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("output"));
    FilteredLineagePage.Selection selection = page.select(ROOT, 0, 50);

    assertEquals(Map.of(ROOT, 0, "output", 0, "input", -1), selection.shown());
    assertTrue(selection.isLink("output", "input"));
  }

  @Test
  void firstLevelNodeWithoutAParentEdgeHangsOffTheRoot() {
    Walk walk = new Walk().node("written", 1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("written"));

    assertEquals(Map.of(ROOT, 0, "written", 1), page.select(ROOT, 0, 50).shown());
  }

  @Test
  void linksOnlyParentsToTheChildrenShownUnderThemNotSameLevelNeighbours() {
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream(ROOT, "b", 1);
    walk.downstream("a", "b", 1);
    for (String child : List.of("x1", "x2", "x3")) {
      walk.downstream("a", child, 2);
    }

    FilteredLineagePage page =
        FilteredLineagePage.of(walk.result, ROOT, Set.of("a", "b", "x1", "x2", "x3"));
    FilteredLineagePage.Selection selection = page.select(ROOT, 0, 2);

    // a shows two of its three children and links only those, so its next page starts at 2.
    assertEquals(3, page.downstreamCount("a"));
    assertEquals(
        List.of(true, true, false, false),
        List.of(
            selection.isLink("a", "x1"),
            selection.isLink("a", "x2"),
            selection.isLink("a", "x3"),
            selection.isLink("a", "b")));
  }

  @Test
  void aChildAlreadyShownStillCountsAmongItsOtherParentsFirstChildren() {
    Walk walk = new Walk().downstream(ROOT, "p1", 1).downstream(ROOT, "p2", 1);
    walk.downstream("p1", "c", 2).downstream("p2", "c", 2).downstream("p2", "d", 2);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("c", "d"));
    FilteredLineagePage.Selection selection = page.select(ROOT, 0, 5);

    assertEquals(
        List.of(true, true, true),
        List.of(
            selection.isLink("p1", "c"), selection.isLink("p2", "c"), selection.isLink("p2", "d")));
  }

  @Test
  void nextPageOfANodeIsTheRestOfTheChildrenTheRootsWalkCountedForIt() {
    // A diamond: x is a direct child of the root and also a neighbour of a. Walked from the root,
    // x sits on a's level, so it is not one of a's children; walked from a it would be.
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream(ROOT, "x", 1);
    walk.downstream("a", "x", 1);
    for (String child : List.of("y1", "y2", "y3")) {
      walk.downstream("a", child, 2);
    }
    FilteredLineagePage page =
        FilteredLineagePage.of(walk.result, ROOT, Set.of("x", "y1", "y2", "y3"));

    FilteredLineagePage.Selection first = page.select(ROOT, 0, 2);
    FilteredLineagePage.Selection rest = page.select("a", 2, 2);

    assertEquals(List.of("a", "x", "y1", "y2"), shownChildren(first.shown()));
    assertEquals(3, page.downstreamCount("a"));
    assertEquals(Map.of("a", 1, "y3", 2), rest.shown());
    assertEquals(List.of(true, false), List.of(rest.isLink("a", "y3"), rest.isLink("a", "x")));
  }

  @Test
  void aNodeTheFilterDidNotKeepHasNoPage() {
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream(ROOT, "b", 1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of("b"));

    assertEquals(Map.of(), page.select("a", 0, 50).shown());
  }

  @Test
  void theWholeFilteredLineageHasEveryKeptNodeAndEveryEdgeBetweenThem() {
    Walk walk = new Walk().downstream(ROOT, "a", 1).downstream(ROOT, "b", 1);
    walk.downstream("a", "b", 1).downstream("b", "c", 2).downstream(ROOT, "other", 1);

    FilteredLineagePage.Selection all =
        FilteredLineagePage.of(walk.result, ROOT, Set.of("a", "c")).all();

    assertEquals(Map.of(ROOT, 0, "a", 1, "b", 1, "c", 2), all.shown());
    assertTrue(all.isLink("a", "b"));
    assertTrue(all.isLink("b", "c"));
    assertFalse(all.isLink(ROOT, "other"));
  }

  @Test
  void noMatchShowsOnlyTheRoot() {
    Walk walk = new Walk().downstream(ROOT, "a", 1).upstream("b", ROOT, -1);

    FilteredLineagePage page = FilteredLineagePage.of(walk.result, ROOT, Set.of());

    assertEquals(Map.of(ROOT, 0), page.select(ROOT, 0, 50).shown());
    assertEquals(0, page.downstreamCount(ROOT));
    assertEquals(0, page.upstreamCount(ROOT));
  }

  private static List<String> names(String prefix, int count) {
    return IntStream.range(0, count).mapToObj(i -> prefix + String.format("%02d", i)).toList();
  }

  private static List<String> shownChildren(Map<String, Integer> shown) {
    return shown.keySet().stream().filter(fqn -> !fqn.equals(ROOT)).toList();
  }

  /** A walk result: nodes with their depth, and the edges the walk found between them. */
  private static final class Walk {
    private final SearchLineageResult result =
        new SearchLineageResult()
            .withNodes(new HashMap<>(Map.of(ROOT, new NodeInformation().withNodeDepth(0))))
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>());

    Walk node(String fqn, int depth) {
      result.getNodes().putIfAbsent(fqn, new NodeInformation().withNodeDepth(depth));
      return this;
    }

    Walk downstream(String from, String to, int toDepth) {
      result.getNodes().putIfAbsent(to, new NodeInformation().withNodeDepth(toDepth));
      result.getDownstreamEdges().put(from + "->" + to, edge(from, to));
      return this;
    }

    Walk upstream(String from, String to, int fromDepth) {
      result.getNodes().putIfAbsent(from, new NodeInformation().withNodeDepth(fromDepth));
      result.getUpstreamEdges().put(from + "->" + to, edge(from, to));
      return this;
    }

    /** An upstream edge the root carries as its pipeline. */
    Walk carried(String from, String to, int fromDepth) {
      upstream(from, to, fromDepth);
      result
          .getUpstreamEdges()
          .get(from + "->" + to)
          .withPipeline(Map.of("fullyQualifiedName", ROOT));
      return this;
    }

    private static EsLineageData edge(String from, String to) {
      return new EsLineageData()
          .withFromEntity(new RelationshipRef().withFullyQualifiedName(from))
          .withToEntity(new RelationshipRef().withFullyQualifiedName(to));
    }
  }
}
