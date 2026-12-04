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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response.Status;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.csv.CsvUtil;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TableRepository.TableCsv;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/** The table importer, which applies every row to one table and writes it as one patch. */
class TableCsvImportTest {
  private static final String HEADER = String.join(",", CsvUtil.getHeaders(TableCsv.HEADERS));

  private final List<UUID> patchedTables = new ArrayList<>();

  @Test
  void aNewColumnWithoutATypeFailsAloneEvenAsTheLastRow() throws IOException {
    Table table = table();
    // A partial file without column.dataType: the planner fills a matched row's type from the
    // export and leaves an added column's empty.
    String csv =
        String.join("\n", HEADER, "id,,Order key,,BIGINT,,,,", "emial,,Customer email,,,,,,", "");

    CsvImportResult result = importCsv(table, csv);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(2, result.getNumberOfRowsProcessed(), result.getImportResultsCsv());
    assertEquals(1, result.getNumberOfRowsPassed(), result.getImportResultsCsv());
    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    List<CSVRecord> rows = results(result);
    assertEquals(3, rows.size(), "a result row for each uploaded row");
    assertEquals(List.of(table.getId()), patchedTables, "the other row is written");
    assertEquals("Order key", column(table, "id").getDescription());
    assertEquals(3, table.getColumns().size(), "the failed row added no column");
  }

  @Test
  void anArrayColumnWithAnEmptyElementTypeKeepsTheStoredOne() throws IOException {
    Table table = table();
    String csv = String.join("\n", HEADER, "tags,,Labels,,ARRAY,,,,", "");

    CsvImportResult result = importCsv(table, csv);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(ColumnDataType.STRING, column(table, "tags").getArrayDataType());
    assertEquals("Labels", column(table, "tags").getDescription());
  }

  @Test
  void anArrayColumnAddedWithoutAnElementTypeFailsAlone() throws IOException {
    Table table = table();
    String csv =
        String.join("\n", HEADER, "labels,,New labels,,ARRAY,,,,", "id,,Order key,,BIGINT,,,,", "");

    CsvImportResult result = importCsv(table, csv);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertTrue(
        result
            .getImportResultsCsv()
            .contains("Array data type is mandatory for ARRAY columns: labels"),
        result.getImportResultsCsv());
    assertEquals(3, table.getColumns().size(), "the failed row added no column");
    assertEquals("Order key", column(table, "id").getDescription());
  }

  @Test
  void rowsThatTogetherLeaveTheTableInvalidAllFailAndNothingIsWritten() throws IOException {
    Table table = table();
    // A column name may not contain '>', which only validating the whole table finds.
    String csv =
        String.join(
            "\n", HEADER, "id,,Order key,,BIGINT,,,,", "a>b,,Not a valid name,,INT,,,,", "");

    CsvImportResult result = importCsv(table, csv);

    assertEquals(ApiStatus.FAILURE, result.getStatus(), result.getImportResultsCsv());
    assertEquals(2, result.getNumberOfRowsProcessed(), result.getImportResultsCsv());
    assertEquals(2, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    List<CSVRecord> rows = results(result);
    assertEquals(3, rows.size(), "a result row for each uploaded row");
    assertEquals("failure", rows.get(1).get(0));
    assertEquals("failure", rows.get(2).get(0));
    assertTrue(patchedTables.isEmpty(), "nothing is written");
  }

  private CsvImportResult importCsv(Table table, String csv) throws IOException {
    TableRepository tables = mock(TableRepository.class);
    when(tables.patch(isNull(), any(UUID.class), eq("admin"), any(JsonPatch.class)))
        .thenAnswer(
            invocation -> {
              patchedTables.add(invocation.getArgument(1));
              return new PatchResponse<>(Status.OK, table, EventType.ENTITY_UPDATED);
            });
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tables);
      CsvImportResult result = new TableCsv(table, "admin").importCsv(csv, false);
      assertNotEquals(ApiStatus.ABORTED, result.getStatus(), result.getAbortReason());
      return result;
    }
  }

  private static Table table() {
    String fqn = "svc.db.sch.orders";
    return new Table()
        .withId(UUID.randomUUID())
        .withName("orders")
        .withFullyQualifiedName(fqn)
        .withColumns(
            new ArrayList<>(
                List.of(
                    column(fqn, "id", ColumnDataType.BIGINT, 1),
                    column(fqn, "email", ColumnDataType.STRING, 2),
                    column(fqn, "tags", ColumnDataType.ARRAY, 3)
                        .withArrayDataType(ColumnDataType.STRING))));
  }

  private static Column column(String table, String name, ColumnDataType type, int position) {
    return new Column()
        .withName(name)
        .withFullyQualifiedName(table + "." + name)
        .withDataType(type)
        .withOrdinalPosition(position);
  }

  private static Column column(Table table, String name) {
    return table.getColumns().stream()
        .filter(c -> c.getName().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static List<CSVRecord> results(CsvImportResult result) throws IOException {
    return CSVFormat.DEFAULT.parse(new StringReader(result.getImportResultsCsv())).getRecords();
  }
}
