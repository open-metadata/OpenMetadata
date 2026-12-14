package org.openmetadata.service.events.consumer.api;

/**
 * The rows the runtime keeps for a consumer beside the consumer's own records, by their extension
 * name and schema: its position and the note of a turn in progress. The runtime owns them; a
 * consumer may read them, and an alert's records sit beside them under keys of its own.
 */
public final class ConsumerRows {
  public static final String POSITION = "eventSubscription.Offset";
  public static final String POSITION_SCHEMA = "eventSubscriptionOffset";
  public static final String IN_PROGRESS = "eventSubscription.inProgress";
  public static final String IN_PROGRESS_SCHEMA = "alertEventInProgress";

  private ConsumerRows() {}
}
