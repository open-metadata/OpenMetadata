package org.openmetadata.service.events.consumer.runtime;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.alerting.consumer.AlertConsumerSource;
import org.openmetadata.service.alerting.consumer.AlertParts;
import org.openmetadata.service.events.consumer.ServerStopping;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.bootstrap.ServerContext;
import org.openmetadata.service.events.consumer.runtime.metrics.MicrometerRuntimeEvents;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.store.JdbiLogReader;
import org.openmetadata.service.events.consumer.runtime.store.JdbiPositionStore;
import org.openmetadata.service.events.consumer.runtime.store.PausedClaims;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.util.PerRequestContextCleaner;

/**
 * Runs turns of an alert on the calling thread, through the runtime's own turn runner, stores and
 * alert source, as a server's worker runs them. No OpenMetadata test uses it: OpenMetadata's ITs
 * let the server's runtime deliver. It remains only for Collate's report and credit ITs, which
 * replace mail, Slack, PDF rendering and the credit pool with static mocks that reach only the
 * test's thread. The alert is paused, so the server's runtime leaves it to the test; its lease is
 * still taken and fenced like any other turn's.
 */
// TODO(issue): Collate report ITs reach Slack and the chart renderer through fakes at the network
// boundary, so the server's runtime delivers them and DirectTurn and PausedClaims are deleted
public final class DirectTurn {
  private static final Duration LEASE = Duration.ofSeconds(30);
  private static final Duration TURN = Duration.ofSeconds(60);
  private static final String SERVER = "direct-turn";
  private static final int MOST_PARKS = 60;

  /** How a turn ended. */
  public enum Ended {
    /** The consumer ended its turn, caught up or with more work. */
    ENDED,
    /** The consumer parked: a target it sends to is not due yet. */
    PARKED,
    /** Another turn held the lease, or the alert is gone. */
    SKIPPED,
    /** The lease was lost before the final commit. */
    LOST,
    /** The consumer failed; the turn committed nothing more. */
    FAILED
  }

  private DirectTurn() {}

  /**
   * Turns of the alert until one ends without parking, each started once the time its predecessor
   * parked until has come, as the server's runtime runs a paced alert.
   */
  public static Ended runUntilNotParked(EventSubscription alert) {
    TurnRunner.Outcome outcome = turn(alert);
    for (int parked = 0; parked < MOST_PARKS && endedOf(outcome) == Ended.PARKED; parked++) {
      waitUntil(((TurnResult.ParkedUntil) ((TurnRunner.Outcome.Ended) outcome).result()).when());
      outcome = turn(alert);
    }
    return endedOf(outcome);
  }

  private static void waitUntil(Instant when) {
    long millis = Math.max(0, when.toEpochMilli() - System.currentTimeMillis());
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while a paced alert was parked", interrupted);
    }
  }

  private static TurnRunner.Outcome turn(EventSubscription alert) {
    Jdbi jdbi = Entity.getJdbi();
    LogReader reader = new JdbiLogReader(jdbi);
    RuntimeEvents events = new MicrometerRuntimeEvents(new SimpleMeterRegistry());
    TurnRunner runner =
        new TurnRunner(
            new TurnRunner.Ports(claims(jdbi), new JdbiPositionStore(jdbi), reader),
            new TurnRunner.Parts(
                new LeaseRenewer(MonotonicClock.system(), events),
                new Backoff(() -> 0.5),
                MonotonicClock.system(),
                events,
                PerRequestContextCleaner::clear),
            settings(),
            ServerStopping::isSet,
            () -> 0L);
    ChangeEventConsumer consumer = source(jdbi).build(definitionOf(alert, jdbi));
    return runner.run(new ConsumerSlot(consumer), reader.newestOffset());
  }

  // Takes a paused consumer too, which the server's runtime leaves alone.
  private static ClaimStore claims(Jdbi jdbi) {
    return new PausedClaims(
        jdbi,
        LEASE,
        Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
            ? ConnectionType.MYSQL
            : ConnectionType.POSTGRES);
  }

  private static AlertConsumerSource source(Jdbi jdbi) {
    return new AlertConsumerSource(
        new ServerContext(jdbi, OpenMetadataApplicationConfigHolder.getInstance()),
        AlertParts.stored());
  }

  // The listed definition when the alert is enabled; otherwise one from the alert as read.
  private static ConsumerDefinition definitionOf(EventSubscription alert, Jdbi jdbi) {
    ConsumerKey key = new ConsumerKey(alert.getId().toString());
    return source(jdbi).list().stream()
        .filter(definition -> definition.key().equals(key))
        .findFirst()
        .orElseGet(
            () ->
                new ConsumerDefinition(
                    key, String.valueOf(alert.getUpdatedAt()), Priority.STANDARD));
  }

  private static Ended endedOf(TurnRunner.Outcome outcome) {
    return switch (outcome) {
      case TurnRunner.Outcome.Ended ended -> ended.result() instanceof TurnResult.ParkedUntil
          ? Ended.PARKED
          : Ended.ENDED;
      case TurnRunner.Outcome.Skipped skipped -> Ended.SKIPPED;
      case TurnRunner.Outcome.Lost lost -> Ended.LOST;
      case TurnRunner.Outcome.Failed failed -> Ended.FAILED;
    };
  }

  private static RuntimeSettings settings() {
    return RuntimeSettings.validated(
        new RuntimeSettings(
            2,
            1,
            TURN,
            Duration.ofSeconds(1),
            LEASE,
            Duration.ofSeconds(5),
            4,
            RuntimeSettings.MOST_ROWS_PER_READ,
            RuntimeSettings.MOST_ROWS_PER_READ,
            RuntimeSettings.MOST_BYTES_PER_READ,
            Duration.ofSeconds(30),
            Duration.ofDays(7),
            100_000,
            SERVER));
  }
}
