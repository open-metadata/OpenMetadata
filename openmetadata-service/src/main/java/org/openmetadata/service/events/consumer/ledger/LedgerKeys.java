package org.openmetadata.service.events.consumer.ledger;

import java.util.List;
import org.openmetadata.service.events.consumer.api.ConsumerRows;

/**
 * The keys of an alert's rows in `change_event_consumers`: its own records, the counters and the
 * destinations' health, beside the runtime's rows for it.
 */
public final class LedgerKeys {
  /** The runtime's position row, where an alert also keeps the time it started from. */
  public static final String POSITION = ConsumerRows.POSITION;

  public static final String COUNTERS = "eventSubscription.metrics";
  public static final String HEALTH = "eventSubscription.health";

  static final String POSITION_SCHEMA = ConsumerRows.POSITION_SCHEMA;
  static final String COUNTERS_SCHEMA = "alertMetrics";
  static final String HEALTH_SCHEMA = "alertHealth";

  private LedgerKeys() {}

  /** Every row an alert has, the runtime's and its own. */
  public static List<String> all() {
    return List.of(POSITION, ConsumerRows.IN_PROGRESS, COUNTERS, HEALTH);
  }
}
