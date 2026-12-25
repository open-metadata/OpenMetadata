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

import static java.util.stream.Collectors.toSet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.ColumnName;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Key;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Mapping;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Pair;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Payload;

/** Reads lineage as {@code entity_relationship} stores it and restates each row as an edge fact. */
final class LineageRows {
  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final int PAGE_ROWS = 500;

  /**
   * One edge between wide assets can hold a megabyte. A page is parsed, restated and read back, which
   * takes tens of times its size in memory, so it is this that has a limit and not only its rows.
   */
  private static final long PAGE_BYTES = 8L << 20;

  private static final String NO_PIPELINE = "";
  private static final String SOURCE = "source";

  private static final String COLUMNS = "fromId, toId, fromEntity, toEntity, json";

  // Both seek in idx_er_relation_fromEntity_toId. Rows are walked one type of asset at a time: a
  // page
  // that could span two would make the database read the type from its start again. Without the
  // hint
  // MySQL walks another index in toId order; PostgreSQL reads it as a comment.
  private static final String PAGE =
      "SELECT /*+ INDEX(entity_relationship idx_er_relation_fromEntity_toId) */ %s"
          + " FROM entity_relationship WHERE relation = :upstream AND fromEntity = :fromType"
          + " AND toId >= :toId AND (toId > :toId OR fromId > :fromId)"
          + " ORDER BY toId, fromId LIMIT :limit";
  private static final String NEXT_TYPE =
      "SELECT MIN(fromEntity) FROM entity_relationship"
          + " WHERE relation = :upstream AND fromEntity > :fromType";
  // The primary key, by fromId.
  private static final String BETWEEN =
      "SELECT fromId, toId, %s FROM entity_relationship WHERE relation = :upstream"
          + " AND fromId IN (<fromIds>) AND toId IN (<toIds>)";

  record Row(String fromId, String toId, String fromType, String toType, JsonNode details) {
    /** Sorts before every stored row. */
    static final Row START = before("");

    /** Sorts before every stored row of an edge that starts at this type of asset. */
    static Row before(final String fromType) {
      return new Row("", "", fromType, "", MissingNode.getInstance());
    }

    Pair pair() {
      return new Pair(fromId, toId);
    }

    boolean isEdge() {
      return !SourceCodes.isRollup(details.path(SOURCE).asText());
    }

    JsonNode pipeline() {
      return details.path("pipeline");
    }
  }

  private final Handle handle;
  private final JsonText json;
  private final Set<String> bots;

  LineageRows(final Handle handle, final ConnectionType dialect) {
    this.handle = handle;
    this.json = new JsonText(dialect);
    this.bots =
        handle
            .createQuery("SELECT " + json.at("botUser", "name") + " FROM bot_entity")
            .mapTo(String.class)
            .collect(toSet());
  }

  /** How many rows to read at a time after {@code last}. None when the walk is finished. */
  List<Integer> pageLengthsAfter(final Row last) {
    return pageLengths(after(last, PAGE_ROWS, json.size(), rs -> rs.getLong(1)));
  }

  /** The rows after {@code last} in the order of the walk, or none when it is finished. */
  List<Row> pageAfter(final Row last, final int length) {
    return after(last, length, COLUMNS, LineageRows::row);
  }

  /** Pages within the limits above, unless one row alone is not, given each row's size in order. */
  static List<Integer> pageLengths(final List<Long> sizes) {
    final List<Integer> lengths = new ArrayList<>();
    long bytes = 0;
    int rows = 0;
    for (final long size : sizes) {
      if (rows > 0 && bytes + size > PAGE_BYTES) {
        lengths.add(rows);
        bytes = 0;
        rows = 0;
      }
      bytes += size;
      rows++;
    }
    if (rows > 0) {
      lengths.add(rows);
    }
    return lengths;
  }

  private interface RowReader<T> {
    T read(ResultSet row) throws SQLException;
  }

  /** Reads up to {@code limit} rows after {@code last}, or none when the walk is finished. */
  private <T> List<T> after(
      final Row last, final int limit, final String columns, final RowReader<T> reader) {
    List<T> page = afterInType(last, limit, columns, reader);
    Optional<String> type = Optional.of(last.fromType());
    while (page.isEmpty() && type.isPresent()) {
      type = nextType(type.get());
      page =
          type.map(next -> afterInType(Row.before(next), limit, columns, reader)).orElse(List.of());
    }
    return page;
  }

  private <T> List<T> afterInType(
      final Row last, final int limit, final String columns, final RowReader<T> reader) {
    return handle
        .createQuery(PAGE.formatted(columns))
        .bind("upstream", UPSTREAM)
        .bind("fromType", last.fromType())
        .bind("toId", last.toId())
        .bind("fromId", last.fromId())
        .bind("limit", limit)
        .map((rs, ctx) -> reader.read(rs))
        .list();
  }

