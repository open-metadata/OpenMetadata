/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 *  except in compliance with the License. You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software distributed under the License
 *  is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and limitations under the License.
 */
package org.openmetadata.service.search.fitness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchNodeRoles;
import org.openmetadata.service.search.SearchRepository;

/**
 * Refuses a reindex the search cluster has no disk for. A reindex builds a second copy of each
 * index it rebuilds before dropping the first, and the copy's shards grow on the nodes the
 * originals sit on, so the fullest of those nodes decides whether the run fits. Past the high disk
 * watermark the cluster moves shards away and allocates no new ones; past flood stage it blocks
 * writes to every index on the node, live ones included.
 * ADR:2026-12-16-a-reindex-is-refused-when-its-copies-would-pass-the-high-disk-watermark
 */
@Slf4j
public final class ReindexDiskPreflight {
  static final Watermark DEFAULT_HIGH_WATERMARK = new Watermark(90.0, null, "90% (default)");
  private static final String HIGH_WATERMARK_KEY = "cluster.routing.allocation.disk.watermark.high";
  private static final String HIGH_MAX_HEADROOM_KEY = HIGH_WATERMARK_KEY + ".max_headroom";
  private static final String THRESHOLD_ENABLED_KEY =
      "cluster.routing.allocation.disk.threshold_enabled";
  private static final List<String> SETTINGS_PRECEDENCE =
      List.of("transient", "persistent", "defaults");
  private static final Pattern BYTE_SIZE =
      Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*(b|kb?|mb?|gb?|tb?|pb?)$", Pattern.CASE_INSENSITIVE);
  private static final int INDEXES_NAMED = 5;

  record NodeDisk(String name, long totalBytes, long availableBytes) {
    long usedBytes() {
      return totalBytes - availableBytes;
    }
  }

  record ShardCopy(String index, String node, long storeBytes) {}

  /**
   * The high watermark, as a share of each node's disk or as free space each node must keep. A
   * share may be capped by a maximum headroom (Elasticsearch's {@code max_headroom}, 150 GB by
   * default): a node never has to keep more free than that, so a large disk fills further.
   */
  record Watermark(Double usedPercent, Long freeBytes, String raw, Long maxHeadroomBytes) {
    Watermark(Double usedPercent, Long freeBytes, String raw) {
      this(usedPercent, freeBytes, raw, null);
    }

    long maxUsedBytes(long totalBytes) {
      return usedPercent != null
          ? Math.max((long) (totalBytes * usedPercent / 100.0), headroomLimit(totalBytes))
          : Math.max(0, totalBytes - freeBytes);
    }

    private long headroomLimit(long totalBytes) {
      return maxHeadroomBytes == null ? 0 : totalBytes - maxHeadroomBytes;
    }

    /** This watermark capped by {@code headroomBytes}; a byte watermark has no headroom. */
    Watermark withMaxHeadroom(long headroomBytes) {
      return usedPercent == null
          ? this
          : new Watermark(
              usedPercent,
              null,
              raw
                  + " (max headroom "
                  + SearchClusterFitnessAnalyzer.humanBytes(headroomBytes)
                  + ")",
              headroomBytes);
    }
  }

  private ReindexDiskPreflight() {}

  /**
   * Why the cluster has no room to rebuild {@code entities}, or empty when it has. Empty too when
   * the cluster cannot be asked: the check then stays out of the way rather than block every run.
   */
  public static Optional<String> check(
      SearchRepository searchRepository, Collection<String> entities) {
    return check(searchRepository, entities, null);
  }

  /**
   * {@link #check} against {@code watermark} (e.g. {@code "85%"}, {@code "50gb"}) instead of the
   * cluster's own high watermark.
   */
  public static Optional<String> checkAgainst(
      SearchRepository searchRepository, Collection<String> entities, String watermark) {
    Watermark limit =
        parseWatermark(watermark)
            .orElseThrow(() -> new IllegalArgumentException("Unreadable watermark " + watermark));
    return check(searchRepository, entities, limit);
  }

  static Optional<String> check(
      SearchRepository searchRepository, Collection<String> entities, Watermark override) {
    Optional<String> refusal = Optional.empty();
    try {
      final SearchRestProbe probe = new SearchRestProbe(searchRepository.getSearchClient());
      final Optional<Watermark> limit =
          override != null
              ? Optional.of(override)
              : enforcedHighWatermark(
                  probe.get("/_cluster/settings?include_defaults=true&flat_settings=true"));
      final List<NodeDisk> nodes = dataNodes(probe.get("/_nodes/stats/fs"));
      final JsonNode shards =
          probe.get("/_cat/shards?format=json&bytes=b&h=index,state,store,node");
      if (limit.isEmpty()) {
        LOG.info(
            "Disk thresholds are off or the cluster settings cannot be read; starting the reindex"
                + " without a disk check");
      } else if (nodes.isEmpty() || !shards.isArray()) {
        LOG.warn(
            "Could not read search node disk usage; starting the reindex without a disk check");
      } else {
        final JsonNode aliases = probe.get("/_cat/aliases?format=json&h=alias,index");
        refusal =
            refusal(
                nodes,
                shardCopies(shards),
                liveIndexes(searchRepository, entities, aliases),
                limit.get());
      }
    } catch (RuntimeException e) {
      // Best effort by design: a check that cannot run must not block the reindex.
      LOG.warn("Reindex disk check failed; starting the reindex without it", e);
    }
    return refusal;
  }

