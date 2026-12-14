package org.openmetadata.service.alerting.consumer;

/** How the consumer of an alert runs. */
public enum AlertConsumerKind {
  /** Reads the alert's events and sends each one its rules let through: the default. */
  EVENTS,
  /** Reads the alert's events and handles each batch itself. */
  BATCHES,
  /** Reads no events; runs on an interval and makes its own work for the window since its last run. */
  TIMED
}
