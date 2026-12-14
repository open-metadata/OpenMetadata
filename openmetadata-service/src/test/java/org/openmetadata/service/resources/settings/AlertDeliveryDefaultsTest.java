package org.openmetadata.service.resources.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType;

/** Each channel type is paced at the limit its provider documents; the others are not paced. */
class AlertDeliveryDefaultsTest {

  @Test
  void slackGoogleChatAndTeamsArePacedAtTheirDocumentedLimitsAndNothingElseIs() {
    assertEquals(
        Map.of(
            SubscriptionType.SLACK.value(), 1.0,
            SubscriptionType.G_CHAT.value(), 1.0,
            SubscriptionType.MS_TEAMS.value(), 4.0),
        AlertDeliveryDefaults.settings().getMessagesPerSecond().getAdditionalProperties());
  }
}
