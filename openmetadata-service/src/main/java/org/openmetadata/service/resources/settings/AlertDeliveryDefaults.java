package org.openmetadata.service.resources.settings;

import org.openmetadata.schema.configuration.AlertDeliverySettings;
import org.openmetadata.schema.configuration.MessagesPerSecond;
import org.openmetadata.service.alerting.channel.Channel;
import org.openmetadata.service.alerting.channel.Channels;

/**
 * The rate each channel type paces one target to until an admin sets another: the limit its
 * provider documents for one channel, space or webhook, as each channel states it. A channel whose
 * provider documents none is not paced; a target of it that refuses is still slowed down
 * (ADR:2026-12-09-alert-targets-are-paced-per-channel-type).
 */
public final class AlertDeliveryDefaults {
  private AlertDeliveryDefaults() {}

  public static AlertDeliverySettings settings() {
    MessagesPerSecond rates = new MessagesPerSecond();
    for (Channel channel : Channels.registered()) {
      channel
          .documentedMessagesPerSecond()
          .ifPresent(rate -> rates.setAdditionalProperty(channel.id(), rate));
    }
    return new AlertDeliverySettings().withMessagesPerSecond(rates);
  }
}
