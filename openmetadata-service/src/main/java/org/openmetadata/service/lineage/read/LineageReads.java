package org.openmetadata.service.lineage.read;

import java.util.List;
import java.util.function.Supplier;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageNodeStore;

/** What every kind of lineage answer is made from. */
public final class LineageReads {
  /** No row has it: the key of an asset that has no lineage. */
  private static final int NO_LINEAGE = 0;

  private final LineageEdgeStore edges;
  private final LineageNodeStore nodes;
  private final EdgeDetailsReader details;
  private final LineageWalker walker;
  private final Supplier<WalkBudget> budget;

  public LineageReads(
      final LineageEdgeStore edges,
      final LineageNodeStore nodes,
      final EdgeDetailsReader details,
      final Supplier<WalkBudget> budget) {
    this.edges = edges;
    this.nodes = nodes;
    this.details = details;
    this.walker = new LineageWalker(edges, System::nanoTime);
    this.budget = budget;
  }

  public Walk walk(final WalkRequest request) {
    return walker.walk(request);
  }

  public LineageEdgeStore edges() {
    return edges;
  }

  public LineageNodeStore nodes() {
    return nodes;
  }

  public EdgeDetailsReader details() {
    return details;
  }

  public WalkBudget budget() {
    return budget.get();
  }

  /** The asset as lineage knows it. One without lineage gets a key that leads nowhere. */
  public LineageNode nodeOf(final EntityReference asset) {
    return Entity.getCollectionDAO()
        .lineageNodeDAO()
        .readAssets(List.of(asset.getId().toString()))
        .stream()
        .findFirst()
        .orElseGet(() -> LineageNode.of(NO_LINEAGE, asset));
  }

  /** The edges a pipeline or stored procedure runs. */
  public List<LineageEdge> runBy(final LineageNode pipeline) {
    return pipeline.nodeKey() == NO_LINEAGE
        ? List.of()
        : Entity.getCollectionDAO()
            .lineageEdgeDAO()
            .running(List.of(pipeline.nodeKey()), budget().maxEdges());
  }
}
