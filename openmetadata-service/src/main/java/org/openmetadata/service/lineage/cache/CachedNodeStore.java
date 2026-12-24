package org.openmetadata.service.lineage.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.store.LineageNodeStore;

/** Keeps what assets are called, within a fixed amount of memory, in front of another store. */
public final class CachedNodeStore implements LineageNodeStore {
  // The record, its id and the entry; the names are counted by their length.
  private static final int BYTES_PER_ENTRY = 300;

  private final LineageNodeStore store;
  private final Cache<Integer, LineageNode> nodes;
  private final CacheRoom room;
  private final LoadGuard guard;

  public CachedNodeStore(
      final LineageNodeStore store,
      final long maxBytes,
      final Duration entriesLiveFor,
      final LoadGuard guard) {
    this.store = store;
    this.guard = guard;
    this.nodes =
        Caffeine.newBuilder()
            .maximumWeight(maxBytes)
            .weigher((Integer key, LineageNode node) -> BYTES_PER_ENTRY + lengthOfNames(node))
            .expireAfterWrite(entriesLiveFor)
            .build();
    this.room = new CacheRoom("assets", nodes);
  }

  private static int lengthOfNames(final LineageNode node) {
    return node.fqn().length() + node.fqnHash().length() + node.sortName().length();
  }

  @Override
  public Map<Integer, LineageNode> read(final Collection<Integer> nodeKeys) {
    final Map<Integer, LineageNode> found = new HashMap<>(nodes.getAllPresent(nodeKeys));
    room.count(found.size(), nodeKeys.size() - found.size());
    if (found.size() < nodeKeys.size()) {
      final List<Integer> missing = new ArrayList<>();
      nodeKeys.stream().filter(key -> !found.containsKey(key)).forEach(missing::add);
      final LoadGuard.Load load = guard.start();
      final Map<Integer, LineageNode> read = store.read(missing);
      load.keep(read.keySet(), key -> nodes.put(key, read.get(key)));
      found.putAll(read);
    }
    return found;
  }

  /** Asked once per request, and the key it gives is what everything after it goes by. */
  @Override
  public Optional<LineageNode> find(final UUID assetId) {
    return store.find(assetId);
  }

  @Override
  public List<Integer> keysOf(final Collection<UUID> assetIds) {
    return store.keysOf(assetIds);
  }

  void drop(final Set<Integer> nodeKeys) {
    nodes.invalidateAll(nodeKeys);
  }

  void dropAll() {
    nodes.invalidateAll();
  }
}
