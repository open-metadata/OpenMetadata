package org.openmetadata.service.lineage.cache;

import static java.util.stream.Collectors.groupingBy;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageStoreType;

/**
 * Keeps the neighbours people walk most, within a fixed amount of memory, in front of another store.
 * What is not kept is read from that store, so a larger graph is slower and never needs more heap.
 */
public final class CachedEdgeStore implements LineageEdgeStore {
  /** An asset with more neighbours than this would push out too many others. */
  static final int MAX_NEIGHBOURS = 10_000;

  // An edge is 56 bytes and its place in a list 4 to 8; the rest is the list, the key and the
  // entry.
  private static final int BYTES_PER_EDGE = 64;
  private static final int BYTES_PER_ENTRY = 200;

  /** How far into the cache a check looks for an entry to compare. */
  private static final int MAX_SKIPPED = 1_000;

  private record Key(int nodeKey, LineageDirection direction) {}

  /** One entry as it was kept when it was looked at. */
  record Sample(Key key, List<LineageEdge> edges) {}

  private final LineageEdgeStore store;
  private final Cache<Key, List<LineageEdge>> neighbours;
  private final CacheRoom room;
  private final LoadGuard guard;

  public CachedEdgeStore(
      final LineageEdgeStore store,
      final long maxBytes,
      final Duration entriesLiveFor,
      final LoadGuard guard) {
    this.store = store;
    this.guard = guard;
    this.neighbours =
        Caffeine.newBuilder()
            .maximumWeight(maxBytes)
            .weigher(
                (Key key, List<LineageEdge> edges) ->
                    BYTES_PER_ENTRY + edges.size() * BYTES_PER_EDGE)
            .expireAfterWrite(entriesLiveFor)
            .build();
    this.room = new CacheRoom("neighbours", neighbours);
  }

  @Override
  public LineageStoreType type() {
    return LineageStoreType.CACHE;
  }

  @Override
  public List<LineageEdge> expand(
      final Collection<Integer> nodes, final LineageDirection direction, final int limit) {
    final List<LineageEdge> found = new ArrayList<>();
    final List<Integer> missing = new ArrayList<>();
    for (final Integer node : nodes) {
      final List<LineageEdge> kept = neighbours.getIfPresent(new Key(node, direction));
      if (kept == null) {
        missing.add(node);
      } else {
        found.addAll(kept);
      }
    }
    room.count(nodes.size() - missing.size(), missing.size());
    if (!missing.isEmpty() && found.size() < limit) {
      found.addAll(load(missing, direction, limit - found.size()));
    }
    return found.size() > limit ? found.subList(0, limit) : found;
  }

  private List<LineageEdge> load(
      final List<Integer> nodes, final LineageDirection direction, final int limit) {
    final LoadGuard.Load load = guard.start();
    final List<LineageEdge> read = store.expand(nodes, direction, limit);
    // A full answer may lack edges of any of the nodes, so none of it can be kept.
    if (read.size() < limit) {
      final Map<Integer, List<LineageEdge>> byNode =
          read.stream().collect(groupingBy(edge -> edge.near(direction)));
      load.keep(
          nodes.stream()
              .filter(node -> byNode.getOrDefault(node, List.of()).size() <= MAX_NEIGHBOURS)
              .toList(),
          node ->
              neighbours.put(
                  new Key(node, direction), List.copyOf(byNode.getOrDefault(node, List.of()))));
    }
    return read;
  }

  /**
   * The key of an entry that differs from the store, or empty when the one looked at agrees. A
   * change that was committed a moment ago differs too, until the next catch-up.
   */
  Optional<Sample> differingSample() {
    final int skipped = ThreadLocalRandom.current().nextInt(MAX_SKIPPED);
    final long kept = neighbours.estimatedSize();
    return neighbours.asMap().entrySet().stream()
        .skip(kept == 0 ? 0 : skipped % kept)
        .findFirst()
        .map(entry -> new Sample(entry.getKey(), entry.getValue()))
        .filter(this::differs);
  }

  /** Whether the entry is still kept as it was, and still differs. */
  boolean differs(final Sample sample) {
    final List<LineageEdge> stored =
        store.expand(List.of(sample.key().nodeKey()), sample.key().direction(), Integer.MAX_VALUE);
    return neighbours.getIfPresent(sample.key()) == sample.edges()
        && !Set.copyOf(stored).equals(Set.copyOf(sample.edges()));
  }

  void drop(final Set<Integer> nodeKeys) {
    for (final LineageDirection direction : LineageDirection.values()) {
      neighbours.invalidateAll(nodeKeys.stream().map(node -> new Key(node, direction)).toList());
    }
  }

  void dropAll() {
    neighbours.invalidateAll();
  }
}
