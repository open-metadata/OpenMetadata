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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;

/**
 * What the keys that the catalog declares on a table say about the records a binding makes of its
 * rows. A declaration is taken at its word: whether the engine checks the key is not asked
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). A primary key is declared by a
 * table constraint, or by the column constraint on the one column that carries it.
 */
final class OntologyDeclaredKeys {
  private OntologyDeclaredKeys() {}

  /**
   * True when every row of the table is one record of the class and every record is one row: the
   * table is the identity table, its binding has no row filter, and the columns of its declared
   * primary key are exactly its subject key. A test that reads the rows of such a table reads the
   * records.
   */
  static boolean isSimple(final MappedTable table) {
    final List<List<String>> key = table.keyPaths();
    return table.row().role() == OntologyBindingRole.IDENTITY
        && table.row().rowFilter() == null
        && !key.isEmpty()
        && key.stream().allMatch(path -> path.size() == 1)
        && primaryKeys(table.table()).contains(topLevel(key));
  }

  /**
   * True when the table holds at most one row for each value of its subject key, because a
   * declared primary or unique key lies inside the subject key columns.
   */
  static boolean oneRowPerKey(final MappedTable table) {
    final Set<String> key = topLevel(table.keyPaths());
    final List<Set<String>> declared = new ArrayList<>(primaryKeys(table.table()));
    declared.addAll(uniqueKeys(table.table()));
    return declared.stream().anyMatch(columns -> !columns.isEmpty() && key.containsAll(columns));
  }

  /** The names of the key's columns that sit at the top of the table, which constraints name. */
  private static Set<String> topLevel(final List<List<String>> key) {
    return key.stream()
        .filter(path -> path.size() == 1)
        .map(List::getFirst)
        .collect(Collectors.toSet());
  }

  private static List<Set<String>> primaryKeys(final Table table) {
    final List<Set<String>> keys = new ArrayList<>(tableKeys(table, ConstraintType.PRIMARY_KEY));
    final Set<String> flagged = flagged(table, ColumnConstraint.PRIMARY_KEY);
    // Several columns that each carry the constraint are a key of unknown shape, so only one
    // counts.
    if (flagged.size() == 1) {
      keys.add(flagged);
    }
    return keys;
  }

  private static List<Set<String>> uniqueKeys(final Table table) {
    final List<Set<String>> keys = new ArrayList<>(tableKeys(table, ConstraintType.UNIQUE));
    flagged(table, ColumnConstraint.UNIQUE).forEach(column -> keys.add(Set.of(column)));
    return keys;
  }

  private static List<Set<String>> tableKeys(final Table table, final ConstraintType type) {
    return listOrEmpty(table.getTableConstraints()).stream()
        .filter(constraint -> constraint.getConstraintType() == type)
        .map(TableConstraint::getColumns)
        .map(columns -> Set.copyOf(listOrEmpty(columns)))
        .toList();
  }

  private static Set<String> flagged(final Table table, final ColumnConstraint constraint) {
    return listOrEmpty(table.getColumns()).stream()
        .filter(column -> column.getConstraint() == constraint)
        .map(Column::getName)
        .collect(Collectors.toSet());
  }
}
