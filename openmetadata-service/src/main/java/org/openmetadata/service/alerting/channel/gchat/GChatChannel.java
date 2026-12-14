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

package org.openmetadata.service.alerting.channel.gchat;

import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.G_CHAT;

import org.openmetadata.schema.type.profile.SubscriptionConfig;
import org.openmetadata.service.alerting.channel.Channel;
import org.openmetadata.service.alerting.channel.ComposedChannel;
import org.openmetadata.service.alerting.channel.DocumentedRate;
import org.openmetadata.service.alerting.channel.webhook.HttpWebhookTransport;
import org.openmetadata.service.alerting.channel.webhook.SecretWebhookConfigRules;
import org.openmetadata.service.alerting.channel.webhook.WebhookAddresses;
import org.openmetadata.service.alerting.channel.webhook.WebhookConfigRules;

/** Google Chat messages, posted through an incoming webhook as cards. */
public final class GChatChannel {
  // Google Chat's webhook quickstart: webhooks share the space's quota of one write a second.
  private static final double MESSAGES_PER_SECOND = 1.0;

  private GChatChannel() {}

  public static Channel create() {
    return new DocumentedRate(
        new ComposedChannel(
            G_CHAT.value(),
            GChatCardRenderer::create,
            HttpWebhookTransport.shared(),
            new WebhookAddresses(SubscriptionConfig::getgChat),
            new SecretWebhookConfigRules(),
            (alert, destination, renderer) ->
                new GChatPublisher(
                    alert, destination, WebhookConfigRules.stored(destination), renderer)),
        MESSAGES_PER_SECOND);
  }
}
