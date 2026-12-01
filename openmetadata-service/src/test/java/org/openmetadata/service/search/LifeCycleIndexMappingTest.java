package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.IndexMappingLanguage;

/**
 * MCP finds stale assets with a range on lifeCycle.updated.timestamp. An index that maps it as
 * anything but a date fails that shard, and the search still answers 200 with the other shards,
 * so every language of an index that declares lifeCycle maps all three timestamps as dates.
 * ADR:2026-12-01-mcp-returns-and-filters-source-lifecycle-times
 */
class LifeCycleIndexMappingTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final List<String> LANGUAGES =
      Arrays.stream(IndexMappingLanguage.values())
          .map(language -> language.toString().toLowerCase(Locale.ROOT))
          .toList();
  private static final List<String> STAGES = List.of("created", "updated", "accessed");

  private static JsonNode read(String path) throws IOException {
    try (InputStream in = LifeCycleIndexMappingTest.class.getResourceAsStream(path)) {
      return in == null ? null : MAPPER.readTree(in);
    }
  }

  @Test
  void everyLanguageMapsLifeCycleTimestampsAsDates() throws IOException {
    final List<String> checked = new ArrayList<>();
    for (JsonNode entry : read("/elasticsearch/indexMapping.json")) {
      final List<String> declaring = new ArrayList<>();
      final List<String> missing = new ArrayList<>();
      for (String language : LANGUAGES) {
        final String path = String.format(entry.path("indexMappingFile").asText(), language);
        final JsonNode mapping = read(path);
        if (mapping != null) {
          final JsonNode lifeCycle = mapping.at("/mappings/properties/lifeCycle");
          (lifeCycle.isMissingNode() ? missing : declaring).add(path);
          STAGES.forEach(stage -> assertDateIfDeclared(path, lifeCycle, stage));
        }
      }
      assertFalse(!declaring.isEmpty() && !missing.isEmpty(), "no lifeCycle in " + missing);
      checked.addAll(declaring);
    }
    assertTrue(checked.contains("/elasticsearch/jp/topic_index_mapping.json"));
  }

  private static void assertDateIfDeclared(String path, JsonNode lifeCycle, String stage) {
    if (!lifeCycle.isMissingNode()) {
      assertEquals(
          "date",
          lifeCycle.at("/properties/" + stage + "/properties/timestamp/type").asText(),
          path + " lifeCycle." + stage + ".timestamp");
    }
  }
}
