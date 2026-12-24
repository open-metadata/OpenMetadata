package org.openmetadata.service.lineage.sql;

import static java.util.stream.Collectors.toMap;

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
import java.util.function.Consumer;
import java.util.function.Function;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ColumnRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.KeyRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewColumn;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewText;

/** The assets, columns and texts that edges share: finds the key of each, adding what is missing. */
final class SharedRows {
  /** Rows in one statement. */
  static final int CHUNK = 1000;

  private static final int SORT_NAME_LENGTH = 256;

  /** A column of one asset. */
  record AssetColumn(int nodeKey, ColumnName name) {}

  private record HashedColumn(int nodeKey, String nameHash) {}

  private final LineageTableDAOs tables;

  SharedRows(final LineageTableDAOs tables) {
    this.tables = tables;
  }

  Map<String, Integer> nodeKeys(final Collection<EntityReference> assets) {
    final Map<String, NewNode> nodes = new LinkedHashMap<>();
    assets.stream()
        .filter(Objects::nonNull)
        .map(SharedRows::named)
        .map(NewNode::of)
        .forEach(node -> nodes.put(node.entityId(), node));
    return keys(
        nodes,
        ids -> byNaturalKey(tables.lineageNodeDAO().find(ids)),
        tables.lineageNodeDAO()::add,
        ids -> byNaturalKey(tables.lineageNodeDAO().findAdded(ids)));
  }

  // A reference made from a client's request can hold no more than the id.
  private static EntityReference named(final EntityReference asset) {
    return asset.getFullyQualifiedName() == null
        ? Entity.getEntityReferenceById(asset.getType(), asset.getId(), Include.ALL)
        : asset;
  }

  /** The keys of these texts by the text. A null text is not stored. */
  Map<String, Integer> textKeys(final Collection<String> texts) {
    final Map<String, NewText> byHash = new LinkedHashMap<>();
    texts.stream()
        .filter(Objects::nonNull)
        .map(text -> new NewText(hash(text), text))
        .forEach(text -> byHash.put(text.textHash(), text));
    final Map<String, Integer> keys =
        keys(
            byHash,
            hashes -> byNaturalKey(tables.lineageTextDAO().find(hashes)),
            tables.lineageTextDAO()::add,
            hashes -> byNaturalKey(tables.lineageTextDAO().findAdded(hashes)));
    return byHash.values().stream()
        .collect(toMap(NewText::body, text -> keys.get(text.textHash())));
  }

  Map<AssetColumn, Integer> columnKeys(final Collection<AssetColumn> columns) {
    final Map<HashedColumn, NewColumn> byHash = new LinkedHashMap<>();
    columns.stream()
        .map(column -> newColumn(column.nodeKey(), column.name()))
        .forEach(column -> byHash.put(hashed(column), column));
    final Map<HashedColumn, Integer> keys =
        keys(
            byHash,
            wanted -> byHash(tables.lineageColumnDAO().find(nodesOf(wanted), hashesOf(wanted))),
            tables.lineageColumnDAO()::add,
            wanted ->
                byHash(tables.lineageColumnDAO().findAdded(nodesOf(wanted), hashesOf(wanted))));
    return columns.stream()
        .distinct()
        .collect(toMap(Function.identity(), column -> keys.get(hashed(column))));
  }

  static NewColumn newColumn(final int nodeKey, final ColumnName column) {
    final String lower = column.name().toLowerCase(Locale.ROOT);
    return new NewColumn(
        nodeKey,
        column.name(),
        column.whole(),
        hash(column.name()),
        lower.substring(0, Math.min(lower.length(), SORT_NAME_LENGTH)));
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

  static <T> List<List<T>> chunks(final Collection<T> all) {
    final List<T> rows = List.copyOf(all);
    final List<List<T>> chunks = new ArrayList<>();
    for (int start = 0; start < rows.size(); start += CHUNK) {
      chunks.add(rows.subList(start, Math.min(start + CHUNK, rows.size())));
    }
    return chunks;
  }

  // Looking first keeps the common case, where every row exists, to one read and no lock.
  private static <K, R> Map<K, Integer> keys(
      final Map<K, R> wanted,
      final Function<List<K>, Map<K, Integer>> find,
      final Consumer<List<R>> add,
      final Function<List<K>, Map<K, Integer>> findAdded) {
    final Map<K, Integer> keys = new HashMap<>();
    chunks(wanted.keySet()).forEach(chunk -> keys.putAll(find.apply(chunk)));
    final List<K> missing = wanted.keySet().stream().filter(key -> !keys.containsKey(key)).toList();
    for (final List<K> chunk : chunks(missing)) {
      add.accept(chunk.stream().map(wanted::get).toList());
      keys.putAll(findAdded.apply(chunk));
    }
    return keys;
  }

  private static Map<String, Integer> byNaturalKey(final List<KeyRow> rows) {
    return rows.stream().collect(toMap(KeyRow::naturalKey, KeyRow::rowKey));
  }

  private static Map<HashedColumn, Integer> byHash(final List<ColumnRow> rows) {
    return rows.stream()
        .collect(
            toMap(row -> new HashedColumn(row.nodeKey(), row.nameHash()), ColumnRow::columnKey));
  }

  private static HashedColumn hashed(final NewColumn column) {
    return new HashedColumn(column.nodeKey(), column.nameHash());
  }

  private static HashedColumn hashed(final AssetColumn column) {
    return new HashedColumn(column.nodeKey(), hash(column.name().name()));
  }

  private static List<Integer> nodesOf(final List<HashedColumn> columns) {
    return columns.stream().map(HashedColumn::nodeKey).distinct().toList();
  }

  private static List<String> hashesOf(final List<HashedColumn> columns) {
    return columns.stream().map(HashedColumn::nameHash).distinct().toList();
  }
}
