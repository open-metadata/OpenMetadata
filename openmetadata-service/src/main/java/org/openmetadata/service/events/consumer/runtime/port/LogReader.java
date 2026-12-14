package org.openmetadata.service.events.consumer.runtime.port;

import java.util.List;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LogEvent;

/** The only reader of {@code change_event}. */
public interface LogReader {
  /** Offsets, entity types, times and sizes of the rows from this offset, inclusive; no JSON. */
  ScanPage scan(long fromInclusive, int maxRows);

  /**
   * The events of the interest after {@code after} and at most {@code upTo}, in offset order:
   * at most {@code maxRows} rows and {@code maxBytes} bytes of JSON, and always the first.
   */
  List<LogEvent> read(Interest interest, long after, long upTo, int maxRows, long maxBytes);

  /** The oldest offset the log still holds; 0 when it is empty. */
  long oldestOffset();

  /** The newest offset the log holds; 0 when it is empty. */
  long newestOffset();

  /** The database's clock, in milliseconds. */
  long databaseNow();
}
