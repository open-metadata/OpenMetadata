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

package org.openmetadata.service.alerting.channel.webhook;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.entity.events.StatusContext;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.entity.events.TestDestinationStatus;
import org.openmetadata.schema.entity.events.authentication.WebhookBearerAuth;
import org.openmetadata.schema.entity.events.authentication.WebhookOAuth2Config;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.Refusal;
import org.openmetadata.service.alerting.channel.SendFailed;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.util.OAuth2TokenManager;

@Slf4j
/**
 * How a request to a webhook is built and sent: its target, its query parameters, the headers the
 * user configured, its signature or OAuth2 token, and what its answer means for the destination.
 * Every channel that posts JSON to a URL sends through here, with a configuration whose secrets
 * {@code ConfigSecrets} has already decrypted for it.
 */
public final class WebhookRequests {
  private static final int TOO_MANY_REQUESTS = 429;
  private static final int SERVICE_UNAVAILABLE = 503;
  private static final String RETRY_AFTER = "Retry-After";

  /**
   * Headers a caller must not set: hop-by-hop headers and Host belong to the transport, and the
   * cloud metadata headers exist only to make a metadata service answer.
   */
  private static final Set<String> PROTECTED_HEADERS =
      Set.of(
          "host",
          "connection",
          "keep-alive",
          "proxy-authenticate",
          "proxy-authorization",
          "te",
          "trailer",
          "transfer-encoding",
          "upgrade",
          "metadata",
          "metadata-flavor",
          "x-aws-ec2-metadata-token",
          "x-metadata-token");

  private WebhookRequests() {
    /* Hidden constructor */
  }

  public static void prepareWebhookHeaders(
      Invocation.Builder target, Webhook webhook, String json) {
    boolean oauth2Active = false;

    if (webhook.getAuthType() instanceof Map<?, ?> authMap) {
      String authType = (String) authMap.get("type");

      if (WebhookBearerAuth.Type.BEARER.value().equals(authType)) {
        WebhookBearerAuth bearerAuth =
            JsonUtils.convertValue(webhook.getAuthType(), WebhookBearerAuth.class);
        if (bearerAuth != null && !nullOrEmpty(bearerAuth.getSecretKey())) {
          String hmac = "sha256=" + CommonUtil.calculateHMAC(bearerAuth.getSecretKey(), json);
          target.header("X-OM-Signature", hmac);
        }
      } else if (WebhookOAuth2Config.Type.OAUTH_2.value().equals(authType)) {
        WebhookOAuth2Config oauth2Config =
            JsonUtils.convertValue(webhook.getAuthType(), WebhookOAuth2Config.class);
        if (oauth2Config != null) {
          String accessToken = OAuth2TokenManager.getInstance().getAccessToken(oauth2Config);
          target.header("Authorization", "Bearer " + accessToken);
          oauth2Active = true;
        }
      }
    }

    applyCustomHeaders(target, webhook, oauth2Active);
  }

  private static void applyCustomHeaders(
      Invocation.Builder target, Webhook webhook, boolean oauth2Active) {
    if (webhook.getHeaders() == null || webhook.getHeaders().isEmpty()) {
      return;
    }
    for (Map.Entry<String, String> entry : webhook.getHeaders().entrySet()) {
      String name = entry.getKey();
      if (oauth2Active && "Authorization".equalsIgnoreCase(name)) {
        continue;
      }
      if (PROTECTED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
        LOG.warn("Dropping protected header {} from webhook request", name);
        continue;
      }
      if (hasControlCharacters(name) || hasControlCharacters(entry.getValue())) {
        LOG.warn("Dropping header {} from webhook request: illegal characters", name);
        continue;
      }
      target.header(name, entry.getValue());
    }
  }

