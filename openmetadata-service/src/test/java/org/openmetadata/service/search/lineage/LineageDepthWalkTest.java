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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.search.SearchUtils.DOWNSTREAM_NODE_KEY;
import static org.openmetadata.service.search.SearchUtils.PIPELINE_AS_EDGE_KEY;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.LockSupport;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.InMemoryCacheProvider;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The impact-analysis walk over an in-memory lineage graph: each search hop answers the traversal
 * terms the way the search index does, so these tests run the real walk, counts and paging.
 */
class LineageDepthWalkTest {

  private static final String ROOT = "svc.db.schema.root";
  private static final String PINNED_EVENT = "jdk.VirtualThreadPinned";
  private static final String PROBE_THREAD = "lineage-walk-probe";
  private static final Duration SEARCH_LATENCY = Duration.ofMillis(20);
  private static final String NO_VIEWS =
      "{\"query\":{\"bool\":{\"must_not\":[{\"term\":{\"tableType\":\"view\"}}]}}}";
  private static final String LOOKER_FILTER =
      "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"service.displayName.keyword\":\"looker\"}}]}}}";

  private GraphBuilder builder;

  @BeforeEach
  void setUp() {
    builder = new GraphBuilder();
    builder.node(ROOT, false);
  }

  @Test
  void aNodeReachedThroughTwoPathsIsCountedOnceAtItsShallowestDepth() throws Exception {
    builder.edge(ROOT, "a").edge(ROOT, "b").edge("a", "b").edge("a", "c").edge("b", "c");
    builder.edge("c", "d").edge("a", "d");

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(result, downstream(3, 0, 50, null), null);

    assertEquals(Map.of(1, 2, 2, 2), counts);
    assertEquals(Map.of(fqn("a"), 1, fqn("b"), 1, fqn("c"), 2, fqn("d"), 2), depthsOnPage(result));
  }

  @Test
  void depthOneCountsEveryDirectChildEvenWhenADeeperPathAlsoReachesIt() throws Exception {
    builder.edge(ROOT, "a").edge(ROOT, "b").edge("a", "b").edge("b", "c");

    Map<Integer, Integer> depthOne =
        builder.entityCountPage(emptyResult(), downstream(1, 0, 50, null), null);
    Map<Integer, Integer> depthThree =
        builder.entityCountPage(emptyResult(), downstream(3, 0, 50, null), null);

    assertEquals(Map.of(1, 2), depthOne);
    assertEquals(Map.of(1, 2, 2, 1), depthThree);
  }

  @Test
  void aTimeWindowLeavesOutEdgesObservedOutsideIt() throws Exception {
    builder
        .edgeAt(ROOT, "stale", 1_000L)
        .edgeAt(ROOT, "fresh", 5_000L)
        .edgeAt("fresh", "next", 5_000L);
    LineageWalkKey window =
        new LineageWalkKey(
            ROOT, null, LineageDirection.DOWNSTREAM, 3, null, false, false, 3_000L, null);

    assertEquals(Map.of(1, 1, 2, 1), builder.walkedDepthCounts(window, null, null));
  }

  @Test
  void upstreamCountsDirectParentsAtDepthOne() throws Exception {
    builder.edge("parent", ROOT).edge("grandparent", "parent");

    assertEquals(
        Map.of(1, 1), builder.walkedDepthCounts(walkKey(LineageDirection.UPSTREAM, 1), null, null));
    assertEquals(
        Map.of(1, 1, 2, 1),
        builder.walkedDepthCounts(walkKey(LineageDirection.UPSTREAM, 2), null, null));
  }

  @Test
  void aFilterCountsEachMatchOnceAndPagesOnlyMatches() throws Exception {
    builder.node(fqn("view"), true).node(fqn("chart"), true).node(fqn("table"), false);
    builder.edge(ROOT, "view").edge(ROOT, "table").edge("table", "view").edge("view", "chart");

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(result, downstream(3, 0, 50, LOOKER_FILTER), null);

    assertEquals(Map.of(1, 1, 2, 1), counts);
    assertEquals(Map.of(fqn("view"), 1, fqn("chart"), 2), depthsOnPage(result));
  }

  @Test
  void aMatchWhoseParentDoesNotMatchIsStillCountedAndPaged() throws Exception {
    builder.node(fqn("table"), false).node(fqn("view"), true);
    builder.edge(ROOT, "table").edge("table", "view");

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(result, downstream(3, 0, 50, LOOKER_FILTER), null);

    assertEquals(Map.of(2, 1), counts);
    assertEquals(Map.of(fqn("view"), 2), depthsOnPage(result));
  }

