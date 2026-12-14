/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.resources.settings;

import static org.openmetadata.schema.settings.SettingsType.ALERT_DELIVERY_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.ASSET_CERTIFICATION_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.CUSTOM_UI_THEME_PREFERENCE;
import static org.openmetadata.schema.settings.SettingsType.EMAIL_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.ENTITY_RULES_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.GLOSSARY_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.GLOSSARY_TERM_RELATION_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.LINEAGE_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.LOGIN_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.OPEN_LINEAGE_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.OPEN_METADATA_BASE_URL_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.RBAC_PREFERENCES;
import static org.openmetadata.schema.settings.SettingsType.SEARCH_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.SPARQL_QUERY_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.WORKFLOW_SETTINGS;

import com.cronutils.utils.StringUtils;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.CheckForNull;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.api.configuration.LogoConfiguration;
import org.openmetadata.api.configuration.ThemeConfiguration;
import org.openmetadata.api.configuration.UiThemePreference;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.configuration.LoginConfiguration;
import org.openmetadata.schema.api.lineage.LineageLayer;
import org.openmetadata.schema.api.lineage.LineageSettings;
import org.openmetadata.schema.api.search.AssetTypeConfiguration;
import org.openmetadata.schema.api.search.FieldBoost;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.configuration.AlertDeliverySettings;
import org.openmetadata.schema.configuration.AssetCertificationSettings;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.configuration.ExecutorConfiguration;
import org.openmetadata.schema.configuration.GlossarySettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationType;
import org.openmetadata.schema.configuration.HistoryCleanUpConfiguration;
import org.openmetadata.schema.configuration.OpenLineageSettings;
import org.openmetadata.schema.configuration.RelationCardinality;
import org.openmetadata.schema.configuration.RelationCategory;
import org.openmetadata.schema.configuration.SparqlQuerySettings;
import org.openmetadata.schema.configuration.WorkflowSettings;
import org.openmetadata.schema.email.SmtpSettings;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.VersionUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.config.source.ConfigSources;
import org.openmetadata.service.config.source.DeploymentConfig;
import org.openmetadata.service.config.source.DeploymentConfigReconciler;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.system.SearchSettingsHandler;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.util.EntityUtil;

@Slf4j
public class SettingsCache {
  private static final String VERSION_RESOURCE = "/catalog/VERSION";
  private static volatile boolean initialized = false;

  /**
   * Counts invalidations. Guava ignores invalidate() for a key whose load is still running, so a
   * load that read a setting just before an update committed would cache the old value until it
   * expires. Each cached value records the latest count its load is certain to have seen, and a
   * read reloads a value that a reload on its thread would see past.
   */
  private static final AtomicLong INVALIDATIONS = new AtomicLong();

  private static final int MAX_STALE_RELOADS = 3;

  protected static final LoadingCache<String, LoadedSettings> CACHE =
      CacheBuilder.newBuilder()
          .maximumSize(1000)
          .expireAfterWrite(3, TimeUnit.MINUTES)
          .build(new SettingsLoader());

  /**
   * The invalidation count when this thread's open transaction started. Under MySQL's REPEATABLE
   * READ the transaction reads from a snapshot taken no earlier than that, so a setting it loads can
   * miss an invalidation that ran before the load started. Set by {@link
   * SettingsSnapshotTransactionHandler} for every transaction on the server's Jdbi.
   */
  private static final ThreadLocal<Long> INVALIDATIONS_AT_TRANSACTION_START = new ThreadLocal<>();

  /** A cached setting and the invalidation count its load is certain to have seen. */
  record LoadedSettings(Settings settings, long invalidationsAtLoad) {
    boolean isOlderThanAReloadOnThisThread() {
      return invalidationsAtLoad < invalidationsVisibleToALoad();
    }
  }

  private SettingsCache() {
    // Private constructor for singleton
  }

