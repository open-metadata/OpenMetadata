package org.openmetadata.service.resources.system;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.search.SearchSourceBuilderFactory.REGISTRY_ASSET_TYPES;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.search.AllowedSearchFields;
import org.openmetadata.schema.api.search.AssetTypeConfiguration;
import org.openmetadata.schema.api.search.Field;
import org.openmetadata.schema.api.search.FieldBoost;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.RankingConfiguration;
import org.openmetadata.schema.api.search.RankingStage;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.api.search.StopWordsByLanguage;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.SystemSettingsException;
import org.openmetadata.service.search.HighlightFieldClassifier;
import org.openmetadata.service.search.HighlightFieldClassifier.HighlightSupport;

@Slf4j
public class SearchSettingsHandler {
  private static final int MIN_AGGREGATE_SIZE = 100;
  private static final int MAX_AGGREGATE_SIZE = 10000;
  private static final int MIN_RESULT_HITS = 100;
  private static final int MAX_RESULT_HITS = 10000;
  private static final int MIN_ANALYZED_OFFSET = 1000;
  private static final int MAX_ANALYZED_OFFSET = 1000000;
  private static final String SEARCH_FIELDS = "searchFields";
  private static final String RANKING = "ranking";
  private static final String SCORE_MODE = "scoreMode";
  private static final String BOOST_MODE = "boostMode";
  private static final List<String> SEARCH_PROFILE_FIELDS =
      List.of(
          SEARCH_FIELDS,
          "termBoosts",
          "fieldValueBoosts",
          "matchTypeBoostMultipliers",
          SCORE_MODE,
          BOOST_MODE);

  public void validateSearchSettings(SearchSettings searchSettings) {
    // Validate global settings
    validateGlobalSettings(searchSettings.getGlobalSettings());

    if (searchSettings.getDefaultConfiguration() != null) {
      validateAssetTypeConfiguration(searchSettings.getDefaultConfiguration());
    }

    // Validate asset type configurations for duplicate fields
    if (searchSettings.getAssetTypeConfigurations() != null) {
      for (AssetTypeConfiguration assetConfig : searchSettings.getAssetTypeConfigurations()) {
        validateAssetTypeConfiguration(assetConfig);
      }
    }
  }

  public void validateAssetTypeConfiguration(AssetTypeConfiguration assetConfig) {
    if (assetConfig.getSearchFields() != null) {
      Set<String> fieldNames = new HashSet<>();

      for (FieldBoost fieldBoost : assetConfig.getSearchFields()) {
        String fieldName = fieldBoost.getField();
        if (!fieldNames.add(fieldName)) {
          throw new SystemSettingsException(
              String.format(
                  "Duplicate field configuration found for field: %s in asset type: %s",
                  fieldName, assetConfig.getAssetType()));
        }

        validateExtensionField(fieldName, assetConfig.getAssetType());
      }
    }
    validateRanking(assetConfig.getRanking(), assetConfig.getAssetType());
  }

  private void validateRanking(RankingConfiguration ranking, String assetType) {
    if (ranking == null || Boolean.FALSE.equals(ranking.getEnabled())) {
      return;
    }
    if (ranking.getStages() == null || ranking.getStages().isEmpty()) {
      throw new SystemSettingsException(
          String.format("Ranking stages cannot be empty for asset type: %s", assetType));
    }

    Set<String> stageNames = new HashSet<>();
    for (RankingStage stage : ranking.getStages()) {
      if (stage.getName() == null || stage.getName().trim().isEmpty()) {
        throw new SystemSettingsException(
            String.format("Ranking stage name cannot be empty for asset type: %s", assetType));
      }
      if (!stageNames.add(stage.getName())) {
        throw new SystemSettingsException(
            String.format(
                "Duplicate ranking stage found for stage: %s in asset type: %s",
                stage.getName(), assetType));
      }
      if (stage.getFields() == null || stage.getFields().isEmpty()) {
        throw new SystemSettingsException(
            String.format(
                "Ranking stage %s must define at least one field for asset type: %s",
                stage.getName(), assetType));
      }
      if (stage.getWeight() != null && stage.getWeight() <= 0.0) {
        throw new SystemSettingsException(
            String.format(
                "Ranking stage %s weight must be greater than zero for asset type: %s",
                stage.getName(), assetType));
      }
    }
    validateStopWordsByLanguage(ranking, assetType);
    if (ranking.getSignals() != null
        && ranking.getSignals().getMaxBoost() != null
        && ranking.getSignals().getMaxBoost() <= 0.0) {
      throw new SystemSettingsException(
          String.format("Ranking signal maxBoost must be positive for asset type: %s", assetType));
    }
  }

