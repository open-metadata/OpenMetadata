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

import static java.util.stream.Collectors.toMap;
import static org.openmetadata.service.migration.utils.v220.lineage.StoredFacts.CHUNK;
import static org.openmetadata.service.migration.utils.v220.lineage.StoredFacts.chunks;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.ColumnName;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Key;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Mapping;
import org.openmetadata.service.migration.utils.v220.lineage.LineageAssets.Asset;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Adds edge facts to the lineage tables, a page at a time. Assets, columns and texts are shared, so
 * each is looked up by its natural key first and only the missing ones are added.
 */
final class FactInserts {
  private static final int SORT_NAME_LENGTH = 256;
  private static final int NO_PIPELINE = 0;

  private record Column(int nodeKey, ColumnName name) {}

  private record StoredEdge(int fromKey, int toKey, int viaKey, int source) {}

  public record NodeRow(
      String entityId,
      String entityType,
      String fqn,
      String fqnHash,
      String sortName,
      boolean deleted) {
    static NodeRow of(final Asset asset) {
      final String[] parts = FullyQualifiedName.split(asset.fqn());
      return new NodeRow(
          asset.id(),
          asset.type(),
          asset.fqn(),
          FullyQualifiedName.buildHash(asset.fqn()),
          FactInserts.sortName(FullyQualifiedName.unquoteName(parts[parts.length - 1])),
          asset.deleted());
    }
  }

  public record TextRow(String textHash, String body) {}

  public record ColumnRow(
      int nodeKey, String name, boolean wholeName, String nameHash, String sortName) {}

  public record EdgeRow(
      int fromKey, int toKey, int viaKey, int source, long createdAt, long lastSeenAt) {}

  public record DetailRow(
      long edgeKey,
      Integer sqlKey,
      Integer descriptionKey,
      String tempTables,
      String createdBy,
      String updatedBy) {}

  public record MappingRow(
      long edgeKey, int toColumnKey, int mappingNo, int fromColumnKey, Integer functionKey) {}

  private final Handle handle;

  FactInserts(final Handle handle) {
    this.handle = handle;
  }

  void add(final List<CopiedFact> facts, final LineageAssets assets) {
    final Map<String, Integer> nodes = nodeKeys(facts, assets);
    final Map<String, Integer> texts = textKeys(facts);
    final Map<Column, Integer> columns = columnKeys(facts, nodes);
    final Map<Key, Long> edges = addEdges(facts, nodes);
    addDetails(facts, edges, texts);
    addMappings(facts, edges, nodes, columns, texts);
  }

  private Map<String, Integer> nodeKeys(final List<CopiedFact> facts, final LineageAssets assets) {
    final List<String> ids =
        facts.stream()
            .map(CopiedFact::key)
            .flatMap(key -> Stream.of(key.fromId(), key.toId(), key.viaId()))
            .filter(id -> !id.isEmpty())
            .distinct()
            .toList();
    final Map<String, Integer> found = keys("lineage_node", "node_key", "entity_id", ids);
    insert(
        "lineage_node (entity_id, entity_type, fqn, fqn_hash, sort_name, deleted)",
        ids.stream()
            .filter(id -> !found.containsKey(id))
            .map(id -> NodeRow.of(assets.byId().get(id)))
            .toList(),
        "entityId",
        "entityType",
        "fqn",
        "fqnHash",
        "sortName",
        "deleted");
    return keys("lineage_node", "node_key", "entity_id", ids);
  }

  /** The keys of texts by their hash. */
  private Map<String, Integer> textKeys(final List<CopiedFact> facts) {
    final Map<String, TextRow> texts = new LinkedHashMap<>();
    facts.stream()
        .flatMap(FactInserts::textsOf)
        .filter(Objects::nonNull)
        .forEach(text -> texts.computeIfAbsent(hash(text), key -> new TextRow(key, text)));
    final List<String> hashes = List.copyOf(texts.keySet());
    final Map<String, Integer> found = keys("lineage_text", "text_key", "text_hash", hashes);
    insert(
        "lineage_text (text_hash, body)",
        texts.values().stream().filter(text -> !found.containsKey(text.textHash())).toList(),
        "textHash",
        "body");
    return keys("lineage_text", "text_key", "text_hash", hashes);
  }

