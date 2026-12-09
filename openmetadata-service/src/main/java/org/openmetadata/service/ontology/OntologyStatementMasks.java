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

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.data.OntologyStatementMask;
import org.openmetadata.schema.api.data.OntologyStatementMaskedColumns;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;

/**
 * The columns a statement must not return, as a request names them. A masked column is still
 * written in the joins, filters and order of the statement. Only the select list reads the mask.
 * The contract is recorded in ADR:2026-12-08-statement-masks-withhold-columns-from-the-select-list.
 */
final class OntologyStatementMasks {
  static final OntologyStatementMasks NONE = new OntologyStatementMasks(Set.of(), Map.of());

  private final Set<UUID> tables;
  private final Map<UUID, Set<String>> columns;

  private OntologyStatementMasks(final Set<UUID> tables, final Map<UUID, Set<String>> columns) {
    this.tables = tables;
    this.columns = columns;
  }

  static OntologyStatementMasks of(final OntologyStatementMask mask) {
    return mask == null ? NONE : fromRequest(mask);
  }

  private static OntologyStatementMasks fromRequest(final OntologyStatementMask mask) {
    final Map<UUID, Set<String>> byTable = new HashMap<>();
    for (final OntologyStatementMaskedColumns named : listOrEmpty(mask.getColumns())) {
      byTable.computeIfAbsent(named.getTable(), table -> new HashSet<>()).addAll(named.getNames());
    }
    return new OntologyStatementMasks(Set.copyOf(listOrEmpty(mask.getTables())), byTable);
  }

  /** Whether the mask withholds the column at {@code path} of {@code table}. */
  boolean hides(final MappedTable table, final List<String> path) {
    return hides(table.table().getId(), path);
  }

  /**
   * A name hides the column it names, every column inside it, and every column that holds it, so a
   * value cannot be read through its parent or through one of its children.
   */
  boolean hides(final UUID table, final List<String> path) {
    final String column = String.join(".", path);
    return tables.contains(table)
        || columns.getOrDefault(table, Set.of()).stream()
            .anyMatch(
                name ->
                    name.equals(column)
                        || column.startsWith(name + ".")
                        || name.startsWith(column + "."));
  }
}
