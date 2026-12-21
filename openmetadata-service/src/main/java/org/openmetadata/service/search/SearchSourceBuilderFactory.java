package org.openmetadata.service.search;

import static org.openmetadata.service.search.SearchUtils.isDataAssetIndex;
import static org.openmetadata.service.search.SearchUtils.isDataQualityIndex;
import static org.openmetadata.service.search.SearchUtils.isOntologyIndex;
import static org.openmetadata.service.search.SearchUtils.isServiceIndex;
import static org.openmetadata.service.search.SearchUtils.isTimeSeriesIndex;
import static org.openmetadata.service.search.SearchUtils.mapEntityTypesToIndexNames;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.api.search.AssetTypeConfiguration;
import org.openmetadata.schema.api.search.FieldBoost;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * Interface for creating search source builders for different entity types.
 * This interface provides a common contract for both ElasticSearch and OpenSearch implementations.
 *
 * <S> The SearchSourceBuilder type (different for ElasticSearch and OpenSearch)
 * <Q> The QueryBuilder type
 * <H> The HighlightBuilder type
 * <F> The FunctionScoreQueryBuilder type
 */
public interface SearchSourceBuilderFactory<S, Q, H, F> {
  Set<String> REGISTRY_ASSET_TYPES =
      Set.of(
          Entity.AI_APPLICATION,
          Entity.AI_SKILL,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE);
  Set<String> FUZZY_FIELDS =
      Set.of(
          "name",
          "displayName",
          "fullyQualifiedName",
          "columnNamesFuzzy",
          "fieldNamesFuzzy",
          "response_field_namesFuzzy",
          "request_field_namesFuzzy",
          "classification.name",
          "classification.displayName",
          "glossary.name",
          "glossary.displayName");

  // Keyword fields added to fuzzy because Lucene needs keyword fields for wildcard/prefix queries
  // in query_string
  Set<String> FUZZY_AND_NON_FUZZY_FIELDS =
      Set.of("name.keyword", "displayName.keyword", "fullyQualifiedName.keyword");

  /**
   * Get the appropriate search source builder based on the index name.
   */
  default S getSearchSourceBuilder(String indexName, String searchQuery, int fromOffset, int size) {
    return getSearchSourceBuilder(indexName, searchQuery, fromOffset, size, false);
  }

  /**
   * Get the appropriate search source builder based on the index name.
   */
  default S getSearchSourceBuilder(
      String indexName, String searchQuery, int fromOffset, int size, boolean includeExplain) {
    return getSearchSourceBuilder(indexName, searchQuery, fromOffset, size, includeExplain, true);
  }

  /**
   * Get the appropriate search source builder based on the index name.
   */
  default S getSearchSourceBuilder(
      String indexName,
      String searchQuery,
      int fromOffset,
      int size,
      boolean includeExplain,
      boolean includeAggregations) {
    indexName = Entity.getSearchRepository().getIndexNameWithoutAlias(indexName);

    if (isTimeSeriesIndex(indexName)) {
      return buildTimeSeriesSearchBuilderV2(indexName, searchQuery, fromOffset, size);
    }

    if (isServiceIndex(indexName)) {
      return buildServiceSearchBuilderV2(searchQuery, fromOffset, size);
    }

    if (isDataQualityIndex(indexName)) {
      return buildDataQualitySearchBuilderV2(indexName, searchQuery, fromOffset, size);
    }

    if (isDataAssetIndex(indexName) || isOntologyIndex(indexName)) {
      return buildDataAssetSearchBuilderV2(
          indexName, searchQuery, fromOffset, size, includeExplain, includeAggregations);
    }

    if (indexName.equals("all") || indexName.equals("dataAsset")) {
      // For consistency, use entity-specific search builder for dataAsset searches
      // This ensures both /search/query and /search/entityTypeCounts use the same logic
      return buildDataAssetSearchBuilderV2(
          indexName, searchQuery, fromOffset, size, includeExplain, includeAggregations);
    }

    return switch (indexName) {
      case "user_search_index",
          "user",
          "team_search_index",
          "team" -> buildUserOrTeamSearchBuilderV2(searchQuery, fromOffset, size);
      default -> buildMultiIndexSearchBuilder(
          indexName, searchQuery, fromOffset, size, includeExplain, includeAggregations);
    };
  }

