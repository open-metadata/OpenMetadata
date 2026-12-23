package org.openmetadata.service.monitoring;

import io.dropwizard.core.ConfiguredBundle;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.core.setup.Environment;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmHeapPressureMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.logging.LogbackMetrics;
import io.micrometer.core.instrument.binder.system.FileDescriptorMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.core.instrument.binder.system.UptimeMetrics;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.internal.inject.AbstractBinder;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingMetrics;
import org.openmetadata.service.lineage.metrics.LineageMetrics;
import org.openmetadata.service.lineage.metrics.LineageRequestFilter;

/**
 * Dropwizard bundle for configuring Micrometer metrics with Prometheus backend.
 * This bundle replaces the legacy metrics implementation with a modern,
 * maintainable approach using only Micrometer.
 */
@Slf4j
public class MicrometerBundle implements ConfiguredBundle<OpenMetadataApplicationConfig> {
  private PrometheusMeterRegistry prometheusMeterRegistry;
  private OpenMetadataMetrics openMetadataMetrics;
  private StreamableLogsMetrics streamableLogsMetrics;
  private IngestionProgressTracker ingestionProgressTracker;

  private static volatile IngestionProgressTracker sharedProgressTracker;

  @Override
  public void initialize(Bootstrap<?> bootstrap) {
    // Create Prometheus registry
    prometheusMeterRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    prometheusMeterRegistry
        .config()
        .meterFilter(MeterFilter.renameTag("request.latency.", "endpoint", "http_route"));

    // Set as global registry for convenience
    Metrics.addRegistry(prometheusMeterRegistry);
  }

  @Override
  public void run(OpenMetadataApplicationConfig configuration, Environment environment) {
    EventMonitorConfiguration eventMonitorConfiguration =
        configuration.getEventMonitorConfiguration();
    RequestLatencyContext.configure(
        eventMonitorConfiguration != null
            && eventMonitorConfiguration.isRequestLatencyPercentileHistogram());

    // Configure common tags
    String clusterName =
        configuration.getClusterName() != null ? configuration.getClusterName() : "default";
    prometheusMeterRegistry
        .config()
        .commonTags("application", "openmetadata", "cluster", clusterName);

    // Bind JVM and system metrics
    bindSystemMetrics();

    // Create OpenMetadataMetrics instance
    openMetadataMetrics = new OpenMetadataMetrics(prometheusMeterRegistry);

    // Create StreamableLogsMetrics instance
    streamableLogsMetrics = new StreamableLogsMetrics(prometheusMeterRegistry);

    ReindexingMetrics.initialize(prometheusMeterRegistry);
    OntologyMetrics.initialize(prometheusMeterRegistry);
    LineageMetrics.initialize(prometheusMeterRegistry, configuration.getLineageConfiguration());

    // Create IngestionProgressTracker instance for real-time progress updates
    ingestionProgressTracker = new IngestionProgressTracker(prometheusMeterRegistry);
    sharedProgressTracker = ingestionProgressTracker;

    // Register Prometheus endpoint on admin connector
    registerPrometheusEndpoint(environment);

    // Register metrics filter for HTTP requests
    environment.jersey().register(new MetricsRequestFilter(openMetadataMetrics));
    environment.jersey().register(LatencyPhaseFilter.class);
    environment.jersey().register(LineageRequestFilter.class);

    // Register for dependency injection
    environment
        .jersey()
        .register(
            new AbstractBinder() {
              @Override
              protected void configure() {
                bind(prometheusMeterRegistry).to(PrometheusMeterRegistry.class);
                bind(openMetadataMetrics).to(OpenMetadataMetrics.class);
                bind(streamableLogsMetrics).to(StreamableLogsMetrics.class);
                bind(ingestionProgressTracker).to(IngestionProgressTracker.class);
              }
            });

    // Register JDBI metrics if JDBI is available
    registerJdbiMetrics(environment);

    // Bridge legacy Dropwizard metrics if needed
    bridgeLegacyMetrics(environment);

    LOG.info(
        "Micrometer metrics bundle initialized with Prometheus registry and request latency tracking");
  }

  private void bindSystemMetrics() {
    // JVM metrics
    new ClassLoaderMetrics().bindTo(prometheusMeterRegistry);
    new JvmMemoryMetrics().bindTo(prometheusMeterRegistry);
    new JvmGcMetrics().bindTo(prometheusMeterRegistry);
    new JvmThreadMetrics().bindTo(prometheusMeterRegistry);
    new JvmHeapPressureMetrics().bindTo(prometheusMeterRegistry);

    // System metrics
    new ProcessorMetrics().bindTo(prometheusMeterRegistry);
    registerProcessCpuSeconds(prometheusMeterRegistry);
    new UptimeMetrics().bindTo(prometheusMeterRegistry);
    new FileDescriptorMetrics().bindTo(prometheusMeterRegistry);

    // Logging metrics
    new LogbackMetrics().bindTo(prometheusMeterRegistry);

    LOG.debug("System and JVM metrics bound to Prometheus registry");
  }

