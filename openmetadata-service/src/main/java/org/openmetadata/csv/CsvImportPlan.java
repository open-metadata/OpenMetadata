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

import static org.openmetadata.csv.CsvImportPlanner.AMBIGUOUS;
import static org.openmetadata.csv.CsvImportPlanner.BLANKED;
import static org.openmetadata.csv.CsvImportPlanner.OVERFLOW;
import static org.openmetadata.csv.CsvImportPlanner.PLAN;
import static org.openmetadata.csv.CsvImportPlanner.ROW;
import static org.openmetadata.csv.CsvImportPlanner.UNCHANGED;
import static org.openmetadata.csv.EntityCsv.ENTITY_UNCHANGED;
import static org.openmetadata.csv.EntityCsv.IMPORT_FAILED;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;

/**
 * The outcome of {@link CsvImportPlanner}: the canonical CSV to run through the pipeline, and the
 * rows it left out: unchanged, matching more than one catalog entry, or longer than the header.
 * {@link #mergeResults}
 * puts those rows back, in file order, so the import result still has one row per uploaded row.
 *
 * <p>The plan reads from the DuckDB it was built in, which must stay open until the merge.
 */
public final class CsvImportPlan {
  private static final String CONTENT_SEPARATOR = "\u0000";
  private static final String PLAN_COLUMNS =
      String.format("* EXCLUDE (%s, %s, %s, %s, %s)", ROW, UNCHANGED, AMBIGUOUS, OVERFLOW, BLANKED);

  private final DuckDbCsv duckDb;
  private final List<String> headers;
  private final String passThroughCsv;
  private final Settings settings;
  private final Columns columns;
  private final String refusal;

  /**
   * How a row whose key the catalog holds more than once is reported: the 1-based field that
   * identifies it, and the key columns the file left out, which would have told the entries apart.
   */
  record Ambiguity(int field, List<String> missingKeyColumns) {
    static final Ambiguity NONE = new Ambiguity(1, List.of());

    Ambiguity {
      missingKeyColumns = List.copyOf(missingKeyColumns);
    }

    String details(int matches) {
      String choose =
          missingKeyColumns.isEmpty()
              ? ""
              : String.format(
                  "; add the %s column to choose one", String.join(" and ", missingKeyColumns));
      return EntityCsv.invalidField(
          field, String.format("%d entries in the catalog match this row%s", matches, choose));
    }
  }

  /**
   * What the planner knew when it built the plan, including how many columns the file's header
   * names.
   */
  record Settings(
      boolean skipUnchanged, boolean hasCurrentState, Ambiguity ambiguity, int headerColumns) {
    static final Settings PASS_THROUGH = new Settings(false, false, Ambiguity.NONE, 0);
  }

  /**
   * @param blanked the expected headers the file lacks, which the plan fills from the export, or
   *     with blanks for a row the export does not hold; none without the export
   * @param unclaimed the file's headers that no expected header claimed, so not imported
   */
  record Columns(List<String> blanked, List<String> unclaimed) {
    static final Columns NONE = new Columns(List.of(), List.of());

    Columns {
      blanked = List.copyOf(blanked);
      unclaimed = List.copyOf(unclaimed);
    }
  }

  private CsvImportPlan(
      DuckDbCsv duckDb,
      List<String> headers,
      String passThroughCsv,
      Settings settings,
      Columns columns,
      String refusal) {
    this.duckDb = duckDb;
    this.headers = headers == null ? List.of() : List.copyOf(headers);
    this.passThroughCsv = passThroughCsv;
    this.settings = settings;
    this.columns = columns;
    this.refusal = refusal;
  }

  static CsvImportPlan passThrough(DuckDbCsv duckDb, String csv) {
    return new CsvImportPlan(duckDb, null, csv, Settings.PASS_THROUGH, Columns.NONE, null);
  }

  static CsvImportPlan planned(
      DuckDbCsv duckDb, List<String> headers, Settings settings, Columns columns) {
    return new CsvImportPlan(duckDb, headers, null, settings, columns, null);
  }

  /** A file the import cannot read as its own; nothing of it is imported. */
  static CsvImportPlan refused(DuckDbCsv duckDb, String reason) {
    return new CsvImportPlan(duckDb, null, null, Settings.PASS_THROUGH, Columns.NONE, reason);
  }

  /** Why the file is not imported at all, or null when it is. */
  public String refusal() {
    return refusal;
  }

  public boolean isPlanned() {
    return passThroughCsv == null && refusal == null;
  }

  /** Whether absent columns were filled, and unchanged rows found, from the stored state. */
  public boolean hasCurrentState() {
    return settings.hasCurrentState();
  }

  /** The rows that change something, that the catalog matches at most once, and that fit. */
  public String csvToImport() throws IOException, SQLException {
    return isPlanned()
        ? writeCsv(
            duckDb,
            String.format(
                "SELECT %s FROM %s%s ORDER BY %s", PLAN_COLUMNS, PLAN, importFilter(), ROW),
            headers,
            headers.size())
        : passThroughCsv;
  }

  private String importFilter() {
    return String.format(" WHERE %s = 0 AND %s = 0", AMBIGUOUS, OVERFLOW)
        + (settings.skipUnchanged() ? " AND NOT " + UNCHANGED : "");
  }

  /** The columns the file lacks and the plan filled: from the export, or for some rows blanks. */
  public List<String> blankedColumns() {
    return columns.blanked();
  }

