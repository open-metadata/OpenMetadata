package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.security.AuthorizationException;

class ContainerSearchNamesTest {
  private static final UUID SHOWN = UUID.randomUUID();
  private static final UUID HIDDEN = UUID.randomUUID();
  private static final String SORTED_BY_PARENT = "parent.displayName.keyword";

  private final ContainerSearchNames names =
      new ContainerSearchNames((caller, references) -> Set.of(HIDDEN), caller -> true);

  @Test
  void aHiddenFolderIsNamedNeitherInThePageNorInTheValuesItIsSortedBy() {
    Response shown =
        names.redact(
            found(
                hit("parent", "page", HIDDEN, "Payroll"), hit("parent", "page", SHOWN, "Policies")),
            null,
            SORTED_BY_PARENT);

    JsonNode hits = JsonUtils.readTree((String) shown.getEntity()).at("/hits/hits");
    assertFalse(((String) shown.getEntity()).contains("Payroll"));
    assertEquals(42, hits.at("/0/sort/1").asInt());
    assertTrue(hits.at("/0/sort/0").isNull());
    assertEquals("Policies", hits.at("/1/_source/parent/displayName").asText());
    assertEquals("Policies", hits.at("/1/sort/0").asText());
  }

  @Test
  void aFileDoesNotNameTheHiddenFolderItIsIn() {
    Response shown =
        names.redact(found(hit("folder", "folder", HIDDEN, "Payroll")), null, "folder.displayName");

    assertFalse(((String) shown.getEntity()).contains("Payroll"));
  }

  @Test
  void theParentOfAnythingElseIsLeftAlone() {
    Response domains = found(hit("parent", "domain", HIDDEN, "Payroll"));

    assertSame(domains, names.redact(domains, null, SORTED_BY_PARENT));
  }

  static Stream<Map<String, Object>> containersThatCannotBeChecked() {
    return Stream.of(
        Map.of("displayName", "Payroll"),
        Map.of("displayName", "Payroll", "type", "page"),
        Map.of("displayName", "Payroll", "id", SHOWN));
  }

  @ParameterizedTest
  @MethodSource("containersThatCannotBeChecked")
  void aContainerThatCannotBeCheckedIsNotNamed(Map<String, Object> parent) {
    Response shown =
        names.redact(
            found(Map.of("_source", Map.of("parent", parent), "sort", List.of("payroll", 42))),
            null,
            SORTED_BY_PARENT);

    assertFalse(((String) shown.getEntity()).toLowerCase(Locale.ROOT).contains("payroll"));
  }

  @Test
  void sortingByTheContainerDoesNotNameItWhenTheDocumentLeavesItOut() {
    Response shown =
        names.redact(
            found(Map.of("_source", Map.of("name", "refunds"), "sort", List.of("Payroll", 42))),
            null,
            SORTED_BY_PARENT);

    JsonNode sort = JsonUtils.readTree((String) shown.getEntity()).at("/hits/hits/0/sort");
    assertTrue(sort.path(0).isNull());
    assertEquals(42, sort.path(1).asInt());
  }

  @Test
  void theDocumentsOfAGroupDoNotNameAHiddenContainer() {
    Map<?, ?> top =
        Map.of("hits", Map.of("hits", List.of(hit("parent", "page", HIDDEN, "Payroll"))));
    Response grouped =
        Response.ok(
                JsonUtils.pojoToJson(
                    Map.of(
                        "aggregations",
                        Map.of("name", Map.of("buckets", List.of(Map.of("top", top)))))))
            .build();

    Response shown = names.redact(grouped, null, SORTED_BY_PARENT);

    assertFalse(((String) shown.getEntity()).contains("Payroll"));
  }

  @Test
  void onlyTheNamesOfFoldersAndArticlesCannotBeGroupedBy() {
    assertThrows(
        AuthorizationException.class,
        () -> names.requireGroupable("folder.displayName", List.of("contextFile"), null));
    assertDoesNotThrow(() -> names.requireGroupable("folder.id", List.of("contextFile"), null));
    assertDoesNotThrow(
        () -> names.requireGroupable("parent.displayName", List.of("directory"), null));
  }

  @Test
  void aCallerFromWhomNothingIsHiddenGetsEverything() {
    ContainerSearchNames unfiltered =
        new ContainerSearchNames((caller, references) -> Set.of(HIDDEN), caller -> false);
    Response pages = found(Map.of("_source", Map.of("parent", Map.of("displayName", "Payroll"))));

    assertSame(pages, unfiltered.redact(pages, null, SORTED_BY_PARENT));
    assertDoesNotThrow(
        () -> unfiltered.requireGroupable("folder.displayName", List.of("contextFile"), null));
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
