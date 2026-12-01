package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.IndexMappingLanguage;
import org.openmetadata.service.search.FreeFormObjectIndexMappingTest.EntitySchemas;

/**
 * MCP finds stale assets with a range on lifeCycle.updated.timestamp. An index that maps it as
 * anything but a date, or leaves it to dynamic mapping, fails that shard, and the search still
 * answers 200 with the other shards. So every language of the index of an entity whose schema has
 * lifeCycle maps all three timestamps as dates.
 * ADR:2026-12-01-mcp-returns-and-filters-source-lifecycle-times
 */
class LifeCycleIndexMappingTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final List<String> LANGUAGES =
      Arrays.stream(IndexMappingLanguage.values())
          .map(language -> language.toString().toLowerCase(Locale.ROOT))
          .toList();
  private static final List<String> STAGES = List.of("created", "updated", "accessed");

  private static JsonNode read(String resource) throws IOException {
    try (InputStream in = LifeCycleIndexMappingTest.class.getResourceAsStream(resource)) {
      return in == null ? null : MAPPER.readTree(in);
    }
  }

  private static boolean hasLifeCycle(Path schema) throws IOException {
    try (InputStream in = Files.newInputStream(schema)) {
      return !MAPPER.readTree(in).at("/properties/lifeCycle").isMissingNode();
    }
  }

  @Test
  void everyLanguageMapsLifeCycleTimestampsAsDates() throws Exception {
    final List<String> checked = new ArrayList<>();
    try (EntitySchemas schemas = EntitySchemas.open()) {
      for (Iterator<Map.Entry<String, JsonNode>> it =
              read("/elasticsearch/indexMapping.json").fields();
          it.hasNext(); ) {
        final Map.Entry<String, JsonNode> entry = it.next();
        final Path schema = schemas.forEntity(entry.getKey());
        if (schema != null && hasLifeCycle(schema)) {
          checked.addAll(assertLanguagesMapDates(entry.getValue()));
        }
      }
    }
    assertTrue(checked.contains("/elasticsearch/jp/topic_index_mapping.json"));
    assertTrue(checked.contains("/elasticsearch/en/file_index_mapping.json"));
  }

  private static List<String> assertLanguagesMapDates(JsonNode entry) throws IOException {
    final List<String> checked = new ArrayList<>();
    for (String language : LANGUAGES) {
      final String path = String.format(entry.path("indexMappingFile").asText(), language);
      final JsonNode mapping = read(path);
      if (mapping != null) {
        final JsonNode lifeCycle = mapping.at("/mappings/properties/lifeCycle");
        STAGES.forEach(
            stage ->
                assertEquals(
                    "date",
                    lifeCycle.at("/properties/" + stage + "/properties/timestamp/type").asText(),
                    path + " lifeCycle." + stage + ".timestamp"));
        checked.add(path);
      }
    }
    return checked;
  }
}
