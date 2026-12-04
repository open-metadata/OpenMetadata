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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.csv.CsvImportPlan;
import org.openmetadata.csv.CsvImportPlanner;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.csv.CsvLayouts;
import org.openmetadata.csv.DuckDbCsv;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.jdbi3.EntityRepository;

/**
 * Runs one CSV import. DuckDB reads the upload in whatever dialect it arrived in, maps its headers
 * onto the importer's, and compares it with the target's current export; the {@link
 * org.openmetadata.csv.EntityCsv} pipeline then handles only the rows that change something, and
 * the rest come back in the result as unchanged.
 *
 * <p>The importer's own export is the header template: an importer validates the layout its export
 * writes, which is not always the layout its documentation type suggests (a table import is
 * "recursive" in the UI but takes the non-recursive table layout). With no export to compare
 * against, the upload is only re-delimited, never re-mapped.
 */
@Slf4j
public final class CsvImportRunner {
  // The ignored headers a progress message lists; it is stored in a column of limited size.
  private static final int MESSAGE_HEADERS = 10;
  private final EntityRepository<?> repository;
  private final Request request;

  /**
   * @param skipUnchanged whether rows equal to the catalog skip the pipeline. A skipped row is never
   *     authorized, so callers allow it only for an admin, whom no row check can refuse; for anyone
   *     else an unchanged row they may not edit must still be refused, and "unchanged" against
   *     "refused" would tell them which of their guesses match the catalog.
   * @param readsCurrentState whether the importer passed the target's export check. The import
   *     fills absent columns from that export and echoes them in its result, so without the check
   *     it would show what the export refuses (a user export's emails); it is then not read, and the
   *     upload is imported as written.
   */
  public record Request(
      String targetFqn,
      String user,
      boolean dryRun,
      boolean recursive,
      String versioningEntityType,
      boolean skipUnchanged,
      boolean readsCurrentState) {}

  /**
   * @param skippedRows rows the plan kept out of the pipeline, unchanged or ambiguous: counted in
   *     the result as processed, though they wrote nothing
   */
  public record Outcome(CsvImportResult result, int skippedRows) {}

  /** The uploaded CSV, which may be too large to hold as a string twice. */
  public interface Upload {
    void copyTo(Path file) throws IOException;

    String read() throws IOException;

    static Upload of(String csv) {
      return new Upload() {
        @Override
        public void copyTo(Path file) throws IOException {
          Files.writeString(file, csv == null ? "" : csv);
        }

        @Override
        public String read() {
          return csv;
        }
      };
    }
  }

  public CsvImportRunner(EntityRepository<?> repository, Request request) {
    this.repository = repository;
    this.request = request;
  }

  public Outcome run(Upload upload, CsvImportProgressCallback callback) throws IOException {
    Outcome outcome;
    try (DuckDbCsv duckDb = DuckDbCsv.open()) {
      outcome = runPlanned(duckDb, upload, callback);
    } catch (DuckDbCsv.UnavailableException e) {
      LOG.warn("DuckDB is unavailable; importing the CSV as uploaded", e);
      outcome = new Outcome(importRows(upload.read(), callback), 0);
    } catch (SQLException e) {
      throw new IOException("Failed to read the uploaded CSV: " + e.getMessage(), e);
    }
    return outcome;
  }

  private Outcome runPlanned(DuckDbCsv duckDb, Upload upload, CsvImportProgressCallback callback)
      throws IOException, SQLException {
    Path file = duckDb.newFile("upload");
    upload.copyTo(file);
    report(callback, 0, 0, "Comparing the file with the catalog.");
    String export = currentExport();
    CsvImportPlan plan =
        CsvImportPlanner.plan(
            duckDb,
            new CsvImportPlanner.Request(
                file,
                export == null ? List.of() : headerOf(export),
                export == null ? null : () -> export,
                request.skipUnchanged(),
                new CsvImportPlanner.Importer(
                    repository.getCsvKeyHeaders(request.recursive()),
                    repository.getCsvUpdatableHeadersByRowType()),
                CsvLayouts.all()));
    Outcome outcome;
    if (plan.refusal() == null) {
      int skipped = plan.skippedRows();
      report(callback, 0, plan.totalRows() - skipped, planMessage(plan));
      CsvImportResult result = importRows(plan.csvToImport(), withBlankedRows(callback, plan));
      outcome = new Outcome(plan.mergeResults(result), skipped);
    } else {
      outcome = new Outcome(refused(plan.refusal()), 0);
    }
    return outcome;
  }