  /** Seeds missing settings, including those that also live in the deployment configuration. */
  public static void initialize(OpenMetadataApplicationConfig config) {
    initialize(config, true);
  }

  /**
   * Seeds missing settings except those that also live in the deployment configuration. For
   * processes such as CLI jobs, which may not carry the server's environment: storing their copy
   * would reach every running server.
   */
  public static void initializeWithoutDeploymentSettings(OpenMetadataApplicationConfig config) {
    initialize(config, false);
  }

  private static void initialize(
      OpenMetadataApplicationConfig config, boolean seedDeploymentSettings) {
    if (!initialized) {
      initialized = true;
      if (seedDeploymentSettings) {
        seedDeploymentSettings(config);
      }
      createDefaultConfiguration(config);
    }
  }

  /**
   * Stores the deployment value of every setting that also lives in the deployment configuration
   * and is missing from the database, with the snapshot the next start reconciles against.
   */
  private static void seedDeploymentSettings(OpenMetadataApplicationConfig config) {
    DeploymentConfig deployment =
        ConfigSources.deployment().orElseGet(() -> DeploymentConfig.capture(config));
    new DeploymentConfigReconciler(
            Entity.getCollectionDAO().systemDAO(),
            Entity.getSystemRepository(),
            VersionUtils.getOpenMetadataServerVersion(VERSION_RESOURCE).getVersion())
        .seedMissing(deployment);
  }

