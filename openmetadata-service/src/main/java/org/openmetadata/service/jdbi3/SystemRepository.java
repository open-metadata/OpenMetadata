package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.EventType.ENTITY_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.service.apps.bundles.insights.DataInsightsApp.getDataStreamName;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import com.macasaet.fernet.TokenValidationException;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.SearchResult;
import com.unboundid.ldap.sdk.SearchScope;
import com.unboundid.util.ssl.SSLUtil;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.api.configuration.UiThemePreference;
import org.openmetadata.catalog.security.client.SamlSSOClientConfig;
import org.openmetadata.catalog.type.SamlSecurityConfig;
import org.openmetadata.schema.api.configuration.LogStorageConfiguration;
import org.openmetadata.schema.api.configuration.OpenMetadataBaseUrlConfiguration;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.security.ClientType;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.auth.LdapConfiguration;
import org.openmetadata.schema.configuration.AssetCertificationSettings;
import org.openmetadata.schema.configuration.ContextHealthSettings;
import org.openmetadata.schema.configuration.ExecutorConfiguration;
import org.openmetadata.schema.configuration.GlossarySettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.configuration.HistoryCleanUpConfiguration;
import org.openmetadata.schema.configuration.LLMConfiguration;
import org.openmetadata.schema.configuration.LLMEmbeddingsConfig;
import org.openmetadata.schema.configuration.LLMGoogleConfig;
import org.openmetadata.schema.configuration.LLMOpenAIConfig;
import org.openmetadata.schema.configuration.LLMProvider;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.configuration.WorkflowSettings;
import org.openmetadata.schema.email.SmtpSettings;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.security.credentials.AWSBaseConfig;
import org.openmetadata.schema.security.scim.ScimConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.slackApp.SlackAppConfiguration;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.system.FieldError;
import org.openmetadata.schema.system.SecurityValidationResponse;
import org.openmetadata.schema.system.StepValidation;
import org.openmetadata.schema.system.ValidationResponse;
import org.openmetadata.schema.util.EntitiesCount;
import org.openmetadata.schema.util.ServicesCount;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.bundles.searchIndex.OrphanedIndexCleaner;
import org.openmetadata.service.attachments.AssetService;
import org.openmetadata.service.attachments.AssetServiceFactory;
import org.openmetadata.service.attachments.NoOpAssetService;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.config.ObjectStorageConfiguration;
import org.openmetadata.service.config.source.ConfigSources;
import org.openmetadata.service.config.source.DeploymentSettingPreparer;
import org.openmetadata.service.config.source.DualSourceSetting;
import org.openmetadata.service.config.source.PatchedPaths;
import org.openmetadata.service.config.source.SchemaDefaults;
import org.openmetadata.service.config.source.SettingsChangeAnnouncer;
import org.openmetadata.service.config.source.SettingsChangeWatcher;
import org.openmetadata.service.config.source.SettingsSecrets;
import org.openmetadata.service.config.source.SettingsWriteGuard;
import org.openmetadata.service.config.source.StoredSettingChanges;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.SettingsManagedByEnvironmentException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.StoredSettingJson;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO.SecuritySettingsUpdate;
import org.openmetadata.service.llm.LLMClientHolder;
import org.openmetadata.service.logstorage.LogStorageFactory;
import org.openmetadata.service.logstorage.LogStorageInterface;
import org.openmetadata.service.migration.MigrationValidationClient;
import org.openmetadata.service.monitoring.ServicesStatusJobHandler;
import org.openmetadata.service.rdf.KnowledgeGraphAccess;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.resources.settings.SettingsHooks;
import org.openmetadata.service.search.IndexMappingVersionTracker;
import org.openmetadata.service.search.IndexMappingVersionTracker.MappingDriftState;
import org.openmetadata.service.search.SearchHealthStatus;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.client.OpenAIEmbeddingClient;
import org.openmetadata.service.search.vector.client.VertexAIEmbeddingClient;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.AuthenticationCodeFlowHandler;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.BotTokenCheck;
import org.openmetadata.service.security.BotTokenCheck.UnusableBot;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.TokenValidityResolver;
import org.openmetadata.service.security.auth.ActiveProviderValidator;
import org.openmetadata.service.security.auth.LdapDirectoryValidation;
import org.openmetadata.service.security.auth.LoginAttemptCache;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.auth.validator.Auth0Validator;
import org.openmetadata.service.security.auth.validator.AzureAuthValidator;
import org.openmetadata.service.security.auth.validator.CognitoAuthValidator;
import org.openmetadata.service.security.auth.validator.CustomOidcValidator;
import org.openmetadata.service.security.auth.validator.GoogleAuthValidator;
import org.openmetadata.service.security.auth.validator.OidcDiscoveryValidator;
import org.openmetadata.service.security.auth.validator.OktaAuthValidator;
import org.openmetadata.service.security.auth.validator.SamlIdpCertificateGate;
import org.openmetadata.service.security.auth.validator.SamlValidator;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.jwt.JwtSigningKey;
import org.openmetadata.service.seeding.EssentialSeedReport;
import org.openmetadata.service.seeding.EssentialSeeds;
import org.openmetadata.service.seeding.EssentialSeedsStatus;
import org.openmetadata.service.seeding.RequiredSeedRows;
import org.openmetadata.service.seeding.RequiredSeedRows.SeedTable;
import org.openmetadata.service.util.DomainLineageRecovery;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.GlossaryTermRelationSettingsUtil;
import org.openmetadata.service.util.LdapUtil;
import org.openmetadata.service.util.OpenMetadataBaseUrlValidator;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.ValidationErrorBuilder;
import org.openmetadata.service.util.ValidationErrorBuilder.FieldPaths;

@Slf4j
@Repository
public class SystemRepository implements DeploymentSettingPreparer {
  private static final String FAILED_TO_UPDATE_SETTINGS = "Failed to Update Settings {}";
  private static final String AUTHENTICATION_ROOT = "/authenticationConfiguration";
  private static final String AUTHORIZER_ROOT = "/authorizerConfiguration";
  private static final String GLOSSARY_TERM_RELATION_SETTINGS_CHANGED =
      "Glossary term relation settings changed while the JSON Patch was being applied";
  private static final String INVALID_GLOSSARY_TERM_RELATION_SETTINGS_PATCH =
      "Invalid JSON Patch for glossary term relation settings";
  public static final String INTERNAL_SERVER_ERROR_WITH_REASON = "Internal Server Error. Reason :";
  private static final String VECTOR_EMBEDDING_INDEX_KEY = "vectorEmbedding";
  private static final String REINDEX_STATUS_VALIDATION_KEY = "Search Reindex Status";
  private static final String SYSTEM_BOTS_VALIDATION_KEY = "System Bots";
  private static final String LLM_PROVIDER_VALIDATION_KEY = "LLM Provider";
  private static final String DOMAIN_LINEAGE_VALIDATION_KEY = "Domain Lineage";
  private static final String DOMAIN_LINEAGE_DESCRIPTION =
      "Domain lineage edges count the lineage between the assets of each pair of domains";
  static final String KNOWLEDGE_GRAPH_POLICY_FILTER_VALIDATION_KEY =
      "Knowledge Graph Policy Filter";
  private static final String LLM_PROVIDER_DESCRIPTION =
      "LLM Provider is used to power Context Center memory extraction and Ontology AI";
  private static final Set<String> SYSTEM_BOT_TYPES = Set.of(Entity.BOT, Entity.USER);
  private static final String UNUSABLE_TOKEN_LINE = "Token not usable: bot %s (%s)";
  private static final String LDAP_VALIDATION_KEY = "LDAP";
  private static final String ENCRYPTION_KEY_VALIDATION_KEY = "Encryption Key";
  private static final String SIGNING_KEY_VALIDATION_KEY = "Signing Key";
  private static final String OWN_ENCRYPTION_KEY_MESSAGE =
      "Stored secrets are encrypted with a Fernet key of this deployment's own.";
  private static final String PUBLIC_KEY_URLS_PATH = "/publicKeyUrls";
  private static final String PATCH_OPERATION = "op";
  private static final String PATCH_PATH = "path";
  private static final String PATCH_VALUE = "value";
  private static final String REMOVE_OPERATION = "remove";
  private static final Set<String> PROVIDER_SETTING_OPERATIONS = Set.of("add", "replace");
  private static final String PROVIDER_PATCH_PATH = "/authenticationConfiguration/provider";
  private static final String SAML_PROVIDER = AuthProvider.SAML.value();
  private static final String CLIENT_TYPE_FIELD = "clientType";
  private static final String OIDC_CONFIGURATION_FIELD = "oidcConfiguration";
  private static final String SAML_CONFIGURATION_FIELD = "samlConfiguration";
  private final SystemDAO dao;
  private final MigrationValidationClient migrationValidationClient;
  private final BotTokenCheck botTokenCheck = BotTokenCheck.forSystemBots();
  private volatile StatusJwtFilter statusJwtFilter;

  /** The health check's JWT filter and the security configuration it was built from. */
  private record StatusJwtFilter(
      AuthenticationConfiguration authentication,
      AuthorizerConfiguration authorizer,
      JwtFilter filter) {}

  private enum ValidationStepDescription {
    DATABASE("Validate that we can properly run a query against the configured database."),
    SEARCH("Validate that the search client is available."),
    PIPELINE_SERVICE_CLIENT("Validate that the pipeline service client is available."),
    JWT_TOKEN("Validate that the ingestion-bot JWT token can be properly decoded."),
    MIGRATION("Validate that all the necessary migrations have been properly executed."),
    LDAP("Validate that the login LDAP directory is reachable and accepts the lookup account."),
    ENCRYPTION_KEY(
        "Validate that stored secrets are encrypted with a key of this deployment's own, not the"
            + " default shipped with OpenMetadata."),
    SIGNING_KEY(
        "Validate that JWT tokens are signed with a key of this deployment's own, not the default"
            + " shipped with OpenMetadata."),
    SEARCH_REINDEX(
        "Validate that every deployed search index was built from the current index mapping "
            + "(i.e. no reindex is pending)."),
    SYSTEM_BOTS(
        "Validate that the built-in system bots exist, were created without errors, and their"
            + " tokens can be decrypted and validated.");

    public final String key;

    ValidationStepDescription(String param) {
      this.key = param;
    }
  }

  private static final String INDEX_NAME = "table_search_index";

  /**
   * Login switches that no validation check reads, so changing only these cannot make a security
   * configuration fail validation. Add a setting here only if no check reads it.
   */
  private static final Set<String> UNCHECKED_LOGIN_SWITCHES =
      Set.of("enableSelfSignup", "enableAutoRedirect", "forceSecureSessionCookie");

  public SystemRepository() {
    this.dao = Entity.getCollectionDAO().systemDAO();
    Entity.setSystemRepository(this);
    migrationValidationClient = MigrationValidationClient.getInstance();
  }

  public EntitiesCount getAllEntitiesCount(ListFilter filter) {
    return dao.getAggregatedEntitiesCount(filter.getCondition());
  }

  public ServicesCount getAllServicesCount(ListFilter filter) {
    return dao.getAggregatedServicesCount(filter.getCondition());
  }

  /** Lists every stored setting that can be read; one unreadable row does not hide the others. */
  public ResultList<Settings> listAllConfigs() {
    List<Settings> settingsList = new ArrayList<>();
    for (StoredSettingJson row : dao.getAllConfigJson()) {
      Settings settings = readableSettings(row.configType(), row.json());
      if (settings != null) {
        settingsList.add(settings);
      }
    }
    return new ResultList<>(settingsList, null, null, settingsList.size());
  }

  /** The stored setting, or null when it is not stored or no longer matches its schema. */
  private static Settings readableSettings(final String configType, final String json) {
    Settings settings = null;
    try {
      settings =
          json == null
              ? null
              : CollectionDAO.SettingsRowMapper.getSettings(
                  SettingsType.fromValue(configType), json);
    } catch (JsonParsingException | IllegalArgumentException ex) {
      LOG.error("Skipping stored setting {} that does not match its schema", configType, ex);
    }
    return settings;
  }

  public Settings getConfigWithKey(String key) {
    try {
      Settings fetchedSettings = dao.getConfigWithKey(key);
      if (fetchedSettings == null) {
        return null;
      }
      return prepareFetchedSettings(fetchedSettings);
    } catch (Exception ex) {
      LOG.error("Error while trying fetch Settings ", ex);
    }
    return null;
  }

  public boolean hasRequiredSeedRows(RequiredSeedRows requiredSeedRows) {
    if (requiredSeedRows.expectedCount() == 0) {
      return false;
    }
    long actualCount =
        dao.countRequiredSeedData(
            requiredSeedRows.bindableIdentities(SeedTable.TYPE),
            requiredSeedRows.bindableIdentities(SeedTable.POLICY),
            requiredSeedRows.bindableIdentities(SeedTable.ROLE),
            requiredSeedRows.bindableIdentities(SeedTable.TASK_FORM_SCHEMA),
            requiredSeedRows.bindableIdentities(SeedTable.DOCUMENT),
            requiredSeedRows.bindableIdentities(SeedTable.WORKFLOW_DEFINITION),
            requiredSeedRows.bindableIdentities(SeedTable.EVENT_SUBSCRIPTION),
            requiredSeedRows.bindableIdentities(SeedTable.NOTIFICATION_TEMPLATE),
            requiredSeedRows.bindableIdentities(SeedTable.LEARNING_RESOURCE),
            requiredSeedRows.bindableIdentities(SeedTable.TEST_DEFINITION),
            requiredSeedRows.bindableIdentities(SeedTable.TEST_CONNECTION_DEFINITION),
            requiredSeedRows.bindableIdentities(SeedTable.WEB_ANALYTIC_EVENT),
            requiredSeedRows.bindableIdentities(SeedTable.DATA_INSIGHT_CHART),
            requiredSeedRows.bindableIdentities(SeedTable.DATA_INSIGHT_CUSTOM_CHART),
            requiredSeedRows.bindableIdentities(SeedTable.BOT),
            requiredSeedRows.bindableIdentities(SeedTable.CLASSIFICATION),
            requiredSeedRows.bindableIdentities(SeedTable.TAG),
            requiredSeedRows.bindableIdentities(SeedTable.GLOSSARY),
            requiredSeedRows.bindableIdentities(SeedTable.GLOSSARY_TERM),
            requiredSeedRows.bindableIdentities(SeedTable.AI_GOVERNANCE_POLICY),
            requiredSeedRows.bindableIdentities(SeedTable.AI_GOVERNANCE_FRAMEWORK),
            requiredSeedRows.bindableIdentities(SeedTable.AI_FRAMEWORK_CONTROL));
    return actualCount == requiredSeedRows.expectedCount();
  }

  private Settings prepareFetchedSettings(Settings fetchedSettings) {
    if (fetchedSettings.getConfigType() == SettingsType.EMAIL_CONFIGURATION) {
      SmtpSettings emailConfig =
          JsonUtils.convertValue(fetchedSettings.getConfigValue(), SmtpSettings.class);
      if (!nullOrEmpty(emailConfig.getPassword())) {
        emailConfig.setPassword(PasswordEntityMasker.PASSWORD_MASK);
      }
      fetchedSettings.setConfigValue(emailConfig);
    }

    // Apply LDAP default values to prevent JSON PATCH errors when updating fields that were
    // previously null
    if (fetchedSettings.getConfigType() == SettingsType.AUTHENTICATION_CONFIGURATION
        && fetchedSettings.getConfigValue() != null) {
      AuthenticationConfiguration authConfig =
          decryptedAuthentication((AuthenticationConfiguration) fetchedSettings.getConfigValue());
      if (authConfig.getLdapConfiguration() != null) {
        ensureLdapConfigDefaultValues(authConfig.getLdapConfiguration());
      }
      fetchedSettings.setConfigValue(authConfig);
    }

    return fetchedSettings;
  }

  /**
   * The stored security configuration, read fresh from the database rather than from this server's
   * memory, which may be behind a change made on another server; null when a row is missing.
   */
  public StoredSecurityConfiguration getStoredSecurityConfiguration() {
    String authenticationJson =
        dao.getConfigJsonWithKey(SettingsType.AUTHENTICATION_CONFIGURATION.value());
    String authorizerJson = dao.getConfigJsonWithKey(SettingsType.AUTHORIZER_CONFIGURATION.value());
    StoredSecurityConfiguration stored = null;
    if (authenticationJson != null && authorizerJson != null) {
      AuthenticationConfiguration authentication =
          decryptedAuthentication(
              JsonUtils.readValue(authenticationJson, AuthenticationConfiguration.class));
      if (authentication.getLdapConfiguration() != null) {
        ensureLdapConfigDefaultValues(authentication.getLdapConfiguration());
      }
      SecurityConfiguration configuration =
          new SecurityConfiguration()
              .withAuthenticationConfiguration(authentication)
              .withAuthorizerConfiguration(
                  JsonUtils.readValue(authorizerJson, AuthorizerConfiguration.class));
      stored = new StoredSecurityConfiguration(configuration, authenticationJson, authorizerJson);
    }
    return stored;
  }

