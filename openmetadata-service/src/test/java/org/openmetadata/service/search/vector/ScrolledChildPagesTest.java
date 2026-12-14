package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
    assertEquals("schema-1", filter.at("/0/term/databaseSchema.id").asText());
    assertEquals(
        MAPPER.valueToTree(List.of(Entity.TABLE, Entity.STORED_PROCEDURE)),
        filter.at("/1/terms/entityType"));
    assertEquals(500, MAPPER.readTree(bodies.getAllValues().getFirst()).path("size").asInt());
    assertEquals(
        "scroll-1", MAPPER.readTree(bodies.getAllValues().get(1)).path("scroll_id").asText());
    verify(search).executeGenericRequest("DELETE", "/_search/scroll", clear("scroll-3"));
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

  private static String clear(String scrollId) {
    ObjectNode body = MAPPER.createObjectNode();
    body.putArray("scroll_id").add(scrollId);
    return body.toString();
  }

  private static List<UUID> ids(List<EntityReference> page) {
    return page.stream().map(EntityReference::getId).toList();
  }
}