  private static boolean hasControlCharacters(String value) {
    return value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0);
  }

  public static void postWebhookMessage(
      Destination<ChangeEvent> destination, Invocation.Builder target, Object message)
      throws EventPublisherException {
    postWebhookMessage(destination, target, message, Webhook.HttpMethod.POST);
  }

  public static void postWebhookMessage(
      Destination<ChangeEvent> destination,
      Invocation.Builder target,
      Object message,
      Webhook.HttpMethod httpMethod)
      throws EventPublisherException {
    long attemptTime = System.currentTimeMillis();
    Response response =
        (httpMethod == Webhook.HttpMethod.PUT)
            ? target.put(
                jakarta.ws.rs.client.Entity.entity(message, MediaType.APPLICATION_JSON_TYPE))
            : target.post(
                jakarta.ws.rs.client.Entity.entity(message, MediaType.APPLICATION_JSON_TYPE));

    LOG.debug(
        "Subscription Destination HTTP Operation {}:{} received response {}",
        httpMethod,
        destination.getSubscriptionDestination().getId(),
        response.getStatusInfo());

    StatusContext statusContext = createStatusContext(response);
    SubscriptionStatus left = handleStatus(destination, attemptTime, statusContext);

    // Throw exception for non-2xx responses to ensure proper error handling
    int statusCode = statusContext.getStatusCode();
    if (statusCode < 200 || statusCode >= 300) {
      String errorMessage =
          String.format(
              "Webhook delivery failed with HTTP %d: %s",
              statusCode, statusContext.getStatusInfo());
      throw new SendFailed(errorMessage, left, refusalOf(response));
    }
  }

  public static void deliverTestWebhookMessage(
      Destination<ChangeEvent> destination, Invocation.Builder target, Object message) {
    deliverTestWebhookMessage(destination, target, message, Webhook.HttpMethod.POST);
  }

  public static void deliverTestWebhookMessage(
      Destination<ChangeEvent> destination,
      Invocation.Builder target,
      Object message,
      Webhook.HttpMethod httpMethod) {
    Response response =
        (httpMethod == Webhook.HttpMethod.PUT)
            ? target.put(
                jakarta.ws.rs.client.Entity.entity(message, MediaType.APPLICATION_JSON_TYPE))
            : target.post(
                jakarta.ws.rs.client.Entity.entity(message, MediaType.APPLICATION_JSON_TYPE));

    StatusContext statusContext = createStatusContext(response);
    handleTestDestinationStatus(destination, statusContext);
  }

  private static void handleTestDestinationStatus(
      Destination<ChangeEvent> destination, StatusContext statusContext) {
    int statusCode = statusContext.getStatusCode();
    TestDestinationStatus.Status testStatus =
        (statusCode >= 200 && statusCode < 300)
            ? TestDestinationStatus.Status.SUCCESS
            : TestDestinationStatus.Status.FAILED;

    destination.setStatusForTestDestination(testStatus, statusContext);
  }

  private static SubscriptionStatus handleStatus(
      Destination<ChangeEvent> destination, long attemptTime, StatusContext statusContext) {
    int statusCode = statusContext.getStatusCode();
    String statusInfo = statusContext.getStatusInfo();
    SubscriptionStatus left;
    if (statusCode >= 200 && statusCode < 300) {
      // 2xx response codes are considered successful
      left = destination.setSuccessStatus(System.currentTimeMillis());
    } else if (statusCode >= 300 && statusCode < 400) {
      // 3xx response/redirection is not allowed for callback. Set the webhook state as in error
      left = destination.setErrorStatus(attemptTime, statusCode, statusInfo);
    } else {
      // 4xx, 5xx response retry delivering events after timeout
      left = destination.setAwaitingRetry(attemptTime, statusCode, statusInfo);
    }
    return left;
  }

  // A target that is busy says so with 429 or 503, often with how long to wait.
  private static Optional<Refusal> refusalOf(Response response) {
    int status = response.getStatus();
    boolean refused = status == TOO_MANY_REQUESTS || status == SERVICE_UNAVAILABLE;
    return refused
        ? Optional.of(Refusal.of(status, response.getHeaderString(RETRY_AFTER)))
        : Optional.empty();
  }

  private static StatusContext createStatusContext(Response response) {
    return new StatusContext()
        .withStatusCode(response.getStatus())
        .withStatusInfo(response.getStatusInfo().getReasonPhrase())
        .withHeaders(response.getStringHeaders())
        .withEntity(response.hasEntity() ? response.readEntity(String.class) : StringUtils.EMPTY)
        .withMediaType(
            response.getMediaType() != null
                ? response.getMediaType().toString()
                : StringUtils.EMPTY)
        .withLocation(
            response.getLocation() != null ? response.getLocation().toString() : StringUtils.EMPTY)
        .withTimestamp(System.currentTimeMillis());
  }

  public static Invocation.Builder getTarget(Client client, Webhook webhook, String json) {
    Map<String, String> authHeaders = SecurityUtil.authHeaders("admin@open-metadata.org");
    WebTarget target = client.target(webhook.getEndpoint());
    target = addQueryParams(target, webhook.getQueryParams());
    Invocation.Builder result = SecurityUtil.addHeaders(target, authHeaders);
    prepareWebhookHeaders(result, webhook, json);
    return result;
  }

  public static WebTarget addQueryParams(WebTarget target, Map<String, String> queryParams) {
    if (!CommonUtil.nullOrEmpty(queryParams)) {
      for (Map.Entry<String, String> entry : queryParams.entrySet()) {
        target = target.queryParam(literally(entry.getKey()), literally(entry.getValue()));
      }
    }
    return target;
  }

  // The client reads {name} in a query parameter as a template to fill in, so a value with a
  // brace failed to send; encoded, it is sent as written.
  private static String literally(String part) {
    return part == null ? null : part.replace("{", "%7B").replace("}", "%7D");
  }
}
