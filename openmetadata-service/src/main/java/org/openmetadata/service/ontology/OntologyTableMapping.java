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

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.service.ontology.sql.TypedRowFilter;

/**
 * The table mapping of one version of an ontology, as one caller may see it: every class of the
 * version that binds an existing table, with the tables, keys, row filters, data columns and
 * relation joins of its bindings.
 *
 * <p>Parts the caller may not view are left out and counted. A caller that needs the whole mapping
 * checks the three counts, and a mapping with any count above zero is not the whole mapping. No
 * field names, identifies or points at a part that is hidden from the caller.
 *
 * @param version the version that was read
 * @param classes the classes the caller may view, by IRI
 * @param hiddenTables the number of distinct existing tables that the classes of the version bind,
 *     or that a relation column of a listed binding joins, and that the caller may not view
 * @param hiddenClasses the number of classes of the version that bind an existing table and that
 *     the caller may not view
 * @param hiddenProperties the number of properties of the version that a column of a listed
 *     binding binds and that the caller may not view
 */
public record OntologyTableMapping(
    OntologyStatementVersionRead version,
    List<ClassMapping> classes,
    int hiddenTables,
    int hiddenClasses,
    int hiddenProperties) {

  /**
   * One class and the tables it binds that the caller may view.
   *
   * @param iri the IRI of the class in the version
   * @param id the id of the class
   * @param tables identity table first, then contributing tables by name, then tables with no role
   *     by name. Empty when the caller may view none of the tables the class binds.
   */
  public record ClassMapping(URI iri, UUID id, List<TableBinding> tables) {}

  /**
   * One table of a class, with how the class reads it.
   *
   * @param table the table
   * @param role the role of the binding, or null for a binding with no role
   * @param subjectKey the column paths that identify one record, in key order. Empty when the
   *     binding names none.
   * @param rowFilter the row filter of the binding, or null when it has none
   * @param dataColumns the columns bound to data properties, in binding order
   * @param relationColumns the columns bound to relations, in binding order
   * @param absentFromVersion the paths of the columns whose property the version does not declare,
   *     in binding order
   * @param missingColumns the paths of the binding's columns that the table no longer has, in
   *     binding order
   */
  public record TableBinding(
      TableRef table,
      OntologyBindingRole role,
      List<List<String>> subjectKey,
      RowFilterState rowFilter,
      List<DataColumn> dataColumns,
      List<RelationColumn> relationColumns,
      List<List<String>> absentFromVersion,
      List<List<String>> missingColumns) {}

  /**
   * A table the caller may view.
   *
   * @param id the id of the table
   * @param fullyQualifiedName the fully qualified name of the table
   * @param serviceType the value of the service type of the table, or null when it has none
   * @param columns the columns of the table as the catalog holds them
   */
  public record TableRef(
      UUID id, String fullyQualifiedName, String serviceType, List<Column> columns) {}

  /** What a stored row filter is now: a filter that applies, or the reason it does not. */
  public sealed interface RowFilterState {}

  /**
   * A row filter whose column exists and whose values parse as the data type of that column.
   *
   * @param filter the parsed filter
   */
  public record Applies(TypedRowFilter filter) implements RowFilterState {}

  /**
   * A row filter that no longer applies.
   *
   * @param reason one sentence in the style of a 409 that says why. It holds no value of the
   *     filter.
   */
  public record Broken(String reason) implements RowFilterState {}

  /**
   * A column that holds the values of a data property.
   *
   * @param propertyIri the IRI of the property
   * @param columnPath the path of the column
   */
  public record DataColumn(URI propertyIri, List<String> columnPath) {}

  /**
   * A column bound to a relation.
   *
   * @param relationIri the IRI of the relation
   * @param columnPath the path of the column
   * @param join where the column leads, or null when the binding stores no join. Columns bound
   *     before joins existed store none.
   */
  public record RelationColumn(URI relationIri, List<String> columnPath, Join join) {}

  /**
   * The join of a relation column onto the table that holds the related records. A join onto a
   * table the caller may not view, or onto a table that no longer exists, is not listed.
   *
   * @param status whether a person confirmed the join
   * @param targetTableId the id of the target table, which the caller may view
   * @param on the pairs of the join, in stored order
   * @param objectClasses the IRIs of the classes the caller may view whose identity table is the
   *     target table, by IRI. When the relation declares a range, only the classes that are in the
   *     range or are subclasses of a class in it, in that version. Empty when no class qualifies.
   */
  public record Join(
      OntologyJoinStatus status,
      UUID targetTableId,
      List<ColumnPair> on,
      List<URI> objectClasses) {}

  /**
   * One equality of a join.
   *
   * @param child the path of a column of the table that holds the relation column
   * @param parent the path of a column of the target table
   */
  public record ColumnPair(List<String> child, List<String> parent) {}
}
