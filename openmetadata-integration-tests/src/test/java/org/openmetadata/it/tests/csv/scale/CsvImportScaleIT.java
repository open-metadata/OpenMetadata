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

package org.openmetadata.it.tests.csv.scale;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Times a recursive database service CSV import of a spreadsheet-sorted export: the shape that
 * took hours in issue #39721. The hierarchy has a few very wide tables and many ordinary ones, and
 * the exported rows are sorted by name, which scatters every table's column rows across the file.
 * It times an unchanged re-import and a re-import with a tenth of the tables edited, and counts how
 * many tables each import rewrote. The same class runs unchanged on any build with the async CSV
 * job API, so main and a branch can be compared on one machine.
 *
 * <p>Nightly or on demand only ({@code @Tag("scale")}). Sizes are tunable with {@code
 * -Dcsv.scale.*} properties; metrics go to the log and {@code target/csv-import-scale.json}.
 */
@Tag("scale")
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.SAME_THREAD)
class CsvImportScaleIT {
  private static final Logger LOG = LoggerFactory.getLogger(CsvImportScaleIT.class);
  private static final int SCHEMAS = Integer.getInteger("csv.scale.schemas", 7);
  private static final int WIDE_TABLES = Integer.getInteger("csv.scale.wideTables", 3);
  private static final int WIDE_COLUMNS = Integer.getInteger("csv.scale.wideColumns", 1000);
  private static final int TABLES = Integer.getInteger("csv.scale.tables", 1600);
  private static final int COLUMNS = Integer.getInteger("csv.scale.columns", 48);
  private static final int EDIT_EVERY = Integer.getInteger("csv.scale.editEvery", 10);
  private static final int SEED_WORKERS = 8;
  private static final Duration IMPORT_TIMEOUT =
      Duration.ofMinutes(Integer.getInteger("csv.scale.timeoutMin", 120));
  private static final Duration POLL = Duration.ofSeconds(2);
  private static final String JOBS = "/v1/csvAsyncJobs/";
  private static final String EDITED_DESCRIPTION = "Edited by the CSV import benchmark";
  private static final String COLUMN_ONLY_DESCRIPTION = "Column edited by the CSV import benchmark";

  @Test
  void sortedRecursiveServiceImport(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Map<String, Object> metrics = new LinkedHashMap<>();

    long start = System.currentTimeMillis();
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    final List<DatabaseSchema> schemas = seedSchemas(client, service, ns);
    final List<String> tableFqns = seedTables(client, schemas);
    metrics.put("seed_ms", System.currentTimeMillis() - start);
    metrics.put("tables", tableFqns.size());

    start = System.currentTimeMillis();
    final String exported = exportRecursive(client, service.getFullyQualifiedName());
    metrics.put("export_ms", System.currentTimeMillis() - start);
    final String sorted = sortedByName(exported);
    metrics.put("csv_rows", recordsOf(sorted).size());
    metrics.put("csv_bytes", sorted.getBytes(StandardCharsets.UTF_8).length);

    final Map<String, Double> before = versionsOf(client, schemas);
    timedImport(client, service, sorted, "unchanged", metrics);
    final Map<String, Double> afterUnchanged = versionsOf(client, schemas);
    metrics.put("unchanged_tables_rewritten", changedCount(before, afterUnchanged));

    final String edited = withEditedTables(sorted);
    timedImport(client, service, edited, "edited", metrics);
    final Map<String, Double> afterEdited = versionsOf(client, schemas);
    metrics.put("edited_tables_rewritten", changedCount(afterUnchanged, afterEdited));
    metrics.put("edited_tables_expected", expectedEdits(tableFqns.size()));

    timedImport(client, service, withEditedColumnsOnly(edited), "column_only", metrics);
    final long columnOnlyWritten = columnOnlyEditsWritten(client, tableFqns);
    metrics.put("column_only_columns_written", columnOnlyWritten);
    LOG.info("CSV import scale metrics: {}", metrics);
    assertEquals(
        expectedEdits(tableFqns.size()),
        columnOnlyWritten,
        "a column-only edit must be written for every table whose column changed");
    Files.writeString(
        Path.of("target", "csv-import-scale.json"), JsonUtils.pojoToJson(metrics, true));
  }

