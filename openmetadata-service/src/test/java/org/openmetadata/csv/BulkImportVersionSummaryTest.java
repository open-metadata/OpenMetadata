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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;

class BulkImportVersionSummaryTest {
  private static final String HEADER = "status,details,name*,description\r\n";

  @Test
  void unchangedRowsAreLeftOutAndCountedAndTheRestKeepStatusDetailsAndName() throws IOException {
    String results =
        HEADER
            + "success,Entity unchanged,a,same\r\n"
            + "success,Entity updated,b,new\r\n"
            + "failure,\"#FIELD_REQUIRED: Field 2 is required\",c,\r\n"
            + "success,Entity unchanged,d,same\r\n"
            + "success,Entity created,e,new\r\n";

    CsvImportResult summary = BulkImportVersionSummary.of(result(results, 5, 4, 1));

    assertEquals(
        List.of(
            List.of("status", "details", "name"),
            List.of("success", "Entity updated", "b"),
            List.of("failure", "#FIELD_REQUIRED: Field 2 is required", "c"),
            List.of("success", "Entity created", "e"),
            List.of("", "Not listed: 2 unchanged rows", "")),
        rows(summary.getImportResultsCsv()));
    assertEquals(5, summary.getNumberOfRowsProcessed());
    assertEquals(4, summary.getNumberOfRowsPassed());
    assertEquals(1, summary.getNumberOfRowsFailed());
    assertEquals(ApiStatus.PARTIAL_SUCCESS, summary.getStatus());
  }

  @Test
  void atMostMaxRowsAreListedAndTheRestAreCounted() throws IOException {
    StringBuilder results = new StringBuilder(HEADER);
    int changed = BulkImportVersionSummary.MAX_ROWS + 2_500;
    for (int i = 0; i < changed; i++) {
      results.append("success,Entity updated,t").append(i).append(",d\r\n");
    }
    for (int i = 0; i < 70_000; i++) {
      results.append("success,Entity unchanged,u").append(i).append(",d\r\n");
    }

    CsvImportResult summary =
        BulkImportVersionSummary.of(
            result(results.toString(), changed + 70_000, changed + 70_000, 0));
    List<List<String>> rows = rows(summary.getImportResultsCsv());

    assertEquals(1 + BulkImportVersionSummary.MAX_ROWS + 1, rows.size());
    assertEquals(
        List.of(
            "", "Not listed: 70,000 unchanged rows, and 2,500 more rows past the first 1,000", ""),
        rows.getLast());
    assertEquals(73_500, summary.getNumberOfRowsProcessed(), "the counts still cover every row");
  }

  @Test
  void anImportThatListsNothingKeepsOnlyItsCounts() {
    CsvImportResult summary = BulkImportVersionSummary.of(result(null, 0, 0, 0));

    assertNull(summary.getImportResultsCsv());
  }

  @Test
  void resultsThatCannotBeReadKeepOnlyTheCounts() {
    CsvImportResult summary =
        BulkImportVersionSummary.of(result("not,a,results,file\r\nx\r\n", 1, 1, 0));

    assertNull(summary.getImportResultsCsv());
    assertEquals(1, summary.getNumberOfRowsProcessed());
  }

  private static CsvImportResult result(String csv, int processed, int passed, int failed) {
    return new CsvImportResult()
        .withDryRun(false)
        .withStatus(failed > 0 ? ApiStatus.PARTIAL_SUCCESS : ApiStatus.SUCCESS)
        .withNumberOfRowsProcessed(processed)
        .withNumberOfRowsPassed(passed)
        .withNumberOfRowsFailed(failed)
        .withImportResultsCsv(csv);
  }

  private static List<List<String>> rows(String csv) throws IOException {
    return CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords().stream()
        .map(CSVRecord::toList)
        .toList();
  }
}