  /**
   * Writes both security settings unless one changed since {@code stored} was read, which fails
   * with a 412 instead of silently undoing that change. Returns what is stored now, for a later
   * write that must not undo a change made in between either.
   */
  public StoredSecurityConfiguration updateSecurityConfigurationIfCurrent(
      SecurityConfiguration updated, StoredSecurityConfiguration stored) {
    return updateSecurityConfigurationIfCurrent(updated, stored, PatchedPaths.NONE);
  }

  /**
   * Like {@link #updateSecurityConfigurationIfCurrent(SecurityConfiguration,
   * StoredSecurityConfiguration)}, storing only the fields that change and those {@code paths}
   * sets, and leaving out those it removes; the pointers are into the security configuration.
   */
  public StoredSecurityConfiguration updateSecurityConfigurationIfCurrent(
      SecurityConfiguration updated, StoredSecurityConfiguration stored, PatchedPaths paths) {
    Settings authentication =
        new Settings()
            .withConfigType(SettingsType.AUTHENTICATION_CONFIGURATION)
            .withConfigValue(updated.getAuthenticationConfiguration());
    Settings authorizer =
        new Settings()
            .withConfigType(SettingsType.AUTHORIZER_CONFIGURATION)
            .withConfigValue(updated.getAuthorizerConfiguration());
    assertDeploymentFieldsUnchanged(authentication);
    assertDeploymentFieldsUnchanged(authorizer);
    SecuritySettingsUpdate authenticationUpdate =
        securityUpdate(
            authentication, stored.authenticationJson(), paths.under(AUTHENTICATION_ROOT));
    SecuritySettingsUpdate authorizerUpdate =
        securityUpdate(authorizer, stored.authorizerJson(), paths.under(AUTHORIZER_ROOT));
    dao.updateSecuritySettingsIfCurrent(authenticationUpdate, authorizerUpdate);
    settingUpdated(SettingsType.AUTHENTICATION_CONFIGURATION);
    settingUpdated(SettingsType.AUTHORIZER_CONFIGURATION);
    return new StoredSecurityConfiguration(
        updated, authenticationUpdate.updatedJson(), authorizerUpdate.updatedJson());
  }

  /**
   * Puts back {@code restored}, the rows a save read before it wrote {@code written}, while both
   * rows still hold what that save wrote; a 412 when another save replaced them meanwhile. The rows
   * go back as they were read, without the write step: they passed it when they were stored, and
   * checking them again against the save being undone would refuse what was accepted, such as an
   * IdP certificate that has expired since.
   * ADR:2026-11-12-a-security-configuration-save-applies-in-full-or-is-refused
   */
  public void restoreSecurityConfigurationIfCurrent(
      final StoredSecurityConfiguration restored, final StoredSecurityConfiguration written) {
    dao.updateSecuritySettingsIfCurrent(
        new SecuritySettingsUpdate(
            SettingsType.AUTHENTICATION_CONFIGURATION.value(),
            written.authenticationJson(),
            restored.authenticationJson()),
        new SecuritySettingsUpdate(
            SettingsType.AUTHORIZER_CONFIGURATION.value(),
            written.authorizerJson(),
            restored.authorizerJson()));
    settingUpdated(SettingsType.AUTHENTICATION_CONFIGURATION);
    settingUpdated(SettingsType.AUTHORIZER_CONFIGURATION);
  }

  /**
   * Writes both security settings whatever the rows hold, for when one is missing and there is
   * nothing to compare with, and returns what is stored now. A failed write is thrown, never
   * answered with a response the caller could ignore.
   */
  public StoredSecurityConfiguration storeSecurityConfiguration(
      SecurityConfiguration configuration) {
    Settings authentication =
        new Settings()
            .withConfigType(SettingsType.AUTHENTICATION_CONFIGURATION)
            .withConfigValue(configuration.getAuthenticationConfiguration());
    Settings authorizer =
        new Settings()
            .withConfigType(SettingsType.AUTHORIZER_CONFIGURATION)
            .withConfigValue(configuration.getAuthorizerConfiguration());
    assertDeploymentFieldsUnchanged(authentication);
    assertDeploymentFieldsUnchanged(authorizer);
    final String authenticationJson =
        prepareSettingForUpdate(authentication, storedValueOf(authentication.getConfigType()));
    final String authorizerJson =
        prepareSettingForUpdate(authorizer, storedValueOf(authorizer.getConfigType()));
    dao.insertSettings(SettingsType.AUTHENTICATION_CONFIGURATION.value(), authenticationJson);
    dao.insertSettings(SettingsType.AUTHORIZER_CONFIGURATION.value(), authorizerJson);
    settingUpdated(SettingsType.AUTHENTICATION_CONFIGURATION);
    settingUpdated(SettingsType.AUTHORIZER_CONFIGURATION);
    return new StoredSecurityConfiguration(configuration, authenticationJson, authorizerJson);
  }

  /**
   * The update of one security row: the stored JSON changed only where the save changes a value or
   * sets one explicitly, so a schema default the generated class fills in is not written back and
   * the deployment's value keeps applying to a field the row leaves out
   * (ADR:2026-12-17-a-security-save-stores-only-what-the-admin-changed).
   */
  private SecuritySettingsUpdate securityUpdate(
      Settings setting, String expectedJson, PatchedPaths paths) {
    final SettingsType type = setting.getConfigType();
    final JsonNode written =
        JsonUtils.readTree(prepareSettingForUpdate(setting, valueOf(type, expectedJson)));
    final JsonNode stored = JsonUtils.readTree(expectedJson);
    return new SecuritySettingsUpdate(
        type.value(),
        expectedJson,
        JsonUtils.pojoToJson(
            StoredSettingChanges.of(stored, asRead(type, stored, written), written, paths)));
  }

  /**
   * A stored security row as the server reads it, the defaults of its class filled in, also inside
   * the objects {@code written} adds.
   */
  private JsonNode asRead(final SettingsType type, final JsonNode stored, final JsonNode written) {
    final Object value;
    if (type == SettingsType.AUTHENTICATION_CONFIGURATION) {
      AuthenticationConfiguration authentication =
          SchemaDefaults.filledIn(stored, written, AuthenticationConfiguration.class);
      ensureLdapConfigDefaultValues(authentication.getLdapConfiguration());
      value = authentication;
    } else {
      value = SchemaDefaults.filledIn(stored, written, AuthorizerConfiguration.class);
    }
    return JsonUtils.valueToTree(value);
  }

  /**
   * Rejects {@code updated} before anything is validated or written when it changes a field the
   * deployment configuration owns, so a write of both security settings never stops halfway.
   */
  public void assertSecurityConfigurationWritable(SecurityConfiguration updated) {
    assertDeploymentFieldsUnchanged(
        new Settings()
            .withConfigType(SettingsType.AUTHENTICATION_CONFIGURATION)
            .withConfigValue(updated.getAuthenticationConfiguration()));
    assertDeploymentFieldsUnchanged(
        new Settings()
            .withConfigType(SettingsType.AUTHORIZER_CONFIGURATION)
            .withConfigValue(updated.getAuthorizerConfiguration()));
  }

  private static AuthenticationConfiguration decryptedAuthentication(
      AuthenticationConfiguration stored) {
    return JsonUtils.convertValue(
        SettingsSecrets.decrypted(
            SettingsType.AUTHENTICATION_CONFIGURATION, JsonUtils.valueToTree(stored)),
        AuthenticationConfiguration.class);
  }

  public AssetCertificationSettings getAssetCertificationSettings() {
    Optional<Settings> oAssetCertificationSettings =
        Optional.ofNullable(getConfigWithKey(SettingsType.ASSET_CERTIFICATION_SETTINGS.value()));

    return oAssetCertificationSettings
        .map(settings -> (AssetCertificationSettings) settings.getConfigValue())
        .orElse(null);
  }

  public AssetCertificationSettings getAssetCertificationSettingOrDefault() {
    AssetCertificationSettings assetCertificationSettings = getAssetCertificationSettings();
    if (assetCertificationSettings == null) {
      assetCertificationSettings =
          new AssetCertificationSettings()
              .withAllowedClassification("Certification")
              .withValidityPeriod("P30D");
    }
    return assetCertificationSettings;
  }

  public WorkflowSettings getWorkflowSettings() {
    Optional<Settings> oWorkflowSettings =
        Optional.ofNullable(getConfigWithKey(SettingsType.WORKFLOW_SETTINGS.value()));

    return oWorkflowSettings
        .map(settings -> (WorkflowSettings) settings.getConfigValue())
        .orElse(null);
  }

  public WorkflowSettings getWorkflowSettingsOrDefault() {
    WorkflowSettings workflowSettings = getWorkflowSettings();
    if (workflowSettings == null) {
      workflowSettings =
          new WorkflowSettings()
              .withExecutorConfiguration(new ExecutorConfiguration())
              .withHistoryCleanUpConfiguration(new HistoryCleanUpConfiguration());
    }
    return workflowSettings;
  }

  public Settings getEmailConfigInternal() {
    Settings result = null;
    try {
      Settings setting = dao.getConfigWithKey(SettingsType.EMAIL_CONFIGURATION.value());
      if (setting != null) {
        SmtpSettings emailConfig =
            SystemRepository.decryptEmailSetting((SmtpSettings) setting.getConfigValue());
        setting.setConfigValue(emailConfig);
        result = setting;
      }
    } catch (Exception ex) {
      LOG.error("Error while trying fetch EMAIL Settings", ex);
    }
    return result;
  }

  public Settings getOMBaseUrlConfigInternal() {
    try {
      Settings setting =
          dao.getConfigWithKey(SettingsType.OPEN_METADATA_BASE_URL_CONFIGURATION.value());
      OpenMetadataBaseUrlConfiguration urlConfiguration =
          (OpenMetadataBaseUrlConfiguration) setting.getConfigValue();
      setting.setConfigValue(urlConfiguration);
      return setting;
    } catch (Exception ex) {
      LOG.error(
          "Error while trying to fetch OpenMetadataBaseUrlConfiguration Settings {}",
          ex.getMessage());
    }
    return null;
  }

  public Settings getSlackApplicationConfigInternal() {
    try {
      Settings setting = dao.getConfigWithKey(SettingsType.SLACK_APP_CONFIGURATION.value());
      SlackAppConfiguration slackAppConfiguration =
          SystemRepository.decryptSlackAppSetting((String) setting.getConfigValue());
      setting.setConfigValue(slackAppConfiguration);
      return setting;
    } catch (Exception ex) {
      LOG.error("Error while trying fetch Slack Settings {}", ex.getMessage());
    }
    return null;
  }

  /**
   * Stores {@code setting} and answers 201 or 200. A write that fails is thrown, as a 400 when the
   * value is refused and a 500 otherwise, never answered with a response a caller such as an
   * administration command could ignore and report as stored.
   * ADR:2026-11-23-a-settings-write-that-fails-is-thrown
   */
  @Transaction
  public Response createOrUpdate(final Settings setting) {
    OpenMetadataBaseUrlValidator.validate(setting);
    final SettingsType type = setting.getConfigType();
    final String storedJson = dao.getConfigJsonWithKey(type.value());
    preserveEmailSettings(setting, readableSettings(type.value(), storedJson));
    updateSetting(setting, valueOf(type, storedJson));
    prepareFetchedSettings(setting);
    if (storedJson == null) {
      return (new RestUtil.PutResponse<>(Response.Status.CREATED, setting, ENTITY_CREATED))
          .toResponse();
    } else {
      return (new RestUtil.PutResponse<>(Response.Status.OK, setting, ENTITY_UPDATED)).toResponse();
    }
  }

  public Response createNewSetting(Settings setting) {
    OpenMetadataBaseUrlValidator.validate(setting);
    try {
      updateSetting(setting);
    } catch (BadRequestException
        | SettingsManagedByEnvironmentException
        | WebApplicationException ex) {
      // Callers such as administration jobs only notice a rejection that is thrown.
      throw ex;
    } catch (Exception ex) {
      LOG.error(FAILED_TO_UPDATE_SETTINGS, ex.getMessage());
      return Response.status(500, INTERNAL_SERVER_ERROR_WITH_REASON + ex.getMessage()).build();
    }
    return (new RestUtil.PutResponse<>(Response.Status.CREATED, setting, ENTITY_CREATED))
        .toResponse();
  }

  @SuppressWarnings("unused")
  public Response deleteSettings(SettingsType type) {
    Settings oldValue = getConfigWithKey(type.toString());
    dao.delete(type.value());
    SettingsCache.invalidateSettings(type.value());
    SettingsChangeAnnouncer.announce(type);
    return (new RestUtil.DeleteResponse<>(oldValue, ENTITY_DELETED)).toResponse();
  }

  public Response patchSetting(String settingName, JsonPatch patch) {
    if (SettingsType.GLOSSARY_TERM_RELATION_SETTINGS.value().equalsIgnoreCase(settingName)) {
      return patchGlossaryTermRelationSettings(patch, UnaryOperator.identity());
    }

    String expectedJson = dao.getConfigJsonWithKey(settingName);
    if (expectedJson == null) {
      throw EntityNotFoundException.byName(settingName);
    }
    Settings stored =
        CollectionDAO.SettingsRowMapper.getSettings(
            SettingsType.fromValue(settingName), expectedJson);
    Settings original =
        prepareFetchedSettings(
            CollectionDAO.SettingsRowMapper.getSettings(
                SettingsType.fromValue(settingName), expectedJson));
    JsonValue updated = JsonUtils.applyPatch(original.getConfigValue(), patch);
    String jsonString = updated.toString();
    Object updatedConfigValue = JsonUtils.readValue(jsonString, Object.class);
    original.setConfigValue(updatedConfigValue);
    preserveEmailSettings(original, stored);
    OpenMetadataBaseUrlValidator.validate(original);
    SettingsHooks.validate(original);
    updateSettingIfCurrent(original, expectedJson);
    SettingsHooks.afterSave(original);
    prepareFetchedSettings(original);
    return (new RestUtil.PutResponse<>(Response.Status.OK, original, ENTITY_UPDATED)).toResponse();
  }

  /**
   * Patches one item of a list inside a setting, found by its {@code name}, so a caller changes
   * that item without sending (and overwriting) the rest of the list. The patch paths are relative
   * to the item. The item's position and the compare-and-set expectation come from one read, so a
   * concurrent change to the setting fails with {@link PreconditionFailedException} (HTTP 412).
   *
   * @throws EntityNotFoundException when the setting or the named item does not exist
   * @throws BadRequestException when the patch is invalid, renames, adds or removes items, or
   *     leaves the setting invalid
   */
  public Response patchSettingItem(
      final SettingsType type,
      final String listPointer,
      final String itemName,
      final JsonPatch itemPatch) {
    final String expectedJson = dao.getConfigJsonWithKey(type.value());
    if (expectedJson == null) {
      throw EntityNotFoundException.byName(type.value());
    }
    final SystemSettingItemPatch item =
        SystemSettingItemPatch.locate(JsonUtils.readJson(expectedJson), listPointer, itemName);
    final JsonValue patched = applyItemPatch(expectedJson, item.rebase(itemPatch));
    item.assertItemKept(patched);
    final Settings updated = readPatchedSettings(type, patched.toString());
    SettingsHooks.validate(updated);
    replaceSettingIfCurrent(updated, expectedJson);
    SettingsHooks.afterSave(updated);
    prepareFetchedSettings(updated);
    return (new RestUtil.PutResponse<>(Response.Status.OK, updated, ENTITY_UPDATED)).toResponse();
  }

  private static JsonValue applyItemPatch(final String storedJson, final JsonPatch patch) {
    try {
      return JsonUtils.applyPatch(JsonUtils.readValue(storedJson, Object.class), patch);
    } catch (JsonException | IllegalArgumentException exception) {
      throw new BadRequestException("Invalid JSON Patch: " + exception.getMessage(), exception);
    }
  }

  private static Settings readPatchedSettings(final SettingsType type, final String patchedJson) {
    try {
      final Settings settings = CollectionDAO.SettingsRowMapper.getSettings(type, patchedJson);
      JsonUtils.validateJsonSchema(settings.getConfigValue(), settings.getConfigValue().getClass());
      return settings;
    } catch (JsonParsingException | ConstraintViolationException exception) {
      throw new BadRequestException(
          String.format("The patched %s is invalid: %s", type.value(), exception.getMessage()),
          exception);
    }
  }

  private void preserveEmailSettings(Settings updated, Settings stored) {
    if (hasStoredEmailSettings(updated, stored)) {
      final SmtpSettings storedSmtp =
          JsonUtils.convertValue(stored.getConfigValue(), SmtpSettings.class);
      final SmtpSettings replacement =
          JsonUtils.convertValue(updated.getConfigValue(), SmtpSettings.class);
      replacement.setTemplates(storedSmtp.getTemplates());
      if (replacement.getPassword() == null
          || PasswordEntityMasker.PASSWORD_MASK.equals(replacement.getPassword())) {
        try {
          final SmtpSettings original = decryptEmailSetting(storedSmtp);
          replacement.setPassword(original.getPassword());
        } catch (TokenValidationException | IllegalArgumentException | DateTimeException ex) {
          // The stored password cannot be decrypted (e.g. it was corrupted by a
          // fernet:-prefix collision before the save path began rejecting them).
          // The admin must enter the password again to replace it.
          throw new BadRequestException(
              "The stored SMTP password cannot be decrypted. Enter the password again to replace it.",
              ex);
        }
      }
      updated.setConfigValue(replacement);
    }
  }

