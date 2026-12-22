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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.EnvVarSource;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.api.model.PodSecurityContext;
import io.fabric8.kubernetes.api.model.SecurityContext;
import io.fabric8.kubernetes.api.model.Toleration;
import io.fabric8.kubernetes.api.model.TolerationBuilder;
import io.fabric8.kubernetes.api.model.VolumeBuilder;
import io.fabric8.kubernetes.api.model.VolumeMountBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.PodResource;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.model.OMJobSpec;
import org.openmetadata.operator.util.LabelBuilder;

/**
 * Test suite for PodManager.
 * Focuses on ensuring proper environment variable sanitization during pod creation.
 */
@ExtendWith(MockitoExtension.class)
class PodManagerTest {

  @Mock private KubernetesClient kubernetesClient;

  @Mock private MixedOperation<Pod, PodList, PodResource> podOperations;

  @Mock private PodResource podResource;

  private PodManager podManager;

  @BeforeEach
  void setUp() {
    podManager = new PodManager(kubernetesClient);
    when(kubernetesClient.pods()).thenReturn(podOperations);
  }

  @Test
  void testCreateMainPodWithEmptyValueFromEnvVar() {
    // Setup OMJob with problematic environment variables
    OMJobResource omJob = createOMJobWithEmptyValueFrom();

    // Setup mocks
    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    // Execute
    Pod result = podManager.createMainPod(omJob);

    // Verify pod was created
    assertNotNull(result);
    assertEquals("test-pod-main", result.getMetadata().getName());

    // Capture the pod that was created
    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    assertNotNull(capturedPod);

    // Verify environment variables were sanitized
    Container container = capturedPod.getSpec().getContainers().get(0);
    List<EnvVar> envVars = container.getEnv();

    // Find the config env var that had empty valueFrom
    EnvVar configEnv =
        envVars.stream().filter(e -> "config".equals(e.getName())).findFirst().orElse(null);

    assertNotNull(configEnv);
    assertNull(configEnv.getValueFrom(), "Empty valueFrom should have been removed");
  }

  @Test
  void testCreateExitHandlerPodWithEnvVarSanitization() {
    // Setup OMJob
    OMJobResource omJob = createOMJobWithEmptyValueFrom();
    omJob.getStatus().setMainPodExitCode(0);

    // Setup mocks
    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-pod-exit")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    // Execute
    Pod result = podManager.createExitHandlerPod(omJob);

    // Verify pod was created
    assertNotNull(result);

    // Capture the pod
    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    Container container = capturedPod.getSpec().getContainers().get(0);
    List<EnvVar> envVars = container.getEnv();

    // All env vars should be properly sanitized
    for (EnvVar envVar : envVars) {
      if (envVar.getValueFrom() != null) {
        // If valueFrom exists, it should have valid content
        assertTrue(
            envVar.getValueFrom().getConfigMapKeyRef() != null
                || envVar.getValueFrom().getSecretKeyRef() != null
                || envVar.getValueFrom().getFieldRef() != null
                || envVar.getValueFrom().getResourceFieldRef() != null,
            "valueFrom must have valid references");
      }
    }
  }

  @Test
  void testContainerSecurityContextDerivedFromPodSpec() {
    // Setup OMJob with pod security context
    OMJobResource omJob = createOMJobWithSecurityContext();

    // Setup mocks
    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    // Execute
    Pod result = podManager.createMainPod(omJob);

    // Verify pod was created
    assertNotNull(result);

    // Capture the pod that was created
    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    assertNotNull(capturedPod);

    // Verify container security context was derived from pod spec
    Container container = capturedPod.getSpec().getContainers().get(0);
    SecurityContext securityContext = container.getSecurityContext();

    assertNotNull(securityContext);
    // These should come from the pod spec's security context
    assertTrue(securityContext.getRunAsNonRoot(), "runAsNonRoot should match pod spec");
    assertEquals(1000L, securityContext.getRunAsUser(), "runAsUser should match pod spec");
    assertEquals(1000L, securityContext.getRunAsGroup(), "runAsGroup should match pod spec");
    // These are secure defaults always applied
    assertFalse(
        securityContext.getAllowPrivilegeEscalation(), "Should not allow privilege escalation");
    assertNotNull(securityContext.getCapabilities(), "Should have capabilities set");
    assertTrue(
        securityContext.getCapabilities().getDrop().contains("ALL"),
        "Should drop ALL capabilities");
  }

