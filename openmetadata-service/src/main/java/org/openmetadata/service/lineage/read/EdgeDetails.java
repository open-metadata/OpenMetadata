package org.openmetadata.service.lineage.read;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.lineage.model.LineageNode;

/** What a reader is shown of the edges of one lineage. */
public interface EdgeDetails {
  /**
   * The details of these edges. {@code nodes} holds their ends, and their pipelines unless the
   * caller may not see one. Column mappings are the bulk of an edge, so they are read on request.
   */
  Map<MergedEdge, LineageDetails> read(
      List<MergedEdge> edges, Map<Integer, LineageNode> nodes, boolean withColumns);

  /** How many column mappings these edges have together. */
  long countMappings(Collection<Long> edgeKeys);

  /** These edges as the lineage endpoints answer with them. */
  default List<EsLineageData> view(
      final List<MergedEdge> edges,
      final Map<Integer, LineageNode> nodes,
      final boolean withColumns) {
    final Map<MergedEdge, LineageDetails> details = read(edges, nodes, withColumns);
    return edges.stream()
        .map(
            edge ->
                LineageRepository.buildEntityLineageData(
                        nodes.get(edge.fromKey()).reference(),
                        nodes.get(edge.toKey()).reference(),
                        details.get(edge))
                    .withToEntity(end(nodes.get(edge.toKey()))))
        .toList();
  }

  private static RelationshipRef end(final LineageNode node) {
    return new RelationshipRef()
        .withId(node.entityId())
        .withType(node.entityType())
        .withFullyQualifiedName(node.fqn())
        .withFqnHash(node.fqnHash());
  }
}
