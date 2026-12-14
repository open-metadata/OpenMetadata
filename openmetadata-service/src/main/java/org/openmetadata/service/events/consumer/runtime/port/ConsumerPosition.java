package org.openmetadata.service.events.consumer.runtime.port;

import org.openmetadata.service.events.consumer.api.ConsumerKey;

/** A consumer's committed position: every event at or below it has been handled. */
public record ConsumerPosition(ConsumerKey key, long offset) {}
