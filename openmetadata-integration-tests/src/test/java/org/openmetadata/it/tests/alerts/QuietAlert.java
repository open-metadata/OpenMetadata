package org.openmetadata.it.tests.alerts;

import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.schema.entity.events.EventSubscription;

/**
 * Brings an enabled alert to rest through the operator endpoint, so the server's runtime runs no
 * turn of it while a test reads or rewrites what it stored. A test never runs a turn itself.
 */
public final class QuietAlert {

  private QuietAlert() {}

  /**
   * Pauses the enabled alert, once a server lists it, and waits for a turn the server's runtime may
   * be running to end.
   */
  public static void pause(EventSubscription alert) {
    EventConsumers.pause(keyOf(alert));
    awaitTurnIsOver(alert);
  }

  /** Waits until the enabled alert is listed and no server runs a turn of it. */
  public static void awaitTurnIsOver(EventSubscription alert) {
    EventConsumers.awaitListed(alert.getId());
    EventConsumers.awaitNotRunning(keyOf(alert));
  }

  private static String keyOf(EventSubscription alert) {
    return alert.getId().toString();
  }
}
