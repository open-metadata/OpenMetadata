package org.openmetadata.service.alerting.channel;

import java.util.Optional;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.AddressDirectory;
import org.openmetadata.service.alerting.content.render.ChannelRenderer;
import org.openmetadata.service.alerting.content.render.NotificationMessage;

/**
 * A channel a test sets up: available unless told otherwise, sending the event as it is, reaching
 * nobody through a directory, and either reaching each target on its own or every target through
 * one server. Destinations are the test's own, so it builds no publisher.
 */
public final class FakeChannel implements Channel {
  private String unavailableBecause;
  private boolean acceptsFiles;
  private boolean oneServer;

  /** Cannot send, for {@code why}. */
  public FakeChannel unavailableBecause(String why) {
    unavailableBecause = why;
    return this;
  }

  /** Carries the file an alert produces. */
  public FakeChannel carryingFiles() {
    acceptsFiles = true;
    return this;
  }

  /** Reaches every target through one server, as a mail channel does. */
  public FakeChannel throughOneServer() {
    oneServer = true;
    return this;
  }

  @Override
  public String id() {
    return "fake";
  }

  @Override
  public Optional<String> unavailableBecause() {
    return Optional.ofNullable(unavailableBecause);
  }

  @Override
  public boolean acceptsFiles() {
    return acceptsFiles;
  }

  @Override
  public Optional<ChannelRenderer> renderer() {
    return Optional.empty();
  }

  @Override
  public Optional<Transport> transport() {
    return Optional.of(new OneServerOrMany(oneServer));
  }

  @Override
  public AddressDirectory directory() {
    return AddressDirectory.NONE;
  }

  @Override
  public ConfigRules configRules() {
    throw new UnsupportedOperationException("a fake channel judges no configuration");
  }

  @Override
  public Destination<ChangeEvent> publisher(
      EventSubscription alert, SubscriptionDestination destination) {
    throw new UnsupportedOperationException("a fake channel's destinations are the test's own");
  }

  private record OneServerOrMany(boolean oneServerForEveryTarget) implements Transport {
    @Override
    public void deliver(NotificationMessage message, SubscriptionDestination destination) {
      throw new UnsupportedOperationException("a fake channel sends through its destinations");
    }
  }
}
