package org.openmetadata.service.search.fitness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.fitness.ReindexDiskPreflight.NodeDisk;
import org.openmetadata.service.search.fitness.ReindexDiskPreflight.ShardCopy;
import org.openmetadata.service.search.fitness.ReindexDiskPreflight.Watermark;

class ReindexDiskPreflightTest {

  private static final long GB = 1024L * 1024 * 1024;
  private static final Watermark NINETY_PERCENT = new Watermark(90.0, null, "90%");
  private static final String TABLE_LIVE = "openmetadata_table_search_index_rebuild_1";

  @Test
  void aNodeTheNewCopiesWouldPushPastTheHighWatermarkRefusesTheRun() {
    List<NodeDisk> nodes =
        List.of(
            new NodeDisk("node-a", 100 * GB, 30 * GB), new NodeDisk("node-b", 100 * GB, 60 * GB));
    List<ShardCopy> shards =
        List.of(
            new ShardCopy(TABLE_LIVE, "node-a", 25 * GB),
            new ShardCopy("openmetadata_topic_search_index", "node-b", 1 * GB));

    Optional<String> refusal =
        ReindexDiskPreflight.refusal(nodes, shards, Set.of(TABLE_LIVE), NINETY_PERCENT);

    assertTrue(refusal.isPresent());
    assertTrue(
        refusal.get().contains("node node-a is 70.0% full and would reach 95.0%"), refusal.get());
    assertTrue(refusal.get().contains(TABLE_LIVE + " (25.0GB)"), refusal.get());
    assertTrue(refusal.get().contains("(90%)"), refusal.get());
  }

  @Test
  void copiesThatFitLeaveTheRunAlone() {
    List<NodeDisk> nodes = List.of(new NodeDisk("node-a", 100 * GB, 50 * GB));
    List<ShardCopy> shards = List.of(new ShardCopy(TABLE_LIVE, "node-a", 10 * GB));

    assertEquals(
        Optional.empty(),
        ReindexDiskPreflight.refusal(nodes, shards, Set.of(TABLE_LIVE), NINETY_PERCENT));
  }

  /**
   * A node that takes no copy is not made fuller by the run, so its own disk does not refuse it:
   * a frozen-tier node's snapshot cache fills 90% of its disk by design, and a node past the
   * watermark gets no new shards from the cluster.
   */
  @Test
  void aFullNodeThatTakesNoCopyDoesNotRefuseTheRun() {
    List<NodeDisk> nodes =
        List.of(
            new NodeDisk("hot-1", 100 * GB, 50 * GB), new NodeDisk("frozen-1", 100 * GB, 5 * GB));
    List<ShardCopy> shards = List.of(new ShardCopy(TABLE_LIVE, "hot-1", 10 * GB));

    assertEquals(
        Optional.empty(),
        ReindexDiskPreflight.refusal(nodes, shards, Set.of(TABLE_LIVE), NINETY_PERCENT));
  }

  @Test
  void onlyTheIndexesBeingRebuiltAreCopied() {
    List<NodeDisk> nodes = List.of(new NodeDisk("node-a", 100 * GB, 50 * GB));
    List<ShardCopy> shards =
        List.of(new ShardCopy("openmetadata_topic_search_index", "node-a", 45 * GB));

    assertEquals(
        Optional.empty(),
        ReindexDiskPreflight.refusal(nodes, shards, Set.of(TABLE_LIVE), NINETY_PERCENT));
  }

  @Test
  void aByteWatermarkIsFreeSpaceEachNodeMustKeep() {
    Watermark keep20Gb = ReindexDiskPreflight.parseWatermark("20gb").orElseThrow();
    List<NodeDisk> nodes = List.of(new NodeDisk("node-a", 100 * GB, 30 * GB));
    List<ShardCopy> shards = List.of(new ShardCopy(TABLE_LIVE, "node-a", 15 * GB));

    assertEquals(20 * GB, keep20Gb.freeBytes());
    assertTrue(
        ReindexDiskPreflight.refusal(nodes, shards, Set.of(TABLE_LIVE), keep20Gb).isPresent());
    assertEquals(
        Optional.empty(),
        ReindexDiskPreflight.refusal(
            nodes,
            List.of(new ShardCopy(TABLE_LIVE, "node-a", 5 * GB)),
            Set.of(TABLE_LIVE),
            keep20Gb));
  }

