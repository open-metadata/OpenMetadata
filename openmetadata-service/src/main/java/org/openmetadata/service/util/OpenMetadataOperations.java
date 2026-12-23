package org.openmetadata.service.util;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.ORGANIZATION_NAME;
import static org.openmetadata.service.apps.bundles.insights.utils.TimestampUtils.timestampToString;
import static org.openmetadata.service.jdbi3.UserRepository.AUTH_MECHANISM_FIELD;
import static org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineResource.COLLECTION_PATH;
import static org.openmetadata.service.util.AsciiTable.printOpenMetadataText;
import static org.openmetadata.service.util.DateStrings.getDateStringEpochMilli;
import static org.openmetadata.service.util.UserUtil.updateUserWithHashedPwd;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.configuration.EnvironmentVariableSubstitutor;
import io.dropwizard.configuration.FileConfigurationSourceProvider;
import io.dropwizard.configuration.SubstitutingSourceProvider;
import io.dropwizard.configuration.YamlConfigurationFactory;
import io.dropwizard.db.DataSourceFactory;
import io.dropwizard.jackson.Jackson;
import io.dropwizard.jersey.validation.Validators;
import jakarta.validation.Validator;
import jakarta.ws.rs.BadRequestException;
import java.io.Console;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Scanner;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.OpenMetadataBaseUrlConfiguration;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.email.SmtpSettings;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppMarketPlaceDefinition;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppSchedule;
import org.openmetadata.schema.entity.app.CreateApp;
import org.openmetadata.schema.entity.app.ScheduleTimeline;
import org.openmetadata.schema.entity.applications.configuration.internal.BackfillConfiguration;
import org.openmetadata.schema.entity.applications.configuration.internal.DataInsightsAppConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.metadata.AuthProvider;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.VersionUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.TypeRegistry;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.apps.bundles.insights.DataInsightsApp;
import org.openmetadata.service.apps.bundles.searchIndex.OrphanedIndexCleaner;
import org.openmetadata.service.apps.bundles.searchIndex.SearchIndexEntityTypes;
import org.openmetadata.service.apps.bundles.searchIndex.SlackWebApiClient;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.config.source.ConfigSources;
import org.openmetadata.service.config.source.ConfigTemplateKind;
import org.openmetadata.service.config.source.DeploymentConfig;
import org.openmetadata.service.config.source.RawConfigCapture;
import org.openmetadata.service.config.source.SettingsSourceService;
import org.openmetadata.service.events.AuditExcludeFilterFactory;
import org.openmetadata.service.events.AuditOnlyFilterFactory;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.fernet.KeyRing;
import org.openmetadata.service.fernet.rotation.FernetKeyRotation;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.AppMarketPlaceRepository;
import org.openmetadata.service.jdbi3.AppRepository;
import org.openmetadata.service.jdbi3.BotRepository;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRelationshipRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.EventSubscriptionRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.PolicyRepository;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.jdbi3.TokenRepository;
import org.openmetadata.service.jdbi3.TypeRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.logging.SwitchableAccessLayoutFactory;
import org.openmetadata.service.logging.SwitchableEventLayoutFactory;
import org.openmetadata.service.migration.MigrationValidationClient;
import org.openmetadata.service.migration.api.MigrationWorkflow;
import org.openmetadata.service.migration.utils.v212.DomainLineageRebuild;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRowCopier;
import org.openmetadata.service.resources.CollectionRegistry;
import org.openmetadata.service.resources.apps.AppMapper;
import org.openmetadata.service.resources.apps.AppMarketPlaceMapper;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.IndexMappingVersionTracker;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchRepositoryFactory;
import org.openmetadata.service.search.TimeSeriesIndexRebuild;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.fitness.FitnessVerdict;
import org.openmetadata.service.search.fitness.SearchClusterFitnessAnalyzer;
import org.openmetadata.service.search.fitness.SearchClusterFitnessReport;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.utils.EmbeddedEntityTypes;
import org.openmetadata.service.secrets.SecretNamespace;
import org.openmetadata.service.secrets.SecretPathMigration;
import org.openmetadata.service.secrets.SecretPathMigrationReport;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.SecretsManagerUpdateService;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.jwt.BotTokenRegenerator;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.jwt.JwtSigningKey;
import org.openmetadata.service.security.jwt.PersonalAccessTokenRegenerator;
import org.openmetadata.service.security.session.JdbcSessionStore;
import org.openmetadata.service.security.session.SessionService;
import org.openmetadata.service.seeding.SeedDataGate;
import org.openmetadata.service.util.dbtune.AutoTuner;
import org.openmetadata.service.util.dbtune.DbTuneDiagnosis;
import org.openmetadata.service.util.dbtune.DbTuneReport;
import org.openmetadata.service.util.dbtune.DbTuneResult;
import org.openmetadata.service.util.dbtune.Diagnostic;
import org.openmetadata.service.util.dbtune.MysqlAutoTuner;
import org.openmetadata.service.util.dbtune.MysqlDiagnostic;
import org.openmetadata.service.util.dbtune.PostgresAutoTuner;
import org.openmetadata.service.util.dbtune.PostgresDiagnostic;
import org.openmetadata.service.util.dbtune.TableRecommendation;
import org.openmetadata.service.util.jdbi.DatabaseAuthenticationProviderFactory;
import org.openmetadata.service.util.jdbi.JdbiUtils;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

@Slf4j
@Command(
    name = "OpenMetadataSetup",
    mixinStandardHelpOptions = true,
    version = "OpenMetadataSetup 1.3",
    description =
        "Creates or Migrates Database/Search Indexes. ReIndex the existing data into Elastic Search "
            + "or OpenSearch. Re-Deploys the service pipelines.")
public class OpenMetadataOperations implements Callable<Integer> {

  private static final String CATALOG_VERSION_RESOURCE = "/catalog/VERSION";
  private static final String UNKNOWN_VERSION = "unknown";
  private static final String DEFAULT_VERSION = "1.8.0-SNAPSHOT";
  // Exit code of `rebuild-domain-lineage --status` while a rebuild or a domain reindex is due.
  private static final int DOMAIN_LINEAGE_REPAIR_DUE = 2;
  private static final long NOT_A_DOMAIN_LINEAGE_REINDEX = -1;
  private static final Duration DEPLOY_CONNECT_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration MIN_DEPLOY_CHUNK_TIMEOUT = Duration.ofMinutes(2);
  private static final String STATUS_DEPLOYED = "DEPLOYED";
  private static final String STATUS_FAILED = "FAILED";
  private static final String STATUS_UNKNOWN = "UNKNOWN";
  private static final String STATUS_NO_RESPONSE = "NO_RESPONSE";
  private static final String STATUS_SKIPPED_DELETED_SERVICE = "SKIPPED - service is soft-deleted";
  private static final int STATUS_COLUMN_INDEX = 3;
  private static final int EXIT_KEY_MISMATCH = 2;
  private static final int EXIT_REFUSED = 2;
  private static final int DEFAULT_CHUNK_SIZE = 20;
  private static final int DEFAULT_SECONDS_PER_PIPELINE = 30;

  private OpenMetadataApplicationConfig config;
  private Jdbi jdbi;
  private SearchRepository searchRepository;
  private String nativeSQLScriptRootPath;
  private String extensionSQLScriptRootPath;
  private SecretsManager secretsManager;
  private CollectionDAO collectionDAO;

  @Option(
      names = {"-d", "--debug"},
      defaultValue = "false")
  private boolean debug;

  @Option(
      names = {"-c", "--config"},
      required = true)
  private String configFilePath;

  @Override
  public Integer call() {
    LOG.info(
        "Subcommand needed: 'info', 'validate', 'repair', 'check-connection', "
            + "'drop-create', 'changelog', 'migrate', 'migrate-secrets', 'reindex', 'reembed', 'reindex-rdf', 'reindexdi', 'deploy-pipelines', "
            + "'dbServiceCleanup', 'relationshipCleanup', 'tagUsageCleanup', 'drop-indexes', 'remove-security-config', 'create-indexes', "
            + "'setOpenMetadataUrl', 'configureEmailSettings', 'get-security-config', 'update-security-config', 'install-app', 'delete-app', 'create-user', 'reset-password', "
            + "'syncAlertOffset', 'analyze-tables', 'db-tune', 'search-fitness', 'cleanup-flowable-history', 'regenerate-bot-tokens', "
            + "'rotate-fernet-key', 'migrate-secret-paths', 'check-lineage'");
    LOG.info(
        "Use 'reindex --auto-tune' for automatic performance optimization based on cluster capabilities");
    LOG.info(
        "Use 'db-tune' for a per-table autovacuum / InnoDB stats tuning report; add --apply to "
            + "execute the recommendations, --analyze to refresh planner stats on changed tables, "
            + "and --diagnose to surface unused indexes, bloat, slow queries, and other DBA findings");
    LOG.info(
        "Use 'cleanup-flowable-history --delete --runtime-batch-size=1000 --history-batch-size=1000' for Flowable cleanup with custom options");
    LOG.info(
        "Use 'regenerate-bot-tokens --expiry <value>' to regenerate the JWT tokens of all bots "
            + "except revoked ones; add --include-user-tokens to also regenerate active user "
            + "Personal Access Tokens (preserving their expiry), and --skip-current to leave "
            + "tokens the configured key already signs unchanged. "
            + "Expiry values: OneHour, One (1 day), Seven (7 days), Thirty, Sixty, Ninety, Unlimited (default)");
    LOG.info(
        "Use 'rotate-fernet-key' to see which stored values still need an older Fernet key; add "
            + "--apply to re-encrypt them with the primary key (--yes skips the prompt, "
            + "--every-table also reads the large tables that cannot hold a secret)");
    LOG.info(
        "Use 'migrate-secret-paths --from-cluster <old>' after changing the cluster name or the "
            + "secrets manager prefix to see which secrets still sit at their old ids; add --apply "
            + "to copy them to the current ids, and --delete-old in a later run to remove the "
            + "old copies");
    return 0;
  }

  @Command(
      name = "info",
      description =
          "Shows the list of migrations applied and the pending migration "
              + "waiting to be applied on the target database")
  public Integer info() {
    try {
      parseConfig();

      // Then get the native migration info from SERVER_CHANGE_LOG and SERVER_MIGRATION_SQL_LOGS
      LOG.info("Native System Data Migrations:");
      MigrationDAO migrationDAO = jdbi.onDemand(MigrationDAO.class);
      List<MigrationDAO.ServerChangeLog> serverChangeLogs =
          migrationDAO.listMetricsFromDBMigrations();

      // Create a formatted display for native migrations
      Set<String> columns = new LinkedHashSet<>(Set.of("version", "installedOn", "status"));
      List<List<String>> rows = new ArrayList<>();

      for (MigrationDAO.ServerChangeLog serverChangeLog : serverChangeLogs) {
        List<String> row = new ArrayList<>();
        row.add(serverChangeLog.getVersion());
        row.add(serverChangeLog.getInstalledOn());

        if (serverChangeLog.getMetrics() != null) {
          JsonNode metricsJson = new ObjectMapper().readTree(serverChangeLog.getMetrics());
          metricsJson
              .fields()
              .forEachRemaining(
                  entry -> {
                    columns.add(entry.getKey());
                    row.add(entry.getValue().toString());
                  });
        }
        rows.add(row);
      }

      printToAsciiTable(columns.stream().toList(), rows, "No Native Migrations Found");

      return 0;
    } catch (Exception e) {
      LOG.error("Failed due to ", e);
      return 1;
    }
  }

  @Command(
      name = "search-fitness",
      description =
          "Diagnose whether the configured Elasticsearch/OpenSearch cluster is sized for the "
              + "current OpenMetadata data footprint. Reports per-index size + avg doc bytes, "
              + "disk watermarks, heap/CPU, thread-pool rejections, circuit breakers, shard "
              + "layout, and capacity recommendations.")
  public Integer searchFitness(
      @Option(
              names = {"--json"},
              defaultValue = "false",
              description = "Print the full report as JSON to stdout instead of an ASCII summary.")
          boolean jsonOutput) {
    try {
      parseConfig();
      SearchClusterFitnessAnalyzer analyzer = new SearchClusterFitnessAnalyzer(searchRepository);
      SearchClusterFitnessReport report = analyzer.analyze();
      if (jsonOutput) {
        System.out.println(JsonUtils.pojoToJson(report, true));
      } else {
        printSearchFitnessReport(report);
      }
      return report.getOverallVerdict() == FitnessVerdict.OVERLOADED ? 2 : 0;
    } catch (Exception e) {
      LOG.error("Failed to compute search fitness due to ", e);
      return 1;
    }
  }

  private void printSearchFitnessReport(SearchClusterFitnessReport report) {
    LOG.info("=== Search Cluster Fitness ===");
    LOG.info(
        "Verdict: {} — {}",
        report.getOverallVerdict(),
        report.getSummary() == null ? "" : report.getSummary());
    LOG.info(
        "Cluster: {} {} ({}), status={}, nodes={}, data nodes={}, OM indices matched={}, cluster reports={} total indices, shards={}",
        report.getSearchDistribution(),
        report.getSearchVersion(),
        report.getClusterName(),
        report.getClusterStatus(),
        report.getTotalNodes(),
        report.getDataNodes(),
        report.getTotalIndices(),
        report.getClusterIndicesCount() == null ? "?" : report.getClusterIndicesCount(),
        report.getTotalShards());
    if (report.getSizingGuidance() != null) {
      var g = report.getSizingGuidance();
      LOG.info(
          "Sizing: {} | observed {} data node(s); recommended ≥{} | recommended heap/node {} | recommended disk/node {}",
          g.getVerdict(),
          g.getObservedDataNodes(),
          g.getRecommendedDataNodes(),
          g.getRecommendedHeapPerNodeBytes() == null
              ? "?"
              : (g.getRecommendedHeapPerNodeBytes() / (1024 * 1024)) + "MB",
          g.getRecommendedDiskPerNodeBytes() == null
              ? "?"
              : (g.getRecommendedDiskPerNodeBytes() / (1024 * 1024)) + "MB");
      LOG.info("Sizing rationale: {}", g.getRationale());
    }
    List<List<String>> indexRows = new ArrayList<>();
    if (report.getIndices() != null) {
      for (var idx : report.getIndices()) {
        indexRows.add(
            List.of(
                idx.getIndexName(),
                idx.getDocsCount() == null ? "-" : String.valueOf(idx.getDocsCount()),
                idx.getPrimarySizeBytes() == null
                    ? "-"
                    : (idx.getPrimarySizeBytes() / (1024 * 1024)) + " MB",
                idx.getAvgDocBytes() == null ? "-" : (idx.getAvgDocBytes() / 1024) + " KB",
                idx.getPrimaryShards() == null
                    ? "-"
                    : idx.getPrimaryShards() + "/" + idx.getReplicaShards(),
                idx.getHealth() == null ? "-" : idx.getHealth()));
      }
    }
    printToAsciiTable(
        List.of("index", "docs", "primary", "avg/doc", "shards (p/r)", "health"),
        indexRows,
        "No OpenMetadata-managed indices found");
    List<List<String>> signalRows = new ArrayList<>();
    if (report.getSignals() != null) {
      for (var s : report.getSignals()) {
        signalRows.add(
            List.of(
                s.getSeverity() == null ? "-" : s.getSeverity().name(),
                s.getName() == null ? "-" : s.getName(),
                s.getObserved() == null ? "-" : s.getObserved(),
                s.getThreshold() == null ? "-" : s.getThreshold(),
                s.getRecommendation() == null ? "" : s.getRecommendation()));
      }
    }
    printToAsciiTable(
        List.of("severity", "signal", "observed", "threshold", "recommendation"),
        signalRows,
        "No signals fired — cluster looks healthy");
    if (report.getOtherIndicesOnCluster() != null && !report.getOtherIndicesOnCluster().isEmpty()) {
      LOG.info(
          "No OpenMetadata indices matched. Top indices actually present on the cluster (for diagnosis):");
      List<List<String>> otherRows = new ArrayList<>();
      for (var idx : report.getOtherIndicesOnCluster()) {
        otherRows.add(
            List.of(
                idx.getIndexName(),
                idx.getDocsCount() == null ? "-" : String.valueOf(idx.getDocsCount()),
                idx.getPrimarySizeBytes() == null
                    ? "-"
                    : (idx.getPrimarySizeBytes() / (1024 * 1024)) + " MB",
                idx.getPrimaryShards() == null
                    ? "-"
                    : idx.getPrimaryShards() + "/" + idx.getReplicaShards(),
                idx.getHealth() == null ? "-" : idx.getHealth()));
      }
      printToAsciiTable(
          List.of("index (observed)", "docs", "primary", "shards (p/r)", "health"),
          otherRows,
          "(none)");
    }
    if (report.getInaccessibleMetrics() != null && !report.getInaccessibleMetrics().isEmpty()) {
      LOG.info(
          "Note: the following metrics were not accessible on this cluster (likely managed-service restrictions): {}",
          String.join(", ", report.getInaccessibleMetrics()));
    }
  }

  @Command(
      name = "validate",
      description =
          "Checks if the all the migrations haven been applied " + "on the target database.")
  public Integer validate() {
    try {
      parseConfig();
      // Validate native migrations
      ConnectionType connType = ConnectionType.from(config.getDataSourceFactory().getDriverClass());
      DatasourceConfig.initialize(connType.label);
      MigrationWorkflow workflow =
          new MigrationWorkflow(
              jdbi,
              config.getMigrationConfiguration().getNativePath(),
              connType,
              config.getMigrationConfiguration().getExtensionPath(),
              config.getMigrationConfiguration().getFlywayPath(),
              config,
              false);
      workflow.loadMigrations();
      workflow.validateMigrationsForServer();
      return 0;
    } catch (Exception e) {
      LOG.error("Database migration validation failed due to ", e);
      return 1;
    }
  }

  @Command(
      name = "repair",
      description =
          "Repairs the SERVER_MIGRATION_SQL_LOGS and SERVER_CHANGE_LOG tables which are used to track "
              + "all the migrations on the target database This involves removing entries for the failed migrations and update"
              + "the checksum of migrations already applied on the target database")
  public Integer repair() {
    try {
      parseConfig();
      // Get the migration workflow to repair native migrations
      ConnectionType connType = ConnectionType.from(config.getDataSourceFactory().getDriverClass());
      DatasourceConfig.initialize(connType.label);

      // Handle repair of SERVER_MIGRATION_SQL_LOGS and SERVER_CHANGE_LOG tables
      try {
        List<String> failedVersions =
            jdbi.withHandle(
                handle ->
                    handle
                        .createQuery(
                            "SELECT version FROM SERVER_CHANGE_LOG WHERE status = 'FAILED'")
                        .mapTo(String.class)
                        .list());

        if (!failedVersions.isEmpty()) {
          LOG.info("Found {} failed migrations in SERVER_CHANGE_LOG", failedVersions.size());

          // Remove failed migrations from SERVER_CHANGE_LOG
          jdbi.useHandle(
              handle ->
                  handle
                      .createUpdate("DELETE FROM SERVER_CHANGE_LOG WHERE status = 'FAILED'")
                      .execute());

          // Clean up related entries in SERVER_MIGRATION_SQL_LOGS
          for (String version : failedVersions) {
            jdbi.useHandle(
                handle ->
                    handle
                        .createUpdate(
                            "DELETE FROM SERVER_MIGRATION_SQL_LOGS WHERE version = :version")
                        .bind("version", version)
                        .execute());
          }
        }
      } catch (Exception e) {
        LOG.error("Error repairing SERVER_CHANGE_LOG and SERVER_MIGRATION_SQL_LOGS tables", e);
        throw e;
      }
      return 0;
    } catch (Exception e) {
      LOG.error("Repair of migration tables failed due to ", e);
      return 1;
    }
  }

