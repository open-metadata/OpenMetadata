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

package org.openmetadata.service.clients.pipeline.airflow;

import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyStoreException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.client.utils.URIBuilder;
import org.json.JSONException;
import org.json.JSONObject;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppMarketPlaceDefinition;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.sdk.exception.IngestionRunnerUnavailableException;
import org.openmetadata.sdk.exception.PipelineServiceClientException;
import org.openmetadata.service.clients.pipeline.PipelineServiceClient;
import org.openmetadata.service.exception.IngestionPipelineDeploymentException;
import org.openmetadata.service.util.SSLUtil;

@Slf4j
public class AirflowRESTClient extends PipelineServiceClient {

  private static final String PLATFORM = "Airflow";
  private static final String USERNAME_KEY = "username";
  private static final String PASSWORD_KEY = "password";
  private static final String TIMEOUT_KEY = "timeout";
  private static final String TRUSTSTORE_PATH_KEY = "truststorePath";
  private static final String TRUSTSTORE_PASSWORD_KEY = "truststorePassword";
  private static final String DOCS_LINK =
      "Follow [this guide](https://docs.open-metadata.org/deployment/ingestion/openmetadata) for further details.";

  protected final String username;
  protected final String password;
  protected final URL serviceURL;
  private final Supplier<HttpClient> httpClientFactory;
  private final Object clientLock = new Object();

  /** Never read directly — go through {@link #client()} so a dead client gets replaced. */
  protected volatile HttpClient client;

  private volatile List<String> apiEndpointSegments;
  private static final String DAG_ID = "dag_id";
  private static final String RUN_ID = "run_id";
  private static final String WAS_PAUSED = "wasPaused";
  private static final String CONF = "conf";
  private static final String APP_CONFIG_OVERRIDE = "appConfigOverride";
  private static final String SOURCE_CONFIG_OVERRIDE = "sourceConfigOverride";
  private static final String PIPELINE_RUN_ID = "pipelineRunId";
  private String detectedAirflowVersion = null;
  private final Object detectionLock = new Object();
  private volatile String csrfToken = null;
  private volatile List<String> sessionCookies = null;

  public AirflowRESTClient(PipelineServiceClientConfiguration config) throws KeyStoreException {

    super(config);

    this.setPlatform(PLATFORM);

    Map<String, Object> params =
        config.getParameters() != null && config.getParameters().getAdditionalProperties() != null
            ? config.getParameters().getAdditionalProperties()
            : Collections.emptyMap();
    this.username = getStringParam(params, USERNAME_KEY);
    this.password = getStringParam(params, PASSWORD_KEY);
    if (this.username == null || this.password == null) {
      throw new PipelineServiceClientException(
          "Missing Airflow credentials. Ensure 'username' and 'password' are configured in "
              + "pipelineServiceClientConfiguration.parameters. "
              + DOCS_LINK);
    }
    this.serviceURL = validateServiceURL(config.getApiEndpoint());

    SSLContext sslContext = createAirflowSSLContext(config);
    Duration connectTimeout = Duration.ofSeconds(getIntParam(params, TIMEOUT_KEY, 10));

    this.httpClientFactory =
        () -> {
          HttpClient.Builder clientBuilder =
              HttpClient.newBuilder()
                  .version(HttpClient.Version.HTTP_1_1)
                  .connectTimeout(connectTimeout);
          return sslContext == null
              ? clientBuilder.build()
              : clientBuilder.sslContext(sslContext).build();
        };
    this.client = httpClientFactory.get();

    // Lazy initialization - will detect on first API call
    this.apiEndpointSegments = null;
  }

  /**
   * Returns a live {@link HttpClient}, replacing the cached one when its selector manager has died.
   *
   * <p>A fatal error inside the JDK selector loop terminates that thread for good: every later
   * {@code send} on the same instance fails with {@code IOException: selector manager closed}. The
   * client is held for the lifetime of the process by {@code PipelineServiceClientFactory}, so
   * without this the agent stays UNAVAILABLE until OpenMetadata is restarted, even once Airflow is
   * healthy again.
   */
  protected HttpClient client() {
    HttpClient current = client;
    if (!current.isTerminated()) {
      return current;
    }
    synchronized (clientLock) {
      if (client.isTerminated()) {
        LOG.warn(
            "Airflow HTTP client at [{}] is no longer usable. Rebuilding it to recover.",
            serviceURL);
        client = httpClientFactory.get();
      }
      return client;
    }
  }

  private static SSLContext createAirflowSSLContext(PipelineServiceClientConfiguration config)
      throws KeyStoreException {

    Map<String, Object> params =
        config.getParameters() != null && config.getParameters().getAdditionalProperties() != null
            ? config.getParameters().getAdditionalProperties()
            : Collections.emptyMap();
    String truststorePath = getStringParam(params, TRUSTSTORE_PATH_KEY);
    String truststorePassword = getStringParam(params, TRUSTSTORE_PASSWORD_KEY);

    return SSLUtil.createSSLContext(truststorePath, truststorePassword, PLATFORM);
  }

