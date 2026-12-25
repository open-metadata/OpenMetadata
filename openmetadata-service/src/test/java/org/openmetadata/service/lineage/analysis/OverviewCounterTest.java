package org.openmetadata.service.lineage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.OverviewGroup;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.JoinedPair;

/** How the edges between assets add up to those between their services. */
class OverviewCounterTest {
  private static final int NO_PIPELINE = 0;
  private static final int ORDERS = 1;
  private static final int CUSTOMERS = 2;
  private static final int REPORT = 3;
  private static final int NIGHTLY = 4;
  private static final int HOURLY = 5;
  private static final int SHOP_SERVICE = 6;
  private static final int LOOKER_SERVICE = 7;

  private static final List<LineageNode> NODES =
      List.of(
          node(ORDERS, "table", "shop.db.orders"),
          node(CUSTOMERS, "table", "shop.db.customers"),
          node(REPORT, "dashboard", "looker.report"),
          node(NIGHTLY, "pipeline", "airflow.nightly"),
          node(HOURLY, "pipeline", "airflow.hourly"),
          node(SHOP_SERVICE, "databaseService", "shop"),
          node(LOOKER_SERVICE, "dashboardService", "looker"));

  @Test
  void edgesBetweenTwoServices_addUp() {
    assertEquals(
        Map.of("shop > looker", 2),
        assetEdges(
            new JoinedPair(ORDERS, REPORT, NO_PIPELINE),
            new JoinedPair(CUSTOMERS, REPORT, NO_PIPELINE)));
  }

  @Test
  void anEdgeInsideAService_isNotShown() {
    assertEquals(Map.of(), assetEdges(new JoinedPair(ORDERS, CUSTOMERS, NO_PIPELINE)));
  }

  @Test
  void anEdgeThroughAPipeline_goesThroughThePipelinesService() {
    assertEquals(
        Map.of("shop > airflow", 1, "airflow > looker", 1),
        assetEdges(new JoinedPair(ORDERS, REPORT, NIGHTLY)));
  }

  @Test
  void anEdgeAlsoReportedWithoutItsPipeline_isDrawnOnce() {
    assertEquals(
        Map.of("shop > airflow", 1, "airflow > looker", 1),
        assetEdges(
            new JoinedPair(ORDERS, REPORT, NO_PIPELINE), new JoinedPair(ORDERS, REPORT, NIGHTLY)));
  }

  @Test
  void anEdgeThroughTwoPipelinesOfOneService_countsOnce() {
    assertEquals(
        Map.of("shop > airflow", 1, "airflow > looker", 1),
        assetEdges(
            new JoinedPair(ORDERS, REPORT, NIGHTLY), new JoinedPair(ORDERS, REPORT, HOURLY)));
  }

  @Test
  void anEdgeDrawnBetweenTwoServices_isNoAssetEdge() {
    final CountedOverview overview =
        count(new JoinedPair(SHOP_SERVICE, LOOKER_SERVICE, NO_PIPELINE));

    assertEquals(0, overview.assetEdges().size());
    assertEquals(1, overview.drawn().size());
  }

  @Test
  void aServiceItself_isNotOneOfItsAssets() {
    final Map<String, Integer> assets =
        count().groups().stream()
            .collect(Collectors.toMap(OverviewGroup::getName, OverviewGroup::getAssets));

    assertEquals(Map.of("shop", 2, "looker", 1, "airflow", 2), assets);
  }

  private static Map<String, Integer> assetEdges(final JoinedPair... pairs) {
    final CountedOverview overview = count(pairs);
    final Map<String, Integer> named = new HashMap<>();
    overview
        .assetEdges()
        .forEach(
            (pair, edges) ->
                named.put(
                    overview.groups().get(pair.from()).getName()
                        + " > "
                        + overview.groups().get(pair.to()).getName(),
                    edges));
    return named;
  }

  /** Counts with pages of one row, so that every pair of assets is split over pages. */
  private static CountedOverview count(final JoinedPair... pairs) {
    final OverviewGrouping grouping = new OverviewGrouping();
    final List<JoinedPair> rows = List.of(pairs);
    return new OverviewCounter(OverviewBy.SERVICE, grouping, new ByFirstName(grouping))
        .count(
            last -> NODES.stream().filter(node -> node.nodeKey() > last).limit(1).toList(),
            last -> rows.stream().skip(rows.indexOf(last) + 1L).limit(1).toList());
  }

  /** Groups assets as services do, without looking the services up. */
  private record ByFirstName(OverviewGrouping grouping) implements NodeGrouper {
    @Override
    public int[] groupsOf(final LineageNode node) {
      final String service = node.fqn().split("\\.")[0];
      return new int[] {grouping.numberOf(new OverviewGroup().withKey(service).withName(service))};
    }

    @Override
    public boolean isGroup(final String entityType) {
      return entityType.endsWith("Service");
    }
  }

  private static LineageNode node(final int key, final String type, final String fqn) {
    return LineageNode.of(
        key,
        new EntityReference().withId(new UUID(0, key)).withType(type).withFullyQualifiedName(fqn));
  }
}
