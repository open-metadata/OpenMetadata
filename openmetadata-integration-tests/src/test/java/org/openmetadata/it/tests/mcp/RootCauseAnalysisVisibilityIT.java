package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.RestrictedCallers.Caller;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.service.Entity;

/**
 * The downstream impact of a root cause analysis lists only the assets the caller may view, with
 * the edges between them, and its counts match what it lists.
 *
 * <p>The fixture: the analysed table feeds an allowed table and, through a pipeline only a
 * privileged caller may view, two denied tables. The allowed table feeds a table that is also fed
 * by a denied one, and one table is reachable only through a denied table:
 *
 * <pre>
 * root -(pipeline)-> allowed -> beyond
 * root -> denied -> behindDenied
 * root -> deniedFeed -> shared
 * allowed -> shared
 * </pre>
 *
 * <p>The analysis reads each failing asset's test results with the caller's search access, which
 * follows the Search enforcement switch, so the class holds that switch for reading: no class that
 * switches it runs at the same time.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ)
class RootCauseAnalysisVisibilityIT extends McpTestBase {

  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final String TAG_DENY = "matchAnyTag('" + PII_SENSITIVE + "')";
  private static final String DENIED_NODE_DESCRIPTION = "denied-node-description-marker";
  private static final String DENIED_EDGE_DESCRIPTION = "denied-edge-description-marker";
  private static final String DENIED_SQL = "select denied_sql_marker from denied_source";
  private static final String FEED_SQL = "select denied_feed_sql_marker from denied_feed_source";
  private static final String IMPERSONATE_HEADER = "X-Impersonate-User";
  private static final Duration INDEXING_TIMEOUT = Duration.ofSeconds(120);
  private static final int FORBIDDEN = 403;

  private enum FailsOn {
    ROOT,
    UPSTREAM,
    NOTHING
  }

  private record Graph(
      Table root,
      Table allowed,
      Table beyond,
      Table denied,
      Table behindDenied,
      Table deniedFeed,
      Table shared,
      Pipeline pipeline) {

    Set<String> everyone() {
      return fqns(root, allowed, beyond, denied, behindDenied, deniedFeed, shared);
    }

    Set<String> allowedNodes() {
      return fqns(root, allowed, beyond, shared);
    }

    Set<String> everyEdge() {
      return edges(
          root,
          allowed,
          allowed,
          beyond,
          root,
          denied,
          denied,
          behindDenied,
          root,
          deniedFeed,
          deniedFeed,
          shared,
          allowed,
          shared);
    }

    Set<String> allowedEdges() {
      return edges(root, allowed, allowed, beyond, allowed, shared);
    }

    Set<String> hiddenMarkers() {
      Set<String> markers = new TreeSet<>(fqns(denied, behindDenied, deniedFeed));
      markers.addAll(
          List.of(DENIED_NODE_DESCRIPTION, DENIED_EDGE_DESCRIPTION, DENIED_SQL, FEED_SQL));
      return markers;
    }
  }

  @Test
  void downstream_tagPolicy_everyCallerSeesWhatItMayView(TestNamespace ns) throws Exception {
    Graph graph = graph(ns, FailsOn.ROOT, hiddenByTag(), UnaryOperator.identity(), true);
    User restricted = RestrictedCallers.userDenied(ns, "rcatag", "All", TAG_DENY);
    User impersonated =
        RestrictedCallers.userDenied(ns, "rcaimp", "All", "isImpersonated() && " + TAG_DENY);
    Caller bot = RestrictedCallers.restrictedBot(ns, "All", TAG_DENY);
    Caller impersonating = RestrictedCallers.impersonating(ns, impersonated);

    for (Caller caller : List.of(RestrictedCallers.of(restricted), bot, impersonating)) {
      assertOnlyWhatMayBeViewed(caller, graph, true);
    }
    for (Caller caller : List.of(RestrictedCallers.ordinary(ns), RestrictedCallers.admin())) {
      assertEverything(caller, graph);
    }
  }

  @Test
  void downstream_ownerPolicy_restrictedUserSeesOnlyOwnedAssets(TestNamespace ns) throws Exception {
    User restricted = RestrictedCallers.userDenied(ns, "rcaowner", Entity.TABLE, "!isOwner()");
    EntityReference owner = restricted.getEntityReference();
    Graph graph =
        graph(
            ns,
            FailsOn.ROOT,
            UnaryOperator.identity(),
            create -> create.withOwners(List.of(owner)),
            false);

    assertOnlyWhatMayBeViewed(RestrictedCallers.of(restricted), graph, false);
    assertEverything(RestrictedCallers.admin(), graph);
  }

  @Test
  void downstream_domainPolicy_restrictedUserSeesOnlyItsDomain(TestNamespace ns) throws Exception {
    Domain own = RestrictedCallers.domain(ns, "rca_own");
    Domain other = RestrictedCallers.domain(ns, "rca_other");
    User restricted = RestrictedCallers.domainOnlyUser(ns, own);
    Graph graph =
        graph(
            ns,
            FailsOn.ROOT,
            create -> create.withDomains(List.of(other.getFullyQualifiedName())),
            create -> create.withDomains(List.of(own.getFullyQualifiedName())),
            false);

    assertOnlyWhatMayBeViewed(RestrictedCallers.of(restricted), graph, false);
    assertEverything(RestrictedCallers.admin(), graph);
  }

  @Test
  void downstream_failureOnAnUpstreamAsset_isFilteredToo(TestNamespace ns) throws Exception {
    Graph graph = graph(ns, FailsOn.UPSTREAM, hiddenByTag(), UnaryOperator.identity(), true);
    User restricted = RestrictedCallers.userDenied(ns, "rcaup", "All", TAG_DENY);

    assertOnlyWhatMayBeViewed(RestrictedCallers.of(restricted), graph, true);
    assertEverything(RestrictedCallers.admin(), graph);
  }

  @Test
  void deniedRoot_isStillRefused(TestNamespace ns) throws Exception {
    Graph graph = graph(ns, FailsOn.ROOT, hiddenByTag(), UnaryOperator.identity(), false);
    Table hiddenRoot = graph.denied();
    User restricted = RestrictedCallers.userDenied(ns, "rcaroot", "All", TAG_DENY);

    JsonNode response = analyze(RestrictedCallers.of(restricted), hiddenRoot, 3, 3);

    JsonNode result = response.path("result");
    assertThat(result.path("isError").asBoolean()).as(response.toString()).isTrue();
    assertThat(result.path("structuredContent").path("statusCode").asInt())
        .as(response.toString())
        .isEqualTo(FORBIDDEN);
    assertThat(response.toString()).doesNotContain(graph.root().getFullyQualifiedName());
  }

  @Test
  void noFailure_returnsNoDownstreamData(TestNamespace ns) throws Exception {
    Graph graph = graph(ns, FailsOn.NOTHING, hiddenByTag(), UnaryOperator.identity(), false);
    User restricted = RestrictedCallers.userDenied(ns, "rcanone", "All", TAG_DENY);

    JsonNode analysis = payload(analyze(RestrictedCallers.of(restricted), graph.root(), 3, 3));

    JsonNode downstream = analysis.path("downstreamAnalysis");
    assertThat(downstream.has("reason")).isTrue();
    assertThat(downstream.has("downstreamNodes")).isFalse();
    assertThat(downstream.has("downstreamEdges")).isFalse();
  }

  private void assertOnlyWhatMayBeViewed(Caller caller, Graph graph, boolean pipelineHidden)
      throws Exception {
    String label = caller.label();
    JsonNode response = analyze(caller, graph.root(), 3, 3);
    JsonNode downstream = payload(response).path("downstreamAnalysis");

    assertThat(nodesOf(downstream)).as(label).isEqualTo(graph.allowedNodes());
    assertThat(edgesOf(downstream)).as(label).isEqualTo(graph.allowedEdges());
    assertCountsMatch(downstream, label);
    String everything = response.toString();
    graph
        .hiddenMarkers()
        .forEach(marker -> assertThat(everything).as(label).doesNotContain(marker));
    if (pipelineHidden) {
      assertThat(everything).as(label).doesNotContain(graph.pipeline().getName());
    }
  }

  private void assertEverything(Caller caller, Graph graph) throws Exception {
    String label = caller.label();
    JsonNode response = analyze(caller, graph.root(), 3, 3);
    JsonNode downstream = payload(response).path("downstreamAnalysis");

    assertThat(nodesOf(downstream)).as(label).isEqualTo(graph.everyone());
    assertThat(edgesOf(downstream)).as(label).isEqualTo(graph.everyEdge());
    assertCountsMatch(downstream, label);
    assertThat(response.toString()).as(label).contains(DENIED_SQL);
  }

  /** The root is among the nodes but is not impacted by itself. */
  private static void assertCountsMatch(JsonNode downstream, String label) {
    assertThat(downstream.path("downstreamImpactedNodesCount").asInt())
        .as(label)
        .isEqualTo(downstream.path("downstreamNodes").size() - 1);
    assertThat(downstream.path("downstreamImpactedEdgesCount").asInt())
        .as(label)
        .isEqualTo(downstream.path("downstreamEdges").size());
  }

  private static Set<String> nodesOf(JsonNode downstream) {
    Set<String> nodes = new TreeSet<>();
    downstream.path("downstreamNodes").fieldNames().forEachRemaining(nodes::add);
    return nodes;
  }

  private static Set<String> edgesOf(JsonNode downstream) {
    Set<String> edges = new TreeSet<>();
    downstream
        .path("downstreamEdges")
        .forEach(
            edge ->
                edges.add(
                    edge.path("fromEntity").path("fullyQualifiedName").asText()
                        + "->"
                        + edge.path("toEntity").path("fullyQualifiedName").asText()));
    return edges;
  }

  private static UnaryOperator<CreateTable> hiddenByTag() {
    return create -> create.withTags(List.of(piiSensitive()));
  }

  private Graph graph(
      TestNamespace ns,
      FailsOn failsOn,
      UnaryOperator<CreateTable> hidden,
      UnaryOperator<CreateTable> visible,
      boolean withPipeline)
      throws Exception {
    // Test suites are named after the table, so a short stack keeps their names inside the column.
    String schema = ShortStackFactory.table(ns).getDatabaseSchema().getFullyQualifiedName();
    Table root = table(ns, schema, "rca_root", visible);
    Table allowed = table(ns, schema, "rca_allowed", visible);
    Table beyond = table(ns, schema, "rca_beyond", visible);
    Table denied =
        table(
            ns,
            schema,
            "rca_denied",
            create -> hidden.apply(create).withDescription(DENIED_NODE_DESCRIPTION));
    Table behindDenied = table(ns, schema, "rca_behind_denied", visible);
    Table deniedFeed = table(ns, schema, "rca_denied_feed", hidden);
    Table shared = table(ns, schema, "rca_shared", visible);
    Pipeline pipeline = withPipeline ? pipeline(ns) : null;

    edge(root, allowed, pipeline, null, null);
    edge(allowed, beyond, null, null, null);
    edge(root, denied, null, DENIED_SQL, DENIED_EDGE_DESCRIPTION);
    edge(denied, behindDenied, null, null, null);
    edge(root, deniedFeed, null, null, null);
    edge(deniedFeed, shared, null, FEED_SQL, null);
    edge(allowed, shared, null, null, null);
    Graph graph =
        new Graph(root, allowed, beyond, denied, behindDenied, deniedFeed, shared, pipeline);
    markFailing(ns, failsOn, graph, schema, visible);
    return graph;
  }

  private void markFailing(
      TestNamespace ns,
      FailsOn failsOn,
      Graph graph,
      String schema,
      UnaryOperator<CreateTable> visible) {
    if (failsOn == FailsOn.ROOT) {
      fail(ns, graph.root(), "root_failure");
    } else if (failsOn == FailsOn.UPSTREAM) {
      Table upstream = table(ns, schema, "rca_upstream", visible);
      edge(upstream, graph.root(), null, null, null);
      fail(ns, upstream, "upstream_failure");
    }
    if (failsOn != FailsOn.NOTHING) {
      awaitFullGraphIndexed(graph);
    }
  }

  private void awaitFullGraphIndexed(Graph graph) {
    await()
        .atMost(INDEXING_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              JsonNode downstream =
                  payload(analyze(RestrictedCallers.admin(), graph.root(), 3, 3))
                      .path("downstreamAnalysis");
              assertThat(nodesOf(downstream)).isEqualTo(graph.everyone());
              assertThat(edgesOf(downstream)).isEqualTo(graph.everyEdge());
            });
  }

  private static void fail(TestNamespace ns, Table table, String name) {
    TestCase test =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.uniqueShortId() + "_" + name)
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    SdkClients.adminClient()
        .testCaseResults()
        .create(
            test.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(TestCaseStatus.Failed)
                .withResult("Failed"));
  }

  private static Table table(
      TestNamespace ns, String schema, String name, UnaryOperator<CreateTable> marks) {
    return SdkClients.adminClient()
        .tables()
        .create(
            marks.apply(
                new CreateTable()
                    .withName(name)
                    .withDatabaseSchema(schema)
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))));
  }

  private static Pipeline pipeline(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    return SdkClients.adminClient()
        .pipelines()
        .create(
            new CreatePipeline()
                .withName(ns.prefix("rca_pipeline"))
                .withService(service.getFullyQualifiedName())
                .withTags(List.of(piiSensitive())));
  }

  private static void edge(
      Table from, Table to, Pipeline pipeline, String sql, String description) {
    LineageDetails details = new LineageDetails().withSqlQuery(sql).withDescription(description);
    if (pipeline != null) {
      details.withPipeline(
          new EntityReference().withId(pipeline.getId()).withType(Entity.PIPELINE));
    }
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())
                        .withLineageDetails(details)));
  }

  private JsonNode analyze(Caller caller, Table table, int upstreamDepth, int downstreamDepth)
      throws Exception {
    String body =
        OBJECT_MAPPER.writeValueAsString(
            McpTestUtils.createRootCauseAnalysisToolCall(
                table.getFullyQualifiedName(), "table", upstreamDepth, downstreamDepth));
    HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(getMcpUrl("/mcp")))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("Authorization", caller.bearer())
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .timeout(Duration.ofSeconds(60));
    if (caller.impersonate() != null) {
      request.header(IMPERSONATE_HEADER, caller.impersonate());
    }
    HttpResponse<String> response =
        HTTP_CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return OBJECT_MAPPER.readTree(extractJsonFromResponse(response.body()));
  }

  private static JsonNode payload(JsonNode response) throws Exception {
    JsonNode result = response.path("result");
    assertThat(result.path("isError").asBoolean()).as(response.toString()).isFalse();
    return result.has("structuredContent")
        ? result.get("structuredContent")
        : OBJECT_MAPPER.readTree(result.path("content").get(0).path("text").asText());
  }

  private static Set<String> fqns(Table... tables) {
    Set<String> names = new TreeSet<>();
    for (Table table : tables) {
      names.add(table.getFullyQualifiedName());
    }
    return names;
  }

  private static Set<String> edges(Table... endpoints) {
    Set<String> edges = new TreeSet<>();
    for (int i = 0; i < endpoints.length; i += 2) {
      edges.add(
          endpoints[i].getFullyQualifiedName() + "->" + endpoints[i + 1].getFullyQualifiedName());
    }
    return edges;
  }

  private static TagLabel piiSensitive() {
    return new TagLabel()
        .withTagFQN(PII_SENSITIVE)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
