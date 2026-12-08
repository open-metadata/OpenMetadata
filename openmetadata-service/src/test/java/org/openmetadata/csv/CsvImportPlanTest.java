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

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.junit.jupiter.api.Test;

class CsvImportPlanTest {
  private static final List<List<String>> ROWS =
      List.of(
          List.of("plain", "", "x"),
          List.of("", "", ""),
          List.of("a,b", "say \"hi\"", "multi\r\nline\nvalue"),
          List.of(" leading", "trailing ", "#comment"),
          List.of("'=SUM(A1)", "\"", "\"\""),
          List.of("ünïcödé", "tab\there", ","),
          List.of(""));

  @Test
  void aRowsLineDecodesToItsCells() throws IOException {
    for (List<String> cells : ROWS) {
      assertEquals(cells, CsvImportPlan.decode(CsvImportPlan.encode(cells)), cells.toString());
    }
  }

  @Test
  void aRowsLineIsTheRecordCommonsCsvWritesAndReads() throws IOException {
    // The pipeline is given these lines, so they must read back as Commons CSV parses them.
    for (List<String> cells : ROWS) {
      String line = CsvImportPlan.encode(cells);

      assertEquals(CSVFormat.DEFAULT.format(cells.toArray()), line, cells.toString());
      assertEquals(
          cells,
          CSVFormat.DEFAULT.parse(new StringReader(line)).getRecords().getFirst().toList(),
          cells.toString());
    }
  }
}
