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

/**
 * Decides where a CSV import batch may flush. A batch runs past its nominal size until the
 * contiguous rows belonging to the current table finish, ensuring every table's rows (table row +
 * all column rows) are applied in one batch and patched at most once.
 */
final class CsvBatchBoundary {
  private static final int ABSENT = -1;

  private final int batchSize;
  private final int entityTypeIndex;
  private final int fullyQualifiedNameIndex;

  CsvBatchBoundary(final List<CsvHeader> headers, final int batchSize) {
    this.batchSize = batchSize;
    this.entityTypeIndex = indexOf(headers, EntityCsv.FIELD_ENTITY_TYPE);
    this.fullyQualifiedNameIndex = indexOf(headers, EntityCsv.FIELD_FULLY_QUALIFIED_NAME);
  }

  /** Whether a batch with {@code rowsInBatch} rows should flush before {@code records.get(next)}. */
  boolean endsBatch(final List<CSVRecord> records, final int next, final int rowsInBatch) {
    return next >= records.size()
        || (rowsInBatch >= batchSize && !isSameTable(records.get(next - 1), records.get(next)));
  }

  /** The table FQN a table or column row belongs to, or null for any other row. */
  String tableOf(final CSVRecord record) {
    final String entityType = valueAt(record, entityTypeIndex);
    final String fqn = valueAt(record, fullyQualifiedNameIndex);
    String table = null;
    if (!nullOrEmpty(fqn) && Entity.TABLE.equals(entityType)) {
      table = fqn;
    } else if (!nullOrEmpty(fqn) && CsvRecordOrderer.COLUMN_ROW_TYPE.equals(entityType)) {
      table = CsvRecordOrderer.tableFqnOfColumn(fqn);
    }
    return table;
  }

  /** The table FQN if {@code record} is a column row, or null otherwise. */
  String tableOfColumnRow(final CSVRecord record) {
    final String entityType = valueAt(record, entityTypeIndex);
    final String fqn = valueAt(record, fullyQualifiedNameIndex);
    return CsvRecordOrderer.COLUMN_ROW_TYPE.equals(entityType)
        ? CsvRecordOrderer.tableFqnOfColumn(fqn)
        : null;
  }

  private boolean isSameTable(final CSVRecord previous, final CSVRecord next) {
    final String table = tableOf(previous);
    return table != null && table.equals(tableOf(next));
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
}