  private boolean hasStoredEmailSettings(Settings updated, Settings stored) {
    return stored != null
        && stored.getConfigValue() != null
        && updated.getConfigType() == SettingsType.EMAIL_CONFIGURATION
        && updated.getConfigValue() != null;
  }

  public Response patchGlossaryTermRelationSettings(
      JsonPatch patch, UnaryOperator<GlossaryTermRelationSettings> prepareUpdate) {
    String expectedJson = dao.getGlossaryTermRelationSettingsJson();
    if (expectedJson == null) {
      throw EntityNotFoundException.byName(SettingsType.GLOSSARY_TERM_RELATION_SETTINGS.value());
    }

    GlossaryTermRelationSettings current =
        JsonUtils.readValue(expectedJson, GlossaryTermRelationSettings.class);
    JsonValue patched;
    try {
      patched = JsonUtils.applyPatch(current, patch);
    } catch (JsonException exception) {
      throw new BadRequestException(INVALID_GLOSSARY_TERM_RELATION_SETTINGS_PATCH, exception);
    }
    GlossaryTermRelationSettings updated =
        JsonUtils.readValue(patched.toString(), GlossaryTermRelationSettings.class);
    updated = prepareUpdate.apply(updated);
    GlossaryTermRelationSettingsUtil.validateSystemDefinedRelationTypesPreserved(current, updated);
    GlossaryTermRelationSettingsUtil.normalize(updated);
    GlossaryTermRelationSettingsUtil.validateUniqueNames(updated);
    SettingsHooks.validate(
        new Settings()
            .withConfigType(SettingsType.GLOSSARY_TERM_RELATION_SETTINGS)
            .withConfigValue(updated));
    String updatedJson = JsonUtils.pojoToJson(updated);
    int updatedRows = dao.updateGlossaryTermRelationSettingsIfCurrent(expectedJson, updatedJson);
    if (updatedRows == 0) {
      throw new PreconditionFailedException(GLOSSARY_TERM_RELATION_SETTINGS_CHANGED);
    }

    SettingsCache.invalidateSettings(SettingsType.GLOSSARY_TERM_RELATION_SETTINGS.value());
    Settings response =
        new Settings()
            .withConfigType(SettingsType.GLOSSARY_TERM_RELATION_SETTINGS)
            .withConfigValue(updated);
    SettingsHooks.afterSave(response);
    return (new RestUtil.PutResponse<>(Response.Status.OK, response, ENTITY_UPDATED)).toResponse();
  }

  private void postUpdate(SettingsType settingsType) {
    // MCP is not acknowledged: the generic settings API saves it without reloading it, so this
    // server's watcher applies it like every other server's, retrying and reporting a failed
    // reload. /system/mcp/config reloads it itself, which leaves the watcher nothing to do.
    if (settingsType != SettingsType.MCP_CONFIGURATION) {
      SettingsChangeWatcher.acknowledgeLocalWrite(settingsType);
    }
    refreshLocalState(settingsType);
    // Rebuilding indexes changes shared state, so only the server that wrote the setting does it.
    if (settingsType == SettingsType.SEARCH_SETTINGS && Entity.getSearchRepository() != null) {
      Entity.getSearchRepository().reconcileColumnIndex();
    }
    SettingsChangeAnnouncer.announce(settingsType);
  }

  /** Refreshes what this server derives from a setting; every server runs it after a change. */
  public void refreshLocalState(SettingsType settingsType) {
    if (settingsType == SettingsType.WORKFLOW_SETTINGS) {
      WorkflowHandler workflowHandler = WorkflowHandler.getInstance();
      workflowHandler.initializeNewProcessEngine(workflowHandler.getProcessEngineConfiguration());
    }

    if (settingsType == SettingsType.LOGIN_CONFIGURATION) {
      LoginAttemptCache.updateLoginConfiguration();
    }
  }

  /**
   * Stores {@code setting} whatever the row holds.
   *
   * @return warnings for the administrator about the stored value; empty when there are none
   */
  public List<String> updateSetting(Settings setting) {
    return updateSetting(setting, storedValueOf(setting.getConfigType()));
  }

  private List<String> updateSetting(final Settings setting, final JsonNode stored) {
    assertDeploymentFieldsUnchanged(setting);
    final String updatedJson;
    try {
      updatedJson = prepareSettingForUpdate(setting, stored);
      dao.insertSettings(setting.getConfigType().toString(), updatedJson);
      settingUpdated(setting.getConfigType());
    } catch (BadRequestException | WebApplicationException ex) {
      throw ex;
    } catch (Exception ex) {
      LOG.error("Failing in Updating Setting.", ex);
      throw new CustomExceptionMessage(
          Response.Status.INTERNAL_SERVER_ERROR,
          "FAILED_TO_UPDATE_SLACK_OR_EMAIL",
          ex.getMessage());
    }
    return warningsAfterWrite(setting.getConfigType(), stored, updatedJson);
  }

  private List<String> updateSettingIfCurrent(Settings setting, String expectedJson) {
    assertDeploymentFieldsUnchanged(setting);
    final JsonNode stored = valueOf(setting.getConfigType(), expectedJson);
    final String updatedJson;
    try {
      updatedJson = prepareSettingForUpdate(setting, stored);
      int updated =
          dao.updateSettingsIfCurrent(
              setting.getConfigType().toString(), expectedJson, updatedJson);
      if (updated == 0) {
        throw new PreconditionFailedException(
            setting.getConfigType().value()
                + " changed since it was read; read it again and retry");
      }
      settingUpdated(setting.getConfigType());
    } catch (BadRequestException | WebApplicationException ex) {
      // A refused value, such as an unusable IdP certificate, or a 412 from a concurrent write.
      throw ex;
    } catch (Exception ex) {
      LOG.error("Failing in Updating Setting.", ex);
      throw new CustomExceptionMessage(
          Response.Status.INTERNAL_SERVER_ERROR,
          "FAILED_TO_UPDATE_SLACK_OR_EMAIL",
          ex.getMessage());
    }
    return warningsAfterWrite(setting.getConfigType(), stored, updatedJson);
  }

  /**
   * Replaces a setting only while it still holds {@code expectedJson}, the stored JSON the caller
   * read: a write made in between fails with a 412 instead of being overwritten. Write failures are
   * thrown too, so a caller never reports a value that was not stored.
   *
   * @return warnings for the administrator about the stored value; empty when there are none
   */
  public List<String> replaceSettingIfCurrent(Settings setting, String expectedJson) {
    Settings stored =
        CollectionDAO.SettingsRowMapper.getSettings(setting.getConfigType(), expectedJson);
    preserveEmailSettings(setting, stored);
    OpenMetadataBaseUrlValidator.validate(setting);
    return updateSettingIfCurrent(setting, expectedJson);
  }

  /**
   * Every write of a setting's value passes here before it reaches the database, whichever way it
   * came in: an API save, an administration command, a seed or a reconciled deployment value. The
   * checks of a setting type that compare with what is stored get {@code stored}, the value this
   * write replaces with its secrets decrypted, or null when there is none.
   * ADR:2026-11-20-the-stored-saml-idp-certificate-is-standard-pem
   */
  private String prepareSettingForUpdate(final Settings setting, final JsonNode stored) {
    if (setting.getConfigType() == SettingsType.EMAIL_CONFIGURATION) {
      SmtpSettings emailConfig =
          JsonUtils.convertValue(setting.getConfigValue(), SmtpSettings.class);
      if (!nullOrEmpty(emailConfig.getPassword())) {
        setting.setConfigValue(encryptEmailSetting(emailConfig));
      }
    } else if (setting.getConfigType() == SettingsType.OPEN_METADATA_BASE_URL_CONFIGURATION) {
      OpenMetadataBaseUrlConfiguration omBaseUrl =
          JsonUtils.convertValue(setting.getConfigValue(), OpenMetadataBaseUrlConfiguration.class);
      setting.setConfigValue(omBaseUrl);
    } else if (setting.getConfigType() == SettingsType.SLACK_APP_CONFIGURATION) {
      SlackAppConfiguration appConfiguration =
          JsonUtils.convertValue(setting.getConfigValue(), SlackAppConfiguration.class);
      setting.setConfigValue(encryptSlackAppSetting(appConfiguration));
    } else if (setting.getConfigType() == SettingsType.SLACK_BOT) {
      String appConfiguration = JsonUtils.convertValue(setting.getConfigValue(), String.class);
      setting.setConfigValue(encryptSlackDefaultBotSetting(appConfiguration));
    } else if (setting.getConfigType() == SettingsType.SLACK_INSTALLER) {
      String appConfiguration = JsonUtils.convertValue(setting.getConfigValue(), String.class);
      setting.setConfigValue(encryptSlackDefaultInstallerSetting(appConfiguration));
    } else if (setting.getConfigType() == SettingsType.SLACK_STATE) {
      String slackState = JsonUtils.convertValue(setting.getConfigValue(), String.class);
      setting.setConfigValue(encryptSlackStateSetting(slackState));
    } else if (setting.getConfigType() == SettingsType.CUSTOM_UI_THEME_PREFERENCE) {
      JsonUtils.validateJsonSchema(setting.getConfigValue(), UiThemePreference.class);
    } else if (setting.getConfigType() == SettingsType.SEARCH_SETTINGS) {
      JsonUtils.validateJsonSchema(setting.getConfigValue(), SearchSettings.class);
    } else if (setting.getConfigType() == SettingsType.CONTEXT_HEALTH_SETTINGS) {
      try {
        JsonUtils.validateJsonSchema(setting.getConfigValue(), ContextHealthSettings.class);
      } catch (ConstraintViolationException | IllegalArgumentException ex) {
        throw new BadRequestException(ex.getMessage(), ex);
      }
    } else if (setting.getConfigType() == SettingsType.GLOSSARY_SETTINGS) {
      try {
        JsonUtils.validateJsonSchema(setting.getConfigValue(), GlossarySettings.class);
        setting.setConfigValue(
            JsonUtils.convertValue(setting.getConfigValue(), GlossarySettings.class));
      } catch (IllegalArgumentException ex) {
        throw new BadRequestException("Invalid glossary settings", ex);
      }
    } else if (setting.getConfigType() == SettingsType.SCIM_CONFIGURATION) {
      ScimConfiguration scimConfig =
          JsonUtils.convertValue(setting.getConfigValue(), ScimConfiguration.class);
      JsonUtils.validateJsonSchema(setting.getConfigValue(), ScimConfiguration.class);
      setting.setConfigValue(scimConfig);
    } else if (setting.getConfigType() == SettingsType.AUTHENTICATION_CONFIGURATION) {
      AuthenticationConfiguration authConfig =
          JsonUtils.convertValue(setting.getConfigValue(), AuthenticationConfiguration.class);
      rejectInvalidTokenValidity(authConfig);
      SamlIdpCertificateGate.requireUsable(
          authConfig,
          stored == null
              ? null
              : JsonUtils.convertValue(stored, AuthenticationConfiguration.class));
      setting.setConfigValue(authConfig);
    } else if (setting.getConfigType() == SettingsType.AUTHORIZER_CONFIGURATION) {
      AuthorizerConfiguration authorizerConfig =
          JsonUtils.convertValue(setting.getConfigValue(), AuthorizerConfiguration.class);
      JsonUtils.validateJsonSchema(authorizerConfig, AuthorizerConfiguration.class);
      setting.setConfigValue(authorizerConfig);
    }
    return readableStorageJsonOf(setting);
  }

  /**
   * What the administrator should know about a value just stored, such as Knowledge Graph
   * enforcement switched on against a store that cannot apply it yet. Also logged, for the write
   * paths that do not return it.
   */
  private static List<String> warningsAfterWrite(
      final SettingsType type, final JsonNode stored, final String updatedJson) {
    return type == SettingsType.RBAC_PREFERENCES
        ? KnowledgeGraphAccess.enablementWarnings(
            RdfRepository.getInstanceOrNull(),
            JsonUtils.convertValue(stored, RbacPreferences.class),
            JsonUtils.readValue(updatedJson, RbacPreferences.class))
        : List.of();
  }

  /**
   * Refuses a value the settings reads cannot map back to its type, such as an unknown enum value:
   * once stored, it would hide the setting from every read and fail every later write.
   * ADR:2026-12-15-a-setting-is-stored-only-if-its-read-maps-it
   */
  private static String readableStorageJsonOf(final Settings setting) {
    final String json = storageJsonOf(setting);
    try {
      CollectionDAO.SettingsRowMapper.getSettings(setting.getConfigType(), json);
    } catch (JsonParsingException | IllegalArgumentException ex) {
      throw new BadRequestException(
          String.format(
              "Invalid %s: %s",
              setting.getConfigType().value(),
              ex.getCause() instanceof JsonProcessingException cause
                  ? cause.getOriginalMessage()
                  : ex.getMessage()),
          ex);
    }
    return json;
  }

  /** The stored value of a setting, with its secrets decrypted; null when it is not stored. */
  private JsonNode storedValueOf(final SettingsType type) {
    return valueOf(type, dao.getConfigJsonWithKey(type.value()));
  }

  private static JsonNode valueOf(final SettingsType type, final String storedJson) {
    return storedJson == null ? null : decryptedValue(type, JsonUtils.readTree(storedJson));
  }

  private static JsonNode decryptedValue(final SettingsType type, final JsonNode value) {
    return value.isObject() ? SettingsSecrets.decrypted(type, value) : value;
  }

  /** Authentication secrets are stored Fernet-encrypted; the caller keeps the clear values. */
  private static String storageJsonOf(Settings setting) {
    Object value = setting.getConfigValue();
    return setting.getConfigType() == SettingsType.AUTHENTICATION_CONFIGURATION
        ? JsonUtils.pojoToJson(
            SettingsSecrets.encrypted(setting.getConfigType(), JsonUtils.valueToTree(value)))
        : JsonUtils.pojoToJson(value);
  }

  /**
   * A setting whose source is ENV may only change the fields its deployment configuration does
   * not define; the next start would overwrite them otherwise.
   */
  private void assertDeploymentFieldsUnchanged(Settings setting) {
    SettingsType type = setting.getConfigType();
    if (ConfigSources.isManagedByDeployment(type)) {
      String storedJson = dao.getConfigJsonWithKey(type.value());
      JsonNode stored =
          storedJson == null
              ? null
              : SettingsSecrets.decrypted(type, JsonUtils.readTree(storedJson));
      SettingsWriteGuard.assertWritable(
          type, stored, JsonUtils.valueToTree(setting.getConfigValue()));
    }
  }

  /**
   * Validates a value reconciled from the deployment configuration like an API write of the
   * setting, without calling the identity provider, and returns the JSON to store.
   */
  @Override
  public String prepareReconciled(
      final SettingsType type, final JsonNode value, final JsonNode stored) {
    Settings setting = settingsOf(type, value);
    OpenMetadataBaseUrlValidator.validate(setting);
    if (setting.getConfigValue() instanceof AuthenticationConfiguration authConfig) {
      ActiveProviderValidator.validate(authConfig, authConfig);
    }
    return prepareSettingForUpdate(setting, stored);
  }

  /** Applies the checks a first start always ran on a seeded value; returns the JSON to store. */
  @Override
  public String prepareSeed(SettingsType type, JsonNode value) {
    return prepareSettingForUpdate(settingsOf(type, value), null);
  }

  private static Settings settingsOf(SettingsType type, JsonNode value) {
    Class<?> valueClass =
        DualSourceSetting.of(type)
            .map(DualSourceSetting::valueClass)
            .orElseThrow(
                () -> new IllegalArgumentException(type + " is not a dual-source setting"));
    return new Settings()
        .withConfigType(type)
        .withConfigValue(JsonUtils.convertValue(value, valueClass));
  }

  /**
   * OpenMetadata signs its own JWT after both OIDC and SAML logins, so a non-positive validity on
   * either path mints tokens that expire the instant they are issued and locks every user out.
   */
  private void rejectInvalidTokenValidity(AuthenticationConfiguration authConfig) {
    OidcClientConfig oidcConfig = authConfig.getOidcConfiguration();
    if (oidcConfig != null
        && TokenValidityResolver.isConfiguredInvalid(oidcConfig.getTokenValidity())) {
      throw new BadRequestException(TokenValidityResolver.VALIDATION_MESSAGE);
    }
    SamlSSOClientConfig samlConfig = authConfig.getSamlConfiguration();
    SamlSecurityConfig samlSecurity = samlConfig == null ? null : samlConfig.getSecurity();
    if (samlSecurity != null
        && TokenValidityResolver.isConfiguredInvalid(samlSecurity.getTokenValidity())) {
      throw new BadRequestException(TokenValidityResolver.VALIDATION_MESSAGE);
    }
  }

  private void settingUpdated(SettingsType settingsType) {
    SettingsCache.invalidateSettings(settingsType.value());
    postUpdate(settingsType);
  }

  public Settings getSlackbotConfigInternal() {
    try {
      Settings setting = dao.getConfigWithKey(SettingsType.SLACK_BOT.value());
      String slackBotConfiguration =
          SystemRepository.decryptSlackDefaultBotSetting((String) setting.getConfigValue());
      setting.setConfigValue(slackBotConfiguration);
      return setting;
    } catch (Exception ex) {
      LOG.error("Error while trying fetch Slack bot Settings {}", ex.getMessage());
    }
    return null;
  }

