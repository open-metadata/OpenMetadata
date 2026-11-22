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
  private static final String LINE_BREAK = "\n";
  private final TypedStatement.Builder sql;
  private final boolean limitsWithTop;
  private boolean hasPredicate;

  OntologySelectText(final TypedStatement.Builder sql, final OntologyConceptQueryDialect dialect) {
    this.sql = sql;
    this.limitsWithTop = dialect == OntologyConceptQueryDialect.TSQL;
  }

  /** {@code SELECT}, ready for its list. */
  TypedStatement.Builder select(final int limit) {
    return sql.sql(limitsWithTop ? "SELECT TOP " + limit + " " : "SELECT ");
  }

  /** {@code FROM schema.table}, under {@code alias} when one is given. */
  OntologySelectText from(final String tableFqn, final String alias) {
    tableName(sql.sql(LINE_BREAK + "FROM "), tableFqn);
    sql.sql(alias == null ? "" : " " + alias);
    return this;
  }

  /** One join line up to {@code ON}, ready for its condition. */
  TypedStatement.Builder join(final String keyword, final String tableFqn, final String alias) {
    tableName(sql.sql(LINE_BREAK + keyword + " "), tableFqn);
    return sql.sql(" " + alias + " ON ");
  }

  /** The start of the next predicate: {@code WHERE} for the first and {@code AND} after it. */
  TypedStatement.Builder where() {
    sql.sql(LINE_BREAK + (hasPredicate ? "  AND " : "WHERE "));
    hasPredicate = true;
    return sql;
  }

  /** The row limit, for a dialect that writes it at the end. */
  void limit(final int limit) {
    sql.sql(limitsWithTop ? "" : LINE_BREAK + "LIMIT " + limit);
  }

  private static void tableName(final TypedStatement.Builder sql, final String tableFqn) {
    final String[] parts = FullyQualifiedName.split(tableFqn);
    sql.name(FullyQualifiedName.unquoteName(parts[parts.length - 2]))
        .sql(".")
        .name(FullyQualifiedName.unquoteName(parts[parts.length - 1]));
  }
}
