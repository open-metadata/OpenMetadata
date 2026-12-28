package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh.Children;

class ScrolledChildPagesTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Children SCHEMA_CHILDREN =
      new Children(
          List.of("table", "storedProcedure"),
          List.of(Entity.TABLE, Entity.STORED_PROCEDURE),
          "databaseSchema.id",
          "schema-1");

  private final VectorIndexService search = mock(VectorIndexService.class);
  private final ScrolledChildPages pages = new ScrolledChildPages(() -> search);

  /**
   * The aliases of a child type also cover other documents that name the parent, such as columns
   * behind {@code table}; only the child types are listed, a page at a time until one comes back
   * empty, and the scroll is cleared at the end.
   */
  @Test
  void listsOnlyTheChildTypesAPageAtATimeAndClearsTheScroll() throws Exception {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    when(search.executeGenericRequest(eq("POST"), anyString(), anyString()))
        .thenReturn(page("scroll-1", first))
        .thenReturn(page("scroll-2", second))
        .thenReturn(page("scroll-3"));
    List<List<UUID>> listed = new ArrayList<>();

    pages.forEachPage(SCHEMA_CHILDREN, 500, page -> listed.add(ids(page)));

    assertEquals(List.of(List.of(first), List.of(second)), listed);
    ArgumentCaptor<String> endpoints = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
    verify(search, org.mockito.Mockito.times(3))
        .executeGenericRequest(eq("POST"), endpoints.capture(), bodies.capture());
    assertEquals(
        List.of(
            "/table,storedProcedure/_search?scroll=15m&ignore_unavailable=true",
            "/_search/scroll",
            "/_search/scroll"),
        endpoints.getAllValues());
    JsonNode filter = MAPPER.readTree(bodies.getAllValues().getFirst()).at("/query/bool/filter");
    assertEquals("schema-1", filter.at("/0/bool/should/0/term/databaseSchema.id").asText());
    assertEquals(
        MAPPER.valueToTree(List.of(Entity.TABLE, Entity.STORED_PROCEDURE)),
        filter.at("/1/terms/entityType"));
    assertEquals(500, MAPPER.readTree(bodies.getAllValues().getFirst()).path("size").asInt());
    assertEquals(
        "scroll-1", MAPPER.readTree(bodies.getAllValues().get(1)).path("scroll_id").asText());
    verify(search).executeGenericRequest("DELETE", "/_search/scroll", clear("scroll-3"));
  }

  /**
   * Some parent fields are mapped dynamically, as text with a keyword subfield, where a term on the
   * text field never matches an id. The listing matches either, as the update-by-query does.
   */
  @Test
  void theParentMatchesOnTheFieldOrItsKeywordSubfield() throws Exception {
    when(search.executeGenericRequest(eq("POST"), anyString(), anyString()))
        .thenReturn(page("scroll-1"));
    Children subDomains =
        new Children(List.of("domain"), List.of(Entity.DOMAIN), "parent.id", "domain-1");

    pages.forEachPage(subDomains, 500, page -> {});

    ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
    verify(search).executeGenericRequest(eq("POST"), anyString(), bodies.capture());
    JsonNode parent = MAPPER.readTree(bodies.getValue()).at("/query/bool/filter/0/bool");
    assertEquals(1, parent.path("minimum_should_match").asInt());
    assertEquals("domain-1", parent.at("/should/0/term/parent.id").asText());
    assertEquals("domain-1", parent.at("/should/1/term/parent.id.keyword").asText());
  }

  /**
   * The holders of a renamed name are the chunk headers that hold it, or a name below it, in any of
   * the fields; each is read back as the entity it belongs to.
   */
  @Test
  void theHoldersOfARenamedNameAreTheChunkHeadersThatHoldIt() throws Exception {
    AbstractVectorIndexService chunks = mock(AbstractVectorIndexService.class);
    when(chunks.getChunkIndexName()).thenReturn("vector_chunks");
    UUID holder = UUID.randomUUID();
    when(chunks.executeGenericRequest(eq("POST"), anyString(), any()))
        .thenReturn("{}")
        .thenReturn(holderHit("scroll-1", holder))
        .thenReturn(page("scroll-2"));
    List<List<UUID>> listed = new ArrayList<>();

    new ScrolledChildPages(() -> chunks)
        .forEachHolderPage(
            new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN", "policyTags"), "Cls.old"),
            500,
            page -> listed.add(ids(page)));

    assertEquals(List.of(List.of(holder)), listed);
    ArgumentCaptor<String> endpoints = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
    verify(chunks, times(3))
        .executeGenericRequest(eq("POST"), endpoints.capture(), bodies.capture());
    assertEquals(
        "/vector_chunks/_refresh?ignore_unavailable=true&allow_no_indices=true",
        endpoints.getAllValues().getFirst(),
        "a chunk index that does not exist yet lists nothing instead of failing the listing");
    assertEquals(
        "/vector_chunks/_search?scroll=15m&ignore_unavailable=true",
        endpoints.getAllValues().get(1));
    JsonNode filter = MAPPER.readTree(bodies.getAllValues().get(1)).at("/query/bool/filter");
    assertEquals(0, filter.at("/0/term/chunkIndex").asInt(-1));
    JsonNode should = filter.at("/1/bool/should");
    assertEquals("Cls.old", should.at("/0/term/tags.tagFQN").asText());
    assertEquals("Cls.old.", should.at("/1/prefix/tags.tagFQN").asText());
    assertEquals("Cls.old", should.at("/2/term/policyTags").asText());
    assertEquals("Cls.old.", should.at("/3/prefix/policyTags").asText());
    assertEquals(1, filter.at("/1/bool/minimum_should_match").asInt());
    verify(chunks).executeGenericRequest("DELETE", "/_search/scroll", clear("scroll-2"));
  }

  /**
   * Chunk writes are not refreshed, so a holder written a moment ago is searchable only once the
   * chunk index is refreshed; the scroll is opened after that.
   */
  @Test
  void aHolderWrittenButNotYetRefreshedIsListedOnceTheChunkIndexIsRefreshed() {
    AbstractVectorIndexService chunks = mock(AbstractVectorIndexService.class);
    when(chunks.getChunkIndexName()).thenReturn("vector_chunks");
    UUID holder = UUID.randomUUID();
    boolean[] refreshed = {false};
    when(chunks.executeGenericRequest(eq("POST"), anyString(), any()))
        .thenAnswer(
            call -> {
              String endpoint = call.getArgument(1);
              String answer = page("scroll-end");
              if (endpoint.contains("/_refresh")) {
                refreshed[0] = true;
                answer = "{}";
              } else if (endpoint.contains("/_search?scroll=") && refreshed[0]) {
                answer = holderHit("scroll-1", holder);
              }
              return answer;
            });
    List<List<UUID>> listed = new ArrayList<>();

    new ScrolledChildPages(() -> chunks)
        .forEachHolderPage(
            new ChildChunkAccessRefresh.HeldName(List.of("tags.tagFQN"), "Cls.old"),
            500,
            page -> listed.add(ids(page)));

    assertEquals(List.of(List.of(holder)), listed);
  }

  /**
   * After a delete only the deleted value itself is listed, not the names below it, which each
   * child's own delete lists; and only the entity types that inherit the value when the held name
   * names them.
   */
  @Test
  void aDeletedValueIsHeldExactlyAndByTheEntityTypesItNames() throws Exception {
    JsonNode query =
        MAPPER.readTree(
            ScrolledChildPages.holderPage(
                ChildChunkAccessRefresh.HeldName.exactly(
                    List.of(VectorDocBuilder.REVIEWER_ID_FIELD),
                    "user-1",
                    List.of(Entity.TEST_CASE)),
                500));

    JsonNode filter = query.at("/query/bool/filter");
    assertEquals(0, filter.at("/0/term/chunkIndex").asInt(-1));
    assertEquals(Entity.TEST_CASE, filter.at("/1/terms/entityType/0").asText());
    JsonNode should = filter.at("/2/bool/should");
    assertEquals(1, should.size(), "no clause for a name below the deleted one");
    assertEquals("user-1", should.at("/0/term/reviewers.id").asText());
  }

  /**
   * A page answered while a shard fails or the search times out holds only some of the children;
   * the listing fails, so the change is retried instead of counted as carried.
   */
  @ParameterizedTest
  @ValueSource(strings = {"failed shard", "timed out"})
  void aPageAnsweredWithoutEveryShardFailsTheListing(String answer) {
    ObjectNode partial = (ObjectNode) readTree(page("scroll-1", UUID.randomUUID()));
    if ("timed out".equals(answer)) {
      partial.put("timed_out", true);
    } else {
      partial.putObject("_shards").put("total", 2).put("successful", 1).put("failed", 1);
    }
    when(search.executeGenericRequest(eq("POST"), anyString(), anyString()))
        .thenReturn(partial.toString())
        .thenReturn(page("scroll-2"));
    List<List<UUID>> listed = new ArrayList<>();

    assertThrows(
        IllegalStateException.class,
        () -> pages.forEachPage(SCHEMA_CHILDREN, 500, page -> listed.add(ids(page))));

    assertEquals(List.of(), listed, "no child of a partial page is taken as listed");
    verify(search).executeGenericRequest("DELETE", "/_search/scroll", clear("scroll-1"));
  }

  @Test
  void aPageThatFailsStillClearsTheScroll() {
    when(search.executeGenericRequest(eq("POST"), anyString(), anyString()))
        .thenReturn(page("scroll-1", UUID.randomUUID()));

    assertThrows(
        IllegalStateException.class,
        () ->
            pages.forEachPage(
                SCHEMA_CHILDREN,
                500,
                page -> {
                  throw new IllegalStateException("lanes refused");
                }));

    verify(search).executeGenericRequest("DELETE", "/_search/scroll", clear("scroll-1"));
  }

  private static String page(String scrollId, UUID... ids) {
    ObjectNode response = MAPPER.createObjectNode().put("_scroll_id", scrollId);
    ArrayNode hits = response.putObject("hits").putArray("hits");
    for (UUID id : ids) {
      hits.addObject()
          .put("_id", id.toString())
          .putObject("_source")
          .put("id", id.toString())
          .put("entityType", Entity.TABLE);
    }
    return response.toString();
  }

  private static String holderHit(String scrollId, UUID holder) {
    ObjectNode response = MAPPER.createObjectNode().put("_scroll_id", scrollId);
    response
        .putObject("hits")
        .putArray("hits")
        .addObject()
        .put("_id", holder + "_0")
        .putObject("_source")
        .put("parentId", holder.toString())
        .put("entityType", Entity.TABLE);
    return response.toString();
  }

  private static JsonNode readTree(String json) {
    try {
      return MAPPER.readTree(json);
    } catch (Exception e) {
      throw new IllegalStateException("Unreadable test page", e);
    }
  }

  private static String clear(String scrollId) {
    ObjectNode body = MAPPER.createObjectNode();
    body.putArray("scroll_id").add(scrollId);
    return body.toString();
  }

  private static List<UUID> ids(List<EntityReference> page) {
    return page.stream().map(EntityReference::getId).toList();
  }
}