  default S buildMultiIndexSearchBuilder(
      String indexName,
      String query,
      int from,
      int size,
      boolean explain,
      boolean includeAggregations) {
    List<String> types = List.of();
    if (indexName.contains(",")) {
      final var repository = Entity.getSearchRepository();
      types =
          Arrays.stream(indexName.split(","))
              .map(String::trim)
              .map(repository::getIndexNameWithoutAlias)
              .map(SearchUtils::mapEntityTypesToIndexNames)
              .distinct()
              .toList();
    }
    return !types.isEmpty() && REGISTRY_ASSET_TYPES.containsAll(types)
        ? buildRegistrySearchBuilder(
            new RegistrySearchRequest(
                types, query, new SearchPage(from, size), explain, includeAggregations))
        : buildAggregateSearchBuilderV2(query, from, size, includeAggregations);
  }

  record SearchPage(int from, int size) {}

  record RegistrySearchRequest(
      List<String> types,
      String query,
      SearchPage page,
      boolean explain,
      boolean includeAggregations) {}

  S buildRegistrySearchBuilder(RegistrySearchRequest request);

  S buildServiceSearchBuilderV2(String query, int from, int size);

  default S buildDataAssetSearchBuilderV2(String indexName, String query, int from, int size) {
    return buildDataAssetSearchBuilderV2(indexName, query, from, size, false, true);
  }

  default S buildDataAssetSearchBuilderV2(
      String indexName, String query, int from, int size, boolean explain) {
    return buildDataAssetSearchBuilderV2(indexName, query, from, size, explain, true);
  }

  S buildDataAssetSearchBuilderV2(
      String indexName,
      String query,
      int from,
      int size,
      boolean explain,
      boolean includeAggregations);

  S buildUserOrTeamSearchBuilderV2(String query, int from, int size);

  default S buildAggregateSearchBuilderV2(String query, int from, int size) {
    return buildAggregateSearchBuilderV2(query, from, size, true);
  }

  S buildAggregateSearchBuilderV2(String query, int from, int size, boolean includeAggregations);

  default S buildTimeSeriesSearchBuilderV2(String indexName, String query, int from, int size) {
    return switch (indexName) {
      case "test_case_result_search_index" -> buildTestCaseResultSearchV2(query, from, size);
      case "test_case_resolution_status_search_index" -> buildTestCaseResolutionStatusSearchV2(
          query, from, size);
      case "raw_cost_analysis_report_data_index",
          "aggregated_cost_analysis_report_data_index" -> buildCostAnalysisReportDataSearchV2(
          query, from, size);
      default -> buildAggregateSearchBuilderV2(query, from, size);
    };
  }

  default S buildDataQualitySearchBuilderV2(String indexName, String query, int from, int size) {
    return buildDataQualitySearchBuilderV2(indexName, query, from, size, false);
  }

  /**
   * {@code freeText} selects how {@code query} is parsed, because this builder serves two endpoint
   * families with opposing contracts. {@code /v1/search/query} and {@code /v1/search/export}
   * document {@code q} as a Lucene expression and must keep {@code query_string}; the data quality
   * list endpoints document it as free text and pass {@code true} so a pasted URL or a name
   * containing Lucene syntax cannot produce a {@code query_shard_exception}.
   */
  default S buildDataQualitySearchBuilderV2(
      String indexName, String query, int from, int size, boolean freeText) {
    return switch (indexName) {
      case "test_case_search_index",
          "testCase",
          "test_suite_search_index",
          "testSuite" -> buildTestCaseSearchV2(query, from, size, freeText);
      default -> buildAggregateSearchBuilderV2(query, from, size);
    };
  }

