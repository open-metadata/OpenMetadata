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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.operator.OMJobOperatorApplication.parseWatchNamespaces;
import static org.openmetadata.operator.OMJobOperatorApplication.registerReconcilers;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import io.javaoperatorsdk.operator.Operator;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.config.OperatorConfig;
import org.openmetadata.operator.controller.CronOMJobReconciler;
import org.openmetadata.operator.controller.OMJobReconciler;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.model.OMJobResource;

class OMJobOperatorWatchNamespacesTest {

  private static final Duration REACT_TIMEOUT = Duration.ofSeconds(15);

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
    assertEquals(Set.of(), parseWatchNamespaces(" all "));
  }

  @Test
  void parseKeepsEveryListedNamespace() {
    assertEquals(List.of("team-a"), List.copyOf(parseWatchNamespaces("team-a")));
    assertEquals(
        List.of("team-a", "team-b", "team-c"),
        List.copyOf(parseWatchNamespaces(" team-a, team-b ,,team-c,team-a ")));
  }

  @Test
  void reconcilesOMJobsInEveryListedNamespaceAndNoOthers() throws InterruptedException {
    OperatorConfig config = new OperatorConfig();
    registerReconcilers(
        operator,
        parseWatchNamespaces("team-a,team-b"),
        new OMJobReconciler(config),
        new CronOMJobReconciler(config));
    operator.start();

    createOMJob("unwatched", "team-c");
    createOMJob("second-listed", "team-b");
    createOMJob("first-listed", "team-a");

    assertTrue(
        awaitPods("team-a", REACT_TIMEOUT),
        "OMJob in the first listed namespace was not reconciled");
    assertTrue(
        awaitPods("team-b", REACT_TIMEOUT),
        "OMJob in the second listed namespace was not reconciled");
    // team-c was created first, so by now a watch on it would already have produced a pod.
    assertFalse(
        awaitPods("team-c", Duration.ofSeconds(2)),
        "OMJob outside the watched namespaces was reconciled");
  }

  @Test
  void emptyNamespaceSetWatchesAllNamespaces() throws InterruptedException {
    registerReconcilers(operator, Set.of(), new OMJobReconciler(new OperatorConfig()));
    operator.start();

    createOMJob("anywhere", "team-z");

    assertTrue(awaitPods("team-z", REACT_TIMEOUT));
  }

  private void createOMJob(String name, String namespace) {
    OMJobResource omJob = serverShapedOMJob(name);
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

  private boolean awaitPods(String namespace, Duration timeout) throws InterruptedException {
    Instant deadline = Instant.now().plus(timeout);
    while (Instant.now().isBefore(deadline)) {
      if (!kubernetes.podNames(namespace).isEmpty()) {
        return true;
      }
      Thread.sleep(100);
    }
    return false;
  }
}
