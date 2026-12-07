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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.csv.CsvHeader;

class CsvBatchBoundaryTest {
  private static final List<CsvHeader> HIERARCHY_HEADERS =
      List.of(
          new CsvHeader().withName("name").withRequired(true),
          new CsvHeader().withName("entityType").withRequired(true),
          new CsvHeader().withName("fullyQualifiedName").withRequired(false));

  @Test
  void test_keepsTableAndColumnsInSameBatchPastNominalSize() throws IOException {
    final String csv =
        String.join(
            "\n",
            "name*,entityType*,fullyQualifiedName",
            "t1,table,svc.db.s1.t1",
            "c1,column,svc.db.s1.t1.c1",
            "c2,column,svc.db.s1.t1.c2",
            "t2,table,svc.db.s1.t2");
    final List<CSVRecord> records = CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords();
    final CsvBatchBoundary boundary = new CsvBatchBoundary(HIERARCHY_HEADERS, 2);

    assertFalse(boundary.endsBatch(records, 2, 1));
    assertFalse(boundary.endsBatch(records, 3, 2));
    assertTrue(boundary.endsBatch(records, 4, 3));
    assertTrue(boundary.endsBatch(records, 5, 1));
  }

  @Test
  void test_tableOfExtractsTableFqnFromTableAndColumnRows() throws IOException {
    final String csv =
        String.join(
            "\n",
            "name*,entityType*,fullyQualifiedName",
            "s1,databaseSchema,svc.db.s1",
            "t1,table,svc.db.s1.t1",
            "c1,column,svc.db.s1.t1.nested.c1");
    final List<CSVRecord> records = CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords();
    final CsvBatchBoundary boundary = new CsvBatchBoundary(HIERARCHY_HEADERS, 100);

    assertNull(boundary.tableOf(records.get(1)));
    assertEquals("svc.db.s1.t1", boundary.tableOf(records.get(2)));
    assertEquals("svc.db.s1.t1", boundary.tableOf(records.get(3)));
    assertNull(boundary.tableOfColumnRow(records.get(2)));
    assertEquals("svc.db.s1.t1", boundary.tableOfColumnRow(records.get(3)));
  }
}
