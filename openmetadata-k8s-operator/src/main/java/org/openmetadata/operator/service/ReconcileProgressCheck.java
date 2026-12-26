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

package org.openmetadata.operator.service;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.KubernetesResourceList;
import io.fabric8.kubernetes.api.model.ListMeta;
import io.fabric8.kubernetes.api.model.ListOptions;
import io.fabric8.kubernetes.api.model.ListOptionsBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.Listable;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.openmetadata.operator.model.CronOMJobResource;
import org.openmetadata.operator.model.OMJobResource;
import org.openmetadata.operator.service.HealthCheckService.HealthStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Liveness signal for the operator: down while an OMJob or CronOMJob in the watched namespaces,
 * not being deleted, has had no status for longer than the grace period. Both reconcilers write a
 * status on their first pass, and both CRDs declare a status subresource so a status sent with a
 * create is dropped: a resource without one was never reconciled.
 *
 * <p>The grace counts from the later of the resource's creation and the operator's start, taken
 * as this object's construction, so build it once {@code Operator#start()} has returned. Resources
 * already waiting without a status at boot then get the whole grace from the start. A resource
 * created during startup is not covered that way: the operator reconciles every OMJob it keeps
 * again on each start, so with a very large history of finished OMJobs a new one can wait past the
 * grace, and the grace has to be raised. Creation times come from the API server's clock and "now"
 * from the operator's; the grace dwarfs normal skew.
 *
 * <p>A listing that fails with a {@link KubernetesClientException} (API unreachable, 403, 404, the
 * client's request timeout) leaves that namespace unknown and liveness up: a restart does not fix
 * it, and {@code /ready} reports an unreachable API. Any other failure ends the schedule, and
 * {@link #liveness()} then reports down, so the check cannot stop silently.
 *
 * <p>Only an operator that reconciles may run this check: a standby replica under leader election
 * would see every new resource as unreconciled. See
 * ADR:2026-12-20-operator-liveness-fails-when-omjobs-go-unreconciled.
 */
public final class ReconcileProgressCheck {

  private static final Logger LOG = LoggerFactory.getLogger(ReconcileProgressCheck.class);

  static final int MAX_SAMPLE = 5;
  static final long PAGE_SIZE = 500L;
  private static final String THREAD_NAME = "reconcile-progress-check";
  private static final String ALL_NAMESPACES = "all namespaces";
  private static final String KIND_TAG = "kind";
  private static final String OMJOB_KIND = HasMetadata.getKind(OMJobResource.class);
  private static final String CRON_OMJOB_KIND = HasMetadata.getKind(CronOMJobResource.class);

  enum Outcome {
    PROGRESSING,
    STALLED,
    UNKNOWN
  }

  /** One run's verdict. {@code sample} names at most {@link #MAX_SAMPLE} stalled resources. */
  record ProgressResult(
      Outcome outcome,
      int stalledOMJobs,
      int stalledCronOMJobs,
      int failedLists,
      List<String> sample) {}

  private final KubernetesClient client;
  private final Set<String> watchNamespaces;
  private final Duration grace;
  private final Clock clock;
  private final Instant operatorStartedAt;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(ReconcileProgressCheck::daemonThread);
  private final AtomicReference<ScheduledFuture<?>> schedule = new AtomicReference<>();
  private final AtomicReference<ProgressResult> lastResult = new AtomicReference<>();
  private final AtomicBoolean stopReported = new AtomicBoolean();
  private final AtomicInteger stalledOMJobs = new AtomicInteger();
  private final AtomicInteger stalledCronOMJobs = new AtomicInteger();
  private final AtomicLong lastSuccessEpochSeconds = new AtomicLong();
  private final Counter listFailures;

  /**
   * @param watchNamespaces the namespaces the reconcilers watch; empty means every namespace
   */
  public ReconcileProgressCheck(
      final KubernetesClient client,
      final Set<String> watchNamespaces,
      final Duration grace,
      final Clock clock,
      final MeterRegistry meterRegistry) {
    this.client = client;
    this.watchNamespaces = Set.copyOf(watchNamespaces);
    this.grace = grace;
    this.clock = clock;
    this.operatorStartedAt = clock.instant();
    this.listFailures = registerMetrics(meterRegistry);
  }

  /** Runs the check now and then {@code interval} after each run ends, on a daemon thread. */
  public void start(final Duration interval) {
    schedule.set(
        executor.scheduleWithFixedDelay(this::run, 0, interval.toMillis(), TimeUnit.MILLISECONDS));
  }

  public void stop() {
    final ScheduledFuture<?> running = schedule.get();
    if (running != null) {
      running.cancel(true);
    }
    executor.shutdownNow();
  }

  /**
   * Answers from the last run only, so a liveness probe never waits on the API server. A schedule
   * cancelled by {@link #stop()} keeps reporting the last result, so a shutdown is not a failure.
   */
  public HealthStatus liveness() {
    final ScheduledFuture<?> running = schedule.get();
    return running != null && running.state() == Future.State.FAILED
        ? failedStatus(running.exceptionNow())
        : statusOf(lastResult.get());
  }

  void run() {
    final Instant now = clock.instant();
    final boolean wasFailing = isListFailing();
    final StallTally omJobs = tally(OMJobResource.class, now, wasFailing);
    final StallTally cronOMJobs = tally(CronOMJobResource.class, now, wasFailing);
    record(resultOf(omJobs, cronOMJobs), now);
  }

  ProgressResult lastResult() {
    return lastResult.get();
  }

  /**
   * Whether the resource still has no status after its grace period, which starts at the later of
   * its creation and the operator's start.
   */
  static boolean isUnreconciled(
      final CustomResource<?, ?> resource,
      final Instant operatorStartedAt,
      final Duration grace,
      final Instant now) {
    final ObjectMeta metadata = resource.getMetadata();
    return resource.getStatus() == null
        && metadata.getDeletionTimestamp() == null
        && graceStart(metadata, operatorStartedAt).plus(grace).isBefore(now);
  }

  static ProgressResult resultOf(final StallTally omJobs, final StallTally cronOMJobs) {
    final int failedLists = omJobs.failedLists + cronOMJobs.failedLists;
    final List<String> sample =
        Stream.concat(omJobs.sample.stream(), cronOMJobs.sample.stream())
            .limit(MAX_SAMPLE)
            .toList();
    return new ProgressResult(
        outcomeOf(omJobs.stalled + cronOMJobs.stalled, failedLists),
        omJobs.stalled,
        cronOMJobs.stalled,
        failedLists,
        sample);
  }

  private static Outcome outcomeOf(final int stalled, final int failedLists) {
    final Outcome outcome;
    if (stalled > 0) {
      outcome = Outcome.STALLED;
    } else if (failedLists > 0) {
      outcome = Outcome.UNKNOWN;
    } else {
      outcome = Outcome.PROGRESSING;
    }
    return outcome;
  }

  private static Instant graceStart(final ObjectMeta metadata, final Instant operatorStartedAt) {
    final Instant created = Instant.parse(metadata.getCreationTimestamp());
    return created.isAfter(operatorStartedAt) ? created : operatorStartedAt;
  }

  private <T extends CustomResource<?, ?>> StallTally tally(
      final Class<T> type, final Instant now, final boolean wasFailing) {
    final StallTally tally = new StallTally(HasMetadata.getKind(type), wasFailing);
    if (watchNamespaces.isEmpty()) {
      tallyScope(client.resources(type).inAnyNamespace(), ALL_NAMESPACES, now, tally);
    } else {
      watchNamespaces.forEach(
          namespace ->
              tallyScope(client.resources(type).inNamespace(namespace), namespace, now, tally));
    }
    return tally;
  }

  private <T extends CustomResource<?, ?>> void tallyScope(
      final Listable<KubernetesResourceList<T>> scope,
      final String scopeName,
      final Instant now,
      final StallTally tally) {
    try {
      String continueToken = null;
      do {
        final KubernetesResourceList<T> page = scope.list(pageAfter(continueToken));
        page.getItems().stream()
            .filter(resource -> isUnreconciled(resource, operatorStartedAt, grace, now))
            .forEach(tally::addStalled);
        continueToken = continueTokenOf(page.getMetadata());
      } while (!nullOrEmpty(continueToken));
    } catch (final KubernetesClientException e) {
      tally.addFailedList(scopeName, e);
      listFailures.increment();
    }
  }

  private static ListOptions pageAfter(final String continueToken) {
    return new ListOptionsBuilder().withLimit(PAGE_SIZE).withContinue(continueToken).build();
  }

  private static String continueTokenOf(final ListMeta listMeta) {
    return listMeta == null ? null : listMeta.getContinue();
  }

  private boolean isListFailing() {
    final ProgressResult previous = lastResult.get();
    return previous != null && previous.failedLists() > 0;
  }

  private void record(final ProgressResult result, final Instant now) {
    final ProgressResult previous = lastResult.getAndSet(result);
    stalledOMJobs.set(result.stalledOMJobs());
    stalledCronOMJobs.set(result.stalledCronOMJobs());
    if (result.failedLists() == 0) {
      lastSuccessEpochSeconds.set(now.getEpochSecond());
    }
    logTransition(previous, result);
  }

  private void logTransition(final ProgressResult previous, final ProgressResult current) {
    final boolean wasStalled = previous != null && previous.outcome() == Outcome.STALLED;
    final boolean isStalled = current.outcome() == Outcome.STALLED;
    if (isStalled && !wasStalled) {
      LOG.warn("Failing liveness: {}", messageOf(current));
    } else if (wasStalled && !isStalled) {
      LOG.info("Liveness is up again: {}", messageOf(current));
    }
  }

  private HealthStatus statusOf(final ProgressResult result) {
    return result == null
        ? new HealthStatus(true, true, "No reconcile progress check has completed yet")
        : new HealthStatus(
            result.outcome() != Outcome.STALLED, result.failedLists() == 0, messageOf(result));
  }

  private String messageOf(final ProgressResult result) {
    return switch (result.outcome()) {
      case STALLED -> String.format(
          "%d %s and %d %s resources have had no status for more than %ds: %s",
          result.stalledOMJobs(),
          OMJOB_KIND,
          result.stalledCronOMJobs(),
          CRON_OMJOB_KIND,
          grace.toSeconds(),
          String.join(", ", result.sample()));
      case UNKNOWN -> String.format(
          "Could not list %s or %s resources (%d failed listings); liveness stays up",
          OMJOB_KIND, CRON_OMJOB_KIND, result.failedLists());
      case PROGRESSING -> String.format(
          "No %s or %s has gone without a status for more than %ds",
          OMJOB_KIND, CRON_OMJOB_KIND, grace.toSeconds());
    };
  }

  private HealthStatus failedStatus(final Throwable cause) {
    if (stopReported.compareAndSet(false, true)) {
      LOG.error("Reconcile progress check stopped; failing liveness", cause);
    }
    return new HealthStatus(false, true, "Reconcile progress check stopped: " + cause);
  }

  private Counter registerMetrics(final MeterRegistry meterRegistry) {
    registerStalledGauge(meterRegistry, OMJOB_KIND, stalledOMJobs);
    registerStalledGauge(meterRegistry, CRON_OMJOB_KIND, stalledCronOMJobs);
    Gauge.builder(
            "omjob_operator_progress_check_last_success_timestamp_seconds",
            lastSuccessEpochSeconds,
            AtomicLong::get)
        .description("When every listing of a reconcile progress check last succeeded")
        .register(meterRegistry);
    return Counter.builder("omjob_operator_progress_check_failures")
        .description("Listings of OMJobs or CronOMJobs that failed during a progress check")
        .register(meterRegistry);
  }

  private static void registerStalledGauge(
      final MeterRegistry meterRegistry, final String kind, final AtomicInteger stalled) {
    Gauge.builder("omjob_operator_unreconciled_resources", stalled, AtomicInteger::get)
        .description("Resources without a status past the reconcile progress grace period")
        .tag(KIND_TAG, kind)
        .register(meterRegistry);
  }

  private static Thread daemonThread(final Runnable runnable) {
    final Thread thread = new Thread(runnable, THREAD_NAME);
    thread.setDaemon(true);
    return thread;
  }

  /** Stalled resources of one kind across namespaces and pages, with a bounded sample. */
  static final class StallTally {
    private final String kind;
    private final boolean wasFailing;
    private final List<String> sample = new ArrayList<>(MAX_SAMPLE);
    private int stalled;
    private int failedLists;

    StallTally(final String kind, final boolean wasFailing) {
      this.kind = kind;
      this.wasFailing = wasFailing;
    }

    void addStalled(final HasMetadata resource) {
      stalled++;
      if (sample.size() < MAX_SAMPLE) {
        final ObjectMeta metadata = resource.getMetadata();
        sample.add(kind + " " + metadata.getNamespace() + "/" + metadata.getName());
      }
    }

    void addFailedList(final String scopeName, final KubernetesClientException e) {
      failedLists++;
      if (wasFailing) {
        LOG.debug("Still cannot list {} resources in {}: {}", kind, scopeName, e.getMessage());
      } else {
        LOG.warn(
            "Cannot list {} resources in {} to check reconcile progress; liveness stays up: {}",
            kind,
            scopeName,
            e.getMessage());
      }
    }
  }
}
