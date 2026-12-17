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

import static org.openmetadata.service.ontology.OntologyConceptSqlGenerator.alias;
import static org.openmetadata.service.ontology.OntologyConceptSqlGenerator.equalColumns;

import java.util.List;
import org.openmetadata.service.ontology.OntologyCheckProbe.FewerValues;
import org.openmetadata.service.ontology.OntologyCheckProbe.MoreValues;
import org.openmetadata.service.ontology.OntologyCheckProbe.NoRecord;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideList;
import org.openmetadata.service.ontology.OntologyCheckProbe.OutsideRange;
import org.openmetadata.service.ontology.OntologyCheckProbe.Reach;
import org.openmetadata.service.ontology.OntologyCheckProbe.ReadTable;
import org.openmetadata.service.ontology.OntologyCheckProbe.Unmatched;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.sql.TypedStatement;

/**
 * Writes the statements of a test from its probe
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). One statement lists the keys of
 * the records in violation, and the other counts the rows of that list. Both start from the
 * identity table of the class and keep only its records, so a row that is no record is never
 * counted, and a record is counted once however many rows hold it.
 */
final class OntologyShapeCheckSql {
  private static final String IDENTITY = alias(0);
  private static final String HOLDER = alias(1);
  private static final String VALUES = "k";
  private static final String VIOLATIONS = "c";
  private static final String COUNT = "COUNT(*) AS violations";
  private static final String DISTINCT = "DISTINCT ";
  private static final String INNER_JOIN = "JOIN";
  private static final String LEFT_JOIN = "LEFT JOIN";
  private static final String AND = " AND ";
  private static final String IS_NOT_NULL = " IS NOT NULL";

  /** The Postgres collation that compares by code point and folds nothing. */
  private static final String CODE_POINT_COLLATION = "C";

  private OntologyShapeCheckSql() {}

  /**
   * The statements of one test.
   *
   * @param count one row with one number: the records in violation
   * @param keys one row for each record in violation, with its key
   */
  record Statements(TypedStatement count, TypedStatement keys) {}

  /** One list of keys while it is written. */
  private static final class Draft {
    private final Reach reach;
    private final TypedStatement.Builder sql = TypedStatement.builder();
    private final OntologySelectText select;

    /** The alias of the table that holds the property. */
    private final String holder;

    Draft(final Reach reach) {
      this.reach = reach;
      this.select = new OntologySelectText(sql, reach.family().dialect());
      this.holder = reach.joinsHolder() ? HOLDER : IDENTITY;
    }

    List<List<String>> key() {
      return reach.identity().table().keyPaths();
    }
  }

  static Statements write(final OntologyCheckProbe probe) {
    final TypedStatement keys = keys(probe);
    final TypedStatement.Builder count = TypedStatement.builder();
    final OntologySelectText select =
        new OntologySelectText(count, probe.reach().family().dialect());
    select.selectAll().sql(COUNT);
    select.fromStatement(keys, VIOLATIONS);
    return new Statements(count.build(), keys);
  }

  private static TypedStatement keys(final OntologyCheckProbe probe) {
    final Draft draft = new Draft(probe.reach());
    switch (probe) {
      case FewerValues fewer -> fewerValues(draft, fewer);
      case MoreValues more -> moreValues(draft, more);
      case OutsideList outside -> outsideList(draft, outside);
      case OutsideRange outside -> outsideRange(draft, outside);
      case Unmatched unmatched -> unmatched(draft, unmatched);
      case NoRecord none -> noRecord(draft, none);
    }
    return draft.sql.build();
  }

  /**
   * Every record is kept, with or without a row that holds a value, and a record has one row for
   * each different value. A value is a row whose value columns are all non-null.
   */
  private static void fewerValues(final Draft draft, final FewerValues probe) {
    final OntologySelectText values = distinctValues(draft, probe.columns(), LEFT_JOIN);
    records(values, draft);
    final TypedStatement.Builder having = grouped(draft).sql("SUM(CASE WHEN ");
    for (int index = 0; index < probe.columns().size(); index++) {
      having.sql((index == 0 ? "" : AND) + VALUES + ".v" + index + IS_NOT_NULL);
    }
    having.sql(" THEN 1 ELSE 0 END) < " + probe.count());
  }

  /** Only the records with a value are kept, with one row for each different value. */
  private static void moreValues(final Draft draft, final MoreValues probe) {
    final OntologySelectText values = distinctValues(draft, probe.columns(), INNER_JOIN);
    records(values, draft);
    probe.columns().forEach(column -> values.where().column(draft.holder, column).sql(IS_NOT_NULL));
    grouped(draft).sql("COUNT(*) > " + probe.count());
  }

  /**
   * Opens the list of keys over a derived table of the different values of each record, and
   * returns the writer of that table after its {@code FROM}.
   */
  private static OntologySelectText distinctValues(
      final Draft draft, final List<List<String>> columns, final String join) {
    keyList(draft.select.selectAll(), draft, false);
    final OntologySelectText values = draft.select.fromDistinct(draft.reach.family().dialect());
    keyList(draft.sql, draft, true);
    for (int index = 0; index < columns.size(); index++) {
      draft.sql.sql(", ").column(draft.holder, columns.get(index)).sql(" AS v" + index);
    }
    from(values, draft, join);
    return values;
  }

