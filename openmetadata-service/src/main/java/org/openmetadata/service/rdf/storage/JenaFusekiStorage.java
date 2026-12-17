package org.openmetadata.service.rdf.storage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.google.common.base.Throwables;
import com.google.common.base.Utf8;
import io.micrometer.core.instrument.Metrics;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.jena.atlas.web.HttpException;
import org.apache.jena.query.ParameterizedSparqlString;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.ResultSet;
import org.apache.jena.query.ResultSetFormatter;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdfconnection.RDFConnection;
import org.apache.jena.rdfconnection.RDFConnectionFuseki;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.sparql.engine.http.QueryExceptionHTTP;
import org.apache.jena.sparql.exec.http.QueryExecutionHTTP;
import org.apache.jena.update.UpdateFactory;
import org.apache.jena.update.UpdateRequest;
import org.apache.jena.web.HttpSC;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.monitoring.OntologyMetrics;
import org.openmetadata.service.rdf.KnowledgeGraphAccess;
import org.openmetadata.service.rdf.RdfGraphSerializer;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfSerializationFormat;
import org.openmetadata.service.rdf.RdfWriteMode;
import org.openmetadata.service.rdf.UnsupportedRdfSerializationException;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.listaccess.PushdownPlan;

/**
 * Apache Jena Fuseki implementation of RDF storage.
 * Connects to a remote Fuseki server for stateless RDF operations.
 */
@Slf4j
public class JenaFusekiStorage implements RdfStorageInterface {

  static final String KNOWLEDGE_GRAPH = "https://open-metadata.org/graph/knowledge";
  private static final String METADATA_GRAPH = "https://open-metadata.org/graph/metadata";
  private static final String OWNER_IN_TEAM_OPERATOR = "\"op\":\"OWNER_IN_TEAM\"";
  private static final String GRAPH_TRIPLE_COUNT_QUERY =
      "SELECT (COUNT(*) as ?count) WHERE { GRAPH ?graph { ?s ?p ?o } }";

  // Defaults keep TCP connect fail-fast while giving production Fuseki enough
  // time for larger SPARQL UPDATE transactions. The request timeout bounds the
  // per-request body via an interruptible Future around every blocking
  // RDFConnection call below — caller thread frees on timeout even when Fuseki
  // accepts the TCP connection and then stalls on the response.
  //
  // We use an executor Future rather than Jena's QueryExecution.setTimeout
  // (removed in Jena 5; broke integration tests previously) or Jena's
  // QueryExecutionHTTPBuilder / UpdateExecHTTPBuilder (API surface differs
  // between Jena 4 and Jena 5, and our two classpaths use different
  // versions). The wrapper is Jena-API-agnostic. On timeout the underlying
  // HTTP request continues to leak its (virtual) thread until OS-level TCP
  // give-up; that's bounded by the circuit breaker, which trips after
  // CIRCUIT_BREAKER_FAILURE_THRESHOLD connect/timeout failures and
  // short-circuits new traffic for CIRCUIT_BREAKER_COOLDOWN_MS.
  static final int DEFAULT_CONNECT_TIMEOUT_MS = 2_000;
  static final long DEFAULT_REQUEST_TIMEOUT_MS = RdfStorageInterface.DEFAULT_REQUEST_TIMEOUT_MS;
  static final int DEFAULT_WRITE_MAX_RETRIES = 2;
  static final long DEFAULT_WRITE_RETRY_INITIAL_BACKOFF_MS = 250L;
  static final long DEFAULT_WRITE_RETRY_MAX_BACKOFF_MS = 2_000L;

  private static final int CIRCUIT_BREAKER_FAILURE_THRESHOLD = 5;
  private static final long CIRCUIT_BREAKER_COOLDOWN_MS = 30_000L;

  private static final long SLOW_REQUEST_WARN_THRESHOLD_MS = 10_000L;

  private static final int STREAM_PIPE_BUFFER_BYTES = 64 * 1024;
  private static final String CONTENT_TYPE_RDF_THRIFT = "application/rdf+thrift";
  private static final String HEADER_CONTENT_TYPE = "Content-Type";
  private static final String HEADER_CONTENT_ENCODING = "Content-Encoding";
  private static final String ENCODING_GZIP = "gzip";
  private static final String METRIC_FUSEKI_REQUEST = "rdf.fuseki.request";
  private static final String METRIC_FUSEKI_TIMEOUTS = "rdf.fuseki.timeouts";
  private static final String METRIC_FUSEKI_PAYLOAD_BYTES = "rdf.fuseki.payload.bytes";
  private static final String METRIC_FUSEKI_WRITER_WAIT = "rdf.fuseki.writer.wait";
  private static final String METRIC_ENTITY_WRITES = "rdf.fuseki.entity.writes";
  private static final String METRIC_ENTITY_TRIPLES = "rdf.fuseki.entity.triples";
  private static final String TAG_CHANGE = "change";
  private static final String OPERATION_STORE_ENTITY = "storeEntity";
  private static final String OPERATION_READ_ENTITY = "storeEntityRead";
  private static final String TAG_OPERATION = "operation";
  private static final String TAG_OUTCOME = "outcome";
  private static final String REQUEST_OUTCOME_SUCCESS = "success";
  private static final String REQUEST_OUTCOME_TIMEOUT = "timeout";
  private static final String REQUEST_OUTCOME_ERROR = "error";
  private static final String READINESS_PROBE = "readinessProbe";
  static final String STORAGE_REPORT_PATH = "/$/openmetadata/storage";
  private static final Duration COMPACTION_RETRY_AFTER = Duration.ofSeconds(5);

  // Dedicated virtual-thread executor for the timeout wrapper. We deliberately
  // do NOT share ForkJoinPool.commonPool: a timed-out Jena call continues to
  // block its worker thread until OS-level TCP give-up, and on commonPool that
  // would starve unrelated asynchronous work elsewhere
  // in the service. Virtual threads are cheap to leak (a few KB stack each)
  // and the circuit breaker bounds how many can pile up.
  private static final ExecutorService TIMEOUT_EXECUTOR =
      Executors.newThreadPerTaskExecutor(
          Thread.ofVirtual().name("rdf-storage-timeout-", 0).factory());

  private volatile RDFConnection connection;
  private final String baseUri;
  private volatile String endpoint;
  private final String username;
  private final String password;
  private final Duration connectTimeout;
  private final long requestTimeoutMs;
  private final int writeMaxRetries;
  private final long writeRetryInitialBackoffMs;
  private final long writeRetryMaxBackoffMs;
  private final int maxUpdatePayloadBytes;
  private final int maxAppendPayloadBytes;
  private final int graphReplaceChunkBytes;
  private final boolean streamingAppendEnabled;
  private final boolean gzipRequests;
  private final HttpClient streamingHttpClient;
  private final HttpClient queryHttpClient;
  private final FusekiCompaction compaction;
  private final LongConsumer retryDelayMs;

  private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
  private final AtomicLong circuitOpenUntilMs = new AtomicLong(0L);
  private final Semaphore writePermit = new Semaphore(1, true);

  public JenaFusekiStorage(RdfConfiguration config) {
    this(config, (String) null);
  }

  public JenaFusekiStorage(RdfConfiguration config, String datasetNameOverride) {
    this(config, JenaFusekiStorage::sleepRetryDelay, datasetNameOverride);
  }

  JenaFusekiStorage(RdfConfiguration config, LongConsumer retryDelayMs) {
    this(config, retryDelayMs, null);
  }

  JenaFusekiStorage(RdfConfiguration config, LongConsumer retryDelayMs, String datasetOverride) {
    this.baseUri =
        config.getBaseUri() != null ? config.getBaseUri().toString() : "https://open-metadata.org/";

    String configuredEndpoint =
        config.getRemoteEndpoint() != null && !config.getRemoteEndpoint().toString().isEmpty()
            ? config.getRemoteEndpoint().toString()
            : "http://openmetadata-fuseki:3030/openmetadata";
    this.endpoint = redirectToDataset(configuredEndpoint, datasetOverride);
    final String userInfo = URI.create(configuredEndpoint).getUserInfo();
    final String[] credentials = userInfo == null ? new String[0] : userInfo.split(":", 2);
    this.username =
        config.getUsername() != null
            ? config.getUsername()
            : credentials.length == 2 ? credentials[0] : null;
    this.password =
        config.getPassword() != null
            ? config.getPassword()
            : credentials.length == 2 ? credentials[1] : null;
    this.connectTimeout = Duration.ofMillis(resolveConnectTimeoutMs(config));
    this.requestTimeoutMs = resolveRequestTimeoutMs(config);
    this.writeMaxRetries = resolveWriteMaxRetries(config);
    this.writeRetryInitialBackoffMs = resolveWriteRetryInitialBackoffMs(config);
    this.writeRetryMaxBackoffMs = resolveWriteRetryMaxBackoffMs(config);
    this.maxUpdatePayloadBytes = RdfStorageInterface.resolveMaxUpdatePayloadBytes(config);
    this.maxAppendPayloadBytes = RdfStorageInterface.resolveMaxAppendPayloadBytes(config);
    this.graphReplaceChunkBytes =
        config.getGraphReplaceChunkBytes() != null
            ? config.getGraphReplaceChunkBytes()
            : ChunkedGraphReplace.DEFAULT_CHUNK_BYTES;
    this.streamingAppendEnabled =
        config.getStreamingAppendEnabled() == null || config.getStreamingAppendEnabled();
    this.gzipRequests = Boolean.TRUE.equals(config.getGzipRequests());
    this.streamingHttpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
    this.queryHttpClient = buildAuthenticatedHttpClient();
    this.compaction =
        new FusekiCompaction(
            HttpClient.newBuilder().connectTimeout(connectTimeout).build(),
            Clock.systemUTC(),
            duration -> Thread.sleep(duration.toMillis()));
    this.retryDelayMs = retryDelayMs;

    this.connection = buildConnection(endpoint);
    LOG.info("Connected to Apache Jena Fuseki at {}", maskUserInfo(endpoint));
    loadOntology();
  }

  private HttpClient buildAuthenticatedHttpClient() {
    HttpClient.Builder clientBuilder = HttpClient.newBuilder().connectTimeout(connectTimeout);
    if (username != null && password != null) {
      clientBuilder.authenticator(
          new java.net.Authenticator() {
            @Override
            protected java.net.PasswordAuthentication getPasswordAuthentication() {
              return new java.net.PasswordAuthentication(username, password.toCharArray());
            }
          });
    }
    return clientBuilder.build();
  }

