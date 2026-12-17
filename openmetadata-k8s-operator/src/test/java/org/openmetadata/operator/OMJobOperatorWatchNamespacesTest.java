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
import static org.openmetadata.operator.OMJobOperatorApplication.parseWatchNamespaces;
import static org.openmetadata.operator.OMJobOperatorApplication.registerReconcilers;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.javaoperatorsdk.operator.Operator;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.config.OperatorConfig;
import org.openmetadata.operator.controller.CronOMJobReconciler;
import org.openmetadata.operator.controller.OMJobReconciler;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.model.CronOMJobResource;
import org.openmetadata.operator.model.CronOMJobSpec;
import org.openmetadata.operator.model.OMJobResource;

class OMJobOperatorWatchNamespacesTest {

  private static final String FIRST_LISTED = "team-a";
  private static final String SECOND_LISTED = "team-b";
  private static final String UNLISTED = "team-c";
  private static final String WATCHED = FIRST_LISTED + "," + SECOND_LISTED;
  private static final String EVERY_MINUTE = "* * * * *";
  private static final Duration REACT_TIMEOUT = Duration.ofSeconds(15);
  // The unlisted namespace's resource is created first, so a watch on it would already have
  // acted by the time both listed namespaces have.
  private static final Duration QUIET_PERIOD = Duration.ofSeconds(2);

  private InMemoryKubernetes kubernetes;
  private Operator operator;

  @BeforeEach
  void setUp() {
    kubernetes = InMemoryKubernetes.start();
    operator =
        new Operator(
            overrider ->
                overrider
                    .withKubernetesClient(kubernetes.client())
                    .checkingCRDAndValidateLocalModel(false));
  }

  @AfterEach
  void tearDown() {
    operator.stop();
    kubernetes.close();
  }

  @Test
  void parseTreatsUnsetBlankAndAllAsEveryNamespace() {
    assertEquals(Set.of(), parseWatchNamespaces(null));
    assertEquals(Set.of(), parseWatchNamespaces(""));
    assertEquals(Set.of(), parseWatchNamespaces("  "));
    assertEquals(Set.of(), parseWatchNamespaces("ALL"));
    assertEquals(Set.of(), parseWatchNamespaces(" ALL "));
  }

  @Test
  void parseReadsLowercaseAllAsANamespaceLikeTheHelmChart() {
    assertEquals(Set.of("all"), parseWatchNamespaces("all"));
  }

  @Test
  void parseKeepsEveryListedNamespace() {
    assertEquals(List.of(FIRST_LISTED), List.copyOf(parseWatchNamespaces(FIRST_LISTED)));
    assertEquals(
        List.of(FIRST_LISTED, SECOND_LISTED, UNLISTED),
        List.copyOf(
            parseWatchNamespaces(
                " "
                    + FIRST_LISTED
                    + ", "
                    + SECOND_LISTED
                    + " ,,"
                    + UNLISTED
                    + ","
                    + FIRST_LISTED)));
  }

  @Test
  void reconcilesOMJobsInEveryListedNamespaceAndNoOthers() {
    registerReconcilers(
        operator, parseWatchNamespaces(WATCHED), new OMJobReconciler(new OperatorConfig()));
    operator.start();

    createOMJob("unlisted", UNLISTED);
    createOMJob("second-listed", SECOND_LISTED);
    createOMJob("first-listed", FIRST_LISTED);

    awaitNonEmpty(() -> kubernetes.podNames(FIRST_LISTED));
    awaitNonEmpty(() -> kubernetes.podNames(SECOND_LISTED));
    awaitStaysEmpty(() -> kubernetes.podNames(UNLISTED));
  }

  @Test
  void schedulesCronOMJobsInEveryListedNamespaceAndNoOthers() {
    registerReconcilers(
        operator, parseWatchNamespaces(WATCHED), new CronOMJobReconciler(new OperatorConfig()));
    operator.start();

    createCronOMJob("unlisted", UNLISTED);
    createCronOMJob("second-listed", SECOND_LISTED);
    createCronOMJob("first-listed", FIRST_LISTED);

    awaitNonEmpty(() -> omJobNames(FIRST_LISTED));
    awaitNonEmpty(() -> omJobNames(SECOND_LISTED));
    awaitStaysEmpty(() -> omJobNames(UNLISTED));
  }

  @Test
  void emptyNamespaceSetWatchesAllNamespaces() {
    registerReconcilers(operator, Set.of(), new OMJobReconciler(new OperatorConfig()));
    operator.start();

    createOMJob("anywhere", UNLISTED);

    awaitNonEmpty(() -> kubernetes.podNames(UNLISTED));
  }

  private void createOMJob(final String name, final String namespace) {
    final OMJobResource omJob = serverShapedOMJob(name);
    omJob.getMetadata().setNamespace(namespace);
    omJob.getMetadata().setUid(null);
    omJob.setStatus(null);
    kubernetes
        .client()
        .resources(OMJobResource.class)
        .inNamespace(namespace)
        .resource(omJob)
        .create();
  }

  private void createCronOMJob(final String name, final String namespace) {
    final CronOMJobSpec spec = new CronOMJobSpec();
    spec.setSchedule(EVERY_MINUTE);
    spec.setOmJobSpec(serverShapedOMJob(name).getSpec());
    final CronOMJobResource cronOMJob = new CronOMJobResource();
    cronOMJob.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(namespace).build());
    cronOMJob.setSpec(spec);
    kubernetes
        .client()
        .resources(CronOMJobResource.class)
        .inNamespace(namespace)
        .resource(cronOMJob)
        .create();
  }

  private List<String> omJobNames(final String namespace) {
    return kubernetes
        .client()
        .resources(OMJobResource.class)
        .inNamespace(namespace)
        .list()
        .getItems()
        .stream()
        .map(omJob -> omJob.getMetadata().getName())
        .toList();
  }

  private static void awaitNonEmpty(final Callable<List<String>> names) {
    await().atMost(REACT_TIMEOUT).until(() -> !names.call().isEmpty());
  }

  private static void awaitStaysEmpty(final Callable<List<String>> names) {
    await()
        .during(QUIET_PERIOD)
        .atMost(QUIET_PERIOD.plusSeconds(1))
        .until(() -> names.call().isEmpty());
  }
}
