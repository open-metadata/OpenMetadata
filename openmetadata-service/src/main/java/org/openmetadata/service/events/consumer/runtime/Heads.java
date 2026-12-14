package org.openmetadata.service.events.consumer.runtime;

import java.util.HashMap;
import java.util.Map;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.runtime.port.ScanPage.ScannedRow;

/**
 * The scanned head of the log and of each entity type, swapped whole. Types not seen since this
 * server started count as at the head the server started from, so a consumer behind it gets one
 * turn that finds out.
 */
record Heads(long scanned, long floor, Map<String, Long> byType) {
  Heads {
    byType = Map.copyOf(byType);
  }

  static Heads startingAt(long offset) {
    return new Heads(offset, offset, Map.of());
  }

  Heads advance(Iterable<ScannedRow> rows) {
    long last = scanned;
    Map<String, Long> types = new HashMap<>(byType);
    for (ScannedRow row : rows) {
      last = Math.max(last, row.offset());
      types.merge(row.entityType(), row.offset(), Math::max);
    }
    return new Heads(last, floor, types);
  }

  /** The newest scanned offset of an event the interest can match. */
  long headOf(Interest interest) {
    return switch (interest) {
      case Interest.All all -> scanned;
      case Interest.Types types -> types.entityTypes().stream()
          .mapToLong(type -> byType.getOrDefault(type, floor))
          .max()
          .orElse(floor);
      case Interest.Nothing nothing -> floor;
    };
  }
}