  private RDFConnection buildConnection(String destination) {
    final DatasetEndpoint info = parseDatasetEndpoint(destination);
    if (info != null) {
      destination = info.serverBaseUrl() + "/" + encodePathSegment(info.datasetName());
    }
    return RDFConnectionFuseki.create()
        .destination(destination)
        .httpClient(queryHttpClient)
        .triplesFormat(RDFFormat.RDF_THRIFT)
        .build();
  }

  static int resolveConnectTimeoutMs(RdfConfiguration config) {
    return positiveInt(config.getConnectTimeoutMs(), DEFAULT_CONNECT_TIMEOUT_MS);
  }

  static long resolveRequestTimeoutMs(RdfConfiguration config) {
    return RdfStorageInterface.resolveRequestTimeoutMs(config);
  }

  static int resolveWriteMaxRetries(RdfConfiguration config) {
    Integer value = config.getWriteMaxRetries();
    return value != null && value >= 0 ? value : DEFAULT_WRITE_MAX_RETRIES;
  }

  static long resolveWriteRetryInitialBackoffMs(RdfConfiguration config) {
    return nonNegativeLong(
        config.getWriteRetryInitialBackoffMs(), DEFAULT_WRITE_RETRY_INITIAL_BACKOFF_MS);
  }

  static long resolveWriteRetryMaxBackoffMs(RdfConfiguration config) {
    return nonNegativeLong(config.getWriteRetryMaxBackoffMs(), DEFAULT_WRITE_RETRY_MAX_BACKOFF_MS);
  }

  private static int positiveInt(Integer value, int defaultValue) {
    return value != null && value > 0 ? value : defaultValue;
  }

  private static long nonNegativeLong(Integer value, long defaultValue) {
    return value != null && value >= 0 ? value.longValue() : defaultValue;
  }

  @Override
  public void ensureStorageReady() {
    writeCapabilities.set(probed(verifyDataset(endpoint)));
    if (!testConnection()) {
      throw new IllegalStateException("RDF dataset is not accessible at " + maskUserInfo(endpoint));
    }
    requireUnionDefaultGraph(endpoint, connection);
  }

  /**
   * Fuseki can be upgraded or rolled back under a running server, so the capabilities are probed
   * again once this old; a refused Policy AST leaf re-probes at once.
   */
  static final Duration CAPABILITIES_REFRESH_INTERVAL = Duration.ofMinutes(5);

  /**
   * A Fuseki that still advertises version 2 can keep refusing the leaf, for a header still over
   * its size limit; after one re-probe, further refusals re-probe at most this often instead of on
   * every read.
   */
  static final Duration REFUSAL_REPROBE_INTERVAL = Duration.ofSeconds(30);

  /**
   * A probe stores its result by compare-and-set against the value it started from, so a read that
   * loaded older capabilities cannot store them over a newer probe. Re-probes hold {@code
   * reprobeLock}, so one runs at a time.
   */
  private final AtomicReference<ProbedCapabilities> writeCapabilities = new AtomicReference<>();

  private final ReentrantLock reprobeLock = new ReentrantLock();

  /** Whether the serving dataset's missing OpenMetadata extension has been logged. */
  private final AtomicBoolean extensionMissingReported = new AtomicBoolean();

  private volatile LongSupplier nanoClock = System::nanoTime;

  /** When a refused leaf last re-probed; read and written holding {@code reprobeLock}. */
  private Long refusalReprobedAtNanos;

  private record ProbedCapabilities(FusekiWriteCapabilities capabilities, long probedAtNanos) {}

  void useNanoClock(final LongSupplier clock) {
    nanoClock = clock;
  }

  private ProbedCapabilities probed(final FusekiWriteCapabilities capabilities) {
    return new ProbedCapabilities(capabilities, nanoClock.getAsLong());
  }

  /**
   * Logged when the capabilities are first loaded and on every readiness check, not on the
   * periodic re-probe, so a missing filter is reported without repeating on every refresh.
   */
  private static void warnAboutMissingPolicyFilter(
      final String datasetEndpoint, final FusekiWriteCapabilities capabilities) {
    if (!capabilities.policyAstSupported()) {
      logMissingPolicyFilter(datasetEndpoint);
    }
  }

  private static void logMissingPolicyFilter(final String datasetEndpoint) {
    LOG.warn(
        "RDF dataset {}: {} Knowledge graph reads by users who are not administrators fail"
            + " while Knowledge Graph enforcement is on.",
        maskUserInfo(datasetEndpoint),
        RdfPolicyFilterUnavailableException.FUSEKI_MESSAGE);
  }

  /**
   * A dataset without the OpenMetadata extension never yields capabilities, so it is probed again
   * on every call; the missing filter is logged the first time and not on each of those probes.
   */
  private void warnOnceAboutMissingExtension() {
    if (extensionMissingReported.compareAndSet(false, true)) {
      logMissingPolicyFilter(endpoint);
    }
  }

  /** Whether the serving dataset advertises the policy filter, as of the last probe. */
  @Override
  public boolean supportsPolicyAst() {
    boolean supported;
    try {
      supported = writeCapabilities().policyAstSupported();
    } catch (RdfStorageUnsupportedException withoutTheExtension) {
      warnOnceAboutMissingExtension();
      supported = false;
    }
    return supported;
  }

  /**
   * Probes the serving dataset now, through the same re-probe lock and capabilities as every read,
   * so a Fuseki upgraded since the last probe is seen before enforcement is switched on.
   */
  @Override
  public boolean refreshPolicyAstSupport() {
    reprobeLock.lock();
    try {
      final ProbedCapabilities current = writeCapabilities.get();
      boolean supported;
      try {
        final ProbedCapabilities refreshed = probed(probeDataset(endpoint));
        storeIfUnchanged(current, refreshed);
        supported = refreshed.capabilities().policyAstSupported();
      } catch (RdfStorageUnsupportedException withoutTheExtension) {
        writeCapabilities.compareAndSet(current, null);
        warnOnceAboutMissingExtension();
        supported = false;
      }
      return supported;
    } finally {
      reprobeLock.unlock();
    }
  }

  private FusekiWriteCapabilities writeCapabilities() {
    final ProbedCapabilities current = writeCapabilities.get();
    final ProbedCapabilities result;
    if (current == null) {
      result = storeIfUnchanged(null, probed(verifyDataset(endpoint)));
    } else if (isExpired(current) && reprobeLock.tryLock()) {
      result = refreshHoldingTheLock(current);
    } else {
      result = current;
    }
    return result.capabilities();
  }

  private boolean isExpired(final ProbedCapabilities current) {
    return nanoClock.getAsLong() - current.probedAtNanos()
        >= CAPABILITIES_REFRESH_INTERVAL.toNanos();
  }

  /** Another read may have refreshed them between this read's load and taking the lock. */
  private ProbedCapabilities refreshHoldingTheLock(final ProbedCapabilities loaded) {
    final ProbedCapabilities result;
    try {
      final ProbedCapabilities latest = writeCapabilities.get();
      result =
          latest == null || latest == loaded ? storeIfUnchanged(loaded, reprobe(loaded)) : latest;
    } finally {
      reprobeLock.unlock();
    }
    return result;
  }

  /**
   * Stores {@code refreshed} only if nothing replaced {@code expected} meanwhile (a dataset repoint
   * clears it); this read uses {@code refreshed} either way.
   */
  private ProbedCapabilities storeIfUnchanged(
      final ProbedCapabilities expected, final ProbedCapabilities refreshed) {
    writeCapabilities.compareAndSet(expected, refreshed);
    return refreshed;
  }

  /** A failed refresh keeps the last capabilities until the next interval. */
  private ProbedCapabilities reprobe(final ProbedCapabilities current) {
    ProbedCapabilities result;
    try {
      result = probed(probeDataset(endpoint));
    } catch (IllegalStateException exception) {
      LOG.warn(
          "Could not refresh the capabilities of {}; keeping the last ones",
          maskUserInfo(endpoint),
          exception);
      result = probed(current.capabilities());
    }
    return result;
  }

  private FusekiWriteCapabilities verifyDataset(final String datasetEndpoint) {
    final FusekiWriteCapabilities capabilities = probeDataset(datasetEndpoint);
    warnAboutMissingGuarantees(datasetEndpoint, capabilities);
    warnAboutMissingPolicyFilter(datasetEndpoint, capabilities);
    return capabilities;
  }

