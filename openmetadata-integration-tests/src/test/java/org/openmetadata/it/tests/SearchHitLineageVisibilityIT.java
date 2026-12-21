package org.openmetadata.it.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The {@code upstreamLineage} of a search hit names other assets: each entry's upstream asset, the
 * pipeline or stored procedure between them, and the column mappings and SQL of the edge. When a
 * caller's search reads are filtered, every search response returns only the entries whose upstream
 * asset the caller may view, and only the pipelines the caller may view; admins and callers whose
 * reads are not filtered get the entries as stored.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
class SearchHitLineageVisibilityIT extends McpTestBase {

  private static final String RESTRICTED_TAG = "PII.Sensitive";
  private static final String TABLE_INDEX = "table";
  private static final String UPSTREAM_LINEAGE = "upstreamLineage";
  private static final String HIDDEN_SQL = "select id from hidden_source_marker";
  private static final String VISIBLE_SQL = "select id from visible_source_marker";
  private static final List<Column> COLUMNS =
      List.of(
          new Column().withName("id").withDataType(ColumnDataType.BIGINT),
          new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(64));

  private final Deque<Runnable> cleanups = new ArrayDeque<>();

  /** A hit with one edge from an asset the caller may view and one from an asset it may not. */
  private record Fixture(
      Table target, Table visibleSource, Table hiddenSource, Pipeline pipeline) {}

  @AfterEach
  void restore() {
    RuntimeException first = null;
    while (!cleanups.isEmpty()) {
      try {
        cleanups.pop().run();
      } catch (RuntimeException e) {
        first = first == null ? e : first;
      }
    }
    if (first != null) {
      throw first;
    }
  }

  @Test
  void filteredCallerGetsOnlyTheEdgesAndPipelinesItMayViewOnEverySearchRoute(TestNamespace ns)
      throws Exception {
    Fixture fixture = createFixture(ns);
    String restricted = restrictedCaller(ns, "lin");
    String admin = adminToken();
    enforceSearchAccess();

    awaitHitAsStored(fixture, admin);
    for (SearchRoute route : SearchRoute.values()) {
      JsonNode hit = route.findHit(fixture.target(), restricted);
      assertThat(upstreamIds(hit)).as(route.name()).containsExactly(id(fixture.visibleSource()));
      JsonNode kept = hit.at("/_source/upstreamLineage/0");
      assertThat(kept.has("pipeline")).as(route + " pipeline").isFalse();
      assertThat(kept.has("pipelineEntityType")).as(route + " pipeline type").isFalse();
      assertThat(sqlOf(hit.path("_source"))).as(route + " sql").containsExactly(VISIBLE_SQL);
      assertNamesNothingHidden(hit, fixture, route.name());
    }
  }

  @Test
  void adminGetsTheEdgesAsStoredOnEverySearchRoute(TestNamespace ns) throws Exception {
    Fixture fixture = createFixture(ns);
    String admin = adminToken();
    enforceSearchAccess();

    awaitHitAsStored(fixture, admin);
    for (SearchRoute route : SearchRoute.values()) {
      assertStoredLineage(route.findHit(fixture.target(), admin), fixture, route.name());
    }
  }

  @Test
  void callerWhoseSearchReadsAreNotFilteredGetsTheEdgesAsStored(TestNamespace ns) throws Exception {
    Fixture fixture = createFixture(ns);
    String restricted = restrictedCaller(ns, "unf");
    relaxSearchAccess();

    awaitHitAsStored(fixture, adminToken());
    for (SearchRoute route : SearchRoute.values()) {
      assertStoredLineage(route.findHit(fixture.target(), restricted), fixture, route.name());
    }
  }

