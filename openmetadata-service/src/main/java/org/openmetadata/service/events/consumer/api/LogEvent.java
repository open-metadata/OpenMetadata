package org.openmetadata.service.events.consumer.api;

import java.time.Instant;

/** One stored change event, as a consumer reads it. */
public record LogEvent(
    long offset,
    String entityType,
    String eventType,
    String author,
    Instant writtenAt,
    String json) {}