  private static String getStringParam(Map<String, Object> params, String key) {
    Object value = params.get(key);
    return value != null ? value.toString() : null;
  }

  private static int getIntParam(Map<String, Object> params, String key, int defaultValue) {
    Object value = params.get(key);
    if (value == null) {
      return defaultValue;
    }
    try {
      return Integer.parseInt(value.toString());
    } catch (NumberFormatException e) {
      LOG.warn(
          "Invalid integer value '{}' for parameter '{}', using default {}",
          value,
          key,
          defaultValue);
      return defaultValue;
    }
  }

  private List<String> detectAirflowApiVersion() {
    // Try Airflow 3.x with /pluginsv2 prefix first
    try {
      List<String> v3Segments = List.of("pluginsv2", "api", "v2", "openmetadata");
      URIBuilder v3Builder = new URIBuilder(String.valueOf(serviceURL));
      List<String> segments = new ArrayList<>(v3Builder.getPathSegments());
      segments.addAll(v3Segments);
      segments.add("health-auth");
      v3Builder.setPathSegments(segments);

      HttpRequest request =
          HttpRequest.newBuilder(v3Builder.build())
              .header(CONTENT_HEADER, CONTENT_TYPE)
              .header(AUTH_HEADER, getBasicAuthenticationHeader(username, password))
              .GET()
              .timeout(Duration.ofSeconds(5))
              .build();

      HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());

      if (response.statusCode() == 200) {
        try {
          JSONObject responseJSON = new JSONObject(response.body());
          detectedAirflowVersion = responseJSON.getString("version");
          LOG.info(
              "Detected Airflow version {} - using /pluginsv2/api/v2 endpoints (Airflow 3.x)",
              detectedAirflowVersion);
          return v3Segments;
        } catch (Exception parseError) {
          LOG.debug(
              "Received 200 response from /pluginsv2 health-auth but failed to parse version: {}",
              parseError.getMessage());
        }
      }
    } catch (Exception e) {
      LOG.debug("Failed to detect Airflow 3.x /pluginsv2 endpoint, trying v2: {}", e.getMessage());
    }

    // Try Airflow 2.x with direct /api/v2 (without pluginsv2 prefix)
    try {
      List<String> v2Segments = List.of("api", "v2", "openmetadata");
      URIBuilder v2Builder = new URIBuilder(String.valueOf(serviceURL));
      List<String> segments = new ArrayList<>(v2Builder.getPathSegments());
      segments.addAll(v2Segments);
      segments.add("health-auth");
      v2Builder.setPathSegments(segments);

      HttpRequest request =
          HttpRequest.newBuilder(v2Builder.build())
              .header(CONTENT_HEADER, CONTENT_TYPE)
              .header(AUTH_HEADER, getBasicAuthenticationHeader(username, password))
              .GET()
              .timeout(Duration.ofSeconds(5))
              .build();

      HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());

