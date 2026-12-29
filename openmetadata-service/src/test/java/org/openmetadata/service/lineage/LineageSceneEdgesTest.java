package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageSceneEdge;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.lineage.NodeInformation;

class LineageSceneEdgesTest {
  private static final String WIDE_VIEW = "db.wide_view";
  private static final String FOCUS = "db.focus";
  private static final String NEIGHBOUR = "db.neighbour";

  @Test
  void fieldSceneCapsTotalFieldEdges() {
    List<LineageSceneEdge> edges = columnEdges(WIDE_VIEW, FOCUS, 500);

    assertEquals(120, LineageSceneEdges.limitFieldEdges(edges, 200).size());
    assertEquals(50, LineageSceneEdges.limitFieldEdges(edges, 50).size());
  }

  @Test
  void wideAssetPairDoesNotCrowdOutNeighbours() {
    List<LineageSceneEdge> neighbourEdges = columnEdges(FOCUS, NEIGHBOUR, 5);
    List<LineageSceneEdge> edges =
        Stream.concat(columnEdges(WIDE_VIEW, FOCUS, 150).stream(), neighbourEdges.stream())
            .toList();

    List<LineageSceneEdge> visible = LineageSceneEdges.limitFieldEdges(edges, 200);

    assertEquals(120, visible.size());
    assertTrue(visible.containsAll(neighbourEdges));
  }

  @Test
  void enrichIndexedUpstreamLineageSkipsEntitiesWithNonUuidIds() {
    Map<String, Object> syntheticEntity =
        Map.of(
            "id",
            "__lineage_scene_count__.snowflake.table",
            "entityType",
            "table",
            "fullyQualifiedName",
            "__lineage_scene_count__.snowflake.table",
            "upstreamLineage",
            List.of(
                Map.of(
                    "docId",
                    "edge-1",
                    "fromEntity",
                    Map.of("fullyQualifiedName", "snowflake.db.schema.raw"))));
    SearchLineageResult lineage =
        new SearchLineageResult()
            .withNodes(
                new LinkedHashMap<>(
                    Map.of(
                        "__lineage_scene_count__.snowflake.table",
                        new NodeInformation().withEntity(syntheticEntity))))
            .withUpstreamEdges(new LinkedHashMap<>())
            .withDownstreamEdges(new LinkedHashMap<>());

    LineageSceneEdges.enrichIndexedUpstreamLineage(lineage);

    assertTrue(lineage.getUpstreamEdges().isEmpty());
  }

  @Test
  void entityReferenceValueAppliesStoredPipelineTypeWhenIndexedMapOmitsType() {
    UUID pipelineId = UUID.randomUUID();
    Map<String, Object> indexedPipeline =
        Map.of(
            "id",
            pipelineId.toString(),
            "name",
            "orders_etl",
            "fullyQualifiedName",
            "airflow.orders_etl",
            "tasks",
            List.of(Map.of("name", "huge_task")));

    EntityReference ref = LineageSceneEdges.entityReferenceValue(indexedPipeline, "pipeline");

    assertEquals(pipelineId, ref.getId());
    assertEquals("pipeline", ref.getType());
    assertEquals("orders_etl", ref.getName());
    assertEquals("airflow.orders_etl", ref.getFullyQualifiedName());
  }

  @Test
  void entityReferenceValueAppliesStoredTypeOnEntityReferenceWithoutMutatingInput() {
    UUID pipelineId = UUID.randomUUID();
    EntityReference missingType = new EntityReference().withId(pipelineId).withName("orders_etl");
    EntityReference mismatchedType =
        new EntityReference().withId(pipelineId).withType("table").withName("orders_etl");

    EntityReference backfilled = LineageSceneEdges.entityReferenceValue(missingType, "pipeline");
    EntityReference overridden =
        LineageSceneEdges.entityReferenceValue(mismatchedType, "storedProcedure");

    assertEquals("pipeline", backfilled.getType());
    assertNull(missingType.getType());
    assertEquals("storedProcedure", overridden.getType());
    assertEquals("table", mismatchedType.getType());
  }

  private static List<LineageSceneEdge> columnEdges(String fromNode, String toNode, int count) {
    return IntStream.range(0, count)
        .mapToObj(
            index ->
                new LineageSceneEdge()
                    .withId(fromNode + "->" + toNode + index)
                    .withFrom(fromNode + "::field::" + fromNode + ".c" + index)
                    .withTo(toNode + "::field::" + toNode + ".c" + index)
                    .withBand(LineageBand.FIELD))
        .toList();
  }
}
