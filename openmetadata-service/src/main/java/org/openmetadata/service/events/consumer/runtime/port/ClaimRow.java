package org.openmetadata.service.events.consumer.runtime.port;

import java.time.Instant;
import java.util.Optional;
import org.openmetadata.service.events.consumer.api.ConsumerKey;

/** What a claim row says, for operators: who ran the last turn, when, and whether it is paused. */
public record ClaimRow(
    ConsumerKey key,
    boolean running,
    boolean paused,
    Optional<Instant> lastTurnEndedAt,
    Optional<String> lastTurnBy) {}
