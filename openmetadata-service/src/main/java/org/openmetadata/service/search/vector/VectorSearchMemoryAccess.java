package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Resolves memory anchor access at the service boundary, before a vector query is rendered or paged. */
public final class VectorSearchMemoryAccess {
  private static final String ANCHORS = "anchors";
  private static final String ANCHOR_ID = ContextMemoryIndex.FIELD_ANCHOR_ID;
  private static final ContextMemorySearchVisibility MEMORY_VISIBILITY =
      new ContextMemorySearchVisibility(new OpenSearchQueryBuilderFactory());

  private VectorSearchMemoryAccess() {}

  public static Set<String> readableAnchorIds(VectorSearchParameters parameters) {
    return MEMORY_VISIBILITY.readableAnchorIds(
        parameters.subjectContext(),
        ContextMemoryAnchorPins.of(parameters.filters(), parameters.queryFilter()));
  }

  /** ADR:2026-12-04-company-context-resolves-file-memory-anchors */
  static Set<String> readableFileMemoryAnchors(
      VectorIndexService index, String target, SubjectContext subject) {
    Set<String> readable = new HashSet<>();
    if (MEMORY_VISIBILITY.isVisibilityEnforced(subject)) {
      ObjectNode composite = JsonUtils.getObjectMapper().createObjectNode();
      composite.put("size", ContextMemorySearchVisibility.LISTING_ANCHOR_PAGE_SIZE);
      composite.set(
          "sources",
          JsonUtils.valueToTree(
              List.of(Map.of(ANCHOR_ID, Map.of("terms", Map.of("field", ANCHOR_ID))))));
      Map<String, Object> request = fileAnchorRequest(composite);
      JsonNode after;
      do {
        JsonNode page = fileAnchorPage(index, target, request);
        readable.addAll(
            ContextMemoryVisibility.readableListingAnchorIds(
                subject.user().getName(), anchorIds(page.path("buckets"))));
        after = page.path("after_key");
        composite.set("after", after);
      } while (!after.isEmpty());
    }
    return Set.copyOf(readable);
  }

  private static Map<String, Object> fileAnchorRequest(ObjectNode composite) {
    return Map.of(
        "size",
        0,
        "track_total_hits",
        false,
        "timeout",
        "30s",
        "query",
        Map.of(
            "bool",
            Map.of(
                "filter",
                    List.of(
                        term(
                            ContextMemorySearchVisibility.FIELD_ENTITY_TYPE, Entity.CONTEXT_MEMORY),
                        term("sourceType", ContextMemorySourceType.FILE_EXTRACTION.value()),
                        term(ContextMemoryIndex.FIELD_STATUS, ContextMemoryStatus.APPROVED.value()),
                        term(
                            ContextMemorySearchVisibility.FIELD_VISIBILITY,
                            MemoryVisibility.ENTITY.value()),
                        Map.of("exists", Map.of("field", "embedding"))),
                "must_not", term(ANCHOR_ID, ContextMemoryIndex.UNANCHORED))),
        "aggs",
        Map.of(ANCHORS, Map.of("composite", composite)));
  }

  private static Map<String, Object> term(String field, String value) {
    return Map.of("term", Map.of(field, value));
  }

  private static JsonNode fileAnchorPage(
      VectorIndexService index, String target, Map<String, Object> request) {
    JsonNode response =
        JsonUtils.readTree(
            index.executeGenericRequest(
                "POST", "/" + target + "/_search", JsonUtils.pojoToJson(request)));
    JsonNode page = response.path("aggregations").path(ANCHORS);
    if (response.path("timed_out").asBoolean()
        || response.path("_shards").path("failed").asInt() > 0
        || !page.path("buckets").isArray()) {
      throw new IllegalStateException("Incomplete file memory anchor search");
    }
    return page;
  }

  private static List<String> anchorIds(JsonNode buckets) {
    List<String> ids = new ArrayList<>();
    buckets.forEach(bucket -> ids.add(bucket.path("key").path(ANCHOR_ID).asText()));
    return ids;
  }
}
