package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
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
 *
 * <p>The step runs on a scratch database holding a copy of this test's own dashboard and its
 * relationship rows, where the edges released versions left are then written. The full walk
 * therefore visits that dashboard alone.
 */
@ExtendWith(TestNamespaceExtension.class)
public class DashboardChartLineageBackfillMigrationIT {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final String RELATIONSHIPS = "entity_relationship";
  private static final String DASHBOARDS = "dashboard_entity";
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

    withCopyOf(
        dashboard,
        scratch -> {
          CollectionDAO dao = scratch.attach(CollectionDAO.class);
          storeReleasedEdges(dao, dashboard, missing, staged, queried, drawn, released);
          String drawnJson = stored(dao, dashboard, drawn).getJson();

          assertEquals(2, backfill(scratch, dashboard));

          assertEquals(
              LineageDetails.Source.DASHBOARD_CHART_LINEAGE,
              details(dao, dashboard, missing).getSource());
          LineageDetails adopted = details(dao, dashboard, staged);
          assertEquals(LineageDetails.Source.DASHBOARD_CHART_LINEAGE, adopted.getSource());
          assertEquals(42L, adopted.getCreatedAt(), "an adopted edge keeps its creation");
          LineageDetails kept = details(dao, dashboard, queried);
          assertEquals(LineageDetails.Source.DASHBOARD_LINEAGE, kept.getSource());
          assertEquals(
              "select 1", kept.getSqlQuery(), "an edge with a query was drawn by another writer");
          assertEquals(
              drawnJson, stored(dao, dashboard, drawn).getJson(), "a drawn edge stays as it is");
          assertEquals(
              LineageDetails.Source.DASHBOARD_LINEAGE,
              details(dao, dashboard, released).getSource(),
              "a chart the dashboard no longer holds is not adopted");
          assertEquals(
              0,
              backfill(scratch, dashboard),
              "a backfilled dashboard needs nothing on a second run");
        });
  }

  @Test
  void theStepReachesEveryDashboard(TestNamespace ns) {
    String service = service(ns);
    Chart chart = chart(ns, service, "chart");
    Dashboard dashboard = dashboard(ns, service, chart);

    withCopyOf(
        dashboard,
        scratch -> {
          CollectionDAO dao = scratch.attach(CollectionDAO.class);
          forgetEdge(dao, dashboard, chart);

          int changed =
              DashboardChartLineageBackfill.backfillAll(
                  scratch, TestSuiteBootstrap.getConnectionType());

          assertEquals(1, changed, "the deleted edge is the one row changed");
          assertEquals(
              LineageDetails.Source.DASHBOARD_CHART_LINEAGE,
              details(dao, dashboard, chart).getSource());
        });
  }

  /** The edges as released versions left them, written over the ones the server keeps. */
  private static void storeReleasedEdges(
      CollectionDAO dao,
      Dashboard dashboard,
      Chart missing,
      Chart staged,
      Chart queried,
      Chart drawn,
      Chart released) {
    forgetEdge(dao, dashboard, missing);
    store(dao, dashboard, staged, STAGE_EDGE);
    store(dao, dashboard, queried, QUERY_EDGE);
    store(dao, dashboard, drawn, DRAWN_EDGE);
    store(dao, dashboard, released, STAGE_EDGE);
  }

  /** A scratch database holding the dashboard's row and every relationship row starting at it. */
  private static void withCopyOf(Dashboard dashboard, Consumer<Handle> body) {
    List<String> id = List.of(dashboard.getId().toString());
    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, DASHBOARDS, RELATIONSHIPS);
          ScratchTables.copyRows(scratch, DASHBOARDS, "id", id);
          ScratchTables.copyRows(scratch, RELATIONSHIPS, "fromId", id);
          body.accept(scratch);
        });
  }

  private static int backfill(Handle scratch, Dashboard dashboard) {
    return DashboardChartLineageBackfill.backfill(
        scratch, TestSuiteBootstrap.getConnectionType(), List.of(dashboard.getId().toString()));
  }

  private static void forgetEdge(CollectionDAO dao, Dashboard from, Chart to) {
    dao.relationshipDAO()
        .delete(from.getId(), Entity.DASHBOARD, to.getId(), Entity.CHART, UPSTREAM);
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

  private static void store(CollectionDAO dao, Dashboard from, Chart to, String lineageJson) {
    dao.relationshipDAO()
        .insert(from.getId(), to.getId(), Entity.DASHBOARD, Entity.CHART, UPSTREAM, lineageJson);
  }

  private static CollectionDAO.EntityRelationshipObject stored(
      CollectionDAO dao, Dashboard from, Chart to) {
    return dao.relationshipDAO().getRecord(from.getId(), to.getId(), UPSTREAM);
  }

  private static LineageDetails details(CollectionDAO dao, Dashboard from, Chart to) {
    CollectionDAO.EntityRelationshipObject row = stored(dao, from, to);
    assertNotNull(row, "a stored dashboard to chart edge is expected");
    return JsonUtils.readValue(row.getJson(), LineageDetails.class);
  }
}