  @Test
  void searchMetadataToolNamesOnlyTheEdgeEndsTheFilteredCallerMayView(TestNamespace ns)
      throws Exception {
    Fixture fixture = createFixture(ns);
    String restricted = restrictedCaller(ns, "mcp");
    enforceSearchAccess();
    awaitHitAsStored(fixture, adminToken());

    JsonNode asAdmin = searchMetadataHit(fixture.target(), adminToken(), UPSTREAM_LINEAGE);
    assertThat(fqnsOf(asAdmin.path(UPSTREAM_LINEAGE), "fromEntity"))
        .containsExactlyInAnyOrder(
            fixture.visibleSource().getFullyQualifiedName(),
            fixture.hiddenSource().getFullyQualifiedName());
    assertThat(fqnsOf(asAdmin.path(UPSTREAM_LINEAGE), "pipeline"))
        .containsExactly(fixture.pipeline().getFullyQualifiedName());

    JsonNode requested = searchMetadataHit(fixture.target(), restricted, UPSTREAM_LINEAGE);
    assertThat(fqnsOf(requested.path(UPSTREAM_LINEAGE), "fromEntity"))
        .containsExactly(fixture.visibleSource().getFullyQualifiedName());
    assertThat(fqnsOf(requested.path(UPSTREAM_LINEAGE), "pipeline")).isEmpty();
    assertNamesNothingHidden(requested, fixture, "search_metadata with upstreamLineage");

    JsonNode sqlOnly = searchMetadataHit(fixture.target(), restricted, "lineageSqlQueries");
    assertThat(sqlOf(sqlOnly)).containsExactly(VISIBLE_SQL);
    assertNamesNothingHidden(sqlOnly, fixture, "search_metadata with lineageSqlQueries");

    JsonNode notRequested = searchMetadataHit(fixture.target(), restricted, null);
    assertThat(notRequested.has(UPSTREAM_LINEAGE)).isFalse();
    assertNamesNothingHidden(notRequested, fixture, "search_metadata without upstreamLineage");
  }

  @Test
  void aggregationTopHitsNameOnlyTheEdgesTheFilteredCallerMayView(TestNamespace ns)
      throws Exception {
    Fixture fixture = createFixture(ns);
    String restricted = restrictedCaller(ns, "agg");
    String admin = adminToken();
    enforceSearchAccess();

    awaitHitAsStored(fixture, admin);
    for (AggregateRoute route : AggregateRoute.values()) {
      assertStoredLineage(route.findTopHit(fixture.target(), admin), fixture, route + " admin");
      JsonNode hit = route.findTopHit(fixture.target(), restricted);
      assertThat(upstreamIds(hit)).as(route.name()).containsExactly(id(fixture.visibleSource()));
      assertThat(sqlOf(hit.path("_source"))).as(route + " sql").containsExactly(VISIBLE_SQL);
      assertNamesNothingHidden(hit, fixture, route.name());
    }
  }

  /** The aggregate responses, which return documents as each bucket's top hits. */
  private enum AggregateRoute {
    SEARCH {
      @Override
      String aggregate(Table target, String token) throws Exception {
        return post("search/aggregate", aggregation(target), token);
      }
    },
    LINEAGE {
      @Override
      String aggregate(Table target, String token) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("fqn", target.getFullyQualifiedName());
        body.put("type", Entity.TABLE);
        body.put("upstreamDepth", 1);
        body.put("downstreamDepth", 0);
        body.put("aggregation", aggregation(target));
        return post("lineage/aggregate", body, token);
      }
    };

    abstract String aggregate(Table target, String token) throws Exception;

    JsonNode findTopHit(Table target, String token) throws Exception {
      List<JsonNode> hits = new ArrayList<>();
      collectTopHits(OBJECT_MAPPER.readTree(aggregate(target, token)).path("aggregations"), hits);
      assertThat(hits).as(name() + " top hits").hasSize(1);
      return hits.getFirst();
    }

    private static Map<String, Object> aggregation(Table target) {
      Map<String, Object> aggregation = new HashMap<>();
      aggregation.put("index", TABLE_INDEX);
      aggregation.put("fieldName", "serviceType");
      aggregation.put("fieldValue", ".*");
      aggregation.put("query", idFilter(target));
      aggregation.put("size", 10);
      aggregation.put("sourceFields", List.of(UPSTREAM_LINEAGE, "lineageSqlQueries"));
      aggregation.put("topHits", Map.of("size", 1));
      return aggregation;
    }

    private static void collectTopHits(JsonNode node, List<JsonNode> hits) {
      if (node.has("_source")) {
        hits.add(node);
      }
      node.forEach(child -> collectTopHits(child, hits));
    }

