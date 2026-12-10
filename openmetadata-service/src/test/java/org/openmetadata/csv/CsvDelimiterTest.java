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

import org.junit.jupiter.api.Test;

class CsvDelimiterTest {
  @Test
  void aNarrowSemicolonFileWithAQuotedLineBreakIsSemicolonSeparated() {
    assertEquals(
        ';',
        CsvDelimiter.detect(
            "Description;FQN\nNeue Beschreibung;a.b\n\"multi\nline, with comma\";a.c\n"));
  }

  @Test
  void unquotedCommasInSemicolonDataDoNotWin() {
    assertEquals(
        ';',
        CsvDelimiter.detect(
            "name;description;fqn\nA;eins, zwei;x.a\nB;drei;x.b\nC;vier, fünf, sechs;x.c\n"));
  }

  @Test
  void anOpenMetadataExportIsCommaSeparated() {
    assertEquals(
        ',',
        CsvDelimiter.detect(
            "name*,displayName,description,entityType*,fullyQualifiedName\r\n"
                + "t,,\"a; b\",table,s.d.sc.t\r\n"));
  }

  @Test
  void tabsAndPipesAreRecognised() {
    assertEquals('\t', CsvDelimiter.detect("name\tdescription\na\tb\n"));
    assertEquals('|', CsvDelimiter.detect("name|description\na|b\n"));
  }

  @Test
  void aSingleColumnFileFallsBackToComma() {
    assertEquals(',', CsvDelimiter.detect("fullyQualifiedName\na.b\na.c\n"));
  }
}
