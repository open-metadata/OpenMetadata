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

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.sql.TypedRowFilter;

/**
 * The tables of a class as a statement about its records reads them
 * (ADR:2026-11-22-record-statements-start-from-the-identity-table). Nothing here reads a database
 * or a policy. Callers pass the tables the reader may view and the properties that the chosen
 * ontology version declares.
 */
final class OntologyRecordMapping {
  private OntologyRecordMapping() {}

  /** A 409: the mapping or the catalog is in a state that gives no statement. */
  static ClientErrorException conflict(final String message, final Object... args) {
    return new ClientErrorException(String.format(message, args), Response.Status.CONFLICT);
  }

  /** One table that a class binds, with the binding row that says how its rows become records. */
  record MappedTable(Table table, BindingRow row) {
    String fullyQualifiedName() {
      return table.getFullyQualifiedName();
    }

    String serviceType() {
      return table.getServiceType() == null ? null : table.getServiceType().value();
    }

    /** The service and the database that hold the table, as unquoted names. */
    List<String> database() {
      return OntologyConceptSqlGenerator.fqnParts(fullyQualifiedName(), 2);
    }

    List<List<String>> keyPaths() {
      return listOrEmpty(row.subjectKey());
    }

    /** The subject key columns in key order. */
    List<Column> key() {
      return keyPaths().stream().map(this::require).toList();
    }

    /** The column at {@code path}, or a 409 when it left the table after the binding was saved. */
    Column require(final List<String> path) {
      final Column column = OntologyBindingRules.resolveColumn(table, path);
      if (column == null) {
        throw conflict(
            "Column %s of %s no longer exists", String.join(".", path), fullyQualifiedName());
      }
      return column;
    }

    boolean holds(final List<String> path) {
      return OntologyBindingRules.resolveColumn(table, path) != null;
    }

    /** The stored row filter with its values parsed again, or null when the binding has none. */
    TypedRowFilter filter() {
      return OntologyTableBindingChecks.storedRowFilter(table, row.rowFilter());
    }
  }

  /** A column of the table before that equals a column of the joined table. */
  record JoinPair(List<String> previous, List<String> joined) {}

  /** A column that holds the values of one data property. */
  record PropertyColumn(OntologyProperty property, List<String> path) {
    boolean isDisplayName() {
      return Boolean.TRUE.equals(property.getIsDisplayName());
    }
  }

  /**
   * A class as one ontology version declares it, with its identity table.
   *
   * @param properties the properties of that version that the reader may view, by id
   */
  record MappedClass(
      UUID id, URI iri, MappedTable identity, Map<UUID, OntologyProperty> properties) {
    /**
     * The columns of {@code table} that hold a data property, in binding order. A column that left
     * the table is left out, and so is one whose property the version lacks or the reader may not
     * view.
     */
    List<PropertyColumn> dataColumns(final MappedTable table) {
      return listOrEmpty(table.row().columns()).stream()
          .filter(binding -> isData(properties.get(binding.getPropertyId())))
          .filter(binding -> table.holds(binding.getColumnPath()))
          .map(
              binding ->
                  new PropertyColumn(
                      properties.get(binding.getPropertyId()), binding.getColumnPath()))
          .toList();
    }

    /** The display name column of the identity table, when the class binds one there. */
    Optional<PropertyColumn> displayName() {
      return dataColumns(identity).stream().filter(PropertyColumn::isDisplayName).findFirst();
    }

    /**
     * A contributing table pairs its subject key with the key of the identity table by position.
     */
    List<JoinPair> keyPairs(final MappedTable contributing) {
      final List<List<String>> key = identity.keyPaths();
      final List<List<String>> paired = contributing.keyPaths();
      if (key.size() != paired.size()) {
        throw conflict(
            "The subject key of %s has %d columns and the key of class %s has %d",
            contributing.fullyQualifiedName(), paired.size(), iri, key.size());
      }
      // Both keys must still resolve to columns before they are paired.
      identity.key();
      contributing.key();
      return IntStream.range(0, key.size())
          .mapToObj(part -> new JoinPair(key.get(part), paired.get(part)))
          .toList();
    }

    private static boolean isData(final OntologyProperty property) {
      return property != null && property.getKind() == OntologyPropertyKind.DATA;
    }
  }
}
