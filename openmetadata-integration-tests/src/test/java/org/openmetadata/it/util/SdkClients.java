package org.openmetadata.it.util;

import java.util.function.Consumer;
import java.util.function.Supplier;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bench.ApiLatencyRecorder;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.fluent.AIApplications;
import org.openmetadata.sdk.fluent.Announcements;
import org.openmetadata.sdk.fluent.Apps;
import org.openmetadata.sdk.fluent.Charts;
import org.openmetadata.sdk.fluent.Classifications;
import org.openmetadata.sdk.fluent.Containers;
import org.openmetadata.sdk.fluent.DashboardDataModels;
import org.openmetadata.sdk.fluent.DashboardServices;
import org.openmetadata.sdk.fluent.Dashboards;
import org.openmetadata.sdk.fluent.DataProducts;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.fluent.Directories;
import org.openmetadata.sdk.fluent.Domains;
import org.openmetadata.sdk.fluent.Files;
import org.openmetadata.sdk.fluent.Glossaries;
import org.openmetadata.sdk.fluent.GlossaryTerms;
import org.openmetadata.sdk.fluent.MessagingServices;
import org.openmetadata.sdk.fluent.Metrics;
import org.openmetadata.sdk.fluent.MlModelServices;
import org.openmetadata.sdk.fluent.MlModels;
import org.openmetadata.sdk.fluent.Personas;
import org.openmetadata.sdk.fluent.PipelineServices;
import org.openmetadata.sdk.fluent.Pipelines;
import org.openmetadata.sdk.fluent.Queries;
import org.openmetadata.sdk.fluent.Roles;
import org.openmetadata.sdk.fluent.SearchIndexes;
import org.openmetadata.sdk.fluent.Spreadsheets;
import org.openmetadata.sdk.fluent.StorageServices;
import org.openmetadata.sdk.fluent.StoredProcedures;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.fluent.Tags;
import org.openmetadata.sdk.fluent.TaskFormSchemas;
import org.openmetadata.sdk.fluent.Tasks;
import org.openmetadata.sdk.fluent.Teams;
import org.openmetadata.sdk.fluent.TestCases;
import org.openmetadata.sdk.fluent.Topics;
import org.openmetadata.sdk.fluent.Usage;
import org.openmetadata.sdk.fluent.Users;
import org.openmetadata.sdk.fluent.Worksheets;

public class SdkClients {
  private static final long INTEGRATION_TEST_TOKEN_TTL_SECONDS = 86400;
  private static final long CACHED_CLIENT_MAX_AGE_MILLIS = 15 * 60 * 1000;

  // Mutable so UI test harnesses (containerized server, ephemeral port) can override at
  // runtime via overrideBaseUrl(...) — that path also flushes the cached per-role clients.
  //
  // OM_URL is read here, not just by UiTestServer, because a test that talks to the server
  // directly (HttpClient + getServerUrl()) rather than through a harness has nothing to trigger
  // overrideBaseUrl. In external mode that left BASE_URL on localhost until some *other* class
  // happened to boot the harness first, so the suite passed or failed on test order:
  // HighlightFieldSaveValidationIT died with ConnectException in 0.006s whenever it sorted early.
  private static volatile String BASE_URL = resolveBaseUrl(lookup("IT_BASE_URL"), lookup("OM_URL"));

  /** Package-private and pure so {@link SdkClientsBaseUrlTest} can pin the /api convention. */
  static String resolveBaseUrl(final String itBaseUrl, final String omUrl) {
    if (itBaseUrl != null) {
      return stripTrailingSlash(itBaseUrl);
    }
    // External mode's signal, exported alongside OM_ADMIN_TOKEN by the CI login script.
    //
    // OM_URL is the bare host; BASE_URL carries the /api suffix. Both other producers append it —
    // TestSuiteBootstrap sets IT_BASE_URL to "http://localhost:<port>/api" and ExternalServer
    // builds OM_URL + "/api" — because the server's rootPath is /api/* in every config. Seeding
    // OM_URL verbatim reached the right host but sent /v1/... to the UI, which answers any
    // unmatched route with index.html, so callers died on `Unexpected character ('<')`.
    return omUrl != null ? stripTrailingSlash(omUrl) + "/api" : "http://localhost:8585";
  }