  private static void createDefaultConfiguration(OpenMetadataApplicationConfig applicationConfig) {
    // Initialise Theme Setting
    Settings storedCustomUiThemeConf =
        Entity.getSystemRepository().getConfigWithKey(CUSTOM_UI_THEME_PREFERENCE.toString());
    if (storedCustomUiThemeConf == null) {
      // Only in case a config doesn't exist in DB we insert it
      Settings setting =
          new Settings()
              .withConfigType(CUSTOM_UI_THEME_PREFERENCE)
              .withConfigValue(
                  new UiThemePreference()
                      .withCustomLogoConfig(
                          new LogoConfiguration()
                              .withCustomLogoUrlPath("")
                              .withCustomFaviconUrlPath("")
                              .withCustomMonogramUrlPath(""))
                      .withCustomTheme(
                          new ThemeConfiguration()
                              .withPrimaryColor("")
                              .withSuccessColor("")
                              .withErrorColor("")
                              .withWarningColor("")
                              .withInfoColor("")));
      Entity.getSystemRepository().createNewSetting(setting);
    }

    // Initialise Login Configuration
    // Initialise Logo Setting
    Settings storedLoginConf =
        Entity.getSystemRepository().getConfigWithKey(LOGIN_CONFIGURATION.toString());
    if (storedLoginConf == null) {
      // Only in case a config doesn't exist in DB we insert it
      Settings setting =
          new Settings()
              .withConfigType(LOGIN_CONFIGURATION)
              .withConfigValue(
                  new LoginConfiguration()
                      .withMaxLoginFailAttempts(3)
                      .withAccessBlockTime(30)
                      .withJwtTokenExpiryTime(3600));
      Entity.getSystemRepository().createNewSetting(setting);
    }

    // Initialise Search Settings
    Settings storedSearchSettings =
        Entity.getSystemRepository().getConfigWithKey(SEARCH_SETTINGS.toString());
    try {
      List<String> jsonDataFiles =
          EntityUtil.getJsonDataResources(".*json/data/settings/searchSettings.json$");
      if (!jsonDataFiles.isEmpty()) {
        String json =
            CommonUtil.getResourceAsStream(
                EntityRepository.class.getClassLoader(), jsonDataFiles.get(0));
        SearchSettings defaultSearchSettings = JsonUtils.readValue(json, SearchSettings.class);
        if (storedSearchSettings == null) {
          Settings setting =
              new Settings().withConfigType(SEARCH_SETTINGS).withConfigValue(defaultSearchSettings);
          Entity.getSystemRepository().createNewSetting(setting);
        } else {
          SearchSettings existingSearchSettings =
              JsonUtils.convertValue(storedSearchSettings.getConfigValue(), SearchSettings.class);
          SearchSettings mergedSettings =
              new SearchSettingsHandler()
                  .mergeSearchSettings(defaultSearchSettings, existingSearchSettings);
          // Only update if merged settings differ from existing settings
          if (!JsonUtils.pojoToJson(mergedSettings)
              .equals(JsonUtils.pojoToJson(existingSearchSettings))) {
            storedSearchSettings.setConfigValue(mergedSettings);
            storeMergedSearchSettings(storedSearchSettings);
          }
        }
      }
    } catch (IOException e) {
      LOG.error("Failed to read default search settings. Message: {}", e.getMessage(), e);
    }

    // Initialise Certification Settings
    Settings certificationSettings =
        Entity.getSystemRepository().getConfigWithKey(ASSET_CERTIFICATION_SETTINGS.toString());
    if (certificationSettings == null) {
      Settings setting =
          new Settings()
              .withConfigType(ASSET_CERTIFICATION_SETTINGS)
              .withConfigValue(
                  new AssetCertificationSettings()
                      .withAllowedClassification("Certification")
                      .withValidityPeriod("P30D"));
      Entity.getSystemRepository().createNewSetting(setting);
    }

    // Initialise Workflow Settings
    Settings workflowSettings =
        Entity.getSystemRepository().getConfigWithKey(WORKFLOW_SETTINGS.toString());
    if (workflowSettings == null) {
      Settings setting =
          new Settings()
              .withConfigType(WORKFLOW_SETTINGS)
              .withConfigValue(
                  new WorkflowSettings()
                      .withExecutorConfiguration(new ExecutorConfiguration())
                      .withHistoryCleanUpConfiguration(new HistoryCleanUpConfiguration()));
      Entity.getSystemRepository().createNewSetting(setting);
    }

    Settings lineageSettings =
        Entity.getSystemRepository().getConfigWithKey(LINEAGE_SETTINGS.toString());
    if (lineageSettings == null) {
      // Only in case a config doesn't exist in DB we insert it
      Settings setting =
          new Settings()
              .withConfigType(LINEAGE_SETTINGS)
              .withConfigValue(
                  new LineageSettings()
                      .withDownstreamDepth(2)
                      .withUpstreamDepth(2)
                      .withLineageLayer(LineageLayer.ENTITY_LINEAGE)
                      .withGraphPerformanceConfig(
                          new org.openmetadata.schema.api.lineage.GraphPerformanceConfig()
                              .withSmallGraphThreshold(5000)
                              .withMediumGraphThreshold(50000)
                              .withMaxInMemoryNodes(100000)
                              .withSmallGraphBatchSize(10000)
                              .withMediumGraphBatchSize(5000)
                              .withLargeGraphBatchSize(1000)
                              .withStreamingBatchSize(500)
                              .withEnableCaching(false)
                              .withCacheTTLSeconds(300)
                              .withMaxCachedGraphs(100)
                              .withEnableProgressTracking(false)
                              .withProgressReportInterval(1000)
                              .withUseScrollForLargeGraphs(true)
                              .withScrollTimeoutMinutes(5)));
      Entity.getSystemRepository().createNewSetting(setting);
    }

    Settings entityRulesSettings =
        Entity.getSystemRepository()
            .getConfigWithKey(SettingsType.ENTITY_RULES_SETTINGS.toString());
    if (entityRulesSettings == null) {
      try {
        List<String> jsonDataFiles =
            EntityUtil.getJsonDataResources(".*json/data/settings/entityRulesSettings.json$");
        if (!jsonDataFiles.isEmpty()) {
          String json =
              CommonUtil.getResourceAsStream(
                  EntityRepository.class.getClassLoader(), jsonDataFiles.get(0));
          Settings setting =
              new Settings()
                  .withConfigType(ENTITY_RULES_SETTINGS)
                  .withConfigValue(JsonUtils.readValue(json, EntityRulesSettings.class));
          Entity.getSystemRepository().createNewSetting(setting);
        }
      } catch (IOException e) {
        LOG.error("Failed to read default Enitty Rules settings. Message: {}", e.getMessage(), e);
      }
    }

    // Initialize OpenLineage Settings
    Settings openLineageSettings =
        Entity.getSystemRepository().getConfigWithKey(OPEN_LINEAGE_SETTINGS.toString());
    if (openLineageSettings == null) {
      Settings setting =
          new Settings()
              .withConfigType(OPEN_LINEAGE_SETTINGS)
              .withConfigValue(
                  new OpenLineageSettings()
                      .withEnabled(true)
                      .withAutoCreateEntities(true)
                      .withDefaultPipelineService("openlineage"));
      Entity.getSystemRepository().createNewSetting(setting);
    }

    if (Entity.getSystemRepository().getConfigWithKey(GLOSSARY_SETTINGS.toString()) == null) {
      Entity.getSystemRepository()
          .createNewSetting(
              new Settings()
                  .withConfigType(GLOSSARY_SETTINGS)
                  .withConfigValue(new GlossarySettings()));
    }

    // Initialize Glossary Term Relation Settings with default relation types
    Settings glossaryTermRelationSettings =
        Entity.getSystemRepository().getConfigWithKey(GLOSSARY_TERM_RELATION_SETTINGS.toString());
    if (glossaryTermRelationSettings == null) {
      List<GlossaryTermRelationType> defaultRelationTypes =
          List.of(
              createRelationType(
                  "relatedTo",
                  "Related To",
                  "General semantic relationship between terms",
                  null,
                  "https://open-metadata.org/ontology/relatedTo",
                  true,
                  false,
                  RelationCategory.ASSOCIATIVE,
                  true,
                  "#1570ef",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "synonym",
                  "Synonym",
                  "Terms that have the same or nearly the same meaning",
                  null,
                  "http://www.w3.org/2004/02/skos/core#exactMatch",
                  true,
                  false,
                  RelationCategory.EQUIVALENCE,
                  true,
                  "#b42318",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "antonym",
                  "Antonym",
                  "Terms that have opposite meanings",
                  null,
                  "https://open-metadata.org/ontology/antonym",
                  true,
                  false,
                  RelationCategory.ASSOCIATIVE,
                  true,
                  "#b54708",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "broader",
                  "Broader",
                  "A more general term (hypernym)",
                  "narrower",
                  "http://www.w3.org/2004/02/skos/core#broader",
                  false,
                  true,
                  RelationCategory.HIERARCHICAL,
                  true,
                  "#067647",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "narrower",
                  "Narrower",
                  "A more specific term (hyponym)",
                  "broader",
                  "http://www.w3.org/2004/02/skos/core#narrower",
                  false,
                  true,
                  RelationCategory.HIERARCHICAL,
                  true,
                  "#4e5ba6",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "partOf",
                  "Part Of",
                  "This term is a part or component of another term",
                  "hasPart",
                  "https://open-metadata.org/ontology/partOf",
                  false,
                  false,
                  RelationCategory.HIERARCHICAL,
                  true,
                  "#026aa2",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "hasPart",
                  "Has Part",
                  "This term has the other term as a part or component",
                  "partOf",
                  "https://open-metadata.org/ontology/hasPart",
                  false,
                  false,
                  RelationCategory.HIERARCHICAL,
                  true,
                  "#155eef",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "calculatedFrom",
                  "Calculated From",
                  "This term/metric is calculated or derived from another term",
                  "usedToCalculate",
                  "https://open-metadata.org/ontology/calculatedFrom",
                  false,
                  false,
                  RelationCategory.ASSOCIATIVE,
                  true,
                  "#6938ef",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "usedToCalculate",
                  "Used To Calculate",
                  "This term is used in the calculation of another term",
                  "calculatedFrom",
                  "https://open-metadata.org/ontology/usedToCalculate",
                  false,
                  false,
                  RelationCategory.ASSOCIATIVE,
                  true,
                  "#ba24d5",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null),
              createRelationType(
                  "seeAlso",
                  "See Also",
                  "Related term that may provide additional context",
                  null,
                  "http://www.w3.org/2000/01/rdf-schema#seeAlso",
                  true,
                  false,
                  RelationCategory.ASSOCIATIVE,
                  true,
                  "#c11574",
                  RelationCardinality.MANY_TO_MANY,
                  null,
                  null));

      Settings setting =
          new Settings()
              .withConfigType(GLOSSARY_TERM_RELATION_SETTINGS)
              .withConfigValue(
                  new GlossaryTermRelationSettings().withRelationTypes(defaultRelationTypes));
      Entity.getSystemRepository().createNewSetting(setting);
    }
    Settings sparqlQuerySettings =
        Entity.getSystemRepository().getConfigWithKey(SPARQL_QUERY_SETTINGS.toString());
    if (sparqlQuerySettings == null) {
      try {
        List<String> jsonDataFiles =
            EntityUtil.getJsonDataResources(".*json/data/settings/sparqlQuerySettings.json$");
        if (!jsonDataFiles.isEmpty()) {
          String json =
              CommonUtil.getResourceAsStream(
                  EntityRepository.class.getClassLoader(), jsonDataFiles.get(0));
          Settings setting =
              new Settings()
                  .withConfigType(SPARQL_QUERY_SETTINGS)
                  .withConfigValue(JsonUtils.readValue(json, SparqlQuerySettings.class));
          Entity.getSystemRepository().createNewSetting(setting);
        }
      } catch (IOException e) {
        LOG.error("Failed to read default SPARQL query settings", e);
      }
    }
    if (Entity.getSystemRepository().getConfigWithKey(RBAC_PREFERENCES.value()) == null) {
      Entity.getSystemRepository()
          .createNewSetting(
              new Settings()
                  .withConfigType(RBAC_PREFERENCES)
                  .withConfigValue(PolicyEnforcement.defaults()));
    }
  }

