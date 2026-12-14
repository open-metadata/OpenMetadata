package org.openmetadata.service.events.consumer.api;

/** A turn that failed in a way the consumer reports: only this consumer backs off. */
public final class ConsumerFailure extends Exception {
  public ConsumerFailure(String message, Throwable cause) {
    super(message, cause);
  }
}
