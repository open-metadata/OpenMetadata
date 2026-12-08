package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v212.DashboardChartLineageBackfill;

/**
 * Released versions drew Dashboard to Chart edges from ingestion with the {@code DashboardLineage}
 * source, and never for dashboards created through the API. The 2.1.2 step adds the missing edges,
 * moves the ingestion-drawn ones to the server's source and keeps every edge another writer drew.
 * Isolated, because the full walk visits every dashboard in the database.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class DashboardChartLineageBackfillMigrationIT {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final String STAGE_EDGE = "{\"source\":\"DashboardLineage\",\"createdAt\":42}";
  private static final String QUERY_EDGE =
      "{\"source\":\"DashboardLineage\",\"sqlQuery\":\"select 1\"}";
  private static final String DRAWN_EDGE = "{\"source\":\"Manual\",\"description\":\"drawn\"}";

  @Test
  void addsMissingEdgesAndAdoptsOnlyTheStageEdges(TestNamespace ns) {
    String service = service(ns);
    Chart missing = chart(ns, service, "missing");
    Chart staged = chart(ns, service, "staged");
    Chart queried = chart(ns, service, "queried");
    Chart drawn = chart(ns, service, "drawn");
    Chart released = chart(ns, service, "released");
    Dashboard dashboard = dashboard(ns, service, missing, staged, queried, drawn);
    dao()
        .relationshipDAO()
        .delete(dashboard.getId(), Entity.DASHBOARD, missing.getId(), Entity.CHART, UPSTREAM);
    store(dashboard, staged, STAGE_EDGE);
    store(dashboard, queried, QUERY_EDGE);
    store(dashboard, drawn, DRAWN_EDGE);
    store(dashboard, released, STAGE_EDGE);
    String drawnJson = stored(dashboard, drawn).getJson();

    assertEquals(2, backfill(dashboard));

    assertEquals(
        LineageDetails.Source.DASHBOARD_CHART_LINEAGE, details(dashboard, missing).getSource());
    LineageDetails adopted = details(dashboard, staged);
    assertEquals(LineageDetails.Source.DASHBOARD_CHART_LINEAGE, adopted.getSource());
    assertEquals(42L, adopted.getCreatedAt(), "an adopted edge keeps its creation");
    LineageDetails kept = details(dashboard, queried);
    assertEquals(LineageDetails.Source.DASHBOARD_LINEAGE, kept.getSource());
    assertEquals(
        "select 1", kept.getSqlQuery(), "an edge with a query was drawn by another writer");
    assertEquals(drawnJson, stored(dashboard, drawn).getJson(), "a drawn edge stays as it is");
    assertEquals(
        LineageDetails.Source.DASHBOARD_LINEAGE,
        details(dashboard, released).getSource(),
        "a chart the dashboard no longer holds is not adopted");
    assertEquals(0, backfill(dashboard), "a backfilled dashboard needs nothing on a second run");
  }

  @Test
  void theStepReachesEveryDashboard(TestNamespace ns) {
    String service = service(ns);
    Chart chart = chart(ns, service, "chart");
    Dashboard dashboard = dashboard(ns, service, chart);
    dao()
        .relationshipDAO()
        .delete(dashboard.getId(), Entity.DASHBOARD, chart.getId(), Entity.CHART, UPSTREAM);

    int changed =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    DashboardChartLineageBackfill.backfillAll(
                        handle, TestSuiteBootstrap.getConnectionType()));

    assertTrue(changed >= 1, "the deleted edge is one of the rows changed");
    assertEquals(
        LineageDetails.Source.DASHBOARD_CHART_LINEAGE, details(dashboard, chart).getSource());
  }

  private static int backfill(Dashboard dashboard) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                DashboardChartLineageBackfill.backfill(
                    handle,
                    TestSuiteBootstrap.getConnectionType(),
                    List.of(dashboard.getId().toString())));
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

  private static Dashboard dashboard(TestNamespace ns, String service, Chart... charts) {
    return SdkClients.adminClient()
        .dashboards()
        .create(
            new CreateDashboard()
                .withName(ns.prefix("board"))
                .withService(service)
                .withCharts(List.of(charts).stream().map(Chart::getFullyQualifiedName).toList()));
  }

  private static void store(Dashboard from, Chart to, String lineageJson) {
    dao()
        .relationshipDAO()
        .insert(from.getId(), to.getId(), Entity.DASHBOARD, Entity.CHART, UPSTREAM, lineageJson);
  }

  private static CollectionDAO.EntityRelationshipObject stored(Dashboard from, Chart to) {
    return dao().relationshipDAO().getRecord(from.getId(), to.getId(), UPSTREAM);
  }

  private static LineageDetails details(Dashboard from, Chart to) {
    CollectionDAO.EntityRelationshipObject row = stored(from, to);
    assertNotNull(row, "a stored dashboard to chart edge is expected");
    return JsonUtils.readValue(row.getJson(), LineageDetails.class);
  }

  private static CollectionDAO dao() {
    return Entity.getCollectionDAO();
  }
}