  S buildTestCaseSearchV2(String query, int from, int size);

  S buildTestCaseSearchV2(String query, int from, int size, boolean freeText);

  S buildTestCaseResultSearchV2(String query, int from, int size);

  S buildTestCaseResultSearchV2(String query, int from, int size, boolean freeText);

  S buildTestCaseResolutionStatusSearchV2(String query, int from, int size);

  S buildCostAnalysisReportDataSearchV2(String query, int from, int size);

  default AssetTypeConfiguration findAssetTypeConfig(
      String indexName, SearchSettings searchSettings) {
    return assetTypeConfiguration(indexName, searchSettings);
  }

  /**
   * The asset type configuration of {@code searchSettings} that applies to {@code indexName}, or the
   * default configuration when no asset type matches. Needs no engine factory, so callers that hold
   * none can use it.
   */
  static AssetTypeConfiguration assetTypeConfiguration(
      String indexName, SearchSettings searchSettings) {
    final var repository = Entity.getSearchRepository();
    final String index =
        repository == null ? indexName : repository.getIndexNameWithoutAlias(indexName);
    final boolean ontology = isOntologyIndex(index);
    final String assetType = mapEntityTypesToIndexNames(ontology ? index : indexName);
    return searchSettings.getAssetTypeConfigurations().stream()
        .filter(config -> config.getAssetType().equals(assetType))
        .findFirst()
        .orElseGet(
            () ->
                ontology
                    ? ontologySearchConfiguration(searchSettings.getDefaultConfiguration())
                    : searchSettings.getDefaultConfiguration());
  }

  private static AssetTypeConfiguration ontologySearchConfiguration(
      AssetTypeConfiguration defaults) {
    final var config = JsonUtils.deepCopy(defaults, AssetTypeConfiguration.class);
    final var fields = new ArrayList<>(config.getSearchFields());
    for (var field : List.of("synonyms", "domainLabels", "rangeLabels")) {
      fields.add(
          new FieldBoost()
              .withField(field)
              .withBoost(2.0)
              .withMatchType(FieldBoost.MatchType.STANDARD));
    }
    // Derive the default ranking stages from the ontology fields.
    return config.withSearchFields(fields).withRanking(null);
  }

  /**
   * Build a search query builder with the specified fields and weights.
   */
  Q buildSearchQueryBuilderV2(String query, Map<String, Float> fields);

  /**
   * As above, but {@code freeText} parses {@code query} as literal text rather than as a Lucene
   * expression. See {@link #buildDataQualitySearchBuilderV2(String, String, int, int, boolean)}.
   */
  Q buildSearchQueryBuilderV2(String query, Map<String, Float> fields, boolean freeText);

  /**
   * Build highlights for the specified fields.
   */
  H buildHighlightsV2(List<String> fields);

  /**
   * Create a search source builder with the specified query builder, highlights, and pagination.
   */
  S searchBuilderV2(Q queryBuilder, H highlightBuilder, int fromOffset, int size);

  /**
   * Whether {@code query} should be parsed as a Lucene expression rather than as literal text.
   *
   * <p>Carrying Lucene syntax is not enough on its own — the expression also has to be one Lucene
   * can parse, or the search fails outright instead of returning results. A partially typed {@code
   * revenue (draft} is the common case. See {@link LuceneQuerySyntax}.
   */
  default boolean shouldParseAsLuceneSyntax(String query) {
    return containsQuerySyntax(query) && LuceneQuerySyntax.isWellFormed(query);
  }

