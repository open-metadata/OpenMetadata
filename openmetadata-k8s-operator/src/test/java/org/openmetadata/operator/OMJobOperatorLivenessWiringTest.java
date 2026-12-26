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

package org.openmetadata.operator;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.operator.OMJobOperatorApplication.startProgressCheck;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.NAMESPACE;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.service.HealthCheckService;
import org.openmetadata.operator.service.ReconcileProgressCheck;

/** How main connects the progress check to /health, over real HTTP. */
class OMJobOperatorLivenessWiringTest {

  private static final Duration INTERVAL = Duration.ofMillis(100);

  private final HttpClient http = HttpClient.newHttpClient();
  private InMemoryKubernetes kubernetes;
  private HealthCheckService healthService;
  private int port;

  @BeforeEach
  void setUp() throws IOException {
    kubernetes = InMemoryKubernetes.start();
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    healthService = new HealthCheckService(port);
    healthService.start();
  }

  @AfterEach
  void tearDown() {
    healthService.stop();
    kubernetes.close();
  }

  @Test
  void healthFailsOnceAnOMJobOutlivesTheGraceWithoutAStatus() throws Exception {
    OMJobResource omJob = serverShapedOMJob("never-reconciled");
    omJob.setStatus(null);
    kubernetes.client().resource(omJob).create();

    Optional<ReconcileProgressCheck> check =
        startProgressCheck(
            kubernetes.client(), Set.of(NAMESPACE), Duration.ofSeconds(1), INTERVAL, healthService);
    try {
      assertTrue(check.isPresent());
      await().atMost(Duration.ofSeconds(10)).until(() -> getHealth().statusCode() == 503);
    } finally {
      check.ifPresent(ReconcileProgressCheck::stop);
    }
  }

  @Test
  void zeroGraceLeavesHealthAsItWas() throws Exception {
    OMJobResource omJob = serverShapedOMJob("never-reconciled");
    omJob.setStatus(null);
    kubernetes.client().resource(omJob).create();

    Optional<ReconcileProgressCheck> check =
        startProgressCheck(
            kubernetes.client(), Set.of(NAMESPACE), Duration.ZERO, INTERVAL, healthService);

    assertTrue(check.isEmpty());
    HttpResponse<String> response = getHealth();
    assertEquals(200, response.statusCode());
    assertTrue(response.body().contains("\"message\":\"OK\""), response.body());
  }

  private HttpResponse<String> getHealth() throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).GET().build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
