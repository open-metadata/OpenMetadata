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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.NAMESPACE;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import io.fabric8.kubernetes.api.model.ListMetaBuilder;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.fixtures.MutableClock;
import org.openmetadata.operator.model.CronOMJobResource;
import org.openmetadata.operator.model.CronOMJobSpec;
import org.openmetadata.operator.model.OMJobPhase;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.model.OMJobResourceList;
import org.openmetadata.operator.model.OMJobStatus;
import org.openmetadata.operator.service.HealthCheckService.HealthStatus;
import org.openmetadata.operator.service.ReconcileProgressCheck.Outcome;
import org.openmetadata.operator.service.ReconcileProgressCheck.ProgressResult;

/**
 * The progress check against an API server that stores and lists OMJobs and CronOMJobs, with a
 * clock the test moves instead of sleeping through the grace period. The server stamps each
 * resource's creation time itself, so every test measures from the stamp it returns.
 */
class ReconcileProgressCheckTest {

  private static final Duration GRACE = Duration.ofSeconds(300);
  private static final String UNWATCHED_NAMESPACE = "unwatched";
  private static final String FORBIDDEN_NAMESPACE = "forbidden";
  private static final String API_PATH = "/apis/pipelines.openmetadata.org/v1/namespaces/";
  private static final String FIRST_PAGE = "?limit=" + ReconcileProgressCheck.PAGE_SIZE;

  private InMemoryKubernetes kubernetes;
  private MutableClock clock;
  private MeterRegistry meterRegistry;

  @BeforeEach
  void setUp() {
    kubernetes = InMemoryKubernetes.start();
    clock = new MutableClock(Instant.now());
    meterRegistry = new SimpleMeterRegistry();
  }

  @AfterEach
  void tearDown() {
    kubernetes.close();
  }

  @Test
  void omJobWithoutStatusPastTheGraceFailsLiveness() {
    Instant created = createOMJob(NAMESPACE, "stalled", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    HealthStatus liveness = check.liveness();
    assertFalse(liveness.isHealthy());
    assertTrue(liveness.message().contains("OMJob " + NAMESPACE + "/stalled"), liveness.message());
    assertEquals(1.0, unreconciledGauge("OMJob"));
    assertEquals(0.0, unreconciledGauge("CronOMJob"));
  }

  @Test
  void omJobWithoutStatusInsideTheGraceKeepsLivenessUp() {
    Instant created = createOMJob(NAMESPACE, "new", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).minusSeconds(1));

    assertTrue(check.liveness().isHealthy());
    assertEquals(Outcome.PROGRESSING, check.lastResult().outcome());
    assertEquals(0.0, unreconciledGauge("OMJob"));
  }

  @Test
  void reconciledOMJobKeepsLivenessUp() {
    OMJobStatus status = new OMJobStatus();
    status.setPhase(OMJobPhase.RUNNING);
    Instant created = createOMJob(NAMESPACE, "running", status);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertTrue(check.liveness().isHealthy());
    assertEquals(Outcome.PROGRESSING, check.lastResult().outcome());
  }

  @Test
  void livenessRecoversOnceTheOperatorWritesTheStatus() {
    Instant created = createOMJob(NAMESPACE, "late", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));
    runAt(check, created.plus(GRACE).plusSeconds(1));
    assertFalse(check.liveness().isHealthy());

    OMJobResource stored =
        kubernetes
            .client()
            .resources(OMJobResource.class)
            .inNamespace(NAMESPACE)
            .withName("late")
            .get();
    stored.setStatus(new OMJobStatus());
    kubernetes.client().resource(stored).updateStatus();
    runAt(check, created.plus(GRACE).plusSeconds(31));

