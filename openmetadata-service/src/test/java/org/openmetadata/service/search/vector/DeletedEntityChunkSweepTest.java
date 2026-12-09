package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.vector.VectorIndexService.DeletedEntityChunksRemoved;
import org.openmetadata.service.search.vector.VectorIndexService.LiveEntities;

class DeletedEntityChunkSweepTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String INDEX = "data_asset_embeddings_chunks";

  @Test
  void onlyTheChunksOfEntitiesNotFoundLiveAreDeleted() {
    Pages pages = new Pages(List.of(page("orders:table", "refunds:table", "sales:dashboard")));
    List<String> asked = new ArrayList<>();
    LiveEntities live =
        (type, ids) -> {
          asked.add(type + " " + ids);
          return "table".equals(type) ? Set.of("orders") : Set.of();
        };

    DeletedEntityChunksRemoved removed = new DeletedEntityChunkSweep(pages).sweep(INDEX, live);

    assertEquals(List.of(List.of("refunds", "sales")), pages.deleted);
    assertEquals(2, removed.parents());
    assertEquals(List.of("table [orders, refunds]", "dashboard [sales]"), asked);
  }

  /** A chunk with no entity type cannot be checked, so it stays. */
  @Test
  void aParentWithNoEntityTypeKeepsItsChunks() {
    Pages pages = new Pages(List.of(page("orders:", "refunds:table")));

    new DeletedEntityChunkSweep(pages).sweep(INDEX, (type, ids) -> Set.of());

    assertEquals(List.of(List.of("refunds")), pages.deleted);
  }

  @Test
  void everyPageIsReadUntilAnEmptyOne() {
    Pages pages = new Pages(List.of(page("a:table"), page("b:table"), page()));

    DeletedEntityChunksRemoved removed =
        new DeletedEntityChunkSweep(pages).sweep(INDEX, (type, ids) -> Set.of());

    assertEquals(List.of(List.of("a"), List.of("b")), pages.deleted);
    assertEquals(2, removed.parents());
    assertEquals("b", pages.afterKeys.getLast(), "each page starts after the last one");
  }

  @Test
  void aPageOfLiveEntitiesSendsNoDelete() {
    Pages pages = new Pages(List.of(page("orders:table")));

    new DeletedEntityChunkSweep(pages).sweep(INDEX, (type, ids) -> Set.copyOf(ids));

    assertEquals(List.of(), pages.deleted);
  }

  /** A pass that leaves a deleted entity's chunks behind must not be recorded as done. */
  @Test
  void aChunkSetStillStoredFailsThePass() {
    Pages pages = new Pages(List.of(page("refunds:table")));
    pages.failing = Map.of("refunds", new IllegalStateException("429 after retries"));

    assertThrows(
        IllegalStateException.class,
        () -> new DeletedEntityChunkSweep(pages).sweep(INDEX, (type, ids) -> Set.of()));
  }

  /**
   * Parent ids are random, so pages ordered by id mix every type, and each type in a page costs
   * one database lookup. Ordered by type first, a page holds one type, or two at a boundary.
   */
  @Test
  void aPageHoldsTheParentsOfOneTypeSoTheSweepLooksUpATypeOncePerPage() {
    List<String> types = List.of("table", "dashboard", "pipeline");
    CompositeIndex index = new CompositeIndex();
    IntStream.range(0, 1200)
        .forEach(i -> index.parents.add(List.of(types.get(i % 3), "p" + (10000 + i))));
    List<String> lookups = new ArrayList<>();
    LiveEntities live =
        (type, ids) -> {
          lookups.add(type);
          return Set.of();
        };

    DeletedEntityChunksRemoved removed = new DeletedEntityChunkSweep(index).sweep(INDEX, live);

    assertEquals(1200, removed.parents(), "every parent was read and none is live");
    assertEquals(4, index.pagesServed, "three full pages and the empty one");
    assertTrue(
        lookups.size() <= 3 + types.size() - 1,
        "one lookup per page, plus one per type boundary, but was " + lookups);
  }

  /** A check that runs out of time stops before its next page and reports it did not finish. */
  @Test
  void aSweepOutOfTimeStopsBeforeTheNextPage() {
    Pages pages = new Pages(List.of(page("a:table"), page("b:table"), page()));
    DeletedEntityChunkSweep sweep = new DeletedEntityChunkSweep(pages);

    DeletedEntityChunksRemoved removed =
        sweep.sweep(INDEX, (type, ids) -> Set.of(), () -> sweep.pagesRead() >= 1);

    assertEquals(List.of(List.of("a")), pages.deleted);
    assertEquals(1, removed.parents());
    assertFalse(sweep.finished());
  }

  @Test
  void aSweepThatReadsEveryPageFinished() {
    Pages pages = new Pages(List.of(page("a:table"), page()));
    DeletedEntityChunkSweep sweep = new DeletedEntityChunkSweep(pages);

    sweep.sweep(INDEX, (type, ids) -> Set.of(), () -> false);

    assertTrue(sweep.finished());
  }

  /**
   * A chunk index answering a composite aggregation as the engines do: buckets sorted by the
   * request's sources in their order, a missing value first, a page after its {@code after} key.
   */
  private static final class CompositeIndex implements DeletedEntityChunkSweep.Requests {
    private static final Comparator<String> VALUE =
        Comparator.nullsFirst(Comparator.naturalOrder());
    private final List<List<String>> parents = new ArrayList<>();
    private int pagesServed;

    @Override
    public JsonNode search(String index, String body) {
      JsonNode composite = Pages.readTree(body).path("aggs").path("parents").path("composite");
      List<String> sources = new ArrayList<>();
      composite.path("sources").forEach(source -> sources.add(source.fieldNames().next()));
      Comparator<List<String>> order = byKey(sources.size());
      List<String> after = keyOf(composite.path("after"), sources);
      List<List<String>> page =
          parents.stream()
              .map(parent -> inSourceOrder(parent, sources))
              .sorted(order)
              .filter(key -> after == null || order.compare(key, after) > 0)
              .limit(composite.path("size").asInt())
              .toList();
      pagesServed++;
      ArrayNode buckets = MAPPER.createArrayNode();
      page.forEach(key -> buckets.addObject().put("doc_count", 1).set("key", toJson(key, sources)));
      ObjectNode aggregation = MAPPER.createObjectNode();
      aggregation.set("buckets", buckets);
      if (!page.isEmpty()) {
        aggregation.set("after_key", toJson(page.getLast(), sources));
      }
      ObjectNode response = MAPPER.createObjectNode();
      response.putObject("aggregations").set("parents", aggregation);
      return response;
    }

    @Override
    public Map<String, Exception> deleteChunkSets(String index, List<String> parentIds) {
      return Map.of();
    }

    /** A parent is {@code [entityType, parentId]}; its key lists them in the sources' order. */
    private static List<String> inSourceOrder(List<String> parent, List<String> sources) {
      return sources.stream()
          .map(source -> "entityType".equals(source) ? parent.get(0) : parent.get(1))
          .toList();
    }

    private static List<String> keyOf(JsonNode after, List<String> sources) {
      return after.isMissingNode()
          ? null
          : sources.stream().map(source -> after.path(source).asText()).toList();
    }

    private static ObjectNode toJson(List<String> key, List<String> sources) {
      ObjectNode json = MAPPER.createObjectNode();
      IntStream.range(0, sources.size()).forEach(i -> json.put(sources.get(i), key.get(i)));
      return json;
    }

    private static Comparator<List<String>> byKey(int size) {
      Comparator<List<String>> order = Comparator.comparing(key -> key.get(0), VALUE);
      for (int i = 1; i < size; i++) {
        int field = i;
        order = order.thenComparing(key -> key.get(field), VALUE);
      }
      return order;
    }
  }

  /** Each page is the buckets of one composite aggregation; the last one is empty. */
  private static ObjectNode page(String... parents) {
    ArrayNode buckets = MAPPER.createArrayNode();
    for (String parent : parents) {
      String[] idAndType = parent.split(":", -1);
      ObjectNode key = buckets.addObject().put("doc_count", 1).putObject("key");
      key.put("parentId", idAndType[0]);
      if (idAndType[1].isEmpty()) {
        key.putNull("entityType");
      } else {
        key.put("entityType", idAndType[1]);
      }
    }
    ObjectNode aggregation = MAPPER.createObjectNode();
    aggregation.set("buckets", buckets);
    if (!buckets.isEmpty()) {
      aggregation
          .putObject("after_key")
          .set("parentId", buckets.get(buckets.size() - 1).path("key").path("parentId"));
    }
    ObjectNode response = MAPPER.createObjectNode();
    response.putObject("aggregations").set("parents", aggregation);
    return response;
  }

  private static final class Pages implements DeletedEntityChunkSweep.Requests {
    private final List<ObjectNode> pages;
    private final List<List<String>> deleted = new ArrayList<>();
    private final List<String> afterKeys = new ArrayList<>();
    private Map<String, Exception> failing = Map.of();
    private int next;

    private Pages(List<ObjectNode> pages) {
      this.pages = pages;
    }

    @Override
    public JsonNode search(String index, String body) {
      JsonNode after = readTree(body).path("aggs").path("parents").path("composite").path("after");
      if (!after.isMissingNode()) {
        afterKeys.add(after.path("parentId").asText());
      }
      return next < pages.size() ? pages.get(next++) : page();
    }

    @Override
    public Map<String, Exception> deleteChunkSets(String index, List<String> parentIds) {
      deleted.add(List.copyOf(parentIds));
      return failing;
    }

    private static JsonNode readTree(String body) {
      try {
        return MAPPER.readTree(body);
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