  default boolean containsQuerySyntax(String query) {
    if (query == null || query.isEmpty()) {
      return false;
    }
    query = query.replace("%20", " ").trim();
    if (query.isEmpty()) {
      return false;
    }
    if (containsRangeQuery(query)) {
      return true;
    }
    boolean pureQuotedQuery = isPureQuotedQuery(query);
    boolean escapeNextCharacter = false;
    boolean previousCharacterEscaped = false;
    for (int i = 0; i < query.length(); i++) {
      char current = query.charAt(i);
      boolean currentCharacterEscaped = escapeNextCharacter;
      escapeNextCharacter = !currentCharacterEscaped && current == '\\';
      if (!currentCharacterEscaped
          && (isSingleCharacterSyntax(query, i, pureQuotedQuery, previousCharacterEscaped)
              || isFieldQuerySeparator(query, i)
              || isBooleanOperatorAt(query, i))) {
        return true;
      }
      previousCharacterEscaped = currentCharacterEscaped;
    }
    return false;
  }

  private static boolean isSingleCharacterSyntax(
      String query, int index, boolean pureQuotedQuery, boolean previousCharacterEscaped) {
    char current = query.charAt(index);
    return switch (current) {
      case '*', '?', '(', ')', '~', '^' -> true;
      case '"' -> !pureQuotedQuery;
      case '-' -> isTokenLeadingSyntax(query, index, previousCharacterEscaped);
      case '+' -> isTokenLeadingSyntax(query, index, previousCharacterEscaped);
      default -> false;
    };
  }

  private static boolean isPureQuotedQuery(String query) {
    if (query.length() < 2 || query.charAt(0) != '"' || query.charAt(query.length() - 1) != '"') {
      return false;
    }
    for (int i = 1; i < query.length() - 1; i++) {
      if (query.charAt(i) == '"') {
        return false;
      }
    }
    return true;
  }

  private static boolean isTokenLeadingSyntax(
      String query, int index, boolean previousCharacterEscaped) {
    if (index == 0) {
      return true;
    }
    char previous = query.charAt(index - 1);
    return Character.isWhitespace(previous)
        || (!previousCharacterEscaped && (previous == '(' || previous == ':'));
  }

  private static boolean isFieldQuerySeparator(String query, int index) {
    if (query.charAt(index) != ':') {
      return false;
    }
    int before = previousNonWhitespace(query, index - 1);
    int after = nextNonWhitespace(query, index + 1);
    return before >= 0
        && after < query.length()
        && isQueryWordChar(query.charAt(before))
        && isQueryWordChar(query.charAt(after));
  }

  private static int previousNonWhitespace(String query, int index) {
    for (int i = index; i >= 0; i--) {
      if (!Character.isWhitespace(query.charAt(i))) {
        return i;
      }
    }
    return -1;
  }

  private static int nextNonWhitespace(String query, int index) {
    for (int i = index; i < query.length(); i++) {
      if (!Character.isWhitespace(query.charAt(i))) {
        return i;
      }
    }
    return query.length();
  }

  private static boolean isBooleanOperatorAt(String query, int index) {
    return isOperatorToken(query, index, "AND")
        || isOperatorToken(query, index, "OR")
        || isOperatorToken(query, index, "NOT");
  }

  private static boolean isOperatorToken(String query, int index, String operator) {
    int end = index + operator.length();
    return end <= query.length()
        && query.startsWith(operator, index)
        && (index == 0 || !isQueryWordChar(query.charAt(index - 1)))
        && (end == query.length() || !isQueryWordChar(query.charAt(end)));
  }

  private static boolean containsRangeQuery(String query) {
    int openIndex = -1;
    boolean hasValueBeforeTo = false;
    boolean sawTo = false;
    boolean hasValueAfterTo = false;
    boolean escapeNextCharacter = false;

    for (int i = 0; i < query.length(); i++) {
      char current = query.charAt(i);
      boolean currentCharacterEscaped = escapeNextCharacter;
      escapeNextCharacter = !currentCharacterEscaped && current == '\\';
      if (openIndex < 0) {
        if (current == '[' && !currentCharacterEscaped) {
          openIndex = i;
          hasValueBeforeTo = false;
          sawTo = false;
          hasValueAfterTo = false;
        }
        continue;
      }
      if (current == ']' && !currentCharacterEscaped) {
        if (sawTo && hasValueBeforeTo && hasValueAfterTo) {
          return true;
        }
        openIndex = -1;
        continue;
      }
      if (!sawTo) {
        if (!currentCharacterEscaped && isRangeToToken(query, i, openIndex, hasValueBeforeTo)) {
          sawTo = true;
          i++;
        } else if (!Character.isWhitespace(current)) {
          hasValueBeforeTo = true;
        }
      } else if (!Character.isWhitespace(current)) {
        hasValueAfterTo = true;
      }
    }
    return false;
  }

