package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ScanResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.IndexMappingLanguage;

/**
 * Rules of the entity search mappings that can be read from the mapping files, checked for every
 * entity type and language. A shape that only matters because of its size (thousands of custom
 * properties, tags, columns or nested struct levels) is caught here by the mapping rule that makes
 * the size safe, instead of by writing that many elements to a search engine. That each entity type
 * is indexed at all is checked once per type by {@code BaseEntityIT.checkIndexCreated}.
 */
class EntityIndexMappingRulesTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String INDEX_MAPPING = "/elasticsearch/indexMapping.json";
  private static final String SEARCH_SETTINGS = "/json/data/settings/searchSettings.json";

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

  /** Nested before this rule existed; changing them is a mapping decision outside this test. */
  private static final Map<String, List<String>> ALREADY_NESTED =
      Map.of("testCase", List.of("tags"));

  /**
   * Mappings that still lack an {@code extension} block. Fixing one fails this test until it is
   * removed from the list, so the list only shrinks. Tracked in
   * https://github.com/open-metadata/OpenMetadata/issues/41251.
   */
  private static final Set<String> KNOWN_MISSING_EXTENSION =
      Set.of(
          "/elasticsearch/jp/pipeline_index_mapping.json",
          "/elasticsearch/ko/pipeline_index_mapping.json",
          "/elasticsearch/zh/pipeline_index_mapping.json",
          "/elasticsearch/jp/dashboard_data_model_index_mapping.json",
          "/elasticsearch/ko/dashboard_data_model_index_mapping.json",
          "/elasticsearch/zh/dashboard_data_model_index_mapping.json",
          "/elasticsearch/jp/directory_index_mapping.json",
          "/elasticsearch/ko/directory_index_mapping.json",
          "/elasticsearch/ru/directory_index_mapping.json",
          "/elasticsearch/zh/directory_index_mapping.json",
          "/elasticsearch/jp/spreadsheet_index_mapping.json",
          "/elasticsearch/ko/spreadsheet_index_mapping.json",
          "/elasticsearch/ru/spreadsheet_index_mapping.json",
          "/elasticsearch/zh/spreadsheet_index_mapping.json",
          "/elasticsearch/jp/worksheet_index_mapping.json",
          "/elasticsearch/ko/worksheet_index_mapping.json",
          "/elasticsearch/ru/worksheet_index_mapping.json",
          "/elasticsearch/zh/worksheet_index_mapping.json");

  /**
   * Custom properties are free-form keys. Under the dynamic root of an entity mapping, an {@code
   * extension} field without its own mapping turns every key into a new mapped field, and an entity
   * with more keys than {@code index.mapping.total_fields.limit} can no longer be indexed. That
   * happened to glossaryTerm, glossary, metric, chart and mcpServer (#28865).
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("mappingsOfEntitiesWithCustomProperties")
  void customPropertiesNeverBecomeMappedFields(final String entityType, final String mappingPath) {
    final JsonNode extension = properties(mappingPath).path("extension");
    assertEquals(
        !KNOWN_MISSING_EXTENSION.contains(mappingPath),
        isUnmapped(extension),
        mappingPath
            + " must map extension as flattened or with enabled: false (and leave"
            + " KNOWN_MISSING_EXTENSION once it does), found: "
            + extension);
  }

  /**
   * Search-settings fields that some language's mapping does not declare, by asset type. Not yet
   * triaged: a field the engine maps dynamically on first write (such as {@code fqnParts}) still
   * works, a missing subfield never does. The list may not grow, and an entry fails the
   * still-missing test once every language declares it.
   */
  private static final Map<String, Set<String>> KNOWN_UNMAPPED_SEARCH_FIELDS =
      Map.of(
          "dashboard", Set.of("messageSchema.schemaFields.description"),
          "glossaryTerm", Set.of("glossary.displayName"),
          "page", Set.of("name.ngram", "fqnParts"),
          "storedProcedure", Set.of("fqnParts"),
          "table", Set.of("columns.displayName.keyword"),
          "tag", Set.of("fqnParts", "classification.displayName"),
          "worksheet", Set.of("columns.displayName.keyword", "columnNamesFuzzy"));

  /**
   * The engine skips a query clause on a field the index does not have, with no error, so a search
   * setting that names a missing field silently stops contributing to the results. The query asset
   * searched {@code displayName.keyword}, {@code displayName.ngram}, {@code name.ngram} and {@code
   * queryText}, none of which the query mapping had.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("entityMappings")
  void searchSettingsOnlyNameMappedFields(final String entityType, final String mappingPath) {
    final Set<String> unmapped = unmappedSearchFields(entityType, mappingPath);
    unmapped.removeAll(KNOWN_UNMAPPED_SEARCH_FIELDS.getOrDefault(entityType, Set.of()));
    assertEquals(
        Set.of(), unmapped, mappingPath + " lacks fields that searchSettings.json searches");
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("knownUnmappedSearchFields")
  void knownUnmappedSearchFieldIsStillMissing(final String entityType, final String field) {
    assertTrue(
        isUnmappedInSomeLanguage(entityType, field),
        entityType
            + " "
            + field
            + " is mapped in every language now: remove it from the known list");
  }

  /**
   * Struct columns and schema fields nest without bound, and every level of a mapped {@code
   * children} object adds a level of mapping depth, which the engine caps at {@code
   * index.mapping.depth.limit} (20 by default). So a {@code children} property below the root is
   * never mapped: a 25-level struct column must still index. Root-level {@code children} lists hold
   * entity references, whose depth is fixed.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("entityMappings")
  void nestedChildrenAreNotMapped(final String entityType, final String mappingPath) {
    assertEquals(
        List.of(),
        mappedNestedChildren(properties(mappingPath)),
        mappingPath + " maps nested children, which deepens the mapping");
  }

  /**
   * A nested field costs one hidden document per element, and the engine refuses a document with
   * more than {@code index.mapping.nested_objects.limit} (10,000 by default) of them in total, so a
   * nested collection caps how many elements an entity can have and still be searchable.
   */
  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("entityMappings")
  void growableCollectionsAreNotNested(final String entityType, final String mappingPath) {
    assertEquals(
        ALREADY_NESTED.getOrDefault(entityType, List.of()),
        nestedGrowableCollections(properties(mappingPath)),
        mappingPath + " maps a growable collection as nested");
  }

  static Stream<Arguments> entityMappings() {
    return mappingFiles().entrySet().stream()
        .flatMap(e -> e.getValue().stream().map(path -> Arguments.of(e.getKey(), path)));
  }

  static Stream<Arguments> mappingsOfEntitiesWithCustomProperties() {
    final Set<String> withCustomProperties = entityTypesWithCustomProperties();
    return entityMappings()
        .filter(a -> withCustomProperties.contains(((String) a.get()[0]).toLowerCase(Locale.ROOT)));
  }

  static Stream<Arguments> knownUnmappedSearchFields() {
    return KNOWN_UNMAPPED_SEARCH_FIELDS.entrySet().stream()
        .flatMap(e -> e.getValue().stream().map(field -> Arguments.of(e.getKey(), field)));
  }

  private static boolean isUnmappedInSomeLanguage(final String entityType, final String field) {
    return mappingFiles().get(entityType).stream()
        .anyMatch(path -> unmappedSearchFields(entityType, path).contains(field));
  }

  /** Flattened or disabled: the engine maps nothing below it, whatever the document holds. */
  private static boolean isUnmapped(final JsonNode field) {
    return "flattened".equals(field.path("type").asText())
        || field.path("enabled").isBoolean() && !field.path("enabled").asBoolean();
  }

  private static List<String> mappedNestedChildren(final JsonNode properties) {
    final List<String> mapped = new ArrayList<>();
    properties
        .properties()
        .forEach(root -> collectMappedChildren(root.getKey(), root.getValue(), mapped));
    return mapped;
  }

  private static void collectMappedChildren(
      final String path, final JsonNode field, final List<String> mapped) {
    field
        .path("properties")
        .properties()
        .forEach(
            child -> {
              final String childPath = path + "." + child.getKey();
              final JsonNode value = child.getValue();
              if ("children".equals(child.getKey()) && !isUnmapped(value)) {
                mapped.add(childPath);
              }
              collectMappedChildren(childPath, value, mapped);
            });
  }

  private static Set<String> unmappedSearchFields(
      final String entityType, final String mappingPath) {
    final JsonNode properties = properties(mappingPath);
    final Set<String> unmapped = new HashSet<>();
    read(SEARCH_SETTINGS)
        .path("assetTypeConfigurations")
        .valueStream()
        .filter(config -> entityType.equals(config.path("assetType").asText()))
        .flatMap(config -> config.path("searchFields").valueStream())
        .map(field -> field.path("field").asText())
        .filter(field -> !declares(properties, field))
        .forEach(unmapped::add);
    return unmapped;
  }

  /** Whether {@code a.b.c} resolves through object properties or multi-field subfields. */
  private static boolean declares(final JsonNode properties, final String field) {
    JsonNode node = MAPPER.createObjectNode().set("properties", properties);
    for (final String part : field.split("\\.")) {
      node =
          node.path("properties").has(part)
              ? node.path("properties").path(part)
              : node.path("fields").path(part);
    }
    return !node.isMissingNode();
  }

  private static List<String> nestedGrowableCollections(final JsonNode properties) {
    final List<String> nested = new ArrayList<>();
    for (final String path : GROWABLE_COLLECTIONS) {
      final JsonNode field = properties.at("/" + path.replace(".", "/properties/"));
      if ("nested".equals(field.path("type").asText())) {
        nested.add(path);
      }
    }
    return nested;
  }

  /** Entity type to its mapping files, one per language that has one. */
  private static Map<String, List<String>> mappingFiles() {
    final Map<String, List<String>> files = new HashMap<>();
    read(INDEX_MAPPING)
        .fields()
        .forEachRemaining(
            entry -> {
              final List<String> paths = new ArrayList<>();
              for (final IndexMappingLanguage language : IndexMappingLanguage.values()) {
                final String path =
                    String.format(
                        entry.getValue().path("indexMappingFile").asText(),
                        language.value().toLowerCase(Locale.ROOT));
                if (exists(path)) {
                  paths.add(path);
                }
              }
              files.put(entry.getKey(), paths);
            });
    return files;
  }

  /** Lower-cased simple names of the entity classes that carry custom properties. */
  private static Set<String> entityTypesWithCustomProperties() {
    try (ScanResult scan =
        new ClassGraph().enableClassInfo().acceptPackages("org.openmetadata.schema").scan()) {
      final Set<String> names = new HashSet<>();
      scan.getClassesImplementing(EntityInterface.class)
          .loadClasses()
          .forEach(
              cls -> {
                if (declaresExtension(cls)) {
                  names.add(cls.getSimpleName().toLowerCase(Locale.ROOT));
                }
              });
      return names;
    }
  }

  private static boolean declaresExtension(final Class<?> cls) {
    try {
      return cls.getMethod("getExtension").getDeclaringClass() != EntityInterface.class;
    } catch (final NoSuchMethodException e) {
      return false;
    }
  }

  private static JsonNode properties(final String mappingPath) {
    return read(mappingPath).path("mappings").path("properties");
  }

  private static boolean exists(final String path) {
    return EntityIndexMappingRulesTest.class.getResource(path) != null;
  }

  private static JsonNode read(final String path) {
    try (InputStream in = EntityIndexMappingRulesTest.class.getResourceAsStream(path)) {
      return MAPPER.readTree(in);
    } catch (final IOException e) {
      throw new UncheckedIOException("Cannot read " + path, e);
    }
  }
}
