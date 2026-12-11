package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;

/** Rechecks the current memory rows for one page of ranked vector candidates. */
@Slf4j
final class VectorMemoryAdmission {
  private VectorMemoryAdmission() {}

  static List<JsonNode> retain(
      JsonNode hits, VectorSearchParameters parameters, Set<String> readableAnchorIds) {
    final Set<UUID> permitted = permittedMemoryIds(hits, parameters, readableAnchorIds);
    return hits.valueStream()
        .filter(hit -> !isMemory(hit) || isPermittedMemory(hit, permitted))
        .toList();
  }

  private static boolean isPermittedMemory(JsonNode hit, Set<UUID> permitted) {
    final UUID parent = parentId(hit);
    return parent != null && permitted.contains(parent);
  }

  private static Set<UUID> permittedMemoryIds(
      JsonNode hits, VectorSearchParameters parameters, Set<String> readableAnchorIds) {
    final List<UUID> ids =
        hits.valueStream()
            .filter(VectorMemoryAdmission::isMemory)
            .map(VectorMemoryAdmission::parentId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    Set<UUID> permitted = Set.of();
    if (!ids.isEmpty()) {
      try {
        permitted =
            readMemories(ids).stream()
                .filter(
                    memory ->
                        VectorSearchMemoryAccess.permitsCurrentMemory(
                            memory, parameters, readableAnchorIds))
                .map(ContextMemory::getId)
                .collect(Collectors.toSet());
      } catch (RuntimeException failure) {
        LOG.warn(
            "Could not establish current access for {} vector memory candidates",
            ids.size(),
            failure);
      }
    }
    return permitted;
  }

  private static List<ContextMemory> readMemories(List<UUID> ids) {
    final ContextMemoryRepository repository =
        (ContextMemoryRepository) Entity.getEntityRepository(Entity.CONTEXT_MEMORY);
    final String fields = ContextMemoryVisibility.guardFields(Entity.CONTEXT_MEMORY, "");
    return repository.get(
        null, ids, repository.getOnlySupportedFields(fields), Include.NON_DELETED);
  }

  private static boolean isMemory(JsonNode hit) {
    return Entity.CONTEXT_MEMORY.equals(hit.at("/_source/entityType").asText());
  }

  private static UUID parentId(JsonNode hit) {
    UUID parent = null;
    try {
      parent =
          UUID.fromString(
              hit.path("_source")
                  .path(ContextMemoryIndex.FIELD_PARENT_ID)
                  .asText(hit.path("_id").asText()));
    } catch (IllegalArgumentException ignored) {
      // An unidentifiable memory has no current row to authorize.
    }
    return parent;
  }
}
