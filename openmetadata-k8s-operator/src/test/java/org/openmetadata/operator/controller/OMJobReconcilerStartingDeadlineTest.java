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

package org.openmetadata.operator.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.operator.controller.OMJobReconciler.REASON_MISSED_START_DEADLINE;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.NAMESPACE;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import io.javaoperatorsdk.operator.api.reconciler.Context;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.config.OperatorConfig;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.model.OMJobPhase;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.service.PodManager;

/**
 * The starting deadline of an OMJob (#40496), through the reconciler with the real PodManager and
 * EventPublisher against an in-memory API server: an OMJob first handled past its deadline fails
 * and creates no pod, and every other OMJob starts as before.
 */
class OMJobReconcilerStartingDeadlineTest {

  private static final String OMJOB_NAME = "om-cronomjob-mysql-metadata-1792052520";
  private static final int DEADLINE_SECONDS = 60;

  private InMemoryKubernetes kubernetes;
  private OMJobReconciler reconciler;
  private Context<OMJobResource> context;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    kubernetes = InMemoryKubernetes.start();
    reconciler = new OMJobReconciler(new OperatorConfig());
    context = mock(Context.class);
    when(context.getClient()).thenReturn(kubernetes.client());
  }

  @AfterEach
  void tearDown() {
    kubernetes.close();
  }

  @Test
  void omJobHandledPastItsDeadlineFailsWithoutCreatingPods() {
    final OMJobResource omJob = pendingOMJob(DEADLINE_SECONDS, Instant.now().minusSeconds(3600));

    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.FAILED, omJob.getStatus().getPhase());
    assertTrue(omJob.getStatus().getMessage().startsWith(REASON_MISSED_START_DEADLINE));
    assertEquals(List.of(), kubernetes.podNames(NAMESPACE));
    assertEquals(1, kubernetes.events(NAMESPACE, REASON_MISSED_START_DEADLINE).size());
  }

  @Test
  void missedOMJobStartsNoExitHandlerOnLaterReconciles() {
    final OMJobResource omJob = pendingOMJob(DEADLINE_SECONDS, Instant.now().minusSeconds(3600));

    reconciler.reconcile(omJob, context);
    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.FAILED, omJob.getStatus().getPhase());
    assertEquals(List.of(), kubernetes.podNames(NAMESPACE));
  }

  @Test
  void omJobHandledWithinItsDeadlineStartsItsMainPod() {
    final OMJobResource omJob = pendingOMJob(DEADLINE_SECONDS, Instant.now().minusSeconds(10));

    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.RUNNING, omJob.getStatus().getPhase());
    assertEquals(List.of(omJob.getStatus().getMainPodName()), kubernetes.podNames(NAMESPACE));
  }

  @Test
  void omJobWithoutDeadlineStartsHoweverOldItIs() {
    final OMJobResource omJob = pendingOMJob(null, Instant.now().minusSeconds(86_400));

    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.RUNNING, omJob.getStatus().getPhase());
    assertEquals(1, kubernetes.podNames(NAMESPACE).size());
  }

  @Test
  void zeroDeadlineMeansNoDeadline() {
    final OMJobResource omJob = pendingOMJob(0, Instant.now().minusSeconds(86_400));

    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.RUNNING, omJob.getStatus().getPhase());
  }

  @Test
  void lateOMJobWhoseMainPodAlreadyExistsKeepsRunning() {
    final OMJobResource omJob = pendingOMJob(DEADLINE_SECONDS, Instant.now().minusSeconds(3600));
    new PodManager(kubernetes.client()).createMainPod(omJob);

    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.RUNNING, omJob.getStatus().getPhase());
    assertEquals(List.of(), kubernetes.events(NAMESPACE, REASON_MISSED_START_DEADLINE));
  }

  @Test
  void unreadableCreationTimestampStartsTheOMJob() {
    final OMJobResource omJob = pendingOMJob(DEADLINE_SECONDS, Instant.now().minusSeconds(3600));
    omJob.getMetadata().setCreationTimestamp("not-a-timestamp");

    reconciler.reconcile(omJob, context);

    assertEquals(OMJobPhase.RUNNING, omJob.getStatus().getPhase());
  }

  private static OMJobResource pendingOMJob(final Integer deadlineSeconds, final Instant created) {
    final OMJobResource omJob = serverShapedOMJob(OMJOB_NAME);
    omJob.getSpec().setStartingDeadlineSeconds(deadlineSeconds);
    omJob.getMetadata().setCreationTimestamp(created.toString());
    return omJob;
  }
}
