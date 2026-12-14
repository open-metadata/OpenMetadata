/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.alerting.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.SubscriptionAction;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.entity.events.SubscriptionStatus;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.AddressDirectory;
import org.openmetadata.service.alerting.audience.EmailRecipient;
import org.openmetadata.service.alerting.audience.Recipient;
import org.openmetadata.service.alerting.audience.RecipientResolver;
import org.openmetadata.service.alerting.audience.Recipients;
import org.openmetadata.service.alerting.channel.Channel;
import org.openmetadata.service.alerting.channel.FakeChannel;
import org.openmetadata.service.alerting.channel.FakeDestination;
import org.openmetadata.service.alerting.content.EventContent;

class ChannelDispatchTest {
  private static final ChangeEvent EVENT = new ChangeEvent().withId(UUID.randomUUID());
  private static final EventContent CONTENT = new EventContent(EVENT, new EventSubscription());
  private static final Recipient ALICE = new EmailRecipient("alice@corp.com", "alice");
  private static final Recipient BOB = new EmailRecipient("bob@corp.com", "bob");
  private final TurnHealth health = new TurnHealth();
  private final FakeChannel channel = new FakeChannel();
  private final TargetRates unpaced = new TargetRates(type -> Optional.empty(), () -> 0L);

  // A destination that is its own target has an outcome, so it has a health of its own.
  @Test
  void aDestinationThatIsItsOwnTargetHasAHealth() throws Exception {
    FakeDestination feed = email();

    dispatch(Set.of(), feed).send(EVENT, CONTENT);

    assertEquals(SubscriptionStatus.Status.ACTIVE, statusOf(feed).getStatus());
  }

  // Asked of the channel once, before anyone is looked up or anything is rendered.
  @Test
  void anUnavailableChannelLooksNobodyUp() throws Exception {
    List<SubscriptionDestination> asked = new ArrayList<>();
    RecipientResolver resolver =
        answering(
            (event, destination) -> {
              asked.add(destination);
              return Recipients.none();
            });

    new ChannelDispatch(
            channel.unavailableBecause("the mail server is not enabled"),
            List.of(email().needingRecipients()),
            resolver,
            health,
            unpaced,
            wait -> {})
        .send(EVENT, CONTENT);

    assertEquals(List.of(), asked, "destinations looked up");
  }

  @Test
  void anUnavailableChannelFailsTheEventWithItsReason() throws Exception {
    FakeDestination email = email().needingRecipients();

    ChannelResult result =
        dispatch(channel.unavailableBecause("the mail server is not enabled"), Set.of(ALICE), email)
            .send(EVENT, CONTENT);

    assertNotAttempted("the mail server is not enabled", email, result);
  }

  @Test
  void anUnavailableChannelSendsNothing() throws Exception {
    FakeDestination email = email().needingRecipients();

    dispatch(channel.unavailableBecause("the mail server is not enabled"), Set.of(ALICE), email)
        .send(EVENT, CONTENT);

    assertEquals(List.of(0, 0), List.of(email.prepared(), email.attempts()), "prepared and sent");
  }

  // A report whose file could not be produced sends nothing through a channel that carries
  // files. A channel that never carries files sends its message, as it always has.
  @Test
  void aRequiredFileMissingIsNotAttemptedWhereFilesAreAccepted() throws Exception {
    FakeDestination report = email().needingRecipients();

    ChannelResult result =
        dispatch(channel.carryingFiles(), Set.of(ALICE), report).send(EVENT, fileNotProduced());

    assertNotAttempted("the file it carries could not be produced", report, result);
  }

  @Test
  void aRequiredFileMissingIsSentWhereFilesAreNotAccepted() throws Exception {
    FakeDestination email = email().needingRecipients();

    dispatch(channel, Set.of(ALICE), email).send(EVENT, fileNotProduced());

    assertEquals(List.of(ALICE), email.reached(), "reached without the file");
  }

  // An audience the channel reaches nobody in sends nothing: the event failed, and the destination
  // reads why.
  @Test
  void nobodyToSendToFailsTheEvent() throws Exception {
    FakeDestination owners = email().needingRecipients();
    owners.getSubscriptionDestination().withCategory(SubscriptionCategory.OWNERS);

    ChannelResult result = dispatch(Set.of(), owners).send(EVENT, CONTENT);

    assertNotAttempted("no Owners with an Email address", owners, result);
  }

  // Reaching someone for one event of the turn is enough to read delivered; the event that had
  // nobody still failed.
  @Test
  void aDestinationThatReachedSomeoneInTheTurnReadsActive() throws Exception {
    FakeDestination owners = email().needingRecipients();
    owners.getSubscriptionDestination().withCategory(SubscriptionCategory.OWNERS);

    dispatch(Set.of(ALICE), owners).send(EVENT, CONTENT);
    dispatch(Set.of(), owners).send(EVENT, CONTENT);

    assertEquals(SubscriptionStatus.Status.ACTIVE, statusOf(owners).getStatus());
  }

  @Test
  void aFailingTargetCostsOnlyItself() throws Exception {
    FakeDestination owners =
        email()
            .needingRecipients()
            .answering(FakeDestination.Answer.ok(), FakeDestination.Answer.fails("mailbox full"));

    dispatch(Set.of(ALICE, BOB), owners).send(EVENT, CONTENT);

    assertEquals(List.of(ALICE), owners.reached(), "reached despite bob's failure");
  }

