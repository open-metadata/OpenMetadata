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

package org.openmetadata.it.tests.search.scale;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bench.BenchmarkInteraction;
import org.openmetadata.it.bench.BenchmarkMetrics;
import org.openmetadata.it.bench.Latency;
import org.openmetadata.it.bench.LatencySampler;
import org.openmetadata.it.bench.LatencySampler.StagedAction;
import org.openmetadata.it.bench.LatencySampler.StagedSetup;
import org.openmetadata.it.factories.LineageFocusPoints;
import org.openmetadata.it.factories.LineageGraphLoader;
import org.openmetadata.it.factories.LineageGraphSpec;
import org.openmetadata.it.factories.LineageGraphSummary;
import org.openmetadata.it.factories.SeededLineageGraph;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.playwright.ui.UiSession;
import org.openmetadata.playwright.ui.UiSessionExtension;
import org.openmetadata.playwright.ui.pages.LineageMapPage;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.api.lineage.LineagePathsRequest;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.api.lineage.LineageScene;
import org.openmetadata.schema.api.lineage.LineageSceneNode;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Scale benchmark for the hierarchical lineage surface added in PR #29204 — {@code
 * GET /v1/lineage/scene} and the lineage map that renders it.
 *
 * <p>Three things are measured, in order: the scene API across every shape it serves; first render
 * of the map; and the exploration loop a user actually performs — drilling down the hierarchy,
 * zooming across the semantic bands, and navigating back up. Each publishes a p95 and fails when it
 * exceeds its budget.
 *
 * <p>Seeds once in {@code @BeforeAll} and shares the corpus across all three tests: at these cohort
 * sizes a second seed would cost as much again, and a recursive hard delete of the first keeps
 * cascading server-side long after the namespace reports gone, which is exactly what makes the
 * nightly's class ordering load-bearing.
 *
 * <p><b>Cold vs warm matters here.</b> {@code LineageSceneCache} is a process-wide singleton keyed
 * on {@code (lens, band, depths, size, queryFilter, includeDeleted)} — {@code focusFqn} is
 * deliberately absent, and it is only populated for unfocused scenes requested by a user needing no
 * per-entity authorization. So root scenes go warm from the second sample while every focused scene
 * is always cold. Scenarios are labelled accordingly; comparing a {@code -warm} p95 against a
 * {@code -cold} one is meaningless.
 *
 * <p>Sizing and budgets are all {@code -Djpw.lineage.*} system properties; see
 * {@link LineageGraphSpec}. The 2M-asset target of issue #32050 is this class with
 * {@code -Djpw.lineage.tables=2000000}, which is hours of seeding and belongs in the tier-2 script
 * rather than the scheduled nightly.
 */
@Tag(TestLane.SCALE)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(OrderAnnotation.class)
@Execution(ExecutionMode.SAME_THREAD)
class LineageScenePerformanceScaleIT {