  private static Stream<String> textsOf(final CopiedFact fact) {
    return Stream.concat(
        Stream.of(fact.payload().sql(), fact.payload().description()),
        fact.mappings().stream().map(Mapping::function));
  }

  private Map<Column, Integer> columnKeys(
      final List<CopiedFact> facts, final Map<String, Integer> nodes) {
    final List<Column> named =
        facts.stream().flatMap(fact -> columnsOf(fact, nodes)).distinct().toList();
    final Map<Column, Integer> found = storedColumns(named);
    insert(
        "lineage_column (node_key, name, whole_name, name_hash, sort_name)",
        named.stream()
            .filter(column -> !found.containsKey(column))
            .map(FactInserts::columnRow)
            .toList(),
        "nodeKey",
        "name",
        "wholeName",
        "nameHash",
        "sortName");
    return storedColumns(named);
  }

  private static Stream<Column> columnsOf(final CopiedFact fact, final Map<String, Integer> nodes) {
    final int fromKey = nodes.get(fact.key().fromId());
    final int toKey = nodes.get(fact.key().toId());
    return fact.mappings().stream()
        .flatMap(
            mapping ->
                Stream.concat(
                    Stream.of(new Column(toKey, mapping.to())),
                    mapping.from().stream().map(source -> new Column(fromKey, source))));
  }

  // lineage_column_name, by (node_key, name_hash).
  private Map<Column, Integer> storedColumns(final List<Column> named) {
    final Map<Column, Integer> keys = new HashMap<>();
    for (final List<Column> chunk : chunks(named, CHUNK)) {
      handle
          .createQuery(
              "SELECT column_key, node_key, name, whole_name FROM lineage_column"
                  + " WHERE node_key IN (<nodes>) AND name_hash IN (<hashes>)")
          .bindList("nodes", chunk.stream().map(Column::nodeKey).distinct().toList())
          .bindList(
              "hashes",
              chunk.stream().map(column -> hash(column.name().name())).distinct().toList())
          .map(
              (rs, ctx) ->
                  Map.entry(
                      new Column(rs.getInt(2), new ColumnName(rs.getString(3), rs.getBoolean(4))),
                      rs.getInt(1)))
          .forEach(stored -> keys.put(stored.getKey(), stored.getValue()));
    }
    return keys;
  }

  private static ColumnRow columnRow(final Column column) {
    final String name = column.name().name();
    return new ColumnRow(column.nodeKey(), name, column.name().whole(), hash(name), sortName(name));
  }

  private static String sortName(final String name) {
    final String lower = name.toLowerCase(Locale.ROOT);
    return lower.substring(0, Math.min(lower.length(), SORT_NAME_LENGTH));
  }

  private Map<Key, Long> addEdges(final List<CopiedFact> facts, final Map<String, Integer> nodes) {
    final Map<StoredEdge, Key> keysByEdge = new LinkedHashMap<>();
    facts.forEach(fact -> keysByEdge.put(edge(fact.key(), nodes), fact.key()));
    insert(
        "lineage_edge (from_key, to_key, via_key, source, created_at, last_seen_at)",
        facts.stream().map(fact -> edgeRow(fact, edge(fact.key(), nodes))).toList(),
        "fromKey",
        "toKey",
        "viaKey",
        "source",
        "createdAt",
        "lastSeenAt");
    return storedEdges(keysByEdge);
  }

