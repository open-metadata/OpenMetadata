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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.openmetadata.schema.api.data.OntologyStatementColumn;
import org.openmetadata.schema.api.data.OntologyStatementColumnKind;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedClass;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyRecordMapping.PropertyColumn;
import org.openmetadata.service.ontology.sql.TypedStatement;

/**
 * The select list of a statement about records, with what each of its columns holds. A column is
 * listed once for each thing it holds, so a key column that is also bound to a property appears as
 * a key part and again as that property. A class has one display name column at most: the first
 * column of its identity table that a display name property is bound to.
 */
final class OntologyStatementProjection {
  private record Item(String alias, List<String> path, boolean written) {}

  private final OntologyStatementMasks mask;
  private final List<Item> items = new ArrayList<>();
  private final List<OntologyStatementColumn> columns = new ArrayList<>();

  OntologyStatementProjection() {
    this(OntologyStatementMasks.NONE);
  }

  OntologyStatementProjection(final OntologyStatementMasks mask) {
    this.mask = mask;
  }

  /**
   * The key columns of the class, in key order. A key column holds its real value whether or not
   * the mask withholds it, and the plan says which it was.
   */
  OntologyStatementProjection key(final MappedClass type, final String alias) {
    final List<List<String>> key = type.identity().keyPaths();
    for (int part = 0; part < key.size(); part++) {
      add(
          type.identity(),
          alias,
          key.get(part),
          plan(OntologyStatementColumnKind.KEY, type).withKeyPart(part).withKey(true));
    }
    return this;
  }

  /**
   * The data property columns of {@code table}: the display name of the class first, then the
   * others in binding order.
   */
  OntologyStatementProjection values(
      final MappedClass type, final MappedTable table, final String alias) {
    final Optional<PropertyColumn> name =
        type.displayName().filter(column -> table.equals(type.identity()));
    name.ifPresent(column -> displayName(type, alias));
    type.dataColumns(table).stream()
        .filter(column -> name.filter(column::equals).isEmpty())
        .forEach(
            column ->
                add(
                    table,
                    alias,
                    column.path(),
                    plan(OntologyStatementColumnKind.PROPERTY, type)
                        .withPropertyIri(column.property().getIri())));
    return this;
  }

  /** The display name column of the identity table, when the class binds one there. */
  OntologyStatementProjection displayName(final MappedClass type, final String alias) {
    type.displayName()
        .ifPresent(
            column ->
                add(
                    type.identity(),
                    alias,
                    column.path(),
                    plan(OntologyStatementColumnKind.DISPLAY_NAME, type)
                        .withPropertyIri(column.property().getIri())));
    return this;
  }

  /** A column that counts records of {@code counted}. The caller writes it after the list. */
  OntologyStatementProjection count(final MappedClass counted) {
    columns.add(plan(OntologyStatementColumnKind.COUNT, counted).withIndex(columns.size()));
    return this;
  }

  /** The listed columns, separated by commas. */
  TypedStatement.Builder writeTo(final TypedStatement.Builder sql) {
    for (int index = 0; index < items.size(); index++) {
      final Item item = items.get(index);
      sql.sql(index == 0 ? "" : ", ");
      if (item.written()) {
        sql.column(item.alias(), item.path());
      } else {
        sql.sql("NULL AS ").name(item.path().getLast());
      }
    }
    return sql;
  }

  List<OntologyStatementColumn> columns() {
    return List.copyOf(columns);
  }

  /** A masked column that is not part of a key is written as {@code NULL}. */
  private void add(
      final MappedTable table,
      final String alias,
      final List<String> path,
      final OntologyStatementColumn column) {
    final boolean masked = mask.hides(table, path);
    items.add(new Item(alias, path, !masked || Boolean.TRUE.equals(column.getKey())));
    columns.add(column.withMasked(masked).withIndex(columns.size()));
  }

  private static OntologyStatementColumn plan(
      final OntologyStatementColumnKind kind, final MappedClass type) {
    return new OntologyStatementColumn().withKind(kind).withClassIri(type.iri());
  }
}
