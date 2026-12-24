package org.openmetadata.service.lineage.cache;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.service.lineage.metrics.LineageMetrics;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageNodeStore;
import org.openmetadata.service.lineage.sync.LineageChangeReader;

/**
 * The part of the lineage tables this server keeps in memory. Before each read it drops what any
 * server changed, so a read never answers with less than what was committed when it started. Nothing
 * runs in between (ADR:2026-12-24-lineage-is-cached-by-hop-and-follows-a-change-log).
 */
@Slf4j
public final class LineageCache implements LineageChangeReader.Listener {
  /** The most a missed change could be off by. The change log is kept longer than this. */
  private static final Duration ENTRIES_LIVE_FOR = Duration.ofMinutes(10);

  private static final int READS_BETWEEN_CHECKS = 1_000;

  private final LoadGuard guard = new LoadGuard();
  private final CachedEdgeStore edges;
  private final CachedNodeStore nodes;
  private final LineageChangeReader changes;
  private final AtomicLong reads = new AtomicLong();

  public LineageCache(
      final LineageEdgeStore edgeStore,
      final LineageNodeStore nodeStore,
      final LineageMemoryLimits limits,
      final LineageChangeReader.Changes changes) {
    this.edges = new CachedEdgeStore(edgeStore, limits.neighbourBytes(), ENTRIES_LIVE_FOR, guard);
    this.nodes = new CachedNodeStore(nodeStore, limits.nodeBytes(), ENTRIES_LIVE_FOR, guard);
    this.changes = new LineageChangeReader(changes, this, ENTRIES_LIVE_FOR, System::nanoTime);
    LineageMetrics.watchGaps(this.changes::gaps);
  }

  /** Whether the cache can be read from now on. When the log cannot be read, it cannot. */
  public boolean catchUp() {
    boolean current = true;
    try {
      LineageMetrics.timeCatchUp(changes::catchUp);
      if (reads.incrementAndGet() % READS_BETWEEN_CHECKS == 0) {
        check();
      }
    } catch (JdbiException e) {
      LOG.warn("Lineage is read past its cache: the change log could not be read", e);
      current = false;
    }
    return current;
  }

  /**
   * Compares one entry with the tables. A difference that is still there after catching up once more
   * is a change this cache was never told about.
   */
  private void check() {
    edges
        .differingSample()
        .ifPresent(
            sample -> {
              changes.catchUp();
              if (edges.differs(sample)) {
                LOG.error("The lineage cache missed a change and was cleared: {}", sample.key());
                everythingMayHaveChanged();
                LineageMetrics.countMismatch("neighbours");
              }
            });
  }

  @Override
  public void changed(final Set<Integer> nodeKeys) {
    guard.changed(
        nodeKeys,
        () -> {
          edges.drop(nodeKeys);
          nodes.drop(nodeKeys);
        });
  }

  @Override
  public void everythingMayHaveChanged() {
    guard.everythingChanged(
        () -> {
          edges.dropAll();
          nodes.dropAll();
        });
  }

  public LineageEdgeStore edges() {
    return edges;
  }

  public LineageNodeStore nodes() {
    return nodes;
  }
}