  @Test
  void watermarksAreReadAsPercentRatioOrBytes() {
    assertEquals(85.0, ReindexDiskPreflight.parseWatermark("85%").orElseThrow().usedPercent());
    assertEquals(
        90.0, ReindexDiskPreflight.parseWatermark("0.9").orElseThrow().usedPercent(), 1e-9);
    assertEquals(
        500L * 1024 * 1024, ReindexDiskPreflight.parseWatermark("500mb").orElseThrow().freeBytes());
    assertEquals(Optional.empty(), ReindexDiskPreflight.parseWatermark("soon"));
  }

  @Test
  void byteWatermarksAreReadWithOrWithoutTheTrailingB() {
    assertEquals(50 * GB, ReindexDiskPreflight.parseWatermark("50g").orElseThrow().freeBytes());
    assertEquals(50 * GB, ReindexDiskPreflight.parseWatermark("50GB").orElseThrow().freeBytes());
    assertEquals(
        512L * 1024 * 1024, ReindexDiskPreflight.parseWatermark("512m").orElseThrow().freeBytes());
    assertEquals(2048L, ReindexDiskPreflight.parseWatermark("2k").orElseThrow().freeBytes());
  }

  /**
   * Elasticsearch caps the free space a percentage watermark demands at its max headroom (150 GB by
   * default), so a 10 TB node may fill to about 98.5%, not 90%. OpenSearch has no such setting and
   * reports none; {@code -1} turns the cap off.
   */
  @Test
  void aPercentageWatermarkNeverDemandsMoreFreeSpaceThanItsMaxHeadroom() {
    long tenTb = 10 * 1024 * GB;
    Watermark capped =
        ReindexDiskPreflight.highWatermark(
            json(
                """
                {"defaults":{"cluster.routing.allocation.disk.watermark.high":"90%",
                  "cluster.routing.allocation.disk.watermark.high.max_headroom":"150gb"}}"""));
    Watermark uncapped =
        ReindexDiskPreflight.highWatermark(
            json(
                """
                {"persistent":{"cluster.routing.allocation.disk.watermark.high":"90%"},
                 "defaults":{"cluster.routing.allocation.disk.watermark.high.max_headroom":"-1"}}"""));

    assertEquals(tenTb - 150 * GB, capped.maxUsedBytes(tenTb));
    assertEquals(90 * GB, capped.maxUsedBytes(100 * GB), "a small disk keeps its 10%");
    assertTrue(capped.raw().contains("max headroom 150.0GB"), capped.raw());
    assertEquals((long) (tenTb * 0.9), uncapped.maxUsedBytes(tenTb));
    assertTrue(
        ReindexDiskPreflight.refusal(
                List.of(new NodeDisk("big-1", tenTb, tenTb / 10)),
                List.of(new ShardCopy(TABLE_LIVE, "big-1", 200 * GB)),
                Set.of(TABLE_LIVE),
                capped)
            .isEmpty(),
        "92% projected is within the headroom-capped watermark");
  }

  @Test
  void theHighWatermarkSetLastWinsAndAnUnreadableOneFallsBackToNinetyPercent() {
    JsonNode settings =
        json(
            """
            {"persistent":{"cluster.routing.allocation.disk.watermark.high":"80%"},
             "transient":{},
             "defaults":{"cluster.routing.allocation.disk.watermark.high":"90%"}}""");

    assertEquals(80.0, ReindexDiskPreflight.highWatermark(settings).usedPercent());
    assertEquals(
        ReindexDiskPreflight.DEFAULT_HIGH_WATERMARK,
        ReindexDiskPreflight.highWatermark(json("{\"defaults\":{}}")));
    assertEquals(
        ReindexDiskPreflight.DEFAULT_HIGH_WATERMARK,
        ReindexDiskPreflight.highWatermark(
            json("{\"persistent\":{\"cluster.routing.allocation.disk.watermark.high\":\"x\"}}")));
  }

