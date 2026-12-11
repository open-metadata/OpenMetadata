/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.csv;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Reorders recursive hierarchy CSV records (those carrying {@code entityType} and {@code
 * fullyQualifiedName}) so parents precede children and every table's column rows are contiguous
 * immediately after their table row.
 *
 * <p>Spreadsheet users frequently sort exports alphabetically by {@code name*}, scattering one
 * table's columns across hundreds of batches and placing columns before their own table row.
 * Grouping by table collapses per-table writes to at most one per table regardless of input sort
 * order, while callers restore original file order when writing import results.
 */
final class CsvRecordOrderer {
  static final String COLUMN_ROW_TYPE = "column";
  private static final int ABSENT = -1;

  private final int entityTypeIndex;
  private final int fullyQualifiedNameIndex;

  CsvRecordOrderer(final List<CsvHeader> headers) {
    this.entityTypeIndex = indexOf(headers, EntityCsv.FIELD_ENTITY_TYPE);
    this.fullyQualifiedNameIndex = indexOf(headers, EntityCsv.FIELD_FULLY_QUALIFIED_NAME);
  }

  boolean supportsHierarchyOrdering() {
    return entityTypeIndex != ABSENT && fullyQualifiedNameIndex != ABSENT;
  }

  /**
   * Returns a new list with the header at index 0 and data rows ordered as {@code database} ->
   * {@code databaseSchema} -> ({@code table} + all of its {@code column} rows) -> {@code
   * storedProcedure} -> any other rows, preserving relative order within each group. Non-hierarchy
   * layouts are returned unchanged.
   */
  List<CSVRecord> order(final List<CSVRecord> records) {
    final List<CSVRecord> ordered;
    if (!supportsHierarchyOrdering() || records == null || records.size() <= 2) {
      ordered = records;
    } else {
      ordered = reorderHierarchyRecords(records);
    }
    return ordered;
  }

  private List<CSVRecord> reorderHierarchyRecords(final List<CSVRecord> records) {
    final List<CSVRecord> databases = new ArrayList<>();
    final List<CSVRecord> schemas = new ArrayList<>();
    final Map<String, TableGroup> tableGroups = new LinkedHashMap<>();
    final List<CSVRecord> storedProcedures = new ArrayList<>();
    final List<CSVRecord> others = new ArrayList<>();

    for (int index = 1; index < records.size(); index++) {
      final CSVRecord record = records.get(index);
      classifyRecord(record, databases, schemas, tableGroups, storedProcedures, others);
    }

    final List<CSVRecord> ordered = new ArrayList<>(records.size());
    ordered.add(records.getFirst());
    ordered.addAll(databases);
    ordered.addAll(schemas);
    for (TableGroup group : tableGroups.values()) {
      ordered.addAll(group.tableRows);
      ordered.addAll(group.columnRows);
    }
    ordered.addAll(storedProcedures);
    ordered.addAll(others);
    return ordered;
  }

  private void classifyRecord(
      final CSVRecord record,
      final List<CSVRecord> databases,
      final List<CSVRecord> schemas,
      final Map<String, TableGroup> tableGroups,
      final List<CSVRecord> storedProcedures,
      final List<CSVRecord> others) {
    final String entityType = valueAt(record, entityTypeIndex);
    final String tableFqn = tableOf(record);
    if (Entity.DATABASE.equals(entityType)) {
      databases.add(record);
    } else if (Entity.DATABASE_SCHEMA.equals(entityType)) {
      schemas.add(record);
    } else if (tableFqn != null) {
      final TableGroup group = tableGroups.computeIfAbsent(tableFqn, ignored -> new TableGroup());
      (Entity.TABLE.equals(entityType) ? group.tableRows : group.columnRows).add(record);
    } else if (Entity.STORED_PROCEDURE.equals(entityType)) {
      storedProcedures.add(record);
    } else {
      others.add(record);
    }
  }

  /**
   * The table a table or column row belongs to, or null for any other row. The one definition of
   * the table grouping that ordering and batch boundaries share.
   */
  String tableOf(final CSVRecord record) {
    final String entityType = valueAt(record, entityTypeIndex);
    final String fqn = valueAt(record, fullyQualifiedNameIndex);
    String table = null;
    if (!nullOrEmpty(fqn) && Entity.TABLE.equals(entityType)) {
      table = fqn;
    } else if (COLUMN_ROW_TYPE.equals(entityType)) {
      table = tableFqnOfColumn(fqn);
    }
    return table;
  }

  static String tableFqnOfColumn(final String columnFqn) {
    String tableFqn = null;
    if (!nullOrEmpty(columnFqn)) {
      try {
        tableFqn = FullyQualifiedName.getTableFQN(columnFqn);
      } catch (IllegalArgumentException ignored) {
        // Malformed column FQNs stay in the ungrouped bucket so row validation reports the error.
      }
    }
    return tableFqn;
  }

  private static String valueAt(final CSVRecord record, final int index) {
    return index == ABSENT || index >= record.size() ? null : record.get(index);
  }

  private static int indexOf(final List<CsvHeader> headers, final String name) {
    int found = ABSENT;
    for (int i = 0; i < headers.size() && found == ABSENT; i++) {
      if (name.equals(headers.get(i).getName())) {
        found = i;
      }
    }
    return found;
  }

  private static final class TableGroup {
    private final List<CSVRecord> tableRows = new ArrayList<>(1);
    private final List<CSVRecord> columnRows = new ArrayList<>();
  }
}
