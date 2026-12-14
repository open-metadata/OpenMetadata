package org.openmetadata.service.events.consumer.api;

/** One turn of a consumer, holding its lease. */
public interface Turn {
  /** Local and cheap. Check it before every effect outside the database. */
  Lease lease();

  /**
   * True once the turn's time is up, the server is stopping, or the lease is no longer held. An
   * event in progress is never interrupted: a consumer checks this between events.
   */
  boolean shouldStop();

  /**
   * Runs the work in one short transaction fenced by the turn's token, and commits it. Rows
   * written here are written exactly once. No call outside the database belongs inside it.
   */
  <T> T fenced(FencedWork<T> work) throws LeaseLost;
}
