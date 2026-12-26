/*
 *  Copyright 2021 Collate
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

package org.openmetadata.operator.service;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.NAMESPACE;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.fixtures.MutableClock;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.service.HealthCheckService.HealthStatus;

/** /health and /ready over real HTTP, as the kubelet's probes call them. */
class HealthCheckServiceTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final HealthStatus LIVE = new HealthStatus(true, true, "reconciling");
  private static final HealthStatus STALLED = new HealthStatus(false, true, "1 OMJob stalled");

  private final HttpClient http = HttpClient.newHttpClient();
  private HealthCheckService healthService;
  private int port;

  @BeforeEach
  void startServer() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    healthService = new HealthCheckService(port);
    healthService.start();
  }

  @AfterEach
  void stopServer() {
    healthService.stop();
  }

  @Test
  void healthIsUpWhenNoLivenessCheckIsConfigured() throws Exception {
    HttpResponse<String> response = get("/health");

    assertEquals(200, response.statusCode());
    assertEquals("UP", JSON.readTree(response.body()).get("status").asText());
  }

  @Test
  void healthIsUpWithTheCheckMessageWhileTheLivenessCheckPasses() throws Exception {
    healthService.setLivenessCheck(() -> LIVE);

    HttpResponse<String> response = get("/health");

    assertEquals(200, response.statusCode());
    assertEquals("reconciling", JSON.readTree(response.body()).get("message").asText());
  }

  @Test
  void healthIsDownWithTheCheckMessageWhileTheLivenessCheckFails() throws Exception {
    String message = "1 OMJob and 0 CronOMJob resources: OMJob \"ns\"/a";
    healthService.setLivenessCheck(() -> new HealthStatus(false, true, message));

    HttpResponse<String> response = get("/health");

    assertEquals(503, response.statusCode());
    JsonNode body = JSON.readTree(response.body());
    assertEquals("DOWN", body.get("status").asText());
    assertEquals(message, body.get("message").asText());
  }

  @Test
  void healthFollowsTheLatestVerdictWithoutARestart() throws Exception {
    AtomicReference<HealthStatus> verdict = new AtomicReference<>(STALLED);
    healthService.setLivenessCheck(verdict::get);
    assertEquals(503, get("/health").statusCode());

    verdict.set(LIVE);

    assertEquals(200, get("/health").statusCode());
  }

  @Test
  void readinessDoesNotDependOnTheLivenessCheck() throws Exception {
    healthService.setLivenessCheck(() -> STALLED);
    assertEquals(503, get("/ready").statusCode());

    healthService.setReady(true);

    assertEquals(200, get("/ready").statusCode());
  }

  @Test
  void healthFailsOnceAnOMJobGoesUnreconciledPastTheGrace() throws Exception {
    Duration grace = Duration.ofSeconds(60);
    try (InMemoryKubernetes kubernetes = InMemoryKubernetes.start()) {
      OMJobResource omJob = serverShapedOMJob("never-reconciled");
      omJob.setStatus(null);
      Instant created =
          Instant.parse(
              kubernetes.client().resource(omJob).create().getMetadata().getCreationTimestamp());
      MutableClock clock = new MutableClock(created);
      ReconcileProgressCheck check =
          new ReconcileProgressCheck(
              kubernetes.client(),
              Set.of(NAMESPACE),
              grace,
              clock,
              healthService.getMeterRegistry());
      healthService.setLivenessCheck(check::liveness);
      assertEquals(200, get("/health").statusCode());

      clock.set(created.plus(grace).plusSeconds(1));
      check.start(Duration.ofMillis(50));
      try {
        await().atMost(Duration.ofSeconds(10)).until(() -> get("/health").statusCode() == 503);
      } finally {
        check.stop();
      }
    }
  }

  private HttpResponse<String> get(String path) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
