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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response.Status;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.csv.CsvJobCancelledException;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/** Column rows of a recursive import, written as table PATCHes in batches. */
class EntityCsvTableBatchTest {
  private static final List<CsvHeader> RECURSIVE_LAYOUT =
      EntityCsv.getCsvDocumentation(Entity.DATABASE_SERVICE, true).getHeaders();
  private static final String SCHEMA = "svc.db.sch";

  private final Map<String, Table> storedTables = new HashMap<>();
  private final List<UUID> patchedTables = new ArrayList<>();
  private final List<String> searchWritesRunInline = new ArrayList<>();
  private final List<EntityInterface<?>> bulkIndexed = new ArrayList<>();

  @AfterEach
  void closeScope() {
    SearchRepository.clearSearchWriteDeferred();
  }

  @Test
  void aTableWhoseRowsCrossTheBatchSizeIsPatchedOnceAndIndexedInBulk() throws IOException {
    Table orders = store("orders", 150);
    Table items = store("items", 30);
    String csv = csvEditing(orders, items);

    CsvImportResult result;
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubCatalog(entity);
      result = new ColumnRowsCsv().importCsv(csv, false);
    }

    assertEquals(List.of(orders.getId(), items.getId()), patchedTables);
    assertTrue(searchWritesRunInline.isEmpty(), "no table document was rewritten on its own");
    assertEquals(
        Set.of(orders.getId(), items.getId()),
        bulkIndexed.stream().map(EntityInterface::getId).collect(Collectors.toSet()));
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(180, result.getNumberOfRowsPassed());
  }

  @Test
  void columnRowsEqualToTheStoredColumnsSendNoPatch() throws IOException {
    // As a non-admin's import sends them: rows not skipped, the cells the export wrote, blanks
    // where the column has no display name or type display.
    Table orders = store("orders", 20);
    String csv = csvEditing(orders).replace(",edited,", ",stored,");

    CsvImportResult result;
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubCatalog(entity);
      result = new ColumnRowsCsv().importCsv(csv, false);
    }

    assertTrue(patchedTables.isEmpty(), "a table its rows do not change is not patched");
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(20, result.getNumberOfRowsPassed());
  }

  @Test
  void aDryRunOfColumnRowsEqualToTheStoredColumnsPreviewsNoPatch() throws IOException {
    Table orders = store("orders", 20);
    String csv = csvEditing(orders).replace(",edited,", ",stored,");

    CsvImportResult result;
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubCatalog(entity);
      result = new ColumnRowsCsv().importCsv(csv, true);
    }

    assertTrue(patchedTables.isEmpty());
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(20, result.getNumberOfRowsPassed());
  }

  @Test
  void anImportOfParsedRecordsStopsWhenItsJobIsCancelled() throws IOException {
    Table orders = store("orders", 3);
    ColumnRowsCsv importer = new ColumnRowsCsv();
    List<CSVRecord> records = importer.parse(csvEditing(orders));
    CsvImportProgressCallback cancelled =
        new CsvImportProgressCallback() {
          @Override
          public void onProgress(int rowsProcessed, int totalRows, int batch, String message) {}

          @Override
          public void checkpoint() {
            throw new CsvJobCancelledException("42");
          }
        };

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubCatalog(entity);
      assertThrows(
          CsvJobCancelledException.class, () -> importer.importCsv(records, false, cancelled));
    }

    assertTrue(patchedTables.isEmpty());
  }

  @Test
  void aCancelledImportStillIndexesAndAnnouncesWhatItHadWritten() throws IOException {
    Table orders = store("orders", 3);
    WrittenThenCancelledCsv importer = new WrittenThenCancelledCsv(orders);
    List<CSVRecord> records = importer.parse(csvEditing(orders));
    CsvImportProgressCallback cancelOnSecondRow =
        new CsvImportProgressCallback() {
          private int checkpoints;

          @Override
          public void onProgress(int rowsProcessed, int totalRows, int batch, String message) {}

          @Override
          public void checkpoint() {
            if (++checkpoints == 2) {
              throw new CsvJobCancelledException("42");
            }
          }
        };

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      stubCatalog(entity);
      assertThrows(
          CsvJobCancelledException.class,
          () -> importer.importCsv(records, false, cancelOnSecondRow));
    }

    assertEquals(
        List.of(orders.getId()), bulkIndexed.stream().map(EntityInterface::getId).toList());
    assertTrue(importer.changeEventsLeft().isEmpty(), "the written entity's event went out");
  }

  private void stubCatalog(MockedStatic<Entity> entity) {
    TableRepository tables = mock(TableRepository.class);
    when(tables.patch(isNull(), any(UUID.class), eq("admin"), any(JsonPatch.class)))
        .thenAnswer(invocation -> storedPatch(invocation.getArgument(1)));
    SearchRepository search = mock(SearchRepository.class);
    doAnswer(invocation -> bulkIndexed.addAll(invocation.getArgument(0)))
        .when(search)
        .updateEntitiesBulk(anyList());
    DatabaseSchema schema =
        new DatabaseSchema()
            .withId(UUID.randomUUID())
            .withName("sch")
            .withFullyQualifiedName(SCHEMA);

    entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tables);
    entity.when(Entity::getSearchRepository).thenReturn(search);
    entity
        .when(
            () ->
                Entity.getEntityByName(
                    eq(Entity.DATABASE_SCHEMA), eq(SCHEMA), anyString(), any(Include.class)))
        .thenReturn(schema);
    entity
        .when(
            () ->
                Entity.getEntityByName(
                    eq(Entity.TABLE), anyString(), anyString(), any(Include.class)))
        .thenAnswer(
            invocation ->
                JsonUtils.deepCopy(
                    storedTables.get(invocation.<String>getArgument(1)), Table.class));
  }

  // A stored PATCH rewrites its table's search document, as the search lifecycle handler does.
  private PatchResponse<Table> storedPatch(UUID id) {
    Table table =
        storedTables.values().stream().filter(t -> t.getId().equals(id)).findFirst().orElseThrow();
    patchedTables.add(id);
    SearchRepository.deferOrRunSearchWrite(
        () -> searchWritesRunInline.add(table.getName()),
        SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
        id.toString(),
        table.getFullyQualifiedName(),
        Entity.TABLE);
    return new PatchResponse<>(Status.OK, table, EventType.ENTITY_UPDATED);
  }

  private Table store(String name, int columnCount) {
    String fqn = SCHEMA + "." + name;
    List<Column> columns =
        IntStream.range(0, columnCount)
            .mapToObj(
                i ->
                    new Column()
                        .withName(columnName(i))
                        .withFullyQualifiedName(fqn + "." + columnName(i))
                        .withDataType(ColumnDataType.VARCHAR)
                        .withDataLength(255)
                        .withDescription("stored"))
            .collect(Collectors.toCollection(ArrayList::new));
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName(name)
            .withFullyQualifiedName(fqn)
            .withColumns(columns);
    storedTables.put(fqn, table);
    return table;
  }

  // One row per column, grouped by table, each changing the column's description.
  private static String csvEditing(Table... tables) {
    StringBuilder csv = new StringBuilder(String.join(",", CsvUtil.getHeaders(RECURSIVE_LAYOUT)));
    for (Table table : tables) {
      for (Column column : table.getColumns()) {
        String[] fields = new String[RECURSIVE_LAYOUT.size()];
        Arrays.fill(fields, "");
        fields[0] = column.getName();
        fields[2] = "edited";
        fields[12] = CsvBatchBoundary.COLUMN_ROW_TYPE;
        fields[13] = column.getFullyQualifiedName();
        fields[15] = "VARCHAR";
        fields[17] = "255";
        csv.append('\n').append(String.join(",", fields));
      }
    }
    return csv.append('\n').toString();
  }

  private static String columnName(int index) {
    return String.format("col_%03d", index);
  }

  /**
   * Its first row stands for an early dependency flush: an entity written mid-batch, whose search
   * document and change event wait for the batch's end.
   */
  private static final class WrittenThenCancelledCsv extends EntityCsv<EntityInterface<?>> {
    private final Table written;

    WrittenThenCancelledCsv(Table written) {
      super(Entity.DATABASE, RECURSIVE_LAYOUT, "admin");
      this.written = written;
    }

    List<String> changeEventsLeft() {
      return pendingChangeEvents;
    }

    @Override
    protected boolean checksRowWrites() {
      return false;
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> records) throws IOException {
      getNextRecord(printer, records);
      pendingSearchIndexUpdates.add(written);
      pendingChangeEvents.add("{}");
    }

    @Override
    protected void addRecord(CsvFile csvFile, EntityInterface<?> entity) {
      throw new UnsupportedOperationException("This importer only reads rows");
    }
  }

  private static final class ColumnRowsCsv extends EntityCsv<EntityInterface<?>> {
    ColumnRowsCsv() {
      super(Entity.DATABASE, RECURSIVE_LAYOUT, "admin");
    }

    // Row authorization is covered by the import ITs; these rows test batching.
    @Override
    protected boolean checksRowWrites() {
      return false;
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> records) throws IOException {
      CSVRecord record = getNextRecord(printer, records);
      createColumnEntity(printer, record, record.get(13));
    }

    @Override
    protected void addRecord(CsvFile csvFile, EntityInterface<?> entity) {
      throw new UnsupportedOperationException("This importer only reads column rows");
    }
  }
}
