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

package org.openmetadata.service.resources.settings;

import java.util.List;
import java.util.Map;
import org.openmetadata.schema.configuration.AlertDeliverySettings;
import org.openmetadata.schema.configuration.MessagesPerSecond;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.alerting.channel.Channels;
import org.openmetadata.service.exception.BadRequestException;

/**
 * Checks the alert delivery settings an admin writes. Each rate is for a channel type this server
 * has registered, and is a number of messages a second above zero, as the schema says; the
 * generated map of rates carries no constraint of its own. A misspelt channel type would otherwise
 * be stored and pace nothing, and a rate of zero would pace its channel type to one message, ever.
 */
public final class AlertDeliverySettingsCheck {
  private AlertDeliverySettingsCheck() {}

  /** The settings {@code configValue} holds, or a 400 when they are not valid. */
  public static AlertDeliverySettings validated(Object configValue) {
    AlertDeliverySettings settings;
    try {
      JsonUtils.validateJsonSchema(configValue, AlertDeliverySettings.class);
      settings = JsonUtils.convertValue(configValue, AlertDeliverySettings.class);
    } catch (IllegalArgumentException ex) {
      throw new BadRequestException("Invalid alert delivery settings", ex);
    }
    Map<String, Double> rates = ratesOf(settings.getMessagesPerSecond());
    List<String> unknown = unknownChannelTypes(rates);
    if (!unknown.isEmpty()) {
      throw new BadRequestException(
          "Invalid alert delivery settings: messagesPerSecond names no registered channel type: "
              + String.join(", ", unknown));
    }
    List<String> notPositive = notPositive(rates);
    if (!notPositive.isEmpty()) {
      throw new BadRequestException(
          "Invalid alert delivery settings: messagesPerSecond must be above zero for "
              + String.join(", ", notPositive));
    }
    return settings;
  }

  private static Map<String, Double> ratesOf(MessagesPerSecond rates) {
    return rates == null ? Map.of() : rates.getAdditionalProperties();
  }

  // Channels are added by a distribution, so the registry, not a fixed list, says which exist.
  private static List<String> unknownChannelTypes(Map<String, Double> rates) {
    return rates.keySet().stream().filter(type -> Channels.of(type).isEmpty()).sorted().toList();
  }

  // A channel type with no value is not paced, so only a value that is there is checked.
  private static List<String> notPositive(Map<String, Double> rates) {
    return rates.entrySet().stream()
        .filter(rate -> rate.getValue() != null && !(rate.getValue() > 0))
        .map(Map.Entry::getKey)
        .sorted()
        .toList();
  }
}