      if (response.statusCode() == 200) {
        try {
          JSONObject responseJSON = new JSONObject(response.body());
          detectedAirflowVersion = responseJSON.getString("version");
          LOG.info("Detected Airflow version {} - using API v2 endpoints", detectedAirflowVersion);
          return v2Segments;
        } catch (Exception parseError) {
          LOG.debug(
              "Received 200 response from v2 health-auth but failed to parse version: {}",
              parseError.getMessage());
        }
      }

    } catch (Exception e) {
      LOG.debug("Failed to detect Airflow API v2, falling back to v1: {}", e.getMessage());
    }

    // Try Airflow 1.x/2.x with /api/v1 fallback
    try {
      List<String> v1Segments = List.of("api", "v1", "openmetadata");
      URIBuilder v1Builder = new URIBuilder(String.valueOf(serviceURL));
      List<String> segments = new ArrayList<>(v1Builder.getPathSegments());
      segments.addAll(v1Segments);
      segments.add("health-auth");
      v1Builder.setPathSegments(segments);

      HttpRequest request =
          HttpRequest.newBuilder(v1Builder.build())
              .header(CONTENT_HEADER, CONTENT_TYPE)
              .header(AUTH_HEADER, getBasicAuthenticationHeader(username, password))
              .GET()
              .timeout(Duration.ofSeconds(5))
              .build();

      HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());

      if (response.statusCode() == 200) {
        try {
          JSONObject responseJSON = new JSONObject(response.body());
          detectedAirflowVersion = responseJSON.getString("version");
          LOG.info("Detected Airflow version {} - using API v1 endpoints", detectedAirflowVersion);
          return v1Segments;
        } catch (Exception parseError) {
          LOG.debug(
              "Received 200 response from v1 health-auth but failed to parse version: {}",
              parseError.getMessage());
        }
      }

    } catch (Exception e) {
      LOG.debug("Failed to detect Airflow API v1: {}", e.getMessage());
    }

    LOG.warn(
        "Failed to detect any working Airflow API endpoint. Tried /pluginsv2/api/v2, /api/v2, and /api/v1. "
            + "Airflow may still be starting up. Will retry on next API call. Service URL: {}",
        serviceURL);
    return null;
  }

  public final HttpResponse<String> post(String endpoint, String payload, boolean authenticate)
      throws IOException, InterruptedException {
    // Fetch CSRF token before making POST request
    if (authenticate) {
      fetchCsrfTokenIfNeeded();
    }

    HttpRequest.Builder requestBuilder =
        HttpRequest.newBuilder(URI.create(endpoint))
            .header(CONTENT_HEADER, CONTENT_TYPE)
            .POST(HttpRequest.BodyPublishers.ofString(payload));

    if (authenticate) {
      requestBuilder.header(AUTH_HEADER, getBasicAuthenticationHeader(username, password));

      // Add CSRF token if available
      if (csrfToken != null && !csrfToken.isEmpty()) {
        requestBuilder.header("X-CSRFToken", csrfToken);
      }

      // Add session cookies if available
      if (sessionCookies != null && !sessionCookies.isEmpty()) {
        requestBuilder.header("Cookie", String.join("; ", sessionCookies));
      }
    }

    HttpResponse<String> response =
        client().send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());

    // If we get a 400 with CSRF token expired error, clear the token and retry once
    if (authenticate
        && response.statusCode() == 400
        && response.body() != null
        && response.body().contains("CSRF token")) {
      LOG.warn("CSRF token expired, refreshing and retrying request");
      clearCsrfToken();
      fetchCsrfTokenIfNeeded();

      // Rebuild request with new token
      requestBuilder =
          HttpRequest.newBuilder(URI.create(endpoint))
              .header(CONTENT_HEADER, CONTENT_TYPE)
              .header(AUTH_HEADER, getBasicAuthenticationHeader(username, password))
              .POST(HttpRequest.BodyPublishers.ofString(payload));

      if (csrfToken != null && !csrfToken.isEmpty()) {
        requestBuilder.header("X-CSRFToken", csrfToken);
      }
      if (sessionCookies != null && !sessionCookies.isEmpty()) {
        requestBuilder.header("Cookie", String.join("; ", sessionCookies));
      }

      response = client().send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
    }

    return response;
  }

  public final HttpResponse<String> post(String endpoint, String payload)
      throws IOException, InterruptedException {
    return post(endpoint, payload, true);
  }

  /**
   * The deploy payload is the only place the bot JWT reaches Airflow: DagDeployer serialises it into
   * DAG_GENERATED_CONFIGS/{dag_id}.json, which the generated DAG re-reads on every parse, while
   * runPipeline below posts only the dag_id. A rotated token therefore cannot reach an already
   * deployed DAG without another deploy.
   */
  @Override
  public boolean pinsCredentialsAtDeployTime() {
    return true;
  }

  /** The dag_id, and the DAG files DagDeployer writes, are the pipeline name alone. */
  @Override
  public boolean addressesPipelinesByName() {
    return true;
  }

  @Override
  public PipelineServiceClientResponse deployPipeline(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    HttpResponse<String> response;
    try {
      String deployUrl = buildURI("deploy").build().toString();
      String pipelinePayload = JsonUtils.pojoToJson(ingestionPipeline);
      response = post(deployUrl, pipelinePayload);
      if (response.statusCode() == 200) {
        ingestionPipeline.setDeployed(true);
        return getResponse(200, response.body());
      }
    } catch (IOException | URISyntaxException e) {
      throw deployFailure(ingestionPipeline.getName(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw deployFailure(ingestionPipeline.getName(), e);
    }
    if (response.statusCode() == Response.Status.SERVICE_UNAVAILABLE.getStatusCode()) {
      throw IngestionPipelineDeploymentException.byMessage(
          ingestionPipeline.getName(),
          DEPLOYMENT_ERROR,
          "Airflow is not available",
          Response.Status.SERVICE_UNAVAILABLE);
    }
    throw new PipelineServiceClientException(
        String.format(
            "%s Failed to deploy Ingestion Pipeline due to airflow API returned %s and response %s",
            ingestionPipeline.getName(),
            Response.Status.fromStatusCode(response.statusCode()),
            response.body()));
  }

  @Override
  public PipelineServiceClientResponse deletePipeline(IngestionPipeline ingestionPipeline) {
    String pipelineName = ingestionPipeline.getName();
    HttpResponse<String> response;
    try {
      URIBuilder uri = buildURI("delete");
      uri.addParameter(DAG_ID, pipelineName);
      response = deleteRequestAuthenticatedForJsonContent(uri.build().toString());
      if (response.statusCode() == 200) {
        return getResponse(200, response.body());
      }
    } catch (IOException | URISyntaxException e) {
      LOG.error("Failed to delete Airflow Pipeline {} from Airflow DAGS", pipelineName);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.error("Failed to delete Airflow Pipeline {} from Airflow DAGS", pipelineName);
    }
    return getResponse(
        500, String.format("Failed to delete Airflow Pipeline %s from Airflow DAGS", pipelineName));
  }

  @Override
  public PipelineServiceClientResponse runPipeline(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    return runPipelineWithOptions(ingestionPipeline, service, RunOptions.NONE);
  }

  @Override
  public PipelineServiceClientResponse runPipeline(
      IngestionPipeline ingestionPipeline,
      ServiceEntityInterface service,
      Map<String, Object> config) {
    return runPipelineWithOptions(
        ingestionPipeline, service, RunOptions.withAppConfigOverride(config));
  }

  // Airflow bakes a DAG's config at deploy time, so a run's options reach it only through the
  // trigger conf, never through the pipeline passed in.
  @Override
  public PipelineServiceClientResponse runPipelineWithOptions(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service, RunOptions options) {
    String pipelineName = ingestionPipeline.getName();
    HttpResponse<String> response;
    try {
      // Also Airflow's own id of the run, so asking twice with one id starts one run. A query
      // parameter, as the plugin does not read it from the body.
      String runId = options.runIdOrRandom();
      String triggerUrl = buildURI("trigger").addParameter(RUN_ID, runId).build().toString();
      JSONObject requestPayload = new JSONObject();
      requestPayload.put(DAG_ID, pipelineName);
      requestPayload.put(CONF, buildRunConf(options, runId));
      response = post(triggerUrl, requestPayload.toString());
      // 409: an earlier request with this id started the run, but its answer was lost.
      if (response.statusCode() == 200 || response.statusCode() == 409) {
        return getResponse(200, response.body()).withRunId(runId);
      }
    } catch (IOException | URISyntaxException | IngestionRunnerUnavailableException e) {
      // IngestionRunnerUnavailableException: Airflow was down when the trigger URL was built,
      // before its API version was known.
      throw triggerFailure(pipelineName, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw triggerFailure(pipelineName, e);
    }

    throw IngestionPipelineDeploymentException.triggerFailed(
        pipelineName,
        String.format("Airflow answered the trigger with HTTP %d", response.statusCode()),
        upstreamStatus(response.statusCode()));
  }

  static IngestionPipelineDeploymentException triggerFailure(String pipelineName, Exception cause) {
    return IngestionPipelineDeploymentException.triggerFailed(
        pipelineName, reason(cause), failureStatus(cause));
  }

  static IngestionPipelineDeploymentException deployFailure(String pipelineName, Exception cause) {
    return IngestionPipelineDeploymentException.byMessage(
        pipelineName, DEPLOYMENT_ERROR, reason(cause), failureStatus(cause));
  }

  // Java's HTTP client can throw a ConnectException with no message.
  private static String reason(Exception cause) {
    return Objects.requireNonNullElse(cause.getMessage(), cause.getClass().getSimpleName());
  }

  // 503 only for an Airflow that gave no answer, as a retry can then succeed. A failed TLS
  // handshake reached Airflow and fails the same way until the certificates are fixed, and a
  // malformed Airflow URL is the server's configuration to fix.
  private static Response.Status failureStatus(Exception cause) {
    return switch (cause) {
      case SSLException tlsFailure -> Response.Status.BAD_GATEWAY;
      case URISyntaxException malformedUrl -> Response.Status.INTERNAL_SERVER_ERROR;
      default -> Response.Status.SERVICE_UNAVAILABLE;
    };
  }

  // Airflow can answer with a status Response.Status does not name, such as Airflow 3's 422.
  private static Response.Status upstreamStatus(int statusCode) {
    return Objects.requireNonNullElse(
        Response.Status.fromStatusCode(statusCode), Response.Status.BAD_GATEWAY);
  }

  // The run id goes along too: the worker reports under it, so the queued status the server records
  // for this id is the one that progresses.
  private Map<String, Object> buildRunConf(RunOptions options, String runId) {
    Map<String, Object> conf = new HashMap<>();
    conf.put(PIPELINE_RUN_ID, runId);
    if (options.appConfigOverride() != null) {
      conf.put(APP_CONFIG_OVERRIDE, options.appConfigOverride());
    }
    if (!options.sourceConfigOverride().isEmpty()) {
      conf.put(SOURCE_CONFIG_OVERRIDE, options.sourceConfigOverride());
    }
    return conf;
  }

  @Override
  public PipelineServiceClientResponse toggleIngestion(IngestionPipeline ingestionPipeline) {
    HttpResponse<String> response;
    try {
      String toggleUrl;
      JSONObject requestPayload = new JSONObject();
      requestPayload.put(DAG_ID, ingestionPipeline.getName());
      // If the pipeline is currently enabled, disable it
      if (ingestionPipeline.getEnabled().equals(Boolean.TRUE)) {
        toggleUrl = buildURI("disable").build().toString();
        response = post(toggleUrl, requestPayload.toString());
        if (response.statusCode() == 200) {
          ingestionPipeline.setEnabled(false);
          return getResponse(200, response.body()).withWasRunning(wasRunning(response.body()));
        } else if (response.statusCode() == 404) {
          ingestionPipeline.setDeployed(false);
          return getResponse(404, response.body());
        }
        // otherwise, enable it back
      } else {
        toggleUrl = buildURI("enable").build().toString();
        response = post(toggleUrl, requestPayload.toString());
        if (response.statusCode() == 200) {
          ingestionPipeline.setEnabled(true);
          return getResponse(200, response.body()).withWasRunning(wasRunning(response.body()));
        } else if (response.statusCode() == 404) {
          ingestionPipeline.setDeployed(false);
          return getResponse(404, response.body());
        }
      }
    } catch (IOException | URISyntaxException e) {
      throw clientException(ingestionPipeline, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw clientException(ingestionPipeline, e);
    }
    throw clientException(ingestionPipeline, "Failed to toggle ingestion pipeline state", response);
  }

  @Override
  public List<PipelineStatus> getQueuedPipelineStatusInternal(IngestionPipeline ingestionPipeline) {
    HttpResponse<String> response;
    try {
      URIBuilder uri = buildURI("status");
      uri.addParameter(DAG_ID, ingestionPipeline.getName());
      uri.addParameter("only_queued", "true");
      response = getRequestAuthenticatedForJsonContent(uri.build().toString());
      if (response.statusCode() == 200) {
        return JsonUtils.readObjects(response.body(), PipelineStatus.class);
      }
    } catch (IOException | URISyntaxException e) {
      throw clientException(ingestionPipeline, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw clientException(ingestionPipeline, e);
    }
    // Return an empty list. We'll just show the stored status from the Ingestion Pipeline
    LOG.error(
        "Got status code [{}] trying to get queued statuses: [{}]",
        response.statusCode(),
        response.body());
    return new ArrayList<>();
  }

  /**
   * {@link #getServiceStatus()} retries 5xx responses only, so every branch below that reports a
   * standing condition rather than a blip carries a non-5xx code of its own.
   *
   * <p>Scenarios handled here: 1. Failed to access Airflow APIs: No response from Airflow; APIs
   * might not be installed 2. Auth failed when accessing Airflow APIs 3. Different versions between
   * server and client
   */
  @Override
  public PipelineServiceClientResponse getServiceStatusInternal() {
    try {
      String healthUrl = buildURI("health-auth").build().toString();
      return readHealthResponse(getRequestAuthenticatedForJsonContent(healthUrl));
    } catch (URISyntaxException e) {
      return buildStatus(
          CONFIGURATION_ERROR,
          String.format("Invalid Airflow URL [%s]: %s %s", serviceURL, e.getMessage(), DOCS_LINK));
    } catch (IOException e) {
      // Transport failures are the transient case the retry exists for, so they stay on 500.
      return buildUnhealthyStatus(String.format("%s %s", connectionFailureMessage(e), DOCS_LINK));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      // The check was cancelled before it could reach Airflow, so this says nothing about Airflow's
      // health. Non-retryable: the backoff would sleep on a thread whose interrupt flag is set.
      return buildStatus(
          REQUEST_CANCELLED,
          String.format("Interrupted while checking the Airflow status at [%s].", serviceURL));
    } catch (PipelineServiceClientException e) {
      // buildURI throws when endpoint detection finds no reachable API version. Reported as 404
      // rather than a 5xx because detection has already probed v3/v2/v1 — a retry would just
      // repeat those three probes for the same answer.
      return buildStatus(404, String.format("%s %s", e.getMessage(), DOCS_LINK));
    }
  }

  private PipelineServiceClientResponse readHealthResponse(HttpResponse<String> response) {
    return switch (response.statusCode()) {
      case 200 -> versionedStatus(new JSONObject(response.body()).getString("version"));
      case 401, 403 -> buildStatus(
          response.statusCode(),
          String.format(
              "Authentication failed for user [%s] trying to access the Airflow APIs at [%s]",
              this.username, serviceURL));
      case 404 -> buildStatus(
          response.statusCode(),
          String.format(
              "Airflow APIs not found at [%s]. Please validate if the OpenMetadata Airflow plugin is installed correctly. %s",
              serviceURL, DOCS_LINK));
      default -> buildStatus(
          response.statusCode(),
          String.format(
              "Unexpected status response at [%s]: code [%s] - [%s]",
              serviceURL, response.statusCode(), response.body()));
    };
  }

  private PipelineServiceClientResponse versionedStatus(String ingestionVersion) {
    return validServerClientVersions(ingestionVersion, SERVER_VERSION)
        ? buildHealthyStatus(ingestionVersion)
        : buildStatus(
            CONFIGURATION_ERROR,
            buildVersionMismatchErrorMessage(ingestionVersion, SERVER_VERSION));
  }

  private String connectionFailureMessage(IOException e) {
    return e.getMessage() != null
        ? String.format(
            "Failed to get Airflow status at [%s] due to [%s].", serviceURL, e.getMessage())
        : String.format(
            "Failed to connect to Airflow due to %s. Is the host available at %s?",
            e.getCause(), serviceURL);
  }

  @Override
  public PipelineServiceClientResponse runAutomationsWorkflow(Workflow workflow) {
    HttpResponse<String> response;
    try {
      String automationsUrl = buildURI("run_automation").build().toString();
      String workflowPayload = JsonUtils.pojoToJson(workflow);
      response = post(automationsUrl, workflowPayload);
      if (response.statusCode() == 200) {
        return getResponse(200, response.body());
      }
    } catch (IOException | URISyntaxException e) {
      // We can end up here if the test connection is not sending back anything after the POST
      // request
      // due to the connection to the source service not being properly resolved.
      throw IngestionPipelineDeploymentException.byMessage(
          workflow.getName(),
          TRIGGER_ERROR,
          "No response from the test connection. Make sure your service is reachable and accepting connections");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw IngestionPipelineDeploymentException.byMessage(
          workflow.getName(), TRIGGER_ERROR, e.getMessage());
    }
    throw new PipelineServiceClientException(
        String.format(
            "%s Failed to trigger workflow due to airflow API returned %s and response %s",
            workflow.getName(),
            Response.Status.fromStatusCode(response.statusCode()),
            response.body()));
  }

  @Override
  public PipelineServiceClientResponse runApplicationFlow(App application) {
    return sendPost(APP_TRIGGER, application);
  }

  @Override
  public PipelineServiceClientResponse validateAppRegistration(
      AppMarketPlaceDefinition appMarketPlaceDefinition) {
    return getResponse(200, "Success");
    // TODO: Currently only internal apps are available, external apps will need this validation
    // return sendPost(APP_VALIDATE, appMarketPlaceDefinition);
  }

  private PipelineServiceClientResponse sendPost(String endpoint, Object request) {
    HttpResponse<String> response;
    String workflowPayload = JsonUtils.pojoToJson(request);
    try {
      String automationsUrl = buildURI(endpoint).build().toString();
      response = post(automationsUrl, workflowPayload);
      if (response.statusCode() == 200) {
        return getResponse(200, response.body());
      }
    } catch (IOException | URISyntaxException e) {
      throw IngestionPipelineDeploymentException.byMessage(
          workflowPayload, DEPLOYMENT_ERROR, e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw IngestionPipelineDeploymentException.byMessage(
          workflowPayload, DEPLOYMENT_ERROR, e.getMessage());
    }
    throw new PipelineServiceClientException(
        String.format(
            "%s Failed to trigger flow due to airflow API returned %s and response %s",
            workflowPayload,
            Response.Status.fromStatusCode(response.statusCode()),
            response.body()));
  }

  @Override
  public PipelineServiceClientResponse killIngestion(IngestionPipeline ingestionPipeline) {
    HttpResponse<String> response;
    try {
      String killUrl;
      killUrl = buildURI("kill").build().toString();
      JSONObject requestPayload = new JSONObject();
      requestPayload.put(DAG_ID, ingestionPipeline.getName());
      response = post(killUrl, requestPayload.toString());
      if (response.statusCode() == 200) {
        return getResponse(200, response.body());
      }
    } catch (IOException | URISyntaxException e) {
      throw clientException("Failed to kill running workflows", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw clientException("Failed to kill running workflows", e);
    }
    throw new PipelineServiceClientException(
        String.format("Failed to kill running workflows due to %s", response.body()));
  }

  @Override
  public Map<String, String> requestGetHostIp() {
    HttpResponse<String> response;
    try {
      response = getRequestAuthenticatedForJsonContent(buildURI("ip").build().toString());
      if (response.statusCode() == 200) {
        return JsonUtils.readValue(response.body(), new TypeReference<>() {});
      }
    } catch (IOException | URISyntaxException e) {
      throw clientException("Failed to get Pipeline Service host IP.", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw clientException("Failed to get Pipeline Service host IP.", e);
    }
    throw new PipelineServiceClientException(
        String.format("Failed to get Pipeline Service host IP due to %s", response.body()));
  }

  @Override
  public Map<String, String> getLastIngestionLogs(
      IngestionPipeline ingestionPipeline, String after) {
    HttpResponse<String> response;
    String taskId =
        PipelineServiceClientInterface.taskKeyOf(ingestionPipeline.getPipelineType().toString());
    // Init empty after query param

    URIBuilder uri = buildURI("last_dag_logs");
    if (after != null) {
      uri.addParameter("after", after);
    }
    uri.addParameter(DAG_ID, ingestionPipeline.getName());
    uri.addParameter("task_id", taskId);
    try {
      response = getRequestAuthenticatedForJsonContent(uri.build().toString());
      if (response.statusCode() == 200) {
        return JsonUtils.readValue(response.body(), new TypeReference<>() {});
      }
    } catch (IOException | URISyntaxException e) {
      throw clientException("Failed to get last ingestion logs.", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw clientException("Failed to get last ingestion logs.", e);
    }
    throw new PipelineServiceClientException(
        String.format("Failed to get last ingestion logs due to %s", response.body()));
  }

  private List<String> getApiEndpointSegments() {
    if (apiEndpointSegments == null) {
      synchronized (detectionLock) {
        if (apiEndpointSegments == null) {
          List<String> detected = detectAirflowApiVersion();
          if (detected == null) {
            // Typed subclass, not the generic parent: an unreachable scheduler is exactly the
            // condition callers tolerate via allowUnavailableRunner. Thrown as the parent it was
            // uncatchable there, so a cascade hard-delete aborted whenever Airflow was down.
            throw new IngestionRunnerUnavailableException(
                String.format(
                    "Unable to connect to Airflow APIs at [%s]. None of the API versions (v3 pluginsv2, v2, v1) responded successfully. "
                        + "Airflow may still be starting up or the OpenMetadata plugin may not be installed. "
                        + "This operation will be retried on the next API call.",
                    serviceURL));
          }
          apiEndpointSegments = detected;
        }
      }
    }
    return apiEndpointSegments;
  }

  private void resetApiEndpointDetection() {
    synchronized (detectionLock) {
      apiEndpointSegments = null;
      detectedAirflowVersion = null;
      LOG.info("Reset Airflow API endpoint detection. Will retry on next call.");
    }
  }

  public URIBuilder buildURI(String path) {
    try {
      List<String> pathInternal = new ArrayList<>(getApiEndpointSegments());
      pathInternal.add(path);
      URIBuilder builder = new URIBuilder(String.valueOf(serviceURL));
      List<String> segments = new ArrayList<>(builder.getPathSegments());
      segments.addAll(pathInternal);
      return builder.setPathSegments(segments);
    } catch (PipelineServiceClientException e) {
      resetApiEndpointDetection();
      throw e;
    } catch (Exception e) {
      throw clientException(String.format("Failed to built request URI for path [%s].", path), e);
    }
  }

  public String getAirflowVersion() {
    return detectedAirflowVersion != null ? detectedAirflowVersion : "unknown";
  }

  public String getApiVersion() {
    List<String> segments = getApiEndpointSegments();
    if (segments.contains("pluginsv2")) {
      return "v2 (pluginsv2)";
    }
    return segments.contains("v2") ? "v2" : "v1";
  }

  private HttpResponse<String> getRequestAuthenticatedForJsonContent(String url)
      throws IOException, InterruptedException {
    HttpRequest request = authenticatedRequestBuilder(url).GET().build();
    return client().send(request, HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> deleteRequestAuthenticatedForJsonContent(String url)
      throws IOException, InterruptedException {
    // DELETE endpoints are protected by CSRF on Airflow 3.x
    fetchCsrfTokenIfNeeded();
    HttpRequest request = authenticatedRequestBuilder(url).DELETE().build();
    HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());

    // If we get a 400 with CSRF token expired error, clear the token and retry once
    if (response.statusCode() == 400
        && response.body() != null
        && response.body().contains("CSRF token has expired")) {
      LOG.warn("CSRF token expired, refreshing and retrying DELETE request");
      clearCsrfToken();
      fetchCsrfTokenIfNeeded();
      request = authenticatedRequestBuilder(url).DELETE().build();
      response = client().send(request, HttpResponse.BodyHandlers.ofString());
    }

    return response;
  }

  private HttpRequest.Builder authenticatedRequestBuilder(String url) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(url))
            .header(CONTENT_HEADER, CONTENT_TYPE)
            .header(AUTH_HEADER, getBasicAuthenticationHeader(username, password));

    // Add CSRF token for POST/DELETE/PUT requests if available
    if (csrfToken != null && !csrfToken.isEmpty()) {
      builder.header("X-CSRFToken", csrfToken);
    }

    // Add session cookies if available
    if (sessionCookies != null && !sessionCookies.isEmpty()) {
      builder.header("Cookie", String.join("; ", sessionCookies));
    }

    return builder;
  }

  /**
   * Clear the CSRF token and session cookies to force a refresh.
   */
  private void clearCsrfToken() {
    synchronized (detectionLock) {
      csrfToken = null;
      sessionCookies = null;
      LOG.debug("Cleared CSRF token and session cookies");
    }
  }

  /**
   * Fetch CSRF token and session cookies from Airflow.
   * This should be called before making POST/PUT/DELETE requests.
   */
  private void fetchCsrfTokenIfNeeded() {
    if (csrfToken != null) {
      return; // Already have a token
    }

    synchronized (detectionLock) {
      if (csrfToken != null) {
        return; // Double-check after acquiring lock
      }

      try {
        fetchCsrfTokenViaEndpoint();
      } catch (Exception endpointError) {
        LOG.debug(
            "Failed to fetch CSRF token via /csrf-token endpoint: {}", endpointError.getMessage());
        try {
          fetchCsrfTokenFromHealthEndpoint();
        } catch (Exception fallbackError) {
          LOG.warn(
              "Failed to fetch CSRF token (fallback) due to {}. Proceeding without it.",
              fallbackError.getMessage());
        }
      }
    }
  }

  private void fetchCsrfTokenViaEndpoint()
      throws IOException, InterruptedException, URISyntaxException {
    String csrfUrl = buildURI("csrf-token").build().toString();
    HttpResponse<String> response = sendAuthenticatedGet(csrfUrl);
    storeSessionCookies(response);

    if (response.statusCode() == 200 && response.body() != null) {
      try {
        Map<String, Object> body = JsonUtils.readValue(response.body(), Map.class);
        Object token = body.get("csrf_token");
        if (token instanceof String && !((String) token).isEmpty()) {
          csrfToken = (String) token;
          LOG.debug("Extracted CSRF token from csrf-token endpoint response body");
        }
      } catch (Exception parseErr) {
        LOG.debug("Unable to parse csrf-token response body: {}", parseErr.getMessage());
      }
    }

    LOG.info("CSRF token fetch via endpoint completed. Token available: {}", csrfToken != null);
  }

  private void fetchCsrfTokenFromHealthEndpoint()
      throws IOException, InterruptedException, URISyntaxException {
    String healthUrl = buildURI("health").build().toString();
    HttpResponse<String> response = sendAuthenticatedGet(healthUrl);
    storeSessionCookies(response);
    LOG.info("CSRF token fetch via health completed. Token available: {}", csrfToken != null);
  }

  private HttpResponse<String> sendAuthenticatedGet(String url)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(url))
            .header(CONTENT_HEADER, CONTENT_TYPE)
            .header(AUTH_HEADER, getBasicAuthenticationHeader(username, password))
            .GET()
            .build();
    return client().send(request, HttpResponse.BodyHandlers.ofString());
  }

  private void storeSessionCookies(HttpResponse<String> response) {
    List<String> cookies = new ArrayList<>();
    response
        .headers()
        .map()
        .forEach(
            (key, values) -> {
              if (key != null && key.equalsIgnoreCase("set-cookie")) {
                for (String value : values) {
                  String cookieValue = value.split(";")[0].trim();
                  cookies.add(cookieValue);
                  if (value.contains("csrf") || value.contains("CSRF")) {
                    String[] parts = cookieValue.split("=", 2);
                    if (parts.length == 2) {
                      csrfToken = parts[1];
                      LOG.debug("Extracted CSRF token from cookie");
                    }
                  }
                }
              }
            });

    if (!cookies.isEmpty()) {
      sessionCookies = cookies;
      LOG.debug("Stored {} session cookies", cookies.size());
    }
  }

  /**
   * Whether the DAG was running before a pause or resume, from the plugin's {@code wasPaused}; null
   * when the plugin is older and does not report it.
   */
  static Boolean wasRunning(final String body) {
    Boolean wasRunning = null;
    try {
      final JSONObject reply = new JSONObject(body);
      wasRunning = reply.has(WAS_PAUSED) ? !reply.getBoolean(WAS_PAUSED) : null;
    } catch (JSONException e) {
      LOG.debug("Airflow toggle reply is not the expected JSON: {}", e.getMessage());
    }
    return wasRunning;
  }

  private PipelineServiceClientResponse getResponse(int code, String body) {
    return new PipelineServiceClientResponse()
        .withCode(code)
        .withReason(body)
        .withPlatform(this.getPlatform());
  }

  private PipelineServiceClientException clientException(String message, Exception e) {
    return PipelineServiceClientException.byMessage(message, e.getMessage());
  }

  private PipelineServiceClientException clientException(IngestionPipeline pipeline, Exception e) {
    return clientException(pipeline.getName(), e);
  }

  private PipelineServiceClientException clientException(
      IngestionPipeline pipeline, String message, HttpResponse<String> response) {
    return PipelineServiceClientException.byMessage(
        pipeline.getName(), message, Response.Status.fromStatusCode(response.statusCode()));
  }
}
