package org.openmetadata.service.lineage.sql;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;
import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.LineageColumn;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ColumnFunction;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ColumnRow;

/** Reads the columns of the lineage tables, and what is recorded of how they are made. */
public final class SqlColumnStore {
  /** The columns with these keys, by key. */
  public Map<Integer, LineageColumn> read(final Collection<Integer> columnKeys) {
    return chunks(columnKeys).stream()
        .flatMap(chunk -> Entity.getCollectionDAO().lineageColumnDAO().read(chunk).stream())
        .collect(toMap(LineageColumn::columnKey, identity()));
  }

  /** The keys of those of an asset's columns that have lineage. */
  public List<Integer> find(final int nodeKey, final Collection<ColumnName> names) {
    final List<String> hashes = names.stream().map(name -> SharedRows.hash(name.name())).toList();
    return chunks(hashes).stream()
        .flatMap(
            chunk ->
                Entity.getCollectionDAO().lineageColumnDAO().find(List.of(nodeKey), chunk).stream())
        .map(ColumnRow::columnKey)
        .toList();
  }

  /** Those of these edges that record at least one column mapping. */
  public Set<Long> mapped(final Collection<Long> edgeKeys) {
    final Set<Long> mapped = new HashSet<>();
    chunks(edgeKeys)
        .forEach(
            chunk -> mapped.addAll(Entity.getCollectionDAO().lineageEdgeDAO().withColumns(chunk)));
    return mapped;
  }

  /** The function that makes each of these columns on these edges, by column, where one is recorded. */
  public Map<Integer, String> functions(
      final Collection<Long> edgeKeys, final Collection<Integer> columnKeys) {
    final Map<Integer, String> functions = new HashMap<>();
    if (!columnKeys.isEmpty()) {
      final List<Integer> columns = List.copyOf(columnKeys);
      for (final List<Long> chunk : chunks(edgeKeys)) {
        for (final ColumnFunction made :
            Entity.getCollectionDAO().lineageEdgeDAO().functions(chunk, columns)) {
          functions.putIfAbsent(made.toColumnKey(), made.functionText());
        }
      }
    }
    return functions;
  }
}
