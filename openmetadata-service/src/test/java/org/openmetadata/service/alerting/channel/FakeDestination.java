package org.openmetadata.service.alerting.channel;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.Recipient;
import org.openmetadata.service.events.consumer.EventPublisherException;

/**
 * A destination a test holds. It answers each send with the next of its answers, and with the last
 * one again once they run out; it records what it prepared and sent, to whom, how many sends were
 * in flight at once, and whether it was closed. By default it is its own target and every send
 * goes through.
 */
public final class FakeDestination implements Destination<ChangeEvent> {
  private final SubscriptionDestination destination;
  private final Deque<Answer> answers = new ArrayDeque<>();
  private final List<ChangeEvent> sent = new ArrayList<>();
  private final List<Recipient> reached = new ArrayList<>();
  private Answer last = Answer.ok();
  private boolean requiresRecipients;
  private String closeFailure;
  private String brokenBecause;
  private String unpreparedBecause;
  private int attempts;
  private int prepared;
  private int inFlight;
  private int mostInFlight;
  private boolean closed;

  public FakeDestination(SubscriptionDestination destination) {
    this.destination = destination;
  }

  /** An enabled destination of {@code type}, with an id of its own. */
  public static FakeDestination of(SubscriptionType type) {
    return new FakeDestination(
        new SubscriptionDestination().withType(type).withId(UUID.randomUUID()).withEnabled(true));
  }

  /** Answers its sends with {@code script}, in order, then with the last one again. */
  public FakeDestination answering(Answer... script) {
    answers.addAll(List.of(script));
    last = script[script.length - 1];
    return this;
  }

  /** Sends to the recipients the alert's audience resolves to, not to itself. */
  public FakeDestination needingRecipients() {
    requiresRecipients = true;
    return this;
  }

  /** Throws {@code why} the first time it is asked whether it is enabled, before any send. */
  public FakeDestination brokenOnce(String why) {
    brokenBecause = why;
    return this;
  }

  /** Throws {@code why} the first time it is asked to make what it sends, as a template that cannot render. */
  public FakeDestination failingToPrepare(String why) {
    unpreparedBecause = why;
    return this;
  }

  /** Throws {@code why} when the dispatch releases it. */
  public FakeDestination failingToClose(String why) {
    closeFailure = why;
    return this;
  }

  public UUID id() {
    return destination.getId();
  }

  /** The events that went through, in order. */
  public List<ChangeEvent> sent() {
    return List.copyOf(sent);
  }

  /** Whom the sends that went through reached, in order; none when it is its own target. */
  public List<Recipient> reached() {
    return List.copyOf(reached);
  }

  /** How many sends were tried, whatever they came to. */
  public int attempts() {
    return attempts;
  }

  /** How many times it made what it sends. */
  public int prepared() {
    return prepared;
  }

  /** The most sends it had in flight at once. */
  public int mostInFlight() {
    return mostInFlight;
  }

  public boolean closed() {
    return closed;
  }

  @Override
  public Object prepare(ChangeEvent event) {
    prepared++;
    String unprepared = unpreparedBecause;
    unpreparedBecause = null;
    if (unprepared != null) {
      throw new IllegalStateException(unprepared);
    }
    return event;
  }

  @Override
  public void sendTo(Object prepared, Recipient recipient) throws EventPublisherException {
    attempts++;
    inFlight++;
    mostInFlight = Math.max(mostInFlight, inFlight);
    try {
      next().answer();
      sent.add((ChangeEvent) prepared);
      Optional.ofNullable(recipient).ifPresent(reached::add);
    } finally {
      inFlight--;
    }
  }

  @Override
  public void sendMessage(ChangeEvent event, Set<Recipient> recipients)
      throws EventPublisherException {
    sendTo(event, recipients.stream().findFirst().orElse(null));
  }

  @Override
  public void sendTestMessage() {}

  @Override
  public boolean requiresRecipients() {
    return requiresRecipients;
  }

  @Override
  public SubscriptionDestination getSubscriptionDestination() {
    return destination;
  }

  @Override
  public EventSubscription getEventSubscriptionForDestination() {
    return null;
  }

  @Override
  public void close() {
    closed = true;
    if (closeFailure != null) {
      throw new IllegalStateException(closeFailure);
    }
  }

  @Override
  public boolean getEnabled() {
    String broken = brokenBecause;
    brokenBecause = null;
    if (broken != null) {
      throw new IllegalStateException(broken);
    }
    return !Boolean.FALSE.equals(destination.getEnabled());
  }

  private Answer next() {
    return answers.isEmpty() ? last : answers.removeFirst();
  }

  /** How one send is answered. */
  @FunctionalInterface
  public interface Answer {
    void answer() throws EventPublisherException;

    /** The send goes through. */
    static Answer ok() {
      return () -> {};
    }

    /** The send fails with {@code reason}. */
    static Answer fails(String reason) {
      return () -> {
        throw new EventPublisherException(reason);
      };
    }

    /** The target answers {@code status}, 429 or 503, with this Retry-After header, or null. */
    static Answer refused(int status, String retryAfter) {
      return () -> {
        throw new SendFailed(
            "refused with " + status, null, Optional.of(Refusal.of(status, retryAfter)));
      };
    }

    /** The target's host refuses the connection: the send fails at once. */
    static Answer connectionRefused() {
      return () -> {
        throw new EventPublisherException(
            "connection refused", new ConnectException("Connection refused"));
      };
    }

    /** The target never answers: the send times out. */
    static Answer noAnswer() {
      return () -> {
        throw new EventPublisherException(
            "no answer", new SocketTimeoutException("Read timed out"));
      };
    }
  }
}
