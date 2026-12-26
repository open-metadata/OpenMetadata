package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ScanResult;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.search.IndexMappingLoader;

class IndexMappingNestedFieldConsistencyTest {

  private static final List<String> LANGUAGES = List.of("en", "jp", "ko", "ru", "zh");
  private static final String TESTS_SCHEMA_DIR = "json/schema/tests/";
  private static final String RESOLUTION_STATUS_ENTITY = "testCaseResolutionStatus";
  private static final String RESOLUTION_DETAILS_FIELD = "testCaseResolutionStatusDetails";
  private static final String SEARCH_ALL_ALIAS = "all";
  private static final String COLUMN_ENTITY = "tableColumn";
  private static final String OWNERS_FIELD = "owners";
  private static final String OWNER_DISPLAY_NAME_FIELD = "ownerDisplayName";
  private static final String KEYWORD_TYPE = "keyword";
  private static final String FOLLOWERS_FIELD = "followers";
  private static final String SERVICE_KEY_MARKER = "Service[";
  private static Map<String, JsonNode> allMappings;

  @BeforeAll
  static void loadAllMappings() throws IOException {
    IndexMappingLoader.init();
    IndexMappingLoader loader = IndexMappingLoader.getInstance();
    allMappings = new HashMap<>();
    for (Map.Entry<String, IndexMapping> entry : loader.getIndexMapping().entrySet()) {
      String entity = entry.getKey();
      IndexMapping indexMapping = entry.getValue();
      for (String language : LANGUAGES) {
        String filePath = indexMapping.getIndexMappingFile(language);
        try (InputStream in =
            IndexMappingNestedFieldConsistencyTest.class
                .getClassLoader()
                .getResourceAsStream(filePath)) {
          if (in == null) {
            continue;
          }
          String key = entity + "[" + language + "]";
          allMappings.put(
              key, JsonUtils.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        }
      }
    }
    assertTrue(allMappings.size() > 1, "Should load more than one index mapping");
  }

  @Test
  void extensionFieldMustBeDisabledObjectInAllIndices() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : allMappings.entrySet()) {
      String entity = entry.getKey();
      JsonNode properties = getTopLevelProperties(entry.getValue());
      assertNotNull(
          properties,
          "Index mapping for '" + entity + "' has no properties — mapping file may be malformed.");
      findExtensionTypeViolations(properties, "", violations, entity);
    }
    assertTrue(
        violations.isEmpty(),
        "The 'extension' field must be \"type\": \"object\" with \"enabled\": false in all index "
            + "mappings. It stores arbitrary custom-property (entityExtension) values without "
            + "indexing them, which avoids field explosion and the Lucene 32766-byte immense-term "
            + "failure that flattened/flat_object leaves hit on OpenSearch. Custom-property search "
            + "goes through customPropertiesTyped. Violations: "
            + violations);
  }

  /**
   * Mappings of entities, or of their columns, with custom properties that declare no {@code
   * extension} field, tracked in https://github.com/open-metadata/OpenMetadata/issues/41251. Remove
   * an entry once it is fixed.
   */
  private static final Set<String> KNOWN_MISSING_EXTENSION =
      Set.of(
          "container[jp] dataModel.columns",
          "container[ko] dataModel.columns",
          "container[ru] dataModel.columns",
          "container[zh] dataModel.columns",
          "dashboardDataModel[jp]",
          "dashboardDataModel[jp] columns",
          "dashboardDataModel[ko]",
          "dashboardDataModel[ko] columns",
          "dashboardDataModel[ru] columns",
          "dashboardDataModel[zh]",
          "dashboardDataModel[zh] columns",
          "directory[jp]",
          "directory[ko]",
          "directory[ru]",
          "directory[zh]",
          "file[en] columns",
          "file[jp] columns",
          "file[ko] columns",
          "file[ru] columns",
          "file[zh] columns",
          "pipeline[jp]",
          "pipeline[ko]",
          "pipeline[zh]",
          "spreadsheet[jp]",
          "spreadsheet[ko]",
          "spreadsheet[ru]",
          "spreadsheet[zh]",
          "worksheet[jp]",
          "worksheet[jp] columns",
          "worksheet[ko]",
          "worksheet[ko] columns",
          "worksheet[ru]",
          "worksheet[ru] columns",
          "worksheet[zh]",
          "worksheet[zh] columns");

  /** Collections whose elements carry custom properties of their own, as columns do. */
  private static final List<String> EXTENSIBLE_COLLECTIONS =
      List.of(
          "columns",
          "dataModel.columns",
          "messageSchema.schemaFields",
          "requestSchema.schemaFields",
          "responseSchema.schemaFields");

  @Test
  void everyEntityWithCustomPropertiesDeclaresExtension() {
    // Under the dynamic root, an undeclared extension turns each custom property key into a new
    // mapped field, and past index.mapping.total_fields.limit the entity can no longer be indexed
    // (#28865). The rule above checks the shape of every extension that is declared.
    final Set<String> missing = mappingsWithoutExtension();
    missing.addAll(collectionsWithoutExtension());
    assertEquals(
        KNOWN_MISSING_EXTENSION,
        missing,
        "Every mapping of an entity or column with custom properties declares extension; remove a "
            + "KNOWN_MISSING_EXTENSION entry once it does");
  }

  /** Collections a real entity can grow to thousands of elements. */
  private static final List<String> GROWABLE_COLLECTIONS =
      List.of(
          "tags",
          "followers",
          "columns",
          "dataModel.columns",
          "messageSchema.schemaFields",
          "tasks",
          "mlFeatures",
          "fields",
          "charts",
          "synonyms",
          "requestSchema.schemaFields",
          "responseSchema.schemaFields");

  @Test
  void growableCollectionsAreNotNested() {
    // A nested field costs one hidden document per element, and the engine refuses a document with
    // more than index.mapping.nested_objects.limit (10,000) of them, so a nested collection caps
    // how many elements an entity can have. This checks the collection itself, not nested fields
    // inside its elements (such as columns.customPropertiesTyped). testCase tags were nested
    // before this rule.
    assertEquals(
        Set.of(
            "testCase[en] tags",
            "testCase[jp] tags",
            "testCase[ko] tags",
            "testCase[ru] tags",
            "testCase[zh] tags"),
        nestedGrowableCollections(),
        "A growable collection must not be mapped as nested");
  }

  /** Collections whose elements hold more of themselves in {@code children}. */
  private static final List<String> STRUCT_COLLECTIONS =
      List.of(
          "columns",
          "dataModel.columns",
          "messageSchema.schemaFields",
          "fields",
          "requestSchema.schemaFields",
          "responseSchema.schemaFields");

  @Test
  void nestedStructChildrenAreNotMapped() {
    // Struct columns and schema fields nest without bound, and each level of a mapped children
    // object adds a level of mapping depth, which the engine caps at index.mapping.depth.limit
    // (20). An undeclared children is mapped dynamically, so it counts too. Root-level children
    // lists hold entity references, whose depth is fixed.
    final Set<String> mapped = mappedNestedChildren();
    mapped.addAll(undeclaredStructChildren());
    assertEquals(
        Set.of(),
        mapped,
        "A children property below the root must be declared as flattened or enabled: false");
  }

  private static Set<String> mappingsWithoutExtension() {
    final Set<String> withCustomProperties = entityTypesWithCustomProperties();
    final Set<String> missing = new TreeSet<>();
    allMappings.forEach(
        (key, mapping) -> {
          final String entity = key.substring(0, key.indexOf('['));
          if (withCustomProperties.contains(entity.toLowerCase(Locale.ROOT))
              && !getTopLevelProperties(mapping).has("extension")) {
            missing.add(key);
          }
        });
    return missing;
  }

  private static Set<String> collectionsWithoutExtension() {
    final Set<String> missing = new TreeSet<>();
    allMappings.forEach(
        (key, mapping) ->
            EXTENSIBLE_COLLECTIONS.stream()
                .filter(path -> fieldAt(mapping, path).has("properties"))
                .filter(path -> fieldAt(mapping, path + ".extension").isMissingNode())
                .forEach(path -> missing.add(key + " " + path)));
    return missing;
  }

  private static Set<String> nestedGrowableCollections() {
    final Set<String> nested = new TreeSet<>();
    allMappings.forEach(
        (key, mapping) ->
            GROWABLE_COLLECTIONS.stream()
                .filter(path -> "nested".equals(fieldAt(mapping, path).path("type").asText()))
                .forEach(path -> nested.add(key + " " + path)));
    return nested;
  }

  private static Set<String> mappedNestedChildren() {
    final Set<String> mapped = new TreeSet<>();
    allMappings.forEach(
        (key, mapping) ->
            IndexMappingProperties.walk(
                getTopLevelProperties(mapping),
                (path, field) -> {
                  if (path.endsWith(".children") && !isUnindexedObject(field)) {
                    mapped.add(key + " " + path);
                  }
                  return true;
                }));
    return mapped;
  }

  private static Set<String> undeclaredStructChildren() {
    final Set<String> undeclared = new TreeSet<>();
    allMappings.forEach(
        (key, mapping) ->
            STRUCT_COLLECTIONS.stream()
                .filter(path -> fieldAt(mapping, path).has("properties"))
                .filter(path -> fieldAt(mapping, path + ".children").isMissingNode())
                .forEach(path -> undeclared.add(key + " " + path + ".children (undeclared)")));
    return undeclared;
  }

  private static JsonNode fieldAt(JsonNode mapping, String path) {
    return getTopLevelProperties(mapping).at("/" + path.replace(".", "/properties/"));
  }

  private static boolean isUnindexedObject(JsonNode field) {
    return "flattened".equals(field.path("type").asText())
        || !field.path("enabled").asBoolean(true);
  }

  /** Lower-cased simple names of the entity classes that carry custom properties. */
  private static Set<String> entityTypesWithCustomProperties() {
    try (ScanResult scan =
        new ClassGraph().enableClassInfo().acceptPackages("org.openmetadata.schema").scan()) {
      final Set<String> names = new HashSet<>();
      scan.getClassesImplementing(EntityInterface.class).loadClasses().stream()
          .filter(IndexMappingNestedFieldConsistencyTest::declaresExtension)
          .forEach(cls -> names.add(cls.getSimpleName().toLowerCase(Locale.ROOT)));
      return names;
    }
  }

  private static boolean declaresExtension(Class<?> cls) {
    try {
      return cls.getMethod("getExtension").getDeclaringClass() != EntityInterface.class;
    } catch (NoSuchMethodException e) {
      return false;
    }
  }

  @Test
  void taggableIndexFieldsMustAppearTogether() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : allMappings.entrySet()) {
      String entity = entry.getKey();
      JsonNode properties = getTopLevelProperties(entry.getValue());
      assertNotNull(
          properties,
          "Index mapping for '" + entity + "' has no properties — mapping file may be malformed.");
      boolean hasClassificationTags = properties.has("classificationTags");
      boolean hasGlossaryTags = properties.has("glossaryTags");
      if (hasClassificationTags != hasGlossaryTags) {
        violations.add(
            entity
                + " (classificationTags="
                + hasClassificationTags
                + ", glossaryTags="
                + hasGlossaryTags
                + ")");
      }
    }
    assertTrue(
        violations.isEmpty(),
        "Indexes whose backing index class implements TaggableIndex must define both "
            + "'classificationTags' and 'glossaryTags' as top-level keyword fields. "
            + "TaggableIndex.applyTagFields() writes both into every doc; if the mapping omits "
            + "one, OpenSearch dynamic-maps it as text and aggregations/sorts/scripts on it fail "
            + "at reindex time. Violations: "
            + violations);
  }

  @Test
  void registryTagFacetsAreAggregatableAcrossEveryIndexAndLanguage() {
    for (String entity :
        List.of("aiApplication", "aiSkill", "llmModel", "mcpServer", "promptTemplate")) {
      for (String language : LANGUAGES) {
        String key = entity + "[" + language + "]";
        JsonNode properties = getTopLevelProperties(allMappings.get(key));
        for (String facet : List.of("classificationTags", "glossaryTags")) {
          assertEquals(
              KEYWORD_TYPE, properties.path(facet).path("type").asText(), key + "." + facet);
        }
      }
    }
  }

  @Test
  void ownersFieldMustBeNestedInAllIndices() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : allMappings.entrySet()) {
      String entity = entry.getKey();
      JsonNode properties = getTopLevelProperties(entry.getValue());
      assertNotNull(
          properties,
          "Index mapping for '" + entity + "' has no properties — mapping file may be malformed.");
      List<String> paths = new ArrayList<>();
      findViolations(properties, "owners", "", paths);
      for (String path : paths) {
        violations.add(entity + " (" + path + ")");
      }
    }
    assertTrue(
        violations.isEmpty(),
        "The 'owners' field must have \"type\": \"nested\" in all index mappings. "
            + "Missing in: "
            + violations
            + ". RBAC nested queries will fail on these indices.");
  }

  @Test
  void fqnPartsMustMatchEnglishInEveryLanguage() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : allMappings.entrySet()) {
      String key = entry.getKey();
      JsonNode english = allMappings.get(key.substring(0, key.indexOf('[')) + "[en]");
      JsonNode expected = english == null ? null : getTopLevelProperties(english).get("fqnParts");
      JsonNode actual = getTopLevelProperties(entry.getValue()).get("fqnParts");
      if (expected != null && !expected.equals(actual)) {
        violations.add(key + " (" + actual + ")");
      }
    }
    assertTrue(
        violations.isEmpty(),
        "Every entity document carries fqnParts, so a language that omits it gets a dynamic text "
            + "field that keyword-only queries reject (e.g. the hierarchy terms aggregation). "
            + "Map it as English does. Violations: "
            + violations);
  }

  @Test
  void customPropertiesTypedMustBeNestedWhereExtensionExists() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : allMappings.entrySet()) {
      String entity = entry.getKey();
      JsonNode properties = getTopLevelProperties(entry.getValue());
      assertNotNull(
          properties,
          "Index mapping for '" + entity + "' has no properties — mapping file may be malformed.");
      if (properties.has("extension")) {
        JsonNode typed = properties.get("customPropertiesTyped");
        boolean nested = typed != null && "nested".equals(typed.path("type").asText());
        if (!nested) {
          String detail = typed == null ? "missing" : "\"" + typed.path("type").asText("") + "\"";
          violations.add(entity + " (customPropertiesTyped=" + detail + ")");
        }
      }
    }
    assertTrue(
        violations.isEmpty(),
        "Every index whose mapping declares a top-level 'extension' field (i.e. it stores "
            + "custom-property values) must also declare 'customPropertiesTyped' with "
            + "\"type\": \"nested\". SearchIndex writes customPropertiesTyped into every such doc; "
            + "if the mapping omits it, OpenSearch dynamic-maps it as a plain object and the nested "
            + "custom-property search query fails at runtime with '[nested] nested object under "
            + "path [customPropertiesTyped] is not of nested type'. Violations: "
            + violations);
  }

  @Test
  void aiGovernanceProjectionFieldsMustBeMappedExplicitly() {
    List<String> violations = new ArrayList<>();
    for (String entity : List.of("aiApplication", "llmModel", "mcpServer")) {
      for (String language : LANGUAGES) {
        JsonNode mapping = allMappings.get(entity + "[" + language + "]");
        JsonNode properties = mapping == null ? null : getTopLevelProperties(mapping);
        JsonNode aiGovernance = properties == null ? null : properties.get("aiGovernance");
        if (aiGovernance == null) {
          violations.add(entity + "[" + language + "] missing aiGovernance");
          continue;
        }
        assertEquals("object", aiGovernance.path("type").asText(), entity + "[" + language + "]");
        JsonNode projection = aiGovernance.path("properties");
        for (String field :
            List.of(
                "assetSubtype",
                "registrationStatus",
                "riskLevel",
                "accessesPii",
                "accessesSensitiveData",
                "dataCategories",
                "detection",
                "complianceStatus",
                "frameworks",
                "euRiskClassification",
                "regions",
                "lastAssessedAt",
                "affectedUserCount")) {
          if (!projection.has(field)) {
            violations.add(entity + "[" + language + "] missing aiGovernance." + field);
          }
        }
      }
    }
    assertTrue(violations.isEmpty(), "AI governance projection mapping gaps: " + violations);
  }

  @Test
  void auditReportIndexFieldsMustBeMappedExplicitly() {
    List<String> violations = new ArrayList<>();
    for (String language : LANGUAGES) {
      JsonNode mapping = allMappings.get("auditReport[" + language + "]");
      JsonNode properties = mapping == null ? null : getTopLevelProperties(mapping);
      for (String field : List.of("status", "scope", "format", "requestedAt", "completedAt")) {
        if (properties == null || !properties.has(field)) {
          violations.add("auditReport[" + language + "] missing " + field);
        }
      }
    }
    assertTrue(violations.isEmpty(), "Audit report mapping gaps: " + violations);
  }

  @Test
  void resolutionStatusDetailsMappingMustMatchSchemaProperties() throws IOException {
    Set<String> schemaProperties = resolutionDetailsSchemaProperties();
    List<String> violations = new ArrayList<>();
    for (String language : LANGUAGES) {
      String entity = RESOLUTION_STATUS_ENTITY + "[" + language + "]";
      JsonNode mapping = allMappings.get(entity);
      JsonNode properties = mapping == null ? null : getTopLevelProperties(mapping);
      assertNotNull(properties, "Index mapping for '" + entity + "' was not loaded.");
      Set<String> mapped = fieldNames(properties.path(RESOLUTION_DETAILS_FIELD).path("properties"));
      if (!mapped.equals(schemaProperties)) {
        violations.add(entity + " maps " + mapped);
      }
    }
    assertTrue(
        violations.isEmpty(),
        "The '"
            + RESOLUTION_DETAILS_FIELD
            + "' mapping must declare exactly the properties its schema allows "
            + schemaProperties
            + ". testCaseResolutionStatus.json models this field as a oneOf over closed "
            + "(additionalProperties=false) branches, so a mapped subfield the schema does not "
            + "declare can never match a document — the boost/filter that targets it is dead — and "
            + "a schema property the mapping omits is left to dynamic mapping, losing its declared "
            + "type and per-language analyzer. Violations: "
            + violations);
  }

  /**
   * The union of the properties of every {@code oneOf} branch of {@code
   * testCaseResolutionStatusDetails}, read from the JSON Schema so that adding a property to
   * assigned.json / resolved.json fails this test until the mappings follow.
   */
  private static Set<String> resolutionDetailsSchemaProperties() throws IOException {
    JsonNode branches =
        readSchema(TESTS_SCHEMA_DIR + "testCaseResolutionStatus.json")
            .path("properties")
            .path(RESOLUTION_DETAILS_FIELD)
            .path("oneOf");
    assertTrue(
        branches.isArray() && !branches.isEmpty(), RESOLUTION_DETAILS_FIELD + " has no oneOf");
    Set<String> properties = new TreeSet<>();
    for (JsonNode branch : branches) {
      String fileName = branch.path("$ref").asText().replaceFirst("^\\./", "");
      properties.addAll(fieldNames(readSchema(TESTS_SCHEMA_DIR + fileName).path("properties")));
    }
    return properties;
  }

  private static JsonNode readSchema(String resource) throws IOException {
    try (InputStream in =
        IndexMappingNestedFieldConsistencyTest.class
            .getClassLoader()
            .getResourceAsStream(resource)) {
      assertNotNull(in, "Schema resource not found on the classpath: " + resource);
      return JsonUtils.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  private static Set<String> fieldNames(JsonNode node) {
    Set<String> names = new TreeSet<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  private static void findExtensionTypeViolations(
      JsonNode properties, String currentPath, List<String> violations, String entity) {
    IndexMappingProperties.walk(
        properties,
        (path, fieldNode) -> {
          if (path.endsWith("extension")) {
            String type = fieldNode.path("type").asText("");
            boolean disabledObject =
                "object".equals(type) && !fieldNode.path("enabled").asBoolean(true);
            if (!disabledObject) {
              String detail =
                  type.isEmpty()
                      ? "missing \"type\" (implicit object)"
                      : "\"" + type + "\" enabled=" + fieldNode.path("enabled").asText("true");
              violations.add(entity + " (" + path + "): " + detail);
            }
          }
          return true;
        });
  }

  private static void findViolations(
      JsonNode properties, String fieldName, String currentPath, List<String> violations) {
    IndexMappingProperties.walk(
        properties,
        (path, fieldNode) -> {
          boolean isTarget = path.equals(fieldName) || path.endsWith("." + fieldName);
          if (isTarget
              && fieldNode.has("properties")
              && (!fieldNode.has("type") || !"nested".equals(fieldNode.path("type").asText()))) {
            violations.add(path);
          }
          return true;
        });
  }

  @Test
  void ownedIndexesInTheAllAliasMapOwnerDisplayNameAsKeyword() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, IndexMapping> entry :
        IndexMappingLoader.getInstance().getIndexMapping().entrySet()) {
      if (isOwnedSearchAllIndex(entry.getKey(), entry.getValue())) {
        collectOwnerDisplayNameViolations(entry.getKey(), violations);
      }
    }
    assertTrue(
        violations.isEmpty(),
        "SearchIndex.populateCommonFields writes ownerDisplayName into every entity doc, and the "
            + "default search settings aggregate on it across the 'all' alias. A mapping that "
            + "omits it lets the engine map it as text, which fails the aggregation shard and "
            + "turns an empty search into a 500. Violations: "
            + violations);
  }

  @Test
  void followersAreMappedAsKeyword() {
    List<String> violations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> entry : allMappings.entrySet()) {
      JsonNode followers = IndexMappingProperties.topLevel(entry.getValue()).path(FOLLOWERS_FIELD);
      boolean mustDeclare = entry.getKey().contains(SERVICE_KEY_MARKER);
      if ((mustDeclare || !followers.isMissingNode())
          && !KEYWORD_TYPE.equals(followers.path("type").asText())) {
        violations.add(entry.getKey());
      }
    }
    assertTrue(
        violations.isEmpty(),
        "The server writes followers as a list of user ids, so an object mapping rejects every "
            + "followed document. Every service takes followers, and the Following views find them "
            + "with a term query: a service index that omits followers lets the engine map it "
            + "dynamically as text, which that term never matches. Violations: "
            + violations);
  }

  /** Column docs are built by ColumnSearchIndex, which writes no ownerDisplayName. */
  private static boolean isOwnedSearchAllIndex(String entity, IndexMapping indexMapping) {
    return !COLUMN_ENTITY.equals(entity)
        && indexMapping.getParentAliases(null) != null
        && indexMapping.getParentAliases(null).contains(SEARCH_ALL_ALIAS);
  }

  private static void collectOwnerDisplayNameViolations(String entity, List<String> violations) {
    for (String language : LANGUAGES) {
      JsonNode mapping = allMappings.get(entity + "[" + language + "]");
      JsonNode properties = mapping == null ? null : getTopLevelProperties(mapping);
      if (properties != null
          && properties.has(OWNERS_FIELD)
          && !KEYWORD_TYPE.equals(
              properties.path(OWNER_DISPLAY_NAME_FIELD).path("type").asText())) {
        violations.add(entity + "[" + language + "]");
      }
    }
  }

  private static JsonNode getTopLevelProperties(JsonNode root) {
    JsonNode props = IndexMappingProperties.topLevel(root);
    return props.isMissingNode() ? null : props;
  }
}