  private static GlossaryTermRelationType createRelationType(
      String name,
      String displayName,
      String description,
      String inverseRelation,
      String rdfPredicate,
      boolean isSymmetric,
      boolean isTransitive,
      RelationCategory category,
      boolean isSystemDefined,
      String color,
      RelationCardinality cardinality,
      Integer sourceMax,
      Integer targetMax) {
    return new GlossaryTermRelationType()
        .withName(name)
        .withDisplayName(displayName)
        .withDescription(description)
        .withInverseRelation(inverseRelation)
        .withRdfPredicate(java.net.URI.create(rdfPredicate))
        .withIsSymmetric(isSymmetric)
        .withIsTransitive(isTransitive)
        .withCategory(category)
        .withIsSystemDefined(isSystemDefined)
        .withColor(color)
        .withCardinality(cardinality)
        .withSourceMax(sourceMax)
        .withTargetMax(targetMax);
  }

  public static <T> T getSetting(SettingsType settingName, Class<T> clazz) {
    try {
      Object configValue = currentSettings(settingName.toString()).getConfigValue();
      return JsonUtils.convertValue(configValue, clazz);
    } catch (Exception ex) {
      LOG.error("Failed to fetch Settings . Setting {}", settingName, ex);
      throw new EntityNotFoundException("Setting not found");
    }
  }