  private void validateStopWordsByLanguage(RankingConfiguration ranking, String assetType) {
    StopWordsByLanguage stopWordsByLanguage = ranking.getStopWordsByLanguage();
    if (stopWordsByLanguage == null || stopWordsByLanguage.getAdditionalProperties() == null) {
      return;
    }
    for (Map.Entry<String, List<String>> entry :
        stopWordsByLanguage.getAdditionalProperties().entrySet()) {
      if (entry.getKey() == null || entry.getKey().trim().isEmpty()) {
        throw new SystemSettingsException(
            String.format(
                "Ranking stopword language cannot be empty for asset type: %s", assetType));
      }
      if (entry.getValue() == null) {
        throw new SystemSettingsException(
            String.format(
                "Ranking stopwords cannot be null for language: %s in asset type: %s",
                entry.getKey(), assetType));
      }
    }
  }

  private void validateExtensionField(String fieldName, String assetType) {
    if (fieldName.startsWith("extension.")) {
      String[] parts = fieldName.split("\\.", 2);
      if (parts.length != 2 || parts[1].trim().isEmpty()) {
        throw new SystemSettingsException(
            String.format(
                "Invalid extension field format: %s. Extension fields must be in format 'extension.propertyName' for asset type: %s",
                fieldName, assetType));
      }
    }
  }

  /**
   * Shapes a copy of the settings for serving: every field the UI will render carries a verdict on
   * whether the index mapping can highlight it.
   *
   * <p>Call this on the response only. It mutates the object it is given and persists nothing — the
   * flag is derived from the index mapping, so storing it would create a second source of truth that
   * goes stale the first time a mapping changes. It is computed by the same classifier that rejects
   * a bad value in {@link #validateHighlightFields}, so what the UI offers and what the API accepts
   * cannot disagree.
   */
  public void annotateHighlightableFields(SearchSettings searchSettings) {
    if (searchSettings != null) {
      for (AssetTypeConfiguration assetConfig :
          listOrEmpty(searchSettings.getAssetTypeConfigurations())) {
        listConfiguredSearchFieldsAsAllowed(searchSettings, assetConfig);
      }
      for (AllowedSearchFields allowedFields : listOrEmpty(searchSettings.getAllowedFields())) {
        annotateHighlightableFields(allowedFields);
      }
    }
  }

  /**
   * Adds an {@code allowedFields} entry for any configured search field that lacks one, so it has
   * somewhere to carry its verdict.
   *
   * <p>Not a migration and not a repair of stored data — this runs on the outgoing copy of each
   * settings read. It exists because the UI renders one row per <em>search field</em> but reads the
   * verdict from {@code allowedFields}, and the two lists do not coincide: 63 of the shipped search
   * fields have no {@code allowedFields} entry ({@code name.keyword}, {@code name.compound},
   * {@code columnNamesFuzzy}, …). Without an entry the UI sees no verdict and disables a toggle that
   * would have worked.
   */
  private void listConfiguredSearchFieldsAsAllowed(
      SearchSettings searchSettings, AssetTypeConfiguration assetConfig) {
    AllowedSearchFields allowedFields =
        allowedFieldsFor(searchSettings, assetConfig.getAssetType());
    Set<String> known = new HashSet<>();
    for (Field field : listOrEmpty(allowedFields.getFields())) {
      known.add(field.getName());
    }
    for (FieldBoost searchField : listOrEmpty(assetConfig.getSearchFields())) {
      if (known.add(searchField.getField())) {
        allowedFields
            .getFields()
            .add(new Field().withName(searchField.getField()).withDescription(""));
      }
    }
  }

