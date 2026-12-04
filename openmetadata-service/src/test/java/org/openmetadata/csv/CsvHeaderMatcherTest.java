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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.csv.CsvHeaderMatcher.ABSENT;

import java.util.List;
import org.junit.jupiter.api.Test;

class CsvHeaderMatcherTest {
  private static final List<String> EXPECTED =
      List.of(
          "name*",
          "displayName",
          "description",
          "owner",
          "tiers",
          "entityType*",
          "fullyQualifiedName",
          "column.dataType");

  @Test
  void exportedHeadersMatchExactlyInOrder() {
    CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(List.of(EXPECTED), EXPECTED);

    assertEquals(0, match.headerRowIndex());
    assertTrue(match.isExact(EXPECTED.size()));
  }

  @Test
  void spreadsheetHeadersBelowAGeneratedRowAreFound() {
    List<String> junk = List.of("Column1", "Column2", "Column3", "Column4", "Column5", "Column6");
    List<String> renamed =
        List.of("Entity Type", "Service Name", "FQN", "Name", "Display Name", "Owners");

    CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(List.of(junk, renamed), EXPECTED);

    assertEquals(1, match.headerRowIndex());
    assertEquals(
        List.of(3, 4, ABSENT, 5, ABSENT, 0, 2, ABSENT), match.sourceColumns(), "column per header");
    assertFalse(match.isExact(renamed.size()));
  }

  @Test
  void exactNamesWinOverPluralsAndAliases() {
    List<String> headers = List.of("tier", "tiers", "column.datatype");

    CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(List.of(headers), EXPECTED);

    assertEquals(1, match.sourceColumn(4), "'tiers' is exact, 'tier' only a plural");
    assertEquals(2, match.sourceColumn(7));
  }

  @Test
  void aPrefixedHeaderMatchesWithoutItsPrefixAndUnknownHeadersAreUnclaimed() {
    List<String> headers = List.of("FQN", "Data Type", "Notes", "");

    CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(List.of(headers), EXPECTED);

    assertEquals(1, match.sourceColumn(7), "'Data Type' is column.dataType");
    assertEquals(List.of("Notes"), match.unclaimedHeaders(headers));
  }

  @Test
  void aRequiredHeaderMustBeNamedInFull() {
    List<String> table = List.of("column.name*", "column.description", "column.dataType*");
    // A schema export's headers, imported where a table file is expected.
    List<String> headers = List.of("name*", "description", "column.dataType", "entityType*");

    CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(List.of(headers), table);

    assertEquals(List.of(ABSENT, 1, 2), match.sourceColumns(), "'name' is not column.name");
  }

  @Test
  void aFileWithNoKnownHeaderIsNotMatched() {
    CsvHeaderMatcher.Match match =
        CsvHeaderMatcher.match(List.of(List.of("Spalte A;Spalte B"), List.of("x;y")), EXPECTED);

    assertFalse(match.isFound());
  }

  @Test
  void normalizationKeepsOnlyLettersAndDigits() {
    assertEquals("name", CsvHeaderMatcher.normalize("Name*"));
    assertEquals("columndatatype", CsvHeaderMatcher.normalize(" Column Data-Type "));
    assertEquals("", CsvHeaderMatcher.normalize(null));
  }
}