  public static <T> T getSettingOrDefault(
      SettingsType settingName, T defaultValue, Class<T> clazz) {
    T result = defaultValue;
    try {
      Object configValue = currentSettings(settingName.toString()).getConfigValue();
      result = JsonUtils.convertValue(configValue, clazz);
    } catch (CacheLoader.InvalidCacheLoadException ex) {
      // The loader returns null for a setting that was never configured. Serving the caller's
      // default is what this method exists for, so it is not a failure.
      LOG.debug("Setting {} is not configured, using the supplied default", settingName);
    } catch (Exception ex) {
      LOG.error("Failed to fetch Settings . Setting {}", settingName, ex);
    }
    return result;
  }

  /** How fast alerts may send to one target, by channel type; defaults until an admin sets them. */
  public static AlertDeliverySettings alertDeliverySettings() {
    return getSettingOrDefault(
        ALERT_DELIVERY_SETTINGS, AlertDeliveryDefaults.settings(), AlertDeliverySettings.class);
  }

  public static boolean isGlossaryTagPropagationEnabled() {
    GlossarySettings settings =
        getSettingOrDefault(GLOSSARY_SETTINGS, new GlossarySettings(), GlossarySettings.class);
    return settings == null || !Boolean.FALSE.equals(settings.getEnableTagPropagation());
  }

