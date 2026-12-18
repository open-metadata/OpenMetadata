/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;

/**
 * Guards the static registry in {@link IndexFieldPresence} against drift from the shipped mappings
 * under {@code openmetadata-spec/src/main/resources/elasticsearch/en/}, in both directions: every
 * registered entity type really maps no top-level {@code owners} / {@code domains}, and every shipped
 * mapping that lacks one of those fields is either registered or carries a documented exception.
 */
class IndexFieldPresenceMappingGuardTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void mcpExecutionMapsNeitherTopLevelOwnersNorDomains() throws Exception {
    assertFalse(mapsTopLevel("mcp_execution_index_mapping.json", "owners"), "mcp_execution owners");
    assertFalse(
        mapsTopLevel("mcp_execution_index_mapping.json", "domains"), "mcp_execution domains");
  }

  @Test
  void testCaseResultAndResolutionStatusMapNoOwnersButMapDomains() throws Exception {
    assertFalse(mapsTopLevel("test_case_result_index_mapping.json", "owners"));
    assertFalse(mapsTopLevel("test_case_resolution_status_index_mapping.json", "owners"));
    assertTrue(
        mapsTopLevel("test_case_resolution_status_index_mapping.json", "domains"),
        "test_case_resolution_status maps a top-level domains");
    // test_case_result writes domains dynamically at index time; the static mapping has none, so
    // the registry treats neither as a no-domains index (matches the live read where the dynamic
    // field appears when a test case carries domains).
  }

  @Test
  void tableMapsBothTopLevelOwnersAndDomains() throws Exception {
    assertTrue(mapsTopLevel("table_index_mapping.json", "owners"));
    assertTrue(mapsTopLevel("table_index_mapping.json", "domains"));
  }

  @Test
  void registeredTypesReallyMapNoTopLevelField() throws Exception {
    // Iterates the production registry itself (no re-typed copy here) so a stale entry fails CI.
    for (String type : IndexFieldPresence.noTopLevelOwnersTypes()) {
      assertFalse(
          mapsTopLevel(mappingFile(type), "owners"),
          type + " is registered as no-top-level-owners but its mapping has owners");
      assertFalse(
          IndexFieldPresence.forEntityTypes(Set.of(type)).ownersMapped(),
          type + " should resolve owners unmapped");
    }
    for (String type : IndexFieldPresence.noTopLevelDomainsTypes()) {
      assertFalse(
          mapsTopLevel(mappingFile(type), "domains"),
          type + " is registered as no-top-level-domains but its mapping has domains");
      assertFalse(
          IndexFieldPresence.forEntityTypes(Set.of(type)).domainsMapped(),
          type + " should resolve domains unmapped");
    }
    // A control: a regular entity keeps both mapped.
    assertTrue(IndexFieldPresence.forEntityTypes(Set.of(Entity.TABLE)).ownersMapped());
    assertTrue(IndexFieldPresence.forEntityTypes(Set.of(Entity.TABLE)).domainsMapped());
  }

  @Test
  void everyMappingWithoutTopLevelOwnersOrDomainsIsRegisteredOrDocumented() throws Exception {
    // Reverse drift: a shipped mapping that lacks a top-level owners/domains field must be covered
    // by the registry, or be one of the documented exceptions, so a new time-series index that
    // forgets to register fails CI instead of falling back to fail-open.
    Set<String> registeredNoOwners = IndexFieldPresence.noTopLevelOwnersTypes();
    Set<String> registeredNoDomains = IndexFieldPresence.noTopLevelDomainsTypes();
    // The user index maps no top-level owners but is guarded by the entityType=user owner branch;
    // the domain index is the entity itself (no domains relationship field, matched via the
    // entityType=DOMAIN branch); test_case_result writes domains dynamically at index time.
    Set<String> ownerExceptions = Set.of(Entity.USER);
    Set<String> domainExceptions = Set.of(Entity.DOMAIN, Entity.TEST_CASE_RESULT);
    List<String> mappings = mappingFileNames();
    assertTrue(
        mappings.size() > 50,
        "expected to scan the shipped mappings under /elasticsearch/en/, found " + mappings.size());
    for (String file : mappings) {
      assertFieldCoverage(file, "owners", registeredNoOwners, ownerExceptions);
      assertFieldCoverage(file, "domains", registeredNoDomains, domainExceptions);
    }
  }

  private static void assertFieldCoverage(
      String file, String field, Set<String> registered, Set<String> exceptions) throws Exception {
    if (!mapsTopLevel(file, field)) {
      String type = entityTypeOf(file);
      assertTrue(
          registered.contains(type) || exceptions.contains(type),
          type
              + " ("
              + file
              + ") maps no top-level "
              + field
              + " but is neither registered in IndexFieldPresence nor a documented exception");
    }
  }

  private static boolean mapsTopLevel(String mappingFile, String field) throws Exception {
    try (InputStream in =
        IndexFieldPresenceMappingGuardTest.class.getResourceAsStream(
            "/elasticsearch/en/" + mappingFile)) {
      assertTrue(in != null, "missing mapping resource: " + mappingFile);
      JsonNode root = MAPPER.readTree(in);
      JsonNode properties = root.path("mappings").path("properties");
      boolean found = false;
      for (Map.Entry<String, JsonNode> entry : properties.properties()) {
        if (entry.getKey().equals(field)) {
          found = true;
          break;
        }
      }
      return found;
    }
  }

  /** {@code mcpExecution} -> {@code mcp_execution_index_mapping.json}. */
  private static String mappingFile(String entityType) {
    return camelToSnake(entityType) + "_index_mapping.json";
  }

  /** {@code mcp_execution_index_mapping.json} -> {@code mcpExecution}. */
  private static String entityTypeOf(String mappingFile) {
    String snake = mappingFile.replace("_index_mapping.json", "");
    StringBuilder out = new StringBuilder();
    boolean capitalize = false;
    for (int i = 0; i < snake.length(); i++) {
      char c = snake.charAt(i);
      if (c == '_') {
        capitalize = true;
      } else {
        out.append(capitalize ? Character.toUpperCase(c) : c);
        capitalize = false;
      }
    }
    return out.toString();
  }

  private static String camelToSnake(String entityType) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < entityType.length(); i++) {
      char c = entityType.charAt(i);
      if (Character.isUpperCase(c)) {
        if (i > 0) {
          out.append('_');
        }
        out.append(Character.toLowerCase(c));
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }

  /**
   * Lists every {@code *_index_mapping.json} on the test classpath under {@code /elasticsearch/en/},
   * whether the spec module is unpacked on disk (reactor build) or packaged as a JAR.
   */
  private static List<String> mappingFileNames() throws Exception {
    URL marker =
        IndexFieldPresenceMappingGuardTest.class.getResource(
            "/elasticsearch/en/table_index_mapping.json");
    assertTrue(marker != null, "table index mapping is not on the test classpath");
    List<String> names = new ArrayList<>();
    String external = marker.toExternalForm();
    if (external.startsWith("file:")) {
      collectDiskMappings(marker, names);
    } else if (external.startsWith("jar:")) {
      collectJarMappings(external, names);
    } else {
      fail("unsupported mapping resource URL: " + external);
    }
    return names.stream().sorted().toList();
  }

  private static void collectDiskMappings(URL marker, List<String> names) throws Exception {
    Path dir = Paths.get(marker.toURI()).getParent();
    try (var stream = Files.list(dir)) {
      stream.forEach(
          p -> {
            String name = p.getFileName().toString();
            if (name.endsWith("_index_mapping.json")) {
              names.add(name);
            }
          });
    }
  }

  private static void collectJarMappings(String external, List<String> names) throws Exception {
    // jar:file:/.../openmetadata-spec-*.jar!/elasticsearch/en/table_index_mapping.json
    String jarPath = external.substring("jar:file:".length(), external.indexOf('!'));
    try (JarFile jar = new JarFile(URLDecoder.decode(jarPath, StandardCharsets.UTF_8))) {
      Enumeration<JarEntry> entries = jar.entries();
      while (entries.hasMoreElements()) {
        String name = entries.nextElement().getName();
        if (name.startsWith("elasticsearch/en/") && name.endsWith("_index_mapping.json")) {
          int slash = name.lastIndexOf('/');
          names.add(slash >= 0 ? name.substring(slash + 1) : name);
        }
      }
    }
  }
}
