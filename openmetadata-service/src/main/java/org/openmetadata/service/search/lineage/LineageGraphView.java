package org.openmetadata.service.search.lineage;

import static java.util.stream.Collectors.toSet;
import static org.openmetadata.service.search.SearchClient.FQN_FIELD;
import static org.openmetadata.service.util.LineageUtil.getNodeInformation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.MergedEdge;
import org.openmetadata.service.lineage.read.WalkVisibility;

/** Turns a drawn lineage into the response of the lineage endpoints. */
final class LineageGraphView {
  private static final String UPSTREAM_LINEAGE = "upstreamLineage";
  private static final int NO_PIPELINE = 0;

  private final EdgeDetailsReader details;
  private final LineageDocuments documents;

  LineageGraphView(final EdgeDetailsReader details, final LineageDocuments documents) {
    this.details = details;
    this.documents = documents;
  }

  SearchLineageResult of(
      final DrawnLineage drawn, final Collection<String> fields, final WalkVisibility visibility)
      throws IOException {
    final Map<Integer, LineageNode> named = new HashMap<>(drawn.named());
    visibility.visible(pipelinesOf(drawn)).forEach(node -> named.put(node.nodeKey(), node));
    final SearchLineageResult result =
        new SearchLineageResult()
            .withUpstreamEdges(edges(drawn.edges(LineageDirection.UPSTREAM), named))
            .withDownstreamEdges(edges(drawn.edges(LineageDirection.DOWNSTREAM), named))
            .withNodes(new HashMap<>())
            .withHiddenAssets(drawn.hidden())
            .withTruncatedBy(drawn.truncation());
    if (!drawn.crossEdges().isEmpty()) {
      result.setCrossEdges(edges(drawn.crossEdges(), named));
    }
    addNodes(result, drawn, fields);
    return result;
  }

  private static Set<Integer> pipelinesOf(final DrawnLineage drawn) {
    return Stream.of(
            drawn.edges(LineageDirection.UPSTREAM),
            drawn.edges(LineageDirection.DOWNSTREAM),
            drawn.crossEdges())
        .flatMap(Collection::stream)
        .map(LineageEdge::viaKey)
        .filter(via -> via != NO_PIPELINE)
        .collect(toSet());
  }

  private Map<String, EsLineageData> edges(
      final Collection<LineageEdge> facts, final Map<Integer, LineageNode> named) {
    final List<MergedEdge> merged = EdgeDetailsReader.merge(facts);
    final Map<MergedEdge, LineageDetails> read = details.read(merged, named, true);
    final Map<String, EsLineageData> edges = new HashMap<>();
    for (final MergedEdge edge : merged) {
      final LineageNode from = named.get(edge.fromKey());
      final LineageNode to = named.get(edge.toKey());
      final EsLineageData data =
          LineageRepository.buildEntityLineageData(from.reference(), to.reference(), read.get(edge))
              .withToEntity(relationshipRef(to));
      edges.put(data.getDocId(), data);
    }
    return edges;
  }

  private void addNodes(
      final SearchLineageResult result, final DrawnLineage drawn, final Collection<String> fields)
      throws IOException {
    final List<LineageNode> shown =
        drawn.depths().keySet().stream().map(drawn.named()::get).toList();
    final Map<UUID, Map<String, Object>> read =
        documents.documents(shown.stream().map(LineageNode::entityId).toList(), fields);
    final Map<String, List<EsLineageData>> entering = entering(result);
    for (final LineageNode node : shown) {
      final Map<String, Object> document = read.getOrDefault(node.entityId(), unindexed(node));
      document.put(UPSTREAM_LINEAGE, entering.getOrDefault(node.fqn(), List.of()));
      final int depth = drawn.depths().get(node.nodeKey());
      result
          .getNodes()
          .put(
              node.fqn(),
              getNodeInformation(
                  document,
                  countOf(drawn, node, LineageDirection.DOWNSTREAM, depth > 0),
                  countOf(drawn, node, LineageDirection.UPSTREAM, depth < 0),
                  depth));
    }
  }

  // An asset the walk went through has no neighbours where it counted none.
  private static Integer countOf(
      final DrawnLineage drawn,
      final LineageNode node,
      final LineageDirection direction,
      final boolean walked) {
    final Integer counted = drawn.countOf(node.nodeKey(), direction);
    return counted == null && walked ? Integer.valueOf(0) : counted;
  }

  /** The edges shown into each asset, without their columns and SQL, which the edge itself has. */
  private static Map<String, List<EsLineageData>> entering(final SearchLineageResult result) {
    final Map<String, List<EsLineageData>> entering = new HashMap<>();
    Stream.of(result.getUpstreamEdges(), result.getDownstreamEdges())
        .flatMap(edges -> edges.values().stream())
        .forEach(
            edge ->
                entering
                    .computeIfAbsent(
                        edge.getToEntity().getFullyQualifiedName(), key -> new ArrayList<>())
                    .add(
                        new EsLineageData()
                            .withDocId(edge.getDocId())
                            .withFromEntity(edge.getFromEntity())));
    return entering;
  }

  private static RelationshipRef relationshipRef(final LineageNode node) {
    return new RelationshipRef()
        .withId(node.entityId())
        .withType(node.entityType())
        .withFullyQualifiedName(node.fqn())
        .withFqnHash(node.fqnHash());
  }

  /** What can be shown of an asset that search does not have yet. */
  private static Map<String, Object> unindexed(final LineageNode node) {
    final Map<String, Object> document = new HashMap<>();
    document.put("id", node.entityId().toString());
    document.put(Entity.FIELD_ENTITY_TYPE, node.entityType());
    document.put(FQN_FIELD, node.fqn());
    document.put("name", node.name());
    return document;
  }
}
