package org.openmetadata.service.util;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Inheritance parents read once for a batch of entity work instead of once per entity. Every
 * entity of a batch usually shares its parents (the tables of one schema inherit from the same
 * schema, database and service), and each save of one reads the whole chain again.
 *
 * <p>Only work running inside {@link Batch#call} reads through a batch; everywhere else {@link
 * #read} loads as before. A parent is kept as JSON, so no caller shares a mutable copy. A cached
 * parent carries what it inherited from its own ancestors, so it remembers every entity its read
 * went through, and {@link #invalidate} — called for every write of an entity, its relationships
 * included, and for writes made on other servers — evicts each parent that read the written one.
 * An entry is also dropped {@link #MAX_AGE_MILLIS} after it was read, which bounds how stale a
 * parent can be if an invalidation never arrives.
 */
public final class InheritanceParentCache {
  // Distinct parents a batch keeps; a batch whose entities have more parents loads the rest.
  static final int MAX_PARENTS_PER_BATCH = 1000;
  static final long MAX_AGE_MILLIS = 5_000;

  private static final Set<Batch> OPEN = ConcurrentHashMap.newKeySet();
  private static final ThreadLocal<Batch> BOUND = new ThreadLocal<>();
  // The ids each enclosing parent read is going through, innermost first.
  private static final ThreadLocal<Deque<Set<UUID>>> READING =
      ThreadLocal.withInitial(ArrayDeque::new);

  private InheritanceParentCache() {}

  /** A batch to run entity work in; close it when the work is done. */
  public static Batch open() {
    return open(System::currentTimeMillis);
  }

  static Batch open(LongSupplier clock) {
    Batch batch = new Batch(clock);
    OPEN.add(batch);
    return batch;
  }

  /** The parent, from the batch bound to this thread when there is one, else from {@code load}. */
  public static Object read(
      String entityType, UUID id, String fields, Include include, Class<?> type, Supplier<?> load) {
    Batch batch = BOUND.get();
    return batch == null
        ? load.get()
        : batch.read(new Key(entityType, id, fields, include), type, load);
  }

  /** Evicts, from every open batch, each parent whose read went through this entity. */
  public static void invalidate(String entityType, UUID id) {
    if (!OPEN.isEmpty() && id != null) {
      OPEN.forEach(batch -> batch.evict(id));
    }
  }

  private record Key(String entityType, UUID id, String fields, Include include) {}

  private record Entry(String json, Set<UUID> readThrough, long readAt) {}

  /** The parents read by one batch of entity work, shared by the threads that run it. */
  public static final class Batch implements AutoCloseable {
    private final Map<Key, Entry> parents = new ConcurrentHashMap<>();
    private final LongSupplier clock;
    private long evictions;

    private Batch(LongSupplier clock) {
      this.clock = clock;
    }

    /** Runs {@code work} on this thread with this batch's parents. */
    public <R> R call(Supplier<R> work) {
      Batch previous = BOUND.get();
      BOUND.set(this);
      try {
        return work.get();
      } finally {
        restore(previous);
      }
    }

    private Object read(Key key, Class<?> type, Supplier<?> load) {
      Entry entry = parents.get(key);
      Object parent;
      if (entry != null && clock.getAsLong() - entry.readAt() < MAX_AGE_MILLIS) {
        recordReadThrough(entry.readThrough());
        parent = JsonUtils.readValue(entry.json(), type);
      } else {
        parent = loadAndKeep(key, load);
      }
      return parent;
    }

    // A write that evicts while the parent loads may leave the load stale, so a load is kept only
    // when no eviction happened while it ran.
    private Object loadAndKeep(Key key, Supplier<?> load) {
      long evictionsBefore = evictionCount();
      Set<UUID> readThrough = new HashSet<>();
      readThrough.add(key.id());
      long readAt = clock.getAsLong();
      READING.get().push(readThrough);
      Object parent;
      try {
        parent = load.get();
      } finally {
        READING.get().pop();
      }
      recordReadThrough(readThrough);
      keep(
          key,
          new Entry(JsonUtils.pojoToJson(parent), Set.copyOf(readThrough), readAt),
          evictionsBefore);
      return parent;
    }

    private synchronized void keep(Key key, Entry entry, long evictionsBefore) {
      if (evictions == evictionsBefore && parents.size() < MAX_PARENTS_PER_BATCH) {
        parents.put(key, entry);
      }
    }

    private synchronized long evictionCount() {
      return evictions;
    }

    private synchronized void evict(UUID id) {
      evictions++;
      parents.values().removeIf(entry -> entry.readThrough().contains(id));
    }

    @Override
    public void close() {
      OPEN.remove(this);
      parents.clear();
    }

    private static void recordReadThrough(Set<UUID> ids) {
      Deque<Set<UUID>> reading = READING.get();
      if (!reading.isEmpty()) {
        reading.peek().addAll(ids);
      }
    }

    private static void restore(Batch previous) {
      if (previous == null) {
        BOUND.remove();
      } else {
        BOUND.set(previous);
      }
    }
  }
}
