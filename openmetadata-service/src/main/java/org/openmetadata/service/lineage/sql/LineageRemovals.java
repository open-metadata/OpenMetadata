package org.openmetadata.service.lineage.sql;

import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ColumnDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ColumnRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeKeys;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewColumn;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ReportedEdge;
import org.openmetadata.service.lineage.write.ReportedBatch;

/**
 * Follows an asset or a column that is deleted or renamed, across every edge that names it. Each
 * method returns the assets whose neighbours changed.
 */
public final class LineageRemovals {
  // A name no column can have, for a column on its way to a name another one is leaving.
  private static final String LEAVING = "\n";

  private final LineageFactRepository facts;

  public LineageRemovals(final LineageFactRepository facts) {
    this.facts = facts;
  }

  /** Removes the assets, their columns and every edge that ends at one of them. */
  public Set<Integer> removeAssets(final List<Integer> nodes) {
    final Set<Integer> changed = new HashSet<>();
    for (final List<Integer> chunk : chunks(nodes)) {
      changed.addAll(remove(edges().endingAt(chunk)));
      Entity.getCollectionDAO().lineageColumnDAO().deleteOf(chunk);
      Entity.getCollectionDAO().lineageNodeDAO().delete(chunk);
    }
    return changed;
  }

  /**
   * Removes what this pipeline itself reported. An edge from another source only named the pipeline,
   * so it stays and runs through none, unless that source already says so.
   */
  public Set<Integer> removeRunBy(final int pipeline, final LineageSource reportedAs) {
    final List<EdgeKeys> run = edges().runBy(pipeline);
    remove(run.stream().filter(edge -> edge.source() == reportedAs.code()).toList());
    remove(edges().runByAndWithout(pipeline));
    edges().leavePipeline(pipeline);
    return endsOf(run);
  }

  /**
   * Removes what {@code source} reported about edges into this asset, or run by it. An edge whose
   * row names the source was reported again while this waited for its lock, and stays.
   */
  public Set<Integer> removeReported(
      final int node, final LineageSource source, final ReportedBatch batch) {
    final List<ReportedEdge> withdrawn =
        edges().lockReported(node, source.code()).stream()
            .filter(edge -> !batch.keepsFact(edge.fromId(), edge.toId(), edge.pipelineId()))
            .filter(
                edge -> batch.keepsEdge(edge.fromId(), edge.toId()) || !isStatedBy(edge, source))
            .toList();
    facts.delete(withdrawn.stream().map(ReportedEdge::edgeKey).collect(toSet()));
    return withdrawn.stream()
        .flatMap(edge -> Stream.of(edge.fromKey(), edge.toKey()))
        .collect(toSet());
  }

  private static boolean isStatedBy(final ReportedEdge edge, final LineageSource source) {
    final EntityRelationshipObject row =
        Entity.getCollectionDAO()
            .relationshipDAO()
            .getRecord(edge.fromId(), edge.toId(), Relationship.UPSTREAM.ordinal());
    final LineageDetails details =
        row == null ? null : JsonUtils.readValue(row.getJson(), LineageDetails.class);
    final LineageDetails.Source stated = details == null ? null : details.getSource();
    return row != null
        && stated != LineageDetails.Source.CHILD_ASSETS
        && source.isShownLike(LineageSource.of(stated, true));
  }

  /** Removes the columns with every mapping from or to them, then gives the others their new name. */
  public Set<Integer> renameColumns(
      final int node, final Map<ColumnName, ColumnName> renamed, final Set<ColumnName> removed) {
    final Set<ColumnName> named = new HashSet<>(removed);
    renamed.forEach((from, to) -> named.addAll(Set.of(from, to)));
    final Map<String, Integer> keys = columnKeys(node, named);
    final List<Integer> affected =
        Stream.concat(removed.stream(), renamed.keySet().stream())
            .map(column -> keys.get(SharedRows.hash(column.name())))
            .filter(Objects::nonNull)
            .toList();
    final List<EdgeKeys> edges = affected.isEmpty() ? List.of() : edges().mapping(affected);
    if (!edges.isEmpty()) {
      deleteColumns(keysToDelete(keys, renamed, removed));
      moveColumns(node, keys, renamed);
      chunks(edges.stream().map(EdgeKeys::edgeKey).toList())
          .forEach(chunk -> edges().seeAll(chunk, System.currentTimeMillis()));
    }
    return endsOf(edges);
  }

  // A column taking a name that is stored but that no other column is leaving: the stored one was
  // dropped earlier, so what it maps names nothing.
  private static List<Integer> keysToDelete(
      final Map<String, Integer> keys,
      final Map<ColumnName, ColumnName> renamed,
      final Set<ColumnName> removed) {
    final Stream<ColumnName> takenOver =
        renamed.values().stream().filter(name -> !renamed.containsKey(name));
    return Stream.concat(removed.stream(), takenOver)
        .map(column -> keys.get(SharedRows.hash(column.name())))
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  private void deleteColumns(final List<Integer> columnKeys) {
    if (!columnKeys.isEmpty()) {
      edges().deleteMappingsInto(columnKeys);
      edges().deleteMappingsFrom(columnKeys);
      columns().delete(columnKeys);
    }
  }

  // Twice, so two columns can swap names under the unique key.
  private static void moveColumns(
      final int node, final Map<String, Integer> keys, final Map<ColumnName, ColumnName> renamed) {
    final Map<Integer, ColumnName> moves = new HashMap<>();
    renamed.forEach(
        (from, to) -> {
          final Integer key = keys.get(SharedRows.hash(from.name()));
          if (key != null) {
            moves.put(key, to);
          }
        });
    moves.forEach(
        (key, to) ->
            columns().rename(key, newColumn(node, new ColumnName(LEAVING + key, to.whole()))));
    moves.forEach((key, to) -> columns().rename(key, newColumn(node, to)));
  }

  private static NewColumn newColumn(final int node, final ColumnName name) {
    return SharedRows.newColumn(node, name);
  }

  private static Map<String, Integer> columnKeys(final int node, final Set<ColumnName> names) {
    final List<String> hashes =
        names.stream().map(name -> SharedRows.hash(name.name())).distinct().toList();
    return chunks(hashes).stream()
        .flatMap(chunk -> columns().find(List.of(node), chunk).stream())
        .collect(toMap(ColumnRow::nameHash, ColumnRow::columnKey));
  }

  private Set<Integer> remove(final List<EdgeKeys> edges) {
    facts.delete(edges.stream().map(EdgeKeys::edgeKey).collect(toSet()));
    return endsOf(edges);
  }

  private static Set<Integer> endsOf(final List<EdgeKeys> edges) {
    return edges.stream().flatMap(edge -> Stream.of(edge.fromKey(), edge.toKey())).collect(toSet());
  }

  private static EdgeDAO edges() {
    return Entity.getCollectionDAO().lineageEdgeDAO();
  }

  private static ColumnDAO columns() {
    return Entity.getCollectionDAO().lineageColumnDAO();
  }
}
