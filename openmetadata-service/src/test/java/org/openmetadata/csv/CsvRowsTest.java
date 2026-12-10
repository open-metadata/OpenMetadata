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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CsvRowsTest {
  @TempDir Path dir;

  private static List<List<String>> read(String csv) throws IOException {
    List<List<String>> records = new ArrayList<>();
    CsvRows.forEach(csv, records::add);
    return records;
  }

  @Test
  void quotedSeparatorsLineBreaksAndDoubledQuotesAreOneValue() throws IOException {
    List<List<String>> records = read("a,b\n\"x,y\ny\",\"say \"\"hi, there\"\"\"\nc\n");

    assertEquals(List.of("x,y\ny", "say \"hi, there\""), records.get(1));
    assertEquals(List.of("c"), records.get(2), "a short record keeps its own length");
    assertEquals("", CsvRows.valueOf(records.get(2), 1), "a value past its end reads as empty");
  }

  @Test
  void aQuoteInsideAnUnquotedValueIsACharacter() throws IOException {
    assertEquals(List.of("x\"y", "z", "w"), read("a,b\nx\"y,z,w\n").get(1));
  }

  @Test
  void textAfterAClosingQuoteStaysInItsValue() throws IOException {
    assertEquals(List.of("xy", "z"), read("a,b\n\"x\"y,z\n").get(1));
  }

  @Test
  void aQuoteThatIsNeverClosedRefusesTheFileAndNamesItsRecord() {
    // Read on, the open quote would make every later row part of one value.
    CsvRows.UnclosedQuoteException refused =
        assertThrows(
            CsvRows.UnclosedQuoteException.class,
            () -> read("FQN,Description\nsvc.t.c1,\"Customer id\nsvc.t.c2,Order id\n"));

    assertTrue(
        refused.getMessage().startsWith("Record 2 opens a quoted value"), refused.getMessage());
  }

  @Test
  void aQuoteClosingTheLastValueOfTheFileIsNotOpen() throws IOException {
    assertEquals(List.of("x", "quoted"), read("a,b\nx,\"quoted\"").get(1));
  }

  @Test
  void oneWideRecordDoesNotWidenTheOthers() throws IOException {
    String wide = "x" + ",".repeat(CsvRows.MAX_COLUMNS - 1);
    List<List<String>> records = read("a,b\n" + wide + "\nc,d\n");

    assertEquals(CsvRows.MAX_COLUMNS, records.get(1).size());
    assertEquals(List.of("c", "d"), records.get(2));
  }

  @Test
  void aRecordPastTheCapIsRefusedEvenAfterAStrayQuote() {
    String wide = "name*\nx\"" + ",".repeat(CsvRows.MAX_COLUMNS) + "\n";

    CsvRows.TooWideException refused =
        assertThrows(CsvRows.TooWideException.class, () -> read(wide));

    assertTrue(refused.getMessage().startsWith("Record 2 has more than"), refused.getMessage());
  }

  @Test
  void aSpreadsheetsSemicolonsByteOrderMarkCarriageReturnsAndEmptyLinesReadAsComma()
      throws IOException {
    List<List<String>> records = read("\uFEFFFQN;Description\r\n\r\nsvc.db.t;\"a;b\"\r\n;\r\n");

    assertEquals(3, records.size(), "the empty line is skipped; the ';' line is a row of blanks");
    assertEquals(List.of("FQN", "Description"), records.get(0));
    assertEquals(List.of("svc.db.t", "a;b"), records.get(1));
    assertEquals(List.of("", ""), records.get(2));
  }

  @Test
  void theHeadOfAFileStopsReadingAtItsLimit() throws IOException {
    // The third record's quote is never closed; reading only the head never reaches it.
    Path file = dir.resolve("upload.csv");
    Files.writeString(file, "junk\nname,description\nt1,\"opened\nt2,changed\n");

    assertEquals(List.of(List.of("junk"), List.of("name", "description")), CsvRows.head(file, 2));
    assertThrows(CsvRows.UnclosedQuoteException.class, () -> CsvRows.forEach(file, record -> true));
  }
}
