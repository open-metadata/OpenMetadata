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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.BackgroundJobRows;
import org.openmetadata.it.util.CsvJobClient;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.csv.CsvAsyncJob;
import org.openmetadata.service.csv.CsvAsyncJobArgs;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.csv.CsvExportPayload;
import org.openmetadata.service.csv.CsvExportSpool;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Integration tests for the CSV async job APIs that back the bulk import/export experience: job
 * creation via entity exportAsync/importAsync, the user-scoped job listing and job status (neither
 * of which may carry export payloads), the result download endpoint, payload caps, access control,
 * and the search-results, lineage, and audit export jobs.
 *
 * <p>Export results live in the job row rather than on the local disk of whichever server ran the
 * job, so that a download served by any server in the cluster finds them.
 */
// Same-thread: every test submits as the shared admin, and admin's jobs count against the per-user
// job limit (ADR:2026-12-11-csv-background-jobs-are-capped-per-user-and-overall).
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class CsvAsyncJobResourceIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String METRIC_INDEX = "metric_search_index";
  private static final String DATA_ASSET_ALIAS = "dataAsset";
  private static final CsvJobClient CLIENT = CsvJobClient.onDefaultServer();
  private static final Duration JOB_TIMEOUT = Duration.ofMinutes(2);
  private static final long TOKEN_TTL_SECONDS = 3600;

  @Test
  void test_exportJobLifecycle_listOmitsResult_resultDownloads(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "exportable");

    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());

    JsonNode completedJob = awaitJobStatus(jobId, "COMPLETED");
    assertEquals("EXPORT", completedJob.path("operation").asText());
    assertEquals("metric", completedJob.path("entityType").asText());

    JsonNode listedJob = findJobInList(jobId);
    assertNotNull(listedJob, "The creator's job listing must include the export job");
    assertTrue(
        listedJob.path("result").isNull() || listedJob.path("result").isMissingNode(),
        "The jobs list must not carry export payloads; downloads go through /result");

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode());
    assertTrue(
        result.headers().firstValue("Content-Type").orElse("").contains("text/csv"),
        "Result downloads as text/csv");
    assertTrue(
        result.body().contains(metric.getName()),
        "Exported CSV must contain the metric that was exported");
  }

  @Test
  void test_importJobHasNoDownloadableResult(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "importable");
    String csv = exportMetricCsv(metric);

    String jobId =
        startJob(
            "PUT",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/importAsync?dryRun=true",
            csv,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(
        400,
        result.statusCode(),
        "Import jobs have no downloadable export result: " + result.body());
  }

  @Test
  void test_importResultIsFetchableAndNotInTheJobRow(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "import-result");
    String csv = exportMetricCsv(metric);

    String jobId =
        startJob(
            "PUT",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/importAsync?dryRun=true",
            csv,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");

    // The completion frame is thin and the jobs list omits the result, so it never travels
    // through the websocket relay; it is fetched on demand through /import-result.
    JsonNode listedJob = findJobInList(jobId);
    assertNotNull(listedJob, "The creator's job listing must include the import job");
    assertTrue(
        listedJob.path("result").isNull() || listedJob.path("result").isMissingNode(),
        "The jobs list must not carry the import result; it is fetched via /import-result");

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/import-result", null, adminToken());
    assertEquals(200, result.statusCode(), result.body());
    JsonNode importResult = MAPPER.readTree(result.body());
    assertTrue(
        importResult.path("importResultsCsv").asText().contains(metric.getName()),
        "The fetched import result must contain the imported metric: " + result.body());
  }

  /**
   * An import needs its uploaded CSV only while it runs. Every jobs-tray refresh reads the user's
   * recent rows, so a finished import that kept its upload made each refresh load it again.
   */
  @Test
  void test_finishedImportDropsItsUploadedCsv(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "import-drops-csv");
    String jobId =
        startJob(
            "PUT",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/importAsync?dryRun=true",
            exportMetricCsv(metric),
            adminToken());
    JsonNode finishedJob = awaitJobStatus(jobId, "COMPLETED");

    assertFalse(
        BackgroundJobRows.storedJobArgs(Long.parseLong(jobId)).has("csv"),
        "A finished import must not keep its uploaded CSV in the job row");
    assertEquals("IMPORT", finishedJob.path("operation").asText());
    assertEquals("metric", finishedJob.path("entityType").asText());
    assertEquals(metric.getFullyQualifiedName(), finishedJob.path("targetFqn").asText());
    assertTrue(finishedJob.path("dryRun").asBoolean());
  }

  @Test
  void test_jobReadsLeaveTheStoredCsvOut(TestNamespace ns) {
    String user = ns.prefix("csv-reader");
    long id =
        BackgroundJobRows.insertRunning(
            BackgroundJobTypes.CSV_IMPORT,
            importArgs("name\nrow"),
            user,
            System.currentTimeMillis());
    try {
      JobDAO dao = Entity.getJobDAO();
      assertImportArgsWithoutCsv(dao.listCsvJobsByUser(user, 50).getFirst().getJobArgs());
      assertImportArgsWithoutCsv(dao.findCsvJobById(id).getJobArgs());
      assertTrue(
          BackgroundJobRows.storedJobArgs(id).has("csv"),
          "Reads must leave the running job's CSV in its row for the worker");
    } finally {
      BackgroundJobRows.delete(id);
    }
  }

  @Test
  void test_failedImportDropsItsUploadedCsv(TestNamespace ns) {
    long now = System.currentTimeMillis();
    long id =
        BackgroundJobRows.insertRunning(
            BackgroundJobTypes.CSV_IMPORT, importArgs("name\nrow"), ns.prefix("csv-failed"), now);
    try {
      Entity.getJobDAO().failJob(id, "FAILED", "boom", "boom", now, now);
      assertFalse(BackgroundJobRows.storedJobArgs(id).has("csv"));
    } finally {
      BackgroundJobRows.delete(id);
    }
  }

  @Test
  void test_cancellingAQueuedJobFreesItsSlotAndDropsItsUploadedCsv(TestNamespace ns) {
    String user = ns.prefix("csv-cancel");
    JobDAO dao = Entity.getJobDAO();
    List<String> types = List.of(BackgroundJobTypes.CSV_IMPORT);
    long now = System.currentTimeMillis();
    long queued =
        BackgroundJobRows.insertPending(
            BackgroundJobTypes.CSV_IMPORT, importArgs("name\nrow"), user, now + 3_600_000);
    long running =
        BackgroundJobRows.insertRunning(
            BackgroundJobTypes.CSV_IMPORT, importArgs("name\nrow"), user, now);
    try {
      assertEquals(1, dao.cancelPendingJob(queued, "cancelled", now));
      assertEquals(0, dao.cancelPendingJob(running, "cancelled", now));

      assertEquals("CANCELLED", BackgroundJobRows.storedStatus(queued));
      assertFalse(BackgroundJobRows.storedJobArgs(queued).has("csv"));
      assertEquals("RUNNING", BackgroundJobRows.storedStatus(running));
      assertEquals(1, dao.countActiveCsvJobsByUser(user, types));
    } finally {
      BackgroundJobRows.delete(queued);
      BackgroundJobRows.delete(running);
    }
  }

  @Test
  void test_staleImportMarkedFailedDropsItsUploadedCsv(TestNamespace ns) {
    // A heartbeat older than any live job, so the sweep below fails only this row.
    long heartbeat = 1_000L;
    long id =
        BackgroundJobRows.insertRunning(
            BackgroundJobTypes.CSV_IMPORT,
            importArgs("name\nrow"),
            ns.prefix("csv-stale"),
            heartbeat);
    try {
      Entity.getJobDAO().markStaleRunningJobsFailed(System.currentTimeMillis(), heartbeat + 1);
      assertEquals("FAILED", BackgroundJobRows.storedStatus(id));
      assertFalse(BackgroundJobRows.storedJobArgs(id).has("csv"));
    } finally {
      BackgroundJobRows.delete(id);
    }
  }

  private static String importArgs(String csv) {
    return JsonUtils.pojoToJson(
        new CsvAsyncJobArgs()
            .setOperation(CsvAsyncJob.Operation.IMPORT)
            .setEntityType("metric")
            .setTargetFqn("csv_reader_metric")
            .setDryRun(true)
            .setRecursive(false)
            .setCsv(csv));
  }

  private static void assertImportArgsWithoutCsv(Object jobArgs) {
    JsonNode args = JsonUtils.valueToTree(jobArgs);
    assertFalse(args.has("csv"), "Job reads must not load the stored CSV: " + args);
    assertEquals("IMPORT", args.path("operation").asText());
    assertEquals("metric", args.path("entityType").asText());
    assertEquals("csv_reader_metric", args.path("targetFqn").asText());
    assertTrue(args.path("dryRun").asBoolean());
  }

  @Test
  void test_importResultEndpointRejectsExportJobs(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "export-not-import");
    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/import-result", null, adminToken());
    assertEquals(400, result.statusCode(), "Export jobs have no import result: " + result.body());
  }

  @Test
  void test_importPayloadOverRowCapIsRejected(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "capped");
    String oversized = "name\n" + "row\n".repeat(100_001);

    HttpResponse<String> response =
        request(
            "PUT",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/importAsync?dryRun=true",
            oversized,
            adminToken());

    assertEquals(400, response.statusCode());
    assertTrue(
        response.body().contains("maximum allowed"),
        "Cap rejection should explain the limit: " + response.body());
  }

  @Test
  void test_jobsAreScopedToTheirCreator(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "scoped");
    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");

    // The username must equal the email local part: the JWT filter resolves the
    // principal from the email claim by its prefix.
    String otherUserName = ("csvjob_other_" + ns.shortPrefix()).toLowerCase();
    String otherUserEmail = otherUserName + "@test.openmetadata.org";
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(otherUserName)
                .withEmail(otherUserEmail)
                .withDescription("CSV async job access-control test user"));
    String otherUserToken =
        JwtAuthProvider.tokenFor(
            otherUserName, otherUserEmail, new String[] {"DataConsumer"}, TOKEN_TTL_SECONDS);

    HttpResponse<String> otherUserJob =
        request("GET", "/v1/csvAsyncJobs/" + jobId, null, otherUserToken);
    assertEquals(403, otherUserJob.statusCode(), "Another user's job must not be readable");

    HttpResponse<String> otherUserResult =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, otherUserToken);
    assertEquals(403, otherUserResult.statusCode(), "Another user's result must not download");

    HttpResponse<String> otherUserList =
        request("GET", "/v1/csvAsyncJobs?limit=50", null, otherUserToken);
    assertEquals(200, otherUserList.statusCode());
    JsonNode otherUserJobs = MAPPER.readTree(otherUserList.body());
    for (JsonNode job : otherUserJobs) {
      assertEquals(
          otherUserName,
          job.path("createdBy").asText(),
          "The list must only contain the caller's own jobs");
    }
  }

  @Test
  void test_searchExportRunsAsBackgroundJob() throws Exception {
    String jobId =
        startJob(
            "GET",
            "/v1/search/export/async?index=metric_search_index&q=*&size=5",
            null,
            adminToken());

    JsonNode completedJob = awaitJobStatus(jobId, "COMPLETED");
    assertEquals("EXPORT", completedJob.path("operation").asText());

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode());
    assertTrue(
        result.body().startsWith("Entity Type,"),
        "Search export CSV must start with the header row: " + firstLine(result.body()));
  }

  /**
   * Explore's export sends the visible scope as {@code size}/{@code from} and its filters as
   * {@code query_filter}; the job's CSV holds exactly those rows. Searching exports from the entity
   * index; browsing exports from the unified {@code dataAsset} alias, so the paging is checked on
   * both.
   */
  @Test
  void test_searchExportJobAppliesQueryFilterSizeAndFrom(TestNamespace ns) throws Exception {
    List<String> names =
        List.of("search_a", "search_b", "search_c").stream()
            .map(suffix -> createMetric(ns, suffix).getName())
            .toList();
    awaitSearchHits(METRIC_INDEX, nameFilter(names), names.size());

    assertEquals(names, exportedNames(METRIC_INDEX, names, names, ""));
    assertEquals(
        List.of(names.getFirst()),
        exportedNames(METRIC_INDEX, names, List.of(names.getFirst()), ""));
    // A search's visible export sends size alone: the first rows, no offset.
    assertEquals(names.subList(0, 2), exportedNames(METRIC_INDEX, names, names, "&size=2"));
    assertEquals(
        List.of(names.get(1)), exportedNames(METRIC_INDEX, names, names, "&from=1&size=1"));
    // The alias's paging rests on every index under it sorting by name.keyword.
    awaitSearchHits(DATA_ASSET_ALIAS, nameFilter(names), names.size());
    assertEquals(
        List.of(names.get(1)), exportedNames(DATA_ASSET_ALIAS, names, names, "&from=1&size=1"));
  }

  /** Export jobs read the index without waiting, so a doc must be searchable before one starts. */
  private void awaitSearchHits(String index, String queryFilter, int expected) {
    String path =
        "/v1/search/query?index="
            + index
            + "&q=*&size=0&query_filter="
            + URLEncoder.encode(queryFilter, StandardCharsets.UTF_8);
    Awaitility.await(expected + " hits in " + index)
        .atMost(JOB_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertEquals(
                    expected,
                    MAPPER
                        .readTree(request("GET", path, null, adminToken()).body())
                        .path("hits")
                        .path("total")
                        .path("value")
                        .asInt()));
  }

  /**
   * The names from {@code all} that a search export of {@code index} filtered to {@code filtered}
   * writes, in the order the CSV lists them.
   */
  private List<String> exportedNames(
      String index, List<String> all, List<String> filtered, String paging) throws Exception {
    String jobId =
        startJob(
            "GET",
            "/v1/search/export/async?index="
                + index
                + "&q=*&sort_field=name.keyword&sort_order=asc&query_filter="
                + URLEncoder.encode(nameFilter(filtered), StandardCharsets.UTF_8)
                + paging,
            null,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");
    String csv = request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken()).body();
    List<String> exported =
        all.stream().filter(csv::contains).sorted(Comparator.comparingInt(csv::indexOf)).toList();
    // Every data row is one of this test's metrics: an export that ignored the filter would add
    // other assets' rows even when its first rows happen to be ours.
    long dataRows = csv.lines().filter(line -> !line.isBlank()).count() - 1;
    assertEquals(exported.size(), dataRows, csv);
    return exported;
  }

  private String nameFilter(List<String> names) {
    String terms =
        names.stream()
            .map(
                name ->
                    "{\"term\":{\"name.keyword\":\"%s\"}}".formatted(name.toLowerCase(Locale.ROOT)))
            .collect(Collectors.joining(","));
    return "{\"query\":{\"bool\":{\"must\":[{\"bool\":{\"should\":[" + terms + "]}}]}}}";
  }

  @Test
  void test_missingJobReturns404() throws Exception {
    HttpResponse<String> response =
        request("GET", "/v1/csvAsyncJobs/999999999/result", null, adminToken());
    assertEquals(404, response.statusCode());
  }

  /**
   * Job ids come straight off the request path. An id that cannot name a row — non-numeric, or
   * numeric but wider than a long — has to read as "no such job", not as a server error.
   */
  @ParameterizedTest
  @ValueSource(strings = {"99999999999999999999", "not-a-job-id", "12x34"})
  void test_unusableJobIdIsNotFoundRatherThanServerError(String jobId) throws Exception {
    for (String path :
        List.of(
            "/v1/csvAsyncJobs/" + jobId,
            "/v1/csvAsyncJobs/" + jobId + "/result",
            "/v1/audit/logs/export/" + jobId + "/result")) {
      HttpResponse<String> response = request("GET", path, null, adminToken());
      assertEquals(404, response.statusCode(), path + " returned " + response.body());
    }
  }

  /**
   * The status endpoint is polled while a job runs, so it must not carry the export payload — only
   * the download endpoint may. Without this the whole CSV is transferred on every poll.
   */
  @Test
  void test_statusEndpointDoesNotCarryTheExportPayload(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "statuspayload");
    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());

    JsonNode completedJob = awaitJobStatus(jobId, "COMPLETED");

    assertTrue(
        completedJob.path("result").isNull() || completedJob.path("result").isMissingNode(),
        "Job status must omit the export payload; downloads go through /result");
    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode(), "The payload must still be downloadable");
    assertTrue(result.body().contains(metric.getName()));
  }

  /** Downloading twice must work: the result is not consumed by the first read. */
  @Test
  void test_exportResultDownloadsRepeatedly(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "repeatable");
    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");

    HttpResponse<String> first =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    HttpResponse<String> second =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());

    assertEquals(200, first.statusCode());
    assertEquals(200, second.statusCode(), "A second download must not 404");
    assertEquals(first.body(), second.body(), "Repeat downloads must return identical CSV");
  }

  /**
   * The regression test for the multi-node download failure. A single server cannot be split across
   * hosts, but the property that broke is testable here: the completed export must leave nothing on
   * this server's disk, and the payload must be in the shared job row where any server can read it.
   *
   * <p>Before results moved into the row, the assertions below fail — the CSV was written to
   * {@code ${java.io.tmpdir}/openmetadata-csv-exports} and the row held only a pointer to it, so a
   * download served by any other server 404'd.
   */
  @Test
  void test_exportResultIsInTheJobRowAndNotOnLocalDisk(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "nodelocal");
    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");

    assertFalse(
        CsvExportSpool.exists(jobId),
        "A completed export must leave no node-local file; only the server that ran the job "
            + "would be able to serve it");

    String storedResult =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery("SELECT result FROM background_jobs WHERE id = :id")
                        .bind("id", Long.parseLong(jobId))
                        .mapTo(String.class)
                        .one());
    assertTrue(
        CsvExportPayload.isCompressed(storedResult),
        "The job row must hold the compressed payload, not a pointer to local storage");

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode());
    assertTrue(result.body().contains(metric.getName()));
  }

  /**
   * Audit exports are typed AUDIT_EXPORT so they stay out of the CSV jobs tray, which means every
   * lookup on their path has to include that type. Creating one used to read the row back through
   * the CSV-only query and NPE on a null job, so this covers the whole round trip: create, poll,
   * download.
   */
  @Test
  void test_auditExportRunsAsBackgroundJob() throws Exception {
    long endTs = System.currentTimeMillis();
    long startTs = endTs - Duration.ofDays(1).toMillis();

    String jobId =
        startJob(
            "GET",
            "/v1/audit/logs/export?startTs=" + startTs + "&endTs=" + endTs + "&limit=10",
            null,
            adminToken());

    assertTrue(
        jobId.chars().allMatch(Character::isDigit),
        "Audit export must return a background job id: " + jobId);

    // Polled through the status endpoint, which is what the UI falls back to: the
    // completion event only reaches sockets held by the server that ran the job.
    Awaitility.await()
        .atMost(JOB_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> "COMPLETED".equals(auditExportStatus(jobId)));

    HttpResponse<String> result =
        request("GET", "/v1/audit/logs/export/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode());
    assertTrue(
        result.body().trim().startsWith("["),
        "Audit export downloads as a JSON array: " + firstLine(result.body()));
  }

  private String auditExportStatus(String jobId) throws Exception {
    HttpResponse<String> response =
        request("GET", "/v1/audit/logs/export/" + jobId, null, adminToken());
    assertEquals(200, response.statusCode(), "Audit job status failed: " + response.body());
    return MAPPER.readTree(response.body()).path("status").asText();
  }

  /**
   * Lineage exports used to run on a local executor under a random UUID job id, so the result was
   * only ever pushed over the websocket of the server that ran it and was resolvable through no
   * API. They are background jobs now: a numeric id, a pollable status, and a download.
   */
  @Test
  void test_lineageExportRunsAsBackgroundJob(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "lineage");
    QueuedSearchWrites.await();

    String jobId =
        startJob(
            "GET",
            "/v1/lineage/exportAsync?fqn="
                + metric.getFullyQualifiedName()
                + "&type=metric&upstreamDepth=1&downstreamDepth=1",
            null,
            adminToken());

    assertTrue(
        jobId.chars().allMatch(Character::isDigit),
        "Lineage export must return a background job id, not a local UUID: " + jobId);
    JsonNode completedJob = awaitJobStatus(jobId, "COMPLETED");
    assertEquals("EXPORT", completedJob.path("operation").asText());
    assertEquals("lineage", completedJob.path("entityType").asText());

    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode(), "Lineage export result must download: " + result.body());
  }

  @Test
  void test_concurrentSubmissionsPastTheUserCapAreRefused(TestNamespace ns) throws Exception {
    Metric metric = createMetric(ns, "user-cap");
    String userName = ("csvjob_cap_" + ns.shortPrefix()).toLowerCase();
    String userEmail = userName + "@test.openmetadata.org";
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(userName)
                .withEmail(userEmail)
                .withDescription("CSV async job cap test user"));
    String token =
        JwtAuthProvider.tokenFor(
            userName, userEmail, new String[] {"DataConsumer"}, TOKEN_TTL_SECONDS);
    String path = "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync";
    List<Long> inFlight = new ArrayList<>();
    try {
      for (int i = 1; i < CsvAsyncJobManager.maxActiveJobsPerUser(); i++) {
        inFlight.add(
            BackgroundJobRows.insertRunning(
                BackgroundJobTypes.CSV_EXPORT, "{}", userName, System.currentTimeMillis()));
      }
      // Exercise the user-row FOR UPDATE serialization directly through JobDAO.enqueueCsvJob with a
      // future runAt so neither periodic polling nor wake-ups from concurrent tests can claim and
      // finish the winning job before the burst and follow-up HTTP 429 check complete.
      final long futureRunAt = System.currentTimeMillis() + Duration.ofHours(1).toMillis();
      final JobDAO.CsvJobInsert insert =
          new JobDAO.CsvJobInsert(
              BackgroundJobTypes.CSV_EXPORT,
              CsvAsyncJobManager.CSV_JOB_HANDLER_NAME,
              "{}",
              userName,
              FullyQualifiedName.buildHash(EntityInterfaceUtil.quoteName(userName)),
              0,
              "Export queued.");
      final JobDAO.CsvJobLimits limits =
          CsvAsyncJobManager.jobLimits(
              List.of(
                  BackgroundJobTypes.CSV_IMPORT,
                  BackgroundJobTypes.CSV_EXPORT,
                  BackgroundJobTypes.AUDIT_EXPORT));
      final List<JobDAO.CsvJobEnqueue> results = new ArrayList<>();
      final CyclicBarrier startTogether = new CyclicBarrier(4);
      try (ExecutorService tabs = Executors.newVirtualThreadPerTaskExecutor()) {
        final List<Future<JobDAO.CsvJobEnqueue>> sent = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
          sent.add(
              tabs.submit(
                  () -> {
                    startTogether.await();
                    return Entity.getJobDAO().enqueueCsvJob(insert, limits, futureRunAt);
                  }));
        }
        for (Future<JobDAO.CsvJobEnqueue> result : sent) {
          results.add(result.get());
        }
      }

      final List<JobDAO.CsvJobEnqueue> accepted =
          results.stream().filter(r -> r.refusal() == null).toList();
      accepted.forEach(r -> inFlight.add(r.jobId()));
      final long refused =
          results.stream().filter(r -> r.refusal() == JobDAO.CsvJobRefusal.USER_LIMIT).count();
      assertEquals(1, accepted.size(), "One job fits: " + results);
      assertEquals(3, refused, "The rest are refused by the user cap: " + results);

      // Now that the user sits at maxActiveJobsPerUser, verify the HTTP endpoint returns 429.
      final HttpResponse<String> httpRefusal = request("GET", path, null, token);
      assertEquals(429, httpRefusal.statusCode(), "HTTP export past the cap must return 429");
      assertTrue(
          httpRefusal.body().contains("already have"),
          "The refusal explains the limit: " + httpRefusal.body());
    } finally {
      inFlight.forEach(BackgroundJobRows::delete);
    }
  }

  private Metric createMetric(TestNamespace ns, String suffix) {
    CreateMetric create =
        new CreateMetric()
            .withName(ns.prefix("csvjob_" + suffix))
            .withDescription("CSV async job integration test metric");
    return SdkClients.adminClient().metrics().create(create);
  }

  private String exportMetricCsv(Metric metric) throws Exception {
    String jobId =
        startJob(
            "GET",
            "/v1/metrics/name/" + metric.getFullyQualifiedName() + "/exportAsync",
            null,
            adminToken());
    awaitJobStatus(jobId, "COMPLETED");
    HttpResponse<String> result =
        request("GET", "/v1/csvAsyncJobs/" + jobId + "/result", null, adminToken());
    assertEquals(200, result.statusCode());
    return result.body();
  }

  private String startJob(String method, String path, String body, String token)
      throws IOException, InterruptedException {
    return CLIENT.startJob(method, path, body, token);
  }

  private JsonNode awaitJobStatus(String jobId, String expectedStatus) {
    return CLIENT.awaitJobStatus(jobId, expectedStatus);
  }

  private JsonNode findJobInList(String jobId) throws IOException, InterruptedException {
    JsonNode match = null;
    for (JsonNode job : CLIENT.listJobs()) {
      if (jobId.equals(job.path("jobId").asText())) {
        match = job;
      }
    }
    return match;
  }

  private HttpResponse<String> request(String method, String path, String body, String token)
      throws IOException, InterruptedException {
    return CLIENT.request(method, path, body, token);
  }

  private String adminToken() {
    return SdkClients.getAdminToken();
  }

  private String firstLine(String body) {
    int newline = body.indexOf('\n');
    return newline > 0 ? body.substring(0, newline) : body;
  }
}
