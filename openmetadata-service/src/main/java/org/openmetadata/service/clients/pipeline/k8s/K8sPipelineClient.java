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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.annotations.VisibleForTesting;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.kubernetes.client.custom.Quantity;
import io.kubernetes.client.custom.V1Patch;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.Configuration;
import io.kubernetes.client.openapi.JSON;
import io.kubernetes.client.openapi.apis.BatchV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1Capabilities;
import io.kubernetes.client.openapi.models.V1Container;
import io.kubernetes.client.openapi.models.V1CronJob;
import io.kubernetes.client.openapi.models.V1CronJobSpec;
import io.kubernetes.client.openapi.models.V1EnvVar;
import io.kubernetes.client.openapi.models.V1EnvVarSource;
import io.kubernetes.client.openapi.models.V1Job;
import io.kubernetes.client.openapi.models.V1JobList;
import io.kubernetes.client.openapi.models.V1JobSpec;
import io.kubernetes.client.openapi.models.V1JobTemplateSpec;
import io.kubernetes.client.openapi.models.V1ObjectFieldSelector;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import io.kubernetes.client.openapi.models.V1PodSecurityContext;
import io.kubernetes.client.openapi.models.V1PodSpec;
import io.kubernetes.client.openapi.models.V1PodTemplateSpec;
import io.kubernetes.client.openapi.models.V1ResourceRequirements;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.openapi.models.V1SecretKeySelector;
import io.kubernetes.client.openapi.models.V1SecretList;
import io.kubernetes.client.openapi.models.V1SecurityContext;
import io.kubernetes.client.util.ClientBuilder;
import io.kubernetes.client.util.Config;
import io.kubernetes.client.util.PatchUtils;
import jakarta.ws.rs.core.Response.Status;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppMarketPlaceDefinition;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.security.ssl.ValidateSSLClientConfig;
import org.openmetadata.schema.security.ssl.VerifySSL;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.exception.IngestionRunnerUnavailableException;
import org.openmetadata.sdk.exception.PipelineServiceClientException;
import org.openmetadata.service.clients.pipeline.PipelineServiceClient;
import org.openmetadata.service.clients.pipeline.config.WorkflowConfigBuilder;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.slf4j.MDC;

/**
 * Kubernetes-native Pipeline Service Client.
 *
 * This client deploys and manages ingestion pipelines as Kubernetes Jobs and CronJobs,
 * eliminating the need for Apache Airflow.
 *
 * Key features:
 * - Scheduled pipelines run as CronJobs
 * - On-demand runs create one-off Jobs
 * - The workflow configuration, which carries the OpenMetadata server connection, is stored in
 *   K8s Secrets
 * - Logs retrieved from pod logs or streamed to OM server
 *
 * <p>ADR:2026-12-02-kubernetes-pipeline-pods-read-their-config-from-a-secret
 */
@Slf4j
public class K8sPipelineClient extends PipelineServiceClient {

  private static final String PLATFORM = "Kubernetes";

  // K8s resource naming prefixes
  private static final String CONFIG_MAP_PREFIX = "om-config-";
  private static final String SECRET_PREFIX = "om-secret-";
  private static final String JOB_PREFIX = "om-job-";
  private static final String CRONJOB_PREFIX = "om-cronjob-";
  private static final String CRONOMJOB_PREFIX = "om-cronomjob-";

  // Labels
  private static final String LABEL_APP = "app.kubernetes.io/name";
  private static final String LABEL_COMPONENT = "app.kubernetes.io/component";
  private static final String LABEL_MANAGED_BY = "app.kubernetes.io/managed-by";
  private static final String LABEL_PIPELINE = "app.kubernetes.io/pipeline";
  private static final String LABEL_PIPELINE_TYPE = "app.kubernetes.io/pipeline-type";
  private static final String LABEL_RUN_ID = "app.kubernetes.io/run-id";
  private static final String OMJOB_LABEL_POD_TYPE = "omjob.pipelines.openmetadata.org/pod-type";
  private static final String OMJOB_POD_TYPE_MAIN = "main";
  private static final String CONTAINER_MAIN = "main";
  private static final String CONTAINER_INGESTION = CONTAINER_MAIN;

  private static final String OMJOB_GROUP = "pipelines.openmetadata.org";
  private static final String OMJOB_VERSION = "v1";
  private static final String CRONOMJOB_PLURAL = "cronomjobs";
  private static final String OMJOB_PLURAL = "omjobs";

  // Config keys for K8s client initialization
  private static final String IN_CLUSTER_KEY = "inCluster";
  private static final String KUBECONFIG_PATH_KEY = "kubeconfigPath";
  private static final String KUBECONFIG_CONTENT_KEY = "kubeConfigContent";
  private static final String SKIP_INIT_KEY = "skipInit";
  private static final String USE_OM_JOB_OPERATOR_KEY = "useOMJobOperator";

  // Container names
  private static final String CONTAINER_NAME_INGESTION = CONTAINER_MAIN;
  private static final String CONTAINER_NAME_AUTOMATION = CONTAINER_MAIN;
  private static final String CONTAINER_NAME_APPLICATION = CONTAINER_MAIN;

  // Commands
  private static final String PYTHON_MAIN_PY = "python";
  private static final String MAIN_PY = "main.py";
  private static final String EXIT_HANDLER_PY = "exit_handler.py";
  private static final String RUN_AUTOMATION_PY = "run_automation.py";
  private static final String APPLICATIONS_RUNNER = "-m";
  private static final String APPLICATIONS_RUNNER_MODULE = "metadata.applications.runner";

  // Environment variable names
  private static final String ENV_PIPELINE_TYPE = "pipelineType";
  private static final String ENV_PIPELINE_RUN_ID = "pipelineRunId";
  private static final String ENV_INGESTION_PIPELINE_FQN = "ingestionPipelineFQN";
  private static final String ENV_CONFIG = "config";
  private static final String ENV_JOB_NAME = "jobName";
  private static final String ENV_NAMESPACE = "namespace";
  private static final String ENV_HOSTNAME = "HOSTNAME";

  // Label values and keys
  private static final String LABEL_VALUE_OPENMETADATA = "openmetadata";
  private static final String LABEL_VALUE_INGESTION = "ingestion";
  private static final String LABEL_VALUE_AUTOMATION = "automation";
  private static final String LABEL_VALUE_APPLICATION = "application";
  private static final String LABEL_APP_NAME = "app.kubernetes.io/app-name";
  private static final String SCHEDULED_RUN_ID = "scheduled";
  // Placeholders for dynamic values - will be replaced by CronOMJobReconciler at runtime
  private static final String CRONOMJOB_DYNAMIC_RUN_ID = "{{ omjob.uid }}";
  private static final String CRONOMJOB_DYNAMIC_JOB_NAME = "{{ omjob.name }}";

  // Kubernetes resource values
  private static final String RESTART_POLICY_NEVER = "Never";
  private static final String PROPAGATION_POLICY_BACKGROUND = "Background";
  private static final String CONCURRENCY_POLICY_FORBID = "Forbid";
  private static final String SECRET_KEY_CONFIG = "config";
  private static final String JOB_API_VERSION = "batch/v1";
  private static final String JOB_KIND = "Job";
  private static final String OMJOB_KIND = "OMJob";
  // A one-off run's Job is created suspended and resumed once its config Secret exists.
  private static final String RESUME_JOB_PATCH =
      "[{\"op\":\"replace\",\"path\":\"/spec/suspend\",\"value\":false}]";
  private static final Set<String> JOB_FINISHED_CONDITIONS = Set.of("Complete", "Failed");
  private static final String CONDITION_TRUE = "True";
  private static final Set<String> OMJOB_TERMINAL_PHASES = Set.of("Succeeded", "Failed");
  private static final String LABEL_SELECTOR_PARAM = "labelSelector";
  private static final String PODS_PATH = "/api/v1/namespaces/%s/pods";
  private static final String JOBS_PATH = "/apis/batch/v1/namespaces/%s/jobs";
  private static final String CONFIG_MAP_KEY_REF = "configMapKeyRef";

  // Default values
  private static final String DEFAULT_CRON_SCHEDULE = "0 0 * * *";
  private static final String POD_PREFIX = "Pod: ";
  private static final String NAMESPACE_PREFIX = " in namespace: ";
  private static final String KUBERNETES_CLUSTER_PREFIX = "Kubernetes cluster - namespace: ";
  private static final int KUBERNETES_NAME_MAX_LENGTH = 63;
  private static final int HTTP_CONFLICT = 409;
  // The code of an ApiException raised when the connection failed before any answer arrived.
  private static final int NO_ANSWER = 0;
  private static final String KUBERNETES_CLUSTER = "Kubernetes cluster";
  private static final String NO_LOGS_MESSAGE = "No logs available for pod: ";
  private static final String NO_PODS_MESSAGE = "No pods found for this pipeline";
  private static final String FAILED_LOGS_MESSAGE = "Failed to retrieve logs: ";
  private static final String K8S_NAMESPACE_DESERIALIZATION_MESSAGE =
      "Kubernetes namespace {} is reachable but pod status could not be deserialized "
          + "(client-java models likely lag the cluster's Kubernetes version): {}";
  private static final String K8S_STATUS_DESERIALIZATION_WARNING =
      "Pod/job status details are unavailable because the bundled Kubernetes client could not "
          + "parse fields returned by the Kubernetes cluster";
  private static final String PARTIAL_METADATA_ACCEPT =
      "application/json;as=PartialObjectMetadataList;g=meta.k8s.io;v=v1";
  private static final String JSON_ACCEPT = "application/json";
  private static final String SELECTOR_POD_LOGS = "metadata.name=";
  private static final ObjectMapper POD_SUMMARY_MAPPER = new ObjectMapper();

  // Error messages
  private static final String NAMESPACE_NOT_EXISTS_ERROR =
      "Namespace '%s' does not exist. Create it with: kubectl create namespace %s";
  private static final String NAMESPACE_VALIDATION_WARNING =
      "Could not validate namespace '{}' exists (HTTP {}): {}. Proceeding anyway.";
  private static final String K8S_API_CALL_FAILED = "K8s API call failed: ";
  private static final String FAILED_TO_INITIALIZE_K8S_CLIENT =
      "Failed to initialize Kubernetes client: ";
  private static final String FAILED_OPERATION_FORMAT =
      "Failed to %s '%s' in namespace '%s': HTTP %d - %s.%s";
  private static final String FAILED_TO_CONNECT_K8S_FORMAT =
      "Failed to connect to Kubernetes API (namespace: %s, service account: %s): Message: %s\nHTTP response code: %d\nHTTP response body: %s";
  private static final String K8S_AVAILABLE_MISSING_CONFIGMAP_FORMAT =
      "Kubernetes is available but missing ConfigMap permissions in namespace '%s' for service account '%s': %s";
  private static final String K8S_AVAILABLE_MISSING_SECRET_FORMAT =
      "Kubernetes is available but missing Secret permissions in namespace '%s' for service account '%s': %s";
  private static final String K8S_AVAILABLE_FORMAT =
      "Kubernetes pipeline client is available in namespace '%s' with service account '%s'";
  private static final String PIPELINE_MISSING_CONNECTION_WARNING =
      "Pipeline {} missing OpenMetadataServerConnection - creating default configuration from client config";
  private static final String PIPELINE_MISSING_SECURITY_CONFIG_ERROR =
      "Pipeline {} has OpenMetadataServerConnection but missing securityConfig. The JWT token and authentication config are required for ingestion to work.";
  private static final String PIPELINE_PROPER_CONNECTION_DEBUG =
      "Pipeline {} has proper OpenMetadataServerConnection with security config";
  private static final String INGESTION_BOT_NOT_FOUND_ERROR =
      "Ingestion bot not found or bot has no associated user";
  private static final String BOT_USER_NOT_FOUND_ERROR =
      "Bot user not found or has no authentication mechanism";
  private static final String BOT_AUTH_NOT_JWT_ERROR =
      "Bot user authentication mechanism is not JWT: %s";
  private static final String FAILED_TO_RETRIEVE_BOT_TOKEN_ERROR =
      "Failed to retrieve ingestion-bot token";
  private static final String FAILED_TO_RETRIEVE_BOT_TOKEN_STATE_ERROR =
      "Failed to retrieve ingestion-bot JWT token. The ingestion-bot user must exist and have a valid JWT authentication mechanism.";
  private static final String RETRIEVED_BOT_TOKEN_INFO =
      "Retrieved ingestion-bot JWT token for pipeline authentication";
  private static final String PIPELINE_CONNECTION_STATE_ERROR =
      "Pipeline OpenMetadataServerConnection.securityConfig is required but not set. This indicates the JWT token or authentication configuration is missing.";
  private static final String SKIP_CONNECTION_CONFIG_DEBUG =
      "Skipping server connection configuration for unit tests";
  private static final String DEFAULT_CONNECTION_INFO =
      "Set default OpenMetadataServerConnection for pipeline {} with endpoint {}";
  private static final String WORKFLOW_CONFIG_BUILD_FAILED =
      "Workflow configuration building failed";
  private static final String WORKFLOW_CONFIG_BUILD_WITH_OVERRIDES_FAILED =
      "Workflow configuration building failed";

  // MDC keys for correlation
  private static final String MDC_CORRELATION_ID = "correlationId";
  private static final String MDC_PIPELINE_NAME = "pipelineName";
  private static final String MDC_OPERATION = "operation";

  // Retry configuration for K8s API calls
  private static final RetryConfig RETRY_CONFIG =
      RetryConfig.custom()
          .maxAttempts(3)
          .waitDuration(Duration.ofMillis(500))
          .retryOnException(K8sPipelineClient::isRetryableException)
          .build();

  private final Retry retry = Retry.of("k8s-api", RETRY_CONFIG);

  // K8s API clients
  private BatchV1Api batchApi;
  private CoreV1Api coreApi;
  private final CustomObjectsApi customObjectsApi;

  // Configuration
  private final K8sPipelineClientConfig k8sConfig;
  private final String metadataApiEndpoint;
  private final VerifySSL verifySSL;
  private final ValidateSSLClientConfig sslConfig;
  private final boolean useOMJobOperator;

