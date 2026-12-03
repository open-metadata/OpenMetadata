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
  private static final List<CsvHeader> RECURSIVE_LAYOUT =
      List.of(
          new CsvHeader().withName("name"),
          new CsvHeader().withName(EntityCsv.FIELD_ENTITY_TYPE),
          new CsvHeader().withName(EntityCsv.FIELD_FULLY_QUALIFIED_NAME));
  private static final CsvBatchBoundary BOUNDARY = new CsvBatchBoundary(RECURSIVE_LAYOUT, 2);

  @Test
  void tableAndColumnRowsNameTheirTable() throws IOException {
    List<CSVRecord> rows =
        records(
            "orders,table,svc.db.sch.orders",
            "id,column,svc.db.sch.orders.id",
            "city,column,svc.db.sch.orders.address.city",
            "sch,databaseSchema,svc.db.sch",
            "bad,column,svc.db.col",
            "blank,column,");

    assertEquals("svc.db.sch.orders", BOUNDARY.tableOf(rows.get(0)));
    assertEquals("svc.db.sch.orders", BOUNDARY.tableOf(rows.get(1)));
    assertEquals("svc.db.sch.orders", BOUNDARY.tableOf(rows.get(2)));
    assertNull(BOUNDARY.tableOf(rows.get(3)));
    assertNull(BOUNDARY.tableOf(rows.get(4)));
    assertNull(BOUNDARY.tableOf(rows.get(5)));
  }

  @Test
  void aFullBatchRunsOnToTheEndOfItsTable() throws IOException {
    List<CSVRecord> rows =
        records(
            "header,entityType,fullyQualifiedName",
            "a,column,svc.db.sch.orders.a",
            "b,column,svc.db.sch.orders.b",
            "c,column,svc.db.sch.orders.c",
            "x,column,svc.db.sch.items.x");

    assertFalse(BOUNDARY.endsBatch(rows, 2, 1));
    assertFalse(BOUNDARY.endsBatch(rows, 3, 2));
    assertTrue(BOUNDARY.endsBatch(rows, 4, 3));
    assertTrue(BOUNDARY.endsBatch(rows, 5, 1));
  }

  @Test
  void aTableRowAndItsColumnRowsStayInOneBatch() throws IOException {
    List<CSVRecord> rows =
        records(
            "header,entityType,fullyQualifiedName",
            "sch,databaseSchema,svc.db.sch",
            "orders,table,svc.db.sch.orders",
            "a,column,svc.db.sch.orders.a",
            "items,table,svc.db.sch.items");

    assertFalse(BOUNDARY.endsBatch(rows, 3, 2));
    assertTrue(BOUNDARY.endsBatch(rows, 4, 3));
  }

  @Test
  void aBatchEndsAtItsSizeBetweenRowsOfNoTable() throws IOException {
    List<CSVRecord> rows =
        records(
            "header,entityType,fullyQualifiedName",
            "db,database,svc.db",
            "sch,databaseSchema,svc.db.sch",
            "other,databaseSchema,svc.db.other");

    assertTrue(BOUNDARY.endsBatch(rows, 3, 2));
  }

  @Test
  void aLayoutWithoutEntityTypesEndsEachBatchAtItsSize() throws IOException {
    CsvBatchBoundary boundary =
        new CsvBatchBoundary(
            List.of(new CsvHeader().withName("name"), new CsvHeader().withName("description")), 2);
    List<CSVRecord> rows = records("name,description", "a,column", "b,column", "c,column");

    assertNull(boundary.tableOf(rows.get(1)));
    assertFalse(boundary.endsBatch(rows, 2, 1));
    assertTrue(boundary.endsBatch(rows, 3, 2));
  }

  private static List<CSVRecord> records(String... lines) throws IOException {
    return CSVFormat.DEFAULT.parse(new StringReader(String.join("\n", lines))).getRecords();
  }
}