  // lineage_edge_upstream, by the end alone: a page ends at few assets, and MySQL tries every pair
  // of
  // the two lists when it is given both.
  private Map<Key, Long> storedEdges(final Map<StoredEdge, Key> keysByEdge) {
    final Map<Key, Long> edgeKeys = new HashMap<>();
    handle
        .createQuery(
            "SELECT edge_key, from_key, to_key, via_key, source FROM lineage_edge"
                + " WHERE to_key IN (<to>)")
        .bindList("to", keysByEdge.keySet().stream().map(StoredEdge::toKey).distinct().toList())
        .map(
            (rs, ctx) ->
                Map.entry(
                    new StoredEdge(rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5)),
                    rs.getLong(1)))
        .filter(stored -> keysByEdge.containsKey(stored.getKey()))
        .forEach(stored -> edgeKeys.put(keysByEdge.get(stored.getKey()), stored.getValue()));
    return edgeKeys;
  }

  private static StoredEdge edge(final Key key, final Map<String, Integer> nodes) {
    return new StoredEdge(
        nodes.get(key.fromId()),
        nodes.get(key.toId()),
        nodes.getOrDefault(key.viaId(), NO_PIPELINE),
        key.source());
  }

  private static EdgeRow edgeRow(final CopiedFact fact, final StoredEdge edge) {
    return new EdgeRow(
        edge.fromKey(),
        edge.toKey(),
        edge.viaKey(),
        edge.source(),
        fact.createdAt(),
        fact.lastSeenAt());
  }

  private void addDetails(
      final List<CopiedFact> facts, final Map<Key, Long> edges, final Map<String, Integer> texts) {
    insert(
        "lineage_edge_detail (edge_key, sql_key, description_key, temp_tables, created_by,"
            + " updated_by)",
        facts.stream()
            .map(
                fact ->
                    new DetailRow(
                        edges.get(fact.key()),
                        textKey(fact.payload().sql(), texts),
                        textKey(fact.payload().description(), texts),
                        fact.payload().tempTables(),
                        fact.payload().createdBy(),
                        fact.payload().updatedBy()))
            .toList(),
        "edgeKey",
        "sqlKey",
        "descriptionKey",
        "tempTables",
        "createdBy",
        "updatedBy");
  }

  private void addMappings(
      final List<CopiedFact> facts,
      final Map<Key, Long> edges,
      final Map<String, Integer> nodes,
      final Map<Column, Integer> columns,
      final Map<String, Integer> texts) {
    final List<MappingRow> rows = new ArrayList<>();
    for (final CopiedFact fact : facts) {
      final Map<ColumnName, Integer> numbers = new HashMap<>();
      for (final Mapping mapping : fact.mappings()) {
        final int number = numbers.merge(mapping.to(), 0, (last, first) -> last + 1);
        final int to = columns.get(new Column(nodes.get(fact.key().toId()), mapping.to()));
        for (final ColumnName source : mapping.from()) {
          rows.add(
              new MappingRow(
                  edges.get(fact.key()),
                  to,
                  number,
                  columns.get(new Column(nodes.get(fact.key().fromId()), source)),
                  textKey(mapping.function(), texts)));
        }
      }
    }
    insert(
        "lineage_column_edge (edge_key, to_column_key, mapping_no, from_column_key, function_key)",
        rows,
        "edgeKey",
        "toColumnKey",
        "mappingNo",
        "fromColumnKey",
        "functionKey");
  }

  private static Integer textKey(final String text, final Map<String, Integer> texts) {
    return text == null ? null : texts.get(hash(text));
  }

  /** The keys of rows by a unique text column. */
  private Map<String, Integer> keys(
      final String table, final String key, final String by, final Collection<String> values) {
    final Map<String, Integer> keys = new HashMap<>();
    for (final List<String> chunk : chunks(List.copyOf(values), CHUNK)) {
      keys.putAll(
          handle
              .createQuery(
                  "SELECT %s, %s FROM %s WHERE %s IN (<values>)".formatted(by, key, table, by))
              .bindList("values", chunk)
              .map((rs, ctx) -> Map.entry(rs.getString(1), rs.getInt(2)))
              .stream()
              .collect(toMap(Map.Entry::getKey, Map.Entry::getValue)));
    }
    return keys;
  }

  private <T> void insert(final String into, final List<T> rows, final String... fields) {
    for (final List<T> chunk : chunks(rows, CHUNK)) {
      handle
          .createUpdate("INSERT INTO " + into + " VALUES <rows>")
          .bindMethodsList("rows", chunk, List.of(fields))
          .execute();
    }
  }

  static String hash(final String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java runtime provides SHA-256", e);
    }
  }
}
