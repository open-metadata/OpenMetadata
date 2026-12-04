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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The width an upload is read at, measured as a strict CSV parser reads it. */
class DuckDbCsvWidthTest {
  @TempDir Path directory;

  @Test
  void quotedSeparatorsLineBreaksAndDoubledQuotesAreOneValue() throws IOException {
    DuckDbCsv.Width width = measure("a,b\n\"x,y\ny\",\"say \"\"hi, there\"\"\"\nc\n");

    assertEquals(new DuckDbCsv.Width(2, false), width);
  }

  @Test
  void aQuoteInsideAnUnquotedValueIsACharacter() throws IOException {
    assertEquals(new DuckDbCsv.Width(3, false), measure("a,b\nx\"y,z,w\n"));
  }

  @Test
  void textAfterAClosingQuoteOrAnUnclosedQuoteIsMalformed() throws IOException {
    assertEquals(new DuckDbCsv.Width(2, true), measure("a,b\n\"x\"y,z\n"));
    assertEquals(new DuckDbCsv.Width(2, true), measure("a,b\n\"never closed,z\n"));
  }

  @Test
  void aRecordPastTheCapIsRefusedEvenAfterAStrayQuote() {
    String wide = "name*\nx\"" + ",".repeat(DuckDbCsv.MAX_COLUMNS) + "\n";

    DuckDbCsv.TooWideException refused =
        assertThrows(DuckDbCsv.TooWideException.class, () -> measure(wide));

    assertEquals(
        "Record 2 has more than 4096 values, more than any CSV import reads; check the file's"
            + " separator.",
        refused.getMessage());
  }

  private DuckDbCsv.Width measure(String csv) throws IOException {
    Path file = directory.resolve("upload.csv");
    Files.writeString(file, csv);
    return DuckDbCsv.measureWidth(file, ',');
  }
}
