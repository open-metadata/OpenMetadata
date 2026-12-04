package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.Set;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Resolves memory anchor access at the service boundary, before a vector query is rendered or paged. */
public final class VectorSearchMemoryAccess {
  private static final ContextMemorySearchVisibility MEMORY_VISIBILITY =
      new ContextMemorySearchVisibility(new OpenSearchQueryBuilderFactory());

  private VectorSearchMemoryAccess() {}

  public static Set<String> readableAnchorIds(VectorSearchParameters parameters) {
    return MEMORY_VISIBILITY.readableAnchorIds(
        parameters.subjectContext(),
        ContextMemoryAnchorPins.of(parameters.filters(), parameters.queryFilter()));
  }

  static boolean needsFileAnchorProbe(SubjectContext subject) {
    return MEMORY_VISIBILITY.isVisibilityEnforced(subject);
  }

  /** ADR:2026-12-04-company-context-resolves-file-memory-anchors */
  static Set<String> readableFileMemoryAnchors(
      VectorIndexService index, String target, SubjectContext subject, String probe) {
    final JsonNode response =
        JsonUtils.readTree(index.executeGenericRequest("POST", "/" + target + "/_search", probe));
    final JsonNode hits = response.path("hits").path("hits");
    if (response.path("timed_out").asBoolean()
        || response.path("_shards").path("failed").asInt() > 0
        || !hits.isArray()) {
      throw new IllegalStateException("Incomplete file memory anchor search");
    }
    final Set<String> candidates = candidateAnchors(hits);
    return candidates.isEmpty()
        ? Set.of()
        : ContextMemoryVisibility.readableListingAnchorIds(subject.user().getName(), candidates);
  }

  private static Set<String> candidateAnchors(JsonNode hits) {
    final Set<String> ids = new LinkedHashSet<>();
    final int limit = Math.min(hits.size(), VectorSearchQueryBuilder.FILE_MEMORY_CANDIDATE_LIMIT);
    for (int position = 0; position < limit; position++) {
      final String id =
          hits.get(position).path("_source").path(ContextMemoryIndex.FIELD_ANCHOR_ID).textValue();
      if (id != null && !ContextMemoryIndex.UNANCHORED.equals(id)) {
        ids.add(id);
      }
    }
    return ids;
  }
}
