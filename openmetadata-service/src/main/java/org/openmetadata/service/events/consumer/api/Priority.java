package org.openmetadata.service.events.consumer.api;

/** Which workers may run a consumer: system consumers may also use the reserved one. */
public enum Priority {
  SYSTEM,
  STANDARD
}
