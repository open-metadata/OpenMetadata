package org.openmetadata.service.alerting.channel.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.entity.events.TestDestinationStatus;
import org.openmetadata.schema.entity.events.authentication.WebhookBearerAuth;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.channel.Refusal;
import org.openmetadata.service.alerting.channel.SendFailed;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.security.SecurityUtil;

class WebhookRequestsTest {
  private static final String TEST_FERNET_KEY = "GhtAEzEb5WD6bTLvwa24JA6ePHxfVLDjb8X4hMShmVY=";

  // The configuration arrives with its own secrets already decrypted, so whatever else is in it,
  // ciphertext included, is used as it reads and never decrypted here.
  @Test
  void theSigningKeyIsUsedAsGiven() {
    Fernet.getInstance().setFernetKey(TEST_FERNET_KEY);
    String ciphertext = Fernet.getInstance().encrypt("a value held elsewhere");
    Webhook webhook =
        new Webhook()
            .withEndpoint(URI.create("https://hooks.example.com/hook"))
            .withAuthType(Map.of("type", "bearer", "secretKey", ciphertext));
    Invocation.Builder builder = mock(Invocation.Builder.class);

    WebhookRequests.prepareWebhookHeaders(builder, webhook, "{}");

    verify(builder)
        .header("X-OM-Signature", "sha256=" + CommonUtil.calculateHMAC(ciphertext, "{}"));
  }

