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

package org.openmetadata.service.alerting.channel;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.AddressDirectory;
import org.openmetadata.service.alerting.audience.Recipient;
import org.openmetadata.service.alerting.content.render.ChannelRenderer;

/**
 * A channel found through the service loader, as one from another module would be. Each publisher
 * it builds keeps what was sent through it, so a test reads what it sent from the publisher the
 * registry built for it.
 */
public final class RecordingChannels implements ChannelProvider {
  public static final String ID = "test.recording";

  @Override
  public List<Channel> channels() {
    return List.of(new RecordingChannel());
  }

  private static final class RecordingChannel implements Channel {
    @Override
    public String id() {
      return ID;
    }

    @Override
    public Optional<ChannelRenderer> renderer() {
      return Optional.empty();
    }

    @Override
    public Optional<Transport> transport() {
      return Optional.empty();
    }

    @Override
    public AddressDirectory directory() {
      return AddressDirectory.NONE;
    }

    @Override
    public ConfigRules configRules() {
      throw new UnsupportedOperationException();
    }

    @Override
    public Destination<ChangeEvent> publisher(
        EventSubscription alert, SubscriptionDestination destination) {
      return new RecordingPublisher(alert, destination);
    }
  }

  /** A publisher of the recording channel, which keeps what was sent through it. */
  public record RecordingPublisher(
      EventSubscription alert, SubscriptionDestination destination, List<ChangeEvent> sent)
      implements Destination<ChangeEvent> {
    RecordingPublisher(EventSubscription alert, SubscriptionDestination destination) {
      this(alert, destination, new CopyOnWriteArrayList<>());
    }

    @Override
    public void sendMessage(ChangeEvent event, Set<Recipient> recipients) {
      sent.add(event);
    }

    @Override
    public void sendTestMessage() {}

    @Override
    public boolean requiresRecipients() {
      return false;
    }

    @Override
    public SubscriptionDestination getSubscriptionDestination() {
      return destination;
    }

    @Override
    public EventSubscription getEventSubscriptionForDestination() {
      return alert;
    }

    @Override
    public void close() {}

    @Override
    public boolean getEnabled() {
      return true;
    }
  }
}
