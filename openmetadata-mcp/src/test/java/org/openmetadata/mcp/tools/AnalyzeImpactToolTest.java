package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.ImpactGroup;
import org.openmetadata.schema.api.lineage.ImpactGroupCount;
import org.openmetadata.schema.api.lineage.ImpactGroupCounts;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.ImpactedAsset;
import org.openmetadata.schema.api.lineage.LineageAnswer;
import org.openmetadata.schema.api.lineage.LineageChange;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageQuery;

/** The question the tool asks for its arguments, and what an agent is told of the answer. */
class AnalyzeImpactToolTest {
  private static final Map<String, Object> ORDERS =
      Map.of("entityType", "table", "fqn", "shop.sales.public.orders");

  @Test
  void onlyTheAsset_isRequired() {
    final LineageQuery query = AnalyzeImpactTool.query(ORDERS);

    assertEquals(LineageDirection.DOWNSTREAM, query.getDirection());
    assertEquals(LineageChange.UNSPECIFIED, query.getChange());
    assertNull(query.getToDepth(), "it goes to the end");
    assertEquals(25, query.getLimit());
    assertThrows(
        IllegalArgumentException.class,
        () -> AnalyzeImpactTool.query(Map.of("entityType", "table")));
  }

  @Test
  void entityTypes_narrowTheAnswerAndNotTheWalk() {
    final LineageQuery query =
        AnalyzeImpactTool.query(
            Map.of(
                "entityType",
                "table",
                "fqn",
                "shop.sales.public.orders",
                "entityTypes",
                List.of("dashboard"),
                "limit",
                100_000));

    assertEquals(
        "{\"query\":{\"terms\":{\"entityType\":[\"dashboard\"]}}}", query.getMatch().getFilter());
    assertNull(query.getStopAt(), "tables on the way are still followed");
    assertEquals(200, query.getLimit());
  }

  @Test
  void anIncompleteAnswer_saysSo() {
    final AnalyzeImpactTool.Result result =
        AnalyzeImpactTool.result(
            answer().withUnmappedEdges(2).withHiddenAssets(1), AnalyzeImpactTool.query(ORDERS));

    assertTrue(result.message().contains("2 edge(s) record no columns"), result.message());
    assertTrue(result.message().contains("1 asset(s) were met"), result.message());
    assertTrue(result.hasMore(), "one of three assets is listed");
    assertEquals(1, result.nextOffset());
  }

  @Test
  void aCompleteAnswer_needsNoNote() {
    final AnalyzeImpactTool.Result result =
        AnalyzeImpactTool.result(answer().withTotal(1), AnalyzeImpactTool.query(ORDERS));

    assertNull(result.message());
    assertFalse(result.hasMore(), "the only asset is listed");
    assertEquals(Map.of("tier", Map.of("Tier.Tier1", 1, "(none)", 2)), result.groups());
    assertEquals("shop.sales.public.daily", result.assets().getFirst().fqn());
  }

  private static LineageAnswer answer() {
    return new LineageAnswer()
        .withTotal(3)
        .withHiddenAssets(0)
        .withGroups(
            List.of(
                new ImpactGroupCounts()
                    .withBy(ImpactGroup.TIER)
                    .withValues(
                        List.of(new ImpactGroupCount().withValue("Tier.Tier1").withAssets(1)))
                    .withWithout(2)))
        .withData(
            List.of(
                new ImpactedAsset()
                    .withAsset(
                        Map.of(
                            "fullyQualifiedName", "shop.sales.public.daily",
                            "entityType", "table"))
                    .withDepth(1)
                    .withResult(ImpactResult.AFFECTED)));
  }
}
