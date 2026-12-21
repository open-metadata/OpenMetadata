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

package org.openmetadata.service.clients.pipeline.k8s;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.configuration.SubstitutingSourceProvider;
import io.kubernetes.client.custom.V1Patch;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.ApiResponse;
import io.kubernetes.client.openapi.JSON;
import io.kubernetes.client.openapi.apis.BatchV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1ConfigMap;
import io.kubernetes.client.openapi.models.V1CronJob;
import io.kubernetes.client.openapi.models.V1CronJobSpec;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1Job;
import io.kubernetes.client.openapi.models.V1JobList;
import io.kubernetes.client.openapi.models.V1JobStatus;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import io.kubernetes.client.openapi.models.V1PodList;
import io.kubernetes.client.openapi.models.V1PodSecurityContext;
import io.kubernetes.client.openapi.models.V1PodSpec;
import io.kubernetes.client.openapi.models.V1SeccompProfile;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.openapi.models.V1SecretList;
import io.kubernetes.client.openapi.models.V1SecurityContext;
import io.kubernetes.client.openapi.models.V1Status;
import io.kubernetes.client.util.Yaml;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.text.StringSubstitutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.Parameters;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.automations.WorkflowType;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.TestSuitePipeline;
import org.openmetadata.schema.security.client.OpenMetadataJWTClientConfig;
import org.openmetadata.schema.security.ssl.VerifySSL;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.sdk.exception.IngestionRunnerUnavailableException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.jdbi3.BotRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.util.EntityUtil;

@ExtendWith(MockitoExtension.class)
class K8sPipelineClientTest {

  @Mock private BatchV1Api batchApi;
  @Mock private CoreV1Api coreApi;
  @Mock private CustomObjectsApi customObjectsApi;
  @Mock private BatchV1Api.APIcreateNamespacedJobRequest createJobRequest;
  @Mock private BatchV1Api.APIlistNamespacedJobRequest listJobRequest;
  @Mock private BatchV1Api.APIdeleteNamespacedJobRequest deleteJobRequest;
  @Mock private BatchV1Api.APIreadNamespacedJobRequest readJobRequest;
  @Mock private BatchV1Api.APIpatchNamespacedJobRequest patchJobRequest;
  @Mock private BatchV1Api.APIreadNamespacedCronJobRequest readCronJobRequest;
  @Mock private BatchV1Api.APIreplaceNamespacedCronJobRequest replaceCronJobRequest;
  @Mock private BatchV1Api.APIcreateNamespacedCronJobRequest createCronJobRequest;
  @Mock private BatchV1Api.APIdeleteNamespacedCronJobRequest deleteCronJobRequest;
  @Mock private CoreV1Api.APIcreateNamespacedSecretRequest createSecretRequest;
  @Mock private CoreV1Api.APIreadNamespacedSecretRequest readSecretRequest;
  @Mock private CoreV1Api.APIreplaceNamespacedSecretRequest replaceSecretRequest;
  @Mock private CoreV1Api.APIpatchNamespacedSecretRequest patchSecretRequest;
  @Mock private CoreV1Api.APIreadNamespaceRequest readNamespaceRequest;
  @Mock private CoreV1Api.APIreadNamespacedConfigMapRequest readConfigMapRequest;
  @Mock private CoreV1Api.APIdeleteNamespacedConfigMapRequest deleteConfigMapRequest;
  @Mock private CoreV1Api.APIdeleteNamespacedSecretRequest deleteSecretRequest;
  @Mock private CoreV1Api.APIlistNamespacedPodRequest listPodRequest;
  @Mock private CoreV1Api.APIlistNamespacedConfigMapRequest listConfigMapRequest;
  @Mock private CoreV1Api.APIlistNamespacedSecretRequest listSecretRequest;
  @Mock private CoreV1Api.APIreadNamespacedPodLogRequest readPodLogRequest;
  @Mock private ApiClient apiClient;
  @Mock private OkHttpClient httpClient;
  @Mock private CustomObjectsApi.APIcreateNamespacedCustomObjectRequest createCustomObjectRequest;
  @Mock private CustomObjectsApi.APIgetNamespacedCustomObjectRequest getCustomObjectRequest;
  @Mock private CustomObjectsApi.APIreplaceNamespacedCustomObjectRequest replaceCustomObjectRequest;
  @Mock private CustomObjectsApi.APIlistNamespacedCustomObjectRequest listCustomObjectsRequest;
  @Mock private CustomObjectsApi.APIdeleteNamespacedCustomObjectRequest deleteCustomObjectRequest;

  private K8sPipelineClient client;
  private ServiceEntityInterface testService;
  private static final String NAMESPACE = "openmetadata-pipelines";
  private static final String K8S_BASE_PATH = "https://kubernetes.default.svc";
  private static final String CONFIG_MARKER = "test-jwt-token";
  private static final String JOB_UID = "job-uid";
  private static final String OMJOB_UID = "omjob-uid";
  private static final String RESUME_JOB_PATCH =
      "[{\"op\":\"replace\",\"path\":\"/spec/suspend\",\"value\":false}]";
  private static final String SAMPLE_INGESTION_LOG_LINE =
      "2026-03-09 10:20:31,502 - metadata-ingestion - INFO - Workflow finished successfully";

  @BeforeEach
  void setUp() {
    Parameters params = new Parameters();
    params.setAdditionalProperty("namespace", NAMESPACE);
    params.setAdditionalProperty("inCluster", "false");
    params.setAdditionalProperty("skipInit", "true");
    params.setAdditionalProperty("ingestionImage", "openmetadata/ingestion:test");
    params.setAdditionalProperty("serviceAccountName", "test-sa");

    PipelineServiceClientConfiguration config = new PipelineServiceClientConfiguration();
    config.setEnabled(true);
    config.setMetadataApiEndpoint("http://localhost:8585/api");
    config.setParameters(params);

    client =
        new K8sPipelineClient(config) {
          @Override
          protected long getRetryBackoffMillis() {
            return 0L;
          }
        };
    client.setBatchApi(batchApi);
    client.setCoreApi(coreApi);
    setField(client, "customObjectsApi", customObjectsApi);

    // Create test service
    testService = createTestService();
  }

  private K8sPipelineClient volumeClient(final boolean operator) {
    return createClientWithParams(
        Map.of(
            "useOMJobOperator",
            Boolean.toString(operator),
            "extraVolumes",
            """
        [{"name":"cert","secret":{"secretName":"ssl-secret","items":[{"key":"ca","path":"ca.crt"}]}}]
        """,
            "extraVolumeMounts",
            """
        [{"name":"cert","mountPath":"/opt/certs","readOnly":true}]
        """));
  }

  @Test
  void ingestionVolumesReachBothOperatorResources() throws Exception {
    final var configured = volumeClient(true);
    final var pipeline = createTestPipeline("volume-test", "0 * * * *");
    final OMJob job = buildVolumeTestJob(configured, "buildOMJob", pipeline);
    final var mapper = new ObjectMapper();
    final JsonNode scheduled =
        mapper.readTree(JSON.serialize(configured.buildCronOMJob(pipeline).toMap()));
    final JsonNode immediate = mapper.readTree(JSON.serialize(job.toMap()));
    for (final var spec : List.of(immediate.path("spec"), scheduled.at("/spec/omJobSpec"))) {
      assertVolumeFields(spec.path("mainPodSpec"), spec.path("mainPodSpec"));
      assertFalse(spec.path("exitHandlerSpec").has("volumes"));
      assertFalse(spec.path("exitHandlerSpec").has("volumeMounts"));
    }
  }

  @Test
  void ingestionVolumesReachBothBatchResources() throws Exception {
    final var configured = volumeClient(false);
    final var pipeline = createTestPipeline("volume-test", "0 * * * *");
    final V1Job job = buildVolumeTestJob(configured, "buildJob", pipeline);
    final V1CronJob cron =
        invokePrivate(
            configured, "buildCronJob", new Class<?>[] {IngestionPipeline.class}, pipeline);
    for (final var spec : List.of(job.getSpec(), cron.getSpec().getJobTemplate().getSpec())) {
      final JsonNode pod =
          new ObjectMapper().readTree(JSON.serialize(spec.getTemplate().getSpec()));
      assertVolumeFields(pod, pod.at("/containers/0"));
    }
  }

  private <T> T buildVolumeTestJob(
      final K8sPipelineClient configured, final String builder, final IngestionPipeline pipeline)
      throws Exception {
    return invokePrivate(
        configured,
        builder,
        new Class<?>[] {IngestionPipeline.class, String.class},
        pipeline,
        "12345678");
  }

  private static void assertVolumeFields(final JsonNode pod, final JsonNode container) {
    assertEquals("ssl-secret", pod.at("/volumes/0/secret/secretName").asText());
    assertEquals("ca.crt", pod.at("/volumes/0/secret/items/0/path").asText());
    assertEquals("cert", container.at("/volumeMounts/0/name").asText());
    assertEquals("/opt/certs", container.at("/volumeMounts/0/mountPath").asText());
    assertTrue(container.at("/volumeMounts/0/readOnly").asBoolean());
  }

