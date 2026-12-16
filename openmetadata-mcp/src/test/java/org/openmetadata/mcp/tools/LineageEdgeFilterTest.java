package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.junit.jupiter.api.Test;
import org.openmetadata.mcp.tools.GetLineageTool.SlimEdge;
import org.openmetadata.mcp.tools.GetLineageTool.SlimLineage;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

class LineageEdgeFilterTest {

  private record Asset(String type, String fqn) {}

  private static final Asset ROOT = new Asset(Entity.TABLE, "snowflake_prod.analytics.core.orders");
  private static final Asset TABLE = new Asset(Entity.TABLE, "snowflake_prod.analytics.mart.daily");
  private static final Asset DASHBOARD = new Asset(Entity.DASHBOARD, "looker.orders_dashboard");
  private static final Asset PAST_DASHBOARD =
      new Asset(Entity.TABLE, "bigquery_prod.rpt.ext.extract");
  private static final Asset TOPIC = new Asset(Entity.TOPIC, "kafka_prod.orders_events");
  private static final Asset RAW_TABLE = new Asset(Entity.TABLE, "snowflake_prod.raw.s.orders_raw");

  private static final Set<String> KNOWN_TYPES = Set.of(Entity.TABLE, Entity.DASHBOARD);

  /** An unterminated quote: the FQN grammar bails on it. */
  private static final String MALFORMED_FQN = "\"unterminated.quote";