  /** Closes the derived table of values and groups its rows by record, ready for the test. */
  private static TypedStatement.Builder grouped(final Draft draft) {
    draft.select.closeDerived(VALUES);
    keyList(draft.select.clause("GROUP BY"), draft, false);
    return draft.select.clause("HAVING");
  }

  /**
   * The key columns: read from the identity table and named {@code k0}, {@code k1} and so on, or
   * read back under those names from the derived table of values.
   */
  private static void keyList(
      final TypedStatement.Builder sql, final Draft draft, final boolean fromIdentity) {
    final List<List<String>> key = draft.key();
    for (int part = 0; part < key.size(); part++) {
      sql.sql(part == 0 ? "" : ", ");
      if (fromIdentity) {
        sql.column(IDENTITY, key.get(part)).sql(" AS k" + part);
      } else {
        sql.sql(VALUES + ".k" + part);
      }
    }
  }

  private static void outsideList(final Draft draft, final OutsideList probe) {
    final TypedStatement.Builder value = valueOfRecords(draft, probe.column());
    if (probe.allowed().isEmpty()) {
      value.sql(IS_NOT_NULL);
    } else {
      value.sql(" NOT IN ").values(probe.allowed());
    }
  }

  private static void outsideRange(final Draft draft, final OutsideRange probe) {
    final boolean both = probe.min().isPresent() && probe.max().isPresent();
    final TypedStatement.Builder where = recordsWithHolder(draft).where().sql(both ? "(" : "");
    probe.min().ifPresent(min -> where.column(draft.holder, probe.column()).sql(" < ").value(min));
    where.sql(both ? " OR " : "");
    probe.max().ifPresent(max -> where.column(draft.holder, probe.column()).sql(" > ").value(max));
    where.sql(both ? ")" : "");
  }

  /**
   * A null matches nothing and fails nothing, so it is no violation. The value is matched as text
   * under the {@code C} collation: a {@code citext} column would fold case, an enumerated type has
   * no match operator, and a nondeterministic collation refuses a regular expression.
   */
  private static void unmatched(final Draft draft, final Unmatched probe) {
    recordsWithHolder(draft)
        .where()
        .sql("NOT (CAST(")
        .column(draft.holder, probe.column())
        .sql(" AS text) COLLATE ")
        .name(CODE_POINT_COLLATION)
        .sql(" ~ ")
        .value(probe.pattern())
        .sql(")");
  }

  /** The keys of the records, ready for a test of one column of the table that holds it. */
  private static TypedStatement.Builder valueOfRecords(
      final Draft draft, final List<String> column) {
    return recordsWithHolder(draft).where().column(draft.holder, column);
  }

  /** The different keys of the records, each joined to the rows that hold the property. */
  private static OntologySelectText recordsWithHolder(final Draft draft) {
    keyList(draft.select.selectAll().sql(DISTINCT), draft, true);
    from(draft.select, draft, INNER_JOIN);
    records(draft.select, draft);
    return draft.select;
  }

  /**
   * A value that no record of the target class has: the join onto the identity table of that
   * class finds no row that its row filter keeps and whose key holds no null.
   */
  private static void noRecord(final Draft draft, final NoRecord probe) {
    final String target = alias(draft.reach.joinsHolder() ? 2 : 1);
    keyList(draft.select.selectAll().sql(DISTINCT), draft, true);
    from(draft.select, draft, INNER_JOIN);
    targetRecords(draft, probe, target);
    records(draft.select, draft);
    probe
        .on()
        .forEach(
            pair -> draft.select.where().column(draft.holder, pair.previous()).sql(IS_NOT_NULL));
    draft.select.where().column(target, probe.on().getFirst().joined()).sql(" IS NULL");
  }

  private static void targetRecords(final Draft draft, final NoRecord probe, final String alias) {
    final ReadTable target = probe.target();
    final TypedStatement.Builder on =
        draft.select.join(LEFT_JOIN, target.table().fullyQualifiedName(), alias);
    equalColumns(on, probe.on(), draft.holder, alias);
    if (target.filter() != null) {
      target.filter().appendTo(on.sql(AND), alias);
    }
    final List<List<String>> joined = probe.on().stream().map(JoinPair::joined).toList();
    // A key column that the join compares is non-null in every row the join finds.
    target.table().keyPaths().stream()
        .filter(part -> !joined.contains(part))
        .forEach(part -> on.sql(AND).column(alias, part).sql(IS_NOT_NULL));
  }

  /** The identity table, then the table that holds the property when that is another table. */
  private static void from(final OntologySelectText select, final Draft draft, final String join) {
    final Reach reach = draft.reach;
    select.from(reach.identity().table().fullyQualifiedName(), IDENTITY);
    if (reach.joinsHolder()) {
      final ReadTable holder = reach.holder();
      final TypedStatement.Builder on =
          select.join(join, holder.table().fullyQualifiedName(), HOLDER);
      equalColumns(on, reach.keyPairs(), IDENTITY, HOLDER);
      if (holder.filter() != null) {
        holder.filter().appendTo(on.sql(AND), HOLDER);
      }
    }
  }

  /** Only the rows of the identity table that are records. */
  private static void records(final OntologySelectText select, final Draft draft) {
    final ReadTable identity = draft.reach.identity();
    draft.key().forEach(part -> select.where().column(IDENTITY, part).sql(IS_NOT_NULL));
    if (identity.filter() != null) {
      identity.filter().appendTo(select.where(), IDENTITY);
    }
  }
}