  @Test
  void aMatchKeepsItsEdgeFromAParentTheFilterLeavesOut() throws Exception {
    builder.node(fqn("table"), false).node(fqn("view"), true);
    builder.edge(ROOT, "table").edge("table", "view");

    SearchLineageResult result = emptyResult();
    builder.entityCountPage(result, downstream(3, 0, 50, LOOKER_FILTER), null);

    assertEquals(Set.of(fqn("table") + "--->" + fqn("view")), result.getDownstreamEdges().keySet());
  }

  @Test
  void anUpstreamMatchKeepsItsEdgeToAChildTheFilterLeavesOut() throws Exception {
    builder.node(fqn("source"), true).node(fqn("staging"), false);
    builder.edge("source", "staging").edge("staging", ROOT);

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(
            result,
            downstream(3, 0, 50, LOOKER_FILTER).withDirection(LineageDirection.UPSTREAM),
            null);

    assertEquals(Map.of(2, 1), counts);
    assertEquals(Map.of(fqn("source"), -2), depthsOnPage(result));
    assertEquals(
        Set.of(fqn("source") + "--->" + fqn("staging")), result.getUpstreamEdges().keySet());
  }

  /**
   * A chart and a dashboard share one FQN. The walk reaches the chart; the dashboard is fed by an
   * asset the walk never reaches, so listing it in the chart's place would leave no edge to draw.
   */
  @Test
  void aNameTwoEntitiesShareListsTheEntityTheWalkReachedWithItsEdge() throws Exception {
    builder.node("model", true).node("shared", true).twin("shared", "dashboard", true);
    builder.edge(ROOT, "model").edge("model", "shared").edge("elsewhere", "shared#dashboard");

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(result, downstream(3, 0, 50, LOOKER_FILTER), null);

    assertEquals(Map.of(1, 1, 2, 1), counts);
    assertEquals(builder.entity("shared").get("id"), entityOn(result, "shared").get("id"));
    assertEquals(
        Set.of(ROOT + "--->" + fqn("model"), fqn("model") + "--->" + fqn("shared")),
        result.getDownstreamEdges().keySet());
  }

  @Test
  void aFilterJudgesTheEntityTheWalkReachedNotAnotherOfItsName() throws Exception {
    builder.node("model", true).node("shared", false).twin("shared", "dashboard", true);
    builder.edge(ROOT, "model").edge("model", "shared");

    Map<Integer, Integer> counts =
        builder.entityCountPage(emptyResult(), downstream(3, 0, 50, LOOKER_FILTER), null);

    assertEquals(Map.of(1, 1), counts);
  }

  @Test
  void anUpstreamParentIsListedAsTheEntityItsEdgeNames() throws Exception {
    builder.node("shared", false).twin("shared", "dashboard", false);
    builder.edge("shared", ROOT);

    SearchLineageResult result = emptyResult();
    builder.entityCountPage(
        result, downstream(3, 0, 50, null).withDirection(LineageDirection.UPSTREAM), null);

    assertEquals(builder.entity("shared").get("id"), entityOn(result, "shared").get("id"));
  }

  /**
   * The root's edges name three parents: one the walk reads, one soft-deleted and one the
   * structural filter leaves out. Only the first is counted and listed.
   */
  @Test
  void anUpstreamParentTheWalkCannotReadIsNotCountedOrListed() throws Exception {
    builder.edge("kept", ROOT).edge("retired", ROOT).edge("view", ROOT);
    builder.deleted("retired").filteredOut("view");

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts = builder.entityCountPage(result, upstream(NO_VIEWS), null);

    assertEquals(Map.of(1, 1), counts);
    assertEquals(Map.of(fqn("kept"), -1), depthsOnPage(result));
  }

  /** A hard delete leaves the deleted asset's edge on its children, which name a parent now gone. */
  @Test
  void aHardDeletedParentStillNamedOnItsChildsEdgesIsLeftOut() throws Exception {
    builder.edge("kept", ROOT).edge("gone", ROOT).hardDelete("gone");

    LineageDepths depths = walkOver(builder).depths(walkKey(LineageDirection.UPSTREAM, 1), null);

    assertEquals(List.of(fqn("kept")), depths.within(1, null));
    assertEquals(Optional.empty(), depths.outOfStep());
  }

