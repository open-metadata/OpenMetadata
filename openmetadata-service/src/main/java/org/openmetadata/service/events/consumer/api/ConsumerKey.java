package org.openmetadata.service.events.consumer.api;

/** A consumer's stable name: its claim row, its position and its metrics are keyed by it. */
public record ConsumerKey(String value) {
  public ConsumerKey {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("A consumer key is not blank");
    }
  }
}
