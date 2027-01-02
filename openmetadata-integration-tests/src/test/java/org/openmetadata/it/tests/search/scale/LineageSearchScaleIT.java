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
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.combine;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.domainScope;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.graph;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.impact;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.options;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.page;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.quickFilter;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.revealFilter;
import static org.openmetadata.it.tests.search.scale.LineageUiRequests.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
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
import org.openmetadata.it.bench.BenchmarkMetrics;
import org.openmetadata.it.bench.Latency;
import org.openmetadata.it.bench.LatencySampler;
import org.openmetadata.it.factories.LineageFanoutLoader;
import org.openmetadata.it.factories.LineageFanoutPlan;
import org.openmetadata.it.factories.LineageFanoutPlan.Domain;
import org.openmetadata.it.factories.LineageFanoutPlan.EdgeCase;
import org.openmetadata.it.factories.LineageFanoutSpec;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.tests.search.scale.LineageUiRequests.Request;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.playwright.ui.UiSession;
import org.openmetadata.playwright.ui.UiSessionExtension;
import org.openmetadata.playwright.ui.pages.LineageMapPage;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The lineage graph's filters, filter options, search box and node reveal on one asset with a wide
 * lineage, shaped like a customer's {@code View_Dim_Countries} that broke at scale: 1,467 live consumers
 * one level down, about 6,500 to depth 3, 23 Looker views sharing one display name. Plus a root
 * with more children than the walk's per-level cap, a fan-in root, soft-deleted nodes, pipeline
 * edges and names that stress case folding.
 *
 * <p>Every request is built the way the UI builds it ({@link LineageUiRequests}) and sent as an
 * admin, as a plain non-admin, and as a user whose deny rule hides Tier3 assets.
 *
 * <ol>
 *   <li>{@link #lineageAnswersAreRight} — the answers: filters, options, search, reveal, paging,
 *       Impact Analysis and permissions against the plan the graph was seeded from.
 *   <li>{@link #lineageLatencyIsMeasured} — p50/p95 per scenario and user, published as {@code
 *       lineage-search-scale} for the nightly trend and its gate.
 *   <li>{@link #knownGapsAreClosed} — the behaviour we want and do not have yet; red until each is
 *       fixed. See the method for the list.
 *   <li>{@link #searchBoxShowsProgressAndTellsCopiesApart} — the search box in a browser (external
 *       mode only).
 * </ol>
 *
 * <p>Sizes are {@code -Djpw.lineageSearch.*} properties ({@link LineageFanoutSpec}); {@code
 * -Djpw.lineageSearch.scale=0.05} is the fast tier.
 */
@Tag("scale")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(OrderAnnotation.class)
class LineageSearchScaleIT {

  private static final Logger LOG = LoggerFactory.getLogger(LineageSearchScaleIT.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  static final String BENCHMARK_ID = "lineage-search-scale";

  private static final int WARMUPS = Integer.getInteger("jpw.lineageSearch.warmups", 2);
  private static final int SAMPLES = Integer.getInteger("jpw.lineageSearch.samples", 8);

  /** The deny-rule user's heavy requests take seconds each; fewer samples keep the class bounded. */
  private static final int SLOW_SAMPLES = Integer.getInteger("jpw.lineageSearch.slowSamples", 3);

  private static final int CONCURRENT_USERS =
      Integer.getInteger("jpw.lineageSearch.concurrentUsers", 10);

  /** A non-admin may pay at most this multiple of the admin's p95 for the same request... */
  private static final double NON_ADMIN_MAX_RATIO =
      Double.parseDouble(System.getProperty("jpw.lineageSearch.nonAdminMaxRatio", "2"));

  /** ...or this much on top of it, whichever is larger, so a 20 ms admin call is not a 40 ms budget. */
  private static final long NON_ADMIN_SLACK_MS =
      Long.getLong("jpw.lineageSearch.nonAdminSlackMs", 300);

  /**
   * No lineage request at this size may take longer at p95, for any user. The nightly trend gate
   * only catches a request that got slower than recent nights; this catches one that was slow from
   * the start, like the 3-4 s lineage search a customer met.
   */
  private static final long P95_CEILING_MS = Long.getLong("jpw.lineageSearch.p95CeilingMs", 2_000);

  private static final boolean SKIP_CLEANUP = Boolean.getBoolean("jpw.lineage.skipCleanup");
  private static final int PAGE = 50;
  private static final String T = Entity.TABLE;

  private static final String ADMIN = "admin";
  private static final String VIEWER = "viewer";
  private static final String RESTRICTED = "restricted";

  private final Map<String, Latency> latencies = new LinkedHashMap<>();
  private final Map<String, Object> counters = new LinkedHashMap<>();
  private final Map<String, String> measurementFailures = new LinkedHashMap<>();
  private final Map<String, OpenMetadataClient> clients = new LinkedHashMap<>();

  private ServerHandle server;
  private TestNamespace namespace;
  private LineageFanoutSpec spec;
  private LineageFanoutLoader.Graph graph;
  private LineageFanoutPlan plan;

  @BeforeAll
  void seed() {
    spec = LineageFanoutSpec.fromSystemProperties();
    server = OssTestServer.defaultHandle();
    namespace = new TestNamespace(getClass().getSimpleName());
    namespace.setMethodId("lineageSearch");
    graph = LineageFanoutLoader.load(server, spec, namespace);
    plan = graph.plan();
    counters.putAll(graph.counters());
    counters.put("liveDepth1", plan.liveDepth1().size());
    counters.put("lineageCaching", lineageCaching());
    clients.put(VIEWER, login(graph.viewer()));
    clients.put(RESTRICTED, login(graph.restricted()));
  }

  /** Publishes even when a test failed: a red night is the one whose numbers someone reads. */
  @AfterAll
  void publishThenCleanUp() throws IOException {
    if (plan != null) {
      final Map<String, Object> params = new LinkedHashMap<>();
      params.put("depth1Total", spec.depth1Total());
      params.put("depth2Tables", spec.depth2Tables());
      params.put("depth3Tables", spec.depth3Tables());
      params.put("wideRootChildren", spec.wideRootChildren());
      params.put("lookerCopies", spec.lookerCopies());
      params.put("samples", SAMPLES);
      BenchmarkMetrics.publish(
          BenchmarkMetrics.report(server.sdk(), BENCHMARK_ID, params, latencies, counters),
          BENCHMARK_ID + "-" + spec.depth1Total() + ".json");
    }
    if (SKIP_CLEANUP) {
      LOG.warn("jpw.lineage.skipCleanup=true — leaving the lineage search corpus on the cluster");
    } else if (namespace != null) {
      NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
    }
  }

  // ======================================================================================
  // 1. Answers
  // ======================================================================================

  @Test
  @Order(1)
  void lineageAnswersAreRight() {
    final List<String> wrong = new ArrayList<>();
    final String root = plan.root();
    final String looker = quickFilter("serviceType", "Looker");
    final Set<String> dataModels = plan.dataModels().keySet();

    check(
        wrong,
        graph.unindexedEdges().isEmpty(),
        "every lineage edge reaches the search index",
        "none missing",
        graph.unindexedEdges() + " edges missing by target type");
    final int dbParents =
        call(
                ADMIN,
                new Request(
                    "GET",
                    "/v1/lineage/table/name/" + plan.fanInRoot(),
                    Map.of("upstreamDepth", "1", "downstreamDepth", "0"),
                    null))
            .path("upstreamEdges")
            .size();
    final int graphParents =
        nonRoot(
                nodes(
                    call(ADMIN, graph(plan.fanInRoot(), T, 1, 0, spec.fanInParents() + 10, null))),
                plan.fanInRoot())
            .size();
    check(
        wrong,
        graphParents == dbParents && dbParents == spec.fanInParents(),
        "the lineage graph shows every parent of a node fed by "
            + spec.fanInParents()
            + " tables at once, as the database stores them",
        dbParents + " (database)",
        graphParents + " (search-backed graph)");

    final Set<String> lookerPage =
        nonRoot(nodes(call(ADMIN, graph(root, T, 1, 1, PAGE, looker))), root);
    check(
        wrong,
        lookerPage.equals(dataModels),
        "the Looker filter keeps every data model one level down and nothing else",
        dataModels,
        lookerPage);

    final Map<String, Long> serviceTypes =
        buckets(call(ADMIN, options(root, T, 1, 1, "serviceType", null, null)));
    check(
        wrong,
        Long.valueOf(dataModels.size()).equals(bucket(serviceTypes, "Looker")),
        "the Service Type options count every Looker data model",
        dataModels.size(),
        serviceTypes);

    final String lookerInDomain =
        combine(
            looker,
            quickFilter(
                "domains.displayName.keyword", graph.domainLabel(Domain.BUSINESS_APPLICATION)));
    final Set<String> domainPage =
        nonRoot(nodes(call(ADMIN, graph(root, T, 1, 1, PAGE, lookerInDomain))), root);
    final Set<String> lookerInBusinessApplication =
        dataModels.stream()
            .filter(fqn -> plan.governanceOf(fqn).domain() == Domain.BUSINESS_APPLICATION)
            .collect(Collectors.toSet());
    check(
        wrong,
        domainPage.equals(lookerInBusinessApplication),
        "Looker + Business Application keeps exactly the Looker data models in that domain",
        lookerInBusinessApplication,
        domainPage);

    final List<String> copies =
        matches(
            call(ADMIN, search(root, T, 1, 1, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, null)));
    check(
        wrong,
        plan.lookerCopies().containsAll(copies)
            && copies.size() == Math.min(LineageUiRequests.SEARCH_SIZE, plan.lookerCopies().size()),
        "searching the Looker view's name finds only its copies, as many as the search returns",
        plan.lookerCopies().size(),
        copies);
    final List<String> typo =
        matches(call(ADMIN, search(root, T, 1, 1, "view_dim_countires", null)));
    check(wrong, typo.isEmpty(), "a misspelt name matches nothing", "[]", typo);
    final List<String> sameName =
        matches(call(ADMIN, search(root, T, 1, 1, LineageFanoutPlan.SAME_NAME, null)));
    check(
        wrong,
        Set.copyOf(sameName).equals(Set.copyOf(plan.sameNameTables())),
        "a name shared by three schemas finds all three",
        plan.sameNameTables(),
        sameName);
    for (final EdgeCase edgeCase : LineageFanoutPlan.EDGE_CASES) {
      final String fqn = plan.edgeCaseTables().get(LineageFanoutPlan.EDGE_CASES.indexOf(edgeCase));
      for (final String text : edgeCase.searches()) {
        final List<String> found = matches(call(ADMIN, search(root, T, 1, 1, text, null)));
        check(
            wrong,
            found.contains(fqn),
            "searching '"
                + text
                + "' finds '"
                + edgeCase.displayName()
                + "' as the search engine's case folding would",
            fqn,
            found);
      }
      final Set<String> revealed =
          nodes(call(ADMIN, graph(root, T, 1, 1, PAGE, revealFilter(null, fqn))));
      check(
          wrong,
          revealed.contains(fqn),
          "revealing '" + edgeCase.displayName() + "' draws it",
          fqn,
          revealed);
    }

    final String deep = plan.depth3Sample();
    final JsonNode revealDeep = call(ADMIN, graph(root, T, 3, 3, PAGE, revealFilter(null, deep)));
    check(
        wrong,
        nodes(revealDeep).contains(deep)
            && edgeTargets(revealDeep).contains(deep)
            && nodes(revealDeep).size() >= 4,
        "revealing a depth-3 node draws it with its path to the root",
        deep,
        nodes(revealDeep));

    final String gone = plan.softDeleted().get(0);
    check(
        wrong,
        !nodes(call(ADMIN, graph(root, T, 1, 1, PAGE, revealFilter(null, gone)))).contains(gone),
        "a soft-deleted node cannot be revealed",
        gone,
        "revealed");
    final String goneName = gone.substring(gone.lastIndexOf('.') + 1);
    check(
        wrong,
        !matches(call(ADMIN, search(root, T, 1, 1, goneName, null))).contains(gone),
        "a soft-deleted node is not a search match",
        gone,
        "matched");

    final Set<String> allPages = pageThrough(null, null);
    check(
        wrong,
        allPages.equals(plan.liveDepth1()),
        "Load more reaches every live node one level down, once",
        plan.liveDepth1().size(),
        allPages.size());
    final Set<String> bigQuery =
        plan.liveDepth1().stream()
            .filter(plan.tables()::containsKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    final Set<String> filteredPages = pageThrough(quickFilter("serviceType", "BigQuery"), root);
    check(
        wrong,
        filteredPages.equals(bigQuery),
        "filtered Load more reaches every BigQuery node one level down, once",
        bigQuery.size(),
        filteredPages.size());

    final List<Set<String>> levels = plan.downstreamByDepth(root, 3);
    final JsonNode depthInfo =
        call(ADMIN, impact(root, T, 3, 0, PAGE, null))
            .path("paginationInfo")
            .path("downstreamDepthInfo");
    for (int depth = 1; depth <= 3; depth++) {
      final long counted = depthCount(depthInfo, depth);
      check(
          wrong,
          counted == levels.get(depth - 1).size(),
          "Impact Analysis counts every node first reached at depth " + depth,
          levels.get(depth - 1).size(),
          counted);
    }

    final Set<String> carried =
        plan.edges().stream()
            .filter(LineageFanoutPlan.PlannedEdge::carried)
            .map(LineageFanoutPlan.PlannedEdge::toFqn)
            .filter(fqn -> !plan.softDeleted().contains(fqn))
            .collect(Collectors.toSet());
    final Set<String> viaPipeline =
        nonRoot(
            nodes(call(ADMIN, graph(plan.pipeline(), Entity.PIPELINE, 1, 1, PAGE, null))),
            plan.pipeline());
    viaPipeline.remove(root);
    check(
        wrong,
        !viaPipeline.isEmpty() && carried.containsAll(viaPipeline),
        "a pipeline's lineage holds only the tables it carries edges into",
        carried.size(),
        viaPipeline);

    checkRestrictedSeesNoTier3(wrong, root);
    for (final Request request :
        List.of(
            graph(root, T, 1, 1, PAGE, looker),
            search(root, T, 1, 1, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, null))) {
      check(
          wrong,
          answer(call(VIEWER, request)).equals(answer(call(ADMIN, request))),
          "a plain non-admin gets the admin's answer to " + request.path(),
          "same",
          "different");
    }

    assertThat(wrong)
        .as("lineage answers on %d nodes one level down", plan.liveDepth1().size())
        .isEmpty();
  }

  private void checkRestrictedSeesNoTier3(final List<String> wrong, final String root) {
    final List<Request> requests =
        List.of(
            graph(root, T, 1, 1, PAGE, null),
            graph(
                root,
                T,
                3,
                3,
                PAGE,
                quickFilter("domains.displayName.keyword", graph.domainLabel(Domain.FINANCE))),
            search(root, T, 3, 3, "countries", null));
    for (final Request request : requests) {
      final JsonNode response = call(RESTRICTED, request);
      final Set<String> seen = new HashSet<>(nodes(response));
      seen.addAll(matches(response));
      final List<String> leaked = seen.stream().filter(plan::hiddenFromRestricted).toList();
      check(
          wrong,
          leaked.isEmpty(),
          "the deny-Tier3 user sees no Tier3 node via " + request.path(),
          "[]",
          leaked);
    }
    final Map<String, Long> tiersAsRestricted =
        buckets(call(RESTRICTED, options(root, T, 1, 1, "tier.tagFQN", null, null)));
    final Map<String, Long> tiersAsAdmin =
        buckets(call(ADMIN, options(root, T, 1, 1, "tier.tagFQN", null, null)));
    check(
        wrong,
        bucket(tiersAsAdmin, LineageFanoutPlan.TIER_HIDDEN_FROM_RESTRICTED) != null
            && bucket(tiersAsRestricted, LineageFanoutPlan.TIER_HIDDEN_FROM_RESTRICTED) == null,
        "the Tier options list Tier3 for the admin and not for the deny-Tier3 user",
        tiersAsAdmin,
        tiersAsRestricted);
  }

  /** Every page of the root's direct downstream, the way the UI's Load more walks it. */
  private Set<String> pageThrough(final String queryFilter, final String parentFqn) {
    final Set<String> seen = new LinkedHashSet<>();
    final int expected = plan.liveDepth1().size();
    for (int from = 0; from <= expected + PAGE; from += PAGE) {
      final Set<String> page =
          nonRoot(
              nodes(
                  call(
                      ADMIN,
                      page(
                          plan.root(), T, 0, 1, PAGE, queryFilter, from, parentFqn, "Downstream"))),
              plan.root());
      if (page.isEmpty()) {
        break;
      }
      seen.addAll(page);
    }
    return seen;
  }

  // ======================================================================================
  // 2. Latency
  // ======================================================================================

  @Test
  @Order(2)
  void lineageLatencyIsMeasured() throws Exception {
    for (final Scenario scenario : scenarios()) {
      for (final String user : scenario.users()) {
        measure(user + "/" + scenario.id(), user, scenario.request());
      }
    }
    measureConcurrentSearchSessions();
    assertThat(measurementFailures).as("lineage requests that failed while measured").isEmpty();
  }

  private record Scenario(String id, Request request, List<String> users) {}

  private List<Scenario> scenarios() {
    final String root = plan.root();
    final String looker = quickFilter("serviceType", "Looker");
    final String finance =
        quickFilter("domains.displayName.keyword", graph.domainLabel(Domain.FINANCE));
    final String tier2 = quickFilter("tier.tagFQN", "Tier.Tier2");
    final List<String> admin = List.of(ADMIN);
    final List<String> everyone = List.of(ADMIN, VIEWER, RESTRICTED);
    final List<Scenario> s = new ArrayList<>();
    for (final int[] depth : new int[][] {{1, 1}, {2, 2}, {3, 3}}) {
      s.add(
          new Scenario(
              "graph.unfiltered.u" + depth[0] + "d" + depth[1] + ".n50",
              graph(root, T, depth[0], depth[1], PAGE, null),
              depth[0] == 1 ? everyone : admin));
    }
    s.add(new Scenario("graph.unfiltered.u1d1.n500", graph(root, T, 1, 1, 500, null), admin));
    s.add(new Scenario("graph.unfiltered.u1d1.n1500", graph(root, T, 1, 1, 1500, null), admin));
    s.add(
        new Scenario(
            "loadmore.from50", page(root, T, 0, 1, PAGE, null, 50, null, "Downstream"), admin));
    s.add(
        new Scenario(
            "loadmore.from1400", page(root, T, 0, 1, PAGE, null, 1400, null, "Downstream"), admin));
    s.add(new Scenario("graph.filtered.looker.u1d1", graph(root, T, 1, 1, PAGE, looker), everyone));
    s.add(new Scenario("graph.filtered.looker.u3d3", graph(root, T, 3, 3, PAGE, looker), admin));
    s.add(new Scenario("graph.filtered.finance.u1d1", graph(root, T, 1, 1, PAGE, finance), admin));
    s.add(
        new Scenario("graph.filtered.finance.u3d3", graph(root, T, 3, 3, PAGE, finance), everyone));
    s.add(new Scenario("graph.filtered.tier2.u3d3", graph(root, T, 3, 3, PAGE, tier2), admin));
    s.add(
        new Scenario(
            "graph.filtered.owner.u1d1",
            graph(root, T, 1, 1, PAGE, quickFilter("ownerDisplayName", graph.ownerLabels().get(3))),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.pii.u1d1",
            graph(root, T, 1, 1, PAGE, quickFilter("tags.tagFQN", LineageFanoutPlan.PII_TAG)),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.glossary.u1d1",
            graph(root, T, 1, 1, PAGE, quickFilter("glossaryTags", graph.termFqn("Payment"))),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.schema.u1d1",
            graph(
                root,
                T,
                1,
                1,
                PAGE,
                quickFilter("databaseSchema.displayName.keyword", "FIN_Marts")),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.column.u1d1",
            graph(root, T, 1, 1, PAGE, quickFilter("columns.name.keyword", "risk_level")),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.activeDomain.u1d1",
            graph(root, T, 1, 1, PAGE, domainScope(graph.domainFqn(Domain.FINANCE))),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.wideRoot.d1",
            graph(
                plan.wideRoot(),
                T,
                0,
                1,
                PAGE,
                quickFilter("domains.displayName.keyword", graph.domainLabel(Domain.RISK))),
            admin));
    s.add(
        new Scenario(
            "graph.filtered.fanIn.u1", graph(plan.fanInRoot(), T, 1, 0, PAGE, finance), admin));
    s.add(
        new Scenario(
            "graph.pipeline.d1", graph(plan.pipeline(), Entity.PIPELINE, 1, 1, PAGE, null), admin));
    s.add(
        new Scenario(
            "loadmore.filtered.bigquery.from50",
            page(
                root,
                T,
                0,
                1,
                PAGE,
                quickFilter("serviceType", "BigQuery"),
                50,
                root,
                "Downstream"),
            admin));
    for (final String field :
        List.of(
            "domains.displayName.keyword",
            "ownerDisplayName",
            "tags.tagFQN",
            "tier.tagFQN",
            "serviceType",
            "columns.name.keyword",
            "glossaryTags",
            "databaseSchema.displayName.keyword")) {
      final String name =
          field.substring(0, field.contains(".") ? field.indexOf('.') : field.length());
      s.add(
          new Scenario(
              "options." + name + ".u1d1",
              options(root, T, 1, 1, field, null, null),
              "serviceType".equals(field) ? everyone : admin));
    }
    s.add(
        new Scenario(
            "options.serviceType.u3d3", options(root, T, 3, 3, "serviceType", null, null), admin));
    s.add(
        new Scenario(
            "options.columns.typed.u1d1",
            options(root, T, 1, 1, "columns.name.keyword", "risk", null),
            admin));
    s.add(
        new Scenario(
            "options.serviceType.wideRoot",
            options(plan.wideRoot(), T, 0, 1, "serviceType", null, null),
            admin));
    s.add(
        new Scenario(
            "search.copies.u1d1",
            search(root, T, 1, 1, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, null),
            everyone));
    s.add(
        new Scenario(
            "search.copies.u3d3",
            search(root, T, 3, 3, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, null),
            admin));
    s.add(
        new Scenario("search.typo.u3d3", search(root, T, 3, 3, "view_dim_countires", null), admin));
    s.add(new Scenario("search.twoChars.u1d1", search(root, T, 1, 1, "vi", null), admin));
    s.add(
        new Scenario("search.countries.u3d3", search(root, T, 3, 3, "countries", null), everyone));
    s.add(
        new Scenario(
            "search.withLookerFilter.u1d1",
            search(root, T, 1, 1, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, looker),
            admin));
    s.add(
        new Scenario(
            "search.wideRoot.d1", search(plan.wideRoot(), T, 0, 1, "cal_consumer_0", null), admin));
    s.add(
        new Scenario(
            "reveal.looker.u1d1",
            graph(root, T, 1, 1, PAGE, revealFilter(null, plan.lookerCopies().get(0))),
            everyone));
    s.add(
        new Scenario(
            "reveal.depth2.u2d2",
            graph(root, T, 2, 2, PAGE, revealFilter(null, plan.depth2Sample())),
            admin));
    s.add(
        new Scenario(
            "reveal.depth3.u3d3",
            graph(root, T, 3, 3, PAGE, revealFilter(null, plan.depth3Sample())),
            admin));
    s.add(
        new Scenario(
            "reveal.withLookerFilter.u1d1",
            graph(root, T, 1, 1, PAGE, revealFilter(looker, plan.lookerCopies().get(0))),
            admin));
    for (final int depth : new int[] {1, 2, 3}) {
      s.add(
          new Scenario(
              "impact.d" + depth,
              impact(root, T, depth, 0, PAGE, null),
              depth == 2 ? everyone : admin));
    }
    s.add(new Scenario("impact.d1.looker", impact(root, T, 1, 0, PAGE, looker), admin));
    return s;
  }

  private void measure(final String id, final String user, final Request request)
      throws InterruptedException {
    final int samples = RESTRICTED.equals(user) ? SLOW_SAMPLES : SAMPLES;
    final int warmups = RESTRICTED.equals(user) ? 1 : WARMUPS;
    try {
      counters.put("bytes/" + id, raw(user, request).length());
      latencies.put(id, LatencySampler.measure(warmups, samples, iteration -> raw(user, request)));
      LOG.info("{} -> {}", id, latencies.get(id));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw e;
    } catch (final Exception | AssertionError e) {
      measurementFailures.put(id, String.valueOf(e.getMessage()).lines().findFirst().orElse(""));
      LOG.warn("{} failed; measuring the rest", id, e);
    }
  }

  /** Users typing into the search box at once: three debounced searches, then a reveal. */
  private void measureConcurrentSearchSessions() throws Exception {
    final String root = plan.root();
    final List<Request> session =
        List.of(
            search(root, T, 1, 1, "vi", null),
            search(root, T, 1, 1, "view_dim", null),
            search(root, T, 1, 1, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, null),
            graph(root, T, 1, 1, PAGE, revealFilter(null, plan.lookerCopies().get(0))));
    final ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_USERS);
    try {
      final List<Future<List<Long>>> users = new ArrayList<>();
      for (int user = 0; user < CONCURRENT_USERS; user++) {
        users.add(
            pool.submit(
                () -> {
                  final List<Long> took = new ArrayList<>();
                  for (int round = 0; round < 3; round++) {
                    for (final Request request : session) {
                      final long started = System.nanoTime();
                      raw(ADMIN, request);
                      took.add((System.nanoTime() - started) / 1_000_000);
                    }
                  }
                  return took;
                }));
      }
      final List<Long> all = new ArrayList<>();
      for (final Future<List<Long>> user : users) {
        all.addAll(user.get());
      }
      latencies.put(ADMIN + "/concurrent" + CONCURRENT_USERS + ".searchSession", latencyOf(all));
    } finally {
      pool.shutdownNow();
    }
  }

  private static Latency latencyOf(final List<Long> millis) {
    final List<Long> sorted = millis.stream().sorted().toList();
    final double mean = sorted.stream().mapToLong(Long::longValue).average().orElse(0);
    return new Latency(
        rank(sorted, 50),
        rank(sorted, 95),
        rank(sorted, 99),
        sorted.get(sorted.size() - 1),
        mean,
        sorted.size(),
        0);
  }

  private static long rank(final List<Long> sorted, final int percentile) {
    final int index = (int) Math.ceil(percentile / 100.0 * sorted.size()) - 1;
    return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
  }

  // ======================================================================================
  // 3. Targets not met yet
  // ======================================================================================

  /**
   * What we want and do not have, asserted now so the nightly stays red until each is fixed:
   *
   * <ul>
   *   <li>search returns every match, not the first 20 (23 Looker copies today show 20);
   *   <li>a node past the walk's 10,000-per-level cap is found by search, filter and reveal;
   *   <li>the first unfiltered page of a level shows at least one node of every service in it (all
   *       Looker views sit outside it today);
   *   <li>a non-admin, with or without a row-level deny rule, pays at most {@code
   *       nonAdminMaxRatio} times the admin's p95 (or {@code nonAdminSlackMs} more);
   *   <li>every measured request, for every user, answers within {@code p95CeilingMs}.
   * </ul>
   */
  @Test
  @Order(3)
  void knownGapsAreClosed() {
    final List<String> open = new ArrayList<>();
    final String root = plan.root();

    final List<String> copies =
        matches(
            call(ADMIN, search(root, T, 1, 1, LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME, null)));
    check(
        open,
        copies.size() == plan.lookerCopies().size(),
        "search returns all " + plan.lookerCopies().size() + " Looker copies",
        plan.lookerCopies().size(),
        copies.size());

    if (spec.wideRootCrossesWalkCap()) {
      final String hit = plan.wideHit();
      final String hitName = hit.substring(hit.lastIndexOf('.') + 1);
      check(
          open,
          matches(call(ADMIN, search(plan.wideRoot(), T, 0, 1, hitName, null))).contains(hit),
          "search finds a node past the 10,000-per-level cap",
          hit,
          "not found");
      check(
          open,
          nodes(
                  call(
                      ADMIN,
                      graph(
                          plan.wideRoot(),
                          T,
                          0,
                          1,
                          PAGE,
                          quickFilter(
                              "glossaryTags", graph.termFqn(LineageFanoutPlan.WIDE_HIT_TERM)))))
              .contains(hit),
          "a filter keeps a node past the 10,000-per-level cap",
          hit,
          "not kept");
      check(
          open,
          nodes(call(ADMIN, graph(plan.wideRoot(), T, 0, 1, PAGE, revealFilter(null, hit))))
              .contains(hit),
          "reveal draws a node past the 10,000-per-level cap",
          hit,
          "not drawn");
    } else {
      LOG.info(
          "Wide root has {} children, under the walk cap: cap checks skipped",
          spec.wideRootChildren());
    }

    final Set<String> firstPage = nodes(call(ADMIN, graph(root, T, 1, 1, PAGE, null)));
    check(
        open,
        firstPage.stream().anyMatch(plan.dataModels()::containsKey),
        "the first unfiltered page of a level shows every service in it (Looker included)",
        "a Looker data model",
        "none of " + plan.dataModels().size());

    for (final Map.Entry<String, Latency> entry : latencies.entrySet()) {
      final String id = entry.getKey();
      if (id.startsWith(ADMIN + "/")) {
        continue;
      }
      final Latency adminLatency = latencies.get(ADMIN + id.substring(id.indexOf('/')));
      if (adminLatency == null) {
        continue;
      }
      final long budget =
          Math.max(
              (long) (adminLatency.p95Millis() * NON_ADMIN_MAX_RATIO),
              adminLatency.p95Millis() + NON_ADMIN_SLACK_MS);
      check(
          open,
          entry.getValue().p95Millis() <= budget,
          id + " p95 within " + NON_ADMIN_MAX_RATIO + "x the admin's",
          budget + " ms",
          entry.getValue().p95Millis() + " ms (admin " + adminLatency.p95Millis() + " ms)");
    }

    latencies.forEach(
        (id, latency) ->
            check(
                open,
                latency.p95Millis() <= P95_CEILING_MS,
                id + " p95 within " + P95_CEILING_MS + " ms",
                P95_CEILING_MS + " ms",
                latency.p95Millis() + " ms"));

    assertThat(open)
        .as("lineage targets not met yet (expected red until each gap is fixed)")
        .isEmpty();
  }

  // ======================================================================================
  // 4. The search box in a browser
  // ======================================================================================

  /**
   * The search box while the server searches the whole lineage: it must show progress, never "No
   * data", until the matches arrive; and copies that share a name must read differently.
   */
  @Test
  @Order(4)
  @EnabledIf("org.openmetadata.it.util.OssTestServer#isExternalMode")
  @ExtendWith(UiSessionExtension.class)
  void searchBoxShowsProgressAndTellsCopiesApart(final UiSession ui) {
    LineageMapPage.suppressOnboarding(ui);
    final List<String> open = new ArrayList<>();
    final String target = plan.lookerCopies().get(0);
    final Page page = ui.newPage();
    try {
      page.navigate(ui.uiUrl("/table/" + plan.root() + "/lineage"));
      page.locator("[data-testid='lineage-node-" + plan.root() + "']")
          .first()
          .waitFor(new Locator.WaitForOptions().setTimeout(120_000));
      // The test ids are shared by the react-aria box (main, 2.1) and the antd one (2.0).
      final Locator input = page.locator("[data-testid='lineage-search'] input").first();
      input.click();
      input.pressSequentially(
          LineageFanoutPlan.LOOKER_VIEW_DISPLAY_NAME,
          new Locator.PressSequentiallyOptions().setDelay(90));
      final long typed = System.nanoTime();
      boolean noDataFirst = false;
      long matchedAfter = -1;
      while (System.nanoTime() - typed < Duration.ofSeconds(60).toNanos()) {
        if (page.locator("[data-testid='option-" + target + "']").count() > 0) {
          matchedAfter = (System.nanoTime() - typed) / 1_000_000;
          break;
        }
        noDataFirst |= page.locator("[data-testid='lineage-search-no-results']").count() > 0;
        page.waitForTimeout(15);
      }
      check(open, matchedAfter >= 0, "the search box shows the match", target, "nothing in 60 s");
      check(
          open,
          !noDataFirst,
          "the search box never says No data while the search runs",
          "progress",
          "No data");
      final List<String> optionTexts = new ArrayList<>();
      for (final String copy : plan.lookerCopies()) {
        final Locator option = page.locator("[data-testid='option-" + copy + "']");
        if (option.count() > 0) {
          optionTexts.add(
              option
                  .first()
                  .locator(
                      "xpath=ancestor-or-self::*[@role='option' or contains(@class,'ant-select-item-option')][1]")
                  .innerText());
        }
      }
      check(
          open,
          Set.copyOf(optionTexts).size() == optionTexts.size(),
          "copies that share a name read differently",
          optionTexts.size() + " distinct",
          Set.copyOf(optionTexts).size() + " distinct");
      if (matchedAfter >= 0) {
        latencies.put("ui/searchToMatch", latencyOf(List.of(matchedAfter)));
        final long clicked = System.nanoTime();
        page.locator("[data-testid='option-" + target + "']").first().click();
        page.locator("[data-testid='lineage-node-" + target + "']")
            .first()
            .waitFor(new Locator.WaitForOptions().setTimeout(60_000));
        page.locator("[data-testid='entity-summary-panel-container']")
            .first()
            .waitFor(new Locator.WaitForOptions().setTimeout(60_000));
        latencies.put(
            "ui/revealToPanel", latencyOf(List.of((System.nanoTime() - clicked) / 1_000_000)));
      }
    } finally {
      page.close();
    }
    assertThat(open).as("lineage search box").isEmpty();
  }

  // ======================================================================================
  // Requests and answers
  // ======================================================================================

  private JsonNode call(final String user, final Request request) {
    try {
      return MAPPER.readTree(raw(user, request));
    } catch (final IOException e) {
      throw new IllegalStateException(request.path() + " returned unreadable JSON", e);
    }
  }

  private String raw(final String user, final Request request) {
    final RequestOptions.Builder options = RequestOptions.builder();
    request.query().forEach(options::queryParam);
    return client(user)
        .getHttpClient()
        .executeForString(
            HttpMethod.valueOf(request.method()), request.path(), request.body(), options.build());
  }

  /** The admin goes through the server handle each time: in external mode its token is refreshed. */
  private OpenMetadataClient client(final String user) {
    return ADMIN.equals(user) ? server.sdk() : clients.get(user);
  }

  /** Basic login, which works against the embedded server and the nightly cluster alike. */
  private static OpenMetadataClient login(final LineageFanoutLoader.Login user) {
    final String body =
        MAPPER
            .createObjectNode()
            .put("email", user.email())
            .put(
                "password",
                Base64.getEncoder()
                    .encodeToString(user.password().getBytes(StandardCharsets.UTF_8)))
            .toString();
    try {
      final HttpResponse<String> response =
          HttpClient.newBuilder()
              .version(HttpClient.Version.HTTP_1_1)
              .build()
              .send(
                  HttpRequest.newBuilder(URI.create(SdkClients.baseUrl() + "/v1/users/login"))
                      .header("Content-Type", "application/json")
                      .POST(HttpRequest.BodyPublishers.ofString(body))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode())
          .as("login as %s: %s", user.email(), response.body())
          .isEqualTo(200);
      final String token = MAPPER.readTree(response.body()).path("accessToken").asText();
      return new OpenMetadataClient(
          OpenMetadataConfig.builder()
              .serverUrl(SdkClients.baseUrl())
              .accessToken(token)
              .readTimeout(300_000)
              .writeTimeout(300_000)
              .build());
    } catch (final IOException e) {
      throw new IllegalStateException("login as " + user.email() + " failed", e);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted logging in", e);
    }
  }

  private String lineageCaching() {
    try {
      final JsonNode setting =
          MAPPER.readTree(
              server
                  .sdk()
                  .getHttpClient()
                  .executeForString(HttpMethod.GET, "/v1/system/settings/lineageSettings", null));
      final JsonNode caching =
          setting.path("config_value").path("graphPerformanceConfig").path("enableCaching");
      return caching.isMissingNode() ? "unset (code default)" : caching.asText();
    } catch (final IOException | RuntimeException e) {
      return "unknown";
    }
  }

  private static Set<String> nodes(final JsonNode response) {
    final Set<String> fqns = new LinkedHashSet<>();
    response.path("nodes").fieldNames().forEachRemaining(fqns::add);
    return fqns;
  }

  private static Set<String> nonRoot(final Set<String> nodes, final String root) {
    final Set<String> rest = new LinkedHashSet<>(nodes);
    rest.remove(root);
    return rest;
  }

  private static Set<String> edgeTargets(final JsonNode response) {
    final Set<String> targets = new HashSet<>();
    response
        .path("downstreamEdges")
        .forEach(edge -> targets.add(edge.path("toEntity").path("fullyQualifiedName").asText()));
    return targets;
  }

  /** The search box's matches: one top hit per FQN bucket. */
  private static List<String> matches(final JsonNode response) {
    final List<String> fqns = new ArrayList<>();
    response
        .path("aggregations")
        .forEach(
            aggregation ->
                aggregation
                    .path("buckets")
                    .forEach(
                        bucket -> {
                          final JsonNode source =
                              bucket
                                  .path("top_hits#top")
                                  .path("hits")
                                  .path("hits")
                                  .path(0)
                                  .path("_source");
                          if (source.has("fullyQualifiedName")) {
                            fqns.add(source.path("fullyQualifiedName").asText());
                          }
                        }));
    return fqns;
  }

  private static Map<String, Long> buckets(final JsonNode response) {
    final Map<String, Long> counts = new LinkedHashMap<>();
    response
        .path("aggregations")
        .forEach(
            aggregation ->
                aggregation
                    .path("buckets")
                    .forEach(
                        bucket ->
                            counts.put(
                                bucket.path("key").asText(), bucket.path("doc_count").asLong())));
    return counts;
  }

  private static Long bucket(final Map<String, Long> buckets, final String key) {
    return buckets.entrySet().stream()
        .filter(entry -> entry.getKey().equalsIgnoreCase(key))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  private static long depthCount(final JsonNode depthInfo, final int depth) {
    for (final JsonNode level : depthInfo) {
      if (level.path("depth").asInt() == depth) {
        return level.path("entityCount").asLong();
      }
    }
    return 0;
  }

  /** What must match between two users: nodes and edges, or search matches. */
  private static Object answer(final JsonNode response) {
    return response.has("aggregations")
        ? Set.copyOf(matches(response))
        : List.of(nodes(response), edgeTargets(response));
  }

  private static void check(
      final List<String> failures,
      final boolean ok,
      final String what,
      final Object expected,
      final Object actual) {
    if (!ok) {
      final String shown = String.valueOf(actual);
      failures.add(
          what
              + " — expected "
              + expected
              + ", got "
              + (shown.length() > 400 ? shown.substring(0, 400) + "…" : shown));
    }
  }
}