  /** A transaction body, which may throw what the transaction callback it runs throws. */
  @FunctionalInterface
  public interface TransactionBody<R, X extends Exception> {
    R run() throws X;
  }

  /**
   * Runs a transaction that starts now, so the settings it loads are stamped with the
   * invalidations its snapshot is certain to include. A transaction opened inside another on a
   * separate handle keeps the enclosing start: the loader's DAO reads through the handle bound to
   * the thread, which is the enclosing one, so its older snapshot is what a load sees.
   */
  public static <R, X extends Exception> R inTransaction(TransactionBody<R, X> transaction)
      throws X {
    Long enclosingStart = INVALIDATIONS_AT_TRANSACTION_START.get();
    long invalidations = INVALIDATIONS.get();
    INVALIDATIONS_AT_TRANSACTION_START.set(
        enclosingStart == null ? invalidations : Math.min(enclosingStart, invalidations));
    try {
      return transaction.run();
    } finally {
      restoreTransactionStart(enclosingStart);
    }
  }

  private static void restoreTransactionStart(Long enclosingStart) {
    if (enclosingStart == null) {
      INVALIDATIONS_AT_TRANSACTION_START.remove();
    } else {
      INVALIDATIONS_AT_TRANSACTION_START.set(enclosingStart);
    }
  }

  private static long invalidationsVisibleToALoad() {
    long invalidations = INVALIDATIONS.get();
    Long atTransactionStart = INVALIDATIONS_AT_TRANSACTION_START.get();
    return atTransactionStart == null ? invalidations : Math.min(atTransactionStart, invalidations);
  }

  private static Settings currentSettings(String settingsName) throws ExecutionException {
    LoadedSettings loaded = CACHE.get(settingsName);
    for (int reload = 0;
        reload < MAX_STALE_RELOADS && loaded.isOlderThanAReloadOnThisThread();
        reload++) {
      CACHE.invalidate(settingsName);
      loaded = CACHE.get(settingsName);
    }
    return loaded.settings();
  }

  public static void cleanUp() {
    INVALIDATIONS.incrementAndGet();
    CACHE.invalidateAll();
    initialized = false;
  }

  public static void invalidateSettings(String settingsName) {
    try {
      INVALIDATIONS.incrementAndGet();
      CACHE.invalidate(settingsName);
      // If search settings are being invalidated, also invalidate the values derived from them
      if (SEARCH_SETTINGS.toString().equals(settingsName)) {
        CACHE.invalidate(SEARCH_SETTINGS_AGGREGATED_FIELDS);
        CACHE.invalidate(SEARCH_SETTINGS_COLUMN_INDEXING);
      }
      if (GLOSSARY_SETTINGS.value().equals(settingsName)) {
        var tagCache = CacheBundle.getCachedTagUsageDao();
        if (tagCache != null) {
          tagCache.invalidateAll();
        }
      }
    } catch (Exception ex) {
      LOG.error("Failed to invalidate cache for settings {}", settingsName, ex);
    }
  }

