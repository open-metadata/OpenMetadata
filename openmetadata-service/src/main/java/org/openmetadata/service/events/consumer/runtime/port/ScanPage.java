package org.openmetadata.service.events.consumer.runtime.port;

import java.util.List;

/** One page of the scan: the rows from the scan's position, inclusive, in offset order. */
public record ScanPage(List<ScannedRow> rows) {
  public ScanPage {
    rows = List.copyOf(rows);
  }

  /**
   * Whether the page begins with the row the previous scan ended on, unchanged. A failover can
   * lose recent commits, and the scan then starts again from the head.
   */
  public boolean startsWith(long offset, long writtenAt) {
    return !rows.isEmpty()
        && rows.getFirst().offset() == offset
        && rows.getFirst().writtenAt() == writtenAt;
  }

  /** The rows after the one the previous scan ended on. */
  public List<ScannedRow> rowsAfterFirst() {
    return rows.isEmpty() ? List.of() : rows.subList(1, rows.size());
  }

  /** One scanned row: no JSON, only what finding work and bounding a read need. */
  public record ScannedRow(long offset, String entityType, long writtenAt, long bytes) {}
}