  private static SlimEdge edge(Asset from, Asset to) {
    return new SlimEdge(
        from.fqn(),
        to.fqn(),
        null,
        null,
        from.type(),
        to.type(),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /**
   * Upstream: topic and raw table feed the root. Downstream: a table, and a dashboard that feeds a
   * table.
   */
  private static SlimLineage graph() {
    return new SlimLineage(
        ROOT.fqn(),
        null,
        ROOT.type(),
        List.of(edge(TOPIC, ROOT), edge(RAW_TABLE, ROOT)),
        List.of(edge(ROOT, TABLE), edge(ROOT, DASHBOARD), edge(DASHBOARD, PAST_DASHBOARD)));
  }

  private static SlimLineage downstream(Asset... targets) {
    return new SlimLineage(
        ROOT.fqn(),
        null,
        ROOT.type(),
        List.of(),
        Stream.of(targets).map(target -> edge(ROOT, target)).toList());
  }

  private static LineageEdgeFilter.Asset owned(Asset asset) {
    return new LineageEdgeFilter.Asset(asset.type(), asset.fqn());
  }

  private static LineageEdgeFilter filter(
      Set<String> entityTypes, Set<String> excludedEntityTypes, Set<String> services) {
    return new LineageEdgeFilter(entityTypes, excludedEntityTypes, services, Set.of());
  }

  /** The asset each kept edge leads to: the source upstream, the target downstream. */
  private static List<String> farEnds(SlimLineage lineage) {
    return Stream.concat(
            lineage.upstream().stream().map(SlimEdge::fromFQN),
            lineage.downstream().stream().map(SlimEdge::toFQN))
        .toList();
  }

  @Test
  void noFilterReturnsTheGraphUnchanged() {
    LineageEdgeFilter none = filter(Set.of(), Set.of(), Set.of());
    SlimLineage graph = graph();

    LineageEdgeFilter.Result result = none.apply(graph, Set.of());

    assertFalse(none.isActive());
    assertSame(graph, result.lineage());
    assertEquals(0, result.removedEdges());
  }

  /**
   * "No dashboards" drops the edge into the dashboard but keeps the table past it, and an upstream
   * edge is judged by its source. Types match regardless of case.
   */
  @Test
  void anEdgeIsJudgedByTheAssetItLeadsTo() {
    LineageEdgeFilter.Result result =
        filter(Set.of(), Set.of("Dashboard"), Set.of()).apply(graph(), Set.of());

    assertEquals(
        List.of(TOPIC.fqn(), RAW_TABLE.fqn(), TABLE.fqn(), PAST_DASHBOARD.fqn()),
        farEnds(result.lineage()));
    assertEquals(1, result.removedEdges());
  }

  @Test
  void entityTypesKeepOnlyEdgesLeadingToThoseTypes() {
    LineageEdgeFilter.Result result =
        filter(Set.of(Entity.TABLE), Set.of(), Set.of()).apply(graph(), Set.of());

    assertEquals(
        List.of(RAW_TABLE.fqn(), TABLE.fqn(), PAST_DASHBOARD.fqn()), farEnds(result.lineage()));
    assertEquals(2, result.removedEdges());
  }

  /**
   * A service is the FQN's first segment, named plainly even where the FQN quotes it. A one-segment
   * FQN, like a metric's, names no service, and neither does one that does not parse.
   */
  @Test
  void servicesMatchTheFirstFqnSegmentByPlainName() {
    Asset dotted = new Asset(Entity.TABLE, "\"prod.snowflake\".analytics.mart.daily");
    Asset metric = new Asset(Entity.METRIC, "prod");
    Asset malformed = new Asset(Entity.TABLE, MALFORMED_FQN);
    SlimLineage graph = downstream(dotted, TABLE, metric, malformed);

    LineageEdgeFilter.Result result =
        filter(Set.of(), Set.of(), Set.of("Prod.Snowflake", "SNOWFLAKE_PROD", "prod"))
            .apply(graph, Set.of());

    assertEquals(List.of(dotted.fqn(), TABLE.fqn()), farEnds(result.lineage()));
    assertEquals(2, result.removedEdges());
  }

  /** The FQN is parsed only for a services filter, so a malformed one cannot fail a type filter. */
  @Test
  void aMalformedFqnDoesNotFailATypeFilter() {
    assertThrows(ParseCancellationException.class, () -> FullyQualifiedName.getRoot(MALFORMED_FQN));
    SlimLineage graph = downstream(new Asset(Entity.TABLE, MALFORMED_FQN));

    LineageEdgeFilter.Result result =
        assertDoesNotThrow(
            () -> filter(Set.of(Entity.TABLE), Set.of(), Set.of()).apply(graph, Set.of()));

    assertEquals(0, result.removedEdges());
  }

  /** MCP clients send ["table,dashboard"] or [" "] as readily as a clean list. */
  @Test
  void typesAreSplitOnCommasTrimmedAndBlanksAreNoFilter() {
    assertEquals(
        Set.of(Entity.TABLE, Entity.DASHBOARD),
        filter(Set.of("Table, dashboard", " "), Set.of(), Set.of()).entityTypes());
    assertFalse(filter(Set.of(""), Set.of(" "), Set.of()).isActive());
  }

  /** A service or team name may contain a comma: names are trimmed and lower-cased, not split. */
  @Test
  void serviceAndOwnerNamesKeepTheirCommas() {
    LineageEdgeFilter byName =
        new LineageEdgeFilter(Set.of(), Set.of(), Set.of(" Prod, EU "), Set.of("Finance, EMEA"));

    assertEquals(Set.of("prod, eu"), byName.services());
    assertEquals(Set.of("finance, emea"), byName.owners());
  }

  /** The owned assets are read from the graph upstream of this filter; it keeps edges into them. */
  @Test
  void ownersKeepOnlyEdgesLeadingToAssetsTheyOwn() {
    LineageEdgeFilter byOwner =
        new LineageEdgeFilter(Set.of(), Set.of(), Set.of(), Set.of("Data_Team"));

    LineageEdgeFilter.Result result =
        byOwner.apply(graph(), Set.of(owned(RAW_TABLE), owned(PAST_DASHBOARD)));

    assertEquals(Set.of("data_team"), byOwner.owners());
    assertEquals(List.of(RAW_TABLE.fqn(), PAST_DASHBOARD.fqn()), farEnds(result.lineage()));
    assertEquals(3, result.removedEdges());
  }

  /** An edge whose far end is missing from the graph carries a null FQN; it matches no owner. */
  @Test
  void anEdgeWithAnUnknownEndMatchesNoOwner() {
    SlimLineage graph = downstream(new Asset(null, null), TABLE);
    LineageEdgeFilter byOwner =
        new LineageEdgeFilter(Set.of(), Set.of(), Set.of(), Set.of("data_team"));

    LineageEdgeFilter.Result result =
        assertDoesNotThrow(() -> byOwner.apply(graph, Set.of(owned(TABLE))));

    assertEquals(List.of(TABLE.fqn()), farEnds(result.lineage()));
    assertEquals(1, result.removedEdges());
  }

  /** A Superset chart and dashboard can share an FQN; owning one says nothing of the other. */
  @Test
  void anOwnedAssetIsMatchedByTypeAndFqn() {
    Asset dashboard = new Asset(Entity.DASHBOARD, "superset.5");
    Asset chart = new Asset(Entity.CHART, "superset.5");
    SlimLineage graph =
        new SlimLineage(
            ROOT.fqn(),
            null,
            ROOT.type(),
            List.of(),
            List.of(edge(ROOT, dashboard), edge(dashboard, chart)));
    LineageEdgeFilter byOwner =
        new LineageEdgeFilter(Set.of(), Set.of(), Set.of(), Set.of("sales"));

    LineageEdgeFilter.Result result = byOwner.apply(graph, Set.of(owned(dashboard)));

    assertEquals(1, result.lineage().downstream().size());
    assertEquals(Entity.DASHBOARD, result.lineage().downstream().getFirst().toType());
    assertEquals(1, result.removedEdges());
  }

  /** Clients send a lone string as readily as a list: types split on commas, names do not. */
  @Test
  void aLoneStringIsSplitForTypesButIsOneName() {
    LineageEdgeFilter parsed =
        LineageEdgeFilter.fromParams(
            Map.of(
                "entityTypes",
                "table,dashboard",
                "services",
                "Prod, EU",
                "owners",
                "Finance, EMEA"),
            KNOWN_TYPES);

    assertEquals(Set.of(Entity.TABLE, Entity.DASHBOARD), parsed.entityTypes());
    assertEquals(Set.of("prod, eu"), parsed.services());
    assertEquals(Set.of("finance, emea"), parsed.owners());
  }

  /** A mistyped type would exclude nothing, or keep nothing, without saying so: it is an error. */
  @Test
  void anUnknownEntityTypeIsRejectedByName() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                LineageEdgeFilter.fromParams(
                    Map.of("excludeEntityTypes", List.of("dashboards")), KNOWN_TYPES));

    assertTrue(error.getMessage().contains("dashboards"));
    assertDoesNotThrow(
        () -> LineageEdgeFilter.fromParams(Map.of("entityTypes", List.of("Table")), KNOWN_TYPES));
  }
}