  public K8sPipelineClient(PipelineServiceClientConfiguration clientConfig) {
    super(clientConfig);
    this.setPlatform(PLATFORM);

    Map<String, Object> params =
        clientConfig.getParameters() != null
            ? clientConfig.getParameters().getAdditionalProperties()
            : new HashMap<>();

    boolean skipInit = Boolean.parseBoolean(getStringParam(params, SKIP_INIT_KEY, "false"));

    if (!skipInit) {
      ApiClient client = initializeK8sClient(params);
      Configuration.setDefaultApiClient(client);
      this.batchApi = new BatchV1Api(client);
      this.coreApi = new CoreV1Api(client);
      this.customObjectsApi = new CustomObjectsApi(client);
    } else {
      this.batchApi = null;
      this.coreApi = null;
      this.customObjectsApi = null;
    }

    this.k8sConfig = new K8sPipelineClientConfig(params);
    this.metadataApiEndpoint = clientConfig.getMetadataApiEndpoint();
    this.verifySSL =
        clientConfig.getVerifySSL() == null ? VerifySSL.NO_SSL : clientConfig.getVerifySSL();
    this.sslConfig =
        verifySSL == VerifySSL.VALIDATE
            ? JsonUtils.convertValue(clientConfig.getSslConfig(), ValidateSSLClientConfig.class)
            : null;
    this.useOMJobOperator =
        Boolean.parseBoolean(getStringParam(params, USE_OM_JOB_OPERATOR_KEY, "false"));

    // Validate k8sConfig.getNamespace() exists
    if (!skipInit) {
      validateNamespaceExists();
    }

    LOG.info(
        "K8sPipelineClient initialized - namespace: {}, image: {}",
        k8sConfig.getNamespace(),
        k8sConfig.getIngestionImage());
  }

  /** Validates that the target k8sConfig.getNamespace() exists. Fails fast with a clear error if not. */
  private void validateNamespaceExists() {
    try {
      coreApi.readNamespace(k8sConfig.getNamespace()).execute();
      LOG.debug("Validated namespace exists: {}", k8sConfig.getNamespace());
    } catch (ApiException e) {
      if (e.getCode() == 404) {
        throw new PipelineServiceClientException(
            String.format(
                NAMESPACE_NOT_EXISTS_ERROR, k8sConfig.getNamespace(), k8sConfig.getNamespace()));
      }
      // For other errors, log warning but don't fail - k8sConfig.getNamespace() might be accessible
      // but not
      // readable
      LOG.warn(NAMESPACE_VALIDATION_WARNING, k8sConfig.getNamespace(), e.getCode(), e.getMessage());
    }
  }

  /** Check if an exception is retryable (transient K8s API errors). */
  private static boolean isRetryableException(Throwable throwable) {
    if (throwable instanceof ApiException) {
      int code = ((ApiException) throwable).getCode();
      // Retry on: 429 (Too Many Requests), 500, 502, 503, 504 (Server errors)
      return code == 429 || code == 500 || code == 502 || code == 503 || code == 504;
    }
    // Retry on IO exceptions (network issues)
    return throwable instanceof IOException;
  }

  /** Execute a K8s API call with retry logic. */
  private <T> T executeWithRetry(K8sApiCall<T> call) throws ApiException {
    try {
      return Retry.decorateCheckedSupplier(retry, call::execute).get();
    } catch (Throwable t) {
      if (t instanceof ApiException) {
        throw (ApiException) t;
      }
      LOG.error("K8s API call failed after retries", t);
      throw new PipelineServiceClientException(K8S_API_CALL_FAILED + t.getMessage());
    }
  }

  /** Functional interface for K8s API calls that can throw ApiException. */
  @FunctionalInterface
  private interface K8sApiCall<T> {
    T execute() throws ApiException;
  }

  /** A K8s API call made for its effect alone. */
  @FunctionalInterface
  private interface K8sApiAction {
    void run() throws ApiException;
  }

  private ApiClient initializeK8sClient(Map<String, Object> params) {
    try {
      boolean inCluster = Boolean.parseBoolean(getStringParam(params, IN_CLUSTER_KEY, "true"));

      if (inCluster) {
        LOG.info("Using in-cluster Kubernetes configuration");
        return ClientBuilder.cluster().build();
      }

      String kubeConfigContent = getStringParam(params, KUBECONFIG_CONTENT_KEY, "");
      if (StringUtils.isNotBlank(kubeConfigContent)) {
        LOG.info("Using kubeconfig from provided content");
        ApiClient client = Config.fromConfig(new StringReader(kubeConfigContent));
        client.setReadTimeout(30000);
        client.setConnectTimeout(10000);
        return client;
      }

      String kubeconfigPath = getStringParam(params, KUBECONFIG_PATH_KEY, "");
      if (StringUtils.isNotBlank(kubeconfigPath)) {
        LOG.info("Using kubeconfig from: {}", kubeconfigPath);
        return Config.fromConfig(kubeconfigPath);
      }

      LOG.info("Using default kubeconfig (~/.kube/config)");
      return Config.defaultClient();
    } catch (IOException e) {
      throw new PipelineServiceClientException(FAILED_TO_INITIALIZE_K8S_CLIENT + e.getMessage());
    }
  }

  /** The CronJob, Secret and Job names and the pipeline label are the name alone. */
  @Override
  public boolean addressesPipelinesByName() {
    return true;
  }

  @Override
  public PipelineServiceClientResponse deployPipeline(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    String pipelineName = sanitizeName(ingestionPipeline.getName());
    String correlationId = UUID.randomUUID().toString().substring(0, 8);

    // Set MDC for correlation
    MDC.put(MDC_CORRELATION_ID, correlationId);
    MDC.put(MDC_PIPELINE_NAME, pipelineName);
    MDC.put(MDC_OPERATION, "deploy");

    try {
      LOG.info("Starting pipeline deployment [correlationId={}]", correlationId);

      // Track created resources for rollback on failure
      List<Runnable> rollbacks = new ArrayList<>();

      try {
        // The Secret holds the workflow config the scheduled pods read, so it is written first
        V1Secret secret = buildSecret(ingestionPipeline, service);
        boolean created = createOrUpdateSecret(secret);
        if (created) {
          final String secretName = secret.getMetadata().getName();
          rollbacks.add(() -> safeDeleteSecret(secretName));
        }

        // Create/Update CronJob or CronOMJob if scheduled
        if (hasSchedule(ingestionPipeline)) {
          if (useOMJobOperator) {
            CronOMJob cronOMJob = buildCronOMJob(ingestionPipeline);
            created = createOrUpdateCronOMJob(cronOMJob);
            if (created) {
              final String cronOMJobName = cronOMJob.getMetadata().getName();
              rollbacks.add(() -> safeDeleteCronOMJob(cronOMJobName));
            }
            LOG.info(
                "Created CronOMJob for scheduled pipeline: {} (startingDeadlineSeconds={}s)",
                pipelineName,
                k8sConfig.getStartingDeadlineSeconds());
          } else {
            V1CronJob cronJob = buildCronJob(ingestionPipeline);
            created = createOrUpdateCronJob(cronJob);
            if (created) {
              final String cronJobName = cronJob.getMetadata().getName();
              rollbacks.add(() -> safeDeleteCronJob(cronJobName));
            }
            LOG.info(
                "Created CronJob for scheduled pipeline: {} (startingDeadlineSeconds={}s)",
                pipelineName,
                k8sConfig.getStartingDeadlineSeconds());
          }
        } else {
          if (useOMJobOperator) {
            deleteCronOMJobIfExists(CRONOMJOB_PREFIX + pipelineName);
          } else {
            deleteCronJobIfExists(CRONJOB_PREFIX + pipelineName);
          }
          LOG.info("Pipeline {} is on-demand only (no schedule)", pipelineName);
        }

        deleteEarlierReleaseConfigMap(ingestionPipeline);

        ingestionPipeline.setDeployed(true);
        LOG.info("Pipeline deployment completed successfully [correlationId={}]", correlationId);
        return buildSuccessResponse("Pipeline deployed successfully to Kubernetes");

      } catch (ApiException e) {
        // Rollback created resources in reverse order
        LOG.warn(
            "Deployment failed, rolling back {} created resources [correlationId={}]",
            rollbacks.size(),
            correlationId);
        Collections.reverse(rollbacks);
        for (Runnable rollback : rollbacks) {
          try {
            rollback.run();
          } catch (Exception rollbackError) {
            LOG.warn("Rollback failed: {}", rollbackError.getMessage());
          }
        }
        throw e;
      }

    } catch (ApiException e) {
      LOG.error(
          "Failed to deploy pipeline {} [correlationId={}]: HTTP {} - {}",
          pipelineName,
          correlationId,
          e.getCode(),
          parseK8sErrorMessage(e));
      throw IngestionPipelineDeploymentException.byMessage(
          pipelineName, DEPLOYMENT_ERROR, buildDetailedErrorMessage("deploy", pipelineName, e));
    } finally {
      MDC.clear();
    }
  }

  /** Safe delete methods for rollback - swallow exceptions */
  private void safeDeleteSecret(String name) {
    try {
      deleteSecretIfExists(name);
    } catch (Exception e) {
      LOG.debug("Rollback: failed to delete Secret {}: {}", name, e.getMessage());
    }
  }

  private void safeDeleteCronJob(String name) {
    try {
      deleteCronJobIfExists(name);
    } catch (Exception e) {
      LOG.debug("Rollback: failed to delete CronJob {}: {}", name, e.getMessage());
    }
  }

  private void safeDeleteCronOMJob(String name) {
    try {
      deleteCronOMJobIfExists(name);
    } catch (Exception e) {
      LOG.debug("Rollback: failed to delete CronOMJob {}: {}", name, e.getMessage());
    }
  }

  /** Build a detailed error message for K8s API failures. */
  private String buildDetailedErrorMessage(String operation, String resourceName, ApiException e) {
    String k8sMessage = parseK8sErrorMessage(e);
    String hint = getErrorHint(e.getCode());
    return String.format(
        FAILED_OPERATION_FORMAT,
        operation,
        resourceName,
        k8sConfig.getNamespace(),
        e.getCode(),
        k8sMessage,
        hint);
  }

  /** Parse the K8s error message from the response body. */
  private String parseK8sErrorMessage(ApiException e) {
    String body = e.getResponseBody();
    if (StringUtils.isBlank(body)) {
      return e.getMessage();
    }
    try {
      // Try to extract 'message' field from K8s error response
      if (body.contains("\"message\"")) {
        int start = body.indexOf("\"message\"") + 11;
        int end = body.indexOf("\"", start);
        if (end > start) {
          return body.substring(start, end);
        }
      }
    } catch (Exception ignored) {
      // Fall back to full body
    }
    return body.length() > 200 ? body.substring(0, 200) + "..." : body;
  }

  /** Get a helpful hint based on the error code. */
  private String getErrorHint(int code) {
    return switch (code) {
      case 401 -> " Check ServiceAccount token and RBAC configuration.";
      case 403 -> " The ServiceAccount lacks permissions. Ensure proper Role/RoleBinding exists.";
      case 404 -> " Resource not found. Verify the namespace and resource names.";
      case 409 -> " Resource conflict. The resource may have been modified by another process.";
      case 422 -> " Invalid resource specification. Check the resource configuration.";
      case 429 -> " Rate limited by K8s API. Consider reducing request frequency.";
      default -> "";
    };
  }

  @Override
  public PipelineServiceClientResponse runPipeline(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    return runPipeline(ingestionPipeline, service, null);
  }

  @Override
  public PipelineServiceClientResponse runPipeline(
      IngestionPipeline ingestionPipeline,
      ServiceEntityInterface service,
      Map<String, Object> config) {
    String pipelineName = sanitizeName(ingestionPipeline.getName());
    String runId = UUID.randomUUID().toString();
    String correlationId = runId.substring(0, 8);
    String jobName = JOB_PREFIX + pipelineName + "-" + correlationId;

    MDC.put(MDC_CORRELATION_ID, correlationId);
    MDC.put(MDC_PIPELINE_NAME, pipelineName);
    MDC.put(MDC_OPERATION, "run");

    try {
      LOG.info("Running pipeline [correlationId={}]", correlationId);
      String workflowConfig = buildWorkflowConfigWithOverrides(ingestionPipeline, service, config);

      if (useOMJobOperator) {
        // Use OMJob operator for guaranteed exit handler execution
        startRunOMJob(buildOMJob(ingestionPipeline, runId), workflowConfig);
        LOG.info(
            "Created OMJob {} for pipeline {} [correlationId={}]",
            jobName,
            pipelineName,
            correlationId);
      } else {
        // Use regular Job with lifecycle hooks
        V1Job job = buildJob(ingestionPipeline, runId);
        startRunJob(job, createRunJob(job), workflowConfig);
        LOG.info(
            "Created Job {} for pipeline {} [correlationId={}]",
            jobName,
            pipelineName,
            correlationId);
      }
      return buildSuccessResponse(
              "Pipeline triggered successfully", Map.of("runId", runId, "jobName", jobName))
          .withRunId(runId);

    } catch (ApiException e) {
      LOG.error(
          "Failed to run pipeline {} [correlationId={}]: HTTP {} - {}",
          pipelineName,
          correlationId,
          e.getCode(),
          parseK8sErrorMessage(e));
      // Code 0 means no answer came back; the codes the client retries on are transient too.
      throw IngestionPipelineDeploymentException.triggerFailed(
          pipelineName,
          buildDetailedErrorMessage("trigger", pipelineName, e),
          e.getCode() == 0 || isRetryableException(e)
              ? Status.SERVICE_UNAVAILABLE
              : Status.BAD_REQUEST);
    } finally {
      MDC.clear();
    }
  }