  @Test
  void testDeployPipelineWithSchedule() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    setupDeploymentMocks();

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    assertTrue(pipeline.getDeployed());
    verify(coreApi).createNamespacedSecret(eq(NAMESPACE), any());
    verify(batchApi).createNamespacedCronJob(eq(NAMESPACE), any());
  }

  /**
   * The workflow config lives in the pipeline's Secret and the scheduled pods read it from there.
   * Deploying also removes the ConfigMap earlier releases kept it in, which is how an upgrade's
   * deploy-pipelines moves existing pipelines over.
   */
  @Test
  void testDeployedConfigLivesOnlyInThePipelineSecret() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson());
    stubNoOMJobs();
    stubConfigMapDeletionNotFound();

    client.deployPipeline(pipeline, testService);

    ArgumentCaptor<V1Secret> secretCaptor = ArgumentCaptor.forClass(V1Secret.class);
    verify(coreApi).createNamespacedSecret(eq(NAMESPACE), secretCaptor.capture());
    V1Secret secret = secretCaptor.getValue();
    assertEquals("om-secret-test-pipeline", secret.getMetadata().getName());
    assertEquals(List.of("config"), List.copyOf(secret.getData().keySet()));
    assertTrue(secretConfig(secret).contains(CONFIG_MARKER), "the scheduled pods need the config");

    ArgumentCaptor<V1CronJob> cronJobCaptor = ArgumentCaptor.forClass(V1CronJob.class);
    verify(batchApi).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());
    V1CronJob cronJob = cronJobCaptor.getValue();
    List<V1EnvVar> env =
        cronJob
            .getSpec()
            .getJobTemplate()
            .getSpec()
            .getTemplate()
            .getSpec()
            .getContainers()
            .get(0)
            .getEnv();
    assertConfigReadFromSecret(env, "om-secret-test-pipeline");
    assertFalse(
        Yaml.dump(cronJob).contains(CONFIG_MARKER), "the CronJob must not carry the config");

    verify(coreApi, never()).createNamespacedConfigMap(any(), any());
    verify(coreApi, never()).replaceNamespacedConfigMap(any(), any(), any());
    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  @Test
  void testDeployPipelineWithoutSchedule() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenReturn(new V1Secret());
    stubNoEarlierReleaseConfigMap();

    when(batchApi.deleteNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(deleteCronJobRequest);
    when(deleteCronJobRequest.execute()).thenThrow(new ApiException(404, "Not found"));

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    assertTrue(pipeline.getDeployed());
    verify(batchApi, never()).createNamespacedCronJob(any(), any());
    verify(coreApi, never()).createNamespacedConfigMap(any(), any());
    // Without an earlier release's ConfigMap the deploy neither lists runs nor deletes anything
    verify(batchApi, never()).listNamespacedJob(any());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  /**
   * A run started by an earlier release reads the old ConfigMap each time one of its pods starts
   * (a retry, an exit handler), so the deploy keeps it while such a run is unfinished.
   */
  @Test
  void testDeployKeepsTheEarlierReleaseConfigMapWhileARunReadingItIsUnfinished() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson(jobJson(true, true), jobJson(false, true)));

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
    // Full Job objects, not partial metadata: the check reads each Job's spec
    assertRawListRequest(
        "/apis/batch/v1/namespaces/" + NAMESPACE + "/jobs",
        "app.kubernetes.io/pipeline=test-pipeline");
  }

  /** Finished runs, and runs that read the Secret, no longer need the old ConfigMap. */
  @Test
  void testDeployDeletesTheEarlierReleaseConfigMapOnceNoUnfinishedRunReadsIt() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson(jobJson(true, true), jobJson(false, false)));
    stubNoOMJobs();
    stubConfigMapDeletionNotFound();

    client.deployPipeline(pipeline, testService);

    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  @Test
  void testDeployWithOMJobOperatorKeepsTheEarlierReleaseConfigMapWhileAnOMJobReadsIt()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubOnDemandOMJobDeploy();
    stubPipelineOMJobs(
        Map.of("items", List.of(omJob("Succeeded", true), omJob("ExitHandlerRunning", true))));

    PipelineServiceClientResponse response = clientWithOMJob.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  @Test
  void testDeployWithOMJobOperatorDeletesTheEarlierReleaseConfigMapOnceNoOMJobReadsIt()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubOnDemandOMJobDeploy();
    stubPipelineOMJobs(
        Map.of(
            "items",
            List.of(omJob("Succeeded", true), omJob("Failed", true), omJob("Running", false))));
    stubPodListFetchOnly(itemsJson());
    stubConfigMapDeletionNotFound();

    clientWithOMJob.deployPipeline(pipeline, testService);

    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  /**
   * An upgrade may also move from OMJobs to Jobs. An unfinished OMJob the earlier release started
   * still reads the old ConfigMap, so a deploy with Jobs keeps it.
   */
  @Test
  void testDeployKeepsTheEarlierReleaseConfigMapWhileAnOMJobOfTheOtherModeReadsIt()
      throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson());
    stubPipelineOMJobs(Map.of("items", List.of(omJob("ExitHandlerRunning", true))));

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  /** The same holds the other way: a deploy with OMJobs keeps it for an unfinished Job. */
  @Test
  void testDeployWithOMJobOperatorKeepsTheEarlierReleaseConfigMapWhileAJobReadsIt()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubOnDemandOMJobDeploy();
    stubPipelineOMJobs(Map.of("items", List.of()));
    stubPodListFetchOnly(itemsJson(jobJson(false, true)));

    PipelineServiceClientResponse response = clientWithOMJob.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  /**
   * Jobs are always served, so in operator mode a Jobs listing that is refused, even with 403 or
   * 404, says nothing about the Jobs an earlier release started: the ConfigMap stays.
   */
  @Test
  void testDeployWithOMJobOperatorKeepsTheEarlierReleaseConfigMapWhenJobsAreRefused()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubOnDemandOMJobDeploy();
    stubPipelineOMJobs(Map.of("items", List.of()));
    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(apiClient.getBasePath()).thenReturn(K8S_BASE_PATH);
    when(apiClient.getHttpClient()).thenReturn(httpClient);
    Call listCall = mock(Call.class);
    when(listCall.execute()).thenReturn(refusedResponse(403));
    when(httpClient.newCall(any(Request.class))).thenReturn(listCall);

    PipelineServiceClientResponse response = clientWithOMJob.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  /** A cluster without the OMJob resource has no OMJobs, so a deploy with Jobs deletes it. */
  @Test
  void testDeployDeletesTheEarlierReleaseConfigMapWhenOMJobsCannotBeListed() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson());
    when(customObjectsApi.listNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.labelSelector(any())).thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.execute()).thenThrow(new ApiException(404, "Not Found"));
    stubConfigMapDeletionNotFound();

    client.deployPipeline(pipeline, testService);

    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  /**
   * OMJobs that exist but cannot be listed right now might still read the old ConfigMap, so it
   * stays until a later deploy can list them; only a cluster without them, or a server not allowed
   * to see them, has none.
   */
  @Test
  void testDeployKeepsTheEarlierReleaseConfigMapWhenOMJobsFailToList() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson());
    when(customObjectsApi.listNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.labelSelector(any())).thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.execute())
        .thenThrow(new ApiException(500, "Internal Server Error"));

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  /** The cleanup is best effort: a deploy that wrote the Secret and CronJob succeeds. */
  @Test
  void testDeploySucceedsWhenTheEarlierReleaseConfigMapCannotBeDeleted() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubPodListFetchOnly(itemsJson());
    stubNoOMJobs();
    when(coreApi.deleteNamespacedConfigMap(any(), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedSecret(any(), any());
    verify(batchApi, never()).deleteNamespacedCronJob(any(), any());
  }

  /** Runs that cannot be read might still read the old ConfigMap, so it stays; the deploy stands. */
  @Test
  void testDeployKeepsTheEarlierReleaseConfigMapWhenTheRunsCannotBeRead() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineSecretAndCronJobCreation();
    stubEarlierReleaseConfigMap();
    stubRawListFailure();

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
    verify(coreApi, never()).deleteNamespacedSecret(any(), any());
  }

  @Test
  void testRunPipelineCreatesJob() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunJobCreation();

    PipelineServiceClientResponse response = client.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    assertTrue(response.getReason().contains("triggered"));

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());

    V1Job createdJob = jobCaptor.getValue();
    assertNotNull(createdJob.getMetadata());
    assertTrue(createdJob.getMetadata().getName().startsWith("om-job-test-pipeline-"));
    assertEquals(
        "test-pipeline", createdJob.getMetadata().getLabels().get("app.kubernetes.io/pipeline"));
    assertEquals(
        createdJob.getMetadata().getLabels().get("app.kubernetes.io/run-id"),
        response.getRunId(),
        "The run ID must be reported back so the server can record the queued status");
  }

  /**
   * A one-off run's config goes to a Secret named after the run and owned by its Job, so the Job
   * spec holds no config and Kubernetes deletes the Secret with the Job.
   */
  @Test
  void testRunPipelineReadsItsConfigFromASecretTheJobOwns() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunJobCreation();

    client.runPipeline(pipeline, testService);

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    V1Job job = jobCaptor.getValue();
    String jobName = job.getMetadata().getName();
    assertConfigReadFromSecret(
        job.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv(), jobName);
    assertFalse(Yaml.dump(job).contains(CONFIG_MARKER), "the Job must not carry the config");

    V1Secret secret = capturedSecret();
    assertEquals(jobName, secret.getMetadata().getName());
    assertEquals(job.getMetadata().getLabels(), secret.getMetadata().getLabels());
    assertOwnedBy(secret, "batch/v1", "Job", jobName, JOB_UID);
    assertTrue(secretConfig(secret).contains(CONFIG_MARKER), "the run's pod needs the config");
  }

  /** A run whose Secret cannot be written could never start, so its Job is deleted again. */
  @Test
  void testRunPipelineDeletesTheJobWhenItsSecretCannotBeWritten() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenReturn(createdJob());
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));
    when(batchApi.deleteNamespacedJob(any(), eq(NAMESPACE))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.propagationPolicy(eq("Background"))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.execute()).thenReturn(new V1Status());

    IngestionPipelineDeploymentException failure =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> client.runPipeline(pipeline, testService));

    assertEquals(400, failure.getResponse().getStatus());
    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    verify(batchApi)
        .deleteNamespacedJob(eq(jobCaptor.getValue().getMetadata().getName()), eq(NAMESPACE));
  }

  /** An OMJob's Secret comes first, so an OMJob whose Secret cannot be written is never created. */
  @Test
  void testRunPipelineWithOMJobOperatorCreatesNoOMJobWhenItsSecretCannotBeWritten()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> clientWithOMJob.runPipeline(pipeline, testService));

    verify(customObjectsApi, never())
        .createNamespacedCustomObject(any(), any(), any(), any(), any());
    verify(coreApi, never()).deleteNamespacedSecret(any(), any());
  }

  /**
   * An OMJob has no suspend field, so its Secret is written first, unowned, and the OMJob becomes
   * its owner once it exists: the operator never sees an OMJob whose Secret is missing.
   */
  @Test
  void testRunPipelineWithOMJobOperatorStartsTheOMJobOnlyOnceItsSecretExists() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunOMJobCreation();

    clientWithOMJob.runPipeline(pipeline, testService);

    InOrder order = inOrder(coreApi, customObjectsApi);
    ArgumentCaptor<V1Secret> secretCaptor = ArgumentCaptor.forClass(V1Secret.class);
    order.verify(coreApi).createNamespacedSecret(eq(NAMESPACE), secretCaptor.capture());
    order
        .verify(customObjectsApi)
        .createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any());
    String omJobName = secretCaptor.getValue().getMetadata().getName();
    order.verify(coreApi).patchNamespacedSecret(eq(omJobName), eq(NAMESPACE), any());
    V1Secret secret = secretCaptor.getValue();
    assertTrue(
        secret.getMetadata().getOwnerReferences().isEmpty(), "no OMJob exists to own it yet");
    assertEquals(
        "test-pipeline",
        secret.getMetadata().getLabels().get("app.kubernetes.io/pipeline"),
        "deleting the pipeline sweeps a Secret left unowned");
    assertSecretPatchedToBeOwnedByTheOMJob(omJobName);
  }

  @Test
  void testRunPipelineWithOMJobOperatorDeletesTheSecretWhenTheOMJobCannotBeCreated()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubSecretCreation();
    when(customObjectsApi.createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(createCustomObjectRequest);
    when(createCustomObjectRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));
    stubSecretDeletion();

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> clientWithOMJob.runPipeline(pipeline, testService));

    String runName = capturedSecret().getMetadata().getName();
    verify(coreApi).deleteNamespacedSecret(eq(runName), eq(NAMESPACE));
    verify(coreApi, never()).patchNamespacedSecret(any(), any(), any());
  }

  /** The OMJob runs only with a Secret it owns; if it cannot own it, both are deleted. */
  @Test
  void testRunPipelineWithOMJobOperatorDeletesTheRunWhenItsSecretCannotBeOwned() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubSecretCreation();
    when(customObjectsApi.createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(createCustomObjectRequest);
    when(createCustomObjectRequest.execute())
        .thenReturn(Map.of("metadata", Map.of("uid", OMJOB_UID)));
    Call generated = generatedPatchCall();
    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(coreApi.patchNamespacedSecret(any(), eq(NAMESPACE), any())).thenReturn(patchSecretRequest);
    when(patchSecretRequest.buildCall(null)).thenReturn(generated);
    Call sent = stubPatchTransport();
    when(apiClient.<Object>execute(eq(sent), eq(Object.class)))
        .thenThrow(new ApiException(403, "Forbidden"));
    stubOMJobDeletion();
    stubSecretDeletion();

    IngestionPipelineDeploymentException failure =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> clientWithOMJob.runPipeline(pipeline, testService));

    assertEquals(400, failure.getResponse().getStatus());
    String runName = capturedSecret().getMetadata().getName();
    verify(customObjectsApi)
        .deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), eq(runName));
    verify(coreApi).deleteNamespacedSecret(eq(runName), eq(NAMESPACE));
  }

  /**
   * A Job is created suspended, given its Secret, then resumed, so the Job controller creates its
   * pod only once the Secret exists. A pod started before would fail with
   * CreateContainerConfigError and wait for the kubelet's next sync.
   */
  @Test
  void testRunPipelineStartsTheJobOnlyOnceItsSecretExists() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunJobCreation();

    client.runPipeline(pipeline, testService);

    InOrder order = inOrder(batchApi, coreApi);
    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    order.verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    order.verify(coreApi).createNamespacedSecret(eq(NAMESPACE), any());
    String jobName = jobCaptor.getValue().getMetadata().getName();
    ArgumentCaptor<V1Patch> patchCaptor = ArgumentCaptor.forClass(V1Patch.class);
    order.verify(batchApi).patchNamespacedJob(eq(jobName), eq(NAMESPACE), patchCaptor.capture());
    assertTrue(jobCaptor.getValue().getSpec().getSuspend(), "no pod before the Secret exists");
    assertEquals(RESUME_JOB_PATCH, sentPatch(patchCaptor));
  }

  /** A Job that cannot be resumed would never run, so it is deleted, its Secret with it. */
  @Test
  void testRunPipelineDeletesTheJobWhenItCannotBeResumed() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenReturn(createdJob());
    stubSecretCreation();
    Call generated = generatedPatchCall();
    when(batchApi.getApiClient()).thenReturn(apiClient);
    when(batchApi.patchNamespacedJob(any(), eq(NAMESPACE), any())).thenReturn(patchJobRequest);
    when(patchJobRequest.buildCall(null)).thenReturn(generated);
    Call sent = stubPatchTransport();
    when(apiClient.<Object>execute(eq(sent), eq(Object.class)))
        .thenThrow(new ApiException(403, "Forbidden"));
    when(batchApi.deleteNamespacedJob(any(), eq(NAMESPACE))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.propagationPolicy(eq("Background"))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.execute()).thenReturn(new V1Status());

    IngestionPipelineDeploymentException failure =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> client.runPipeline(pipeline, testService));

    assertEquals(400, failure.getResponse().getStatus());
    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    verify(batchApi)
        .deleteNamespacedJob(eq(jobCaptor.getValue().getMetadata().getName()), eq(NAMESPACE));
    verify(coreApi, never()).deleteNamespacedSecret(any(), any());
  }

  /**
   * A Secret create retried after a server error can find its first attempt written and get 409.
   * The Secret is named after the run, so it is this run's: the run is kept and the trigger works.
   */
  @Test
  void testRunPipelineKeepsTheJobWhenARetriedSecretCreateFindsItWritten() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenReturn(createdJob());
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute())
        .thenThrow(new ApiException(504, "Gateway Timeout"))
        .thenThrow(new ApiException(409, "AlreadyExists"));
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenReturn(new V1Secret());
    stubJobResume();

    PipelineServiceClientResponse response = client.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    verify(coreApi, times(2)).createNamespacedSecret(eq(NAMESPACE), any());
    verify(coreApi)
        .readNamespacedSecret(eq(jobCaptor.getValue().getMetadata().getName()), eq(NAMESPACE));
    verify(batchApi, never()).deleteNamespacedJob(any(), any());
  }

  /**
   * A Job create retried after a server error can find its first attempt written and get 409. The
   * Job is named after the run, so it is read back and its Secret is owned by it.
   */
  @Test
  void testRunPipelineReadsBackTheJobARetriedCreateFindsWritten() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute())
        .thenThrow(new ApiException(500, "Internal Server Error"))
        .thenThrow(new ApiException(409, "AlreadyExists"));
    when(batchApi.readNamespacedJob(any(), eq(NAMESPACE))).thenReturn(readJobRequest);
    when(readJobRequest.execute()).thenReturn(createdJob());
    stubSecretCreation();
    stubJobResume();

    PipelineServiceClientResponse response = client.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi, times(2)).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    String jobName = jobCaptor.getValue().getMetadata().getName();
    verify(batchApi).readNamespacedJob(eq(jobName), eq(NAMESPACE));
    assertOwnedBy(capturedSecret(), "batch/v1", "Job", jobName, JOB_UID);
  }

  @Test
  void testRunPipelineWithOMJobOperatorReadsBackTheOMJobARetriedCreateFindsWritten()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(customObjectsApi.createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(createCustomObjectRequest);
    when(createCustomObjectRequest.execute())
        .thenThrow(new ApiException(503, "Service Unavailable"))
        .thenThrow(new ApiException(409, "AlreadyExists"));
    when(customObjectsApi.getNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(getCustomObjectRequest);
    when(getCustomObjectRequest.execute()).thenReturn(Map.of("metadata", Map.of("uid", OMJOB_UID)));
    stubSecretCreation();
    stubSecretOwnerPatch();

    PipelineServiceClientResponse response = clientWithOMJob.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    String omJobName = capturedSecret().getMetadata().getName();
    verify(customObjectsApi)
        .getNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), eq(omJobName));
    assertSecretPatchedToBeOwnedByTheOMJob(omJobName);
  }

  /**
   * A create whose connection drops before the answer may still have written the Secret. It is
   * named after the run, so it is read back and the run goes on instead of leaving it unowned.
   */
  @Test
  void testRunPipelineWithOMJobOperatorReadsBackTheSecretWhoseCreateGotNoAnswer() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute())
        .thenThrow(new ApiException(new IOException("Connection reset")));
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenReturn(new V1Secret());
    when(customObjectsApi.createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(createCustomObjectRequest);
    when(createCustomObjectRequest.execute())
        .thenReturn(Map.of("metadata", Map.of("uid", OMJOB_UID)));
    stubSecretOwnerPatch();

    PipelineServiceClientResponse response = clientWithOMJob.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    String runName = capturedSecret().getMetadata().getName();
    verify(coreApi).readNamespacedSecret(eq(runName), eq(NAMESPACE));
    assertSecretPatchedToBeOwnedByTheOMJob(runName);
  }

  /** A Secret the unanswered create did not write is not there to read: the run fails unstarted. */
  @Test
  void testRunPipelineWithOMJobOperatorFailsWhenAnUnansweredSecretCreateWroteNothing()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute())
        .thenThrow(new ApiException(new IOException("Connection reset")));
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenThrow(new ApiException(404, "Not found"));

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> clientWithOMJob.runPipeline(pipeline, testService));

    verify(customObjectsApi, never())
        .createNamespacedCustomObject(any(), any(), any(), any(), any());
  }

  /** An application run's suspended Job is read back the same way, so it never stays suspended. */
  @Test
  void testRunApplicationFlowReadsBackTheJobWhoseCreateGotNoAnswer() throws Exception {
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute())
        .thenThrow(new ApiException(new IOException("Connection reset")));
    when(batchApi.readNamespacedJob(any(), eq(NAMESPACE))).thenReturn(readJobRequest);
    when(readJobRequest.execute()).thenReturn(createdJob());
    stubSecretCreation();
    stubJobResume();

    PipelineServiceClientResponse response =
        client.runApplicationFlow(createTestApplication("Query Runner"));

    assertEquals(200, response.getCode());
    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    String jobName = jobCaptor.getValue().getMetadata().getName();
    verify(batchApi).readNamespacedJob(eq(jobName), eq(NAMESPACE));
    assertOwnedBy(capturedSecret(), "batch/v1", "Job", jobName, JOB_UID);
  }

  @Test
  void testRunAutomationsWorkflowDeletesTheJobWhenItsSecretCannotBeWritten() throws Exception {
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenReturn(createdJob());
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));
    when(batchApi.deleteNamespacedJob(any(), eq(NAMESPACE))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.propagationPolicy(eq("Background"))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.execute()).thenReturn(new V1Status());

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> client.runAutomationsWorkflow(createTestWorkflow("Nightly Cleanup")));

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    verify(batchApi)
        .deleteNamespacedJob(eq(jobCaptor.getValue().getMetadata().getName()), eq(NAMESPACE));
  }

  /**
   * K8s rebuilds a run from the pipeline it is handed, so a run's scope reaches the job through the
   * interface default: a scoped copy, leaving the caller's pipeline as it was.
   */
  @Test
  void testRunPipelineScopesTheJobToTheRunsTestCases() throws Exception {
    IngestionPipeline pipeline =
        createTestPipeline("suite-pipeline", null)
            .withPipelineType(PipelineType.TEST_SUITE)
            .withSourceConfig(new SourceConfig().withConfig(new TestSuitePipeline()));
    stubRunJobCreation();

    client.runPipelineWithOptions(
        pipeline,
        testService,
        RunOptions.withSourceConfigOverride(Map.of("testCases", List.of("row_count"))));

    String workflowConfig = secretConfig(capturedSecret());
    assertTrue(workflowConfig.contains("testCases"), workflowConfig);
    assertTrue(workflowConfig.contains("row_count"), workflowConfig);
    assertNull(
        JsonUtils.convertValue(pipeline.getSourceConfig().getConfig(), TestSuitePipeline.class)
            .getTestCases());
  }

  @Test
  void testBuildEnvVarsReadConfigFromTheRunSecretAndIncludeExtraEnvVars() {
    K8sPipelineClient clientWithExtraEnvs = createClientWithExtraEnvVars();
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    String runId = UUID.randomUUID().toString();

    List<V1EnvVar> envVars = clientWithExtraEnvs.buildEnvVars(pipeline, runId);
    Map<String, String> envMap = toEnvMap(envVars);

    assertConfigReadFromSecret(envVars, envMap.get("jobName"));
    assertEquals("om-job-test-pipeline-" + runId.substring(0, 8), envMap.get("jobName"));
    assertEquals("bar", envMap.get("FOO"));
    assertEquals("qux", envMap.get("BAZ"));
    assertFalse(envMap.containsKey("OPENMETADATA_SERVER_URL"));
  }

  @Test
  void testExitHandlerEnvVarsReadConfigFromTheRunSecretAndIncludeExtraEnvVars() {
    K8sPipelineClient clientWithExtraEnvs = createClientWithExtraEnvVars();
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    String runId = UUID.randomUUID().toString();

    List<V1EnvVar> envVars = clientWithExtraEnvs.buildExitHandlerEnvVars(pipeline, runId);
    Map<String, String> envMap = toEnvMap(envVars);

    assertConfigReadFromSecret(envVars, "om-job-test-pipeline-" + runId.substring(0, 8));
    assertEquals("bar", envMap.get("FOO"));
    assertEquals("qux", envMap.get("BAZ"));
    assertFalse(envMap.containsKey("OPENMETADATA_SERVER_URL"));
  }

  @Test
  void testBuildCronOMJobReadsConfigFromThePipelineSecret() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");

    CronOMJob cronOMJob = clientWithOMJob.buildCronOMJob(pipeline);

    assertEquals("om-cronomjob-test-pipeline", cronOMJob.getMetadata().getName());
    assertEquals("0 * * * *", cronOMJob.getSpec().getSchedule());
    assertEquals("UTC", cronOMJob.getSpec().getTimeZone());

    OMJob.OMJobSpec omJobSpec = cronOMJob.getSpec().getOmJobSpec();
    assertConfigReadFromSecret(omJobSpec.getMainPodSpec().getEnv(), "om-secret-test-pipeline");
    assertConfigReadFromSecret(omJobSpec.getExitHandlerSpec().getEnv(), "om-secret-test-pipeline");
    assertFalse(
        JsonUtils.pojoToJson(cronOMJob.toMap()).contains(CONFIG_MARKER),
        "the CronOMJob must not carry the config");
  }

  @Test
  void testConfiguredLabelsAndAnnotationsOnCronOMJob() {
    String podLabels = "app.kubernetes.io/instance=argocd-app,app.kubernetes.io/component=x";
    String podAnnotations =
        "argocd.argoproj.io/compare-options=IgnoreExtraneous,"
            + "argocd.argoproj.io/sync-options=Prune=false";
    K8sPipelineClient clientWithMetadata =
        createClientWithParams(
            Map.of(
                "useOMJobOperator",
                "true",
                "podLabels",
                podLabels,
                "podAnnotations",
                podAnnotations));
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");

    CronOMJob cronOMJob = clientWithMetadata.buildCronOMJob(pipeline);

    Map<String, String> labels = cronOMJob.getMetadata().getLabels();
    assertEquals("argocd-app", labels.get("app.kubernetes.io/instance"));
    assertEquals("ingestion", labels.get("app.kubernetes.io/component"));
    Map<String, String> annotations = cronOMJob.getMetadata().getAnnotations();
    assertEquals("IgnoreExtraneous", annotations.get("argocd.argoproj.io/compare-options"));
    assertEquals("Prune=false", annotations.get("argocd.argoproj.io/sync-options"));

    OMJob.OMJobSpec omJobSpec = cronOMJob.getSpec().getOmJobSpec();
    for (OMJob.OMJobPodSpec pod :
        List.of(omJobSpec.getMainPodSpec(), omJobSpec.getExitHandlerSpec())) {
      assertEquals("argocd-app", pod.getLabels().get("app.kubernetes.io/instance"));
      assertEquals("ingestion", pod.getLabels().get("app.kubernetes.io/component"));
      assertEquals(
          "IgnoreExtraneous", pod.getAnnotations().get("argocd.argoproj.io/compare-options"));
    }
  }

  @Test
  void testConfiguredLabelsAndAnnotationsOnPlainCronJobResources() throws Exception {
    K8sPipelineClient plainClient =
        createClientWithParams(
            Map.of(
                "useOMJobOperator",
                "false",
                "podLabels",
                "app.kubernetes.io/instance=argocd-app",
                "podAnnotations",
                "argocd.argoproj.io/compare-options=IgnoreExtraneous"));
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    setupDeploymentMocks();

    plainClient.deployPipeline(pipeline, testService);

    ArgumentCaptor<V1Secret> secretCaptor = ArgumentCaptor.forClass(V1Secret.class);
    ArgumentCaptor<V1CronJob> cronJobCaptor = ArgumentCaptor.forClass(V1CronJob.class);
    verify(coreApi).createNamespacedSecret(eq(NAMESPACE), secretCaptor.capture());
    verify(batchApi).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());

    V1CronJob cronJob = cronJobCaptor.getValue();
    List<V1ObjectMeta> allMetadata =
        List.of(
            secretCaptor.getValue().getMetadata(),
            cronJob.getMetadata(),
            cronJob.getSpec().getJobTemplate().getMetadata(),
            cronJob.getSpec().getJobTemplate().getSpec().getTemplate().getMetadata());
    for (V1ObjectMeta metadata : allMetadata) {
      assertEquals("argocd-app", metadata.getLabels().get("app.kubernetes.io/instance"));
      assertEquals(
          "IgnoreExtraneous", metadata.getAnnotations().get("argocd.argoproj.io/compare-options"));
    }
  }

  @Test
  void testBuildCronOMJobWithCustomTimezone() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    pipeline.getAirflowConfig().setPipelineTimezone("America/New_York");

    CronOMJob cronOMJob = clientWithOMJob.buildCronOMJob(pipeline);

    assertEquals("America/New_York", cronOMJob.getSpec().getTimeZone());
  }

  @Test
  void testBuildCronOMJobWithDisabledPipeline() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    pipeline.setEnabled(false);

    CronOMJob cronOMJob = clientWithOMJob.buildCronOMJob(pipeline);

    assertTrue(cronOMJob.getSpec().getSuspend());
  }

  @Test
  void testBuildCronOMJobWithHistoryLimits() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");

    CronOMJob cronOMJob = clientWithOMJob.buildCronOMJob(pipeline);

    assertEquals(3, cronOMJob.getSpec().getSuccessfulJobsHistoryLimit());
    assertEquals(3, cronOMJob.getSpec().getFailedJobsHistoryLimit());
  }

  @Test
  void testBuildCronOMJobWithStartingDeadline() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");

    CronOMJob cronOMJob = clientWithOMJob.buildCronOMJob(pipeline);

    assertNotNull(cronOMJob.getSpec().getStartingDeadlineSeconds());
    assertEquals(60, cronOMJob.getSpec().getStartingDeadlineSeconds());
  }

  @Test
  void testOMCronScheduleConversion() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);

    // Test daily schedule
    IngestionPipeline dailyPipeline = createTestPipeline("daily", "@daily");
    CronOMJob dailyCron = clientWithOMJob.buildCronOMJob(dailyPipeline);
    assertEquals("0 0 * * *", dailyCron.getSpec().getSchedule());

    // Test hourly schedule
    IngestionPipeline hourlyPipeline = createTestPipeline("hourly", "@hourly");
    CronOMJob hourlyCron = clientWithOMJob.buildCronOMJob(hourlyPipeline);
    assertEquals("0 * * * *", hourlyCron.getSpec().getSchedule());

    // Test weekly schedule
    IngestionPipeline weeklyPipeline = createTestPipeline("weekly", "@weekly");
    CronOMJob weeklyCron = clientWithOMJob.buildCronOMJob(weeklyPipeline);
    assertEquals("0 0 * * 0", weeklyCron.getSpec().getSchedule());

    // Test custom cron expression
    IngestionPipeline customPipeline = createTestPipeline("custom", "*/15 * * * *");
    CronOMJob customCron = clientWithOMJob.buildCronOMJob(customPipeline);
    assertEquals("*/15 * * * *", customCron.getSpec().getSchedule());
  }

  @Test
  void testKillIngestionDeletesActiveJobs() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    V1Job activeJob =
        new V1Job()
            .metadata(new V1ObjectMeta().name("om-job-test-pipeline-abc123"))
            .status(new V1JobStatus().active(1));
    V1JobList jobList = new V1JobList().items(List.of(activeJob));

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.labelSelector(any())).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(jobList);
    when(batchApi.deleteNamespacedJob(any(), eq(NAMESPACE))).thenReturn(deleteJobRequest);
    when(deleteJobRequest.propagationPolicy(any())).thenReturn(deleteJobRequest);
    when(deleteJobRequest.execute()).thenReturn(new V1Status());

    PipelineServiceClientResponse response = client.killIngestion(pipeline);

    assertEquals(200, response.getCode());
    assertTrue(response.getReason().contains("1"));
    verify(batchApi).deleteNamespacedJob(eq("om-job-test-pipeline-abc123"), eq(NAMESPACE));
    verify(deleteJobRequest).propagationPolicy("Background");
    // The garbage collector deletes the run's pod and Secret with the Job
    verify(coreApi, never()).deleteNamespacedSecret(any(), any());
  }

  /** The raw list asked for full JSON objects at the path and selector given. */
  private void assertRawListRequest(String path, String labelSelector) {
    ArgumentCaptor<Request> requestCaptor = ArgumentCaptor.forClass(Request.class);
    verify(httpClient).newCall(requestCaptor.capture());
    Request request = requestCaptor.getValue();
    assertEquals(path, request.url().encodedPath());
    assertEquals(labelSelector, request.url().queryParameter("labelSelector"));
    assertEquals("application/json", request.header("Accept"));
  }

  /**
   * A Job of test-pipeline as the API returns it: finished or not, with its config env read from
   * the earlier release's ConfigMap or from the pipeline Secret.
   */
  private static ObjectNode jobJson(boolean finished, boolean readsEarlierConfigMap) {
    ObjectMapper mapper = new ObjectMapper();
    ObjectNode job = mapper.createObjectNode();
    ArrayNode conditions = job.putObject("status").putArray("conditions");
    if (finished) {
      conditions.addObject().put("type", "Complete").put("status", "True");
    }
    job.putObject("spec")
        .putObject("template")
        .set("spec", podSpecReadingConfig(mapper, readsEarlierConfigMap));
    return job;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> omJob(String phase, boolean readsEarlierConfigMap) {
    ObjectMapper mapper = new ObjectMapper();
    ObjectNode omJob = mapper.createObjectNode();
    omJob.putObject("status").put("phase", phase);
    omJob.putObject("spec").set("mainPodSpec", podSpecReadingConfig(mapper, readsEarlierConfigMap));
    return mapper.convertValue(omJob, Map.class);
  }

  private static ObjectNode podSpecReadingConfig(
      ObjectMapper mapper, boolean readsEarlierConfigMap) {
    ObjectNode podSpec = mapper.createObjectNode();
    ObjectNode valueFrom =
        podSpec
            .putArray("containers")
            .addObject()
            .putArray("env")
            .addObject()
            .put("name", "config")
            .putObject("valueFrom");
    valueFrom
        .putObject(readsEarlierConfigMap ? "configMapKeyRef" : "secretKeyRef")
        .put("name", readsEarlierConfigMap ? "om-config-test-pipeline" : "om-secret-test-pipeline")
        .put("key", "config");
    return podSpec;
  }

  private static String itemsJson(ObjectNode... items) {
    ObjectMapper mapper = new ObjectMapper();
    ObjectNode root = mapper.createObjectNode();
    ArrayNode array = root.putArray("items");
    for (ObjectNode item : items) {
      array.add(item);
    }
    return root.toString();
  }

  @Test
  void testToggleIngestionSuspendsCronJob() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    pipeline.setEnabled(true);

    V1CronJob cronJob =
        new V1CronJob()
            .metadata(new V1ObjectMeta().name("om-cronjob-test-pipeline"))
            .spec(new V1CronJobSpec().suspend(false));

    when(batchApi.readNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(readCronJobRequest);
    when(readCronJobRequest.execute()).thenReturn(cronJob);
    when(batchApi.replaceNamespacedCronJob(any(), eq(NAMESPACE), any()))
        .thenReturn(replaceCronJobRequest);
    when(replaceCronJobRequest.execute()).thenReturn(cronJob);

    PipelineServiceClientResponse response = client.toggleIngestion(pipeline);

    assertEquals(200, response.getCode());
    assertTrue(response.getReason().contains("disabled"));
    assertFalse(pipeline.getEnabled());

    ArgumentCaptor<V1CronJob> cronJobCaptor = ArgumentCaptor.forClass(V1CronJob.class);
    verify(batchApi).replaceNamespacedCronJob(any(), eq(NAMESPACE), cronJobCaptor.capture());
    assertTrue(cronJobCaptor.getValue().getSpec().getSuspend());
  }

  @Test
  void testToggleIngestionEnablesCronJob() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    pipeline.setEnabled(false);

    V1CronJob cronJob =
        new V1CronJob()
            .metadata(new V1ObjectMeta().name("om-cronjob-test-pipeline"))
            .spec(new V1CronJobSpec().suspend(true));

    when(batchApi.readNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(readCronJobRequest);
    when(readCronJobRequest.execute()).thenReturn(cronJob);
    when(batchApi.replaceNamespacedCronJob(any(), eq(NAMESPACE), any()))
        .thenReturn(replaceCronJobRequest);
    when(replaceCronJobRequest.execute()).thenReturn(cronJob);

    PipelineServiceClientResponse response = client.toggleIngestion(pipeline);

    assertEquals(200, response.getCode());
    assertTrue(response.getReason().contains("enabled"));
    assertTrue(pipeline.getEnabled());
  }

  @Test
  void testDeletePipelineRemovesAllResources() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.labelSelector(any())).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList().items(List.of()));

    when(batchApi.deleteNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(deleteCronJobRequest);
    when(deleteCronJobRequest.execute()).thenReturn(new V1Status());

    when(coreApi.deleteNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute()).thenReturn(new V1Status());

    when(coreApi.deleteNamespacedConfigMap(any(), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenReturn(new V1Status());
    stubRunSecrets(
        List.of(new V1Secret().metadata(new V1ObjectMeta().name("om-job-test-pipeline-abc123"))));

    PipelineServiceClientResponse response = client.deletePipeline(pipeline);

    assertEquals(200, response.getCode());
    verify(batchApi).deleteNamespacedCronJob(eq("om-cronjob-test-pipeline"), eq(NAMESPACE));
    verify(coreApi).deleteNamespacedSecret(eq("om-secret-test-pipeline"), eq(NAMESPACE));
    // A killed run's Secret has no owner left, so the pipeline's deletion sweeps it
    verify(coreApi).deleteNamespacedSecret(eq("om-job-test-pipeline-abc123"), eq(NAMESPACE));
    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  /** The run Secrets are swept even when the pipeline Secret's delete fails. */
  @Test
  void testDeletePipelineSweepsRunSecretsWhenThePipelineSecretDeleteFails() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.labelSelector(any())).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList().items(List.of()));
    when(batchApi.deleteNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(deleteCronJobRequest);
    when(deleteCronJobRequest.execute()).thenReturn(new V1Status());
    when(coreApi.deleteNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute())
        .thenThrow(new ApiException(503, "Unavailable"))
        .thenReturn(new V1Status());
    when(coreApi.deleteNamespacedConfigMap(any(), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenReturn(new V1Status());
    stubRunSecrets(
        List.of(new V1Secret().metadata(new V1ObjectMeta().name("om-job-test-pipeline-abc123"))));

    IngestionRunnerUnavailableException failure =
        assertThrows(
            IngestionRunnerUnavailableException.class, () -> client.deletePipeline(pipeline));

    assertTrue(failure.getMessage().contains("Failed to delete secret"));
    verify(coreApi).deleteNamespacedSecret(eq("om-job-test-pipeline-abc123"), eq(NAMESPACE));
  }

  @Test
  void testDeletePipelineWithOMJobOperatorDeletesItsOMJobsAfterTheCronOMJob() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineJobSecretAndConfigMapDeletion();
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline")))
        .thenReturn(deleteCustomObjectRequest);
    stubPipelineOMJobs(
        Map.of(
            "items",
            List.of(
                Map.of("metadata", Map.of("name", "om-job-test-pipeline-1")),
                Map.of("metadata", Map.of("name", "om-cronomjob-test-pipeline-2")))));
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.propagationPolicy(eq("Background")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenReturn(Map.of("status", "deleted"));

    PipelineServiceClientResponse response = clientWithOMJob.deletePipeline(pipeline);

    assertEquals(200, response.getCode());
    InOrder order = inOrder(customObjectsApi);
    order
        .verify(customObjectsApi)
        .deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline"));
    order
        .verify(customObjectsApi)
        .listNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"));
    for (String omJobName : List.of("om-job-test-pipeline-1", "om-cronomjob-test-pipeline-2")) {
      verify(customObjectsApi)
          .deleteNamespacedCustomObject(
              eq("pipelines.openmetadata.org"),
              eq("v1"),
              eq(NAMESPACE),
              eq("omjobs"),
              eq(omJobName));
    }
  }

  @Test
  void testDeletePipelineWithOMJobOperatorReportsOMJobDeletionFailure() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineJobSecretAndConfigMapDeletion();
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenReturn(Map.of("status", "deleted"));
    when(customObjectsApi.listNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.labelSelector(eq("app.kubernetes.io/pipeline=test-pipeline")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.execute()).thenThrow(new ApiException(500, "list failure"));

    IngestionRunnerUnavailableException failure =
        assertThrows(
            IngestionRunnerUnavailableException.class,
            () -> clientWithOMJob.deletePipeline(pipeline));

    assertTrue(failure.getMessage().contains("Failed to delete omjobs"));
    verify(coreApi).deleteNamespacedSecret(eq("om-secret-test-pipeline"), eq(NAMESPACE));
    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  @Test
  void testDeletePipelineRaisesTheRunnerUnavailableTheRepositoryHandlesWhenTheCronJobStays()
      throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubPipelineJobSecretAndConfigMapDeletion();
    when(batchApi.deleteNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(deleteCronJobRequest);
    when(deleteCronJobRequest.execute())
        .thenThrow(new ApiException(new ConnectException("Connection refused")));

    IngestionRunnerUnavailableException failure =
        assertThrows(
            IngestionRunnerUnavailableException.class, () -> client.deletePipeline(pipeline));

    assertTrue(failure.getMessage().contains("Failed to delete cronjob"));
    verify(coreApi).deleteNamespacedSecret(eq("om-secret-test-pipeline"), eq(NAMESPACE));
    verify(coreApi).deleteNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE));
  }

  private void stubPipelineJobSecretAndConfigMapDeletion() throws ApiException {
    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.labelSelector(any())).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList().items(List.of()));
    when(coreApi.deleteNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute()).thenReturn(new V1Status());
    when(coreApi.deleteNamespacedConfigMap(any(), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenReturn(new V1Status());
    stubRunSecrets(List.of());
  }

  private void stubNoOMJobs() throws ApiException {
    stubPipelineOMJobs(Map.of("items", List.of()));
  }

  private void stubPipelineOMJobs(Map<String, Object> omJobs) throws ApiException {
    when(customObjectsApi.listNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.labelSelector(eq("app.kubernetes.io/pipeline=test-pipeline")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.execute()).thenReturn(omJobs);
  }

  @Test
  void testDeployPipelineRollbackOnCronJobFailure() throws Exception {
    // Tests P0: Resource cleanup on partial deployment failure
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");

    // Secret creation succeeds
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenReturn(new V1Secret());

    // CronJob creation fails with 403 (non-retryable)
    when(batchApi.readNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(readCronJobRequest);
    when(readCronJobRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(batchApi.createNamespacedCronJob(eq(NAMESPACE), any())).thenReturn(createCronJobRequest);
    when(createCronJobRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));

    // Setup rollback mocks
    when(coreApi.deleteNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute()).thenReturn(new V1Status());

    // Verify deployment fails and rollback occurs
    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> client.deployPipeline(pipeline, testService));

    // Verify rollback deleted the created Secret, and the earlier release's ConfigMap stays until
    // a deploy succeeds
    verify(coreApi).deleteNamespacedSecret(eq("om-secret-test-pipeline"), eq(NAMESPACE));
    verify(coreApi, never()).deleteNamespacedConfigMap(any(), any());
  }

  @Test
  void testOptimisticLockingUsesResourceVersion() throws Exception {
    // Tests P1: Optimistic locking with resourceVersion
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubNoEarlierReleaseConfigMap();

    // Secret exists with resourceVersion
    V1Secret existingSecret =
        new V1Secret()
            .metadata(new V1ObjectMeta().name("om-secret-test-pipeline").resourceVersion("67890"));
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenReturn(existingSecret);
    when(coreApi.replaceNamespacedSecret(any(), eq(NAMESPACE), any()))
        .thenReturn(replaceSecretRequest);
    when(replaceSecretRequest.execute()).thenReturn(new V1Secret());

    // CronJob exists with resourceVersion
    V1CronJob existingCronJob =
        new V1CronJob()
            .metadata(new V1ObjectMeta().name("om-cronjob-test-pipeline").resourceVersion("11111"))
            .spec(new V1CronJobSpec().schedule("0 * * * *"));
    when(batchApi.readNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(readCronJobRequest);
    when(readCronJobRequest.execute()).thenReturn(existingCronJob);
    when(batchApi.replaceNamespacedCronJob(any(), eq(NAMESPACE), any()))
        .thenReturn(replaceCronJobRequest);
    when(replaceCronJobRequest.execute()).thenReturn(new V1CronJob());

    PipelineServiceClientResponse response = client.deployPipeline(pipeline, testService);
    assertEquals(200, response.getCode());

    // Verify resourceVersion is set on updates
    ArgumentCaptor<V1Secret> secretCaptor = ArgumentCaptor.forClass(V1Secret.class);
    verify(coreApi).replaceNamespacedSecret(any(), eq(NAMESPACE), secretCaptor.capture());
    assertEquals("67890", secretCaptor.getValue().getMetadata().getResourceVersion());

    ArgumentCaptor<V1CronJob> cronJobCaptor = ArgumentCaptor.forClass(V1CronJob.class);
    verify(batchApi).replaceNamespacedCronJob(any(), eq(NAMESPACE), cronJobCaptor.capture());
    assertEquals("11111", cronJobCaptor.getValue().getMetadata().getResourceVersion());
  }

  @Test
  void testSecurityContextIsSetOnJob() throws Exception {
    // Tests P0: Pod security context (non-root, drop capabilities)
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunJobCreation();

    client.runPipeline(pipeline, testService);

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());

    assertSecurityContextIsSet(jobCaptor.getValue());
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "||",
        "''||",
        "null||",
        "{\"type\":\"RuntimeDefault\"}|RuntimeDefault|",
        "{\"type\":\"Unconfined\"}|Unconfined|",
        "{\"type\":\"Localhost\",\"localhostProfile\":\"profiles/ingestion.json\"}|Localhost|profiles/ingestion.json"
      },
      delimiter = '|')
  void testSeccompConfigurationFromYamlIsSetOnJob(
      String seccompEnv, String type, String localhostProfile) throws Exception {
    String seccompConfiguration =
        Files.readAllLines(Path.of("..", "conf", "openmetadata.yaml")).stream()
            .map(String::strip)
            .filter(line -> line.startsWith("seccomp:"))
            .findFirst()
            .orElseThrow();
    String yaml =
        """
        enabled: true
        metadataApiEndpoint: http://localhost:8585/api
        parameters:
          namespace: openmetadata-pipelines
          skipInit: true
          %s
        """
            .formatted(seccompConfiguration);
    StringSubstitutor substitutor =
        new StringSubstitutor(seccompEnv == null ? Map.of() : Map.of("K8S_SECCOMP", seccompEnv));
    substitutor.setEnableSubstitutionInVariables(true);
    SubstitutingSourceProvider sourceProvider =
        new SubstitutingSourceProvider(
            ignored -> new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)),
            substitutor);
    PipelineServiceClientConfiguration config;
    try (InputStream input = sourceProvider.open("seccomp-config")) {
      config =
          new ObjectMapper(new YAMLFactory())
              .readValue(input, PipelineServiceClientConfiguration.class);
    }
    client = new K8sPipelineClient(config);
    client.setBatchApi(batchApi);
    client.setCoreApi(coreApi);
    stubRunJobCreation();

    client.runPipeline(createTestPipeline("test-pipeline", null), testService);

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    V1PodSpec podSpec = jobCaptor.getValue().getSpec().getTemplate().getSpec();
    V1SeccompProfile expected =
        type == null ? null : new V1SeccompProfile().type(type).localhostProfile(localhostProfile);
    assertEquals(expected, podSpec.getSecurityContext().getSeccompProfile());
    assertEquals(expected, podSpec.getContainers().get(0).getSecurityContext().getSeccompProfile());

    CronOMJob cronOMJob = client.buildCronOMJob(createTestPipeline("test-pipeline", "0 * * * *"));
    OMJob.OMJobSpec omJobSpec = cronOMJob.getSpec().getOmJobSpec();
    assertEquals(expected, omJobSpec.getMainPodSpec().getSecurityContext().getSeccompProfile());
    assertEquals(expected, omJobSpec.getExitHandlerSpec().getSecurityContext().getSeccompProfile());
  }

  @Test
  void testRetryOnTransientFailure() throws Exception {
    // Tests P0: Retry logic with exponential backoff for K8s API calls
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    // First call fails with 503 (retryable), second call succeeds
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute())
        .thenThrow(new ApiException(503, "Service Unavailable"))
        .thenReturn(createdJob());
    stubSecretCreation();
    stubJobResume();

    PipelineServiceClientResponse response = client.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    // Verify the API was called twice (initial + 1 retry)
    verify(batchApi, times(2)).createNamespacedJob(eq(NAMESPACE), any());
  }

  @Test
  void testNoRetryOnNonRetryableError() throws Exception {
    // Tests P0: Retry logic should NOT retry on 4xx errors (except 429)
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> client.runPipeline(pipeline, testService));

    // Verify the API was only called once (no retry)
    verify(batchApi, times(1)).createNamespacedJob(eq(NAMESPACE), any());
  }

  @Test
  void runFailureReadsAsATriggerAndIsA503WhenARetryCanHelp() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);

    // Code 0: the request got no answer, so a retry once the cluster API is back can work. The
    // read-back of a Job the create may have written gets no answer either.
    when(createJobRequest.execute())
        .thenThrow(new ApiException(new ConnectException("Connection refused")));
    when(batchApi.readNamespacedJob(any(), eq(NAMESPACE))).thenReturn(readJobRequest);
    when(readJobRequest.execute())
        .thenThrow(new ApiException(new ConnectException("Connection refused")));
    IngestionPipelineDeploymentException unreachable =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> client.runPipeline(pipeline, testService));
    assertEquals(503, unreachable.getResponse().getStatus());
    assertTrue(unreachable.getMessage().startsWith("Failed to trigger pipeline [test-pipeline]"));

    // Throttled, or failing on the cluster's side: the codes the client itself retries on.
    for (int transientCode : new int[] {429, 500}) {
      // doThrow: re-stubbing through when() would call the mock, which still throws.
      doThrow(new ApiException(transientCode, "Transient")).when(createJobRequest).execute();
      IngestionPipelineDeploymentException retryable =
          assertThrows(
              IngestionPipelineDeploymentException.class,
              () -> client.runPipeline(pipeline, testService));
      assertEquals(503, retryable.getResponse().getStatus());
    }

    doThrow(new ApiException(403, "Forbidden")).when(createJobRequest).execute();
    IngestionPipelineDeploymentException rejected =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> client.runPipeline(pipeline, testService));
    assertEquals(400, rejected.getResponse().getStatus());
    assertTrue(rejected.getMessage().startsWith("Failed to trigger pipeline [test-pipeline]"));
  }

  @Test
  void testDetailedErrorMessageOnFailure() throws Exception {
    // Tests P1: Detailed error messages with hints
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    ApiException apiException = new ApiException(403, "Forbidden");
    when(createJobRequest.execute()).thenThrow(apiException);

    IngestionPipelineDeploymentException exception =
        assertThrows(
            IngestionPipelineDeploymentException.class,
            () -> client.runPipeline(pipeline, testService));

    // Verify error message contains helpful context
    String message = exception.getMessage();
    assertTrue(message.contains("403"), "Should contain HTTP status code");
    assertTrue(
        message.contains("openmetadata-pipelines") || message.contains("namespace"),
        "Should contain namespace context");
  }

  @Test
  void testPodAnnotations() throws Exception {
    // Tests P2: Pod annotations support
    Parameters params = new Parameters();
    params.setAdditionalProperty("namespace", NAMESPACE);
    params.setAdditionalProperty("skipInit", "true");
    params.setAdditionalProperty("ingestionImage", "openmetadata/ingestion:test");
    params.setAdditionalProperty(
        "podAnnotations", "prometheus.io/scrape=true,sidecar.istio.io/inject=false");

    PipelineServiceClientConfiguration config = new PipelineServiceClientConfiguration();
    config.setEnabled(true);
    config.setMetadataApiEndpoint("http://localhost:8585/api");
    config.setParameters(params);

    K8sPipelineClient clientWithAnnotations = new K8sPipelineClient(config);
    clientWithAnnotations.setBatchApi(batchApi);
    clientWithAnnotations.setCoreApi(coreApi);

    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunJobCreation();

    clientWithAnnotations.runPipeline(pipeline, testService);

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());

    V1Job createdJob = jobCaptor.getValue();
    Map<String, String> annotations =
        createdJob.getSpec().getTemplate().getMetadata().getAnnotations();

    assertNotNull(annotations, "Should have annotations");
    assertEquals("true", annotations.get("prometheus.io/scrape"));
    assertEquals("false", annotations.get("sidecar.istio.io/inject"));
    assertEquals(
        "true", capturedSecret().getMetadata().getAnnotations().get("prometheus.io/scrape"));
  }

  @Test
  void testCronScheduleConversion() throws Exception {
    IngestionPipeline hourlyPipeline = createTestPipeline("hourly", "@hourly");
    IngestionPipeline dailyPipeline = createTestPipeline("daily", "@daily");
    IngestionPipeline weeklyPipeline = createTestPipeline("weekly", "@weekly");
    IngestionPipeline monthlyPipeline = createTestPipeline("monthly", "@monthly");
    IngestionPipeline customPipeline = createTestPipeline("custom", "30 2 * * 1-5");

    setupDeploymentMocks();

    ArgumentCaptor<V1CronJob> cronJobCaptor = ArgumentCaptor.forClass(V1CronJob.class);

    client.deployPipeline(hourlyPipeline, testService);
    verify(batchApi, times(1)).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());
    assertEquals("0 * * * *", cronJobCaptor.getValue().getSpec().getSchedule());

    resetAllMocks();
    setupDeploymentMocks();
    client.deployPipeline(dailyPipeline, testService);
    verify(batchApi, times(1)).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());
    assertEquals("0 0 * * *", cronJobCaptor.getValue().getSpec().getSchedule());

    resetAllMocks();
    setupDeploymentMocks();
    client.deployPipeline(weeklyPipeline, testService);
    verify(batchApi, times(1)).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());
    assertEquals("0 0 * * 0", cronJobCaptor.getValue().getSpec().getSchedule());

    resetAllMocks();
    setupDeploymentMocks();
    client.deployPipeline(monthlyPipeline, testService);
    verify(batchApi, times(1)).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());
    assertEquals("0 0 1 * *", cronJobCaptor.getValue().getSpec().getSchedule());

    resetAllMocks();
    setupDeploymentMocks();
    client.deployPipeline(customPipeline, testService);
    verify(batchApi, times(1)).createNamespacedCronJob(eq(NAMESPACE), cronJobCaptor.capture());
    assertEquals("30 2 * * 1-5", cronJobCaptor.getValue().getSpec().getSchedule());
  }

  @Test
  void testGetQueuedPipelineStatusCostsNoApiCall() {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    assertTrue(client.getQueuedPipelineStatus(pipeline).isEmpty());

    verifyNoInteractions(batchApi);
  }

  @Test
  void testGetLastIngestionLogsPrefersMainPodAndReturnsTaskLogs() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    String podListJson =
        podListJson(
            new PodFixture(
                "newer-sidecar", OffsetDateTime.parse("2026-03-09T10:20:30Z"), Map.of(), null),
            new PodFixture(
                "older-main",
                OffsetDateTime.parse("2026-03-09T10:19:30Z"),
                Map.of("omjob.pipelines.openmetadata.org/pod-type", "main"),
                null));
    String podDetailJson =
        podListJson(
            new PodFixture(
                "older-main",
                OffsetDateTime.parse("2026-03-09T10:19:30Z"),
                Map.of("omjob.pipelines.openmetadata.org/pod-type", "main"),
                List.of("main", "sidecar")));

    stubPodMetadataFetch(podListJson, podDetailJson);

    when(coreApi.readNamespacedPodLog(eq("older-main"), eq(NAMESPACE)))
        .thenReturn(readPodLogRequest);
    when(readPodLogRequest.container(eq("main"))).thenReturn(readPodLogRequest);
    when(readPodLogRequest.execute()).thenReturn(SAMPLE_INGESTION_LOG_LINE);

    Map<String, String> logs = client.getLastIngestionLogs(pipeline, null);

    assertEquals(SAMPLE_INGESTION_LOG_LINE, logs.get("ingestion_task"));
    assertEquals("1", logs.get("total"));
  }

  @Test
  void testGetLastIngestionLogsReturnsNoLogsMessageWhenLogsAreEmpty() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    String podListJson =
        podListJson(
            new PodFixture(
                "worker-pod", OffsetDateTime.parse("2026-03-09T10:20:30Z"), Map.of(), null));
    String podDetailJson =
        podListJson(
            new PodFixture(
                "worker-pod",
                OffsetDateTime.parse("2026-03-09T10:20:30Z"),
                Map.of(),
                List.of("worker")));

    stubPodMetadataFetch(podListJson, podDetailJson);

    when(coreApi.readNamespacedPodLog(eq("worker-pod"), eq(NAMESPACE)))
        .thenReturn(readPodLogRequest);
    when(readPodLogRequest.container(eq("worker"))).thenReturn(readPodLogRequest);
    when(readPodLogRequest.execute()).thenReturn("");

    Map<String, String> emptyLogs = client.getLastIngestionLogs(pipeline, null);
    assertEquals("No logs available for pod: worker-pod", emptyLogs.get("logs"));
  }

  @Test
  void testGetLastIngestionLogsSurfacesPodMetadataFetchFailure() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(apiClient.getBasePath()).thenReturn(K8S_BASE_PATH);
    when(apiClient.getHttpClient()).thenReturn(httpClient);
    Call failingCall = mock(Call.class);
    when(httpClient.newCall(any(Request.class))).thenReturn(failingCall);
    when(failingCall.execute()).thenThrow(new IOException("connection reset"));

    Map<String, String> failureLogs = client.getLastIngestionLogs(pipeline, null);

    assertTrue(
        failureLogs
            .get(PipelineServiceClientInterface.LOGS_ERROR_KEY)
            .contains("Failed to retrieve logs"));
    verifyNoInteractions(readPodLogRequest);
  }

  @Test
  void testGetLastIngestionLogsSurfacesLogReadFailureFromKubernetesApi() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    String podListJson =
        podListJson(
            new PodFixture(
                "worker-pod", OffsetDateTime.parse("2026-03-09T10:20:30Z"), Map.of(), null));
    String podDetailJson =
        podListJson(
            new PodFixture(
                "worker-pod",
                OffsetDateTime.parse("2026-03-09T10:20:30Z"),
                Map.of(),
                List.of("worker")));

    stubPodMetadataFetch(podListJson, podDetailJson);
    when(coreApi.readNamespacedPodLog(eq("worker-pod"), eq(NAMESPACE)))
        .thenReturn(readPodLogRequest);
    when(readPodLogRequest.container(eq("worker"))).thenReturn(readPodLogRequest);
    when(readPodLogRequest.execute()).thenThrow(new ApiException(500, "log read failed"));

    Map<String, String> failureLogs = client.getLastIngestionLogs(pipeline, null);

    assertTrue(
        failureLogs
            .get(PipelineServiceClientInterface.LOGS_ERROR_KEY)
            .contains("Failed to retrieve logs"));
  }

  @Test
  void testGetLastIngestionLogsReturnsNoPodsMessageWhenNoPodsMatch() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    stubPodListFetchOnly(podListJson());

    Map<String, String> logs = client.getLastIngestionLogs(pipeline, null);

    assertEquals("No pods found for this pipeline", logs.get("logs"));
    verifyNoInteractions(readPodLogRequest);
  }

  @Test
  void testGetLastIngestionLogsToleratesUnknownKubernetesFields() throws Exception {
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    String podListJson =
        "{\"items\":[{\"metadata\":{\"name\":\"worker-pod\","
            + "\"creationTimestamp\":\"2026-03-09T10:20:30Z\",\"labels\":{}},"
            + "\"status\":{\"allocatedResources\":{}}}]}";
    String podDetailJson =
        "{\"items\":[{\"metadata\":{\"name\":\"worker-pod\"},"
            + "\"spec\":{\"containers\":[{\"name\":\"worker\"}]},"
            + "\"status\":{\"allocatedResources\":{}}}]}";

    stubPodMetadataFetch(podListJson, podDetailJson);
    when(coreApi.readNamespacedPodLog(eq("worker-pod"), eq(NAMESPACE)))
        .thenReturn(readPodLogRequest);
    when(readPodLogRequest.container(eq("worker"))).thenReturn(readPodLogRequest);
    when(readPodLogRequest.execute()).thenReturn(SAMPLE_INGESTION_LOG_LINE);

    Map<String, String> logs = client.getLastIngestionLogs(pipeline, null);

    assertEquals(SAMPLE_INGESTION_LOG_LINE, logs.get("ingestion_task"));
  }

  @Test
  void testSelectContainerNamePrefersMainContainer() throws Exception {
    JsonNode pod = new ObjectMapper().readTree(fixtureWithContainers("main", "sidecar"));
    assertEquals("main", client.selectContainerName(pod.get("items").get(0)));
  }

  @Test
  void testSelectContainerNameFallsBackToFirstContainerWhenNoMainContainer() throws Exception {
    JsonNode pod = new ObjectMapper().readTree(fixtureWithContainers("worker"));
    assertEquals("worker", client.selectContainerName(pod.get("items").get(0)));
  }

  @Test
  void testSelectContainerNameReturnsIngestionWhenSpecMissing() throws Exception {
    JsonNode pod = new ObjectMapper().readTree("{\"metadata\":{\"name\":\"no-spec\"}}");
    assertEquals("main", client.selectContainerName(pod)); // CONTAINER_INGESTION == CONTAINER_MAIN
  }

  @Test
  void testSelectContainerNameReturnsIngestionWhenContainersMissing() throws Exception {
    JsonNode pod = new ObjectMapper().readTree("{\"spec\":{}}");
    assertEquals("main", client.selectContainerName(pod));
  }

  private static String fixtureWithContainers(String... containerNames) {
    return podListJson(
        new PodFixture("pod", OffsetDateTime.now(), Map.of(), List.of(containerNames)));
  }

  @Test
  void testParsePodSummariesParsesNameLabelsAndTimestamp() throws Exception {
    var summaries =
        client.parsePodSummaries(
            podListJson(
                new PodFixture(
                    "pod-a",
                    OffsetDateTime.parse("2026-03-09T10:19:30Z"),
                    Map.of("k", "v"),
                    null)));
    assertEquals(1, summaries.size());
    assertEquals("pod-a", summaries.get(0).name());
    assertEquals("v", summaries.get(0).labels().get("k"));
    assertEquals(
        OffsetDateTime.parse("2026-03-09T10:19:30Z"), summaries.get(0).creationTimestamp());
  }

  @Test
  void testParsePodSummariesSkipsPodWithoutName() throws Exception {
    var summaries = client.parsePodSummaries("{\"items\":[{\"metadata\":{}}]}");
    assertTrue(summaries.isEmpty());
  }

  @Test
  void testParsePodSummariesTreatsUnparsableTimestampAsNull() throws Exception {
    var summaries =
        client.parsePodSummaries(
            "{\"items\":[{\"metadata\":{\"name\":\"p\",\"creationTimestamp\":\"not-a-date\"}}]}");
    assertNull(summaries.get(0).creationTimestamp());
  }

  @Test
  void testParsePodSummariesThrowsOnMalformedJson() {
    assertThrows(IOException.class, () -> client.parsePodSummaries("{ invalid json"));
  }

  @Test
  void testSelectLatestPodPrefersMainPodOverNewerNonMainPod() throws Exception {
    var summaries =
        client.parsePodSummaries(
            podListJson(
                new PodFixture(
                    "newer-sidecar", OffsetDateTime.parse("2026-03-09T10:20:30Z"), Map.of(), null),
                new PodFixture(
                    "older-main",
                    OffsetDateTime.parse("2026-03-09T10:19:30Z"),
                    Map.of("omjob.pipelines.openmetadata.org/pod-type", "main"),
                    null)));
    assertEquals("older-main", client.selectLatestPod(summaries).name());
  }

  @Test
  void testSelectLatestPodReturnsNullForEmptyList() {
    assertNull(client.selectLatestPod(List.of()));
  }

  @Test
  void testGetServiceStatusHealthyWhenPermissionsAreAvailable() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute()).thenReturn(new V1PodList());

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.limit(1)).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList());

    when(coreApi.listNamespacedConfigMap(eq(NAMESPACE))).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.limit(1)).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.execute()).thenReturn(null);

    when(coreApi.listNamespacedSecret(eq(NAMESPACE))).thenReturn(listSecretRequest);
    when(listSecretRequest.limit(1)).thenReturn(listSecretRequest);
    when(listSecretRequest.execute()).thenReturn(null);

    PipelineServiceClientResponse response = client.getServiceStatus();

    assertEquals(200, response.getCode());
    assertEquals("kubernetes", response.getVersion());
    assertEquals("Kubernetes", response.getPlatform());
    assertTrue(response.getReason().contains("openmetadata-pipelines"));
  }

  @Test
  void testGetServiceStatusSurfacesMissingConfigMapAndSecretPermissions() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute()).thenReturn(new V1PodList());

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.limit(1)).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList());

    when(coreApi.listNamespacedConfigMap(eq(NAMESPACE))).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.limit(1)).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.execute()).thenThrow(new ApiException(403, "forbidden configmaps"));

    PipelineServiceClientResponse configMapFailure = client.getServiceStatus();
    assertEquals(403, configMapFailure.getCode());
    assertTrue(configMapFailure.getReason().contains("missing ConfigMap permissions"));

    reset(listConfigMapRequest);
    when(coreApi.listNamespacedConfigMap(eq(NAMESPACE))).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.limit(1)).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.execute()).thenReturn(null);

    when(coreApi.listNamespacedSecret(eq(NAMESPACE))).thenReturn(listSecretRequest);
    when(listSecretRequest.limit(1)).thenReturn(listSecretRequest);
    when(listSecretRequest.execute()).thenThrow(new ApiException(403, "forbidden secrets"));

    PipelineServiceClientResponse secretFailure = client.getServiceStatus();
    assertEquals(403, secretFailure.getCode());
    assertTrue(secretFailure.getReason().contains("missing Secret permissions"));
  }

  @Test
  void testGetServiceStatusToleratesUnsupportedPodAndJobFields() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute())
        .thenThrow(
            new IllegalArgumentException(
                "The field `allocatedResources` in the JSON string is not defined in the "
                    + "`V1PodStatus` properties. JSON: {\"allocatedResources\":{}}"));

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.limit(1)).thenReturn(listJobRequest);
    when(listJobRequest.execute())
        .thenThrow(
            new IllegalArgumentException(
                "The field `observedGeneration` in the JSON string is not defined in the "
                    + "`V1JobStatus` properties. JSON: {\"observedGeneration\":1}"));

    when(coreApi.listNamespacedConfigMap(eq(NAMESPACE))).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.limit(1)).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.execute()).thenReturn(null);

    when(coreApi.listNamespacedSecret(eq(NAMESPACE))).thenReturn(listSecretRequest);
    when(listSecretRequest.limit(1)).thenReturn(listSecretRequest);
    when(listSecretRequest.execute()).thenReturn(null);

    PipelineServiceClientResponse response = client.getServiceStatus();

    assertEquals(200, response.getCode());
    assertTrue(response.getReason().contains("Pod/job status details are unavailable"));
    verify(coreApi).listNamespacedConfigMap(eq(NAMESPACE));
    verify(coreApi).listNamespacedSecret(eq(NAMESPACE));
  }

  @Test
  void testGetServiceStatusRetriesThrottledPermissionProbe() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute()).thenReturn(new V1PodList());

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.limit(1)).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList());

    when(coreApi.listNamespacedConfigMap(eq(NAMESPACE))).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.limit(1)).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.execute()).thenThrow(new ApiException(429, "too many requests"));

    PipelineServiceClientResponse response = client.getServiceStatus();

    // Throttling clears on its own, unlike the 403 an RBAC gap produces, so it stays retryable.
    assertEquals(500, response.getCode());
    verify(listConfigMapRequest, times(3)).execute();
  }

  @Test
  void testGetServiceStatusKeepsApiServerOutageRetryable() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute()).thenThrow(new ApiException(503, "api server unavailable"));

    PipelineServiceClientResponse response = client.getServiceStatus();

    // 5xx from the API server is a blip, so it keeps the retryable 500 rather than its own code
    // and getServiceStatus() gives it the full three attempts.
    assertEquals(500, response.getCode());
    assertTrue(response.getReason().contains("api server unavailable"));
    verify(listPodRequest, times(3)).execute();
  }

  @Test
  void testGetServiceStatusReportsMalformedStatusAsUnhealthy() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute())
        .thenThrow(new IllegalArgumentException("Expected conditions to be an array"));

    PipelineServiceClientResponse response = client.getServiceStatus();

    assertEquals(422, response.getCode());
    assertTrue(response.getReason().contains("Failed to parse Kubernetes pod/job status"));
    verifyNoInteractions(batchApi, listConfigMapRequest, listSecretRequest);
  }

  @Test
  void testGetServiceStatusStillChecksPermissionsAfterUnsupportedPodFields() throws Exception {
    when(coreApi.listNamespacedPod(eq(NAMESPACE))).thenReturn(listPodRequest);
    when(listPodRequest.limit(1)).thenReturn(listPodRequest);
    when(listPodRequest.execute())
        .thenThrow(
            new IllegalArgumentException(
                "The field `allocatedResources` in the JSON string is not defined in the "
                    + "`V1PodStatus` properties. JSON: {\"allocatedResources\":{}}"));

    when(batchApi.listNamespacedJob(eq(NAMESPACE))).thenReturn(listJobRequest);
    when(listJobRequest.limit(1)).thenReturn(listJobRequest);
    when(listJobRequest.execute()).thenReturn(new V1JobList());

    when(coreApi.listNamespacedConfigMap(eq(NAMESPACE))).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.limit(1)).thenReturn(listConfigMapRequest);
    when(listConfigMapRequest.execute()).thenThrow(new ApiException(403, "forbidden configmaps"));

    PipelineServiceClientResponse response = client.getServiceStatus();

    assertEquals(403, response.getCode());
    assertTrue(response.getReason().contains("missing ConfigMap permissions"));
    verify(coreApi).listNamespacedConfigMap(eq(NAMESPACE));
  }

  @Test
  void testRunAutomationAndApplicationFlowsCreateJobs() throws Exception {
    Workflow workflow = createTestWorkflow("Nightly Cleanup");
    stubRunJobCreation();

    PipelineServiceClientResponse workflowResponse = client.runAutomationsWorkflow(workflow);

    assertEquals(200, workflowResponse.getCode());
    ArgumentCaptor<V1Job> workflowJobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), workflowJobCaptor.capture());
    assertEquals(
        List.of("python", "run_automation.py"),
        workflowJobCaptor
            .getValue()
            .getSpec()
            .getTemplate()
            .getSpec()
            .getContainers()
            .get(0)
            .getCommand());

    reset(batchApi, createJobRequest);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenReturn(createdJob());
    stubJobResume();

    App application = createTestApplication("Query Runner");
    PipelineServiceClientResponse applicationResponse = client.runApplicationFlow(application);

    assertEquals(200, applicationResponse.getCode());
    ArgumentCaptor<V1Job> applicationJobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), applicationJobCaptor.capture());
    V1Job applicationJob = applicationJobCaptor.getValue();
    assertEquals(
        List.of("python", "-m", "metadata.applications.runner"),
        applicationJob.getSpec().getTemplate().getSpec().getContainers().get(0).getCommand());
    assertEquals(
        "query-runner", applicationJob.getMetadata().getLabels().get("app.kubernetes.io/app-name"));
  }

  /**
   * An automation workflow's and an application's Jobs read their config from a Secret the Job
   * owns, like an ingestion run.
   */
  @Test
  void testAutomationAndApplicationJobsReadTheirConfigFromASecretTheJobOwns() throws Exception {
    stubRunJobCreation();

    client.runAutomationsWorkflow(
        createTestWorkflow("Nightly Cleanup")
            .withOpenMetadataServerConnection(createTestServerConnection()));
    client.runApplicationFlow(
        createTestApplication("Query Runner")
            .withOpenMetadataServerConnection(createTestServerConnection()));

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi, times(2)).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());
    ArgumentCaptor<V1Secret> secretCaptor = ArgumentCaptor.forClass(V1Secret.class);
    verify(coreApi, times(2)).createNamespacedSecret(eq(NAMESPACE), secretCaptor.capture());
    for (int run = 0; run < 2; run++) {
      V1Job job = jobCaptor.getAllValues().get(run);
      String jobName = job.getMetadata().getName();
      assertConfigReadFromSecret(
          job.getSpec().getTemplate().getSpec().getContainers().get(0).getEnv(), jobName);
      assertFalse(Yaml.dump(job).contains(CONFIG_MARKER), jobName + " must not carry the config");
      assertTrue(job.getSpec().getSuspend(), jobName + " must not start before its Secret exists");
      verify(batchApi).patchNamespacedJob(eq(jobName), eq(NAMESPACE), any());
      V1Secret secret = secretCaptor.getAllValues().get(run);
      assertEquals(jobName, secret.getMetadata().getName());
      assertOwnedBy(secret, "batch/v1", "Job", jobName, JOB_UID);
      assertTrue(secretConfig(secret).contains(CONFIG_MARKER), jobName + " needs the config");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void testConnectionAutomationReceivesIngestionMounts(final boolean useOperator) throws Exception {
    stubRunJobCreation();

    final var workflow =
        createTestWorkflow("Test Connection").withWorkflowType(WorkflowType.TEST_CONNECTION);
    volumeClient(useOperator).runAutomationsWorkflow(workflow);

    final var job = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), job.capture());
    final V1PodSpec spec = job.getValue().getSpec().getTemplate().getSpec();
    final JsonNode pod = new ObjectMapper().readTree(JSON.serialize(spec));
    assertVolumeFields(pod, pod.at("/containers/0"));
  }

  @Test
  void testSecurityContextIsSetOnAutomationJob() throws Exception {
    // Automation jobs must satisfy the same admission policies as ingestion jobs
    stubRunJobCreation();

    client.runAutomationsWorkflow(createTestWorkflow("Nightly Cleanup"));

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());

    assertSecurityContextIsSet(jobCaptor.getValue());
  }

  @Test
  void testSecurityContextIsSetOnApplicationJob() throws Exception {
    // Application jobs must satisfy the same admission policies as ingestion jobs
    stubRunJobCreation();

    client.runApplicationFlow(createTestApplication("Query Runner"));

    ArgumentCaptor<V1Job> jobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), jobCaptor.capture());

    assertSecurityContextIsSet(jobCaptor.getValue());
  }

  @Test
  void testConfiguredLabelsAndAnnotationsOnAutomationAndApplicationJobs() throws Exception {
    K8sPipelineClient clientWithMetadata =
        createClientWithParams(
            Map.of(
                "useOMJobOperator",
                "false",
                "podLabels",
                "app.kubernetes.io/instance=argocd-app,app.kubernetes.io/component=x",
                "podAnnotations",
                "argocd.argoproj.io/compare-options=IgnoreExtraneous"));

    stubRunJobCreation();

    clientWithMetadata.runAutomationsWorkflow(createTestWorkflow("Nightly Cleanup"));

    ArgumentCaptor<V1Job> workflowJobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), workflowJobCaptor.capture());
    assertConfiguredMetadataOnJobAndPod(
        workflowJobCaptor.getValue(), capturedSecret(), "automation");

    reset(batchApi, createJobRequest, coreApi);
    stubRunJobCreation();

    clientWithMetadata.runApplicationFlow(createTestApplication("Query Runner"));

    ArgumentCaptor<V1Job> applicationJobCaptor = ArgumentCaptor.forClass(V1Job.class);
    verify(batchApi).createNamespacedJob(eq(NAMESPACE), applicationJobCaptor.capture());
    assertConfiguredMetadataOnJobAndPod(
        applicationJobCaptor.getValue(), capturedSecret(), "application");
  }

  private static void assertConfiguredMetadataOnJobAndPod(
      V1Job job, V1Secret configSecret, String builtInComponent) {
    for (V1ObjectMeta metadata :
        List.of(
            job.getMetadata(),
            job.getSpec().getTemplate().getMetadata(),
            configSecret.getMetadata())) {
      assertEquals("argocd-app", metadata.getLabels().get("app.kubernetes.io/instance"));
      assertEquals(
          builtInComponent,
          metadata.getLabels().get("app.kubernetes.io/component"),
          "a built-in label wins over the configured value for the same key");
      assertEquals(
          "IgnoreExtraneous", metadata.getAnnotations().get("argocd.argoproj.io/compare-options"));
    }
  }

  @Test
  void testRunAutomationAndApplicationFlowsSurfaceApiFailures() throws Exception {
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenThrow(new ApiException(500, "job create failed"));

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> client.runAutomationsWorkflow(createTestWorkflow("Nightly Cleanup")));

    reset(batchApi, createJobRequest);
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenThrow(new ApiException(500, "job create failed"));

    assertThrows(
        IngestionPipelineDeploymentException.class,
        () -> client.runApplicationFlow(createTestApplication("Query Runner")));
  }

  @Test
  void testDeployPipelineWithOMJobOperatorCreatesCronOMJob() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubNoEarlierReleaseConfigMap();

    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenReturn(new V1Secret());

    when(customObjectsApi.getNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline")))
        .thenReturn(getCustomObjectRequest);
    when(getCustomObjectRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(customObjectsApi.createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("cronomjobs"), any()))
        .thenReturn(createCustomObjectRequest);
    when(createCustomObjectRequest.execute()).thenReturn(Map.of("status", "created"));

    PipelineServiceClientResponse response = clientWithOMJob.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    assertEquals(Boolean.TRUE, pipeline.getDeployed());
    ArgumentCaptor<Object> cronOMJobCaptor = ArgumentCaptor.forClass(Object.class);
    verify(customObjectsApi)
        .createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            cronOMJobCaptor.capture());

    @SuppressWarnings("unchecked")
    Map<String, Object> cronOMJob = (Map<String, Object>) cronOMJobCaptor.getValue();
    @SuppressWarnings("unchecked")
    Map<String, Object> metadata = (Map<String, Object>) cronOMJob.get("metadata");
    assertEquals("om-cronomjob-test-pipeline", metadata.get("name"));
  }

  @Test
  void testDeployPipelineWithOMJobOperatorPreservesResourceVersionOnUpdate() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    stubNoEarlierReleaseConfigMap();

    V1Secret existingSecret =
        new V1Secret()
            .metadata(new V1ObjectMeta().name("om-secret-test-pipeline").resourceVersion("67890"));
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenReturn(existingSecret);
    when(coreApi.replaceNamespacedSecret(any(), eq(NAMESPACE), any()))
        .thenReturn(replaceSecretRequest);
    when(replaceSecretRequest.execute()).thenReturn(new V1Secret());

    when(customObjectsApi.getNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline")))
        .thenReturn(getCustomObjectRequest);
    when(getCustomObjectRequest.execute())
        .thenReturn(Map.of("metadata", Map.of("resourceVersion", "99999")));
    when(customObjectsApi.replaceNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline"),
            any()))
        .thenReturn(replaceCustomObjectRequest);
    when(replaceCustomObjectRequest.execute()).thenReturn(Map.of("status", "updated"));

    PipelineServiceClientResponse response = clientWithOMJob.deployPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    ArgumentCaptor<Object> cronOMJobCaptor = ArgumentCaptor.forClass(Object.class);
    verify(customObjectsApi)
        .replaceNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline"),
            cronOMJobCaptor.capture());

    @SuppressWarnings("unchecked")
    Map<String, Object> cronOMJob = (Map<String, Object>) cronOMJobCaptor.getValue();
    @SuppressWarnings("unchecked")
    Map<String, Object> metadata = (Map<String, Object>) cronOMJob.get("metadata");
    assertEquals("99999", metadata.get("resourceVersion"));
  }

  @Test
  void testRunPipelineWithOMJobOperatorCreatesMainAndExitPods() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);
    stubRunOMJobCreation();

    PipelineServiceClientResponse response = clientWithOMJob.runPipeline(pipeline, testService);

    assertEquals(200, response.getCode());
    ArgumentCaptor<Object> omJobCaptor = ArgumentCaptor.forClass(Object.class);
    verify(customObjectsApi)
        .createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("omjobs"),
            omJobCaptor.capture());

    @SuppressWarnings("unchecked")
    Map<String, Object> omJob = (Map<String, Object>) omJobCaptor.getValue();
    @SuppressWarnings("unchecked")
    Map<String, Object> spec = (Map<String, Object>) omJob.get("spec");
    @SuppressWarnings("unchecked")
    Map<String, Object> mainPodSpec = (Map<String, Object>) spec.get("mainPodSpec");
    @SuppressWarnings("unchecked")
    Map<String, Object> exitHandlerSpec = (Map<String, Object>) spec.get("exitHandlerSpec");
    assertEquals(List.of("python", "main.py"), mainPodSpec.get("command"));
    assertEquals(List.of("python", "exit_handler.py"), exitHandlerSpec.get("command"));
    assertOMJobReadsItsConfigFromASecretItOwns(omJob, List.of(mainPodSpec, exitHandlerSpec));
  }

  /**
   * Both pods of an OMJob read the config from a Secret named after the OMJob and owned by it, so
   * neither the OMJob nor the pods the operator builds from it carry the config.
   */
  @SuppressWarnings("unchecked")
  private void assertOMJobReadsItsConfigFromASecretItOwns(
      Map<String, Object> omJob, List<Map<String, Object>> podSpecsWithConfig) throws Exception {
    String omJobName = (String) ((Map<String, Object>) omJob.get("metadata")).get("name");
    for (Map<String, Object> podSpec : podSpecsWithConfig) {
      List<Map<String, Object>> env = (List<Map<String, Object>>) podSpec.get("env");
      Map<String, Object> config =
          env.stream().filter(var -> "config".equals(var.get("name"))).findFirst().orElseThrow();
      assertNull(config.get("value"), "config must come from the Secret, not a literal value");
      Map<String, Object> secretKeyRef =
          (Map<String, Object>) ((Map<String, Object>) config.get("valueFrom")).get("secretKeyRef");
      assertEquals(omJobName, secretKeyRef.get("name"));
      assertEquals("config", secretKeyRef.get("key"));
    }
    assertFalse(JsonUtils.pojoToJson(omJob).contains(CONFIG_MARKER), "the OMJob must not carry it");

    V1Secret secret = capturedSecret();
    assertEquals(omJobName, secret.getMetadata().getName());
    assertSecretPatchedToBeOwnedByTheOMJob(omJobName);
    assertTrue(secretConfig(secret).contains(CONFIG_MARKER), "the OMJob's pods need the config");
  }

  @Test
  void testRunApplicationFlowWithOMJobOperatorCreatesApplicationPods() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    App application =
        createTestApplication("Query Runner")
            .withOpenMetadataServerConnection(createTestServerConnection());
    stubRunOMJobCreation();

    PipelineServiceClientResponse response = clientWithOMJob.runApplicationFlow(application);

    assertEquals(200, response.getCode());
    ArgumentCaptor<Object> omJobCaptor = ArgumentCaptor.forClass(Object.class);
    verify(customObjectsApi)
        .createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("omjobs"),
            omJobCaptor.capture());

    @SuppressWarnings("unchecked")
    Map<String, Object> omJob = (Map<String, Object>) omJobCaptor.getValue();
    @SuppressWarnings("unchecked")
    Map<String, Object> spec = (Map<String, Object>) omJob.get("spec");
    @SuppressWarnings("unchecked")
    Map<String, Object> mainPodSpec = (Map<String, Object>) spec.get("mainPodSpec");
    @SuppressWarnings("unchecked")
    Map<String, Object> exitHandlerSpec = (Map<String, Object>) spec.get("exitHandlerSpec");
    assertEquals(
        List.of("python", "-m", "metadata.applications.runner"), mainPodSpec.get("command"));
    assertEquals(List.of("sh", "-c", "exit 0"), exitHandlerSpec.get("command"));
    assertOMJobReadsItsConfigFromASecretItOwns(omJob, List.of(mainPodSpec));
  }

  @Test
  void testToggleIngestionWithOMJobOperatorUpdatesSuspendFlagWithoutMutatingSource()
      throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", "0 * * * *");
    pipeline.setEnabled(true);

    Map<String, Object> originalSpec = Map.of("suspend", false);
    Map<String, Object> originalCronOMJob =
        Map.of("metadata", Map.of("name", "omjob"), "spec", originalSpec);

    when(customObjectsApi.getNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline")))
        .thenReturn(getCustomObjectRequest);
    when(getCustomObjectRequest.execute()).thenReturn(originalCronOMJob);
    when(customObjectsApi.replaceNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline"),
            any()))
        .thenReturn(replaceCustomObjectRequest);
    when(replaceCustomObjectRequest.execute()).thenReturn(Map.of("status", "updated"));

    PipelineServiceClientResponse response = clientWithOMJob.toggleIngestion(pipeline);

    assertEquals(200, response.getCode());
    assertNotEquals(Boolean.TRUE, pipeline.getEnabled());
    assertEquals(false, originalSpec.get("suspend"));

    ArgumentCaptor<Object> cronOMJobCaptor = ArgumentCaptor.forClass(Object.class);
    verify(customObjectsApi)
        .replaceNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline"),
            cronOMJobCaptor.capture());

    @SuppressWarnings("unchecked")
    Map<String, Object> replacedCronOMJob = (Map<String, Object>) cronOMJobCaptor.getValue();
    @SuppressWarnings("unchecked")
    Map<String, Object> replacedSpec = (Map<String, Object>) replacedCronOMJob.get("spec");
    assertEquals(true, replacedSpec.get("suspend"));
  }

  @Test
  void testKillIngestionWithOMJobOperatorDeletesValidCustomObjectsOnly() throws Exception {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    IngestionPipeline pipeline = createTestPipeline("test-pipeline", null);

    when(customObjectsApi.listNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.labelSelector(eq("app.kubernetes.io/pipeline=test-pipeline")))
        .thenReturn(listCustomObjectsRequest);
    when(listCustomObjectsRequest.execute())
        .thenReturn(
            Map.of(
                "items",
                List.of(
                    Map.of(),
                    Map.of("metadata", Map.of()),
                    Map.of("metadata", Map.of("name", "om-job-test-pipeline-1")))));
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("omjobs"),
            eq("om-job-test-pipeline-1")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenReturn(Map.of("status", "deleted"));

    PipelineServiceClientResponse response = clientWithOMJob.killIngestion(pipeline);

    assertEquals(200, response.getCode());
    assertTrue(response.getReason().contains("1 running job"));
    verify(customObjectsApi)
        .deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("omjobs"),
            eq("om-job-test-pipeline-1"));
  }

  @Test
  void testGetIngestionBotTokenReturnsJwtFromBotUserAuthentication() throws Exception {
    BotRepository botRepository = org.mockito.Mockito.mock(BotRepository.class);
    UserRepository userRepository = org.mockito.Mockito.mock(UserRepository.class);
    Bot bot = new Bot();
    bot.setBotUser(new EntityReference().withFullyQualifiedName("ingestion-bot"));

    org.openmetadata.schema.entity.teams.User botUser =
        new org.openmetadata.schema.entity.teams.User();
    AuthenticationMechanism authenticationMechanism = new AuthenticationMechanism();
    authenticationMechanism.setAuthType(AuthenticationMechanism.AuthType.JWT);
    authenticationMechanism.setConfig(new JWTAuthMechanism().withJWTToken("ingestion-token"));
    botUser.setAuthenticationMechanism(authenticationMechanism);

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(botRepository);
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
      when(botRepository.getByName(
              eq(null), eq(Entity.INGESTION_BOT_NAME), any(EntityUtil.Fields.class)))
          .thenReturn(bot);
      when(userRepository.getByName(eq(null), eq("ingestion-bot"), any(EntityUtil.Fields.class)))
          .thenReturn(botUser);

      String token = invokePrivate(client, "getIngestionBotToken", new Class<?>[0]);

      assertEquals("ingestion-token", token);
    }
  }

  @Test
  void testGetIngestionBotTokenReturnsNullWhenBotUserUsesNonJwtAuth() throws Exception {
    BotRepository botRepository = org.mockito.Mockito.mock(BotRepository.class);
    UserRepository userRepository = org.mockito.Mockito.mock(UserRepository.class);
    Bot bot = new Bot();
    bot.setBotUser(new EntityReference().withFullyQualifiedName("ingestion-bot"));

    org.openmetadata.schema.entity.teams.User botUser =
        new org.openmetadata.schema.entity.teams.User();
    AuthenticationMechanism authenticationMechanism = new AuthenticationMechanism();
    authenticationMechanism.setAuthType(AuthenticationMechanism.AuthType.BASIC);
    botUser.setAuthenticationMechanism(authenticationMechanism);

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(botRepository);
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
      when(botRepository.getByName(
              eq(null), eq(Entity.INGESTION_BOT_NAME), any(EntityUtil.Fields.class)))
          .thenReturn(bot);
      when(userRepository.getByName(eq(null), eq("ingestion-bot"), any(EntityUtil.Fields.class)))
          .thenReturn(botUser);

      String token = invokePrivate(client, "getIngestionBotToken", new Class<?>[0]);

      assertNull(token);
    }
  }

  @Test
  void testGetIngestionBotTokenReturnsNullWhenBotEntityIsMissing() throws Exception {
    BotRepository botRepository = org.mockito.Mockito.mock(BotRepository.class);
    UserRepository userRepository = org.mockito.Mockito.mock(UserRepository.class);

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(botRepository);
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
      when(botRepository.getByName(
              eq(null), eq(Entity.INGESTION_BOT_NAME), any(EntityUtil.Fields.class)))
          .thenReturn(null);

      String token = invokePrivate(client, "getIngestionBotToken", new Class<?>[0]);

      assertNull(token);
    }
  }

  @Test
  void testCreateDefaultServerConnectionUsesBotJwtToken() throws Exception {
    BotRepository botRepository = org.mockito.Mockito.mock(BotRepository.class);
    UserRepository userRepository = org.mockito.Mockito.mock(UserRepository.class);
    Bot bot = new Bot();
    bot.setBotUser(new EntityReference().withFullyQualifiedName("ingestion-bot"));

    org.openmetadata.schema.entity.teams.User botUser =
        new org.openmetadata.schema.entity.teams.User();
    AuthenticationMechanism authenticationMechanism = new AuthenticationMechanism();
    authenticationMechanism.setAuthType(AuthenticationMechanism.AuthType.JWT);
    authenticationMechanism.setConfig(new JWTAuthMechanism().withJWTToken("ingestion-token"));
    botUser.setAuthenticationMechanism(authenticationMechanism);

    try (MockedStatic<Entity> entity = org.mockito.Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(botRepository);
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
      when(botRepository.getByName(
              eq(null), eq(Entity.INGESTION_BOT_NAME), any(EntityUtil.Fields.class)))
          .thenReturn(bot);
      when(userRepository.getByName(eq(null), eq("ingestion-bot"), any(EntityUtil.Fields.class)))
          .thenReturn(botUser);

      OpenMetadataConnection connection =
          invokePrivate(client, "createDefaultServerConnection", new Class<?>[0]);

      assertEquals("http://localhost:8585/api", connection.getHostPort());
      assertEquals(AuthProvider.OPENMETADATA, connection.getAuthProvider());
      assertEquals(VerifySSL.NO_SSL, connection.getVerifySSL());
      assertNull(connection.getSslConfig());
      assertEquals("ingestion-token", connection.getSecurityConfig().getJwtToken());
    }
  }

  @Test
  void testValidateNamespaceExistsAllowsAccessibleNamespace() {
    when(coreApi.readNamespace(eq(NAMESPACE))).thenReturn(readNamespaceRequest);

    assertDoesNotThrow(() -> invokePrivate(client, "validateNamespaceExists", new Class<?>[0]));
  }

  @Test
  void testValidateNamespaceExistsFailsFastForMissingNamespace() throws Exception {
    when(coreApi.readNamespace(eq(NAMESPACE))).thenReturn(readNamespaceRequest);
    when(readNamespaceRequest.execute()).thenThrow(new ApiException(404, "Not found"));

    Exception exception =
        assertThrows(
            Exception.class,
            () -> invokePrivate(client, "validateNamespaceExists", new Class<?>[0]));

    assertTrue(exception.getMessage().contains(NAMESPACE));
  }

  @Test
  void testValidateNamespaceExistsIgnoresUnreadableNamespaceChecks() throws Exception {
    when(coreApi.readNamespace(eq(NAMESPACE))).thenReturn(readNamespaceRequest);
    when(readNamespaceRequest.execute()).thenThrow(new ApiException(403, "Forbidden"));

    assertDoesNotThrow(() -> invokePrivate(client, "validateNamespaceExists", new Class<?>[0]));
  }

  @Test
  void testBuildDetailedErrorMessageExtractsK8sMessageAndHint() throws Exception {
    ApiException exception =
        new ApiException(
            403,
            "Forbidden",
            Map.of(),
            "{\"kind\":\"Status\",\"message\":\"rbac denied for deployment\"}");

    String detailedMessage =
        invokePrivate(
            client,
            "buildDetailedErrorMessage",
            new Class<?>[] {String.class, String.class, ApiException.class},
            "deploy",
            "test-pipeline",
            exception);

    assertTrue(detailedMessage.contains("rbac denied for deployment"));
    assertTrue(detailedMessage.contains("lacks permissions"));
    assertTrue(detailedMessage.contains(NAMESPACE));
  }

  @Test
  void testBuildDetailedErrorMessageFallsBackToExceptionMessageWhenBodyMissing() throws Exception {
    ApiException exception = new ApiException(500, "Internal Server Error");

    String detailedMessage =
        invokePrivate(
            client,
            "buildDetailedErrorMessage",
            new Class<?>[] {String.class, String.class, ApiException.class},
            "deploy",
            "test-pipeline",
            exception);

    assertTrue(detailedMessage.contains("Internal Server Error"));
    assertFalse(detailedMessage.contains("lacks permissions"));
  }

  @Test
  void testDeleteResourceHelpersIgnoreNotFoundErrors() throws Exception {
    when(batchApi.deleteNamespacedCronJob(eq("missing-cron"), eq(NAMESPACE)))
        .thenReturn(deleteCronJobRequest);
    when(deleteCronJobRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("missing-cron-omjob")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(coreApi.deleteNamespacedSecret(eq("missing-secret"), eq(NAMESPACE)))
        .thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(coreApi.deleteNamespacedConfigMap(eq("missing-config"), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenThrow(new ApiException(404, "Not found"));

    assertDoesNotThrow(
        () ->
            invokePrivate(
                client, "deleteCronJobIfExists", new Class<?>[] {String.class}, "missing-cron"));
    assertDoesNotThrow(
        () ->
            invokePrivate(
                client,
                "deleteCronOMJobIfExists",
                new Class<?>[] {String.class},
                "missing-cron-omjob"));
    assertDoesNotThrow(
        () ->
            invokePrivate(
                client, "deleteSecretIfExists", new Class<?>[] {String.class}, "missing-secret"));
    assertDoesNotThrow(
        () ->
            invokePrivate(
                client,
                "deleteConfigMapIfExists",
                new Class<?>[] {String.class},
                "missing-config"));
  }

  @Test
  void testDeleteResourceHelpersRethrowUnexpectedErrors() throws Exception {
    when(batchApi.deleteNamespacedCronJob(eq("failing-cron"), eq(NAMESPACE)))
        .thenReturn(deleteCronJobRequest);
    when(deleteCronJobRequest.execute()).thenThrow(new ApiException(500, "cron failure"));
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("failing-cron-omjob")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenThrow(new ApiException(500, "omjob failure"));
    when(coreApi.deleteNamespacedSecret(eq("failing-secret"), eq(NAMESPACE)))
        .thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute()).thenThrow(new ApiException(500, "secret failure"));
    when(coreApi.deleteNamespacedConfigMap(eq("failing-config"), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenThrow(new ApiException(500, "config failure"));

    assertThrows(
        ApiException.class,
        () ->
            invokePrivate(
                client, "deleteCronJobIfExists", new Class<?>[] {String.class}, "failing-cron"));
    assertThrows(
        ApiException.class,
        () ->
            invokePrivate(
                client,
                "deleteCronOMJobIfExists",
                new Class<?>[] {String.class},
                "failing-cron-omjob"));
    assertThrows(
        ApiException.class,
        () ->
            invokePrivate(
                client, "deleteSecretIfExists", new Class<?>[] {String.class}, "failing-secret"));
    assertThrows(
        ApiException.class,
        () ->
            invokePrivate(
                client,
                "deleteConfigMapIfExists",
                new Class<?>[] {String.class},
                "failing-config"));
  }

  private void resetAllMocks() {
    reset(
        batchApi,
        coreApi,
        customObjectsApi,
        readConfigMapRequest,
        deleteConfigMapRequest,
        readSecretRequest,
        createSecretRequest,
        readCronJobRequest,
        createCronJobRequest,
        getCustomObjectRequest,
        createCustomObjectRequest,
        replaceCustomObjectRequest,
        listCustomObjectsRequest,
        deleteCustomObjectRequest);
  }

  private void setupDeploymentMocks() throws ApiException {
    stubPipelineSecretAndCronJobCreation();
    stubNoEarlierReleaseConfigMap();
  }

  private void stubPipelineSecretAndCronJobCreation() throws ApiException {
    stubPipelineSecretCreation();
    when(batchApi.readNamespacedCronJob(any(), eq(NAMESPACE))).thenReturn(readCronJobRequest);
    when(readCronJobRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(batchApi.createNamespacedCronJob(eq(NAMESPACE), any())).thenReturn(createCronJobRequest);
    when(createCronJobRequest.execute()).thenReturn(new V1CronJob());
  }

  private void stubPipelineSecretCreation() throws ApiException {
    when(coreApi.readNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(readSecretRequest);
    when(readSecretRequest.execute()).thenThrow(new ApiException(404, "Not found"));
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenReturn(new V1Secret());
  }

  /** The pipeline was never deployed by an earlier release, so it has no ConfigMap to remove. */
  private void stubNoEarlierReleaseConfigMap() throws ApiException {
    when(coreApi.readNamespacedConfigMap(any(), eq(NAMESPACE))).thenReturn(readConfigMapRequest);
    when(readConfigMapRequest.execute()).thenThrow(new ApiException(404, "Not found"));
  }

  /** An earlier release deployed the pipeline and left its config in a ConfigMap. */
  private void stubEarlierReleaseConfigMap() throws ApiException {
    when(coreApi.readNamespacedConfigMap(eq("om-config-test-pipeline"), eq(NAMESPACE)))
        .thenReturn(readConfigMapRequest);
    when(readConfigMapRequest.execute()).thenReturn(new V1ConfigMap());
  }

  private void stubConfigMapDeletionNotFound() throws ApiException {
    when(coreApi.deleteNamespacedConfigMap(any(), eq(NAMESPACE)))
        .thenReturn(deleteConfigMapRequest);
    when(deleteConfigMapRequest.execute()).thenThrow(new ApiException(404, "Not found"));
  }

  /** The API server answers a raw list request with an error. */
  private void stubRawListFailure() throws IOException {
    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(apiClient.getBasePath()).thenReturn(K8S_BASE_PATH);
    when(apiClient.getHttpClient()).thenReturn(httpClient);
    Call listCall = mock(Call.class);
    when(listCall.execute())
        .thenReturn(
            new Response.Builder()
                .request(new Request.Builder().url(K8S_BASE_PATH + "/apis").build())
                .protocol(Protocol.HTTP_1_1)
                .code(500)
                .message("Internal Server Error")
                .body(ResponseBody.create("{}", MediaType.get("application/json")))
                .build());
    when(httpClient.newCall(any(Request.class))).thenReturn(listCall);
  }

  /** Deploying an on-demand pipeline with the operator, over an earlier release's ConfigMap. */
  private void stubOnDemandOMJobDeploy() throws ApiException {
    stubPipelineSecretCreation();
    stubEarlierReleaseConfigMap();
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"),
            eq("v1"),
            eq(NAMESPACE),
            eq("cronomjobs"),
            eq("om-cronomjob-test-pipeline")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenThrow(new ApiException(404, "Not found"));
  }

  private void stubRunSecrets(List<V1Secret> secrets) throws ApiException {
    when(coreApi.listNamespacedSecret(eq(NAMESPACE))).thenReturn(listSecretRequest);
    when(listSecretRequest.labelSelector(eq("app.kubernetes.io/pipeline=test-pipeline")))
        .thenReturn(listSecretRequest);
    when(listSecretRequest.execute()).thenReturn(new V1SecretList().items(secrets));
  }

  private void stubRunJobCreation() throws ApiException {
    when(batchApi.createNamespacedJob(eq(NAMESPACE), any())).thenReturn(createJobRequest);
    when(createJobRequest.execute()).thenReturn(createdJob());
    stubSecretCreation();
    stubJobResume();
  }

  /** The Job resume goes out as the generated client builds it and PatchUtils sends it. */
  private void stubJobResume() throws ApiException {
    Call generated = generatedPatchCall();
    when(batchApi.getApiClient()).thenReturn(apiClient);
    when(batchApi.patchNamespacedJob(any(), eq(NAMESPACE), any())).thenReturn(patchJobRequest);
    when(patchJobRequest.buildCall(null)).thenReturn(generated);
    stubPatchSent();
  }

  private void stubSecretOwnerPatch() throws ApiException {
    Call generated = generatedPatchCall();
    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(coreApi.patchNamespacedSecret(any(), eq(NAMESPACE), any())).thenReturn(patchSecretRequest);
    when(patchSecretRequest.buildCall(null)).thenReturn(generated);
    stubPatchSent();
  }

  /** The call the generated client builds for a patch: a PATCH typed application/json. */
  private static Call generatedPatchCall() {
    Request request =
        new Request.Builder()
            .url(K8S_BASE_PATH + "/patched")
            .patch(RequestBody.create("[]", MediaType.get("application/json")))
            .build();
    Call call = mock(Call.class);
    when(call.request()).thenReturn(request);
    return call;
  }

  private void stubPatchSent() throws ApiException {
    when(apiClient.<Object>execute(eq(stubPatchTransport()), eq(Object.class)))
        .thenReturn(new ApiResponse<>(200, Map.of(), Map.of()));
  }

  /** The call PatchUtils sends in place of the generated one. */
  private Call stubPatchTransport() {
    Call sent = mock(Call.class);
    when(apiClient.getHttpClient()).thenReturn(httpClient);
    when(httpClient.newCall(any(Request.class))).thenReturn(sent);
    return sent;
  }

  private String sentPatch(ArgumentCaptor<V1Patch> patchCaptor) {
    ArgumentCaptor<Request> requestCaptor = ArgumentCaptor.forClass(Request.class);
    verify(httpClient).newCall(requestCaptor.capture());
    assertTrue(
        requestCaptor
            .getValue()
            .body()
            .contentType()
            .toString()
            .startsWith("application/json-patch+json"),
        "the API server rejects a PATCH typed application/json");
    return patchCaptor.getValue().getValue();
  }

  /** The JSON Patch that makes the OMJob the owner of the Secret named after it. */
  private void assertSecretPatchedToBeOwnedByTheOMJob(String omJobName) throws IOException {
    ArgumentCaptor<V1Patch> patchCaptor = ArgumentCaptor.forClass(V1Patch.class);
    verify(coreApi).patchNamespacedSecret(eq(omJobName), eq(NAMESPACE), patchCaptor.capture());
    JsonNode operation = new ObjectMapper().readTree(sentPatch(patchCaptor)).get(0);
    assertEquals("add", operation.get("op").asText());
    assertEquals("/metadata/ownerReferences", operation.get("path").asText());
    JsonNode owners = operation.get("value");
    assertEquals(1, owners.size());
    assertEquals("pipelines.openmetadata.org/v1", owners.get(0).get("apiVersion").asText());
    assertEquals("OMJob", owners.get(0).get("kind").asText());
    assertEquals(omJobName, owners.get(0).get("name").asText());
    assertEquals(OMJOB_UID, owners.get(0).get("uid").asText());
  }

  private void stubRunOMJobCreation() throws ApiException {
    when(customObjectsApi.createNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(createCustomObjectRequest);
    when(createCustomObjectRequest.execute())
        .thenReturn(Map.of("metadata", Map.of("uid", OMJOB_UID)));
    stubSecretCreation();
    stubSecretOwnerPatch();
  }

  private void stubSecretDeletion() throws ApiException {
    when(coreApi.deleteNamespacedSecret(any(), eq(NAMESPACE))).thenReturn(deleteSecretRequest);
    when(deleteSecretRequest.execute()).thenReturn(new V1Status());
  }

  private void stubOMJobDeletion() throws ApiException {
    when(customObjectsApi.deleteNamespacedCustomObject(
            eq("pipelines.openmetadata.org"), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.propagationPolicy(eq("Background")))
        .thenReturn(deleteCustomObjectRequest);
    when(deleteCustomObjectRequest.execute()).thenReturn(Map.of("status", "deleted"));
  }

  private void stubSecretCreation() throws ApiException {
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(createSecretRequest);
    when(createSecretRequest.execute()).thenReturn(new V1Secret());
  }

  /** The Job as the API server returns it: what matters here is the uid it assigned. */
  private static V1Job createdJob() {
    return new V1Job().metadata(new V1ObjectMeta().uid(JOB_UID));
  }

  private V1Secret capturedSecret() throws ApiException {
    ArgumentCaptor<V1Secret> secretCaptor = ArgumentCaptor.forClass(V1Secret.class);
    verify(coreApi).createNamespacedSecret(eq(NAMESPACE), secretCaptor.capture());
    return secretCaptor.getValue();
  }

  private static String secretConfig(V1Secret secret) {
    return new String(secret.getData().get("config"), StandardCharsets.UTF_8);
  }

  private static void assertConfigReadFromSecret(List<V1EnvVar> env, String secretName) {
    V1EnvVar config =
        env.stream().filter(var -> "config".equals(var.getName())).findFirst().orElseThrow();
    assertNull(config.getValue(), "config must come from the Secret, not a literal value");
    assertNull(config.getValueFrom().getConfigMapKeyRef());
    assertEquals(secretName, config.getValueFrom().getSecretKeyRef().getName());
    assertEquals("config", config.getValueFrom().getSecretKeyRef().getKey());
    env.forEach(
        var ->
            assertFalse(
                var.getValue() != null && var.getValue().contains(CONFIG_MARKER),
                var.getName() + " must not carry the config"));
  }

  private static void assertOwnedBy(
      V1Secret secret, String apiVersion, String kind, String name, String uid) {
    V1OwnerReference owner = secret.getMetadata().getOwnerReferences().getFirst();
    assertEquals(1, secret.getMetadata().getOwnerReferences().size());
    assertEquals(apiVersion, owner.getApiVersion());
    assertEquals(kind, owner.getKind());
    assertEquals(name, owner.getName());
    assertEquals(uid, owner.getUid());
  }

  private IngestionPipeline createTestPipeline(String name, String schedule) {
    AirflowConfig airflowConfig = new AirflowConfig();
    if (schedule != null) {
      airflowConfig.setScheduleInterval(schedule);
    }
    airflowConfig.setPipelineTimezone("UTC");

    EntityReference serviceRef = new EntityReference();
    serviceRef.setId(UUID.randomUUID());
    serviceRef.setName("test-service");
    serviceRef.setType("databaseService");

    IngestionPipeline pipeline = new IngestionPipeline();
    pipeline.setId(UUID.randomUUID());
    pipeline.setName(name);
    pipeline.setFullyQualifiedName("test-service." + name);
    pipeline.setPipelineType(PipelineType.METADATA);
    pipeline.setAirflowConfig(airflowConfig);
    pipeline.setService(serviceRef);
    pipeline.setDeployed(false);
    pipeline.setEnabled(true);

    pipeline.setOpenMetadataServerConnection(createTestServerConnection());

    return pipeline;
  }

  /** A server connection as the server hands it to a run. */
  private static OpenMetadataConnection createTestServerConnection() {
    OpenMetadataConnection serverConnection = new OpenMetadataConnection();
    serverConnection.setHostPort("http://localhost:8585");
    serverConnection.setAuthProvider(AuthProvider.OPENMETADATA);

    OpenMetadataJWTClientConfig jwtConfig = new OpenMetadataJWTClientConfig();
    jwtConfig.setJwtToken(CONFIG_MARKER);
    serverConnection.setSecurityConfig(jwtConfig);
    return serverConnection;
  }

  private K8sPipelineClient createClientWithExtraEnvVars() {
    Parameters params = new Parameters();
    params.setAdditionalProperty("namespace", NAMESPACE);
    params.setAdditionalProperty("inCluster", "false");
    params.setAdditionalProperty("skipInit", "true");
    params.setAdditionalProperty("ingestionImage", "openmetadata/ingestion:test");
    params.setAdditionalProperty("serviceAccountName", "test-sa");
    params.setAdditionalProperty("extraEnvVars", List.of("FOO:bar", "BAZ:qux"));

    PipelineServiceClientConfiguration config = new PipelineServiceClientConfiguration();
    config.setEnabled(true);
    config.setMetadataApiEndpoint("http://localhost:8585/api");
    config.setParameters(params);

    K8sPipelineClient clientWithExtraEnvs = new K8sPipelineClient(config);
    clientWithExtraEnvs.setBatchApi(batchApi);
    clientWithExtraEnvs.setCoreApi(coreApi);
    return clientWithExtraEnvs;
  }

  private K8sPipelineClient createClientWithUseOMJobOperator(boolean enabled) {
    return createClientWithParams(Map.of("useOMJobOperator", Boolean.toString(enabled)));
  }

  private K8sPipelineClient createClientWithParams(Map<String, String> extraParams) {
    Parameters params = new Parameters();
    params.setAdditionalProperty("namespace", NAMESPACE);
    params.setAdditionalProperty("inCluster", "false");
    params.setAdditionalProperty("skipInit", "true");
    params.setAdditionalProperty("ingestionImage", "openmetadata/ingestion:test");
    params.setAdditionalProperty("serviceAccountName", "test-sa");
    extraParams.forEach(params::setAdditionalProperty);

    PipelineServiceClientConfiguration config = new PipelineServiceClientConfiguration();
    config.setEnabled(true);
    config.setMetadataApiEndpoint("http://localhost:8585/api");
    config.setParameters(params);

    K8sPipelineClient clientWithOMJob = new K8sPipelineClient(config);
    clientWithOMJob.setBatchApi(batchApi);
    clientWithOMJob.setCoreApi(coreApi);
    setField(clientWithOMJob, "customObjectsApi", customObjectsApi);
    return clientWithOMJob;
  }

  @Test
  void testSanitizeName_RemovesTrailingHyphensAfterTruncation() {
    // Test case 1: Name that becomes 53 chars and ends with hyphen after truncation
    String longNameWithHyphen = "update-logger-level-for-test-pipeline-with-very-long-name-suffix-";
    String sanitized = client.sanitizeName(longNameWithHyphen);

    // Should be truncated to 53 chars and NOT end with hyphen
    assertTrue(sanitized.length() <= 53, "Sanitized name should be <= 53 chars");
    assertFalse(sanitized.endsWith("-"), "Sanitized name should not end with hyphen");
    assertTrue(
        sanitized.matches("^[a-z0-9][a-z0-9-]*[a-z0-9]$"),
        "Sanitized name should match K8s DNS-1123 format");
  }

  @Test
  void testSanitizeName_HandlesShortNames() {
    String shortName = "test-pipeline";
    String sanitized = client.sanitizeName(shortName);

    assertEquals("test-pipeline", sanitized, "Short names should not be modified");
  }

  @Test
  void testSanitizeName_HandlesSpecialCharacters() {
    String nameWithSpecialChars = "test_pipeline.config@2024";
    String sanitized = client.sanitizeName(nameWithSpecialChars);

    assertEquals("test-pipeline-config-2024", sanitized, "Special chars should be replaced");
    assertFalse(sanitized.endsWith("-"), "Should not end with hyphen");
  }

  @Test
  void testSanitizeName_HandlesUppercase() {
    String uppercaseName = "TEST-PIPELINE-NAME";
    String sanitized = client.sanitizeName(uppercaseName);

    assertEquals("test-pipeline-name", sanitized, "Should be converted to lowercase");
  }

  @Test
  void testSanitizeName_EnsuresMaxLength() {
    // Create a name longer than 53 chars that ends with alphanumeric
    String veryLongName = "a".repeat(60);
    String sanitized = client.sanitizeName(veryLongName);

    assertTrue(sanitized.length() <= 53, "Should truncate to max 53 chars");
    assertEquals(53, sanitized.length(), "Should use full 53 chars when possible");
  }

  @Test
  void testSanitizeName_WithPrefixFitsK8sLimit() {
    K8sPipelineClient clientWithOMJob = createClientWithUseOMJobOperator(true);
    String longName = "a".repeat(80);
    IngestionPipeline pipeline = createTestPipeline(longName, "0 * * * *");

    CronOMJob cronOMJob = clientWithOMJob.buildCronOMJob(pipeline);

    assertTrue(
        cronOMJob.getMetadata().getName().length() <= 63,
        "CronOMJob name should fit Kubernetes limits");

    List<V1EnvVar> env = cronOMJob.getSpec().getOmJobSpec().getMainPodSpec().getEnv();
    Map<String, V1EnvVar> envMap =
        env.stream().collect(Collectors.toMap(V1EnvVar::getName, v -> v));
    V1EnvVar configEnv = envMap.get("config");

    assertNotNull(configEnv);
    assertNotNull(configEnv.getValueFrom());
    assertNotNull(configEnv.getValueFrom().getSecretKeyRef());
    assertTrue(
        configEnv.getValueFrom().getSecretKeyRef().getName().length() <= 63,
        "Secret name should fit Kubernetes limits");
  }

  /** Literal env values by name; a value read from a Secret maps to null. */
  private static Map<String, String> toEnvMap(List<V1EnvVar> envVars) {
    Map<String, String> envMap = new HashMap<>();
    envVars.forEach(envVar -> envMap.put(envVar.getName(), envVar.getValue()));
    return envMap;
  }

  private record PodFixture(
      String name, OffsetDateTime createdAt, Map<String, String> labels, List<String> containers) {}

  private static String podListJson(PodFixture... pods) {
    ObjectMapper mapper = new ObjectMapper();
    ArrayNode items = mapper.createArrayNode();
    for (PodFixture pod : pods) {
      ObjectNode item = mapper.createObjectNode();
      ObjectNode metadata = item.putObject("metadata");
      metadata.put("name", pod.name());
      if (pod.createdAt() != null) {
        metadata.put("creationTimestamp", pod.createdAt().toString());
      }
      ObjectNode labels = metadata.putObject("labels");
      pod.labels().forEach(labels::put);
      if (pod.containers() != null) {
        ArrayNode containers = item.putObject("spec").putArray("containers");
        pod.containers().forEach(name -> containers.addObject().put("name", name));
      }
      items.add(item);
    }
    ObjectNode root = mapper.createObjectNode();
    root.set("items", items);
    return root.toString();
  }

  private static Response refusedResponse(int code) {
    return new Response.Builder()
        .request(new Request.Builder().url(K8S_BASE_PATH + "/apis/batch/v1/jobs").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Refused")
        .body(ResponseBody.create("{}", MediaType.get("application/json")))
        .build();
  }

  private static Response jsonResponse(String json) {
    return new Response.Builder()
        .request(new Request.Builder().url(K8S_BASE_PATH + "/api/v1/namespaces/pods").build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(ResponseBody.create(json, MediaType.get("application/json")))
        .build();
  }

  private void stubPodMetadataFetch(String podListJson, String podDetailJson) throws IOException {
    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(apiClient.getBasePath()).thenReturn(K8S_BASE_PATH);
    when(apiClient.getHttpClient()).thenReturn(httpClient);
    Call listCall = mock(Call.class);
    Call detailCall = mock(Call.class);
    when(listCall.execute()).thenReturn(jsonResponse(podListJson));
    when(detailCall.execute()).thenReturn(jsonResponse(podDetailJson));
    when(httpClient.newCall(any(Request.class))).thenReturn(listCall, detailCall);
  }

  private void stubPodListFetchOnly(String podListJson) throws IOException {
    when(coreApi.getApiClient()).thenReturn(apiClient);
    when(apiClient.getBasePath()).thenReturn(K8S_BASE_PATH);
    when(apiClient.getHttpClient()).thenReturn(httpClient);
    Call listCall = mock(Call.class);
    when(listCall.execute()).thenReturn(jsonResponse(podListJson));
    when(httpClient.newCall(any(Request.class))).thenReturn(listCall);
  }

  private static void assertSecurityContextIsSet(V1Job job) {
    V1PodSpec podSpec = job.getSpec().getTemplate().getSpec();

    V1PodSecurityContext podSecurityContext = podSpec.getSecurityContext();
    assertNotNull(podSecurityContext);
    assertNull(podSecurityContext.getSeccompProfile());
    assertTrue(podSecurityContext.getRunAsNonRoot());
    assertEquals(1000L, podSecurityContext.getRunAsUser());
    assertEquals(1000L, podSecurityContext.getRunAsGroup());
    assertEquals(1000L, podSecurityContext.getFsGroup());

    V1SecurityContext containerSecurityContext =
        podSpec.getContainers().get(0).getSecurityContext();
    assertNotNull(containerSecurityContext);
    assertNull(containerSecurityContext.getSeccompProfile());
    assertTrue(containerSecurityContext.getRunAsNonRoot());
    assertEquals(1000L, containerSecurityContext.getRunAsUser());
    assertFalse(containerSecurityContext.getAllowPrivilegeEscalation());
    assertNotNull(containerSecurityContext.getCapabilities());
    assertTrue(containerSecurityContext.getCapabilities().getDrop().contains("ALL"));
  }

  private static Workflow createTestWorkflow(String name) {
    Workflow workflow = new Workflow();
    workflow.setId(UUID.randomUUID());
    workflow.setName(name);
    return workflow;
  }

  private static App createTestApplication(String name) {
    App application = new App();
    application.setId(UUID.randomUUID());
    application.setName(name);
    return application;
  }

  private ServiceEntityInterface createTestService() {
    DatabaseService service = new DatabaseService();
    service.setId(UUID.randomUUID());
    service.setName("test-database-service");
    service.setFullyQualifiedName("test-database-service");
    service.setServiceType(CreateDatabaseService.DatabaseServiceType.Mysql);

    return service;
  }

  private static void setField(Object target, String fieldName, Object value) {
    try {
      Field field = K8sPipelineClient.class.getDeclaredField(fieldName);
      field.setAccessible(true);
      field.set(target, value);
    } catch (ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static <T> T invokePrivate(
      Object target, String methodName, Class<?>[] parameterTypes, Object... args)
      throws Exception {
    Method method = K8sPipelineClient.class.getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    try {
      return (T) method.invoke(target, args);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof Exception exception) {
        throw exception;
      }
      if (e.getCause() instanceof Error error) {
        throw error;
      }
      throw new RuntimeException(e.getCause());
    }
  }
}
