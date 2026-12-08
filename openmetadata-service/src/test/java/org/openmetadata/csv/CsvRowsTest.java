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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class CsvRowsTest {
  @Test
  void quotedSeparatorsLineBreaksAndDoubledQuotesAreOneValue() throws IOException {
    CsvRows rows = CsvRows.read("a,b\n\"x,y\ny\",\"say \"\"hi, there\"\"\"\nc\n");

    assertEquals(2, rows.width());
    assertEquals(List.of("x,y\ny", "say \"hi, there\""), rows.row(1));
    assertEquals(List.of("c"), rows.row(2), "a short record keeps its own length");
    assertEquals("", rows.value(2, 1), "a value past a record's end reads as empty");
  }

  @Test
  void aQuoteInsideAnUnquotedValueIsACharacter() throws IOException {
    CsvRows rows = CsvRows.read("a,b\nx\"y,z,w\n");

    assertEquals(3, rows.width());
    assertEquals(List.of("x\"y", "z", "w"), rows.row(1));
  }

  @Test
  void textAfterAClosingQuoteStaysInItsValue() throws IOException {
    assertEquals(List.of("xy", "z"), CsvRows.read("a,b\n\"x\"y,z\n").row(1));
  }

  @Test
  void aQuoteThatIsNeverClosedRefusesTheFileAndNamesItsRecord() {
    // Read on, the open quote would make every later row part of one value.
    CsvRows.UnclosedQuoteException refused =
        assertThrows(
            CsvRows.UnclosedQuoteException.class,
            () -> CsvRows.read("FQN,Description\nsvc.t.c1,\"Customer id\nsvc.t.c2,Order id\n"));

    assertTrue(
        refused.getMessage().startsWith("Record 2 opens a quoted value"), refused.getMessage());
  }

  @Test
  void aQuoteClosingTheLastValueOfTheFileIsNotOpen() throws IOException {
    assertEquals(List.of("x", "quoted"), CsvRows.read("a,b\nx,\"quoted\"").row(1));
  }

  @Test
  void oneWideRecordDoesNotWidenTheOthers() throws IOException {
    String wide = "x" + ",".repeat(CsvRows.MAX_COLUMNS - 1);
    CsvRows rows = CsvRows.read("a,b\n" + wide + "\nc,d\n");

    assertEquals(CsvRows.MAX_COLUMNS, rows.width());
    assertEquals(CsvRows.MAX_COLUMNS, rows.row(1).size());
    assertEquals(List.of("c", "d"), rows.row(2));
  }

  @Test
  void aRecordPastTheCapIsRefusedEvenAfterAStrayQuote() {
    String wide = "name*\nx\"" + ",".repeat(CsvRows.MAX_COLUMNS) + "\n";

    CsvRows.TooWideException refused =
        assertThrows(CsvRows.TooWideException.class, () -> CsvRows.read(wide));

    assertTrue(refused.getMessage().startsWith("Record 2 has more than"), refused.getMessage());
  }

  @Test
  void aSpreadsheetsSemicolonsByteOrderMarkCarriageReturnsAndEmptyLinesReadAsComma()
      throws IOException {
    CsvRows rows = CsvRows.read("﻿FQN;Description\r\n\r\nsvc.db.t;\"a;b\"\r\n;\r\n");

    assertEquals(3, rows.size(), "the empty line is skipped; the ';' line is a row of blanks");
    assertEquals(List.of("FQN", "Description"), rows.row(0));
    assertEquals(List.of("svc.db.t", "a;b"), rows.row(1));
    assertEquals(List.of("", ""), rows.row(2));
  }
}