  /**
   * The high watermark the cluster enforces, or empty when it enforces none ({@code
   * threshold_enabled: false}) or its settings cannot be read: the check then stays out of the way
   * rather than refuse a run the cluster itself would allow.
   */
  static Optional<Watermark> enforcedHighWatermark(JsonNode clusterSettings) {
    final boolean readable =
        clusterSettings != null && clusterSettings.isObject() && !clusterSettings.has("error");
    final boolean enforced =
        settingValue(clusterSettings, THRESHOLD_ENABLED_KEY)
            .map(Boolean::parseBoolean)
            .orElse(true);
    return readable && enforced ? Optional.of(highWatermark(clusterSettings)) : Optional.empty();
  }

  /**
   * The fullest node that would pass {@code high} once it builds its new copies. Only nodes that
   * hold a rebuilt index are judged: a node that takes no copy (a frozen-tier node, or one past the
   * watermark that the cluster gives no new shards) is not made any fuller by the run.
   */
  static Optional<String> refusal(
      List<NodeDisk> nodes, List<ShardCopy> shards, Set<String> rebuilt, Watermark high) {
    final Map<String, Map<String, Long>> copiesByNode = rebuiltBytesByNode(shards, rebuilt);
    return nodes.stream()
        .filter(node -> total(copiesByNode.get(node.name())) > 0)
        .map(node -> new Projection(node, node.usedBytes() + total(copiesByNode.get(node.name()))))
        .filter(projection -> projection.passes(high))
        .max(Comparator.comparingDouble(Projection::projectedPercent))
        .map(projection -> refusalMessage(projection, high, copiesByNode));
  }

  /** A node's used disk once the new copies of its rebuilt indexes are built. */
  private record Projection(NodeDisk node, long projectedBytes) {
    boolean passes(Watermark high) {
      return projectedBytes > high.maxUsedBytes(node.totalBytes());
    }

    double projectedPercent() {
      return percent(projectedBytes, node.totalBytes());
    }
  }

  private static Map<String, Map<String, Long>> rebuiltBytesByNode(
      List<ShardCopy> shards, Set<String> rebuilt) {
    final Map<String, Map<String, Long>> bytesByNode = new HashMap<>();
    for (ShardCopy shard : shards) {
      if (shard.node() != null && rebuilt.contains(shard.index())) {
        bytesByNode
            .computeIfAbsent(shard.node(), node -> new HashMap<>())
            .merge(shard.index(), shard.storeBytes(), Long::sum);
      }
    }
    return bytesByNode;
  }

  private static String refusalMessage(
      Projection projection, Watermark high, Map<String, Map<String, Long>> copiesByNode) {
    final NodeDisk node = projection.node();
    return String.format(
        Locale.ROOT,
        "Not enough search disk to reindex: node %s is %.1f%% full and would reach %.1f%% while"
            + " the new copies of its indexes are built, past the cluster's high disk"
            + " watermark (%s). Largest on that node: %s. Free disk or add capacity, or reindex"
            + " fewer entities at a time.",
        node.name(),
        percent(node.usedBytes(), node.totalBytes()),
        projection.projectedPercent(),
        high.raw(),
        largest(copiesByNode.get(node.name())));
  }

  static List<NodeDisk> dataNodes(JsonNode nodesStats) {
    final JsonNode byId = nodesStats == null ? MissingNode.getInstance() : nodesStats.path("nodes");
    return StreamSupport.stream(byId.spliterator(), false)
        .filter(SearchNodeRoles::holdsData)
        .map(ReindexDiskPreflight::nodeDisk)
        .filter(node -> node.totalBytes() > 0)
        .toList();
  }

  private static NodeDisk nodeDisk(JsonNode node) {
    final JsonNode total = node.path("fs").path("total");
    return new NodeDisk(
        node.path("name").asText(),
        total.path("total_in_bytes").asLong(0),
        total.path("available_in_bytes").asLong(0));
  }

  static List<ShardCopy> shardCopies(JsonNode catShards) {
    List<ShardCopy> shards = new ArrayList<>();
    for (JsonNode shard : catShards) {
      String node = shard.path("node").asText(null);
      String store = shard.path("store").asText("");
      if (node != null && !node.isBlank() && store.matches("\\d+")) {
        shards.add(new ShardCopy(shard.path("index").asText(), node, Long.parseLong(store)));
      }
    }
    return shards;
  }