  /** The file's headers that match no column the import expects: their values are not imported. */
  public List<String> unclaimedHeaders() {
    return columns.unclaimed();
  }

  /**
   * The record numbers, in {@link #csvToImport} with its header as record 1, of the rows the export
   * does not hold and whose absent columns are therefore blank: such a row may create an entity,
   * but would clear those columns of an existing one.
   */
  public Set<Long> blankedRecords() throws IOException, SQLException {
    Set<Long> records = new HashSet<>();
    if (isPlanned() && !columns.blanked().isEmpty()) {
      long[] record = {1};
      duckDb.forEachRow(
          String.format("SELECT %s FROM %s%s ORDER BY %s", BLANKED, PLAN, importFilter(), ROW),
          row -> {
            record[0]++;
            if (Boolean.parseBoolean(row.getFirst())) {
              records.add(record[0]);
            }
          });
    }
    return records;
  }

  public int unchangedRows() throws SQLException {
    return settings.skipUnchanged()
        ? duckDb.queryInt(String.format("SELECT count(*) FROM %s WHERE %s", PLAN, UNCHANGED))
        : 0;
  }

  /** Rows failed because the catalog holds their key more than once. */
  public int ambiguousRows() throws SQLException {
    return isPlanned()
        ? duckDb.queryInt(String.format("SELECT count(*) FROM %s WHERE %s > 0", PLAN, AMBIGUOUS))
        : 0;
  }

  /** Rows failed because they have more values than the header has columns. */
  public int overflowingRows() throws SQLException {
    return isPlanned()
        ? duckDb.queryInt(String.format("SELECT count(*) FROM %s WHERE %s > 0", PLAN, OVERFLOW))
        : 0;
  }

  /** Rows failed before the pipeline: ambiguous, or longer than the header, counted once. */
  public int failedRows() throws SQLException {
    return isPlanned()
        ? duckDb.queryInt(
            String.format(
                "SELECT count(*) FROM %s WHERE %s > 0 OR %s > 0", PLAN, AMBIGUOUS, OVERFLOW))
        : 0;
  }

  /** Rows kept out of the pipeline: unchanged, or failed. */
  public int skippedRows() throws SQLException {
    return unchangedRows() + failedRows();
  }

  public int totalRows() throws SQLException {
    return isPlanned() ? duckDb.queryInt("SELECT count(*) FROM " + PLAN) : 0;
  }

  /**
   * Adds the skipped rows back into {@code result}: unchanged rows as successful, the rows failed
   * before the pipeline as failed. Every row's result is put back in file order, as the pipeline
   * reports some rows when it reads them and others when their batch is written.
   */
  public CsvImportResult mergeResults(CsvImportResult result) throws IOException, SQLException {
    int unchanged = unchangedRows();
    int failed = failedRows();
    boolean mergeable =
        isPlanned()
            && result.getStatus() != ApiStatus.ABORTED
            && result.getImportResultsCsv() != null;
    if (mergeable) {
      result
          .withImportResultsCsv(mergeResultsCsv(result.getImportResultsCsv()))
          .withNumberOfRowsProcessed(result.getNumberOfRowsProcessed() + unchanged + failed)
          .withNumberOfRowsPassed(result.getNumberOfRowsPassed() + unchanged)
          .withNumberOfRowsFailed(result.getNumberOfRowsFailed() + failed);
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
          String.format(
              "SELECT %s, %s, %s, %s FROM %s ORDER BY %s",
              UNCHANGED, AMBIGUOUS, OVERFLOW, PLAN_COLUMNS, PLAN, ROW);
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

  private void printMergedRow(
      CSVPrinter printer, List<String> row, Map<String, Deque<List<String>>> resultsByRow)
      throws IOException {
    List<String> cells = row.subList(3, row.size());
    int matches = Integer.parseInt(row.get(1));
    int values = Integer.parseInt(row.get(2));
    if (values > 0) {
      printer.printRecord(withStatus(IMPORT_FAILED, overflowDetails(values), cells));
    } else if (settings.skipUnchanged() && Boolean.parseBoolean(row.getFirst())) {
      // Equal to the catalog and kept out of the pipeline. Without skipping, the row went
      // through the pipeline like any other, and its own result follows below.
      printer.printRecord(withStatus(IMPORT_SUCCESS, ENTITY_UNCHANGED, cells));
    } else if (matches > 0) {
      printer.printRecord(withStatus(IMPORT_FAILED, settings.ambiguity().details(matches), cells));
    } else {
      Deque<List<String>> results = resultsByRow.get(contentKey(cells));
      if (results != null && !results.isEmpty()) {
        printer.printRecord(results.poll());
      }
    }
  }

  private String overflowDetails(int values) {
    return EntityCsv.invalidFieldCount(settings.headerColumns(), values)
        + "; quote any value that contains the separator";
  }

  private static List<String> withStatus(String status, String details, List<String> cells) {
    List<String> row = new ArrayList<>(List.of(status, details));
    row.addAll(cells.stream().map(CsvUtil::restoreFormula).toList());
    return row;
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

  // Cells past the width go only when empty: a value there stays, so a pass-through row the
  // pipeline cannot place fails there instead of losing it.
  private static List<String> fitToWidth(List<String> row, int width) {
    int end = row.size();
    while (end > width && row.get(end - 1).isEmpty()) {
      end--;
    }
    List<String> fitted = new ArrayList<>(row.subList(0, end));
    while (fitted.size() < width) {
      fitted.add("");
    }
    return fitted;
  }
}