  private AllowedSearchFields allowedFieldsFor(SearchSettings searchSettings, String assetType) {
    AllowedSearchFields result = null;
    for (AllowedSearchFields allowedFields : listOrEmpty(searchSettings.getAllowedFields())) {
      if (allowedFields.getEntityType() != null
          && allowedFields.getEntityType().equalsIgnoreCase(assetType)) {
        result = allowedFields;
      }
    }
    if (result == null) {
      result = new AllowedSearchFields().withEntityType(assetType).withFields(new ArrayList<>());
      if (searchSettings.getAllowedFields() == null) {
        searchSettings.setAllowedFields(new ArrayList<>());
      }
      searchSettings.getAllowedFields().add(result);
    } else if (result.getFields() == null) {
      result.withFields(new ArrayList<>());
    }
    return result;
  }

  private void annotateHighlightableFields(AllowedSearchFields allowedFields) {
    for (Field field : listOrEmpty(allowedFields.getFields())) {
      HighlightSupport support =
          HighlightFieldClassifier.classify(allowedFields.getEntityType(), field.getName());
      field.setHighlight(support == HighlightSupport.SUPPORTED);
    }
  }

  /** Equivalent to {@link #validateHighlightFields(SearchSettings, SearchSettings)} with no stored settings — every unsupported field counts as newly added. */
  public void validateHighlightFields(SearchSettings searchSettings) {
    validateHighlightFields(searchSettings, null);
  }

  /**
   * Rejects highlight fields the index mapping cannot highlight, but only when the incoming payload
   * introduces them. A value already in {@code storedSettings} is dropped instead.
   *
   * <p>The split exists because rejecting outright would lock an upgraded cluster out of Settings &gt;
   * Search entirely: a highlight field stored before this check existed (a custom property, say —
   * the v1130/v11210 scrubs only remove hardcoded {@code columns.children.*} paths) is round-tripped
   * by the UI on every save, since a disabled toggle does not remove the entry. Every subsequent PUT,
   * even for an unrelated change, would 400 with an error the admin has no way to clear from the UI.
   * Dropping the legacy value self-heals on the next save while still refusing new ones.
   *
   * <p>Deliberately not part of {@link #validateSearchSettings}: that runs inside {@link
   * #mergeSearchSettings}, which {@code SettingsCache} calls at startup, and a cluster carrying a
   * bad value must not be unable to boot.
   */
  public void validateHighlightFields(
      SearchSettings searchSettings, SearchSettings storedSettings) {
    if (searchSettings != null) {
      for (AssetTypeConfiguration assetConfig :
          listOrEmpty(searchSettings.getAssetTypeConfigurations())) {
        validateHighlightFields(
            assetConfig, storedHighlightFields(storedSettings, assetConfig.getAssetType()));
      }
    }
  }

  private Set<String> storedHighlightFields(SearchSettings storedSettings, String assetType) {
    Set<String> result = new HashSet<>();
    if (storedSettings != null) {
      for (AssetTypeConfiguration assetConfig :
          listOrEmpty(storedSettings.getAssetTypeConfigurations())) {
        if (assetConfig.getAssetType() != null
            && assetConfig.getAssetType().equalsIgnoreCase(assetType)) {
          result.addAll(listOrEmpty(assetConfig.getHighlightFields()));
        }
      }
    }
    return result;
  }

  private void validateHighlightFields(
      AssetTypeConfiguration assetConfig, Set<String> alreadyStored) {
    List<String> retained = new ArrayList<>();
    for (String field : listOrEmpty(assetConfig.getHighlightFields())) {
      HighlightSupport support =
          HighlightFieldClassifier.classify(assetConfig.getAssetType(), field);
      if (support == HighlightSupport.SUPPORTED) {
        retained.add(field);
      } else if (alreadyStored.contains(field)) {
        LOG.warn(
            "Dropping stored highlight field '{}' for asset type '{}': {}",
            field,
            assetConfig.getAssetType(),
            support);
      } else {
        throw new SystemSettingsException(
            unsupportedHighlightMessage(field, assetConfig.getAssetType(), support));
      }
    }
    assetConfig.setHighlightFields(retained);
  }