  private static final Logger LOG = LoggerFactory.getLogger(LineageScenePerformanceScaleIT.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String SCENE_PATH = "/v1/lineage/scene";
  private static final String SEARCH_LINEAGE_PATH = "/v1/lineage/getLineage";
  private static final String ENTITY_COUNT_LINEAGE_PATH = "/v1/lineage/getLineageByEntityCount";
  private static final String ENTITY_LINEAGE_PATH = "/v1/lineage/table/name/";
  private static final String PLATFORM_LINEAGE_PATH = "/v1/lineage/getPlatformLineage";
  private static final String DOWNSTREAM_LINEAGE_PATH = "/v1/lineage/getLineage/Downstream";
  private static final String PAGINATION_INFO_PATH = "/v1/lineage/getPaginationInfo";
  private static final String IMPACT_PATH = "/v1/lineage/impact";
  private static final String IMPACT_PATHS_PATH = "/v1/lineage/impact/paths";
  private static final String SERVICE_OVERVIEW_PATH = "/v1/lineage/impact/overview/service";
  private static final int IMPACT_PAGE_SIZE = 50;
  private static final String LINEAGE_EDGE_PATH =
      "/v1/lineage/getLineageEdge/table/name/%s/table/name/%s";
  private static final String TABLE_ENTITY_TYPE = "table";
  private static final String DATABASE_SERVICE_ENTITY_TYPE = "databaseService";
  private static final String DATABASE_ENTITY_TYPE = "database";
  private static final String DATABASE_SCHEMA_ENTITY_TYPE = "databaseSchema";
  private static final int DEFAULT_SCENE_SIZE = 200;
  private static final int WIDE_SCENE_SIZE = 1000;

  private static final int WARMUPS = Integer.getInteger("jpw.lineage.warmups", 5);
  private static final int SAMPLES = Integer.getInteger("jpw.lineage.samples", 20);
  private static final int RENDER_SAMPLES = Integer.getInteger("jpw.lineage.renderSamples", 5);

  // Deliberately generous. The point of the first nightly run is to MEASURE these; a tight bound
  // invented here would only produce a red build nobody can interpret. Tighten in a follow-up from
  // the published numbers — see docs/perf/lineage-scale-validation.md.
  private static final long ROOT_SCENE_P95_LIMIT_MS =
      Long.getLong("jpw.lineage.rootSceneP95Ms", 10_000);
  private static final long FOCUSED_SCENE_P95_LIMIT_MS =
      Long.getLong("jpw.lineage.focusedSceneP95Ms", 20_000);
  private static final long LEGACY_P95_LIMIT_MS = Long.getLong("jpw.lineage.legacyP95Ms", 60_000);
  private static final long OTHER_API_P95_LIMIT_MS =
      Long.getLong("jpw.lineage.otherApiP95Ms", 60_000);
  private static final long FIRST_RENDER_P95_LIMIT_MS =
      Long.getLong("jpw.lineage.firstRenderP95Ms", 60_000);
  private static final long INTERACTION_P95_LIMIT_MS =
      Long.getLong("jpw.lineage.interactionP95Ms", 60_000);

  private static final int INTERACTION_WARMUPS =
      Integer.getInteger("jpw.lineage.interactionWarmups", 1);
  private static final int INTERACTION_SAMPLES =
      Integer.getInteger("jpw.lineage.interactionSamples", 5);
  private static final String INTERACTION_PREFIX = "interaction-";
  private static final String FIRST_RENDER_ID = "lineage-map-first-render-cold";
  private static final String LAYER_BAND = LineageBand.LAYER.value();
  private static final String ASSET_BAND = LineageBand.ASSET.value();
  private static final String FIELD_BAND = LineageBand.FIELD.value();
  private static final int TABLE_LEVEL = 3;
  private static final String FQN_FIELD = "fullyQualifiedName";
  private static final String UPSTREAM_ENTRY_FIELD =
      "upstreamLineage.fromEntity.fullyQualifiedName.keyword";
  private static final String UPSTREAM_ENTRIES_AGG = "upstreamEntries";

  private static final boolean SKIP_CLEANUP = Boolean.getBoolean("jpw.lineage.skipCleanup");
  private static final Duration INDEXING_TIMEOUT =
      Duration.ofMinutes(Integer.getInteger("jpw.lineage.indexTimeoutMin", 30));

  private final Map<String, Latency> latencies = new LinkedHashMap<>();
  private final Map<String, Object> counters = new LinkedHashMap<>();
  private final Map<String, String> interactionFailures = new LinkedHashMap<>();
  private final Map<String, String> scenarioFailures = new LinkedHashMap<>();

  private LineageGraphSpec spec;
  private ServerHandle server;
  private TestNamespace namespace;
  private LineageGraphSummary graph;
  private boolean attached;

  @BeforeAll
  void seedLineageGraph() {
    spec = LineageGraphSpec.fromSystemProperties();
    // In external mode the handle also starts the admin-token refresher, so it has to exist before
    // seeding: the default cohort takes longer to seed than a login token lives. Calls go through
    // server.sdk(), which follows each refresh; a client captured here would keep the old token.
    server = OssTestServer.defaultHandle();
    final Optional<Path> manifest = SeededLineageGraph.manifest();
    if (manifest.isPresent()) {
      attachToSeededGraph(manifest.get());
    } else {
      namespace = new TestNamespace(getClass().getSimpleName());
      namespace.setMethodId("lineageScenePerformance");
      graph = LineageGraphLoader.load(spec, namespace);
      awaitIndexed();
    }
    recordGraphCounters();
  }

  /**
   * Measures a graph {@code scripts/lineage_seed} created earlier — how a 2M-asset cohort is
   * benchmarked without hours of seeding per run. It was indexed when it was seeded, so only the
   * scene API's view of it is checked; and it is never cleaned up, because this run did not create
   * it.
   */
  private void attachToSeededGraph(final Path manifest) {
    attached = true;
    graph = SeededLineageGraph.read(manifest);
    LOG.info(
        "Benchmarking the seeded graph in {}: {} tables, {} edges",
        manifest,
        graph.tables(),
        graph.edges());
    assertCohortVisibleToSceneApi();
  }

  /**
   * Publishes before cleaning up, and publishes even when a budget assertion failed — a run that
   * breached its budget is precisely the run whose numbers someone needs to read.
   */
  @AfterAll
  void publishMetricsThenCleanUp() throws IOException {
    if (graph != null) {
      publishMetrics();
    }
    if (namespace == null) {
      // Either an attached seed-script graph, which this run must not delete, or seeding threw
      // before it created anything.
      return;
    }
    if (SKIP_CLEANUP) {
      LOG.warn("jpw.lineage.skipCleanup=true — leaving the seeded corpus on the cluster");
      return;
    }
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  @Order(1)
  void sceneApiLatencyStaysWithinBudget() throws InterruptedException {
    final List<Scenario> scenarios = scenarios();
    for (final Scenario scenario : scenarios) {
      measureRecordingFailure(
          scenario.id(),
          scenarioFailures,
          () -> LatencySampler.measure(WARMUPS, SAMPLES, scenario.interaction()));
    }
    assertWithinBudget(scenarios);
  }

  @Test
  @Order(2)
  /**
   * Gated on external mode because the browser and the seeded graph must be the same server, and
   * only {@code OM_URL} + {@code OM_ADMIN_TOKEN} guarantee it: without them the graph is seeded into
   * the embedded in-JVM stack while {@code UiTestServer} launches a separate containerized one for
   * the browser, which would render an empty map and publish a flatteringly fast number.
   *
   * <p>A JUnit condition rather than a check inside the test, so the skip happens before
   * {@code UiSessionExtension} launches that container stack. A misconfigured nightly shows up as
   * the {@code lineage-map-*} keys missing from the published metrics.
   */
  @EnabledIf("org.openmetadata.it.util.OssTestServer#isExternalMode")
  @ExtendWith(UiSessionExtension.class)
  void lineageMapFirstRenderStaysWithinBudget(final UiSession ui) throws InterruptedException {
    final LineageFocusPoints focus = graph.focusPoints();
    LineageMapPage.suppressOnboarding(ui);
    measureRecordingFailure(
        FIRST_RENDER_ID,
        scenarioFailures,
        () -> LatencySampler.measure(1, RENDER_SAMPLES, iteration -> renderScene(ui, focus)));
    assertThat(scenarioFailures)
        .as("lineage map first render over %d assets", graph.tables())
        .doesNotContainKey(FIRST_RENDER_ID);
    assertThat(latencies.get(FIRST_RENDER_ID).p95Millis())
        .as("lineage map first render p95 over %d assets", graph.tables())
        .isLessThan(FIRST_RENDER_P95_LIMIT_MS);
  }

  /**
   * The exploration loop, measured at scale: drill down the hierarchy, zoom across the semantic
   * bands, and navigate back up. First render only covers arriving at a scene; this covers moving
   * between them, which is where a user actually spends their time and where the scene API's
   * expensive focused path is hit over and over.
   */
  @Test
  @Order(3)
  /**
   * Gated on external mode because the browser and the seeded graph must be the same server, and
   * only {@code OM_URL} + {@code OM_ADMIN_TOKEN} guarantee it: without them the graph is seeded into
   * the embedded in-JVM stack while {@code UiTestServer} launches a separate containerized one for
   * the browser, which would render an empty map and publish a flatteringly fast number.
   *
   * <p>A JUnit condition rather than a check inside the test, so the skip happens before
   * {@code UiSessionExtension} launches that container stack. A misconfigured nightly shows up as
   * the {@code lineage-map-*} keys missing from the published metrics.
   */
  @EnabledIf("org.openmetadata.it.util.OssTestServer#isExternalMode")
  @ExtendWith(UiSessionExtension.class)
  void lineageMapExplorationStaysWithinBudget(final UiSession ui) throws InterruptedException {
    LineageMapPage.suppressOnboarding(ui);
    measureDrillInteractions(ui);
    measureZoomInteractions(ui);
    measureViewInteractions(ui);
    assertInteractionsWithinBudget();
  }

  /**
   * Click-driven drilling down the whole hierarchy, one level per scenario, and the breadcrumb back
   * up. Every drill changes focus, so every one is a cache miss. The container levels stay in the
   * ASSET band — the map only moves to FIELD when the drilled node is a table — which is why each
   * level is measured separately instead of as one "asset to field" hop.
   */
  private void measureDrillInteractions(final UiSession ui) throws InterruptedException {
    measureInteraction("drill-service", iteration -> drillStart(ui, 0), this::drill);
    measureInteraction("drill-database", iteration -> drillStart(ui, 1), this::drill);
    measureInteraction("drill-schema", iteration -> drillStart(ui, 2), this::drill);
    measureInteraction(
        "drill-table-to-fields",
        iteration -> drillStart(ui, TABLE_LEVEL),
        this::drillTableIntoFields);
    measureInteraction(
        "breadcrumb-pop-to-layer",
        iteration -> openDrilled(ui, 1),
        map -> map.popToRootBreadcrumb(LAYER_BAND));
  }

  /** A settled map and the node its timed drill clicks, picked during the untimed setup. */
  private record DrillStart(LineageMapPage map, String targetFqn) implements AutoCloseable {
    @Override
    public void close() {
      map.close();
    }
  }

  /**
   * Opens a map {@code level} drills deep and picks the node to drill next. Picking costs a count
   * and a trial click, up to a second per child when it falls back, so it belongs in the setup:
   * timed, it would skew a p95 drawn from a handful of samples.
   */
  private DrillStart drillStart(final UiSession ui, final int level) {
    final LineageMapPage map = openSettled(ui, level);
    try {
      return new DrillStart(map, drillTarget(map, level));
    } catch (final RuntimeException e) {
      map.close();
      throw e;
    }
  }

  private void drill(final DrillStart start) {
    start.map().drillIntoNode(start.targetFqn());
  }

  private void drillIntoChild(final LineageMapPage map, final int level) {
    map.drillIntoNode(drillTarget(map, level));
  }

  /**
   * The next node on the benchmark graph's own path — service, database, schema, hub table — so
   * every run drills the same nodes. When that node is not clickable the map's first clickable
   * child stands in, and the drill then measures a different node, so the switch is logged.
   */
  private String drillTarget(final LineageMapPage map, final int level) {
    final String preferred = drillPath().get(level);
    final String target = map.drillableChildFqn(preferred);
    if (!preferred.equals(target)) {
      LOG.warn(
          "Drill level {} left the benchmark path: {} is not clickable, drilling {} instead",
          level,
          preferred,
          target);
    }
    return target;
  }

  private List<String> drillPath() {
    final LineageFocusPoints focus = graph.focusPoints();
    return List.of(focus.serviceFqn(), focus.databaseFqn(), focus.schemaFqn(), focus.hubTableFqn());
  }

  /** The post-check keeps the scenario honest: it must really have reached the FIELD band. */
  private void drillTableIntoFields(final DrillStart start) {
    drill(start);
    final String band = start.map().currentBand();
    if (!FIELD_BAND.equals(band)) {
      throw new IllegalStateException(
          "Drilling %s landed on band %s, not FIELD; the scenario would be mislabelled"
              .formatted(start.targetFqn(), band));
    }
  }

  /**
   * {@link #openDrilled}, then waits out the map's post-render work — the 300ms-debounced prefetch
   * of adjacent bands and the semantic-zoom cooldown — so the timed drill does not share the browser
   * and the server with it.
   */
  private LineageMapPage openSettled(final UiSession ui, final int levels) {
    return openDrilled(ui, levels).settle();
  }

  /** Opens the root scene and drills {@code levels} deep — the untimed setup of an interaction. */
  private LineageMapPage openDrilled(final UiSession ui, final int levels) {
    final LineageMapPage map = LineageMapPage.openPlatformScene(ui, LAYER_BAND);
    for (int level = 0; level < levels; level++) {
      drillIntoChild(map, level);
    }
    return map;
  }

  /**
   * Semantic zoom. Zoom-in drills into the node under the pointer, so it wheels over the benchmark
   * graph's own service, picked in setup the way the first drill picks it, and changes the focus as
   * well as the band. The suppression window is waited out in setup, outside the timed region — it
   * is the map's own cooldown, not its latency.
   */
  private void measureZoomInteractions(final UiSession ui) throws InterruptedException {
    measureInteraction(
        "semantic-zoom-in",
        iteration -> drillStart(ui, 0),
        start -> start.map().semanticZoomInto(start.targetFqn(), ASSET_BAND));
    measureInteraction(
        "semantic-zoom-out",
        iteration -> openDrilled(ui, 1).settle(),
        map -> map.semanticZoomOut(LAYER_BAND));
  }

  /**
   * The two interactions that do not necessarily reach the server. A band switch on an unchanged
   * focus is usually served by the map's own prefetch of adjacent bands, and fit-to-screen never
   * fetches at all — so both isolate client-side ELK layout cost from the API's. A regression here
   * is a layout regression, not a backend one.
   */
  private void measureViewInteractions(final UiSession ui) throws InterruptedException {
    measureInteraction(
        "band-switch-prefetched",
        iteration -> LineageMapPage.openPlatformScene(ui, ASSET_BAND).settle(),
        map -> map.switchBand(LAYER_BAND));
    measureInteraction(
        "fit-to-screen",
        iteration -> LineageMapPage.openPlatformScene(ui, ASSET_BAND),
        LineageMapPage::fitToScreen);
  }

  private <T extends AutoCloseable> void measureInteraction(
      final String name, final StagedSetup<T> setup, final StagedAction<T> action)
      throws InterruptedException {
    measureRecordingFailure(
        INTERACTION_PREFIX + name,
        interactionFailures,
        () ->
            LatencySampler.measureStaged(INTERACTION_WARMUPS, INTERACTION_SAMPLES, setup, action));
  }

  /**
   * Measures one scenario or interaction and records, rather than throws, a failure: one that the
   * server or the map cannot complete must not cost the nightly every measurement after it. The
   * test fails on any recorded failure once all have run. An interrupt still stops the run.
   */
  private void measureRecordingFailure(
      final String id, final Map<String, String> failures, final Measurement measurement)
      throws InterruptedException {
    try {
      latencies.put(id, measurement.measure());
      LOG.info("Measured {} -> {}", id, latencies.get(id));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw e;
    } catch (final Exception | AssertionError e) {
      failures.put(id, firstLine(e));
      LOG.warn("{} could not complete; measuring the rest", id, e);
    }
  }

  @FunctionalInterface
  private interface Measurement {
    Latency measure() throws Exception;
  }

  private static String firstLine(final Throwable error) {
    final String message = String.valueOf(error.getMessage());
    final int newline = message.indexOf('\n');
    return newline < 0 ? message : message.substring(0, newline);
  }

  private void assertInteractionsWithinBudget() {
    assertThat(interactionFailures)
        .as("interactions the map could not complete over %d assets", graph.tables())
        .isEmpty();
    latencies.entrySet().stream()
        .filter(entry -> entry.getKey().startsWith(INTERACTION_PREFIX))
        .forEach(
            entry ->
                assertThat(entry.getValue().p95Millis())
                    .as(
                        "%s p95 over %d assets / %d edges",
                        entry.getKey(), graph.tables(), graph.edges())
                    .isLessThan(INTERACTION_P95_LIMIT_MS));
  }

  // ---------------- scenarios ----------------

  private record Scenario(String id, BenchmarkInteraction interaction, long limitMillis) {}

  private List<Scenario> scenarios() {
    final List<Scenario> scenarios = new ArrayList<>();
    scenarios.addAll(rootScenarios());
    scenarios.addAll(focusedScenarios());
    scenarios.addAll(legacyScenarios());
    scenarios.addAll(otherLineageApiScenarios());
    scenarios.addAll(impactScenarios());
    return List.copyOf(scenarios);
  }

  /**
   * The unfocused scenes. {@code -warm} samples hit the shared root cache from the second request
   * on; {@code -cold} varies {@code size}, which is part of the cache key, so every sample pays the
   * full aggregation and root-asset fan-out.
   */
  private List<Scenario> rootScenarios() {
    return List.of(
        root("root-layer-warm", LineageBand.LAYER, iteration -> DEFAULT_SCENE_SIZE),
        root("root-asset-warm", LineageBand.ASSET, iteration -> DEFAULT_SCENE_SIZE),
        root("root-asset-cold", LineageBand.ASSET, iteration -> DEFAULT_SCENE_SIZE + iteration),
        root("root-asset-wide-cold", LineageBand.ASSET, iteration -> WIDE_SCENE_SIZE - iteration));
  }

  /**
   * One scene per level the map drills through, plus the two shapes whose cost differs most: a hub
   * node in the FIELD band (widest {@code _source} per hit) and the same hub at maximum depth.
   */
  private List<Scenario> focusedScenarios() {
    final LineageFocusPoints focus = graph.focusPoints();
    return List.of(
        focused(
            "focused-service-asset",
            focus.serviceFqn(),
            DATABASE_SERVICE_ENTITY_TYPE,
            LineageBand.ASSET,
            1),
        focused(
            "focused-database-asset",
            focus.databaseFqn(),
            DATABASE_ENTITY_TYPE,
            LineageBand.ASSET,
            1),
        focused(
            "focused-schema-asset",
            focus.schemaFqn(),
            DATABASE_SCHEMA_ENTITY_TYPE,
            LineageBand.ASSET,
            1),
        focused("focused-hub-asset", focus.hubTableFqn(), TABLE_ENTITY_TYPE, LineageBand.ASSET, 1),
        focused("focused-hub-field", focus.hubTableFqn(), TABLE_ENTITY_TYPE, LineageBand.FIELD, 1),
        focused(
            "focused-hub-asset-depth3",
            focus.hubTableFqn(),
            TABLE_ENTITY_TYPE,
            LineageBand.ASSET,
            3),
        focused(
            "focused-leaf-asset", focus.leafTableFqn(), TABLE_ENTITY_TYPE, LineageBand.ASSET, 1));
  }

  /**
   * The pre-#29204 endpoints over the same graph. This is the current-vs-previous axis: the scene
   * API caps depth at 3 and size at 1000, while these default both to 10000, so the comparison is
   * what a release-over-release benchmark is actually measuring.
   */
  private List<Scenario> legacyScenarios() {
    final String hubFqn = graph.focusPoints().hubTableFqn();
    return List.of(
        new Scenario(
            "legacy-get-lineage-depth3",
            iteration -> requestGet(SEARCH_LINEAGE_PATH, legacySearchRequest(hubFqn)),
            LEGACY_P95_LIMIT_MS),
        new Scenario(
            "legacy-entity-count-downstream",
            iteration -> requestGet(ENTITY_COUNT_LINEAGE_PATH, legacyEntityCountRequest(hubFqn)),
            LEGACY_P95_LIMIT_MS));
  }

  /**
   * The rest of the lineage read surface, over the same hub: the DB-backed entity lineage the
   * entity page and SDK use (an N+1 per record, capped at depth 3), the platform view, the paged
   * directional search, the pagination counts and a single edge. With the scene and the legacy
   * search above, every lineage read endpoint the UI calls has a p95 here.
   */
  private List<Scenario> otherLineageApiScenarios() {
    final String hubFqn = graph.focusPoints().hubTableFqn();
    final Supplier<String> hubEdgePath =
        onFirstUse(() -> LINEAGE_EDGE_PATH.formatted(hubFqn, firstDownstreamTableOf(hubFqn)));
    return List.of(
        otherApi("entity-lineage-by-fqn-depth1", ENTITY_LINEAGE_PATH + hubFqn, depths(1, 1)),
        otherApi("entity-lineage-by-fqn-depth3", ENTITY_LINEAGE_PATH + hubFqn, depths(3, 3)),
        otherApi(
            "platform-lineage-service",
            PLATFORM_LINEAGE_PATH,
            RequestOptions.builder()
                .queryParam("view", "service")
                .queryParam("includeDeleted", "false")
                .build()),
        otherApi(
            "lineage-downstream-depth3",
            DOWNSTREAM_LINEAGE_PATH,
            tableScoped(hubFqn)
                .queryParam("upstreamDepth", "0")
                .queryParam("downstreamDepth", "3")
                .build()),
        otherApi(
            "lineage-pagination-info",
            PAGINATION_INFO_PATH,
            tableScoped(hubFqn)
                .queryParam("upstreamDepth", "3")
                .queryParam("downstreamDepth", "3")
                .build()),
        new Scenario(
            "lineage-edge-by-name",
            iteration -> requestGet(hubEdgePath.get(), RequestOptions.builder().build()),
            OTHER_API_P95_LIMIT_MS));
  }

  /**
   * Impact analysis from the hub, as deep as its lineage goes: every asset, one column, the ways to
   * one asset, and the count behind the service views, made anew each time.
   */
  private List<Scenario> impactScenarios() {
    final String hubFqn = graph.focusPoints().hubTableFqn();
    final LineageRoot hub =
        new LineageRoot().withType(TABLE_ENTITY_TYPE).withFullyQualifiedName(hubFqn);
    final Supplier<LineageRoot> column =
        onFirstUse(
            () ->
                new LineageRoot()
                    .withType(TABLE_ENTITY_TYPE)
                    .withFullyQualifiedName(hubFqn)
                    .withColumns(List.of(firstColumnOf(hubFqn))));
    final Supplier<LineageRoot> consumer =
        onFirstUse(
            () ->
                new LineageRoot()
                    .withType(TABLE_ENTITY_TYPE)
                    .withFullyQualifiedName(firstDownstreamTableOf(hubFqn)));
    return List.of(
        impact("impact-hub-asset", IMPACT_PATH, () -> downstreamOf(hub)),
        impact("impact-hub-column", IMPACT_PATH, () -> downstreamOf(column.get())),
        impact(
            "impact-hub-paths",
            IMPACT_PATHS_PATH,
            () -> new LineagePathsRequest().withQuery(downstreamOf(hub)).withTo(consumer.get())),
        otherApi(
            "impact-service-overview",
            SERVICE_OVERVIEW_PATH,
            RequestOptions.builder().queryParam("refresh", "true").build()));
  }

  private Scenario impact(final String id, final String path, final Supplier<Object> question) {
    return new Scenario(
        id,
        iteration ->
            server
                .sdk()
                .getHttpClient()
                .executeForString(HttpMethod.POST, path, question.get(), null),
        OTHER_API_P95_LIMIT_MS);
  }

  private static LineageQuery downstreamOf(final LineageRoot root) {
    return new LineageQuery()
        .withRoots(List.of(root))
        .withDirection(LineageDirection.DOWNSTREAM)
        .withLimit(IMPACT_PAGE_SIZE);
  }

  private String firstColumnOf(final String tableFqn) {
    return readTree(
            server
                .sdk()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/tables/name/" + tableFqn + "?fields=columns", null, null))
        .at("/columns/0/fullyQualifiedName")
        .asText();
  }

  private Scenario otherApi(final String id, final String path, final RequestOptions options) {
    return new Scenario(id, iteration -> requestGet(path, options), OTHER_API_P95_LIMIT_MS);
  }

  private static RequestOptions depths(final int upstream, final int downstream) {
    return RequestOptions.builder()
        .queryParam("upstreamDepth", String.valueOf(upstream))
        .queryParam("downstreamDepth", String.valueOf(downstream))
        .build();
  }

  private static RequestOptions.Builder tableScoped(final String fqn) {
    return RequestOptions.builder()
        .queryParam("fqn", fqn)
        .queryParam("type", TABLE_ENTITY_TYPE)
        .queryParam("includeDeleted", "false");
  }

  /**
   * The first downstream table of {@code fqn}. Read from the server rather than from the edge plan,
   * because the loader tolerates failed edges. A table, because the edge path names both ends as
   * tables and a seeded hub also feeds ML models.
   */
  private String firstDownstreamTableOf(final String fqn) {
    final JsonNode lineage =
        readTree(
            server
                .sdk()
                .getHttpClient()
                .executeForString(HttpMethod.GET, ENTITY_LINEAGE_PATH + fqn, null, depths(0, 1)));
    final Map<String, JsonNode> nodesById = new HashMap<>();
    lineage.path("nodes").forEach(node -> nodesById.put(node.path("id").asText(), node));
    return StreamSupport.stream(lineage.path("downstreamEdges").spliterator(), false)
        .map(edge -> nodesById.get(edge.path("toEntity").asText()))
        .filter(node -> node != null && TABLE_ENTITY_TYPE.equals(node.path("type").asText()))
        .map(node -> node.path("fullyQualifiedName").asText())
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "Hub %s has no downstream table to benchmark an edge to".formatted(fqn)));
  }

  /**
   * Computes {@code value} on its first use and reuses it after, so a lookup a scenario needs runs
   * inside that scenario rather than while the list is built: if it fails, it fails only that
   * scenario. The first use falls in a warmup unless {@code jpw.lineage.warmups} is 0.
   */
  private static <T> Supplier<T> onFirstUse(final Supplier<T> value) {
    final AtomicReference<T> computed = new AtomicReference<>();
    return () -> {
      if (computed.get() == null) {
        computed.set(value.get());
      }
      return computed.get();
    };
  }

  private static JsonNode readTree(final String json) {
    try {
      return MAPPER.readTree(json);
    } catch (IOException e) {
      throw new IllegalStateException("Unreadable lineage response", e);
    }
  }

  private Scenario root(final String id, final LineageBand band, final IntUnaryOperator size) {
    return new Scenario(
        id,
        iteration ->
            requestScene(
                sceneRequest(band)
                    .queryParam("size", String.valueOf(size.applyAsInt(iteration)))
                    .build()),
        ROOT_SCENE_P95_LIMIT_MS);
  }

  private Scenario focused(
      final String id,
      final String focusFqn,
      final String entityType,
      final LineageBand band,
      final int depth) {
    return new Scenario(
        id,
        iteration -> requestScene(focusedRequest(focusFqn, entityType, band, depth)),
        FOCUSED_SCENE_P95_LIMIT_MS);
  }

  // ---------------- requests ----------------

  private static RequestOptions.Builder sceneRequest(final LineageBand band) {
    return RequestOptions.builder()
        .queryParam("lens", LineageLens.SERVICE.value())
        .queryParam("band", band.value())
        .queryParam("upstreamDepth", "1")
        .queryParam("downstreamDepth", "1")
        .queryParam("includeDeleted", "false");
  }

  private static RequestOptions focusedRequest(
      final String focusFqn, final String entityType, final LineageBand band, final int depth) {
    return RequestOptions.builder()
        .queryParam("focusFqn", focusFqn)
        .queryParam("entityType", entityType)
        .queryParam("lens", LineageLens.SERVICE.value())
        .queryParam("band", band.value())
        .queryParam("upstreamDepth", String.valueOf(depth))
        .queryParam("downstreamDepth", String.valueOf(depth))
        .queryParam("size", String.valueOf(DEFAULT_SCENE_SIZE))
        .queryParam("includeDeleted", "false")
        .build();
  }

  private static RequestOptions legacySearchRequest(final String fqn) {
    return RequestOptions.builder()
        .queryParam("fqn", fqn)
        .queryParam("upstreamDepth", "3")
        .queryParam("downstreamDepth", "3")
        .queryParam("includeDeleted", "false")
        .build();
  }

  private static RequestOptions legacyEntityCountRequest(final String fqn) {
    return RequestOptions.builder()
        .queryParam("fqn", fqn)
        .queryParam("direction", "Downstream")
        .queryParam("from", "0")
        .queryParam("size", String.valueOf(WIDE_SCENE_SIZE))
        .queryParam("includeDeleted", "false")
        .build();
  }

  private LineageScene requestScene(final RequestOptions options) throws IOException {
    final String response =
        server.sdk().getHttpClient().executeForString(HttpMethod.GET, SCENE_PATH, null, options);
    return MAPPER.readValue(response, LineageScene.class);
  }

  private void requestGet(final String path, final RequestOptions options) {
    server.sdk().getHttpClient().executeForString(HttpMethod.GET, path, null, options);
  }

  private void renderScene(final UiSession ui, final LineageFocusPoints focus) {
    final LineageMapPage map =
        LineageMapPage.openScene(
            ui, focus.hubTableFqn(), TABLE_ENTITY_TYPE, LineageBand.ASSET.value());
    counters.put("renderedNodeCount", map.renderedNodeCount());
    counters.put("navigationDurationMillis", map.navigationDurationMillis());
    map.close();
  }

  // ---------------- assertions, indexing, publishing ----------------

  private void assertWithinBudget(final List<Scenario> scenarios) {
    assertThat(scenarioFailures)
        .as("scenarios the server could not complete over %d assets", graph.tables())
        .isEmpty();
    for (final Scenario scenario : scenarios) {
      assertThat(latencies.get(scenario.id()).p95Millis())
          .as("%s p95 over %d assets / %d edges", scenario.id(), graph.tables(), graph.edges())
          .isLessThan(scenario.limitMillis());
    }
  }

  /**
   * Waits for this run's cohort — its tables, then its lineage — to be searchable. The scene API is
   * search-backed end to end, so measuring early benchmarks a partial graph and reports a
   * flattering number.
   *
   * <p>Both counts are scoped to the cohort's FQN prefix. The index is shared: in the nightly this
   * class runs right after a 50k-table reindex benchmark whose corpus is still being cascade-deleted,
   * so an index-wide count passes before a single table of this graph is indexed, and a
   * baseline-plus-delta count can never be met while that delete shrinks the baseline. Lineage gets
   * its own wait because the loader writes every table before any edge, and each edge lands later as
   * an entry in the downstream table's {@code upstreamLineage}.
   */
  private void awaitIndexed() {
    final SearchClient search = new SearchClient(server);
    final String tableAlias = new IndexAliasInspector(server).indexNameFor(Entity.TABLE);
    final String prefix = graph.cohortFqnPrefix();
    awaitAtLeast(
        "cohort tables indexed",
        () -> cohortTableCount(search, tableAlias, prefix),
        graph.tables());
    awaitAtLeast(
        "cohort lineage indexed",
        () -> cohortUpstreamEntryCount(search, tableAlias, prefix),
        graph.edges());
    assertCohortVisibleToSceneApi();
  }

  private static long cohortTableCount(
      final SearchClient search, final String tableAlias, final String prefix) {
    final ObjectNode body = MAPPER.createObjectNode();
    body.set("query", cohortQuery(prefix));
    return search.count(tableAlias, body.toString()).path("count").asLong();
  }

  /**
   * Total {@code upstreamLineage} entries across the cohort — one per edge, on the edge's downstream
   * table. A document count would not do: a table with three upstream edges is updated three times,
   * and counts as indexed after the first.
   */
  private static long cohortUpstreamEntryCount(
      final SearchClient search, final String tableAlias, final String prefix) {
    final ObjectNode body = MAPPER.createObjectNode();
    body.put("size", 0);
    body.set("query", cohortQuery(prefix));
    body.putObject("aggs")
        .putObject(UPSTREAM_ENTRIES_AGG)
        .putObject("value_count")
        .put("field", UPSTREAM_ENTRY_FIELD);
    return search
        .search(tableAlias, body.toString())
        .path("aggregations")
        .path(UPSTREAM_ENTRIES_AGG)
        .path("value")
        .asLong();
  }

  /** {@code fullyQualifiedName} carries a lowercase normalizer, so the prefix is lowercased. */
  private static ObjectNode cohortQuery(final String prefix) {
    final ObjectNode query = MAPPER.createObjectNode();
    query.putObject("prefix").put(FQN_FIELD, prefix.toLowerCase(Locale.ROOT));
    return query;
  }

  /** Reports the last observed count on timeout, so a stuck wait says how far it got. */
  private static void awaitAtLeast(
      final String what, final LongSupplier observed, final long expected) {
    final AtomicLong last = new AtomicLong(-1);
    try {
      Awaitility.await(what)
          .atMost(INDEXING_TIMEOUT)
          .pollInterval(Duration.ofSeconds(5))
          .ignoreExceptions()
          .until(
              () -> {
                last.set(observed.getAsLong());
                return last.get() >= expected;
              });
    } catch (final ConditionTimeoutException e) {
      throw new IllegalStateException(
          what + ": expected at least " + expected + ", last observed " + last.get(), e);
    }
  }

  /**
   * The index counts prove the documents are there; this proves the scene API's aggregations see
   * them. It checks for a <em>child</em> of the cohort's own service, because a focused service
   * scene also shows sibling services as context — any other service on the cluster would make a
   * bare "not empty" check pass.
   */
  private void assertCohortVisibleToSceneApi() {
    final String serviceFqn = graph.focusPoints().serviceFqn();
    Awaitility.await("cohort visible to the scene API")
        .atMost(INDEXING_TIMEOUT)
        .pollInterval(Duration.ofSeconds(5))
        .ignoreExceptions()
        .until(
            () ->
                requestScene(
                        focusedRequest(
                            serviceFqn, DATABASE_SERVICE_ENTITY_TYPE, LineageBand.ASSET, 1))
                    .getNodes()
                    .stream()
                    .map(LineageSceneNode::getFullyQualifiedName)
                    .anyMatch(fqn -> fqn != null && fqn.startsWith(serviceFqn + ".")));
  }

  private void recordGraphCounters() {
    counters.put("services", graph.services());
    counters.put("databases", graph.databases());
    counters.put("schemas", graph.schemas());
    counters.put("tables", graph.tables());
    counters.put("edges", graph.edges());
    counters.put("columnEdges", graph.columnEdges());
    if (!attached) {
      recordSeedThroughput();
    }
  }

  /** An attached graph was seeded by another process, so this run has no seeding speed to report. */
  private void recordSeedThroughput() {
    counters.put("seedTableMillis", graph.tableDuration().toMillis());
    counters.put("seedEdgeMillis", graph.edgeDuration().toMillis());
    counters.put("seedTablesPerSecond", graph.tablesPerSecond());
    counters.put("seedEdgesPerSecond", graph.edgesPerSecond());
  }

  private void publishMetrics() throws IOException {
    recordSceneShape();
    recordFailures();
    BenchmarkMetrics.publish(
        BenchmarkMetrics.report(server.sdk(), "lineage-scene-scale", params(), latencies, counters),
        "lineage-scene-scale-" + cohortTables() + ".json");
  }

  /**
   * A failed measurement has no latency, so the report lists it by name: without the list, the
   * nightly's trend gate would see a missing scenario rather than a failed one.
   */
  private void recordFailures() {
    counters.put("scenarioFailures", scenarioFailures.size());
    counters.put("failedScenarios", List.copyOf(scenarioFailures.keySet()));
    counters.put("interactionFailures", interactionFailures.size());
    counters.put("failedInteractions", List.copyOf(interactionFailures.keySet()));
  }

  /**
   * Records what the scene actually returned, so a p95 that improved because the response got
   * smaller is visible rather than celebrated. {@code sampled} is the server's own flag for "this
   * scene is a subset" — note it is also set when a child-lineage lookup hits its 15s timeout, so a
   * true reading needs both it and the node count.
   */
  private void recordSceneShape() {
    try {
      final LineageScene scene =
          requestScene(
              focusedRequest(
                  graph.focusPoints().hubTableFqn(), TABLE_ENTITY_TYPE, LineageBand.ASSET, 1));
      counters.put("focusedHubNodeCount", scene.getNodes().size());
      counters.put("focusedHubEdgeCount", scene.getEdges().size());
      counters.put("focusedHubHiddenNodeCount", scene.getHiddenNodeCount());
      counters.put("focusedHubSampled", scene.getSampled());
    } catch (final IOException e) {
      LOG.warn("Could not record scene shape; metrics will omit it", e);
    }
  }

  /** The requested size when this run seeds; the seeded graph's own size when attached. */
  private int cohortTables() {
    return attached ? graph.tables() : spec.tables();
  }

  private Map<String, Object> params() {
    final Map<String, Object> params = new LinkedHashMap<>();
    params.put("tables", cohortTables());
    params.put("edges", attached ? graph.edges() : spec.edges());
    params.put("graphSource", attached ? "seed-manifest" : "loader");
    params.putAll(attached ? seededGraphShape() : loaderSpec());
    params.put("warmups", WARMUPS);
    params.put("samples", SAMPLES);
    params.put("renderSamples", RENDER_SAMPLES);
    return params;
  }

  /** The loader's knobs; they describe the graph only when this run built it. */
  private Map<String, Object> loaderSpec() {
    final Map<String, Object> shape = new LinkedHashMap<>();
    shape.put("services", spec.services());
    shape.put("databasesPerService", spec.databasesPerService());
    shape.put("schemasPerDatabase", spec.schemasPerDatabase());
    shape.put("depth", spec.depth());
    shape.put("hubCount", spec.hubCount());
    shape.put("hubFanout", spec.hubFanout());
    shape.put("columnsPerTable", spec.columnsPerTable());
    shape.put("columnEdgeRatio", spec.columnEdgeRatio());
    shape.put("randomSeed", spec.randomSeed());
    return shape;
  }

  private Map<String, Object> seededGraphShape() {
    final Map<String, Object> shape = new LinkedHashMap<>();
    shape.put("cohortFqnPrefix", graph.cohortFqnPrefix());
    shape.put("services", graph.services());
    shape.put("databases", graph.databases());
    shape.put("schemas", graph.schemas());
    shape.put("columnEdges", graph.columnEdges());
    return shape;
  }
}