  @Command(
      name = "setOpenMetadataUrl",
      description = "Set or update the OpenMetadata URL in the system repository")
  public Integer setOpenMetadataUrl(
      @Option(
              names = {"-u", "--url"},
              description = "OpenMetadata URL to store in the system repository",
              required = true)
          String openMetadataUrl) {
    try {
      OpenMetadataBaseUrlValidator.validateUrl(openMetadataUrl);
      URI uri = URI.create(openMetadataUrl);
      parseConfig();
      Settings updatedSettings =
          new Settings()
              .withConfigType(SettingsType.OPEN_METADATA_BASE_URL_CONFIGURATION)
              .withConfigValue(
                  new OpenMetadataBaseUrlConfiguration().withOpenMetadataUrl(uri.toString()));

      Entity.getSystemRepository().createOrUpdate(updatedSettings);
      LOG.info("Updated OpenMetadata URL to: {}", openMetadataUrl);
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to set OpenMetadata URL due to: ", e);
      return 1;
    }
  }

  @Command(
      name = "configureEmailSettings",
      description =
          "Set or update the SMTP/Email configuration in the OpenMetadata system repository")
  public Integer configureEmailSettings(
      @Option(
              names = {"--emailingEntity"},
              description = "Identifier or entity name used for sending emails (e.g. OpenMetadata)",
              required = true)
          String emailingEntity,
      @Option(
              names = {"--supportUrl"},
              description =
                  "Support URL for help or documentation (e.g. https://slack.open-metadata.org)",
              required = true)
          String supportUrl,
      @Option(
              names = {"--enableSmtpServer"},
              description = "Flag indicating whether SMTP server is enabled (true/false)",
              required = true,
              arity = "1")
          boolean enableSmtpServer,
      @Option(
              names = {"--senderMail"},
              description = "Sender email address used for outgoing messages",
              required = true)
          String senderMail,
      @Option(
              names = {"--serverEndpoint"},
              description = "SMTP server endpoint (host)",
              required = true)
          String serverEndpoint,
      @Option(
              names = {"--serverPort"},
              description = "SMTP server port",
              required = true)
          String serverPort,
      @Option(
              names = {"--username"},
              description = "SMTP server username",
              required = true)
          String username,
      @Option(
              names = {"--password"},
              description = "SMTP server password (may be masked)",
              interactive = true,
              arity = "0..1",
              required = true)
          char[] password,
      @Option(
              names = {"--transportationStrategy"},
              description = "SMTP connection strategy (one of: SMTP, SMTPS, SMTP_TLS)",
              required = true)
          String transportationStrategy,
      @Option(
              names = {"--templatePath"},
              description = "Custom path to email templates (if needed)")
          String templatePath,
      @Option(
              names = {"--templates"},
              description = "Email templates (e.g. openmetadata, collate)",
              required = true)
          String templates) {
    try {
      parseConfig();

      SmtpSettings smtpSettings = new SmtpSettings();
      smtpSettings.setEmailingEntity(emailingEntity);
      smtpSettings.setSupportUrl(supportUrl);
      smtpSettings.setEnableSmtpServer(enableSmtpServer);
      smtpSettings.setSenderMail(senderMail);
      smtpSettings.setServerEndpoint(serverEndpoint);

      smtpSettings.setServerPort(Integer.parseInt(serverPort));

      smtpSettings.setUsername(username);
      smtpSettings.setPassword(password != null ? new String(password) : "");

      try {
        smtpSettings.setTransportationStrategy(
            SmtpSettings.TransportationStrategy.valueOf(transportationStrategy.toUpperCase()));
      } catch (IllegalArgumentException e) {
        LOG.warn(
            "Invalid transportation strategy '{}'. Falling back to SMTP_TLS.",
            transportationStrategy);
        smtpSettings.setTransportationStrategy(SmtpSettings.TransportationStrategy.SMTP_TLS);
      }

      smtpSettings.setTemplatePath(templatePath);

      try {
        smtpSettings.setTemplates(SmtpSettings.Templates.valueOf(templates.toUpperCase()));
      } catch (IllegalArgumentException e) {
        LOG.warn("Invalid template value '{}'. Falling back to OPENMETADATA.", templates);
        smtpSettings.setTemplates(SmtpSettings.Templates.OPENMETADATA);
      }

      Settings emailSettings =
          new Settings()
              .withConfigType(SettingsType.EMAIL_CONFIGURATION)
              .withConfigValue(smtpSettings);

      Entity.getSystemRepository().createOrUpdate(emailSettings);

      LOG.info(
          "Email settings updated. (Email Entity: {}, SMTP Enabled: {}, SMTP Host: {})",
          emailingEntity,
          enableSmtpServer,
          serverEndpoint);
      return 0;

    } catch (Exception e) {
      LOG.error("Failed to configure email settings due to: ", e);
      return 1;
    }
  }

  @Command(
      name = "get-security-config",
      description =
          "Export the current security configuration (authentication and authorization) from the database to a YAML file. "
              + "This command is useful for backup purposes or when you need to review/modify the security configuration externally, "
              + "especially during SSO lockout scenarios.")
  public Integer getSecurityConfig(
      @Option(
              names = {"-o", "--output-file"},
              description =
                  "Path to the output YAML file where the security configuration will be saved",
              required = true)
          String outputFile) {
    try {
      parseConfig();

      LOG.info("Retrieving security configuration from database...");
      SystemRepository systemRepository = Entity.getSystemRepository();

      Settings authenticationSettings =
          systemRepository.getConfigWithKey(SettingsType.AUTHENTICATION_CONFIGURATION.value());
      Settings authorizerSettings =
          systemRepository.getConfigWithKey(SettingsType.AUTHORIZER_CONFIGURATION.value());

      if (authenticationSettings == null && authorizerSettings == null) {
        LOG.warn("No security configuration found in the database.");
        LOG.info("The system may not have security configured yet.");
        return 1;
      }

      SecurityConfiguration securityConfig = new SecurityConfiguration();

      if (authenticationSettings != null) {
        AuthenticationConfiguration authConfig =
            JsonUtils.convertValue(
                authenticationSettings.getConfigValue(), AuthenticationConfiguration.class);
        securityConfig.setAuthenticationConfiguration(authConfig);

        LOG.info("Authentication Configuration:");
        LOG.info("  Provider: {}", authConfig.getProvider());
        LOG.info("  Provider Name: {}", authConfig.getProviderName());

        if (authConfig.getLdapConfiguration() != null) {
          LOG.info("  Type: LDAP");
          LOG.info("  LDAP Host: {}", authConfig.getLdapConfiguration().getHost());
        } else if (authConfig.getSamlConfiguration() != null) {
          LOG.info("  Type: SAML");
        } else if (authConfig.getOidcConfiguration() != null) {
          LOG.info("  Type: OIDC");
        }
      } else {
        LOG.warn("No authentication configuration found.");
      }

      if (authorizerSettings != null) {
        AuthorizerConfiguration authzConfig =
            JsonUtils.convertValue(
                authorizerSettings.getConfigValue(), AuthorizerConfiguration.class);
        securityConfig.setAuthorizerConfiguration(authzConfig);

        LOG.info("Authorization Configuration:");
        LOG.info("  Class Name: {}", authzConfig.getClassName());
        LOG.info("  Admin Principals: {}", authzConfig.getAdminPrincipals());
      } else {
        LOG.warn("No authorization configuration found.");
      }

      ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
      String yamlContent =
          yamlMapper.writerWithDefaultPrettyPrinter().writeValueAsString(securityConfig);

      File file = new File(outputFile);
      try (FileWriter writer = new FileWriter(file)) {
        writer.write(yamlContent);
      }

      LOG.info("Security configuration successfully exported to: {}", outputFile);
      LOG.warn("");
      LOG.warn(
          "IMPORTANT: The exported file may contain sensitive information (passwords, secrets, certificates).");
      LOG.warn("Please ensure the file is stored securely and not committed to version control.");

      return 0;
    } catch (Exception e) {
      LOG.error("Failed to export security configuration due to: ", e);
      return 1;
    }
  }

  @Command(
      name = "update-security-config",
      description =
          "Update the security configuration (authentication and authorization) in the database from a YAML file. "
              + "This is a critical operation that should be used carefully, especially when users are locked out due to SSO misconfiguration. "
              + "WARNING: Incorrect configuration may lock all users out of the system!")
  public Integer updateSecurityConfig(
      @Option(
              names = {"-f", "--config-file"},
              description = "Path to the YAML file containing the security configuration",
              required = true)
          String configFile,
      @Option(
              names = {"--force"},
              description = "Skip confirmation prompt and apply changes immediately",
              defaultValue = "false")
          boolean force) {
    try {
      File file = new File(configFile);
      if (!file.exists()) {
        LOG.error("Configuration file not found: {}", configFile);
        return 1;
      }

      LOG.info("Reading security configuration from file: {}", configFile);
      String yamlContent = Files.readString(file.toPath());

      ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
      SecurityConfiguration securityConfig =
          yamlMapper.readValue(yamlContent, SecurityConfiguration.class);

      LOG.info("Parsed security configuration:");

      if (securityConfig.getAuthenticationConfiguration() != null) {
        AuthenticationConfiguration authConfig = securityConfig.getAuthenticationConfiguration();
        LOG.info("Authentication Configuration:");
        LOG.info("  Provider: {}", authConfig.getProvider());
        LOG.info("  Provider Name: {}", authConfig.getProviderName());
        LOG.info("  Authority: {}", authConfig.getAuthority());
        LOG.info("  Client ID: {}", authConfig.getClientId());
        LOG.info("  Callback URL: {}", authConfig.getCallbackUrl());

        if (authConfig.getLdapConfiguration() != null) {
          LOG.info("  LDAP Host: {}", authConfig.getLdapConfiguration().getHost());
          LOG.info("  LDAP Port: {}", authConfig.getLdapConfiguration().getPort());
        } else if (authConfig.getSamlConfiguration() != null) {
          LOG.info(
              "  SAML IDP Entity ID: {}",
              authConfig.getSamlConfiguration().getIdp() != null
                  ? authConfig.getSamlConfiguration().getIdp().getEntityId()
                  : "N/A");
        } else if (authConfig.getOidcConfiguration() != null) {
          LOG.info("  OIDC Discovery URI: {}", authConfig.getOidcConfiguration().getDiscoveryUri());
        }
      } else {
        LOG.warn("No authentication configuration in the file.");
      }

      if (securityConfig.getAuthorizerConfiguration() != null) {
        AuthorizerConfiguration authzConfig = securityConfig.getAuthorizerConfiguration();
        LOG.info("Authorization Configuration:");
        LOG.info("  Class Name: {}", authzConfig.getClassName());
        LOG.info("  Admin Principals: {}", authzConfig.getAdminPrincipals());
      } else {
        LOG.warn("No authorization configuration in the file.");
      }

      if (!force) {
        LOG.warn("");
        LOG.warn("========================================================================");
        LOG.warn("WARNING: You are about to update the security configuration!");
        LOG.warn("========================================================================");
        LOG.warn("This will replace the current authentication and authorization config.");
        LOG.warn("Incorrect configuration may lock all users out of the system.");
        LOG.warn("");
        LOG.warn("After applying this change, you MUST restart the OpenMetadata service");
        LOG.warn("for the new configuration to take effect.");
        LOG.warn("========================================================================");
        LOG.warn("");

        // Scanner on System.in should not be closed as it would close System.in entirely
        @SuppressWarnings("resource")
        Scanner scanner = new Scanner(System.in);
        LOG.info("Type 'CONFIRM' to proceed with updating the security configuration: ");
        String input = scanner.next();
        if (!input.equals("CONFIRM")) {
          LOG.info("Operation cancelled by user.");
          return 0;
        }
      }

      parseConfig();

      LOG.info("Updating security configuration in database...");

      final int exitCode =
          updateSecurityConfiguration(Entity.getSystemRepository(), securityConfig);
      if (exitCode == 0) {
        LOG.info("Security configuration successfully updated in the database.");
        LOG.warn("");
        LOG.warn("========================================================================");
        LOG.warn("IMPORTANT: You MUST restart the OpenMetadata service now!");
        LOG.warn("========================================================================");
        LOG.warn(
            "The new security configuration will NOT take effect until the service is restarted.");
        LOG.warn("Run: 'systemctl restart openmetadata' (or equivalent for your deployment)");
        LOG.warn("========================================================================");
      }
      return exitCode;
    } catch (Exception e) {
      LOG.error("Failed to update security configuration due to: ", e);
      LOG.error("Please verify that the YAML file is valid and contains all required fields.");
      return 1;
    }
  }

  /**
   * Stores the security settings of a configuration file and answers the command's exit code: 0
   * when every setting was stored, 1 when a write was refused or failed. The writes stop at the one
   * that failed, so a setting logged as updated before it stays stored and none after it is written.
   */
  static int updateSecurityConfiguration(
      final SystemRepository repository, final SecurityConfiguration securityConfig) {
    int exitCode = 0;
    try {
      storeSecurityConfiguration(repository, securityConfig);
    } catch (BadRequestException | CustomExceptionMessage notStored) {
      LOG.error(
          "The security configuration was not updated: {}. Only a setting logged as updated above"
              + " was stored.",
          notStored.getMessage());
      exitCode = 1;
    }
    return exitCode;
  }

  /**
   * Stores the authentication and authorizer configuration of a security configuration file, the
   * authentication first: a value the settings repository refuses or fails to write, such as a SAML
   * IdP certificate a save would refuse, stops it before the authorizer is written.
   */
  private static void storeSecurityConfiguration(
      final SystemRepository repository, final SecurityConfiguration securityConfig) {
    final AuthenticationConfiguration authConfig = securityConfig.getAuthenticationConfiguration();
    if (authConfig != null) {
      repository.createOrUpdate(
          new Settings()
              .withConfigType(SettingsType.AUTHENTICATION_CONFIGURATION)
              .withConfigValue(authConfig));
      LOG.info("Authentication configuration updated.");
    }
    if (securityConfig.getAuthorizerConfiguration() != null) {
      repository.createOrUpdate(
          new Settings()
              .withConfigType(SettingsType.AUTHORIZER_CONFIGURATION)
              .withConfigValue(securityConfig.getAuthorizerConfiguration()));
      LOG.info("Authorization configuration updated.");
    }
  }