  private String unsupportedHighlightMessage(
      String field, String assetType, HighlightSupport support) {
    String reason =
        support == HighlightSupport.NOT_ANALYZABLE
            ? "is mapped as a flattened field, which has no analyzer and fails the highlight phase"
            : "is not indexed (enabled:false in the index mapping), so it can never be highlighted";
    return String.format(
        "Highlight field '%s' for asset type '%s' %s. Remove it from highlightFields.",
        field, assetType, reason);
  }

  public void validateGlobalSettings(GlobalSettings globalSettings) {
    if (globalSettings != null) {
      if (globalSettings.getMaxAggregateSize() != null) {
        validateRange(
            globalSettings.getMaxAggregateSize(),
            MIN_AGGREGATE_SIZE,
            MAX_AGGREGATE_SIZE,
            "maxAggregateSize");
      }
      if (globalSettings.getMaxResultHits() != null) {
        validateRange(
            globalSettings.getMaxResultHits(), MIN_RESULT_HITS, MAX_RESULT_HITS, "maxResultHits");
      }
      if (globalSettings.getMaxAnalyzedOffset() != null) {
        validateRange(
            globalSettings.getMaxAnalyzedOffset(),
            MIN_ANALYZED_OFFSET,
            MAX_ANALYZED_OFFSET,
            "maxAnalyzedOffset");
      }
      if (globalSettings.getKeywordWeight() != null) {
        validateWeightRange(globalSettings.getKeywordWeight(), "keywordWeight");
      }
      if (globalSettings.getSemanticWeight() != null) {
        validateWeightRange(globalSettings.getSemanticWeight(), "semanticWeight");
      }
      validateHybridWeightsSum(
          globalSettings.getKeywordWeight(), globalSettings.getSemanticWeight());
    }
  }

  private void validateWeightRange(double value, String field) {
    if (value < 0.0 || value > 1.0) {
      throw new SystemSettingsException(String.format("%s must be between 0.0 and 1.0", field));
    }
  }

  private void validateHybridWeightsSum(Double keywordWeight, Double semanticWeight) {
    if (keywordWeight != null && semanticWeight != null) {
      double sum = keywordWeight + semanticWeight;
      if (Math.abs(sum - 1.0) > 0.001) {
        throw new SystemSettingsException(
            String.format(
                "keywordWeight (%.2f) and semanticWeight (%.2f) must sum to 1.0, but got %.2f",
                keywordWeight, semanticWeight, sum));
      }
    }
  }

  private void validateRange(int value, int min, int max, String field) {
    if (value < min || value > max) {
      throw new SystemSettingsException(
          String.format("%s must be between %d and %d", field, min, max));
    }
  }