  /**
   * The asset still exists but the index has no document for it, so the index is out of step. The
   * counts leave it out; a page cut from the walk fails rather than come back short.
   */
  @Test
  void anUpstreamParentTheIndexIsOutOfStepWithIsLeftOutOfTheCountsAndFailsThePage()
      throws Exception {
    builder.edge("kept", ROOT).edge("ghost", ROOT).forget("ghost");
    LineageDepthWalk walk = walkOver(builder);

    LineageDepths depths = walk.depths(walkKey(LineageDirection.UPSTREAM, 1), null);

    assertEquals(List.of(fqn("kept")), depths.within(1, null));
    assertThrows(
        MissingLineageEntityException.class,
        () -> walk.pageDocuments(List.of(fqn("kept")), List.of(), Map.of(), depths));
  }

  /** The root's edge still names the parent's old id; the parent is read under its name. */
  @Test
  void anUpstreamParentRecreatedUnderItsNameIsStillCountedAndListed() throws Exception {
    builder.edge("a", ROOT).recreate("a");

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts = builder.entityCountPage(result, upstream(null), null);

    assertEquals(Map.of(1, 1), counts);
    assertEquals(builder.entity("a").get("id"), entityOn(result, "a").get("id"));
  }

  @Test
  void aPageNodeRecreatedSinceTheWalkIsReadByItsName() throws Exception {
    builder.edge(ROOT, "a");
    builder.entityCountPage(emptyResult(), downstream(1, 0, 50, null), null);
    builder.recreate("a");

    SearchLineageResult result = emptyResult();
    builder.entityCountPage(result, downstream(1, 0, 50, null), null);

    assertEquals(builder.entity("a").get("id"), entityOn(result, "a").get("id"));
  }

  @Test
  void aPageNodeHardDeletedSinceTheWalkIsLeftOffThePage() throws Exception {
    builder.edge(ROOT, "a").edge(ROOT, "b");
    LineageDepthWalk walk = walkOver(builder);
    LineageDepths depths = walk.depths(walkKey(LineageDirection.DOWNSTREAM, 1), null);
    builder.hardDelete("a");

    Map<String, Map<String, Object>> page =
        walk.pageDocuments(List.of(fqn("a"), fqn("b")), List.of(), Map.of(), depths);

    assertEquals(Set.of(fqn("b")), page.keySet());
  }

  /**
   * An upstream page node's edges toward the root are held by its children. Only the children the
   * walk reached are read, however many other assets a widely used parent feeds.
   */
  @Test
  void anUpstreamPageReadsOnlyTheChildrenTheWalkReached() throws Exception {
    builder.edge("hub", "mid").edge("mid", ROOT);
    for (int i = 0; i < 50; i++) {
      builder.edge("hub", "elsewhere_" + i);
    }

    SearchLineageResult result = emptyResult();
    builder.entityCountPage(
        result, downstream(2, 0, 50, null).withDirection(LineageDirection.UPSTREAM), null);

    assertEquals(Map.of(fqn("mid"), -1, fqn("hub"), -2), depthsOnPage(result));
    assertEquals(1, builder.childDocumentsRead);
    assertEquals(Set.of(fqn("hub") + "--->" + fqn("mid")), result.getUpstreamEdges().keySet());
  }

  /**
   * A walked child whose id the walk did not read is read by its name, and the hub's other children
   * still are not.
   */
  @Test
  void anUpstreamPageReadsAWalkedChildWithoutAnIdByItsName() throws Exception {
    builder.edge("hub", "mid").edge("mid", ROOT).idHiddenFromWalk("mid");
    for (int i = 0; i < 50; i++) {
      builder.edge("hub", "elsewhere_" + i);
    }

    SearchLineageResult result = emptyResult();
    builder.entityCountPage(
        result, downstream(2, 0, 50, null).withDirection(LineageDirection.UPSTREAM), null);

    assertEquals(1, builder.childDocumentsRead);
    assertEquals(Set.of(fqn("hub") + "--->" + fqn("mid")), result.getUpstreamEdges().keySet());
  }

  @Test
  void aPageNodeGoneFromTheIndexFailsThePage() throws Exception {
    builder.edge(ROOT, "a");
    LineageDepthWalk walk = walkOver(builder);
    LineageDepths depths = walk.depths(walkKey(LineageDirection.DOWNSTREAM, 1), null);
    builder.forget("a");

    assertThrows(
        MissingLineageEntityException.class,
        () -> walk.pageDocuments(List.of(fqn("a")), List.of(), Map.of(), depths));
  }

