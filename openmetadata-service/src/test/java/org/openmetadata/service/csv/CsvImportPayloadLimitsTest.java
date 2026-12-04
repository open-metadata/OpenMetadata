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

package org.openmetadata.service.csv;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

/** The column search import keeps its own bounds (ADR:2026-10-31-column-csv-import-bounds). */
class CsvImportPayloadLimitsTest {

  @Test
  void aJobMessageIsCutToTheColumnItIsStoredIn() {
    String message = "x".repeat(5000);

    assertEquals(2048, CsvAsyncJobManager.fit(message, 2048).length());
    assertTrue(CsvAsyncJobManager.fit(message, 2048).endsWith("\u2026"));
    assertEquals("short", CsvAsyncJobManager.fit("short", 2048));
  }

  @Test
  void theColumnImportRefusesMoreThanTwentyMebibytes() {
    String oversized = "a".repeat(CsvAsyncJobManager.MAX_IMPORT_CSV_BYTES + 1);

    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () -> CsvAsyncJobManager.validateColumnImportPayload(oversized));

    assertTrue(
        refused.getMessage().contains("the maximum allowed is 20971520 bytes"),
        refused.getMessage());
  }

  @Test
  void theColumnImportAcceptsAPayloadAtItsCap() {
    assertDoesNotThrow(
        () ->
            CsvAsyncJobManager.validateColumnImportPayload(
                "a".repeat(CsvAsyncJobManager.MAX_IMPORT_CSV_BYTES)));
  }

  @Test
  void multiByteCharactersCountAsTheirEncodedLength() {
    assertEquals(4, CsvAsyncJobManager.utf8Length("aäb"), "ä is two bytes, a and b one each");
    assertEquals(4, CsvAsyncJobManager.utf8Length("😀"), "a surrogate pair is four bytes");
  }
}