  static Watermark highWatermark(JsonNode clusterSettings) {
    final Watermark watermark =
        settingValue(clusterSettings, HIGH_WATERMARK_KEY)
            .flatMap(ReindexDiskPreflight::parseWatermark)
            .orElse(DEFAULT_HIGH_WATERMARK);
    return maxHeadroom(clusterSettings).map(watermark::withMaxHeadroom).orElse(watermark);
  }

  /** The high watermark's maximum headroom; empty when unset or {@code -1}, as on OpenSearch. */
  private static Optional<Long> maxHeadroom(JsonNode clusterSettings) {
    return settingValue(clusterSettings, HIGH_MAX_HEADROOM_KEY)
        .map(value -> BYTE_SIZE.matcher(value.trim()))
        .filter(Matcher::matches)
        .map(ReindexDiskPreflight::toBytes);
  }

  /** A flat setting's value, from the most specific scope that sets it. */
  private static Optional<String> settingValue(JsonNode clusterSettings, String key) {
    Optional<String> value = Optional.empty();
    if (clusterSettings != null) {
      for (String scope : SETTINGS_PRECEDENCE) {
        final JsonNode node = clusterSettings.path(scope).get(key);
        if (value.isEmpty() && node != null && node.isValueNode()) {
          value = Optional.of(node.asText());
        }
      }
    }
    return value;
  }

  static Optional<Watermark> parseWatermark(String raw) {
    String trimmed = raw.trim();
    Optional<Watermark> parsed = Optional.empty();
    try {
      if (trimmed.endsWith("%")) {
        parsed =
            Optional.of(
                new Watermark(
                    Double.parseDouble(trimmed.substring(0, trimmed.length() - 1)), null, raw));
      } else if (trimmed.matches("^\\d+(\\.\\d+)?$")) {
        double value = Double.parseDouble(trimmed);
        parsed = Optional.of(new Watermark(value <= 1.0 ? value * 100 : value, null, raw));
      } else {
        Matcher bytes = BYTE_SIZE.matcher(trimmed);
        if (bytes.matches()) {
          parsed = Optional.of(new Watermark(null, toBytes(bytes), raw));
        }
      }
    } catch (NumberFormatException e) {
      LOG.debug("Unreadable disk watermark {}", raw);
    }
    return parsed;
  }

  /**
   * The concrete indexes now serving {@code entities}: whatever their canonical alias points at,
   * and the canonical name itself on a cluster that has never been reindexed.
   */
  static Set<String> liveIndexes(
      SearchRepository searchRepository, Collection<String> entities, JsonNode catAliases) {
    Set<String> types = new HashSet<>(entities);
    if (types.contains(Entity.TABLE) && searchRepository.isColumnIndexingEnabled()) {
      types.add(Entity.TABLE_COLUMN);
    }
    Map<String, Set<String>> indexesByAlias = new HashMap<>();
    if (catAliases != null && catAliases.isArray()) {
      for (JsonNode alias : catAliases) {
        indexesByAlias
            .computeIfAbsent(alias.path("alias").asText(), name -> new HashSet<>())
            .add(alias.path("index").asText());
      }
    }
    Set<String> indexes = new HashSet<>();
    for (String type : types) {
      IndexMapping mapping = searchRepository.getIndexMapping(type);
      if (mapping != null) {
        String canonical = mapping.getIndexName(searchRepository.getClusterAlias());
        indexes.add(canonical);
        indexes.addAll(indexesByAlias.getOrDefault(canonical, Set.of()));
      }
    }
    return indexes;
  }

  private static long toBytes(Matcher bytes) {
    double value = Double.parseDouble(bytes.group(1));
    int power =
        switch (bytes.group(2).toLowerCase(Locale.ROOT).charAt(0)) {
          case 'k' -> 1;
          case 'm' -> 2;
          case 'g' -> 3;
          case 't' -> 4;
          case 'p' -> 5;
          default -> 0;
        };
    return (long) (value * Math.pow(1024, power));
  }

  private static long total(Map<String, Long> bytesByIndex) {
    return bytesByIndex == null
        ? 0
        : bytesByIndex.values().stream().mapToLong(Long::longValue).sum();
  }

  private static double percent(long part, long whole) {
    return whole <= 0 ? 0 : part * 100.0 / whole;
  }

  private static String largest(Map<String, Long> bytesByIndex) {
    return bytesByIndex.entrySet().stream()
        .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()))
        .limit(INDEXES_NAMED)
        .map(e -> e.getKey() + " (" + SearchClusterFitnessAnalyzer.humanBytes(e.getValue()) + ")")
        .collect(Collectors.joining(", "));
  }
}
