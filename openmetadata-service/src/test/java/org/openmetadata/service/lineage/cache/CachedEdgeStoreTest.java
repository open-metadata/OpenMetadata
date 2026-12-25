package org.openmetadata.service.lineage.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.read.DrawnGraph;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/** What the cache answers with, and what it must not keep. */
class CachedEdgeStoreTest {
  private static final LineageDirection DOWN = LineageDirection.DOWNSTREAM;
  private static final int ANY = 1_000_000;

  private final DrawnGraph stored = DrawnGraph.of(new int[] {1, 2}, new int[] {1, 3});
  private final LoadGuard guard = new LoadGuard();
  private final CachedEdgeStore cache = cacheOver(stored);

  @Test
  void theSameHop_isReadOnce_alsoWhenThereIsNothingBehindIt() {
    cache.expand(List.of(1, 2), DOWN, ANY);

    final List<LineageEdge> again = cache.expand(List.of(1, 2), DOWN, ANY);

    assertEquals(Set.of(DrawnGraph.edge(1, 2), DrawnGraph.edge(1, 3)), Set.copyOf(again));
    assertEquals(1, stored.hopsRead());
  }

  @Test
  void onlyWhatIsMissing_isRead() {
    stored.join(3, 4);
    cache.expand(List.of(1), DOWN, ANY);

    final List<LineageEdge> both = cache.expand(List.of(1, 3), DOWN, ANY);

    assertEquals(3, both.size());
  }

  @Test
  void aChangedAsset_isReadAgain() {
    cache.expand(List.of(1), DOWN, ANY);
    stored.part(1, 3);
    changed(1);

    assertEquals(List.of(DrawnGraph.edge(1, 2)), cache.expand(List.of(1), DOWN, ANY));
  }

  @Test
  void whatChangedWhileItWasRead_isNotKept() {
    final CachedEdgeStore raced =
        cacheOver(new ChangesWhileRead(stored, () -> guard.changed(Set.of(1), () -> {})));
    raced.expand(List.of(1), DOWN, ANY);
    stored.part(1, 3);

    assertEquals(List.of(DrawnGraph.edge(1, 2)), raced.expand(List.of(1), DOWN, ANY));
  }

  @Test
  void anAnswerThatWasCutShort_isNotKept() {
    assertEquals(1, cache.expand(List.of(1), DOWN, 1).size());

    assertEquals(2, cache.expand(List.of(1), DOWN, ANY).size());
  }

  @Test
  void anAssetWithTooManyNeighbours_isReadEachTime() {
    for (int child = 10; child < 10 + CachedEdgeStore.MAX_NEIGHBOURS; child++) {
      stored.join(1, child);
    }
    cache.expand(List.of(1), DOWN, ANY);
    cache.expand(List.of(1), DOWN, ANY);

    assertEquals(2, stored.hopsRead());
  }

  private void changed(final int node) {
    guard.changed(Set.of(node), () -> cache.drop(Set.of(node)));
  }

  private CachedEdgeStore cacheOver(final LineageEdgeStore store) {
    return new CachedEdgeStore(store, 10_000_000, Duration.ofMinutes(10), guard);
  }

  /** A store whose rows change just after they are read. */
  private record ChangesWhileRead(LineageEdgeStore store, Runnable change)
      implements LineageEdgeStore {
    @Override
    public LineageStoreType type() {
      return store.type();
    }

    @Override
    public List<LineageEdge> expand(
        final Collection<Integer> nodes, final LineageDirection direction, final int limit) {
      final List<LineageEdge> read = store.expand(nodes, direction, limit);
      change.run();
      return read;
    }
  }
}
