package org.openmetadata.service.events.consumer.api;

/** Reads the log in offset order. */
public non-sealed interface LogConsumer extends ChangeEventConsumer {
  /** Read before every turn. A definition change takes effect at the next turn. */
  Interest interest();

  TurnResult drain(LogTurn turn) throws ConsumerFailure, LeaseLost;

  /**
   * The runtime sets an event aside when turns that reached it keep dying. The consumer records
   * why, in the transaction that moves the position past it.
   */
  default void setAside(LogEvent event, TurnTransaction tx) {}
}
