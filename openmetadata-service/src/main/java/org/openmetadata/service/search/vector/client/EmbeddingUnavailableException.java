package org.openmetadata.service.search.vector.client;

/** Signals a recoverable embedding provider outage, including an open circuit. */
public class EmbeddingUnavailableException extends RuntimeException {
  public EmbeddingUnavailableException(String message) {
    super(message);
  }

  public EmbeddingUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
