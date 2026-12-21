package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The server keeps one Dashboard to Chart lineage edge for every chart a dashboard holds, whichever
 * client writes the dashboard. ADR:2026-12-04-the-server-owns-dashboard-to-chart-lineage
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class DashboardChartLineageIT {

  private static final LineageDetails.Source SERVER_SOURCE =
      LineageDetails.Source.DASHBOARD_CHART_LINEAGE;
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void creatingADashboardDrawsOneEdgePerChart(TestNamespace ns) {
    String service = service(ns);
    Chart first = chart(ns, service, "first");
    Chart second = chart(ns, service, "second");

    Dashboard dashboard = dashboard(ns, service, "board", first, second);

    assertEquals(
        Map.of(first.getId(), SERVER_SOURCE, second.getId(), SERVER_SOURCE),
        edgeSources(dashboard));
  }

  @Test
  void edgesFollowChartsAddedAndRemovedByPatch(TestNamespace ns) {
    String service = service(ns);
    Chart kept = chart(ns, service, "kept");
    Chart removed = chart(ns, service, "removed");
    Chart added = chart(ns, service, "added");
    Dashboard dashboard = dashboard(ns, service, "board", kept, removed);

    Dashboard fetched =
        SdkClients.adminClient().dashboards().get(dashboard.getId().toString(), "charts");
    fetched.setCharts(List.of(kept.getEntityReference(), added.getEntityReference()));
    SdkClients.adminClient().dashboards().update(dashboard.getId(), fetched);

    assertEquals(
        Map.of(kept.getId(), SERVER_SOURCE, added.getId(), SERVER_SOURCE), edgeSources(dashboard));
  }

  @Test
  void edgesFollowChartsReplacedByPut(TestNamespace ns) throws Exception {
    String service = service(ns);
    Chart before = chart(ns, service, "before");
    Chart after = chart(ns, service, "after");
    Dashboard dashboard = dashboard(ns, service, "board", before);

    CreateDashboard replaced =
        new CreateDashboard()
            .withName(dashboard.getName())
            .withService(service)
            .withCharts(List.of(after.getFullyQualifiedName()));
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, "/v1/dashboards", replaced, null);

    assertEquals(Map.of(after.getId(), SERVER_SOURCE), edgeSources(dashboard));
  }

  @Test
  void bulkCreateDrawsTheEdges(TestNamespace ns) {
    String service = service(ns);
    Chart chart = chart(ns, service, "bulk_chart");
    String name = ns.prefix("bulk_board");

    SdkClients.adminClient()
        .dashboards()
        .bulkCreateOrUpdate(
            List.of(
                new CreateDashboard()
                    .withName(name)
                    .withService(service)
                    .withCharts(List.of(chart.getFullyQualifiedName()))));

    Dashboard dashboard =
        SdkClients.adminClient().dashboards().getByName(FullyQualifiedName.add(service, name));
    assertEquals(Map.of(chart.getId(), SERVER_SOURCE), edgeSources(dashboard));
  }

  @Test
  void anEdgeAnotherWriterDrewIsNeitherReplacedNorRemoved(TestNamespace ns) {
    String service = service(ns);
    Chart held = chart(ns, service, "held");
    Chart drawn = chart(ns, service, "drawn");
    Dashboard dashboard = dashboard(ns, service, "board", held);
    addLineage(dashboard, drawn, new LineageDetails().withDescription("drawn by hand"));

    setCharts(dashboard, held, drawn);
    LineageDetails whileHeld = details(dashboard, drawn);
    setCharts(dashboard, held);

    assertEquals(LineageDetails.Source.MANUAL, whileHeld.getSource());
    assertEquals("drawn by hand", whileHeld.getDescription());
    assertEquals(LineageDetails.Source.MANUAL, details(dashboard, drawn).getSource());
  }

  @Test
  void aStoredEdgeWithoutDetailsIsLeftAloneAndTheOtherChartsStillGetEdges(TestNamespace ns) {
    String service = service(ns);
    Chart held = chart(ns, service, "held");
    Chart bare = chart(ns, service, "bare");
    Chart added = chart(ns, service, "added");
    Dashboard dashboard = dashboard(ns, service, "board", held);
    Entity.getCollectionDAO()
        .relationshipDAO()
        .insert(
            dashboard.getId(),
            bare.getId(),
            Entity.DASHBOARD,
            Entity.CHART,
            Relationship.UPSTREAM.ordinal());

    setCharts(dashboard, held, bare, added);

    Map<UUID, String> stored =
        edges(dashboard).stream()
            .collect(
                Collectors.toMap(
                    EntityRelationshipRecord::getId, edge -> String.valueOf(edge.getJson())));
    assertEquals("null", stored.get(bare.getId()), "a row without details is not rewritten");
    assertEquals(
        SERVER_SOURCE,
        JsonUtils.readValue(stored.get(added.getId()), LineageDetails.class).getSource());
  }

  @Test
  void anOverrideRunDeletingDashboardLineageKeepsTheEdge(TestNamespace ns) throws Exception {
    String service = service(ns);
    Chart chart = chart(ns, service, "chart");
    Dashboard dashboard = dashboard(ns, service, "board", chart);

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/lineage/chart/%s/type/DashboardLineage".formatted(chart.getId()),
            null,
            null);

    assertEquals(Map.of(chart.getId(), SERVER_SOURCE), edgeSources(dashboard));
  }

  @Test
  void theChartsSearchLineageShowsItsDashboard(TestNamespace ns) {
    String service = service(ns);
    Chart chart = chart(ns, service, "searched");
    Dashboard dashboard = dashboard(ns, service, "board", chart);
    OpenMetadataClient client = SdkClients.adminClient();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fqn", chart.getFullyQualifiedName())
            .queryParam("type", Entity.CHART)
            .queryParam("upstreamDepth", "1")
            .queryParam("downstreamDepth", "0")
            .build();

    Awaitility.await("the chart's upstream search lineage holds its dashboard")
        .atMost(Duration.ofSeconds(60))
        .ignoreExceptions()
        .until(() -> searchLineageNodes(client, options).has(dashboard.getFullyQualifiedName()));
  }

  private static JsonNode searchLineageNodes(OpenMetadataClient client, RequestOptions options)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/lineage/getLineage", null, options);
    return MAPPER.readTree(response).path("nodes");
  }

  private static void setCharts(Dashboard dashboard, Chart... charts) {
    Dashboard fetched =
        SdkClients.adminClient().dashboards().get(dashboard.getId().toString(), "charts");
    fetched.setCharts(List.of(charts).stream().map(Chart::getEntityReference).toList());
    SdkClients.adminClient().dashboards().update(dashboard.getId(), fetched);
  }

  private static void addLineage(Dashboard from, Chart to, LineageDetails details) {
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

  private static Map<UUID, LineageDetails.Source> edgeSources(Dashboard dashboard) {
    return edges(dashboard).stream()
        .collect(
            Collectors.toMap(
                EntityRelationshipRecord::getId,
                edge -> JsonUtils.readValue(edge.getJson(), LineageDetails.class).getSource()));
  }

  private static LineageDetails details(Dashboard dashboard, Chart chart) {
    EntityRelationshipRecord edge =
        edges(dashboard).stream()
            .filter(record -> record.getId().equals(chart.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(edge, "an edge from the dashboard to the chart is expected");
    return JsonUtils.readValue(edge.getJson(), LineageDetails.class);
  }

  private static List<EntityRelationshipRecord> edges(Dashboard dashboard) {
    return Entity.getCollectionDAO()
        .relationshipDAO()
        .findTo(dashboard.getId(), Entity.DASHBOARD, Relationship.UPSTREAM.ordinal(), Entity.CHART);
  }

  private static String service(TestNamespace ns) {
    return DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName();
  }

  private static Chart chart(TestNamespace ns, String service, String name) {
    return SdkClients.adminClient()
        .charts()
        .create(
            new CreateChart()
                .withName(ns.prefix(name))
                .withService(service)
                .withChartType(ChartType.Line));
  }

  private static Dashboard dashboard(
      TestNamespace ns, String service, String name, Chart... charts) {
    return SdkClients.adminClient()
        .dashboards()
        .create(
            new CreateDashboard()
                .withName(ns.prefix(name))
                .withService(service)
                .withCharts(List.of(charts).stream().map(Chart::getFullyQualifiedName).toList()));
  }
}