  private FusekiWriteCapabilities probeDataset(final String datasetEndpoint) {
    try {
      final DatasetEndpoint info = requireDatasetEndpoint(datasetEndpoint);
      final HttpRequest.Builder request =
          HttpRequest.newBuilder()
              .uri(
                  URI.create(
                      info.serverBaseUrl() + "/" + encodePathSegment(info.datasetName()) + "/data"))
              .timeout(Duration.ofMillis(requestTimeoutMs))
              .method("OPTIONS", HttpRequest.BodyPublishers.noBody());
      addBasicAuth(request, username, password, info.userInfo());
      final HttpResponse<Void> response =
          streamingHttpClient.send(request.build(), HttpResponse.BodyHandlers.discarding());
      return FusekiWriteCapabilities.negotiate(
          response.statusCode(), response.headers(), info.serverBaseUrl(), info.datasetName());
    } catch (IOException exception) {
      throw new IllegalStateException("Could not verify Fuseki dataset configuration", exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while verifying Fuseki dataset configuration", exception);
    }
  }

  private static void warnAboutMissingGuarantees(
      final String datasetEndpoint, final FusekiWriteCapabilities capabilities) {
    if (!nullOrEmpty(capabilities.missingGuarantees())) {
      LOG.warn(
          "RDF dataset {} lacks guarantees OpenMetadata relies on at scale; indexing continues: {}",
          maskUserInfo(datasetEndpoint),
          String.join("; ", capabilities.missingGuarantees()));
    }
  }

  private static DatasetEndpoint requireDatasetEndpoint(final String datasetEndpoint) {
    final DatasetEndpoint info = parseDatasetEndpoint(datasetEndpoint);
    if (info == null) {
      throw new IllegalArgumentException("Invalid RDF dataset endpoint");
    }
    return info;
  }

  /**
   * Runs a {@link UnionDefaultGraphProbe} and removes its triple whatever the answer, so a dataset
   * that fails readiness is left as it was found.
   */
  private void requireUnionDefaultGraph(
      final String datasetEndpoint, final RDFConnection datasetConnection) {
    final DatasetEndpoint dataset = requireDatasetEndpoint(datasetEndpoint);
    final UnionDefaultGraphProbe probe = UnionDefaultGraphProbe.unique();
    if (writeProbe(dataset, datasetConnection, probe)) {
      requireProbeVisible(dataset, datasetConnection, probe);
    }
  }

  private void requireProbeVisible(
      final DatasetEndpoint dataset,
      final RDFConnection datasetConnection,
      final UnionDefaultGraphProbe probe) {
    final boolean visible;
    try {
      visible = runWithTimeout(() -> askProbe(datasetConnection, probe), READINESS_PROBE);
    } finally {
      removeProbe(dataset, datasetConnection, probe);
    }
    if (!visible) {
      throw new IllegalStateException(
          UnionDefaultGraphProbe.unionDisabledMessage(
              dataset.serverBaseUrl(), dataset.datasetName()));
    }
  }

  /**
   * Writes the probe triple, or returns false when the store's disk guard refuses it: Fuseki is
   * reachable but takes no writes until space is freed, and queued writes wait for that.
   */
  private boolean writeProbe(
      final DatasetEndpoint dataset,
      final RDFConnection datasetConnection,
      final UnionDefaultGraphProbe probe) {
    try {
      runWriteWithTimeout(() -> datasetConnection.update(probe.write()), READINESS_PROBE);
      return true;
    } catch (RdfStorageLowDiskException lowDisk) {
      LOG.warn(
          "Fuseki dataset '{}' is below its free-space reserve; its union default graph is checked"
              + " once it accepts writes again",
          dataset.datasetName());
      return false;
    } catch (RdfWriteOutcomeUnknownException exception) {
      // Fuseki may still apply a write the client stopped waiting for.
      removeProbe(dataset, datasetConnection, probe);
      throw updateNotAccepted(dataset, exception);
    } catch (RuntimeException exception) {
      throw updateNotAccepted(dataset, exception);
    }
  }

  private static IllegalStateException updateNotAccepted(
      final DatasetEndpoint dataset, final RuntimeException failure) {
    return new IllegalStateException(
        UnionDefaultGraphProbe.updateNotAcceptedMessage(
            dataset.serverBaseUrl(), dataset.datasetName(), failure),
        failure);
  }

  private static boolean askProbe(
      final RDFConnection datasetConnection, final UnionDefaultGraphProbe probe) {
    try (QueryExecution execution = datasetConnection.query(probe.askWithoutGraphClause())) {
      return execution.execAsk();
    }
  }

  /**
   * Best effort: the leftover triple is inert, and throwing here would replace the readiness
   * verdict already reached.
   */
  private void removeProbe(
      final DatasetEndpoint dataset,
      final RDFConnection datasetConnection,
      final UnionDefaultGraphProbe probe) {
    try {
      runWriteWithTimeout(() -> datasetConnection.update(probe.remove()), READINESS_PROBE);
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not remove readiness probe {} from graph {} in Fuseki dataset '{}' at {}; the"
              + " triple is inert",
          probe.subject(),
          UnionDefaultGraphProbe.GRAPH,
          dataset.datasetName(),
          dataset.serverBaseUrl(),
          exception);
    }
  }

  /**
   * Parses a Fuseki endpoint URL into its server base URL and dataset name.
   * Expected endpoint shape: {@code http://host:port/datasetName} (with optional
   * trailing service path like {@code /sparql}). Returns null if the path
   * doesn't carry a dataset name or the URL is malformed — callers should
   * log and skip the admin operation rather than blow up.
   *
   * <p>Hoists any embedded {@code user:pass@} userInfo OUT of the URL into a
   * separate field on {@link DatasetEndpoint}. The {@code serverBaseUrl}
   * returned to callers is credential-free so it can be safely concatenated
   * into request URIs without risking leakage to JDK HttpClient debug logs
   * or downstream proxies. Operators who configured auth via URL get the
   * same effective auth — callers pass the {@code userInfo} field into
   * {@link #addBasicAuth(HttpRequest.Builder, String, String, String)},
   * which encodes it into the {@code Authorization} header.
   */
  // Package-private (vs private) so the test class in the same package can
  // exercise URL-parsing edge cases directly. Same rationale applies to the
  // other static helpers below.
  /**
   * Point an endpoint at a different dataset on the same server, preserving scheme, host, port and
   * any embedded credentials. Returns the endpoint unchanged when no override is requested or when
   * the endpoint cannot be parsed — callers get today's behaviour rather than a silently wrong
   * target.
   */
  static String redirectToDataset(String endpoint, String datasetName) {
    String result = endpoint;
    if (datasetName != null && !datasetName.isBlank()) {
      DatasetEndpoint parsed = parseDatasetEndpoint(endpoint);
      if (parsed == null) {
        LOG.warn(
            "Could not parse RDF endpoint {}; ignoring dataset override {}",
            maskUserInfo(endpoint),
            datasetName);
      } else {
        StringBuilder redirected = new StringBuilder();
        int schemeEnd = parsed.serverBaseUrl().indexOf("://");
        redirected.append(parsed.serverBaseUrl(), 0, schemeEnd + 3);
        if (parsed.userInfo() != null) {
          redirected.append(parsed.userInfo()).append('@');
        }
        redirected.append(parsed.serverBaseUrl().substring(schemeEnd + 3));
        redirected.append('/').append(encodePathSegment(datasetName));
        result = redirected.toString();
      }
    }
    return result;
  }

  static DatasetEndpoint parseDatasetEndpoint(String endpoint) {
    if (endpoint == null) {
      return null;
    }
    URI uri;
    try {
      uri = URI.create(endpoint);
    } catch (IllegalArgumentException e) {
      return null;
    }
    // A relative URI ("openmetadata", "not-a-url") parses successfully but has no scheme or host,
    // which would otherwise yield a "null://null" server base and silently produce admin URLs and
    // dataset redirects pointing nowhere.
    if (uri.getScheme() == null || uri.getHost() == null) {
      return null;
    }
    String path = uri.getPath();
    if (path == null || path.isBlank() || path.equals("/")) {
      return null;
    }
    path = path.replaceAll("/+$", "");
    final String last = path.substring(path.lastIndexOf('/') + 1);
    if (Set.of("sparql", "query", "update", "data", "get").contains(last)) {
      path = path.substring(0, path.lastIndexOf('/'));
    }
    final int separator = path.lastIndexOf('/');
    final String datasetName = path.substring(separator + 1);
    if (datasetName.isBlank()) {
      return null;
    }
    final String prefix = separator > 0 ? path.substring(0, separator) : "";
    StringBuilder serverBaseUrl = new StringBuilder();
    serverBaseUrl.append(uri.getScheme()).append("://").append(uri.getHost());
    if (uri.getPort() > 0) {
      serverBaseUrl.append(':').append(uri.getPort());
    }
    serverBaseUrl.append(prefix);
    String userInfo = uri.getRawUserInfo();
    return new DatasetEndpoint(
        serverBaseUrl.toString(),
        datasetName,
        userInfo != null && !userInfo.isEmpty() ? userInfo : null);
  }

  /** URL-encode a path segment for safe interpolation into request URIs. */
  static String encodePathSegment(String segment) {
    return java.net.URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
  }

  record DatasetEndpoint(String serverBaseUrl, String datasetName, String userInfo) {}

  /**
   * Replace any {@code user:pass@} userInfo in a URL with {@code ***@} for
   * safe logging. parseDatasetEndpoint preserves embedded credentials so the
   * admin HTTP calls reach the server with the right auth, but logs must not
   * carry those credentials to disk / log aggregators.
   */
  static String maskUserInfo(String urlOrEndpoint) {
    if (urlOrEndpoint == null) {
      return null;
    }
    try {
      URI u = URI.create(urlOrEndpoint);
      if (u.getRawUserInfo() == null || u.getRawUserInfo().isEmpty()) {
        return urlOrEndpoint;
      }
      StringBuilder sb = new StringBuilder();
      sb.append(u.getScheme()).append("://").append("***@").append(u.getHost());
      if (u.getPort() > 0) {
        sb.append(':').append(u.getPort());
      }
      if (u.getRawPath() != null) {
        sb.append(u.getRawPath());
      }
      return sb.toString();
    } catch (RuntimeException e) {
      // Don't let a logging helper take down the caller; fall back to a
      // crude regex replacement.
      return urlOrEndpoint.replaceAll("://[^@/]+@", "://***@");
    }
  }

