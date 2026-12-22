/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.providers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.sinkConfig.Authentication;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.sinkConfig.RetryConfig__2;
import org.openmetadata.schema.governance.workflows.elements.nodes.automatedTask.sinkConfig.WebhookSinkConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkContext;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProvider;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkResult;
import org.openmetadata.service.util.http.OutboundHttpClients;

/**
 * Sink provider that sends entity data to HTTP webhook endpoints.
 *
 * <p>Supports various authentication methods (bearer, basic, API key) and HTTP methods (POST, PUT,
 * PATCH).
 */
@Slf4j
public class WebhookSinkProvider implements SinkProvider {

  private static final int SINK_CONNECT_TIMEOUT_SECONDS = 30;
  private static final int SINK_READ_TIMEOUT_SECONDS = 120;
  private static final int DEFAULT_MAX_RETRIES = 3;
  private static final int DEFAULT_RETRY_DELAY_SECONDS = 2;
  static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
  private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

  private final WebhookSinkConfig config;
  private final Client client;

  public WebhookSinkProvider(Object rawConfig) {
    this.config = JsonUtils.convertValue(rawConfig, WebhookSinkConfig.class);
    this.client =
        OutboundHttpClients.newClient(SINK_CONNECT_TIMEOUT_SECONDS, SINK_READ_TIMEOUT_SECONDS);
  }

  @Override
  public String getSinkType() {
    return "webhook";
  }

  /** Sends the entity once; a failed write is written again on a later pass, see retryPolicy. */
  @Override
  public SinkResult write(SinkContext context, EntityInterface<?> entity) {
    SinkResult result;
    try (Response response = sendRequest(context, entity)) {
      int statusCode = response.getStatus();
      result =
          isSuccess(statusCode)
              ? SinkResult.builder()
                  .success(true)
                  .syncedCount(1)
                  .failedCount(0)
                  .syncedEntities(List.of(entity.getFullyQualifiedName()))
                  .metadata(Map.of("statusCode", statusCode))
                  .build()
              : SinkResult.builder()
                  .success(false)
                  .syncedCount(0)
                  .failedCount(1)
                  .errors(
                      List.of(
                          httpError(
                              entity,
                              statusCode,
                              "HTTP " + statusCode + ": " + response.readEntity(String.class))))
                  .metadata(Map.of("statusCode", statusCode))
                  .build();
    } catch (Exception e) {
      LOG.error("Failed to send entity to webhook: {}", entity.getFullyQualifiedName(), e);
      result = SinkResult.failure(entity.getFullyQualifiedName(), e);
    }
    return result;
  }

  @Override
  public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
    List<String> synced = new ArrayList<>();
    List<SinkResult.SinkError> errors = new ArrayList<>();

    for (EntityInterface<?> entity : entities) {
      try (Response response = sendRequest(context, entity)) {
        int statusCode = response.getStatus();
        if (isSuccess(statusCode)) {
          synced.add(entity.getFullyQualifiedName());
        } else {
          errors.add(httpError(entity, statusCode, "HTTP " + statusCode));
        }
      } catch (Exception e) {
        errors.add(
            SinkResult.SinkError.builder()
                .entityFqn(entity.getFullyQualifiedName())
                .errorMessage(e.getMessage())
                .cause(e)
                .build());
      }
    }

