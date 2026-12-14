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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.service.alerting.audience.WebhookRecipient;
import org.openmetadata.service.alerting.channel.SendFailed;
import org.openmetadata.service.events.consumer.EventPublisherException;

class GenericPublisherTest {

  @Test
  void sendMessageAttachesChangeEventWhenWebhookDeliveryFails() throws Exception {
    UUID destinationId = UUID.randomUUID();
    Webhook webhook = new Webhook().withEndpoint(URI.create("https://hooks.example.com/dead"));
    SubscriptionDestination destination =
        new SubscriptionDestination()
            .withId(destinationId)
            .withType(WEBHOOK)
            .withTimeout(10)
            .withReadTimeout(12)
            .withEnabled(true)
            .withConfig(webhook);
    EventSubscription eventSubscription =
        new EventSubscription().withId(UUID.randomUUID()).withName("test-alert");
    ChangeEvent event = new ChangeEvent().withId(UUID.randomUUID()).withEntityType("table");

    Response.StatusType statusInfo = mock(Response.StatusType.class);
    when(statusInfo.getReasonPhrase()).thenReturn("Not Found");
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(404);
    when(response.getStatusInfo()).thenReturn(statusInfo);
    when(response.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    when(response.hasEntity()).thenReturn(false);
    when(response.getMediaType()).thenReturn(null);

    Invocation.Builder builder = mock(Invocation.Builder.class);
    when(builder.post(any())).thenReturn(response);
    GenericPublisher publisher = new GenericPublisher(eventSubscription, destination, webhook);

    EventPublisherException exception;
    try (StubbedTargets targets = new StubbedTargets()) {
      WebhookRecipient recipient = targets.recipientAnsweredBy(builder);
      exception =
          assertThrows(
              EventPublisherException.class, () -> publisher.sendMessage(event, Set.of(recipient)));
    }

    // Without the pair, AbstractEventConsumer.handleFailedEvent bails out and never records the
    // failed event (logging "Change Event with Subscription is null ...").
    Pair<UUID, ChangeEvent> changeEventWithSubscription =
        exception.getChangeEventWithSubscription();
    assertNotNull(changeEventWithSubscription);
    assertEquals(destinationId, changeEventWithSubscription.getLeft());
    assertSame(event, changeEventWithSubscription.getRight());
  }

  // The target answers POST with 200 and PUT with 405, so only a POST leaves the destination
  // active.
  @Test
  void aDeliveryIsAPostWhateverItsDestinationConfigures() throws Exception {
    SubscriptionDestination destination = deliverToAPutDestination();

    assertEquals(
        SubscriptionStatus.Status.ACTIVE,
        ((SubscriptionStatus) destination.getStatusDetails()).getStatus(),
        "the target answered the POST with 200");
  }

  private static SubscriptionDestination deliverToAPutDestination() throws Exception {
    Webhook webhook =
        new Webhook()
            .withEndpoint(URI.create("https://hooks.example.com/put"))
            .withHttpMethod(Webhook.HttpMethod.PUT);
    SubscriptionDestination destination =
        new SubscriptionDestination()
            .withId(UUID.randomUUID())
            .withType(WEBHOOK)
            .withTimeout(10)
            .withReadTimeout(12)
            .withEnabled(true)
            .withConfig(webhook);
    Invocation.Builder builder = mock(Invocation.Builder.class);
    Response ok = answering(200, "OK");
    Response notAllowed = answering(405, "Method Not Allowed");
    when(builder.post(any())).thenReturn(ok);
    when(builder.put(any())).thenReturn(notAllowed);
    try (StubbedTargets targets = new StubbedTargets()) {
      WebhookRecipient recipient = targets.recipientAnsweredBy(builder);
      GenericPublisher publisher =
          new GenericPublisher(new EventSubscription(), destination, webhook);
      publisher.sendTo(publisher.prepare(new ChangeEvent().withId(UUID.randomUUID())), recipient);
    }
    return destination;
  }

  // A host nobody knows leaves the destination failed with a client error, and the failed send
  // carries that status back for the destination's health.
  @Test
  void aSendToAHostNobodyKnowsCarriesItsFailedStatusBack() throws Exception {
    Webhook webhook = new Webhook().withEndpoint(URI.create("https://nowhere.example.com/hook"));
    SubscriptionDestination destination =
        new SubscriptionDestination()
            .withId(UUID.randomUUID())
            .withType(WEBHOOK)
            .withEnabled(true)
            .withConfig(webhook);
    Invocation.Builder builder = mock(Invocation.Builder.class);
    when(builder.post(any()))
        .thenThrow(new ProcessingException(new UnknownHostException("nowhere.example.com")));
    GenericPublisher publisher =
        new GenericPublisher(new EventSubscription(), destination, webhook);

    SendFailed failed;
    try (StubbedTargets targets = new StubbedTargets()) {
      WebhookRecipient recipient = targets.recipientAnsweredBy(builder);
      Object prepared = publisher.prepare(new ChangeEvent().withId(UUID.randomUUID()));
      failed = assertThrows(SendFailed.class, () -> publisher.sendTo(prepared, recipient));
    }

    assertEquals(
        List.of(SubscriptionStatus.Status.FAILED, 400),
        List.of(failed.left().getStatus(), failed.left().getLastFailedStatusCode()),
        "the status the failed send carried back");
  }

  private static Response answering(int status, String reason) {
    Response.StatusType statusInfo = mock(Response.StatusType.class);
    when(statusInfo.getReasonPhrase()).thenReturn(reason);
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(status);
    when(response.getStatusInfo()).thenReturn(statusInfo);
    when(response.getStringHeaders()).thenReturn(new MultivaluedHashMap<>());
    return response;
  }
}
