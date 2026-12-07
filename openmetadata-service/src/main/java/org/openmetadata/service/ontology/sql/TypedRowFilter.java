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

package org.openmetadata.service.ontology.sql;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Objects;
import org.openmetadata.schema.type.OntologyRowFilterOperator;

/**
 * A table binding's row filter with each value parsed as the data type of the column it compares.
 * Only {@link TypedValues#rowFilter} makes one, so a null test holds no value, a comparison holds
 * one, and {@code in} holds 1 to 100.
 */
public final class TypedRowFilter {
  private final List<String> column;
  private final OntologyRowFilterOperator operator;
  private final List<TypedValue> values;

  TypedRowFilter(
      final List<String> column,
      final OntologyRowFilterOperator operator,
      final List<TypedValue> values) {
    this.column = List.copyOf(column);
    this.operator = operator;
    this.values = List.copyOf(values);
  }

  /** The path of the compared column. */
  @JsonProperty("column")
  public List<String> column() {
    return column;
  }

  @JsonProperty("operator")
  public OntologyRowFilterOperator operator() {
    return operator;
  }

  @JsonProperty("values")
  public List<TypedValue> values() {
    return values;
  }

  /** Writes the filter as a predicate, with the column under {@code alias} when one is given. */
  public TypedStatement.Builder appendTo(
      final TypedStatement.Builder statement, final String alias) {
    final TypedStatement.Builder sql = statement.column(alias, column);
    return switch (operator) {
      case IS_NULL -> sql.sql(" IS NULL");
      case IS_NOT_NULL -> sql.sql(" IS NOT NULL");
      case IN -> sql.sql(" IN ").values(values);
      case EQUALS -> sql.sql(" = ").value(values.getFirst());
      case NOT_EQUALS -> sql.sql(" <> ").value(values.getFirst());
      case LESS_THAN -> sql.sql(" < ").value(values.getFirst());
      case LESS_THAN_OR_EQUALS -> sql.sql(" <= ").value(values.getFirst());
      case GREATER_THAN -> sql.sql(" > ").value(values.getFirst());
      case GREATER_THAN_OR_EQUALS -> sql.sql(" >= ").value(values.getFirst());
    };
  }

  @Override
  public boolean equals(final Object other) {
    return other instanceof TypedRowFilter filter
        && column.equals(filter.column)
        && operator == filter.operator
        && values.equals(filter.values);
  }

  @Override
  public int hashCode() {
    return Objects.hash(column, operator, values);
  }
}