    private static String post(String path, Object body, String token) throws Exception {
      return send(
          HttpRequest.newBuilder(apiUri(path))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(body))),
          token);
    }
  }

  /** The ordinary search responses that return a hit's stored source. */
  private enum SearchRoute {
    QUERY_GET {
      @Override
      String search(Table target, String token) throws Exception {
        return getSearch("search/query", target, token);
      }
    },
    QUERY_POST {
      @Override
      String search(Table target, String token) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("query", "*");
        body.put("index", TABLE_INDEX);
        body.put("queryFilter", idFilter(target));
        body.put("size", 10);
        return send(
            HttpRequest.newBuilder(apiUri("search/query"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(body))),
            token);
      }
    },
    NLQ {
      @Override
      String search(Table target, String token) throws Exception {
        return getSearch("search/nlq/query", target, token);
      }
    },
    SOURCE_URL {
      @Override
      String search(Table target, String token) throws Exception {
        return send(
            HttpRequest.newBuilder(
                    apiUri("search/sourceUrl?sourceUrl=" + encode(target.getSourceUrl())))
                .GET(),
            token);
      }
    };

    abstract String search(Table target, String token) throws Exception;

    JsonNode findHit(Table target, String token) throws Exception {
      JsonNode hits = OBJECT_MAPPER.readTree(search(target, token)).at("/hits/hits");
      assertThat(hits.size()).as(name() + " hits").isEqualTo(1);
      return hits.get(0);
    }

    private static String getSearch(String path, Table target, String token) throws Exception {
      String query =
          "?q=*&index=" + TABLE_INDEX + "&query_filter=" + encode(idFilter(target)) + "&size=10";
      return send(HttpRequest.newBuilder(apiUri(path + query)).GET(), token);
    }
  }

  private Fixture createFixture(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String schemaFqn = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    Table visibleSource = createTable(ns, schemaFqn, "visible_src", false);
    Table hiddenSource = createTable(ns, schemaFqn, "hidden_src", true);
    Table target = createTable(ns, schemaFqn, "target", false);
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    Pipeline pipeline =
        admin
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("hidden_pipe"))
                    .withService(service.getFullyQualifiedName())
                    .withTags(List.of(restrictedTag())));
    putEdge(
        visibleSource,
        target,
        new LineageDetails()
            .withPipeline(new EntityReference().withId(pipeline.getId()).withType(Entity.PIPELINE))
            .withSqlQuery(VISIBLE_SQL)
            .withColumnsLineage(List.of(columnLineage(visibleSource, target))));
    putEdge(
        hiddenSource,
        target,
        new LineageDetails()
            .withSqlQuery(HIDDEN_SQL)
            .withColumnsLineage(List.of(columnLineage(hiddenSource, target))));
    return new Fixture(target, visibleSource, hiddenSource, pipeline);
  }

  private static Table createTable(
      TestNamespace ns, String schemaFqn, String name, boolean restricted) {
    CreateTable create =
        new CreateTable()
            .withName(ns.prefix(name))
            .withDatabaseSchema(schemaFqn)
            .withColumns(COLUMNS)
            .withSourceUrl("https://source.example.org/" + ns.prefix(name))
            .withTags(restricted ? List.of(restrictedTag()) : List.of());
    return SdkClients.adminClient().tables().create(create);
  }

  private static TagLabel restrictedTag() {
    return new TagLabel().withTagFQN(RESTRICTED_TAG).withSource(TagLabel.TagSource.CLASSIFICATION);
  }

  private static ColumnLineage columnLineage(Table from, Table to) {
    return new ColumnLineage()
        .withFromColumns(List.of(from.getColumns().getFirst().getFullyQualifiedName()))
        .withToColumn(to.getColumns().getFirst().getFullyQualifiedName());
  }

  private static void putEdge(Table from, Table to, LineageDetails details) {
    Map<String, Object> edge =
        Map.of(
            "edge",
            Map.of(
                "fromEntity", Map.of("id", from.getId(), "type", Entity.TABLE),
                "toEntity", Map.of("id", to.getId(), "type", Entity.TABLE),
                "lineageDetails", details));
    SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.PUT, "/v1/lineage", edge);
  }

  /** The stored document is the barrier: both edges and the pipeline are in the index. */
  private static void awaitHitAsStored(Fixture fixture, String adminToken) {
    SearchDocs.awaitDoc(
        "table_search_index",
        fixture.target().getId(),
        doc -> doc.path(UPSTREAM_LINEAGE).size() == 2);
    Awaitility.await("admin search returns the stored lineage")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertStoredLineage(
                    SearchRoute.QUERY_GET.findHit(fixture.target(), adminToken), fixture, "admin"));
  }

  private static void assertStoredLineage(JsonNode hit, Fixture fixture, String who) {
    assertThat(upstreamIds(hit))
        .as(who)
        .containsExactlyInAnyOrder(id(fixture.visibleSource()), id(fixture.hiddenSource()));
    assertThat(hit.toString())
        .as(who)
        .contains(fixture.pipeline().getFullyQualifiedName(), HIDDEN_SQL);
  }

  private static void assertNamesNothingHidden(JsonNode response, Fixture fixture, String who) {
    assertThat(response.toString())
        .as(who)
        .doesNotContain(
            fixture.hiddenSource().getName(),
            fixture.pipeline().getName(),
            fixture.pipeline().getId().toString(),
            HIDDEN_SQL);
  }

  private JsonNode searchMetadataHit(Table target, String token, String fields) throws Exception {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("query", "*");
    arguments.put("entityType", Entity.TABLE);
    arguments.put("queryFilter", idFilter(target));
    if (fields != null) {
      arguments.put("fields", fields);
    }
    JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest("search_metadata", arguments), token);
    assertThat(response.path("result").path("isError").asBoolean(false))
        .as(response.toString())
        .isFalse();
    JsonNode results =
        OBJECT_MAPPER
            .readTree(response.path("result").path("content").get(0).path("text").asText())
            .path("results");
    assertThat(results.size()).as("search_metadata results").isEqualTo(1);
    return results.get(0);
  }

  /** Edge SQL is stored once per document, named by each entry's sqlQueryKey. */
  private static Set<String> sqlOf(JsonNode document) {
    Set<String> sql = new TreeSet<>();
    document.path("lineageSqlQueries").forEach(query -> sql.add(query.asText()));
    return sql;
  }

  private static Set<String> upstreamIds(JsonNode hit) {
    Set<String> ids = new TreeSet<>();
    hit.at("/_source/upstreamLineage")
        .forEach(entry -> ids.add(entry.at("/fromEntity/id").asText()));
    return ids;
  }

  private static Set<String> fqnsOf(JsonNode entries, String end) {
    Set<String> fqns = new TreeSet<>();
    entries.forEach(
        entry -> {
          if (entry.has(end)) {
            fqns.add(entry.path(end).path("fullyQualifiedName").asText());
          }
        });
    return fqns;
  }

  private static String id(Table table) {
    return table.getId().toString();
  }

  private static String idFilter(Table target) {
    return "{\"query\":{\"term\":{\"_id\":\"%s\"}}}".formatted(target.getId());
  }

  /**
   * Inherits ViewAll on everything from the organization's default role; its own role hides the
   * assets tagged as restricted.
   */
  private String restrictedCaller(TestNamespace ns, String label) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = (ns.shortPrefix() + label).toLowerCase(Locale.ROOT);
    Rule hideRestricted =
        new Rule()
            .withName("hideRestricted")
            .withResources(List.of("All"))
            .withOperations(List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.DENY)
            .withCondition("matchAnyTag('" + RESTRICTED_TAG + "')");
    Policy policy =
        admin
            .policies()
            .create(new CreatePolicy().withName(name + "_pol").withRules(List.of(hideRestricted)));
    cleanups.push(() -> admin.policies().delete(policy.getId()));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(name + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    cleanups.push(() -> admin.roles().delete(role.getId()));
    String email = name + "@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId())));
    cleanups.push(() -> admin.users().delete(user.getId()));
    return "Bearer " + JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
  }

  private static String adminToken() throws Exception {
    initAuth();
    return authToken;
  }

  private void enforceSearchAccess() {
    cleanups.push(
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.SEARCH));
  }

  private void relaxSearchAccess() {
    OpenMetadataClient admin = SdkClients.adminClient();
    boolean previous =
        RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, false);
    cleanups.push(
        () ->
            RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, previous));
  }

  private static URI apiUri(String path) {
    return URI.create(TestSuiteBootstrap.getBaseUrl() + "/api/v1/" + path);
  }

  private static String send(HttpRequest.Builder request, String token) throws Exception {
    HttpResponse<String> response =
        HTTP_CLIENT.send(
            request.header("Authorization", token).timeout(Duration.ofSeconds(30)).build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return response.body();
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