  @Override
  public PipelineServiceClientResponse deletePipeline(IngestionPipeline ingestionPipeline) {
    String pipelineName = sanitizeName(ingestionPipeline.getName());
    String correlationId = UUID.randomUUID().toString().substring(0, 8);

    MDC.put(MDC_CORRELATION_ID, correlationId);
    MDC.put(MDC_PIPELINE_NAME, pipelineName);
    MDC.put(MDC_OPERATION, "delete");

    try {
      LOG.info("Deleting pipeline [correlationId={}]", correlationId);

      List<String> errors = new ArrayList<>();

      // Delete in order: Jobs -> CronJob/CronOMJob -> OMJobs -> Secret -> ConfigMap. OMJobs go
      // after the CronOMJob, which would otherwise create a new one in between. The ConfigMap
      // exists only for pipelines last deployed by an earlier release.
      try {
        deleteJobsForPipeline(pipelineName);
      } catch (ApiException e) {
        errors.add("Failed to delete jobs: " + parseK8sErrorMessage(e));
      }

      try {
        if (useOMJobOperator) {
          deleteCronOMJobIfExists(CRONOMJOB_PREFIX + pipelineName);
        } else {
          deleteCronJobIfExists(CRONJOB_PREFIX + pipelineName);
        }
      } catch (ApiException e) {
        errors.add("Failed to delete cronjob: " + parseK8sErrorMessage(e));
      }

      if (useOMJobOperator) {
        try {
          deleteOMJobsForPipeline(pipelineName);
        } catch (ApiException e) {
          errors.add("Failed to delete omjobs: " + parseK8sErrorMessage(e));
        }
      }

      try {
        deleteSecretIfExists(SECRET_PREFIX + pipelineName);
      } catch (ApiException e) {
        errors.add("Failed to delete secret: " + parseK8sErrorMessage(e));
      }

      try {
        deleteRunSecretsForPipeline(pipelineName);
      } catch (ApiException e) {
        errors.add("Failed to delete run secrets: " + parseK8sErrorMessage(e));
      }

      try {
        deleteConfigMapIfExists(CONFIG_MAP_PREFIX + pipelineName);
      } catch (ApiException e) {
        errors.add("Failed to delete configmap: " + parseK8sErrorMessage(e));
      }

      if (!errors.isEmpty()) {
        LOG.warn("Errors during pipeline deletion [correlationId={}]: {}", correlationId, errors);
        // The repository handles only this exception; a failure response read as a success.
        throw new IngestionRunnerUnavailableException(
            "Pipeline deleted with errors: " + String.join("; ", errors));
      }

      LOG.info("Pipeline deleted successfully [correlationId={}]", correlationId);
      return buildSuccessResponse("Pipeline deleted successfully");

    } finally {
      MDC.clear();
    }
  }

  @Override
  public PipelineServiceClientResponse toggleIngestion(IngestionPipeline ingestionPipeline) {
    String pipelineName = sanitizeName(ingestionPipeline.getName());
    String cronJobName =
        useOMJobOperator ? CRONOMJOB_PREFIX + pipelineName : CRONJOB_PREFIX + pipelineName;
    String correlationId = UUID.randomUUID().toString().substring(0, 8);

    MDC.put(MDC_CORRELATION_ID, correlationId);
    MDC.put(MDC_PIPELINE_NAME, pipelineName);
    MDC.put(MDC_OPERATION, "toggle");

    try {
      LOG.info("Toggling pipeline [correlationId={}]", correlationId);

      if (useOMJobOperator) {
        @SuppressWarnings("unchecked")
        Map<String, Object> originalCronOMJob =
            (Map<String, Object>)
                executeWithRetry(
                    () ->
                        customObjectsApi
                            .getNamespacedCustomObject(
                                OMJOB_GROUP,
                                OMJOB_VERSION,
                                k8sConfig.getNamespace(),
                                CRONOMJOB_PLURAL,
                                cronJobName)
                            .execute());

        // Create a defensive copy to handle potentially unmodifiable maps from
        // Kubernetes API
        Map<String, Object> cronOMJob = new HashMap<>(originalCronOMJob);

        @SuppressWarnings("unchecked")
        Map<String, Object> spec = (Map<String, Object>) cronOMJob.get("spec");
        if (spec == null) {
          spec = new HashMap<>();
          cronOMJob.put("spec", spec);
        } else {
          // Create a defensive copy of the spec map as well
          spec = new HashMap<>(spec);
          cronOMJob.put("spec", spec);
        }
        boolean currentlySuspended = Boolean.TRUE.equals(spec.getOrDefault("suspend", false));
        spec.put("suspend", !currentlySuspended);

        executeWithRetry(
            () ->
                customObjectsApi
                    .replaceNamespacedCustomObject(
                        OMJOB_GROUP,
                        OMJOB_VERSION,
                        k8sConfig.getNamespace(),
                        CRONOMJOB_PLURAL,
                        cronJobName,
                        cronOMJob)
                    .execute());

        String newState = currentlySuspended ? "enabled" : "disabled";
        ingestionPipeline.setEnabled(currentlySuspended);
        LOG.info("Pipeline {} is now {} [correlationId={}]", pipelineName, newState, correlationId);

        return buildSuccessResponse("Pipeline " + newState);
      }

      V1CronJob cronJob =
          executeWithRetry(
              () ->
                  batchApi.readNamespacedCronJob(cronJobName, k8sConfig.getNamespace()).execute());

      boolean currentlySuspended = Boolean.TRUE.equals(cronJob.getSpec().getSuspend());
      cronJob.getSpec().setSuspend(!currentlySuspended);

      executeWithRetry(
          () ->
              batchApi
                  .replaceNamespacedCronJob(cronJobName, k8sConfig.getNamespace(), cronJob)
                  .execute());

      String newState = currentlySuspended ? "enabled" : "disabled";
      ingestionPipeline.setEnabled(currentlySuspended);
      LOG.info("Pipeline {} is now {} [correlationId={}]", pipelineName, newState, correlationId);

      return buildSuccessResponse("Pipeline " + newState);

    } catch (ApiException e) {
      if (e.getCode() == 404) {
        LOG.info(
            "Pipeline {} has no CronJob (on-demand only) [correlationId={}]",
            pipelineName,
            correlationId);
        return buildSuccessResponse("Pipeline toggle updated (on-demand pipeline)");
      }
      LOG.error(
          "Failed to toggle pipeline {} [correlationId={}]: HTTP {} - {}",
          pipelineName,
          correlationId,
          e.getCode(),
          parseK8sErrorMessage(e));
      throw new PipelineServiceClientException(
          buildDetailedErrorMessage("toggle", pipelineName, e));
    } finally {
      MDC.clear();
    }
  }

  @SuppressWarnings("unchecked")
  @Override
  public PipelineServiceClientResponse killIngestion(IngestionPipeline ingestionPipeline) {
    String pipelineName = sanitizeName(ingestionPipeline.getName());
    String correlationId = UUID.randomUUID().toString().substring(0, 8);

    MDC.put(MDC_CORRELATION_ID, correlationId);
    MDC.put(MDC_PIPELINE_NAME, pipelineName);
    MDC.put(MDC_OPERATION, "kill");

    try {
      LOG.info("Killing pipeline [correlationId={}]", correlationId);

      String labelSelector = LABEL_PIPELINE + "=" + pipelineName;
      int killedCount = 0;

      if (useOMJobOperator) {
        // Kill OMJobs
        Map<String, Object> omJobs =
            executeWithRetry(
                () ->
                    (Map<String, Object>)
                        customObjectsApi
                            .listNamespacedCustomObject(
                                "pipelines.openmetadata.org",
                                "v1",
                                k8sConfig.getNamespace(),
                                "omjobs")
                            .labelSelector(labelSelector)
                            .execute());

        List<Map<String, Object>> items = (List<Map<String, Object>>) omJobs.get("items");
        if (items != null) {
          for (Map<String, Object> item : items) {
            Map<String, Object> metadata = (Map<String, Object>) item.get("metadata");
            if (metadata == null) {
              LOG.warn("OMJob item missing metadata, skipping [correlationId={}]", correlationId);
              continue;
            }
            String omJobName = (String) metadata.get("name");
            if (omJobName == null || omJobName.isEmpty()) {
              LOG.warn("OMJob metadata missing name, skipping [correlationId={}]", correlationId);
              continue;
            }

            // Delete the OMJob - operator will handle pod cleanup
            executeWithRetry(
                () ->
                    customObjectsApi
                        .deleteNamespacedCustomObject(
                            "pipelines.openmetadata.org",
                            "v1",
                            k8sConfig.getNamespace(),
                            "omjobs",
                            omJobName)
                        .execute());
            killedCount++;
            LOG.info("Killed OMJob: {} [correlationId={}]", omJobName, correlationId);
          }
        }
      } else {
        // Kill regular Jobs
        V1JobList jobs =
            executeWithRetry(
                () ->
                    batchApi
                        .listNamespacedJob(k8sConfig.getNamespace())
                        .labelSelector(labelSelector)
                        .execute());

        for (V1Job job : jobs.getItems()) {
          if (isJobActive(job)) {
            String jobName = job.getMetadata().getName();

            // Background deletes the run's pod and config Secret with the Job. An orphaned pod
            // keeps running with no owner, so neither the Job TTL nor the garbage collector would
            // ever remove it.
            executeWithRetry(
                () ->
                    batchApi
                        .deleteNamespacedJob(jobName, k8sConfig.getNamespace())
                        .propagationPolicy(PROPAGATION_POLICY_BACKGROUND)
                        .execute());
            killedCount++;
            LOG.info("Killed job: {} [correlationId={}]", jobName, correlationId);
          }
        }
      }

      LOG.info(
          "Killed {} running job(s) for pipeline {} [correlationId={}]",
          killedCount,
          pipelineName,
          correlationId);
      return buildSuccessResponse(
          String.format("Killed %d running job(s) for pipeline %s", killedCount, pipelineName));

    } catch (ApiException e) {
      LOG.error(
          "Failed to kill pipeline {} [correlationId={}]: HTTP {} - {}",
          pipelineName,
          correlationId,
          e.getCode(),
          parseK8sErrorMessage(e));
      throw new PipelineServiceClientException(buildDetailedErrorMessage("kill", pipelineName, e));
    } finally {
      MDC.clear();
    }
  }

  /**
   * Returns nothing on purpose. This client mints the run ID when triggering (see
   * {@link
   * #runPipeline}) and reports it back on the response, so the server persists
   * the {@code queued}
   * status itself. Listing Jobs here on every run-history read would cost an API
   * server round trip
   * for state we already hold.
   */
  @Override
  public List<PipelineStatus> getQueuedPipelineStatusInternal(IngestionPipeline ingestionPipeline) {
    return List.of();
  }

  @Override
  protected PipelineServiceClientResponse getServiceStatusInternal() {
    String namespace = k8sConfig.getNamespace();
    String serviceAccount = k8sConfig.getServiceAccountName();

    try {
      boolean statusDetailsUnavailable = false;

      // Test basic namespace access
      try {
        coreApi.listNamespacedPod(namespace).limit(1).execute();
      } catch (IllegalArgumentException e) {
        if (!isUnknownFieldDeserializationError(e)) {
          throw e;
        }
        statusDetailsUnavailable = true;
        LOG.warn(K8S_NAMESPACE_DESERIALIZATION_MESSAGE, namespace, e.getMessage());
      }
      try {
        batchApi.listNamespacedJob(namespace).limit(1).execute();
      } catch (IllegalArgumentException e) {
        if (!isUnknownFieldDeserializationError(e)) {
          throw e;
        }
        statusDetailsUnavailable = true;
        LOG.warn(K8S_NAMESPACE_DESERIALIZATION_MESSAGE, namespace, e.getMessage());
      }

      // Test ConfigMap permissions (required for pipeline configuration)
      try {
        coreApi.listNamespacedConfigMap(namespace).limit(1).execute();
      } catch (ApiException e) {
        String error =
            String.format(
                K8S_AVAILABLE_MISSING_CONFIGMAP_FORMAT, namespace, serviceAccount, e.getMessage());
        LOG.error(error);
        return apiFailureStatus(e, error);
      }

      // Test Secret permissions (required for pipeline credentials)
      try {
        coreApi.listNamespacedSecret(namespace).limit(1).execute();
      } catch (ApiException e) {
        String error =
            String.format(
                K8S_AVAILABLE_MISSING_SECRET_FORMAT, namespace, serviceAccount, e.getMessage());
        LOG.error(error);
        return apiFailureStatus(e, error);
      }

      String message = String.format(K8S_AVAILABLE_FORMAT, namespace, serviceAccount);
      if (statusDetailsUnavailable) {
        message = message + ". " + K8S_STATUS_DESERIALIZATION_WARNING;
      }

      return buildHealthyStatus(getKubernetesVersion()).withReason(message);

    } catch (IllegalArgumentException e) {
      String error =
          String.format(
              "Failed to parse Kubernetes pod/job status (namespace: %s, service account: %s)",
              namespace, serviceAccount);
      LOG.error(error, e);
      // A client/server model mismatch persists until one of them is upgraded, so don't retry it.
      return buildStatus(CONFIGURATION_ERROR, error);
    } catch (ApiException e) {
      String error =
          String.format(
              FAILED_TO_CONNECT_K8S_FORMAT,
              namespace,
              serviceAccount,
              e.getMessage(),
              e.getCode(),
              e.getResponseBody());
      LOG.error(error);
      return apiFailureStatus(e, error);
    }
  }

  /**
   * A standing API error keeps the API server's own code; anything transient stays on 500 for
   * {@link #getServiceStatus()} to retry.
   */
  private PipelineServiceClientResponse apiFailureStatus(ApiException e, String reason) {
    return isStandingApiError(e) ? buildStatus(e.getCode(), reason) : buildUnhealthyStatus(reason);
  }

  /**
   * A 4xx is an RBAC or configuration problem that outlives a retry — except the ones {@link
   * #isRetryableException} already treats as transient, such as 429 throttling.
   */
  private static boolean isStandingApiError(ApiException e) {
    return e.getCode() >= 400 && e.getCode() < 500 && !isRetryableException(e);
  }

