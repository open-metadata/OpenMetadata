package org.openmetadata.service.search.vector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.service.Entity;

class VectorMemoryAdmissionTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final VectorSearchParameters PARAMETERS =
      new VectorSearchParameters("sample", Map.of(), 3, 0, 3, 0.0, null, null, null);

  @Test
  void unavailableMemoryStoreFailsAdmission() {
    var outage = new IllegalStateException("memory store unavailable");
    var admission =
        new VectorMemoryAdmission(
            ids -> {
              throw outage;
            });
    JsonNode memory = hit(Entity.CONTEXT_MEMORY, UUID.randomUUID(), 0);
    JsonNode table = hit(Entity.TABLE, UUID.randomUUID(), 0);

    var failure =
        assertThrows(
            IOException.class,
            () -> admission.retain(List.of(memory, table), PARAMETERS, Set.of()));
    assertSame(outage, failure.getCause());
  }

  @Test
  void missingRowsAreOmittedAndEachParentIsLoadedOnce() throws Exception {
    var present =
        new ContextMemory()
            .withId(UUID.randomUUID())
            .withEntityStatus(ContextMemoryStatus.APPROVED)
            .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PUBLIC));
    UUID missing = UUID.randomUUID();
    List<List<UUID>> batches = new ArrayList<>();
    var admission =
        new VectorMemoryAdmission(
            ids -> {
              batches.add(ids);
              return List.of(present);
            });
    JsonNode first = hit(Entity.CONTEXT_MEMORY, present.getId(), 0);
    JsonNode second = hit(Entity.CONTEXT_MEMORY, present.getId(), 1);
    JsonNode absent = hit(Entity.CONTEXT_MEMORY, missing, 0);

    assertEquals(
        List.of(first, second),
        admission.retain(List.of(first, absent, second), PARAMETERS, Set.of()));
    assertEquals(List.of(List.of(present.getId(), missing)), batches);
  }

  private static JsonNode hit(String entityType, UUID parent, int chunk) {
    var hit = MAPPER.createObjectNode();
    hit.putObject("_source")
        .put("entityType", entityType)
        .put("parentId", parent.toString())
        .put("chunkIndex", chunk);
    return hit;
  }
}