  private static SmtpSettings getDefaultSmtpSettings() {
    return new SmtpSettings()
        .withPassword(StringUtils.EMPTY)
        .withEmailingEntity("OpenMetadata")
        .withSupportUrl("https://slack.open-metadata.org")
        .withEnableSmtpServer(Boolean.FALSE)
        .withTransportationStrategy(SmtpSettings.TransportationStrategy.SMTP_TLS)
        .withTemplates(SmtpSettings.Templates.OPENMETADATA);
  }

  @SuppressWarnings("unchecked")
  public static Map<String, Float> getAggregatedSearchFields() {
    try {
      Settings aggregatedFields = currentSettings(SEARCH_SETTINGS_AGGREGATED_FIELDS);
      return (Map<String, Float>) aggregatedFields.getConfigValue();
    } catch (Exception ex) {
      LOG.error("Failed to fetch aggregated search fields", ex);
      // Return default fields as fallback
      return SearchIndex.getDefaultFields();
    }
  }

  private static Settings computeAggregatedSearchFields() {
    Map<String, Float> fields = new HashMap<>(SearchIndex.getDefaultFields());

    try {
      SearchSettings searchSettings = getSetting(SEARCH_SETTINGS, SearchSettings.class);
      if (searchSettings != null && searchSettings.getAssetTypeConfigurations() != null) {
        SearchRepository searchRepository = Entity.getSearchRepository();

        for (AssetTypeConfiguration assetConfig : searchSettings.getAssetTypeConfigurations()) {
          String entityType = assetConfig.getAssetType();

          // Check if this entity type's index has dataAsset as a parent alias
          IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);
          if (indexMapping != null
              && indexMapping.getParentAliases() != null
              && indexMapping.getParentAliases().contains("dataAsset")) {
            // Add fields from this asset type
            if (assetConfig.getSearchFields() != null) {
              for (FieldBoost fieldBoost : assetConfig.getSearchFields()) {
                fields.put(fieldBoost.getField(), fieldBoost.getBoost().floatValue());
              }
            }
          }
        }
      }
    } catch (Exception ex) {
      LOG.error("Error computing aggregated search fields", ex);
    }

