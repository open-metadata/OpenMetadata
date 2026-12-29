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

package org.openmetadata.service;

import static org.openmetadata.service.util.jdbi.JdbiUtils.createAndSetupJDBI;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.google.common.annotations.VisibleForTesting;
import io.dropwizard.configuration.EnvironmentVariableSubstitutor;
import io.dropwizard.configuration.SubstitutingSourceProvider;
import io.dropwizard.core.Application;
import io.dropwizard.core.server.DefaultServerFactory;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.core.setup.Environment;
import io.dropwizard.jersey.errors.EarlyEofExceptionMapper;
import io.dropwizard.jersey.errors.LoggingExceptionMapper;
import io.dropwizard.jersey.jackson.JsonProcessingExceptionMapper;
import io.dropwizard.jetty.ConnectorFactory;
import io.dropwizard.jetty.HttpConnectorFactory;
import io.dropwizard.jetty.HttpsConnectorFactory;
import io.dropwizard.jetty.MutableServletContextHandler;
import io.dropwizard.lifecycle.Managed;
import io.socket.engineio.server.EngineIoServerOptions;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Contact;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.info.License;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.servers.Server;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.SessionCookieConfig;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Validation;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.naming.ConfigurationException;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.jena.sys.JenaSystem;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.ee10.servlet.ServletMapping;
import org.eclipse.jetty.ee10.servlet.SessionHandler;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeRequest;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeResponse;
import org.eclipse.jetty.ee10.websocket.server.config.JettyWebSocketServletContainerInitializer;
import org.eclipse.jetty.http.HttpCookie;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.http2.server.AbstractHTTP2ServerConnectionFactory;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.ServerConnector;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ServerProperties;
import org.hibernate.validator.messageinterpolation.ResourceBundleMessageInterpolator;
import org.hibernate.validator.resourceloading.PlatformResourceBundleLocator;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.jetbrains.annotations.NotNull;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.configuration.LimitsConfiguration;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.VersionUtils;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.alerting.channel.Channels;
import org.openmetadata.service.apps.ApplicationContext;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.apps.McpServerProvider;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.DistributedJobParticipant;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ReindexControlPlane;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ServerIdentityResolver;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.audit.AuditLogRepository;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheInvalidationPubSub;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.config.OMWebBundle;
import org.openmetadata.service.config.OMWebConfiguration;
import org.openmetadata.service.config.ProjectionJournalConfiguration;
import org.openmetadata.service.config.source.ConfigSources;
import org.openmetadata.service.config.source.ConfigTemplateKind;
import org.openmetadata.service.config.source.DeploymentConfig;
import org.openmetadata.service.config.source.DeploymentConfigReconciler;
import org.openmetadata.service.config.source.LocalSettingsRefresher;
import org.openmetadata.service.config.source.RawConfigCapture;
import org.openmetadata.service.config.source.SettingsChangeWatcher;
import org.openmetadata.service.context.center.ContextMemoryExtractionJobHandler;
import org.openmetadata.service.context.center.MemoryGlossaryDerivationJobHandler;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.csv.CsvImportExportJobHandler;
import org.openmetadata.service.events.EventFilter;
import org.openmetadata.service.events.consumer.ServerStopping;
import org.openmetadata.service.events.consumer.schedule.EventSubscriptionScheduler;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.exception.CatalogGenericExceptionMapper;
import org.openmetadata.service.exception.ConstraintViolationExceptionMapper;
import org.openmetadata.service.exception.CredentialUnavailableExceptionMapper;
import org.openmetadata.service.exception.JsonMappingExceptionMapper;
import org.openmetadata.service.exception.OMErrorPageHandler;
import org.openmetadata.service.exception.RdfStorageMaintenanceExceptionMapper;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.governance.approval.ChangeRequestRecoveryScheduler;
import org.openmetadata.service.governance.workflows.OntologyReviewReconciler;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChangeFanOut;
import org.openmetadata.service.jdbi3.BulkExecutor;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityCacheRepair;
import org.openmetadata.service.jdbi3.EntityRelationshipRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GlossaryTermPendingLabels;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.jobs.BackgroundJobCleanupScheduler;
import org.openmetadata.service.jobs.EnumCleanupHandler;
import org.openmetadata.service.jobs.GenericBackgroundWorker;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.jobs.JobHandlerRegistry;
import org.openmetadata.service.limits.DefaultLimits;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.llm.LLMClientHolder;
import org.openmetadata.service.logging.SwitchableAccessLayoutFactory;
import org.openmetadata.service.logging.SwitchableEventLayoutFactory;
import org.openmetadata.service.migration.MigrationValidationClient;
import org.openmetadata.service.migration.api.MigrationWorkflow;
import org.openmetadata.service.monitoring.*;
import org.openmetadata.service.ontology.OntologyBulkJobHandler;
import org.openmetadata.service.ontology.OntologyBulkJobManager;
import org.openmetadata.service.ontology.OntologyPackInstallJobHandler;
import org.openmetadata.service.ontology.OntologyPackInstallJobManager;
import org.openmetadata.service.projection.ProjectionCapture;
import org.openmetadata.service.projection.ProjectionClock;
import org.openmetadata.service.projection.ProjectionDelivery;
import org.openmetadata.service.projection.ProjectionJournal;
import org.openmetadata.service.projection.ProjectionSources;
import org.openmetadata.service.projection.ProjectionTarget;
import org.openmetadata.service.projection.ProjectionWorker;
import org.openmetadata.service.rdf.RdfBackgroundScheduler;
import org.openmetadata.service.rdf.RdfDisabledMark;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.resources.CollectionRegistry;
import org.openmetadata.service.resources.ai.AuditPackGenerator;
import org.openmetadata.service.resources.audit.AuditLogResource;
import org.openmetadata.service.resources.csv.CsvAsyncJobResource;
import org.openmetadata.service.resources.csv.CsvDocumentationResource;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.resources.filters.ETagRequestFilter;
import org.openmetadata.service.resources.filters.ETagResponseFilter;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.resources.system.DiagnosticsResource;
import org.openmetadata.service.resources.system.IndexResource;
import org.openmetadata.service.search.SearchIndexRetryWorker;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchRepositoryFactory;
import org.openmetadata.service.search.TestCaseResultScopeRefreshJob;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.security.AuthCallbackServlet;
import org.openmetadata.service.security.AuthLoginServlet;
import org.openmetadata.service.security.AuthLogoutServlet;
import org.openmetadata.service.security.AuthRefreshServlet;
import org.openmetadata.service.security.AuthServeletHandler;
import org.openmetadata.service.security.AuthServeletHandlerFactory;
import org.openmetadata.service.security.AuthServeletHandlerRegistry;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ContainerRequestFilterManager;
import org.openmetadata.service.security.CspNonceHandler;
import org.openmetadata.service.security.DelegatingContainerRequestFilter;
import org.openmetadata.service.security.ImpersonationCleanupFilter;
import org.openmetadata.service.security.ImpersonationRestrictionFilter;
import org.openmetadata.service.security.NoopAuthorizer;
import org.openmetadata.service.security.NoopFilter;
import org.openmetadata.service.security.auth.AuthenticatorHandler;
import org.openmetadata.service.security.auth.BasicAuthenticator;
import org.openmetadata.service.security.auth.LdapAuthenticator;
import org.openmetadata.service.security.auth.NoopAuthenticator;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.auth.SecurityConfigurationManager.ConfigurationChangeListener;
import org.openmetadata.service.security.auth.TestLoginSessionSweeper;
import org.openmetadata.service.security.auth.UserActivityFilter;
import org.openmetadata.service.security.auth.UserActivityTracker;
import org.openmetadata.service.security.credentials.CredentialUnavailableException;
import org.openmetadata.service.security.credentials.CredentialVerifier;
import org.openmetadata.service.security.credentials.Credentials;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.saml.OMMicrometerHttpFilter;
import org.openmetadata.service.security.saml.SamlAssertionConsumerServlet;
import org.openmetadata.service.security.saml.SamlLoginCompletionServlet;
import org.openmetadata.service.security.saml.SamlLoginServlet;
import org.openmetadata.service.security.saml.SamlLogoutServlet;
import org.openmetadata.service.security.saml.SamlMetadataServlet;
import org.openmetadata.service.security.saml.SamlSettingsHolder;
import org.openmetadata.service.security.saml.SamlTokenRefreshServlet;
import org.openmetadata.service.security.session.SessionProviders;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.security.session.SessionTimeoutResolver;
import org.openmetadata.service.seeding.SeedDataGate;
import org.openmetadata.service.socket.FeedServlet;
import org.openmetadata.service.socket.HandshakeIdentity;
import org.openmetadata.service.socket.HandshakeRejectedException;
import org.openmetadata.service.socket.Jetty12WebSocketHandler;
import org.openmetadata.service.socket.OpenMetadataAssetServlet;
import org.openmetadata.service.socket.PushFeedSocketPolicy;
import org.openmetadata.service.socket.PushFeedUserPresence;
import org.openmetadata.service.socket.SocketAddressFilter;
import org.openmetadata.service.socket.WebSocketManager;
import org.openmetadata.service.swagger.SwaggerBundle;
import org.openmetadata.service.swagger.SwaggerBundleConfiguration;
import org.openmetadata.service.tasks.DatabaseTaskLocks;
import org.openmetadata.service.tasks.DerivedAssigneeRefreshJob;
import org.openmetadata.service.tasks.TaskResolutionScope;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.CustomParameterNameProvider;
import org.openmetadata.service.util.PerRequestContextCleanupFilter;
import org.openmetadata.service.util.StartupTimer;
import org.openmetadata.service.util.incidentSeverityClassifier.IncidentSeverityClassifierInterface;
import org.quartz.SchedulerException;

