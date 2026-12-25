package org.openmetadata.service.lineage.read;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toSet;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.search.SearchUtils;

/**
 * Reads the lineage around an asset as {@code GET /v1/lineage/{entity}/{id}} answers with it: whole
 * references and every detail of an edge, soft-deleted assets included.
 */
public final class EntityLineageReader {
  private final LineageReads reads;
  private final WalkVisibility everything;

  public EntityLineageReader(final LineageReads reads) {
    this.reads = reads;
    this.everything = new CallerVisibility(reads.nodes(), true, assets -> Set.of());
  }

  public EntityLineage read(
      final EntityReference root, final int upstreamDepth, final int downstreamDepth) {
    final LineageNode start = reads.nodeOf(root);
    final Walk upstream = walk(start, LineageDirection.UPSTREAM, upstreamDepth);
    final Walk downstream = walk(start, LineageDirection.DOWNSTREAM, downstreamDepth);
    final List<LineageEdge> edges = new ArrayList<>(upstream.edges());
    edges.addAll(downstream.edges());
    reads.requireRoomFor(edges.stream().map(LineageEdge::edgeKey).collect(toSet()));
    final Map<Integer, LineageNode> nodes = named(edges);
    final Map<UUID, EntityReference> references = references(nodes.values());
    return new EntityLineage()
        .withEntity(root)
        .withNodes(neighbours(start, upstream, downstream, references))
        .withUpstreamEdges(edges(start, upstream, nodes, references))
        .withDownstreamEdges(edges(start, downstream, nodes, references));
  }

  private Walk walk(final LineageNode start, final LineageDirection direction, final int depth) {
    return reads.walk(
        WalkRequest.from(List.of(start.nodeKey()))
            .carried(
                SearchUtils.isConnectedVia(start.entityType()) ? reads.runBy(start) : List.of())
            .direction(direction)
            .maxDepth(depth)
            .visibility(everything)
            .budget(reads.budget())
            .build());
  }

  private Map<Integer, LineageNode> named(final List<LineageEdge> edges) {
    final Set<Integer> keys = new LinkedHashSet<>();
    edges.forEach(edge -> keys.addAll(List.of(edge.fromKey(), edge.toKey(), edge.viaKey())));
    return new HashMap<>(everything.among(keys).visible());
  }

  private static Map<UUID, EntityReference> references(final Collection<LineageNode> nodes) {
    final Map<UUID, EntityReference> references = new HashMap<>();
    nodes.stream()
        .collect(groupingBy(LineageNode::entityType, mapping(LineageNode::entityId, toList())))
        .forEach(
            (type, ids) ->
                Entity.getEntityReferencesByIds(type, ids, Include.ALL)
                    .forEach(asset -> references.put(asset.getId(), asset)));
    return references;
  }

  private static List<EntityReference> neighbours(
      final LineageNode start,
      final Walk upstream,
      final Walk downstream,
      final Map<UUID, EntityReference> references) {
    final Map<Integer, LineageNode> reached = new HashMap<>(upstream.nodes());
    reached.putAll(downstream.nodes());
    final Set<Integer> keys = new LinkedHashSet<>(upstream.depths().keySet());
    keys.addAll(downstream.depths().keySet());
    keys.remove(start.nodeKey());
    return keys.stream()
        .map(key -> references.get(reached.get(key).entityId()))
        .filter(Objects::nonNull)
        .toList();
  }

  private List<Edge> edges(
      final LineageNode start,
      final Walk walk,
      final Map<Integer, LineageNode> nodes,
      final Map<UUID, EntityReference> references) {
    final List<MergedEdge> merged = EdgeDetailsReader.merge(walk.edges());
    final Map<MergedEdge, LineageDetails> details = reads.details().read(merged, nodes, true);
    return merged.stream()
        .map(
            edge ->
                edge(start, walk, edge, nodes)
                    .withLineageDetails(named(details.get(edge), references)))
        .toList();
  }

  // The first hop from a pipeline is an edge it runs. It is shown as an edge to the pipeline
  // itself.
  private static Edge edge(
      final LineageNode start,
      final Walk walk,
      final MergedEdge edge,
      final Map<Integer, LineageNode> nodes) {
    final LineageDirection direction = walk.direction();
    final int near = edge.primary().near(direction);
    final UUID farId = nodes.get(edge.primary().far(direction)).entityId();
    final UUID nearId = walk.reached(near) ? nodes.get(near).entityId() : start.entityId();
    return direction == LineageDirection.DOWNSTREAM
        ? new Edge().withFromEntity(nearId).withToEntity(farId)
        : new Edge().withFromEntity(farId).withToEntity(nearId);
  }

  private static LineageDetails named(
      final LineageDetails details, final Map<UUID, EntityReference> references) {
    final EntityReference pipeline = details.getPipeline();
    return pipeline == null
        ? details
        : details.withPipeline(references.getOrDefault(pipeline.getId(), pipeline));
  }
}