  @Test
  void postWebhookMessageUsesDefaultPostMethod() throws EventPublisherException {
    Destination<org.openmetadata.schema.type.ChangeEvent> destination =
        mock(Destination.class, CALLS_REAL_METHODS);
    SubscriptionDestination subscriptionDestination =
        new SubscriptionDestination().withId(UUID.randomUUID());
    Invocation.Builder builder = mock(Invocation.Builder.class);
    Response response = mock(Response.class);
    Response.StatusType statusInfo = mock(Response.StatusType.class);

    when(destination.getSubscriptionDestination()).thenReturn(subscriptionDestination);
    when(statusInfo.getReasonPhrase()).thenReturn("Created");
    when(response.getStatus()).thenReturn(201);
    when(response.getStatusInfo()).thenReturn(statusInfo);
    when(response.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(response.hasEntity()).thenReturn(false);
    when(response.getMediaType()).thenReturn(null);
    when(builder.post(any())).thenReturn(response);

    WebhookRequests.postWebhookMessage(destination, builder, Map.of("ok", true));

    SubscriptionStatus status =
        (SubscriptionStatus) destination.getSubscriptionDestination().getStatusDetails();
    assertEquals(SubscriptionStatus.Status.ACTIVE, status.getStatus());
  }

  @Test
  void postWebhookMessageTracksSuccessAndFailureStatuses() throws EventPublisherException {
    Destination<org.openmetadata.schema.type.ChangeEvent> destination =
        mock(Destination.class, CALLS_REAL_METHODS);
    SubscriptionDestination subscriptionDestination =
        new SubscriptionDestination().withId(UUID.randomUUID());
    Invocation.Builder builder = mock(Invocation.Builder.class);
    Response successResponse = mock(Response.class);
    Response.StatusType successStatusInfo = mock(Response.StatusType.class);
    Response failureResponse = mock(Response.class);
    Response.StatusType failureStatusInfo = mock(Response.StatusType.class);

    when(destination.getSubscriptionDestination()).thenReturn(subscriptionDestination);
    when(successStatusInfo.getReasonPhrase()).thenReturn("Accepted");
    when(successResponse.getStatus()).thenReturn(202);
    when(successResponse.getStatusInfo()).thenReturn(successStatusInfo);
    when(successResponse.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(successResponse.hasEntity()).thenReturn(true);
    when(successResponse.readEntity(String.class)).thenReturn("{\"ok\":true}");
    when(successResponse.getMediaType()).thenReturn(MediaType.APPLICATION_JSON_TYPE);
    when(builder.put(any())).thenReturn(successResponse);

    WebhookRequests.postWebhookMessage(
        destination, builder, Map.of("ok", true), Webhook.HttpMethod.PUT);

    SubscriptionStatus successStatus =
        (SubscriptionStatus) destination.getSubscriptionDestination().getStatusDetails();
    assertEquals(SubscriptionStatus.Status.ACTIVE, successStatus.getStatus());
    assertNotNull(successStatus.getLastSuccessfulAt());

    when(failureStatusInfo.getReasonPhrase()).thenReturn("Internal Server Error");
    when(failureResponse.getStatus()).thenReturn(500);
    when(failureResponse.getStatusInfo()).thenReturn(failureStatusInfo);
    when(failureResponse.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(failureResponse.hasEntity()).thenReturn(true);
    when(failureResponse.readEntity(String.class)).thenReturn("boom");
    when(failureResponse.getMediaType()).thenReturn(MediaType.TEXT_PLAIN_TYPE);
    when(builder.post(any())).thenReturn(failureResponse);

    EventPublisherException exception =
        assertThrows(
            EventPublisherException.class,
            () ->
                WebhookRequests.postWebhookMessage(
                    destination, builder, Map.of("ok", false), Webhook.HttpMethod.POST));
    assertTrue(exception.getMessage().contains("HTTP 500"));

    SubscriptionStatus failedStatus =
        (SubscriptionStatus) destination.getSubscriptionDestination().getStatusDetails();
    assertEquals(SubscriptionStatus.Status.AWAITING_RETRY, failedStatus.getStatus());
    assertEquals(500, failedStatus.getLastFailedStatusCode());
    assertEquals("Internal Server Error", failedStatus.getLastFailedReason());
  }

  // A busy target says so with 429 or 503; the failed send carries the refusal back itself.
  @Test
  void aTooManyRequestsAnswerCarriesItsRetryAfterBack() {
    Invocation.Builder builder = answeredWith(429, "Too Many Requests", "5");

    SendFailed failed =
        assertThrows(
            SendFailed.class,
            () -> WebhookRequests.postWebhookMessage(FakeDestination.of(WEBHOOK), builder, "{}"));

    assertEquals(
        Optional.of(new Refusal(429, Optional.of(Duration.ofSeconds(5)))),
        failed.refusal(),
        "the refusal the failed send carried back");
  }

  @Test
  void aFailedAnswerCarriesTheStatusItLeftBack() {
    Invocation.Builder builder = answeredWith(500, "Internal Server Error", null);

    SendFailed failed =
        assertThrows(
            SendFailed.class,
            () -> WebhookRequests.postWebhookMessage(FakeDestination.of(WEBHOOK), builder, "{}"));

    assertEquals(
        List.of(SubscriptionStatus.Status.AWAITING_RETRY, 500),
        List.of(failed.left().getStatus(), failed.left().getLastFailedStatusCode()),
        "the status the failed send carried back");
  }

  private static Invocation.Builder answeredWith(int status, String reason, String retryAfter) {
    Response.StatusType statusInfo = mock(Response.StatusType.class);
    when(statusInfo.getReasonPhrase()).thenReturn(reason);
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(status);
    when(response.getStatusInfo()).thenReturn(statusInfo);
    when(response.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(response.getHeaderString("Retry-After")).thenReturn(retryAfter);
    Invocation.Builder builder = mock(Invocation.Builder.class);
    when(builder.post(any())).thenReturn(response);
    return builder;
  }

  @Test
  void deliverTestWebhookMessageStoresDeliveryOutcome() {
    Destination<org.openmetadata.schema.type.ChangeEvent> destination =
        mock(Destination.class, CALLS_REAL_METHODS);
    SubscriptionDestination subscriptionDestination =
        new SubscriptionDestination().withId(UUID.randomUUID());
    Invocation.Builder builder = mock(Invocation.Builder.class);
    Response failureResponse = mock(Response.class);
    Response.StatusType failureStatusInfo = mock(Response.StatusType.class);
    when(destination.getSubscriptionDestination()).thenReturn(subscriptionDestination);
    when(failureStatusInfo.getReasonPhrase()).thenReturn("Bad Request");
    when(failureResponse.getStatus()).thenReturn(400);
    when(failureResponse.getStatusInfo()).thenReturn(failureStatusInfo);
    when(failureResponse.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(failureResponse.hasEntity()).thenReturn(true);
    when(failureResponse.readEntity(String.class)).thenReturn("bad request");
    when(failureResponse.getMediaType()).thenReturn(MediaType.TEXT_PLAIN_TYPE);
    when(builder.post(any())).thenReturn(failureResponse);

    WebhookRequests.deliverTestWebhookMessage(destination, builder, Map.of("ok", false));

    Object statusDetails = destination.getSubscriptionDestination().getStatusDetails();
    assertInstanceOf(TestDestinationStatus.class, statusDetails);
    TestDestinationStatus status = (TestDestinationStatus) statusDetails;
    assertEquals(TestDestinationStatus.Status.FAILED, status.getStatus());
    assertEquals(400, status.getStatusCode());
  }

  @Test
  void deliverTestWebhookMessageTracksPutSuccess() {
    Destination<org.openmetadata.schema.type.ChangeEvent> destination =
        mock(Destination.class, CALLS_REAL_METHODS);
    SubscriptionDestination subscriptionDestination =
        new SubscriptionDestination().withId(UUID.randomUUID());
    Invocation.Builder builder = mock(Invocation.Builder.class);
    Response response = mock(Response.class);
    Response.StatusType statusInfo = mock(Response.StatusType.class);

    when(destination.getSubscriptionDestination()).thenReturn(subscriptionDestination);
    when(statusInfo.getReasonPhrase()).thenReturn("No Content");
    when(response.getStatus()).thenReturn(204);
    when(response.getStatusInfo()).thenReturn(statusInfo);
    when(response.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(response.hasEntity()).thenReturn(false);
    when(response.getMediaType()).thenReturn(null);
    when(builder.put(any())).thenReturn(response);

    WebhookRequests.deliverTestWebhookMessage(
        destination, builder, Map.of("ok", true), Webhook.HttpMethod.PUT);

    TestDestinationStatus status =
        (TestDestinationStatus) destination.getSubscriptionDestination().getStatusDetails();
    assertEquals(TestDestinationStatus.Status.SUCCESS, status.getStatus());
    assertEquals(204, status.getStatusCode());
  }

  @Test
  void getTargetAppendsQueryParamsAndHeaders() {
    Client client = mock(Client.class);
    WebTarget target = mock(WebTarget.class);
    Invocation.Builder builder = mock(Invocation.Builder.class);
    Webhook webhook =
        new Webhook()
            .withEndpoint(URI.create("https://hooks.example.com"))
            .withQueryParams(Map.of("env", "test"))
            .withHeaders(Map.of("X-Custom", "true"))
            .withAuthType(
                Map.of("type", WebhookBearerAuth.Type.BEARER.value(), "secretKey", "plain-secret"));
    Map<String, String> authHeaders = Map.of("X-Auth-Params-Email", "admin@open-metadata.org");

    when(client.target(webhook.getEndpoint())).thenReturn(target);
    when(target.queryParam("env", "test")).thenReturn(target);

    try (MockedStatic<SecurityUtil> mockedSecurity = mockStatic(SecurityUtil.class)) {
      mockedSecurity
          .when(() -> SecurityUtil.authHeaders("admin@open-metadata.org"))
          .thenReturn(authHeaders);
      mockedSecurity.when(() -> SecurityUtil.addHeaders(target, authHeaders)).thenReturn(builder);

      Invocation.Builder returnedBuilder =
          WebhookRequests.getTarget(client, webhook, "{\"ok\":true}");

      assertSame(builder, returnedBuilder);
      verify(target).queryParam("env", "test");
      verify(builder).header(eq("X-Custom"), eq("true"));
      verify(builder).header(eq("X-OM-Signature"), startsWith("sha256="));
    }
  }

  @Test
  void addQueryParamsAppendsAllEntries() {
    WebTarget target = mock(WebTarget.class);
    when(target.queryParam("env", "test")).thenReturn(target);
    when(target.queryParam("team", "analytics")).thenReturn(target);

    WebTarget updated =
        WebhookRequests.addQueryParams(target, Map.of("env", "test", "team", "analytics"));

    assertSame(target, updated);
    verify(target).queryParam("env", "test");
    verify(target).queryParam("team", "analytics");
  }
}
