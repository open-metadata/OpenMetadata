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

import java.util.Optional;
import java.util.OptionalDouble;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.alerting.audience.AddressDirectory;
import org.openmetadata.service.alerting.content.render.ChannelRenderer;

/**
 * A channel whose provider documents how many messages a second one target takes: it is paced to
 * that until an admin sets another rate (ADR:2026-12-09-alert-targets-are-paced-per-channel-type).
 */
public record DocumentedRate(Channel channel, double messagesPerSecond) implements Channel {

  @Override
  public OptionalDouble documentedMessagesPerSecond() {
    return OptionalDouble.of(messagesPerSecond);
  }

  @Override
  public String id() {
    return channel.id();
  }

  @Override
  public Optional<String> unavailableBecause() {
    return channel.unavailableBecause();
  }

  @Override
  public boolean acceptsFiles() {
    return channel.acceptsFiles();
  }

  @Override
  public Optional<ChannelRenderer> renderer() {
    return channel.renderer();
  }

  @Override
  public Optional<Transport> transport() {
    return channel.transport();
  }

  @Override
  public AddressDirectory directory() {
    return channel.directory();
  }

  @Override
  public ConfigRules configRules() {
    return channel.configRules();
  }

  @Override
  public Destination<ChangeEvent> publisher(
      EventSubscription alert, SubscriptionDestination destination) {
    return channel.publisher(alert, destination);
  }
}
