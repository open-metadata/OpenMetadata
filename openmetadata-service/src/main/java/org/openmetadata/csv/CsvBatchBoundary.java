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

import java.util.List;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Where a CSV import may end a batch. A batch writes the column rows it read as one PATCH per
 * table, so a batch that ended between two rows of a table patched that table twice, and the second
 * PATCH, by the same user minutes later, was merged into the first as a session edit. A batch
 * therefore runs past its size until the rows of the table it is in end, and a table whose rows are
 * grouped is patched once. Rows name their table only in layouts with entityType and
 * fullyQualifiedName columns; every other import ends a batch at its size.
 * See ADR:2026-12-03-csv-column-rows-patch-each-table-once-and-index-in-bulk.
 */
final class CsvBatchBoundary {
  static final String COLUMN_ROW_TYPE = "column";
  private static final int ABSENT = -1;

  private final int batchSize;
  private final int entityTypeIndex;
  private final int fullyQualifiedNameIndex;

  CsvBatchBoundary(List<CsvHeader> headers, int batchSize) {
    this.batchSize = batchSize;
    this.entityTypeIndex = indexOf(headers, EntityCsv.FIELD_ENTITY_TYPE);
    this.fullyQualifiedNameIndex = indexOf(headers, EntityCsv.FIELD_FULLY_QUALIFIED_NAME);
  }

  /** Whether a batch of {@code rowsInBatch} rows ends before {@code records.get(next)}. */
  boolean endsBatch(List<CSVRecord> records, int next, int rowsInBatch) {
    return next >= records.size()
        || (rowsInBatch >= batchSize && !isSameTable(records.get(next - 1), records.get(next)));
  }

  /** The table a table or column row belongs to; null for any other row. */
  String tableOf(CSVRecord record) {
    String entityType = valueAt(record, entityTypeIndex);
    String fullyQualifiedName = valueAt(record, fullyQualifiedNameIndex);
    String table = null;
    if (!nullOrEmpty(fullyQualifiedName) && Entity.TABLE.equals(entityType)) {
      table = fullyQualifiedName;
    } else if (!nullOrEmpty(fullyQualifiedName) && COLUMN_ROW_TYPE.equals(entityType)) {
      table = tableOfColumn(fullyQualifiedName);
    }
    return table;
  }

  private boolean isSameTable(CSVRecord previous, CSVRecord next) {
    String table = tableOf(previous);
    return table != null && table.equals(tableOf(next));
  }

  // A malformed column name fails its own row; here it only ties the row to no table.
  private static String tableOfColumn(String columnFullyQualifiedName) {
    String table;
    try {
      table = FullyQualifiedName.getTableFQN(columnFullyQualifiedName);
    } catch (IllegalArgumentException e) {
      table = null;
    }
    return table;
  }

  private static String valueAt(CSVRecord record, int index) {
    return index == ABSENT || index >= record.size() ? null : record.get(index);
  }

  private static int indexOf(List<CsvHeader> headers, String name) {
    int index = ABSENT;
    for (int i = 0; i < headers.size() && index == ABSENT; i++) {
      if (name.equals(headers.get(i).getName())) {
        index = i;
      }
    }
    return index;
  }
}