  /**
   * Merges default search settings with incoming search settings.
   * Certain fields like aggregations and highlightFields are kept from defaults,
   * while user-configurable settings like termBoosts and fieldValueBoosts are taken from incoming settings if present.
   */
  public SearchSettings mergeSearchSettings(
      SearchSettings defaultSearchSettings, SearchSettings incomingSearchSettings) {
    if (defaultSearchSettings == null) {
      throw new SystemSettingsException("Default search settings cannot be null");
    }

    if (incomingSearchSettings == null) {
      return defaultSearchSettings;
    }

    GlobalSettings defaultGlobalSettings = defaultSearchSettings.getGlobalSettings();
    GlobalSettings incomingGlobalSettings = incomingSearchSettings.getGlobalSettings();
    GlobalSettings mergedGlobalSettings = new GlobalSettings();

    // For numeric settings, use incoming if provided, otherwise use default
    mergedGlobalSettings.setMaxAggregateSize(
        incomingGlobalSettings != null && incomingGlobalSettings.getMaxAggregateSize() != null
            ? incomingGlobalSettings.getMaxAggregateSize()
            : defaultGlobalSettings.getMaxAggregateSize());

    mergedGlobalSettings.setMaxResultHits(
        incomingGlobalSettings != null && incomingGlobalSettings.getMaxResultHits() != null
            ? incomingGlobalSettings.getMaxResultHits()
            : defaultGlobalSettings.getMaxResultHits());

    mergedGlobalSettings.setMaxAnalyzedOffset(
        incomingGlobalSettings != null && incomingGlobalSettings.getMaxAnalyzedOffset() != null
            ? incomingGlobalSettings.getMaxAnalyzedOffset()
            : defaultGlobalSettings.getMaxAnalyzedOffset());

    mergedGlobalSettings.setEnableColumnIndexing(
        incomingGlobalSettings != null && incomingGlobalSettings.getEnableColumnIndexing() != null
            ? incomingGlobalSettings.getEnableColumnIndexing()
            : defaultGlobalSettings.getEnableColumnIndexing());

    mergedGlobalSettings.setKeywordWeight(
        incomingGlobalSettings != null && incomingGlobalSettings.getKeywordWeight() != null
            ? incomingGlobalSettings.getKeywordWeight()
            : defaultGlobalSettings.getKeywordWeight());

    mergedGlobalSettings.setSemanticWeight(
        incomingGlobalSettings != null && incomingGlobalSettings.getSemanticWeight() != null
            ? incomingGlobalSettings.getSemanticWeight()
            : defaultGlobalSettings.getSemanticWeight());

    // Keep these settings from default - these are system controlled
    mergedGlobalSettings.setAggregations(defaultGlobalSettings.getAggregations());
    mergedGlobalSettings.setHighlightFields(defaultGlobalSettings.getHighlightFields());

    // Use incoming termBoosts and fieldValueBoosts if provided, otherwise keep defaults
    // These settings are user controlled
    if (incomingGlobalSettings != null) {
      // For TermBoosts
      if (incomingGlobalSettings.getTermBoosts() != null) {
        mergedGlobalSettings.setTermBoosts(new ArrayList<>(incomingGlobalSettings.getTermBoosts()));
      } else {
        mergedGlobalSettings.setTermBoosts(
            defaultGlobalSettings.getTermBoosts() != null
                ? new ArrayList<>(defaultGlobalSettings.getTermBoosts())
                : new ArrayList<>());
      }

      // For FieldValueBoosts
      if (incomingGlobalSettings.getFieldValueBoosts() != null) {
        mergedGlobalSettings.setFieldValueBoosts(
            new ArrayList<>(incomingGlobalSettings.getFieldValueBoosts()));
      } else {
        mergedGlobalSettings.setFieldValueBoosts(
            defaultGlobalSettings.getFieldValueBoosts() != null
                ? new ArrayList<>(defaultGlobalSettings.getFieldValueBoosts())
                : new ArrayList<>());
      }
    } else {
      // If incomingGlobalSettings is null, use defaults
      mergedGlobalSettings.setTermBoosts(
          defaultGlobalSettings.getTermBoosts() != null
              ? new ArrayList<>(defaultGlobalSettings.getTermBoosts())
              : new ArrayList<>());
      mergedGlobalSettings.setFieldValueBoosts(
          defaultGlobalSettings.getFieldValueBoosts() != null
              ? new ArrayList<>(defaultGlobalSettings.getFieldValueBoosts())
              : new ArrayList<>());
    }

    // Set the merged global settings
    incomingSearchSettings.setGlobalSettings(mergedGlobalSettings);

    // A legacy fallback with no ranking used searchFields directly. Read it before filling
    // defaults.
    mergeAssetTypeConfigurations(defaultSearchSettings, incomingSearchSettings);

    // Set default configuration if not provided
    if (incomingSearchSettings.getDefaultConfiguration() == null) {
      incomingSearchSettings.setDefaultConfiguration(
          defaultSearchSettings.getDefaultConfiguration());
    } else if (incomingSearchSettings.getDefaultConfiguration().getRanking() == null
        && defaultSearchSettings.getDefaultConfiguration() != null) {
      incomingSearchSettings
          .getDefaultConfiguration()
          .setRanking(defaultSearchSettings.getDefaultConfiguration().getRanking());
    }

    // IMPORTANT: Always preserve allowedFields from default settings
    // This ensures admins cannot override the allowedFields configuration
    incomingSearchSettings.setAllowedFields(defaultSearchSettings.getAllowedFields());

    // Validate the merged settings before returning
    validateSearchSettings(incomingSearchSettings);

    return incomingSearchSettings;
  }