  private static void addBasicAuth(
      HttpRequest.Builder requestBuilder, String username, String password) {
    if (username == null || password == null) {
      return;
    }
    String auth = username + ":" + password;
    // RFC 7617 mandates UTF-8 for the credential string before Base64 encoding.
    // Using auth.getBytes() relies on the JVM default charset, which is not
    // guaranteed to be UTF-8 in containerised environments with non-standard
    // locales.
    String encodedAuth = Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8));
    requestBuilder.header("Authorization", "Basic " + encodedAuth);
  }

  /**
   * Three-argument overload that prefers explicit {@code username/password} when
   * present and falls back to URL-embedded {@code userInfo}. Used by the admin
   * HTTP paths so credentials from either source are encoded into the
   * {@code Authorization} header instead of being left in the request URI.
   */
  private static void addBasicAuth(
      HttpRequest.Builder requestBuilder, String username, String password, String userInfo) {
    if (username != null && password != null) {
      addBasicAuth(requestBuilder, username, password);
      return;
    }
    if (userInfo == null || userInfo.isEmpty()) {
      return;
    }
    // userInfo is URL-encoded (RFC 3986 percent-encoded); decode before
    // re-encoding into a Basic auth header. The base64 layer is independent of
    // the URL encoding.
    String decoded = java.net.URLDecoder.decode(userInfo, StandardCharsets.UTF_8);
    String encodedAuth =
        Base64.getEncoder().encodeToString(decoded.getBytes(StandardCharsets.UTF_8));
    requestBuilder.header("Authorization", "Basic " + encodedAuth);
  }

  @Override
  public boolean supportsDatasetManagement() {
    return true;
  }

  @Override
  public String currentDatasetName() {
    DatasetEndpoint info = parseDatasetEndpoint(endpoint);
    return info != null ? info.datasetName() : null;
  }

  /**
   * Re-point this instance at another dataset on the same server. Used by blue/green rebuilds so
   * the flip is a reference swap rather than a rebuild of every caller's storage handle.
   */
  @Override
  public void repointToDataset(String datasetName) {
    if (datasetName == null || datasetName.isBlank()) {
      return;
    }
    String newEndpoint = redirectToDataset(endpoint, datasetName);
    if (newEndpoint.equals(endpoint)) {
      return;
    }
    RDFConnection newConnection = buildConnection(newEndpoint);
    this.endpoint = newEndpoint;
    this.connection = newConnection;
    this.writeCapabilities.set(null);
    this.extensionMissingReported.set(false);
    LOG.info("RDF storage now serving dataset '{}'", datasetName);
  }

  @Override
  public void createDatasetIfMissing(String datasetName) {
    final String datasetEndpoint = redirectToDataset(endpoint, datasetName);
    verifyDataset(datasetEndpoint);
    try (RDFConnection datasetConnection = buildConnection(datasetEndpoint)) {
      requireUnionDefaultGraph(datasetEndpoint, datasetConnection);
    }
  }

  /**
   * Removes the dataset from the running server and its configuration. Fuseki does not guarantee
   * that the on-disk files are reclaimed, which is why blue/green alternates between two fixed
   * dataset names and clears the target before reuse rather than minting a new name per run —
   * otherwise every rebuild would leak a dataset directory.
   */
  @Override
  public void deleteDataset(String datasetName) {
    DatasetEndpoint info = requireServerInfo("deleteDataset");
    try {
      HttpResponse<String> response =
          sendAdminRequest(
              info.serverBaseUrl() + "/$/datasets/" + encodePathSegment(datasetName),
              builder -> builder.DELETE(),
              info.userInfo());
      int status = response.statusCode();
      if (status == 200 || status == 204 || status == 404) {
        LOG.info("Removed Fuseki dataset '{}' (status {})", datasetName, status);
      } else {
        throw new IllegalStateException(
            "Failed to delete Fuseki dataset '"
                + datasetName
                + "': "
                + status
                + " - "
                + response.body());
      }
    } catch (IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("Error deleting Fuseki dataset '" + datasetName + "'", e);
    }
  }

  @Override
  public boolean datasetExists(String datasetName) {
    DatasetEndpoint info = requireServerInfo("datasetExists");
    try {
      HttpResponse<String> response =
          sendAdminRequest(
              info.serverBaseUrl() + "/$/datasets/" + encodePathSegment(datasetName),
              HttpRequest.Builder::GET,
              info.userInfo());
      return response.statusCode() == 200;
    } catch (IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("Error checking Fuseki dataset '" + datasetName + "'", e);
    }
  }

  private DatasetEndpoint requireServerInfo(String operation) {
    DatasetEndpoint info = parseDatasetEndpoint(endpoint);
    if (info == null) {
      throw new IllegalStateException(
          "Cannot " + operation + ": unparseable RDF endpoint " + maskUserInfo(endpoint));
    }
    return info;
  }

  private HttpResponse<String> sendAdminRequest(
      String url, UnaryOperator<HttpRequest.Builder> method, String endpointUserInfo)
      throws IOException, InterruptedException {
    HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
    HttpRequest.Builder builder = method.apply(HttpRequest.newBuilder().uri(URI.create(url)));
    addBasicAuth(builder, username, password, endpointUserInfo);
    return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private void loadOntology() {
    try {
      String checkQuery = String.format("ASK { GRAPH <%s> { ?s ?p ?o } }", METADATA_GRAPH);
      boolean ontologyExists = false;

      try (QueryExecution qe = connection.query(checkQuery)) {
        ontologyExists = qe.execAsk();
      } catch (Exception e) {
        LOG.debug("Could not check if ontology exists, will attempt to load", e);
      }

      if (ontologyExists) {
        LOG.info("OpenMetadata ontology already exists in Fuseki");
        return;
      }

      Model ontologyModel = ModelFactory.createDefaultModel();
      RDFDataMgr.read(
          ontologyModel,
          Objects.requireNonNull(getClass().getResourceAsStream("/rdf/ontology/openmetadata.ttl")),
          org.apache.jena.riot.Lang.TURTLE);

      runWriteWithTimeout(() -> connection.load(METADATA_GRAPH, ontologyModel), "loadOntology");
      LOG.info("Loaded OpenMetadata ontology to Fuseki");
    } catch (Exception e) {
      LOG.error("Failed to load ontology to Fuseki", e);
    }
  }

  private boolean isCircuitOpen() {
    return System.currentTimeMillis() < circuitOpenUntilMs.get();
  }

  private void throwIfCircuitOpen(String operation) {
    if (isCircuitOpen()) {
      throw new RdfStorageCircuitOpenException(operation);
    }
  }

  private void recordSuccess() {
    consecutiveFailures.set(0);
    circuitOpenUntilMs.set(0L);
  }

  private void recordFailure() {
    int failures = consecutiveFailures.incrementAndGet();
    if (failures >= CIRCUIT_BREAKER_FAILURE_THRESHOLD) {
      long until = System.currentTimeMillis() + CIRCUIT_BREAKER_COOLDOWN_MS;
      if (circuitOpenUntilMs.getAndSet(until) < until) {
        LOG.warn(
            "RDF circuit breaker tripped after {} consecutive failures; "
                + "short-circuiting writes for {} ms",
            failures,
            CIRCUIT_BREAKER_COOLDOWN_MS);
      }
    }
  }

  /** Fuseki could not be reached or reported itself unavailable (502/503/504). */
  public static boolean isUnavailableFailure(Throwable t) {
    return isConnectError(t) || isServerError(t);
  }

  public static boolean isTimeoutFailure(Throwable t) {
    return isTimeoutError(t);
  }

  static boolean isCircuitBreakerFailure(Throwable t) {
    return isConnectError(t) || isTimeoutError(t) || isServerError(t);
  }

  // Only gateway/availability 5xx (502/503/504) indicate Fuseki itself is
  // unhealthy and should count toward the shared breaker. A bare 500 is often a
  // per-request failure (e.g. an expensive SPARQL SELECT that exceeds a server
  // limit) — tripping the breaker on those would let one heavy graph query
  // short-circuit ALL RDF traffic. Client errors (4xx) are the caller's fault
  // and must never trip it either.
  private static boolean isServerError(Throwable t) {
    Throwable cause = t;
    boolean result = false;
    while (cause != null && !result) {
      if (cause instanceof HttpException httpException) {
        int code = httpException.getStatusCode();
        result = code == 502 || code == 503 || code == 504;
      }
      Throwable next = cause.getCause();
      cause = (next == cause) ? null : next;
    }
    return result;
  }

  private static boolean isConnectError(Throwable t) {
    Throwable cause = t;
    while (cause != null) {
      if (cause instanceof ConnectException
          || cause instanceof ClosedChannelException
          || cause instanceof HttpConnectTimeoutException) {
        return true;
      }
      Throwable next = cause.getCause();
      if (next == cause) {
        return false;
      }
      cause = next;
    }
    return false;
  }

  private static boolean isTimeoutError(Throwable t) {
    Throwable cause = t;
    while (cause != null) {
      if (cause instanceof TimeoutException
          || cause instanceof HttpTimeoutException
          || cause instanceof SocketTimeoutException) {
        return true;
      }
      Throwable next = cause.getCause();
      if (next == cause) {
        return false;
      }
      cause = next;
    }
    return false;
  }

  private void runWriteWithRetry(final Runnable operation, final String description) {
    RdfWriteRetry.run(
        remainingMillis -> runWriteWithTimeout(operation, description, remainingMillis),
        description,
        new RdfWriteRetry.Policy(
            writeMaxRetries, writeRetryInitialBackoffMs, writeRetryMaxBackoffMs, requestTimeoutMs),
        new RdfWriteRetry.Circuit(
            () -> throwIfCircuitOpen(description),
            this::recordSuccess,
            this::recordFailure,
            this::isCircuitOpen),
        retryDelayMs);
  }

  private static void sleepRetryDelay(long waitTime) {
    try {
      Thread.sleep(waitTime);
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      throw new RuntimeException("Interrupted while retrying RDF write", ie);
    }
  }

  private <T> T runWithTimeout(Supplier<T> op, String description) {
    return runWithTimeout(op, description, requestTimeoutMs);
  }

  private <T> T runWithTimeout(Supplier<T> op, String description, long timeoutMillis) {
    long startNanos = System.nanoTime();
    Future<T> future = TIMEOUT_EXECUTOR.submit(op::get);
    try {
      T result = future.get(timeoutMillis, TimeUnit.MILLISECONDS);
      recordRequestMetrics(description, startNanos, REQUEST_OUTCOME_SUCCESS, timeoutMillis);
      return result;
    } catch (TimeoutException te) {
      // Cancellation interrupts work that is still queued for the writer. An active Jena HTTP
      // call may ignore interruption and therefore keeps the writer permit until it really exits.
      future.cancel(true);
      recordRequestMetrics(description, startNanos, REQUEST_OUTCOME_TIMEOUT, timeoutMillis);
      Metrics.counter(METRIC_FUSEKI_TIMEOUTS, TAG_OPERATION, description).increment();
      throw new RuntimeException(description + " timed out after " + timeoutMillis + "ms", te);
    } catch (ExecutionException ee) {
      recordRequestMetrics(description, startNanos, REQUEST_OUTCOME_ERROR, timeoutMillis);
      Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
      if (cause instanceof RuntimeException re) {
        throw re;
      }
      throw new RuntimeException(description + " failed", cause);
    } catch (InterruptedException ie) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      recordRequestMetrics(description, startNanos, REQUEST_OUTCOME_ERROR, timeoutMillis);
      throw new RuntimeException(description + " interrupted", ie);
    }
  }

  /**
   * Every Fuseki round trip flows through runWithTimeout, so this is the one spot that can answer
   * "where does the time go" — the 164-hour production incident was invisible precisely because
   * no pipeline stat measured the storage round trip. The WARN threshold surfaces individual slow
   * requests with their operation name; the timer feeds dashboards/alerts.
   */
  private void recordRequestMetrics(
      String description, long startNanos, String outcome, long timeoutMillis) {
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    Metrics.timer(METRIC_FUSEKI_REQUEST, TAG_OPERATION, description, TAG_OUTCOME, outcome)
        .record(elapsedMs, TimeUnit.MILLISECONDS);
    if (elapsedMs >= SLOW_REQUEST_WARN_THRESHOLD_MS) {
      LOG.warn(
          "Slow RDF request {}: {} ms (outcome={}, timeout budget {} ms)",
          description,
          elapsedMs,
          outcome,
          timeoutMillis);
    }
  }

  private void runWithTimeout(Runnable op, String description) {
    runWithTimeout(
        () -> {
          op.run();
          return null;
        },
        description);
  }

  void runWriteWithTimeout(Runnable op, String description) {
    runWriteWithTimeout(op, description, requestTimeoutMs);
  }

  private void runWriteWithTimeout(Runnable op, String description, long timeoutMillis) {
    try {
      runWithTimeout(
          () -> {
            long queuedAt = System.nanoTime();
            boolean acquired = false;
            try {
              writePermit.acquire();
              acquired = true;
              Metrics.timer(METRIC_FUSEKI_WRITER_WAIT, TAG_OPERATION, description)
                  .record(System.nanoTime() - queuedAt, TimeUnit.NANOSECONDS);
              op.run();
              return null;
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new RuntimeException("Interrupted while waiting for the RDF writer", e);
            } finally {
              if (acquired) {
                writePermit.release();
              }
            }
          },
          description,
          timeoutMillis);
    } catch (RuntimeException exception) {
      // Checked first: a 507 would otherwise read as an uncertain server error, and the refusal is
      // thrown without its HttpException cause so no failure classifier counts it either.
      if (isStorageGuardRefusal(exception)) {
        throw new RdfStorageLowDiskException(description);
      }
      // A compaction this server did not pause for (a lost pause lease, an operator, an older
      // server) blocks the write until it ends: retry it without counting a failure.
      if (RdfWriteRetry.isUncertain(exception)) {
        throw isCompacting()
            ? new RdfStorageMaintenanceException(
                "compaction (" + description + " waited)", COMPACTION_RETRY_AFTER)
            : new RdfWriteOutcomeUnknownException(description, exception);
      }
      throw exception;
    }
  }

  /**
   * A write the store refused before applying it, such as a storage guard refusal, is a retry-later
   * signal for the caller, not a write failure: it passes through unwrapped and unlogged.
   */
  private static void rethrowIfHeldBack(final Exception failure) {
    final Optional<RdfStorageMaintenanceException> heldBack =
        RdfStorageMaintenanceException.find(failure);
    if (heldBack.isPresent()) {
      throw heldBack.get();
    }
  }

  /** Fuseki's storage guard answers 507 Insufficient Storage before the write reaches TDB2. */
  static boolean isStorageGuardRefusal(final Throwable failure) {
    return Throwables.getCausalChain(failure).stream()
        .anyMatch(
            cause ->
                cause instanceof HttpException http
                    && http.getStatusCode() == HttpSC.INSUFFICIENT_STORAGE_507);
  }

  private boolean isCompacting() {
    final DatasetEndpoint info = parseDatasetEndpoint(endpoint);
    return info != null
        && compaction.isCompacting(
            info.serverBaseUrl(), builder -> authenticated(builder, info.userInfo()));
  }

  static String buildEntityUpsertUpdate(String entityUri, Model entityModel) {
    return buildEntityUpsertUpdate(entityUri, entityModel, RdfWriteMode.RECONCILE);
  }

  static String buildEntityUpsertUpdate(
      String entityUri, Model entityModel, RdfWriteMode writeMode) {
    String triples = serializeModel(entityModel);
    if (writeMode == RdfWriteMode.INSERT_ONLY) {
      return triples.isBlank() ? "" : buildInsertData(triples);
    }
    Set<String> predicatesToDelete =
        RdfEntityScope.translatorPredicates(entityUri, entityModel.getGraph());
    String deleteQuery = RdfEntityScope.deleteUpdate(Set.of(entityUri), predicatesToDelete);
    if (triples.isBlank()) {
      return deleteQuery;
    }
    return deleteQuery + ";\n" + buildInsertData(triples);
  }

  private static String serializeModel(Model model) {
    StringWriter writer = new StringWriter();
    model.write(writer, "N-TRIPLES");
    return writer.toString();
  }

  private static String buildInsertData(String triples) {
    return "INSERT DATA { GRAPH <" + KNOWLEDGE_GRAPH + "> { " + triples + " } }";
  }

  /**
   * Bulk variant: one request per repository chunk, in a SINGLE transaction at the Fuseki side,
   * with a hard payload-size guard.
   *
   * <p>Transport differs by write mode. RECONCILE embeds one VALUES-scoped DELETE and the unioned
   * N-Triples in one multi-operation SPARQL UPDATE — Fuseki runs it in one
   * transaction, so the delete/insert pair can never half-apply. INSERT_ONLY has no DELETE side, so
   * it appends via the Graph Store Protocol instead ({@link #bulkAppendEntities}) — Fuseki parses
   * the streamed body with the RIOT parser rather than the SPARQL grammar, which is materially
   * cheaper for multi-MB payloads, and one GSP POST is still one transaction.
   *
   * <p>Payload guard: repository chunks are budgeted by estimated triple size, but DELETE
   * statements and long literals can push the serialized body past the estimate. RECONCILE chunks
   * that serialize above {@code maxUpdatePayloadBytes} are split in half and retried recursively —
   * one oversized request is what turns a slow Fuseki into a timeout-retry spiral. A single entity
   * above the cap is still sent alone (never dropped), with a WARN.
   */
  @Override
  public void bulkStoreEntities(List<EntityWriteRequest> requests) {
    bulkStoreEntities(requests, RdfWriteMode.RECONCILE);
  }

  @Override
  public void bulkStoreEntities(List<EntityWriteRequest> requests, RdfWriteMode writeMode) {
    bulkStoreEntities(requests, writeMode, maxAppendPayloadBytes);
  }

  @Override
  public void bulkStoreEntities(
      List<EntityWriteRequest> requests, RdfWriteMode writeMode, long appendBudget) {
    if (requests == null || requests.isEmpty()) {
      return;
    }
    throwIfCircuitOpen("bulkStoreEntities");
    if (writeMode == RdfWriteMode.INSERT_ONLY) {
      bulkAppendEntities(
          requests,
          appendBudget > 0 ? Math.min(maxAppendPayloadBytes, appendBudget) : maxAppendPayloadBytes);
    } else {
      bulkReconcileEntities(requests);
    }
  }

  private void bulkReconcileEntities(List<EntityWriteRequest> requests) {
    writeWithPayloadGuard(
        requests,
        chunk -> buildBulkReconcileUpdate(baseUri, chunk),
        maxUpdatePayloadBytes,
        this::executeReconcileUpdate,
        oversized ->
            LOG.warn(
                "Single entity {}/{} serializes above maxUpdatePayloadBytes={}; sending alone",
                oversized.entityType(),
                oversized.entityId(),
                maxUpdatePayloadBytes));
  }

  /**
   * Recursive halving guard applied AFTER serialization, where the true payload size is known.
   * Splitting re-unions each half's models before serializing again — per-entity N-Triples
   * fragments cannot simply be concatenated because blank-node labels are scoped to one
   * serialization. Count UTF-8 bytes because Jena preserves Unicode literals in N-Triples.
   */
  static void writeWithPayloadGuard(
      List<EntityWriteRequest> requests,
      Function<List<EntityWriteRequest>, String> updateBuilder,
      int maxPayloadBytes,
      BiConsumer<String, List<EntityWriteRequest>> executor,
      Consumer<EntityWriteRequest> oversizedSingleLogger) {
    String update = updateBuilder.apply(requests);
    boolean overCap = Utf8.encodedLength(update) > maxPayloadBytes;
    if (overCap && requests.size() > 1) {
      int mid = requests.size() / 2;
      writeWithPayloadGuard(
          requests.subList(0, mid),
          updateBuilder,
          maxPayloadBytes,
          executor,
          oversizedSingleLogger);
      writeWithPayloadGuard(
          requests.subList(mid, requests.size()),
          updateBuilder,
          maxPayloadBytes,
          executor,
          oversizedSingleLogger);
    } else if (!update.isEmpty()) {
      if (overCap) {
        oversizedSingleLogger.accept(requests.getFirst());
      }
      executor.accept(update, requests);
    }
  }

  static String buildBulkReconcileUpdate(String baseUri, List<EntityWriteRequest> requests) {
    Set<String> entityUris = new LinkedHashSet<>();
    Set<String> predicatesToDelete = new LinkedHashSet<>();
    Model combinedModel = ModelFactory.createDefaultModel();
    for (EntityWriteRequest req : requests) {
      String entityUri = baseUri + "entity/" + req.entityType() + "/" + req.entityId();
      entityUris.add(entityUri);
      predicatesToDelete.addAll(
          RdfEntityScope.translatorPredicates(entityUri, req.model().getGraph()));
      combinedModel.add(req.model());
    }
    String triples = serializeModel(combinedModel);
    combinedModel.close();
    StringBuilder combined =
        new StringBuilder(RdfEntityScope.deleteUpdate(entityUris, predicatesToDelete));
    if (!triples.isBlank()) {
      if (!combined.isEmpty()) {
        combined.append(";\n");
      }
      combined.append(buildInsertData(triples));
    }
    return combined.toString();
  }

  private void executeReconcileUpdate(String update, List<EntityWriteRequest> requests) {
    try {
      Metrics.summary(METRIC_FUSEKI_PAYLOAD_BYTES, TAG_OPERATION, "bulkStoreEntities")
          .record(Utf8.encodedLength(update));
      UpdateRequest updateRequest = UpdateFactory.create(update);
      runWriteWithRetry(() -> connection.update(updateRequest), "bulkStoreEntities");
      // DEBUG, not INFO: this fires per-batch in a hot reindex loop (default
      // batchSize=100 → tens of thousands of log lines on a real reindex).
      // Keep INFO reserved for events ops actually want to grep for.
      LOG.debug("Bulk-reconciled {} entities in {}", requests.size(), KNOWLEDGE_GRAPH);
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to bulk-store {} entities in Fuseki", requests.size(), e);
      throw new RuntimeException("Failed to bulk-store entities in RDF", e);
    }
  }

  /** Serialize complete, bounded RDF without constructing a combined model or a body string. */
  private void bulkAppendEntities(final List<EntityWriteRequest> requests, final long budget) {
    if (requests.stream().allMatch(request -> request.model().isEmpty())) {
      return;
    }
    final FusekiWriteCapabilities capabilities = writeCapabilities();
    runWriteWithRetry(() -> appendPayload(requests, budget, capabilities), "bulkAppendEntities");
  }

  private void appendPayload(
      final List<EntityWriteRequest> requests,
      final long budget,
      final FusekiWriteCapabilities capabilities) {
    try (SerializedRdfPayload payload =
        SerializedRdfPayload.prepare(
            requests, gzipRequests, Math.min(budget, capabilities.maxBytes()))) {
      Metrics.summary(METRIC_FUSEKI_PAYLOAD_BYTES, TAG_OPERATION, "bulkAppendEntities")
          .record(payload.bytes());
      if (streamingAppendEnabled) {
        upload(payload, capabilities);
      } else {
        appendViaLibraryUpload(requests);
      }
    } catch (IOException exception) {
      throw new UncheckedIOException("Unable to stage RDF append", exception);
    }
  }

  private void appendViaLibraryUpload(final List<EntityWriteRequest> requests) {
    final Model combined = ModelFactory.createDefaultModel();
    try {
      requests.forEach(request -> combined.add(request.model()));
      connection.load(KNOWLEDGE_GRAPH, combined);
    } finally {
      combined.close();
    }
  }

  private void upload(
      final SerializedRdfPayload payload, final FusekiWriteCapabilities capabilities) {
    final DatasetEndpoint info = requireServerInfo("append");
    final String url =
        info.serverBaseUrl()
            + "/"
            + encodePathSegment(info.datasetName())
            + "/data?graph="
            + URLEncoder.encode(KNOWLEDGE_GRAPH, StandardCharsets.UTF_8);
    try {
      final HttpRequest.Builder request =
          HttpRequest.newBuilder()
              .uri(URI.create(url))
              .timeout(Duration.ofMillis(requestTimeoutMs))
              .header(HEADER_CONTENT_TYPE, CONTENT_TYPE_RDF_THRIFT)
              .header(
                  FusekiWriteCapabilities.DEADLINE,
                  Long.toString(
                      Math.min(
                          capabilities.timeoutMillis(), Math.max(1, requestTimeoutMs * 4 / 5))))
              .POST(HttpRequest.BodyPublishers.ofFile(payload.path()));
      if (gzipRequests) {
        request.header(HEADER_CONTENT_ENCODING, ENCODING_GZIP);
      }
      addBasicAuth(request, username, password);
      final HttpResponse<String> response =
          streamingHttpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() / 100 != 2) {
        throw new HttpException(response.statusCode(), "GSP append failed", response.body());
      }
    } catch (IOException exception) {
      throw new RdfWriteOutcomeUnknownException("Graph Store append", exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new RdfWriteOutcomeUnknownException("Graph Store append", exception);
    }
  }

  @Override
  public OptionalLong fetchServerMaxHeapBytes() {
    OptionalLong result = OptionalLong.empty();
    DatasetEndpoint info = parseDatasetEndpoint(endpoint);
    if (info != null) {
      try {
        HttpRequest.Builder requestBuilder =
            HttpRequest.newBuilder()
                .uri(URI.create(info.serverBaseUrl() + "/$/metrics"))
                .timeout(Duration.ofMillis(requestTimeoutMs))
                .GET();
        addBasicAuth(requestBuilder, username, password, info.userInfo());
        HttpResponse<String> response =
            streamingHttpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) {
          result = parseJvmMaxHeapBytes(response.body());
        }
      } catch (IOException e) {
        LOG.debug("Fuseki metrics endpoint unreachable: {}", e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    return result;
  }

  /**
   * Sums {@code jvm_memory_max_bytes{area="heap",...}} samples from Prometheus text exposition.
   * Pools reporting -1 (unbounded) are skipped.
   */
  static OptionalLong parseJvmMaxHeapBytes(String prometheusText) {
    double totalBytes = 0;
    boolean found = false;
    for (String line : prometheusText.split("\n")) {
      if (line.startsWith("jvm_memory_max_bytes") && line.contains("area=\"heap\"")) {
        double value = parseSampleValue(line);
        if (value > 0) {
          totalBytes += value;
          found = true;
        }
      }
    }
    return found ? OptionalLong.of((long) totalBytes) : OptionalLong.empty();
  }

  private static double parseSampleValue(String prometheusLine) {
    double result = -1;
    int lastSpace = prometheusLine.lastIndexOf(' ');
    if (lastSpace > 0) {
      try {
        result = Double.parseDouble(prometheusLine.substring(lastSpace + 1).trim());
      } catch (NumberFormatException e) {
        LOG.debug("Skipping unparsable metrics line: {}", prometheusLine);
      }
    }
    return result;
  }

  /**
   * {@link RdfEntityScope} defines the triples the write replaces and why relationship and lineage
   * edges survive it; {@link RdfEntityWritePlanner} decides what it sends.
   */
  @Override
  public RdfEntityWriteResult storeEntity(
      String entityType, UUID entityId, Model entityModel, RdfEntityWriteStrategy strategy) {
    throwIfCircuitOpen(OPERATION_STORE_ENTITY);
    String entityUri = buildEntityUri(entityType, entityId.toString());
    try {
      final RdfEntityWriteResult result =
          new RdfEntityWritePlanner(this::readForEntityWrite)
              .write(entityUri, entityModel, strategy, this::sendEntityUpdate);
      if (!result.changesGraph()) {
        // Nothing was sent, so the write's read is its only proof Fuseki answers.
        recordSuccess();
      }
      recordEntityWrite(result);
      LOG.debug("Stored entity {} in graph {}: {}", entityId, KNOWLEDGE_GRAPH, result);
      return result;
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to store entity in Fuseki", e);
      throw new RuntimeException("Failed to store entity in RDF", e);
    }
  }

  private Model readForEntityWrite(String query) {
    Query parsed = QueryFactory.create(query);
    try {
      return runWithTimeout(
          () -> {
            try (QueryExecution execution = connection.query(parsed)) {
              return execution.execConstruct();
            }
          },
          OPERATION_READ_ENTITY);
    } catch (RuntimeException failure) {
      if (isCircuitBreakerFailure(failure)) {
        recordFailure();
      }
      throw failure;
    }
  }

  private void sendEntityUpdate(String update) {
    Metrics.summary(METRIC_FUSEKI_PAYLOAD_BYTES, TAG_OPERATION, OPERATION_STORE_ENTITY)
        .record(Utf8.encodedLength(update));
    UpdateRequest request = UpdateFactory.create(update);
    runWriteWithRetry(() -> connection.update(request), OPERATION_STORE_ENTITY);
  }

  private static void recordEntityWrite(RdfEntityWriteResult result) {
    Metrics.counter(METRIC_ENTITY_WRITES, TAG_OUTCOME, result.outcome().tag()).increment();
    Metrics.summary(METRIC_ENTITY_TRIPLES, TAG_CHANGE, "deleted").record(result.deletedTriples());
    Metrics.summary(METRIC_ENTITY_TRIPLES, TAG_CHANGE, "inserted").record(result.insertedTriples());
  }

  @Override
  public void storeRelationship(
      String fromType, UUID fromId, String toType, UUID toId, String relationshipType) {
    throwIfCircuitOpen("storeRelationship");

    // Use DELETE/INSERT pattern for idempotency - deletes existing triple before inserting
    String deleteInsertQuery =
        String.format(
            "PREFIX om: <%sontology/> "
                + "DELETE DATA { "
                + "  GRAPH <%s> { "
                + "    <%sentity/%s/%s> om:%s <%sentity/%s/%s> . "
                + "  } "
                + "}; "
                + "INSERT DATA { "
                + "  GRAPH <%s> { "
                + "    <%sentity/%s/%s> om:%s <%sentity/%s/%s> . "
                + "  } "
                + "}",
            baseUri,
            KNOWLEDGE_GRAPH,
            baseUri,
            fromType,
            fromId,
            relationshipType,
            baseUri,
            toType,
            toId,
            KNOWLEDGE_GRAPH,
            baseUri,
            fromType,
            fromId,
            relationshipType,
            baseUri,
            toType,
            toId);

    try {
      LOG.debug("SPARQL Update Query: {}", deleteInsertQuery);
      UpdateRequest request = UpdateFactory.create(deleteInsertQuery);
      runWriteWithRetry(() -> connection.update(request), "storeRelationship");
      LOG.debug("Stored relationship (idempotent): {} -{}- {}", fromId, relationshipType, toId);
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to store relationship in Fuseki", e);
      throw new RuntimeException("Failed to store relationship in RDF", e);
    }
  }

  @Override
  public String buildEntityUri(String entityType, String entityId) {
    return baseUri + "entity/" + entityType + "/" + entityId;
  }

  @Override
  public void bulkStoreRelationships(
      List<RelationshipData> relationships, Set<String> sourcesToReconcile) {
    if (relationships.isEmpty() && (sourcesToReconcile == null || sourcesToReconcile.isEmpty())) {
      return;
    }
    throwIfCircuitOpen("bulkStoreRelationships");
    // Normalise to an empty set once so the per-source DELETE loop is safe
    // regardless of caller. The early-return above already handles the
    // null+empty-relationships case; this guards a caller that passes null
    // with a non-empty relationships list (insert-only, no reconcile).
    Set<String> effectiveSources = sourcesToReconcile != null ? sourcesToReconcile : Set.of();

    String combined = buildBulkRelationshipUpdate(baseUri, relationships, effectiveSources);

    try {
      UpdateRequest request = UpdateFactory.create(combined);
      runWriteWithRetry(() -> connection.update(request), "bulkStoreRelationships");
      LOG.debug(
          "Bulk stored {} relationships, reconciled {} source entities",
          relationships.size(),
          effectiveSources.size());
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to bulk store relationships in Fuseki", e);
      throw new RuntimeException("Failed to bulk store relationships in RDF", e);
    }
  }

  static String buildBulkRelationshipUpdate(
      String baseUri, List<RelationshipData> relationships, Set<String> sourcesToReconcile) {
    String deleteUpdate = RdfRepository.buildOutgoingRelationshipDelete(sourcesToReconcile);
    StringBuilder combined = new StringBuilder(deleteUpdate);
    if (!relationships.isEmpty()) {
      if (!combined.isEmpty()) {
        combined.append("; ");
      }
      combined.append("INSERT DATA { GRAPH <").append(KNOWLEDGE_GRAPH).append("> { ");
      for (RelationshipData relationship : relationships) {
        String predicateUri =
            relationship.getPredicateUri() != null
                ? relationship.getPredicateUri()
                : baseUri + "ontology/" + relationship.getRelationshipType();
        combined.append(
            String.format(
                "<%sentity/%s/%s> <%s> <%sentity/%s/%s> . ",
                baseUri,
                relationship.getFromType(),
                relationship.getFromId(),
                predicateUri,
                baseUri,
                relationship.getToType(),
                relationship.getToId()));
      }
      combined.append("} }");
    }
    return combined.toString();
  }

  @Override
  public Model getEntity(String entityType, UUID entityId) {
    if (isCircuitOpen()) {
      return null;
    }
    String entityUri = baseUri + "entity/" + entityType + "/" + entityId;

    String query =
        String.format(
            "CONSTRUCT { ?s ?p ?o } WHERE { GRAPH <%s> { <%s> ?p ?o . BIND(<%s> as ?s) } }",
            KNOWLEDGE_GRAPH, entityUri, entityUri);

    try {
      Query q = QueryFactory.create(query);
      Model result =
          runWithTimeout(
              () -> {
                try (QueryExecution qexec = connection.query(q)) {
                  return qexec.execConstruct();
                }
              },
              "getEntity");
      recordSuccess();
      return result.isEmpty() ? null : result;
    } catch (Exception e) {
      LOG.error("Failed to get entity from Fuseki", e);
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      return null;
    }
  }

  @Override
  public void deleteEntity(String entityType, UUID entityId) {
    throwIfCircuitOpen("deleteEntity");
    String entityUri = baseUri + "entity/" + entityType + "/" + entityId;

    String deleteQuery = RdfRepository.buildEntityDeleteUpdate(entityUri);

    try {
      UpdateRequest request = UpdateFactory.create(deleteQuery);
      runWriteWithTimeout(() -> connection.update(request), "deleteEntity");
      LOG.debug("Deleted entity {} from Fuseki", entityId);
      recordSuccess();
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to delete entity from Fuseki", e);
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw new RuntimeException("Failed to delete entity from RDF", e);
    }
  }

  @Override
  public String executeSparqlQuery(String sparqlQuery, String format) {
    return executeSparqlQuery(
        sparqlQuery, format, AccessScope.system(AccessScope.SystemReason.RDF_INTERNAL_READ));
  }

  @Override
  public String executeSparqlQuery(String sparqlQuery, String format, AccessScope scope) {
    Objects.requireNonNull(scope, "scope");
    throwIfCircuitOpen("executeSparqlQuery");
    String policyAstHeader = resolvePolicyAstHeader(scope);
    try {
      String result = queryRetryingARefusedLeaf(sparqlQuery, format, scope, policyAstHeader);
      recordSuccess();
      return result;
    } catch (UnsupportedRdfSerializationException | RdfStorageUnsupportedException exception) {
      // Serialization rejections and missing extension capabilities do not indicate a dead store.
      recordSuccess();
      throw exception;
    } catch (Exception e) {
      LOG.error("Failed to execute SPARQL query on Fuseki", e);
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw new RuntimeException("Failed to execute SPARQL query", e);
    }
  }

  /**
   * A Fuseki rolled back to protocol version 1 refuses the {@code OWNER_IN_TEAM} leaf with a 400.
   * Re-probe it and, if it no longer advertises version 2, send this read again with the version 1
   * header; any other failure, or a refusal by a Fuseki that still advertises 2, is rethrown.
   */
  private String queryRetryingARefusedLeaf(
      String sparqlQuery, String format, AccessScope scope, String policyAstHeader) {
    String result;
    try {
      result = runQuery(sparqlQuery, format, policyAstHeader);
    } catch (RuntimeException refusal) {
      if (!isRefusedLeaf(policyAstHeader, refusal) || !reprobeDropsOwnerInTeam()) {
        throw refusal;
      }
      LOG.warn("Fuseki no longer accepts the OWNER_IN_TEAM leaf; resending with version 1");
      result = runQuery(sparqlQuery, format, resolvePolicyAstHeader(scope));
    }
    return result;
  }

  private String runQuery(String sparqlQuery, String format, String policyAstHeader) {
    return runWithTimeout(
        () -> doExecuteSparqlQuery(sparqlQuery, format, policyAstHeader), "executeSparqlQuery");
  }

  private static boolean isRefusedLeaf(String policyAstHeader, RuntimeException failure) {
    return policyAstHeader != null
        && policyAstHeader.contains(OWNER_IN_TEAM_OPERATOR)
        && httpStatusOf(failure) == HttpSC.BAD_REQUEST_400;
  }

  /**
   * Waits for a probe already in flight rather than starting a second one; if an earlier refused
   * read already stored the downgrade, this read uses it without probing again. A Fuseki that still
   * advertises version 2 is re-probed at most once per {@link #REFUSAL_REPROBE_INTERVAL}.
   */
  private boolean reprobeDropsOwnerInTeam() {
    final ProbedCapabilities refreshed;
    reprobeLock.lock();
    try {
      refreshed = reprobeAfterARefusal(writeCapabilities.get());
    } finally {
      reprobeLock.unlock();
    }
    return !refreshed.capabilities().supportsOwnerInTeam();
  }

  private ProbedCapabilities reprobeAfterARefusal(final ProbedCapabilities current) {
    final ProbedCapabilities refreshed;
    if (current == null) {
      refreshed = storeIfUnchanged(null, probed(probeDataset(endpoint)));
    } else if (current.capabilities().supportsOwnerInTeam() && isRefusalReprobeDue()) {
      refusalReprobedAtNanos = nanoClock.getAsLong();
      refreshed = storeIfUnchanged(current, reprobe(current));
    } else {
      refreshed = current;
    }
    return refreshed;
  }

  private boolean isRefusalReprobeDue() {
    return refusalReprobedAtNanos == null
        || nanoClock.getAsLong() - refusalReprobedAtNanos >= REFUSAL_REPROBE_INTERVAL.toNanos();
  }

  private static int httpStatusOf(Throwable failure) {
    int status = -1;
    Throwable cause = failure;
    while (cause != null && status < 0) {
      if (cause instanceof QueryExceptionHTTP queryException) {
        status = queryException.getStatusCode();
      } else if (cause instanceof HttpException httpException) {
        status = httpException.getStatusCode();
      }
      cause = cause.getCause() == cause ? null : cause.getCause();
    }
    return status;
  }

  private String resolvePolicyAstHeader(AccessScope scope) {
    String header = null;
    if (KnowledgeGraphAccess.filtersFor(scope)) {
      if (!supportsPolicyAst()) {
        throw new RdfPolicyFilterUnavailableException();
      }
      PushdownPlan<String> plan =
          ListAccess.forFuseki(
              scope.subjectOrNull(),
              List.of(MetadataOperation.VIEW_BASIC),
              writeCapabilities().supportsOwnerInTeam());
      header = plan.query();
    }
    return header;
  }

  private QueryExecution openQueryExecution(Query query, String policyAstHeader) {
    QueryExecution execution;
    if (policyAstHeader == null) {
      execution = connection.query(query);
    } else {
      DatasetEndpoint info = requireDatasetEndpoint(endpoint);
      String sparqlEndpoint =
          info.serverBaseUrl() + "/" + encodePathSegment(info.datasetName()) + "/sparql";
      execution =
          QueryExecutionHTTP.service(sparqlEndpoint)
              .httpClient(queryHttpClient)
              .query(query)
              .httpHeader(FusekiWriteCapabilities.POLICY_AST, policyAstHeader)
              .build();
    }
    return execution;
  }

  /**
   * Only an unreachable or unavailable Fuseki counts toward the breaker: callers bring their own
   * queries and deadlines, and one slow query must not short-circuit every other RDF read.
   */
  @Override
  public void readQuery(
      final Query query, final long timeoutMillis, final Consumer<QueryExecution> reader) {
    throwIfCircuitOpen("readQuery");
    try (QueryExecution execution =
        connection.newQuery().query(query).timeout(timeoutMillis, TimeUnit.MILLISECONDS).build()) {
      reader.accept(execution);
      recordSuccess();
    } catch (RuntimeException exception) {
      if (isUnavailableFailure(exception)) {
        recordFailure();
      }
      throw exception;
    }
  }

  private String doExecuteSparqlQuery(String sparqlQuery, String format, String policyAstHeader) {
    Query query = QueryFactory.create(sparqlQuery);

    if (query.isSelectType()) {
      try (QueryExecution qexec = openQueryExecution(query, policyAstHeader)) {
        ResultSet results = qexec.execSelect();

        switch (format.toLowerCase()) {
          case "json":
          case "application/json":
          case "application/sparql-results+json":
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ResultSetFormatter.outputAsJSON(out, results);
            return out.toString();
          case "xml":
          case "application/xml":
          case "application/sparql-results+xml":
            return ResultSetFormatter.asXMLString(results);
          case "csv":
          case "text/csv":
            ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
            ResultSetFormatter.outputAsCSV(csvOut, results);
            return csvOut.toString();
          default:
            return ResultSetFormatter.asText(results);
        }
      }
    } else if (query.isConstructType()) {
      try (QueryExecution qexec = openQueryExecution(query, policyAstHeader)) {
        return formatModel(qexec.execConstruct(), format);
      }
    } else if (query.isAskType()) {
      try (QueryExecution qexec = openQueryExecution(query, policyAstHeader)) {
        boolean result = qexec.execAsk();
        LOG.info("ASK query result: {}", result);
        return "{\"head\": {}, \"boolean\": " + result + "}";
      }
    } else if (query.isDescribeType()) {
      try (QueryExecution qexec = openQueryExecution(query, policyAstHeader)) {
        return formatModel(qexec.execDescribe(), format);
      }
    }

    return "Unsupported query type";
  }

  private String formatModel(Model model, String format) {
    return RdfGraphSerializer.asString(model, resolveGraphFormat(format));
  }

  /**
   * Resolves a CONSTRUCT/DESCRIBE serialization, accepting short names and media types alike.
   *
   * <p>The previous chain compared against the short names only, so every caller passing a media
   * type - {@code EntityNeighborhoodTool} asks for {@code text/turtle}, {@code OntologyDescribeTool}
   * passes {@code format.mediaType()} - silently landed on the RDF/XML fallback while the surrounding
   * response still advertised {@code "format":"turtle"}. Callers got XML labelled as Turtle, which is
   * worse than an outright failure because it parses cleanly as the wrong thing. An unrecognised
   * value still falls back to RDF/XML rather than throwing, but it is logged instead of passing
   * silently.
   */
  private static RdfSerializationFormat resolveGraphFormat(String format) {
    try {
      return RdfSerializationFormat.parseOrDefault(format, RdfSerializationFormat.RDF_XML);
    } catch (IllegalArgumentException exception) {
      LOG.warn("Unrecognised RDF serialization '{}'; falling back to RDF/XML", format);
      return RdfSerializationFormat.RDF_XML;
    }
  }

  @Override
  public void executeSparqlUpdate(String sparqlUpdate) {
    throwIfCircuitOpen("executeSparqlUpdate");
    try {
      UpdateRequest request = UpdateFactory.create(sparqlUpdate);
      runWriteWithTimeout(() -> connection.update(request), "executeSparqlUpdate");
      LOG.debug("Executed SPARQL update on Fuseki");
      recordSuccess();
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to execute SPARQL update on Fuseki", e);
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw new RuntimeException("Failed to execute SPARQL update", e);
    }
  }

  /**
   * Runs a maintenance update, such as the {@code CLEAR ALL} that starts an in-place rebuild, with
   * its own budget. Fuseki cannot cancel a {@code CLEAR} once it starts, so a budget that is too
   * short only abandons a clear that still completes; the request timeout of a single entity write
   * is the wrong limit. It neither consults nor feeds the circuit breaker: a long maintenance
   * request says nothing about whether Fuseki can serve entity writes.
   *
   * <p>One that Fuseki drops before answering is sent once more, within what is left of the same
   * budget (ADR:2026-11-13-a-dropped-rdf-maintenance-clear-is-resent-once-within-its-budget).
   */
  @Override
  public void executeMaintenanceUpdate(final String sparqlUpdate, final Duration timeout) {
    final UpdateRequest request = UpdateFactory.create(sparqlUpdate);
    final long budgetMillis = Math.max(1, timeout.toMillis());
    final long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMillis);
    try {
      runWriteWithTimeout(() -> connection.update(request), "maintenanceUpdate", budgetMillis);
    } catch (RuntimeException failure) {
      final long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
      if (!isDroppedConnection(failure) || remainingMillis <= 0) {
        throw failure;
      }
      LOG.warn("Fuseki closed the connection before answering a maintenance update; resending it");
      runWriteWithTimeout(() -> connection.update(request), "maintenanceUpdate", remainingMillis);
    }
  }

  /** The connection closed under the request: read as EOF, or a reset when the close races it. */
  static boolean isDroppedConnection(final Throwable failure) {
    return ExceptionUtils.indexOfType(failure, EOFException.class) != -1
        || ExceptionUtils.indexOfType(failure, SocketException.class) != -1;
  }

  @Override
  public void loadTurtleFile(java.io.InputStream turtleStream, String graphUri) {
    throwIfCircuitOpen("loadTurtleFile");
    try {
      Model model = ModelFactory.createDefaultModel();
      model.read(turtleStream, null, "TURTLE");
      runWriteWithTimeout(
          () -> {
            try {
              connection.delete(graphUri);
            } catch (HttpException e) {
              if (e.getStatusCode() != 404) {
                throw e;
              }
            }
            connection.load(graphUri, model);
          },
          "loadTurtleFile");

      LOG.info("Loaded Turtle file into graph {} with {} triples", graphUri, model.size());
      recordSuccess();
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to load Turtle file into Fuseki", e);
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw new RuntimeException("Failed to load Turtle file", e);
    }
  }

  @Override
  public void replaceGraph(final String graphUri, final UUID releaseId, final Model model) {
    throwIfCircuitOpen("replaceGraph");
    final String graph = requireAbsoluteGraphUri(graphUri).toString();
    try {
      // A release can hold a literal over stock Fuseki's 100 KB Thrift row cap; refuse before the
      // upload so activation names the missing extension instead of failing on Fuseki's 500.
      // Graph writes are rare, so each asks the store again.
      probeDataset(endpoint);
      new ChunkedGraphReplace(new FusekiGraphStore(), graphReplaceChunkBytes).replace(graph, model);
      recordSuccess();
    } catch (RuntimeException failure) {
      if (isCircuitBreakerFailure(failure)) {
        recordFailure();
      }
      throw failure;
    }
  }

  @Override
  public List<String> getAllGraphs() {
    throwIfCircuitOpen("getAllGraphs");
    // An empty GRAPH pattern lists graph names from the index instead of matching every quad.
    String query = "SELECT ?g WHERE { GRAPH ?g { } }";
    List<String> graphs = new ArrayList<>();

    try (QueryExecution qexec = connection.query(query)) {
      ResultSet results = qexec.execSelect();
      results.forEachRemaining(
          qs -> {
            String graphUri = qs.getResource("g").getURI();
            graphs.add(graphUri);
          });
      recordSuccess();
    } catch (Exception e) {
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw e;
    }

    return graphs;
  }

  @Override
  public long getTripleCount() {
    throwIfCircuitOpen("getTripleCount");
    String query = "SELECT (COUNT(*) as ?count) WHERE { GRAPH ?g { ?s ?p ?o } }";

    try (QueryExecution qexec = connection.query(query)) {
      ResultSet results = qexec.execSelect();
      recordSuccess();
      if (results.hasNext()) {
        return results.next().getLiteral("count").getLong();
      }
    } catch (Exception e) {
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw e;
    }

    return 0;
  }

  @Override
  public long getTripleCount(final String graphUri) {
    throwIfCircuitOpen("getTripleCount");
    final Query query = graphTripleCountQuery(graphUri);
    long tripleCount = 0;
    try (QueryExecution queryExecution = connection.query(query)) {
      final ResultSet results = queryExecution.execSelect();
      if (results.hasNext()) {
        tripleCount = results.next().getLiteral("count").getLong();
      }
      recordSuccess();
    } catch (RuntimeException exception) {
      if (isCircuitBreakerFailure(exception)) {
        recordFailure();
      }
      throw exception;
    }
    return tripleCount;
  }

  static Query graphTripleCountQuery(final String graphUri) {
    final URI validatedGraphUri = requireAbsoluteGraphUri(graphUri);
    final ParameterizedSparqlString query = new ParameterizedSparqlString(GRAPH_TRIPLE_COUNT_QUERY);
    query.setIri("graph", validatedGraphUri.toASCIIString());
    return query.asQuery();
  }

  private static URI requireAbsoluteGraphUri(final String graphUri) {
    if (nullOrEmpty(graphUri) || graphUri.isBlank()) {
      throw new IllegalArgumentException("graphUri must be a valid absolute IRI");
    }
    try {
      final URI uri = URI.create(graphUri);
      if (!uri.isAbsolute()) {
        throw new IllegalArgumentException("graphUri must be a valid absolute IRI");
      }
      return uri;
    } catch (IllegalArgumentException exception) {
      throw new IllegalArgumentException("graphUri must be a valid absolute IRI", exception);
    }
  }

  @Override
  public void clearGraph(String graphUri) {
    throwIfCircuitOpen("clearGraph");
    try {
      final ParameterizedSparqlString update =
          new ParameterizedSparqlString("CLEAR SILENT GRAPH ?graph");
      update.setIri("graph", requireAbsoluteGraphUri(graphUri).toASCIIString());
      runWriteWithRetry(() -> connection.update(update.asUpdate()), "clearGraph");
      LOG.info("Cleared graph: {}", graphUri);
      recordSuccess();
    } catch (Exception e) {
      rethrowIfHeldBack(e);
      LOG.error("Failed to clear graph on Fuseki", e);
      if (isCircuitBreakerFailure(e)) {
        recordFailure();
      }
      throw new RuntimeException("Failed to clear graph", e);
    }
  }

  /**
   * Compacts the dataset this handle writes to, deleting the old generation once the new one
   * serves. Fuseki blocks writers to the dataset for the whole copy, so callers that must not lose
   * writes pause them first (see {@code RdfLiveWritePause}). Compaction is maintenance, not a
   * request: it does not consult or feed the circuit breaker, because it is most needed exactly
   * when Fuseki is struggling.
   */
  @Override
  public CompactionResult compact(final Duration maxWait) {
    return compact(maxWait, false);
  }

  @Override
  public CompactionResult compactAndAwait(final Duration warningAfter) {
    return compact(warningAfter, true);
  }

  private CompactionResult compact(final Duration maxWait, final boolean awaitCompletion) {
    final DatasetEndpoint info = requireServerInfo("compact");
    final UnaryOperator<HttpRequest.Builder> authenticate =
        builder -> authenticated(builder, info.userInfo());
    final CompactionResult result =
        awaitCompletion
            ? compaction.compactAndAwait(
                info.serverBaseUrl(), info.datasetName(), maxWait, authenticate)
            : compaction.compact(info.serverBaseUrl(), info.datasetName(), maxWait, authenticate);
    if (result.outcome() != CompactionResult.Outcome.UNSUPPORTED) {
      OntologyMetrics.recordCompaction(result.succeeded(), result.elapsed());
      logCompaction(info.datasetName(), result);
    }
    return result;
  }

  /** A compaction that does not succeed leaves the store growing until its disk fills. */
  private static void logCompaction(final String dataset, final CompactionResult result) {
    if (result.succeeded()) {
      LOG.info("Compacted RDF dataset '{}' in {} ms", dataset, result.elapsed().toMillis());
    } else {
      LOG.error(
          "Compaction of RDF dataset '{}' did not succeed ({}, task {}, after {} ms): {}",
          dataset,
          result.outcome(),
          result.taskId(),
          result.elapsed().toMillis(),
          result.detail());
    }
  }

  private HttpRequest.Builder authenticated(
      final HttpRequest.Builder builder, final String endpointUserInfo) {
    addBasicAuth(builder, username, password, endpointUserInfo);
    return builder;
  }

  /**
   * Reads the storage report of the {@code openmetadata/fuseki} image's storage extension. Stock
   * Fuseki has no such endpoint,
   * and a report that cannot be read is treated the same way: maintenance then runs on its
   * schedule only.
   */
  @Override
  public Optional<StorageFacts> storageFacts() {
    final DatasetEndpoint info = requireServerInfo("storageFacts");
    try {
      final HttpResponse<String> response =
          sendAdminRequest(
              info.serverBaseUrl() + STORAGE_REPORT_PATH,
              builder -> builder.timeout(Duration.ofSeconds(10)).GET(),
              info.userInfo());
      return response.statusCode() == 200
          ? Optional.of(parseStorageFacts(response.body()))
          : Optional.empty();
    } catch (IOException | RuntimeException exception) {
      LOG.debug("Fuseki storage report unavailable", exception);
      return Optional.empty();
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }

  static StorageFacts parseStorageFacts(final String body) {
    return JsonUtils.readValueLenient(body, StorageFacts.class);
  }

  @Override
  public boolean testConnection() {
    // testConnection is the probe used to detect when Fuseki has recovered, so
    // it must bypass the circuit breaker — otherwise we could never re-close it.
    try (QueryExecution qexec = connection.query("ASK { ?s ?p ?o }")) {
      qexec.execAsk();
      recordSuccess();
      return true;
    } catch (Exception e) {
      LOG.error("Connection test failed", e);
      return false;
    }
  }

  @Override
  public String getStorageType() {
    return "Apache Jena Fuseki";
  }

  @Override
  public void close() {
    if (connection != null) {
      connection.close();
      LOG.info("Closed connection to Fuseki server");
    }
  }

  private final class FusekiGraphStore implements ChunkedGraphReplace.GraphStore {
    @Override
    public void put(final String graph, final Model content) {
      runWriteWithRetry(() -> connection.put(graph, content), "replaceGraph");
    }

    @Override
    public void update(final String sparqlUpdate) {
      runWriteWithRetry(() -> connection.update(sparqlUpdate), "replaceGraphSwap");
    }

    @Override
    public List<String> graphs() {
      return getAllGraphs();
    }
  }
}
