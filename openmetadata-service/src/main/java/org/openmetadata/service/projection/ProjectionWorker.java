/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.projection;

import io.dropwizard.lifecycle.Managed;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.config.ProjectionJournalConfiguration;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.projection.ProjectionWorkStore.Claim;

/**
 * Runs expansion, delivery and retention for every target, on every server: claims are leased in
 * the database and taken with {@code SKIP LOCKED}, so servers split the work instead of repeating
 * it, and a server that dies leaves its claims to the others when their leases end.
 */
@Slf4j
public final class ProjectionWorker implements Managed {
  // A pass that found work runs again at once, up to this many times before it yields.
  private static final int MAX_BUSY_PASSES = 50;
  private static final Duration MAINTENANCE_INTERVAL = Duration.ofMinutes(1);
  private static final int RETENTION_ROW_BUDGET = 1000;
  private static final int MAX_RETENTION_PAGES = 100;

  private final Jdbi jdbi;
  private final ConnectionType dialect;
  private final ProjectionClock clock;
  private final ProjectionJournalConfiguration config;
  private final Set<ProjectionTarget> targets;
  private final ProjectionExpander expander;
  private final ProjectionWorkStore work;
  private final Map<ProjectionTarget, ProjectionDelivery> deliveries;
  private final ProjectionJournalRetention retention;
  private final MeterRegistry meters;
  private final Map<ProjectionTarget, Health> health = new EnumMap<>(ProjectionTarget.class);
  private ScheduledExecutorService executor;
  private volatile boolean stopping;
  private long nextMaintenance;

  ProjectionWorker(
      final Jdbi jdbi,
      final ConnectionType dialect,
      final ProjectionClock clock,
      final ProjectionJournalConfiguration config,
      final Set<ProjectionTarget> targets,
      final ProjectionExpander expander,
      final ProjectionWorkStore work,
      final Map<ProjectionTarget, ProjectionDelivery> deliveries,
      final ProjectionJournalRetention retention,
      final MeterRegistry meters) {
    this.jdbi = Objects.requireNonNull(jdbi);
    this.dialect = Objects.requireNonNull(dialect);
    this.clock = Objects.requireNonNull(clock);
    this.config = Objects.requireNonNull(config);
    this.targets = Set.copyOf(targets);
    this.expander = Objects.requireNonNull(expander);
    this.work = Objects.requireNonNull(work);
    this.deliveries = Map.copyOf(deliveries);
    this.retention = Objects.requireNonNull(retention);
    this.meters = Objects.requireNonNull(meters);
    targets.forEach(target -> health.put(target, new Health(target)));
  }

  /**
   * The worker for a journal {@link ProjectionCapture#install} returned; it serves the targets
   * {@code deliveries} names.
   */
  public static ProjectionWorker create(
      final Jdbi jdbi,
      final ConnectionType dialect,
      final ProjectionClock clock,
      final ProjectionJournal journal,
      final ProjectionJournalConfiguration config,
      final ProjectionSources sources,
      final Map<ProjectionTarget, ProjectionDelivery> deliveries) {
    final ProjectionWorkStore work = new ProjectionWorkStore(jdbi, clock, dialect);
    final ProjectionExpander expander =
        new ProjectionExpander(
            jdbi,
            journal,
            work,
            sources,
            new EntityPrefixMembers(jdbi, dialect),
            new ProjectionOwnerLookup(jdbi),
            new RelationshipSnapshotStore(jdbi, journal, dialect),
            new TagUsageSnapshotStore(jdbi, journal),
            new FieldRelationshipSnapshotStore(jdbi, journal),
            new ExtensionSnapshotStore(jdbi, journal, dialect));
    return new ProjectionWorker(
        jdbi,
        dialect,
        clock,
        config,
        deliveries.keySet(),
        expander,
        work,
        deliveries,
        new ProjectionJournalRetention(jdbi, clock),
        Metrics.globalRegistry);
  }

