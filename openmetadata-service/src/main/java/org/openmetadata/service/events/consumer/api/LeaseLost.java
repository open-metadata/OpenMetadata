package org.openmetadata.service.events.consumer.api;

/** The turn no longer holds its consumer; another server may already run it. Expected control flow. */
public final class LeaseLost extends Exception {
  public LeaseLost(String message) {
    super(message);
  }
}
