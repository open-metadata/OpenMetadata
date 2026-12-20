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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.Entity;

class EntityCsvImportLoopTest {
  private static final List<CsvHeader> HEADERS =
      List.of(
          new CsvHeader().withName("name").withRequired(true),
          new CsvHeader().withName(EntityCsv.FIELD_ENTITY_TYPE).withRequired(false),
          new CsvHeader().withName(EntityCsv.FIELD_FULLY_QUALIFIED_NAME).withRequired(false));

  @Test
  void aRowThatFlagsAbortedMidRunStillGetsResultsAndAFinalStatus() throws IOException {
    final CsvImportResult result = new LoopCsv().importCsv(csv("ok1", "aborted", "ok2"), true);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    assertEquals(3, result.getNumberOfRowsProcessed());
    assertEquals(2, result.getNumberOfRowsPassed());
    assertEquals(1, result.getNumberOfRowsFailed());
    assertNotNull(result.getImportResultsCsv());
    assertEquals(4, result.getImportResultsCsv().strip().split("\r?\n").length);
  }

  @Test
  void anInvalidHeaderAbortsWithoutResults() throws IOException {
    final CsvImportResult result = new LoopCsv().importCsv("wrong,header,row\nok1,,\n", true);

    assertEquals(ApiStatus.ABORTED, result.getStatus());
    assertNotNull(result.getAbortReason());
    assertNull(result.getImportResultsCsv());
  }

  @Test
  void eachRecordIsProcessedOnceHoweverManyFailuresItReports() throws IOException {
    final CsvImportResult result = new LoopCsv().importCsv(csv("twice", "ok1"), true);

    assertEquals(2, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
  }

  @Test
  void aRowNoHandlerReportsStillCountsAsProcessed() throws IOException {
    final CsvImportResult result = new LoopCsv().importCsv(csv("skipped", "ok1"), true);

    assertEquals(2, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
  }

  @Test
  void anImporterThatReadsEveryRowInOneCallSeesTheRunningRowCount() throws IOException {
    final LoopCsv importer = new LoopCsv();
    importer.readsAllRows = true;

    importer.importCsv(csv("ok1", "ok2", "ok3"), false);

    assertEquals(3, importer.rowsProcessedAfterLastRead);
  }

  @Test
  void cancelTakesEffectOnlyAfterTheBatchIsWrittenAndIndexed() {
    final LoopCsv importer = new LoopCsv();
    final String[] rows =
        IntStream.range(0, EntityCsv.DEFAULT_BATCH_SIZE + 5)
            .mapToObj(i -> "ok" + i)
            .toArray(String[]::new);
    final List<Integer> indexedAtCancel = new ArrayList<>();
    final CsvImportProgressCallback cancelAfterFirstBatch =
        new CsvImportProgressCallback() {
          @Override
          public void onProgress(int rowsProcessed, int totalRows, int batchNumber, String msg) {}

          @Override
          public void checkpoint() {
            indexedAtCancel.add(importer.indexed.size());
            throw new CancellationException("cancelled by user");
          }
        };

    assertThrows(
        CancellationException.class,
        () -> importer.importCsv(csv(rows), true, cancelAfterFirstBatch));
    assertEquals(List.of(EntityCsv.DEFAULT_BATCH_SIZE), indexedAtCancel);
  }

  private static String csv(final String... names) {
    final StringBuilder csv = new StringBuilder("name*,entityType,fullyQualifiedName\n");
    for (String name : names) {
      csv.append(name).append(",databaseSchema,svc.db.").append(name).append('\n');
    }
    return csv.toString();
  }

  /** Mirrors the shapes real importers use: TestCaseCsv's ABORTED row flag and read-every-row loop, double failures, a row no branch handles. */
  private static final class LoopCsv extends EntityCsv<EntityInterface<?>> {
    private final List<String> indexed = new ArrayList<>();
    private boolean readsAllRows;
    private Integer rowsProcessedAfterLastRead;

    LoopCsv() {
      super(Entity.TABLE, HEADERS, "admin");
    }

    @Override
    protected boolean checksRowWrites() {
      return false;
    }

    @Override
    protected void createEntity(final CSVPrinter printer, final List<CSVRecord> records)
        throws IOException {
      if (readsAllRows) {
        while (recordIndex < records.size()) {
          importSuccess(printer, getNextRecord(printer, records), "created");
        }
        rowsProcessedAfterLastRead = importResult.getNumberOfRowsProcessed();
        return;
      }
      final CSVRecord row = getNextRecord(printer, records);
      switch (row.get(0)) {
        case "aborted" -> {
          importFailure(printer, "test suite unavailable", row);
          importResult.withStatus(ApiStatus.ABORTED);
        }
        case "twice" -> {
          importFailure(printer, "unknown owner", row);
          importFailure(printer, "bad custom property", row);
        }
        case "skipped" -> {}
        default -> {
          importSuccess(printer, row, "created");
          pendingSearchIndexUpdates.add(ImportedEntity.readNow(new Table().withName(row.get(0))));
        }
      }
    }

    @Override
    protected void flushPendingSearchIndexUpdates() {
      pendingSearchIndexUpdates.forEach(imported -> indexed.add(imported.entity().getName()));
      pendingSearchIndexUpdates.clear();
    }

    @Override
    protected void addRecord(final CsvFile csvFile, final EntityInterface<?> entity) {}
  }
}