    assertTrue(check.liveness().isHealthy());
    assertEquals(Outcome.PROGRESSING, check.lastResult().outcome());
  }

  @Test
  void cronOMJobWithoutStatusPastTheGraceFailsLiveness() {
    Instant created = createCronOMJob(NAMESPACE, "nightly");
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    HealthStatus liveness = check.liveness();
    assertFalse(liveness.isHealthy());
    assertTrue(
        liveness.message().contains("CronOMJob " + NAMESPACE + "/nightly"), liveness.message());
    assertEquals(1.0, unreconciledGauge("CronOMJob"));
    assertEquals(0.0, unreconciledGauge("OMJob"));
  }

  @Test
  void backlogCreatedBeforeTheOperatorStartedGetsTheWholeGrace() {
    Instant created = createOMJob(NAMESPACE, "backlog", null);
    Instant operatorStart = created.plus(Duration.ofHours(1));
    ReconcileProgressCheck check = startedAt(operatorStart, Set.of(NAMESPACE));

    runAt(check, operatorStart.plus(GRACE).minusSeconds(1));
    assertTrue(check.liveness().isHealthy());

    runAt(check, operatorStart.plus(GRACE).plusSeconds(1));
    assertFalse(check.liveness().isHealthy());
  }

  @Test
  void omJobBeingDeletedKeepsLivenessUp() {
    Instant created = createOMJob(NAMESPACE, "deleting", null, "test/hold");
    kubernetes
        .client()
        .resources(OMJobResource.class)
        .inNamespace(NAMESPACE)
        .withName("deleting")
        .delete();
    assertNotNull(
        kubernetes
            .client()
            .resources(OMJobResource.class)
            .inNamespace(NAMESPACE)
            .withName("deleting")
            .get()
            .getMetadata()
            .getDeletionTimestamp());
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertTrue(check.liveness().isHealthy());
    assertEquals(Outcome.PROGRESSING, check.lastResult().outcome());
  }

  @Test
  void namespacesTheOperatorDoesNotWatchAreIgnored() {
    Instant created = createOMJob(UNWATCHED_NAMESPACE, "elsewhere", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertTrue(check.liveness().isHealthy());
    assertEquals(Outcome.PROGRESSING, check.lastResult().outcome());
  }

  @Test
  void everyWatchedNamespaceIsChecked() {
    Instant created = createOMJob("second", "stalled", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE, "second"));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertFalse(check.liveness().isHealthy());
  }

  @Test
  void noWatchedNamespacesMeansEveryNamespaceIsChecked() {
    Instant created = createOMJob(UNWATCHED_NAMESPACE, "stalled", null);
    ReconcileProgressCheck check = startedAt(created, Set.of());

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertFalse(check.liveness().isHealthy());
  }

  @Test
  void stallCountsEveryResourceAndNamesTheFirstFive() {
    List<String> names = List.of("a", "b", "c", "d", "e", "f", "g");
    Instant lastCreated =
        names.stream()
            .map(name -> createOMJob(NAMESPACE, name, null))
            .max(Instant::compareTo)
            .orElseThrow();
    ReconcileProgressCheck check = startedAt(lastCreated, Set.of(NAMESPACE));

    runAt(check, lastCreated.plus(GRACE).plusSeconds(1));

    ProgressResult result = check.lastResult();
    assertEquals(7, result.stalledOMJobs());
    assertEquals(ReconcileProgressCheck.MAX_SAMPLE, result.sample().size());
    String message = check.liveness().message();
    assertTrue(message.startsWith("7 OMJob and 0 CronOMJob resources"), message);
    assertEquals(7.0, unreconciledGauge("OMJob"));
  }

  @Test
  void readsEveryPageOfAListing() {
    Instant created = Instant.parse("2026-12-20T10:00:00Z");
    String omJobs = API_PATH + NAMESPACE + "/omjobs";
    kubernetes.answerGet(omJobs + FIRST_PAGE, 200, page("page-2", unreconciled("p1", created)));
    kubernetes.answerGet(
        omJobs + "?continue=page-2&limit=" + ReconcileProgressCheck.PAGE_SIZE,
        200,
        page(null, unreconciled("p2", created)));
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertEquals(2, check.lastResult().stalledOMJobs());
    assertEquals(
        List.of("OMJob " + NAMESPACE + "/p1", "OMJob " + NAMESPACE + "/p2"),
        check.lastResult().sample());
  }

  @Test
  void aForbiddenNamespaceDoesNotHideAStallInAnother() {
    forbidListingIn(FORBIDDEN_NAMESPACE);
    Instant created = createOMJob(NAMESPACE, "stalled", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE, FORBIDDEN_NAMESPACE));

    runAt(check, created.plus(GRACE).plusSeconds(1));

    assertEquals(Outcome.STALLED, check.lastResult().outcome());
    assertEquals(2, check.lastResult().failedLists());
    assertFalse(check.liveness().isHealthy());
  }

  @Test
  void anApiOutageReplacesAnEarlierStallAndKeepsLivenessUp() {
    Instant created = createOMJob(NAMESPACE, "stalled", null);
    ReconcileProgressCheck check = startedAt(created, Set.of(NAMESPACE));
    runAt(check, created.plus(GRACE).plusSeconds(1));
    assertFalse(check.liveness().isHealthy());

    forbidListingIn(NAMESPACE);
    runAt(check, created.plus(GRACE).plusSeconds(31));

    HealthStatus liveness = check.liveness();
    assertEquals(Outcome.UNKNOWN, check.lastResult().outcome());
    assertTrue(liveness.isHealthy());
    assertFalse(liveness.isK8sApiAccessible());
    assertEquals(2.0, failureCount());
  }

  @Test
  void unreachableApiServerKeepsLivenessUpAndCountsTheFailure() throws IOException {
    try (KubernetesClient unreachable = clientForClosedPort()) {
      ReconcileProgressCheck check =
          new ReconcileProgressCheck(unreachable, Set.of(NAMESPACE), GRACE, clock, meterRegistry);

      runAt(check, clock.instant().plus(GRACE).plusSeconds(1));

      assertEquals(Outcome.UNKNOWN, check.lastResult().outcome());
      assertTrue(check.liveness().isHealthy());
      assertEquals(2.0, failureCount());
      assertEquals(0.0, lastSuccessGauge());
    }
  }

  @Test
  void livenessIsUpBeforeTheFirstCheckCompletes() {
    ReconcileProgressCheck check = startedAt(clock.instant(), Set.of(NAMESPACE));

    assertNull(check.lastResult());
    assertTrue(check.liveness().isHealthy());
  }

  @Test
  void scheduledRunsRecordTheirResult() {
    createOMJob(NAMESPACE, "running", new OMJobStatus());
    ReconcileProgressCheck check = startedAt(clock.instant(), Set.of(NAMESPACE));

    check.start(Duration.ofMillis(50));
    try {
      await().atMost(Duration.ofSeconds(10)).until(() -> check.lastResult() != null);
      assertEquals(Outcome.PROGRESSING, check.lastResult().outcome());
      assertEquals((double) clock.instant().getEpochSecond(), lastSuccessGauge());
    } finally {
      check.stop();
    }
  }

  @Test
  void stoppingTheCheckOnShutdownKeepsTheLastResult() {
    createOMJob(NAMESPACE, "running", new OMJobStatus());
    ReconcileProgressCheck check = startedAt(clock.instant(), Set.of(NAMESPACE));
    check.start(Duration.ofMillis(50));
    await().atMost(Duration.ofSeconds(10)).until(() -> check.lastResult() != null);

    check.stop();

    HealthStatus liveness = check.liveness();
    assertTrue(liveness.isHealthy(), liveness.message());
  }

  @Test
  void livenessFailsWhenTheCheckStopsOnAnUnexpectedError() {
    KubernetesClient broken = mock(KubernetesClient.class);
    when(broken.resources(OMJobResource.class))
        .thenThrow(new IllegalStateException("informer cache corrupted"));
    ReconcileProgressCheck check =
        new ReconcileProgressCheck(broken, Set.of(NAMESPACE), GRACE, clock, meterRegistry);

    check.start(Duration.ofMillis(50));
    try {
      await().atMost(Duration.ofSeconds(10)).until(() -> !check.liveness().isHealthy());
      String message = check.liveness().message();
      assertTrue(message.contains("informer cache corrupted"), message);
    } finally {
      check.stop();
    }
  }

  @Test
  void graceEndsStrictlyAfterItsLastSecond() {
    Instant created = Instant.parse("2026-12-20T10:00:00Z");
    OMJobResource omJob = unreconciled("edge", created);

    assertFalse(ReconcileProgressCheck.isUnreconciled(omJob, created, GRACE, created.plus(GRACE)));
    assertTrue(
        ReconcileProgressCheck.isUnreconciled(
            omJob, created, GRACE, created.plus(GRACE).plusMillis(1)));
  }

  private ReconcileProgressCheck startedAt(Instant operatorStart, Set<String> namespaces) {
    clock.set(operatorStart);
    return new ReconcileProgressCheck(kubernetes.client(), namespaces, GRACE, clock, meterRegistry);
  }

  private void runAt(ReconcileProgressCheck check, Instant instant) {
    clock.set(instant);
    check.run();
  }

  private double unreconciledGauge(String kind) {
    return meterRegistry
        .get("omjob_operator_unreconciled_resources")
        .tag("kind", kind)
        .gauge()
        .value();
  }

  private double failureCount() {
    return meterRegistry.get("omjob_operator_progress_check_failures").counter().count();
  }

  private double lastSuccessGauge() {
    return meterRegistry
        .get("omjob_operator_progress_check_last_success_timestamp_seconds")
        .gauge()
        .value();
  }

  private void forbidListingIn(String namespace) {
    for (String plural : List.of("omjobs", "cronomjobs")) {
      kubernetes.answerGet(
          API_PATH + namespace + "/" + plural + FIRST_PAGE,
          403,
          new StatusBuilder()
              .withCode(403)
              .withReason("Forbidden")
              .withMessage(plural + " is forbidden in " + namespace)
              .build());
    }
  }

  private Instant createOMJob(
      String namespace, String name, OMJobStatus status, String... finalizers) {
    OMJobResource omJob = serverShapedOMJob(name);
    omJob.getMetadata().setNamespace(namespace);
    omJob.getMetadata().setFinalizers(List.of(finalizers));
    omJob.setStatus(status);
    return Instant.parse(
        kubernetes.client().resource(omJob).create().getMetadata().getCreationTimestamp());
  }

  private Instant createCronOMJob(String namespace, String name) {
    CronOMJobSpec spec = new CronOMJobSpec();
    spec.setSchedule("*/15 * * * *");
    spec.setOmJobSpec(serverShapedOMJob(name).getSpec());
    CronOMJobResource cronOMJob = new CronOMJobResource();
    cronOMJob.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(namespace).build());
    cronOMJob.setSpec(spec);
    return Instant.parse(
        kubernetes.client().resource(cronOMJob).create().getMetadata().getCreationTimestamp());
  }

  private static OMJobResource unreconciled(String name, Instant created) {
    OMJobResource omJob = serverShapedOMJob(name);
    omJob.getMetadata().setCreationTimestamp(created.toString());
    omJob.setStatus(null);
    return omJob;
  }

  private static OMJobResourceList page(String continueToken, OMJobResource... items) {
    OMJobResourceList list = new OMJobResourceList();
    list.setMetadata(new ListMetaBuilder().withContinue(continueToken).build());
    list.setItems(List.of(items));
    return list;
  }

  private static KubernetesClient clientForClosedPort() throws IOException {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    Config config =
        new ConfigBuilder(Config.empty())
            .withMasterUrl("http://127.0.0.1:" + port)
            .withRequestRetryBackoffLimit(0)
            .build();
    return new KubernetesClientBuilder().withConfig(config).build();
  }
}