  @Override
  public PipelineServiceClientResponse runAutomationsWorkflow(Workflow workflow) {
    String workflowName = sanitizeName(workflow.getName());
    String runId = UUID.randomUUID().toString();
    String jobName =
        buildKubernetesName("om-automation-", workflow.getName(), "-" + runId.substring(0, 8));

    LOG.info("Running automation workflow: {} with runId: {}", workflowName, runId);

    try {
      V1Job job = buildAutomationJob(runId, jobName);
      startRunJob(job, createRunJob(job), JsonUtils.pojoToJson(workflow));

      return buildSuccessResponse(
          "Automation workflow triggered", Map.of("runId", runId, "jobName", jobName));

    } catch (ApiException e) {
      LOG.error("Failed to run automation workflow: {}", e.getResponseBody());
      throw IngestionPipelineDeploymentException.byMessage(
          workflowName, TRIGGER_ERROR, e.getResponseBody());
    }
  }

  @Override
  public PipelineServiceClientResponse runApplicationFlow(App application) {
    String appName = sanitizeName(application.getName());
    String runId = UUID.randomUUID().toString();
    String jobName =
        buildKubernetesName("om-app-", application.getName(), "-" + runId.substring(0, 8));

    LOG.info("Running application: {} with runId: {}", appName, runId);

    try {
      String applicationConfig = JsonUtils.pojoToJson(application);
      if (useOMJobOperator) {
        startRunOMJob(buildApplicationOMJob(application, runId, jobName), applicationConfig);
      } else {
        V1Job job = buildApplicationJob(application, runId, jobName);
        startRunJob(job, createRunJob(job), applicationConfig);
      }

      return buildSuccessResponse(
          "Application triggered", Map.of("runId", runId, "jobName", jobName));

    } catch (ApiException e) {
      LOG.error("Failed to run application: {}", e.getResponseBody());
      throw IngestionPipelineDeploymentException.byMessage(
          appName, TRIGGER_ERROR, e.getResponseBody());
    }
  }

  @Override
  public PipelineServiceClientResponse validateAppRegistration(
      AppMarketPlaceDefinition appMarketPlaceDefinition) {
    // For K8s, we don't need external app validation
    return buildSuccessResponse("Application validated");
  }

  record PodSummary(String name, Map<String, String> labels, OffsetDateTime creationTimestamp) {}

  @VisibleForTesting
  List<PodSummary> parsePodSummaries(String rawJson) throws IOException {
    JsonNode items = POD_SUMMARY_MAPPER.readTree(rawJson).path("items");
    List<PodSummary> summaries = new ArrayList<>();
    for (JsonNode item : items) {
      JsonNode metadata = item.path("metadata");
      String name = metadata.path("name").asText(null);
      if (name == null) {
        LOG.warn("Skipping pod without metadata.name");
        continue;
      }
      Map<String, String> labels = new HashMap<>();
      metadata
          .path("labels")
          .fields()
          .forEachRemaining(e -> labels.put(e.getKey(), e.getValue().asText()));
      String createdStr = metadata.path("creationTimestamp").asText(null);
      OffsetDateTime created = null;
      if (createdStr != null) {
        try {
          created = OffsetDateTime.parse(createdStr);
        } catch (DateTimeParseException e) {
          LOG.warn("Unable to parse pod creation timestamp: {}", createdStr, e);
        }
      }
      summaries.add(new PodSummary(name, labels, created));
    }
    return summaries;
  }

  @VisibleForTesting
  PodSummary selectLatestPod(List<PodSummary> pods) {
    // Early return if pod list is null or empty - avoid unnecessary stream processing
    if (pods == null || pods.isEmpty()) {
      LOG.debug("No pods available for selection");
      return null;
    }

    // Filter for main pods (preferred) - only process if we have pods
    List<PodSummary> mainPods =
        pods.stream()
            .filter(pod -> OMJOB_POD_TYPE_MAIN.equals(pod.labels().get(OMJOB_LABEL_POD_TYPE)))
            .toList();

    // Use main pods if available, otherwise fall back to all pods
    List<PodSummary> candidates = mainPods.isEmpty() ? pods : mainPods;

    // Log selection strategy for debugging
    LOG.debug(
        "Selecting latest pod from {} candidates ({} main pods found out of {} total pods)",
        candidates.size(),
        mainPods.size(),
        pods.size());

    return candidates.stream()
        .filter(pod -> pod != null) // Additional safety check
        .sorted(
            (a, b) -> {
              OffsetDateTime timeA = a.creationTimestamp();
              OffsetDateTime timeB = b.creationTimestamp();
              if (timeA == null && timeB == null) return 0;
              if (timeA == null) return 1;
              if (timeB == null) return -1;
              return timeB.compareTo(timeA);
            })
        .findFirst()
        .orElse(null);
  }

  private String readPodLogsWithContainerFallback(String podName, String containerName)
      throws ApiException {
    String primaryContainer = containerName != null ? containerName : CONTAINER_MAIN;
    try {
      return coreApi
          .readNamespacedPodLog(podName, k8sConfig.getNamespace())
          .container(primaryContainer)
          .execute();
    } catch (ApiException e) {
      if (e.getCode() == 400) {
        LOG.debug(
            "Pod {} has no '{}' container, retrying without explicit container name",
            podName,
            primaryContainer);
        return coreApi.readNamespacedPodLog(podName, k8sConfig.getNamespace()).execute();
      }
      throw e;
    }
  }

  private String fetchPodMetadataRaw(
      String selectorParam, String selectorValue, String acceptHeader) throws IOException {
    return fetchRaw(PODS_PATH, selectorParam, selectorValue, acceptHeader);
  }