  @Test
  void wholeDocumentsAreLoadedForThePageOnly() throws Exception {
    for (int i = 0; i < 120; i++) {
      builder.node(fqn(String.format("n%03d", i)), i < 60);
      builder.edge(ROOT, String.format("n%03d", i));
    }

    SearchLineageResult result = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(result, downstream(3, 50, 50, LOOKER_FILTER), null);

    assertEquals(Map.of(1, 60), counts);
    assertEquals(10, result.getNodes().size());
    assertEquals(10, builder.hydrated.size());
    assertTrue(result.getNodes().containsKey(fqn("n050")));
  }

  @Test
  void pagesAndCountsOfOneLineageShareOneWalkUntilLineageChanges() throws Exception {
    builder.edge(ROOT, "a").edge("a", "b").edge("b", "c");

    builder.entityCountPage(emptyResult(), downstream(3, 0, 1, null), null);
    int hopsAfterFirstPage = builder.hops;
    builder.entityCountPage(emptyResult(), downstream(3, 1, 1, null), null);
    builder.entityCountPage(emptyResult(), downstream(3, 0, 1, LOOKER_FILTER), null);
    builder.walkedDepthCounts(walkKey(LineageDirection.DOWNSTREAM, 3), null, null);

    assertEquals(3, hopsAfterFirstPage);
    assertEquals(hopsAfterFirstPage, builder.hops);

    builder.invalidateLineageCacheForFqn(fqn("a"));
    builder.entityCountPage(emptyResult(), downstream(3, 0, 1, null), null);

    assertEquals(2 * hopsAfterFirstPage, builder.hops);
  }

  @Test
  void aWalkRunningWhenLineageChangesIsNotServedAfterTheChange() throws Exception {
    builder.edge(ROOT, "a").edge("a", "b");
    builder.afterNextHop =
        () -> {
          builder.edge(ROOT, "late");
          builder.invalidateLineageCacheForFqn(fqn("late"));
        };

    Map<Integer, Integer> overtaken =
        builder.entityCountPage(emptyResult(), downstream(3, 0, 50, null), null);
    SearchLineageResult afterTheWrite = emptyResult();
    Map<Integer, Integer> counts =
        builder.entityCountPage(afterTheWrite, downstream(3, 0, 50, null), null);

    assertEquals(Map.of(1, 1, 2, 1), overtaken);
    assertEquals(Map.of(1, 2, 2, 1), counts);
    assertEquals(Map.of(fqn("a"), 1, fqn("late"), 1, fqn("b"), 2), depthsOnPage(afterTheWrite));
  }

  @Test
  void aPipelineConnectedPageAndItsCountsShareOneWalk() throws Exception {
    builder.edge(ROOT, "a").edge("a", "b");
    EntityCountLineageRequest request = downstream(3, 0, 50, null).withIsConnectedVia(true);

    builder.entityCountPage(emptyResult(), request, null);
    int hopsOfThePage = builder.hops;
    Map<Integer, Integer> counts =
        builder.walkedDepthCounts(
            builder.walkKey(request, LineageDirection.DOWNSTREAM, 3), null, null);

    assertEquals(Map.of(1, 1, 2, 1), counts);
    assertEquals(hopsOfThePage, builder.hops);
  }

  /**
   * Two pipelines feed one table, each running one of its two edges. The upstream page of one
   * pipeline lists the input of the edge it runs, not the other pipeline's input.
   */
  @Test
  void aPipelineRootListsOnlyTheInputsOfTheEdgesItRuns() throws Exception {
    builder.pipeline("p1").pipeline("p2").edgeVia("in1", "out", "p1").edgeVia("in2", "out", "p2");

    SearchLineageResult result = emptyResult();
    builder.entityCountPage(result, pipelineUpstream("p1"), null);

    assertEquals(Map.of(fqn("in1"), -1), depthsOnPage(result));
  }

  /**
   * A pipeline root walked by name: its output table also has an edge no pipeline runs, which the
   * walk neither follows nor fails on.
   */
  @Test
  void aPipelineRootWalkedByNameSkipsTheEdgesNoPipelineRuns() throws Exception {
    builder.pipeline("p1").edgeVia("in1", "out", "p1").edge("other", "out");
    LineageWalkKey byName =
        new LineageWalkKey(
            fqn("p1"), null, LineageDirection.UPSTREAM, 1, null, false, true, null, null);

    LineageDepths depths = builder.walkDepths(byName, null);

    assertEquals(List.of(fqn("in1")), depths.within(1, null));
  }