  @Test
  void testContainerSecurityContextWithoutPodSpec() {
    // Setup OMJob without pod security context
    OMJobResource omJob = createOMJobWithEmptyValueFrom();

    // Setup mocks
    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    // Execute
    Pod result = podManager.createMainPod(omJob);

    // Capture the pod
    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    Container container = capturedPod.getSpec().getContainers().get(0);
    SecurityContext securityContext = container.getSecurityContext();

    assertNotNull(securityContext);
    // Secure defaults should still be applied
    assertFalse(securityContext.getAllowPrivilegeEscalation());
    assertNotNull(securityContext.getCapabilities());
    assertTrue(securityContext.getCapabilities().getDrop().contains("ALL"));
  }

  @Test
  void testCreateMainPodWithLongOMJobNameUsesSafePodNameAndLabels() {
    OMJobResource omJob = createOMJobWithEmptyValueFrom("a".repeat(253));

    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("safe-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    podManager.createMainPod(omJob);

    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    String podName = capturedPod.getMetadata().getName();
    assertTrue(podName.length() <= 253);
    assertTrue(podName.endsWith("-main"));

    String omJobLabel = capturedPod.getMetadata().getLabels().get(LabelBuilder.LABEL_OMJOB_NAME);
    assertEquals(63, omJobLabel.length());
    assertTrue(omJobLabel.matches("^[a-zA-Z0-9].*[a-zA-Z0-9]$"));
  }

  @Test
  void testCreateMainPodStripsTrailingDotAfterTruncation() {
    OMJobResource omJob = createOMJobWithEmptyValueFrom("a".repeat(247) + ".suffix");

    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("safe-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    podManager.createMainPod(omJob);

    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    String podName = podCaptor.getValue().getMetadata().getName();
    int baseNameLastCharIndex = podName.length() - "-main".length() - 1;

    assertTrue(podName.length() <= 253);
    assertTrue(podName.endsWith("-main"));
    assertTrue(Character.isLetterOrDigit(podName.charAt(baseNameLastCharIndex)));
  }

  @Test
  void testCreateMainPodWithVolumes() {
    final var job = createOMJobWithTolerations();
    final var main = job.getSpec().getMainPodSpec();
    main.setVolumes(
        List.of(
            new VolumeBuilder()
                .withName("krb")
                .withNewConfigMap()
                .withName("krb5")
                .endConfigMap()
                .build()));
    main.setVolumeMounts(
        List.of(
            new VolumeMountBuilder()
                .withName("krb")
                .withMountPath("/etc/krb")
                .withReadOnly(true)
                .build()));
    final var pod = ArgumentCaptor.forClass(Pod.class);
    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(pod.capture())).thenReturn(podResource);
    when(podResource.create()).thenAnswer(invocation -> pod.getValue());

    final var spec = podManager.createMainPod(job).getSpec();
    assertEquals(main.getVolumes(), spec.getVolumes());
    assertEquals(main.getVolumeMounts(), spec.getContainers().getFirst().getVolumeMounts());
  }

  @Test
  void testCreateMainPodWithTolerations() {
    OMJobResource omJob = createOMJobWithTolerations();

    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    Pod result = podManager.createMainPod(omJob);
    assertNotNull(result);

    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    List<Toleration> tolerations = capturedPod.getSpec().getTolerations();

    assertNotNull(tolerations);
    assertEquals(2, tolerations.size());
    assertEquals("dedicated", tolerations.get(0).getKey());
    assertEquals("Equal", tolerations.get(0).getOperator());
    assertEquals("ingestion", tolerations.get(0).getValue());
    assertEquals("NoSchedule", tolerations.get(0).getEffect());
    assertEquals("gpu", tolerations.get(1).getKey());
    assertEquals("Exists", tolerations.get(1).getOperator());
    assertEquals("NoExecute", tolerations.get(1).getEffect());
  }

  @Test
  void testCreateMainPodWithoutTolerations() {
    OMJobResource omJob = createOMJobWithEmptyValueFrom();

    when(podOperations.inNamespace(anyString())).thenReturn(podOperations);
    when(podOperations.resource(any(Pod.class))).thenReturn(podResource);

    Pod createdPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-pod-main")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    when(podResource.create()).thenReturn(createdPod);

    podManager.createMainPod(omJob);

    ArgumentCaptor<Pod> podCaptor = ArgumentCaptor.forClass(Pod.class);
    verify(podOperations).resource(podCaptor.capture());

    Pod capturedPod = podCaptor.getValue();
    assertNull(capturedPod.getSpec().getTolerations());
  }

  @SuppressWarnings("unchecked")
  @Test
  void testFindExitHandlerPodFallsBackToNameLookup() {
    OMJobResource omJob = createOMJobWithEmptyValueFrom();
    omJob.getStatus().setExitHandlerPodName("test-omjob-exit");

    NonNamespaceOperation<Pod, PodList, PodResource> nsOps = mock(NonNamespaceOperation.class);
    when(podOperations.inNamespace(anyString())).thenReturn(nsOps);
    when(nsOps.withLabels(anyMap())).thenReturn(nsOps);

    PodList emptyList = new PodList();
    emptyList.setItems(List.of());
    when(nsOps.list()).thenReturn(emptyList);

    Pod exitPod =
        new PodBuilder()
            .withNewMetadata()
            .withName("test-omjob-exit")
            .withNamespace("test-namespace")
            .endMetadata()
            .build();

    PodResource namedPodResource = mock(PodResource.class);
    when(nsOps.withName("test-omjob-exit")).thenReturn(namedPodResource);
    when(namedPodResource.get()).thenReturn(exitPod);

    java.util.Optional<Pod> found = podManager.findExitHandlerPod(omJob);

    assertTrue(found.isPresent());
    assertEquals("test-omjob-exit", found.get().getMetadata().getName());
  }

  @SuppressWarnings("unchecked")
  @Test
  void testFindExitHandlerPodNoFallbackWithoutStatus() {
    OMJobResource omJob = createOMJobWithEmptyValueFrom();

    NonNamespaceOperation<Pod, PodList, PodResource> nsOps = mock(NonNamespaceOperation.class);
    when(podOperations.inNamespace(anyString())).thenReturn(nsOps);
    when(nsOps.withLabels(anyMap())).thenReturn(nsOps);

    PodList emptyList = new PodList();
    emptyList.setItems(List.of());
    when(nsOps.list()).thenReturn(emptyList);

    java.util.Optional<Pod> found = podManager.findExitHandlerPod(omJob);

    assertFalse(found.isPresent());
  }

  private OMJobResource createOMJobWithTolerations() {
    List<EnvVar> envVars =
        Arrays.asList(
            new EnvVarBuilder().withName("pipelineType").withValue("metadata").build(),
            new EnvVarBuilder().withName("pipelineRunId").withValue("test-run-id").build());

    List<Toleration> tolerations =
        Arrays.asList(
            new TolerationBuilder()
                .withKey("dedicated")
                .withOperator("Equal")
                .withValue("ingestion")
                .withEffect("NoSchedule")
                .build(),
            new TolerationBuilder()
                .withKey("gpu")
                .withOperator("Exists")
                .withEffect("NoExecute")
                .build());

    OMJobSpec.OMJobPodSpec mainPodSpec = new OMJobSpec.OMJobPodSpec();
    mainPodSpec.setImage("openmetadata/ingestion:test");
    mainPodSpec.setImagePullPolicy("IfNotPresent");
    mainPodSpec.setCommand(Arrays.asList("python", "main.py"));
    mainPodSpec.setEnv(envVars);
    mainPodSpec.setServiceAccountName("test-sa");
    mainPodSpec.setTolerations(tolerations);

    OMJobSpec.OMJobPodSpec exitHandlerSpec = new OMJobSpec.OMJobPodSpec();
    exitHandlerSpec.setImage("openmetadata/ingestion:test");
    exitHandlerSpec.setImagePullPolicy("IfNotPresent");
    exitHandlerSpec.setCommand(Arrays.asList("python", "exit_handler.py"));
    exitHandlerSpec.setEnv(envVars);
    exitHandlerSpec.setServiceAccountName("test-sa");
    exitHandlerSpec.setTolerations(tolerations);

    OMJobSpec spec = new OMJobSpec();
    spec.setMainPodSpec(mainPodSpec);
    spec.setExitHandlerSpec(exitHandlerSpec);
    spec.setTtlSecondsAfterFinished(3600);

    OMJobResource omJob = new OMJobResource();
    omJob.setApiVersion("pipelines.openmetadata.org/v1");
    omJob.setKind("OMJob");

    ObjectMeta metadata =
        new ObjectMetaBuilder()
            .withName("test-omjob-tolerations")
            .withNamespace("test-namespace")
            .withUid("test-uid-tolerations")
            .withLabels(
                Map.of(
                    "app.kubernetes.io/name", "openmetadata",
                    "app.kubernetes.io/component", "ingestion"))
            .build();

    omJob.setMetadata(metadata);
    omJob.setSpec(spec);
    omJob.setStatus(new org.openmetadata.operator.model.OMJobStatus());

    return omJob;
  }

  private OMJobResource createOMJobWithSecurityContext() {
    List<EnvVar> envVars =
        Arrays.asList(
            new EnvVarBuilder().withName("pipelineType").withValue("metadata").build(),
            new EnvVarBuilder().withName("pipelineRunId").withValue("test-run-id").build());

    PodSecurityContext podSecurityContext = new PodSecurityContext();
    podSecurityContext.setRunAsNonRoot(true);
    podSecurityContext.setRunAsUser(1000L);
    podSecurityContext.setRunAsGroup(1000L);
    podSecurityContext.setFsGroup(1000L);

    OMJobSpec.OMJobPodSpec mainPodSpec = new OMJobSpec.OMJobPodSpec();
    mainPodSpec.setImage("openmetadata/ingestion:test");
    mainPodSpec.setImagePullPolicy("IfNotPresent");
    mainPodSpec.setCommand(Arrays.asList("python", "main.py"));
    mainPodSpec.setEnv(envVars);
    mainPodSpec.setServiceAccountName("test-sa");
    mainPodSpec.setSecurityContext(podSecurityContext);

    OMJobSpec.OMJobPodSpec exitHandlerSpec = new OMJobSpec.OMJobPodSpec();
    exitHandlerSpec.setImage("openmetadata/ingestion:test");
    exitHandlerSpec.setImagePullPolicy("IfNotPresent");
    exitHandlerSpec.setCommand(Arrays.asList("python", "exit_handler.py"));
    exitHandlerSpec.setEnv(envVars);
    exitHandlerSpec.setServiceAccountName("test-sa");
    exitHandlerSpec.setSecurityContext(podSecurityContext);

    OMJobSpec spec = new OMJobSpec();
    spec.setMainPodSpec(mainPodSpec);
    spec.setExitHandlerSpec(exitHandlerSpec);
    spec.setTtlSecondsAfterFinished(3600);

    OMJobResource omJob = new OMJobResource();
    omJob.setApiVersion("pipelines.openmetadata.org/v1");
    omJob.setKind("OMJob");

    ObjectMeta metadata =
        new ObjectMetaBuilder()
            .withName("test-omjob-security")
            .withNamespace("test-namespace")
            .withUid("test-uid-security")
            .withLabels(
                Map.of(
                    "app.kubernetes.io/name", "openmetadata",
                    "app.kubernetes.io/component", "ingestion"))
            .build();

    omJob.setMetadata(metadata);
    omJob.setSpec(spec);
    omJob.setStatus(new org.openmetadata.operator.model.OMJobStatus());

    return omJob;
  }

  private OMJobResource createOMJobWithEmptyValueFrom() {
    return createOMJobWithEmptyValueFrom("test-omjob");
  }

  private OMJobResource createOMJobWithEmptyValueFrom(String omJobName) {
    // Create environment variables including one with empty valueFrom
    List<EnvVar> envVars =
        Arrays.asList(
            new EnvVarBuilder().withName("pipelineType").withValue("metadata").build(),
            new EnvVarBuilder().withName("pipelineRunId").withValue("scheduled").build(),
            new EnvVarBuilder()
                .withName("config")
                .withValueFrom(new EnvVarSource()) // Empty valueFrom - the problem
                .build());

    OMJobSpec.OMJobPodSpec mainPodSpec = new OMJobSpec.OMJobPodSpec();
    mainPodSpec.setImage("openmetadata/ingestion:test");
    mainPodSpec.setImagePullPolicy("IfNotPresent");
    mainPodSpec.setCommand(Arrays.asList("python", "main.py"));
    mainPodSpec.setEnv(envVars);
    mainPodSpec.setServiceAccountName("test-sa");

    OMJobSpec.OMJobPodSpec exitHandlerSpec = new OMJobSpec.OMJobPodSpec();
    exitHandlerSpec.setImage("openmetadata/ingestion:test");
    exitHandlerSpec.setImagePullPolicy("IfNotPresent");
    exitHandlerSpec.setCommand(Arrays.asList("python", "exit_handler.py"));
    exitHandlerSpec.setEnv(envVars);
    exitHandlerSpec.setServiceAccountName("test-sa");

    OMJobSpec spec = new OMJobSpec();
    spec.setMainPodSpec(mainPodSpec);
    spec.setExitHandlerSpec(exitHandlerSpec);
    spec.setTtlSecondsAfterFinished(3600);

    OMJobResource omJob = new OMJobResource();
    omJob.setApiVersion("pipelines.openmetadata.org/v1");
    omJob.setKind("OMJob");

    ObjectMeta metadata =
        new ObjectMetaBuilder()
            .withName(omJobName)
            .withNamespace("test-namespace")
            .withUid("test-uid")
            .withLabels(
                Map.of(
                    "app.kubernetes.io/name", "openmetadata",
                    "app.kubernetes.io/component", "ingestion"))
            .build();

    omJob.setMetadata(metadata);
    omJob.setSpec(spec);
    omJob.setStatus(new org.openmetadata.operator.model.OMJobStatus());

    return omJob;
  }
}
