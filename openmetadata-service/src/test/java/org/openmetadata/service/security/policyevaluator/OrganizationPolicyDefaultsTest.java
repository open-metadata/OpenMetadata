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

package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.Resource;
import io.github.classgraph.ScanResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Keeps the seeded claim rule in step with the entity types: it names the data assets discovered
 * from a source system, a new type that lives in a service fails here until it is listed or named
 * an exception, and no listed type holds access or credentials.
 * ADR:2026-12-02-only-data-assets-can-be-claimed-by-default
 */
class OrganizationPolicyDefaultsTest {
  private static final String SEED = "json/data/policy/OrganizationPolicy.json";
  private static final String SCHEMA_ROOT = "json/schema/";
  private static final String ENTITY_ROOT = SCHEMA_ROOT + "entity/";
  private static final String ENTITY_INTERFACE = "org.openmetadata.schema.EntityInterface";
  private static final String CLAIM_RULE = "OrganizationPolicy-NoOwner-Rule";

  private static final List<String> DATA_ASSETS =
      List.of(
          "apiCollection",
          "apiEndpoint",
          "chart",
          "container",
          "dashboard",
          "dashboardDataModel",
          "database",
          "databaseSchema",
          "directory",
          "file",
          "llmModel",
          "mcpServer",
          "metric",
          "mlmodel",
          "pipeline",
          "query",
          "report",
          "searchIndex",
          "spreadsheet",
          "storedProcedure",
          "table",
          "topic",
          "worksheet");

  /** Types that live in a service but are not data discovered from the source system. */
  private static final Map<String, String> NOT_CLAIMABLE =
      Map.of("ingestionPipeline", "OpenMetadata's own job that reads from the service");

  /** Fields that hold access or credentials: an item carrying one is not claimable. */
  private static final List<String> ACCESS_FIELDS =
      List.of(
          "rules",
          "policies",
          "roles",
          "defaultRoles",
          "connection",
          "authenticationMechanism",
          "destinations",
          "appConfiguration",
          "privateConfiguration",
          "sourceConfig",
          "connectionConfig");

  /** A listed type described by its own connection settings, which every read masks. */
  private static final Map<String, String> ACCESS_FIELD_ALLOWED =
      Map.of("mcpServer", "connectionConfig");

  /** Schema subtrees this line still has and 2.1 removed (OM #33143); only these are skipped. */
  private static final Map<String, String> SUBTREES_REMOVED_IN_2_1 =
      Map.of(
          "database",
          "/properties/databaseProfilerConfig/properties/sampleDataStorageConfig",
          "databaseSchema",
          "/properties/databaseSchemaProfilerConfig/properties/sampleDataStorageConfig");

  private static Map<String, JsonNode> schemas;
  private static Map<String, JsonNode> entities;
  private static Map<String, String> entityPaths;
  private static Rule claimRule;

  @BeforeAll
  static void load() {
    schemas = new TreeMap<>();
    try (ScanResult scan = new ClassGraph().acceptPaths(SCHEMA_ROOT).scan()) {
      for (Resource resource : scan.getResourcesWithExtension("json")) {
        schemas.put(resource.getPath(), read(resource));
      }
    }
    entities = new TreeMap<>();
    entityPaths = new TreeMap<>();
    schemas.forEach(
        (path, schema) -> {
          if (path.startsWith(ENTITY_ROOT)
              && schema.path("javaInterfaces").toString().contains(ENTITY_INTERFACE)) {
            assertNull(entities.put(typeOf(path), schema), "Two schemas for " + path);
            entityPaths.put(typeOf(path), path);
          }
        });
    assertTrue(entities.size() > 50, "Expected the entity schemas on the classpath");
    claimRule = seededClaimRule();
  }

  @Test
  void theClaimRuleNamesTheDataAssets() {
    assertEquals(DATA_ASSETS, claimRule.getResources());
    assertEquals(Rule.Effect.ALLOW, claimRule.getEffect());
    assertEquals(List.of(MetadataOperation.EDIT_OWNERS), claimRule.getOperations());
    assertEquals("noOwner()", claimRule.getCondition());
  }

  @Test
  void everyDataAssetIsAnEntityWithOwners() {
    Set<String> invalid = new TreeSet<>();
    for (String type : DATA_ASSETS) {
      JsonNode schema = entities.get(type);
      if (schema == null || !hasProperty(schema, "owners")) {
        invalid.add(type);
      }
    }
    assertEquals(Set.of(), invalid, "Listed types must be entity types with owners");
  }

  @Test
  void everyOwnedTypeInAServiceIsListedOrNamedNotClaimable() {
    Set<String> undecided = new TreeSet<>();
    entities.forEach(
        (type, schema) -> {
          if (hasProperty(schema, "owners")
              && hasProperty(schema, "service")
              && !DATA_ASSETS.contains(type)
              && !NOT_CLAIMABLE.containsKey(type)) {
            undecided.add(type);
          }
        });
    assertEquals(
        Set.of(),
        undecided,
        "Add each type to "
            + CLAIM_RULE
            + " in OrganizationPolicy.json and a migration, or to NOT_CLAIMABLE with a reason");
  }