  public Settings getSlackInstallerConfigInternal() {
    try {
      Settings setting = dao.getConfigWithKey(SettingsType.SLACK_INSTALLER.value());
      String slackInstallerConfiguration =
          SystemRepository.decryptSlackDefaultInstallerSetting((String) setting.getConfigValue());
      setting.setConfigValue(slackInstallerConfiguration);
      return setting;
    } catch (Exception ex) {
      LOG.error("Error while trying to fetch slack installer setting {}", ex.getMessage());
    }
    return null;
  }

  public Settings getSlackStateConfigInternal() {
    try {
      Settings setting = dao.getConfigWithKey(SettingsType.SLACK_STATE.value());
      String slackStateConfiguration =
          SystemRepository.decryptSlackStateSetting((String) setting.getConfigValue());
      setting.setConfigValue(slackStateConfiguration);
      return setting;
    } catch (Exception ex) {
      LOG.error("Error while trying to fetch slack state setting {}", ex.getMessage());
    }
    return null;
  }

  @SneakyThrows
  public static String encryptSlackDefaultBotSetting(String decryptedSetting) {
    String json = JsonUtils.pojoToJson(decryptedSetting);
    if (Fernet.getInstance().isKeyDefined()) {
      return Fernet.getInstance().encryptIfApplies(json);
    }
    return json;
  }

  @SneakyThrows
  public static String decryptSlackDefaultBotSetting(String encryptedSetting) {
    if (Fernet.getInstance().isKeyDefined()) {
      encryptedSetting = Fernet.getInstance().decryptIfApplies(encryptedSetting);
    }
    return JsonUtils.readValue(encryptedSetting, String.class);
  }

  @SneakyThrows
  public static String encryptSlackDefaultInstallerSetting(String decryptedSetting) {
    String json = JsonUtils.pojoToJson(decryptedSetting);
    if (Fernet.getInstance().isKeyDefined()) {
      return Fernet.getInstance().encryptIfApplies(json);
    }
    return json;
  }

  @SneakyThrows
  public static String decryptSlackDefaultInstallerSetting(String encryptedSetting) {
    if (Fernet.getInstance().isKeyDefined()) {
      encryptedSetting = Fernet.getInstance().decryptIfApplies(encryptedSetting);
    }
    return JsonUtils.readValue(encryptedSetting, String.class);
  }

  @SneakyThrows
  public static String encryptSlackStateSetting(String decryptedSetting) {
    String json = JsonUtils.pojoToJson(decryptedSetting);
    if (Fernet.getInstance().isKeyDefined()) {
      return Fernet.getInstance().encryptIfApplies(json);
    }
    return json;
  }

  @SneakyThrows
  public static String decryptSlackStateSetting(String encryptedSetting) {
    if (Fernet.getInstance().isKeyDefined()) {
      encryptedSetting = Fernet.getInstance().decryptIfApplies(encryptedSetting);
    }
    return JsonUtils.readValue(encryptedSetting, String.class);
  }

  public static SmtpSettings encryptEmailSetting(SmtpSettings decryptedSetting) {
    if (Fernet.getInstance().isKeyDefined()) {
      final String password = decryptedSetting.getPassword();
      if (Fernet.isTokenized(password)) {
        throw new BadRequestException(
            "Email password cannot be set to an encrypted value. Enter the password in plain text.");
      }
      final String encryptedPwd = Fernet.getInstance().encrypt(password);
      return decryptedSetting.withPassword(encryptedPwd);
    }
    return decryptedSetting;
  }

  public static SmtpSettings decryptEmailSetting(SmtpSettings encryptedSetting) {
    if (Fernet.getInstance().isKeyDefined() && Fernet.isTokenized(encryptedSetting.getPassword())) {
      String decryptedPassword = Fernet.getInstance().decrypt(encryptedSetting.getPassword());
      return encryptedSetting.withPassword(decryptedPassword);
    }
    return encryptedSetting;
  }

  @SneakyThrows
  public static String encryptSlackAppSetting(SlackAppConfiguration decryptedSetting) {
    String json = JsonUtils.pojoToJson(decryptedSetting);
    if (Fernet.getInstance().isKeyDefined()) {
      return Fernet.getInstance().encryptIfApplies(json);
    }
    return json;
  }

  @SneakyThrows
  public static SlackAppConfiguration decryptSlackAppSetting(String encryptedSetting) {
    if (Fernet.getInstance().isKeyDefined()) {
      encryptedSetting = Fernet.getInstance().decryptIfApplies(encryptedSetting);
    }
    return JsonUtils.readValue(encryptedSetting, SlackAppConfiguration.class);
  }

  /** The Health Check response, for any caller that has only the application config. */
  public ValidationResponse validateSystem(OpenMetadataApplicationConfig applicationConfig) {
    return validateSystem(
        applicationConfig,
        PipelineServiceClientFactory.createPipelineServiceClient(
            applicationConfig.getPipelineServiceClientConfiguration()),
        statusJwtFilter());
  }

  /**
   * Built on first use, when the security configuration is loaded, and rebuilt after a reload
   * replaces it, so the check validates tokens against the keys the server uses now.
   */
  private JwtFilter statusJwtFilter() {
    AuthenticationConfiguration authentication =
        SecurityConfigurationManager.getCurrentAuthConfig();
    AuthorizerConfiguration authorizer = SecurityConfigurationManager.getCurrentAuthzConfig();
    StatusJwtFilter cached = statusJwtFilter;
    if (cached == null
        || cached.authentication() != authentication
        || cached.authorizer() != authorizer) {
      cached =
          new StatusJwtFilter(
              authentication, authorizer, new JwtFilter(authentication, authorizer));
      statusJwtFilter = cached;
    }
    return cached.filter();
  }

  public ValidationResponse validateSystem(
      OpenMetadataApplicationConfig applicationConfig,
      PipelineServiceClientInterface pipelineServiceClient,
      JwtFilter jwtFilter) {
    ValidationResponse validation = new ValidationResponse();

    validation.setDatabase(getDatabaseValidation(applicationConfig));
    validation.setSearchInstance(getSearchValidation(applicationConfig));
    validation.setPipelineServiceClient(
        getPipelineServiceClientValidation(applicationConfig, pipelineServiceClient));
    validation.setJwks(getJWKsValidation(applicationConfig, jwtFilter));
    validation.setMigrations(getMigrationValidation(migrationValidationClient));

    // Only add log storage validation if S3 storage is configured
    StepValidation logStorageValidation = getLogStorageValidation(applicationConfig);
    if (logStorageValidation != null) {
      validation.setLogStorage(logStorageValidation);
    }

    addLdapValidation(validation, SecurityConfigurationManager.getCurrentAuthConfig());

    if (Entity.getSearchRepository().isVectorEmbeddingEnabled()) {
      validation.setAdditionalProperty(
          "Semantic Search", getEmbeddingsValidation(applicationConfig));
    }

    addLlmProviderValidation(validation, applicationConfig.getLlmConfiguration());

    validation.setAdditionalProperty(
        "Object Storage", getObjectStorageValidation(applicationConfig));
    addEncryptionKeyValidation(validation);
    addSigningKeyValidation(validation);
    validation.setAdditionalProperty(REINDEX_STATUS_VALIDATION_KEY, getReindexStatusValidation());
    validation.setAdditionalProperty(
        SYSTEM_BOTS_VALIDATION_KEY, getSystemBotsValidation(applicationConfig, jwtFilter));
    validation.setAdditionalProperty(DOMAIN_LINEAGE_VALIDATION_KEY, getDomainLineageValidation());
    addKnowledgeGraphPolicyFilterValidation(validation, RdfRepository.getInstanceOrNull());

    addExtraValidations(applicationConfig, validation);

    return validation;
  }

  /**
   * Fails while a domain write left domain lineage rollups for the rebuild, or the domain view has
   * not been reindexed since the rebuild, with the commands that clear it.
   */
  static StepValidation getDomainLineageValidation() {
    StepValidation validation = new StepValidation().withDescription(DOMAIN_LINEAGE_DESCRIPTION);
    try {
      DomainLineageRecovery.State state = DomainLineageRecovery.read();
      validation
          .withPassed(state.status() == DomainLineageRecovery.Status.HEALTHY)
          .withMessage(DomainLineageRecovery.describe(state));
    } catch (RuntimeException e) {
      LOG.warn("Could not read the domain lineage rebuild state", e);
      validation
          .withPassed(false)
          .withMessage("Could not read the domain lineage rebuild state: " + e.getMessage());
    }
    return validation;
  }

  /**
   * Shown only when RDF is enabled, so deployments without the Knowledge Graph get no card. Probes
   * the serving store again, so Refresh on the Health page shows the current state.
   */
  static void addKnowledgeGraphPolicyFilterValidation(
      ValidationResponse validation, RdfRepository repository) {
    if (repository != null && repository.isEnabled()) {
      validation.setAdditionalProperty(
          KNOWLEDGE_GRAPH_POLICY_FILTER_VALIDATION_KEY,
          KnowledgeGraphAccess.policyFilterValidation(repository));
    }
  }

  /** Shown only when LLM is enabled, so deployments without LLM features get no failing card. */
  private void addLlmProviderValidation(
      ValidationResponse validation, LLMConfiguration llmConfiguration) {
    if (llmConfiguration != null && Boolean.TRUE.equals(llmConfiguration.getEnabled())) {
      validation.setAdditionalProperty(
          LLM_PROVIDER_VALIDATION_KEY, getLlmProviderValidation(llmConfiguration));
    }
  }

  /** Reports whether the LLM client was built at startup; makes no model call. */
  @VisibleForTesting
  static StepValidation getLlmProviderValidation(LLMConfiguration llmConfiguration) {
    final String provider =
        Optional.ofNullable(llmConfiguration.getProvider()).orElse(LLMProvider.NOOP).value();
    final StepValidation validation =
        new StepValidation().withDescription(LLM_PROVIDER_DESCRIPTION);
    return LLMClientHolder.getUnavailableReason()
        .map(
            reason ->
                validation
                    .withPassed(false)
                    .withMessage(
                        String.format(
                            "LLM is enabled but the %s client could not be built: %s",
                            provider, reason)))
        .orElseGet(
            () ->
                validation
                    .withPassed(true)
                    .withMessage(
                        String.format(
                            "Provider: %s, model: %s. Memory extraction: %s",
                            provider,
                            LLMClientHolder.get().getModelId(),
                            LLMClientHolder.isMemoryExtractionEnabled() ? "on" : "off")));
  }

  private static final String OBJECT_STORAGE_DESCRIPTION =
      "Object storage holds uploaded file content (e.g. Context Center Drive)";
  private static final int OBJECT_STORAGE_PROBE_TIMEOUT_SECONDS = 10;

  @VisibleForTesting
  StepValidation getObjectStorageValidation(OpenMetadataApplicationConfig applicationConfig) {
    StepValidation result = new StepValidation().withDescription(OBJECT_STORAGE_DESCRIPTION);
    ObjectStorageConfiguration storageConfig = applicationConfig.getObjectStorage();
    if (storageConfig == null || !storageConfig.isEnabled()) {
      result
          .withMessage(
              "Object storage is disabled (objectStorage.enabled=false or missing). Uploaded "
                  + "file content is discarded and file processing fails. Configure "
                  + "objectStorage with provider s3, azure, or inmemory.")
          .withPassed(false);
    } else {
      result = validateActiveObjectStorage(result, storageConfig.getProvider());
    }
    return result;
  }

  private StepValidation validateActiveObjectStorage(StepValidation validation, String provider) {
    StepValidation result;
    try {
      AssetService assetService = AssetServiceFactory.getService();
      if (AssetServiceFactory.unwrap(assetService) instanceof NoOpAssetService) {
        result =
            validation
                .withMessage(
                    "Object storage provider is NOOP: uploaded file content is discarded and "
                        + "file processing fails. Configure provider s3, azure, or inmemory.")
                .withPassed(false);
      } else {
        result = probeObjectStorage(validation, assetService, provider);
      }
    } catch (IllegalStateException e) {
      result =
          validation
              .withMessage("Object storage is not initialized: " + e.getMessage())
              .withPassed(false);
    }
    return result;
  }

