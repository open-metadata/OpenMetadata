package org.openmetadata.service.lineage.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.OverviewGroup;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.MergedEdge;
import org.openmetadata.service.lineage.sql.EdgeDetailRows;

/** Services that depend on each other, as a lineage that can be walked. */
class GroupLineageTest {
  private static final UUID SHOP = new UUID(0, 1);
  private static final UUID LOOKER = new UUID(0, 2);

  // The third service is gone, so there is nothing to show of it.
  private final GroupLineage lineage =
      new GroupLineage(
          new CountedOverview(
              OverviewBy.SERVICE,
              List.of(
                  group("shop", SHOP),
                  group("looker", LOOKER),
                  new OverviewGroup().withKey("gone").withName("gone").withAssets(1)),
              Map.of(new GroupPair(0, 1), 7, new GroupPair(0, 2), 1),
              Map.of(),
              0),
          new EdgeDetailsReader(new EdgeDetailRows()));

  @Test
  void anEdge_saysHowManyAssetEdgesItStandsFor() {
    final List<MergedEdge> edges = lineage.into(List.of(LOOKER));

    final LineageDetails details =
        lineage.read(edges, lineage.groups(), true).get(edges.getFirst());

    assertEquals(7, details.getAssetEdges());
    assertEquals(LineageDetails.Source.CHILD_ASSETS, details.getSource());
  }

  @Test
  void aServiceThatIsGone_isLeftOut() {
    final int shop = lineage.find(SHOP).orElseThrow().nodeKey();

    final List<LineageEdge> leaving =
        lineage.expand(List.of(shop), LineageDirection.DOWNSTREAM, 10);

    assertEquals(
        List.of(lineage.find(LOOKER).orElseThrow().nodeKey()),
        leaving.stream().map(LineageEdge::toKey).toList());
  }

  @Test
  void aServiceWithoutLineage_isNotFound() {
    assertTrue(lineage.find(new UUID(0, 9)).isEmpty());
  }

  private static OverviewGroup group(final String name, final UUID id) {
    return new OverviewGroup()
        .withKey(id.toString())
        .withName(name)
        .withAssets(1)
        .withEntity(
            new EntityReference()
                .withId(id)
                .withType("databaseService")
                .withName(name)
                .withFullyQualifiedName(name));
  }
}
