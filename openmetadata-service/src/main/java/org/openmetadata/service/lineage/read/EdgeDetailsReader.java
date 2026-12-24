package org.openmetadata.service.lineage.read;

import static java.util.stream.Collectors.groupingBy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.TempLineageTable;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.sql.EdgeDetailRows;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeMapping;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgePayload;

/** Reads everything known about edges, merged into the one edge a reader is shown for each pair. */
public final class EdgeDetailsReader {
  private record MappingKey(long edgeKey, String toColumn, int mappingNo) {}

  private final EdgeDetailRows rows;

  public EdgeDetailsReader(final EdgeDetailRows rows) {
    this.rows = rows;
  }

  /** The facts of each pair, in the order the pairs first appear. */
  public static List<MergedEdge> merge(final Collection<LineageEdge> facts) {
    final Map<Long, List<LineageEdge>> byPair =
        facts.stream()
            .collect(
                groupingBy(
                    fact -> ((long) fact.fromKey() << Integer.SIZE) | fact.toKey(),
                    LinkedHashMap::new,
                    Collectors.toList()));
    return byPair.values().stream()
        .map(pair -> new MergedEdge(pair.getFirst().fromKey(), pair.getFirst().toKey(), pair))
        .toList();
  }

  /**
   * The details of these edges. {@code nodes} holds their ends, and their pipelines unless the
   * caller may not see one. Column mappings are the bulk of an edge, so they are read on request.
   */
  public Map<MergedEdge, LineageDetails> read(
      final List<MergedEdge> edges,
      final Map<Integer, LineageNode> nodes,
      final boolean withColumns) {
    final Map<Long, EdgePayload> payloads =
        rows.payloads(edges.stream().map(edge -> edge.primary().edgeKey()).toList());
    final Map<Long, List<EdgeMapping>> mappings =
        withColumns ? rows.mappings(edgeKeys(edges)) : Map.of();
    final Map<MergedEdge, LineageDetails> details = new HashMap<>();
    for (final MergedEdge edge : edges) {
      details.put(
          edge,
          details(edge, payloads.get(edge.primary().edgeKey()), nodes)
              .withColumnsLineage(withColumns ? columns(edge, mappings, nodes) : null));
    }
    return details;
  }

  /** How many column mappings these edges have together. */
  long countMappings(final Collection<Long> edgeKeys) {
    return rows.countMappings(edgeKeys);
  }

  /** These edges as the lineage endpoints answer with them. */
  public List<EsLineageData> view(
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

  private static LineageDetails details(
      final MergedEdge edge, final EdgePayload payload, final Map<Integer, LineageNode> nodes) {
    final LineageNode pipeline = nodes.get(edge.primary().viaKey());
    final LineageDetails details =
        new LineageDetails()
            .withSource(LineageSource.ofCode(edge.primary().source()).shownAs())
            .withPipeline(pipeline == null ? null : pipeline.reference())
            .withCreatedAt(edge.createdAt())
            .withUpdatedAt(edge.updatedAt());
    if (payload != null) {
      details
          .withSqlQuery(payload.sqlText())
          .withDescription(payload.description())
          .withTempLineageTables(
              payload.tempTables() == null
                  ? null
                  : JsonUtils.readObjects(payload.tempTables(), TempLineageTable.class))
          .withCreatedBy(payload.createdBy())
          .withUpdatedBy(payload.updatedBy());
    }
    return details;
  }

  // Every fact's mappings, each once: two pipelines that copy a column the same way say it twice.
  private static List<ColumnLineage> columns(
      final MergedEdge edge,
      final Map<Long, List<EdgeMapping>> mappings,
      final Map<Integer, LineageNode> nodes) {
    final String fromAsset = nodes.get(edge.fromKey()).fqn();
    final String toAsset = nodes.get(edge.toKey()).fqn();
    final Map<MappingKey, ColumnLineage> columns = new LinkedHashMap<>();
    edge.facts().stream()
        .flatMap(fact -> mappings.getOrDefault(fact.edgeKey(), List.<EdgeMapping>of()).stream())
        .forEach(
            row -> {
              final String to = columnFqn(toAsset, row.toName(), row.toWhole());
              columns
                  .computeIfAbsent(
                      new MappingKey(row.edgeKey(), to, row.mappingNo()),
                      key ->
                          new ColumnLineage()
                              .withToColumn(to)
                              .withFunction(row.functionText())
                              .withFromColumns(new ArrayList<>()))
                  .getFromColumns()
                  .add(columnFqn(fromAsset, row.fromName(), row.fromWhole()));
            });
    final Set<ColumnLineage> distinct = new LinkedHashSet<>(columns.values());
    return List.copyOf(distinct);
  }

  private static String columnFqn(final String asset, final String name, final boolean whole) {
    return whole ? name : asset + "." + name;
  }

  private static List<Long> edgeKeys(final List<MergedEdge> edges) {
    return edges.stream().flatMap(edge -> edge.facts().stream()).map(LineageEdge::edgeKey).toList();
  }
}
