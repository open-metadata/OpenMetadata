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

import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.service.ontology.sql.TypedStatement;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Writes the clauses of one SELECT in order. Every statement the generator returns is written
 * through it, so the row limit, a table name and the start of each predicate have one spelling.
 * T-SQL writes the row limit as {@code TOP} after {@code SELECT}. Every other dialect writes it as
 * {@code LIMIT} at the end.
 */
final class OntologySelectText {
  private static final String NESTED_INDENT = "  ";
  private final TypedStatement.Builder sql;
  private final boolean limitsWithTop;
  private final String lineBreak;
  private boolean hasPredicate;

  OntologySelectText(final TypedStatement.Builder sql, final OntologyConceptQueryDialect dialect) {
    this(sql, dialect, "\n");
  }

  private OntologySelectText(
      final TypedStatement.Builder sql,
      final OntologyConceptQueryDialect dialect,
      final String lineBreak) {
    this.sql = sql;
    this.limitsWithTop = dialect == OntologyConceptQueryDialect.TSQL;
    this.lineBreak = lineBreak;
  }

  /** {@code SELECT}, ready for its list. */
  TypedStatement.Builder select(final int limit) {
    return sql.sql(limitsWithTop ? "SELECT TOP " + limit + " " : "SELECT ");
  }

  /** {@code SELECT} with no row limit, ready for its list. */
  TypedStatement.Builder selectAll() {
    return sql.sql("SELECT ");
  }

  /**
   * Opens a derived table after {@code FROM} and returns the writer of the SELECT inside it, whose
   * lines are indented. That SELECT is {@code DISTINCT} and carries no row limit.
   */
  OntologySelectText fromDistinct(final OntologyConceptQueryDialect dialect) {
    sql.sql(lineBreak + "FROM (" + lineBreak + NESTED_INDENT + "SELECT DISTINCT ");
    return new OntologySelectText(sql, dialect, lineBreak + NESTED_INDENT);
  }

  /** A derived table after {@code FROM} that holds {@code inner}, indented, under {@code alias}. */
  void fromStatement(final TypedStatement inner, final String alias) {
    sql.sql(lineBreak + "FROM (" + lineBreak + NESTED_INDENT);
    sql.nested(inner, lineBreak + NESTED_INDENT);
    closeDerived(alias);
  }

  /** Closes the derived table that {@link #fromDistinct} opened and names it. */
  void closeDerived(final String alias) {
    sql.sql(lineBreak + ") " + alias);
  }

  /** {@code FROM schema.table}, under {@code alias} when one is given. */
  OntologySelectText from(final String tableFqn, final String alias) {
    tableName(sql.sql(lineBreak + "FROM "), tableFqn);
    sql.sql(alias == null ? "" : " " + alias);
    return this;
  }

  /** One join line up to {@code ON}, ready for its condition. */
  TypedStatement.Builder join(final String keyword, final String tableFqn, final String alias) {
    tableName(sql.sql(lineBreak + keyword + " "), tableFqn);
    return sql.sql(" " + alias + " ON ");
  }

  /** The start of the next predicate: {@code WHERE} for the first and {@code AND} after it. */
  TypedStatement.Builder where() {
    sql.sql(lineBreak + (hasPredicate ? "  AND " : "WHERE "));
    hasPredicate = true;
    return sql;
  }

  /** A clause on a line of its own, such as {@code GROUP BY}, ready for what follows it. */
  TypedStatement.Builder clause(final String keyword) {
    return sql.sql(lineBreak + keyword + " ");
  }

  /** The row limit, for a dialect that writes it at the end. */
  void limit(final int limit) {
    sql.sql(limitsWithTop ? "" : lineBreak + "LIMIT " + limit);
  }

  private static void tableName(final TypedStatement.Builder sql, final String tableFqn) {
    final String[] parts = FullyQualifiedName.split(tableFqn);
    sql.name(FullyQualifiedName.unquoteName(parts[parts.length - 2]))
        .sql(".")
        .name(FullyQualifiedName.unquoteName(parts[parts.length - 1]));
  }
}