  /** Writes, reads back, and deletes a tiny probe object to prove the backend actually works. */
  private StepValidation probeObjectStorage(
      StepValidation validation, AssetService assetService, String provider) {
    Asset probe = new Asset();
    probe.setId("system-validation-" + UUID.randomUUID());
    probe.setContentType("text/plain");
    byte[] payload =
        "OpenMetadata object storage validation probe".getBytes(StandardCharsets.UTF_8);
    probe.setSize(payload.length);
    StepValidation result;
    try {
      assetService
          .upload(probe, new ByteArrayInputStream(payload))
          .get(OBJECT_STORAGE_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      byte[] readBack = readProbe(assetService, probe);
      if (Arrays.equals(payload, readBack)) {
        result =
            validation
                .withMessage(
                    String.format(
                        "Object storage (provider '%s') passed a write/read/delete probe",
                        provider))
                .withPassed(true);
      } else {
        result =
            validation
                .withMessage(
                    String.format(
                        "Object storage probe on provider '%s' read back different content than"
                            + " was written",
                        provider))
                .withPassed(false);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      result =
          validation
              .withMessage("Object storage probe was interrupted: " + e.getMessage())
              .withPassed(false);
    } catch (ExecutionException | TimeoutException | java.io.IOException e) {
      result =
          validation
              .withMessage(
                  String.format(
                      "Object storage probe failed on provider '%s': %s", provider, e.getMessage()))
              .withPassed(false);
    } finally {
      deleteProbeQuietly(assetService, probe);
    }
    return result;
  }

  private byte[] readProbe(AssetService assetService, Asset probe)
      throws InterruptedException, ExecutionException, TimeoutException, java.io.IOException {
    byte[] result = null;
    try (InputStream stream =
        assetService.read(probe).get(OBJECT_STORAGE_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
      if (stream != null) {
        result = stream.readAllBytes();
      }
    }
    return result;
  }

  private void deleteProbeQuietly(AssetService assetService, Asset probe) {
    try {
      assetService.delete(probe).get(OBJECT_STORAGE_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      LOG.warn("Cleanup of object storage validation probe {} was interrupted", probe.getId());
    } catch (ExecutionException | TimeoutException e) {
      LOG.warn(
          "Failed to clean up object storage validation probe {}: {}",
          probe.getId(),
          e.getMessage());
    }
  }

  public void addExtraValidations(
      OpenMetadataApplicationConfig applicationConfig, ValidationResponse validation) {}

  @VisibleForTesting
  static void addEncryptionKeyValidation(ValidationResponse validation) {
    StepValidation step =
        new StepValidation().withDescription(ValidationStepDescription.ENCRYPTION_KEY.key);
    validation.setAdditionalProperty(
        ENCRYPTION_KEY_VALIDATION_KEY,
        Fernet.getInstance()
            .getKeyWarning()
            .map(warning -> step.withPassed(false).withMessage(warning))
            .orElseGet(() -> step.withPassed(true).withMessage(OWN_ENCRYPTION_KEY_MESSAGE)));
  }

  @VisibleForTesting
  static void addSigningKeyValidation(ValidationResponse validation) {
    JwtSigningKey.KeyHealth health = JWTTokenGenerator.getInstance().getKeyHealth();
    StepValidation step =
        new StepValidation()
            .withDescription(ValidationStepDescription.SIGNING_KEY.key)
            .withPassed(health.passed())
            .withMessage(health.message());
    validation.setAdditionalProperty(SIGNING_KEY_VALIDATION_KEY, step);
  }

  /** Only an LDAP login depends on the directory, so only then does the status report on it. */
  @VisibleForTesting
  static void addLdapValidation(
      ValidationResponse validation, AuthenticationConfiguration authConfig) {
    if (authConfig != null
        && authConfig.getProvider() == AuthProvider.LDAP
        && authConfig.getLdapConfiguration() != null) {
      validation.setAdditionalProperty(
          LDAP_VALIDATION_KEY,
          LdapDirectoryValidation.validate(authConfig.getLdapConfiguration())
              .withDescription(ValidationStepDescription.LDAP.key));
    }
  }

  @VisibleForTesting
  StepValidation getEmbeddingsValidation(OpenMetadataApplicationConfig applicationConfig) {
    String description = "Embeddings are used to allow Semantic Search";
    SearchRepository searchRepository = Entity.getSearchRepository();
    String configMessage = getEmbeddingConfigurationMessage();
    if (searchRepository.getVectorIndexService() == null) {
      searchRepository.initializeVectorSearchService();
    }
    StepValidation result;
    if (searchRepository.getVectorIndexService() == null) {
      result = embeddingInitializationFailed(searchRepository, description, configMessage);
    } else {
      result = validateInitializedEmbeddings(searchRepository, description, configMessage);
    }
    return result;
  }

  private StepValidation validateInitializedEmbeddings(
      SearchRepository searchRepository, String description, String configMessage) {
    StepValidation result = new StepValidation().withDescription(description);
    Optional<String> mappingError = searchRepository.reconcileEmbeddingMappings();
    if (mappingError.isPresent()) {
      result.withMessage(mappingError.get()).withPassed(false);
    } else {
      try {
        result =
            validateEmbeddingGeneration(
                searchRepository.getEmbeddingClient(), result, description, configMessage);
      } catch (RuntimeException failure) {
        LOG.error("Error during embedding generation validation", failure);
        result
            .withMessage(
                "Embedding generation failed: " + failure.getMessage() + ". " + configMessage)
            .withPassed(false);
      }
    }
    return result;
  }

  private static StepValidation embeddingInitializationFailed(
      SearchRepository searchRepository, String description, String configMessage) {
    String initError = searchRepository.getVectorServiceInitError();
    String errorSuffix = initError != null ? " Error: " + initError + "." : "";
    String message =
        searchRepository.getEmbeddingClient() == null
            ? "Embedding client could not be initialized."
                + errorSuffix
                + " Check the embedding provider configuration."
            : "Vector search service could not be initialized. "
                + "The embedding client is configured but the vector service failed to start."
                + errorSuffix;
    return new StepValidation()
        .withDescription(description)
        .withMessage(message + " " + configMessage)
        .withPassed(false);
  }

  private StepValidation validateEmbeddingGeneration(
      EmbeddingClient embeddingClient,
      StepValidation embeddingsValidation,
      String description,
      String configMessage) {
    String testText = "OpenMetadata embedding validation test";
    float[] embedding = embeddingClient.embed(testText);

    if (embedding == null) {
      return embeddingsValidation
          .withDescription(description)
          .withMessage("Embedding generation returned null. " + configMessage)
          .withPassed(false);
    }

    int expectedDimension = embeddingClient.getDimension();
    if (embedding.length != expectedDimension) {
      return embeddingsValidation
          .withDescription(description)
          .withMessage(
              String.format(
                  "Embedding dimension mismatch: expected %d, got %d. %s",
                  expectedDimension, embedding.length, configMessage))
          .withPassed(false);
    }

    boolean allZeros = true;
    for (float value : embedding) {
      if (value != 0.0f) {
        allZeros = false;
        break;
      }
    }
    if (allZeros) {
      return embeddingsValidation
          .withDescription(description)
          .withMessage("Embedding generation returned all zeros. " + configMessage)
          .withPassed(false);
    }

    String outcome =
        Entity.getSearchRepository().getSearchType()
                == ElasticSearchConfiguration.SearchType.OPENSEARCH
            ? "Embedding generation succeeded. Historical vector coverage was not checked."
            : "Embeddings are working correctly.";
    return embeddingsValidation
        .withDescription(description)
        .withMessage(String.format("%s %s", outcome, configMessage))
        .withPassed(true);
  }

  private String getEmbeddingConfigurationMessage() {
    try {
      LLMConfiguration llmConfig = LlmConfigHolder.get();
      LLMEmbeddingsConfig embeddings = llmConfig != null ? llmConfig.getEmbeddings() : null;
      String provider =
          embeddings != null && embeddings.getProvider() != null
              ? embeddings.getProvider().value()
              : null;
      if (nullOrEmpty(provider)) {
        return "Required configuration: embeddingProvider";
      }

      return switch (provider.toLowerCase()) {
        case "djl" -> getDjlEmbeddingMessage(embeddings);
        case "bedrock" -> getBedrockEmbeddingMessage(llmConfig, embeddings);
        case "openai" -> getOpenAiEmbeddingMessage(llmConfig, embeddings);
        case "google" -> getGoogleEmbeddingMessage(llmConfig, embeddings);
        default -> String.format(
            "Unknown provider '%s'. Supported providers: djl, bedrock, openai, google", provider);
      };
    } catch (Exception e) {
      LOG.error("Error getting embedding configuration", e);
      return "Unable to determine embedding configuration";
    }
  }

  private String getDjlEmbeddingMessage(LLMEmbeddingsConfig embeddings) {
    String message = "DJL provider selected but djl configuration block is missing";
    if (embeddings.getDjl() != null) {
      message =
          String.format(
              "DJL configuration: embeddingModel: %s", embeddings.getDjl().getEmbeddingModel());
    }
    return message;
  }

  private String getBedrockEmbeddingMessage(
      LLMConfiguration llmConfig, LLMEmbeddingsConfig embeddings) {
    String message = "Bedrock provider selected but bedrock configuration block is missing";
    if (embeddings.getBedrock() != null) {
      AWSBaseConfig awsConfig =
          llmConfig.getBedrock() != null ? llmConfig.getBedrock().getAwsConfig() : null;
      message =
          String.format(
              "Bedrock configuration: region: %s, embeddingModelId: %s, embeddingDimension %s",
              awsConfig != null && awsConfig.getRegion() != null
                  ? awsConfig.getRegion()
                  : "not configured",
              embeddings.getBedrock().getEmbeddingModelId(),
              embeddings.getBedrock().getEmbeddingDimension());
    }
    return message;
  }

  private String getOpenAiEmbeddingMessage(
      LLMConfiguration llmConfig, LLMEmbeddingsConfig embeddings) {
    String message = "OpenAI provider selected but openai configuration block is missing";
    if (embeddings.getOpenai() != null) {
      LLMOpenAIConfig openaiCreds = llmConfig.getOpenai();
      try {
        String deploymentName =
            OpenAIEmbeddingClient.azureDeploymentName(openaiCreds, embeddings.getOpenai());
        String openaiEndpoint =
            openaiCreds == null || nullOrEmpty(openaiCreds.getEndpoint())
                ? "api.openai.com"
                : openaiCreds.getEndpoint();
        String deploymentInfo =
            deploymentName == null ? "" : String.format(", deploymentName: %s", deploymentName);
        message =
            String.format(
                "OpenAI configuration: endpoint: %s, embeddingModelId: %s, embeddingDimension: %s%s",
                openaiEndpoint,
                embeddings.getOpenai().getEmbeddingModelId(),
                embeddings.getOpenai().getEmbeddingDimension(),
                deploymentInfo);
      } catch (IllegalArgumentException invalidConfiguration) {
        message = invalidConfiguration.getMessage();
      }
    }
    return message;
  }

  private String getGoogleEmbeddingMessage(
      LLMConfiguration llmConfig, LLMEmbeddingsConfig embeddings) {
    String message = "Google provider selected but google configuration block is missing";
    if (embeddings.getGoogle() != null) {
      LLMGoogleConfig google = llmConfig.getGoogle();
      String destination;
      if (VertexAIEmbeddingClient.isVertexConfigured(google)) {
        destination =
            String.format(
                "Vertex AI project: %s, location: %s (Application Default Credentials)",
                google.getVertexProject(), google.getVertexLocation());
      } else {
        String endpoint =
            google == null || nullOrEmpty(google.getEndpoint())
                ? "generativelanguage.googleapis.com"
                : google.getEndpoint();
        destination = "endpoint: " + endpoint;
      }
      message =
          String.format(
              "Google configuration: %s, embeddingModelId: %s, embeddingDimension: %s",
              destination,
              embeddings.getGoogle().getEmbeddingModelId(),
              embeddings.getGoogle().getEmbeddingDimension());
    }
    return message;
  }

  private StepValidation getDatabaseValidation(OpenMetadataApplicationConfig applicationConfig) {
    try {
      dao.testConnection();
      return new StepValidation()
          .withDescription(ValidationStepDescription.DATABASE.key)
          .withPassed(Boolean.TRUE)
          .withMessage(
              String.format("Connected to %s", applicationConfig.getDataSourceFactory().getUrl()));
    } catch (Exception exc) {
      return new StepValidation()
          .withDescription(ValidationStepDescription.DATABASE.key)
          .withPassed(Boolean.FALSE)
          .withMessage(exc.getMessage());
    }
  }

  private StepValidation getSearchValidation(OpenMetadataApplicationConfig applicationConfig) {
    SearchRepository searchRepository = Entity.getSearchRepository();
    if (searchRepository.getSearchClient().isClientAvailable()) {
      if (validateDataInsights()) {
        return new StepValidation()
            .withDescription(ValidationStepDescription.SEARCH.key)
            .withPassed(Boolean.TRUE)
            .withMessage(
                String.format(
                    "Connected to %s",
                    applicationConfig.getElasticSearchConfiguration().getHost()));
      } else {
        return new StepValidation()
            .withDescription(ValidationStepDescription.SEARCH.key)
            .withPassed(Boolean.FALSE)
            .withMessage(
                "Data Insights Application is Installed but it is not reachable or available");
      }
    } else {
      return new StepValidation()
          .withDescription(ValidationStepDescription.SEARCH.key)
          .withPassed(Boolean.FALSE)
          .withMessage("Search instance is not reachable or available");
    }
  }

  public record ReindexStatus(List<String> stalePending, int untrackedCount) {}

  public record SearchReindexStatus(
      List<String> stalePending,
      int untrackedCount,
      List<String> missingIndexes,
      List<String> orphanIndexes,
      boolean clusterHealthy,
      boolean driftComputed) {
    boolean reindexNeeded() {
      return !stalePending.isEmpty() || !missingIndexes.isEmpty();
    }

    boolean passed() {
      return driftComputed && !reindexNeeded() && clusterHealthy;
    }
  }

  static ReindexStatus classifyReindexStatus(
      Map<String, MappingDriftState> drift, Set<String> existingIndexes) {
    List<String> stalePending = new ArrayList<>();
    int untrackedCount = 0;
    for (Map.Entry<String, MappingDriftState> entry : drift.entrySet()) {
      if (existingIndexes.contains(entry.getKey())) {
        if (entry.getValue() == MappingDriftState.STALE) {
          stalePending.add(entry.getKey());
        } else if (entry.getValue() == MappingDriftState.UNTRACKED) {
          untrackedCount++;
        }
      }
    }
    Collections.sort(stalePending);
    return new ReindexStatus(stalePending, untrackedCount);
  }

  static String buildReindexStatusMessage(SearchReindexStatus status) {
    StringBuilder message = new StringBuilder();
    appendReindexState(message, status);
    appendOrphanState(message, status.orphanIndexes());
    appendClusterState(message, status.clusterHealthy());
    return message.toString();
  }

  private static void appendReindexState(StringBuilder message, SearchReindexStatus status) {
    if (status.reindexNeeded()) {
      appendReindexNeeded(message, status);
    } else if (!status.driftComputed()) {
      message.append(
          "Could not determine reindex status: drift computation failed (see server logs).");
    } else {
      appendUpToDate(message, status.untrackedCount());
    }
  }

  private static void appendReindexNeeded(StringBuilder message, SearchReindexStatus status) {
    message.append("A reindex is required.");
    if (!status.stalePending().isEmpty()) {
      message.append(
          String.format(
              " %d index(es) built from an older mapping: %s.",
              status.stalePending().size(), status.stalePending()));
    }
    if (!status.missingIndexes().isEmpty()) {
      message.append(
          String.format(
              " %d expected index(es) missing: %s.",
              status.missingIndexes().size(), status.missingIndexes()));
    }
  }

  private static void appendUpToDate(StringBuilder message, int untrackedCount) {
    message.append("All deployed indexes were built from the current index mappings.");
    if (untrackedCount > 0) {
      message.append(
          String.format(
              " %d index(es) are not yet version-tracked; run a reindex to enable drift detection.",
              untrackedCount));
    }
  }

  private static void appendOrphanState(StringBuilder message, List<String> orphanIndexes) {
    if (orphanIndexes.isEmpty()) {
      message.append(" No orphan indexes.");
    } else {
      message.append(
          String.format(
              " %d orphan index(es) with no alias (safe to clean): %s.",
              orphanIndexes.size(), orphanIndexes));
    }
  }

  private static void appendClusterState(StringBuilder message, boolean clusterHealthy) {
    message.append(
        clusterHealthy ? " Cluster healthy." : " WARNING: search cluster health is degraded.");
  }

  @VisibleForTesting
  List<String> findOrphanIndexes(SearchRepository searchRepository) {
    List<String> orphans = new ArrayList<>();
    try {
      OrphanedIndexCleaner cleaner = new OrphanedIndexCleaner(Entity.getCollectionDAO());
      for (OrphanedIndexCleaner.OrphanedIndex orphan :
          cleaner.findOrphanedRebuildIndices(searchRepository.getSearchClient())) {
        orphans.add(orphan.indexName());
      }
    } catch (Exception e) {
      LOG.warn("Failed to check for orphan indexes: {}", e.getMessage());
    }
    return orphans;
  }

  private boolean isSearchClusterHealthy(SearchRepository searchRepository) {
    boolean healthy = true;
    try {
      SearchHealthStatus status = searchRepository.getSearchClient().getSearchHealthStatus();
      healthy =
          status != null && ServicesStatusJobHandler.HEALTHY_STATUS.equals(status.getStatus());
    } catch (Exception e) {
      LOG.warn("Failed to check search cluster health: {}", e.getMessage());
    }
    return healthy;
  }

  @VisibleForTesting
  List<String> findMissingIndexes(SearchRepository searchRepository) {
    List<String> missing = new ArrayList<>();
    boolean semanticSearchEnabled = searchRepository.isVectorEmbeddingEnabled();
    try {
      Map<String, IndexMapping> indexMap = searchRepository.getEntityIndexMap();
      for (Map.Entry<String, IndexMapping> entry : indexMap.entrySet()) {
        if ((!semanticSearchEnabled && VECTOR_EMBEDDING_INDEX_KEY.equals(entry.getKey()))
            || searchRepository.isIndexDisabled(entry.getKey())) {
          continue;
        }
        if (!searchRepository.indexExists(entry.getValue())) {
          missing.add(entry.getKey());
        }
      }
    } catch (Exception e) {
      LOG.warn("Failed to check for missing indexes: {}", e.getMessage());
    }
    return missing;
  }

  private StepValidation getSystemBotsValidation(
      OpenMetadataApplicationConfig applicationConfig, JwtFilter jwtFilter) {
    return EssentialSeedsStatus.toStep(
        ValidationStepDescription.SYSTEM_BOTS.key,
        "system bots",
        () -> currentBotProblems(applicationConfig, jwtFilter));
  }

  // For each seeded bot: it exists (seed report), and if it does, it can be used (token check).
  private List<String> currentBotProblems(
      OpenMetadataApplicationConfig applicationConfig, JwtFilter jwtFilter) {
    EssentialSeeds essentialSeeds = EssentialSeeds.getInstance();
    EssentialSeedReport report = essentialSeeds.report(SYSTEM_BOT_TYPES);
    List<String> present = presentBots(essentialSeeds.expectedNames(Entity.BOT), report);
    return systemBotProblems(
        report, botTokenCheck.unusableBots(present, applicationConfig, jwtFilter));
  }

  // Bots and their bot users share a name, stored lowercase for users; either one missing means
  // no connection can be built, and the seed report already lists it.
  static List<String> presentBots(List<String> seededBots, EssentialSeedReport report) {
    Set<String> missing =
        report.missing().stream()
            .map(artifact -> artifact.name().toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());
    return seededBots.stream()
        .filter(botName -> !missing.contains(botName.toLowerCase(Locale.ROOT)))
        .toList();
  }

  static List<String> systemBotProblems(
      EssentialSeedReport report, List<UnusableBot> unusableBots) {
    return Stream.concat(
            EssentialSeedsStatus.describe(report).stream(),
            unusableBots.stream()
                .map(bot -> String.format(UNUSABLE_TOKEN_LINE, bot.name(), bot.problem().reason)))
        .toList();
  }

  private StepValidation getReindexStatusValidation() {
    SearchRepository searchRepository = Entity.getSearchRepository();
    StepValidation result;
    if (searchRepository.getSearchClient().isClientAvailable()) {
      result = buildReindexStepValidation(computeSearchReindexStatus(searchRepository));
    } else {
      result =
          new StepValidation()
              .withDescription(ValidationStepDescription.SEARCH_REINDEX.key)
              .withPassed(Boolean.TRUE)
              .withMessage("Skipped: search instance is not reachable.");
    }
    return result;
  }

  static StepValidation buildReindexStepValidation(SearchReindexStatus status) {
    return new StepValidation()
        .withDescription(ValidationStepDescription.SEARCH_REINDEX.key)
        .withPassed(status.passed())
        .withMessage(buildReindexStatusMessage(status));
  }

  private SearchReindexStatus computeSearchReindexStatus(SearchRepository searchRepository) {
    List<String> missingIndexes = findMissingIndexes(searchRepository);
    List<String> orphanIndexes = findOrphanIndexes(searchRepository);
    boolean clusterHealthy = isSearchClusterHealthy(searchRepository);
    DriftResult drift = computeMappingDrift(searchRepository, missingIndexes);
    return new SearchReindexStatus(
        drift.status().stalePending(),
        drift.status().untrackedCount(),
        missingIndexes,
        orphanIndexes,
        clusterHealthy,
        drift.computed());
  }

  private record DriftResult(ReindexStatus status, boolean computed) {}

  private DriftResult computeMappingDrift(
      SearchRepository searchRepository, List<String> missingIndexes) {
    ReindexStatus status = new ReindexStatus(new ArrayList<>(), 0);
    boolean computed = false;
    try {
      IndexMappingVersionTracker tracker =
          IndexMappingVersionTracker.create(Entity.getCollectionDAO());
      Set<String> existingIndexes = existingTrackedIndexes(searchRepository, missingIndexes);
      status = classifyReindexStatus(tracker.computeDrift(), existingIndexes);
      computed = true;
    } catch (Exception e) {
      LOG.warn("Failed to compute search mapping drift: {}", e.getMessage());
    }
    return new DriftResult(status, computed);
  }

  @VisibleForTesting
  static Set<String> existingTrackedIndexes(
      SearchRepository searchRepository, List<String> missingIndexes) {
    Set<String> existingIndexes = new HashSet<>(searchRepository.getEntityIndexMap().keySet());
    existingIndexes.removeAll(missingIndexes);
    if (!searchRepository.isVectorEmbeddingEnabled()) {
      existingIndexes.remove(VECTOR_EMBEDDING_INDEX_KEY);
    }
    // A turned-off index is absent, so comparing its stored mapping hash would report false drift.
    existingIndexes.removeIf(searchRepository::isIndexDisabled);
    return existingIndexes;
  }

  private boolean validateDataInsights() {
    boolean isValid = false;

    AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
    try {
      App dataInsightsApp =
          appRepository.getByName(null, "DataInsightsApplication", EntityUtil.Fields.EMPTY_FIELDS);

      SearchRepository searchRepository = Entity.getSearchRepository();
      String dataStreamName = getDataStreamName(searchRepository.getClusterAlias(), Entity.TABLE);

      if (searchRepository.getSearchClient().isClientAvailable()
          && searchRepository.getSearchClient().indexExists(dataStreamName)) {
        isValid = true;
      }
    } catch (EntityNotFoundException e) {
      isValid = true;
      LOG.info("Data Insights Application is not installed. Skip Validation.");
    }
    return isValid;
  }

  private StepValidation getPipelineServiceClientValidation(
      OpenMetadataApplicationConfig applicationConfig,
      PipelineServiceClientInterface pipelineServiceClient) {
    if (pipelineServiceClient != null) {
      try {
        PipelineServiceClientResponse pipelineResponse = pipelineServiceClient.getServiceStatus();
        if (pipelineResponse.getCode() == 200) {
          return new StepValidation()
              .withDescription(ValidationStepDescription.PIPELINE_SERVICE_CLIENT.key)
              .withPassed(Boolean.TRUE)
              .withMessage(
                  String.format(
                      "%s is available at %s",
                      pipelineServiceClient.getPlatform(),
                      applicationConfig.getPipelineServiceClientConfiguration().getApiEndpoint()));
        } else {
          return new StepValidation()
              .withDescription(ValidationStepDescription.PIPELINE_SERVICE_CLIENT.key)
              .withPassed(Boolean.FALSE)
              .withMessage(pipelineResponse.getReason());
        }
      } catch (Exception e) {
        return new StepValidation()
            .withDescription(ValidationStepDescription.PIPELINE_SERVICE_CLIENT.key)
            .withPassed(Boolean.FALSE)
            .withMessage(e.getMessage());
      }
    }
    return new StepValidation()
        .withDescription(ValidationStepDescription.PIPELINE_SERVICE_CLIENT.key)
        .withPassed(Boolean.FALSE)
        .withMessage("Pipeline client disabled, please check configuration");
  }

  private StepValidation getJWKsValidation(
      OpenMetadataApplicationConfig applicationConfig, JwtFilter jwtFilter) {
    StepValidation result;
    try {
      jwtFilter.verifySignatureOnly(
          BotTokenCheck.decryptedToken(applicationConfig, Entity.INGESTION_BOT_NAME));
      result =
          new StepValidation()
              .withDescription(ValidationStepDescription.JWT_TOKEN.key)
              .withPassed(Boolean.TRUE)
              .withMessage("Ingestion Bot token has been validated");
    } catch (Exception e) {
      // A JWKS key lookup throws the checked JwkException through verifySignatureOnly, which does
      // not declare it.
      result =
          new StepValidation()
              .withDescription(ValidationStepDescription.JWT_TOKEN.key)
              .withPassed(Boolean.FALSE)
              .withMessage(e.getMessage());
    }
    return result;
  }

  private StepValidation getMigrationValidation(
      MigrationValidationClient migrationValidationClient) {
    List<String> currentVersions = migrationValidationClient.getCurrentVersions();
    // Compare regardless of ordering
    if (new HashSet<>(currentVersions)
        .equals(new HashSet<>(migrationValidationClient.getExpectedMigrationList()))) {
      return new StepValidation()
          .withDescription(ValidationStepDescription.MIGRATION.key)
          .withPassed(Boolean.TRUE)
          .withMessage(String.format("Executed migrations: %s", currentVersions));
    }
    List<String> missingVersions =
        new ArrayList<>(migrationValidationClient.getExpectedMigrationList());
    missingVersions.removeAll(currentVersions);

    List<String> unexpectedVersions = new ArrayList<>(currentVersions);
    unexpectedVersions.removeAll(migrationValidationClient.getExpectedMigrationList());

    return new StepValidation()
        .withDescription(ValidationStepDescription.MIGRATION.key)
        .withPassed(Boolean.FALSE)
        .withMessage(
            String.format(
                "Missing migrations that were not executed %s. Unexpected executed migrations %s",
                missingVersions, unexpectedVersions));
  }

  /**
   * Drops the operations of a security configuration patch that the provider the patch leaves in
   * place does not use: a block of another provider, or a client type for SAML. That provider is
   * the one the patch switches to, if it switches. A patch none of whose changes apply is refused,
   * since saving it would report success for nothing (ADR:2026-11-12-a-security-configuration-save-applies-in-full-or-is-refused).
   */
  public JsonPatch filterInvalidPatchOperations(
      JsonPatch patch, SecurityConfiguration currentConfig) {
    JsonArray operations = patch.toJsonArray();
    String provider = providerAfter(operations, currentConfig);
    JsonArrayBuilder kept = Json.createArrayBuilder();
    List<JsonObject> dropped = new ArrayList<>();
    for (JsonValue value : operations) {
      if (value instanceof JsonObject operation
          && !appliesToProvider(provider, operation.getString(PATCH_PATH, ""))) {
        dropped.add(operation);
      } else {
        kept.add(value);
      }
    }
    LOG.debug(
        "Security config patch for provider {}: {} operations, {} dropped",
        provider,
        operations.size(),
        dropped.size());
    requireSomethingApplies(provider, operations.size(), dropped);
    return Json.createPatch(kept.build());
  }

  /** The provider the patched configuration will have. */
  private static String providerAfter(JsonArray operations, SecurityConfiguration currentConfig) {
    AuthenticationConfiguration current = currentConfig.getAuthenticationConfiguration();
    String provider =
        current == null || current.getProvider() == null ? null : current.getProvider().value();
    for (JsonValue value : operations) {
      if (value instanceof JsonObject operation && setsTheProvider(operation)) {
        provider = operation.getString(PATCH_VALUE);
      }
    }
    return provider;
  }

  private static boolean setsTheProvider(JsonObject operation) {
    return PROVIDER_PATCH_PATH.equals(operation.getString(PATCH_PATH, ""))
        && PROVIDER_SETTING_OPERATIONS.contains(operation.getString(PATCH_OPERATION, ""))
        && operation.get(PATCH_VALUE) instanceof JsonString;
  }

  private boolean appliesToProvider(String provider, String path) {
    boolean isSaml = SAML_PROVIDER.equalsIgnoreCase(provider);
    boolean appliesToSaml =
        !path.contains(CLIENT_TYPE_FIELD) && !path.contains(OIDC_CONFIGURATION_FIELD);
    boolean isForAnotherProvider =
        path.contains(SAML_CONFIGURATION_FIELD)
            || (!isOidcProvider(provider) && path.contains(OIDC_CONFIGURATION_FIELD));
    return isSaml ? appliesToSaml : !isForAnotherProvider;
  }

  /**
   * Removing another provider's block changes nothing, which is how the SSO page tidies a saved
   * configuration; asking for a value the provider ignores is refused when nothing else applies.
   */
  private static void requireSomethingApplies(
      String provider, int operationCount, List<JsonObject> dropped) {
    boolean asksForIgnoredValues =
        dropped.stream()
            .anyMatch(
                operation -> !REMOVE_OPERATION.equals(operation.getString(PATCH_OPERATION, "")));
    if (dropped.size() == operationCount && asksForIgnoredValues) {
      // A web-application error, which the security config endpoints answer with its own status.
      throw new jakarta.ws.rs.BadRequestException(
          String.format(
              "The %s provider does not use %s, so the patch changes nothing",
              provider,
              dropped.stream()
                  .map(operation -> operation.getString(PATCH_PATH, ""))
                  .collect(Collectors.joining(", "))));
    }
  }

  /**
   * The checks of {@link #validateSecurityConfiguration} that need no network: settings the active
   * provider can never apply. A PUT, which skips the full validation, still makes these.
   */
  public FieldError applicabilityError(SecurityConfiguration config) {
    AuthenticationConfiguration authConfig = config.getAuthenticationConfiguration();
    AuthProvider provider = authConfig == null ? null : authConfig.getProvider();
    FieldError error = null;
    if (provider == AuthProvider.SAML && authConfig.getSamlConfiguration() != null) {
      error = SamlValidator.validateSecurityConfiguration(authConfig.getSamlConfiguration());
    } else if (SecurityConfigurationManager.isOidcProvider(provider)
        && authConfig.getClientType() == ClientType.CONFIDENTIAL) {
      // Only an OIDC provider uses the OIDC block: one left over from an earlier setup is not
      // shown on the LDAP or Basic page, so it must not block their saves.
      error =
          AuthenticationCodeFlowHandler.unusableClientAuthentication(
                  authConfig.getOidcConfiguration())
              .map(
                  reason ->
                      ValidationErrorBuilder.createFieldError(
                          FieldPaths.OIDC_CLIENT_AUTHENTICATION_METHOD, reason))
              .orElse(null);
    }
    return error;
  }

  private boolean isOidcProvider(String provider) {
    return provider != null
        && (provider.toLowerCase().contains("oidc")
            || "google".equalsIgnoreCase(provider)
            || "azure".equalsIgnoreCase(provider)
            || "okta".equalsIgnoreCase(provider)
            || "auth0".equalsIgnoreCase(provider)
            || "aws-cognito".equalsIgnoreCase(provider)
            || "custom-oidc".equalsIgnoreCase(provider));
  }

  public SecurityValidationResponse validateSecurityConfiguration(
      SecurityConfiguration securityConfig,
      OpenMetadataApplicationConfig applicationConfig,
      String currentUsername) {
    List<FieldError> errors = new ArrayList<>();

    try {
      if (securityConfig.getAuthenticationConfiguration() != null) {
        AuthenticationConfiguration authConfig = securityConfig.getAuthenticationConfiguration();

        // publicKeyUrls is derived from discoveryUri for confidential clients, so refresh it first
        // or an updated discoveryUri gets rejected against the previously stored JWKS URL.
        syncPublicKeyUrlsFromDiscovery(authConfig);

        // First validate all required fields from AuthenticationConfiguration schema
        FieldError baseError = validateAuthenticationConfigurationBaseFields(authConfig);
        if (baseError != null) {
          errors.add(baseError);
        }

        if (authConfig.getProvider() != null) {
          FieldError providerError = null;
          switch (authConfig.getProvider()) {
            case CUSTOM_OIDC:
            case OKTA:
            case AZURE:
            case GOOGLE:
            case AWS_COGNITO:
            case AUTH_0:
              // Always validate OIDC providers - validators handle public/confidential clients
              providerError =
                  validateOidcConfiguration(
                      authConfig, securityConfig.getAuthorizerConfiguration());
              break;
            case LDAP:
              if (authConfig.getLdapConfiguration() != null) {
                providerError = validateLdapConfiguration(authConfig.getLdapConfiguration());
              }
              break;
            case SAML:
              if (authConfig.getSamlConfiguration() != null) {
                providerError =
                    validateSamlConfiguration(authConfig.getSamlConfiguration(), applicationConfig);
              }
              break;
            default:
              providerError =
                  ValidationErrorBuilder.createFieldError(
                      FieldPaths.AUTH_PROVIDER, "Unknown provider: " + authConfig.getProvider());
          }
          if (providerError != null) {
            errors.add(providerError);
          }
        }
      }

      // Validate Authorizer configuration
      if (securityConfig.getAuthorizerConfiguration() != null) {
        FieldError authzError =
            validateAuthorizerConfiguration(
                securityConfig.getAuthorizerConfiguration(), currentUsername);
        if (authzError != null) {
          errors.add(authzError);
        }
      }

      SecurityValidationResponse response = new SecurityValidationResponse();
      if (errors.isEmpty()) {
        response.setStatus(SecurityValidationResponse.Status.SUCCESS);
      } else {
        response.setStatus(SecurityValidationResponse.Status.FAILED);
        response.setErrors(errors);
      }
      return response;
    } catch (Exception e) {
      LOG.error("Security configuration validation failed", e);
      errors.add(
          ValidationErrorBuilder.createFieldError(
              "general", "Validation failed: " + e.getMessage()));
      return new SecurityValidationResponse()
          .withStatus(SecurityValidationResponse.Status.FAILED)
          .withErrors(errors);
    }
  }

  /**
   * Validates an update to the stored security configuration. An update that changes nothing but
   * {@link #UNCHECKED_LOGIN_SWITCHES} (the SSO page's self-signup switch, say) is not validated: no
   * check reads what it changed, and a configuration stored before field validation existed can
   * fail checks such an update never touches (#28379). Any other update is validated in full and
   * rejected on any error, an older one included, because validators stop at the first failure and
   * an older error can hide one the update introduces.
   */
  public SecurityValidationResponse validateSecurityConfigurationChange(
      SecurityConfiguration storedConfig,
      SecurityConfiguration updatedConfig,
      OpenMetadataApplicationConfig applicationConfig,
      String currentUsername) {
    return changesOnlyUncheckedLoginSwitches(storedConfig, updatedConfig)
        ? new SecurityValidationResponse().withStatus(SecurityValidationResponse.Status.SUCCESS)
        : validateSecurityConfiguration(updatedConfig, applicationConfig, currentUsername);
  }

  private static boolean changesOnlyUncheckedLoginSwitches(
      SecurityConfiguration storedConfig, SecurityConfiguration updatedConfig) {
    return Objects.equals(
            storedConfig.getAuthorizerConfiguration(), updatedConfig.getAuthorizerConfiguration())
        && Objects.equals(
            checkedAuthenticationSettings(storedConfig),
            checkedAuthenticationSettings(updatedConfig));
  }

  private static JsonNode checkedAuthenticationSettings(SecurityConfiguration config) {
    JsonNode settings = JsonUtils.valueToTree(config.getAuthenticationConfiguration());
    if (settings instanceof ObjectNode fields) {
      fields.remove(UNCHECKED_LOGIN_SWITCHES);
    }
    return settings;
  }

  private FieldError validateAuthenticationConfigurationBaseFields(
      AuthenticationConfiguration authConfig) {
    try {
      if (authConfig.getProvider() == null) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.AUTH_PROVIDER, "Provider is required");
      }

      // openmetadata.yaml defines providerName for custom OIDC only and leaves it empty otherwise.
      if (authConfig.getProvider() == AuthProvider.CUSTOM_OIDC
          && nullOrEmpty(authConfig.getProviderName())) {
        return ValidationErrorBuilder.createFieldError(
            "authenticationConfiguration.providerName", "Provider name is required");
      }

      boolean hasEmailClaim = !nullOrEmpty(authConfig.getEmailClaim());
      boolean hasJwtPrincipalClaims =
          authConfig.getJwtPrincipalClaims() != null
              && !authConfig.getJwtPrincipalClaims().isEmpty();
      if (!hasEmailClaim && !hasJwtPrincipalClaims) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.AUTH_EMAIL_CLAIM,
            "Either 'emailClaim' or 'jwtPrincipalClaims' must be configured for identity resolution");
      }

      boolean isLdapOrSaml =
          authConfig.getProvider() == AuthProvider.LDAP
              || authConfig.getProvider() == AuthProvider.SAML;

      if (!isLdapOrSaml) {
        // For confidential clients, publicKeyUrls is auto-populated from discovery document
        // Only require it for public clients
        boolean isConfidentialClient = authConfig.getClientType() == ClientType.CONFIDENTIAL;
        if (!isConfidentialClient
            && (authConfig.getPublicKeyUrls() == null || authConfig.getPublicKeyUrls().isEmpty())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.AUTH_PUBLIC_KEY_URLS, "Public key URLs are required");
        }

        if (nullOrEmpty(authConfig.getAuthority())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.AUTH_AUTHORITY, "Authority is required");
        }

        if (nullOrEmpty(authConfig.getCallbackUrl())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.AUTH_CALLBACK_URL, "Callback URL is required");
        }