  @Test
  void noDataAssetHoldsAccessOrCredentials() {
    ACCESS_FIELD_ALLOWED.forEach(
        (type, field) ->
            assertTrue(
                hasProperty(entities.get(type), field),
                type + " no longer has " + field + ": drop its exception"));
    Map<String, String> found = new TreeMap<>();
    for (String type : DATA_ASSETS) {
      JsonNode schema = entities.getOrDefault(type, MissingNode.getInstance());
      ACCESS_FIELDS.stream()
          .filter(field -> hasProperty(schema, field))
          .filter(field -> !field.equals(ACCESS_FIELD_ALLOWED.get(type)))
          .forEach(field -> found.put(type, field));
      if (holdsPassword(withoutRemovedSubtree(type, schema), entityPaths.get(type))) {
        found.put(type, "a password field");
      }
    }
    assertEquals(Map.of(), found, "A claimable type must not hold access or credentials");
  }

  /** The schema without the subtree 2.1 removed for the type, if any. */
  private static JsonNode withoutRemovedSubtree(final String type, final JsonNode schema) {
    String pointer = SUBTREES_REMOVED_IN_2_1.get(type);
    if (pointer == null) {
      return schema;
    }
    JsonNode copy = schema.deepCopy();
    JsonPointer allowed = JsonPointer.compile(pointer);
    String field = allowed.last().getMatchingProperty();
    JsonNode parent = copy.at(allowed.head());
    assertTrue(parent.has(field), type + " no longer has " + pointer + ": drop its exception");
    ((ObjectNode) parent).remove(field);
    return copy;
  }

  /** Whether the schema, or any definition it refers to, has a field in the password format. */
  private static boolean holdsPassword(final JsonNode schema, final String path) {
    Deque<Map.Entry<String, JsonNode>> pending = new ArrayDeque<>();
    Set<String> visited = new HashSet<>();
    pending.push(Map.entry(path, schema));
    while (!pending.isEmpty()) {
      Map.Entry<String, JsonNode> next = pending.pop();
      JsonNode node = next.getValue();
      if ("password".equals(node.path("format").asText())) {
        return true;
      }
      String ref = node.path("$ref").asText("");
      if (!ref.isEmpty() && visited.add(fileOf(next.getKey(), ref) + fragmentOf(ref))) {
        pushReferenced(pending, fileOf(next.getKey(), ref), fragmentOf(ref));
      }
      node.forEach(child -> pending.push(Map.entry(next.getKey(), child)));
    }
    return false;
  }

  /** Queues the node a {@code $ref} points to: the fragment of the file, not the whole file. */
  private static void pushReferenced(
      final Deque<Map.Entry<String, JsonNode>> pending, final String file, final String fragment) {
    JsonNode node = schemas.get(file);
    if (node == null) {
      return;
    }
    for (String segment : fragment.split("/")) {
      node = segment.isEmpty() ? node : node.path(segment);
    }
    if (!node.isMissingNode()) {
      pending.push(Map.entry(file, node));
    }
  }

  private static String fragmentOf(final String ref) {
    return ref.contains("#") ? ref.substring(ref.indexOf('#') + 1) : "";
  }

  /** The classpath path of the file a {@code $ref} points to: the referring file for a local ref. */
  private static String fileOf(final String base, final String ref) {
    String file = ref.contains("#") ? ref.substring(0, ref.indexOf('#')) : ref;
    if (file.isEmpty()) {
      return base;
    }
    Deque<String> segments = new ArrayDeque<>(List.of(base.split("/")));
    segments.pollLast();
    for (String segment : file.split("/")) {
      if ("..".equals(segment)) {
        segments.pollLast();
      } else if (!".".equals(segment) && !segment.isEmpty()) {
        segments.addLast(segment);
      }
    }
    return String.join("/", segments);
  }

  private static boolean hasProperty(final JsonNode schema, final String property) {
    return schema.path("properties").has(property);
  }

  private static String typeOf(final String path) {
    return path.substring(path.lastIndexOf('/') + 1, path.length() - ".json".length());
  }

  private static JsonNode read(final Resource resource) {
    try {
      return JsonUtils.readTree(resource.getContentAsString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Rule seededClaimRule() {
    try (InputStream stream =
        OrganizationPolicyDefaultsTest.class.getClassLoader().getResourceAsStream(SEED)) {
      assertNotNull(stream, SEED + " is not on the classpath");
      Policy policy =
          JsonUtils.readValue(
              new String(stream.readAllBytes(), StandardCharsets.UTF_8), Policy.class);
      return policy.getRules().stream()
          .filter(rule -> CLAIM_RULE.equals(rule.getName()))
          .findFirst()
          .orElseThrow(() -> new AssertionError(CLAIM_RULE + " is missing from " + SEED));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