  @Test
  void aClusterWithDiskThresholdsOffOrUnreadableSettingsIsNotChecked() {
    JsonNode thresholdsOff =
        json(
            """
            {"persistent":{"cluster.routing.allocation.disk.threshold_enabled":"false"},
             "defaults":{"cluster.routing.allocation.disk.watermark.high":"90%"}}""");
    JsonNode thresholdsOn =
        json(
            """
            {"defaults":{"cluster.routing.allocation.disk.threshold_enabled":"true",
                         "cluster.routing.allocation.disk.watermark.high":"85%"}}""");

    assertEquals(Optional.empty(), ReindexDiskPreflight.enforcedHighWatermark(thresholdsOff));
    assertEquals(
        Optional.empty(),
        ReindexDiskPreflight.enforcedHighWatermark(NullNode.getInstance()),
        "settings that cannot be read do not become a 90% limit");
    assertEquals(
        Optional.empty(),
        ReindexDiskPreflight.enforcedHighWatermark(
            json(
                """
                {"error":{"type":"security_exception","reason":"no permissions"},"status":403}""")),
        "an error body is not the cluster's settings");
    assertEquals(
        85.0, ReindexDiskPreflight.enforcedHighWatermark(thresholdsOn).orElseThrow().usedPercent());
  }

  @Test
  void onlyDataNodesWithADiskAreWeighed() {
    JsonNode nodesStats =
        json(
            """
            {"nodes":{
              "a":{"name":"data-1","roles":["data","ingest"],
                   "fs":{"total":{"total_in_bytes":1000,"available_in_bytes":400}}},
              "b":{"name":"master-1","roles":["master"],
                   "fs":{"total":{"total_in_bytes":1000,"available_in_bytes":10}}},
              "c":{"name":"hot-1","roles":["data_hot"],
                   "fs":{"total":{"total_in_bytes":2000,"available_in_bytes":1000}}},
              "d":{"name":"frozen-1","roles":["data_frozen"],
                   "fs":{"total":{"total_in_bytes":2000,"available_in_bytes":100}}}}}""");

    List<NodeDisk> nodes = ReindexDiskPreflight.dataNodes(nodesStats);

    assertEquals(
        Set.of("data-1", "hot-1"), Set.copyOf(nodes.stream().map(NodeDisk::name).toList()));
  }

  @Test
  void unassignedShardsHaveNoNodeToGrowOn() {
    JsonNode catShards =
        json(
            """
            [{"index":"t","state":"STARTED","store":"1024","node":"data-1"},
             {"index":"t","state":"UNASSIGNED","store":null,"node":null},
             {"index":"t","state":"INITIALIZING","store":"","node":"data-2"}]""");

    assertEquals(
        List.of(new ShardCopy("t", "data-1", 1024)), ReindexDiskPreflight.shardCopies(catShards));
  }

  @Test
  void theLiveIndexesOfAnEntityAreItsCanonicalNameAndWhateverItsAliasPointsAt() {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getClusterAlias()).thenReturn("openmetadata");
    when(repository.isColumnIndexingEnabled()).thenReturn(true);
    when(repository.getIndexMapping(Entity.TABLE))
        .thenReturn(IndexMapping.builder().indexName("table_search_index").build());
    when(repository.getIndexMapping(Entity.TABLE_COLUMN))
        .thenReturn(IndexMapping.builder().indexName("column_search_index").build());
    JsonNode catAliases =
        json(
            """
            [{"alias":"openmetadata_table_search_index","index":"%s"},
             {"alias":"openmetadata_all","index":"openmetadata_topic_search_index"}]"""
                .formatted(TABLE_LIVE));

    Set<String> live = ReindexDiskPreflight.liveIndexes(repository, List.of("table"), catAliases);

    assertEquals(
        Set.of("openmetadata_table_search_index", TABLE_LIVE, "openmetadata_column_search_index"),
        live);
  }

  private static JsonNode json(String text) {
    return JsonUtils.readTree(text);
  }
}
