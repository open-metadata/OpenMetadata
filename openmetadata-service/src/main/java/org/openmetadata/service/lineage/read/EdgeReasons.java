package org.openmetadata.service.lineage.read;

import static java.util.stream.Collectors.toSet;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * Everything that is known about why one asset leads to another: what each source last said, for
 * each pipeline. Readers are otherwise shown these as one edge, and the first gives it its SQL.
 */
public final class EdgeReasons {
  private final LineageReads reads;
  private final WalkVisibility visibility;

  public EdgeReasons(final LineageReads reads, final WalkVisibility visibility) {
    this.reads = reads;
    this.visibility = visibility;
  }

  public List<LineageDetails> of(final EntityReference from, final EntityReference to) {
    final int fromKey = reads.nodeOf(from).nodeKey();
    final int toKey = reads.nodeOf(to).nodeKey();
    final List<LineageEdge> facts =
        reads
            .edges()
            .expand(List.of(fromKey), LineageDirection.DOWNSTREAM, reads.budget().maxEdges())
            .stream()
            .filter(edge -> edge.toKey() == toKey)
            .toList();
    reads.requireRoomFor(facts.stream().map(LineageEdge::edgeKey).toList());
    return details(new MergedEdge(fromKey, toKey, facts));
  }

  private List<LineageDetails> details(final MergedEdge edge) {
    final List<MergedEdge> alone =
        edge.facts().stream()
            .map(fact -> new MergedEdge(edge.fromKey(), edge.toKey(), List.of(fact)))
            .toList();
    final Map<Integer, LineageNode> nodes = visibility.among(named(edge)).visible();
    final Map<MergedEdge, LineageDetails> details = reads.details().read(alone, nodes, true);
    return alone.stream().map(details::get).toList();
  }

  private static Set<Integer> named(final MergedEdge edge) {
    return Stream.concat(
            Stream.of(edge.fromKey(), edge.toKey()), edge.facts().stream().map(LineageEdge::viaKey))
        .collect(toSet());
  }
}
