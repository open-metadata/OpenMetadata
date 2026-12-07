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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.csv.CsvHeader;

class CsvRecordOrdererTest {
  private static final List<CsvHeader> HIERARCHY_HEADERS =
      List.of(
          new CsvHeader().withName("name").withRequired(true),
          new CsvHeader().withName("entityType").withRequired(true),
          new CsvHeader().withName("fullyQualifiedName").withRequired(false));

  private static final List<CsvHeader> FLAT_HEADERS =
      List.of(
          new CsvHeader().withName("name").withRequired(true),
          new CsvHeader().withName("description").withRequired(false));

  @Test
  void test_reordersAlphabeticallySortedRowsIntoHierarchyAndTableGroups() throws IOException {
    final String csv =
        String.join(
            "\n",
            "name*,entityType*,fullyQualifiedName",
            "a_col,column,svc.db.s1.t2.a_col",
            "a_col,column,svc.db.s1.t1.a_col",
            "b_col,column,svc.db.s1.t2.b_col",
            "db,database,svc.db",
            "proc1,storedProcedure,svc.db.s1.proc1",
            "s1,databaseSchema,svc.db.s1",
            "t1,table,svc.db.s1.t1",
            "t2,table,svc.db.s1.t2",
            "z_col,column,svc.db.s1.t1.z_col");

    final List<CSVRecord> parsed = parse(csv);
    final CsvRecordOrderer orderer = new CsvRecordOrderer(HIERARCHY_HEADERS);
    assertTrue(orderer.supportsHierarchyOrdering());

    final List<CSVRecord> ordered = orderer.order(parsed);

    assertEquals(parsed.size(), ordered.size());
    assertEquals(
        List.of(
            "fullyQualifiedName",
            "svc.db",
            "svc.db.s1",
            "svc.db.s1.t2",
            "svc.db.s1.t2.a_col",
            "svc.db.s1.t2.b_col",
            "svc.db.s1.t1",
            "svc.db.s1.t1.a_col",
            "svc.db.s1.t1.z_col",
            "svc.db.s1.proc1"),
        ordered.stream().map(r -> r.get(2)).toList());
  }

  @Test
  void test_nonHierarchyLayoutIsReturnedUnchanged() throws IOException {
    final List<CSVRecord> parsed = parse("name*,description\nb,second\na,first\n");
    final CsvRecordOrderer orderer = new CsvRecordOrderer(FLAT_HEADERS);

    assertFalse(orderer.supportsHierarchyOrdering());
    assertSame(parsed, orderer.order(parsed));
  }

  @Test
  void test_malformedColumnFqnStaysInTrailingOthersBucket() throws IOException {
    final String csv =
        String.join(
            "\n",
            "name*,entityType*,fullyQualifiedName",
            "bad,column,not_enough_parts",
            "t1,table,svc.db.s1.t1",
            "c1,column,svc.db.s1.t1.c1");

    final List<CSVRecord> ordered = new CsvRecordOrderer(HIERARCHY_HEADERS).order(parse(csv));

    assertEquals(
        List.of("fullyQualifiedName", "svc.db.s1.t1", "svc.db.s1.t1.c1", "not_enough_parts"),
        ordered.stream().map(r -> r.get(2)).toList());
  }

  private static List<CSVRecord> parse(final String csv) throws IOException {
    return CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords();
  }
}
