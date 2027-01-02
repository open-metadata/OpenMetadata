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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.NAMESPACE;
import static org.openmetadata.operator.fixtures.ServerShapedOMJobs.serverShapedOMJob;

import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.operator.config.OperatorConfig;
import org.openmetadata.operator.fixtures.InMemoryKubernetes;
import org.openmetadata.operator.model.OMJobPhase;
import org.openmetadata.operator.model.OMJobResource;

/**
 * A running OMJob whose main pod was removed before the operator saw it complete (#40923), through
 * the reconciler with the real PodManager and EventPublisher.
 */
class OMJobReconcilerMissingMainPodTest {

  private static final String OMJOB_NAME = "om-job-mysql-metadata-a1b2c3d4";
  private static final String MAIN_POD_NAME = OMJOB_NAME + "-main";
  private static final String EXIT_HANDLER_POD_NAME = OMJOB_NAME + "-exit";
  private static final String UNREACHABLE_API_SERVER = "http://127.0.0.1:1";

  @Test
  void removedMainPodIsReportedAsFailedByTheExitHandler() {
    try (InMemoryKubernetes kubernetes = InMemoryKubernetes.start()) {
      final OMJobResource omJob = runningOMJob();
      final Context<OMJobResource> context = contextOf(kubernetes.client());
      final OMJobReconciler reconciler = new OMJobReconciler(new OperatorConfig());

      reconciler.reconcile(omJob, context);
      reconciler.reconcile(omJob, context);

      assertEquals(OMJobPhase.EXIT_HANDLER_RUNNING, omJob.getStatus().getPhase());
      assertEquals(List.of(EXIT_HANDLER_POD_NAME), kubernetes.podNames(NAMESPACE));
      assertEquals(List.of("failed"), pipelineStatusSentByExitHandler(kubernetes));
    }
  }

  @Test
  void runIsLeftAloneWhenKubernetesCannotSayWhetherItsPodExists() {
    try (KubernetesClient unreachable = unreachableClient()) {
      final OMJobResource omJob = runningOMJob();

      new OMJobReconciler(new OperatorConfig()).reconcile(omJob, contextOf(unreachable));

      assertEquals(OMJobPhase.RUNNING, omJob.getStatus().getPhase());
    }
  }

  /** Started long enough ago to be past the wait for a new pod to show up. */
  private static OMJobResource runningOMJob() {
    final OMJobResource omJob = serverShapedOMJob(OMJOB_NAME);
    omJob.getStatus().setPhase(OMJobPhase.RUNNING);
    omJob.getStatus().setMainPodName(MAIN_POD_NAME);
    omJob.getStatus().setStartTime(Instant.now().minusSeconds(3600));
    return omJob;
  }

  private static List<String> pipelineStatusSentByExitHandler(InMemoryKubernetes kubernetes) {
    return kubernetes
        .client()
        .pods()
        .inNamespace(NAMESPACE)
        .withName(EXIT_HANDLER_POD_NAME)
        .get()
        .getSpec()
        .getContainers()
        .getFirst()
        .getEnv()
        .stream()
        .filter(env -> "pipelineStatus".equals(env.getName()))
        .map(EnvVar::getValue)
        .toList();
  }

  private static KubernetesClient unreachableClient() {
    return new KubernetesClientBuilder()
        .withConfig(
            new ConfigBuilder()
                .withMasterUrl(UNREACHABLE_API_SERVER)
                .withRequestRetryBackoffLimit(0)
                .build())
        .build();
  }

  @SuppressWarnings("unchecked")
  private static Context<OMJobResource> contextOf(KubernetesClient client) {
    final Context<OMJobResource> context = mock(Context.class);
    when(context.getClient()).thenReturn(client);
    return context;
  }
}