  @Override
  public void start() {
    stopping = false;
    health.values().forEach(Health::register);
    executor =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              final Thread thread = new Thread(runnable, "projection-worker");
              thread.setDaemon(true);
              return thread;
            });
    executor.scheduleWithFixedDelay(
        this::runSafely, 0, config.getPollIntervalMillis(), TimeUnit.MILLISECONDS);
  }

  @Override
  public void stop() throws InterruptedException {
    stopping = true;
    if (executor != null) {
      executor.shutdown();
      if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
        executor.shutdownNow();
      }
    }
    health.values().forEach(Health::unregister);
  }

  private void runSafely() {
    try {
      maintainIfDue();
      int passes = 0;
      while (!stopping && runPass() && ++passes < MAX_BUSY_PASSES) {
        // The pass found work; keep going until the backlog is drained or the pass budget is used.
      }
    } catch (RuntimeException failure) {
      // A failure must not cancel the schedule: scheduleWithFixedDelay stops on a thrown exception.
      LOG.warn("Projection worker pass failed", failure);
    }
  }

  /** One pass over every target, as the schedule runs it; returns whether it found any work. */
  public boolean runPass() {
    final Duration lease = Duration.ofSeconds(config.getLeaseSeconds());
    boolean busy = false;
    for (final ProjectionTarget target : targets) {
      busy |= expander.expand(target, config.getExpansionBatchSize(), lease) > 0;
    }
    for (final ProjectionTarget target : targets) {
      busy |= deliver(target, lease) > 0;
    }
    return busy;
  }

  private int deliver(final ProjectionTarget target, final Duration lease) {
    final List<Claim> claims =
        work.claim(
            target, ProjectionExpander.LIVE_GENERATION, config.getDeliveryBatchSize(), lease);
    final Map<String, List<Claim>> byType = new LinkedHashMap<>();
    claims.forEach(
        claim ->
            byType.computeIfAbsent(claim.key().entityType(), type -> new ArrayList<>()).add(claim));
    final ProjectionDelivery delivery = deliveries.get(target);
    byType.forEach((type, typed) -> settle(delivery, type, typed));
    return claims.size();
  }

  private void settle(
      final ProjectionDelivery delivery, final String entityType, final List<Claim> claims) {
    final List<UUID> ids = claims.stream().map(claim -> claim.key().entityId()).toList();
    Set<UUID> failed;
    String reason;
    try {
      failed = delivery.deliver(entityType, ids);
      reason = delivery.target() + " rejected the " + entityType + " projection";
    } catch (RuntimeException failure) {
      LOG.warn(
          "Delivering {} {} entities to {} failed",
          ids.size(),
          entityType,
          delivery.target(),
          failure);
      failed = Set.copyOf(ids);
      reason = String.valueOf(failure);
    }
    for (final Claim claim : claims) {
      if (!failed.contains(claim.key().entityId())) {
        work.complete(claim);
      } else if (claim.attempts() + 1 >= config.getMaxDeliveryAttempts()) {
        work.retry(claim, reason, ProjectionBackoff.QUARANTINE, true);
      } else {
        work.retry(claim, reason, ProjectionBackoff.delay(claim.attempts()), false);
      }
    }
  }

  private void maintainIfDue() {
    final long now = System.currentTimeMillis();
    if (now < nextMaintenance) {
      return;
    }
    nextMaintenance = now + MAINTENANCE_INTERVAL.toMillis();
    clock.synchronize(jdbi, dialect);
    purgeDeliveredFacts();
    health.values().forEach(Health::refresh);
  }

  private void purgeDeliveredFacts() {
    final Duration age = Duration.ofHours(config.getRetentionHours());
    long cursor = 0;
    for (int page = 0; page < MAX_RETENTION_PAGES && !stopping; page++) {
      final ProjectionJournalRetention.Result result =
          retention.purgePage(age, cursor, RETENTION_ROW_BUDGET);
      if (result.endOfPass()) {
        return;
      }
      cursor = result.nextCursor();
    }
  }

  /**
   * Backlog and quarantine per target, refreshed once a minute and read by the gauges. The gauges
   * live while the worker runs: the registry keeps the first gauge registered under a name and
   * tags, so a worker started after another one stopped would otherwise report the stopped one's
   * values.
   */
  private final class Health {
    private final ProjectionTarget target;
    private final AtomicLong pendingFacts = new AtomicLong();
    private final AtomicLong pendingEntities = new AtomicLong();
    private final AtomicLong quarantinedEntities = new AtomicLong();
    private final AtomicLong oldestPendingFactAgeSeconds = new AtomicLong();
    private final List<Gauge> gauges = new ArrayList<>();

    Health(final ProjectionTarget target) {
      this.target = target;
    }

    void register() {
      unregister();
      gauge("om_projection_pending_facts", pendingFacts);
      gauge("om_projection_pending_entities", pendingEntities);
      gauge("om_projection_quarantined_entities", quarantinedEntities);
      gauge("om_projection_oldest_pending_fact_age_seconds", oldestPendingFactAgeSeconds);
    }

    void unregister() {
      gauges.forEach(meters::remove);
      gauges.clear();
    }

    private void gauge(final String name, final AtomicLong value) {
      gauges.add(
          Gauge.builder(name, value, AtomicLong::get)
              .tag("target", target.name())
              .register(meters));
    }

    void refresh() {
      jdbi.useHandle(
          handle -> {
            pendingFacts.set(
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM metadata_projection_consumer"
                            + " WHERE target = :target AND completed = FALSE")
                    .bind("target", target.name())
                    .mapTo(Long.class)
                    .one());
            final long oldest =
                handle
                    .createQuery(
                        "SELECT COALESCE(MIN(m.createdAt), 0) FROM metadata_projection_consumer c"
                            + " JOIN metadata_projection_mutation m ON m.id = c.mutationId"
                            + " WHERE c.target = :target AND c.completed = FALSE")
                    .bind("target", target.name())
                    .mapTo(Long.class)
                    .one();
            oldestPendingFactAgeSeconds.set(
                oldest == 0 ? 0 : Math.max(0, (clock.millis() - oldest) / 1000));
          });
      pendingEntities.set(work.pending(target, ProjectionExpander.LIVE_GENERATION));
      quarantinedEntities.set(work.uncertain(target, ProjectionExpander.LIVE_GENERATION));
    }
  }
}
