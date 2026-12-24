package org.openmetadata.service.lineage.read;

import static java.util.stream.Collectors.toSet;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.metrics.LineageMetrics;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.SqlNodeStore;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageNodeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/** What every kind of lineage answer is made from, for one request. */
public final class LineageReads {
  /** No row has it: the key of an asset that has no lineage. */
  private static final int NO_LINEAGE = 0;

  private final LineageEdgeStore edges;
  private final LineageNodeStore nodes;
  private final EdgeDetailsReader details;
  private final LineageEdgeStore columnEdges;
  private final LineageWalker walker;
  private final LineageWalker columnWalker;
  private final WalkBudget budget;

  public LineageReads(
      final LineageEdgeStore edges,
      final LineageEdgeStore columnEdges,
      final LineageNodeStore nodes,
      final EdgeDetailsReader details,
      final WalkBudget budget,
      final LargeWalks.Turn turn) {
    this.edges = edges;
    this.columnEdges = columnEdges;
    this.nodes = nodes;
    this.details = details;
    this.walker = new LineageWalker(edges, turn, System::nanoTime);
    this.columnWalker = new LineageWalker(columnEdges, turn, System::nanoTime);
    this.budget = budget;
  }

  public Walk walk(final WalkRequest request) {
    return walk(walker, edges.type(), request);
  }

  /** As {@link #walk}, from column to column. The keys in the request and the answer are columns'. */
  public Walk walkColumns(final WalkRequest request) {
    return walk(columnWalker, columnEdges.type(), request);
  }

  private static Walk walk(
      final LineageWalker walker, final LineageStoreType store, final WalkRequest request) {
    final Walk walk = walker.walk(request);
    LineageMetrics.recordWalk(store, walk.depths().size(), walk.truncation());
    return walk;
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
    return budget;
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

  /** The assets inside a schema, database or service that have lineage, at most {@code limit}. */
  public List<Integer> inside(final LineageNode container, final int limit) {
    return Entity.getCollectionDAO().lineageNodeDAO().inside(container.fqnHash(), limit);
  }

  /** The keys of those of these assets that have lineage. */
  public List<Integer> keysOf(final Collection<UUID> assetIds) {
    return SqlNodeStore.keysOf(assetIds);
  }

  /** Those of these assets that lead to another one the caller can see. */
  public Set<Integer> goingOn(
      final Collection<Integer> from,
      final LineageDirection direction,
      final WalkVisibility visibility) {
    final List<LineageEdge> leaving =
        from.isEmpty() ? List.of() : edges.expand(from, direction, budget().maxEdges());
    final Set<Integer> visible =
        visibility
            .among(leaving.stream().map(edge -> edge.far(direction)).collect(toSet()))
            .visible()
            .keySet();
    return leaving.stream()
        .filter(edge -> visible.contains(edge.far(direction)))
        .map(edge -> edge.near(direction))
        .collect(toSet());
  }
}
