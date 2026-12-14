package org.openmetadata.service.events.consumer.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;

/**
 * The consumers this server can build, from its sources: built again when a definition's version
 * changes, dropped when every source answered and none lists it. Each built or rebuilt consumer
 * has a claim row, and a log consumer that has no position starts at the head. A consumer that
 * cannot be built is left out and kept as not runnable, logged once per version and built again at
 * every refresh; a source that cannot list keeps the consumers it listed before.
 */
@Slf4j
final class ConsumerCatalog {
  private final List<ConsumerSource> sources;
  private final ClaimStore claims;
  private final PositionStore positions;
  private final LogReader reader;
  private final RuntimeEvents events;
  private final Map<ConsumerKey, ConsumerSlot> slots = new ConcurrentHashMap<>();
  private final Map<ConsumerKey, String> versions = new ConcurrentHashMap<>();
  private final Map<ConsumerKey, ConsumerDefinition> unbuilt = new ConcurrentHashMap<>();

  private record Listed(ConsumerSource source, ConsumerDefinition definition) {}

  ConsumerCatalog(
      List<ConsumerSource> sources,
      ClaimStore claims,
      PositionStore positions,
      LogReader reader,
      RuntimeEvents events) {
    this.sources = List.copyOf(sources);
    this.claims = claims;
    this.positions = positions;
    this.reader = reader;
    this.events = events;
  }

  void refresh() {
    Map<ConsumerKey, Listed> listed = new HashMap<>();
    boolean complete = listEverySource(listed);
    List<ConsumerKey> added = new ArrayList<>();
    List<ConsumerKey> placed = new ArrayList<>();
    listed.forEach(
        (key, entry) -> {
          if (!entry.definition().version().equals(versions.get(key))) {
            tryBuild(entry)
                .ifPresent(consumer -> place(consumer, entry.definition(), added, placed));
          }
        });
    register(placed, added);
    if (complete) {
      dropUnlisted(listed);
    }
  }

  /** The consumers a source lists that this server cannot build: none of their turns runs here. */
  List<ConsumerDefinition> notRunnable() {
    return unbuilt.values().stream()
        .filter(definition -> !slots.containsKey(definition.key()))
        .toList();
  }

  Optional<ConsumerSlot> slot(ConsumerKey key) {
    return Optional.ofNullable(slots.get(key));
  }

  List<ConsumerSlot> slots() {
    return List.copyOf(slots.values());
  }

  private boolean listEverySource(Map<ConsumerKey, Listed> listed) {
    boolean complete = true;
    for (ConsumerSource source : sources) {
      try {
        source.list().forEach(d -> listed.put(d.key(), new Listed(source, d)));
      } catch (RuntimeException failed) {
        LOG.warn("Consumer source {} could not list its consumers", source.getClass(), failed);
        complete = false;
      }
    }
    return complete;
  }

  private Optional<ChangeEventConsumer> tryBuild(Listed entry) {
    Optional<ChangeEventConsumer> built = Optional.empty();
    ConsumerDefinition definition = entry.definition();
    try {
      built = Optional.of(entry.source().build(definition));
      unbuilt.remove(definition.key());
    } catch (RuntimeException failed) {
      reportUnbuilt(definition, failed);
    }
    return built;
  }

  // Every refresh tries again, but a version is logged once, not every few seconds.
  private void reportUnbuilt(ConsumerDefinition definition, RuntimeException failed) {
    ConsumerDefinition before = unbuilt.put(definition.key(), definition);
    if (before == null || !before.version().equals(definition.version())) {
      LOG.warn(
          "Consumer {} at version {} could not be built; no turn of it runs on this server",
          definition.key().value(),
          definition.version(),
          failed);
    }
  }

  private void place(
      ChangeEventConsumer consumer,
      ConsumerDefinition definition,
      List<ConsumerKey> added,
      List<ConsumerKey> placed) {
    ConsumerSlot existing = slots.get(definition.key());
    if (existing == null) {
      slots.put(definition.key(), new ConsumerSlot(consumer));
      added.add(definition.key());
    } else {
      existing.replace(consumer);
    }
    placed.add(definition.key());
    versions.put(definition.key(), definition.version());
  }

  // A rebuilt consumer is registered again too: its claim row or position may have been deleted
  // while it ran, and a slot no turn can take would stay until a restart. One whose rows could not
  // be written is built and registered again by the next refresh; a new one is not kept meanwhile.
  private void register(List<ConsumerKey> placed, List<ConsumerKey> added) {
    try {
      claims.ensure(placed);
      startLogConsumers(placed);
    } catch (RuntimeException failed) {
      LOG.warn(
          "Consumers {} could not be registered; the next refresh tries again", placed, failed);
      placed.forEach(versions::remove);
      added.forEach(slots::remove);
    }
  }

  // Inserts a position at the head only where none is stored; a stored one is kept.
  private void startLogConsumers(List<ConsumerKey> placed) {
    if (!placed.isEmpty()) {
      long head = reader.newestOffset();
      placed.stream()
          .filter(key -> slots.get(key).consumer() instanceof LogConsumer)
          .forEach(key -> positions.startAt(key, head));
    }
  }

  private void dropUnlisted(Map<ConsumerKey, Listed> listed) {
    unbuilt.keySet().removeIf(key -> !listed.containsKey(key));
    for (ConsumerKey key : List.copyOf(slots.keySet())) {
      if (!listed.containsKey(key)) {
        slots.remove(key);
        versions.remove(key);
        events.forgotten(key);
      }
    }
  }
}