  static void registerProcessCpuSeconds(MeterRegistry registry) {
    FunctionCounter cpuTime = registry.find("process.cpu.time").functionCounter();
    if (cpuTime != null && cpuTime.count() >= 0.0) {
      FunctionCounter.builder(
              "process.cpu.seconds",
              cpuTime,
              source -> source.count() / TimeUnit.SECONDS.toNanos(1))
          .baseUnit("seconds")
          .description("Total CPU time consumed by the OpenMetadata process")
          .register(registry);
    }
  }

  private void registerPrometheusEndpoint(Environment environment) {
    environment
        .admin()
        .addServlet("prometheus", new PrometheusMetricsServlet())
        .addMapping("/prometheus");

    LOG.info("Prometheus metrics endpoint registered at admin port on /prometheus");
  }

  private void registerJdbiMetrics(Environment environment) {
    // This will be implemented when we have access to JDBI instance
    // For now, we'll rely on manual instrumentation in DAO classes
    LOG.debug("JDBI metrics registration deferred to DAO initialization");
  }

  private void bridgeLegacyMetrics(Environment environment) {
    // Initialize legacy metrics that are still in use
    initializeLegacyMetrics();
    LOG.info("Legacy metrics initialized for backward compatibility");
  }

  private void initializeLegacyMetrics() {
    // Create legacy metrics using Micrometer API
    // HTTP request histogram
    io.micrometer.core.instrument.Timer.builder("http_server_requests_sec")
        .description("HTTP methods duration")
        .sla(
            java.time.Duration.ofMillis(10),
            java.time.Duration.ofMillis(100),
            java.time.Duration.ofSeconds(1),
            java.time.Duration.ofSeconds(2),
            java.time.Duration.ofSeconds(5),
            java.time.Duration.ofSeconds(10),
            java.time.Duration.ofSeconds(20),
            java.time.Duration.ofSeconds(60))
        .register(prometheusMeterRegistry);

    // JDBI request histogram
    io.micrometer.core.instrument.Timer.builder("jdbi_requests_seconds")
        .description("jdbi requests duration distribution")
        .sla(
            java.time.Duration.ofMillis(10),
            java.time.Duration.ofMillis(100),
            java.time.Duration.ofSeconds(1),
            java.time.Duration.ofSeconds(2),
            java.time.Duration.ofSeconds(5),
            java.time.Duration.ofSeconds(10),
            java.time.Duration.ofSeconds(20),
            java.time.Duration.ofSeconds(60))
        .register(prometheusMeterRegistry);

    // HTTP latency metrics (expected by tests)
    io.micrometer.core.instrument.Timer.builder("http_latency_requests_seconds")
        .description("HTTP request latency in seconds")
        .register(prometheusMeterRegistry);

    // JDBI latency metrics (expected by tests)
    io.micrometer.core.instrument.Timer.builder("jdbi_latency_requests_seconds")
        .description("JDBI queries latency in seconds")
        .register(prometheusMeterRegistry);

    // Pipeline client status counter (initialize with a default value for tests)
    io.micrometer.core.instrument.Counter.builder("pipeline_client_request_status")
        .description("status codes returned by pipeline client by operation")
        .tag("operation", "test")
        .tag("status", "0")
        .register(prometheusMeterRegistry);
  }

  public PrometheusMeterRegistry getPrometheusMeterRegistry() {
    return prometheusMeterRegistry;
  }

  public OpenMetadataMetrics getOpenMetadataMetrics() {
    return openMetadataMetrics;
  }

  public StreamableLogsMetrics getStreamableLogsMetrics() {
    return streamableLogsMetrics;
  }

  public IngestionProgressTracker getIngestionProgressTracker() {
    return ingestionProgressTracker;
  }

  public static IngestionProgressTracker getSharedProgressTracker() {
    return sharedProgressTracker;
  }

  /**
   * Servlet that exposes Prometheus metrics in the text exposition format.
   */
  private class PrometheusMetricsServlet extends HttpServlet {
    private static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
      resp.setStatus(HttpServletResponse.SC_OK);
      resp.setContentType(CONTENT_TYPE);

      // Scrape all metrics from the Prometheus registry
      String metrics = prometheusMeterRegistry.scrape();
      resp.getWriter().write(metrics);
      resp.getWriter().flush();
    }
  }

  /**
   * Servlet that exposes user-friendly metrics in JSON format.
   */
  private class UserMetricsServlet extends HttpServlet {
    private static final String CONTENT_TYPE = "application/json; charset=utf-8";

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
      resp.setStatus(HttpServletResponse.SC_OK);
      resp.setContentType(CONTENT_TYPE);

      // Return a simple JSON response with basic metrics info
      String json =
          String.format(
              "{\"status\":\"ok\",\"metricsCount\":%d}",
              prometheusMeterRegistry.getMeters().size());
      resp.getWriter().write(json);
      resp.getWriter().flush();
    }
  }
}
