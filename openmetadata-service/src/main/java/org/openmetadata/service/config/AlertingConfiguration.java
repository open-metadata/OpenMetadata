package org.openmetadata.service.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;

/**
 * The {@code alerting} block of a configuration written for an earlier release. Every setting it
 * held is retired: alerts now run on the change event runtime, which sends every delivery with the
 * method its destination configures, waits for the mail server's answer, and sends to one target
 * at a time. The settings are still accepted, so an existing file parses; they are ignored, and a
 * server says so once at startup.
 */
@Getter
@Setter
public class AlertingConfiguration {
  @JsonProperty private Object tickTimeBudgetSeconds;
  @JsonProperty private Object skipUnreachableTargetWithinTick;
  @JsonProperty private Object honourWebhookMethod;
  @JsonProperty private Object awaitEmailOutcome;
  @JsonProperty private Object targetSendConcurrency;

  /** The retired settings this configuration still sets, which a server ignores. */
  @JsonIgnore
  public List<String> retiredSettingsInUse() {
    Map<String, Object> retired = new LinkedHashMap<>();
    retired.put("tickTimeBudgetSeconds", tickTimeBudgetSeconds);
    retired.put("skipUnreachableTargetWithinTick", skipUnreachableTargetWithinTick);
    retired.put("honourWebhookMethod", honourWebhookMethod);
    retired.put("awaitEmailOutcome", awaitEmailOutcome);
    retired.put("targetSendConcurrency", targetSendConcurrency);
    return retired.entrySet().stream()
        .filter(setting -> setting.getValue() != null)
        .map(Map.Entry::getKey)
        .toList();
  }
}
