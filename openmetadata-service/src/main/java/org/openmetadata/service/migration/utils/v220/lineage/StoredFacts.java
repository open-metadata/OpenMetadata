/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.migration.utils.v220.lineage;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toCollection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.ColumnName;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Key;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Mapping;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Pair;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Payload;

/** Reads edge facts back from the lineage tables, and removes them. */
final class StoredFacts {
  /** Keys in one IN list. */
  static final int CHUNK = 1000;

  private static final String FACT =
      """
      SELECT e.edge_key, f.entity_id, t.entity_id, v.entity_id, e.source, e.created_at,
             e.last_seen_at, q.body, d.temp_tables, n.body, d.created_by,
             d.updated_by
      FROM lineage_edge e
      JOIN lineage_node f ON f.node_key = e.from_key
      JOIN lineage_node t ON t.node_key = e.to_key
      LEFT JOIN lineage_node v ON v.node_key = e.via_key
      LEFT JOIN lineage_edge_detail d ON d.edge_key = e.edge_key
      LEFT JOIN lineage_text q ON q.text_key = d.sql_key
      LEFT JOIN lineage_text n ON n.text_key = d.description_key
      """;

  // lineage_node_entity.
  private static final String NODES =
      "SELECT node_key FROM lineage_node WHERE entity_id IN (<ids>)";

  // lineage_edge_upstream, by both keys. Matching on the assets' ids instead makes PostgreSQL scan
  // every edge.
  private static final String BETWEEN =
      FACT + " WHERE e.to_key IN (<toKeys>) AND e.from_key IN (<fromKeys>)";

  private static final String PAIRS_AFTER =
      """
      SELECT e.edge_key, f.entity_id, t.entity_id
      FROM lineage_edge e
      LEFT JOIN lineage_node f ON f.node_key = e.from_key
      LEFT JOIN lineage_node t ON t.node_key = e.to_key
      WHERE e.edge_key > :last ORDER BY e.edge_key LIMIT :limit
      """;

  // The primary key of lineage_column_edge, by edge_key.
  private static final String MAPPINGS =
      """
      SELECT m.edge_key, m.mapping_no, t.name, t.whole_name, f.name, f.whole_name, x.body
      FROM lineage_column_edge m
      JOIN lineage_column t ON t.column_key = m.to_column_key
      JOIN lineage_column f ON f.column_key = m.from_column_key
      LEFT JOIN lineage_text x ON x.text_key = m.function_key
      WHERE m.edge_key IN (<edges>)
      """;

  private static final List<String> TABLES_BY_EDGE =
      List.of("lineage_column_edge", "lineage_edge_detail", "lineage_edge");

  record StoredFact(long edgeKey, CopiedFact fact) {}

  record StoredPair(long edgeKey, Pair pair) {}

  private record Source(
      long edgeKey, int mappingNo, ColumnName to, String function, ColumnName from) {
    record Group(long edgeKey, int mappingNo, ColumnName to, String function) {}

    Group group() {
      return new Group(edgeKey, mappingNo, to, function);
    }
  }

  private final Handle handle;

  StoredFacts(final Handle handle) {
    this.handle = handle;
  }

  List<StoredFact> between(final Set<Pair> pairs) {
    final List<StoredFact> bare = pairs.isEmpty() ? List.of() : withoutMappings(pairs);
    final Map<Long, SortedSet<Mapping>> mappings =
        mappings(bare.stream().map(StoredFact::edgeKey).toList());
    return bare.stream()
        .map(
            stored ->
                withMappings(stored, mappings.getOrDefault(stored.edgeKey(), new TreeSet<>())))
        .toList();
  }

  List<StoredPair> pairsAfter(final long lastEdgeKey, final int limit) {
    return handle
        .createQuery(PAIRS_AFTER)
        .bind("last", lastEdgeKey)
        .bind("limit", limit)
        .map((rs, ctx) -> new StoredPair(rs.getLong(1), new Pair(rs.getString(2), rs.getString(3))))
        .list();
  }

  void remove(final Collection<Long> edgeKeys) {
    for (final List<Long> chunk : chunks(List.copyOf(edgeKeys), CHUNK)) {
      TABLES_BY_EDGE.forEach(
          table ->
              handle
                  .createUpdate("DELETE FROM " + table + " WHERE edge_key IN (<edges>)")
                  .bindList("edges", chunk)
                  .execute());
    }
  }

  static <T> List<List<T>> chunks(final List<T> all, final int size) {
    final List<List<T>> chunks = new ArrayList<>();
    for (int start = 0; start < all.size(); start += size) {
      chunks.add(all.subList(start, Math.min(start + size, all.size())));
    }
    return chunks;
  }

  private List<StoredFact> withoutMappings(final Set<Pair> pairs) {
    final List<Integer> fromKeys = nodeKeys(pairs.stream().map(Pair::fromId).distinct().toList());
    final List<Integer> toKeys = nodeKeys(pairs.stream().map(Pair::toId).distinct().toList());
    return fromKeys.isEmpty() || toKeys.isEmpty() ? List.of() : between(pairs, fromKeys, toKeys);
  }

  private List<Integer> nodeKeys(final List<String> ids) {
    return handle.createQuery(NODES).bindList("ids", ids).mapTo(Integer.class).list();
  }

  private List<StoredFact> between(
      final Set<Pair> pairs, final List<Integer> fromKeys, final List<Integer> toKeys) {
    return handle
        .createQuery(BETWEEN)
        .bindList("fromKeys", fromKeys)
        .bindList("toKeys", toKeys)
        .map(
            (rs, ctx) -> {
              final String via = rs.getString(4);
              final Key key =
                  new Key(rs.getString(2), rs.getString(3), via == null ? "" : via, rs.getInt(5));
              final Payload payload =
                  new Payload(
                      rs.getString(8),
                      rs.getString(10),
                      rs.getString(9),
                      rs.getString(11),
                      rs.getString(12));
              return new StoredFact(
                  rs.getLong(1),
                  new CopiedFact(key, rs.getLong(6), rs.getLong(7), payload, new TreeSet<>()));
            })
        .filter(stored -> pairs.contains(stored.fact().key().pair()))
        .list();
  }

  private static StoredFact withMappings(
      final StoredFact stored, final SortedSet<Mapping> mappings) {
    final CopiedFact bare = stored.fact();
    return new StoredFact(
        stored.edgeKey(),
        new CopiedFact(bare.key(), bare.createdAt(), bare.lastSeenAt(), bare.payload(), mappings));
  }

  private Map<Long, SortedSet<Mapping>> mappings(final List<Long> edgeKeys) {
    final Map<Long, SortedSet<Mapping>> byEdge = new HashMap<>();
    for (final List<Long> chunk : chunks(edgeKeys, CHUNK)) {
      final Map<Source.Group, SortedSet<ColumnName>> groups =
          handle
              .createQuery(MAPPINGS)
              .bindList("edges", chunk)
              .map(
                  (rs, ctx) ->
                      new Source(
                          rs.getLong(1),
                          rs.getInt(2),
                          new ColumnName(rs.getString(3), rs.getBoolean(4)),
                          rs.getString(7),
                          new ColumnName(rs.getString(5), rs.getBoolean(6))))
              .stream()
              .collect(
                  groupingBy(Source::group, mapping(Source::from, toCollection(TreeSet::new))));
      groups.forEach(
          (group, sources) ->
              byEdge
                  .computeIfAbsent(group.edgeKey(), key -> new TreeSet<>())
                  .add(new Mapping(group.to(), group.function(), sources)));
    }
    return byEdge;
  }
}