  /** Reads a namespaced list as JSON, so fields the bundled client cannot parse do not matter. */
  private String fetchRaw(
      String resourcePath, String selectorParam, String selectorValue, String acceptHeader)
      throws IOException {
    ApiClient apiClient = coreApi.getApiClient();
    HttpUrl baseUrl =
        HttpUrl.parse(
            apiClient.getBasePath() + String.format(resourcePath, k8sConfig.getNamespace()));

    if (baseUrl == null) {
      throw new IOException("Invalid Kubernetes API base URL: " + apiClient.getBasePath());
    }

    HttpUrl url = baseUrl.newBuilder().addQueryParameter(selectorParam, selectorValue).build();

    Request request = new Request.Builder().url(url).get().header("Accept", acceptHeader).build();

    try (Response response = apiClient.getHttpClient().newCall(request).execute()) {
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException(
            "Unexpected response fetching " + url.encodedPath() + ": " + response);
      }
      return response.body().string();
    }
  }

  @Override
  public Map<String, String> getLastIngestionLogs(
      IngestionPipeline ingestionPipeline, String after) {
    String pipelineName = sanitizeName(ingestionPipeline.getName());

    try {
      Map<String, String> labelSelectorMap = new HashMap<>();
      labelSelectorMap.put(LABEL_PIPELINE, pipelineName);

      List<PodSummary> pods;
      try {
        pods =
            parsePodSummaries(
                fetchPodMetadataRaw(
                    "labelSelector",
                    buildLabelSelector(labelSelectorMap),
                    PARTIAL_METADATA_ACCEPT));
      } catch (IOException e) {
        LOG.error("Failed to fetch/parse pod metadata for pipeline {}", pipelineName, e);
        return Map.of(
            PipelineServiceClientInterface.LOGS_ERROR_KEY,
            FAILED_LOGS_MESSAGE + "could not read pod metadata");
      }

      // Early return if no pods found - avoid processing empty lists
      if (pods.isEmpty()) {
        LOG.debug("No pods found for pipeline: {}", pipelineName);
        return Map.of("logs", NO_PODS_MESSAGE);
      }

      PodSummary latestPod = selectLatestPod(pods);
      if (latestPod == null) {
        // This should not happen given the isEmpty check above, but defensive programming
        LOG.warn("selectLatestPod returned null despite having {} pods available", pods.size());
        return Map.of("logs", NO_PODS_MESSAGE);
      }

      String podName = latestPod.name();
      String containerName = null;
      // Attempt to provide container name as did the original code on top of pod name, fallback to
      // only pod name if there is an error
      try {
        String podRawJson =
            fetchPodMetadataRaw("fieldSelector", SELECTOR_POD_LOGS + podName, JSON_ACCEPT);
        JsonNode items = POD_SUMMARY_MAPPER.readTree(podRawJson).path("items");
        if (items.isArray() && !items.isEmpty()) {
          containerName = selectContainerName(items.get(0));
          LOG.debug("Retrieving logs from pod: {} container: {}", podName, containerName);
        } else {
          LOG.debug("Pod {} not found on fieldSelector lookup, using default container", podName);
        }
      } catch (IOException e) {
        // Non-fatal error, reduce log info exposed to the user
        LOG.debug("Error retrieving logs from pod {}, using default container", podName);
      }

      String logs = readPodLogsWithContainerFallback(podName, containerName);

      if (logs == null || logs.isEmpty()) {
        LOG.debug("No logs available for pod: {}", podName);
        return Map.of("logs", NO_LOGS_MESSAGE + podName);
      }

      String taskKey =
          PipelineServiceClientInterface.taskKeyOf(ingestionPipeline.getPipelineType().value());

      return IngestionLogHandler.buildLogResponse(logs, after, taskKey);

    } catch (ApiException e) {
      LOG.error("Failed to get logs for pipeline {}", pipelineName, e);
      return Map.of(
          PipelineServiceClientInterface.LOGS_ERROR_KEY,
          FAILED_LOGS_MESSAGE + "Kubernetes API request failed");
    }
  }

  @VisibleForTesting
  String selectContainerName(JsonNode pod) {
    JsonNode spec = pod.get("spec");
    if (spec == null) {
      return CONTAINER_INGESTION;
    }

    JsonNode containers = spec.get("containers");
    if (containers == null) {
      return CONTAINER_INGESTION;
    }

    for (JsonNode container : containers) {
      if (CONTAINER_MAIN.equals(container.path("name").asText())) {
        return CONTAINER_MAIN;
      }
    }

    return containers.get(0).path("name").asText();
  }

  private String buildLabelSelector(Map<String, String> labels) {
    if (labels == null || labels.isEmpty()) {
      return null;
    }
    return labels.entrySet().stream()
        .map(entry -> entry.getKey() + "=" + entry.getValue())
        .reduce((a, b) -> a + "," + b)
        .orElse(null);
  }

  @Override
  protected Map<String, String> requestGetHostIp() {
    try {
      String podName = System.getenv(ENV_HOSTNAME);
      if (StringUtils.isNotBlank(podName)) {
        return Map.of("ip", POD_PREFIX + podName + NAMESPACE_PREFIX + k8sConfig.getNamespace());
      }
      return Map.of("ip", KUBERNETES_CLUSTER_PREFIX + k8sConfig.getNamespace());
    } catch (Exception e) {
      return Map.of("ip", KUBERNETES_CLUSTER);
    }
  }

  /** The pipeline's Secret: the workflow config its scheduled pods read. */
  @VisibleForTesting
  V1Secret buildSecret(IngestionPipeline pipeline, ServiceEntityInterface service) {
    V1ObjectMeta metadata =
        new V1ObjectMeta()
            .name(pipelineSecretName(pipeline))
            .namespace(k8sConfig.getNamespace())
            .labels(buildLabels(pipeline, null))
            .annotations(podAnnotations());
    return buildConfigSecret(metadata, buildWorkflowConfig(pipeline, service));
  }

  private static V1Secret buildConfigSecret(V1ObjectMeta metadata, String config) {
    return new V1Secret()
        .metadata(metadata)
        .data(Map.of(SECRET_KEY_CONFIG, config.getBytes(StandardCharsets.UTF_8)));
  }

  private String pipelineSecretName(IngestionPipeline pipeline) {
    return buildKubernetesName(SECRET_PREFIX, pipeline.getName());
  }

  /** The {@code config} env var, read from the {@code config} key of the named Secret. */
  private static V1EnvVar configFromSecret(String secretName) {
    return new V1EnvVar()
        .name(ENV_CONFIG)
        .valueFrom(
            new V1EnvVarSource()
                .secretKeyRef(new V1SecretKeySelector().name(secretName).key(SECRET_KEY_CONFIG)));
  }

  /**
   * Starts a one-off run's Job, which was created suspended, once its config Secret exists: the
   * Secret is written owned by the Job, then the Job is resumed and only then creates its pod. A pod
   * started before the Secret exists would fail with {@code CreateContainerConfigError} and wait
   * for the kubelet's next sync. A Job that cannot get there is deleted, and its Secret with it.
   */
  private void startRunJob(V1Job job, V1Job createdJob, String config) throws ApiException {
    String name = job.getMetadata().getName();
    V1OwnerReference owner =
        new V1OwnerReference()
            .apiVersion(JOB_API_VERSION)
            .kind(JOB_KIND)
            .name(name)
            .uid(createdJob.getMetadata().getUid());
    K8sApiAction deleteJob = () -> deleteJobIfExists(name);
    runStartStep(
        name,
        () -> createRunConfigSecret(name, job.getMetadata().getLabels(), config, List.of(owner)),
        deleteJob);
    runStartStep(name, () -> resumeJob(name), deleteJob);
  }

  /**
   * Starts a one-off run's OMJob once its config Secret exists. An OMJob cannot be created
   * suspended, so the Secret comes first, without an owner and with the run's labels, and gets the
   * OMJob as its owner once the OMJob exists. A run that cannot get there is deleted with its
   * Secret.
   */
  private void startRunOMJob(OMJob omJob, String config) throws ApiException {
    String name = omJob.getMetadata().getName();
    createRunConfigSecret(name, omJob.getMetadata().getLabels(), config, List.of());
    K8sApiAction deleteSecret = () -> deleteSecretIfExists(name);
    Object createdOMJob = runStartStep(name, () -> createRunOMJob(omJob), deleteSecret);
    V1OwnerReference owner =
        new V1OwnerReference()
            .apiVersion(OMJOB_GROUP + "/" + OMJOB_VERSION)
            .kind(OMJOB_KIND)
            .name(name)
            .uid(customObjectUid(createdOMJob));
    runStartStep(
        name, () -> ownRunConfigSecret(name, owner), () -> deleteOMJobIfExists(name), deleteSecret);
  }

  /** Writes the Secret a one-off run's pods read their config from, named after the run. */
  private V1Secret createRunConfigSecret(
      String runName, Map<String, String> labels, String config, List<V1OwnerReference> owners)
      throws ApiException {
    String namespace = k8sConfig.getNamespace();
    V1ObjectMeta metadata =
        new V1ObjectMeta()
            .name(runName)
            .namespace(namespace)
            .labels(labels)
            .annotations(podAnnotations())
            .ownerReferences(owners);
    V1Secret secret = buildConfigSecret(metadata, config);
    return createRunObject(
        () -> coreApi.createNamespacedSecret(namespace, secret).execute(),
        () -> coreApi.readNamespacedSecret(runName, namespace).execute());
  }

  private Object resumeJob(String name) throws ApiException {
    String namespace = k8sConfig.getNamespace();
    V1Patch patch = new V1Patch(RESUME_JOB_PATCH);
    return executeWithRetry(
        () ->
            jsonPatch(
                batchApi.getApiClient(),
                batchApi.patchNamespacedJob(name, namespace, patch).buildCall(null)));
  }

  private Object ownRunConfigSecret(String name, V1OwnerReference owner) throws ApiException {
    String namespace = k8sConfig.getNamespace();
    V1Patch patch =
        new V1Patch(
            JSON.serialize(
                List.of(
                    Map.of(
                        "op",
                        "add",
                        "path",
                        "/metadata/ownerReferences",
                        "value",
                        List.of(owner)))));
    return executeWithRetry(
        () ->
            jsonPatch(
                coreApi.getApiClient(),
                coreApi.patchNamespacedSecret(name, namespace, patch).buildCall(null)));
  }

  /**
   * Sends a JSON Patch. The generated client would send it as {@code application/json}, which the
   * API server rejects for a PATCH, so {@link PatchUtils} resends the built call with the patch
   * type. Nothing reads the patched object it answers with.
   */
  private static Object jsonPatch(ApiClient apiClient, Call call) throws ApiException {
    return PatchUtils.patch(Object.class, () -> call, V1Patch.PATCH_FORMAT_JSON_PATCH, apiClient);
  }

  /** Runs one step of starting a one-off run; if it fails, deletes what the run has so far. */
  private <T> T runStartStep(String runName, K8sApiCall<T> step, K8sApiAction... cleanup)
      throws ApiException {
    try {
      return step.execute();
    } catch (ApiException | PipelineServiceClientException e) {
      for (K8sApiAction delete : cleanup) {
        deleteAfterFailedStart(runName, delete);
      }
      throw e;
    }
  }

  private V1Job createRunJob(V1Job job) throws ApiException {
    String namespace = k8sConfig.getNamespace();
    return createRunObject(
        () -> batchApi.createNamespacedJob(namespace, job).execute(),
        () -> batchApi.readNamespacedJob(job.getMetadata().getName(), namespace).execute());
  }

  private Object createRunOMJob(OMJob omJob) throws ApiException {
    String namespace = k8sConfig.getNamespace();
    return createRunObject(
        () ->
            customObjectsApi
                .createNamespacedCustomObject(
                    OMJOB_GROUP, OMJOB_VERSION, namespace, OMJOB_PLURAL, omJob.toMap())
                .execute(),
        () ->
            customObjectsApi
                .getNamespacedCustomObject(
                    OMJOB_GROUP,
                    OMJOB_VERSION,
                    namespace,
                    OMJOB_PLURAL,
                    omJob.getMetadata().getName())
                .execute());
  }

  /**
   * Creates an object of a one-off run, named after the run. A create retried after a server error
   * may find its first attempt already written and get 409, and a create whose connection drops
   * before the answer (no status code) may have written it too. The name is unique to the run, so
   * an object found is this run's, and it is read back in place of the create's answer.
   */
  private <T> T createRunObject(K8sApiCall<T> create, K8sApiCall<T> readExisting)
      throws ApiException {
    T runObject;
    try {
      runObject = executeWithRetry(create);
    } catch (ApiException e) {
      if (e.getCode() != HTTP_CONFLICT && e.getCode() != NO_ANSWER) {
        throw e;
      }
      runObject = readWrittenRunObject(readExisting, e);
    }
    return runObject;
  }

  /** Reads back the object a failed create may have written; if that fails too, the create's. */
  private <T> T readWrittenRunObject(K8sApiCall<T> readExisting, ApiException createFailure)
      throws ApiException {
    try {
      return executeWithRetry(readExisting);
    } catch (ApiException readFailure) {
      createFailure.addSuppressed(readFailure);
      throw createFailure;
    }
  }

  private static String customObjectUid(Object customObject) {
    Object metadata = customObject instanceof Map<?, ?> fields ? fields.get("metadata") : null;
    return metadata instanceof Map<?, ?> metadataFields
        ? Objects.toString(metadataFields.get("uid"), null)
        : null;
  }

  private void deleteAfterFailedStart(String runName, K8sApiAction delete) {
    try {
      delete.run();
    } catch (ApiException e) {
      LOG.warn(
          "Could not clean up run {} after it failed to start: {}",
          runName,
          parseK8sErrorMessage(e));
    }
  }

  private V1CronJob buildCronJob(IngestionPipeline pipeline) {
    String name = buildKubernetesName(CRONJOB_PREFIX, pipeline.getName());
    String schedule = convertToCronSchedule(pipeline.getAirflowConfig().getScheduleInterval());

    return new V1CronJob()
        .metadata(
            new V1ObjectMeta()
                .name(name)
                .namespace(k8sConfig.getNamespace())
                .labels(buildLabels(pipeline, null))
                .annotations(podAnnotations()))
        .spec(
            new V1CronJobSpec()
                .schedule(schedule)
                .timeZone(pipeline.getAirflowConfig().getPipelineTimezone())
                .concurrencyPolicy(CONCURRENCY_POLICY_FORBID)
                .startingDeadlineSeconds((long) k8sConfig.getStartingDeadlineSeconds())
                .successfulJobsHistoryLimit(k8sConfig.getSuccessfulJobsHistoryLimit())
                .failedJobsHistoryLimit(k8sConfig.getFailedJobsHistoryLimit())
                .suspend(!Boolean.TRUE.equals(pipeline.getEnabled()))
                .jobTemplate(
                    new V1JobTemplateSpec()
                        .metadata(
                            new V1ObjectMeta()
                                .labels(buildLabels(pipeline, null))
                                .annotations(podAnnotations()))
                        .spec(buildJobSpecForCronJob(pipeline))));
  }

  @VisibleForTesting
  CronOMJob buildCronOMJob(IngestionPipeline pipeline) {
    String name = buildKubernetesName(CRONOMJOB_PREFIX, pipeline.getName());
    String schedule = convertToCronSchedule(pipeline.getAirflowConfig().getScheduleInterval());
    String secretName = pipelineSecretName(pipeline);
    Map<String, String> labels = buildLabels(pipeline, "scheduled");
    // The env carries placeholders for pipelineRunId and jobName that the CronOMJobReconciler
    // replaces at runtime
    OMJob.OMJobSpec omJobSpec =
        buildIngestionOMJobSpec(
            buildEnvVarsForCronJob(pipeline, secretName),
            buildExitHandlerEnvVarsForCronOMJob(pipeline, secretName),
            labels);

    return CronOMJob.builder()
        .apiVersion(OMJOB_GROUP + "/" + OMJOB_VERSION)
        .kind("CronOMJob")
        .metadata(
            CronOMJob.CronOMJobMetadata.builder()
                .name(name)
                .namespace(k8sConfig.getNamespace())
                .labels(labels)
                .annotations(
                    k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
                .build())
        .spec(
            CronOMJob.CronOMJobSpec.builder()
                .schedule(schedule)
                .timeZone(pipeline.getAirflowConfig().getPipelineTimezone())
                .startingDeadlineSeconds(k8sConfig.getStartingDeadlineSeconds())
                .successfulJobsHistoryLimit(k8sConfig.getSuccessfulJobsHistoryLimit())
                .failedJobsHistoryLimit(k8sConfig.getFailedJobsHistoryLimit())
                .suspend(!Boolean.TRUE.equals(pipeline.getEnabled()))
                .omJobSpec(omJobSpec)
                .build())
        .build();
  }

  private V1JobSpec buildJobSpecForCronJob(IngestionPipeline pipeline) {
    String secretName = pipelineSecretName(pipeline);

    return new V1JobSpec()
        .backoffLimit(k8sConfig.getBackoffLimit())
        .activeDeadlineSeconds(k8sConfig.getActiveDeadlineSeconds())
        .ttlSecondsAfterFinished(k8sConfig.getTtlSecondsAfterFinished())
        .template(
            new V1PodTemplateSpec()
                .metadata(
                    new V1ObjectMeta()
                        .labels(buildLabels(pipeline, "scheduled"))
                        .annotations(
                            k8sConfig.getPodAnnotations().isEmpty()
                                ? null
                                : k8sConfig.getPodAnnotations()))
                .spec(
                    new V1PodSpec()
                        .volumes(nullIfEmpty(k8sConfig.getExtraVolumes()))
                        .serviceAccountName(k8sConfig.getServiceAccountName())
                        .restartPolicy(RESTART_POLICY_NEVER)
                        .terminationGracePeriodSeconds(60L) // Give exit handler more time
                        .imagePullSecrets(
                            k8sConfig.getImagePullSecrets().isEmpty()
                                ? null
                                : k8sConfig.getImagePullSecrets())
                        .nodeSelector(
                            k8sConfig.getNodeSelector().isEmpty()
                                ? null
                                : k8sConfig.getNodeSelector())
                        .tolerations(
                            k8sConfig.getTolerations().isEmpty()
                                ? null
                                : k8sConfig.getTolerations())
                        .securityContext(buildPodSecurityContext())
                        .containers(
                            List.of(
                                new V1Container()
                                    .volumeMounts(nullIfEmpty(k8sConfig.getExtraVolumeMounts()))
                                    .name(CONTAINER_NAME_INGESTION)
                                    .image(k8sConfig.getIngestionImage())
                                    .imagePullPolicy(k8sConfig.getImagePullPolicy())
                                    .command(List.of(PYTHON_MAIN_PY, MAIN_PY))
                                    .env(buildEnvVarsForCronJob(pipeline, secretName))
                                    .securityContext(buildContainerSecurityContext())
                                    .resources(
                                        new V1ResourceRequirements()
                                            .requests(k8sConfig.getResourceRequests())
                                            .limits(k8sConfig.getResourceLimits()))))));
  }

  private List<V1EnvVar> buildEnvVarsForCronJob(IngestionPipeline pipeline, String secretName) {
    List<V1EnvVar> envVars = new ArrayList<>();

    envVars.add(
        new V1EnvVar().name(ENV_PIPELINE_TYPE).value(pipeline.getPipelineType().toString()));

    // Handle pipelineRunId differently for standard CronJobs vs CronOMJobs
    if (useOMJobOperator) {
      // For CronOMJobs: Use placeholder that CronOMJobReconciler will replace at
      // runtime
      envVars.add(new V1EnvVar().name(ENV_PIPELINE_RUN_ID).value(CRONOMJOB_DYNAMIC_RUN_ID));
    } else {
      // For standard K8s CronJobs: Use Downward API to inject pod's UID as runId
      // Pod UIDs are valid UUIDs and unique per pod execution
      envVars.add(
          new V1EnvVar()
              .name(ENV_PIPELINE_RUN_ID)
              .valueFrom(
                  new V1EnvVarSource()
                      .fieldRef(new V1ObjectFieldSelector().fieldPath("metadata.uid"))));
    }

    envVars.add(
        new V1EnvVar().name(ENV_INGESTION_PIPELINE_FQN).value(pipeline.getFullyQualifiedName()));
    envVars.add(configFromSecret(secretName));

    // Add extra environment variables from configuration
    if (k8sConfig.getExtraEnvVars() != null && !k8sConfig.getExtraEnvVars().isEmpty()) {
      k8sConfig
          .getExtraEnvVars()
          .forEach((key, value) -> envVars.add(new V1EnvVar().name(key).value(value)));
    }

    return envVars;
  }

  private List<V1EnvVar> buildExitHandlerEnvVarsForCronOMJob(
      IngestionPipeline pipeline, String secretName) {
    List<V1EnvVar> envVars = new ArrayList<>(buildEnvVarsForCronJob(pipeline, secretName));
    envVars.add(new V1EnvVar().name("jobName").value(CRONOMJOB_DYNAMIC_JOB_NAME));
    envVars.add(new V1EnvVar().name("namespace").value(k8sConfig.getNamespace()));
    return envVars;
  }

  private OMJob.OMJobSpec buildIngestionOMJobSpec(
      List<V1EnvVar> mainEnv, List<V1EnvVar> exitEnv, Map<String, String> labels) {
    OMJob.OMJobPodSpec mainPodSpec =
        OMJob.OMJobPodSpec.builder()
            .image(k8sConfig.getIngestionImage())
            .imagePullPolicy(k8sConfig.getImagePullPolicy())
            .imagePullSecrets(
                k8sConfig.getImagePullSecrets().isEmpty() ? null : k8sConfig.getImagePullSecrets())
            .serviceAccountName(k8sConfig.getServiceAccountName())
            .command(List.of(PYTHON_MAIN_PY, MAIN_PY))
            .env(mainEnv)
            .volumes(k8sConfig.getExtraVolumes())
            .volumeMounts(k8sConfig.getExtraVolumeMounts())
            .resources(
                new V1ResourceRequirements()
                    .requests(k8sConfig.getResourceRequests())
                    .limits(k8sConfig.getResourceLimits()))
            .nodeSelector(
                k8sConfig.getNodeSelector().isEmpty() ? null : k8sConfig.getNodeSelector())
            .tolerations(k8sConfig.getTolerations().isEmpty() ? null : k8sConfig.getTolerations())
            .securityContext(buildPodSecurityContext())
            .labels(labels)
            .annotations(
                k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
            .build();

    OMJob.OMJobPodSpec exitHandlerSpec =
        OMJob.OMJobPodSpec.builder()
            .image(k8sConfig.getIngestionImage())
            .imagePullPolicy(k8sConfig.getImagePullPolicy())
            .command(List.of(PYTHON_MAIN_PY, EXIT_HANDLER_PY))
            .env(exitEnv)
            .resources(
                new V1ResourceRequirements()
                    .requests(Map.of("cpu", new Quantity("100m"), "memory", new Quantity("256Mi")))
                    .limits(Map.of("cpu", new Quantity("500m"), "memory", new Quantity("512Mi"))))
            .serviceAccountName(k8sConfig.getServiceAccountName())
            .nodeSelector(
                k8sConfig.getNodeSelector().isEmpty() ? null : k8sConfig.getNodeSelector())
            .tolerations(k8sConfig.getTolerations().isEmpty() ? null : k8sConfig.getTolerations())
            .securityContext(buildPodSecurityContext())
            .labels(labels)
            .annotations(
                k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
            .build();

    return OMJob.OMJobSpec.builder()
        .mainPodSpec(mainPodSpec)
        .exitHandlerSpec(exitHandlerSpec)
        .ttlSecondsAfterFinished(k8sConfig.getTtlSecondsAfterFinished())
        .build();
  }

  private V1Job buildJob(IngestionPipeline pipeline, String runId) {
    return new V1Job()
        .metadata(
            new V1ObjectMeta()
                .name(ingestionRunName(pipeline, runId))
                .namespace(k8sConfig.getNamespace())
                .labels(buildLabels(pipeline, runId))
                .annotations(podAnnotations()))
        .spec(buildJobSpec(pipeline, runId));
  }

  /** The name of a one-off ingestion run's Job or OMJob, and of the Secret holding its config. */
  private String ingestionRunName(IngestionPipeline pipeline, String runId) {
    return buildKubernetesName(JOB_PREFIX, pipeline.getName(), "-" + runId.substring(0, 8));
  }

  private V1JobSpec buildJobSpec(IngestionPipeline pipeline, String runId) {

    return new V1JobSpec()
        .suspend(true)
        .backoffLimit(k8sConfig.getBackoffLimit())
        .activeDeadlineSeconds(k8sConfig.getActiveDeadlineSeconds())
        .ttlSecondsAfterFinished(k8sConfig.getTtlSecondsAfterFinished())
        .template(
            new V1PodTemplateSpec()
                .metadata(
                    new V1ObjectMeta()
                        .labels(buildLabels(pipeline, runId))
                        .annotations(
                            k8sConfig.getPodAnnotations().isEmpty()
                                ? null
                                : k8sConfig.getPodAnnotations()))
                .spec(
                    new V1PodSpec()
                        .volumes(nullIfEmpty(k8sConfig.getExtraVolumes()))
                        .serviceAccountName(k8sConfig.getServiceAccountName())
                        .restartPolicy(RESTART_POLICY_NEVER)
                        .terminationGracePeriodSeconds(60L) // Give exit handler more time
                        .imagePullSecrets(
                            k8sConfig.getImagePullSecrets().isEmpty()
                                ? null
                                : k8sConfig.getImagePullSecrets())
                        .nodeSelector(
                            k8sConfig.getNodeSelector().isEmpty()
                                ? null
                                : k8sConfig.getNodeSelector())
                        .tolerations(
                            k8sConfig.getTolerations().isEmpty()
                                ? null
                                : k8sConfig.getTolerations())
                        .securityContext(buildPodSecurityContext())
                        .containers(
                            List.of(
                                new V1Container()
                                    .volumeMounts(nullIfEmpty(k8sConfig.getExtraVolumeMounts()))
                                    .name(CONTAINER_NAME_INGESTION)
                                    .image(k8sConfig.getIngestionImage())
                                    .imagePullPolicy(k8sConfig.getImagePullPolicy())
                                    .command(List.of(PYTHON_MAIN_PY, MAIN_PY))
                                    .env(buildEnvVars(pipeline, runId))
                                    .securityContext(buildContainerSecurityContext())
                                    .resources(
                                        new V1ResourceRequirements()
                                            .requests(k8sConfig.getResourceRequests())
                                            .limits(k8sConfig.getResourceLimits()))))));
  }

  /**
   * Build OMJob custom resource for guaranteed exit handler execution.
   * Creates separate pod specs for main ingestion and exit handler execution.
   */
  private OMJob buildOMJob(IngestionPipeline pipeline, String runId) {
    return OMJob.builder()
        .apiVersion(OMJOB_GROUP + "/" + OMJOB_VERSION)
        .kind(OMJOB_KIND)
        .metadata(
            OMJob.OMJobMetadata.builder()
                .name(ingestionRunName(pipeline, runId))
                .namespace(k8sConfig.getNamespace())
                .labels(buildLabels(pipeline, runId))
                .annotations(
                    k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
                .build())
        .spec(
            buildIngestionOMJobSpec(
                buildEnvVars(pipeline, runId),
                buildExitHandlerEnvVars(pipeline, runId),
                buildLabels(pipeline, runId)))
        .build();
  }

  private static <T> List<T> nullIfEmpty(final List<T> values) {
    return nullOrEmpty(values) ? null : values;
  }

  private V1PodSecurityContext buildPodSecurityContext() {
    V1PodSecurityContext context = new V1PodSecurityContext();
    if (k8sConfig.isRunAsNonRoot()) {
      context.setRunAsNonRoot(true);
    }
    if (k8sConfig.getRunAsUser() != null) {
      context.setRunAsUser(k8sConfig.getRunAsUser());
    }
    if (k8sConfig.getRunAsGroup() != null) {
      context.setRunAsGroup(k8sConfig.getRunAsGroup());
    }
    if (k8sConfig.getFsGroup() != null) {
      context.setFsGroup(k8sConfig.getFsGroup());
    }
    context.setSeccompProfile(k8sConfig.getSeccomp());
    return context;
  }

  private V1SecurityContext buildContainerSecurityContext() {
    return new V1SecurityContext()
        .runAsNonRoot(k8sConfig.isRunAsNonRoot())
        .runAsUser(k8sConfig.getRunAsUser())
        .allowPrivilegeEscalation(false)
        .seccompProfile(k8sConfig.getSeccomp())
        .readOnlyRootFilesystem(false) // Ingestion may need to write temp files
        .capabilities(new V1Capabilities().drop(List.of("ALL")));
  }

  /** The main pod's env for a one-off run; it reads the config from the run's Secret. */
  @VisibleForTesting
  List<V1EnvVar> buildEnvVars(IngestionPipeline pipeline, String runId) {
    return buildCommonIngestionEnvVars(pipeline, runId);
  }

  /**
   * Build environment variables for the exit handler pod.
   * The exit handler needs minimal environment to update pipeline status.
   */
  @VisibleForTesting
  List<V1EnvVar> buildExitHandlerEnvVars(IngestionPipeline pipeline, String runId) {
    return new ArrayList<>(buildCommonIngestionEnvVars(pipeline, runId));
  }

  private List<V1EnvVar> buildCommonIngestionEnvVars(IngestionPipeline pipeline, String runId) {
    String runName = ingestionRunName(pipeline, runId);
    List<V1EnvVar> envVars = new ArrayList<>();

    envVars.add(
        new V1EnvVar().name(ENV_PIPELINE_TYPE).value(pipeline.getPipelineType().toString()));
    envVars.add(new V1EnvVar().name(ENV_PIPELINE_RUN_ID).value(runId));
    envVars.add(
        new V1EnvVar().name(ENV_INGESTION_PIPELINE_FQN).value(pipeline.getFullyQualifiedName()));
    envVars.add(configFromSecret(runName));
    envVars.add(new V1EnvVar().name(ENV_JOB_NAME).value(runName));
    envVars.add(new V1EnvVar().name(ENV_NAMESPACE).value(k8sConfig.getNamespace()));

    addExtraEnvVars(envVars);

    return envVars;
  }

  private void addExtraEnvVars(List<V1EnvVar> envVars) {
    if (k8sConfig.getExtraEnvVars() == null || k8sConfig.getExtraEnvVars().isEmpty()) {
      return;
    }
    k8sConfig
        .getExtraEnvVars()
        .forEach((key, value) -> envVars.add(new V1EnvVar().name(key).value(value)));
  }

  private String buildWorkflowConfigWithOverrides(
      IngestionPipeline pipeline,
      ServiceEntityInterface service,
      Map<String, Object> configOverride) {
    try {
      // Ensure the pipeline has proper OpenMetadataServerConnection configured
      ensureServerConnectionConfigured(pipeline);
      // Use WorkflowConfigBuilder with the configOverride parameter
      return WorkflowConfigBuilder.buildIngestionStringYaml(pipeline, service, configOverride);
    } catch (Exception e) {
      LOG.error("Failed to build workflow config with overrides: {}", e.getMessage(), e);
      throw new IngestionPipelineDeploymentException(
          WORKFLOW_CONFIG_BUILD_WITH_OVERRIDES_FAILED + ": " + e.getMessage());
    }
  }

  private V1Job buildAutomationJob(String runId, String jobName) {
    Map<String, String> labels = buildAutomationLabels(runId);
    List<V1EnvVar> envVars = new ArrayList<>();
    envVars.add(configFromSecret(jobName));
    addExtraEnvVars(envVars);

    return new V1Job()
        .metadata(
            new V1ObjectMeta()
                .name(jobName)
                .namespace(k8sConfig.getNamespace())
                .labels(labels)
                .annotations(podAnnotations()))
        .spec(
            new V1JobSpec()
                .suspend(true)
                .backoffLimit(k8sConfig.getBackoffLimit())
                .activeDeadlineSeconds(k8sConfig.getActiveDeadlineSeconds())
                .ttlSecondsAfterFinished(k8sConfig.getTtlSecondsAfterFinished())
                .template(
                    new V1PodTemplateSpec()
                        .metadata(new V1ObjectMeta().labels(labels).annotations(podAnnotations()))
                        .spec(
                            new V1PodSpec()
                                .volumes(nullIfEmpty(k8sConfig.getExtraVolumes()))
                                .serviceAccountName(k8sConfig.getServiceAccountName())
                                .restartPolicy(RESTART_POLICY_NEVER)
                                .securityContext(buildPodSecurityContext())
                                .imagePullSecrets(
                                    k8sConfig.getImagePullSecrets().isEmpty()
                                        ? null
                                        : k8sConfig.getImagePullSecrets())
                                .containers(
                                    List.of(
                                        new V1Container()
                                            .volumeMounts(
                                                nullIfEmpty(k8sConfig.getExtraVolumeMounts()))
                                            .name(CONTAINER_NAME_AUTOMATION)
                                            .image(k8sConfig.getIngestionImage())
                                            .imagePullPolicy(k8sConfig.getImagePullPolicy())
                                            .command(List.of(PYTHON_MAIN_PY, RUN_AUTOMATION_PY))
                                            .env(envVars)
                                            .securityContext(buildContainerSecurityContext())
                                            .resources(
                                                new V1ResourceRequirements()
                                                    .requests(k8sConfig.getResourceRequests())
                                                    .limits(k8sConfig.getResourceLimits())))))));
  }

  private V1Job buildApplicationJob(App application, String runId, String jobName) {
    Map<String, String> labels = buildApplicationLabels(application, runId);
    List<V1EnvVar> envVars = new ArrayList<>();
    envVars.add(configFromSecret(jobName));
    addExtraEnvVars(envVars);

    return new V1Job()
        .metadata(
            new V1ObjectMeta()
                .name(jobName)
                .namespace(k8sConfig.getNamespace())
                .labels(labels)
                .annotations(podAnnotations()))
        .spec(
            new V1JobSpec()
                .suspend(true)
                .backoffLimit(k8sConfig.getBackoffLimit())
                .activeDeadlineSeconds(k8sConfig.getActiveDeadlineSeconds())
                .ttlSecondsAfterFinished(k8sConfig.getTtlSecondsAfterFinished())
                .template(
                    new V1PodTemplateSpec()
                        .metadata(new V1ObjectMeta().labels(labels).annotations(podAnnotations()))
                        .spec(
                            new V1PodSpec()
                                .serviceAccountName(k8sConfig.getServiceAccountName())
                                .restartPolicy(RESTART_POLICY_NEVER)
                                .securityContext(buildPodSecurityContext())
                                .imagePullSecrets(
                                    k8sConfig.getImagePullSecrets().isEmpty()
                                        ? null
                                        : k8sConfig.getImagePullSecrets())
                                .containers(
                                    List.of(
                                        new V1Container()
                                            .name(CONTAINER_NAME_APPLICATION)
                                            .image(k8sConfig.getIngestionImage())
                                            .imagePullPolicy(k8sConfig.getImagePullPolicy())
                                            .command(
                                                List.of(
                                                    PYTHON_MAIN_PY,
                                                    APPLICATIONS_RUNNER,
                                                    APPLICATIONS_RUNNER_MODULE))
                                            .env(envVars)
                                            .securityContext(buildContainerSecurityContext())
                                            .resources(
                                                new V1ResourceRequirements()
                                                    .requests(k8sConfig.getResourceRequests())
                                                    .limits(k8sConfig.getResourceLimits())))))));
  }

  private OMJob buildApplicationOMJob(App application, String runId, String jobName) {
    Map<String, String> labels = buildApplicationLabels(application, runId);

    List<V1EnvVar> envVars = new ArrayList<>();
    envVars.add(configFromSecret(jobName));
    addExtraEnvVars(envVars);

    OMJob.OMJobPodSpec mainPodSpec =
        OMJob.OMJobPodSpec.builder()
            .image(k8sConfig.getIngestionImage())
            .imagePullPolicy(k8sConfig.getImagePullPolicy())
            .imagePullSecrets(
                k8sConfig.getImagePullSecrets().isEmpty() ? null : k8sConfig.getImagePullSecrets())
            .serviceAccountName(k8sConfig.getServiceAccountName())
            .command(List.of(PYTHON_MAIN_PY, APPLICATIONS_RUNNER, APPLICATIONS_RUNNER_MODULE))
            .env(envVars)
            .resources(
                new V1ResourceRequirements()
                    .requests(k8sConfig.getResourceRequests())
                    .limits(k8sConfig.getResourceLimits()))
            .nodeSelector(
                k8sConfig.getNodeSelector().isEmpty() ? null : k8sConfig.getNodeSelector())
            .tolerations(k8sConfig.getTolerations().isEmpty() ? null : k8sConfig.getTolerations())
            .securityContext(buildPodSecurityContext())
            .labels(labels)
            .annotations(
                k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
            .build();

    OMJob.OMJobPodSpec exitHandlerSpec =
        OMJob.OMJobPodSpec.builder()
            .image(k8sConfig.getIngestionImage())
            .imagePullPolicy(k8sConfig.getImagePullPolicy())
            .command(List.of("sh", "-c", "exit 0"))
            .resources(
                new V1ResourceRequirements()
                    .requests(Map.of("cpu", new Quantity("100m"), "memory", new Quantity("256Mi")))
                    .limits(Map.of("cpu", new Quantity("500m"), "memory", new Quantity("512Mi"))))
            .serviceAccountName(k8sConfig.getServiceAccountName())
            .nodeSelector(
                k8sConfig.getNodeSelector().isEmpty() ? null : k8sConfig.getNodeSelector())
            .tolerations(k8sConfig.getTolerations().isEmpty() ? null : k8sConfig.getTolerations())
            .securityContext(buildPodSecurityContext())
            .labels(labels)
            .annotations(
                k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
            .build();

    OMJob.OMJobSpec omJobSpec =
        OMJob.OMJobSpec.builder()
            .mainPodSpec(mainPodSpec)
            .exitHandlerSpec(exitHandlerSpec)
            .ttlSecondsAfterFinished(k8sConfig.getTtlSecondsAfterFinished())
            .build();

    return OMJob.builder()
        .apiVersion(OMJOB_GROUP + "/" + OMJOB_VERSION)
        .kind(OMJOB_KIND)
        .metadata(
            OMJob.OMJobMetadata.builder()
                .name(jobName)
                .namespace(k8sConfig.getNamespace())
                .labels(labels)
                .annotations(
                    k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations())
                .build())
        .spec(omJobSpec)
        .build();
  }

  private Map<String, String> buildApplicationLabels(App application, String runId) {
    Map<String, String> labels = new HashMap<>(k8sConfig.getPodLabels());
    labels.put(LABEL_APP, LABEL_VALUE_OPENMETADATA);
    labels.put(LABEL_COMPONENT, LABEL_VALUE_APPLICATION);
    labels.put(LABEL_MANAGED_BY, LABEL_VALUE_OPENMETADATA);
    labels.put(LABEL_APP_NAME, sanitizeName(application.getName()));
    labels.put(LABEL_RUN_ID, runId);
    return labels;
  }

  private Map<String, String> buildAutomationLabels(String runId) {
    Map<String, String> labels = new HashMap<>(k8sConfig.getPodLabels());
    labels.put(LABEL_APP, LABEL_VALUE_OPENMETADATA);
    labels.put(LABEL_COMPONENT, LABEL_VALUE_AUTOMATION);
    labels.put(LABEL_MANAGED_BY, LABEL_VALUE_OPENMETADATA);
    labels.put(LABEL_RUN_ID, runId);
    return labels;
  }

  private Map<String, String> podAnnotations() {
    return k8sConfig.getPodAnnotations().isEmpty() ? null : k8sConfig.getPodAnnotations();
  }

  private String buildWorkflowConfig(IngestionPipeline pipeline, ServiceEntityInterface service) {
    try {
      // Ensure the pipeline has proper OpenMetadataServerConnection configured
      ensureServerConnectionConfigured(pipeline);
      return WorkflowConfigBuilder.buildIngestionStringYaml(pipeline, service, null);
    } catch (Exception e) {
      LOG.error(
          "Failed to build workflow config using WorkflowConfigBuilder: {}", e.getMessage(), e);
      throw new IngestionPipelineDeploymentException(
          WORKFLOW_CONFIG_BUILD_FAILED + ": " + e.getMessage());
    }
  }

  /**
   * Ensures that the IngestionPipeline has a properly configured
   * OpenMetadataServerConnection
   * with security configuration. This is critical for the Python ingestion to
   * authenticate.
   *
   * If the pipeline doesn't have a server connection configured, this method will
   * create one
   * based on the client configuration. This ensures backward compatibility and
   * proper
   * authentication even when the service layer doesn't set the connection.
   */
  private void ensureServerConnectionConfigured(IngestionPipeline pipeline) {
    if (pipeline.getOpenMetadataServerConnection() == null) {
      LOG.warn(PIPELINE_MISSING_CONNECTION_WARNING, pipeline.getName());

      // For unit tests, we don't require actual JWT token retrieval
      // Skip server connection configuration if skipInit is true
      if (k8sConfig.isSkipInit()) {
        LOG.debug(SKIP_CONNECTION_CONFIG_DEBUG);
        return;
      }

      // Create a default server connection based on client configuration
      // This ensures the pipeline can authenticate with the OpenMetadata server
      org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection
          serverConnection = createDefaultServerConnection();

      pipeline.setOpenMetadataServerConnection(serverConnection);
      LOG.info(DEFAULT_CONNECTION_INFO, pipeline.getName(), serverConnection.getHostPort());
      return;
    }

    if (pipeline.getOpenMetadataServerConnection().getSecurityConfig() == null) {
      LOG.error(PIPELINE_MISSING_SECURITY_CONFIG_ERROR, pipeline.getName());
      throw new IllegalStateException(PIPELINE_CONNECTION_STATE_ERROR);
    }

    LOG.debug(PIPELINE_PROPER_CONNECTION_DEBUG, pipeline.getName());
  }

  /**
   * Creates a default OpenMetadataConnection based on the client configuration.
   * This is used when the pipeline doesn't have a server connection configured.
   * This includes retrieving the ingestion bot token for authentication.
   *
   * @return A properly configured OpenMetadataConnection with ingestion bot
   *         authentication
   */
  private org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection
      createDefaultServerConnection() {
    String jwtToken = getIngestionBotToken();
    if (jwtToken == null) {
      throw new IllegalStateException(FAILED_TO_RETRIEVE_BOT_TOKEN_STATE_ERROR);
    }

    LOG.info(RETRIEVED_BOT_TOKEN_INFO);

    return new org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection()
        .withHostPort(metadataApiEndpoint)
        .withAuthProvider(
            org.openmetadata.schema.services.connections.metadata.AuthProvider.OPENMETADATA)
        .withSecurityConfig(
            new org.openmetadata.schema.security.client.OpenMetadataJWTClientConfig()
                .withJwtToken(jwtToken))
        .withVerifySSL(verifySSL)
        .withSslConfig(sslConfig)
        .withSecretsManagerLoader(
            org.openmetadata.schema.security.secrets.SecretsManagerClientLoader.NOOP)
        .withSecretsManagerProvider(
            org.openmetadata.schema.security.secrets.SecretsManagerProvider.DB);
  }

  /**
   * Retrieves the JWT token for the ingestion-bot user.
   * This follows the same pattern as
   * OpenMetadataOperations.getIngestionBotToken().
   *
   * @return The JWT token string, or null if not available
   */
  private String getIngestionBotToken() {
    try {
      // Use the same pattern as OpenMetadataOperations
      org.openmetadata.service.jdbi3.BotRepository botRepository =
          (org.openmetadata.service.jdbi3.BotRepository)
              org.openmetadata.service.Entity.getEntityRepository(
                  org.openmetadata.service.Entity.BOT);
      org.openmetadata.service.jdbi3.UserRepository userRepository =
          (org.openmetadata.service.jdbi3.UserRepository)
              org.openmetadata.service.Entity.getEntityRepository(
                  org.openmetadata.service.Entity.USER);

      // First get the bot entity
      org.openmetadata.schema.entity.Bot bot =
          botRepository.getByName(
              null,
              org.openmetadata.service.Entity.INGESTION_BOT_NAME,
              new org.openmetadata.service.util.EntityUtil.Fields(java.util.Set.of()));
      if (bot == null || bot.getBotUser() == null) {
        LOG.error(INGESTION_BOT_NOT_FOUND_ERROR);
        return null;
      }

      // Get the bot user with authentication mechanism
      org.openmetadata.schema.entity.teams.User botUser =
          userRepository.getByName(
              null,
              bot.getBotUser().getFullyQualifiedName(),
              new org.openmetadata.service.util.EntityUtil.Fields(
                  java.util.Set.of("authenticationMechanism")));

      if (botUser == null || botUser.getAuthenticationMechanism() == null) {
        LOG.error(BOT_USER_NOT_FOUND_ERROR);
        return null;
      }

      // Extract JWT token from authentication mechanism
      org.openmetadata.schema.entity.teams.AuthenticationMechanism authMechanism =
          botUser.getAuthenticationMechanism();
      if (authMechanism.getAuthType()
          != org.openmetadata.schema.entity.teams.AuthenticationMechanism.AuthType.JWT) {
        LOG.error(BOT_AUTH_NOT_JWT_ERROR, authMechanism.getAuthType());
        return null;
      }

      org.openmetadata.schema.auth.JWTAuthMechanism jwtAuth =
          org.openmetadata.schema.utils.JsonUtils.convertValue(
              authMechanism.getConfig(), org.openmetadata.schema.auth.JWTAuthMechanism.class);
      org.openmetadata.service.secrets.SecretsManager secretsManager =
          org.openmetadata.service.secrets.SecretsManagerFactory.getSecretsManager();
      if (secretsManager != null) {
        secretsManager.decryptJWTAuthMechanism(jwtAuth);
        String token = jwtAuth.getJWTToken();
        if (secretsManager.isSecret(token)) {
          return secretsManager.getSecretValue(token);
        }
      }
      return jwtAuth.getJWTToken();

    } catch (Exception e) {
      LOG.error(FAILED_TO_RETRIEVE_BOT_TOKEN_ERROR, e);
      return null;
    }
  }

  private Map<String, String> buildLabels(IngestionPipeline pipeline, String runId) {
    // Configured labels go first so they can never shadow the labels used in selectors.
    // ADR:2026-10-27-pod-labels-and-annotations-cover-every-spawned-resource
    Map<String, String> labels = new HashMap<>(k8sConfig.getPodLabels());
    labels.put(LABEL_APP, LABEL_VALUE_OPENMETADATA);
    labels.put(LABEL_COMPONENT, LABEL_VALUE_INGESTION);
    labels.put(LABEL_MANAGED_BY, LABEL_VALUE_OPENMETADATA);
    labels.put(LABEL_PIPELINE, sanitizeName(pipeline.getName()));
    labels.put(LABEL_PIPELINE_TYPE, pipeline.getPipelineType().toString().toLowerCase());

    if (runId != null && !SCHEDULED_RUN_ID.equals(runId)) {
      labels.put(LABEL_RUN_ID, runId);
    }

    return labels;
  }

  /**
   * Create or update a Secret with optimistic locking.
   *
   * @return true if a new resource was created, false if updated
   */
  private boolean createOrUpdateSecret(V1Secret secret) throws ApiException {
    String name = secret.getMetadata().getName();
    try {
      V1Secret existing = coreApi.readNamespacedSecret(name, k8sConfig.getNamespace()).execute();
      // Use resourceVersion for optimistic locking
      secret.getMetadata().setResourceVersion(existing.getMetadata().getResourceVersion());
      coreApi.replaceNamespacedSecret(name, k8sConfig.getNamespace(), secret).execute();
      LOG.debug("Updated Secret: {}", name);
      return false;
    } catch (ApiException e) {
      if (e.getCode() == 404) {
        coreApi.createNamespacedSecret(k8sConfig.getNamespace(), secret).execute();
        LOG.debug("Created Secret: {}", name);
        return true;
      } else {
        throw e;
      }
    }
  }

  /**
   * Create or update a CronJob with optimistic locking.
   *
   * @return true if a new resource was created, false if updated
   */
  private boolean createOrUpdateCronJob(V1CronJob cronJob) throws ApiException {
    String name = cronJob.getMetadata().getName();
    try {
      V1CronJob existing = batchApi.readNamespacedCronJob(name, k8sConfig.getNamespace()).execute();
      // Use resourceVersion for optimistic locking
      cronJob.getMetadata().setResourceVersion(existing.getMetadata().getResourceVersion());
      batchApi.replaceNamespacedCronJob(name, k8sConfig.getNamespace(), cronJob).execute();
      LOG.debug("Updated CronJob: {}", name);
      return false;
    } catch (ApiException e) {
      if (e.getCode() == 404) {
        batchApi.createNamespacedCronJob(k8sConfig.getNamespace(), cronJob).execute();
        LOG.debug("Created CronJob: {}", name);
        return true;
      } else {
        throw e;
      }
    }
  }

  private boolean createOrUpdateCronOMJob(CronOMJob cronOMJob) throws ApiException {
    String name = cronOMJob.getMetadata().getName();
    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> existing =
          (Map<String, Object>)
              customObjectsApi
                  .getNamespacedCustomObject(
                      OMJOB_GROUP, OMJOB_VERSION, k8sConfig.getNamespace(), CRONOMJOB_PLURAL, name)
                  .execute();
      @SuppressWarnings("unchecked")
      Map<String, Object> metadata = (Map<String, Object>) existing.get("metadata");
      if (metadata != null && metadata.get("resourceVersion") != null) {
        cronOMJob.getMetadata().setResourceVersion(metadata.get("resourceVersion").toString());
      }
      customObjectsApi
          .replaceNamespacedCustomObject(
              OMJOB_GROUP,
              OMJOB_VERSION,
              k8sConfig.getNamespace(),
              CRONOMJOB_PLURAL,
              name,
              cronOMJob.toMap())
          .execute();
      LOG.debug("Updated CronOMJob: {}", name);
      return false;
    } catch (ApiException e) {
      if (e.getCode() == 404) {
        customObjectsApi
            .createNamespacedCustomObject(
                OMJOB_GROUP,
                OMJOB_VERSION,
                k8sConfig.getNamespace(),
                CRONOMJOB_PLURAL,
                cronOMJob.toMap())
            .execute();
        LOG.debug("Created CronOMJob: {}", name);
        return true;
      }
      throw e;
    }
  }

  private void deleteJobsForPipeline(String pipelineName) throws ApiException {
    String labelSelector = LABEL_PIPELINE + "=" + pipelineName;
    V1JobList jobs =
        batchApi.listNamespacedJob(k8sConfig.getNamespace()).labelSelector(labelSelector).execute();

    for (V1Job job : jobs.getItems()) {
      String jobName = job.getMetadata().getName();
      batchApi
          .deleteNamespacedJob(jobName, k8sConfig.getNamespace())
          .propagationPolicy(PROPAGATION_POLICY_BACKGROUND)
          .execute();
      LOG.debug("Deleted Job: {}", jobName);
    }
  }

  @SuppressWarnings("unchecked")
  private void deleteOMJobsForPipeline(String pipelineName) throws ApiException {
    Map<String, Object> omJobs =
        (Map<String, Object>)
            customObjectsApi
                .listNamespacedCustomObject(
                    OMJOB_GROUP, OMJOB_VERSION, k8sConfig.getNamespace(), OMJOB_PLURAL)
                .labelSelector(LABEL_PIPELINE + "=" + pipelineName)
                .execute();
    for (String omJobName : customObjectNames(omJobs)) {
      deleteOMJobIfExists(omJobName);
    }
  }

  @SuppressWarnings("unchecked")
  private static List<String> customObjectNames(Map<String, Object> list) {
    List<Map<String, Object>> items = (List<Map<String, Object>>) list.get("items");
    return items == null
        ? List.of()
        : items.stream()
            .map(item -> (Map<String, Object>) item.get("metadata"))
            .filter(Objects::nonNull)
            .map(metadata -> (String) metadata.get("name"))
            .filter(name -> name != null && !name.isEmpty())
            .toList();
  }

  private void deleteOMJobIfExists(String name) throws ApiException {
    try {
      customObjectsApi
          .deleteNamespacedCustomObject(
              OMJOB_GROUP, OMJOB_VERSION, k8sConfig.getNamespace(), OMJOB_PLURAL, name)
          .propagationPolicy(PROPAGATION_POLICY_BACKGROUND)
          .execute();
      LOG.debug("Deleted OMJob: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
    }
  }

  private void deleteJobIfExists(String name) throws ApiException {
    try {
      batchApi
          .deleteNamespacedJob(name, k8sConfig.getNamespace())
          .propagationPolicy(PROPAGATION_POLICY_BACKGROUND)
          .execute();
      LOG.debug("Deleted Job: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
    }
  }

  private void deleteCronJobIfExists(String name) throws ApiException {
    try {
      batchApi.deleteNamespacedCronJob(name, k8sConfig.getNamespace()).execute();
      LOG.debug("Deleted CronJob: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
    }
  }

  private void deleteCronOMJobIfExists(String name) throws ApiException {
    try {
      customObjectsApi
          .deleteNamespacedCustomObject(
              OMJOB_GROUP, OMJOB_VERSION, k8sConfig.getNamespace(), CRONOMJOB_PLURAL, name)
          .execute();
      LOG.debug("Deleted CronOMJob: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
    }
  }

  private void deleteSecretIfExists(String name) throws ApiException {
    try {
      coreApi.deleteNamespacedSecret(name, k8sConfig.getNamespace()).execute();
      LOG.debug("Deleted Secret: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
    }
  }

  private void deleteConfigMapIfExists(String name) throws ApiException {
    try {
      coreApi.deleteNamespacedConfigMap(name, k8sConfig.getNamespace()).execute();
      LOG.debug("Deleted ConfigMap: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
    }
  }

  /**
   * Deletes the ConfigMap earlier releases kept the config in. A run those releases started reads
   * it each time one of its pods starts (a retry, an exit handler), so it stays while an
   * unfinished run of the pipeline references it, for the next deploy or the pipeline's deletion.
   * Runs are listed only while the ConfigMap exists, and runs that cannot be read count as using
   * it. A cleanup that fails is logged and never fails the deploy.
   */
  private void deleteEarlierReleaseConfigMap(IngestionPipeline pipeline) {
    String configMapName = buildKubernetesName(CONFIG_MAP_PREFIX, pipeline.getName());
    try {
      boolean exists = configMapExists(configMapName);
      boolean inUse = exists && isReadByUnfinishedRun(pipeline, configMapName);
      if (inUse) {
        LOG.info("Keeping ConfigMap {} until the runs reading it end", configMapName);
      }
      if (exists && !inUse) {
        deleteConfigMapIfExists(configMapName);
      }
    } catch (ApiException e) {
      LOG.warn("Could not delete ConfigMap {}: {}", configMapName, parseK8sErrorMessage(e));
    }
  }

  private boolean configMapExists(String name) throws ApiException {
    boolean exists = true;
    try {
      coreApi.readNamespacedConfigMap(name, k8sConfig.getNamespace()).execute();
    } catch (ApiException e) {
      if (e.getCode() != 404) {
        throw e;
      }
      exists = false;
    }
    return exists;
  }

  private static final Set<Integer> OMJOBS_ABSENT_OR_HIDDEN = Set.of(403, 404);

  private boolean isReadByUnfinishedRun(IngestionPipeline pipeline, String configMapName)
      throws ApiException {
    String pipelineLabel = LABEL_PIPELINE + "=" + sanitizeName(pipeline.getName());
    boolean inUse = true;
    try {
      inUse =
          useOMJobOperator
              ? isReadByUnfinishedOMJob(pipelineLabel, configMapName)
              : isReadByUnfinishedJob(pipelineLabel, configMapName);
    } catch (IOException e) {
      LOG.warn("Could not read the runs using ConfigMap {}: {}", configMapName, e.getMessage());
    }
    return inUse || isReadByUnfinishedRunOfTheOtherKind(pipelineLabel, configMapName);
  }

  /**
   * Whether a run of the kind this server does not start reads the ConfigMap: an upgrade may also
   * switch between Jobs and OMJobs, and the earlier release's runs keep running. Runs that cannot
   * be listed count as using it, as for the server's own kind.
   */
  private boolean isReadByUnfinishedRunOfTheOtherKind(String pipelineLabel, String configMapName) {
    boolean inUse = true;
    try {
      inUse =
          useOMJobOperator
              ? isReadByUnfinishedJob(pipelineLabel, configMapName)
              : isReadByUnfinishedOMJobIfServed(pipelineLabel, configMapName);
    } catch (IOException e) {
      LOG.warn("Could not read the runs using ConfigMap {}: {}", configMapName, e.getMessage());
    }
    return inUse;
  }

  /**
   * {@link #isReadByUnfinishedOMJob}, for a server that starts Jobs: a cluster without the OMJob
   * resource (404), or a server not allowed to list OMJobs (403), has none it could have started.
   */
  private boolean isReadByUnfinishedOMJobIfServed(String pipelineLabel, String configMapName) {
    boolean inUse = true;
    try {
      inUse = isReadByUnfinishedOMJob(pipelineLabel, configMapName);
    } catch (ApiException e) {
      inUse = !OMJOBS_ABSENT_OR_HIDDEN.contains(e.getCode());
      LOG.debug("Could not list the OMJobs reading ConfigMap {}", configMapName, e);
    }
    return inUse;
  }

  private boolean isReadByUnfinishedJob(String pipelineLabel, String configMapName)
      throws IOException {
    JsonNode jobs =
        POD_SUMMARY_MAPPER
            .readTree(fetchRaw(JOBS_PATH, LABEL_SELECTOR_PARAM, pipelineLabel, JSON_ACCEPT))
            .path("items");
    boolean inUse = false;
    for (JsonNode job : jobs) {
      inUse = inUse || (!isJobFinished(job) && readsConfigMap(job, configMapName));
    }
    return inUse;
  }

  private static boolean isJobFinished(JsonNode job) {
    boolean finished = false;
    for (JsonNode condition : job.path("status").path("conditions")) {
      finished =
          finished
              || (JOB_FINISHED_CONDITIONS.contains(condition.path("type").asText())
                  && CONDITION_TRUE.equals(condition.path("status").asText()));
    }
    return finished;
  }

  private boolean isReadByUnfinishedOMJob(String pipelineLabel, String configMapName)
      throws ApiException {
    Object omJobs =
        customObjectsApi
            .listNamespacedCustomObject(
                OMJOB_GROUP, OMJOB_VERSION, k8sConfig.getNamespace(), OMJOB_PLURAL)
            .labelSelector(pipelineLabel)
            .execute();
    boolean inUse = false;
    for (JsonNode omJob : POD_SUMMARY_MAPPER.valueToTree(omJobs).path("items")) {
      String phase = omJob.path("status").path("phase").asText();
      inUse =
          inUse || (!OMJOB_TERMINAL_PHASES.contains(phase) && readsConfigMap(omJob, configMapName));
    }
    return inUse;
  }

  /** Whether any env var in the run's spec is read from the named ConfigMap. */
  private static boolean readsConfigMap(JsonNode run, String configMapName) {
    return run.path("spec").findValues(CONFIG_MAP_KEY_REF).stream()
        .anyMatch(reference -> configMapName.equals(reference.path("name").asText()));
  }

  /**
   * The Secrets of the pipeline's one-off runs that outlived them, such as one left unowned when a
   * run failed to start and its cleanup failed too.
   */
  private void deleteRunSecretsForPipeline(String pipelineName) throws ApiException {
    V1SecretList secrets =
        coreApi
            .listNamespacedSecret(k8sConfig.getNamespace())
            .labelSelector(LABEL_PIPELINE + "=" + pipelineName)
            .execute();
    for (V1Secret secret : secrets.getItems()) {
      deleteSecretIfExists(secret.getMetadata().getName());
    }
  }

  private boolean isJobActive(V1Job job) {
    return job.getStatus() != null
        && job.getStatus().getActive() != null
        && job.getStatus().getActive() > 0;
  }

  private boolean hasSchedule(IngestionPipeline pipeline) {
    return pipeline.getAirflowConfig() != null
        && StringUtils.isNotBlank(pipeline.getAirflowConfig().getScheduleInterval());
  }

  private String convertToCronSchedule(String airflowSchedule) {
    if (airflowSchedule == null) {
      return DEFAULT_CRON_SCHEDULE;
    }

    return switch (airflowSchedule.toLowerCase()) {
      case "@hourly" -> "0 * * * *";
      case "@daily", "@midnight" -> "0 0 * * *";
      case "@weekly" -> "0 0 * * 0";
      case "@monthly" -> "0 0 1 * *";
      case "@yearly", "@annually" -> "0 0 1 1 *";
      default -> airflowSchedule;
    };
  }

  String sanitizeName(String name) {
    // K8s names must be lowercase, alphanumeric, or '-'
    // Must start with alphanumeric, max 63 chars
    String sanitized =
        name.toLowerCase()
            .replaceAll("[^a-z0-9-]", "-")
            .replaceAll("-+", "-")
            .replaceAll("^-+|-+$", "");

    if (sanitized.length() > 53) { // Leave room for prefixes
      sanitized = sanitized.substring(0, 53).replaceAll("-+$", "");
    }

    if (!sanitized.matches("^[a-z0-9].*")) {
      sanitized = "p-" + sanitized;
    }

    return sanitized;
  }

  private String buildKubernetesName(String prefix, String name) {
    return buildKubernetesName(prefix, name, "");
  }

  private String buildKubernetesName(String prefix, String name, String suffix) {
    String sanitized = sanitizeName(name);
    int maxBaseLength = KUBERNETES_NAME_MAX_LENGTH - prefix.length() - suffix.length();
    if (maxBaseLength < 1) {
      throw new IllegalArgumentException("Kubernetes name prefix/suffix leaves no room for base");
    }

    if (sanitized.length() > maxBaseLength) {
      sanitized = sanitized.substring(0, maxBaseLength).replaceAll("-+$", "");
    }

    if (sanitized.isEmpty()) {
      sanitized = "p";
    }

    return prefix + sanitized + suffix;
  }

  private String getKubernetesVersion() {
    try {
      io.kubernetes.client.openapi.apis.VersionApi versionApi =
          new io.kubernetes.client.openapi.apis.VersionApi(coreApi.getApiClient());
      return versionApi.getCode().execute().getGitVersion();
    } catch (Exception e) {
      return "kubernetes";
    }
  }

  // Matches the wording io.kubernetes:client-java's generated models use for a
  // field the bundled
  // schema does not know about; the version is pinned in this module's pom.xml.
  // An upgrade that
  // changes this wording needs a matching update here and in the tests that
  // hardcode it.
  private boolean isUnknownFieldDeserializationError(IllegalArgumentException exception) {
    String message = exception.getMessage();
    return message != null && message.contains("is not defined in the `");
  }

  private String getStringParam(Map<String, Object> params, String key, String defaultValue) {
    Object value = params.get(key);
    if (value == null) {
      return defaultValue;
    }
    return value.toString();
  }

  private PipelineServiceClientResponse buildSuccessResponse(String message) {
    return buildResponse(200, message);
  }

  private PipelineServiceClientResponse buildSuccessResponse(
      String message, Map<String, String> details) {
    return new PipelineServiceClientResponse()
        .withCode(200)
        .withReason(message + " - " + JsonUtils.pojoToJson(details))
        .withPlatform(PLATFORM);
  }

  private PipelineServiceClientResponse buildResponse(int code, String message) {
    return new PipelineServiceClientResponse()
        .withCode(code)
        .withReason(message)
        .withPlatform(PLATFORM);
  }

  @VisibleForTesting
  public void setBatchApi(BatchV1Api batchApi) {
    this.batchApi = batchApi;
  }

  @VisibleForTesting
  public void setCoreApi(CoreV1Api coreApi) {
    this.coreApi = coreApi;
  }
}