  @Test
  void aWalkThatFailsIsNotCachedAndFailsWithItsOwnError() throws Exception {
    builder.edge(ROOT, "a");
    builder.failNextHop = true;

    assertThrows(
        IOException.class,
        () -> builder.walkedDepthCounts(walkKey(LineageDirection.DOWNSTREAM, 1), null, null));
    assertEquals(
        Map.of(1, 1),
        builder.walkedDepthCounts(walkKey(LineageDirection.DOWNSTREAM, 1), null, null));
  }

  /**
   * The walk's searches block while no cache lock is held, so a walk on a virtual thread never pins
   * it to its carrier (ADR:2026-10-14-cache-misses-that-do-io-load-outside-the-cache-lock).
   */
  @Test
  void aWalkOnAVirtualThreadDoesNotPinIt(@TempDir Path recordingDir) throws Exception {
    builder.edge(ROOT, "a").edge("a", "b");
    builder.afterNextHop = () -> LockSupport.parkNanos(SEARCH_LATENCY.toNanos());

    long pins =
        pinsWhileRunning(
            recordingDir,
            () -> builder.walkedDepthCounts(walkKey(LineageDirection.DOWNSTREAM, 3), null, null));

    assertEquals(0, pins, "the walk pinned the virtual thread to its carrier");
  }

  /** Guards the test above against passing vacuously: a search inside a loading get does pin. */
  @Test
  void aSearchInsideACacheLoadingGetPinsTheVirtualThread(@TempDir Path recordingDir)
      throws Exception {
    Cache<String, String> loading = Caffeine.newBuilder().maximumSize(1).build();

    long pins =
        pinsWhileRunning(
            recordingDir,
            () ->
                loading.get(
                    "walk",
                    key -> {
                      LockSupport.parkNanos(SEARCH_LATENCY.toNanos());
                      return key;
                    }));

    assertTrue(pins > 0, "JFR should report the loading get pinning");
  }

  private static long pinsWhileRunning(Path recordingDir, Callable<?> work) throws Exception {
    Path dump = recordingDir.resolve("pins.jfr");
    try (Recording recording = new Recording()) {
      recording.enable(PINNED_EVENT).withThreshold(Duration.ZERO);
      recording.start();
      Thread.ofVirtual()
          .name(PROBE_THREAD)
          .start(() -> assertDoesNotThrow(() -> work.call()))
          .join();
      recording.stop();
      recording.dump(dump);
    }
    return RecordingFile.readAllEvents(dump).stream()
        .filter(event -> PINNED_EVENT.equals(event.getEventType().getName()))
        .filter(event -> event.getThread() != null)
        .filter(event -> PROBE_THREAD.equals(event.getThread().getJavaName()))
        .count();
  }

  @Test
  void aWalkGoesOnlyThroughNodesTheCallerMaySeeAndIsNotShared() throws Exception {
    builder.edge(ROOT, "visible").edge(ROOT, "hidden").edge("hidden", "behind");
    Set<String> counted = Set.of(fqn("visible"));

    Map<Integer, Integer> counts =
        builder.entityCountPage(emptyResult(), downstream(3, 0, 50, null), counted);
    int hops = builder.hops;
    builder.entityCountPage(emptyResult(), downstream(3, 0, 50, null), counted);

    assertEquals(Map.of(1, 1), counts);
    assertEquals(2 * hops, builder.hops);
  }

  /** The connected-via upstream page of pipeline {@code name}, rooted at its id. */
  private EntityCountLineageRequest pipelineUpstream(String name) {
    return downstream(1, 0, 50, null)
        .withFqn(fqn(name))
        .withRootId(UUID.fromString(builder.entity(name).get("id").toString()))
        .withDirection(LineageDirection.UPSTREAM)
        .withIsConnectedVia(true);
  }

  /** A walk over {@code index}, with its searches and its database. */
  private static LineageDepthWalk walkOver(GraphBuilder index) {
    return new LineageDepthWalk(
        index::walkHop, index::documentsById, index::documentsByHash, index::firstExisting);
  }

  private static EntityCountLineageRequest upstream(String queryFilter) {
    return downstream(1, 0, 50, queryFilter).withDirection(LineageDirection.UPSTREAM);
  }

  private static EntityCountLineageRequest downstream(
      int depth, int from, int size, String queryFilter) {
    return new EntityCountLineageRequest()
        .withFqn(ROOT)
        .withDirection(LineageDirection.DOWNSTREAM)
        .withNodeDepth(depth)
        .withMaxDepth(depth)
        .withFrom(from)
        .withSize(size)
        .withQueryFilter(queryFilter)
        .withIncludeDeleted(false)
        .withIncludeSourceFields(Set.of());
  }