/** Main catalog application */
@Slf4j
@OpenAPIDefinition(
    info =
        @Info(
            title = "OpenMetadata APIs",
            version = "2.0.0-SNAPSHOT",
            description = "Common types and API definition for OpenMetadata",
            contact =
                @Contact(
                    name = "OpenMetadata",
                    url = "https://open-metadata.org",
                    email = "openmetadata-dev@googlegroups.com"),
            license =
                @License(name = "Apache 2.0", url = "https://www.apache.org/licenses/LICENSE-2.0")),
    servers = {
      @Server(url = "/api", description = "Current Host"),
      @Server(url = "http://localhost:8585/api", description = "Endpoint URL")
    },
    security = @SecurityRequirement(name = "BearerAuth"))
@SecurityScheme(
    name = "BearerAuth",
    type = SecuritySchemeType.HTTP,
    scheme = "bearer",
    bearerFormat = "JWT")
public class OpenMetadataApplication extends Application<OpenMetadataApplicationConfig> {
  private static final String CATALOG_VERSION_RESOURCE = "/catalog/VERSION";
  private static final Duration DEFAULT_SETTINGS_WATCH_INTERVAL = Duration.ofSeconds(10);
  protected Authorizer authorizer;
  private AuthenticatorHandler authenticatorHandler;
  protected Limits limits;
  private volatile boolean mcpServerRegistered = false;

  protected Jdbi jdbi;
  private ProjectionJournal projectionJournal;
  private ProjectionClock projectionClock;
  private Set<ProjectionTarget> projectionTargets = Set.of();
  private Environment environment;
  private AuditLogRepository auditLogRepository;
  private SettingsChangeWatcher settingsWatcher;
  private org.openmetadata.service.socket.SocketAddressFilter socketAddressFilter;

  @Override
  public void run(OpenMetadataApplicationConfig catalogConfig, Environment environment)
      throws ClassNotFoundException,
          IllegalAccessException,
          InstantiationException,
          NoSuchMethodException,
          InvocationTargetException,
          IOException,
          ConfigurationException,
          CertificateException,
          KeyStoreException,
          NoSuchAlgorithmException {

    StartupTimer startupTimer = new StartupTimer();
    this.environment = environment;

    // Initialize Jena before anything can touch org.apache.jena.vocabulary.RDF. On Jena 6.2.0
    // InitJenaCore's TypeMapper.reset() registers the RDF 1.2 datatypes by reading RDF.dtLangString
    // and friends, so if RDF is the first Jena class the JVM initializes, its <clinit> triggers
    // JenaSystem.init() re-entrantly on the same thread and TypeMapper reads those fields while
    // they
    // are still null: NPE inside a static initializer, which then leaves *every* Jena class in the
    // JVM permanently unusable ("Could not initialize class org.apache.jena.graph.NodeFactory").
    // Jena 5.6.0 did not have this cycle. An explicit init here is idempotent and orders the
    // subsystem startup ahead of the RDF resources, which construct Jena objects even when RDF is
    // disabled. Remove once the RDF/TypeMapper init cycle is fixed upstream.
    JenaSystem.init();

    OpenMetadataApplicationConfigHolder.initialize(catalogConfig);
    // Captured before anything copies database values into the configuration object.
    ConfigSources.install(DeploymentConfig.capture(catalogConfig));

    configureUriCompliance(catalogConfig);
    environment
        .lifecycle()
        .addServerLifecycleListener(server -> configureUriCompliance(server.getConnectors()));

    // Configure ServletHandler to preserve encoded slashes in paths
    // This is needed for entity names containing slashes (e.g., "domain.name/with-slash")
    configureServletHandler(environment);

    validateConfiguration(catalogConfig);

    // Instantiate incident severity classifier
    IncidentSeverityClassifierInterface.createInstance();

    // Initialize the IndexMapping class
    IndexMappingLoader.init(catalogConfig.getElasticSearchConfiguration());

    // Publish the platform-wide LLM configuration for features that need completions
    LlmConfigHolder.initialize(catalogConfig.getLlmConfiguration());
    LLMClientHolder.initialize(catalogConfig.getLlmConfiguration());

    // init for dataSourceFactory
    DatasourceConfig.initialize(catalogConfig.getDataSourceFactory().getDriverClass());

    // Metrics initialization now handled by MicrometerBundle

    // Before any resource starts work, so extraction can tell a server stop from a failure.
    // ADR:2026-11-09-a-server-stop-leaves-memory-extraction-for-recovery
    ServerStopping.registerShutdownHook();
    AsyncService.initialize(catalogConfig.getAsyncOperationsConfiguration());
    environment.lifecycle().manage(RdfBackgroundScheduler.getInstance());

    jdbi =
        startupTimer.time(
            "JDBI initialization",
            () -> createAndSetupJDBI(environment, catalogConfig.getDataSourceFactory()));
    installProjectionCapture(catalogConfig);
    // Initialize the MigrationValidationClient, used in the Settings Repository
    MigrationValidationClient.initialize(jdbi.onDemand(MigrationDAO.class), catalogConfig);
    Entity.setCollectionDAO(getDao(jdbi));
    Entity.setEntityRelationshipRepository(
        new EntityRelationshipRepository(Entity.getCollectionDAO()));
    Entity.setSystemRepository(new SystemRepository());
    startupTimer.time(
        "seed data gate initialization",
        () ->
            SeedDataGate.getInstance()
                .configure(catalogConfig.getStartupConfiguration(), Entity.getSystemRepository()));
    Entity.setJobDAO(jdbi.onDemand(JobDAO.class));
    Entity.setJdbi(jdbi);
    TaskResolutionScope.useTaskLocks(
        new DatabaseTaskLocks(jdbi, Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())));
    CsvAsyncJobManager.initialize(jdbi.onDemand(JobDAO.class));
    CsvAsyncJobManager.configureLimits(catalogConfig.getBackgroundJobLimitsConfiguration());

    // Initialize bulk operation executor
    BulkExecutor.initialize(catalogConfig.getBulkOperationConfiguration());

    // Phase 1: Core search infrastructure (needed by repositories)
    startupTimer.time(
        "core search infrastructure", () -> initializeCoreSearchInfrastructure(catalogConfig));

    // as first step register all the repositories (now they can access SearchRepository)
    startupTimer.time(
        "repository initialization", () -> Entity.initializeRepositories(catalogConfig, jdbi));

    // Rebuild caches with configured limits (cacheMemory section in openmetadata.yaml)
    CacheConfiguration cacheConfig = catalogConfig.getCacheMemoryConfiguration();
    EntityRepository.initCaches(cacheConfig);
    SubjectCache.initCaches(cacheConfig.getAuthCacheMaxEntries());
    PolicyPushdownCache.resize(cacheConfig.getRbacCacheMaxEntries());
    auditLogRepository = new AuditLogRepository(Entity.getCollectionDAO());
    Entity.setAuditLogRepository(auditLogRepository);
    ResourceRegistry.addNonEntityResource(Entity.AUDIT_LOG, List.of(MetadataOperation.AUDIT_LOGS));
    ResourceRegistry.addNonEntityResource(
        Entity.RDF, List.of(MetadataOperation.EXECUTE_SPARQL_QUERY));

    // Configure the Fernet instance
    Fernet.getInstance().setFernetKey(catalogConfig);

    // Initialize Workflow Handler
    startupTimer.time(
        "Flowable workflow initialization", () -> WorkflowHandler.initialize(catalogConfig));

    // Recover AI audit-report jobs interrupted by a prior pod restart: re-queue Queued
    // reports and reclaim orphaned Running ones so they don't hang forever.
    startupTimer.time("audit report recovery", AuditPackGenerator::recoverInterruptedReports);

    // Validate native migrations before anything writes settings: seeding and reconciling them
    // use columns a pending migration adds, and must not run against a schema it has not reached.
    startupTimer.time("migration validation", () -> validateMigrations(jdbi, catalogConfig));

    // After migration validation, because nothing should write to the database before its schema is
    // validated. Here, not in a helper subclasses override or in app registration, which the ops
    // CLI also reaches without starting a server.
    RdfDisabledMark.recordIfDisabled(catalogConfig.getRdfConfiguration(), jdbi);

    // Init Settings Cache after repositories and Fernet (needed for database access and encryption)
    startupTimer.time(
        "settings cache initialization", () -> SettingsCache.initialize(catalogConfig));
    startupTimer.time("deployment settings reconciliation", this::reconcileDeploymentSettings);
    settingsWatcher = settingsChangeWatcher();
    settingsWatcher.rememberCurrentHashes();

    // Phase 2: Advanced search features (after settings are available)
    startupTimer.time("advanced search features", this::initializeAdvancedSearchFeatures);

    // Phase 3: Vector search (embeddings + vector index)
    Entity.getSearchRepository().initializeVectorSearchService();

    SecurityConfigurationManager.getInstance().initialize(this, catalogConfig, environment);

    // Instantiate JWT Token Generator
    JWTTokenGenerator.getInstance()
        .init(
            SecurityConfigurationManager.getCurrentAuthConfig(),
            catalogConfig.getJwtTokenConfiguration());

    initializeWebsockets(catalogConfig, environment);

    // init Secret Manager
    SecretsManagerFactory.createSecretsManager(
        catalogConfig.getSecretsManagerConfiguration(), catalogConfig.getClusterName());

    // init Entity Masker
    EntityMaskerFactory.createEntityMasker();

    // Set the Database type for choosing correct queries from annotations
    jdbi.getConfig(SqlObjects.class)
        .setSqlLocator(
            new ConnectionAwareAnnotationSqlLocator(
                catalogConfig.getDataSourceFactory().getDriverClass()));

    // Configure validator to use simple message interpolation
    environment.setValidator(
        Validation.byDefaultProvider()
            .configure()
            .parameterNameProvider(new CustomParameterNameProvider())
            .messageInterpolator(
                new ResourceBundleMessageInterpolator(
                    new PlatformResourceBundleLocator("jakarta.validation.ValidationMessages")))
            .buildValidatorFactory()
            .getValidator());

    // Register Authorizer
    registerAuthorizer(catalogConfig, environment);

    startCredentialVerifier(catalogConfig, environment);

