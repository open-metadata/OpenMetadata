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
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh.HeldName;

/**
 * Lists a parent's children of the given entity types from the entity indices with one scroll, a
 * page at a time, or the entities whose chunks still hold a renamed name from the chunk index. The
 * scroll is kept open while a page is refreshed, which can wait for busy lanes, so its keep-alive
 * is {@link ChildChunkAccessRefresh#PAGE_WAIT} plus five minutes; one refresh runs at a time, so at
 * most one scroll is open.
 */
@Slf4j
final class ScrolledChildPages implements ChildChunkAccessRefresh.ChildPages {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String KEEP_ALIVE =
      ChildChunkAccessRefresh.PAGE_WAIT.plusMinutes(5).toMinutes() + "m";
  private static final String PARENT_ID = "parentId";
  private static final String ENTITY_TYPE = "entityType";

  private final Supplier<VectorIndexService> search;

  ScrolledChildPages(Supplier<VectorIndexService> search) {
    this.search = search;
  }

  @Override
  public void forEachPage(Children children, int pageSize, Consumer<List<EntityReference>> page) {
    scroll(
        endpoint(children.indices()),
        firstPage(children, pageSize),
        "the children of " + children.parentId(),
        "id",
        page);
  }

  /**
   * The headers (chunk 0) of the chunks that hold the name, or a name below it, in one of the
   * fields; each names its entity in {@code parentId}.
   */
  @Override
  public void forEachHolderPage(
      HeldName heldName, int pageSize, Consumer<List<EntityReference>> page) {
    if (!(search.get() instanceof AbstractVectorIndexService service)) {
      throw new IllegalStateException("No chunk index to list the holders of a renamed name from");
    }
    final String chunkIndex = service.getChunkIndexName();
    // Chunk writes are not refreshed, and a scroll lists only what was searchable when it opened.
    // A missing chunk index lists nothing, as the scroll does, rather than failing the listing.
    service.executeGenericRequest(
        "POST", "/" + chunkIndex + "/_refresh?ignore_unavailable=true&allow_no_indices=true", null);
    scroll(
        endpoint(List.of(chunkIndex)),
        holderPage(heldName, pageSize),
        "the chunks that name " + heldName.value(),
        PARENT_ID,
        page);
  }

  private void scroll(
      String endpoint,
      String firstPage,
      String subject,
      String idField,
      Consumer<List<EntityReference>> page) {
    VectorIndexService service = search.get();
    String scrollId = null;
    try {
      JsonNode response = read(service.executeGenericRequest("POST", endpoint, firstPage));
      scrollId = response.path("_scroll_id").asText(null);
      List<EntityReference> references = references(requireEveryShard(subject, response), idField);
      while (!references.isEmpty()) {
        page.accept(references);
        response = read(service.executeGenericRequest("POST", "/_search/scroll", next(scrollId)));
        scrollId = response.path("_scroll_id").asText(scrollId);
        references = references(requireEveryShard(subject, response), idField);
      }
    } finally {
      clear(service, scrollId);
    }
  }

  private static String endpoint(List<String> indices) {
    return "/"
        + String.join(",", indices)
        + "/_search?scroll="
        + KEEP_ALIVE
        + "&ignore_unavailable=true";
  }

  static String firstPage(Children children, int pageSize) {
    ObjectNode body = MAPPER.createObjectNode().put("size", pageSize);
    body.putArray("_source").add("id").add(ENTITY_TYPE);
    body.putArray("sort").add("_doc");
    ArrayNode filter = body.putObject("query").putObject("bool").putArray("filter");
    filter.add(parentMatch(children));
    filter
        .addObject()
        .putObject("terms")
        .set(ENTITY_TYPE, MAPPER.valueToTree(children.entityTypes()));
    return body.toString();
  }

  /**
   * The parent field, or its keyword subfield. A parent field missing from a static mapping, such as
   * a domain's {@code parent.id} or an MCP server's {@code service.id}, is mapped dynamically as text
   * with a keyword subfield, and a term on the text field never matches an id, so the
   * update-by-query matches on either and the listing does the same.
   */
  private static ObjectNode parentMatch(Children children) {
    ObjectNode match = MAPPER.createObjectNode();
    ObjectNode bool = match.putObject("bool");
    ArrayNode should = bool.putArray("should");
    should.addObject().putObject("term").put(children.field(), children.parentId());
    should.addObject().putObject("term").put(children.field() + ".keyword", children.parentId());
    bool.put("minimum_should_match", 1);
    return match;
  }

  /**
   * Chunk 0 of each set whose fields hold the name, or one below it when the held name asks for
   * that, of the held name's entity types when it names any. The name and the fields are keywords
   * on the chunk index, so the match is exact and case sensitive, as the access filter's.
   */
  static String holderPage(HeldName heldName, int pageSize) {
    final ObjectNode body = MAPPER.createObjectNode().put("size", pageSize);
    body.putArray("_source").add(PARENT_ID).add(ENTITY_TYPE);
    body.putArray("sort").add("_doc");
    final ArrayNode filter = body.putObject("query").putObject("bool").putArray("filter");
    filter.addObject().putObject("term").put("chunkIndex", 0);
    if (!heldName.entityTypes().isEmpty()) {
      final ArrayNode types = filter.addObject().putObject("terms").putArray(ENTITY_TYPE);
      heldName.entityTypes().forEach(types::add);
    }
    final ObjectNode bool = filter.addObject().putObject("bool");
    final ArrayNode should = bool.putArray("should");
    for (String field : heldName.fields()) {
      should.addObject().putObject("term").put(field, heldName.value());
      if (heldName.orBelow()) {
        should.addObject().putObject("prefix").put(field, heldName.value() + ".");
      }
    }
    bool.put("minimum_should_match", 1);
    return body.toString();
  }

  /**
   * A page answered while a shard fails or the search times out holds only the other shards'
   * children. Taking it as complete would leave the missing children stale with nothing retried.
   */
  private static JsonNode requireEveryShard(String subject, JsonNode response) {
    if (VectorSearchCompleteness.isPartial(response)) {
      throw new IllegalStateException(
          "A page of "
              + subject
              + " was answered without every shard: "
              + response.path("_shards"));
    }
    return response;
  }

  private static String next(String scrollId) {
    return MAPPER
        .createObjectNode()
        .put("scroll", KEEP_ALIVE)
        .put("scroll_id", scrollId)
        .toString();
  }

  static List<EntityReference> references(JsonNode response) {
    return references(response, "id");
  }

  static List<EntityReference> references(JsonNode response, String idField) {
    List<EntityReference> references = new ArrayList<>();
    for (JsonNode hit : response.path("hits").path("hits")) {
      JsonNode source = hit.path("_source");
      String type = source.path(ENTITY_TYPE).asText(null);
      String id = source.path(idField).asText(hit.path("_id").asText(null));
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
