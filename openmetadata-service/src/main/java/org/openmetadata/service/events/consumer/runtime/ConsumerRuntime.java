package org.openmetadata.service.events.consumer.runtime;

import com.google.common.annotations.VisibleForTesting;
import io.dropwizard.lifecycle.Managed;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerDirectory;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerSignals;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.ConsumerStates;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.runtime.port.ClaimRow;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.ConsumerPosition;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.OldScheduler;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;

/**
 * Drives every change event consumer on this server: one scanner that finds the consumers with
 * work, workers that run their turns, and a renewer that keeps running turns' leases alive. It
 * holds no connection between statements. Stopping ends each turn after its event in progress,
 * whose final commit hands the consumer over at once.
 */
@Slf4j
public final class ConsumerRuntime implements Managed, ConsumerSignals, ConsumerDirectory {
  private static final int REFRESH_EVERY_ROUNDS = 5;

  private final RuntimeSettings settings;
  private final RuntimeEvents events;
  private final MonotonicClock clock;
  private final PositionStore positions;
  private final ClaimStore claims;
  private final ConsumerCatalog catalog;
  private final LogTail tail;
  private final WorkFinder finder;
  private final RunQueues queues;
  private final LeaseRenewer renewer;
  private final TurnRunner runner;
  private final WorkerPool workers;
  private final Semaphore scanNow = new Semaphore(0);
  private final AtomicBoolean stopping = new AtomicBoolean();
  private final BooleanSupplier serverStopping;
  private final ScheduledExecutorService renewals =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().name("change-event-consumer-renewer").daemon(true).factory());
  private final ScheduledExecutorService janitor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().name("change-event-consumer-janitor").daemon(true).factory());
  private final AtomicLong failovers = new AtomicLong();
  private final Handover handover;
  private final QuartzLeftoverJanitor leftovers;
  private Thread scanner;
  private long rounds;

  public ConsumerRuntime(Stores stores, List<ConsumerSource> sources, Wiring wiring) {
    this.settings = RuntimeSettings.validated(wiring.settings());
    this.events = wiring.events();
    this.clock = wiring.clock();
    this.positions = stores.positions();
    this.claims = stores.claims();
    this.serverStopping = wiring.serverStopping();
    this.catalog =
        new ConsumerCatalog(sources, stores.claims(), stores.positions(), stores.reader(), events);
    this.tail = new LogTail(stores.reader(), settings, events, this::lowestLogPosition);
    this.finder = new WorkFinder(stores.claims(), settings.idleFollowOffsets());
    this.queues = wiring.queues();
    this.renewer = new LeaseRenewer(clock, events);
    this.runner =
        new TurnRunner(
            new TurnRunner.Ports(stores.claims(), stores.positions(), stores.reader()),
            new TurnRunner.Parts(
                renewer,
                new Backoff(() -> ThreadLocalRandom.current().nextDouble()),
                clock,
                events,
                wiring.threadCleaner()),
            settings,
            this::isStopping,
            failovers::get);
    this.workers =
        new WorkerPool(queues, settings.workers(), settings.reservedSystemWorkers(), this::turn);
    this.handover = new Handover(stores.oldScheduler(), events);
    this.leftovers = new QuartzLeftoverJanitor(stores.oldScheduler());
  }

  /**
   * The runtime's storage, and the rows of the previous release's alert scheduler it hands over
   * from.
   */
  public record Stores(
      ClaimStore claims, PositionStore positions, LogReader reader, OldScheduler oldScheduler) {
    /** For a runtime with no previous release to hand over from. */
    public Stores(ClaimStore claims, PositionStore positions, LogReader reader) {
      this(claims, positions, reader, OldScheduler.NONE);
    }
  }

  /**
   * What the runtime is given: settings, the queues its workers take turns from, where it reports,
   * its clock, how to clear a worker's thread-local state around a turn, and whether the server is
   * stopping.
   */
  public record Wiring(
      RuntimeSettings settings,
      RunQueues queues,
      RuntimeEvents events,
      MonotonicClock clock,
      Runnable threadCleaner,
      BooleanSupplier serverStopping) {}

  @Override
  public void start() {
    catalog.refresh();
    scanner =
        Thread.ofPlatform().name("change-event-consumer-scanner").daemon(true).start(this::scan);
    long renewMillis = settings.renewInterval().toMillis();
    renewals.scheduleWithFixedDelay(
        renewer::renewAll, renewMillis, renewMillis, TimeUnit.MILLISECONDS);
    workers.start();
    long sweepMinutes = QuartzLeftoverJanitor.EVERY.toMinutes();
    janitor.scheduleWithFixedDelay(leftovers::sweep, 0, sweepMinutes, TimeUnit.MINUTES);
    LOG.info(
        "Change event consumer runtime started on {} with {} workers",
        settings.server(),
        settings.workers());
  }

  @Override
  public void stop() throws InterruptedException {
    stopping.set(true);
    scanNow.release();
    workers.stop(settings.lease());
    renewals.shutdownNow();
    janitor.shutdownNow();
    if (scanner != null) {
      scanner.join(settings.scanInterval().toMillis() * 4);
    }
  }

  @Override
  public void eventsWritten() {
    scanNow.release();
  }

  @Override
  public void wake(ConsumerKey key) {
    catalog.slot(key).ifPresent(slot -> queue(slot, RunQueues.Queue.FRESH));
  }

  /**
   * Every consumer this server's catalog holds, with its committed position, its lag as this
   * server's last scan measured it, and its claim row as every server sees it; then every consumer
   * a source lists that this server cannot build, as not runnable.
   */
  @Override
  public List<ConsumerView> consumers() {
    Map<ConsumerKey, Long> committed =
        positions.readAll().stream()
            .collect(Collectors.toMap(ConsumerPosition::key, ConsumerPosition::offset));
    Map<ConsumerKey, ClaimRow> rows =
        claims.readAll().stream().collect(Collectors.toMap(ClaimRow::key, Function.identity()));
    long now = clock.nanos();
    return Stream.concat(
            catalog.slots().stream().map(slot -> view(slot, committed, rows.get(slot.key()), now)),
            catalog.notRunnable().stream()
                .map(definition -> notRunnable(definition, committed, rows.get(definition.key()))))
        .toList();
  }

  // Its kind is not known without building it: it shows as a log consumer with no lag.
  private static ConsumerView notRunnable(
      ConsumerDefinition definition, Map<ConsumerKey, Long> committed, ClaimRow row) {
    Long position = committed.get(definition.key());
    return new ConsumerView(
        definition.key(),
        definition.priority(),
        false,
        position == null ? OptionalLong.empty() : OptionalLong.of(position),
        0,
        Duration.ZERO,
        row != null && row.running(),
        row != null && row.paused(),
        Optional.ofNullable(row).flatMap(ConsumerRuntime::lastTurnOf),
        false);
  }

  // The scan starts at the lowest committed position of this server's log consumers, paused ones
  // left out.
  private OptionalLong lowestLogPosition() {
    Set<ConsumerKey> paused =
        claims.readAll().stream()
            .filter(ClaimRow::paused)
            .map(ClaimRow::key)
            .collect(Collectors.toSet());
    Set<ConsumerKey> logConsumers =
        catalog.slots().stream()
            .filter(slot -> slot.consumer() instanceof LogConsumer)
            .map(ConsumerSlot::key)
            .filter(key -> !paused.contains(key))
            .collect(Collectors.toSet());
    return positions.readAll().stream()
        .filter(position -> logConsumers.contains(position.key()))
        .mapToLong(ConsumerPosition::offset)
        .min();
  }

  private ConsumerView view(
      ConsumerSlot slot, Map<ConsumerKey, Long> committed, ClaimRow row, long now) {
    boolean timed = !(slot.consumer() instanceof LogConsumer);
    OptionalLong position =
        timed || !committed.containsKey(slot.key())
            ? OptionalLong.empty()
            : OptionalLong.of(committed.get(slot.key()));
    return new ConsumerView(
        slot.key(),
        slot.consumer().priority(),
        timed,
        position,
        lagOf(slot, position),
        timed ? Duration.ZERO : slot.behindFor(now),
        row != null && row.running(),
        row != null && row.paused(),
        Optional.ofNullable(row).flatMap(ConsumerRuntime::lastTurnOf),
        true);
  }

  // Events of the consumer's interest past its position, as far as this server's scan has seen.
  private long lagOf(ConsumerSlot slot, OptionalLong position) {
    return position.isPresent()
        ? Math.max(
            0,
            tail.heads().headOf(((LogConsumer) slot.consumer()).interest()) - position.getAsLong())
        : 0;
  }

  private static Optional<ConsumerStates.LastTurn> lastTurnOf(ClaimRow row) {
    return row.lastTurnEndedAt()
        .map(ended -> new ConsumerStates.LastTurn(ended, row.lastTurnBy().orElse(null)));
  }

  boolean isStopping() {
    return stopping.get() || serverStopping.getAsBoolean();
  }

  /** One scan round; the scanner runs one after another. */
  @VisibleForTesting
  void round() {
    // Before the scan: the first scan starts at the positions of the consumers the catalog holds.
    if (rounds++ % REFRESH_EVERY_ROUNDS == 0) {
      catalog.refresh();
    }
    events.consumersNotRunnable(catalog.notRunnable().size());
    LogTail.Round scanned = tail.scan(clock.nanos());
    events.scanned();
    if (scanned == LogTail.Round.FAILOVER) {
      failovers.incrementAndGet();
    }
    List<ConsumerSlot> slots = catalog.slots();
    List<ConsumerPosition> committed = positions.readAll();
    publishLag(slots, committed);
    // While a server of the previous release may still run alerts, no consumer is queued.
    if (!handover.refresh()) {
      finder
          .find(tail.heads(), committed, slots)
          .forEach(key -> catalog.slot(key).ifPresent(slot -> queue(slot, RunQueues.Queue.FRESH)));
      slots.stream()
          .filter(slot -> slot.waitIsOver(clock.nanos()))
          .forEach(slot -> queue(slot, RunQueues.Queue.FRESH));
    }
    if (scanned == LogTail.Round.FULL_PAGE) {
      scanNow.release();
    }
  }

  /** One turn of a consumer a worker took from the queues. */
  @VisibleForTesting
  void turn(RunQueues.Pick pick) {
    ConsumerSlot slot = pick.slot();
    if (slot.start()) {
      events.queueWaited(
          slot.key(), pick.queue().name(), Duration.ofNanos(clock.nanos() - slot.queuedAtNanos()));
      // Whatever escapes the turn, the slot leaves RUNNING: a slot left running is never queued
      // again, so its consumer would stop on this server until a restart.
      TurnRunner.Outcome outcome = new TurnRunner.Outcome.Failed();
      try {
        outcome =
            handover.waiting()
                ? new TurnRunner.Outcome.Skipped()
                : runner.run(slot, tail.heads().scanned());
      } finally {
        after(slot, outcome);
      }
    }
  }

  private void after(ConsumerSlot slot, TurnRunner.Outcome outcome) {
    switch (outcome) {
      case TurnRunner.Outcome.Ended ended -> afterResult(slot, ended.result());
      case TurnRunner.Outcome.Failed failed -> slot.backOff(runner.backoffUntil(slot));
      case TurnRunner.Outcome.Skipped skipped -> slot.idle();
      case TurnRunner.Outcome.Lost lost -> slot.idle();
    }
  }

  private void afterResult(ConsumerSlot slot, TurnResult result) {
    long now = clock.nanos();
    switch (result) {
      case TurnResult.CaughtUp caughtUp -> {
        if (slot.caughtUp(now)) {
          queues.add(slot, RunQueues.Queue.FRESH);
        }
      }
      case TurnResult.MoreWork moreWork -> {
        slot.moreWork(now);
        queues.add(slot, RunQueues.Queue.BACKLOG);
      }
      case TurnResult.ParkedUntil parked -> slot.park(TurnRunner.untilNanos(parked.when(), clock));
    }
  }

  private void publishLag(List<ConsumerSlot> slots, List<ConsumerPosition> committed) {
    Heads heads = tail.heads();
    long now = clock.nanos();
    for (ConsumerPosition position : committed) {
      catalog
          .slot(position.key())
          .filter(slot -> slot.consumer() instanceof LogConsumer)
          .ifPresent(
              slot ->
                  events.lag(
                      slot.key(),
                      Math.max(
                          0,
                          heads.headOf(((LogConsumer) slot.consumer()).interest())
                              - position.offset()),
                      slot.behindFor(now)));
    }
  }

  private void queue(ConsumerSlot slot, RunQueues.Queue queue) {
    if (!isStopping() && slot.queueIfIdle(clock.nanos())) {
      queues.add(slot, queue);
    }
  }

  private void scan() {
    while (!isStopping()) {
      try {
        round();
        scanNow.tryAcquire(settings.scanInterval().toMillis(), TimeUnit.MILLISECONDS);
        scanNow.drainPermits();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        stopping.set(true);
      } catch (RuntimeException failed) {
        LOG.warn("A scan round of the change event consumers failed", failed);
        sleepAfterFailure();
      }
    }
  }

  private void sleepAfterFailure() {
    try {
      TimeUnit.MILLISECONDS.sleep(settings.scanInterval().toMillis());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