  private static boolean isRangeToToken(
      String query, int index, int openIndex, boolean hasValueBeforeTo) {
    int after = index + 2;
    return hasValueBeforeTo
        && index > openIndex + 1
        && after < query.length()
        && query.charAt(index) == 'T'
        && query.charAt(index + 1) == 'O'
        && Character.isWhitespace(query.charAt(index - 1))
        && Character.isWhitespace(query.charAt(after));
  }

  private static boolean isQueryWordChar(char current) {
    return Character.isLetterOrDigit(current) || current == '_';
  }

  default boolean isFuzzyField(String key) {
    if (FUZZY_AND_NON_FUZZY_FIELDS.contains(key)) {
      return true;
    }
    return FUZZY_FIELDS.contains(key);
  }

  default boolean isNonFuzzyField(String key) {
    if (FUZZY_AND_NON_FUZZY_FIELDS.contains(key)) {
      return true;
    }
    return !FUZZY_FIELDS.contains(key);
  }

  /**
   * Remap nested owner field paths to their flat top-level equivalents. The flat fields {@code
   * ownerDisplayName} and {@code ownerName} are denormalized copies maintained in every search
   * index.
   */
  Map<String, String> AGGREGATION_FIELD_REMAPS =
      Map.of(
          "owners.displayName.keyword", "ownerDisplayName",
          "owners.displayName", "ownerDisplayName",
          "owners.name.keyword", "ownerName",
          "owners.name", "ownerName");

  /**
   * Root-level text fields that carry a {@code .keyword} sub-field in all index mappings. Only
   * exact root-level names match; dotted paths (e.g. {@code columns.name}) are not resolved here.
   */
  Set<String> TEXT_FIELDS_WITH_KEYWORD = Set.of("name", "displayName");

  /**
   * Flat keyword fields produced by owner-field remapping. These do not carry a {@code .keyword}
   * suffix but must be treated as keyword sort fields for correct {@code unmappedType} resolution.
   */
  Set<String> KEYWORD_SORT_FIELDS = Set.of("ownerDisplayName", "ownerName");

  /**
   * Resolve a field name for use in sorting or aggregation contexts.
   *
   * <ul>
   *   <li>Applies owner-field remapping (e.g. {@code owners.displayName.keyword} &rarr; {@code
   *       ownerDisplayName})
   *   <li>Passes through ES/OS internal fields that start with {@code _}
   *   <li>Passes through fields already ending with {@code .keyword}
   *   <li>Appends {@code .keyword} to root-level fields that exactly match {@code
   *       TEXT_FIELDS_WITH_KEYWORD} ({@code name}, {@code displayName}); dotted paths pass through
   *       unchanged
   *   <li>Passes through all other fields (numeric, date, keyword-typed) unchanged
   * </ul>
   */
  static String resolveFieldForSortOrAggregation(String field) {
    if (field == null || field.isEmpty()) {
      return field;
    }
    String remapped = AGGREGATION_FIELD_REMAPS.getOrDefault(field, field);
    if (!remapped.equals(field)) {
      return remapped;
    }
    if (field.startsWith("_")) {
      return field;
    }
    if (field.endsWith(".keyword")) {
      return field;
    }
    if (TEXT_FIELDS_WITH_KEYWORD.contains(field)) {
      return field + ".keyword";
    }
    return field;
  }
}
