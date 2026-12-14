package org.openmetadata.service.events.consumer.bootstrap;

import com.google.common.annotations.VisibleForTesting;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.events.consumer.api.ConsumerDirectory;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.ConsumerStates;
import org.openmetadata.service.events.consumer.runtime.ConsumerRuntime;
import org.openmetadata.service.events.consumer.runtime.MonotonicClock;
import org.openmetadata.service.events.consumer.runtime.RunQueues;
import org.openmetadata.service.events.consumer.runtime.RuntimeSettings;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;
import org.openmetadata.service.events.consumer.runtime.store.JdbiClaimStore;
import org.openmetadata.service.events.consumer.runtime.store.JdbiConsumerStates;
import org.openmetadata.service.events.consumer.runtime.store.JdbiLogReader;
import org.openmetadata.service.events.consumer.runtime.store.JdbiOldScheduler;
import org.openmetadata.service.events.consumer.runtime.store.JdbiPositionStore;

/**
 * Builds the change event consumer runtime, once, from the server's startup: the only class that
 * names the concrete stores, the metrics and the runtime. It clamps the workers so their share of
 * the main connection pool is at most a quarter: each worker can hold two connections, its turn's
 * and one for its reads.
 */
@Slf4j
public final class ConsumerRuntimeAssembly {
  static final int CONNECTIONS_PER_WORKER = 2;
  static final Duration RETENTION = Duration.ofDays(7);
  static final long IDLE_FOLLOW_OFFSETS = 100_000;
  static final Duration GAP_WAIT = Duration.ofSeconds(30);
  // Fixed by ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn.
  static final int RESERVED_SYSTEM_WORKERS = 1;
  static final int FEWEST_WORKERS = 2;
  static final int MOST_WORKERS = 10;
  static final Duration TURN_LENGTH = Duration.ofSeconds(5);
  static final Duration SCAN_INTERVAL = Duration.ofMillis(500);
  static final Duration LEASE = Duration.ofSeconds(30);
  static final Duration RENEW_INTERVAL = Duration.ofSeconds(5);
  static final int BACKLOG_SHARE = 4;

  private static volatile ConsumerDirectory built;

  private ConsumerRuntimeAssembly() {}

  /** What the runtime needs from the server that starts it. */
  public record Server(
      ServerContext context,
      int mainPoolSize,
      MeterRegistry registry,
      Runnable threadCleaner,
      BooleanSupplier stopping) {}

  /**
   * The runtime over OpenMetadata's own sources, then the sources {@link ServiceLoader} finds on the
   * class path, which is how another distribution adds its consumers: a source as it is found, or
   * one a {@link ConsumerSourceFactory} makes for this server.
   */
  public static ConsumerRuntime build(Server server, List<ConsumerSource> ownSources) {
    List<ConsumerSource> sources = new ArrayList<>(ownSources);
    ServiceLoader.load(ConsumerSource.class).forEach(sources::add);
    ServiceLoader.load(ConsumerSourceFactory.class)
        .forEach(factory -> sources.add(factory.on(server.context())));
    RuntimeSettings settings = settings(server.mainPoolSize());
    LOG.info(
        "Change event consumers: {} workers ({} reserved for system consumers) may hold {} of {}"
            + " connections of the main pool",
        settings.workers(),
        settings.reservedSystemWorkers(),
        settings.workers() * CONNECTIONS_PER_WORKER,
        server.mainPoolSize());
    LOG.info("Change event consumer sources: {}", sources.stream().map(Object::getClass).toList());
    ConsumerRuntime runtime =
        new ConsumerRuntime(
            new ConsumerRuntime.Stores(
                new JdbiClaimStore(server.context().jdbi(), settings.lease()),
                new JdbiPositionStore(server.context().jdbi()),
                new JdbiLogReader(server.context().jdbi()),
                new JdbiOldScheduler(server.context().jdbi())),
            sources,
            new ConsumerRuntime.Wiring(
                settings,
                new RunQueues(settings.backlogShare()),
                new MicrometerRuntimeEvents(server.registry()),
                MonotonicClock.system(),
                server.threadCleaner(),
                server.stopping()));
    built = runtime;
    return runtime;
  }

  /**
   * The consumers of the runtime this server built, for the operator endpoint; none before the
   * server built it.
   */
  public static ConsumerDirectory directory() {
    ConsumerDirectory runtime = built;
    return runtime == null ? List::of : runtime;
  }

  /** What operators see of the consumers, for code outside the runtime. */
  public static ConsumerStates states(Jdbi jdbi) {
    return new JdbiConsumerStates(jdbi);
  }

  static RuntimeSettings settings(int poolSize) {
    int workers = workersFor(poolSize);
    return RuntimeSettings.validated(
        new RuntimeSettings(
            workers,
            Math.min(RESERVED_SYSTEM_WORKERS, workers - 1),
            TURN_LENGTH,
            SCAN_INTERVAL,
            LEASE,
            RENEW_INTERVAL,
            BACKLOG_SHARE,
            RuntimeSettings.MOST_ROWS_PER_READ,
            RuntimeSettings.MOST_ROWS_PER_READ,
            RuntimeSettings.MOST_BYTES_PER_READ,
            GAP_WAIT,
            RETENTION,
            IDLE_FOLLOW_OFFSETS,
            ManagementFactory.getRuntimeMXBean().getName()));
  }

  // The workers' connections stay within a quarter of the main pool, and there are at least two,
  // so one can stay reserved for system consumers, and at most ten.
  @VisibleForTesting
  static int workersFor(int poolSize) {
    return Math.clamp(poolSize / 4 / CONNECTIONS_PER_WORKER, FEWEST_WORKERS, MOST_WORKERS);
  }
}
