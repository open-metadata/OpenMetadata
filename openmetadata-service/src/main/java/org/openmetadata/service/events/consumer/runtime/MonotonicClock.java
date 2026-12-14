package org.openmetadata.service.events.consumer.runtime;

/**
 * Local elapsed time, for turn deadlines and lease margins. It is never compared across servers;
 * every decision two servers share is made on the database's clock.
 */
@FunctionalInterface
public interface MonotonicClock {
  long nanos();

  static MonotonicClock system() {
    return System::nanoTime;
  }
}