  /**
   * Merges asset type configurations from default settings into incoming settings
   * ensuring all required asset types are present.
   */
  private void mergeAssetTypeConfigurations(
      SearchSettings defaultSearchSettings, SearchSettings incomingSearchSettings) {
    List<AssetTypeConfiguration> defaultAssetTypes =
        defaultSearchSettings.getAssetTypeConfigurations();
    List<AssetTypeConfiguration> incomingAssetTypes =
        incomingSearchSettings.getAssetTypeConfigurations();

    if (incomingAssetTypes == null) {
      incomingAssetTypes = new ArrayList<>();
      incomingSearchSettings.setAssetTypeConfigurations(incomingAssetTypes);
    }

    if (defaultAssetTypes != null) {
      final ObjectNode overrides =
          registrySearchOverrides(
              defaultSearchSettings.getDefaultConfiguration(),
              incomingSearchSettings.getDefaultConfiguration());
      for (AssetTypeConfiguration defaultConfig : defaultAssetTypes) {
        String assetType = defaultConfig.getAssetType().toLowerCase();
        boolean exists =
            incomingAssetTypes.stream()
                .anyMatch(config -> config.getAssetType().equalsIgnoreCase(assetType));
        if (!exists) {
          incomingAssetTypes.add(initialAssetProfile(defaultConfig, overrides));
        }
      }
    }
  }

  private AssetTypeConfiguration initialAssetProfile(
      final AssetTypeConfiguration seed, final ObjectNode overrides) {
    AssetTypeConfiguration profile = seed;
    if (!overrides.isEmpty() && REGISTRY_ASSET_TYPES.contains(seed.getAssetType())) {
      final ObjectNode merged = JsonUtils.getObjectMapper().valueToTree(seed);
      profile = JsonUtils.convertValue(merged.setAll(overrides), AssetTypeConfiguration.class);
    }
    return profile;
  }

  private ObjectNode registrySearchOverrides(
      final AssetTypeConfiguration shippedFallback, final AssetTypeConfiguration savedFallback) {
    final ObjectNode overrides = JsonUtils.getObjectMapper().createObjectNode();
    if (savedFallback != null
        && shippedFallback != null
        && !savedFallback.equals(shippedFallback)) {
      final JsonNode saved = JsonUtils.valueToTree(savedFallback);
      final JsonNode shipped = JsonUtils.valueToTree(shippedFallback);
      for (String field : SEARCH_PROFILE_FIELDS) {
        if (!Objects.equals(saved.get(field), shipped.get(field))) {
          overrides.set(field, saved.get(field));
        }
      }
      if (savedFallback.getRanking() != null
          && !Objects.equals(saved.get(RANKING), shipped.get(RANKING))) {
        overrides.set(RANKING, saved.get(RANKING));
      }
      if (!overrides.isEmpty()) {
        preserveEffectiveScoring(overrides, savedFallback);
      }
    }
    return overrides;
  }

  private void preserveEffectiveScoring(
      final ObjectNode overrides, final AssetTypeConfiguration fallback) {
    // The fallback used its own ranking stages directly. An absent per-type ranking derives
    // different stages from its searchFields. Pre-ranking catalogs used legacy scoring.
    if (fallback.getRanking() == null) {
      overrides.set(RANKING, JsonUtils.valueToTree(new RankingConfiguration().withEnabled(false)));
    } else if (overrides.has(SEARCH_FIELDS)) {
      overrides.set(RANKING, JsonUtils.valueToTree(fallback.getRanking()));
    }
    // An unset mode on the fallback also has meaning (sum), even if the type seed says multiply.
    overrides.set(SCORE_MODE, JsonUtils.valueToTree(fallback.getScoreMode()));
    overrides.set(BOOST_MODE, JsonUtils.valueToTree(fallback.getBoostMode()));
  }
}