  @Command(name = "install-app", description = "Install the application from App MarketPlace.")
  public Integer installApp(
      @Option(
              names = {"-n", "--name"},
              description = "The name of the application to install.",
              required = true)
          String appName,
      @Option(
              names = {"--force"},
              description = "Forces migrations to be run again, even if they have ran previously",
              defaultValue = "false")
          boolean force) {
    try {
      parseConfig();
      initializeCollectionRegistry();
      WorkflowHandler.initialize(config);
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);

      if (!force && isAppInstalled(appRepository, appName)) {
        LOG.info("App already installed.");
        return 0;
      }

      if (force && deleteApplication(appRepository, appName)) {
        LOG.info("App deleted.");
      }

      LOG.info("App not installed. Installing...");
      installApplication(appName, appRepository);
      LOG.info("App Installed.");
      return 0;
    } catch (Exception e) {
      LOG.error("Install Application Failed", e);
      return 1;
    }
  }

  @Command(name = "delete-app", description = "Delete the installed application.")
  public Integer deleteApp(
      @Option(
              names = {"-n", "--name"},
              description = "The name of the application to install.",
              required = true)
          String appName) {
    try {
      parseConfig();
      initializeCollectionRegistry();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
      if (deleteApplication(appRepository, appName)) {
        LOG.info("App deleted.");
      }
      return 0;
    } catch (Exception e) {
      LOG.error("Delete Application Failed", e);
      return 1;
    }
  }

  @Command(
      name = "create-user",
      description = "Creates a new user when basic authentication is enabled.")
  public Integer createUser(
      @Option(
              names = {"-u", "--user"},
              description = "User email address",
              required = true)
          String email,
      @Option(
              names = {"-p", "--password"},
              description = "User password",
              interactive = true,
              arity = "0..1",
              required = true)
          char[] password,
      @Option(
              names = {"--admin"},
              description = "Promote the user as an admin",
              defaultValue = "false")
          boolean admin) {
    try {
      LOG.info("Creating user: {}", email);
      if (nullOrEmpty(password)) {
        throw new IllegalArgumentException("Password cannot be empty.");
      }
      if (nullOrEmpty(email)
          || !email.matches("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")) {
        throw new IllegalArgumentException("Invalid email address: " + email);
      }
      parseConfig();
      initializeCollectionRegistry();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      AuthProvider authProvider = SecurityConfigurationManager.getCurrentAuthConfig().getProvider();
      if (!SecurityConfigurationManager.isNativePasswordProvider(authProvider)) {
        LOG.error(
            "Authentication provider {} does not support native password user creation.",
            authProvider);
        return 1;
      }
      UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
      try {
        userRepository.getByEmail(null, email, EntityUtil.Fields.EMPTY_FIELDS);
        LOG.info("User {} already exists.", email);
        return 0;
      } catch (EntityNotFoundException ex) {
        // Expected – continue to create the user.
      }
      initOrganization();
      String domain = email.substring(email.indexOf("@") + 1);
      String username = email.substring(0, email.indexOf("@"));
      UserUtil.createOrUpdateUser(authProvider, username, new String(password), domain, admin);
      LOG.info("User {} created successfully. Admin: {}", email, admin);
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to create user: {}", email, e);
      return 1;
    }
  }

  private void initializeCollectionRegistry() {
    LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
    ch.qos.logback.classic.Logger rootLogger =
        loggerContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    Level originalLevel = rootLogger.getLevel();

    try {
      rootLogger.setLevel(Level.ERROR);
      CollectionRegistry.initialize();
    } finally {
      // Restore the original logging level.
      rootLogger.setLevel(originalLevel);
    }
  }

  private void initializeSecurityConfig() {
    SecurityConfigurationManager manager = SecurityConfigurationManager.getInstance();
    manager.setCurrentAuthConfig(
        effectiveSetting(
            SettingsType.AUTHENTICATION_CONFIGURATION,
            AuthenticationConfiguration.class,
            config.getAuthenticationConfiguration()));
    manager.setCurrentAuthzConfig(
        effectiveSetting(
            SettingsType.AUTHORIZER_CONFIGURATION,
            AuthorizerConfiguration.class,
            config.getAuthorizerConfiguration()));
  }

  /**
   * The stored value of a setting, or this process's deployment value when nothing is stored. In
   * ENV mode the server writes its deployment value into the row at every start, so the row is the
   * server's view even when this job lacks the server's environment.
   */
  private <T> T effectiveSetting(SettingsType type, Class<T> valueClass, T deploymentValue) {
    Settings stored = Entity.getSystemRepository().getConfigWithKey(type.value());
    return stored == null
        ? deploymentValue
        : JsonUtils.convertValue(stored.getConfigValue(), valueClass);
  }

  private boolean isAppInstalled(AppRepository appRepository, String appName) {
    try {
      appRepository.findByName(appName, Include.NON_DELETED);
      return true;
    } catch (EntityNotFoundException e) {
      return false;
    }
  }

  private boolean deleteApplication(AppRepository appRepository, String appName) {
    try {
      appRepository.deleteByName(ADMIN_USER_NAME, appName, true, true);
      return true;
    } catch (EntityNotFoundException e) {
      return false;
    }
  }

  private void installApplication(String appName, AppRepository appRepository) throws Exception {
    PipelineServiceClientInterface pipelineServiceClient =
        PipelineServiceClientFactory.createPipelineServiceClient(
            config.getPipelineServiceClientConfiguration());

    JWTTokenGenerator.getInstance()
        .init(
            SecurityConfigurationManager.getCurrentAuthConfig(), config.getJwtTokenConfiguration());

    AppMarketPlaceMapper mapper = new AppMarketPlaceMapper(pipelineServiceClient);
    AppMarketPlaceRepository appMarketRepository =
        (AppMarketPlaceRepository) Entity.getEntityRepository(Entity.APP_MARKET_PLACE_DEF);

    AppMarketPlaceUtil.createAppMarketPlaceDefinitions(appMarketRepository, mapper);

    AppMarketPlaceDefinition definition =
        appMarketRepository.getByName(null, appName, appMarketRepository.getFields("id"));

    CreateApp createApp =
        new CreateApp()
            .withName(definition.getName())
            .withDescription(definition.getDescription())
            .withDisplayName(definition.getDisplayName())
            .withAppSchedule(new AppSchedule().withScheduleTimeline(ScheduleTimeline.NONE))
            .withAppConfiguration(Map.of())
            .withAllowBotImpersonation(Boolean.TRUE.equals(definition.getAllowBotImpersonation()));

    AppMapper appMapper = new AppMapper();
    App entity = appMapper.createToEntity(createApp, ADMIN_USER_NAME);
    appRepository.prepareInternal(entity, true);
    appRepository.createOrUpdate(null, entity, ADMIN_USER_NAME);
  }

  @Command(
      name = "check-connection",
      description =
          "Checks if a connection can be successfully " + "obtained for the target database")
  public Integer checkConnection() {
    try {
      parseConfig();
      // Check native tables
      try {
        jdbi.withHandle(
            handle -> {
              try {
                handle
                    .createQuery("SELECT COUNT(*) FROM SERVER_CHANGE_LOG")
                    .mapTo(Integer.class)
                    .findOne();
                return true;
              } catch (Exception e) {
                LOG.warn("Could not access SERVER_CHANGE_LOG table: {}", e.getMessage());
                return false;
              }
            });

        // querying SERVER_MIGRATION_SQL_LOGS table
        jdbi.withHandle(
            handle -> {
              try {
                handle
                    .createQuery("SELECT COUNT(*) FROM SERVER_MIGRATION_SQL_LOGS")
                    .mapTo(Integer.class)
                    .findOne();
                return true;
              } catch (Exception e) {
                LOG.warn("Could not access SERVER_MIGRATION_SQL_LOGS table: {}", e.getMessage());
                return false;
              }
            });

      } catch (Exception e) {
        LOG.warn("Error checking migration tables: {}", e.getMessage());
      }
      boolean connectionValid = jdbi.withHandle(handle -> handle.getConnection().isValid(5));
      return connectionValid ? 0 : 1;
    } catch (Exception e) {
      LOG.error("Failed to check connection due to ", e);
      return 1;
    }
  }

  @Command(
      name = "drop-create",
      description =
          "Deletes any tables in configured database and creates a new tables "
              + "based on current version of OpenMetadata. This command also re-creates the search indexes.")
  public Integer dropCreate() {
    try {
      promptUserForDelete();
      parseConfig();
      LOG.info("Deleting all the OpenMetadata tables.");
      dropAllTables();
      LOG.info("Running the Native Migrations.");
      validateAndRunSystemDataMigrations(true);
      LOG.info("OpenMetadata Database Schema is Updated.");
      WorkflowHandler.initialize(config, true);
      LOG.info("create indexes.");
      searchRepository.createIndexes();
      searchRepository.createOrUpdateIndexTemplates();
      Entity.cleanup();
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to drop create due to ", e);
      return 1;
    }
  }

  @Command(name = "reset-password", description = "Reset the password for a user.")
  public Integer resetUserPassword(
      @Option(
              names = {"-e", "--email"},
              description = "Email for which to reset the password.",
              required = true)
          String email,
      @Option(
              names = {"-p", "--password"},
              description = "Enter user password",
              arity = "0..1",
              interactive = true,
              required = true)
          char[] password) {
    try {
      LOG.info("Resetting password for user : {}", email);
      if (nullOrEmpty(password)) {
        throw new IllegalArgumentException("Password cannot be empty.");
      }
      parseConfig();
      CollectionRegistry.initialize();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();

      AuthProvider authProvider = SecurityConfigurationManager.getCurrentAuthConfig().getProvider();

      // Only Basic Auth provider is supported for password reset
      if (!SecurityConfigurationManager.isNativePasswordProvider(authProvider)) {
        LOG.error(
            "Authentication provider {} does not support native password reset.", authProvider);
        return 1;
      }

      initOrganization();

      UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
      Set<String> fieldList = new HashSet<>(userRepository.getPatchFields().getFieldList());
      fieldList.add(AUTH_MECHANISM_FIELD);
      User originalUser = userRepository.getByEmail(null, email, new EntityUtil.Fields(fieldList));

      // Check if the user is a bot user
      if (Boolean.TRUE.equals(originalUser.getIsBot())) {
        LOG.error("Bot user : {} cannot have password.", originalUser.getName());
        return 1;
      }

      User updatedUser = JsonUtils.deepCopy(originalUser, User.class);
      String inputPwd = new String(password);
      updateUserWithHashedPwd(updatedUser, inputPwd);
      UserUtil.addOrUpdateUser(updatedUser);
      userRepository.endSignIns(updatedUser, databaseSessionService());
      LOG.info("Password updated successfully.");
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to reset user password.", e);
      return 1;
    }
  }

  /** Sessions kept in Redis are out of this command's reach; the server's own sweep ends them. */
  private SessionService databaseSessionService() {
    CacheConfig cacheConfig = config.getCacheConfig();
    if (cacheConfig != null && cacheConfig.provider == CacheConfig.Provider.redis) {
      LOG.warn("Sessions are stored in Redis, so the user's live sessions end when they expire.");
      return null;
    }
    return new SessionService(
        SecurityConfigurationManager.getCurrentAuthConfig(), new JdbcSessionStore());
  }

  @Command(
      name = "change-email",
      description =
          "Change a user's email address. Email is the identity key for email-first SSO, so this "
              + "is how an administrator repairs a synthesized address, follows a real-world "
              + "address change, or releases an address that was reassigned to someone else.")
  public Integer changeUserEmail(
      @Option(
              names = {"-e", "--email"},
              description = "Current email address of the user.",
              required = true)
          String currentEmail,
      @Option(
              names = {"-n", "--new-email"},
              description = "New email address to set.",
              required = true)
          String newEmail,
      @Option(
              names = {"--clear-identity-binding"},
              description =
                  "Also clear the recorded identity-provider subject, so the next login re-binds. "
                      + "Needed when the address was reassigned or the provider reissued subjects.",
              defaultValue = "false")
          boolean clearIdentityBinding) {
    try {
      parseConfig();
      CollectionRegistry.initialize();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      initOrganization();

      UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
      User updated = userRepository.changeEmail(currentEmail, newEmail, clearIdentityBinding);

      LOG.info(
          "Changed email for user {} from {} to {}{}",
          updated.getName(),
          currentEmail,
          updated.getEmail(),
          clearIdentityBinding ? " and cleared the identity-provider binding" : "");
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to change the user email.", e);
      return 1;
    }
  }

  @Command(
      name = "list-synthesized-emails",
      description =
          "List users whose email was synthesized as username@principalDomain by the legacy "
              + "identity flow rather than supplied by the identity provider. These are the "
              + "accounts that will not match a real address once email-first login is enabled.")
  public Integer listSynthesizedEmails(
      @Option(
              names = {"-d", "--domain"},
              description =
                  "Domain to treat as synthesized. Defaults to the configured principalDomain.")
          String domain) {
    try {
      parseConfig();
      CollectionRegistry.initialize();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      initOrganization();

      String syntheticDomain =
          nullOrEmpty(domain)
              ? SecurityConfigurationManager.getCurrentAuthzConfig().getPrincipalDomain()
              : domain;
      if (nullOrEmpty(syntheticDomain)) {
        LOG.error("No domain supplied and no principalDomain is configured.");
        return 1;
      }

      UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
      AtomicInteger count = new AtomicInteger();
      userRepository.forEachUserInEmailDomain(
          syntheticDomain,
          user -> {
            LOG.info("  {}\t{}", user.name(), user.email());
            count.incrementAndGet();
          });

      LOG.info(
          "{} user(s) hold an email in the synthesized domain {}", count.get(), syntheticDomain);
      if (count.get() > 0) {
        LOG.info("Repair each with: change-email -e <current> -n <real address>");
      }
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to list synthesized emails.", e);
      return 1;
    }
  }

  @Command(
      name = "migrate",
      description = "Migrates the OpenMetadata database schema and search index mappings.")
  public Integer migrate(
      @Option(
              names = {"--force"},
              description = "Forces migrations to be run again, even if they have ran previously",
              defaultValue = "false")
          boolean force) {
    try {
      LOG.info("Migrating the OpenMetadata Schema.");
      parseConfig();
      validateAndRunSystemDataMigrations(force);
      LOG.info("Running Flowable schema upgrade.");
      WorkflowHandler.initialize(config, true);
      LOG.info("Update Search Indexes.");
      searchRepository.updateIndexes();
      TimeSeriesIndexRebuild.rebuildAccessIndicesOnUpgrade(searchRepository, collectionDAO);
      LOG.info("Update Index Templates.");
      searchRepository.createOrUpdateIndexTemplates();
      detachOrphanedIndexes();
      printChangeLog();
      // update entities secrets if required
      new SecretsManagerUpdateService(secretsManager, config.getClusterName()).updateEntities();
      Entity.cleanup();
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to db migration due to ", e);
      return 1;
    }
  }

  /**
   * An upgrade that renames or drops an entity type leaves its index attached to the parent aliases
   * the old release gave it, so {@code index=all} keeps querying it with this release's clauses.
   * SearchIndexApp sweeps this on every reindex, but an upgrade is not obliged to reindex —
   * {@code executeSearchReindexApp} returns before launching the app when no mapping changed — so
   * migrate does it too. This is the ops CLI, not server start, so it costs no boot time.
   */
  private void detachOrphanedIndexes() {
    try {
      int detached = new OrphanedIndexCleaner().detachOrphanedIndexesFromAliases(searchRepository);
      if (detached > 0) {
        LOG.info("Detached {} orphaned index-to-alias links", detached);
      }
    } catch (Exception e) {
      LOG.warn("Failed to detach orphaned indexes from aliases: {}", e.getMessage());
    }
  }

  @Command(
      name = "recover",
      description =
          "Recover data lost due to Flyway migration issue (roles, policies, bot relationships). "
              + "Use this if you ran migrations with --force after upgrading from pre-1.11.0 and lost data.")
  public Integer recover() {
    try {
      LOG.info("Running data recovery for Flyway migration issue...");
      parseConfig();
      runDataRecovery();
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to recover data due to ", e);
      return 1;
    }
  }

  private void runDataRecovery() {
    try (Handle handle = jdbi.open()) {
      ConnectionType connType = ConnectionType.from(config.getDataSourceFactory().getDriverClass());

      org.openmetadata.service.migration.utils.v1114.MigrationUtil.checkAndLogDataLossSymptoms(
          handle);
      org.openmetadata.service.migration.utils.v1114.MigrationUtil.reseedRolesAndPoliciesIfMissing(
          handle, connType);
      org.openmetadata.service.migration.utils.v1114.MigrationUtil
          .restoreRolePolicyRelationshipsIfMissing(handle, connType);
      org.openmetadata.service.migration.utils.v1114.MigrationUtil.restoreBotRelationshipsIfMissing(
          handle, connType);
      org.openmetadata.service.migration.utils.v1114.MigrationUtil.restoreBotUserRolesIfMissing(
          handle, connType);

      LOG.info("Data recovery completed.");
    } catch (Exception e) {
      LOG.error("Error during data recovery: {}", e.getMessage(), e);
    }
  }

  @Command(name = "changelog", description = "Prints the change log of database migration.")
  public Integer changelog() {
    try {
      parseConfig();
      printChangeLog();
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to fetch db change log due to ", e);
      return 1;
    }
  }

  @Command(
      name = "dbServiceCleanup",
      description = "Cleans Up broken relationship hierarchy for database service.")
  public Integer cleanupOrphanedEntities() {
    try {
      LOG.info("Running a Database Service Hierarchy Cleanup");
      parseConfig();

      // Check Broken Tables
      List<String> brokenTables = Entity.getCollectionDAO().tableDAO().getBrokenTables();
      LOG.info("Following Tables seems to be Broken.");
      List<String> tableColumns = List.of(String.format("Tables(%d)", brokenTables.size()));
      List<List<String>> allRowsForTables = new ArrayList<>();
      for (String name : brokenTables) {
        List<String> row = new ArrayList<>();
        row.add(name);
        allRowsForTables.add(row);
      }
      printToAsciiTable(tableColumns.stream().toList(), allRowsForTables, "No Broken Tables.");
      LOG.info("Cleaning up the broken tables.");
      if (!brokenTables.isEmpty()) {
        Entity.getCollectionDAO().tableDAO().removeBrokenTables();
      }

      List<String> brokenSchemas =
          Entity.getCollectionDAO().databaseSchemaDAO().getBrokenDatabaseSchemas();
      LOG.info("Following DatabaseSchemas seems to be Broken.");
      List<String> dbSchemaColumns =
          List.of(String.format("DatabaseSchemas(%d)", brokenSchemas.size()));
      List<List<String>> allRowsForSchemas = new ArrayList<>();
      for (String name : brokenSchemas) {
        List<String> row = new ArrayList<>();
        row.add(name);
        allRowsForSchemas.add(row);
      }
      printToAsciiTable(dbSchemaColumns.stream().toList(), allRowsForSchemas, "No Broken Schemas.");
      if (!brokenSchemas.isEmpty()) {
        Entity.getCollectionDAO().databaseSchemaDAO().removeBrokenDatabaseSchemas();
      }

      List<String> brokenDatabases = Entity.getCollectionDAO().databaseDAO().getBrokenDatabase();
      LOG.info("Following Database seems to be Broken.");
      List<String> databaseColumns = List.of(String.format("Database(%d)", brokenSchemas.size()));
      List<List<String>> allRowsForDatabases = new ArrayList<>();
      for (String name : brokenDatabases) {
        List<String> row = new ArrayList<>();
        row.add(name);
        allRowsForDatabases.add(row);
      }
      printToAsciiTable(
          databaseColumns.stream().toList(), allRowsForDatabases, "No Broken Databases.");
      if (!brokenDatabases.isEmpty()) {
        Entity.getCollectionDAO().databaseDAO().removeDatabase();
      }

      return 0;
    } catch (Exception e) {
      LOG.error("Failed to Entity Cleanup due to ", e);
      return 1;
    }
  }

  @Command(
      name = "relationshipCleanup",
      description =
          "Cleans up orphaned entity relationships where referenced entities no longer exist, "
              + "and broken service hierarchy entities. By default, runs in dry-run mode to only identify orphaned relationships.")
  public Integer cleanupOrphanedRelationships(
      @Option(
              names = {"--delete"},
              description =
                  "Actually delete the orphaned relationships and broken entities. Without this flag, the command only identifies orphaned relationships (dry-run mode).",
              defaultValue = "false")
          boolean delete,
      @Option(
              names = {"-b", "--batch-size"},
              defaultValue = "1000",
              description = "Number of relationships to process in each batch.")
          int batchSize,
      @Option(
              names = {"--skip-hierarchy-cleanup"},
              description =
                  "Skip the service hierarchy cleanup and only perform generic relationship cleanup.",
              defaultValue = "false")
          boolean skipHierarchyCleanup) {
    try {
      boolean dryRun = !delete;
      LOG.info(
          "Running Entity Relationship Cleanup. Dry run: {}, Batch size: {}, Skip hierarchy cleanup: {}",
          dryRun,
          batchSize,
          skipHierarchyCleanup);
      parseConfig();

      if (skipHierarchyCleanup) {
        // Only perform relationship cleanup
        LOG.info("=== Entity Relationship Cleanup Only ===");
        EntityRelationshipCleanup cleanup = new EntityRelationshipCleanup(collectionDAO, dryRun);
        EntityRelationshipCleanup.EntityCleanupResult result = cleanup.performCleanup(batchSize);

        LOG.info("Total relationships scanned: {}", result.getTotalRelationshipsScanned());
        LOG.info("Orphaned relationships found: {}", result.getOrphanedRelationshipsFound());
        LOG.info("Relationships deleted: {}", result.getRelationshipsDeleted());

        if (dryRun && result.getOrphanedRelationshipsFound() > 0) {
          LOG.info("To actually delete these orphaned relationships, run with --delete");
          return 1;
        }
      } else {
        // Perform comprehensive cleanup (relationships + hierarchies)
        EntityRelationshipCleanupUtil comprehensiveCleanup =
            dryRun
                ? EntityRelationshipCleanupUtil.forDryRun(collectionDAO, batchSize)
                : EntityRelationshipCleanupUtil.forActualCleanup(collectionDAO, batchSize);

        EntityRelationshipCleanupUtil.CleanupResult result =
            comprehensiveCleanup.performComprehensiveCleanup();
        comprehensiveCleanup.printComprehensiveResults(result);

        if (dryRun && result.getTotalEntitiesDeleted() > 0) {
          LOG.info(
              "To actually delete these orphaned relationships and broken entities, run with --delete");
          return 1;
        }
      }

      return 0;
    } catch (Exception e) {
      LOG.error("Failed to cleanup orphaned relationships due to ", e);
      return 1;
    }
  }

  @Command(
      name = "tagUsageCleanup",
      description =
          "Cleans up orphaned tag usages where referenced tags or glossary terms no longer exist. "
              + "By default, runs in dry-run mode to only identify orphaned tag usages.")
  public Integer cleanupOrphanedTagUsages(
      @Option(
              names = {"--delete"},
              description =
                  "Actually delete the orphaned tag usages. Without this flag, the command only identifies orphaned tag usages (dry-run mode).",
              defaultValue = "false")
          boolean delete,
      @Option(
              names = {"-b", "--batch-size"},
              defaultValue = "1000",
              description = "Number of tag usages to process in each batch.")
          int batchSize) {
    try {
      boolean dryRun = !delete;
      LOG.info("Running Tag Usage Cleanup. Dry run: {}, Batch size: {}", dryRun, batchSize);
      parseConfig();

      TagUsageCleanup cleanup = new TagUsageCleanup(collectionDAO, dryRun);
      TagUsageCleanup.TagCleanupResult result = cleanup.performCleanup(batchSize);

      LOG.info("Total tag usages scanned: {}", result.getTotalTagUsagesScanned());
      LOG.info("Orphaned tag usages found: {}", result.getOrphanedTagUsagesFound());
      LOG.info("Tag usages deleted: {}", result.getTagUsagesDeleted());

      if (dryRun && result.getOrphanedTagUsagesFound() > 0) {
        LOG.info("To actually delete these orphaned tag usages, run with --delete");
        return 1;
      }

      return 0;
    } catch (Exception e) {
      LOG.error("Failed to cleanup orphaned tag usages due to ", e);
      return 1;
    }
  }

  @Command(
      name = "rebuild-domain-lineage",
      description =
          "Recounts every domain lineage edge from the asset lineage it stands for, as the 2.1.2"
              + " migration does. It overwrites the counts, so pause lineage and domain writes"
              + " (ingestion, the lineage API, domain and data product edits, CSV imports) or stop"
              + " the server while it runs; it scans all of entity_relationship, so its run time"
              + " grows with that table. Then run `reindex --force --entities=domain,dataProduct`:"
              + " without --force, a reindex skips mappings it finds unchanged and the domain view"
              + " keeps the old counts. With --status it changes nothing and reports whether a"
              + " rebuild or a reindex is due: exit code 0 when neither is, 2 when one is.")
  public Integer rebuildDomainLineage(
      @Option(
              names = {"--status"},
              defaultValue = "false",
              description = "Only report whether a rebuild or a domain reindex is due.")
          boolean statusOnly) {
    try {
      parseConfig();
      return statusOnly ? reportDomainLineageStatus() : rebuildAndRecordDomainLineage();
    } catch (Exception e) {
      LOG.error("Failed to rebuild domain lineage due to ", e);
      return 1;
    }
  }

  // The rebuild records the drift version it started from, so a domain write that leaves rollups
  // stale while it scans still reads as due afterwards.
  private int rebuildAndRecordDomainLineage() {
    long driftAtStart = DomainLineageRecovery.read().driftVersion();
    Map<DomainLineageRebuild.Change, Long> changes = DomainLineageRebuild.rebuild(collectionDAO);
    DomainLineageRecovery.markRebuilt(driftAtStart);
    printToAsciiTable(
        List.of("Change", "Domain pairs"),
        changes.entrySet().stream()
            .map(change -> List.of(change.getKey().name(), String.valueOf(change.getValue())))
            .toList(),
        "No domain lineage edge exists or is due.");
    LOG.info(DomainLineageRecovery.describe(DomainLineageRecovery.read()));
    return 0;
  }

  private int reportDomainLineageStatus() {
    DomainLineageRecovery.State state = DomainLineageRecovery.read();
    printToAsciiTable(
        List.of("Status", "Drift", "Rebuilt", "Reindexed", "Last drift reason"),
        List.of(
            List.of(
                state.status().name(),
                String.valueOf(state.driftVersion()),
                String.valueOf(state.rebuiltVersion()),
                String.valueOf(state.reindexedVersion()),
                String.valueOf(state.lastReason()))),
        "No domain lineage state is stored.");
    LOG.info(DomainLineageRecovery.describe(state));
    return state.status() == DomainLineageRecovery.Status.HEALTHY ? 0 : DOMAIN_LINEAGE_REPAIR_DUE;
  }

  @Command(
      name = "check-lineage",
      description =
          "Compares the lineage tables with the stored lineage, and exits with 1 when they differ. "
              + "Run it with --repair after a rolling upgrade to 2.2, once no older server is left, "
              + "and after turning lineage.writeTables back on.")
  public Integer checkLineage(
      @Option(
              names = {"--repair"},
              defaultValue = "false",
              description = "Make the lineage tables match the stored lineage")
          boolean repair) {
    try {
      parseConfig();
      final ConnectionType dialect =
          ConnectionType.from(config.getDataSourceFactory().getDriverClass());
      final LineageRowCopier.Mode mode =
          repair ? LineageRowCopier.Mode.REPAIR : LineageRowCopier.Mode.REPORT;
      final LineageRowCopier.Result result =
          jdbi.withHandle(handle -> LineageRowCopier.run(handle, dialect, mode));
      return repair || result.agreed() ? 0 : 1;
    } catch (Exception e) {
      LOG.error("Could not check the lineage tables", e);
      return 1;
    }
  }

  @Command(name = "reindex", description = "Re Indexes data into search engine from command line.")
  public Integer reIndex(
      @Option(
              names = {"-b", "--batch-size"},
              defaultValue = "300",
              description = "Number of records to process in each batch.")
          int batchSize,
      @Option(
              names = {"-p", "--payload-size"},
              defaultValue = "104857600",
              description = "Maximum size of the payload in bytes.")
          long payloadSize,
      @Option(
              names = {"--producer-threads"},
              defaultValue = "10",
              description = "Number of threads to use for processing.")
          int producerThreads,
      @Option(
              names = {"--consumer-threads"},
              defaultValue = "5",
              description = "Number of threads to use for processing.")
          int consumerThreads,
      @Option(
              names = {"--queue-size"},
              defaultValue = "300",
              description = "Queue Size to use internally for reindexing.")
          int queueSize,
      @Option(
              names = {"--back-off"},
              defaultValue = "1000",
              description = "Back-off time in milliseconds for retries.")
          int backOff,
      @Option(
              names = {"--max-back-off"},
              defaultValue = "10000",
              description = "Max Back-off time in milliseconds for retries.")
          int maxBackOff,
      @Option(
              names = {"--max-requests"},
              defaultValue = "1000",
              description = "Maximum number of concurrent search requests.")
          int maxRequests,
      @Option(
              names = {"--retries"},
              defaultValue = "3",
              description = "Maximum number of retries for failed search requests.")
          int retries,
      @Option(
              names = {"--auto-tune"},
              defaultValue = "false",
              description =
                  "Enable automatic performance tuning based on cluster capabilities and database entity count. When enabled, overrides manual parameter settings.")
          boolean autoTune,
      @Option(
              names = {"--recreate-indexes"},
              defaultValue = "true",
              description =
                  "Deprecated only here for backward compatibilty, won't have any effect.")
          boolean recreateIndexes,
      @Option(
              names = {"--force"},
              defaultValue = "false",
              description = "Force reindexing even if no index mapping changes are detected.")
          boolean force,
      @Option(
              names = {"--entities"},
              defaultValue = "'all'",
              description =
                  "Entities to reindex. Passing --entities='table,dashboard' will reindex table and dashboard entities. Passing nothing will reindex everything.")
          String entityStr,
      @Option(
              names = {"--slack-bot-token"},
              description = "Optional Slack bot token for real-time progress updates in Slack.")
          String slackBotToken,
      @Option(
              names = {"--slack-channel"},
              description =
                  "Slack channel ID or name (required when using bot token, e.g., 'C1234567890' or '#general').")
          String slackChannel) {
    try {
      LOG.info(
          "Running Reindexing with Entities:{} , Batch Size: {}, Payload Size: {}, Producer threads: {}, Consumer threads: {}, Queue Size: {}, Back-off: {}, Max Back-off: {}, Max Requests: {}, Retries: {}, Auto-tune: {}",
          entityStr,
          batchSize,
          payloadSize,
          producerThreads,
          consumerThreads,
          queueSize,
          backOff,
          maxBackOff,
          maxRequests,
          retries,
          autoTune);
      parseConfig();
      CollectionRegistry.initialize();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      ApplicationHandler.initialize(config);
      SeedDataGate.getInstance().forceSeedData();
      CollectionRegistry.getInstance().loadSeedData(jdbi, config, null, null, null, true);
      ApplicationHandler.initialize(config);
      TypeRepository typeRepository = (TypeRepository) Entity.getEntityRepository(Entity.TYPE);
      TypeRegistry.instance().initialize(typeRepository);
      AppScheduler.initializeLocal(config, collectionDAO, searchRepository);
      AppScheduler.getInstance().start();

      // Prepare search repository for reindexing (e.g., initialize vector services)
      searchRepository.prepareForReindex();

      String appName = "SearchIndexingApplication";
      // Handle entityStr with or without quotes
      String cleanEntityStr = entityStr;
      if (entityStr.startsWith("'") && entityStr.endsWith("'")) {
        cleanEntityStr = entityStr.substring(1, entityStr.length() - 1);
      }
      Set<String> entities = new HashSet<>(Arrays.asList(cleanEntityStr.split(",")));
      long rebuiltAtStart = domainLineageRebuiltVersion(force, entities);
      int result =
          executeSearchReindexApp(
              appName,
              entities,
              batchSize,
              payloadSize,
              producerThreads,
              consumerThreads,
              queueSize,
              backOff,
              maxBackOff,
              maxRequests,
              retries,
              autoTune,
              force,
              slackBotToken,
              slackChannel);
      if (result == 0 && rebuiltAtStart != NOT_A_DOMAIN_LINEAGE_REINDEX) {
        DomainLineageRecovery.markReindexed(rebuiltAtStart);
      }
      return result;
    } catch (Exception e) {
      LOG.error("Failed to reindex due to ", e);
      return 1;
    }
  }

  /**
   * The rebuilt version a forced reindex of the domain documents starts from, which it records once
   * it succeeds, so it clears only the rebuilds that finished before it began.
   */
  private long domainLineageRebuiltVersion(boolean force, Set<String> entities) {
    long rebuilt = NOT_A_DOMAIN_LINEAGE_REINDEX;
    if (force && DomainLineageRecovery.reindexCoversDomainLineage(entities)) {
      rebuilt = readDomainLineageRebuiltVersion();
    }
    return rebuilt;
  }

  // The reindex does not depend on the rebuild state, so a state it cannot read, as before the
  // 2.1.2
  // migration created it, only leaves the reindex unrecorded.
  private long readDomainLineageRebuiltVersion() {
    long rebuilt = NOT_A_DOMAIN_LINEAGE_REINDEX;
    try {
      rebuilt = DomainLineageRecovery.read().rebuiltVersion();
    } catch (JdbiException e) {
      LOG.warn("Could not read the domain lineage rebuild state; this reindex is not recorded", e);
    }
    return rebuilt;
  }

  @Command(
      name = "reembed",
      description =
          "Drop the vector index, recreate it, and fully re-embed all entities using the configured embedding provider.")
  public Integer reembed(
      @Option(
              names = {"-b", "--batch-size"},
              defaultValue = "300",
              description = "Number of records to process in each batch.")
          int batchSize,
      @Option(
              names = {"--producer-threads"},
              defaultValue = "10",
              description = "Number of producer threads for reading entity batches.")
          int producerThreads,
      @Option(
              names = {"--consumer-threads"},
              defaultValue = "5",
              description = "Number of consumer threads for embedding updates.")
          int consumerThreads,
      @Option(
              names = {"--queue-size"},
              defaultValue = "300",
              description = "Queue size for buffering embedding tasks.")
          int queueSize) {
    int finalProducerThreads = threadsOrProcessorCount(producerThreads);
    int finalConsumerThreads = threadsOrProcessorCount(consumerThreads);
    int finalQueueSize = Math.max(1, queueSize);
    ReembedRun run =
        new ReembedRun(
            new java.util.concurrent.LinkedBlockingQueue<>(finalQueueSize),
            new java.util.concurrent.atomic.AtomicBoolean(false),
            new java.util.concurrent.ConcurrentHashMap<>(),
            new java.util.concurrent.ConcurrentHashMap<>(),
            java.util.concurrent.Executors.newFixedThreadPool(
                finalProducerThreads, Thread.ofPlatform().name("reembed-producer-", 0).factory()),
            java.util.concurrent.Executors.newFixedThreadPool(
                finalConsumerThreads, Thread.ofPlatform().name("reembed-consumer-", 0).factory()));
    int exitCode = 1;
    try {
      initializeReembedRuntime();
      VectorIndexService vecService = prepareReembedVectorService();
      if (vecService != null) {
        LOG.info(
            "Re-embedding with producers: {}, consumers: {}, queue size: {}, batch size: {}",
            finalProducerThreads,
            finalConsumerThreads,
            finalQueueSize,
            batchSize);
        reembedAllTypes(vecService, run, batchSize, finalConsumerThreads);
        LOG.info("Re-embedding completed successfully");
        exitCode = 0;
      }
    } catch (Exception e) {
      LOG.error("Failed to run full re-embedding", e);
    } finally {
      shutdownReembedExecutor(run.producerExecutor(), "reembed-producer");
      shutdownReembedExecutor(run.consumerExecutor(), "reembed-consumer");
    }
    return exitCode;
  }

  private static int threadsOrProcessorCount(int threads) {
    return threads <= 0 ? Math.max(1, Runtime.getRuntime().availableProcessors()) : threads;
  }

  private void initializeReembedRuntime() throws Exception {
    if (!OpenMetadataApplicationConfigHolder.isInitialized()) {
      parseConfig();
    }
    CollectionRegistry.initialize();
    var omConfig = OpenMetadataApplicationConfigHolder.getInstance();
    ApplicationHandler.initialize(omConfig);
    SeedDataGate.getInstance().forceSeedData();
    CollectionRegistry.getInstance()
        .loadSeedData(Entity.getJdbi(), omConfig, null, null, null, true);
    TypeRepository typeRepository = (TypeRepository) Entity.getEntityRepository(Entity.TYPE);
    TypeRegistry.instance().initialize(typeRepository);
  }

  /** The engine's vector service ready to re-embed, or null when re-embedding cannot run. */
  private static VectorIndexService prepareReembedVectorService() {
    SearchRepository repo = Entity.getSearchRepository();
    VectorIndexService vecService = null;
    if (repo == null) {
      LOG.error("Search repository is not initialized; cannot run re-embedding");
    } else {
      repo.prepareForReindex();
      vecService = repo.getVectorIndexService();
      if (vecService == null || vecService.getEmbeddingClient() == null) {
        LOG.warn("Vector embeddings are disabled or not initialized. Skipping re-embedding.");
        vecService = null;
      }
    }
    return vecService;
  }

  private void reembedAllTypes(
      VectorIndexService vecService, ReembedRun run, int batchSize, int consumerThreads)
      throws InterruptedException {
    Map<String, Integer> entityTotals = new java.util.concurrent.ConcurrentHashMap<>();
    int totalBatches = calculateReembedTotalBatches(batchSize, entityTotals);
    java.util.concurrent.CountDownLatch producerLatch =
        new java.util.concurrent.CountDownLatch(totalBatches);
    java.util.concurrent.CountDownLatch consumerLatch =
        startReembedConsumers(
            consumerThreads,
            run.consumerExecutor(),
            run.taskQueue(),
            run.producersDone(),
            vecService,
            run.processedCounts(),
            run.failedCounts());
    for (String entityType : EmbeddedEntityTypes.ALL) {
      if (isReembedableEntityType(entityType)) {
        // Ontology term embeddings are rebuilt only via the release-aware reindex path, which
        // publishes terms through the gated writer that keeps drafts out of search. See
        // calculateReembedTotalBatches, which also excludes term types, and the ADR 2026-11-23.
        scheduleReembedBatches(
            entityType, entityTotals.getOrDefault(entityType, 0), batchSize, run, producerLatch);
      }
    }
    awaitReembedProducers(producerLatch, run.producerExecutor());
    run.producersDone().set(true);
    signalReembedConsumersToStop(consumerThreads, run.taskQueue());
    consumerLatch.await();
    logReembedSummary(run);
  }

  private void scheduleReembedBatches(
      String entityType,
      int totalRecords,
      int batchSize,
      ReembedRun run,
      java.util.concurrent.CountDownLatch producerLatch) {
    int batches = calculateReembedNumberOfBatches(totalRecords, batchSize);
    if (batches == 0) {
      LOG.info("No entities found for type {}, skipping", entityType);
    } else {
      org.openmetadata.service.workflows.searchIndex.PaginatedEntitiesSource source =
          new org.openmetadata.service.workflows.searchIndex.PaginatedEntitiesSource(
              entityType, batchSize, List.of("*"));
      LOG.info(
          "Scheduling re-embedding for entity type {} with {} records ({} batches)",
          entityType,
          totalRecords,
          batches);
      for (int i = 0; i < batches; i++) {
        int offset = i * batchSize;
        run.producerExecutor()
            .submit(() -> produceReembedBatch(source, entityType, offset, run, producerLatch));
      }
    }
  }

  private static void produceReembedBatch(
      org.openmetadata.service.workflows.searchIndex.PaginatedEntitiesSource source,
      String entityType,
      int offset,
      ReembedRun run,
      java.util.concurrent.CountDownLatch producerLatch) {
    try {
      org.openmetadata.schema.utils.ResultList<? extends EntityInterface<?>> batch =
          source.readWithCursor(RestUtil.encodeCursor(String.valueOf(offset)));
      if (batch != null && batch.getData() != null && !batch.getData().isEmpty()) {
        run.taskQueue().put(new ReembedTask(entityType, batch));
      }
      if (batch != null && batch.getErrors() != null && !batch.getErrors().isEmpty()) {
        run.failedCounts()
            .computeIfAbsent(entityType, key -> new AtomicInteger(0))
            .addAndGet(batch.getErrors().size());
      }
    } catch (Exception e) {
      LOG.warn("Failed to read batch for entity type {} at offset {}", entityType, offset, e);
    } finally {
      producerLatch.countDown();
    }
  }

  private static void logReembedSummary(ReembedRun run) {
    for (String entityType : EmbeddedEntityTypes.ALL) {
      LOG.info(
          "Finished re-embedding {} entities for type {} (failed reads: {})",
          run.processedCounts().getOrDefault(entityType, new AtomicInteger(0)).get(),
          entityType,
          run.failedCounts().getOrDefault(entityType, new AtomicInteger(0)).get());
    }
  }

  /** The state a re-embedding run shares between its producers and consumers. */
  private record ReembedRun(
      java.util.concurrent.BlockingQueue<ReembedTask> taskQueue,
      java.util.concurrent.atomic.AtomicBoolean producersDone,
      Map<String, AtomicInteger> processedCounts,
      Map<String, AtomicInteger> failedCounts,
      java.util.concurrent.ExecutorService producerExecutor,
      java.util.concurrent.ExecutorService consumerExecutor) {}

  private record ReembedTask(
      String entityType,
      org.openmetadata.schema.utils.ResultList<? extends EntityInterface<?>> batch) {}

  private java.util.concurrent.CountDownLatch startReembedConsumers(
      int consumerThreads,
      java.util.concurrent.ExecutorService consumerExecutor,
      java.util.concurrent.BlockingQueue<ReembedTask> taskQueue,
      java.util.concurrent.atomic.AtomicBoolean producersDone,
      VectorIndexService vecService,
      Map<String, java.util.concurrent.atomic.AtomicInteger> processedCounts,
      Map<String, java.util.concurrent.atomic.AtomicInteger> failedCounts) {
    java.util.concurrent.CountDownLatch consumerLatch =
        new java.util.concurrent.CountDownLatch(consumerThreads);
    for (int i = 0; i < consumerThreads; i++) {
      final int consumerId = i;
      consumerExecutor.submit(
          () -> {
            try {
              runReembedConsumer(
                  consumerId, taskQueue, producersDone, vecService, processedCounts, failedCounts);
            } finally {
              consumerLatch.countDown();
            }
          });
    }
    return consumerLatch;
  }

  private void runReembedConsumer(
      int consumerId,
      java.util.concurrent.BlockingQueue<ReembedTask> taskQueue,
      java.util.concurrent.atomic.AtomicBoolean producersDone,
      VectorIndexService vecService,
      Map<String, java.util.concurrent.atomic.AtomicInteger> processedCounts,
      Map<String, java.util.concurrent.atomic.AtomicInteger> failedCounts) {
    LOG.debug("Consumer {} started", consumerId);
    try {
      while (!producersDone.get() || !taskQueue.isEmpty()) {
        ReembedTask task = taskQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (task == null) {
          continue;
        }
        if (task.batch() == null) {
          break;
        }
        String entityType = task.entityType();
        String entityIndexName = resolveEntityIndexName(entityType);
        if (entityIndexName == null) {
          LOG.warn("No index mapping found for entity type: {}, skipping batch", entityType);
          continue;
        }
        for (EntityInterface<?> entity : task.batch().getData()) {
          try {
            vecService.updateEntityEmbeddings(entity, entityIndexName);
            processedCounts
                .computeIfAbsent(
                    entityType, key -> new java.util.concurrent.atomic.AtomicInteger(0))
                .incrementAndGet();
          } catch (Exception e) {
            failedCounts
                .computeIfAbsent(
                    entityType, key -> new java.util.concurrent.atomic.AtomicInteger(0))
                .incrementAndGet();
            LOG.warn("Failed to embed entity {} of type {}", entity.getId(), entityType, e);
          }
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      LOG.debug("Consumer {} stopped", consumerId);
    }
  }

  private String resolveEntityIndexName(String entityType) {
    try {
      org.openmetadata.search.IndexMapping mapping =
          Entity.getSearchRepository().getIndexMapping(entityType);
      if (mapping == null) {
        return null;
      }
      return mapping.getIndexName(Entity.getSearchRepository().getClusterAlias());
    } catch (Exception e) {
      LOG.warn("Failed to resolve index name for entity type {}: {}", entityType, e.getMessage());
      return null;
    }
  }

  private void signalReembedConsumersToStop(
      int consumerThreads, java.util.concurrent.BlockingQueue<ReembedTask> taskQueue) {
    for (int i = 0; i < consumerThreads; i++) {
      taskQueue.offer(new ReembedTask("__POISON_PILL__", null));
    }
  }

  private void awaitReembedProducers(
      java.util.concurrent.CountDownLatch producerLatch,
      java.util.concurrent.ExecutorService producerExecutor)
      throws InterruptedException {
    while (!producerLatch.await(1, java.util.concurrent.TimeUnit.SECONDS)) {
      if (Thread.currentThread().isInterrupted()) {
        producerExecutor.shutdownNow();
        throw new InterruptedException("Interrupted while waiting for producers");
      }
    }
  }

  private void shutdownReembedExecutor(java.util.concurrent.ExecutorService executor, String name) {
    if (executor == null) {
      return;
    }
    executor.shutdown();
    try {
      if (!executor.awaitTermination(1, java.util.concurrent.TimeUnit.MINUTES)) {
        LOG.warn("Forcing shutdown of {}", name);
        executor.shutdownNow();
      }
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  private int calculateReembedTotalBatches(int batchSize, Map<String, Integer> entityTotals) {
    int totalBatches = 0;
    for (String entityType : EmbeddedEntityTypes.ALL) {
      if (!isReembedableEntityType(entityType)) {
        // Ontology term embeddings are rebuilt only via the release-aware reindex path, which
        // publishes terms through the gated writer that keeps drafts out of search (see ADR
        // 2026-11-23). The reembed CLI embeds raw working rows, so it must skip term types.
        LOG.info(
            "Skipping ontology term type {} in re-embed; rebuild its embeddings via reindex",
            entityType);
        continue;
      }
      try {
        int totalRecords = Entity.getEntityRepository(entityType).getDao().listTotalCount();
        entityTotals.put(entityType, totalRecords);
        totalBatches += calculateReembedNumberOfBatches(totalRecords, batchSize);
      } catch (EntityNotFoundException e) {
        LOG.warn(
            "Skipping re-embedding for entity type '{}': repository not registered", entityType);
      }
    }
    return totalBatches;
  }

  /**
   * Whether the {@code reembed} CLI may embed an entity type from its raw working row. Ontology
   * terms are excluded: their embeddings are rebuilt only via the release-aware reindex path,
   * which publishes terms through the gated writer that keeps drafts out of search (ADR
   * 2026-11-23). The 2-arg {@code updateEntityEmbeddings} overload refuses terms defensively as
   * well, so a term that reached {@code reembed} would be skipped at write time regardless.
   */
  static boolean isReembedableEntityType(String entityType) {
    return !org.openmetadata.service.search.OntologyTermSearch.isTerm(entityType);
  }

  private int calculateReembedNumberOfBatches(int totalRecords, int batchSize) {
    if (totalRecords <= 0 || batchSize <= 0) {
      return 0;
    }
    return (int) Math.ceil((double) totalRecords / (double) batchSize);
  }

  @Command(name = "syncAlertOffset", description = "Sync the Alert Offset.")
  public Integer reIndex(
      @Option(
              names = {"-n", "--name"},
              description = "Name of the alerts.",
              required = true)
          String alertName) {
    try {
      parseConfig();
      CollectionRegistry.initialize();
      EventSubscriptionRepository repository =
          (EventSubscriptionRepository) Entity.getEntityRepository(Entity.EVENT_SUBSCRIPTION);
      repository.syncEventSubscriptionOffset(alertName);
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to sync alert offset due to ", e);
      return 1;
    }
  }

  private int executeSearchReindexApp(
      String appName,
      Set<String> entities,
      int batchSize,
      long payloadSize,
      int producerThreads,
      int consumerThreads,
      int queueSize,
      int backOff,
      int maxBackOff,
      int maxRequests,
      int retries,
      boolean autoTune,
      boolean force,
      String slackBotToken,
      String slackChannel) {
    AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
    App app = appRepository.getByName(null, appName, appRepository.getFields("id"));

    // Check for index mapping changes only when running from CLI
    IndexMappingVersionTracker versionTracker = null;
    boolean shouldUpdateVersions = false;
    ReindexingProgressMonitor progressMonitor = null;
    boolean shouldReindex = true;

    if (!force) {
      try {
        versionTracker =
            new IndexMappingVersionTracker(collectionDAO, getCurrentServerVersion(), "system");
        boolean upgradeRequiresFullReindex = versionTracker.requiresFullReindexForVersionUpgrade();
        List<String> changedMappings =
            upgradeRequiresFullReindex ? List.of() : versionTracker.getChangedMappings();

        SmartReindexPlan plan =
            planSmartReindex(entities, upgradeRequiresFullReindex, changedMappings);
        entities = plan.entities();
        shouldReindex = plan.shouldReindex();
        shouldUpdateVersions = plan.updateVersions();
        progressMonitor = reportSmartReindexPlan(plan, slackBotToken, slackChannel);
      } catch (Exception e) {
        LOG.warn("⚠️  Smart reindexing unavailable: {}", e.getMessage());
        LOG.info("🔄 Falling back to standard reindexing for all requested entities");
      }
    }

    // Initialize progress monitor for force mode as well to get clean output
    if (progressMonitor == null && force) {
      progressMonitor = startFullReindex("Force Reindexing", entities);
    }

    // If no mapping changes were detected, we should not proceed with reindexing
    if (!shouldReindex) {
      LOG.info("Reindexing skipped - no changes detected");
      return 0; // Success - no reindexing needed
    }

    EventPublisherJob config =
        (JsonUtils.convertValue(app.getAppConfiguration(), EventPublisherJob.class))
            .withEntities(entities)
            .withBatchSize(batchSize)
            .withPayLoadSize(payloadSize)
            .withProducerThreads(producerThreads)
            .withConsumerThreads(consumerThreads)
            .withQueueSize(queueSize)
            .withInitialBackoff(backOff)
            .withMaxBackoff(maxBackOff)
            .withMaxConcurrentRequests(maxRequests)
            .withMaxRetries(retries)
            .withAutoTune(autoTune)
            .withForce(force)
            .withSlackBotToken(slackBotToken)
            .withSlackChannel(slackChannel);

    // Log auto-tune behavior
    if (autoTune) {
      LOG.info(
          "Auto-tune enabled: SearchIndexApp will analyze cluster capabilities and optimize parameters automatically");
      LOG.info("Manual parameter settings will be overridden by auto-tuned values based on:");
      LOG.info("  - OpenSearch/ElasticSearch cluster stats and settings");
      LOG.info("  - Database entity counts");
      LOG.info("  - Available cluster resources and capacity");
      LOG.info("  - Request compression benefits (JSON payloads will be gzip compressed)");
    }

    long currentTime = System.currentTimeMillis();
    AppScheduler.getInstance()
        .triggerOnDemandApplication(app, JsonUtils.getMap(config), ADMIN_USER_NAME);

    int result = waitAndReturnReindexingAppStatus(app, currentTime, progressMonitor);

    // Update mapping versions after successful reindexing
    if (result == 0 && shouldUpdateVersions && versionTracker != null) {
      try {
        persistReindexedMappingVersions(versionTracker, entities);
        LOG.info(
            "✅ Smart reindexing: Updated mapping versions in database for future change detection");
      } catch (Exception e) {
        LOG.warn("⚠️  Failed to update index mapping versions in database", e);
        // Don't fail the operation if version update fails
      }
    }

    return result;
  }

  private String getCurrentServerVersion() {
    String version =
        VersionUtils.getOpenMetadataServerVersion(CATALOG_VERSION_RESOURCE).getVersion();
    if (nullOrEmpty(version) || UNKNOWN_VERSION.equals(version)) {
      version = System.getProperty("project.version", DEFAULT_VERSION);
    }
    return version;
  }

  private void persistReindexedMappingVersions(
      IndexMappingVersionTracker versionTracker, Set<String> reindexedEntities) throws IOException {
    if (reindexedEntities.contains(SearchIndexEntityTypes.ALL)) {
      versionTracker.updateMappingVersions();
    } else {
      versionTracker.updateMappingVersions(reindexedEntities);
    }
  }

  enum SmartReindexAction {
    SKIP_NO_MAPPING_CHANGES,
    SKIP_NO_REQUESTED_CHANGES,
    REINDEX_CHANGED,
    REINDEX_ALL_FOR_UPGRADE
  }

  record SmartReindexPlan(SmartReindexAction action, Set<String> entities, boolean updateVersions) {
    boolean shouldReindex() {
      return action == SmartReindexAction.REINDEX_CHANGED
          || action == SmartReindexAction.REINDEX_ALL_FOR_UPGRADE;
    }
  }

  static SmartReindexPlan planSmartReindex(
      Set<String> requestedEntities,
      boolean upgradeRequiresFullReindex,
      List<String> changedMappings) {
    SmartReindexPlan plan;
    if (upgradeRequiresFullReindex) {
      plan =
          new SmartReindexPlan(SmartReindexAction.REINDEX_ALL_FOR_UPGRADE, requestedEntities, true);
    } else if (changedMappings.isEmpty()) {
      plan =
          new SmartReindexPlan(
              SmartReindexAction.SKIP_NO_MAPPING_CHANGES, requestedEntities, false);
    } else {
      Set<String> resolvedEntities = resolveChangedEntities(requestedEntities, changedMappings);
      boolean hasEntitiesToReindex = !resolvedEntities.isEmpty();
      SmartReindexAction action =
          hasEntitiesToReindex
              ? SmartReindexAction.REINDEX_CHANGED
              : SmartReindexAction.SKIP_NO_REQUESTED_CHANGES;
      plan = new SmartReindexPlan(action, resolvedEntities, hasEntitiesToReindex);
    }
    return plan;
  }

  static Set<String> resolveChangedEntities(
      Set<String> requestedEntities, List<String> changedMappings) {
    Set<String> resolvedEntities;
    if (requestedEntities.contains(SearchIndexEntityTypes.ALL)) {
      resolvedEntities = new HashSet<>(changedMappings);
    } else {
      resolvedEntities = new HashSet<>(requestedEntities);
      resolvedEntities.retainAll(changedMappings);
    }
    return resolvedEntities;
  }

  private ReindexingProgressMonitor reportSmartReindexPlan(
      SmartReindexPlan plan, String slackBotToken, String slackChannel) {
    ReindexingProgressMonitor progressMonitor = null;
    switch (plan.action()) {
      case REINDEX_ALL_FOR_UPGRADE -> progressMonitor =
          startFullReindex("Major/Minor Version Upgrade Reindexing", plan.entities());
      case REINDEX_CHANGED -> {
        progressMonitor = new ReindexingProgressMonitor(plan.entities().stream().sorted().toList());
        progressMonitor.printInitialSummary();
      }
      case SKIP_NO_MAPPING_CHANGES -> {
        LOG.info("✅ Smart reindexing: No index mapping changes detected, skipping reindex");
        sendNoChangesSlackNotification(slackBotToken, slackChannel);
      }
      case SKIP_NO_REQUESTED_CHANGES -> {
        LOG.info(
            "✅ Smart reindexing: None of the requested entities have mapping changes, skipping reindex");
        sendNoChangesSlackNotification(slackBotToken, slackChannel);
      }
    }
    return progressMonitor;
  }

  private ReindexingProgressMonitor startFullReindex(String title, Set<String> entities) {
    ReindexingProgressMonitor progressMonitor =
        new ReindexingProgressMonitor(entities.stream().sorted().toList());
    LOG.info("");
    LOG.info("🔄 {}", title);
    LOG.info("═".repeat(80));
    LOG.info("🎯 Entities to reindex: {}", String.join(", ", entities));
    LOG.info("⏳ Reindexing in progress...");
    LOG.info("");
    return progressMonitor;
  }

  private void sendNoChangesSlackNotification(String slackBotToken, String slackChannel) {
    if (!nullOrEmpty(slackBotToken) && !nullOrEmpty(slackChannel)) {
      try {
        String instanceUrl = getInstanceUrlFromSettings();
        SlackWebApiClient slackClient =
            new SlackWebApiClient(slackBotToken, slackChannel, instanceUrl);
        slackClient.sendNoChangesNotification();
      } catch (Exception e) {
        LOG.warn("Failed to send Slack notification for no changes", e);
      }
    }
  }

  @Command(
      name = "reindexdi",
      description = "Re Indexes data insights into search engine from command line.")
  public Integer reIndexDI(
      @Option(
              names = {"-b", "--batch-size"},
              defaultValue = "100",
              description = "Number of records to process in each batch.")
          int batchSize,
      @Option(
              names = {"--recreate-indexes"},
              defaultValue = "true",
              description = "Flag to determine if indexes should be recreated.")
          boolean recreateIndexes,
      @Option(
              names = {"--start-date"},
              description = "Start Date to backfill from.")
          String startDate,
      @Option(
              names = {"--end-date"},
              description = "End Date to backfill to.")
          String endDate) {
    try {
      LOG.info(
          "Running Reindexing with Batch Size: {}, Recreate-Index: {}, Start Date: {}, End Date: {}.",
          batchSize,
          recreateIndexes,
          startDate,
          endDate);
      parseConfig();
      CollectionRegistry.initialize();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      ApplicationHandler.initialize(config);
      SeedDataGate.getInstance().forceSeedData();
      CollectionRegistry.getInstance().loadSeedData(jdbi, config, null, null, null, true);
      ApplicationHandler.initialize(config);
      AppScheduler.initializeLocal(config, collectionDAO, searchRepository);
      AppScheduler.getInstance().start();
      return executeDataInsightsReindexApp(
          batchSize, recreateIndexes, getBackfillConfiguration(startDate, endDate));
    } catch (Exception e) {
      LOG.error("Failed to reindex due to ", e);
      return 1;
    }
  }

  private BackfillConfiguration getBackfillConfiguration(String startDate, String endDate) {
    BackfillConfiguration backfillConfiguration = new BackfillConfiguration();
    backfillConfiguration.withEnabled(false);

    if (startDate != null) {
      backfillConfiguration.withEnabled(true);
      backfillConfiguration.withStartDate(startDate);
      backfillConfiguration.withEndDate(
          Objects.requireNonNullElseGet(
              endDate, () -> timestampToString(System.currentTimeMillis(), "yyyy-MM-dd")));
    }
    return backfillConfiguration;
  }

  private int executeDataInsightsReindexApp(
      int batchSize, boolean recreateIndexes, BackfillConfiguration backfillConfiguration) {
    AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
    App app =
        appRepository.getByName(null, "DataInsightsApplication", appRepository.getFields("id"));

    DataInsightsAppConfig config =
        JsonUtils.convertValue(app.getAppConfiguration(), DataInsightsAppConfig.class)
            .withBatchSize(batchSize)
            .withRecreateDataAssetsIndex(recreateIndexes)
            .withBackfillConfiguration(backfillConfiguration);

    long currentTime = System.currentTimeMillis();
    AppScheduler.getInstance()
        .triggerOnDemandApplication(app, JsonUtils.getMap(config), ADMIN_USER_NAME);
    return waitAndReturnReindexingAppStatus(app, currentTime);
  }

  @SneakyThrows
  private int waitAndReturnReindexingAppStatus(App searchIndexApp, long startTime) {
    return waitAndReturnReindexingAppStatus(searchIndexApp, startTime, null);
  }

  @SneakyThrows
  private int waitAndReturnReindexingAppStatus(
      App searchIndexApp, long startTime, ReindexingProgressMonitor progressMonitor) {
    AppRunRecord appRunRecord = null;
    do {
      try {
        AppRepository appRepository =
            (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
        appRunRecord = appRepository.getLatestAppRunsAfterStartTime(searchIndexApp, startTime);
        if (isRunCompleted(appRunRecord)) {
          // Only show the ugly table if we don't have a progress monitor
          LOG.debug(
              "Job completed. Progress monitor is: {}",
              progressMonitor != null ? "present" : "null");
          if (progressMonitor == null) {
            List<String> columns =
                new ArrayList<>(
                    List.of(
                        "jobStatus",
                        "startTime",
                        "endTime",
                        "executionTime",
                        "successContext",
                        "failureContext"));
            List<List<String>> rows = new ArrayList<>();

            String startTimeofJob =
                nullOrEmpty(appRunRecord.getStartTime())
                    ? "Unavailable"
                    : getDateStringEpochMilli(appRunRecord.getStartTime());
            String endTimeOfJob =
                nullOrEmpty(appRunRecord.getEndTime())
                    ? "Unavailable"
                    : getDateStringEpochMilli(appRunRecord.getEndTime());
            String executionTime =
                nullOrEmpty(appRunRecord.getExecutionTime())
                    ? "Unavailable"
                    : String.format("%d seconds", appRunRecord.getExecutionTime() / 1000);
            rows.add(
                Arrays.asList(
                    getValueOrUnavailable(appRunRecord.getStatus().value()),
                    getValueOrUnavailable(startTimeofJob),
                    getValueOrUnavailable(endTimeOfJob),
                    getValueOrUnavailable(executionTime),
                    getValueOrUnavailable(appRunRecord.getSuccessContext()),
                    getValueOrUnavailable(appRunRecord.getFailureContext())));
            printToAsciiTable(columns, rows, "Failed to run Search Reindexing");
          }
        }
      } catch (Exception ignored) {
      }

      if (!isRunCompleted(appRunRecord)) {
        // Show clean progress updates instead of verbose JSON
        if (progressMonitor != null) {
          // Progress monitor will handle the display
          LOG.debug("Waiting for reindexing completion...");
        } else {
          // Show simple status message for non-smart reindexing
          LOG.info("⏳ Reindexing in progress... waiting for completion");
        }
        Thread.sleep(10000);
      }
    } while (!isRunCompleted(appRunRecord));

    if (appRunRecord.getStatus().equals(AppRunRecord.Status.SUCCESS)
        || appRunRecord.getStatus().equals(AppRunRecord.Status.COMPLETED)) {
      if (progressMonitor == null) {
        LOG.info("✅ Reindexing completed successfully");
      }
      return 0;
    }
    LOG.error("❌ Reindexing failed");
    return 1;
  }

  public String getValueOrUnavailable(Object obj) {
    return nullOrEmpty(obj) ? "Unavailable" : JsonUtils.pojoToJson(obj);
  }

  boolean isRunCompleted(AppRunRecord appRunRecord) {
    if (appRunRecord == null) {
      return false;
    }

    return !nullOrEmpty(appRunRecord.getExecutionTime());
  }

  @Command(name = "reindex-rdf", description = "Re-index all entities into RDF triple store.")
  public Integer reIndexRdf(
      @Option(
              names = {"-r", "--recreate"},
              defaultValue = "true",
              description = "Clear and recreate all RDF data.")
          boolean recreate,
      @Option(
              names = {"-e", "--entity-type"},
              description =
                  "Specific entity type to process (optional). Use 'all' for all entities.")
          String entityType,
      @Option(
              names = {"-b", "--batch-size"},
              defaultValue = "100",
              description = "Number of records to process in each batch.")
          int batchSize) {
    try {
      LOG.info("Starting RDF reindexing...");
      parseConfig();

      // Check if RDF is enabled
      if (config.getRdfConfiguration() == null
          || !Boolean.TRUE.equals(config.getRdfConfiguration().getEnabled())) {
        LOG.error("RDF is not enabled in configuration. Please set rdf.enabled=true");
        return 1;
      }

      // Get entities to process
      Set<String> entities = new HashSet<>();
      if (entityType == null || "all".equalsIgnoreCase(entityType)) {
        entities.add("all");
      } else {
        entities.add(entityType);
      }

      return executeRdfReindexApp(entities, batchSize, recreate);
    } catch (Exception e) {
      LOG.error("Failed to reindex RDF due to", e);
      return 1;
    }
  }

  private int executeRdfReindexApp(Set<String> entities, int batchSize, boolean recreateIndexes) {
    try {
      AppRepository appRepository = (AppRepository) Entity.getEntityRepository(Entity.APPLICATION);
      App app = appRepository.getByName(null, "RdfIndexApp", appRepository.getFields("id"));

      EventPublisherJob config =
          new EventPublisherJob()
              .withEntities(entities)
              .withBatchSize(batchSize)
              .withRecreateIndex(recreateIndexes);

      LOG.info("Triggering RDF reindex application");
      LOG.info("  Entities: {}", entities);
      LOG.info("  Batch size: {}", batchSize);
      LOG.info("  Recreate indexes: {}", recreateIndexes);

      // Trigger Application
      long currentTime = System.currentTimeMillis();
      AppScheduler.getInstance()
          .triggerOnDemandApplication(app, JsonUtils.getMap(config), ADMIN_USER_NAME);

      // Wait for completion and return status
      return waitAndReturnReindexingAppStatus(app, currentTime, null);
    } catch (EntityNotFoundException e) {
      LOG.error("RdfIndexApp not found. Please ensure the RDF indexing application is registered.");
      return 1;
    } catch (Exception e) {
      LOG.error("Failed to execute RDF reindex app", e);
      return 1;
    }
  }

  @Command(name = "deploy-pipelines", description = "Deploy all the service pipelines.")
  public Integer deployPipelines(
      @Option(
              names = {"--chunk-size"},
              defaultValue = "" + DEFAULT_CHUNK_SIZE,
              description =
                  "Number of pipelines sent to the bulk deploy endpoint per request. The server "
                      + "deploys them sequentially, so a larger chunk needs a proportionally "
                      + "longer deadline.")
          int chunkSize,
      @Option(
              names = {"--seconds-per-pipeline"},
              defaultValue = "" + DEFAULT_SECONDS_PER_PIPELINE,
              description =
                  "Deploy deadline budgeted for each pipeline in a chunk. The request timeout is "
                      + "this value multiplied by the chunk size.")
          int secondsPerPipeline) {
    int exitCode = 1;
    try {
      LOG.info("Deploying Pipelines via API");
      if (isValidDeployOptions(chunkSize, secondsPerPipeline)) {
        parseConfig();
        exitCode = runPipelineDeployment(chunkSize, secondsPerPipeline, false);
      }
    } catch (Exception e) {
      LOG.error("Failed to deploy pipelines due to ", e);
    }
    return exitCode;
  }

  static boolean isValidDeployOptions(final int chunkSize, final int secondsPerPipeline) {
    boolean valid = true;
    if (chunkSize < 1) {
      LOG.error("--chunk-size must be at least 1, got {}", chunkSize);
      valid = false;
    }
    if (secondsPerPipeline < 1) {
      LOG.error("--seconds-per-pipeline must be at least 1, got {}", secondsPerPipeline);
      valid = false;
    }
    return valid;
  }

  private int runPipelineDeployment(
      final int chunkSize, final int secondsPerPipeline, final boolean onlyDeployed) {
    final IngestionPipelineRepository pipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    final List<IngestionPipeline> pipelines =
        pipelineRepository.listAll(
            new EntityUtil.Fields(Set.of(FIELD_OWNERS, "service")),
            new ListFilter(Include.NON_DELETED));
    LOG.debug("Pipelines size {}", pipelines.size());
    final List<List<String>> pipelineStatuses = new ArrayList<>();
    final List<IngestionPipeline> deployable =
        skipPipelinesOfDeletedServices(
            onlyDeployed ? keepDeployed(pipelines) : pipelines, pipelineStatuses);
    if (!deployable.isEmpty()) {
      deployPipelinesViaAPI(deployable, pipelineStatuses, chunkSize, secondsPerPipeline);
    }
    printToAsciiTable(
        Arrays.asList("Name", "Type", "Service Name", "Status"),
        pipelineStatuses,
        "No Pipelines Found");
    int exitCode = 0;
    if (hasDeployFailures(pipelineStatuses)) {
      LOG.error("Some pipeline deployments failed. Check the table above for details.");
      exitCode = 1;
    }
    return exitCode;
  }

  @Command(
      name = "migrate-secrets",
      description =
          "Migrate secrets from DB to the configured Secrets Manager. "
              + "Note that this does not support migrating between external Secrets Managers")
  public Integer migrateSecrets() {
    try {
      LOG.info("Migrating Secrets from DB...");
      parseConfig();
      // update entities secrets if required
      new SecretsManagerUpdateService(secretsManager, config.getClusterName()).updateEntities();
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to migrate secrets due to ", e);
      return 1;
    }
  }

  @Command(name = "drop-indexes", description = "Drop all indexes from Elasticsearch/OpenSearch.")
  public Integer dropIndexes() {
    try {
      LOG.info("Dropping all indexes from search engine...");
      parseConfig();

      // Drop regular search repository indexes
      for (String entityType : searchRepository.getEntityIndexMap().keySet()) {
        LOG.info("Dropping index for entity type: {}", entityType);
        IndexMapping entityIndexMapping = searchRepository.getIndexMapping(entityType);
        Set<String> allEntityIndices =
            searchRepository
                .getSearchClient()
                .listIndicesByPrefix(
                    entityIndexMapping.getIndexName(searchRepository.getClusterAlias()));
        for (String oldIndex : allEntityIndices) {
          try {
            if (searchRepository.getSearchClient().indexExists(oldIndex)) {
              searchRepository.getSearchClient().deleteIndex(oldIndex);
              LOG.info("Cleaned up old index '{}' for entity '{}'.", oldIndex, entityType);
            }
          } catch (Exception deleteEx) {
            LOG.warn(
                "Failed to delete old index '{}' for entity '{}'.", oldIndex, entityType, deleteEx);
          }
        }
      }

      // Drop data streams and data quality indexes created by DataInsightsApp
      dropDataInsightsIndexes();

      LOG.info("All indexes dropped successfully.");
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to drop indexes due to ", e);
      return 1;
    }
  }

  @Command(name = "create-indexes", description = "Creates Indexes for Elastic/OpenSearch")
  public Integer createIndexes() {
    try {
      LOG.info("Creating indexes for search engine...");
      parseConfig();
      searchRepository.createIndexes();
      searchRepository.createOrUpdateIndexTemplates();
      createDataInsightsIndexes();
      Entity.cleanup();
      LOG.info("All indexes created successfully.");
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to drop create due to ", e);
      return 1;
    }
  }

  private void dropDataInsightsIndexes() {
    try {
      LOG.info("Dropping Data Insights data streams and indexes...");

      // Create a DataInsightsApp instance to access its cleanup methods
      DataInsightsApp dataInsightsApp = new DataInsightsApp(collectionDAO, searchRepository);

      // Drop data assets data streams
      LOG.info("Dropping data assets data streams...");
      dataInsightsApp.deleteDataAssetsDataStream();

      LOG.info("Data Insights indexes and data streams dropped successfully.");
    } catch (Exception e) {
      LOG.warn("Failed to drop some Data Insights indexes: {}", e.getMessage());
      LOG.debug("Data Insights index cleanup error details: ", e);
    }
  }

  private void createDataInsightsIndexes() {
    try {
      LOG.info("Create Data Insights data streams and indexes...");

      // Create a DataInsightsApp instance to access its cleanup methods
      DataInsightsApp dataInsightsApp = new DataInsightsApp(collectionDAO, searchRepository);

      // Drop data assets data streams
      LOG.info("Create/Update data assets data streams...");
      dataInsightsApp.createOrUpdateDataAssetsDataStream();

      LOG.info("Data Insights indexes and data streams created successfully.");
    } catch (Exception e) {
      LOG.warn("Failed to create some Data Insights indexes: {}", e.getMessage());
      LOG.debug("Data Insights index creation error details: ", e);
    }
  }

  private Set<String> getAllIndices() {
    Set<String> indices = new HashSet<>();
    try {
      SearchClient searchClient = searchRepository.getSearchClient();

      if (searchClient instanceof ElasticSearchClient) {
        var request =
            new es.co.elastic.clients.transport.rest5_client.low_level.Request(
                "GET", "/_cat/indices?format=json");
        es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client lowLevelClient =
            (es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client)
                searchClient.getLowLevelClient();
        var response = lowLevelClient.performRequest(request);
        String responseBody;
        try (var is = response.getEntity().getContent()) {
          responseBody = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }

        com.fasterxml.jackson.databind.JsonNode root = JsonUtils.readTree(responseBody);
        for (com.fasterxml.jackson.databind.JsonNode node : root) {
          String indexName = node.get("index").asText();
          indices.add(indexName);
        }
      } else if (searchClient instanceof OpenSearchClient openSearchClient) {
        os.org.opensearch.client.opensearch.generic.OpenSearchGenericClient genericClient =
            openSearchClient.getNewClient().generic();
        var response =
            genericClient.execute(
                os.org.opensearch.client.opensearch.generic.Requests.builder()
                    .method("GET")
                    .endpoint("/_cat/indices?format=json")
                    .build());
        String responseBody =
            response
                .getBody()
                .map(
                    b -> {
                      try {
                        return new String(b.bodyAsBytes(), StandardCharsets.UTF_8);
                      } catch (Exception e) {
                        LOG.warn("Failed to read response body for indices", e);
                        return "[]";
                      }
                    })
                .orElse("[]");

        com.fasterxml.jackson.databind.JsonNode root = JsonUtils.readTree(responseBody);
        for (com.fasterxml.jackson.databind.JsonNode node : root) {
          String indexName = node.get("index").asText();
          indices.add(indexName);
        }
      }
    } catch (Exception e) {
      LOG.error("Failed to retrieve all indices", e);
    }
    return indices;
  }

  @Command(
      name = "remove-security-config",
      description =
          "Remove security configuration (authentication and authorization) from the database. "
              + "WARNING: This will delete all authentication and authorization settings!")
  public Integer removeSecurityConfig(
      @Option(
              names = {"--force"},
              description = "Force removal without confirmation prompt.",
              defaultValue = "false")
          boolean force) {
    try {
      if (!force) {
        LOG.warn(
            "WARNING: This will remove all authentication and authorization configuration from the database!");
        LOG.warn("This includes authenticationConfiguration and authorizerConfiguration settings.");
        LOG.info("Use --force to skip this confirmation.");

        // Scanner on System.in should not be closed as it would close System.in entirely
        @SuppressWarnings("resource")
        Scanner scanner = new Scanner(System.in);
        LOG.info("Enter 'DELETE' to confirm removal of security configuration: ");
        String input = scanner.next();
        if (!input.equals("DELETE")) {
          LOG.info("Operation cancelled.");
          return 0;
        }
      }

      LOG.info("Removing security configuration from database...");
      parseConfig();

      removeStoredSetting(collectionDAO.systemDAO(), SettingsType.AUTHENTICATION_CONFIGURATION);
      removeStoredSetting(collectionDAO.systemDAO(), SettingsType.AUTHORIZER_CONFIGURATION);

      LOG.info("Security configuration removal completed.");
      LOG.info(
          "Restart the OpenMetadata servers. On start they store the security configuration "
              + "from their configuration file and environment again.");
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to remove security configuration due to ", e);
      return 1;
    }
  }

  @Command(
      name = "adopt-deployment-config",
      description =
          "Replace stored values of a setting with the values from the configuration file and "
              + "environment of this process. Run it where the server's environment is available, "
              + "for example inside a server pod. Running servers apply the change without a "
              + "restart.")
  public Integer adoptDeploymentConfig(
      @Option(
              names = {"--type"},
              required = true,
              description = "Setting to change, for example authenticationConfiguration.")
          String configType,
      @Option(
              names = {"--path"},
              description =
                  "JSON pointer of a field to take from the deployment configuration, for example "
                      + "/maxActiveSessionsPerUser. Repeat for several. Without it, every field "
                      + "the stored setting overrides is taken.")
          List<String> paths) {
    try {
      parseConfig();
      List<String> adopted =
          adoptDeploymentSetting(
              collectionDAO.systemDAO(), Entity.getSystemRepository(), configType, paths);
      if (adopted.isEmpty()) {
        LOG.info("{} has no stored value to replace; nothing was changed.", configType);
      } else {
        LOG.info(
            "Took {} of {} from the deployment configuration. Running servers apply it within "
                + "their settings watch interval.",
            adopted,
            configType);
      }
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to adopt the deployment configuration due to ", e);
      return 1;
    }
  }

  /**
   * Running servers are not refreshed from here: they pick the stored change up through their
   * settings watch.
   */
  static List<String> adoptDeploymentSetting(
      SystemDAO dao, SystemRepository repository, String configType, List<String> paths) {
    return new SettingsSourceService(dao, repository, settingsType -> {})
        .adopt(SettingsType.fromValue(configType), paths);
  }

  /** Deletes by key, so a stored value that no longer parses can be removed too. */
  static boolean removeStoredSetting(SystemDAO dao, SettingsType type) {
    boolean existed = dao.getConfigJsonWithKey(type.value()) != null;
    dao.delete(type.value());
    LOG.info(
        existed ? "Removed {} from the database." : "No {} found in the database.", type.value());
    return existed;
  }

  @Command(
      name = "analyze-tables",
      description =
          "Migrate secrets from DB to the configured Secrets Manager. "
              + "Note that this does not support migrating between external Secrets Managers")
  public Integer analyzeTables() {
    try {
      LOG.info("Analyzing Tables...");
      parseConfig();
      Entity.getEntityList().forEach(this::analyzeEntityTable);
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to analyze tables due to ", e);
      return 1;
    }
  }

  @Command(
      name = "db-tune",
      description =
          "Generate a per-table autovacuum / InnoDB stats tuning report and optionally apply it. "
              + "Default mode is read-only — pass --apply to execute the ALTER TABLE statements, "
              + "--analyze to refresh planner stats on changed tables, and --diagnose to also "
              + "surface unused indexes, bloat, slow queries, and other read-only DBA findings.")
  public Integer dbTune(
      @Option(
              names = {"--apply"},
              defaultValue = "false",
              description =
                  "Apply the recommendations. Without this flag the command only prints the report.")
          boolean apply,
      @Option(
              names = {"--yes", "-y"},
              defaultValue = "false",
              description = "Skip the interactive confirmation when applying.")
          boolean skipPrompt,
      @Option(
              names = {"--analyze"},
              defaultValue = "false",
              description =
                  "After --apply, run ANALYZE on each changed table so planner stats reflect the new settings.")
          boolean runAnalyze,
      @Option(
              names = {"--diagnose"},
              defaultValue = "false",
              description =
                  "Also run a read-only diagnostic pass (unused indexes, bloat, low cache hit, "
                      + "stale ANALYZE, seq-scan-heavy tables, slow queries). Pure inspection — "
                      + "never modifies anything.")
          boolean runDiagnose) {
    try {
      parseConfig();
      String driverClass = config.getDataSourceFactory().getDriverClass();
      ConnectionType connType = ConnectionType.from(driverClass);
      if (connType == null) {
        LOG.error(
            "db-tune does not support driver class '{}'. Only the bundled MySQL and PostgreSQL drivers are recognised.",
            driverClass);
        return 1;
      }
      AutoTuner tuner = autoTunerFor(connType);
      DbTuneResult result = jdbi.withHandle(tuner::analyze);
      LOG.info("\n{}", DbTuneReport.render(result));
      if (runDiagnose) {
        Diagnostic diagnostic = diagnosticFor(connType);
        DbTuneDiagnosis diagnosis = jdbi.withHandle(diagnostic::diagnose);
        LOG.info("\n{}", DbTuneReport.renderDiagnosis(diagnosis));
      }
      if (!apply) {
        return 0;
      }
      List<TableRecommendation> actionable = result.actionableRecommendations();
      if (actionable.isEmpty()) {
        if (result.tableRecommendations().isEmpty()) {
          LOG.info("Nothing to apply — no tracked tables exist on this database.");
        } else {
          LOG.info(
              "Nothing to apply — every tracked table already matches its recommended settings.");
        }
        return 0;
      }
      if (!skipPrompt && !confirmApply(tuner, actionable)) {
        LOG.info("Operation cancelled.");
        return 0;
      }
      applyRecommendations(tuner, actionable, runAnalyze);
      return 0;
    } catch (Exception e) {
      LOG.error("db-tune failed due to ", e);
      return 1;
    }
  }

  private AutoTuner autoTunerFor(final ConnectionType connType) {
    return switch (connType) {
      case POSTGRES -> new PostgresAutoTuner();
      case MYSQL -> new MysqlAutoTuner();
    };
  }

  private Diagnostic diagnosticFor(final ConnectionType connType) {
    return switch (connType) {
      case POSTGRES -> new PostgresDiagnostic();
      case MYSQL -> new MysqlDiagnostic();
    };
  }

  private boolean confirmApply(final AutoTuner tuner, final List<TableRecommendation> actionable) {
    LOG.info("About to apply {} ALTER statements:", actionable.size());
    LOG.info("\n{}", DbTuneReport.renderAlterStatements(tuner, actionable));
    @SuppressWarnings("resource")
    Scanner scanner = new Scanner(System.in);
    LOG.info("Apply now? [y/N]: ");
    // nextLine() (not next()) so a bare Enter — which the [y/N] convention implies as "no" —
    // doesn't block waiting for a non-whitespace token. Treat empty / EOF as "no".
    String input = scanner.hasNextLine() ? scanner.nextLine().trim().toLowerCase() : "";
    return input.equals("y") || input.equals("yes");
  }

  private void applyRecommendations(
      final AutoTuner tuner, final List<TableRecommendation> actionable, final boolean runAnalyze) {
    List<List<String>> rows = new ArrayList<>();
    for (TableRecommendation rec : actionable) {
      rows.add(applyOne(tuner, rec, runAnalyze));
    }
    printToAsciiTable(
        List.of("Table", "Action", "Status", "Details"), rows, "No recommendations applied");
  }

  private List<String> applyOne(
      final AutoTuner tuner, final TableRecommendation rec, final boolean runAnalyze) {
    try {
      jdbi.useHandle(handle -> tuner.apply(handle, rec));
      if (runAnalyze) {
        jdbi.useHandle(handle -> tuner.analyzeOne(handle, rec.tableName()));
        return List.of(rec.tableName(), rec.action().name(), "OK", "Applied + analyzed");
      }
      return List.of(rec.tableName(), rec.action().name(), "OK", "Applied");
    } catch (Exception e) {
      LOG.error("Failed to apply recommendation for {}: {}", rec.tableName(), e.getMessage(), e);
      String detail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
      return List.of(rec.tableName(), rec.action().name(), "FAILED", detail);
    }
  }

  @Command(
      name = "rotate-fernet-key",
      description =
          "Re-encrypts the stored Fernet tokens with the primary key of FERNET_KEY, so that an "
              + "older key can be removed from the servers. Without --apply the command only reads "
              + "and reports. It leaves out the large tables that cannot hold a secret unless "
              + "--every-table is given, and only a run of every table vouches that an older key "
              + "can go. Exit codes: 0 every value read opens with the primary key, 1 the command "
              + "failed, 2 refused before reading or writing (no key, --apply with one key or with "
              + "the default key, not confirmed, Redis unreachable), 3 not safe to remove an older "
              + "key, 4 only values that no configured key opens.")
  public Integer rotateFernetKey(
      @Option(
              names = {"--apply"},
              defaultValue = "false",
              description =
                  "Re-encrypt the stored values. Without this flag the command only reports.")
          boolean apply,
      @Option(
              names = {"--yes", "-y"},
              defaultValue = "false",
              description = "Skip the interactive confirmation when applying.")
          boolean skipPrompt,
      @Option(
              names = {"--every-table"},
              defaultValue = "false",
              description =
                  "Also read the large tables that cannot hold a secret, such as data assets and "
                      + "change events, and every entity version. Run it once to confirm before an "
                      + "older key leaves the servers.")
          boolean everyTable) {
    try {
      OpenMetadataApplicationConfig appConfig = loadApplicationConfig();
      KeyRing keys = FernetKeyRotation.parseKeys(appConfig.getFernetConfiguration());
      FernetKeyRotation.Options options =
          FernetKeyRotation.Options.of(
              apply, everyTable, () -> skipPrompt || confirmRotation(keys));
      DataSourceFactory dataSourceFactory = appConfig.getDataSourceFactory();
      if (dataSourceFactory == null) {
        LOG.error("No database in config file");
        return 1;
      }
      String driverClass = dataSourceFactory.getDriverClass();
      ConnectionType dialect = ConnectionType.from(driverClass);
      if (dialect == null) {
        LOG.error("rotate-fernet-key does not support driver class '{}'", driverClass);
        return 1;
      }
      FernetKeyRotation.Report report =
          FernetKeyRotation.run(
              options,
              keys,
              () -> openRotationJdbi(dataSourceFactory),
              dialect,
              appConfig.getCacheConfig());
      report.print(System.out, OpenMetadataOperations::printToAsciiTable);
      return report.exitCode();
    } catch (FernetKeyRotation.Refused refused) {
      System.err.println("Nothing was changed. " + refused.getMessage());
      return EXIT_KEY_MISMATCH;
    } catch (Exception e) {
      LOG.error("Failed to rotate the Fernet key", e);
      return 1;
    }
  }

  private static boolean confirmRotation(KeyRing keys) {
    return confirmOnConsole(
        String.format(
            "Every OpenMetadata server must already list key %s first. "
                + "Re-encrypt every stored value with it?",
            keys.fingerprints().getFirst()));
  }

  // A run without a console (automation, a pipe) cannot confirm; it passes --yes instead.
  private static boolean confirmOnConsole(String question) {
    Console console = System.console();
    boolean confirmed = false;
    if (console == null) {
      LOG.info("There is no console to confirm on; pass --yes to apply without a prompt.");
    } else {
      String answer = console.readLine("%s [y/N] ", question);
      confirmed =
          answer != null
              && (answer.trim().equalsIgnoreCase("y") || answer.trim().equalsIgnoreCase("yes"));
    }
    return confirmed;
  }

  /** Options of {@code migrate-secret-paths}. */
  public static final class SecretPathOptions {
    @Option(
        names = {"--from-cluster"},
        required = true,
        description = "The cluster name the secrets were written under.")
    String fromCluster;

    @ArgGroup(exclusive = true)
    OldPrefix oldPrefix;

    @Option(
        names = {"--apply"},
        defaultValue = "false",
        description = "Move the secrets. Without this flag the command only reports.")
    boolean apply;

    @Option(
        names = {"--yes", "-y"},
        defaultValue = "false",
        description = "Skip the interactive confirmation when applying.")
    boolean skipPrompt;

    @Option(
        names = {"--delete-old"},
        defaultValue = "false",
        description =
            "Also delete the old copies an earlier run moved, once nothing in this database "
                + "refers to them. Needs --apply.")
    boolean deleteOld;

    static final class OldPrefix {
      @Option(
          names = {"--from-prefix"},
          description =
              "The secrets manager prefix the secrets were written under. Defaults to the "
                  + "current prefix.")
      String prefix;

      @Option(
          names = {"--from-no-prefix"},
          description = "The secrets were written without a secrets manager prefix.")
      boolean none;
    }

    SecretNamespace from(String currentPrefix) {
      String prefix;
      if (oldPrefix == null) {
        prefix = currentPrefix;
      } else {
        prefix = oldPrefix.none ? null : oldPrefix.prefix;
      }
      return new SecretNamespace(prefix, fromCluster);
    }

    SecretPathMigration.Options toMigrationOptions(String currentPrefix) {
      SecretNamespace from = from(currentPrefix);
      return new SecretPathMigration.Options(
          from,
          apply ? SecretPathMigration.Mode.APPLY : SecretPathMigration.Mode.REPORT,
          deleteOld,
          () -> skipPrompt || confirmOnConsole(confirmationQuestion(from, deleteOld)));
    }

    private static String confirmationQuestion(SecretNamespace from, boolean deleteOld) {
      String deletion =
          deleteOld
              ? " Old copies an earlier run moved are deleted once nothing in this database "
                  + "refers to them; no other deployment may still use them."
              : "";
      return String.format(
          "Every OpenMetadata server must be stopped or already use the new settings. Copy the "
              + "secrets written under prefix [%s] and cluster [%s] to the current ids?%s",
          from.prefix(), from.clusterName(), deletion);
    }
  }

  @Command(
      name = "migrate-secret-paths",
      description =
          "After the secrets manager prefix or the cluster name changed, copies the secrets this "
              + "deployment wrote under the old ones to the ids the current settings build, and "
              + "updates the references to them. Old copies stay until a later run with "
              + "--delete-old. Without --apply the command only reports. Stop the servers, run "
              + "it, start them, then run deploy-pipelines. Exit codes: 0 nothing is left under "
              + "the old ids, 1 the command failed, 2 refused before reading or writing, 3 work "
              + "is left (see the report).")
  public Integer migrateSecretPaths(@Mixin SecretPathOptions options) {
    int exitCode;
    try {
      parseConfig();
      SecretPathMigrationReport report =
          SecretPathMigration.forDeployment(config)
              .run(options.toMigrationOptions(secretsManager.namespace().prefix()));
      report.print(System.out, OpenMetadataOperations::printToAsciiTable);
      exitCode = report.exitCode();
    } catch (SecretPathMigration.Refused refused) {
      System.err.println("Nothing was changed. " + refused.getMessage());
      exitCode = EXIT_REFUSED;
    } catch (Exception e) {
      LOG.error("Failed to migrate secret paths", e);
      exitCode = 1;
    }
    return exitCode;
  }

  /**
   * Writes bot tokens straight to the database because after a signing-key change the stored
   * ingestion-bot token no longer authenticates against the server. The server's JWKS is checked
   * first so a CLI configured with the wrong key cannot sign tokens the servers reject.
   */
  @Command(
      name = "regenerate-bot-tokens",
      description =
          "Regenerates the JWT tokens of all bot users (and optionally user Personal Access Tokens"
              + " with --include-user-tokens), then redeploys the deployed ingestion pipelines."
              + " Use this after rotating JWT signing keys (including RSA to ML-DSA migrations),"
              + " after changing the cluster name, or to replace leaked tokens. Revoked tokens stay"
              + " revoked. With --skip-current, tokens the configured key already signs are left"
              + " unchanged. Exit codes: 0 done, 1 a bot, user token, or pipeline failed, 2 the"
              + " JWKS of the server at metadataApiEndpoint does not list the configured key or"
              + " could not be read.")
  public Integer regenerateBotTokens(
      @Option(
              names = {"--expiry"},
              description =
                  "Token expiry for the bot tokens this run replaces (OneHour, One, Seven, Thirty, Sixty, Ninety, Unlimited). "
                      + "Defaults to Unlimited. User Personal Access Tokens keep their original expiry.",
              defaultValue = "Unlimited")
          JWTTokenExpiry expiry,
      @Option(
              names = {"--skip-current"},
              description =
                  "Leave the tokens the configured key already signs unchanged, so a re-run during "
                      + "a key rotation keeps the tokens an earlier run gave.")
          boolean skipCurrent,
      @Option(
              names = {"--include-user-tokens"},
              description =
                  "Also regenerate active (non-expired) user Personal Access Tokens under the"
                      + " configured signing key, preserving each token's original expiry.")
          boolean includeUserTokens) {
    try {
      parseConfig();
      initializeCollectionRegistry();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();

      JWTTokenGenerator generator = JWTTokenGenerator.getInstance();
      generator.init(
          SecurityConfigurationManager.getCurrentAuthConfig(), config.getJwtTokenConfiguration());

      String keyMismatch = checkServerJwks(generator);
      if (keyMismatch != null) {
        System.err.println("Nothing was changed. " + keyMismatch);
        return EXIT_KEY_MISMATCH;
      }

      initOrganization();

      BotTokenRegenerator.Scope scope =
          skipCurrent ? BotTokenRegenerator.Scope.STALE : BotTokenRegenerator.Scope.ALL;
      List<BotTokenRegenerator.BotResult> results =
          new BotTokenRegenerator(secretsManager).regenerateAll(expiry, scope);
      List<List<String>> rows =
          results.stream()
              .map(r -> Arrays.asList(r.botName(), r.outcome().name(), r.detail()))
              .toList();
      printToAsciiTable(Arrays.asList("Bot", "Outcome", "Details"), rows, "No bots found");
      boolean botFailed =
          results.stream().anyMatch(r -> r.outcome() == BotTokenRegenerator.Outcome.FAILED);

      boolean userTokenFailed = includeUserTokens && regenerateUserPersonalAccessTokens(scope);

      int pipelineExit = 0;
      if (Boolean.FALSE.equals(config.getPipelineServiceClientConfiguration().getEnabled())) {
        LOG.info("Pipeline service client is disabled, pipelines were not redeployed");
      } else {
        pipelineExit =
            runPipelineDeployment(DEFAULT_CHUNK_SIZE, DEFAULT_SECONDS_PER_PIPELINE, true);
      }
      return botFailed || userTokenFailed || pipelineExit != 0 ? 1 : 0;
    } catch (Exception e) {
      LOG.error("Failed to regenerate bot tokens due to ", e);
      return 1;
    }
  }

  private boolean regenerateUserPersonalAccessTokens(BotTokenRegenerator.Scope scope) {
    TokenRepository tokenRepository =
        Entity.getTokenRepository() != null ? Entity.getTokenRepository() : new TokenRepository();
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    List<PersonalAccessTokenRegenerator.TokenResult> results =
        new PersonalAccessTokenRegenerator(tokenRepository, userRepository).regenerateAll(scope);
    List<List<String>> rows =
        results.stream()
            .map(r -> Arrays.asList(r.userName(), r.tokenName(), r.outcome().name(), r.detail()))
            .toList();
    printToAsciiTable(
        Arrays.asList("User", "Token", "Outcome", "Details"),
        rows,
        "No user personal access tokens found");
    return results.stream()
        .anyMatch(r -> r.outcome() == PersonalAccessTokenRegenerator.Outcome.FAILED);
  }

  /** Returns why the servers' JWKS does not match the configured key, or null when it does. */
  private String checkServerJwks(JWTTokenGenerator generator) {
    String serverUrl = getServerApiUrl();
    if (serverUrl == null) {
      return "pipelineServiceClientConfiguration.metadataApiEndpoint is not set, so the "
          + "servers' signing key cannot be checked.";
    }
    String jwksUrl = serverUrl + "v1/system/config/jwks";
    try {
      HttpResponse<String> response =
          HttpClient.newBuilder()
              .connectTimeout(DEPLOY_CONNECT_TIMEOUT)
              .build()
              .send(
                  HttpRequest.newBuilder(URI.create(jwksUrl))
                      .timeout(DEPLOY_CONNECT_TIMEOUT)
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        return "GET " + jwksUrl + " answered " + response.statusCode() + ".";
      }
      if (!jwksListsKey(response.body(), generator.getKid(), generator.getSigningPublicKey())) {
        return "The JWKS at "
            + jwksUrl
            + " does not list keyId '"
            + generator.getKid()
            + "' with this configuration's public key. Configure this host with the key the "
            + "servers run.";
      }
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "Interrupted while reading " + jwksUrl + ".";
    } catch (Exception e) {
      return "Could not read " + jwksUrl + ": " + e.getMessage();
    }
  }

  /** Matches both RSA (n/e) and RFC 9964 AKP ML-DSA (alg/pub) JWKS entries. */
  static boolean jwksListsKey(String jwksJson, String kid, PublicKey key) {
    boolean matched = false;
    for (JsonNode jwk : JsonUtils.readTree(jwksJson).path("keys")) {
      if (JwtSigningKey.jwksEntryMatches(jwk, kid, key)) {
        matched = true;
        break;
      }
    }
    return matched;
  }

  @Command(
      name = "cleanup-flowable-history",
      description =
          "Cleans up old workflow deployments and history. "
              + "For Periodic Batch workflows: cleans up both deployments and history. "
              + "For Event Based workflows: cleans up only history. "
              + "By default, runs in dry-run mode to only analyze what would be cleaned.")
  public Integer cleanupFlowableHistory(
      @Option(
              names = {"--delete"},
              defaultValue = "false",
              description =
                  "Actually perform the cleanup. Without this flag, the command only analyzes what would be cleaned (dry-run mode).")
          boolean delete,
      @Option(
              names = {"--runtime-batch-size"},
              defaultValue = "1000",
              description = "Batch size for runtime instance cleanup.")
          int runtimeBatchSize,
      @Option(
              names = {"--history-batch-size"},
              defaultValue = "1000",
              description = "Batch size for history instance cleanup.")
          int historyBatchSize) {
    try {
      boolean dryRun = !delete;
      LOG.info("Running Flowable workflow cleanup. Dry run: {}", dryRun);

      parseConfig();
      initializeCollectionRegistry();
      SettingsCache.initializeWithoutDeploymentSettings(config);
      initializeSecurityConfig();
      WorkflowHandler.initialize(config);

      WorkflowHandler workflowHandler = WorkflowHandler.getInstance();
      FlowableCleanup cleanup = new FlowableCleanup(workflowHandler, dryRun);
      FlowableCleanup.FlowableCleanupResult result =
          cleanup.performCleanup(historyBatchSize, runtimeBatchSize);

      if (dryRun && !result.getCleanedWorkflows().isEmpty()) {
        LOG.info("Dry run completed. To actually perform the cleanup, run with --delete");
        return 1;
      }

      LOG.info("Flowable cleanup completed successfully.");
      return 0;
    } catch (Exception e) {
      LOG.error("Failed to cleanup Flowable history due to ", e);
      return 1;
    }
  }

  private void analyzeEntityTable(String entity) {
    try {
      EntityRepository<? extends EntityInterface<?>> repository =
          Entity.getEntityRepository(entity);
      LOG.info("Analyzing table for [{}] Entity", entity);
      repository.getDao().analyzeTable();
    } catch (EntityNotFoundException e) {
      LOG.debug("No repository for [{}] Entity", entity);
    }
  }

  private void deployPipelinesViaAPI(
      List<IngestionPipeline> pipelines,
      List<List<String>> pipelineStatuses,
      int chunkSize,
      int secondsPerPipeline) {
    try {
      // Get ingestion-bot JWT token
      String jwtToken = getIngestionBotToken();
      if (jwtToken == null) {
        throw new RuntimeException("Failed to retrieve ingestion-bot JWT token");
      }

      // Get server API URL from config
      String serverUrl = getServerApiUrl();
      if (serverUrl == null) {
        throw new RuntimeException("SERVER_HOST_API_URL not configured");
      }
      LOG.info("Deploying pipelines to server URL: {}", serverUrl);

      HttpClient client = HttpClient.newBuilder().connectTimeout(DEPLOY_CONNECT_TIMEOUT).build();
      Duration chunkTimeout = deployChunkTimeout(chunkSize, secondsPerPipeline);
      DeployRequest deployRequest = new DeployRequest(client, jwtToken, serverUrl, chunkTimeout);

      int totalPipelines = pipelines.size();
      LOG.info(
          "Deploying {} pipelines via bulk API calls in chunks of {} with a {}s deadline per chunk",
          totalPipelines,
          chunkSize,
          chunkTimeout.toSeconds());

      List<List<IngestionPipeline>> pipelineChunks = chunkList(pipelines, chunkSize);

      for (int chunkIndex = 0; chunkIndex < pipelineChunks.size(); chunkIndex++) {
        List<IngestionPipeline> chunk = pipelineChunks.get(chunkIndex);
        LOG.info(
            "Processing chunk {} of {} (pipelines {}-{})",
            chunkIndex + 1,
            pipelineChunks.size(),
            chunkIndex * chunkSize + 1,
            Math.min((chunkIndex + 1) * chunkSize, totalPipelines));

        deployPipelineChunk(deployRequest, chunk, pipelineStatuses);
      }

      LOG.info("Completed bulk deployment of {} pipelines", totalPipelines);
    } catch (Exception e) {
      LOG.error("Failed to deploy pipelines via API", e);
      recordChunkStatus(pipelines, pipelineStatuses, STATUS_FAILED + " - " + e.getMessage());
    }
  }

  static void deployPipelineChunk(
      final DeployRequest deployRequest,
      final List<IngestionPipeline> pipelineChunk,
      final List<List<String>> pipelineStatuses) {
    final String serverUrl = deployRequest.serverUrl();
    try {
      List<UUID> pipelineIds =
          pipelineChunk.stream().map(IngestionPipeline::getId).collect(Collectors.toList());

      String jsonBody = JsonUtils.pojoToJson(pipelineIds);
      String normalizedServerUrl =
          serverUrl != null && serverUrl.endsWith("/")
              ? serverUrl.substring(0, serverUrl.length() - 1)
              : serverUrl;

      HttpRequest request =
          HttpRequest.newBuilder()
              .uri(URI.create(normalizedServerUrl + COLLECTION_PATH + "bulk/deploy"))
              .header("Authorization", "Bearer " + deployRequest.jwtToken())
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
              .timeout(deployRequest.chunkTimeout())
              .build();

      HttpResponse<String> response =
          deployRequest.client().send(request, HttpResponse.BodyHandlers.ofString());

      if (response.statusCode() == 200) {
        LOG.debug("Chunk deployment completed successfully");
        updatePipelineStatuses(pipelineChunk, response.body(), pipelineStatuses);
      } else {
        LOG.error(
            "Chunk deployment failed with status: {} - {}", response.statusCode(), response.body());
        recordChunkStatus(
            pipelineChunk, pipelineStatuses, STATUS_FAILED + " - HTTP " + response.statusCode());
      }
    } catch (Exception e) {
      LOG.error("Failed to deploy pipeline chunk", e);
      recordChunkStatus(pipelineChunk, pipelineStatuses, STATUS_FAILED + " - " + e);
    }
  }

  /**
   * The bulk deploy endpoint registers each pipeline in a chunk sequentially, so the request
   * deadline has to grow with the chunk size. A fixed deadline silently becomes too short as a
   * catalog grows, and reports a timeout on deployments that are still progressing server side.
   */
  static Duration deployChunkTimeout(final int chunkSize, final int secondsPerPipeline) {
    final Duration budgeted = Duration.ofSeconds((long) chunkSize * secondsPerPipeline);
    Duration timeout = MIN_DEPLOY_CHUNK_TIMEOUT;
    if (budgeted.compareTo(MIN_DEPLOY_CHUNK_TIMEOUT) > 0) {
      timeout = budgeted;
    }
    return timeout;
  }

  // A pipeline that never deployed has nothing running with the old token to repair
  static List<IngestionPipeline> keepDeployed(final List<IngestionPipeline> pipelines) {
    return pipelines.stream().filter(p -> Boolean.TRUE.equals(p.getDeployed())).toList();
  }

  // Report pipelines of soft-deleted services as skipped rather than failing the whole run
  static List<IngestionPipeline> skipPipelinesOfDeletedServices(
      final List<IngestionPipeline> pipelines, final List<List<String>> pipelineStatuses) {
    final var byServiceDeleted =
        pipelines.stream()
            .collect(Collectors.partitioningBy(OpenMetadataOperations::isServiceDeleted));
    byServiceDeleted
        .get(true)
        .forEach(
            pipeline ->
                pipelineStatuses.add(pipelineStatusRow(pipeline, STATUS_SKIPPED_DELETED_SERVICE)));
    return byServiceDeleted.get(false);
  }

  private static boolean isServiceDeleted(final IngestionPipeline pipeline) {
    return pipeline.getService() instanceof EntityReference service
        && Boolean.TRUE.equals(service.getDeleted());
  }

  static boolean hasDeployFailures(final List<List<String>> pipelineStatuses) {
    return pipelineStatuses.stream().anyMatch(OpenMetadataOperations::isDeployFailure);
  }

  private static boolean isDeployFailure(final List<String> row) {
    final String status = row.get(STATUS_COLUMN_INDEX);
    return !STATUS_DEPLOYED.equals(status) && !STATUS_SKIPPED_DELETED_SERVICE.equals(status);
  }

  record DeployRequest(
      HttpClient client, String jwtToken, String serverUrl, Duration chunkTimeout) {}

  private <T> List<List<T>> chunkList(List<T> list, int chunkSize) {
    if (chunkSize < 1) {
      throw new IllegalArgumentException("chunkSize must be at least 1, got " + chunkSize);
    }
    List<List<T>> chunks = new ArrayList<>();
    for (int i = 0; i < list.size(); i += chunkSize) {
      int end = Math.min(list.size(), i + chunkSize);
      chunks.add(list.subList(i, end));
    }
    return chunks;
  }

  private String getIngestionBotToken() {
    try {
      // Use the same pattern as OpenMetadataConnectionBuilder
      BotRepository botRepository = (BotRepository) Entity.getEntityRepository(Entity.BOT);
      UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);

      // First get the bot entity
      Bot bot =
          botRepository.getByName(null, Entity.INGESTION_BOT_NAME, new EntityUtil.Fields(Set.of()));
      if (bot == null || bot.getBotUser() == null) {
        LOG.error("Ingestion bot not found or bot has no associated user");
        return null;
      }

      // Get the bot user with authentication mechanism
      User botUser =
          userRepository.getByName(
              null,
              bot.getBotUser().getFullyQualifiedName(),
              new EntityUtil.Fields(Set.of("authenticationMechanism")));

      if (botUser == null || botUser.getAuthenticationMechanism() == null) {
        LOG.error("Bot user not found or missing authentication mechanism");
        return null;
      }

      if (botUser.getAuthenticationMechanism().getAuthType()
          != AuthenticationMechanism.AuthType.JWT) {
        LOG.error("Bot user does not have JWT authentication mechanism");
        return null;
      }
      return BotTokenRegenerator.readToken(secretsManager, botUser.getAuthenticationMechanism());
    } catch (Exception e) {
      LOG.error("Failed to retrieve ingestion-bot token", e);
      return null;
    }
  }

  private String getServerApiUrl() {
    if (config.getPipelineServiceClientConfiguration() != null
        && config.getPipelineServiceClientConfiguration().getMetadataApiEndpoint() != null) {
      String serverUrl = config.getPipelineServiceClientConfiguration().getMetadataApiEndpoint();
      return serverUrl.endsWith("/") ? serverUrl : serverUrl + "/";
    }
    return null;
  }

  static void updatePipelineStatuses(
      final List<IngestionPipeline> pipelines,
      final String responseBody,
      final List<List<String>> pipelineStatuses) {
    try {
      final List<PipelineServiceClientResponse> responses =
          JsonUtils.readValue(
              responseBody, new TypeReference<List<PipelineServiceClientResponse>>() {});
      if (responses == null) {
        recordChunkStatus(pipelines, pipelineStatuses, STATUS_FAILED);
      } else {
        logDeployResponses(pipelines, responses);
        for (int i = 0; i < pipelines.size(); i++) {
          final PipelineServiceClientResponse response =
              i < responses.size() ? responses.get(i) : null;
          pipelineStatuses.add(pipelineStatusRow(pipelines.get(i), formatDeployStatus(response)));
        }
      }
    } catch (Exception e) {
      LOG.warn("Failed to parse bulk deploy response, using default status", e);
      recordChunkStatus(pipelines, pipelineStatuses, STATUS_FAILED);
    }
  }

  private static void logDeployResponses(
      final List<IngestionPipeline> pipelines,
      final List<PipelineServiceClientResponse> responses) {
    LOG.info("Received {} deployment responses", responses.size());
    for (int i = 0; i < responses.size(); i++) {
      final PipelineServiceClientResponse response = responses.get(i);
      final String pipelineName = i < pipelines.size() ? pipelines.get(i).getName() : "unknown";
      if (response == null) {
        LOG.info("Pipeline {}: response=null", pipelineName);
      } else {
        LOG.info(
            "Pipeline {}: code={}, platform={}, reason={}",
            pipelineName,
            response.getCode(),
            response.getPlatform(),
            response.getReason() != null ? response.getReason() : "N/A");
      }
    }
  }

  private static String formatDeployStatus(final PipelineServiceClientResponse response) {
    final String status;
    if (response == null) {
      status = STATUS_NO_RESPONSE;
    } else {
      final Integer code = response.getCode();
      if (code == null) {
        status = STATUS_UNKNOWN;
      } else if (code == 200 || code == 201) {
        status = STATUS_DEPLOYED;
      } else {
        final String reason = response.getReason();
        status = STATUS_FAILED + " - " + code + (reason != null ? ": " + reason : "");
      }
    }
    return status;
  }

  private static void recordChunkStatus(
      final List<IngestionPipeline> pipelines,
      final List<List<String>> pipelineStatuses,
      final String status) {
    for (IngestionPipeline pipeline : pipelines) {
      pipelineStatuses.add(pipelineStatusRow(pipeline, status));
    }
  }

  private static List<String> pipelineStatusRow(
      final IngestionPipeline pipeline, final String status) {
    return Arrays.asList(
        pipeline.getName(),
        pipeline.getPipelineType().value(),
        pipeline.getService().getName(),
        status);
  }

  private OpenMetadataApplicationConfig loadApplicationConfig() throws Exception {
    ObjectMapper objectMapper = Jackson.newObjectMapper();
    objectMapper.registerSubtypes(
        AuditExcludeFilterFactory.class,
        AuditOnlyFilterFactory.class,
        SwitchableEventLayoutFactory.class,
        SwitchableAccessLayoutFactory.class);
    Validator validator = Validators.newValidator();
    YamlConfigurationFactory<OpenMetadataApplicationConfig> factory =
        new YamlConfigurationFactory<>(
            OpenMetadataApplicationConfig.class, validator, objectMapper, "dw");
    return factory.build(
        new SubstitutingSourceProvider(
            new RawConfigCapture(new FileConfigurationSourceProvider(), ConfigTemplateKind.SERVER),
            new EnvironmentVariableSubstitutor(false, true)),
        configFilePath);
  }

  private static Jdbi openRotationJdbi(DataSourceFactory dataSourceFactory) {
    DatabaseAuthenticationProviderFactory.get(dataSourceFactory.getUrl())
        .ifPresent(
            databaseAuthenticationProvider -> {
              String token =
                  databaseAuthenticationProvider.authenticate(
                      dataSourceFactory.getUrl(),
                      dataSourceFactory.getUser(),
                      dataSourceFactory.getPassword());
              dataSourceFactory.setPassword(token);
            });
    return JdbiUtils.createAndSetupJDBI(dataSourceFactory);
  }

  public void parseConfig() throws Exception {
    config = loadApplicationConfig();
    IndexMappingLoader.init(config.getElasticSearchConfiguration());
    Fernet.getInstance().setFernetKey(config);
    LlmConfigHolder.initialize(config.getLlmConfiguration());
    DataSourceFactory dataSourceFactory = config.getDataSourceFactory();
    if (dataSourceFactory == null) {
      throw new IllegalArgumentException("No database in config file");
    }
    nativeSQLScriptRootPath = config.getMigrationConfiguration().getNativePath();
    extensionSQLScriptRootPath = config.getMigrationConfiguration().getExtensionPath();

    jdbi = openRotationJdbi(dataSourceFactory);

    // Initialize the MigrationValidationClient, used in the Settings Repository
    MigrationValidationClient.initialize(jdbi.onDemand(MigrationDAO.class), config);
    // Init repos
    collectionDAO = createCollectionDAO(jdbi);
    Entity.setJdbi(jdbi);
    Entity.setCollectionDAO(collectionDAO);
    Entity.setEntityRelationshipRepository(new EntityRelationshipRepository(collectionDAO));
    Entity.setSystemRepository(new SystemRepository());
    ConfigSources.installLazily(() -> DeploymentConfig.capture(config));
    ConfigSources.loadPersistedModes(collectionDAO.systemDAO());

    searchRepository =
        SearchRepositoryFactory.createSearchRepository(
            config.getElasticSearchConfiguration(), config.getDataSourceFactory().getMaxSize());

    // Initialize secrets manager
    secretsManager =
        SecretsManagerFactory.createSecretsManager(
            config.getSecretsManagerConfiguration(), config.getClusterName());

    Entity.setSearchRepository(searchRepository);
    Entity.initializeRepositories(config, jdbi);
    ConnectionType connType = ConnectionType.from(config.getDataSourceFactory().getDriverClass());
    DatasourceConfig.initialize(connType.label);
    OpenMetadataApplicationConfigHolder.initialize(config);
  }

  /**
   * The DAO installed as {@code Entity}'s collection DAO. Distributions that extend {@link
   * CollectionDAO} override this, as {@code OpenMetadataApplication.getDao} does for the server, so
   * apps run by the CLI see the same DAO type they see in the server.
   */
  protected CollectionDAO createCollectionDAO(Jdbi jdbi) {
    return jdbi.onDemand(CollectionDAO.class);
  }

  // This was before handled via flyway's clean command.
  private void dropAllTables() {
    try (Handle handle = jdbi.open()) {
      ConnectionType connType = ConnectionType.from(config.getDataSourceFactory().getDriverClass());
      if (connType == ConnectionType.MYSQL) {
        handle.execute("SET FOREIGN_KEY_CHECKS = 0");
        handle
            .createQuery("SHOW TABLES")
            .mapTo(String.class)
            .list()
            .forEach(
                tableName -> {
                  try {
                    handle.execute("DROP TABLE IF EXISTS " + tableName);
                  } catch (Exception e) {
                    LOG.warn("Failed to drop table: {} ", tableName, e);
                  }
                });
        handle.execute("SET FOREIGN_KEY_CHECKS = 1");
      } else if (connType == ConnectionType.POSTGRES) {
        handle
            .createQuery(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")
            .mapTo(String.class)
            .list()
            .forEach(
                tableName -> {
                  try {
                    handle.execute("DROP TABLE IF EXISTS \"" + tableName + "\" CASCADE");
                  } catch (Exception e) {
                    LOG.warn("Failed to drop table: {}", tableName, e);
                  }
                });
      }
    }
  }

  private void promptUserForDelete() {
    LOG.info(
        """
                    You are about drop all the data in the database. ALL METADATA WILL BE DELETED.\s
                    This is not recommended for a Production setup or any deployment where you have collected\s
                    a lot of information from the users, such as descriptions, tags, etc.
                    """);
    String input = "";
    // Scanner on System.in should not be closed as it would close System.in entirely
    @SuppressWarnings("resource")
    Scanner scanner = new Scanner(System.in);
    while (!input.equals("DELETE")) {
      LOG.info("Enter QUIT to quit. If you still want to continue, please enter DELETE: ");
      input = scanner.next();
      if (input.equals("QUIT")) {
        LOG.info("Exiting without deleting data");
        System.exit(1);
      }
    }
  }

  private void validateAndRunSystemDataMigrations(boolean force) {
    ConnectionType connType = ConnectionType.from(config.getDataSourceFactory().getDriverClass());
    DatasourceConfig.initialize(connType.label);
    MigrationWorkflow workflow =
        new MigrationWorkflow(
            jdbi,
            nativeSQLScriptRootPath,
            connType,
            extensionSQLScriptRootPath,
            config.getMigrationConfiguration().getFlywayPath(),
            config,
            force);
    workflow.loadMigrations();
    workflow.printMigrationInfo();
    workflow.runMigrationWorkflows(true);
  }

  private void initOrganization() {
    LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
    ch.qos.logback.classic.Logger rootLogger =
        loggerContext.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    Level originalLevel = rootLogger.getLevel();
    TeamRepository teamRepository = (TeamRepository) Entity.getEntityRepository(Entity.TEAM);
    try {
      teamRepository.getByName(null, ORGANIZATION_NAME, EntityUtil.Fields.EMPTY_FIELDS);
    } catch (EntityNotFoundException e) {
      try {
        PolicyRepository policyRepository =
            (PolicyRepository) Entity.getEntityRepository(Entity.POLICY);
        policyRepository.initSeedDataFromResources();
        RoleRepository roleRepository = (RoleRepository) Entity.getEntityRepository(Entity.ROLE);
        List<Role> roles = roleRepository.getEntitiesFromSeedData();
        for (Role role : roles) {
          role.setFullyQualifiedName(role.getName());
          List<EntityReference> policies = role.getPolicies();
          for (EntityReference policy : policies) {
            EntityReference ref =
                Entity.getEntityReferenceByName(
                    Entity.POLICY, policy.getName(), Include.NON_DELETED);
            policy.setId(ref.getId());
          }
          roleRepository.initializeEntity(role);
        }
      } catch (Exception ex) {
        LOG.error("Failed to initialize organization due to ", ex);
        throw new RuntimeException(ex);
      } finally {
        rootLogger.setLevel(originalLevel);
      }
    }
    teamRepository.initOrganization();
  }

  public static void printToAsciiTable(
      List<String> columns, List<List<String>> rows, String emptyText) {
    LOG.info(new AsciiTable(columns, rows, true, "", emptyText).render());
  }

  private void performServiceHierarchyCleanup(boolean dryRun) {
    ServiceHierarchyCleanup hierarchyCleanup = new ServiceHierarchyCleanup(collectionDAO, dryRun);
    ServiceHierarchyCleanup.HierarchyCleanupResult result =
        hierarchyCleanup.performHierarchyCleanup();
    hierarchyCleanup.printCleanupResults(result);
  }

  private void printChangeLog() {
    MigrationDAO migrationDAO = jdbi.onDemand(MigrationDAO.class);
    List<MigrationDAO.ServerChangeLog> serverChangeLogs =
        migrationDAO.listMetricsFromDBMigrations();
    Set<String> columns = new LinkedHashSet<>(Set.of("version", "installedOn"));
    List<List<String>> rows = new ArrayList<>();
    try {
      for (MigrationDAO.ServerChangeLog serverChangeLog : serverChangeLogs) {
        List<String> row = new ArrayList<>();
        if (serverChangeLog.getMetrics() != null) {
          JsonNode metricsJson = new ObjectMapper().readTree(serverChangeLog.getMetrics());
          metricsJson.fieldNames().forEachRemaining(columns::add);
          row.add(serverChangeLog.getVersion());
          row.add(serverChangeLog.getInstalledOn());
          metricsJson.fields().forEachRemaining(entry -> row.add(entry.getValue().toString()));
          rows.add(row);
        }
      }
    } catch (Exception e) {
      LOG.warn("Failed to generate migration metrics due to", e);
    }
    printToAsciiTable(columns.stream().toList(), rows, "No Server Change log found");
  }

  private String getInstanceUrlFromSettings() {
    try {
      SystemRepository systemRepository = Entity.getSystemRepository();
      if (systemRepository != null) {
        Settings settings = systemRepository.getOMBaseUrlConfigInternal();
        if (settings != null && settings.getConfigValue() != null) {
          OpenMetadataBaseUrlConfiguration urlConfig =
              (OpenMetadataBaseUrlConfiguration) settings.getConfigValue();
          if (urlConfig != null && urlConfig.getOpenMetadataUrl() != null) {
            return urlConfig.getOpenMetadataUrl();
          }
        }
      }
    } catch (Exception e) {
      LOG.debug("Could not get instance URL from SystemSettings", e);
    }
    return "http://localhost:8585";
  }

  public static void main(String... args) {
    LOG.info(printOpenMetadataText());
    int exitCode =
        new CommandLine(new org.openmetadata.service.util.OpenMetadataOperations()).execute(args);
    System.exit(exitCode);
  }
}
