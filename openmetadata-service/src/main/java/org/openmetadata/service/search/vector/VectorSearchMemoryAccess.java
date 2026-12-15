package org.openmetadata.service.search.vector;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.search.vector.VectorSearchQueryBuilder.matchesFlatFilter;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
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

  /** Memory sharing and lifecycle apply under either captured Search policy decision. */
  static boolean permitsCurrentMemory(
      ContextMemory memory, VectorSearchParameters parameters, Set<String> readableAnchorIds) {
    final SubjectContext subject = parameters.subjectContext();
    final User user = MEMORY_VISIBILITY.isSubjectResolvable(subject) ? subject.user() : null;
    final Map<String, List<String>> filters =
        parameters.filters() == null ? Map.of() : parameters.filters();
    return matchesMemoryFilters(memory, filters)
        && permitsCurrentStatus(memory, user, filters, readableAnchorIds);
  }

  private static boolean permitsCurrentStatus(
      ContextMemory memory, User user, Map<String, List<String>> filters, Set<String> anchors) {
    final ContextMemoryStatus status = memory.getEntityStatus();
    final boolean owns =
        user != null
            && listOrEmpty(memory.getOwners()).stream()
                .anyMatch(owner -> user.getId().equals(owner.getId()));
    return status != null
        && (ContextMemorySearchVisibility.SEARCHABLE_STATUSES.contains(status)
            ? owns || isApprovedMemoryVisible(memory, user, anchors)
            : owns && ContextMemorySearchVisibility.ownerStatuses(filters).contains(status));
  }

  private static boolean isApprovedMemoryVisible(
      ContextMemory memory, User user, Set<String> readableAnchorIds) {
    final MemoryVisibility visibility = visibilityOf(memory);
    return (user != null && Boolean.TRUE.equals(user.getIsAdmin()))
        || ((visibility == MemoryVisibility.ENTITY || visibility == MemoryVisibility.PUBLIC)
            && admitsAtAnchor(memory, user, readableAnchorIds))
        || (user != null
            && visibility == MemoryVisibility.SHARED
            && ContextMemoryVisibility.isSharedWith(
                memory.getShareConfig().getSharedWith(),
                () -> Set.copyOf(ContextMemorySearchVisibility.sharedPrincipalIds(user))));
  }

  private static boolean admitsAtAnchor(
      ContextMemory memory, User user, Set<String> readableAnchorIds) {
    final EntityReference anchor = memory.getPrimaryEntity();
    return anchor == null
        || (user != null
            && !Boolean.TRUE.equals(anchor.getDeleted())
            && readableAnchorIds.contains(ContextMemoryIndex.anchorId(memory)));
  }

  private static boolean matchesMemoryFilters(
      ContextMemory memory, Map<String, List<String>> filters) {
    final MemoryVisibility visibility = visibilityOf(memory);
    final EntityReference anchor = memory.getPrimaryEntity();
    return matchesFlatFilter(
            filters.get(ContextMemoryIndex.FIELD_STATUS), ContextMemoryIndex.statusValue(memory))
        && matchesFlatFilter(
            filters.get(ContextMemorySearchVisibility.FIELD_VISIBILITY),
            visibility == null ? null : visibility.value())
        && matchesFlatFilter(
            filters.get(ContextMemoryAnchorPins.PINNED_ANCHOR_FILTER),
            anchor == null || anchor.getId() == null ? null : anchor.getId().toString())
        && matchesFlatFilter(
            filters.get("sourceType"),
            memory.getSourceType() == null ? null : memory.getSourceType().value())
        && matchesMemoryKindFilters(filters, memory)
        && matchesOwnersFilter(filters.get(ContextMemorySearchVisibility.FIELD_OWNERS), memory);
  }

  private static boolean matchesMemoryKindFilters(
      Map<String, List<String>> filters, ContextMemory memory) {
    final var kind = ChunkSetStore.MemoryKind.of(memory);
    return matchesFlatFilter(filters.get(ContextMemoryIndex.FIELD_MEMORY_SCOPE), kind.scope())
        && matchesFlatFilter(filters.get(ContextMemoryIndex.FIELD_MEMORY_TYPE), kind.type())
        && matchesFlatFilter(
            filters.get(ContextMemoryIndex.FIELD_PINNED), Boolean.toString(kind.pinned()));
  }

  private static boolean matchesOwnersFilter(List<String> requested, ContextMemory memory) {
    boolean matches = true;
    if (requested != null && !requested.isEmpty()) {
      final List<String> names =
          listOrEmpty(memory.getOwners()).stream()
              .map(EntityReference::getName)
              .filter(Objects::nonNull)
              .toList();
      matches =
          names.isEmpty()
              ? matchesFlatFilter(requested, null)
              : names.stream().anyMatch(name -> matchesFlatFilter(requested, name));
    }
    return matches;
  }

  private static MemoryVisibility visibilityOf(ContextMemory memory) {
    return memory.getShareConfig() == null ? null : memory.getShareConfig().getVisibility();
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
