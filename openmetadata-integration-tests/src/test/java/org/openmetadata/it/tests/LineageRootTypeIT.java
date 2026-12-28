package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.awaitility.core.ThrowingRunnable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.LineageCsvExport;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;

/**
 * Search lineage roots its graph on the entity the request names by type and FQN, so a chart and a
 * dashboard that share an FQN keep separate graphs and separate authorization (issue #38138).
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class LineageRootTypeIT {

  private static final Duration INDEXED = Duration.ofSeconds(60);

  private record Root(EntityReference entity, Table upstream, Table downstream) {}

  private record SharedFqn(Root chart, Root dashboard) {}

  @Test
  void typedRequestsReturnOnlyTheNamedRootAndItsBranch(TestNamespace ns) {
    SharedFqn shared = sharedFqn(ns);
    awaitIndexed(
        () -> {
          assertOwnGraph(shared.chart(), shared.dashboard());
          assertOwnGraph(shared.dashboard(), shared.chart());
        });
  }

  @Test
  void untypedRequestOnASharedFqnIsRejected(TestNamespace ns) {
    SharedFqn shared = sharedFqn(ns);
    String fqn = shared.chart().entity().getFullyQualifiedName();
    awaitIndexed(
        () -> {
          for (String endpoint :
              List.of("getLineage", "getLineage/Upstream", "getPaginationInfo")) {
            assertStatus(400, admin(), endpoint, Map.of("fqn", fqn, "upstreamDepth", "1"));
          }
          assertStatus(
              400,
              admin(),
              "getLineageByEntityCount",
              Map.of("fqn", fqn, "direction", "Upstream", "nodeDepth", "1"));
        });
  }

  @Test
  void typeThatDoesNotNameTheFqnIsNotFound(TestNamespace ns) {
    SharedFqn shared = sharedFqn(ns);
    String fqn = shared.chart().entity().getFullyQualifiedName();
    assertStatus(404, admin(), "getLineage", Map.of("fqn", fqn, "type", Entity.TABLE));
    assertStatus(
        404,
        admin(),
        "getLineageByEntityCount",
        Map.of("fqn", fqn, "entityType", Entity.TABLE, "direction", "Upstream", "nodeDepth", "1"));
  }

  @Test
  void softDeletedRootStillReturnsItsGraph(TestNamespace ns) {
    SharedFqn shared = sharedFqn(ns);
    admin().charts().delete(shared.chart().entity().getId().toString());
    awaitIndexed(
        () -> {
          JsonNode nodes =
              lineage(
                      admin(),
                      "getLineage",
                      typed(
                          shared.chart(),
                          "type",
                          Map.of("upstreamDepth", "1", "downstreamDepth", "1")))
                  .path("nodes");
          JsonNode root = nodes.path(shared.chart().entity().getFullyQualifiedName());
          assertEquals(shared.chart().entity().getId().toString(), root.at("/entity/id").asText());
          assertTrue(root.at("/entity/deleted").asBoolean());
          assertTrue(nodes.has(shared.chart().downstream().getFullyQualifiedName()));
          assertFalse(nodes.has(shared.dashboard().upstream().getFullyQualifiedName()));
          assertFalse(nodes.has(shared.dashboard().downstream().getFullyQualifiedName()));
        });
  }

  @Test
  void rootAuthorizationCoversTheEntityTheGraphIsBuiltFrom(TestNamespace ns) {
    SharedFqn shared = sharedFqn(ns);
    OpenMetadataClient chartBlind =
        DenyPolicyPrincipals.clientDenied(ns, Entity.CHART, MetadataOperation.VIEW_BASIC);
    awaitIndexed(
        () -> {
          JsonNode nodes =
              lineage(
                      chartBlind,
                      "getLineage",
                      typed(shared.dashboard(), "type", Map.of("upstreamDepth", "1")))
                  .path("nodes");
          assertEquals(
              shared.dashboard().entity().getId().toString(),
              nodes
                  .path(shared.dashboard().entity().getFullyQualifiedName())
                  .at("/entity/id")
                  .asText());
          assertTrue(nodes.has(shared.dashboard().upstream().getFullyQualifiedName()));
        });
    assertStatus(
        403, chartBlind, "getLineage", typed(shared.chart(), "type", Map.of("upstreamDepth", "1")));
    assertStatus(
        403,
        chartBlind,
        "getLineageByEntityCount",
        typed(shared.chart(), "entityType", Map.of("direction", "Upstream", "nodeDepth", "1")));
  }

  @Test
  void untypedPipelineRootReturnsTheTypedGraph(TestNamespace ns) {
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    Table source = TableTestFactory.createWithName(ns, schema, "piped_src");
    Table target = TableTestFactory.createWithName(ns, schema, "piped_tgt");
    Pipeline pipeline =
        admin()
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("pipe"))
                    .withService(
                        PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
    admin()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(source.getEntityReference())
                        .withToEntity(target.getEntityReference())
                        .withLineageDetails(
                            new LineageDetails().withPipeline(pipeline.getEntityReference()))));
    Map<String, String> untyped =
        Map.of(
            "fqn", pipeline.getFullyQualifiedName(), "upstreamDepth", "1", "downstreamDepth", "1");
    Map<String, String> typed = new HashMap<>(untyped);
    typed.put("type", Entity.PIPELINE);
    awaitIndexed(
        () ->
            assertTrue(
                lineage(admin(), "getLineage", typed)
                    .path("nodes")
                    .has(source.getFullyQualifiedName())));
    for (String endpoint : List.of("getLineage", "getLineage/Upstream")) {
      assertEquals(
          nodeNames(lineage(admin(), endpoint, typed)),
          nodeNames(lineage(admin(), endpoint, untyped)),
          endpoint);
    }
  }

  private static Set<String> nodeNames(JsonNode graph) {
    Set<String> names = new HashSet<>();
    graph.path("nodes").fieldNames().forEachRemaining(names::add);
    return names;
  }

  @Test
  void anOrphanDocumentSharingTheRootsTypeAndFqnDoesNotDisplaceTheRoot(TestNamespace ns)
      throws Exception {
    assumeTrue(!OssTestServer.isExternalMode(), "Writes a search document directly");
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    Table root = TableTestFactory.createWithName(ns, schema, "orphaned_root");
    Table downstream = TableTestFactory.createWithName(ns, schema, "orphaned_down");
    String columnPair =
        root.getFullyQualifiedName() + ".id->" + downstream.getFullyQualifiedName() + ".id";
    admin()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(root.getEntityReference())
                        .withToEntity(downstream.getEntityReference())
                        .withLineageDetails(
                            new LineageDetails()
                                .withColumnsLineage(
                                    List.of(
                                        new ColumnLineage()
                                            .withFromColumns(
                                                List.of(root.getFullyQualifiedName() + ".id"))
                                            .withToColumn(
                                                downstream.getFullyQualifiedName() + ".id"))))));
    awaitIndexed(
        () ->
            assertTrue(
                lineage(
                        admin(),
                        "getLineage/Downstream",
                        Map.of(
                            "fqn",
                            root.getFullyQualifiedName(),
                            "type",
                            Entity.TABLE,
                            "downstreamDepth",
                            "1"))
                    .path("nodes")
                    .has(downstream.getFullyQualifiedName())));
    String orphanPath = indexOrphanCopy(root);
    try {
      String fqn = root.getFullyQualifiedName();
      Map<String, String> typed =
          Map.of("fqn", fqn, "type", Entity.TABLE, "upstreamDepth", "0", "downstreamDepth", "1");
      Map<String, String> untyped =
          Map.of("fqn", fqn, "upstreamDepth", "0", "downstreamDepth", "1");
      for (Map<String, String> query : List.of(typed, untyped)) {
        JsonNode nodes = lineage(admin(), "getLineage", query).path("nodes");
        assertEquals(
            root.getId().toString(), nodes.path(fqn).at("/entity/id").asText(), "" + query);
        assertTrue(nodes.has(downstream.getFullyQualifiedName()), "" + query);
        assertEquals(
            2,
            lineage(admin(), "getPaginationInfo", query).path("totalDownstreamEntities").asInt(),
            "the root and its one child, " + query);
        assertTrue(
            exportCsv(query).contains(downstream.getFullyQualifiedName()), "export " + query);
      }
      JsonNode page =
          lineage(
                  admin(),
                  "getLineageByEntityCount",
                  Map.of(
                      "fqn",
                      fqn,
                      "entityType",
                      Entity.TABLE,
                      "direction",
                      "Downstream",
                      "nodeDepth",
                      "1"))
              .path("nodes");
      assertTrue(page.has(downstream.getFullyQualifiedName()));
      assertEquals(
          List.of(columnPair),
          LineageCsvExport.columnRows(Entity.TABLE, fqn, false, null).stream()
              .map(row -> row.get("fromChildEntityFQN") + "->" + row.get("toChildEntityFQN"))
              .toList(),
          "column impact export");
      JsonNode scene =
          lineage(
              admin(),
              "scene",
              Map.of("focusFqn", fqn, "entityType", Entity.TABLE, "downstreamDepth", "1"));
      Map<String, String> sceneIds = new HashMap<>();
      scene
          .path("nodes")
          .forEach(n -> sceneIds.put(n.path("fullyQualifiedName").asText(), n.path("id").asText()));
      assertEquals(Entity.TABLE + ":" + root.getId(), sceneIds.get(fqn), "scene focus");
      assertTrue(sceneIds.containsKey(downstream.getFullyQualifiedName()), "scene " + sceneIds);
    } finally {
      new SearchClient(OssTestServer.defaultHandle()).delete(orphanPath + "?refresh=true");
    }
  }

  /**
   * Indexes a copy of the table's document, as a failed delete leaves behind, under an id that sorts
   * before any other so it is the copy picked among same-type documents.
   */
  private static String indexOrphanCopy(Table table) {
    SearchRepository repository = Entity.getSearchRepository();
    String alias =
        repository.getIndexMapping(Entity.TABLE).getIndexName(repository.getClusterAlias());
    SearchClient search = new SearchClient(OssTestServer.defaultHandle());
    JsonNode doc = search.get("/" + alias + "/_doc/" + table.getId());
    UUID orphanId = new UUID(0L, UUID.randomUUID().getLeastSignificantBits());
    ObjectNode source = (ObjectNode) doc.path("_source");
    source.put("id", orphanId.toString());
    String path = "/" + doc.path("_index").asText() + "/_doc/" + orphanId;
    search.put(path + "?refresh=true", source.toString());
    return path;
  }

  private static String exportCsv(Map<String, String> query) {
    return admin()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/lineage/export",
            null,
            RequestOptions.builder().queryParams(query).build());
  }

  private static void assertOwnGraph(Root root, Root other) {
    Map<String, String> bothWays = Map.of("upstreamDepth", "1", "downstreamDepth", "1");
    assertBranch(
        lineage(admin(), "getLineage", typed(root, "type", bothWays)).path("nodes"), root, other);
    String fqn = root.entity().getFullyQualifiedName();
    String type = root.entity().getType();
    JsonNode upstream =
        JsonUtils.readTree(
                admin()
                    .lineage()
                    .searchLineageWithDirection(fqn, "Upstream", 1, 0, false, null, null, type))
            .path("nodes");
    assertTrue(upstream.has(root.upstream().getFullyQualifiedName()));
    assertFalse(upstream.has(other.upstream().getFullyQualifiedName()));
    JsonNode upstreamPage =
        JsonUtils.readTree(
                admin()
                    .lineage()
                    .getLineageByEntityCount(fqn, "Upstream", 0, 10, 1, false, null, null, type))
            .path("nodes");
    assertRootIs(upstreamPage, root);
    assertTrue(upstreamPage.has(root.upstream().getFullyQualifiedName()));
    assertFalse(upstreamPage.has(other.upstream().getFullyQualifiedName()));
    for (String direction : List.of("Upstream", "Downstream")) {
      JsonNode page =
          lineage(
                  admin(),
                  "getLineageByEntityCount",
                  typed(root, "entityType", Map.of("direction", direction, "nodeDepth", "1")))
              .path("nodes");
      Table own = direction.equals("Upstream") ? root.upstream() : root.downstream();
      Table others = direction.equals("Upstream") ? other.upstream() : other.downstream();
      assertRootIs(page, root);
      assertTrue(page.has(own.getFullyQualifiedName()), direction);
      assertFalse(page.has(others.getFullyQualifiedName()), direction);
    }
    // Each total counts the root and its one neighbour that way.
    JsonNode counts = lineage(admin(), "getPaginationInfo", typed(root, "type", bothWays));
    assertEquals(2, counts.path("totalUpstreamEntities").asInt());
    assertEquals(2, counts.path("totalDownstreamEntities").asInt());
  }

  private static void assertBranch(JsonNode nodes, Root root, Root other) {
    assertRootIs(nodes, root);
    assertTrue(nodes.has(root.upstream().getFullyQualifiedName()));
    assertTrue(nodes.has(root.downstream().getFullyQualifiedName()));
    assertFalse(nodes.has(other.upstream().getFullyQualifiedName()));
    assertFalse(nodes.has(other.downstream().getFullyQualifiedName()));
  }

  private static void assertRootIs(JsonNode nodes, Root root) {
    assertEquals(
        root.entity().getId().toString(),
        nodes.path(root.entity().getFullyQualifiedName()).at("/entity/id").asText());
  }

  private static SharedFqn sharedFqn(TestNamespace ns) {
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    EntityReference chart =
        admin()
            .charts()
            .create(new CreateChart().withName("1").withService(service.getFullyQualifiedName()))
            .getEntityReference();
    EntityReference dashboard =
        admin()
            .dashboards()
            .create(
                new CreateDashboard().withName("1").withService(service.getFullyQualifiedName()))
            .getEntityReference();
    assertEquals(chart.getFullyQualifiedName(), dashboard.getFullyQualifiedName());
    return new SharedFqn(
        withBranches(ns, schema, chart, "chart"), withBranches(ns, schema, dashboard, "dashboard"));
  }

  private static Root withBranches(
      TestNamespace ns, String schema, EntityReference root, String name) {
    Table upstream = TableTestFactory.createWithName(ns, schema, name + "_up");
    Table downstream = TableTestFactory.createWithName(ns, schema, name + "_down");
    addEdge(upstream.getEntityReference(), root);
    addEdge(root, downstream.getEntityReference());
    return new Root(root, upstream, downstream);
  }

  private static void addEdge(EntityReference from, EntityReference to) {
    admin()
        .lineage()
        .addLineage(
            new AddLineage().withEdge(new EntitiesEdge().withFromEntity(from).withToEntity(to)));
  }

  private static Map<String, String> typed(
      Root root, String typeParameter, Map<String, String> params) {
    Map<String, String> query = new HashMap<>(params);
    query.put("fqn", root.entity().getFullyQualifiedName());
    query.put(typeParameter, root.entity().getType());
    return query;
  }

  private static JsonNode lineage(
      OpenMetadataClient client, String endpoint, Map<String, String> params) {
    return JsonUtils.readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/lineage/" + endpoint,
                null,
                RequestOptions.builder().queryParams(params).build()));
  }

  private static void assertStatus(
      int status, OpenMetadataClient client, String endpoint, Map<String, String> params) {
    OpenMetadataException error =
        assertThrows(OpenMetadataException.class, () -> lineage(client, endpoint, params));
    assertEquals(status, error.getStatusCode(), endpoint + " " + params);
  }

  private static void awaitIndexed(ThrowingRunnable assertion) {
    Awaitility.await().atMost(INDEXED).ignoreExceptions().untilAsserted(assertion);
  }

  private static OpenMetadataClient admin() {
    return SdkClients.adminClient();
  }
}
