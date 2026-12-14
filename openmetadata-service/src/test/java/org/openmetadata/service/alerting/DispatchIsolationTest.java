package org.openmetadata.service.alerting;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.service.alerting.audience.Recipient;
import org.openmetadata.service.alerting.channel.Destination;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.channel.webhook.GenericPublisher;
import org.openmetadata.service.alerting.channel.webhook.StubbedTargets;
import org.openmetadata.service.events.consumer.EventPublisherException;

class DispatchIsolationTest {
  private static final ChangeEvent BROKEN = tableCreated();
  private static final ChangeEvent HEALTHY = tableCreated();

  @Test
  void oneDeadEndpointDoesNotSilenceTheRest() throws Exception {
    SubscriptionDestination destination = webhookDestination();
    GenericPublisher publisher =
        new GenericPublisher(
            new EventSubscription().withName("alert"),
            destination,
            (Webhook) destination.getConfig());
    Invocation.Builder dead = endpointAnswering(500, "Server Error");
    Invocation.Builder firstLive = endpointAnswering(200, "OK");
    Invocation.Builder secondLive = endpointAnswering(200, "OK");
    ChangeEvent event = new ChangeEvent().withId(UUID.randomUUID()).withEntityType("table");

    EventPublisherException failure;
    try (StubbedTargets targets = new StubbedTargets()) {
      Set<Recipient> recipients = new LinkedHashSet<>();
      recipients.add(targets.recipientAnsweredBy(dead));
      recipients.add(targets.recipientAnsweredBy(firstLive));
      recipients.add(targets.recipientAnsweredBy(secondLive));
      failure =
          assertThrows(
              EventPublisherException.class, () -> publisher.sendMessage(event, recipients));
    }

    verify(firstLive, times(1)).post(any());
    verify(secondLive, times(1)).post(any());
    assertSame(event, failure.getChangeEventWithSubscription().getRight());
    SubscriptionStatus status = (SubscriptionStatus) destination.getStatusDetails();
    assertEquals(SubscriptionStatus.Status.AWAITING_RETRY, status.getStatus());
    assertEquals(500, status.getLastFailedStatusCode());
  }

  @Test
  void anUnexpectedChannelErrorCostsOnlyItsEvent() {
    FakeDestination webhook =
        FakeDestination.of(WEBHOOK)
            .answering(
                () -> {
                  throw new IllegalStateException("template helper blew up");
                },
                FakeDestination.Answer.ok());
    RecordingDispatch dispatch = openedOver(webhook);

    dispatch.handle(List.of(BROKEN, HEALTHY));

    assertEquals(List.of(HEALTHY), webhook.sent(), "what went through");
  }

  @Test
  void anUnexpectedChannelErrorIsRecordedAgainstItsEvent() {
    FakeDestination webhook =
        FakeDestination.of(WEBHOOK)
            .answering(
                () -> {
                  throw new IllegalStateException("template helper blew up");
                },
                FakeDestination.Answer.ok());
    RecordingDispatch dispatch = openedOver(webhook);

    dispatch.handle(List.of(BROKEN, HEALTHY));

    assertSame(
        BROKEN,
        dispatch.failures.getFirst().getChangeEventWithSubscription().getRight(),
        "the event the failure was recorded against");
  }

  // A message that cannot even be made costs its event on that channel, never the batch.
  @Test
  void aMessageThatCannotBeMadeCostsOnlyItsEvent() {
    FakeDestination webhook =
        FakeDestination.of(WEBHOOK).failingToPrepare("template helper blew up");
    RecordingDispatch dispatch = openedOver(webhook);

    dispatch.handle(List.of(BROKEN, HEALTHY));

    assertEquals(
        List.of(1, 1),
        List.of(
            dispatch.ledger().pending().successEvents(),
            dispatch.ledger().pending().failedEvents()),
        "successful and failed events");
  }

  private static RecordingDispatch openedOver(FakeDestination destination) {
    EventSubscription alert =
        new EventSubscription()
            .withId(UUID.randomUUID())
            .withName("alert")
            .withAlertType(AlertType.NOTIFICATION)
            .withFilteringRules(new FilteringRules().withResources(List.of("table")))
            .withDestinations(List.of(destination.getSubscriptionDestination()));
    RecordingDispatch dispatch = new RecordingDispatch(alert);
    dispatch.openTurn(Map.of(destination.id(), destination));
    return dispatch;
  }

  // A turn closes its dispatch however it ends, and one publisher that fails to close costs the
  // others nothing.
  @Test
  void everyPublisherIsClosedWhenTheTurnEndsEvenIfOneFailsToClose() {
    FakeDestination first = FakeDestination.of(WEBHOOK).failingToClose("already closed");
    FakeDestination second = FakeDestination.of(WEBHOOK);
    RecordingDispatch dispatch = new RecordingDispatch();
    Map<UUID, Destination<ChangeEvent>> destinations = new LinkedHashMap<>();
    destinations.put(first.id(), first);
    destinations.put(second.id(), second);
    dispatch.openTurn(destinations);

    assertDoesNotThrow(dispatch::close, "a publisher that fails to close ends no turn");
    assertTrue(second.closed(), "the publisher after the one that failed to close was closed");
  }

  private static SubscriptionDestination webhookDestination() {
    return new SubscriptionDestination()
        .withId(UUID.randomUUID())
        .withType(WEBHOOK)
        .withTimeout(10)
        .withReadTimeout(12)
        .withEnabled(true)
        .withConfig(new Webhook().withEndpoint(URI.create("https://hooks.example.com/hook")));
  }

  private static Invocation.Builder endpointAnswering(int statusCode, String reason) {
    Response.StatusType statusInfo = mock(Response.StatusType.class);
    lenient().when(statusInfo.getReasonPhrase()).thenReturn(reason);
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(statusCode);
    when(response.getStatusInfo()).thenReturn(statusInfo);
    when(response.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(response.hasEntity()).thenReturn(false);
    Invocation.Builder builder = mock(Invocation.Builder.class);
    when(builder.post(any())).thenReturn(response);
    return builder;
  }

  private static ChangeEvent tableCreated() {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEntityType("table")
        .withEventType(EventType.ENTITY_CREATED)
        .withTimestamp(2L);
  }
}
