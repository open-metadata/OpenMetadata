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

package org.openmetadata.operator.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Toleration;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import io.kubernetes.client.custom.Quantity.Format;
import io.kubernetes.client.openapi.JSON;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1LocalObjectReference;
import io.kubernetes.client.openapi.models.V1PodSecurityContext;
import io.kubernetes.client.openapi.models.V1ResourceRequirements;
import io.kubernetes.client.openapi.models.V1Toleration;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.clients.pipeline.k8s.CronOMJob;
import org.openmetadata.service.clients.pipeline.k8s.OMJob;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsonFormatVisitors.JsonFormatVisitorWrapper;
import tools.jackson.databind.jsonFormatVisitors.JsonObjectFormatVisitor;

/**
 * The server writes OMJobs and CronOMJobs with the official Kubernetes client, and the operator
 * reads them and writes their status with fabric8. These tests pin that JSON contract, so a
 * fabric8 or Jackson upgrade, or a new status field, cannot change it without failing here.
 */
class WireFormatTest {

  private static final KubernetesSerialization FABRIC8 = new KubernetesSerialization();
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * The status properties the OMJob and CronOMJob CRDs declare in the Helm chart
   * (openmetadata-helm-charts, charts/openmetadata/templates/omjob-crd.yaml and
   * cronomjob-crd.yaml). The operator writes status with server-side apply, which rejects any
   * other field, so a new status field is added to the chart's CRD before the operator uses it.
   */
  private static final Set<String> OMJOB_CRD_STATUS_FIELDS =
      new TreeSet<>(
          Set.of(
              "phase",
              "mainPodName",
              "exitHandlerPodName",
              "startTime",
              "completionTime",
              "message",
              "mainPodExitCode"));

  private static final Set<String> CRONOMJOB_CRD_STATUS_FIELDS =
      new TreeSet<>(Set.of("lastScheduleTime", "lastOMJobName", "message"));

  @Test
  void operatorReadsTheOMJobTheServerWrites() {
    OMJob serverOMJob =
        OMJob.builder()
            .apiVersion("pipelines.openmetadata.org/v1")
            .kind("OMJob")
            .metadata(
                OMJob.OMJobMetadata.builder()
                    .name("ingest-run")
                    .namespace("ingestion")
                    .labels(Map.of("app.kubernetes.io/pipeline", "mysql-metadata"))
                    .build())
            .spec(serverSpec())
            .build();

    OMJobResource omJob =
        FABRIC8.unmarshal(JSON.serialize(serverOMJob.toMap()), OMJobResource.class);

    assertEquals("mysql-metadata", omJob.getPipelineName());
    assertEquals(600, omJob.getSpec().getTtlSecondsAfterFinished());
    assertServerPodSpec(omJob.getSpec().getMainPodSpec());
    assertEquals("exit-handler:1.0", omJob.getSpec().getExitHandlerSpec().getImage());
  }

  @Test
  void operatorReadsTheCronOMJobTheServerWrites() {
    CronOMJob serverCronOMJob =
        CronOMJob.builder()
            .apiVersion("pipelines.openmetadata.org/v1")
            .kind("CronOMJob")
            .metadata(
                CronOMJob.CronOMJobMetadata.builder()
                    .name("nightly")
                    .namespace("ingestion")
                    .build())
            .spec(
                CronOMJob.CronOMJobSpec.builder()
                    .schedule("0 2 * * *")
                    .timeZone("Europe/Madrid")
                    .suspend(false)
                    .startingDeadlineSeconds(300)
                    .omJobSpec(serverSpec())
                    .build())
            .build();

    CronOMJobResource cronOMJob =
        FABRIC8.unmarshal(JSON.serialize(serverCronOMJob.toMap()), CronOMJobResource.class);

    CronOMJobSpec spec = cronOMJob.getSpec();
    assertEquals("0 2 * * *", spec.getSchedule());
    assertEquals("Europe/Madrid", spec.getTimeZone());
    assertEquals(false, spec.getSuspend());
    assertEquals(300, spec.getStartingDeadlineSeconds());
    assertServerPodSpec(spec.getOmJobSpec().getMainPodSpec());
  }

  @Test
  void statusSerializesOnlyTheFieldsTheChartCrdDeclares() {
    assertEquals(OMJOB_CRD_STATUS_FIELDS, serializedProperties(OMJobStatus.class));
    assertEquals(CRONOMJOB_CRD_STATUS_FIELDS, serializedProperties(CronOMJobStatus.class));
  }

