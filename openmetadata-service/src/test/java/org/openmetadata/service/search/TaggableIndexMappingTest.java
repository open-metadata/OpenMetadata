package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.IndexMappingLanguage;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.indexes.TaggableIndex;

/**
 * Every index built by a {@link TaggableIndex} receives {@code classificationTags} and
 * {@code glossaryTags} from {@code applyTagFields}. A mapping that does not declare them lets the
 * engine map them dynamically as text, and any aggregation on them over an alias that holds the
 * index (the {@code all} alias behind Explore and the domain assets tab) then fails that shard
 * with "Fielddata is disabled". So each such mapping must declare both, in every language, as the
 * lowercase-normalized keyword the other indexes under the same aliases use.
 */
class TaggableIndexMappingTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final SearchIndexFactory INDEX_FACTORY = new SearchIndexFactory();
  private static final String INDEX_MAPPINGS = "/elasticsearch/indexMapping.json";
  private static final List<String> TAG_LIST_FIELDS = List.of("classificationTags", "glossaryTags");
  private static final JsonNode TAG_LIST_FIELD_MAPPING =
      MAPPER.createObjectNode().put("type", "keyword").put("normalizer", "lowercase_normalizer");
  // Built outside the factory, by ColumnSearchIndex and PipelineExecutionIndex, neither taggable.
  private static final Set<String> NOT_BUILT_BY_FACTORY = Set.of("pipelineStatus", "tableColumn");
  private static final List<String> LANGUAGES =
      Arrays.stream(IndexMappingLanguage.values())
          .map(language -> language.toString().toLowerCase(Locale.ROOT))
          .toList();

  @Test
  void everyTaggableIndexMappingDeclaresTheTagListFields() throws IOException {
    List<String> missing = new ArrayList<>();
    Set<String> unprobed = new TreeSet<>();
    int taggable = 0;
    for (Iterator<Map.Entry<String, JsonNode>> it = readJson(INDEX_MAPPINGS).fields();
        it.hasNext(); ) {
      Map.Entry<String, JsonNode> entry = it.next();
      SearchIndex probe = probe(entry.getKey(), unprobed);
      if (probe instanceof TaggableIndex) {
        taggable++;
        missing.addAll(undeclaredFields(entry.getValue().path("indexMappingFile").asText()));
      }
    }
    assertEquals(NOT_BUILT_BY_FACTORY, unprobed, "the factory cannot build these index types");
    assertTrue(taggable > 30, "the sweep found only " + taggable + " taggable indexes");
    assertEquals(List.of(), missing, "declare each as " + TAG_LIST_FIELD_MAPPING);
  }

  private static SearchIndex probe(String entityType, Set<String> unprobed) {
    SearchIndex probe = null;
    try {
      probe = INDEX_FACTORY.buildIndex(entityType, null);
    } catch (IllegalArgumentException e) {
      unprobed.add(entityType);
    }
    return probe;
  }

  private static List<String> undeclaredFields(String mappingFileTemplate) throws IOException {
    List<String> missing = new ArrayList<>();
    for (String language : LANGUAGES) {
      String mappingFile = String.format(mappingFileTemplate, language);
      JsonNode properties = readJson(mappingFile).path("mappings").path("properties");
      for (String field : TAG_LIST_FIELDS) {
        if (!TAG_LIST_FIELD_MAPPING.equals(properties.path(field))) {
          missing.add(mappingFile + " " + field);
        }
      }
    }
    return missing;
  }

  private static JsonNode readJson(String resource) throws IOException {
    try (InputStream in = TaggableIndexMappingTest.class.getResourceAsStream(resource)) {
      assertNotNull(in, "missing resource " + resource);
      return MAPPER.readTree(in);
    }
  }
}