    return SinkResult.builder()
        .success(errors.isEmpty())
        .syncedCount(synced.size())
        .failedCount(errors.size())
        .syncedEntities(synced)
        .errors(errors.isEmpty() ? null : errors)
        .build();
  }

  @Override
  public RetryPolicy retryPolicy() {
    Optional<RetryConfig__2> retry = Optional.ofNullable(config.getRetryConfig());
    return new RetryPolicy(
        retry.map(RetryConfig__2::getMaxRetries).orElse(DEFAULT_MAX_RETRIES),
        retry.map(RetryConfig__2::getRetryDelaySeconds).orElse(DEFAULT_RETRY_DELAY_SECONDS));
  }

  /**
   * The key one entity's write carries in this run of the node, the same on every pass, so an
   * endpoint that honours it applies a write Flowable replayed, or a retry of a write whose answer
   * was lost, once. A name-based UUID, as a header value must be ASCII and an FQN need not be.
   */
  static String idempotencyKey(SinkContext context, EntityInterface<?> entity) {
    return UUID.nameUUIDFromBytes(
            (context.getIdempotencyKey() + "/" + entity.getFullyQualifiedName())
                .getBytes(StandardCharsets.UTF_8))
        .toString();
  }

  private static boolean isSuccess(int statusCode) {
    return statusCode >= 200 && statusCode < 300;
  }

  private static SinkResult.SinkError httpError(
      EntityInterface<?> entity, int statusCode, String message) {
    return SinkResult.SinkError.builder()
        .entityFqn(entity.getFullyQualifiedName())
        .errorMessage(message)
        .errorCode(String.valueOf(statusCode))
        .build();
  }

  @Override
  public boolean supportsBatch() {
    return true;
  }

  @Override
  public void validate(Object config) {
    WebhookSinkConfig webhookConfig = JsonUtils.convertValue(config, WebhookSinkConfig.class);
    if (webhookConfig.getEndpoint() == null || webhookConfig.getEndpoint().toString().isEmpty()) {
      throw new IllegalArgumentException("Webhook endpoint is required");
    }

    // Validate authentication configuration
    Authentication auth = webhookConfig.getAuthentication();
    if (auth != null && auth.getType() != null) {
      switch (auth.getType()) {
        case BASIC -> {
          if (auth.getUsername() == null || auth.getPassword() == null) {
            throw new IllegalArgumentException("Basic auth requires both username and password");
          }
        }
        case BEARER -> {
          if (auth.getToken() == null) {
            throw new IllegalArgumentException("Bearer auth requires a token");
          }
        }
        case API_KEY -> {
          if (auth.getApiKey() == null) {
            throw new IllegalArgumentException("API key auth requires an apiKey");
          }
        }
        default -> {
          // NONE - no validation needed
        }
      }
    }
  }

  @Override
  public void close() {
    if (client != null) {
      client.close();
    }
  }

  private String serializeEntity(EntityInterface<?> entity, String format) {
    if ("yaml".equalsIgnoreCase(format)) {
      try {
        return YAML_MAPPER.writeValueAsString(entity);
      } catch (JsonProcessingException e) {
        LOG.warn("Failed to serialize entity as YAML, falling back to JSON: {}", e.getMessage());
        return JsonUtils.pojoToJson(entity);
      }
    }
    return JsonUtils.pojoToJson(entity);
  }

  private Response sendRequest(SinkContext context, EntityInterface<?> entity) {
    String payload = serializeEntity(entity, context.getOutputFormat());
    WebTarget target = client.target(config.getEndpoint());
    target = addQueryParams(target);
    Invocation.Builder request = target.request(MediaType.APPLICATION_JSON);
    if (context.getIdempotencyKey() != null) {
      request.header(IDEMPOTENCY_KEY_HEADER, idempotencyKey(context, entity));
    }

    // Add custom headers
    if (config.getHeaders() != null && config.getHeaders().getAdditionalProperties() != null) {
      for (Map.Entry<String, String> header :
          config.getHeaders().getAdditionalProperties().entrySet()) {
        request.header(header.getKey(), header.getValue());
      }
    }

    // Add authentication
    if (config.getAuthentication() != null) {
      addAuthentication(request, config.getAuthentication());
    }

    // Send request based on HTTP method
    String method = config.getHttpMethod() != null ? config.getHttpMethod().value() : "POST";

    return switch (method) {
      case "PUT" -> request.put(Entity.json(payload));
      case "PATCH" -> request.method("PATCH", Entity.json(payload));
      default -> request.post(Entity.json(payload));
    };
  }

  private WebTarget addQueryParams(WebTarget target) {
    if (config.getQueryParams() == null || config.getQueryParams().isEmpty()) {
      return target;
    }

    for (var queryParam : config.getQueryParams()) {
      if (queryParam.getKey() != null && queryParam.getValue() != null) {
        target = target.queryParam(queryParam.getKey(), queryParam.getValue());
      }
    }

    return target;
  }

  private void addAuthentication(Invocation.Builder request, Authentication auth) {
    if (auth.getType() == null) {
      return;
    }

    switch (auth.getType()) {
      case BEARER -> {
        if (auth.getToken() != null) {
          request.header("Authorization", "Bearer " + auth.getToken());
        }
      }
      case BASIC -> {
        if (auth.getUsername() != null && auth.getPassword() != null) {
          String credentials = auth.getUsername() + ":" + auth.getPassword();
          String encoded =
              Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
          request.header("Authorization", "Basic " + encoded);
        }
      }
      case API_KEY -> {
        if (auth.getApiKey() != null) {
          String headerName = auth.getHeaderName() != null ? auth.getHeaderName() : "X-API-Key";
          request.header(headerName, auth.getApiKey());
        }
      }
      default -> {
        // No authentication (NONE)
      }
    }
  }
}