  // Counted as the pipeline counts a header it refuses: the header is the one row, and it failed.
  private CsvImportResult refused(String reason) {
    return new CsvImportResult()
        .withDryRun(request.dryRun())
        .withStatus(ApiStatus.ABORTED)
        .withAbortReason(reason)
        .withNumberOfRowsProcessed(1)
        .withNumberOfRowsPassed(0)
        .withNumberOfRowsFailed(1);
  }

  /** Tells the importer which rows the plan left blank, so it fails one that names an entity. */
  private static CsvImportProgressCallback withBlankedRows(
      CsvImportProgressCallback callback, CsvImportPlan plan) throws IOException, SQLException {
    Set<Long> records = plan.blankedRecords();
    List<String> columns = plan.blankedColumns();
    return records.isEmpty()
        ? callback
        : new CsvImportProgressCallback() {
          @Override
          public void onProgress(
              int rowsProcessed, int totalRows, int batchNumber, String message) {
            if (callback != null) {
              callback.onProgress(rowsProcessed, totalRows, batchNumber, message);
            }
          }

          @Override
          public void checkpoint() {
            if (callback != null) {
              callback.checkpoint();
            }
          }

          @Override
          public List<String> blankedColumns(long recordNumber) {
            return records.contains(recordNumber) ? columns : List.of();
          }
        };
  }

  // Without the export the import still runs, only without skipping or filling columns.
  private String currentExport() {
    String export = null;
    try {
      export =
          request.readsCurrentState()
              ? repository.exportToCsv(request.targetFqn(), request.user(), request.recursive())
              : null;
    } catch (IOException | RuntimeException e) {
      LOG.info(
          "No export of {} to compare a CSV import with: {}", request.targetFqn(), e.getMessage());
    }
    return export;
  }

  private static List<String> headerOf(String export) throws IOException {
    Iterator<CSVRecord> records = CSVFormat.DEFAULT.parse(new StringReader(export)).iterator();
    return records.hasNext() ? records.next().toList() : List.of();
  }

  private static String planMessage(CsvImportPlan plan) throws SQLException {
    int failed = plan.failedRows();
    String failedNote =
        failed > 0
            ? String.format(
                " %d fail first: they match more than one catalog entry, or have more values than"
                    + " the header has columns.",
                failed)
            : "";
    List<String> unclaimed = plan.unclaimedHeaders();
    String more =
        unclaimed.size() > MESSAGE_HEADERS
            ? String.format(" and %d more", unclaimed.size() - MESSAGE_HEADERS)
            : "";
    String unclaimedNote =
        unclaimed.isEmpty()
            ? ""
            : String.format(
                " Not imported, as the import has no column with these headers: %s%s.",
                String.join(
                    ", ", unclaimed.subList(0, Math.min(MESSAGE_HEADERS, unclaimed.size()))),
                more);
    return String.format(
        "%d of %d rows already match the catalog and are skipped; importing %d.%s%s",
        plan.unchangedRows(),
        plan.totalRows(),
        plan.totalRows() - plan.skippedRows(),
        failedNote,
        unclaimedNote);
  }

  private CsvImportResult importRows(String csv, CsvImportProgressCallback callback)
      throws IOException {
    return nullOrEmpty(request.versioningEntityType())
        ? repository.importFromCsv(
            request.targetFqn(),
            csv,
            request.dryRun(),
            request.user(),
            request.recursive(),
            callback)
        : repository.importFromCsv(
            request.targetFqn(),
            csv,
            request.dryRun(),
            request.user(),
            request.recursive(),
            request.versioningEntityType(),
            callback);
  }

  private static void report(
      CsvImportProgressCallback callback, int processed, int total, String message) {
    if (callback != null) {
      callback.onProgress(processed, total, 0, message);
    }
  }
}