        if (nullOrEmpty(authConfig.getClientId())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.AUTH_CLIENT_ID, "Client ID is required");
        }
      }

      if (authConfig.getJwtPrincipalClaimsMapping() != null
          && !authConfig.getJwtPrincipalClaimsMapping().isEmpty()) {
        try {
          Map<String, String> claimsMapping =
              listOrEmpty(authConfig.getJwtPrincipalClaimsMapping()).stream()
                  .map(s -> s.split(":"))
                  .collect(Collectors.toMap(s -> s[0], s -> s[1]));
          SecurityUtil.validatePrincipalClaimsMapping(claimsMapping);
        } catch (Exception e) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.AUTH_JWT_PRINCIPAL_CLAIMS_MAPPING, e.getMessage());
        }
      }

      return null; // No errors - validation passed
    } catch (Exception e) {
      return ValidationErrorBuilder.createFieldError("", e.getMessage());
    }
  }

  private FieldError validateOidcConfiguration(
      AuthenticationConfiguration authConfig, AuthorizerConfiguration authzConfig) {
    try {
      OidcClientConfig oidcConfig = authConfig.getOidcConfiguration();
      FieldError tokenValidityError = validateOidcTokenValidity(oidcConfig);
      if (tokenValidityError != null) {
        return tokenValidityError;
      }

      String clientType = String.valueOf(authConfig.getClientType()).toLowerCase();
      if ("confidential".equals(clientType)) {
        if (oidcConfig == null) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.OIDC_CLIENT_ID, "OIDC configuration is required");
        }

        if (nullOrEmpty(oidcConfig.getId())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.OIDC_CLIENT_ID, "Client ID is required");
        }
        if (nullOrEmpty(oidcConfig.getSecret())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.OIDC_CLIENT_SECRET, "Client secret is required");
        }
        if (nullOrEmpty(oidcConfig.getDiscoveryUri()) && nullOrEmpty(oidcConfig.getServerUrl())) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.OIDC_DISCOVERY_URI, "Discovery URI or Server URL is required");
        }
      } else if ("public".equals(clientType)) {
        LOG.debug("Public client detected - oidcConfiguration is optional");
      }

      // Provider-specific enhanced validation
      String provider = String.valueOf(authConfig.getProvider());
      FieldError providerValidation = null;

      switch (provider.toLowerCase()) {
        case "azure":
          AzureAuthValidator azureValidator = new AzureAuthValidator();
          FieldError azureResult =
              azureValidator.validateAzureConfiguration(
                  authConfig, authConfig.getOidcConfiguration());
          if (azureResult != null) {
            providerValidation = azureResult;
          }
          break;

        case "google":
          GoogleAuthValidator googleValidator = new GoogleAuthValidator();
          FieldError googleResult =
              googleValidator.validateGoogleConfiguration(
                  authConfig, authConfig.getOidcConfiguration());
          if (googleResult != null) {
            providerValidation = googleResult;
          }
          break;

        case "okta":
          OktaAuthValidator oktaValidator = new OktaAuthValidator();
          FieldError oktaResult =
              oktaValidator.validateOktaConfiguration(
                  authConfig, authConfig.getOidcConfiguration());
          if (oktaResult != null) {
            // Okta validator now returns FieldError directly - no need for field path mapping
            providerValidation = oktaResult;
          }
          break;

        case "auth0":
          Auth0Validator auth0Validator = new Auth0Validator();
          FieldError auth0Result =
              auth0Validator.validateAuth0Configuration(
                  authConfig, authConfig.getOidcConfiguration());
          if (auth0Result != null) {
            providerValidation = auth0Result;
          }
          break;

        case "aws-cognito":
          CognitoAuthValidator cognitoValidator = new CognitoAuthValidator();
          FieldError cognitoResult =
              cognitoValidator.validateCognitoConfiguration(
                  authConfig, authConfig.getOidcConfiguration());
          if (cognitoResult != null) {
            providerValidation = cognitoResult;
          }
          break;

        case "custom-oidc":
          CustomOidcValidator customOidcValidator = new CustomOidcValidator();
          FieldError customResult =
              customOidcValidator.validateCustomOidcConfiguration(
                  authConfig, authConfig.getOidcConfiguration());
          if (customResult != null) {
            providerValidation = customResult;
          }
          break;

        default:
          LOG.warn("Unknown provider type for enhanced validation: {}", provider);
      }

      if (providerValidation != null) {
        return providerValidation;
      }

      // Only a confidential client runs the code flow on the server. A public client signs in from
      // the browser and never builds an OIDC client from its oidcConfiguration, which is often the
      // yaml's placeholder with no client id or secret.
      if ("confidential".equals(clientType)) {
        try {
          AuthenticationCodeFlowHandler.validateConfig(authConfig, authzConfig);
        } catch (Exception e) {
          // Return error if validation fails
          return ValidationErrorBuilder.createFieldError(
              "authenticationConfiguration.oidcConfiguration",
              "OIDC flow validation failed: " + e.getMessage());
        }
      } else {
        LOG.debug("Skipping AuthenticationCodeFlowHandler validation for public client");
      }

      return null; // No errors - validation passed
    } catch (Exception e) {
      return ValidationErrorBuilder.createFieldError("", e.getMessage());
    }
  }

  @VisibleForTesting
  static FieldError validateOidcTokenValidity(OidcClientConfig oidcConfig) {
    if (oidcConfig != null
        && TokenValidityResolver.isConfiguredInvalid(oidcConfig.getTokenValidity())) {
      return ValidationErrorBuilder.createFieldError(
          FieldPaths.OIDC_TOKEN_VALIDITY, TokenValidityResolver.VALIDATION_MESSAGE);
    }
    return null;
  }

  @VisibleForTesting
  static FieldError validateSamlTokenValidity(SamlSSOClientConfig samlConfig) {
    SamlSecurityConfig samlSecurity = samlConfig == null ? null : samlConfig.getSecurity();
    if (samlSecurity != null
        && TokenValidityResolver.isConfiguredInvalid(samlSecurity.getTokenValidity())) {
      return ValidationErrorBuilder.createFieldError(
          FieldPaths.SAML_SECURITY_TOKEN_VALIDITY, TokenValidityResolver.VALIDATION_MESSAGE);
    }
    return null;
  }

  /**
   * Re-derives publicKeyUrls from the OIDC discovery document for confidential clients, where the
   * field is not user-editable. Runs on every save and validate so that changing discoveryUri does
   * not leave a stale JWKS URL behind. A discovery failure is logged and leaves the current value
   * untouched, so a transient outage never wipes a working configuration.
   */
  public void syncPublicKeyUrlsFromDiscovery(AuthenticationConfiguration authConfig) {
    if (authConfig == null) {
      return;
    }

    // Only auto-populate for OIDC providers with confidential client type
    boolean isOidcProvider =
        authConfig.getProvider() == AuthProvider.CUSTOM_OIDC
            || authConfig.getProvider() == AuthProvider.GOOGLE
            || authConfig.getProvider() == AuthProvider.AZURE
            || authConfig.getProvider() == AuthProvider.OKTA
            || authConfig.getProvider() == AuthProvider.AUTH_0
            || authConfig.getProvider() == AuthProvider.AWS_COGNITO;

    boolean isConfidentialClient = authConfig.getClientType() == ClientType.CONFIDENTIAL;

    if (!isOidcProvider || !isConfidentialClient) {
      LOG.debug("Skipping publicKeyUrls resolution - not OIDC confidential client");
      return;
    }

    // In ENV mode the deployment sets the keys; replacing them would make every save a 409.
    if (SettingsWriteGuard.isDeploymentOwned(
        SettingsType.AUTHENTICATION_CONFIGURATION, PUBLIC_KEY_URLS_PATH)) {
      LOG.debug("Keeping publicKeyUrls: the deployment configuration owns them");
      return;
    }

    OidcClientConfig oidcConfig = authConfig.getOidcConfiguration();
    if (oidcConfig == null || nullOrEmpty(oidcConfig.getDiscoveryUri())) {
      LOG.warn("Cannot resolve publicKeyUrls - missing oidcConfiguration or discoveryUri");
      return;
    }

    try {
      OidcDiscoveryValidator discoveryValidator = new OidcDiscoveryValidator();
      discoveryValidator.syncPublicKeyUrlsFromDiscovery(oidcConfig.getDiscoveryUri(), authConfig);
      LOG.info(
          "Resolved publicKeyUrls from discovery document for provider: {}",
          authConfig.getProvider());
    } catch (Exception e) {
      LOG.error("Failed to resolve publicKeyUrls from discovery: {}", e.getMessage(), e);
    }
  }

  private FieldError validateLdapConfiguration(LdapConfiguration ldapConfig) {
    try {
      // Validate required fields from JSON schema
      if (nullOrEmpty(ldapConfig.getHost())) {
        return ValidationErrorBuilder.createFieldError(FieldPaths.LDAP_HOST, "Host is required");
      }
      if (ldapConfig.getPort() == null
          || ldapConfig.getPort() <= 0
          || ldapConfig.getPort() > 65535) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.LDAP_PORT, "Valid port (1-65535) is required");
      }
      if (nullOrEmpty(ldapConfig.getDnAdminPrincipal())) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.LDAP_DN_ADMIN_PRINCIPAL, "Admin DN is required");
      }
      if (nullOrEmpty(ldapConfig.getDnAdminPassword())) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.LDAP_DN_ADMIN_PASSWORD, "Admin password is required");
      }
      if (nullOrEmpty(ldapConfig.getUserBaseDN())) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.LDAP_USER_BASE_DN, "User base DN is required");
      }
      if (nullOrEmpty(ldapConfig.getMailAttributeName())) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.LDAP_MAIL_ATTRIBUTE, "Mail attribute name is required");
      }

      // Validate authRolesMapping JSON if provided - but only if we have group configuration
      // Note: We validate this before LDAP connection to fail fast on JSON issues
      Map<String, List<String>> roleMapping = null;
      if (!nullOrEmpty(ldapConfig.getAuthRolesMapping())) {
        try {
          roleMapping =
              JsonUtils.readValue(ldapConfig.getAuthRolesMapping(), new TypeReference<>() {});

          // Validate that mapped roles exist in OpenMetadata
          RoleRepository roleRepo = (RoleRepository) Entity.getEntityRepository(Entity.ROLE);
          List<String> invalidRoles = new ArrayList<>();

          for (Map.Entry<String, List<String>> entry : roleMapping.entrySet()) {
            for (String roleName : entry.getValue()) {
              // Skip admin role name check as it's a special marker
              if (!roleName.equals(ldapConfig.getRoleAdminName())) {
                try {
                  roleRepo.getByName(null, roleName, roleRepo.getFields("id,name"));
                } catch (EntityNotFoundException e) {
                  invalidRoles.add(roleName);
                }
              }
            }
          }

          if (!invalidRoles.isEmpty()) {
            return ValidationErrorBuilder.createFieldError(
                FieldPaths.LDAP_AUTH_ROLES_MAPPING,
                "The following roles do not exist in OpenMetadata: "
                    + String.join(", ", invalidRoles)
                    + ". Please create these roles first or use existing role names.");
          }
        } catch (Exception e) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.LDAP_AUTH_ROLES_MAPPING,
              "Invalid JSON format in role mapping: " + e.getMessage());
        }
      }

      // Test LDAP connection
      LDAPConnection connection = null;
      try {
        LDAPConnectionOptions connectionOptions = new LDAPConnectionOptions();
        connectionOptions.setConnectTimeoutMillis(5000);
        connectionOptions.setResponseTimeoutMillis(5000);

        if (Boolean.TRUE.equals(ldapConfig.getSslEnabled())) {
          LdapUtil ldapUtil = new LdapUtil();
          SSLUtil sslUtil =
              new SSLUtil(ldapUtil.getLdapSSLConnection(ldapConfig, connectionOptions));
          connection =
              new LDAPConnection(
                  sslUtil.createSSLSocketFactory(),
                  connectionOptions,
                  ldapConfig.getHost(),
                  ldapConfig.getPort(),
                  ldapConfig.getDnAdminPrincipal(),
                  ldapConfig.getDnAdminPassword());
        } else {
          connection =
              new LDAPConnection(
                  connectionOptions,
                  ldapConfig.getHost(),
                  ldapConfig.getPort(),
                  ldapConfig.getDnAdminPrincipal(),
                  ldapConfig.getDnAdminPassword());
        }

        // Test user base DN exists
        SearchResult searchResult =
            connection.search(ldapConfig.getUserBaseDN(), SearchScope.BASE, "(objectClass=*)");
        if (searchResult.getEntryCount() == 0) {
          return ValidationErrorBuilder.createFieldError(
              FieldPaths.LDAP_USER_BASE_DN, "User base DN does not exist");
        }

        // Validate mail attribute by searching for a test user
        if (!nullOrEmpty(ldapConfig.getMailAttributeName())) {
          try {
            SearchResult userSearchResult =
                connection.search(
                    ldapConfig.getUserBaseDN(),
                    SearchScope.SUB,
                    "(objectClass=*)",
                    ldapConfig.getMailAttributeName());

            if (userSearchResult.getEntryCount() > 0) {
              // Check if at least one user has the mail attribute
              boolean mailAttributeFound = false;
              for (int i = 0; i < Math.min(userSearchResult.getEntryCount(), 10); i++) {
                if (userSearchResult
                        .getSearchEntries()
                        .get(i)
                        .hasAttribute(ldapConfig.getMailAttributeName())
                    && !nullOrEmpty(
                        userSearchResult
                            .getSearchEntries()
                            .get(i)
                            .getAttributeValue(ldapConfig.getMailAttributeName()))) {
                  mailAttributeFound = true;
                  break;
                }
              }

              if (!mailAttributeFound) {
                return ValidationErrorBuilder.createFieldError(
                    FieldPaths.LDAP_MAIL_ATTRIBUTE,
                    "Mail attribute '"
                        + ldapConfig.getMailAttributeName()
                        + "' not found on any users in user base DN. "
                        + "Please verify the attribute name is correct. "
                        + "Common values: 'mail', 'email', 'userPrincipalName'");
              }
            }
          } catch (Exception e) {
            LOG.warn("Failed to validate mail attribute: {}", e.getMessage());
          }
        }

        // Validate group-related configuration if group base DN is provided
        if (!nullOrEmpty(ldapConfig.getGroupBaseDN())) {
          // 1. Validate group base DN exists
          try {
            SearchResult groupBaseDnResult =
                connection.search(ldapConfig.getGroupBaseDN(), SearchScope.BASE, "(objectClass=*)");
            if (groupBaseDnResult.getEntryCount() == 0) {
              return ValidationErrorBuilder.createFieldError(
                  FieldPaths.LDAP_GROUP_BASE_DN, "Group base DN does not exist in LDAP directory");
            }
          } catch (Exception e) {
            return ValidationErrorBuilder.createFieldError(
                FieldPaths.LDAP_GROUP_BASE_DN,
                "Failed to validate group base DN: " + e.getMessage());
          }

          // 2. Validate group attribute name and value together
          if (!nullOrEmpty(ldapConfig.getGroupAttributeName())
              && !nullOrEmpty(ldapConfig.getGroupAttributeValue())) {
            try {
              String groupFilter =
                  "("
                      + ldapConfig.getGroupAttributeName()
                      + "="
                      + ldapConfig.getGroupAttributeValue()
                      + ")";
              SearchResult groupFilterResult =
                  connection.search(ldapConfig.getGroupBaseDN(), SearchScope.SUB, groupFilter, "*");

              if (groupFilterResult.getEntryCount() == 0) {
                return ValidationErrorBuilder.createFieldError(
                    FieldPaths.LDAP_GROUP_ATTRIBUTE_NAME,
                    "No groups found with "
                        + ldapConfig.getGroupAttributeName()
                        + "="
                        + ldapConfig.getGroupAttributeValue()
                        + ". "
                        + "Common values: groupAttributeName='objectClass' with "
                        + "groupAttributeValue='groupOfNames' or 'groupOfUniqueNames'");
              }

              // 3. Validate group member attribute exists on group objects
              if (!nullOrEmpty(ldapConfig.getGroupMemberAttributeName())) {
                boolean memberAttributeFound = false;
                for (int i = 0;
                    i < Math.min(groupFilterResult.getEntryCount(), 5);
                    i++) { // Check first 5 groups
                  if (groupFilterResult
                      .getSearchEntries()
                      .get(i)
                      .hasAttribute(ldapConfig.getGroupMemberAttributeName())) {
                    memberAttributeFound = true;
                    break;
                  }
                }

                if (!memberAttributeFound) {
                  return ValidationErrorBuilder.createFieldError(
                      FieldPaths.LDAP_GROUP_MEMBER_ATTRIBUTE_NAME,
                      "Group member attribute '"
                          + ldapConfig.getGroupMemberAttributeName()
                          + "' not found on any groups. "
                          + "Common values: 'member' (for groupOfNames), 'uniqueMember' (for "
                          + "groupOfUniqueNames), 'memberUid' (for posixGroup)");
                }
              } else {
                return ValidationErrorBuilder.createFieldError(
                    FieldPaths.LDAP_GROUP_MEMBER_ATTRIBUTE_NAME,
                    "Group member attribute name is required when group base DN is configured. "
                        + "This attribute identifies users in group objects. "
                        + "Common values: 'member', 'uniqueMember', 'memberUid'");
              }

            } catch (Exception e) {
              return ValidationErrorBuilder.createFieldError(
                  FieldPaths.LDAP_GROUP_ATTRIBUTE_NAME,
                  "Failed to validate group filter: " + e.getMessage());
            }
          } else {
            // Group attribute name/value are required if group base DN is provided
            if (nullOrEmpty(ldapConfig.getGroupAttributeName())) {
              return ValidationErrorBuilder.createFieldError(
                  FieldPaths.LDAP_GROUP_ATTRIBUTE_NAME,
                  "Group attribute name is required when group base DN is configured. "
                      + "This identifies group objects in LDAP. "
                      + "Common value: 'objectClass'");
            }
            if (nullOrEmpty(ldapConfig.getGroupAttributeValue())) {
              return ValidationErrorBuilder.createFieldError(
                  FieldPaths.LDAP_GROUP_ATTRIBUTE_VALUE,
                  "Group attribute value is required when group base DN is configured. "
                      + "This specifies the type of group objects. "
                      + "Common values: 'groupOfNames', 'groupOfUniqueNames', 'posixGroup'");
            }
          }
        }

        // Validate that LDAP group DNs in role mapping actually exist in LDAP
        if (roleMapping != null
            && !roleMapping.isEmpty()
            && !nullOrEmpty(ldapConfig.getGroupBaseDN())) {
          List<String> invalidGroupDns = new ArrayList<>();

          for (String groupDn : roleMapping.keySet()) {
            try {
              // Try to retrieve the group by its DN
              SearchResult groupCheck =
                  connection.search(groupDn, SearchScope.BASE, "(objectClass=*)");
              if (groupCheck.getEntryCount() == 0) {
                invalidGroupDns.add(groupDn);
              }
            } catch (Exception e) {
              // Group DN doesn't exist or is invalid
              invalidGroupDns.add(groupDn + " (error: " + e.getMessage() + ")");
            }
          }

          if (!invalidGroupDns.isEmpty()) {
            return ValidationErrorBuilder.createFieldError(
                FieldPaths.LDAP_AUTH_ROLES_MAPPING,
                "The following LDAP group DNs do not exist in your LDAP directory: "
                    + String.join(", ", invalidGroupDns)
                    + ". Please verify the group DNs are correct. "
                    + "You can find correct group DNs in phpLDAPadmin by browsing to your groups.");
          }
        }

        return null; // No errors - validation passed
      } finally {
        if (connection != null && connection.isConnected()) {
          connection.close();
        }
      }
    } catch (Exception e) {
      return mapLdapExceptionToFieldError(e);
    }
  }

  /**
   * Ensures LDAP configuration fields have default values to prevent JSON PATCH errors. When
   * fields are null in the database and the UI tries to update them with "replace" operation, JSON
   * PATCH fails because "replace" requires the field to exist. By providing empty string defaults,
   * we make "replace" operations work correctly while keeping validation and authentication logic
   * safe (since nullOrEmpty() treats both null and "" as empty).
   */
  public void ensureLdapConfigDefaultValues(LdapConfiguration ldapConfig) {
    if (ldapConfig == null) {
      return;
    }

    // Ensure group-related fields have defaults to prevent JSON PATCH errors
    if (ldapConfig.getGroupAttributeName() == null) {
      ldapConfig.setGroupAttributeName("");
    }
    if (ldapConfig.getGroupAttributeValue() == null) {
      ldapConfig.setGroupAttributeValue("");
    }
    if (ldapConfig.getGroupMemberAttributeName() == null) {
      ldapConfig.setGroupMemberAttributeName("");
    }
    if (ldapConfig.getGroupBaseDN() == null) {
      ldapConfig.setGroupBaseDN("");
    }

    // Ensure other optional fields have defaults
    if (ldapConfig.getRoleAdminName() == null) {
      ldapConfig.setRoleAdminName("");
    }
    if (ldapConfig.getAllAttributeName() == null) {
      ldapConfig.setAllAttributeName("");
    }
    if (ldapConfig.getAuthRolesMapping() == null) {
      ldapConfig.setAuthRolesMapping("");
    }
  }

  private FieldError mapLdapExceptionToFieldError(Exception e) {
    String message = e.getMessage().toLowerCase();

    // UserBaseDN errors - "no such object" typically means the DN doesn't exist
    if (message.contains("no such object") || message.contains("32")) {
      return ValidationErrorBuilder.createFieldError(FieldPaths.LDAP_USER_BASE_DN, e.getMessage());
    }

    // Host-related errors
    if (message.contains("unknownhostexception") || message.contains("resolve address")) {
      return ValidationErrorBuilder.createFieldError(FieldPaths.LDAP_HOST, e.getMessage());
    }

    // Port-related errors
    if (message.contains("connection refused")
        || message.contains("connect error")
        || (message.contains("port") && message.contains("connect"))) {
      return ValidationErrorBuilder.createFieldError(FieldPaths.LDAP_PORT, e.getMessage());
    }

    // SSL-related errors
    if (message.contains("sslhandshakeexception")
        || message.contains("ssl")
        || message.contains("handshake")
        || message.contains("certificate")) {
      return ValidationErrorBuilder.createFieldError(FieldPaths.LDAP_SSL_ENABLED, e.getMessage());
    }

    // Authentication/credentials errors
    // Note: It's difficult to distinguish between wrong DN and wrong password from LDAP error alone
    // Both typically return "invalid credentials" (LDAP error code 49)
    // We map to dnAdminPassword since that's more commonly the issue
    if (message.contains("invalid credentials")
        || message.contains("authentication")
        || message.contains("bind failed")
        || message.contains("49")) {
      return ValidationErrorBuilder.createFieldError(
          FieldPaths.LDAP_DN_ADMIN_PASSWORD, e.getMessage());
    }

    // Invalid DN format errors
    if (message.contains("invalid dn") || message.contains("malformed")) {
      return ValidationErrorBuilder.createFieldError(
          FieldPaths.LDAP_DN_ADMIN_PRINCIPAL, e.getMessage());
    }

    // Generic LDAP configuration error for unmatched cases
    return ValidationErrorBuilder.createFieldError("", e.getMessage());
  }

  private FieldError validateSamlConfiguration(
      SamlSSOClientConfig samlConfig, OpenMetadataApplicationConfig applicationConfig) {
    try {
      FieldError tokenValidityError = validateSamlTokenValidity(samlConfig);
      if (tokenValidityError != null) {
        return tokenValidityError;
      }
      // Use enhanced SAML validator - this performs comprehensive validation
      // without affecting production settings
      SamlValidator samlValidator = new SamlValidator();
      return samlValidator.validateSamlConfiguration(
          null, samlConfig); // No errors - validation passed
    } catch (Exception e) {
      String fieldPath = determineFieldPathFromError("saml", e.getMessage());
      return ValidationErrorBuilder.createFieldError(
          fieldPath, "SAML validation failed: " + e.getMessage());
    }
  }

  private FieldError validateAuthorizerConfiguration(
      AuthorizerConfiguration authzConfig, String currentUsername) {
    try {
      // Validate required fields
      if (nullOrEmpty(authzConfig.getClassName())) {
        return ValidationErrorBuilder.createFieldError(
            "authorizerConfiguration.className", "Class name is required");
      }

      boolean hasAdminEmails =
          authzConfig.getAdminEmails() != null && !authzConfig.getAdminEmails().isEmpty();
      boolean hasAdminPrincipals =
          authzConfig.getAdminPrincipals() != null && !authzConfig.getAdminPrincipals().isEmpty();
      if (!hasAdminEmails && !hasAdminPrincipals) {
        return ValidationErrorBuilder.createFieldError(
            FieldPaths.AUTHZ_ADMIN_EMAILS,
            "Either 'adminEmails' or 'adminPrincipals' must be configured");
      }

      // Neither domain field is required: an empty allowedEmailDomains means "allow every
      // domain", and principalDomain falls back to SecurityUtil.DEFAULT_PRINCIPAL_DOMAIN, so
      // requiring one of them here would reject configurations that rely on those defaults.

      // Try to instantiate the authorizer class
      try {
        Class<?> authorizerClass = Class.forName(authzConfig.getClassName());
        if (!Authorizer.class.isAssignableFrom(authorizerClass)) {
          return ValidationErrorBuilder.createFieldError(
              "authorizerConfiguration.className", "Class does not implement Authorizer interface");
        }
      } catch (ClassNotFoundException e) {
        return ValidationErrorBuilder.createFieldError(
            "authorizerConfiguration.className", "Class not found");
      }

      return null; // No errors - validation passed
    } catch (Exception e) {
      return ValidationErrorBuilder.createFieldError("", e.getMessage());
    }
  }

  /**
   * Determine the specific field path based on the error message content.
   * This helps map generic error messages to specific form fields.
   */
  private String determineFieldPathFromError(String provider, String errorMessage) {
    String lowerCaseMessage = errorMessage.toLowerCase();

    // Special handling for specific error patterns first
    // Check for explicit "Invalid client ID" messages
    if (lowerCaseMessage.contains("invalid client id")
        || (lowerCaseMessage.contains("client id")
            && lowerCaseMessage.contains("not recognized"))) {
      return FieldPaths.OIDC_CLIENT_ID;
    }

    // "Invalid client credentials" - generic OAuth error that could be ID or secret
    if (lowerCaseMessage.contains("invalid client credentials")) {
      // For most providers, this typically indicates wrong secret when we can't be more specific
      // The error message usually mentions both ID and secret, making it ambiguous
      // We default to client secret as it's more commonly the issue
      return FieldPaths.OIDC_CLIENT_SECRET;
    }

    // Azure-specific: "Client is not authorized" typically means wrong client ID
    if (lowerCaseMessage.contains("client is not authorized")
        && "azure".equalsIgnoreCase(provider)) {
      return FieldPaths.OIDC_CLIENT_ID;
    }

    // Generic client ID mentions (check after more specific patterns)
    if (lowerCaseMessage.contains("client id")
        || lowerCaseMessage.contains("client_id")
        || lowerCaseMessage.contains("clientid")) {
      return FieldPaths.OIDC_CLIENT_ID;
    }

    if (lowerCaseMessage.contains("client secret")
        || lowerCaseMessage.contains("client_secret")
        || lowerCaseMessage.contains("clientsecret")
        || lowerCaseMessage.contains("invalid client secret")
        || (lowerCaseMessage.contains("secret") && lowerCaseMessage.contains("incorrect"))) {
      return FieldPaths.OIDC_CLIENT_SECRET;
    }

    // Check for Azure discovery URI issues
    if ("azure".equalsIgnoreCase(provider)
        && lowerCaseMessage.contains("invalid azure discovery uri")) {
      // Check if the error message shows that both expected and actual URIs have the same tenant
      // This would indicate the discovery URI format is wrong, not the tenant

      // Extract tenant patterns from the error message if possible
      // Look for the tenant GUID pattern in both expected and actual URIs
      Pattern tenantPattern =
          Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
      Matcher matcher = tenantPattern.matcher(errorMessage);

      List<String> tenantIds = new ArrayList<>();
      while (matcher.find()) {
        tenantIds.add(matcher.group());
      }

      // If we found multiple tenant IDs and they're all the same, it's a discovery URI format issue
      if (tenantIds.size() >= 2 && tenantIds.stream().distinct().count() == 1) {
        // Same tenant in expected and actual - problem is with discovery URI format
        return FieldPaths.OIDC_DISCOVERY_URI;
      }

      // Different tenants or couldn't determine - likely a tenant issue
      return "authenticationConfiguration.oidcConfiguration.tenant";
    }

    // Check for public key URL errors first (before discovery URI check)
    // since public key URL errors may contain the word "discovery" in the URL path
    if (lowerCaseMessage.contains("public key url")
        || lowerCaseMessage.contains("jwks endpoint")
        || lowerCaseMessage.contains("public key urls")) {
      return FieldPaths.AUTH_PUBLIC_KEY_URLS;
    }

    if (lowerCaseMessage.contains("discovery")
        || lowerCaseMessage.contains("discovery uri")
        || lowerCaseMessage.contains("discovery_uri")) {
      return FieldPaths.OIDC_DISCOVERY_URI;
    }
    if (lowerCaseMessage.contains("tenant") || lowerCaseMessage.contains("tenant id")) {
      return "authenticationConfiguration.oidcConfiguration.tenant";
    }
    if (lowerCaseMessage.contains("scope")) {
      return FieldPaths.OIDC_SCOPE;
    }
    if (lowerCaseMessage.contains("prompt")) {
      return FieldPaths.OIDC_PROMPT;
    }
    if (lowerCaseMessage.contains("callback") || lowerCaseMessage.contains("redirect")) {
      return FieldPaths.OIDC_CALLBACK_URL;
    }
    if (lowerCaseMessage.contains("authority")) {
      return FieldPaths.AUTH_AUTHORITY;
    }
    if (lowerCaseMessage.contains("audience")) {
      return "authenticationConfiguration.oidcConfiguration.audience";
    }

    // Provider-specific field mappings
    switch (provider.toLowerCase()) {
      case "google":
        if (lowerCaseMessage.contains("domain") || lowerCaseMessage.contains("hd parameter")) {
          return "authenticationConfiguration.oidcConfiguration.domain";
        }
        break;
      case "azure":
        if (lowerCaseMessage.contains("tenant")) {
          return "authenticationConfiguration.oidcConfiguration.tenant";
        }
        break;
      case "okta":
        if (lowerCaseMessage.contains("issuer") || lowerCaseMessage.contains("org url")) {
          return "authenticationConfiguration.oidcConfiguration.issuer";
        }
        break;
      case "auth0":
        if (lowerCaseMessage.contains("domain")) {
          return "authenticationConfiguration.oidcConfiguration.domain";
        }
        break;
      case "aws-cognito":
        if (lowerCaseMessage.contains("user pool")
            || lowerCaseMessage.contains("userpool")
            || lowerCaseMessage.contains("region")
            || lowerCaseMessage.contains("invalid aws region")
            || lowerCaseMessage.contains("invalid cognito url")
            || lowerCaseMessage.contains("discovery")) {
          // All these errors relate to the discovery URI since user pool ID and region are
          // extracted from it
          return FieldPaths.OIDC_DISCOVERY_URI;
        }
        break;
      case "saml":
        // SAML IDP fields
        if (lowerCaseMessage.contains("entity id") || lowerCaseMessage.contains("entityid")) {
          return FieldPaths.SAML_IDP_ENTITY_ID;
        }
        if (lowerCaseMessage.contains("sso login url")
            || lowerCaseMessage.contains("sso url")
            || lowerCaseMessage.contains("login url")) {
          return FieldPaths.SAML_IDP_SSO_URL;
        }
        if (lowerCaseMessage.contains("certificate")
            || lowerCaseMessage.contains("x509")
            || lowerCaseMessage.contains("cert")) {
          return FieldPaths.SAML_IDP_CERT;
        }
        if (lowerCaseMessage.contains("name id") || lowerCaseMessage.contains("nameid")) {
          return FieldPaths.SAML_IDP_NAME_ID;
        }
        // SAML SP fields
        if (lowerCaseMessage.contains("sp entity")
            || lowerCaseMessage.contains("service provider entity")) {
          return FieldPaths.SAML_SP_ENTITY_ID;
        }
        if (lowerCaseMessage.contains("acs") || lowerCaseMessage.contains("assertion consumer")) {
          return FieldPaths.SAML_SP_ACS_URL;
        }
        if (lowerCaseMessage.contains("sp certificate")
            || lowerCaseMessage.contains("service provider certificate")) {
          return FieldPaths.SAML_SP_CERT;
        }
        if (lowerCaseMessage.contains("private key") || lowerCaseMessage.contains("sp key")) {
          return FieldPaths.SAML_SP_KEY;
        }
        if (lowerCaseMessage.contains("callback")) {
          return FieldPaths.SAML_SP_CALLBACK;
        }
        // Default to general SAML configuration for unmapped SAML errors
        return "authenticationConfiguration.samlConfiguration";
    }

    // Default to general configuration based on provider
    if ("saml".equalsIgnoreCase(provider)) {
      return "authenticationConfiguration.samlConfiguration";
    } else if (isOidcProvider(provider)) {
      return "authenticationConfiguration.oidcConfiguration";
    } else {
      return "authenticationConfiguration";
    }
  }

  private StepValidation getLogStorageValidation(OpenMetadataApplicationConfig applicationConfig) {
    try {
      if (applicationConfig.getPipelineServiceClientConfiguration() == null
          || applicationConfig.getPipelineServiceClientConfiguration().getLogStorageConfiguration()
              == null) {
        return null;
      }

      LogStorageConfiguration logStorageConfig =
          applicationConfig.getPipelineServiceClientConfiguration().getLogStorageConfiguration();

      if (logStorageConfig.getType() != LogStorageConfiguration.Type.S_3) {
        return null; // Not S3 storage, skip validation
      }

      LogStorageInterface logStorage =
          LogStorageFactory.create(
              logStorageConfig,
              null, // We don't need pipeline service client for S3 storage
              null // Metrics not available in migration context
              );

      String testPipelineFQN = "system.validation.test";
      UUID testRunId = UUID.fromString("00000000-0000-0000-0000-000000000000");
      logStorage.logsExist(testPipelineFQN, testRunId);

      return new StepValidation()
          .withDescription("S3 Log Storage")
          .withPassed(Boolean.TRUE)
          .withMessage(
              String.format(
                  "Connected to S3 bucket: %s in region %s",
                  logStorageConfig.getBucketName(),
                  logStorageConfig.getAwsConfig().getAwsRegion()));
    } catch (Exception e) {
      return new StepValidation()
          .withDescription("S3 Log Storage")
          .withPassed(Boolean.FALSE)
          .withMessage(e.getMessage());
    }
  }
}
