package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class ContainerSearchNamesTest {
  private static final UUID SHOWN = UUID.randomUUID();
  private static final UUID HIDDEN = UUID.randomUUID();

  private final ContainerSearchNames names =
      new ContainerSearchNames((context, references) -> Set.of(HIDDEN));

  @Test
  void aHiddenFolderIsNamedNeitherInThePageNorInTheValuesItIsSortedBy() {
    Response shown =
        names.redact(
            found(
                hit("parent", "page", HIDDEN, "Payroll"), hit("parent", "page", SHOWN, "Policies")),
            null);

    JsonNode hits = JsonUtils.readTree((String) shown.getEntity()).at("/hits/hits");
    assertFalse(((String) shown.getEntity()).contains("Payroll"));
    assertEquals(42, hits.at("/0/sort/1").asInt());
    assertTrue(hits.at("/0/sort/0").isNull());
    assertEquals("Policies", hits.at("/1/_source/parent/displayName").asText());
    assertEquals("Policies", hits.at("/1/sort/0").asText());
  }

  @Test
  void aFileDoesNotNameTheHiddenFolderItIsIn() {
    Response shown = names.redact(found(hit("folder", "folder", HIDDEN, "Payroll")), null);

    assertFalse(((String) shown.getEntity()).contains("Payroll"));
  }

  @Test
  void theParentOfAnythingElseIsLeftAlone() {
    Response domains = found(hit("parent", "domain", HIDDEN, "Payroll"));

    assertSame(domains, names.redact(domains, null));
  }

  private static Response found(Map<?, ?>... hits) {
    return Response.ok(JsonUtils.pojoToJson(Map.of("hits", Map.of("hits", List.of(hits))))).build();
  }

  private static Map<String, Object> hit(
      String field, String type, UUID containerId, String containerName) {
    return Map.of(
        "_source",
        Map.of(field, Map.of("id", containerId, "type", type, "displayName", containerName)),
        "sort",
        List.of(containerName, 42));
  }
}
