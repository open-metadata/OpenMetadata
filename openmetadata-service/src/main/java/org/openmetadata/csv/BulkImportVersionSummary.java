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

import static org.openmetadata.csv.EntityCsv.ENTITY_UNCHANGED;
import static org.openmetadata.csv.EntityCsv.IMPORT_STATUS_DETAILS;
import static org.openmetadata.csv.EntityCsv.IMPORT_STATUS_HEADER;
import static org.openmetadata.csv.EntityCsv.IMPORT_SUCCESS;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.schema.type.csv.CsvImportResult;

/**
 * The import result a bulk-import version keeps on the entity the import targeted: the counts, and
 * each row that changed something or failed, as status, details and name, at most {@link
 * #MAX_ROWS} of them, then a line saying how many were left out. An unchanged row wrote nothing, so
 * it is not part of what the version changed.
 *
 * <p>The version's change description is stored on the target, and every read of the target, and
 * of each child that inherits from it, parses it. Listing every row made a 78,000-row import's
 * service 2.7 MB, which the next import of that service then parsed once per table. The import's
 * own results still list every row.
 * ADR:2026-12-08-a-csv-job-starts-when-queued-and-waits-only-on-its-own-work
 */
@Slf4j
public final class BulkImportVersionSummary {
  public static final int MAX_ROWS = 1000;
  private static final String NAME_HEADER = "name";

  private BulkImportVersionSummary() {}

  public static CsvImportResult of(CsvImportResult full) {
    CsvImportResult summary =
        new CsvImportResult()
            .withDryRun(full.getDryRun())
            .withStatus(full.getStatus())
            .withNumberOfRowsProcessed(full.getNumberOfRowsProcessed())
            .withNumberOfRowsPassed(full.getNumberOfRowsPassed())
            .withNumberOfRowsFailed(full.getNumberOfRowsFailed())
            .withAbortReason(full.getAbortReason());
    String rows = full.getImportResultsCsv();
    if (rows != null && !rows.isEmpty()) {
      try {
        summary.setImportResultsCsv(listedRows(rows));
      } catch (IOException | IllegalArgumentException e) {
        LOG.warn("Could not read a bulk import's results; its version keeps only the counts", e);
      }
    }
    return summary;
  }

  private static String listedRows(String resultsCsv) throws IOException {
    StringWriter writer = new StringWriter();
    try (CSVParser parser =
            CSVParser.parse(
                resultsCsv,
                CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get());
        CSVPrinter printer =
            new CSVPrinter(
                writer,
                CSVFormat.DEFAULT
                    .builder()
                    .setHeader(IMPORT_STATUS_HEADER, IMPORT_STATUS_DETAILS, NAME_HEADER)
                    .get())) {
      int nameIndex = nameColumn(parser.getHeaderNames());
      int listed = 0;
      int unchanged = 0;
      int pastCap = 0;
      for (CSVRecord row : parser) {
        if (isUnchanged(row)) {
          unchanged++;
        } else if (listed < MAX_ROWS) {
          String name = nameIndex >= 0 && nameIndex < row.size() ? row.get(nameIndex) : "";
          printer.printRecord(row.get(IMPORT_STATUS_HEADER), row.get(IMPORT_STATUS_DETAILS), name);
          listed++;
        } else {
          pastCap++;
        }
      }
      String leftOut = leftOut(unchanged, pastCap);
      if (leftOut != null) {
        printer.printRecord("", leftOut, "");
      }
    }
    return writer.toString();
  }

  // The first header naming the row's entity: "name*", "name", "column.name".
  private static int nameColumn(List<String> headers) {
    int index = -1;
    for (int i = 0; i < headers.size() && index < 0; i++) {
      if (headers.get(i).toLowerCase(Locale.ROOT).contains(NAME_HEADER)) {
        index = i;
      }
    }
    return index;
  }

  private static boolean isUnchanged(CSVRecord row) {
    return IMPORT_SUCCESS.equals(row.get(IMPORT_STATUS_HEADER))
        && ENTITY_UNCHANGED.equals(row.get(IMPORT_STATUS_DETAILS));
  }

  private static String leftOut(int unchanged, int pastCap) {
    String note = null;
    if (unchanged > 0 && pastCap > 0) {
      note =
          String.format(
              Locale.ROOT,
              "Not listed: %,d unchanged rows, and %,d more rows past the first %,d",
              unchanged,
              pastCap,
              MAX_ROWS);
    } else if (unchanged > 0) {
      note = String.format(Locale.ROOT, "Not listed: %,d unchanged rows", unchanged);
    } else if (pastCap > 0) {
      note =
          String.format(
              Locale.ROOT, "Not listed: %,d more rows past the first %,d", pastCap, MAX_ROWS);
    }
    return note;
  }
}
