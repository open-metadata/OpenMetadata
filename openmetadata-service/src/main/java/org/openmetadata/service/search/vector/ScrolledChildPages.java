package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh.Children;

/**
 * Lists a parent's children of the given entity types from the entity indices with one scroll, a
 * page at a time. The scroll is kept open while a page is refreshed, which can wait for busy lanes,
 * so its keep-alive is {@link ChildChunkAccessRefresh#PAGE_WAIT} plus five minutes; one refresh
 * runs at a time, so at most one scroll is open.
 */
@Slf4j
final class ScrolledChildPages implements ChildChunkAccessRefresh.ChildPages {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String KEEP_ALIVE =
      ChildChunkAccessRefresh.PAGE_WAIT.plusMinutes(5).toMinutes() + "m";

  private final Supplier<VectorIndexService> search;

  ScrolledChildPages(Supplier<VectorIndexService> search) {
    this.search = search;
  }

  @Override
  public void forEachPage(Children children, int pageSize, Consumer<List<EntityReference>> page) {
    VectorIndexService service = search.get();
    String scrollId = null;
    try {
      JsonNode response =
          read(
              service.executeGenericRequest(
                  "POST", firstPageEndpoint(children), firstPage(children, pageSize)));
      scrollId = response.path("_scroll_id").asText(null);
      List<EntityReference> references = references(response);
      while (!references.isEmpty()) {
        page.accept(references);
        response = read(service.executeGenericRequest("POST", "/_search/scroll", next(scrollId)));
        scrollId = response.path("_scroll_id").asText(scrollId);
        references = references(response);
      }
    } finally {
      clear(service, scrollId);
    }
  }

  private static String firstPageEndpoint(Children children) {
    return "/"
        + String.join(",", children.indices())
        + "/_search?scroll="
        + KEEP_ALIVE
        + "&ignore_unavailable=true";
  }

  static String firstPage(Children children, int pageSize) {
    ObjectNode body = MAPPER.createObjectNode().put("size", pageSize);
    body.putArray("_source").add("id").add("entityType");
    body.putArray("sort").add("_doc");
    ArrayNode filter = body.putObject("query").putObject("bool").putArray("filter");
    filter.addObject().putObject("term").put(children.field(), children.parentId());
    filter
        .addObject()
        .putObject("terms")
        .set("entityType", MAPPER.valueToTree(children.entityTypes()));
    return body.toString();
  }

  private static String next(String scrollId) {
    return MAPPER
        .createObjectNode()
        .put("scroll", KEEP_ALIVE)
        .put("scroll_id", scrollId)
        .toString();
  }

  static List<EntityReference> references(JsonNode response) {
    List<EntityReference> references = new ArrayList<>();
    for (JsonNode hit : response.path("hits").path("hits")) {
      JsonNode source = hit.path("_source");
      String type = source.path("entityType").asText(null);
      String id = source.path("id").asText(hit.path("_id").asText(null));
      if (type != null && id != null) {
        references.add(new EntityReference().withType(type).withId(UUID.fromString(id)));
      }
    }
    return references;
  }

  private static void clear(VectorIndexService service, String scrollId) {
    if (scrollId != null) {
      try {
        ObjectNode body = MAPPER.createObjectNode();
        body.putArray("scroll_id").add(scrollId);
        service.executeGenericRequest("DELETE", "/_search/scroll", body.toString());
      } catch (RuntimeException e) {
        // An open scroll holds resources until its keep-alive ends, and the engines cap how many
        // are open, so a clear that keeps failing has to be seen.
        LOG.warn("Could not clear a child scroll; it expires on its own: {}", e.getMessage());
      }
    }
  }

  private static JsonNode read(String json) {
    try {
      return MAPPER.readTree(json);
    } catch (IOException e) {
      throw new UncheckedIOException("Unreadable child listing", e);
    }
  }
}