  private static List<DatabaseSchema> seedSchemas(
      final OpenMetadataClient client, final DatabaseService service, final TestNamespace ns) {
    final Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.shortPrefix("scale_db"))
                    .withService(service.getFullyQualifiedName()));
    return IntStream.range(0, SCHEMAS)
        .mapToObj(
            i ->
                client
                    .databaseSchemas()
                    .create(
                        new CreateDatabaseSchema()
                            .withName(String.format("schema_%02d", i))
                            .withDatabase(database.getFullyQualifiedName())))
        .toList();
  }

  private static List<String> seedTables(
      final OpenMetadataClient client, final List<DatabaseSchema> schemas) throws Exception {
    final int total = WIDE_TABLES + TABLES;
    final ExecutorService pool = Executors.newFixedThreadPool(SEED_WORKERS);
    try {
      final List<Future<String>> created = new ArrayList<>(total);
      for (int i = 0; i < total; i++) {
        final int index = i;
        final String schemaFqn = schemas.get(i % schemas.size()).getFullyQualifiedName();
        created.add(pool.submit(() -> createTable(client, schemaFqn, index)));
      }
      final List<String> fqns = new ArrayList<>(total);
      for (Future<String> future : created) {
        fqns.add(future.get());
      }
      return fqns;
    } finally {
      pool.shutdownNow();
    }
  }

  private static String createTable(
      final OpenMetadataClient client, final String schemaFqn, final int index) {
    final int columnCount = index < WIDE_TABLES ? WIDE_COLUMNS : COLUMNS;
    final List<Column> columns =
        IntStream.range(0, columnCount)
            .mapToObj(
                c ->
                    new Column()
                        .withName(String.format("c%04d", c))
                        .withDataType(ColumnDataType.INT)
                        .withDescription("column " + c))
            .toList();
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(String.format("t%05d", index))
                .withDatabaseSchema(schemaFqn)
                .withDescription("table " + index)
                .withColumns(columns))
        .getFullyQualifiedName();
  }

  private static String exportRecursive(final OpenMetadataClient client, final String serviceFqn)
      throws Exception {
    final String jobId =
        JsonUtils.readTree(client.databaseServices().exportCsvAsync(serviceFqn, true))
            .path("jobId")
            .asText();
    awaitJob(client, jobId, IMPORT_TIMEOUT);
    return client.getHttpClient().executeForString(HttpMethod.GET, JOBS + jobId + "/result", null);
  }

  private static void timedImport(
      final OpenMetadataClient client,
      final DatabaseService service,
      final String csv,
      final String label,
      final Map<String, Object> metrics)
      throws Exception {
    final long start = System.currentTimeMillis();
    final String jobId =
        JsonUtils.readTree(
                client
                    .databaseServices()
                    .importCsvAsync(service.getFullyQualifiedName(), csv, false, true))
            .path("jobId")
            .asText();
    final JsonNode job = awaitJob(client, jobId, IMPORT_TIMEOUT);
    final long elapsed = System.currentTimeMillis() - start;
    final String status = job.path("status").asText();
    metrics.put(label + "_import_ms", elapsed);
    metrics.put(label + "_job_status", status);
    if ("COMPLETED".equals(status)) {
      final JsonNode result =
          JsonUtils.readTree(
              client
                  .getHttpClient()
                  .executeForString(HttpMethod.GET, JOBS + jobId + "/import-result", null));
      metrics.put(label + "_result_status", result.path("status").asText());
      metrics.put(label + "_rows_processed", result.path("numberOfRowsProcessed").asInt());
      metrics.put(label + "_rows_failed", result.path("numberOfRowsFailed").asInt());
    }
    LOG.info("{} import of {} rows: {} in {} ms", label, recordsOf(csv).size(), status, elapsed);
    assertEquals("COMPLETED", status, label + " import did not complete: " + job);
  }

  /** Returns the job's final state; a job still running at the timeout is cancelled first. */
  private static JsonNode awaitJob(
      final OpenMetadataClient client, final String jobId, final Duration timeout) {
    final AtomicReference<JsonNode> job = new AtomicReference<>(readJob(client, jobId));
    try {
      Awaitility.await()
          .atMost(timeout)
          .pollInterval(POLL)
          .until(() -> !isRunning(job.updateAndGet(previous -> readJob(client, jobId))));
    } catch (ConditionTimeoutException timedOut) {
      client.getHttpClient().executeForString(HttpMethod.POST, JOBS + jobId + "/cancel", null);
      job.set(readJob(client, jobId));
    }
    return job.get();
  }

  private static JsonNode readJob(final OpenMetadataClient client, final String jobId) {
    return JsonUtils.readTree(
        client.getHttpClient().executeForString(HttpMethod.GET, JOBS + jobId, null));
  }

  private static boolean isRunning(final JsonNode job) {
    final String status = job.path("status").asText();
    return !"COMPLETED".equals(status) && !"FAILED".equals(status) && !"CANCELLED".equals(status);
  }

  private static Map<String, Double> versionsOf(
      final OpenMetadataClient client, final List<DatabaseSchema> schemas) {
    final Map<String, Double> versions = new HashMap<>();
    for (DatabaseSchema schema : schemas) {
      String after = null;
      do {
        final ListParams params =
            new ListParams()
                .setLimit(1000)
                .setAfter(after)
                .addFilter("databaseSchema", schema.getFullyQualifiedName());
        final ListResponse<Table> page = client.tables().list(params);
        page.getData().forEach(t -> versions.put(t.getFullyQualifiedName(), t.getVersion()));
        after = page.getPaging() == null ? null : page.getPaging().getAfter();
      } while (after != null);
    }
    return versions;
  }

  private static long changedCount(
      final Map<String, Double> before, final Map<String, Double> after) {
    return before.entrySet().stream()
        .filter(entry -> !entry.getValue().equals(after.get(entry.getKey())))
        .count();
  }

  private static long columnOnlyEditsWritten(
      final OpenMetadataClient client, final List<String> tableFqns) {
    return tableFqns.stream()
        .filter(CsvImportScaleIT::isEditedTable)
        .map(fqn -> client.tables().getByName(fqn, "columns").getColumns().getFirst())
        .filter(column -> COLUMN_ONLY_DESCRIPTION.equals(column.getDescription()))
        .count();
  }

  private static long expectedEdits(final int tables) {
    return IntStream.range(0, tables).filter(i -> i % EDIT_EVERY == 0).count();
  }

  /** Changes the description of every {@code EDIT_EVERY}th table row and of its first column. */
  private static String withEditedTables(final String csv) throws IOException {
    return rewrite(
        csv,
        (header, cells) -> {
          final String type = cells.get(column(header, "entityType"));
          final String fqn = cells.get(column(header, "fullyQualifiedName"));
          final boolean editedTable = "table".equals(type) && isEditedTable(fqn);
          final boolean editedColumn =
              "column".equals(type) && fqn.endsWith(".c0000") && isEditedTable(tableOf(fqn));
          if (editedTable || editedColumn) {
            cells.set(column(header, "description"), EDITED_DESCRIPTION);
          }
        });
  }

  /**
   * Changes only the first column's description of every {@code EDIT_EVERY}th table, leaving every
   * table row as stored: the column-only path, where a table is written only for its columns.
   */
  private static String withEditedColumnsOnly(final String csv) throws IOException {
    return rewrite(
        csv,
        (header, cells) -> {
          final String fqn = cells.get(column(header, "fullyQualifiedName"));
          if ("column".equals(cells.get(column(header, "entityType")))
              && fqn.endsWith(".c0000")
              && isEditedTable(tableOf(fqn))) {
            cells.set(column(header, "description"), COLUMN_ONLY_DESCRIPTION);
          }
        });
  }

  private static int column(final List<String> header, final String name) {
    final int index =
        IntStream.range(0, header.size())
            .filter(i -> header.get(i).replace("*", "").trim().equals(name))
            .findFirst()
            .orElse(-1);
    if (index < 0) {
      throw new IllegalStateException("No '" + name + "' column in the export header " + header);
    }
    return index;
  }

  private static boolean isEditedTable(final String tableFqn) {
    final String name = tableFqn.substring(tableFqn.lastIndexOf('.') + 1);
    return Integer.parseInt(name.substring(1)) % EDIT_EVERY == 0;
  }

  private static String tableOf(final String columnFqn) {
    return columnFqn.substring(0, columnFqn.lastIndexOf('.'));
  }

  private static String sortedByName(final String csv) throws IOException {
    final List<CSVRecord> records = recordsOf(csv);
    final List<List<String>> rows =
        new ArrayList<>(records.stream().map(r -> new ArrayList<>(r.toList())).toList());
    rows.sort(Comparator.comparing(row -> row.getFirst()));
    return print(headerOf(csv), rows);
  }

  private interface RowEditor {
    void edit(List<String> header, List<String> cells);
  }

  private static String rewrite(final String csv, final RowEditor editor) throws IOException {
    final List<String> header = headerOf(csv);
    final List<List<String>> rows = new ArrayList<>();
    for (CSVRecord record : recordsOf(csv)) {
      final List<String> cells = new ArrayList<>(record.toList());
      editor.edit(header, cells);
      rows.add(cells);
    }
    return print(header, rows);
  }

  private static String print(final List<String> header, final List<List<String>> rows)
      throws IOException {
    final StringWriter out = new StringWriter();
    try (CSVPrinter printer =
        new CSVPrinter(out, CSVFormat.DEFAULT.builder().setRecordSeparator('\n').get())) {
      printer.printRecord(header);
      printer.printRecords(rows);
    }
    return out.toString();
  }

  private static List<String> headerOf(final String csv) throws IOException {
    try (CSVParser parser = parser(csv)) {
      return parser.getHeaderNames();
    }
  }

  private static List<CSVRecord> recordsOf(final String csv) throws IOException {
    try (CSVParser parser = parser(csv)) {
      return parser.getRecords();
    }
  }

  private static CSVParser parser(final String csv) throws IOException {
    return CSVFormat.DEFAULT
        .builder()
        .setHeader()
        .setSkipHeaderRecord(true)
        .get()
        .parse(new StringReader(csv));
  }
}
