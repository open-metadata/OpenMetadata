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

import static org.openmetadata.csv.CsvImportPlanner.PLAN;
import static org.openmetadata.csv.CsvImportPlanner.ROW;
import static org.openmetadata.csv.CsvImportPlanner.UNCHANGED;
import static org.openmetadata.csv.EntityCsv.ENTITY_UNCHANGED;
import static org.openmetadata.csv.EntityCsv.IMPORT_STATUS_DETAILS;
import static org.openmetadata.csv.EntityCsv.IMPORT_STATUS_HEADER;
import static org.openmetadata.csv.EntityCsv.IMPORT_SUCCESS;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;

/**
 * The outcome of {@link CsvImportPlanner}: the canonical CSV to run through the pipeline, and the
 * rows it left out as unchanged. {@link #mergeResults} puts those rows back, in file order, so the
 * import result still has one row per uploaded row.
 *
 * <p>The plan reads from the DuckDB it was built in, which must stay open until the merge.
 */
public final class CsvImportPlan {
  private static final String CONTENT_SEPARATOR = "\u0000";
  private static final String PLAN_COLUMNS = String.format("* EXCLUDE (%s, %s)", ROW, UNCHANGED);

  private final DuckDbCsv duckDb;
  private final List<String> headers;
  private final String passThroughCsv;
  private final boolean skipUnchanged;
  private final boolean hasCurrentState;

  private CsvImportPlan(
      DuckDbCsv duckDb,
      List<String> headers,
      String passThroughCsv,
      boolean skipUnchanged,
      boolean hasCurrentState) {
    this.duckDb = duckDb;
    this.headers = headers == null ? List.of() : List.copyOf(headers);
    this.passThroughCsv = passThroughCsv;
    this.skipUnchanged = skipUnchanged;
    this.hasCurrentState = hasCurrentState;
  }

  static CsvImportPlan passThrough(DuckDbCsv duckDb, String csv) {
    return new CsvImportPlan(duckDb, null, csv, false, false);
  }

  static CsvImportPlan planned(
      DuckDbCsv duckDb, List<String> headers, boolean skipUnchanged, boolean hasCurrentState) {
    return new CsvImportPlan(duckDb, headers, null, skipUnchanged, hasCurrentState);
  }

  public boolean isPlanned() {
    return passThroughCsv == null;
  }

  /** Whether absent columns were filled, and unchanged rows found, from the stored state. */
  public boolean hasCurrentState() {
    return hasCurrentState;
  }

  public String csvToImport() throws IOException, SQLException {
    String filter = skipUnchanged ? " WHERE NOT " + UNCHANGED : "";
    return isPlanned()
        ? writeCsv(
            duckDb,
            String.format("SELECT %s FROM %s%s ORDER BY %s", PLAN_COLUMNS, PLAN, filter, ROW),
            headers,
            headers.size())
        : passThroughCsv;
  }

  public int unchangedRows() throws SQLException {
    return skipUnchanged
        ? duckDb.queryInt(String.format("SELECT count(*) FROM %s WHERE %s", PLAN, UNCHANGED))
        : 0;
  }

  public int totalRows() throws SQLException {
    return isPlanned() ? duckDb.queryInt("SELECT count(*) FROM " + PLAN) : 0;
  }

  /** Adds the skipped rows back into {@code result} as successful, unchanged rows. */
  public CsvImportResult mergeResults(CsvImportResult result) throws IOException, SQLException {
    int unchanged = unchangedRows();
    boolean mergeable =
        unchanged > 0
            && result.getStatus() != ApiStatus.ABORTED
            && result.getImportResultsCsv() != null;
    if (mergeable) {
      result
          .withImportResultsCsv(mergeResultsCsv(result.getImportResultsCsv()))
          .withNumberOfRowsProcessed(result.getNumberOfRowsProcessed() + unchanged)
          .withNumberOfRowsPassed(result.getNumberOfRowsPassed() + unchanged);
      result.withStatus(finalStatus(result));
    }
    return result;
  }

  // Same rule as EntityCsv's own final status, applied to the merged counts.
  private static ApiStatus finalStatus(CsvImportResult result) {
    ApiStatus status = ApiStatus.FAILURE;
    if (result.getNumberOfRowsPassed().equals(result.getNumberOfRowsProcessed())) {
      status = ApiStatus.SUCCESS;
    } else if (result.getNumberOfRowsPassed() >= 1) {
      status = ApiStatus.PARTIAL_SUCCESS;
    }
    return status;
  }

  private String mergeResultsCsv(String pipelineCsv) throws IOException, SQLException {
    List<CSVRecord> records = CSVFormat.DEFAULT.parse(new StringReader(pipelineCsv)).getRecords();
    Map<String, Deque<List<String>>> resultsByRow = indexResults(records);
    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      printer.printRecord(resultHeader(records));
      String sql =
          String.format("SELECT %s, %s FROM %s ORDER BY %s", UNCHANGED, PLAN_COLUMNS, PLAN, ROW);
      duckDb.forEachRow(sql, row -> printMergedRow(printer, row, resultsByRow));
      for (Deque<List<String>> unmatched : resultsByRow.values()) {
        printer.printRecords(unmatched);
      }
    }
    return writer.toString();
  }

  private List<String> resultHeader(List<CSVRecord> records) {
    List<String> header = new ArrayList<>(List.of(IMPORT_STATUS_HEADER, IMPORT_STATUS_DETAILS));
    header.addAll(headers);
    return records.isEmpty() ? header : records.getFirst().toList();
  }

  private static Map<String, Deque<List<String>>> indexResults(List<CSVRecord> records) {
    Map<String, Deque<List<String>>> resultsByRow = new HashMap<>();
    for (CSVRecord csvRecord : records.subList(Math.min(1, records.size()), records.size())) {
      List<String> cells = csvRecord.toList();
      resultsByRow
          .computeIfAbsent(contentKey(cells.subList(2, cells.size())), key -> new ArrayDeque<>())
          .add(cells);
    }
    return resultsByRow;
  }

  private static void printMergedRow(
      CSVPrinter printer, List<String> row, Map<String, Deque<List<String>>> resultsByRow)
      throws IOException {
    List<String> cells = row.subList(1, row.size());
    if (Boolean.parseBoolean(row.getFirst())) {
      List<String> unchanged = new ArrayList<>(List.of(IMPORT_SUCCESS, ENTITY_UNCHANGED));
      unchanged.addAll(cells.stream().map(CsvUtil::restoreFormula).toList());
      printer.printRecord(unchanged);
    } else {
      Deque<List<String>> results = resultsByRow.get(contentKey(cells));
      if (results != null && !results.isEmpty()) {
        printer.printRecord(results.poll());
      }
    }
  }

  // Pipeline results echo the parsed record, whose formula escapes are already restored.
  private static String contentKey(List<String> cells) {
    return String.join(CONTENT_SEPARATOR, cells.stream().map(CsvUtil::restoreFormula).toList());
  }

  static String writeCsv(DuckDbCsv duckDb, String sql, List<String> header, int width)
      throws IOException, SQLException {
    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      if (header != null) {
        printer.printRecord(header);
      }
      duckDb.forEachRow(sql, row -> printer.printRecord(fitToWidth(row, width)));
    }
    return writer.toString();
  }

  private static List<String> fitToWidth(List<String> row, int width) {
    List<String> fitted = new ArrayList<>(row.subList(0, Math.min(width, row.size())));
    while (fitted.size() < width) {
      fitted.add("");
    }
    return fitted;
  }
}
