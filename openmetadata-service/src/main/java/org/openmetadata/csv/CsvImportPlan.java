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
import static org.openmetadata.csv.EntityCsv.IMPORT_FAILED;
import static org.openmetadata.csv.EntityCsv.IMPORT_STATUS_DETAILS;
import static org.openmetadata.csv.EntityCsv.IMPORT_STATUS_HEADER;
import static org.openmetadata.csv.EntityCsv.IMPORT_SUCCESS;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The outcome of {@link CsvImportPlanner}: the canonical CSV to run through the pipeline, and the
 * rows it left out: unchanged, matching more than one catalog entry, or longer than the header.
 * {@link #mergeResults}
 * puts those rows back, in file order, so the import result still has one row per uploaded row.
 */
public final class CsvImportPlan {
  private static final String RECORD_SEPARATOR = "\r\n";
  private static final int FAILED_STATUS_LENGTH = 256;
  private static final String UNNAMED_ROW = "\u0000row ";
  private static final String STORED_PROCEDURE = "storedProcedure";

  private final List<Row> rows;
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
   *
   * @param treeColumn the output column holding each row's fully qualified name when the import's
   *     rows form a hierarchy (keyed by entityType and fullyQualifiedName), so they are imported in
   *     tree order; -1 otherwise
   * @param treeTypeColumn the output column holding each row's entityType in such an import, or -1
   */
  record Settings(
      boolean skipUnchanged,
      boolean hasCurrentState,
      Ambiguity ambiguity,
      int headerColumns,
      int treeColumn,
      int treeTypeColumn) {
    static final Settings PASS_THROUGH = new Settings(false, false, Ambiguity.NONE, 0, -1, -1);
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

  /**
   * One uploaded row below the header, in file order. Its values are held as one CSV line, the one
   * the pipeline is given: a row of separate strings would cost several times its bytes in the heap
   * for every row of the file, for the whole import.
   *
   * @param unchanged every value equals the stored one
   * @param ambiguous how many catalog entries its key matches, when more than one; else 0
   * @param overflow how many values it has, when more than the header names; else 0
   * @param blanked the export does not hold it, so its absent columns are blank
   * @param line its values in the output headers' order, as {@link #encode} writes them
   */
  record Row(boolean unchanged, int ambiguous, int overflow, boolean blanked, String line) {
    boolean failsFirst() {
      return ambiguous > 0 || overflow > 0;
    }

    List<String> cells() {
      return decode(line);
    }
  }

  private CsvImportPlan(
      List<Row> rows,
      List<String> headers,
      String passThroughCsv,
      Settings settings,
      Columns columns,
      String refusal) {
    this.rows = rows == null ? List.of() : List.copyOf(rows);
    this.headers = headers == null ? List.of() : List.copyOf(headers);
    this.passThroughCsv = passThroughCsv;
    this.settings = settings;
    this.columns = columns;
    this.refusal = refusal;
  }

  static CsvImportPlan passThrough(String csv) {
    return new CsvImportPlan(null, null, csv, Settings.PASS_THROUGH, Columns.NONE, null);
  }

  static CsvImportPlan planned(
      List<Row> rows, List<String> headers, Settings settings, Columns columns) {
    return new CsvImportPlan(rows, headers, null, settings, columns, null);
  }

  /** A file the import cannot read as its own; nothing of it is imported. */
  static CsvImportPlan refused(String reason) {
    return new CsvImportPlan(null, null, null, Settings.PASS_THROUGH, Columns.NONE, reason);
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
  public String csvToImport() throws IOException {
    String csv = passThroughCsv;
    if (isPlanned()) {
      List<Row> toImport = rowsToImport();
      String header = encode(headers);
      int length = header.length() + RECORD_SEPARATOR.length();
      for (Row row : toImport) {
        length += row.line().length() + RECORD_SEPARATOR.length();
      }
      StringBuilder lines = new StringBuilder(length).append(header).append(RECORD_SEPARATOR);
      toImport.forEach(row -> lines.append(row.line()).append(RECORD_SEPARATOR));
      csv = lines.toString();
    }
    return csv;
  }

  /**
   * The rows to import, in the order the pipeline is given them. A hierarchy's rows go in tree
   * order: each entity before its descendants, siblings in the order the file first names them, and
   * rows of one name in file order, so a table's rows are adjacent however the file is sorted. A
   * file sorted in a spreadsheet scatters a table's column rows, and the pipeline patches a table
   * once per batch that holds one of its rows; in tree order it patches each table once
   * (ADR:2026-12-03-csv-column-rows-patch-each-table-once-and-index-in-bulk). A file in export
   * order keeps its order, except that a stored procedure named like a table follows that table's
   * rows. The blanked-row numbers count rows in this order, and {@link #mergeResults} puts results
   * back in file order by their values.
   */
  private List<Row> rowsToImport() {
    List<Row> toImport =
        rows.stream()
            .filter(row -> !row.failsFirst())
            .filter(row -> !(settings.skipUnchanged() && row.unchanged()))
            .toList();
    return settings.treeColumn() < 0
        ? toImport
        : inTreeOrder(toImport, settings.treeColumn(), settings.treeTypeColumn());
  }

  /**
   * {@code rows} in tree order by the fully qualified name at {@code fqnColumn}. Each row is placed
   * by where the file first names each of its ancestors and itself, so a parent, named first by
   * itself or by any of its descendants, comes before all of them. A stored procedure, which has no
   * rows below it, can share its name with a table in its schema; it follows that table's rows, so
   * the importer finds the table's rows together and not under the procedure's name.
   */
  static List<Row> inTreeOrder(List<Row> rows, int fqnColumn, int typeColumn) {
    List<List<String>> paths = new ArrayList<>(rows.size());
    Map<List<String>, Integer> firstNamed = new HashMap<>();
    for (int i = 0; i < rows.size(); i++) {
      List<String> path = treePath(rows.get(i), fqnColumn, i);
      paths.add(path);
      for (int depth = 1; depth <= path.size(); depth++) {
        firstNamed.putIfAbsent(List.copyOf(path.subList(0, depth)), i);
      }
    }
    List<int[]> places = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      List<String> path = paths.get(i);
      boolean followsItsName = isStoredProcedure(rows.get(i), typeColumn);
      int[] place = new int[path.size() + (followsItsName ? 1 : 0)];
      for (int depth = 1; depth <= path.size(); depth++) {
        place[depth - 1] = firstNamed.get(path.subList(0, depth));
      }
      if (followsItsName) {
        place[path.size()] = Integer.MAX_VALUE;
      }
      places.add(place);
    }
    // A stable sort: rows that share a place keep their file order.
    List<Integer> order = new ArrayList<>(IntStream.range(0, rows.size()).boxed().toList());
    order.sort((a, b) -> Arrays.compare(places.get(a), places.get(b)));
    return order.stream().map(rows::get).toList();
  }

  private static boolean isStoredProcedure(Row row, int typeColumn) {
    return typeColumn >= 0
        && STORED_PROCEDURE.equalsIgnoreCase(CsvRows.valueOf(row.cells(), typeColumn));
  }

  // A row with no name it can be placed by stays a root of its own, at its place in the file.
  private static List<String> treePath(Row row, int fqnColumn, int index) {
    String fqn = CsvRows.valueOf(row.cells(), fqnColumn);
    List<String> path;
    try {
      path = fqn.isBlank() ? List.of() : List.of(FullyQualifiedName.split(fqn));
    } catch (RuntimeException e) {
      path = List.of(fqn);
    }
    return path.isEmpty() ? List.of(UNNAMED_ROW + index) : path;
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
  public Set<Long> blankedRecords() {
    Set<Long> records = new HashSet<>();
    if (isPlanned() && !columns.blanked().isEmpty()) {
      long record = 1;
      for (Row row : rowsToImport()) {
        record++;
        if (row.blanked()) {
          records.add(record);
        }
      }
    }
    return records;
  }

  public int unchangedRows() {
    return settings.skipUnchanged() ? (int) rows.stream().filter(Row::unchanged).count() : 0;
  }

  /** Rows failed because the catalog holds their key more than once. */
  public int ambiguousRows() {
    return (int) rows.stream().filter(row -> row.ambiguous() > 0).count();
  }

  /** Rows failed because they have more values than the header has columns. */
  public int overflowingRows() {
    return (int) rows.stream().filter(row -> row.overflow() > 0).count();
  }

  /** Rows failed before the pipeline: ambiguous, or longer than the header, counted once. */
  public int failedRows() {
    return (int) rows.stream().filter(Row::failsFirst).count();
  }

  /** Rows kept out of the pipeline: unchanged, or failed. */
  public int skippedRows() {
    return unchangedRows() + failedRows();
  }

  public int totalRows() {
    return rows.size();
  }

  /**
   * Adds the skipped rows back into {@code result}: unchanged rows as successful, the rows failed
   * before the pipeline as failed. Every row's result is put back in file order, as the pipeline
   * reports some rows when it reads them and others when their batch is written.
   */
  public CsvImportResult mergeResults(CsvImportResult result) throws IOException {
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

  private String mergeResultsCsv(String pipelineCsv) throws IOException {
    PipelineResults results = PipelineResults.read(pipelineCsv);
    StringBuilder merged = new StringBuilder(pipelineCsv.length() + skippedLength());
    appendLine(merged, results.header() == null ? encode(resultHeader()) : results.header());
    for (Row row : rows) {
      String line = mergedLine(row, results);
      if (line != null) {
        appendLine(merged, line);
      }
    }
    results.unmatched().forEach(line -> appendLine(merged, line));
    return merged.toString();
  }

  private List<String> resultHeader() {
    List<String> header = new ArrayList<>(List.of(IMPORT_STATUS_HEADER, IMPORT_STATUS_DETAILS));
    header.addAll(headers);
    return header;
  }

  // Room for the rows the pipeline did not see and their status, so the merged CSV rarely regrows:
  // an unchanged row's status is short, a failed row's names the field and how to fix it.
  private int skippedLength() {
    int unchangedStatus = IMPORT_SUCCESS.length() + ENTITY_UNCHANGED.length() + 4;
    int length = 0;
    for (Row row : rows) {
      if (row.failsFirst()) {
        length += row.line().length() + FAILED_STATUS_LENGTH;
      } else if (settings.skipUnchanged() && row.unchanged()) {
        length += row.line().length() + unchangedStatus;
      }
    }
    return length;
  }

  private static void appendLine(StringBuilder csv, String line) {
    csv.append(line).append(RECORD_SEPARATOR);
  }

  /**
   * The pipeline's result rows, each as its CSV line, by the values it echoes. The pipeline reports
   * some rows when it reads them and others when their batch is written, so they are put back in
   * file order by matching their values.
   */
  private record PipelineResults(String header, Map<String, Deque<String>> byContent) {
    static PipelineResults read(String csv) throws IOException {
      String header = null;
      Map<String, Deque<String>> byContent = new LinkedHashMap<>();
      try (CSVParser parser = CSVFormat.DEFAULT.parse(new StringReader(csv))) {
        for (CSVRecord csvRecord : parser) {
          List<String> cells = csvRecord.toList();
          String line = encode(cells);
          if (header == null) {
            header = line;
          } else {
            byContent
                .computeIfAbsent(
                    contentKey(cells.subList(Math.min(2, cells.size()), cells.size())),
                    key -> new ArrayDeque<>(1))
                .add(line);
          }
        }
      }
      return new PipelineResults(header, byContent);
    }

    String poll(String contentKey) {
      Deque<String> results = byContent.get(contentKey);
      return results == null ? null : results.poll();
    }

    List<String> unmatched() {
      return byContent.values().stream().flatMap(Deque::stream).toList();
    }
  }

  private String mergedLine(Row row, PipelineResults results) throws IOException {
    int matches = row.ambiguous();
    int values = row.overflow();
    String line;
    if (values > 0) {
      line = encode(withStatus(IMPORT_FAILED, overflowDetails(values), row.cells()));
    } else if (settings.skipUnchanged() && row.unchanged()) {
      // Equal to the catalog and kept out of the pipeline. Without skipping, the row went
      // through the pipeline like any other, and its own result follows below.
      line = encode(withStatus(IMPORT_SUCCESS, ENTITY_UNCHANGED, row.cells()));
    } else if (matches > 0) {
      line = encode(withStatus(IMPORT_FAILED, settings.ambiguity().details(matches), row.cells()));
    } else {
      line = results.poll(contentKey(row.cells()));
    }
    return line;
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
  private static String contentKey(List<String> cells) throws IOException {
    return encode(cells.stream().map(CsvUtil::restoreFormula).toList());
  }

  /** {@code cells} as one CSV record, without its line break, as Commons CSV writes it. */
  static String encode(List<String> cells) throws IOException {
    StringBuilder line = new StringBuilder();
    CSVFormat.DEFAULT.printRecord(line, cells.toArray());
    line.setLength(line.length() - RECORD_SEPARATOR.length());
    return line.toString();
  }

  /**
   * The cells of a line {@link #encode} wrote: comma-separated, a quoted value with its quotes
   * doubled. Only lines this class wrote are decoded, so the format is the one it writes.
   */
  static List<String> decode(String line) {
    List<String> cells = new ArrayList<>();
    StringBuilder value = new StringBuilder();
    int at = 0;
    boolean more = true;
    while (more) {
      value.setLength(0);
      if (at < line.length() && line.charAt(at) == '"') {
        at = quotedValue(line, at + 1, value);
      } else {
        while (at < line.length() && line.charAt(at) != ',') {
          value.append(line.charAt(at++));
        }
      }
      cells.add(value.toString());
      more = at < line.length();
      at++;
    }
    return cells;
  }

  // Reads a quoted value from just past its opening quote; returns the position after its closing
  // quote.
  private static int quotedValue(String line, int start, StringBuilder value) {
    int at = start;
    boolean closed = false;
    while (at < line.length() && !closed) {
      char character = line.charAt(at++);
      if (character != '"') {
        value.append(character);
      } else if (at < line.length() && line.charAt(at) == '"') {
        value.append('"');
        at++;
      } else {
        closed = true;
      }
    }
    return at;
  }

  // Cells past the width go only when empty: a value there stays, so a pass-through row the
  // pipeline cannot place fails there instead of losing it.
  static List<String> fitToWidth(List<String> row, int width) {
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