  private static LineageWalkKey walkKey(LineageDirection direction, int depth) {
    return new LineageWalkKey(ROOT, null, direction, depth, null, false, false, null, null);
  }

  private static SearchLineageResult emptyResult() {
    return new SearchLineageResult()
        .withNodes(new HashMap<>())
        .withUpstreamEdges(new HashMap<>())
        .withDownstreamEdges(new HashMap<>());
  }

  private static Map<String, Integer> depthsOnPage(SearchLineageResult result) {
    Map<String, Integer> depths = new HashMap<>();
    for (Map.Entry<String, NodeInformation> node : result.getNodes().entrySet()) {
      depths.put(node.getKey(), node.getValue().getNodeDepth());
    }
    return depths;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> entityOn(SearchLineageResult result, String name) {
    return (Map<String, Object>) result.getNodes().get(fqn(name)).getEntity();
  }

  private static String fqn(String name) {
    return name.startsWith("svc.") ? name : "svc.db.schema." + name;
  }

  /**
   * A lineage graph held in memory, searched hop by hop the way the lineage index is. A node is
   * named by its FQN; {@code "name#type"} names a second entity of another type under the same FQN.
   */
  private static final class GraphBuilder extends AbstractLineageGraphBuilder {
    private final Map<String, Map<String, Object>> documents = new LinkedHashMap<>();
    private final Set<String> lookerIds = new HashSet<>();
    private final Set<String> deletedIds = new HashSet<>();
    private final Set<String> filteredIds = new HashSet<>();
    private final Set<String> hydrated = new HashSet<>();
    private final Set<String> hardDeletedIds = new HashSet<>();
    private final Set<String> idHiddenFromWalk = new HashSet<>();
    private int hops;
    private int childDocumentsRead;
    private boolean failNextHop;
    private Runnable afterNextHop;

    GraphBuilder() {
      super(LineageGraphConfiguration.getDefault(), inMemoryCache());
    }

    private static LineageGraphCache inMemoryCache() {
      CacheConfig cacheConfig = new CacheConfig();
      cacheConfig.provider = CacheConfig.Provider.redis;
      cacheConfig.redis.keyspace = "om:test";
      InMemoryCacheProvider provider = new InMemoryCacheProvider();
      return new RedisLineageGraphCache(
          LineageGraphConfiguration.getDefault(), () -> provider, () -> cacheConfig);
    }

    GraphBuilder node(String name, boolean looker) {
      Map<String, Object> document =
          documents.computeIfAbsent(handle(name), handle -> document(handle, "table"));
      if (looker) {
        lookerIds.add(document.get("id").toString());
      }
      return this;
    }

    /** A {@code type} entity under the FQN of {@code name}, beside the one {@code node} makes. */
    GraphBuilder twin(String name, String type, boolean looker) {
      documents.put(handle(name + "#" + type), document(handle(name + "#" + type), type));
      if (looker) {
        lookerIds.add(documents.get(handle(name + "#" + type)).get("id").toString());
      }
      return this;
    }

    /** Soft-deletes {@code name}: a walk that does not include deleted assets cannot read it. */
    GraphBuilder deleted(String name) {
      deletedIds.add(entity(name).get("id").toString());
      return this;
    }

    /** Makes {@code name} one a structural filter leaves out. */
    GraphBuilder filteredOut(String name) {
      filteredIds.add(entity(name).get("id").toString());
      return this;
    }

    /** Removes {@code name}'s document from the index; edges naming it stay on its children. */
    GraphBuilder forget(String name) {
      documents.remove(handle(name));
      return this;
    }

    GraphBuilder pipeline(String name) {
      documents.computeIfAbsent(handle(name), handle -> document(handle, "pipeline"));
      return this;
    }

    /** An edge from {@code from} to {@code to} that pipeline {@code via} runs. */
    @SuppressWarnings("unchecked")
    GraphBuilder edgeVia(String from, String to, String via) {
      edge(from, to);
      List<Map<String, Object>> edges =
          (List<Map<String, Object>>) entity(to).get("upstreamLineage");
      Map<String, Object> pipeline = entity(via);
      edges
          .get(edges.size() - 1)
          .put(
              "pipeline",
              Map.of(
                  "id", pipeline.get("id"),
                  "type", "pipeline",
                  "fullyQualifiedName", pipeline.get("fullyQualifiedName"),
                  "fqnHash", pipeline.get("fqnHash")));
      return this;
    }

    /** Hides {@code name}'s id from the walk's hops; the page's own reads still see it. */
    GraphBuilder idHiddenFromWalk(String name) {
      idHiddenFromWalk.add(handle(name));
      return this;
    }

    /** Hard-deletes {@code name}: its document and entity are gone; edges naming it stay. */
    GraphBuilder hardDelete(String name) {
      hardDeletedIds.add(entity(name).get("id").toString());
      return forget(name);
    }

    /** Indexes {@code name} again under a new id, as an asset deleted and recreated would be. */
    GraphBuilder recreate(String name) {
      Map<String, Object> document = new HashMap<>(entity(name));
      document.put("id", UUID.randomUUID().toString());
      documents.put(handle(name), document);
      return this;
    }

    Map<String, Object> entity(String name) {
      return documents.get(handle(name));
    }

    private static String handle(String name) {
      int type = name.indexOf('#');
      return type < 0 ? fqn(name) : fqn(name.substring(0, type)) + name.substring(type);
    }

    GraphBuilder edge(String from, String to) {
      return edgeAt(from, to, null);
    }

    @SuppressWarnings("unchecked")
    GraphBuilder edgeAt(String from, String to, Long observedAt) {
      node(from, false);
      node(to, false);
      Map<String, Object> parent = entity(from);
      Map<String, Object> fromEntity = new HashMap<>();
      fromEntity.put("id", parent.get("id"));
      fromEntity.put("type", parent.get("entityType"));
      fromEntity.put("fullyQualifiedName", parent.get("fullyQualifiedName"));
      fromEntity.put("fqnHash", parent.get("fqnHash"));
      Map<String, Object> edge = new HashMap<>();
      edge.put("fromEntity", fromEntity);
      edge.put("docId", handle(from) + "--->" + handle(to));
      if (observedAt != null) {
        edge.put("createdAt", observedAt);
        edge.put("updatedAt", observedAt);
      }
      ((List<Map<String, Object>>) entity(to).get("upstreamLineage")).add(edge);
      return this;
    }

    private static Map<String, Object> document(String handle, String type) {
      String fqn = handle.contains("#") ? handle.substring(0, handle.indexOf('#')) : handle;
      Map<String, Object> document = new HashMap<>();
      document.put("id", UUID.nameUUIDFromBytes(handle.getBytes()).toString());
      document.put("entityType", type);
      document.put("fullyQualifiedName", fqn);
      document.put("fqnHash", FullyQualifiedName.buildHash(fqn));
      document.put("upstreamLineage", new ArrayList<Map<String, Object>>());
      return document;
    }

    @Override
    protected List<Map<String, Object>> walkHop(
        LineageDirection direction,
        Map<String, Set<String>> terms,
        String queryFilter,
        boolean includeDeleted,
        List<String> fields)
        throws IOException {
      hops++;
      if (failNextHop) {
        failNextHop = false;
        throw new IOException("search failed");
      }
      Map<String, Set<String>> only = termsIn(queryFilter);
      List<Map<String, Object>> hits =
          documents.values().stream()
              .filter(document -> matchesAny(document, terms))
              .filter(document -> deletedIds.contains(document.get("id")) == includeDeleted)
              .filter(document -> queryFilter == null || !filteredIds.contains(document.get("id")))
              .filter(document -> only.isEmpty() || matchesAny(document, only))
              .map(document -> hiddenFromWalk(document, fields))
              .toList();
      if (fields.contains("upstreamLineage")) {
        childDocumentsRead += hits.size();
      }
      if (afterNextHop != null) {
        Runnable action = afterNextHop;
        afterNextHop = null;
        action.run();
      }
      return hits;
    }

    private Map<String, Object> hiddenFromWalk(Map<String, Object> document, List<String> fields) {
      Map<String, Object> copy = new HashMap<>(document);
      if (!fields.contains("upstreamLineage")
          && idHiddenFromWalk.contains(document.get("fullyQualifiedName"))) {
        copy.remove("id");
      }
      return copy;
    }

    /** The terms a query filter keeps documents by, field to values; none when it has none. */
    private static Map<String, Set<String>> termsIn(String queryFilter) {
      Map<String, Set<String>> terms = new HashMap<>();
      if (queryFilter != null && queryFilter.contains("\"terms\"")) {
        JsonUtils.readTree(queryFilter)
            .findValues("terms")
            .forEach(
                byField ->
                    byField
                        .fields()
                        .forEachRemaining(
                            field -> {
                              Set<String> values = new HashSet<>();
                              field.getValue().forEach(value -> values.add(value.asText()));
                              terms.put(field.getKey(), values);
                            }));
      }
      return terms;
    }

    /** The database behind this index: every entity but the hard-deleted ones. */
    Optional<EntityReference> firstExisting(List<EntityReference> references) {
      return references.stream()
          .filter(reference -> !hardDeletedIds.contains(String.valueOf(reference.getId())))
          .findFirst();
    }

    @SuppressWarnings("unchecked")
    private static boolean matchesAny(
        Map<String, Object> document, Map<String, Set<String>> terms) {
      List<Map<String, Object>> upstream =
          (List<Map<String, Object>>) document.get("upstreamLineage");
      for (Map.Entry<String, Set<String>> term : terms.entrySet()) {
        Set<String> values = term.getValue();
        boolean matches =
            switch (term.getKey()) {
              case FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD -> values.contains(
                  document.get("fqnHash"));
              case "_id" -> values.contains(document.get("id"));
              case DOWNSTREAM_NODE_KEY -> upstream.stream()
                  .anyMatch(e -> values.contains(fromEntity(e).get("fqnHash")));
              case "upstreamLineage.fromEntity.id.keyword" -> upstream.stream()
                  .anyMatch(e -> values.contains(fromEntity(e).get("id")));
              case PIPELINE_AS_EDGE_KEY -> upstream.stream()
                  .anyMatch(
                      e ->
                          pipelineOf(e).containsKey("fqnHash")
                              && values.contains(pipelineOf(e).get("fqnHash")));
              case "upstreamLineage.pipeline.id.keyword" -> upstream.stream()
                  .anyMatch(
                      e ->
                          pipelineOf(e).containsKey("id")
                              && values.contains(pipelineOf(e).get("id")));
              default -> false;
            };
        if (matches) {
          return true;
        }
      }
      return false;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fromEntity(Map<String, Object> edge) {
      return (Map<String, Object>) edge.get("fromEntity");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> pipelineOf(Map<String, Object> edge) {
      return (Map<String, Object>) edge.getOrDefault("pipeline", Map.of());
    }

    @Override
    protected Set<String> searchFqnsByHash(Set<String> hashes, String queryFilter) {
      Set<String> matches = new HashSet<>();
      for (Map<String, Object> document : documents.values()) {
        if (hashes.contains(document.get("fqnHash")) && lookerIds.contains(document.get("id"))) {
          matches.add(document.get("fullyQualifiedName").toString());
        }
      }
      return matches;
    }

    @Override
    protected Set<String> searchMatchingIds(Set<String> ids, String queryFilter) {
      Set<String> matches = new HashSet<>(ids);
      matches.retainAll(lookerIds);
      return matches;
    }

    /** Keyed by FQN as the search builders key it: of two documents under one FQN, the last wins. */
    @Override
    protected Map<String, Map<String, Object>> documentsByHash(
        Set<String> hashes, List<String> includeFields, Boolean includeDeleted) {
      Map<String, Map<String, Object>> found = new HashMap<>();
      for (Map<String, Object> document : documents.values()) {
        if (hashes.contains(document.get("fqnHash"))) {
          String fqn = document.get("fullyQualifiedName").toString();
          hydrated.add(fqn);
          found.put(fqn, new HashMap<>(document));
        }
      }
      return found;
    }

    @Override
    protected Map<String, Map<String, Object>> documentsById(
        Set<String> ids, List<String> includeFields, Boolean includeDeleted) {
      Map<String, Map<String, Object>> found = new HashMap<>();
      for (Map<String, Object> document : documents.values()) {
        if (ids.contains(document.get("id"))) {
          hydrated.add(document.get("fullyQualifiedName").toString());
          found.put(document.get("id").toString(), new HashMap<>(document));
        }
      }
      return found;
    }

    @Override
    protected List<Map<String, Object>> rootCandidates(
        String fqn, String entityType, List<String> fields) {
      return List.of();
    }

    @Override
    public int estimateGraphSize(LineageQueryContext context) {
      return 0;
    }

    @Override
    public SearchLineageResult executeInMemory(LineageQueryContext context, int batchSize) {
      return new SearchLineageResult();
    }

    @Override
    public SearchLineageResult executeWithScroll(LineageQueryContext context, int batchSize) {
      return new SearchLineageResult();
    }
  }
}