    // Register Authenticator
    registerAuthenticator(SecurityConfigurationManager.getInstance());

    // Register Limits
    registerLimits(catalogConfig);

    // Unregister dropwizard default exception mappers
    ((DefaultServerFactory) catalogConfig.getServerFactory())
        .setRegisterDefaultExceptionMappers(false);
    environment.jersey().property(ServerProperties.RESPONSE_SET_STATUS_OVER_SEND_ERROR, true);
    environment.jersey().register(MultiPartFeature.class);

    // Exception Mappers
    registerExceptionMappers(environment);

    // Health Check
    registerHealthCheck(environment);

    ApplicationHandler.initialize(catalogConfig);
    IndexResource.initialize(catalogConfig);
    startupTimer.time(
        "resource registration", () -> registerResources(catalogConfig, environment, jdbi));
    SeedDataGate.getInstance().stampIfClean();

    // Register Event Handler
    registerEventFilter(catalogConfig, environment);

    // Register ETag Filters for optimistic concurrency control
    environment.jersey().register(ETagRequestFilter.class);
    environment.jersey().register(ETagResponseFilter.class);

    // Clears per-request ThreadLocals (ReadBundleContext, RequestEntityCache, impersonation
    // context) after every response so state cannot leak across requests that share a Jetty
    // worker thread. Non-HTTP pools clear the same set via PerRequestContextCleaner.
    environment.jersey().register(ImpersonationCleanupFilter.class);
    // The same cleanup around servlets and filters outside Jersey. Prepended, so it runs before the
    // filters registered earlier on the application context, including ones that answer without
    // chaining.
    environment
        .servlets()
        .addFilter("PerRequestContextCleanupFilter", new PerRequestContextCleanupFilter())
        .addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), false, "/*");

    // Blocks impersonated sessions from the identity-affecting endpoints (token mint/revoke,
    // password change, logout) - those call no authorizer, so nothing else would stop them.
    environment.jersey().register(ImpersonationRestrictionFilter.class);

    // Register User Activity Tracking
    registerUserActivityTracking(environment);

    // The mark is written twice at stop. When the stop begins, because a shutdown that outlasts
    // the platform's grace period is killed before any hook below runs. And after ManagedShutdown
    // (registered before it; hooks stop in reverse order), to follow the hooks that stop this
    // server's background writers.
    environment
        .lifecycle()
        .addEventListener(
            RdfDisabledMark.whenStopBegins(catalogConfig.getRdfConfiguration(), jdbi));
    environment
        .lifecycle()
        .manage(RdfDisabledMark.atStop(catalogConfig.getRdfConfiguration(), jdbi));
    environment.lifecycle().manage(new ManagedShutdown());

    JobHandlerRegistry registry = getJobHandlerRegistry();
    environment
        .lifecycle()
        .manage(new OntologyReviewReconciler(jdbi.onDemand(CollectionDAO.class)));
    environment
        .lifecycle()
        .manage(new GenericBackgroundWorker(jdbi.onDemand(JobDAO.class), registry));

    environment
        .lifecycle()
        .manage(
            new BackgroundJobCleanupScheduler(
                jdbi.onDemand(JobDAO.class), CsvAsyncJobManager.getInstance()));

    environment
        .lifecycle()
        .manage(
            new SearchIndexRetryWorker(
                jdbi.onDemand(CollectionDAO.class), Entity.getSearchRepository()));
    if (projectionJournal != null) {
      environment
          .lifecycle()
          .manage(
              ProjectionWorker.create(
                  jdbi,
                  ConnectionType.from(catalogConfig.getDataSourceFactory().getDriverClass()),
                  projectionClock,
                  projectionJournal,
                  catalogConfig.getProjectionJournalConfiguration(),
                  ProjectionSources.registry(),
                  ProjectionDelivery.forTargets(projectionTargets)));
    }

    environment.lifecycle().manage(new ChangeRequestRecoveryScheduler());
    environment.lifecycle().manage(new GlossaryTermPendingLabels());

    // Reindex lock and heartbeat writes get their own pool before any reindex can start
    ReindexControlPlane.initialize(catalogConfig.getDataSourceFactory());
    environment
        .lifecycle()
        .manage(
            new Managed() {
              @Override
              public void stop() {
                ReindexControlPlane.shutdown();
              }
            });

    // Register Distributed Job Participant for distributed search indexing
    registerDistributedJobParticipant(environment, jdbi);

    // start authorizer after event publishers
    // authorizer creates admin/bot users, ES publisher should start before to index users created
    // by authorizer
    startupTimer.time("authorizer initialization", () -> authorizer.init(catalogConfig));

    // authenticationHandler Handles auth related activities
    authenticatorHandler.init(catalogConfig);

    registerMicrometerFilter(environment, catalogConfig.getEventMonitorConfiguration());

    registerSamlServlets(catalogConfig, environment);

    // Asset Servlet Registration
    registerAssetServlet(catalogConfig, catalogConfig.getWebConfiguration(), environment);

    // Register Auth Handlers (must be before MCP for SSO initialization)
    registerAuthServlets(catalogConfig, environment);

    // Register MCP (depends on Auth Handlers for SSO)
    startupTimer.time(
        "MCP server registration", () -> registerMCPServer(catalogConfig, environment));

    // Handle Services Jobs
    registerHealthCheckJobs(catalogConfig);

    // Register User Metrics Servlet
    registerUserMetricsServlet(environment);

    startupTimer.logSummary();
  }

  protected void registerMCPServer(
      OpenMetadataApplicationConfig catalogConfig, Environment environment) {
    if (mcpServerRegistered) {
      LOG.info("MCP Server already registered, skipping");
      return;
    }
    try {
      if (ApplicationContext.getInstance().getAppIfExists("McpApplication") != null) {
        Class<?> mcpServerClass = Class.forName("org.openmetadata.mcp.McpServer");
        McpServerProvider mcpServer =
            (McpServerProvider) mcpServerClass.getDeclaredConstructor().newInstance();
        mcpServer.initializeMcpServer(environment, authorizer, limits, catalogConfig);
        mcpServerRegistered = true;
        LOG.info("MCP Server registered successfully");
      }
    } catch (ClassNotFoundException ex) {
      LOG.info("MCP module not found in classpath, skipping MCP server initialization");
    } catch (Exception ex) {
      LOG.error("Error initializing MCP server", ex);
    }
  }

  protected @NotNull JobHandlerRegistry getJobHandlerRegistry() {
    JobHandlerRegistry registry = new JobHandlerRegistry();
    OntologyBulkJobHandler ontologyBulkJobHandler = OntologyBulkJobHandler.createDefault();
    registry.register("EnumCleanupHandler", new EnumCleanupHandler(getDao(jdbi)));
    registry.register(
        CsvAsyncJobManager.CSV_JOB_HANDLER_NAME,
        new CsvImportExportJobHandler(CsvAsyncJobManager.getInstance()));
    registry.register(OntologyBulkJobManager.HANDLER_NAME, ontologyBulkJobHandler);
    registry.register(
        OntologyPackInstallJobManager.HANDLER_NAME, OntologyPackInstallJobHandler.createDefault());
    registry.register(new ContextMemoryExtractionJobHandler());
    registry.register(new MemoryGlossaryDerivationJobHandler());
    registry.register(new InheritedChangeFanOut());
    registry.register(new DerivedAssigneeRefreshJob());
    registry.register(new TestCaseResultScopeRefreshJob());
    return registry;
  }

  private void registerHealthCheckJobs(OpenMetadataApplicationConfig catalogConfig) {
    ServicesStatusJobHandler healthCheckStatusHandler =
        ServicesStatusJobHandler.create(
            catalogConfig.getEventMonitorConfiguration(), catalogConfig.getClusterName());
    healthCheckStatusHandler.addDatabaseAndSearchStatusJobs();
  }

  private void registerAuthServlets(OpenMetadataApplicationConfig config, Environment environment) {
    MutableServletContextHandler contextHandler = environment.getApplicationContext();
    SessionService sessionService =
        new SessionService(SecurityConfigurationManager.getCurrentAuthConfig());
    wireSessionRevocationToWebSockets(sessionService);
    if (socketAddressFilter != null) {
      socketAddressFilter.setSessionService(sessionService);
    }
    environment.lifecycle().manage(sessionService);
    environment.lifecycle().manage(new WebSocketSessionValidator(sessionService));
    environment.lifecycle().manage(new TestLoginSessionSweeper());
    environment.lifecycle().manage(settingsWatcher);
    setAuthServletAttributes(
        contextHandler,
        AuthServeletHandlerFactory.getHandler(config, sessionService),
        sessionService);
    // Jetty HttpSession is still required by the OneLogin SAML library. OM_SESSION carries the
    // application session state for the unified auth flows.
    SessionHandler sessionHandler = contextHandler.getSessionHandler();
    if (contextHandler.getSessionHandler() == null) {
      sessionHandler = new SessionHandler();
      contextHandler.setSessionHandler(sessionHandler);
    }

    SessionCookieConfig cookieConfig =
        Objects.requireNonNull(sessionHandler).getSessionCookieConfig();
    cookieConfig.setHttpOnly(true);
    AuthenticationConfiguration authConfig = SecurityConfigurationManager.getCurrentAuthConfig();
    boolean isSecure =
        isHttps(config)
            || (authConfig != null
                && Boolean.TRUE.equals(authConfig.getForceSecureSessionCookie()));
    cookieConfig.setSecure(isSecure);

    if (isSecure) {
      sessionHandler.setSameSite(HttpCookie.SameSite.NONE);
    }

    int sessionExpiry =
        SessionTimeoutResolver.resolveSessionExpirySeconds(
            SecurityConfigurationManager.getCurrentAuthConfig());

    cookieConfig.setMaxAge(sessionExpiry);
    cookieConfig.setPath("/");
    sessionHandler.setMaxInactiveInterval(sessionExpiry);

    // Register Servlets
    ServletHolder authLoginHolder = new ServletHolder(new AuthLoginServlet());
    authLoginHolder.setName("oauth_login");
    environment.getApplicationContext().addServlet(authLoginHolder, "/api/v1/auth/login");

    ServletHolder authCallbackHolder = new ServletHolder(new AuthCallbackServlet());
    authCallbackHolder.setName("auth_callback");
    environment.getApplicationContext().addServlet(authCallbackHolder, "/callback");

    ServletHolder authLogoutHolder = new ServletHolder(new AuthLogoutServlet());
    authLogoutHolder.setName("auth_logout");
    environment.getApplicationContext().addServlet(authLogoutHolder, "/api/v1/auth/logout");

    ServletHolder refreshHolder = new ServletHolder(new AuthRefreshServlet());
    refreshHolder.setName("auth_refresh");
    environment.getApplicationContext().addServlet(refreshHolder, "/api/v1/auth/refresh");
  }

  private void registerUserMetricsServlet(Environment environment) {
    ServletHolder userMetricsHolder = new ServletHolder(new UserMetricsServlet());
    userMetricsHolder.setName("user_metrics");
    environment.getAdminContext().addServlet(userMetricsHolder, "/user-metrics");
    LOG.info("Registered UserMetricsServlet on admin port at /user-metrics");
  }

  public static boolean isHttps(OpenMetadataApplicationConfig configuration) {
    if (configuration.getServerFactory() instanceof DefaultServerFactory serverFactory) {
      ConnectorFactory connector = serverFactory.getApplicationConnectors().getFirst();
      return connector instanceof HttpsConnectorFactory;
    }
    return false;
  }

  /**
   * Jetty 12 defaults to strict URI compliance, which rejects encoded characters Jetty 11 allowed
   * and that OpenMetadata entity names depend on (for example {@code %22} for a double quote).
   * This configures the connector beans, which Dropwizard reads when it builds the server.
   */
  void configureUriCompliance(final OpenMetadataApplicationConfig configuration) {
    if (configuration.getServerFactory() instanceof DefaultServerFactory serverFactory) {
      applyUnsafeUriCompliance(serverFactory.getApplicationConnectors());
      applyUnsafeUriCompliance(serverFactory.getAdminConnectors());
    }
  }

  private void applyUnsafeUriCompliance(final List<ConnectorFactory> connectors) {
    for (final ConnectorFactory connector : connectors) {
      if (connector instanceof HttpConnectorFactory httpConnector) {
        httpConnector.setUriCompliance(UriCompliance.UNSAFE);
        LOG.info("Set URI compliance to UNSAFE for {}", httpConnector.getClass().getSimpleName());
      }
    }
  }

  /**
   * The connector beans above only reach HTTP/1.1: {@code HttpConnectorFactory} applies compliance
   * to a defensive copy of the HttpConfiguration that it hands to the HTTP/1.1 connection factory,
   * while an h2/h2c connector keeps the original and so retains Jetty's strict default — which
   * rejects entity names containing {@code %} with "400 Ambiguous URI path encoding". Jetty
   * connectors do not exist until Dropwizard builds the server, after {@link #run} returns, so the
   * built connection factories are reconfigured once the server starts.
   */
  void configureUriCompliance(final Connector[] connectors) {
    int configuredFactories = 0;
    for (final Connector connector : connectors) {
      if (connector instanceof ServerConnector serverConnector) {
        configuredFactories += configureUriCompliance(serverConnector);
      }
    }
    LOG.info("Set URI compliance to UNSAFE on {} Jetty connection factories", configuredFactories);
  }

  private int configureUriCompliance(final ServerConnector connector) {
    final Collection<HttpConnectionFactory> httpFactories =
        connector.getContainedBeans(HttpConnectionFactory.class);
    final Collection<AbstractHTTP2ServerConnectionFactory> http2Factories =
        connector.getContainedBeans(AbstractHTTP2ServerConnectionFactory.class);
    httpFactories.forEach(
        factory -> factory.getHttpConfiguration().setUriCompliance(UriCompliance.UNSAFE));
    http2Factories.forEach(
        factory -> factory.getHttpConfiguration().setUriCompliance(UriCompliance.UNSAFE));

    return httpFactories.size() + http2Factories.size();
  }

  /**
   * Configure the ServletHandler to allow ambiguous URIs in servlet API methods.
   * In Jetty 12 / Servlet 6, methods like getServletPath() and getPathInfo() throw
   * IllegalArgumentException for URIs containing ambiguous characters like %2F (encoded slash)
   * or %22 (encoded quote). Setting setDecodeAmbiguousURIs(true) allows these methods to work.
   *
   * This is required because OpenMetadata entity names can contain special characters
   * (e.g., "domain.name/with-slash") which get URL-encoded by clients.
   *
   * See: https://github.com/jetty/jetty.project/issues/12346
   * See: https://jetty.org/docs/jetty/12/programming-guide/server/compliance.html
   */
  private void configureServletHandler(Environment environment) {
    MutableServletContextHandler contextHandler = environment.getApplicationContext();
    org.eclipse.jetty.ee10.servlet.ServletHandler servletHandler =
        contextHandler.getServletHandler();
    if (servletHandler != null) {
      servletHandler.setDecodeAmbiguousURIs(true);
      LOG.info(
          "Configured ServletHandler to allow ambiguous URIs (required for %2F, %22 in paths)");
    }
  }

  /**
   * Builds this server's credential verifier, starts its sweep and installs it for every
   * authentication entry point. The ops CLI never reaches here, so it installs none.
   */
  private void startCredentialVerifier(
      OpenMetadataApplicationConfig catalogConfig, Environment environment) {
    CredentialVerifier verifier =
        CredentialVerifier.create(
            catalogConfig
                .getCredentialVerification()
                .forPool(catalogConfig.getDataSourceFactory().getMaxSize()),
            jdbi,
            SecretsManagerFactory::getSecretsManager,
            List.of());
    verifier.start();
    Credentials.install(verifier);
    environment.lifecycle().manage(verifier);
  }

  /**
   * Before any DAO is attached, because capture decorates a DAO's handlers when they are built
   * (ADR:2026-10-07-projection-capture-records-facts-in-the-writing-transaction).
   */
  private void installProjectionCapture(OpenMetadataApplicationConfig catalogConfig) {
    ProjectionJournalConfiguration projection = catalogConfig.getProjectionJournalConfiguration();
    if (!projection.isEnabled()) {
      return;
    }
    RdfConfiguration rdf = catalogConfig.getRdfConfiguration();
    projectionTargets =
        rdf != null && Boolean.TRUE.equals(rdf.getEnabled())
            ? EnumSet.of(ProjectionTarget.SEARCH, ProjectionTarget.RDF)
            : EnumSet.of(ProjectionTarget.SEARCH);
    ConnectionType dialect =
        ConnectionType.from(catalogConfig.getDataSourceFactory().getDriverClass());
    projectionClock = new ProjectionClock();
    projectionJournal =
        ProjectionCapture.install(
            jdbi, dialect, projectionTargets, projection.isStrictCapture(), projectionClock);
    LOG.info("Projection journal capture installed for {}", projectionTargets);
  }

  /**
   * Phase 1: Initialize core search infrastructure without advanced features.
   * This creates the basic SearchRepository and SearchClient but defers
   * lineage builders that depend on settings.
   */
  protected void initializeCoreSearchInfrastructure(OpenMetadataApplicationConfig config) {
    Integer databaseMaxSize = config.getDataSourceFactory().getMaxSize();
    LOG.info(
        "Phase 1: Initializing core search infrastructure with database max pool size: {}",
        databaseMaxSize);

    SearchRepository searchRepository =
        SearchRepositoryFactory.createSearchRepository(
            config.getElasticSearchConfiguration(), config.getDataSourceFactory().getMaxSize());
    Entity.setSearchRepository(searchRepository);

    // Initialize RDF if enabled (core infrastructure)
    RdfConfiguration rdfConfig = config.getRdfConfiguration();
    if (rdfConfig != null && rdfConfig.getEnabled() != null && rdfConfig.getEnabled()) {
      RdfUpdater.initialize(rdfConfig, config.getAsyncOperationsConfiguration());
      LOG.info("RDF knowledge graph support initialized");
    }

    int createdIndexCount = searchRepository.createMissingIndexes();
    // Drops a column index left behind while column indexing was off, e.g. one a server with a
    // stale settings cache recreated by writing to it.
    searchRepository.reconcileColumnIndex();
    searchRepository.createOrUpdateIndexTemplates(createdIndexCount);

    LOG.info("Core search infrastructure initialization completed");
  }

  /**
   * Phase 2: Initialize advanced search features that depend on settings.
   * This includes lineage builders and other components that require
   * database settings to be available.
   */
  protected void initializeAdvancedSearchFeatures() {
    LOG.info("Phase 2: Initializing advanced search features");

    SearchRepository searchRepository = Entity.getSearchRepository();
    if (searchRepository != null) {
      searchRepository.initializeLineageComponents();
      LOG.info("Advanced search features initialization completed");
    } else {
      LOG.warn("SearchRepository not found during advanced features initialization");
    }
  }

  private void registerHealthCheck(Environment environment) {
    // Liveness probe target — in-process state only, intentionally NOT coupled to
    // any downstream system. See OpenMetadataServerHealthCheck for the design rationale.
    environment
        .healthChecks()
        .register("OpenMetadataServerHealthCheck", new OpenMetadataServerHealthCheck());
  }

  private void registerExceptionMappers(Environment environment) {
    environment.jersey().register(CatalogGenericExceptionMapper.class);
    // Override constraint violation mapper to catch Json validation errors
    environment.jersey().register(new ConstraintViolationExceptionMapper());
    // Restore dropwizard default exception mappers
    environment.jersey().register(new LoggingExceptionMapper<>() {});
    environment.jersey().register(new JsonProcessingExceptionMapper(false));
    environment.jersey().register(new EarlyEofExceptionMapper());
    environment.jersey().register(JsonMappingExceptionMapper.class);
    environment.jersey().register(CredentialUnavailableExceptionMapper.class);
    environment.jersey().register(RdfStorageMaintenanceExceptionMapper.class);
  }

  private void registerMicrometerFilter(
      Environment environment, EventMonitorConfiguration eventMonitorConfiguration) {
    FilterRegistration.Dynamic micrometerFilter =
        environment.servlets().addFilter("OMMicrometerHttpFilter", OMMicrometerHttpFilter.class);

    micrometerFilter.addMappingForUrlPatterns(
        EnumSet.allOf(DispatcherType.class), true, eventMonitorConfiguration.getPathPattern());
  }

  protected void registerAssetServlet(
      OpenMetadataApplicationConfig config,
      OMWebConfiguration webConfiguration,
      Environment environment) {

    LOG.info("Registering Asset Servlet with basePath: {}", config.getBasePath());
    LOG.info("Application Context Path: {}", environment.getApplicationContext().getContextPath());

    OpenMetadataAssetServlet assetServlet = createAssetServlet(config, webConfiguration);
    environment.servlets().addServlet("static", assetServlet).addMapping("/*");

    LOG.info("Asset Servlet registered with mapping: /*");
  }

  /**
   * Subclass hook: construct the servlet that serves the SPA shell. Override to return a subclass
   * of {@link OpenMetadataAssetServlet} that uses the {@code renderIndex} / {@code etagVariant}
   * hooks to inject per-request transforms (feature-flag shells, CDN URL rewriting, tenant
   * branding, …). Default returns an unmodified {@link OpenMetadataAssetServlet}.
   */
  protected OpenMetadataAssetServlet createAssetServlet(
      OpenMetadataApplicationConfig config, OMWebConfiguration webConfiguration) {
    return new OpenMetadataAssetServlet(
        config.getBasePath(), "/assets", "/", "index.html", webConfiguration);
  }

  protected CollectionDAO getDao(Jdbi jdbi) {
    CollectionDAO originalDAO = jdbi.onDemand(CollectionDAO.class);

    LOG.info("Using original CollectionDAO without caching");
    return originalDAO;
  }

  private void registerSamlServlets(
      OpenMetadataApplicationConfig catalogConfig, Environment environment)
      throws IOException, CertificateException, KeyStoreException, NoSuchAlgorithmException {

    MutableServletContextHandler contextHandler = environment.getApplicationContext();
    // The ACS is registered whatever the live provider, so a SAML candidate can be tested from any
    // instance. While SAML is not live it answers 404 to anything that is not such a test.
    if (!isSamlServletRegistered(contextHandler, "/api/v1/saml/acs")) {
      contextHandler.addServlet(
          new ServletHolder(new SamlAssertionConsumerServlet()), "/api/v1/saml/acs");
    }

    // Ensure we have a session handler
    if (SecurityConfigurationManager.getCurrentAuthConfig() != null
        && SecurityConfigurationManager.getCurrentAuthConfig()
            .getProvider()
            .equals(AuthProvider.SAML)) {
      if (contextHandler.getSessionHandler() == null) {
        contextHandler.setSessionHandler(new SessionHandler());
      }

      // Initialize default SAML settings (e.g. IDP metadata, SP keys, etc.)
      SamlSettingsHolder.getInstance().initDefaultSettings(catalogConfig);

      // Only register servlets if they don't already exist to prevent duplicate registration
      if (!isSamlServletRegistered(contextHandler, "/api/v1/saml/login")) {
        contextHandler.addServlet(new ServletHolder(new SamlLoginServlet()), "/api/v1/saml/login");
      }
      if (!isSamlServletRegistered(contextHandler, SamlLoginCompletionServlet.PATH)) {
        contextHandler.addServlet(
            new ServletHolder(new SamlLoginCompletionServlet()), SamlLoginCompletionServlet.PATH);
      }
      if (!isSamlServletRegistered(contextHandler, "/api/v1/saml/metadata")) {
        contextHandler.addServlet(
            new ServletHolder(new SamlMetadataServlet()), "/api/v1/saml/metadata");
      }
      if (!isSamlServletRegistered(contextHandler, "/api/v1/saml/refresh")) {
        contextHandler.addServlet(
            new ServletHolder(new SamlTokenRefreshServlet()), "/api/v1/saml/refresh");
      }
      if (!isSamlServletRegistered(contextHandler, "/api/v1/saml/logout")) {
        contextHandler.addServlet(
            new ServletHolder(new SamlLogoutServlet()), "/api/v1/saml/logout");
      }
    }
  }

  private boolean isSamlServletRegistered(
      MutableServletContextHandler contextHandler, String path) {
    try {
      ServletHandler servletHandler = contextHandler.getServletHandler();
      ServletMapping[] servletMappings = servletHandler.getServletMappings();

      if (servletMappings != null) {
        for (ServletMapping mapping : servletMappings) {
          if (mapping.getPathSpecs() != null) {
            for (String pathSpec : mapping.getPathSpecs()) {
              if (path.equals(pathSpec)) {
                LOG.debug("SAML servlet already registered at path: {}", path);
                return true;
              }
            }
          }
        }
      }
      return false;
    } catch (Exception e) {
      LOG.warn(
          "Failed to check if SAML servlet is registered at path {}: {}", path, e.getMessage());
      return false;
    }
  }

  /**
   * Applies the deployment configuration to the settings that also live in the database, before
   * the security system reads them. Runs only here: CLI jobs may not carry the server's
   * environment.
   */
  private void reconcileDeploymentSettings() {
    ConfigSources.deployment()
        .ifPresent(
            deployment ->
                new DeploymentConfigReconciler(
                        Entity.getCollectionDAO().systemDAO(),
                        Entity.getSystemRepository(),
                        VersionUtils.getOpenMetadataServerVersion(CATALOG_VERSION_RESOURCE)
                            .getVersion())
                    .reconcileAll(deployment));
  }

  /** Applies settings changed by another server or the CLI without a restart (#30882). */
  private static SettingsChangeWatcher settingsChangeWatcher() {
    SystemDAO systemDAO = Entity.getCollectionDAO().systemDAO();
    return new SettingsChangeWatcher(
        systemDAO::listSettingsFingerprints,
        new LocalSettingsRefresher(),
        ConfigSources.deployment()
            .map(DeploymentConfig::watchInterval)
            .orElse(DEFAULT_SETTINGS_WATCH_INTERVAL));
  }

  @SneakyThrows
  @Override
  public void initialize(Bootstrap<OpenMetadataApplicationConfig> bootstrap) {
    bootstrap.setConfigurationSourceProvider(
        new SubstitutingSourceProvider(
            new RawConfigCapture(
                bootstrap.getConfigurationSourceProvider(), ConfigTemplateKind.SERVER),
            new EnvironmentVariableSubstitutor(false, true)));

    // Register custom filter factories
    bootstrap
        .getObjectMapper()
        .registerSubtypes(
            org.openmetadata.service.events.AuditOnlyFilterFactory.class,
            org.openmetadata.service.events.AuditExcludeFilterFactory.class,
            SwitchableEventLayoutFactory.class,
            SwitchableAccessLayoutFactory.class);
    bootstrap
        .getObjectMapper()
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .setDateFormat(JsonUtils.DATE_TIME_FORMAT)
        .registerModule(JsonUtils.lenientDateModule());

    bootstrap.addBundle(
        new SwaggerBundle<>() {
          @Override
          protected SwaggerBundleConfiguration getSwaggerBundleConfiguration(
              OpenMetadataApplicationConfig catalogConfig) {
            return catalogConfig.getSwaggerBundleConfig();
          }
        });

    bootstrap.addBundle(
        new OMWebBundle<>() {
          @Override
          public OMWebConfiguration getWebConfiguration(
              final OpenMetadataApplicationConfig configuration) {
            return configuration.getWebConfiguration();
          }
        });

    // Add Micrometer bundle for Prometheus metrics
    bootstrap.addBundle(new org.openmetadata.service.monitoring.MicrometerBundle());

    // Add Cache bundle for Redis/cache support
    bootstrap.addBundle(new org.openmetadata.service.cache.CacheBundle());

    super.initialize(bootstrap);
  }

  private void validateMigrations(Jdbi jdbi, OpenMetadataApplicationConfig conf) {
    LOG.info("Validating native migrations");
    ConnectionType connectionType =
        ConnectionType.from(conf.getDataSourceFactory().getDriverClass());
    MigrationWorkflow migrationWorkflow =
        new MigrationWorkflow(
            jdbi,
            conf.getMigrationConfiguration().getNativePath(),
            connectionType,
            conf.getMigrationConfiguration().getExtensionPath(),
            conf.getMigrationConfiguration().getFlywayPath(),
            conf,
            false);
    migrationWorkflow.loadMigrations();
    migrationWorkflow.validateMigrationsForServer();
  }

  private void validateConfiguration(OpenMetadataApplicationConfig catalogConfig)
      throws ConfigurationException {
    AuthorizerConfiguration authorizerConfiguration = catalogConfig.getAuthorizerConfiguration();
    if (authorizerConfiguration != null && authorizerConfiguration.getBotPrincipals() != null) {
      throw new ConfigurationException(
          "'botPrincipals' configuration is deprecated. Please remove it from "
              + "'openmetadata.yaml and restart the server");
    }
    List<String> undefinedEnvSettings =
        ConfigSources.deployment()
            .map(DeploymentConfig::envModeSettingsWithoutDeploymentValue)
            .orElse(List.of());
    if (!undefinedEnvSettings.isEmpty()) {
      throw new ConfigurationException(
          "These settings use the ENV configuration source but the configuration file does not "
              + "define them: "
              + String.join(", ", undefinedEnvSettings));
    }
    if (catalogConfig.getPipelineServiceClientConfiguration().getAuthConfig() != null) {
      LOG.warn(
          "'authProvider' and 'authConfig' from the 'pipelineServiceClientConfiguration' option are deprecated and will be removed in future releases.");
    }
  }

  public void reinitializeAuthSystem(
      OpenMetadataApplicationConfig config, Environment environment) {
    MutableServletContextHandler contextHandler = environment.getApplicationContext();
    AuthServeletHandler previousHandler =
        AuthServeletHandlerRegistry.getHandler(contextHandler.getServletContext());
    AuthenticatorHandler previousAuthenticator = authenticatorHandler;
    try {
      LOG.info("Starting authentication system reinitialization");
      SessionService sessionService =
          AuthServeletHandlerRegistry.getSessionService(contextHandler.getServletContext());
      if (sessionService == null) {
        sessionService = new SessionService(SecurityConfigurationManager.getCurrentAuthConfig());
        wireSessionRevocationToWebSockets(sessionService);
        environment.lifecycle().manage(sessionService);
        sessionService.start();
        WebSocketSessionValidator validator = new WebSocketSessionValidator(sessionService);
        environment.lifecycle().manage(validator);
        validator.start();
      } else {
        sessionService.updateConfiguration(SecurityConfigurationManager.getCurrentAuthConfig());
      }
      AuthServeletHandler handler = AuthServeletHandlerFactory.getHandler(config, sessionService);
      setAuthServletAttributes(contextHandler, handler, sessionService);

      // Update JWT configuration first
      JWTTokenGenerator.getInstance()
          .init(
              SecurityConfigurationManager.getCurrentAuthConfig(),
              config.getJwtTokenConfiguration());

      // Re-register authenticator with new config
      AuthenticatorHandler reloadedAuthenticator = authenticatorForCurrentProvider();
      reRegisterAuthorizer(config, environment);
      config.setAuthenticationConfiguration(SecurityConfigurationManager.getCurrentAuthConfig());
      initializeThenPublish(reloadedAuthenticator, config);
      authenticatorHandler = reloadedAuthenticator;

      // Reinitialize SAML settings if SAML is enabled
      if (SecurityConfigurationManager.getCurrentAuthConfig() != null
          && SecurityConfigurationManager.getCurrentAuthConfig()
              .getProvider()
              .equals(AuthProvider.SAML)) {
        LOG.info("Reinitializing SAML settings during authentication reinitialization");
        registerSamlServlets(config, environment);
      }

      LOG.info("Successfully reinitialized authentication system");
    } catch (Exception e) {
      LOG.error("Failed to reinitialize authentication system", e);
      // Trigger rollback in AuthenticationConfigurationManager
      // Rollback is handled internally by SecurityConfigurationManager
      throw new RuntimeException("Authentication system reinitialization failed", e);
    } finally {
      closeReplacedAuthHandlers(
          previousHandler,
          AuthServeletHandlerRegistry.getHandler(contextHandler.getServletContext()),
          previousAuthenticator,
          authenticatorHandler);
    }
  }

  /**
   * Closes the handlers a security reload swapped out, including when the reload failed after the
   * swap: nothing routes to them any more, and an LDAP one would otherwise keep its pool probing
   * the directory it was built for. A handler the reload never replaced is still serving logins
   * and stays open. Every reload builds new instances, so identity tells the two apart.
   */
  @VisibleForTesting
  static void closeReplacedAuthHandlers(
      AuthServeletHandler previousHandler,
      AuthServeletHandler currentHandler,
      AuthenticatorHandler previousAuthenticator,
      AuthenticatorHandler currentAuthenticator) {
    if (previousHandler != currentHandler) {
      closeQuietly(previousHandler::close);
    }
    if (previousAuthenticator != currentAuthenticator) {
      closeQuietly(previousAuthenticator::close);
    }
  }

  /**
   * Registers an authenticator a reload built only once it is initialized, since logins read the
   * registered one on every request. One that fails to start is closed and never registered, so
   * logins keep the previous authenticator while the reload rolls back.
   */
  @VisibleForTesting
  static void initializeThenPublish(
      AuthenticatorHandler authenticator, OpenMetadataApplicationConfig config) {
    try {
      authenticator.init(config);
    } catch (RuntimeException e) {
      closeQuietly(authenticator::close);
      throw e;
    }
    SecurityConfigurationManager.getInstance().setAuthenticatorHandler(authenticator);
  }

  /** A failed close must neither hide the reload's own error nor fail a reload that worked. */
  private static void closeQuietly(Runnable close) {
    try {
      close.run();
    } catch (RuntimeException e) {
      LOG.warn("Could not close an auth handler replaced by a security reload", e);
    }
  }

  /**
   * Hook session revocation up to WebSocket termination. On every successful local revocation we
   * (1) close any Socket.IO connections this pod is holding for the user and (2) publish a
   * cross-pod signal on the cache-invalidation channel so peer pods do the same. The second hop
   * is a no-op when no Redis pub/sub is wired up (single-pod deployments).
   */
  private void wireSessionRevocationToWebSockets(SessionService sessionService) {
    sessionService.registerRevocationListener(
        session -> {
          try {
            if (session.getUserId() == null) {
              return;
            }
            java.util.UUID id = java.util.UUID.fromString(session.getUserId());
            org.openmetadata.service.socket.WebSocketManager wsManager =
                org.openmetadata.service.socket.WebSocketManager.getInstance();
            if (wsManager != null) {
              wsManager.disconnectForSession(id, session.getId());
            }
            org.openmetadata.service.cache.CacheInvalidationPubSub pubSub =
                org.openmetadata.service.cache.CacheBundle.getCacheInvalidationPubSub();
            if (pubSub != null) {
              pubSub.publish(
                  CacheInvalidationPubSub.TYPE_SESSION,
                  id,
                  session.getId(),
                  CacheInvalidationPubSub.OP_REVOKE);
            }
          } catch (IllegalArgumentException e) {
            LOG.debug("Skipping revocation broadcast for non-UUID userId {}", session.getUserId());
          } catch (Exception e) {
            LOG.warn("Failed to propagate session revocation for {}", session.getUserId(), e);
          }
        });
  }

  private void setAuthServletAttributes(
      MutableServletContextHandler contextHandler,
      AuthServeletHandler handler,
      SessionService sessionService) {
    contextHandler.setAttribute(AuthServeletHandlerRegistry.AUTH_HANDLER_ATTRIBUTE, handler);
    contextHandler.setAttribute(
        AuthServeletHandlerRegistry.SESSION_SERVICE_ATTRIBUTE, sessionService);
    AuthServeletHandlerRegistry.setHandler(contextHandler.getServletContext(), handler);
    AuthServeletHandlerRegistry.setSessionService(
        contextHandler.getServletContext(), sessionService);
  }

  private void registerAuthorizer(
      OpenMetadataApplicationConfig catalogConfig, Environment environment)
      throws NoSuchMethodException,
          ClassNotFoundException,
          IllegalAccessException,
          InvocationTargetException,
          InstantiationException {
    AuthorizerConfiguration authorizerConf = SecurityConfigurationManager.getCurrentAuthzConfig();
    AuthenticationConfiguration authenticationConfiguration =
        SecurityConfigurationManager.getCurrentAuthConfig();
    DelegatingContainerRequestFilter delegatingFilter = new DelegatingContainerRequestFilter();
    environment.jersey().register(delegatingFilter);
    // to authenticate request while opening websocket connections
    if (authorizerConf != null) {
      authorizer =
          Class.forName(authorizerConf.getClassName())
              .asSubclass(Authorizer.class)
              .getConstructor()
              .newInstance();
      String filterClazzName = authorizerConf.getContainerRequestFilter();
      ContainerRequestFilter filter;
      if (!StringUtils.isEmpty(filterClazzName)) {
        filter =
            Class.forName(filterClazzName)
                .asSubclass(ContainerRequestFilter.class)
                .getConstructor(AuthenticationConfiguration.class, AuthorizerConfiguration.class)
                .newInstance(authenticationConfiguration, authorizerConf);
        LOG.info("Registering ContainerRequestFilter: {}", filter.getClass().getCanonicalName());
        ContainerRequestFilterManager.getInstance().registerFilter(filter);
      }
    } else {
      LOG.info("Authorizer config not set, setting noop authorizer");
      authorizer = new NoopAuthorizer();
      ContainerRequestFilter filter = new NoopFilter(authenticationConfiguration, null);
      ContainerRequestFilterManager.getInstance().registerFilter(filter);
    }
    Entity.setAuthorizer(authorizer);
  }

  private void reRegisterAuthorizer(
      OpenMetadataApplicationConfig catalogConfig, Environment environment)
      throws NoSuchMethodException,
          ClassNotFoundException,
          IllegalAccessException,
          InvocationTargetException,
          InstantiationException {
    AuthorizerConfiguration authorizerConf = SecurityConfigurationManager.getCurrentAuthzConfig();
    AuthenticationConfiguration authenticationConfiguration =
        SecurityConfigurationManager.getCurrentAuthConfig();
    // to authenticate request while opening websocket connections
    if (authorizerConf != null) {
      authorizer =
          Class.forName(authorizerConf.getClassName())
              .asSubclass(Authorizer.class)
              .getConstructor()
              .newInstance();
      String filterClazzName = authorizerConf.getContainerRequestFilter();
      ContainerRequestFilter filter;
      if (!StringUtils.isEmpty(filterClazzName)) {
        filter =
            Class.forName(filterClazzName)
                .asSubclass(ContainerRequestFilter.class)
                .getConstructor(AuthenticationConfiguration.class, AuthorizerConfiguration.class)
                .newInstance(authenticationConfiguration, authorizerConf);
        LOG.info("Re Registering ContainerRequestFilter: {}", filter.getClass().getCanonicalName());
        ContainerRequestFilterManager.getInstance().registerFilter(filter);
      }
    } else {
      LOG.info("Authorizer config not set, setting noop authorizer");
      authorizer = new NoopAuthorizer();
      ContainerRequestFilter filter = new NoopFilter(authenticationConfiguration, null);
      ContainerRequestFilterManager.getInstance().registerFilter(filter);
    }
    Entity.setAuthorizer(authorizer);
  }

  private void registerAuthenticator(SecurityConfigurationManager catalogConfig) {
    authenticatorHandler = authenticatorForCurrentProvider();
    SecurityConfigurationManager.getInstance().setAuthenticatorHandler(authenticatorHandler);
  }

  private static AuthenticatorHandler authenticatorForCurrentProvider() {
    return switch (SecurityConfigurationManager.getCurrentAuthConfig().getProvider()) {
      case BASIC -> new BasicAuthenticator();
      case LDAP -> new LdapAuthenticator();
        // For all other types, google, okta etc. auth is handled externally
      default -> new NoopAuthenticator();
    };
  }

  private void registerLimits(OpenMetadataApplicationConfig serverConfig)
      throws NoSuchMethodException,
          ClassNotFoundException,
          IllegalAccessException,
          InvocationTargetException,
          InstantiationException {
    LimitsConfiguration limitsConfiguration = serverConfig.getLimitsConfiguration();
    if (limitsConfiguration != null && limitsConfiguration.getEnable()) {
      limits =
          Class.forName(limitsConfiguration.getClassName())
              .asSubclass(Limits.class)
              .getConstructor()
              .newInstance();
    } else {
      LOG.info("Limits config not set, setting DefaultLimits");
      limits = new DefaultLimits();
    }
    limits.init(serverConfig, jdbi);
  }

  private void registerEventFilter(
      OpenMetadataApplicationConfig catalogConfig, Environment environment) {
    if (catalogConfig.getEventHandlerConfiguration() != null) {
      ContainerResponseFilter eventFilter = new EventFilter(catalogConfig);
      environment.jersey().register(eventFilter);
    }
  }

  private void registerUserActivityTracking(Environment environment) {
    // Register the activity tracking filter
    environment.jersey().register(UserActivityFilter.class);

    // Register lifecycle management for UserActivityTracker
    environment
        .lifecycle()
        .manage(
            new Managed() {
              @Override
              public void start() {
                // UserActivityTracker starts automatically on first use
              }

              @Override
              public void stop() {
                UserActivityTracker.getInstance().shutdown();
              }
            });
  }

  private void registerResources(
      OpenMetadataApplicationConfig config, Environment environment, Jdbi jdbi) {
    CollectionRegistry.initialize();
    CollectionRegistry.getInstance()
        .registerResources(
            jdbi,
            environment,
            config,
            authorizer,
            SecurityConfigurationManager.getInstance().getAuthenticatorHandler(),
            limits);

    // Start the Quartz scheduler after all resources are initialized to avoid race conditions
    // where stale triggers fire before entity repositories have seeded their data
    try {
      AppScheduler.getInstance().start();
    } catch (SchedulerException e) {
      LOG.error("Failed to start AppScheduler", e);
    }

    environment.jersey().register(new AuditLogResource(authorizer, auditLogRepository));
    environment.jersey().register(new DiagnosticsResource(authorizer));
    environment.jersey().register(new CsvAsyncJobResource());
    environment.jersey().register(new CsvDocumentationResource());
    environment.jersey().register(new JsonPatchProvider());
    environment.jersey().register(new JsonPatchMessageBodyReader());

    // Register Jetty metrics for monitoring
    JettyMetricsIntegration.registerJettyMetrics(environment);

    // MCP OAuth is handled by servlets registered in McpServer.initializeMcpServer()
    // No JAX-RS resources needed for OAuth endpoints

    // Register QoS handler for request concurrency limiting
    JettyQoSIntegration.registerQoSHandler(environment, config.getQosConfiguration());

    // RDF resources are now automatically registered via @Collection annotation
    if (config.getRdfConfiguration() != null
        && config.getRdfConfiguration().getEnabled() != null
        && Boolean.TRUE.equals(config.getRdfConfiguration().getEnabled())) {
      LOG.info("RDF support is enabled and resources will be registered via CollectionRegistry");
    } else {
      LOG.info(
          "RDF support is disabled - config: {}, enabled: {}",
          config.getRdfConfiguration(),
          config.getRdfConfiguration() != null
              ? config.getRdfConfiguration().getEnabled()
              : "null");
    }

    OMErrorPageHandler eph = new OMErrorPageHandler(config.getWebConfiguration());
    eph.addErrorPage(Response.Status.NOT_FOUND.getStatusCode(), "/");
    environment.getApplicationContext().setErrorHandler(eph);

    CspNonceHandler cspNonceHandler = new CspNonceHandler();
    cspNonceHandler.setHandler(environment.getApplicationContext().getHandler());
    environment.getApplicationContext().setHandler(cspNonceHandler);
  }

  private void initializeWebsockets(
      OpenMetadataApplicationConfig catalogConfig, Environment environment) {
    String pathSpec = "/api/v1/push/feed/*";

    LOG.info("Initializing WebSockets");
    LOG.info("WebSocket pathSpec: {}", pathSpec);
    LOG.info(
        "Application Context Path during WebSocket init: {}",
        environment.getApplicationContext().getContextPath());

    if (SecurityConfigurationManager.getCurrentAuthzConfig() != null) {
      socketAddressFilter =
          new SocketAddressFilter(
              SecurityConfigurationManager.getCurrentAuthConfig(),
              SecurityConfigurationManager.getCurrentAuthzConfig());
    } else {
      LOG.warn(
          "No authorizer configuration is present: push-feed WebSocket handshakes have no token"
              + " validator or session store and will be rejected"
              + " (ADR:2026-10-26-push-feed-handshakes-always-authenticate)");
      socketAddressFilter = new SocketAddressFilter();
    }
    SocketAddressFilter websocketFilter = socketAddressFilter;
    SecurityConfigurationManager.getInstance()
        .addConfigurationChangeListener(
            pushFeedReloadListener(
                websocketFilter,
                SecurityConfigurationManager.getCurrentAuthConfig().getProvider(),
                WebSocketManager::getInstance));

    EngineIoServerOptions eioOptions = EngineIoServerOptions.newFromDefault();
    eioOptions.setAllowedCorsOrigins(null);
    eioOptions.setMaxTimeoutThreadPoolSize(8);
    buildPushFeedSockets(eioOptions, websocketFilter);
    initializeWebSocketRelay(catalogConfig, environment);
    FilterHolder socketAddressFilterHolder = new FilterHolder();
    socketAddressFilterHolder.setFilter(socketAddressFilter);
    environment
        .getApplicationContext()
        .addFilter(socketAddressFilterHolder, pathSpec, EnumSet.of(DispatcherType.REQUEST));
    environment.getApplicationContext().addServlet(new ServletHolder(new FeedServlet()), pathSpec);
    // Upgrade connection to websocket from Http
    try {
      JettyWebSocketServletContainerInitializer.configure(
          environment.getApplicationContext(),
          (servletContext, wsContainer) -> {
            wsContainer.setMaxTextMessageSize(65535);
            wsContainer.setMaxBinaryMessageSize(65535);

            // Register endpoint using Jetty 12 WebSocket API
            wsContainer.addMapping(
                pathSpec,
                (upgradeRequest, upgradeResponse) -> {
                  HandshakeIdentity identity =
                      authenticateUpgrade(websocketFilter, upgradeRequest, upgradeResponse);
                  // A rejected upgrade already answered with 401, 403 or 503; a null creator result
                  // stops the negotiation instead of surfacing it as a creator failure.
                  return identity == null
                      ? null
                      : new Jetty12WebSocketHandler(
                          WebSocketManager.getInstance().getEngineIoServer(), identity);
                });
          });
    } catch (Exception ex) {
      LOG.error("Websocket configuration error: {}", ex.getMessage());
    }
  }

  /**
   * Applies a security reload to the push feed: handshakes from now on are validated under the new
   * configuration, and a provider switch closes the sockets already open. Each reload is compared
   * with the provider the previous one (or the boot) applied. The manager is looked up when a
   * reload fires, as the feed servlet does, because the listener is registered before it is built.
   */
  @VisibleForTesting
  static ConfigurationChangeListener pushFeedReloadListener(
      SocketAddressFilter websocketFilter,
      AuthProvider bootProvider,
      Supplier<WebSocketManager> sockets) {
    AtomicReference<AuthProvider> appliedProvider = new AtomicReference<>(bootProvider);
    return (authConfig, authzConfig, mcpConfig) -> {
      websocketFilter.updateConfiguration(authConfig, authzConfig);
      AuthProvider current = authConfig.getProvider();
      closeSocketsOnProviderSwitch(appliedProvider.getAndSet(current), current, sockets.get());
    };
  }

  /**
   * The manager judges a registering or swept socket's provider against the one this filter
   * validates under, not the published configuration: a reload publishes before it initializes the
   * new authenticator and rolls back if that fails, while only a reload that succeeded rebuilds the
   * filter. ADR:2026-10-20-a-refresh-ends-sessions-issued-by-a-provider-no-longer-configured
   *
   * <p>The sweep also closes the sockets of a user who is gone, and a user delete tells the other
   * servers to close that user's sockets.
   * ADR:2026-11-26-a-push-feed-socket-without-a-session-ends-when-its-token-expires-or-its-user-is-deleted
   */
  @VisibleForTesting
  static void buildPushFeedSockets(
      EngineIoServerOptions options, SocketAddressFilter websocketFilter) {
    WebSocketManager.WebSocketManagerBuilder.build(
        options,
        new PushFeedSocketPolicy(
            websocketFilter::validatingProvider,
            Clock.systemUTC(),
            PushFeedUserPresence::isGone,
            OpenMetadataApplication::publishUserAccessEnded));
  }

  /**
   * A revoke without a session id: peers close every socket the deleted user holds on them. Peers
   * without Redis never get it, and their sweep closes those sockets instead.
   */
  @VisibleForTesting
  static void publishUserAccessEnded(UUID userId) {
    CacheInvalidationPubSub pubSub = CacheBundle.getCacheInvalidationPubSub();
    if (pubSub != null) {
      pubSub.publish(
          CacheInvalidationPubSub.TYPE_SESSION, userId, null, CacheInvalidationPubSub.OP_REVOKE);
    }
  }

  /**
   * A provider switch closes every push-feed socket on this server; each client must handshake
   * again under the new configuration. A rename between the two native-password names closes
   * nothing.
   * ADR:2026-10-20-a-refresh-ends-sessions-issued-by-a-provider-no-longer-configured
   */
  @VisibleForTesting
  static void closeSocketsOnProviderSwitch(
      AuthProvider previous, AuthProvider current, WebSocketManager sockets) {
    if (SessionProviders.isFromAnotherProvider(previous.value(), current)) {
      LOG.info(
          "Authentication provider changed from {} to {}; closing every push-feed socket on this"
              + " server",
          previous.value(),
          current.value());
      sockets.disconnectAll();
    }
  }

  /**
   * The servlet filter chain never sees a WebSocket upgrade — Jetty's upgrade negotiation runs
   * before it — so this is where the websocket transport's handshake is authenticated. The
   * returned identity is stamped into the socket's connection headers by the handler, mirroring
   * what the servlet filter stamps for the polling transport (ADR:2026-10-26-push-feed-handshakes-always-authenticate).
   */
  static HandshakeIdentity authenticateUpgrade(
      SocketAddressFilter websocketFilter,
      JettyServerUpgradeRequest upgradeRequest,
      JettyServerUpgradeResponse upgradeResponse) {
    try {
      return websocketFilter.authenticate(upgradeRequest.getHttpServletRequest());
    } catch (CredentialUnavailableException unavailable) {
      LOG.debug("[WSUpgrade] Push-feed upgrade token could not be confirmed", unavailable);
      answerRetryLater(upgradeResponse, unavailable.retryAfterSeconds());
    } catch (HandshakeRejectedException reject) {
      LOG.info("[WSUpgrade] Rejected push-feed WebSocket upgrade: {}", reject.getMessage());
      answerFailedUpgrade(upgradeResponse, reject.getStatus(), reject.getMessage());
    } catch (AuthenticationException reject) {
      answerFailedUpgrade(
          upgradeResponse, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized WebSocket handshake");
    }
    // The failed upgrade response completes the exchange; null only stops the socket negotiation.
    return null;
  }

  private static void answerRetryLater(
      JettyServerUpgradeResponse upgradeResponse, long retryAfterSeconds) {
    upgradeResponse.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
    answerFailedUpgrade(
        upgradeResponse,
        HttpServletResponse.SC_SERVICE_UNAVAILABLE,
        CredentialUnavailableException.CLIENT_MESSAGE);
  }

  private static void answerFailedUpgrade(
      JettyServerUpgradeResponse upgradeResponse, int status, String message) {
    try {
      upgradeResponse.sendError(status, message);
    } catch (IOException ex) {
      LOG.warn("[WSUpgrade] Failed to answer push-feed handshake rejection", ex);
    }
  }

  // Selects the cross-pod WebSocket relay behind sendToOne: Redis pub/sub when a Redis cache is
  // configured, otherwise the DB-poll relay. A Redis relay that cannot start fails boot loudly
  // (below) rather than leaving cross-pod delivery silently off.
  private void initializeWebSocketRelay(
      OpenMetadataApplicationConfig catalogConfig, Environment environment) {
    org.openmetadata.service.cache.CacheConfig cacheConfig = catalogConfig.getCacheConfig();
    boolean redisConfigured =
        cacheConfig != null
            && cacheConfig.provider == org.openmetadata.service.cache.CacheConfig.Provider.redis;
    org.openmetadata.service.socket.WebSocketRelay relay = null;
    try {
      if (redisConfigured) {
        relay = new org.openmetadata.service.socket.RedisWebSocketRelay(cacheConfig);
      } else {
        relay =
            new org.openmetadata.service.socket.DbWebSocketRelay(
                Entity.getJdbi().onDemand(org.openmetadata.service.socket.WsRelayDAO.class));
      }
    } catch (Exception e) {
      LOG.error("Failed to initialize WebSocket relay; staying node-local", e);
      return; // WebSocketManager keeps its no-op relay (node-local delivery).
    }
    relay.start();
    if (redisConfigured && !relay.isRunning()) {
      // Boot continues with the relay inert rather than failing. Log loudly so the condition is
      // visible; cross-pod WebSocket delivery stays off until Redis is reachable.
      LOG.warn(
          "Redis WebSocket relay did not connect (CACHE_PROVIDER=redis); cross-pod WebSocket "
              + "delivery is disabled until Redis is reachable. Check the Redis connection.");
    }
    WebSocketManager.getInstance().setRelay(relay);
    org.openmetadata.service.socket.WebSocketRelay startedRelay = relay;
    environment
        .lifecycle()
        .manage(
            new Managed() {
              @Override
              public void start() {
                // Already started above so it is active before the first frame.
              }

              @Override
              public void stop() {
                startedRelay.stop();
              }
            });
    LOG.info("WebSocket relay enabled: {}", relay.getClass().getSimpleName());
  }

  protected void registerDistributedJobParticipant(Environment environment, Jdbi jdbi) {
    try {
      CollectionDAO collectionDAO = jdbi.onDemand(CollectionDAO.class);
      SearchRepository searchRepository = Entity.getSearchRepository();
      String serverId = ServerIdentityResolver.getInstance().getServerId();

      DistributedJobParticipant participant =
          new DistributedJobParticipant(collectionDAO, searchRepository, serverId);
      environment.lifecycle().manage(participant);

      LOG.info(
          "Registered DistributedJobParticipant for distributed search indexing using database polling");
    } catch (Exception e) {
      LOG.warn("Failed to register DistributedJobParticipant", e);
    }
  }

  public static void main(String[] args) throws Exception {
    OpenMetadataApplication openMetadataApplication = new OpenMetadataApplication();
    openMetadataApplication.run(args);
  }

  public static class ManagedShutdown implements Managed {

    @Override
    public void start() {
      EntityCacheRepair.start();
      LOG.info("Starting the application");
    }

    @Override
    public void stop() throws InterruptedException, SchedulerException {
      LOG.info("Cache with Id Stats {}", EntityRepository.CACHE_WITH_ID.stats());
      LOG.info("Cache with name Stats {}", EntityRepository.CACHE_WITH_NAME.stats());
      EntityCacheRepair.shutdown();
      EventSubscriptionScheduler.shutDown();
      Channels.closeTransports();
      RdfUpdater.stop();
      AsyncService.getInstance().shutdown();
      // Before the lanes close: the reconcile's and the refresh's queued changes go to the retry
      // queue and the ones in progress stop, so the refresh's lane parts still queued are shed with
      // the rest. The reconcile stops first: its pages queue chunk refreshes.
      closeBackgroundSearchRefreshes();
      EntityLifecycleEventDispatcher.getInstance().shutdown();
      AppScheduler.shutDown();
      // Before RDF teardown: closing the engine can still fire workflow listeners that write
      // through to repositories, and those writes may fan out to the RDF updater.
      WorkflowHandler.shutDown();
      RdfUpdater.disable();
      LOG.info("Stopping the application");
    }
  }

  private static void closeBackgroundSearchRefreshes() {
    SearchRepository searchRepository = Entity.getSearchRepository();
    if (searchRepository != null) {
      searchRepository.closeInheritedReferenceReconcile();
      searchRepository.closeChildChunkAccessRefresh();
    }
  }

  public static class WebSocketSessionValidator implements Managed {
    private static final long DEFAULT_VALIDATION_INTERVAL_SECONDS = 60L;
    private static final long MIN_VALIDATION_INTERVAL_SECONDS = 15L;
    private static final String VALIDATION_INTERVAL_PROPERTY =
        "openmetadata.websocketSessionValidationIntervalSeconds";
    private static final String VALIDATION_INTERVAL_ENV =
        "WEBSOCKET_SESSION_VALIDATION_INTERVAL_SECONDS";
    private final SessionService sessionService;
    private final long validationIntervalSeconds;
    private ScheduledExecutorService scheduler;

    public WebSocketSessionValidator(SessionService sessionService) {
      this(sessionService, resolveValidationIntervalSeconds());
    }

    WebSocketSessionValidator(SessionService sessionService, long validationIntervalSeconds) {
      this.sessionService = sessionService;
      this.validationIntervalSeconds =
          Math.max(MIN_VALIDATION_INTERVAL_SECONDS, validationIntervalSeconds);
    }

    @Override
    public void start() {
      scheduler =
          Executors.newSingleThreadScheduledExecutor(
              runnable -> {
                Thread thread = new Thread(runnable, "om-websocket-session-validator");
                thread.setDaemon(true);
                return thread;
              });
      scheduler.scheduleWithFixedDelay(
          this::validateSessions,
          validationIntervalSeconds,
          validationIntervalSeconds,
          TimeUnit.SECONDS);
    }

    @Override
    public void stop() {
      if (scheduler != null) {
        scheduler.shutdownNow();
      }
    }

    private void validateSessions() {
      try {
        WebSocketManager wsManager = WebSocketManager.getInstance();
        if (wsManager != null) {
          wsManager.disconnectInactiveSessions(
              sessionService, TimeUnit.SECONDS.toMillis(validationIntervalSeconds));
        }
      } catch (Exception e) {
        LOG.debug("WebSocket session validation failed", e);
      }
    }

    private static long resolveValidationIntervalSeconds() {
      String configured = System.getProperty(VALIDATION_INTERVAL_PROPERTY);
      if (configured == null || configured.isBlank()) {
        configured = System.getenv(VALIDATION_INTERVAL_ENV);
      }
      if (configured == null || configured.isBlank()) {
        return DEFAULT_VALIDATION_INTERVAL_SECONDS;
      }
      try {
        return Long.parseLong(configured.trim());
      } catch (NumberFormatException e) {
        LOG.warn(
            "Invalid WebSocket session validation interval '{}'; using default {} seconds",
            configured,
            DEFAULT_VALIDATION_INTERVAL_SECONDS);
        return DEFAULT_VALIDATION_INTERVAL_SECONDS;
      }
    }
  }
}
