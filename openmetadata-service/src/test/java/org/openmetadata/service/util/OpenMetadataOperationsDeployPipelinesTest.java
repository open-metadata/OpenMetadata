/*
 *  Copyright 2025 Collate.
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

package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.type.EntityReference;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParseResult;

class OpenMetadataOperationsDeployPipelinesTest {

  private static final Duration PREVIOUS_FIXED_TIMEOUT = Duration.ofMinutes(2);

  private static List<String> row(String status) {
    return List.of("pipeline", "metadata", "service", status);
  }

  @Test
  void chunkDeadlineScalesWithChunkSize() {
    assertEquals(Duration.ofSeconds(600), OpenMetadataOperations.deployChunkTimeout(20, 30));
    assertEquals(Duration.ofSeconds(3000), OpenMetadataOperations.deployChunkTimeout(100, 30));
  }

  @Test
  void defaultChunkDeadlineExceedsThePreviousFixedTimeout() {
    Duration deadline = OpenMetadataOperations.deployChunkTimeout(20, 30);

    assertTrue(
        deadline.compareTo(PREVIOUS_FIXED_TIMEOUT) > 0,
        "a chunk of 20 sequential deploys needs more than the previous fixed 2 minute deadline");
  }

  @Test
  void chunkDeadlineNeverDropsBelowTheFloor() {
    assertEquals(PREVIOUS_FIXED_TIMEOUT, OpenMetadataOperations.deployChunkTimeout(1, 5));
    assertEquals(PREVIOUS_FIXED_TIMEOUT, OpenMetadataOperations.deployChunkTimeout(4, 1));
  }

  @Test
  void defaultOptionsAreAccepted() {
    assertTrue(OpenMetadataOperations.isValidDeployOptions(20, 30));
    assertTrue(OpenMetadataOperations.isValidDeployOptions(1, 1));
  }

  @Test
  void nonPositiveChunkSizeIsRejected() {
    assertFalse(OpenMetadataOperations.isValidDeployOptions(0, 30));
    assertFalse(OpenMetadataOperations.isValidDeployOptions(-1, 30));
  }

  @Test
  void nonPositiveSecondsPerPipelineIsRejected() {
    assertFalse(OpenMetadataOperations.isValidDeployOptions(20, 0));
    assertFalse(OpenMetadataOperations.isValidDeployOptions(20, -5));
  }

  private static ParseResult parseDeployPipelines(String... args) {
    String[] argv = new String[args.length + 3];
    argv[0] = "-c";
    argv[1] = "unused.yaml";
    argv[2] = "deploy-pipelines";
    System.arraycopy(args, 0, argv, 3, args.length);

    return new CommandLine(new OpenMetadataOperations()).parseArgs(argv);
  }

  private static int optionValue(ParseResult parsed, String option, int fallback) {
    return parsed.subcommand().matchedOptionValue(option, fallback);
  }

  @Test
  void chunkSizeAndBudgetOptionsAreBound() {
    ParseResult parsed = parseDeployPipelines("--chunk-size", "5", "--seconds-per-pipeline", "45");

    assertEquals(5, optionValue(parsed, "--chunk-size", -1));
    assertEquals(45, optionValue(parsed, "--seconds-per-pipeline", -1));
    assertEquals(Duration.ofSeconds(225), OpenMetadataOperations.deployChunkTimeout(5, 45));
  }

  @Test
  void omittedOptionsFallBackToTheDocumentedDefaults() {
    CommandSpec spec = parseDeployPipelines().subcommand().commandSpec();

    assertEquals("20", spec.findOption("--chunk-size").defaultValue());
    assertEquals("30", spec.findOption("--seconds-per-pipeline").defaultValue());
  }

  @Test
  void failedRowsAreDetected() {
    assertTrue(
        OpenMetadataOperations.hasDeployFailures(
            List.of(row("DEPLOYED"), row("FAILED - 500: airflow unreachable"))));
  }

  @Test
  void unknownAndMissingResponseRowsAreDetectedAsFailures() {
    assertTrue(
        OpenMetadataOperations.hasDeployFailures(List.of(row("DEPLOYED"), row("UNKNOWN"))),
        "UNKNOWN deploy status must cause a non-zero exit code");
    assertTrue(
        OpenMetadataOperations.hasDeployFailures(List.of(row("DEPLOYED"), row("NO_RESPONSE"))),
        "NO_RESPONSE deploy status must cause a non-zero exit code");
  }

  @Test
  void deployedRowsAreNotFailures() {
    assertFalse(
        OpenMetadataOperations.hasDeployFailures(List.of(row("DEPLOYED"), row("DEPLOYED"))));
  }

  @Test
  void emptyStatusesAreNotFailures() {
    assertFalse(OpenMetadataOperations.hasDeployFailures(List.of()));
  }

  @Test
  void invalidCliOptionsReturnNonZeroExitCode() {
    int exitCode =
        new CommandLine(new OpenMetadataOperations())
            .execute("-c", "unused.yaml", "deploy-pipelines", "--chunk-size", "0");

    assertEquals(1, exitCode);
  }

  @Test
  void updatePipelineStatusesMarksMissingCodeAndMissingEntriesAsFailures() {
    List<IngestionPipeline> pipelines =
        List.of(
            pipeline("ok", false), pipeline("missing_code", false), pipeline("truncated", false));
    List<List<String>> statuses = new ArrayList<>();

    OpenMetadataOperations.updatePipelineStatuses(
        pipelines, "[{\"code\":200},{\"reason\":\"no status code\"}]", statuses);

    assertEquals(3, statuses.size());
    assertEquals("DEPLOYED", statuses.get(0).get(3));
    assertEquals("UNKNOWN", statuses.get(1).get(3));
    assertEquals("NO_RESPONSE", statuses.get(2).get(3));
    assertTrue(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  @Test
  void updatePipelineStatusesHandlesNullEntryWithoutLosingOtherRows() {
    List<IngestionPipeline> pipelines =
        List.of(pipeline("first", false), pipeline("second", false));
    List<List<String>> statuses = new ArrayList<>();

    OpenMetadataOperations.updatePipelineStatuses(pipelines, "[{\"code\":201},null]", statuses);

    assertEquals(2, statuses.size());
    assertEquals("DEPLOYED", statuses.get(0).get(3));
    assertEquals("NO_RESPONSE", statuses.get(1).get(3));
    assertTrue(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  @Test
  void updatePipelineStatusesMarksAllFailedOnInvalidOrNullBody() {
    List<IngestionPipeline> pipelines =
        List.of(pipeline("first", false), pipeline("second", false));

    List<List<String>> invalidJsonStatuses = new ArrayList<>();
    OpenMetadataOperations.updatePipelineStatuses(pipelines, "not-json", invalidJsonStatuses);
    assertEquals(2, invalidJsonStatuses.size());
    assertTrue(OpenMetadataOperations.hasDeployFailures(invalidJsonStatuses));

    List<List<String>> nullBodyStatuses = new ArrayList<>();
    OpenMetadataOperations.updatePipelineStatuses(pipelines, "null", nullBodyStatuses);
    assertEquals(2, nullBodyStatuses.size());
    assertTrue(OpenMetadataOperations.hasDeployFailures(nullBodyStatuses));
  }

  @Test
  void deployPipelineChunkDetectsPartialFailureOverHttp() throws IOException {
    List<IngestionPipeline> chunk = List.of(pipeline("ok", false), pipeline("broken", false));
    List<List<String>> statuses =
        runChunkAgainstServer(
            200,
            "[{\"code\":200,\"platform\":\"Airflow\"},"
                + "{\"code\":500,\"platform\":\"Airflow\",\"reason\":\"DAG deploy failed\"}]",
            chunk);

    assertEquals(2, statuses.size());
    assertEquals("DEPLOYED", statuses.get(0).get(3));
    assertEquals("FAILED - 500: DAG deploy failed", statuses.get(1).get(3));
    assertTrue(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  @Test
  void deployPipelineChunkDetectsEmptyResponseArrayAsFailure() throws IOException {
    List<IngestionPipeline> chunk = List.of(pipeline("missing", false));
    List<List<String>> statuses = runChunkAgainstServer(200, "[]", chunk);

    assertEquals(1, statuses.size());
    assertEquals("NO_RESPONSE", statuses.getFirst().get(3));
    assertTrue(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  @Test
  void deployPipelineChunkDetectsNon200HttpResponseAsFailure() throws IOException {
    List<IngestionPipeline> chunk = List.of(pipeline("a", false), pipeline("b", false));
    List<List<String>> statuses = runChunkAgainstServer(503, "Service Unavailable", chunk);

    assertEquals(2, statuses.size());
    assertEquals("FAILED - HTTP 503", statuses.get(0).get(3));
    assertEquals("FAILED - HTTP 503", statuses.get(1).get(3));
    assertTrue(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  @Test
  void deployPipelineChunkSucceedsWhenAllPipelinesDeploy() throws IOException {
    List<IngestionPipeline> chunk = List.of(pipeline("a", false), pipeline("b", false));
    List<List<String>> statuses =
        runChunkAgainstServer(200, "[{\"code\":200},{\"code\":201}]", chunk);

    assertEquals(2, statuses.size());
    assertFalse(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  private static List<List<String>> runChunkAgainstServer(
      final int httpStatus, final String responseBody, final List<IngestionPipeline> chunk)
      throws IOException {
    final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/v1/services/ingestionPipelines/bulk/deploy",
        exchange -> {
          final byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(httpStatus, payload.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
          }
        });
    server.start();
    try {
      final String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
      final OpenMetadataOperations.DeployRequest request =
          new OpenMetadataOperations.DeployRequest(
              HttpClient.newHttpClient(), "test-token", baseUrl, Duration.ofSeconds(10));
      final List<List<String>> statuses = new ArrayList<>();
      OpenMetadataOperations.deployPipelineChunk(request, chunk, statuses);
      return statuses;
    } finally {
      server.stop(0);
    }
  }

  private static IngestionPipeline pipeline(String name, boolean serviceDeleted) {
    return new IngestionPipeline()
        .withId(UUID.randomUUID())
        .withName(name)
        .withPipelineType(PipelineType.METADATA)
        .withService(
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType("databaseService")
                .withName(name + "_service")
                .withDeleted(serviceDeleted));
  }

  @Test
  void pipelinesOfSoftDeletedServicesAreSkippedNotFailed() {
    IngestionPipeline live = pipeline("live", false);
    IngestionPipeline orphaned = pipeline("orphaned", true);
    List<List<String>> statuses = new ArrayList<>();

    List<IngestionPipeline> deployable =
        OpenMetadataOperations.skipPipelinesOfDeletedServices(List.of(live, orphaned), statuses);

    assertEquals(List.of(live), deployable);
    assertEquals(1, statuses.size());
    assertEquals("orphaned", statuses.getFirst().getFirst());
    assertTrue(statuses.getFirst().get(3).startsWith("SKIPPED"));
    assertFalse(OpenMetadataOperations.hasDeployFailures(statuses));
  }

  @Test
  void onlyDeployedPipelinesAreKept() {
    IngestionPipeline deployed = new IngestionPipeline().withName("a").withDeployed(true);
    IngestionPipeline neverDeployed = new IngestionPipeline().withName("b").withDeployed(false);
    IngestionPipeline unknown = new IngestionPipeline().withName("c");

    List<IngestionPipeline> kept =
        OpenMetadataOperations.keepDeployed(List.of(deployed, neverDeployed, unknown));

    assertEquals(List.of("a"), kept.stream().map(IngestionPipeline::getName).toList());
  }
}
