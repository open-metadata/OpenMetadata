package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AccessFieldCopiesTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /**
   * The tag cascades also run on the access-field copies outside the global alias, and write the
   * classification and glossary lists there. Left unmapped, the first write maps them as text, and
   * every search that aggregates on them then fails.
   */
  @Test
  void everyCopyMapsTheTagListsTheCascadesWrite() throws IOException {
    JsonNode indexes = read("/elasticsearch/indexMapping.json");
    List<String> copies =
        Arrays.stream(SearchRepository.ACCESS_FIELD_COPIES.split(","))
            .filter(target -> !GLOBAL_SEARCH_ALIAS.equals(target))
            .toList();
    assertFalse(copies.isEmpty());
    for (String copy : copies) {
      String mappingFile = indexes.path(copy).path("indexMappingFile").asText();
      for (String language : List.of("en", "jp", "ko", "ru", "zh")) {
        JsonNode fields = read(mappingFile.formatted(language)).path("mappings").path("properties");
        for (String list : List.of("classificationTags", "glossaryTags")) {
          assertEquals(
              "keyword",
              fields.path(list).path("type").asText(),
              copy + " " + language + " " + list);
        }
      }
    }
  }

  private static JsonNode read(String resource) throws IOException {
    try (InputStream source = AccessFieldCopiesTest.class.getResourceAsStream(resource)) {
      return MAPPER.readTree(source);
    }
  }
}