  @Test
  void omJobStatusKeepsItsJsonShape() throws Exception {
    OMJobStatus status = new OMJobStatus();
    status.setPhase(OMJobPhase.EXIT_HANDLER_RUNNING);
    status.setMainPodName("ingest-run-main");
    status.setExitHandlerPodName("ingest-run-exit");
    status.setStartTime(Instant.parse("2026-01-02T03:04:05.678Z"));
    status.setCompletionTime(Instant.parse("2026-01-02T04:05:06Z"));
    status.setMessage("Main pod completed with exit code: 1");
    status.setMainPodExitCode(1);
    OMJobResource omJob = new OMJobResource();
    omJob.setStatus(status);

    String json = FABRIC8.asJson(omJob);

    assertEquals(
        Map.of(
            "phase", "ExitHandlerRunning",
            "mainPodName", "ingest-run-main",
            "exitHandlerPodName", "ingest-run-exit",
            "startTime", "2026-01-02T03:04:05Z",
            "completionTime", "2026-01-02T04:05:06Z",
            "message", "Main pod completed with exit code: 1",
            "mainPodExitCode", 1),
        MAPPER.readValue(json, Map.class).get("status"));
    OMJobStatus readBack = FABRIC8.unmarshal(json, OMJobResource.class).getStatus();
    assertEquals(OMJobPhase.EXIT_HANDLER_RUNNING, readBack.getPhase());
    assertEquals(Instant.parse("2026-01-02T03:04:05Z"), readBack.getStartTime());
  }

  @Test
  void cronOMJobStatusKeepsItsJsonShape() throws Exception {
    CronOMJobStatus status = new CronOMJobStatus();
    status.setLastScheduleTime(Instant.parse("2026-01-02T02:00:00.250Z"));
    status.setLastOMJobName("nightly-1767319200");
    status.setMessage("Created OMJob");
    CronOMJobResource cronOMJob = new CronOMJobResource();
    cronOMJob.setStatus(status);

    String json = FABRIC8.asJson(cronOMJob);

    assertEquals(
        Map.of(
            "lastScheduleTime", "2026-01-02T02:00:00Z",
            "lastOMJobName", "nightly-1767319200",
            "message", "Created OMJob"),
        MAPPER.readValue(json, Map.class).get("status"));
    assertEquals(
        Instant.parse("2026-01-02T02:00:00Z"),
        FABRIC8.unmarshal(json, CronOMJobResource.class).getStatus().getLastScheduleTime());
  }

  private static Set<String> serializedProperties(Class<?> type) {
    Set<String> names = new TreeSet<>();
    JsonMapper.shared()
        .acceptJsonFormatVisitor(
            type,
            new JsonFormatVisitorWrapper.Base() {
              @Override
              public JsonObjectFormatVisitor expectObjectFormat(JavaType objectType) {
                return new JsonObjectFormatVisitor.Base(getContext()) {
                  @Override
                  public void property(BeanProperty property) {
                    names.add(property.getName());
                  }

                  @Override
                  public void optionalProperty(BeanProperty property) {
                    names.add(property.getName());
                  }
                };
              }
            });
    return names;
  }

  private static OMJob.OMJobSpec serverSpec() {
    return OMJob.OMJobSpec.builder()
        .mainPodSpec(serverPodSpec("ingestion:1.0"))
        .exitHandlerSpec(serverPodSpec("exit-handler:1.0"))
        .ttlSecondsAfterFinished(600)
        .build();
  }

  private static OMJob.OMJobPodSpec serverPodSpec(String image) {
    return OMJob.OMJobPodSpec.builder()
        .image(image)
        .imagePullPolicy("IfNotPresent")
        .imagePullSecrets(List.of(new V1LocalObjectReference().name("registry")))
        .serviceAccountName("ingestion-sa")
        .command(List.of("python", "main.py"))
        .env(List.of(new V1EnvVar().name("PIPELINE_TYPE").value("metadata")))
        .resources(
            new V1ResourceRequirements()
                .limits(
                    Map.of(
                        "cpu",
                        new io.kubernetes.client.custom.Quantity(
                            new BigDecimal("0.5"), Format.DECIMAL_SI))))
        .nodeSelector(Map.of("pool", "ingestion"))
        .tolerations(
            List.of(
                new V1Toleration()
                    .key("dedicated")
                    .operator("Equal")
                    .value("ingestion")
                    .effect("NoSchedule")))
        .securityContext(new V1PodSecurityContext().runAsUser(1000L).runAsNonRoot(true))
        .labels(Map.of("team", "data"))
        .annotations(Map.of("owner", "platform"))
        .build();
  }

  private static void assertServerPodSpec(OMJobSpec.OMJobPodSpec podSpec) {
    assertEquals("ingestion:1.0", podSpec.getImage());
    assertEquals("IfNotPresent", podSpec.getImagePullPolicy());
    assertEquals("registry", podSpec.getImagePullSecrets().get(0).getName());
    assertEquals("ingestion-sa", podSpec.getServiceAccountName());
    assertEquals(List.of("python", "main.py"), podSpec.getCommand());
    assertEquals("PIPELINE_TYPE", podSpec.getEnv().get(0).getName());
    assertEquals("metadata", podSpec.getEnv().get(0).getValue());
    assertEquals(new Quantity("500m"), podSpec.getResources().getLimits().get("cpu"));
    assertEquals(Map.of("pool", "ingestion"), podSpec.getNodeSelector());
    Toleration toleration = podSpec.getTolerations().get(0);
    assertEquals("dedicated", toleration.getKey());
    assertEquals("NoSchedule", toleration.getEffect());
    assertEquals(1000L, podSpec.getSecurityContext().getRunAsUser());
    assertEquals(true, podSpec.getSecurityContext().getRunAsNonRoot());
    assertEquals(Map.of("team", "data"), podSpec.getLabels());
    assertEquals(Map.of("owner", "platform"), podSpec.getAnnotations());
  }
}