  private static String stripTrailingSlash(final String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  /** Env first, then system property — the order {@code OssTestServer} uses for the same names. */
  private static String lookup(final String name) {
    final String env = System.getenv(name);
    if (env != null && !env.isBlank()) {
      return env;
    }
    final String prop = System.getProperty(name);
    return (prop != null && !prop.isBlank()) ? prop : null;
  }

  // When an admin token is supplied out-of-band (external mode's OM_ADMIN_TOKEN, or the
  // containerized TokenRefresher), adminClient() must keep using THAT token and never self-mint a
  // replacement with the harness key — an external cluster doesn't trust the harness keyId and
  // would reject the minted token with SigningKeyNotFoundException once the 15-min cache expired.
  //
  // Seeded from OM_ADMIN_TOKEN at init for the same reason BASE_URL is seeded from OM_URL: a test
  // that calls getAdminToken() directly, rather than through a harness that would have called
  // overrideAdminToken(), otherwise self-mints a harness-signed JWT the deployed cluster does not
  // trust. Latent until now — the requests were not reaching the API to be authenticated.
  private static volatile String OVERRIDDEN_ADMIN_TOKEN = lookup("OM_ADMIN_TOKEN");

  public static String baseUrl() {
    return BASE_URL;
  }

  // Cached clients to avoid creating new HTTP connections for each test
  private static volatile CachedClient ADMIN_CLIENT;
  private static volatile CachedClient TEST_USER_CLIENT;
  private static volatile CachedClient BOT_CLIENT;
  private static volatile CachedClient DATA_STEWARD_CLIENT;
  private static volatile CachedClient DATA_CONSUMER_CLIENT;
  private static volatile CachedClient USER1_CLIENT;
  private static volatile CachedClient USER2_CLIENT;
  private static volatile CachedClient USER3_CLIENT;

  private static final class CachedClient {
    private final OpenMetadataClient client;
    private final long createdAtMillis;

    private CachedClient(OpenMetadataClient client, long createdAtMillis) {
      this.client = client;
      this.createdAtMillis = createdAtMillis;
    }

    private boolean isExpired(long nowMillis) {
      return nowMillis - createdAtMillis >= CACHED_CLIENT_MAX_AGE_MILLIS;
    }
  }

  public static OpenMetadataClient adminClient() {
    // An explicitly supplied token (external operator token / refresher) pins the admin client:
    // keep using it verbatim, never self-mint a harness-signed replacement on cache expiry.
    final String overridden = OVERRIDDEN_ADMIN_TOKEN;
    if (overridden != null) {
      CachedClient cached = ADMIN_CLIENT;
      if (cached == null) {
        synchronized (SdkClients.class) {
          if (ADMIN_CLIENT == null) {
            ADMIN_CLIENT =
                new CachedClient(buildAdminClientWithToken(overridden), System.currentTimeMillis());
          }
          cached = ADMIN_CLIENT;
        }
      }
      return cached.client;
    }
    CachedClient cached = ADMIN_CLIENT;
    long nowMillis = System.currentTimeMillis();
    if (cached == null || cached.isExpired(nowMillis)) {
      synchronized (SdkClients.class) {
        cached = ADMIN_CLIENT;
        if (cached == null || cached.isExpired(nowMillis)) {
          ADMIN_CLIENT =
              new CachedClient(
                  createClient(
                      "admin@open-metadata.org", "admin@open-metadata.org", new String[] {"admin"}),
                  nowMillis);
        }
      }
    }
    return ADMIN_CLIENT.client;
  }

  public static OpenMetadataClient testUserClient() {
    TEST_USER_CLIENT =
        getOrRefreshClient(
            () -> TEST_USER_CLIENT,
            cachedClient -> TEST_USER_CLIENT = cachedClient,
            () ->
                createClient("test@open-metadata.org", "test@open-metadata.org", new String[] {}));

    return TEST_USER_CLIENT.client;
  }

  public static OpenMetadataClient botClient() {
    BOT_CLIENT =
        getOrRefreshClient(
            () -> BOT_CLIENT,
            cachedClient -> BOT_CLIENT = cachedClient,
            () ->
                createClient(
                    "ingestion-bot@open-metadata.org",
                    "ingestion-bot@open-metadata.org",
                    new String[] {"bot"}));

    return BOT_CLIENT.client;
  }

  public static OpenMetadataClient ingestionBotClient() {
    return botClient();
  }

  public static OpenMetadataClient dataStewardClient() {
    DATA_STEWARD_CLIENT =
        getOrRefreshClient(
            () -> DATA_STEWARD_CLIENT,
            cachedClient -> DATA_STEWARD_CLIENT = cachedClient,
            () ->
                createClient(
                    "data-steward@open-metadata.org",
                    "data-steward@open-metadata.org",
                    new String[] {"DataSteward"}));

    return DATA_STEWARD_CLIENT.client;
  }

  public static OpenMetadataClient dataConsumerClient() {
    DATA_CONSUMER_CLIENT =
        getOrRefreshClient(
            () -> DATA_CONSUMER_CLIENT,
            cachedClient -> DATA_CONSUMER_CLIENT = cachedClient,
            () ->
                createClient(
                    "data-consumer@open-metadata.org",
                    "data-consumer@open-metadata.org",
                    new String[] {"DataConsumer"}));

    return DATA_CONSUMER_CLIENT.client;
  }

  public static OpenMetadataClient user1Client() {
    USER1_CLIENT =
        getOrRefreshClient(
            () -> USER1_CLIENT,
            cachedClient -> USER1_CLIENT = cachedClient,
            () ->
                createClient(
                    "shared_user1@test.openmetadata.org",
                    "shared_user1@test.openmetadata.org",
                    new String[] {}));

    return USER1_CLIENT.client;
  }

  public static OpenMetadataClient user2Client() {
    USER2_CLIENT =
        getOrRefreshClient(
            () -> USER2_CLIENT,
            cachedClient -> USER2_CLIENT = cachedClient,
            () ->
                createClient(
                    "shared_user2@test.openmetadata.org",
                    "shared_user2@test.openmetadata.org",
                    new String[] {}));

    return USER2_CLIENT.client;
  }

  public static OpenMetadataClient user3Client() {
    USER3_CLIENT =
        getOrRefreshClient(
            () -> USER3_CLIENT,
            cachedClient -> USER3_CLIENT = cachedClient,
            () ->
                createClient(
                    "shared_user3@test.openmetadata.org",
                    "shared_user3@test.openmetadata.org",
                    new String[] {}));

    return USER3_CLIENT.client;
  }

  private static CachedClient getOrRefreshClient(
      Supplier<CachedClient> fieldReader,
      Consumer<CachedClient> fieldWriter,
      Supplier<OpenMetadataClient> clientSupplier) {
    long nowMillis = System.currentTimeMillis();
    CachedClient cachedClient = fieldReader.get();
    if (cachedClient == null || cachedClient.isExpired(nowMillis)) {
      synchronized (SdkClients.class) {
        cachedClient = fieldReader.get();
        if (cachedClient == null || cachedClient.isExpired(nowMillis)) {
          cachedClient = new CachedClient(clientSupplier.get(), nowMillis);
          fieldWriter.accept(cachedClient);
        }
      }
    }

    return cachedClient;
  }

  /**
   * Create a new client for a specific user. Note: For standard users (admin, test, bot, etc.),
   * prefer using the cached methods like adminClient(), testUserClient(), etc. to avoid
   * creating too many HTTP connections during parallel test execution.
   */
  public static OpenMetadataClient createClient(String subject, String email, String[] roles) {
    String token =
        JwtAuthProvider.tokenFor(subject, email, roles, INTEGRATION_TEST_TOKEN_TTL_SECONDS);
    OpenMetadataConfig cfg =
        ApiLatencyRecorder.instrument(OpenMetadataConfig.builder())
            .serverUrl(BASE_URL)
            .accessToken(token)
            .header("X-Auth-Params-Email", email)
            .headerProvider(TestRequestScope::currentHeaders)
            .readTimeout(300000)
            .writeTimeout(300000)
            .build();
    OpenMetadataClient client = new OpenMetadataClient(cfg);
    // Set default client for fluent APIs used in factories (only for admin)
    if (email.equals("admin@open-metadata.org")) {
      initializeFluentAPIs(client);
    }
    return client;
  }

  /**
   * Wire the supplied client as the default for all fluent API classes (Tables.create()...,
   * Glossaries.create()..., etc.). Use this from external-mode tests where the client comes
   * from a JWT obtained out-of-band, not from the embedded JwtAuthProvider.
   */
  public static void useFluentApis(OpenMetadataClient client) {
    initializeFluentAPIs(client);
  }

  /**
   * Point all subsequent {@link #adminClient()} (and other per-role) calls at the given URL,
   * flushing the cached clients so existing references rebuild against the new endpoint.
   *
   * <p>Used by UI test harnesses where the server runs on an ephemeral testcontainers port
   * not knowable at JVM start. Safe to call repeatedly.
   */
  public static synchronized void overrideBaseUrl(String url) {
    BASE_URL = url;
    flushCachedClients();
  }

  /**
   * Replace the cached admin client with one that uses the given access token. Subsequent
   * {@link #adminClient()} calls return a freshly built client carrying the new token.
   *
   * <p>Used by the UI suite's {@code TokenRefresher} so factories never see an expired
   * admin token after a long-running run. Other per-role caches are also flushed so the
   * next refresh of those rebuilds against current state.
   */
  public static synchronized void overrideAdminToken(String accessToken) {
    OVERRIDDEN_ADMIN_TOKEN = accessToken;
    ADMIN_CLIENT =
        new CachedClient(buildAdminClientWithToken(accessToken), System.currentTimeMillis());
    TEST_USER_CLIENT = null;
    BOT_CLIENT = null;
    DATA_STEWARD_CLIENT = null;
    DATA_CONSUMER_CLIENT = null;
    USER1_CLIENT = null;
    USER2_CLIENT = null;
    USER3_CLIENT = null;
  }

  /**
   * Whether an admin token has been supplied out-of-band (external operator token, or a
   * refresher's re-login). When true, {@link #adminClient()} is the single source of truth for
   * the current token and is rebuilt on every {@link #overrideAdminToken(String)} — callers must
   * fetch it fresh rather than capturing a client reference that goes stale on the next refresh.
   */
  public static boolean hasAdminOverride() {
    return OVERRIDDEN_ADMIN_TOKEN != null;
  }

  private static OpenMetadataClient buildAdminClientWithToken(String accessToken) {
    OpenMetadataConfig cfg =
        ApiLatencyRecorder.instrument(OpenMetadataConfig.builder())
            .serverUrl(BASE_URL)
            .accessToken(accessToken)
            .header("X-Auth-Params-Email", "admin@open-metadata.org")
            .headerProvider(TestRequestScope::currentHeaders)
            .readTimeout(300000)
            .writeTimeout(300000)
            .build();
    OpenMetadataClient client = new OpenMetadataClient(cfg);
    initializeFluentAPIs(client);
    return client;
  }

  private static void flushCachedClients() {
    ADMIN_CLIENT = null;
    TEST_USER_CLIENT = null;
    BOT_CLIENT = null;
    DATA_STEWARD_CLIENT = null;
    DATA_CONSUMER_CLIENT = null;
    USER1_CLIENT = null;
    USER2_CLIENT = null;
    USER3_CLIENT = null;
  }

  /**
   * Initialize all fluent API classes with the default client.
   * This allows using static methods like Tables.find(id).fetch()
   */
  private static void initializeFluentAPIs(OpenMetadataClient client) {
    // AI
    AIApplications.setDefaultClient(client);

    // Apps
    Apps.setDefaultClient(client);

    // Data Assets
    Charts.setDefaultClient(client);
    Containers.setDefaultClient(client);
    DashboardDataModels.setDefaultClient(client);
    Dashboards.setDefaultClient(client);
    Databases.setDefaultClient(client);
    DatabaseSchemas.setDefaultClient(client);
    Directories.setDefaultClient(client);
    Files.setDefaultClient(client);
    MlModels.setDefaultClient(client);
    Pipelines.setDefaultClient(client);
    Queries.setDefaultClient(client);
    SearchIndexes.setDefaultClient(client);
    Spreadsheets.setDefaultClient(client);
    StoredProcedures.setDefaultClient(client);
    Tables.setDefaultClient(client);
    Topics.setDefaultClient(client);
    Usage.setDefaultClient(client);
    Worksheets.setDefaultClient(client);

    // Services
    DashboardServices.setDefaultClient(client);
    DatabaseServices.setDefaultClient(client);
    MessagingServices.setDefaultClient(client);
    MlModelServices.setDefaultClient(client);
    PipelineServices.setDefaultClient(client);
    StorageServices.setDefaultClient(client);

    // Teams & Users
    Personas.setDefaultClient(client);
    Roles.setDefaultClient(client);
    Teams.setDefaultClient(client);
    Users.setDefaultClient(client);

    // Governance
    Classifications.setDefaultClient(client);
    DataProducts.setDefaultClient(client);
    Domains.setDefaultClient(client);
    Glossaries.setDefaultClient(client);
    GlossaryTerms.setDefaultClient(client);
    Metrics.setDefaultClient(client);
    Tags.setDefaultClient(client);
    Tasks.setDefaultClient(client);
    TaskFormSchemas.setDefaultClient(client);
    TestCases.setDefaultClient(client);

    // Feed
    Announcements.setDefaultClient(client);
  }

  /** Get the base server URL for direct HTTP calls */
  public static String getServerUrl() {
    return BASE_URL;
  }

  /** Get an admin JWT token for direct HTTP calls */
  public static String getAdminToken() {
    final String overriddenAdminToken = OVERRIDDEN_ADMIN_TOKEN;
    return overriddenAdminToken == null
        ? JwtAuthProvider.tokenFor(
            "admin@open-metadata.org",
            "admin@open-metadata.org",
            new String[] {"admin"},
            INTEGRATION_TEST_TOKEN_TTL_SECONDS)
        : overriddenAdminToken;
  }
}
