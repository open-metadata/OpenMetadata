package org.openmetadata.service.events.consumer.api;

import java.time.Duration;

/** Runs on an interval, without reading the log: credit alerts, reports, retries. */
public non-sealed interface TimedConsumer extends ChangeEventConsumer {
  Duration interval();

  TurnResult run(TimedTurn turn) throws ConsumerFailure, LeaseLost;
}
