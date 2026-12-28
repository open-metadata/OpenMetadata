/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.dataInsight.custom.DataAssetType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.DataInsightSnapshotFields.Attribute;
import org.openmetadata.service.search.security.DataInsightSnapshotFields.Availability;

/**
 * Rebuilds {@link DataInsightSnapshotFields} from the sources the copy is made from: the attribute
 * lists in {@code dataInsights/config.json}, the live index mappings the copy takes each
 * attribute's mapping from, and the entity schemas. A new type, field or mapping change that the
 * table does not reflect fails here.
 */
class DataInsightSnapshotFieldsTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Map<Attribute, String> ATTRIBUTE_FIELDS =
      Map.of(
          Attribute.OWNERS, "owners",
          Attribute.DOMAINS, "domains",
          Attribute.TAGS, "tags",
          Attribute.REVIEWERS, "reviewers",
          Attribute.CERTIFICATION, "certification",
          Attribute.SERVICE, "service",
          Attribute.SERVICE_TYPE, "serviceType");

  private static final List<String> SCHEMA_FOLDERS =
      List.of(
          "json/schema/entity/data/",
          "json/schema/entity/ai/",
          "json/schema/entity/domains/",
          "json/schema/entity/classification/",
          "json/schema/tests/");

  @Test
  void theTableMatchesWhatTheCopyIsBuiltFrom() throws IOException {
    JsonNode config = read("/dataInsights/config.json").path("mappingFields");
    JsonNode indexMapping = read("/elasticsearch/indexMapping.json");
    Map<String, Map<Attribute, Availability>> derived = new LinkedHashMap<>();
    for (String type : DataInsightSnapshotFields.snapshotTypes()) {
      derived.put(type, deriveRow(type, config, indexMapping));
    }
    assertEquals(derived, currentTable());
  }

  @Test
  void everySnapshotTypeHasARowAndNoOtherTypeDoes() throws IOException {
    JsonNode indexMapping = read("/elasticsearch/indexMapping.json");
    Set<String> liveAliased = new HashSet<>();
    indexMapping
        .properties()
        .forEach(
            entry -> {
              if (!entry.getValue().path("dataInsightAliases").isEmpty()) {
                liveAliased.add(entry.getKey());
              }
            });
    Set<String> dataAssetTypes =
        Arrays.stream(DataAssetType.values())
            .map(DataAssetType::value)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    Set<String> expected = new LinkedHashSet<>(dataAssetTypes);
    expected.removeAll(liveAliased);

    assertEquals(DataInsightSnapshotFields.LIVE_ALIAS_TYPES, liveAliased);
    assertEquals(List.copyOf(expected), List.copyOf(DataInsightSnapshotFields.snapshotTypes()));
  }

  /** The snapshot rendering treats audit-report and memory leaves as true: the copy holds neither. */
  @Test
  void theCopyHoldsNoAuditReportsOrMemories() {
    Set<String> types =
        Arrays.stream(DataAssetType.values()).map(DataAssetType::value).collect(Collectors.toSet());
    assertFalse(types.contains(Entity.AUDIT_REPORT));
    assertFalse(types.contains("contextMemory"));
  }

  private static Map<String, Map<Attribute, Availability>> currentTable() {
    Map<String, Map<Attribute, Availability>> table = new LinkedHashMap<>();
    for (String type : DataInsightSnapshotFields.snapshotTypes()) {
      Map<Attribute, Availability> row = new EnumMap<>(Attribute.class);
      for (Attribute attribute : Attribute.values()) {
        row.put(attribute, DataInsightSnapshotFields.availability(type, attribute));
      }
      table.put(type, row);
    }
    return table;
  }

  private static Map<Attribute, Availability> deriveRow(
      String type, JsonNode config, JsonNode indexMapping) throws IOException {
    Set<String> schemaProperties = fieldNames(schemaOf(type).path("properties"));
    Set<String> copied = new HashSet<>(textValues(config.path("common")));
    copied.addAll(textValues(config.path(type)));
    String mappingFile =
        String.format(indexMapping.path(type).path("indexMappingFile").asText(), "en");
    Set<String> liveFields = fieldNames(read(mappingFile).path("mappings").path("properties"));
    Map<Attribute, Availability> row = new EnumMap<>(Attribute.class);
    for (Attribute attribute : Attribute.values()) {
      String field = ATTRIBUTE_FIELDS.get(attribute);
      Availability availability = Availability.UNKNOWN;
      if (!schemaProperties.contains(field)) {
        availability = Availability.ABSENT;
      } else if (copied.contains(field) && liveFields.contains(field)) {
        availability = Availability.SAME;
      }
      row.put(attribute, overridden(type, attribute, availability));
    }
    return row;
  }

  /**
   * What the files cannot say: a test case is authorized as the entity it tests, and a tag rule on
   * a type with inline children reads their tags too.
   */
  private static Availability overridden(String type, Attribute attribute, Availability fromFiles) {
    Availability availability = fromFiles;
    if (Entity.TEST_CASE.equals(type)) {
      availability = Availability.UNKNOWN;
    } else if (attribute == Attribute.TAGS
        && fromFiles == Availability.SAME
        && DataInsightSnapshotFields.TYPES_WITH_INLINE_CHILD_TAGS.contains(type)) {
      availability = Availability.UNKNOWN;
    }
    return availability;
  }

  private static JsonNode schemaOf(String type) throws IOException {
    JsonNode schema = null;
    for (String folder : SCHEMA_FOLDERS) {
      if (schema == null) {
        schema = readOptional("/" + folder + type + ".json");
      }
    }
    assertNotNull(schema, "No entity schema found for " + type + " in " + SCHEMA_FOLDERS);
    return schema;
  }

  private static Set<String> fieldNames(JsonNode node) {
    Set<String> names = new HashSet<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  private static List<String> textValues(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asText()));
    return values;
  }

  private static JsonNode read(String resource) throws IOException {
    JsonNode node = readOptional(resource);
    assertNotNull(node, "Missing classpath resource " + resource);
    return node;
  }

  private static JsonNode readOptional(String resource) throws IOException {
    JsonNode node = null;
    try (InputStream in = DataInsightSnapshotFieldsTest.class.getResourceAsStream(resource)) {
      if (in != null) {
        node = MAPPER.readTree(in);
      }
    }
    return node;
  }
}