    // Create a dummy Settings object to store in cache
    return new Settings()
        .withConfigType(SettingsType.SEARCH_SETTINGS)
        .withConfigValue(Collections.unmodifiableMap(fields));
  }

  /**
   * Whether table columns get their own documents in the column search index. Every table write
   * asks, so the flag is cached on its own instead of copying all of SearchSettings per call.
   */
  public static boolean isColumnIndexingEnabled() {
    try {
      return (Boolean) currentSettings(SEARCH_SETTINGS_COLUMN_INDEXING).getConfigValue();
    } catch (ExecutionException | UncheckedExecutionException ex) {
      LOG.warn("Failed to read the column indexing flag, treating it as enabled", ex);
      return true;
    }
  }

  /** A missing flag means enabled: installs that predate the setting always indexed columns. */
  public static boolean isColumnIndexingEnabled(SearchSettings searchSettings) {
    GlobalSettings globalSettings =
        searchSettings == null ? null : searchSettings.getGlobalSettings();
    return globalSettings == null
        || !Boolean.FALSE.equals(globalSettings.getEnableColumnIndexing());
  }

  private static Settings computeColumnIndexingEnabled() {
    SearchSettings searchSettings =
        getSettingOrDefault(SEARCH_SETTINGS, null, SearchSettings.class);
    return new Settings()
        .withConfigType(SEARCH_SETTINGS)
        .withConfigValue(isColumnIndexingEnabled(searchSettings));
  }

  // Special key for caching aggregated search fields
  public static final String SEARCH_SETTINGS_AGGREGATED_FIELDS =
      "SEARCH_SETTINGS_AGGREGATED_FIELDS";

  // Special key for caching the column indexing flag
  public static final String SEARCH_SETTINGS_COLUMN_INDEXING = "SEARCH_SETTINGS_COLUMN_INDEXING";

  static class SettingsLoader extends CacheLoader<String, LoadedSettings> {
    /** A null result reaches callers as InvalidCacheLoadException, meaning the setting is unset. */
    @Override
    public @NonNull LoadedSettings load(@CheckForNull String settingsName) {
      long invalidationsAtLoad = invalidationsVisibleToALoad();
      Settings fetchedSettings = fetch(settingsName);
      return fetchedSettings == null
          ? null
          : new LoadedSettings(fetchedSettings, invalidationsAtLoad);
    }

    private Settings fetch(String settingsName) {
      Settings fetchedSettings;

      // Handle special case for aggregated fields
      if (SEARCH_SETTINGS_AGGREGATED_FIELDS.equals(settingsName)) {
        return computeAggregatedSearchFields();
      }
      if (SEARCH_SETTINGS_COLUMN_INDEXING.equals(settingsName)) {
        return computeColumnIndexingEnabled();
      }

      switch (SettingsType.fromValue(settingsName)) {
        case EMAIL_CONFIGURATION -> {
          fetchedSettings = Entity.getSystemRepository().getEmailConfigInternal();
          if (fetchedSettings == null) {
            return new Settings()
                .withConfigType(EMAIL_CONFIGURATION)
                .withConfigValue(getDefaultSmtpSettings());
          }
          LOG.info("Loaded Email Setting");
        }
        case OPEN_METADATA_BASE_URL_CONFIGURATION -> fetchedSettings =
            Entity.getSystemRepository().getOMBaseUrlConfigInternal();
        case SLACK_APP_CONFIGURATION -> {
          // Only if available
          fetchedSettings = Entity.getSystemRepository().getSlackApplicationConfigInternal();
          LOG.info("Loaded Slack Application Configuration");
        }
        case SLACK_BOT -> {
          // Only if available
          fetchedSettings = Entity.getSystemRepository().getSlackbotConfigInternal();
          LOG.info("Loaded Slack Bot Configuration");
        }
        case SLACK_INSTALLER -> {
          // Only if available
          fetchedSettings = Entity.getSystemRepository().getSlackInstallerConfigInternal();
          LOG.info("Loaded Slack Installer Configuration");
        }
        case SLACK_STATE -> {
          // Only if available
          fetchedSettings = Entity.getSystemRepository().getSlackStateConfigInternal();
          LOG.info("Loaded Slack state Configuration");
        }
        case SEARCH_SETTINGS -> {
          fetchedSettings = Entity.getSystemRepository().getConfigWithKey(settingsName);
          // Absent until SettingsCache.initialize seeds it on a fresh install, but startup reads
          // the column indexing flag before that.
          if (fetchedSettings != null) {
            LOG.info("Loaded Setting {}", fetchedSettings.getConfigType());
          }
          // When SEARCH_SETTINGS are loaded, invalidate the values derived from them
          CACHE.invalidate(SEARCH_SETTINGS_AGGREGATED_FIELDS);
          CACHE.invalidate(SEARCH_SETTINGS_COLUMN_INDEXING);
        }
        default -> {
          fetchedSettings = Entity.getSystemRepository().getConfigWithKey(settingsName);
          if (fetchedSettings != null) {
            LOG.info("Loaded Setting {}", fetchedSettings.getConfigType());
          }
        }
      }
      return fetchedSettings;
    }
  }

  /**
   * Stores the search settings merged with the defaults. A failed write keeps the stored settings,
   * which the server starts with, rather than stopping the start.
   */
  private static void storeMergedSearchSettings(final Settings merged) {
    try {
      Entity.getSystemRepository().createOrUpdate(merged);
    } catch (CustomExceptionMessage notStored) {
      LOG.error(
          "Could not store the search settings merged with the defaults; keeping the stored ones",
          notStored);
    }
  }
}
