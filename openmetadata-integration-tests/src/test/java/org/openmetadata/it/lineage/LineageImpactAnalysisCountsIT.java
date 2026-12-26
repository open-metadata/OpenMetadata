package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.CsvJobClient;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Impact Analysis counts on a lineage where one table is reached through two paths:
 *
 * <pre>
 *   grandparent → parent → root → a → b → c
 *                               root → b
 *                                      a → d
 * </pre>
 *
 * b is a direct child and also a grandchild through a, so it is counted once, at depth 1, by the
 * table view, its badge, the depth-1 view and getPaginationInfo alike. b, c and d are Tier1 and a
 * is not, so a Tier1 view shows d, whose only parent it leaves out. The walk logic itself is
 * covered by {@code LineageDepthWalkTest}; these cases check what the API and export return.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class LineageImpactAnalysisCountsIT {

  /** How long a new lineage takes to reach the search index. */
  private static final Duration INDEXED = Duration.ofSeconds(90);

  /** How long a delete takes to leave the pages: its search writes and cache invalidation. */
  private static final Duration DELETE_SEEN = Duration.ofSeconds(30);

  private static final Duration POLL = Duration.ofMillis(500);
  private static final Map<String, String> RECURSIVE_HARD_DELETE =
      Map.of("hardDelete", "true", "recursive", "true");
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String TIER1_FILTER =
      "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"tier.tagFQN\":\"Tier.Tier1\"}}]}}}";
  private static final TagLabel TIER1 =
      new TagLabel()
          .withTagFQN("Tier.Tier1")
          .withSource(TagLabel.TagSource.CLASSIFICATION)
          .withLabelType(TagLabel.LabelType.MANUAL);

  private OpenMetadataClient client;
  private TestNamespace namespace;
  private DatabaseService databaseService;
  private DashboardService dashboardService;
  private DatabaseSchema schema;
  private Table root;
  private Table a;
  private Table b;
  private Table c;
  private Table d;

  @BeforeAll
  void setUp() {
    client = SdkClients.adminClient();
    namespace = new TestNamespace("LineageImpactCountsIT");
    databaseService = DatabaseServiceTestFactory.createPostgres(namespace);
    dashboardService = DashboardServiceTestFactory.createLooker(namespace);
    schema = DatabaseSchemaTestFactory.createSimple(namespace, databaseService);

    Table grandparent = table("grandparent", null);
    Table parent = table("parent", null);
    root = table("root", null);
    a = table("a", null);
    b = table("b", TIER1);
    c = table("c", TIER1);
    d = table("d", TIER1);

    edge(grandparent, parent);
    edge(parent, root);
    edge(root, a);
    edge(root, b);
    edge(a, b);
    edge(b, c);
    edge(a, d);

    Awaitility.await("lineage of " + root.getName() + " indexed")
        .atMost(INDEXED)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                nodeDepths(entityCount("Downstream", 3, null), fqn(root)).size() == 4
                    && nodeDepths(entityCount("Upstream", 3, null), fqn(root)).size() == 2);
  }

  @AfterAll
  void tearDown() {
    client.databaseServices().delete(databaseService.getId().toString(), RECURSIVE_HARD_DELETE);
    client.dashboardServices().delete(dashboardService.getId().toString(), RECURSIVE_HARD_DELETE);
  }

  @Test
  void thePageItsBadgeAndThePaginationInfoCountEachTableOnceAtItsShallowestDepth()
      throws Exception {
    JsonNode page = entityCount(3, null);
    Map<Integer, Integer> badge =
        depthCounts(page.path("paginationInfo").path("downstreamDepthInfo"));
    JsonNode paginationInfo = paginationInfo(fqn(root), 2, 3);

    assertEquals(Map.of(0, 1, 1, 2, 2, 2), badge);
    assertEquals(Map.of(fqn(a), 1, fqn(b), 1, fqn(c), 2, fqn(d), 2), nodeDepths(page, fqn(root)));
    assertEquals(Map.of(fqn(a), 1, fqn(b), 1), nodeDepths(entityCount(1, null), fqn(root)));
    assertEquals(badge, depthCounts(paginationInfo.path("downstreamDepthInfo")));
    assertEquals(Map.of(0, 1, 1, 1, 2, 1), depthCounts(paginationInfo.path("upstreamDepthInfo")));
  }

  @Test
  void aFilteredPageCountsEachMatchOnceAndItsExportListsEveryAssetItShows() throws Exception {
    JsonNode page = entityCount(3, TIER1_FILTER);
    Map<String, Set<String>> sourcesByImpacted = exportSources(root, TIER1_FILTER);

    assertEquals(
        Map.of(0, 1, 1, 1, 2, 2),
        depthCounts(page.path("paginationInfo").path("downstreamDepthInfo")));
    assertEquals(Map.of(fqn(b), 1, fqn(c), 2, fqn(d), 2), nodeDepths(page, fqn(root)));
    assertEquals(Set.of(fqn(b), fqn(c), fqn(d)), sourcesByImpacted.keySet());
    assertEquals(Set.of(fqn(a)), sourcesByImpacted.get(fqn(d)));
  }

  /**
   * A chart and a dashboard of one name share an FQN. The lineage reaches the chart; the dashboard
   * is fed by a table the lineage never reaches. The table and the export list the chart with its
   * edge from the root, not the dashboard in its place.
   */
  @Test
  void aChartSharingItsNameWithADashboardIsListedAndExportedAsTheChart() throws Exception {
    Table source = table("same_name_source", null);
    Table elsewhere = table("same_name_elsewhere", null);
    String name = namespace.prefix("same_name");
    Chart chart =
        client
            .charts()
            .create(
                new CreateChart()
                    .withName(name)
                    .withService(dashboardService.getFullyQualifiedName())
                    .withChartType(ChartType.Bar));
    Dashboard dashboard =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(name)
                    .withService(dashboardService.getFullyQualifiedName()));
    assertEquals(chart.getFullyQualifiedName(), dashboard.getFullyQualifiedName());
    edge(reference(source), new EntityReference().withId(chart.getId()).withType("chart"));
    edge(
        reference(elsewhere),
        new EntityReference().withId(dashboard.getId()).withType("dashboard"));

    Awaitility.await("the lineage of " + source.getName() + " lists the chart")
        .atMost(INDEXED)
        .pollInterval(POLL)
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    chart.getId().toString(),
                    entityCount(fqn(source), "Downstream", 3, null)
                        .path("nodes")
                        .path(chart.getFullyQualifiedName())
                        .path("entity")
                        .path("id")
                        .asText()));
    assertEquals(
        Map.of(chart.getFullyQualifiedName(), Set.of(fqn(source))), exportSources(source, null));
  }

  /**
   * A hard delete leaves the deleted asset's edge on its children's documents. The lineage of the
   * asset it fed still reads without it, in both directions and in the pagination info.
   */
  @Test
  void aHardDeletedParentLeavesTheLineageOfWhatItFedReadable() throws Exception {
    Table up = table("hard_deleted_up", null);
    Table middle = table("hard_deleted_middle", null);
    Table down = table("hard_deleted_down", null);
    edge(up, middle);
    edge(middle, down);
    Awaitility.await("lineage of " + middle.getName() + " indexed")
        .atMost(INDEXED)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> upstreamOf(middle).size() == 1);

    client.tables().delete(up.getId().toString(), Map.of("hardDelete", "true"));

    Awaitility.await("the hard-deleted parent leaves the upstream page")
        .atMost(DELETE_SEEN)
        .pollInterval(POLL)
        .untilAsserted(() -> assertEquals(Map.of(), upstreamOf(middle)));
    assertEquals(Map.of(fqn(down), 1), downstreamOf(middle));
    assertEquals(
        Map.of(0, 1), depthCounts(paginationInfo(fqn(middle), 1, 1).path("upstreamDepthInfo")));
  }

  /**
   * Deleting an asset drops it from the next read of a lineage already read, whose page and walk
   * are cached: a soft-deleted child is no longer listed or counted, and a hard-deleted one is left
   * off without an error.
   */
  @Test
  void aDeletedAssetLeavesTheNextPageOfALineageAlreadyRead() throws Exception {
    Table origin = table("cached_origin", null);
    Table x = table("cached_x", null);
    Table y = table("cached_y", null);
    Table z = table("cached_z", null);
    edge(origin, x);
    edge(origin, y);
    edge(origin, z);
    Awaitility.await("lineage of " + origin.getName() + " indexed")
        .atMost(INDEXED)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> downstreamOf(origin).size() == 3);

    client.tables().delete(z.getId().toString());
    Awaitility.await("the soft-deleted child leaves the page and the count")
        .atMost(DELETE_SEEN)
        .pollInterval(POLL)
        .untilAsserted(
            () -> {
              JsonNode page = entityCount(fqn(origin), "Downstream", 1, null);
              assertEquals(Map.of(fqn(x), 1, fqn(y), 1), nodeDepths(page, fqn(origin)));
              assertEquals(
                  Map.of(0, 1, 1, 2),
                  depthCounts(page.path("paginationInfo").path("downstreamDepthInfo")));
            });

    client.tables().delete(y.getId().toString(), Map.of("hardDelete", "true"));
    Awaitility.await("the hard-deleted child leaves the page")
        .atMost(DELETE_SEEN)
        .pollInterval(POLL)
        .untilAsserted(() -> assertEquals(Map.of(fqn(x), 1), downstreamOf(origin)));
  }

  private Map<String, Integer> upstreamOf(Table table) throws Exception {
    return nodeDepths(entityCount(fqn(table), "Upstream", 1, null), fqn(table));
  }

  private Map<String, Integer> downstreamOf(Table table) throws Exception {
    return nodeDepths(entityCount(fqn(table), "Downstream", 1, null), fqn(table));
  }

  /** Each impacted asset of a downstream export of {@code from}, with the sources it is fed by. */
  private Map<String, Set<String>> exportSources(Table from, String queryFilter) throws Exception {
    CsvJobClient jobs = CsvJobClient.onDefaultServer();
    String jobId =
        jobs.startExport(
            "/v1/lineage/exportByEntityCountAsync?entityType=table&direction=Downstream"
                + "&nodeDepth=3&maxDepth=3&includeDeleted=false&fqn="
                + URLEncoder.encode(fqn(from), StandardCharsets.UTF_8)
                + (queryFilter == null
                    ? ""
                    : "&query_filter=" + URLEncoder.encode(queryFilter, StandardCharsets.UTF_8)));
    jobs.awaitJobStatus(jobId, "COMPLETED");
    List<CSVRecord> rows =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .build()
            .parse(new StringReader(jobs.downloadResult(jobId).body()))
            .getRecords();
    Map<String, Set<String>> sourcesByImpacted = new HashMap<>();
    rows.forEach(
        row ->
            sourcesByImpacted
                .computeIfAbsent(row.get("toEntityFQN"), impacted -> new HashSet<>())
                .add(row.get("fromEntityFQN")));
    return sourcesByImpacted;
  }

  private Table table(String name, TagLabel tier) {
    CreateTable create =
        new CreateTable()
            .withName(namespace.prefix(name))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(ColumnBuilder.of("id", "INT").build()));
    if (tier != null) {
      create.withTags(List.of(tier));
    }
    return client.tables().create(create);
  }

  private void edge(Table from, Table to) {
    edge(reference(from), reference(to));
  }

  private void edge(EntityReference from, EntityReference to) {
    client
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from)
                        .withToEntity(to)
                        .withLineageDetails(
                            new LineageDetails().withSource(LineageDetails.Source.MANUAL))));
  }

  private static EntityReference reference(Table table) {
    return new EntityReference().withId(table.getId()).withType("table");
  }

  private JsonNode entityCount(int depth, String queryFilter) throws Exception {
    return entityCount(fqn(root), "Downstream", depth, queryFilter);
  }

  private JsonNode entityCount(String direction, int depth, String queryFilter) throws Exception {
    return entityCount(fqn(root), direction, depth, queryFilter);
  }

  private JsonNode entityCount(String rootFqn, String direction, int depth, String queryFilter)
      throws Exception {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fqn", rootFqn)
            .queryParam("entityType", "table")
            .queryParam("direction", direction)
            .queryParam("nodeDepth", String.valueOf(depth))
            .queryParam("maxDepth", String.valueOf(depth))
            .queryParam("upstreamDepth", String.valueOf(depth))
            .queryParam("downstreamDepth", String.valueOf(depth))
            .queryParam("from", "0")
            .queryParam("size", "50")
            .queryParam("include_pagination_info", "true");
    if (queryFilter != null) {
      options.queryParam("query_filter", queryFilter);
    }
    return MAPPER.readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/lineage/getLineageByEntityCount", null, options.build()));
  }

  private JsonNode paginationInfo(String rootFqn, int upstreamDepth, int downstreamDepth)
      throws Exception {
    return MAPPER.readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/lineage/getPaginationInfo",
                null,
                RequestOptions.builder()
                    .queryParam("fqn", rootFqn)
                    .queryParam("type", "table")
                    .queryParam("upstreamDepth", String.valueOf(upstreamDepth))
                    .queryParam("downstreamDepth", String.valueOf(downstreamDepth))
                    .build()));
  }

  private static Map<Integer, Integer> depthCounts(JsonNode depthInfo) {
    Map<Integer, Integer> counts = new HashMap<>();
    depthInfo.forEach(
        depth -> counts.put(depth.path("depth").asInt(), depth.path("entityCount").asInt()));
    return counts;
  }

  private static Map<String, Integer> nodeDepths(JsonNode page, String rootFqn) {
    Map<String, Integer> depths = new HashMap<>();
    page.path("nodes")
        .fields()
        .forEachRemaining(
            node -> {
              if (!node.getKey().equals(rootFqn)) {
                depths.put(node.getKey(), node.getValue().path("nodeDepth").asInt());
              }
            });
    return depths;
  }

  private static String fqn(Table table) {
    return table.getFullyQualifiedName();
  }
}
