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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.DatabaseServiceRepository.DatabaseServiceCsv;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/**
 * Verifies write-amplification and ordering guarantees on spreadsheet-sorted recursive database
 * service CSV imports (e.g. sorted alphabetically by {@code name*}, scattering every table's
 * columns across the file and placing columns before their own table row).
 */
class CsvImportPerformanceTest {
  private static final String HEADER =
      "name*,displayName,description,owner,tags,glossaryTerms,tiers,certification,"
          + "retentionPeriod,sourceUrl,domains,extension,entityType*,fullyQualifiedName,"
          + "column.dataTypeDisplay,column.dataType,column.arrayDataType,column.dataLength,"
          + "storedProcedure.code,storedProcedure.language\n";

  @Test
  void test_alphabeticallySortedRecursiveImportPatchesEachEditedTableOnceAndPreservesOrder()
      throws IOException {
    runAlphabeticallySortedImportScenario(200, 40, 50);
  }

  @Test
  void test_unchangedAlphabeticallySortedImportPerformsZeroWritesAndZeroSearchUpdates()
      throws IOException {
    runAlphabeticallySortedImportScenario(100, 40, 0);
  }

  private void runAlphabeticallySortedImportScenario(
      final int tableCount, final int columnsPerTable, final int editedTableCount)
      throws IOException {

    final Map<String, Table> storedTables = new HashMap<>();
    final DatabaseSchema schema =
        new DatabaseSchema()
            .withId(UUID.randomUUID())
            .withName("dbo")
            .withFullyQualifiedName("svc.db.dbo")
            .withService(
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SERVICE))
            .withDatabase(
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE));
    final EntityReference schemaRef =
        new EntityReference()
            .withId(schema.getId())
            .withName(schema.getName())
            .withFullyQualifiedName(schema.getFullyQualifiedName())
            .withType(Entity.DATABASE_SCHEMA);

    final List<String[]> rawRows = new ArrayList<>(tableCount * (columnsPerTable + 1));
    for (int t = 0; t < tableCount; t++) {
      final String tableName = String.format("tbl_%04d", t);
      final String tableFqn = "svc.db.dbo." + tableName;
      final List<Column> cols = new ArrayList<>(columnsPerTable);
      for (int c = 0; c < columnsPerTable; c++) {
        final String colName = String.format("col_%03d_%04d", c, t);
        final String colFqn = tableFqn + "." + colName;
        cols.add(
            new Column()
                .withName(colName)
                .withFullyQualifiedName(colFqn)
                .withDataType(ColumnDataType.VARCHAR)
                .withDataTypeDisplay("varchar(64)")
                .withDataLength(64)
                .withOrdinalPosition(c + 1));
        final String desc = (t < editedTableCount && c % 5 == 0) ? "Edited description" : "";
        rawRows.add(
            new String[] {
              colName,
              "",
              desc,
              "",
              "",
              "",
              "",
              "",
              "",
              "",
              "",
              "",
              "column",
              colFqn,
              "varchar(64)",
              "VARCHAR",
              "",
              "64",
              "",
              ""
            });
      }
      storedTables.put(
          tableFqn,
          new Table()
              .withId(UUID.randomUUID())
              .withName(tableName)
              .withFullyQualifiedName(tableFqn)
              .withDatabaseSchema(schemaRef)
              .withDatabase(schema.getDatabase())
              .withService(schema.getService())
              .withColumns(cols));
      rawRows.add(
          new String[] {
            tableName, "", "", "", "", "", "", "", "", "", "", "", "table", tableFqn, "", "", "",
            "", "", ""
          });
    }

    // Sort alphabetically by column A (name*) — worst case for ungrouped batching: scatters every
    // table's columns across the entire file and places column rows before table rows.
    rawRows.sort(Comparator.comparing(row -> row[0]));

    final StringBuilder csvBuilder = new StringBuilder(HEADER);
    for (String[] row : rawRows) {
      csvBuilder.append(String.join(",", row)).append('\n');
    }
    final String csv = csvBuilder.toString();

    final AtomicInteger bulkLoadCalls = new AtomicInteger();
    final AtomicInteger patchCalls = new AtomicInteger();
    final AtomicInteger bulkSearchCalls = new AtomicInteger();
    final AtomicInteger bulkIndexedTables = new AtomicInteger();
    final Map<String, Table> patchedState = new HashMap<>();

    final TableRepository tableRepo = mock(TableRepository.class);
    when(tableRepo.getPatchFields()).thenReturn(new Fields(Set.of("columns", "tags", "owners")));
    when(tableRepo.getByNames(eq(null), anyList(), any(Fields.class), eq(Include.NON_DELETED)))
        .thenAnswer(
            inv -> {
              bulkLoadCalls.incrementAndGet();
              final List<String> fqns = inv.getArgument(1);
              final List<Table> found = new ArrayList<>(fqns.size());
              for (String fqn : fqns) {
                final Table stored = storedTables.get(fqn);
                if (stored != null) {
                  found.add(JsonUtils.deepCopy(stored, Table.class));
                }
              }
              return found;
            });
    when(tableRepo.patch(eq(null), any(UUID.class), anyString(), any(JsonPatch.class)))
        .thenAnswer(
            inv -> {
              patchCalls.incrementAndGet();
              final UUID tableId = inv.getArgument(1);
              final Table original =
                  storedTables.values().stream()
                      .filter(table -> tableId.equals(table.getId()))
                      .findFirst()
                      .orElseThrow();
              final JsonPatch patch = inv.getArgument(3);
              final Table applied = JsonUtils.applyPatch(original, patch, Table.class);
              patchedState.put(applied.getFullyQualifiedName(), applied);
              // Simulate SearchIndexHandler deferring the table's search update.
              SearchRepository.deferOrRunSearchWrite(
                  () -> {
                    throw new AssertionError(
                        "Table search update must be bulk-indexed, not inline");
                  },
                  SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
                  applied.getId().toString(),
                  applied.getFullyQualifiedName(),
                  Entity.TABLE);
              return new PatchResponse<>(Response.Status.OK, applied, EventType.ENTITY_UPDATED);
            });

    final SearchRepository searchRepo = mock(SearchRepository.class);
    Mockito.doAnswer(
            inv -> {
              final List<?> entities = inv.getArgument(0);
              bulkSearchCalls.incrementAndGet();
              bulkIndexedTables.addAndGet(entities.size());
              return null;
            })
        .when(searchRepo)
        .updateEntitiesBulk(anyList());

    final SubjectContext adminSubject = mock(SubjectContext.class);
    when(adminSubject.isAdmin()).thenReturn(true);

    final DatabaseService service =
        new DatabaseService()
            .withId(UUID.randomUUID())
            .withName("svc")
            .withFullyQualifiedName("svc");

    try (MockedStatic<Entity> entityMock = Mockito.mockStatic(Entity.class);
        MockedStatic<SubjectContext> subjectMock = Mockito.mockStatic(SubjectContext.class)) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tableRepo);
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepo);
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.DATABASE_SCHEMA),
                      eq("svc.db.dbo"),
                      any(String.class),
                      eq(Include.NON_DELETED)))
          .thenReturn(schema);
      subjectMock.when(() -> SubjectContext.getSubjectContext("admin")).thenReturn(adminSubject);

      final DatabaseServiceCsv importer = new DatabaseServiceCsv(service, "admin", true);
      final List<CSVRecord> records = importer.parse(csv, true);
      final CsvImportResult result = importer.importCsv(records, false);

      assertEquals(
          ApiStatus.SUCCESS,
          result.getStatus(),
          () ->
              "abort="
                  + result.getAbortReason()
                  + " failed="
                  + result.getNumberOfRowsFailed()
                  + " sampleFailure="
                  + result
                      .getImportResultsCsv()
                      .lines()
                      .filter(l -> l.startsWith(EntityCsv.IMPORT_FAILED))
                      .findFirst()
                      .orElse("none"));
      assertEquals(rawRows.size(), result.getNumberOfRowsProcessed());
      assertEquals(rawRows.size(), result.getNumberOfRowsPassed());
      assertEquals(0, result.getNumberOfRowsFailed());

      // Exact 1.0x PATCH per actually-edited table, ZERO PATCHes on unchanged tables!
      assertEquals(editedTableCount, patchCalls.get());
      // Every patched table was bulk-indexed (zero inline search writes).
      assertEquals(editedTableCount, bulkIndexedTables.get());
      if (editedTableCount == 0) {
        assertEquals(0, bulkSearchCalls.get());
      } else {
        assertTrue(bulkSearchCalls.get() > 0 && bulkSearchCalls.get() <= editedTableCount);
        final Table patchedTable = patchedState.get("svc.db.dbo.tbl_0000");
        for (int c = 0; c < columnsPerTable; c++) {
          assertEquals(c + 1, patchedTable.getColumns().get(c).getOrdinalPosition());
        }
      }
      assertTrue(bulkLoadCalls.get() > 0 && bulkLoadCalls.get() < tableCount);

      // Result CSV rows must be in exact original file order despite grouped execution!
      final List<CSVRecord> resultRecords =
          CSVFormat.DEFAULT.parse(new StringReader(result.getImportResultsCsv())).getRecords();
      assertEquals(rawRows.size() + 1, resultRecords.size());
      for (int i = 0; i < rawRows.size(); i++) {
        final CSVRecord resultRow = resultRecords.get(i + 1);
        assertEquals(EntityCsv.IMPORT_SUCCESS, resultRow.get(0));
        assertEquals(rawRows.get(i)[13], resultRow.get(15));
      }
    }
  }
}