  @Test
  void aFailingTargetIsNamedInItsDestinationsHealth() throws Exception {
    FakeDestination owners =
        email()
            .needingRecipients()
            .answering(FakeDestination.Answer.ok(), FakeDestination.Answer.fails("mailbox full"));

    dispatch(Set.of(ALICE, BOB), owners).send(EVENT, CONTENT);

    assertEquals(
        "1 of 2 recipients failed. bob: mailbox full", statusOf(owners).getLastFailedReason());
  }

  // Every target of an event is done before the next one starts, so the next event never starts
  // early and what each send learned is recorded in target order.
  @Test
  void theTargetsOfOneEventAreSentOneAfterAnother() throws Exception {
    FakeDestination owners = email().needingRecipients();

    dispatch(people(6), owners).send(EVENT, CONTENT);

    assertEquals(1, owners.mostInFlight(), "the most sends in flight at once");
  }

  // Two destinations of one channel that lead to one person send to them once, through the one
  // the alert declares first, which also makes what is sent.
  @Test
  void aTargetTwoDestinationsShareIsSentToThroughTheOneDeclaredFirst() throws Exception {
    FakeDestination first = email().needingRecipients();
    FakeDestination second = email().needingRecipients();

    new ChannelDispatch(
            channel,
            List.of(first, second),
            answering((event, destination) -> Recipients.of(ALICE)),
            health,
            unpaced,
            wait -> {})
        .send(EVENT, CONTENT);

    assertEquals(
        List.of(List.of(ALICE), List.of()),
        List.of(first.reached(), second.reached()),
        "whom each destination sent to");
  }

  @Test
  void whatTwoDestinationsSendIsMadeOnceByTheOneDeclaredFirst() throws Exception {
    FakeDestination first = email().needingRecipients();
    FakeDestination second = email().needingRecipients();

    new ChannelDispatch(
            channel,
            List.of(first, second),
            answering((event, destination) -> Recipients.of(ALICE)),
            health,
            unpaced,
            wait -> {})
        .send(EVENT, CONTENT);

    assertEquals(List.of(1, 0), List.of(first.prepared(), second.prepared()), "made by each");
  }

  // A team that could not be read fails its destination; the people who were found still receive.
  @Test
  void aLookupFailureLeavesTheFoundRecipientsTheirSend() throws Exception {
    FakeDestination owners = email().needingRecipients();

    teamUnreadable(owners).send(EVENT, CONTENT);

    assertEquals(List.of(ALICE), owners.reached(), "reached though the team could not be read");
  }

  @Test
  void aLookupFailureFailsItsDestinationWithTheReason() throws Exception {
    FakeDestination owners = email().needingRecipients();

    teamUnreadable(owners).send(EVENT, CONTENT);

    String reason = statusOf(owners).getLastFailedReason();
    assertTrue(reason.contains("team A: no answer"), "the reason names the team: " + reason);
  }

  private ChannelDispatch teamUnreadable(FakeDestination owners) {
    return new ChannelDispatch(
        channel,
        List.of(owners),
        answering(
            (event, destination) ->
                Recipients.of(ALICE).and(Recipients.failed("team A: no answer"))),
        health,
        unpaced,
        wait -> {});
  }

  private static EventContent fileNotProduced() {
    EventContent fileNotProduced = mock(EventContent.class);
    when(fileNotProduced.requiredFileMissing()).thenReturn(true);
    return fileNotProduced;
  }

  private static Set<Recipient> people(int howMany) {
    Set<Recipient> people = new LinkedHashSet<>();
    for (int person = 0; person < howMany; person++) {
      people.add(new EmailRecipient("person" + person + "@corp.com", "person" + person));
    }
    return people;
  }

  private ChannelDispatch dispatch(Set<Recipient> found, FakeDestination destination) {
    return dispatch(channel, found, destination);
  }

  private ChannelDispatch dispatch(
      Channel through, Set<Recipient> found, FakeDestination destination) {
    return new ChannelDispatch(
        through,
        List.of(destination),
        answering((event, of) -> Recipients.of(found)),
        health,
        unpaced,
        wait -> {});
  }

  private static FakeDestination email() {
    return FakeDestination.of(SubscriptionType.EMAIL);
  }

  private static void assertNotAttempted(
      String why, FakeDestination destination, ChannelResult result) {
    ChannelResult.Failed failed =
        assertInstanceOf(ChannelResult.Failed.class, result, "nothing went out, so it failed");
    assertEquals(destination.id(), failed.failure().destinationId());
    assertTrue(
        failed.failure().reason().contains("Not attempted: " + why), failed.failure().reason());
  }

  private SubscriptionStatus statusOf(FakeDestination destination) {
    Map<UUID, SubscriptionStatus> reported = new HashMap<>();
    health.reportTo((destinationId, outcome) -> reported.put(destinationId, outcome.status()));
    return reported.get(destination.id());
  }

  // Answers every lookup the way the test says, whatever the channel's directory and receivers.
  private static RecipientResolver answering(
      BiFunction<ChangeEvent, SubscriptionDestination, Recipients> answer) {
    return new RecipientResolver() {
      @Override
      public Recipients recipientsOf(
          ChangeEvent event,
          SubscriptionDestination destination,
          AddressDirectory directory,
          SubscriptionAction receivers) {
        return answer.apply(event, destination);
      }
    };
  }
}