  private Optional<String> nextType(final String type) {
    return Optional.ofNullable(
        handle
            .createQuery(NEXT_TYPE)
            .bind("upstream", UPSTREAM)
            .bind("fromType", type)
            .mapTo(String.class)
            .one());
  }

  private record Joined(Pair pair, String source) {}

  /** The pairs, among {@code pairs}, that a row still joins. */
  Set<Pair> joined(final Set<Pair> pairs) {
    return handle
        .createQuery(BETWEEN.formatted(json.at(SOURCE)))
        .bind("upstream", UPSTREAM)
        .bindList("fromIds", pairs.stream().map(Pair::fromId).distinct().toList())
        .bindList("toIds", pairs.stream().map(Pair::toId).distinct().toList())
        .map((rs, ctx) -> new Joined(new Pair(rs.getString(1), rs.getString(2)), rs.getString(3)))
        .stream()
        .filter(row -> !SourceCodes.isRollup(row.source()))
        .map(Joined::pair)
        .collect(toSet());
  }

  /** What rows state, and the assets they name. */
  record Stated(List<CopiedFact> facts, LineageAssets assets) {}

  /** The facts these rows state. A rollup, or an edge of an asset that is gone, states none. */
  Stated stated(final List<Row> rows) {
    final List<Row> edges = rows.stream().filter(Row::isEdge).toList();
    final LineageAssets assets = LineageAssets.of(edges, handle, json);
    return new Stated(
        edges.stream()
            .filter(row -> assets.has(row.fromId()) && assets.has(row.toId()))
            .map(row -> fact(row, assets))
            .toList(),
        assets);
  }

  private CopiedFact fact(final Row row, final LineageAssets assets) {
    final JsonNode details = row.details();
    final JsonNode pipeline = row.pipeline();
    final String pipelineId = pipeline.path("id").asText(NO_PIPELINE);
    final boolean hasPipeline = assets.has(pipelineId);
    final long createdAt = details.path("createdAt").asLong(0);
    return new CopiedFact(
        new Key(row.fromId(), row.toId(), hasPipeline ? pipelineId : NO_PIPELINE, source(row)),
        createdAt,
        details.path("updatedAt").asLong(createdAt),
        payload(details),
        mappings(row, assets));
  }

  // A Manual edge with no recorded author may be a person's, so it keeps a person's protection.
  private int source(final Row row) {
    final String author = row.details().path("updatedBy").asText(null);
    final boolean hasDetails = !row.details().isMissingNode();
    return SourceCodes.of(
        row.details().path(SOURCE).asText(SourceCodes.MANUAL_SOURCE),
        hasDetails && (author == null || !bots.contains(author)));
  }

  private static Payload payload(final JsonNode details) {
    return new Payload(
        text(details, "sqlQuery"),
        text(details, "description"),
        tempTables(details.path("tempLineageTables")),
        text(details, "createdBy"),
        text(details, "updatedBy"));
  }

  // A JSON column returns keys in an order of its own, so they are put in the one the server
  // writes.
  private static String tempTables(final JsonNode hops) {
    final ArrayNode ordered = JsonNodeFactory.instance.arrayNode();
    for (final JsonNode hop : hops) {
      final ObjectNode copy = ordered.addObject();
      List.of("fromEntity", "toEntity").forEach(end -> copy.set(end, hop.get(end)));
    }
    return ordered.isEmpty() ? null : ordered.toString();
  }

  private static SortedSet<Mapping> mappings(final Row row, final LineageAssets assets) {
    final SortedSet<Mapping> mappings = new TreeSet<>();
    for (final JsonNode mapping : row.details().path("columnsLineage")) {
      final SortedSet<ColumnName> sources = new TreeSet<>();
      mapping
          .path("fromColumns")
          .forEach(
              column ->
                  sources.add(
                      ColumnPaths.columnName(
                          column.asText(), row.fromType(), assets.nameOf(row.fromId()))));
      final String target = text(mapping, "toColumn");
      if (target != null && !sources.isEmpty()) {
        final String asset = assets.nameOf(row.toId());
        mappings.add(
            new Mapping(
                ColumnPaths.columnName(target, row.toType(), asset),
                text(mapping, "function"),
                sources));
      }
    }
    return mappings;
  }

  private static Row row(final ResultSet row) throws SQLException {
    final String json = row.getString(5);
    final JsonNode details = json == null ? null : JsonUtils.readTree(json);
    final boolean hasDetails = details != null && details.isObject();
    return new Row(
        row.getString(1),
        row.getString(2),
        row.getString(3),
        row.getString(4),
        hasDetails ? details : MissingNode.getInstance());
  }

  /** Null for a value that is absent, null or empty: none of them says anything. */
  private static String text(final JsonNode node, final String field) {
    final String value = node.path(field).asText(null);
    return value == null || value.isEmpty() ? null : value;
  }
}
