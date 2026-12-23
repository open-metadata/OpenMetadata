package org.openmetadata.service.lineage.write;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;

/**
 * What is left alone when a batch replaces everything its source said before: the edges it reported,
 * and those it was refused, which keep whatever is stored for them.
 */
public final class ReportedBatch {
  private record Edge(UUID fromId, UUID toId) {}

  private record Fact(Edge edge, UUID pipelineId) {}

  private final Set<Edge> refused = new HashSet<>();
  private final Set<Edge> edges = new HashSet<>();
  private final Set<Fact> reported = new HashSet<>();

  ReportedBatch(final Collection<EntitiesEdge> reported, final Collection<EntitiesEdge> refused) {
    refused.forEach(edge -> this.refused.add(edge(edge)));
    reported.forEach(edge -> this.reported.add(new Fact(edge(edge), pipelineId(edge))));
    edges.addAll(this.refused);
    this.reported.forEach(fact -> edges.add(fact.edge()));
  }

  public static ReportedBatch empty() {
    return new ReportedBatch(Set.of(), Set.of());
  }

  public boolean keepsEdge(final UUID fromId, final UUID toId) {
    return edges.contains(new Edge(fromId, toId));
  }

  /** {@code pipelineId} is null for a fact that runs through none. */
  public boolean keepsFact(final UUID fromId, final UUID toId, final UUID pipelineId) {
    final Edge edge = new Edge(fromId, toId);
    return refused.contains(edge) || reported.contains(new Fact(edge, pipelineId));
  }

  static UUID pipelineId(final EntitiesEdge edge) {
    final LineageDetails details = edge.getLineageDetails();
    final EntityReference pipeline = details == null ? null : details.getPipeline();
    return pipeline == null ? null : pipeline.getId();
  }

  private static Edge edge(final EntitiesEdge edge) {
    return new Edge(edge.getFromEntity().getId(), edge.getToEntity().getId());
  }
}
