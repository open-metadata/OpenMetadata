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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.ontology.OntologyRecordMapping.conflict;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.schema.api.data.OntologyStatementColumn;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyHopJoins.ColumnPair;
import org.openmetadata.service.ontology.OntologyHopJoins.Join;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedClass;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyRecordMapping.PropertyColumn;
import org.openmetadata.service.ontology.OntologyRelationPath.Joined;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedRowFilter;
import org.openmetadata.service.ontology.sql.TypedStatement;
import org.openmetadata.service.ontology.sql.TypedValue;
import org.openmetadata.service.ontology.sql.TypedValues;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Builds every SELECT that the table bindings of a class describe. It reads no database: callers
 * pass the bound tables the reader may view. Each statement keeps the rows that the row filter of
 * each table it reads keeps. It is built as a {@link TypedStatement}, so the engine family of the
 * first table writes every name and every value
 * (ADR:2026-11-22-generated-sql-keeps-typed-values-apart-from-its-text).
 *
 * <p>{@link #find}, {@link #open}, {@link #expand}, {@link #count} and {@link #top} are about
 * records. A record is a row of the identity table whose subject key holds no null, and each of
 * these statements starts from that table
 * (ADR:2026-11-22-record-statements-start-from-the-identity-table). {@link #generate} lists the
 * rows that search-around hops reach
 * (ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension).
 */
public final class OntologyConceptSqlGenerator {
  public static final int ROW_LIMIT = 50;
  public static final int FIND_ROWS = 25;
  public static final int EXPAND_ROWS = 25;
  public static final int OPEN_ROWS = 100;
  public static final int TOP_RECORDS = 8;
  static final String NO_VISIBLE_TABLE =
      "has no bound table you can view among its first "
          + OntologyConceptQueryService.TABLE_BINDINGS_READ
          + " table bindings";
  private static final String FIRST = alias(0);
  private static final String AFTER = "after key";
  private static final String COUNT = "COUNT(*) AS records";
  private static final String COUNT_LINKS = "COUNT(*) AS links";
  private static final String INNER_JOIN = "JOIN";
  private static final String LEFT_JOIN = "LEFT JOIN";

  /**
   * One table bound to one concept, as that concept binds it.
   *
   * @param columns every bound column path, in binding order
   * @param objectColumns the column each object property is bound to, a foreign key to the target
   *     concept's identifier column
   * @param identifier the column bound to the concept's identifier property, or empty
   * @param rowFilter the binding's row filter with its values parsed, or null when it has none. It
   *     is asked only for a table the statement reads, and a stored filter that no longer parses
   *     is a 400 then
   */
  public record BoundTable(
      String fullyQualifiedName,
      String serviceType,
      List<List<String>> columns,
      Map<UUID, List<String>> objectColumns,
      List<String> identifier,
      List<TableConstraint> constraints,
      Supplier<TypedRowFilter> rowFilter) {
    /** A table whose binding has no row filter. */
    public BoundTable(
        final String fullyQualifiedName,
        final String serviceType,
        final List<List<String>> columns,
        final Map<UUID, List<String>> objectColumns,
        final List<String> identifier,
        final List<TableConstraint> constraints) {
      this(
          fullyQualifiedName,
          serviceType,
          columns,
          objectColumns,
          identifier,
          constraints,
          () -> null);
    }
  }

  /**
   * A concept and the tables it binds that the reader may view, in asset id order. The concept a
   * statement starts from holds the one table that its bindings pick, or no table.
   */
  public record BoundConcept(String label, List<BoundTable> tables) {}

  /**
   * One search-around hop.
   *
   * @param inverse the live object property of the same ontology that {@code property} names as its
   *     inverse, whether or not the reader may view it, or null
   */
  public record Hop(UUID property, UUID inverse, String label, BoundConcept target) {
    /** A self-inverse names no other direction, so it never orients a join. */
    Optional<UUID> otherInverse() {
      return inverse == null || inverse.equals(property) ? Optional.empty() : Optional.of(inverse);
    }
  }

  /**
   * The statement over search-around hops in its two finished forms.
   *
   * @param sql the form a person reads
   * @param escapedSql the form a reader of {@code :name} parameters runs
   */
  public record Generated(
      String sql,
      String escapedSql,
      OntologyConceptQueryDialect dialect,
      String service,
      String serviceType,
      List<String> tables) {}

  /**
   * A statement about the records of a class.
   *
   * @param columns what each result column holds, in order
   * @param rowCap the most rows a reader takes
   * @param extraRow whether the statement asks for one row more than {@code rowCap}
   * @param read the tables the statement reads, in join order
   * @param orderedBy the indexes of the result columns that hold the key the statement orders by,
   *     in order, or empty when the statement has no order
   */
  record RecordStatement(
      TypedStatement text,
      SqlEngineFamily family,
      List<OntologyStatementColumn> columns,
      int rowCap,
      boolean extraRow,
      List<MappedTable> read,
      List<Integer> orderedBy) {}

  /** One statement about records while it is written. */
  private static final class Draft {
    private final SqlEngineFamily family;
    private final TypedStatement.Builder sql = TypedStatement.builder();
    private final OntologySelectText select;
    private final OntologyStatementProjection list;
    private final List<MappedTable> read = new ArrayList<>();

    Draft(final MappedTable first) {
      this(first, OntologyStatementMasks.NONE);
    }

    Draft(final MappedTable first, final OntologyStatementMasks mask) {
      list = new OntologyStatementProjection(mask);
      family = SqlEngineFamily.ofServiceType(first.serviceType());
      select = new OntologySelectText(sql, family.dialect());
      read.add(first);
    }

    RecordStatement finished(final int rowCap, final boolean extraRow) {
      return finished(rowCap, extraRow, List.of());
    }

    RecordStatement finished(
        final int rowCap, final boolean extraRow, final List<Integer> orderedBy) {
      return new RecordStatement(
          sql.build(), family, list.columns(), rowCap, extraRow, List.copyOf(read), orderedBy);
    }
  }

  private OntologyConceptSqlGenerator() {}

  public static Generated generate(final BoundConcept root, final List<Hop> hops) {
    final BoundTable first = rootTable(root);
    final SqlEngineFamily family = SqlEngineFamily.ofServiceType(first.serviceType());
    final List<Join> joins = OntologyHopJoins.joins(first, hops);
    final List<BoundTable> read = new ArrayList<>(List.of(first));
    joins.forEach(join -> read.add(join.table()));
    final var finished = family.finish(statement(family.dialect(), read, joins));
    return new Generated(
        finished.sql(),
        finished.escapedSql(),
        family.dialect(),
        fqnParts(first.fullyQualifiedName(), 1).getFirst(),
        first.serviceType(),
        read.stream().map(BoundTable::fullyQualifiedName).toList());
  }

  public static OntologyConceptQueryDialect dialectOf(final String serviceType) {
    return SqlEngineFamily.ofServiceType(serviceType).dialect();
  }

  /** The key, the display name and the bound columns of the identity table, at most 25 rows. */
  static RecordStatement find(final MappedClass type, final String matchText) {
    return find(type, matchText, OntologyStatementMasks.NONE);
  }

  static RecordStatement find(
      final MappedClass type, final String matchText, final OntologyStatementMasks mask) {
    final MappedTable identity = type.identity();
    final Draft draft = new Draft(identity, mask);
    draft.list.key(type, FIRST).values(type, identity, FIRST);
    draft.list.writeTo(draft.select.select(FIND_ROWS));
    draft.select.from(identity.fullyQualifiedName(), FIRST);
    keyIsSet(draft.select, identity, FIRST);
    rowFilter(draft.select, identity, FIRST);
    if (matchText != null && !matchText.isEmpty()) {
      match(draft.select, type, matchText, mask);
    }
    draft.select.limit(FIND_ROWS);
    return draft.finished(FIND_ROWS, false);
  }

  /**
   * Every bound column of one record. A contributing table joins on the subject key with a {@code
   * LEFT JOIN} that carries its row filter, so a record with no contributing row still opens, and
   * several contributing rows for one key give several rows.
   */
  static RecordStatement open(
      final MappedClass type, final List<MappedTable> contributing, final List<?> key) {
    return open(type, contributing, key, OntologyStatementMasks.NONE);
  }

  static RecordStatement open(
      final MappedClass type,
      final List<MappedTable> contributing,
      final List<?> key,
      final OntologyStatementMasks mask) {
    final MappedTable identity = type.identity();
    final List<TypedValue> values = TypedValues.key(identity.key(), key);
    final List<MappedTable> joined =
        contributing.stream().filter(table -> !type.dataColumns(table).isEmpty()).toList();
    final Draft draft = new Draft(identity, mask);
    draft.list.key(type, FIRST).values(type, identity, FIRST);
    for (int index = 0; index < joined.size(); index++) {
      draft.list.values(type, joined.get(index), alias(index + 1));
    }
    draft.list.writeTo(draft.select.select(OPEN_ROWS + 1));
    draft.select.from(identity.fullyQualifiedName(), FIRST);
    for (int index = 0; index < joined.size(); index++) {
      leftJoin(draft, type, joined.get(index), alias(index + 1));
    }
    keyEquals(draft.select, identity, values);
    rowFilter(draft.select, identity, FIRST);
    draft.select.limit(OPEN_ROWS + 1);
    return draft.finished(OPEN_ROWS, true);
  }

  /**
   * The records that one record relates to: the key of the start record, then the key and the
   * display name of each related record. It asks for one row more than a page holds. The rows are
   * ordered by the key of the related record, in key order, and an {@code after} that holds values
   * keeps only the related records whose key comes after it. A null or an empty {@code after}
   * starts at the first related record, because a request that leaves the field out reads as an
   * empty list. A related key with a column of a type that takes no value, such as JSON, gives a
   * statement with no order and an empty {@code orderedBy}, and {@code after} on it is refused
   * (ADR:2026-11-22-record-statements-start-from-the-identity-table).
   */
  static RecordStatement expand(
      final OntologyRelationPath path, final List<?> key, final List<?> after) {
    return expand(path, key, after, OntologyStatementMasks.NONE);
  }

  static RecordStatement expand(
      final OntologyRelationPath path,
      final List<?> key,
      final List<?> after,
      final OntologyStatementMasks mask) {
    final MappedTable identity = path.start().identity();
    final List<TypedValue> values = TypedValues.key(identity.key(), key);
    final MappedTable related = path.related().identity();
    final boolean continued = after != null && !after.isEmpty();
    final List<TypedValue> following =
        continued ? TypedValues.key(related.key(), after, AFTER) : List.of();
    final String last = alias(path.joins().size());
    final Draft draft = new Draft(identity, mask);
    draft.list.key(path.start(), FIRST).key(path.related(), last).displayName(path.related(), last);
    draft.list.writeTo(draft.select.select(EXPAND_ROWS + 1));
    chain(draft, path);
    keyEquals(draft.select, identity, values);
    chainFilters(draft.select, path);
    if (continued) {
      keyAfter(draft.select, related, following, last);
    }
    final boolean ordered = TypedValues.takeValues(related.key());
    if (ordered) {
      orderByKey(draft.select, related, last);
    }
    draft.select.limit(EXPAND_ROWS + 1);
    final int relatedKey = identity.keyPaths().size();
    return draft.finished(
        EXPAND_ROWS,
        true,
        ordered
            ? IntStream.range(relatedKey, relatedKey + related.keyPaths().size()).boxed().toList()
            : List.of());
  }

  /** The number of records of the class in one row: the distinct keys of its identity table. */
  static RecordStatement count(final MappedClass type) {
    final MappedTable identity = type.identity();
    final Draft draft = new Draft(identity);
    draft.list.count(type);
    draft.select.select(1).sql(COUNT);
    final OntologySelectText keys = draft.select.fromDistinct(draft.family.dialect());
    final List<List<String>> key = identity.keyPaths();
    for (int part = 0; part < key.size(); part++) {
      draft.sql.sql(part == 0 ? "" : ", ").column(FIRST, key.get(part)).sql(" AS k" + part);
    }
    keys.from(identity.fullyQualifiedName(), FIRST);
    keyIsSet(keys, identity, FIRST);
    rowFilter(keys, identity, FIRST);
    draft.select.closeDerived("k");
    draft.select.limit(1);
    return draft.finished(1, false);
  }

  /**
   * The records of the start class that relate to the most records along the path, each with its
   * key, its display name and the number of related rows it joins.
   */
  static RecordStatement top(final OntologyRelationPath path) {
    final MappedTable identity = path.start().identity();
    final Draft draft = new Draft(identity);
    draft.list.key(path.start(), FIRST).displayName(path.start(), FIRST);
    draft.list.writeTo(draft.select.select(TOP_RECORDS)).sql(", " + COUNT);
    chain(draft, path);
    keyIsSet(draft.select, identity, FIRST);
    chainFilters(draft.select, path);
    draft.list.writeTo(draft.select.clause("GROUP BY"));
    draft.select.clause("ORDER BY").sql("records DESC");
    identity.keyPaths().forEach(part -> draft.sql.sql(", ").column(FIRST, part));
    draft.select.limit(TOP_RECORDS);
    draft.list.count(path.related());
    return draft.finished(TOP_RECORDS, false);
  }

  /**
   * The number of links of a relation in one row. A link is a pair of a record of the class that
   * binds the relation and an object key with no null part. The record passes the row filter of
   * its identity table and has a whole key. Over a link table or another contributing table, the
   * row of that table joins the record on the subject key and passes the table's own row filter.
   * The object need not be a record. The statement has no {@code ORDER BY} and no row limit.
   *
   * <p>Forward from the binding class, the count is every link: the statement starts at the
   * binding class's identity table and reads the object key from the columns that hold the join.
   * Inverse from the other class, the count is the links whose object is a record of the start
   * class: the statement starts at the start class's identity table, joins the binding class's
   * identity table, through the link table when one holds the join, and applies that table's row
   * filter and whole-key rule. The row filter of the object class applies only when the count
   * starts from it.
   */
  static RecordStatement links(final OntologyRelationPath path) {
    final MappedTable identity = path.start().identity();
    final List<Joined> joins = path.joins();
    final Joined last = joins.getLast();
    final boolean namesKeyOnly = path.direction() == OntologyStatementDirection.FORWARD;
    final List<Joined> read = namesKeyOnly ? joins.subList(0, joins.size() - 1) : joins;
    final String relatedAlias = alias(read.size());
    final List<List<String>> related =
        namesKeyOnly
            ? last.on().stream().map(JoinPair::previous).toList()
            : last.table().keyPaths();
    final Draft draft = new Draft(identity);
    draft.list.count(path.related());
    draft.select.selectAll().sql(COUNT_LINKS);
    final OntologySelectText keys = draft.select.fromDistinct(draft.family.dialect());
    final List<List<String>> start = identity.keyPaths();
    for (int part = 0; part < start.size(); part++) {
      draft.sql.sql(part == 0 ? "" : ", ").column(FIRST, start.get(part)).sql(" AS k" + part);
    }
    for (int part = 0; part < related.size(); part++) {
      draft.sql.sql(", ").column(relatedAlias, related.get(part)).sql(" AS r" + part);
    }
    chain(draft, keys, path.start(), read);
    keyIsSet(keys, identity, FIRST);
    rowFilter(keys, identity, FIRST);
    related.forEach(part -> keys.where().column(relatedAlias, part).sql(" IS NOT NULL"));
    final int filtered = read.size();
    for (int index = 0; index < filtered; index++) {
      rowFilter(keys, read.get(index).table(), alias(index + 1));
    }
    draft.select.closeDerived("k");
    return draft.finished(1, false);
  }

  /**
   * Text with no uppercase letter matches without regard to case. Text with an uppercase letter
   * matches as written, because the text reaches the statement only as the pattern that {@link
   * TypedValues#searchText} parsed and is never rewritten on the way.
   */
  private static void match(
      final OntologySelectText select,
      final MappedClass type,
      final String matchText,
      final OntologyStatementMasks mask) {
    final PropertyColumn name =
        type.displayName()
            .orElseThrow(
                () ->
                    conflict(
                        "Class %s binds no display name column on its identity table, so it takes"
                            + " no match text",
                        type.iri()));
    if (mask.hides(type.identity(), name.path())) {
      throw new BadRequestException(
          String.format(
              "Class %s takes no match text, because the mask withholds its display name column",
              type.iri()));
    }
    final TypedValue text = TypedValues.searchText(type.identity().require(name.path()), matchText);
    final boolean anyCase = matchText.equals(matchText.toLowerCase(Locale.ROOT));
    final TypedStatement.Builder sql = select.where();
    if (anyCase) {
      sql.sql("LOWER(").column(FIRST, name.path()).sql(")");
    } else {
      sql.column(FIRST, name.path());
    }
    sql.sql(" LIKE ").contains(text);
  }

  private static void leftJoin(
      final Draft draft, final MappedClass type, final MappedTable table, final String alias) {
    requireSameDatabase(type, table);
    final TypedStatement.Builder on =
        draft.select.join(LEFT_JOIN, table.fullyQualifiedName(), alias);
    equalColumns(on, type.keyPairs(table), FIRST, alias);
    final TypedRowFilter filter = table.filter();
    if (filter != null) {
      filter.appendTo(on.sql(" AND "), alias);
    }
    draft.read.add(table);
  }

  /** The start table, then one inner join for each table of the path. */
  private static void chain(final Draft draft, final OntologyRelationPath path) {
    chain(draft, draft.select, path.start(), path.joins());
  }

  /** The start table, then one inner join for each of {@code joins}, written by {@code select}. */
  private static void chain(
      final Draft draft,
      final OntologySelectText select,
      final MappedClass start,
      final List<Joined> joins) {
    select.from(start.identity().fullyQualifiedName(), FIRST);
    for (int index = 0; index < joins.size(); index++) {
      final Joined joined = joins.get(index);
      requireSameDatabase(start, joined.table());
      equalColumns(
          select.join(INNER_JOIN, joined.table().fullyQualifiedName(), alias(index + 1)),
          joined.on(),
          alias(index),
          alias(index + 1));
      draft.read.add(joined.table());
    }
  }

  /** The row filter of every table on the path, and a related key that holds no null. */
  private static void chainFilters(
      final OntologySelectText select, final OntologyRelationPath path) {
    rowFilter(select, path.start().identity(), FIRST);
    final int last = path.joins().size() - 1;
    for (int index = 0; index <= last; index++) {
      final MappedTable table = path.joins().get(index).table();
      if (index == last) {
        keyIsSet(select, table, alias(index + 1));
      }
      rowFilter(select, table, alias(index + 1));
    }
  }

  static void equalColumns(
      final TypedStatement.Builder on,
      final List<JoinPair> pairs,
      final String previous,
      final String joined) {
    for (int index = 0; index < pairs.size(); index++) {
      on.sql(index == 0 ? "" : " AND ")
          .column(joined, pairs.get(index).joined())
          .sql(" = ")
          .column(previous, pairs.get(index).previous());
    }
  }

  private static void keyIsSet(
      final OntologySelectText select, final MappedTable table, final String alias) {
    // A key column that left the table is a 409 here, before any text names it.
    table.key();
    table.keyPaths().forEach(part -> select.where().column(alias, part).sql(" IS NOT NULL"));
  }

  private static void keyEquals(
      final OntologySelectText select, final MappedTable identity, final List<TypedValue> values) {
    final List<List<String>> key = identity.keyPaths();
    for (int part = 0; part < key.size(); part++) {
      select.where().column(FIRST, key.get(part)).sql(" = ").value(values.get(part));
    }
  }

  /**
   * Keeps the rows whose key comes after {@code values} in key order, written as {@code (k1 > v1)
   * OR (k1 = v1 AND k2 > v2) ...} because several engines have no row-value comparison. The engine
   * compares, with its own collation.
   */
  private static void keyAfter(
      final OntologySelectText select,
      final MappedTable table,
      final List<TypedValue> values,
      final String alias) {
    final List<List<String>> key = table.keyPaths();
    final TypedStatement.Builder sql = select.where();
    final boolean several = key.size() > 1;
    sql.sql(several ? "(" : "");
    for (int part = 0; part < key.size(); part++) {
      sql.sql(part == 0 ? "" : " OR ").sql(part == 0 ? "" : "(");
      for (int equal = 0; equal < part; equal++) {
        sql.column(alias, key.get(equal)).sql(" = ").value(values.get(equal)).sql(" AND ");
      }
      sql.column(alias, key.get(part)).sql(" > ").value(values.get(part));
      sql.sql(part == 0 ? "" : ")");
    }
    sql.sql(several ? ")" : "");
  }

  /** {@code ORDER BY} the key columns of {@code table}, ascending, in key order. */
  private static void orderByKey(
      final OntologySelectText select, final MappedTable table, final String alias) {
    final TypedStatement.Builder sql = select.clause("ORDER BY");
    final List<List<String>> key = table.keyPaths();
    for (int part = 0; part < key.size(); part++) {
      sql.sql(part == 0 ? "" : ", ").column(alias, key.get(part));
    }
  }

  private static void rowFilter(
      final OntologySelectText select, final MappedTable table, final String alias) {
    final TypedRowFilter filter = table.filter();
    if (filter != null) {
      filter.appendTo(select.where(), alias);
    }
  }

  /** A statement names {@code schema.table}, so every table it reads sits in one database. */
  private static void requireSameDatabase(final MappedClass type, final MappedTable table) {
    if (!type.identity().database().equals(table.database())) {
      throw conflict(
          "Table %s is in another database than the identity table of class %s",
          table.fullyQualifiedName(), type.iri());
    }
  }

  /** The one table a statement starts from, which its caller found from the table bindings. */
  private static BoundTable rootTable(final BoundConcept root) {
    final List<BoundTable> tables = listOrEmpty(root.tables());
    if (tables.isEmpty()) {
      throw new BadRequestException(String.format("Concept %s %s", root.label(), NO_VISIBLE_TABLE));
    }
    return tables.getFirst();
  }

  /**
   * The statement over the tables it reads, in join order: the first table, then one for each
   * hop. It selects the bound columns of the last table. A hop's relation label is no part of the
   * statement, and callers return the labels beside it.
   */
  private static TypedStatement statement(
      final OntologyConceptQueryDialect dialect,
      final List<BoundTable> read,
      final List<Join> joins) {
    final boolean aliased = !joins.isEmpty();
    final TypedStatement.Builder sql = TypedStatement.builder();
    final OntologySelectText select = new OntologySelectText(sql, dialect);
    selectList(select.select(ROW_LIMIT), read.getLast(), aliased ? alias(joins.size()) : null);
    select.from(read.getFirst().fullyQualifiedName(), aliased ? FIRST : null);
    for (int index = 0; index < joins.size(); index++) {
      joinLine(select, joins.get(index), index + 1);
    }
    for (int index = 0; index < read.size(); index++) {
      final TypedRowFilter filter = read.get(index).rowFilter().get();
      if (filter != null) {
        filter.appendTo(select.where(), aliased ? alias(index) : null);
      }
    }
    select.limit(ROW_LIMIT);
    return sql.build();
  }

  private static void selectList(
      final TypedStatement.Builder sql, final BoundTable table, final String alias) {
    final List<List<String>> columns = List.copyOf(new LinkedHashSet<>(table.columns()));
    if (columns.isEmpty()) {
      sql.sql(alias == null ? "*" : alias + ".*");
    } else {
      sql.column(alias, columns.getFirst());
      columns.subList(1, columns.size()).forEach(path -> sql.sql(", ").column(alias, path));
    }
  }

  private static void joinLine(final OntologySelectText select, final Join join, final int index) {
    final TypedStatement.Builder on =
        select.join(INNER_JOIN, join.table().fullyQualifiedName(), alias(index));
    for (int pair = 0; pair < join.on().size(); pair++) {
      final ColumnPair columns = join.on().get(pair);
      on.sql(pair == 0 ? "" : " AND ")
          .column(alias(index - 1), columns.left())
          .sql(" = ")
          .column(alias(index), columns.right());
    }
  }

  static String alias(final int index) {
    return "t" + index;
  }

  /** The first {@code count} unquoted FQN parts: 1 is the service, 2 its database too. */
  static List<String> fqnParts(final String tableFqn, final int count) {
    return List.of(FullyQualifiedName.split(tableFqn)).subList(0, count).stream()
        .map(FullyQualifiedName::unquoteName)
        .toList();
  }
}
