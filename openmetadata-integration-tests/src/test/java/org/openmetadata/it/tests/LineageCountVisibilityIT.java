package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The lineage graph's node counts and the pagination info of an entity-count page and of {@code
 * getPaginationInfo} cover only the assets that caller may view in both directions. Entity-count
 * pages are cut from those assets, so the counts and the pages agree.
 * A caller who may view every asset gets the counts and pages an admin gets.
 *
 * <p>The fixture: one table each side of the root that the restricted caller may not view, and one
 * it may. The tables the caller may not view sort first, so a page cut from the wrong set is
 * detectable.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class LineageCountVisibilityIT {

  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final String TABLE_INDEX = "table_search_index";
  private static final String NODE_LEVEL_FILTER =
      "{\"query\":{\"bool\":{\"must_not\":[{\"term\":{\"tier.tagFQN\":\"Tier.Tier1\"}}]}}}";

  private record Fixture(
      Table root, Table hiddenUp, Table visibleUp, Table hiddenDown, Table visibleDown) {}

  /** totalUpstream, totalDownstream, and entity count by depth for each direction. */
  private record Counts(
      int totalUpstream,
      int totalDownstream,
      Map<Integer, Integer> upstreamByDepth,
      Map<Integer, Integer> downstreamByDepth,
      int maxUpstreamDepth,
      int maxDownstreamDepth) {}

  @Test
  void countsAndPages_tagConditionedDeny_coverOnlyViewableAssets(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("tagcount"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");

    assertCountsExcludeOneAssetEachWay(restricted, f);
    assertPagesStartWithViewableAssets(restricted, f);
    assertGraphCounts(restricted, f, 1);
  }

  @Test
  void countsAndPages_ownerConditionedDeny_coverOnlyOwnedAssets(TestNamespace ns) {
    User user =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("ownercount"), Entity.TABLE, MetadataOperation.VIEW_BASIC, "!isOwner()");
    OpenMetadataClient restricted =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    Fixture f = fixture(ns, List.of(), List.of(user.getEntityReference()), List.of());

    assertCountsExcludeOneAssetEachWay(restricted, f);
    assertPagesStartWithViewableAssets(restricted, f);
    assertGraphCounts(restricted, f, 1);
  }

  @Test
  void countsAndPages_admin_coverEveryAsset(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    OpenMetadataClient admin = SdkClients.adminClient();

    // Upstream page, upstream to depth 1 and downstream to depth 2.
    Counts entityCount = counts(admin, upstreamPage(f, 0, 50, ""));
    assertEquals(3, entityCount.totalUpstream());
    assertEquals(Map.of(0, 1, 1, 2), entityCount.upstreamByDepth());
    assertEquals(3, entityCount.totalDownstream());
    assertEquals(Map.of(0, 1, 1, 2), entityCount.downstreamByDepth());

    Counts paginationInfo = counts(admin, paginationInfoPath(f, ""));
    assertEquals(2, paginationInfo.totalUpstream());
    assertEquals(3, paginationInfo.totalDownstream());

    assertPageNeighbours(admin, upstreamPage(f, 0, 1, ""), f, f.hiddenUp());
    assertPageNeighbours(admin, downstreamPage(f, 0, 1), f, f.hiddenDown());
    assertGraphCounts(admin, f, 2);
  }

  @Test
  void countsAndPages_botThatViewsEverything_matchAdmin(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    assertSameAsAdmin(SdkClients.botClient(), f);
  }

  @Test
  void countsAndPages_ordinaryCallerThatViewsEverything_matchAdmin(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    assertSameAsAdmin(ordinaryUser(ns), f);
  }

  private static void assertSameAsAdmin(OpenMetadataClient caller, Fixture f) {
    OpenMetadataClient admin = SdkClients.adminClient();
    for (Map.Entry<String, String> path : countPaths(f).entrySet()) {
      assertEquals(counts(admin, path.getValue()), counts(caller, path.getValue()), path.getKey());
    }
    assertPageNeighbours(caller, upstreamPage(f, 0, 1, ""), f, f.hiddenUp());
    assertPageNeighbours(caller, downstreamPage(f, 0, 1), f, f.hiddenDown());
    assertGraphCounts(caller, f, 2);
  }

  private static void assertGraphCounts(
      OpenMetadataClient caller, Fixture fixture, int expectedCount) {
    String rootFqn = fixture.root().getFullyQualifiedName();
    String filtered = "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER);
    assertAll(
        () -> assertGraphRootCounts(caller, rootFqn, "&size=1", expectedCount),
        () -> assertGraphRootCounts(caller, rootFqn, "&size=1" + filtered, expectedCount),
        () -> assertGraphCount(caller, fixture.visibleDown(), rootFqn, "Upstream", expectedCount),
        () -> assertGraphCount(caller, fixture.visibleUp(), rootFqn, "Downstream", expectedCount));
  }

  private static void assertGraphRootCounts(
      OpenMetadataClient caller, String rootFqn, String options, int expectedCount) {
    JsonNode graph = getGraph(caller, rootFqn, "", options);
    assertAll(
        () -> assertNodeCount(graph, rootFqn, "Upstream", expectedCount),
        () -> assertNodeCount(graph, rootFqn, "Downstream", expectedCount));
  }

  private static void assertGraphCount(
      OpenMetadataClient caller,
      Table anchor,
      String nodeFqn,
      String direction,
      int expectedCount) {
    JsonNode graph = getGraph(caller, anchor.getFullyQualifiedName(), "/" + direction, "");
    assertNodeCount(graph, nodeFqn, direction, expectedCount);
  }

  private static JsonNode getGraph(
      OpenMetadataClient caller, String rootFqn, String suffix, String options) {
    return JsonUtils.readTree(
        get(
            caller,
            "/v1/lineage/getLineage"
                + suffix
                + "?fqn="
                + encodeURIComponent(rootFqn)
                + "&type=table&upstreamDepth=2&downstreamDepth=2"
                + options));
  }

  private static void assertNodeCount(
      JsonNode graph, String fqn, String direction, int expectedCount) {
    JsonNode paging = graph.path("nodes").path(fqn).path("paging");
    assertEquals(expectedCount, paging.path("entity" + direction + "Count").asInt(-1), direction);
  }

  /** Each count path, for the restricted caller, counts one asset fewer each way than for admin. */
  private static void assertCountsExcludeOneAssetEachWay(OpenMetadataClient restricted, Fixture f) {
    OpenMetadataClient admin = SdkClients.adminClient();
    for (Map.Entry<String, String> path : countPaths(f).entrySet()) {
      Counts all = counts(admin, path.getValue());
      Counts seen = counts(restricted, path.getValue());
      String where = path.getKey() + ": admin " + all + ", restricted " + seen;
      assertEquals(all.totalUpstream() - 1, seen.totalUpstream(), where);
      assertEquals(all.totalDownstream() - 1, seen.totalDownstream(), where);
      assertOneFewerAtOneDepth(all.upstreamByDepth(), seen.upstreamByDepth(), where);
      assertOneFewerAtOneDepth(all.downstreamByDepth(), seen.downstreamByDepth(), where);
      assertEquals(all.maxUpstreamDepth(), seen.maxUpstreamDepth(), where);
      assertEquals(all.maxDownstreamDepth(), seen.maxDownstreamDepth(), where);
    }
  }

  /** A page of one starts with the viewable neighbour, and the next page holds no neighbour. */
  private static void assertPagesStartWithViewableAssets(OpenMetadataClient restricted, Fixture f) {
    assertPageNeighbours(restricted, upstreamPage(f, 0, 1, ""), f, f.visibleUp());
    assertPageNeighbours(restricted, upstreamPage(f, 1, 1, ""), f, null);
    assertPageNeighbours(restricted, downstreamPage(f, 0, 1), f, f.visibleDown());
    assertPageNeighbours(restricted, downstreamPage(f, 1, 1), f, null);
  }

  private static void assertOneFewerAtOneDepth(
      Map<Integer, Integer> all, Map<Integer, Integer> seen, String where) {
    int fewer = 0;
    for (Map.Entry<Integer, Integer> depth : all.entrySet()) {
      int difference = depth.getValue() - seen.getOrDefault(depth.getKey(), 0);
      assertTrue(difference >= 0, where);
      fewer += difference;
    }
    assertTrue(all.keySet().containsAll(seen.keySet()), where);
    assertEquals(1, fewer, where);
  }

  private static void assertPageNeighbours(
      OpenMetadataClient caller, String path, Fixture f, Table expectedNeighbour) {
    JsonNode page = JsonUtils.readTree(get(caller, path));
    List<String> neighbours = new ArrayList<>();
    page.path("nodes").fieldNames().forEachRemaining(neighbours::add);
    neighbours.remove(f.root().getFullyQualifiedName());
    if (expectedNeighbour == null) {
      assertTrue(neighbours.isEmpty(), path + " -> " + neighbours);
    } else {
      assertEquals(List.of(expectedNeighbour.getFullyQualifiedName()), neighbours, path);
    }
  }

  /** Every count path, by name: entity-count pages of each shape, and getPaginationInfo. */
  private static Map<String, String> countPaths(Fixture f) {
    Map<String, String> paths = new LinkedHashMap<>();
    paths.put("entity count, upstream page", upstreamPage(f, 0, 50, ""));
    paths.put("entity count, upstream counts only", upstreamPage(f, 0, 0, ""));
    paths.put("entity count, downstream page", downstreamPage(f, 0, 50));
    paths.put(
        "entity count, no node depth", byEntityCount(f, "Upstream", "&maxDepth=1", 0, 50, ""));
    paths.put(
        "entity count, column filter",
        upstreamPage(f, 0, 50, "&column_filter=" + encodeURIComponent("columnName:id")));
    paths.put(
        "entity count, node-level filter",
        upstreamPage(f, 0, 50, "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER)));
    paths.put("getPaginationInfo", paginationInfoPath(f, ""));
    paths.put(
        "getPaginationInfo, node-level filter",
        paginationInfoPath(f, "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER)));
    return paths;
  }

  /** An upstream page of depth 1, with the other direction counted too. */
  private static String upstreamPage(Fixture f, int from, int size, String extra) {
    return byEntityCount(f, "Upstream", "&nodeDepth=1&maxDepth=1", from, size, extra);
  }

  private static String downstreamPage(Fixture f, int from, int size) {
    return byEntityCount(f, "Downstream", "&nodeDepth=1&maxDepth=1", from, size, "");
  }

  private static String byEntityCount(
      Fixture f, String direction, String depth, int from, int size, String extra) {
    return "/v1/lineage/getLineageByEntityCount?fqn="
        + encodeURIComponent(f.root().getFullyQualifiedName())
        + "&entityType=table&direction="
        + direction
        + depth
        + "&upstreamDepth=1&downstreamDepth=2&from="
        + from
        + "&size="
        + size
        + "&include_pagination_info=true"
        + extra;
  }

  private static String paginationInfoPath(Fixture f, String extra) {
    return "/v1/lineage/getPaginationInfo?fqn="
        + encodeURIComponent(f.root().getFullyQualifiedName())
        + "&type=table&upstreamDepth=2&downstreamDepth=2"
        + extra;
  }

  private static Counts counts(OpenMetadataClient caller, String path) {
    JsonNode body = JsonUtils.readTree(get(caller, path));
    JsonNode info = body.has("paginationInfo") ? body.get("paginationInfo") : body;
    assertFalse(info.isMissingNode() || info.isNull(), path + " has no pagination info");
    return new Counts(
        info.path("totalUpstreamEntities").asInt(),
        info.path("totalDownstreamEntities").asInt(),
        byDepth(info.path("upstreamDepthInfo")),
        byDepth(info.path("downstreamDepthInfo")),
        info.path("maxUpstreamDepth").asInt(),
        info.path("maxDownstreamDepth").asInt());
  }

  private static Map<Integer, Integer> byDepth(JsonNode depthInfo) {
    Map<Integer, Integer> counts = new TreeMap<>();
    depthInfo.forEach(d -> counts.put(d.path("depth").asInt(), d.path("entityCount").asInt()));
    return counts;
  }

  private static String get(OpenMetadataClient caller, String path) {
    return caller.getHttpClient().executeForString(HttpMethod.GET, path, null, null);
  }

  /**
   * hiddenUp, visibleUp → root → hiddenDown, visibleDown. The hidden tables carry {@code
   * hiddenTags}; the visible ones and the root are owned by {@code visibleOwners}.
   */
  private static Fixture fixture(
      TestNamespace ns,
      List<TagLabel> hiddenTags,
      List<EntityReference> visibleOwners,
      List<EntityReference> hiddenOwners) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table hiddenUp = table(ns, schema, "count_a_up", hiddenTags, hiddenOwners);
    Table visibleUp = table(ns, schema, "count_b_up", List.of(), visibleOwners);
    Table root = table(ns, schema, "count_root", List.of(), visibleOwners);
    Table hiddenDown = table(ns, schema, "count_c_down", hiddenTags, hiddenOwners);
    Table visibleDown = table(ns, schema, "count_d_down", List.of(), visibleOwners);
    edge(hiddenUp, root);
    edge(visibleUp, root);
    edge(root, hiddenDown);
    edge(root, visibleDown);
    Fixture f = new Fixture(root, hiddenUp, visibleUp, hiddenDown, visibleDown);
    awaitIndexed(f);
    return f;
  }

  private static Table table(
      TestNamespace ns,
      DatabaseSchema schema,
      String name,
      List<TagLabel> tags,
      List<EntityReference> owners) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withTags(tags)
                .withOwners(owners)
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
  }

  private static void edge(Table from, Table to) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())
                        .withLineageDetails(
                            new LineageDetails()
                                .withColumnsLineage(
                                    List.of(
                                        new ColumnLineage()
                                            .withFromColumns(
                                                List.of(from.getFullyQualifiedName() + ".id"))
                                            .withToColumn(to.getFullyQualifiedName() + ".id"))))));
  }

  /**
   * Waits for every edge in the search documents, which the lineage is walked on, rather than for a
   * lineage response, which may be cached before the last edge is indexed.
   */
  private static void awaitIndexed(Fixture f) {
    SearchDocs.awaitDoc(TABLE_INDEX, f.root().getId(), doc -> upstreamCount(doc) == 2);
    SearchDocs.awaitDoc(TABLE_INDEX, f.hiddenDown().getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, f.visibleDown().getId(), doc -> upstreamCount(doc) == 1);
  }

  private static int upstreamCount(JsonNode doc) {
    return doc.path("upstreamLineage").size();
  }

  /** A user with no role, whom the organization's default policy lets view every table. */
  private static OpenMetadataClient ordinaryUser(TestNamespace ns) {
    String name = ns.shortPrefix("viewer");
    String email = name + "@test.openmetadata.org";
    User user =
        SdkClients.adminClient().users().create(new CreateUser().withName(name).withEmail(email));
    ns.trackRoot(Entity.USER, user.getId());
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  private static TagLabel piiSensitive() {
    return new TagLabel()
        .withTagFQN(PII_SENSITIVE)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
