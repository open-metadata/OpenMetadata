package org.openmetadata.service.resources.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.service.exception.BadRequestException;

/**
 * An admin's alert delivery settings are stored only with rates above zero, for channel types this
 * server has registered.
 */
class AlertDeliverySettingsCheckTest {

  @ParameterizedTest(name = "a rate of {0}")
  @ValueSource(doubles = {0.0, -1.0})
  void aRateThatIsNotAboveZeroIsRefusedWithABadRequest(double rate) {
    Map<String, Object> written =
        Map.of("messagesPerSecond", Map.of("Slack", rate, "MsTeams", 4.0));

    BadRequestException refused =
        assertThrows(
            BadRequestException.class, () -> AlertDeliverySettingsCheck.validated(written));

    assertEquals(
        "Invalid alert delivery settings: messagesPerSecond must be above zero for Slack",
        refused.getMessage(),
        "the refusal names the channel type whose rate is not above zero");
  }

  @Test
  void aRateForAChannelTypeNoChannelAnswersToIsRefusedWithABadRequest() {
    Map<String, Object> written =
        Map.of("messagesPerSecond", Map.of("Slak", 1.0, "Slack", 1.0, "Teams", 4.0));

    BadRequestException refused =
        assertThrows(
            BadRequestException.class, () -> AlertDeliverySettingsCheck.validated(written));

    assertEquals(
        "Invalid alert delivery settings: messagesPerSecond names no registered channel type:"
            + " Slak, Teams",
        refused.getMessage(),
        "the refusal names every channel type no registered channel answers to");
  }

  @Test
  void ratesAboveZeroAreStoredAsWritten() {
    Map<String, Object> written = Map.of("messagesPerSecond", Map.of("Slack", 0.5, "MsTeams", 4.0));

    assertEquals(
        Map.of("Slack", 0.5, "MsTeams", 4.0),
        AlertDeliverySettingsCheck.validated(written)
            .getMessagesPerSecond()
            .getAdditionalProperties(),
        "every rate kept as the admin wrote it");
  }
}
