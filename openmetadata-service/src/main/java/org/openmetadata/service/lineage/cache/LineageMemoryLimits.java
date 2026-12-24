package org.openmetadata.service.lineage.cache;

/**
 * How much of the heap lineage may keep. The limits are shares, so they hold on a server of any size
 * and for a graph of any size: what does not fit is read from the database.
 */
public record LineageMemoryLimits(long neighbourBytes, long nodeBytes) {
  private static final int PERCENT = 100;

  /** Three quarters of the share go to neighbours, which save the most queries. */
  public static LineageMemoryLimits ofHeap(final long heapBytes, final int percent) {
    final long all = heapBytes / PERCENT * percent;
    return new LineageMemoryLimits(all / 4 * 3, all / 4);
  }
}
