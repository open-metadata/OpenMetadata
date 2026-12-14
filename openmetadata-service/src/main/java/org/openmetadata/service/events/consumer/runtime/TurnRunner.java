package org.openmetadata.service.events.consumer.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.TimedConsumer;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * Runs one turn: takes the consumer's lease, hands the consumer its turn, commits the final
 * position fenced by the token, and puts the consumer back: idle, in a queue, parked or backing
 * off. A consumer another server holds is skipped at once, never waited for.
 */
@Slf4j
final class TurnRunner {
  private final ClaimStore claims;
  private final PositionStore positions;
  private final LogReader reader;
  private final LeaseRenewer renewer;
  private final InterruptedTurnGuard guard;
  private final Backoff backoff;
  private final MonotonicClock clock;
  private final RuntimeSettings settings;
  private final RuntimeEvents events;
  private final Runnable threadCleaner;
  private final BooleanSupplier stopping;
  private final LongSupplier failovers;

  TurnRunner(
      Ports ports,
      Parts parts,
      RuntimeSettings settings,
      BooleanSupplier stopping,
      LongSupplier failovers) {
    this.claims = ports.claims();
    this.positions = ports.positions();
    this.reader = ports.reader();
    this.renewer = parts.renewer();
    this.guard = new InterruptedTurnGuard(ports.positions(), ports.reader(), parts.events());
    this.backoff = parts.backoff();
    this.clock = parts.clock();
    this.settings = settings;
    this.events = parts.events();
    this.threadCleaner = parts.threadCleaner();
    this.stopping = stopping;
    this.failovers = failovers;
  }

  record Ports(ClaimStore claims, PositionStore positions, LogReader reader) {}

  record Parts(
      LeaseRenewer renewer,
      Backoff backoff,
      MonotonicClock clock,
      RuntimeEvents events,
      Runnable threadCleaner) {}

  /** What a finished turn asks of the slot. */
  sealed interface Outcome {
    record Ended(TurnResult result) implements Outcome {}

    record Skipped() implements Outcome {}

    record Lost() implements Outcome {}

    record Failed() implements Outcome {}
  }

  Outcome run(ConsumerSlot slot, long scannedUpTo) {
    long started = clock.nanos();
    Outcome outcome = new Outcome.Skipped();
    threadCleaner.run();
    try {
      outcome =
          claims
              .take(slot.key())
              .map(claim -> inTurn(slot, claim, scannedUpTo, started))
              .orElseGet(() -> skipped(slot));
    } catch (RuntimeException failure) {
      LOG.warn("Consumer {} could not take its lease", slot.key().value(), failure);
      outcome = new Outcome.Failed();
    } finally {
      threadCleaner.run();
      events.turnEnded(slot.key(), outcome.getClass().getSimpleName(), elapsedSince(started));
    }
    return outcome;
  }

  private Outcome skipped(ConsumerSlot slot) {
    events.skipped(slot.key());
    return new Outcome.Skipped();
  }

  private Outcome inTurn(ConsumerSlot slot, TurnClaim claim, long scannedUpTo, long started) {
    TurnLease lease = new TurnLease(claim, clock, settings.lease(), settings.leaseMargin());
    renewer.watch(lease);
    Outcome outcome;
    // The renewer lets go of the lease before the claim gives the token back: a renewal in between
    // would find the token gone and count a turn that ended normally as lost.
    try (claim) {
      try {
        outcome = new Outcome.Ended(drive(slot.consumer(), claim, lease, scannedUpTo, started));
      } finally {
        renewer.forget(lease);
      }
    } catch (LeaseLost lost) {
      events.lost(slot.key(), "commit");
      outcome = new Outcome.Lost();
    } catch (Exception failure) {
      LOG.warn("A turn of consumer {} failed", slot.key().value(), failure);
      outcome = new Outcome.Failed();
    }
    return outcome;
  }

  private TurnResult drive(
      ChangeEventConsumer consumer, TurnClaim claim, TurnLease lease, long upTo, long started)
      throws Exception {
    BooleanSupplier timeIsUp = timeIsUp(started);
    return switch (consumer) {
      case LogConsumer log -> driveLog(log, claim, lease, upTo, timeIsUp);
      case TimedConsumer timed -> driveTimed(timed, claim, lease, timeIsUp);
    };
  }

  private TurnResult driveLog(
      LogConsumer consumer, TurnClaim claim, TurnLease lease, long upTo, BooleanSupplier timeIsUp)
      throws Exception {
    long position = startingPosition(consumer, claim);
    int attempts = guard.open(claim, consumer.key(), position);
    if (attempts >= InterruptedTurnGuard.SET_ASIDE_AT) {
      position = guard.setAsideFirst(claim, consumer, consumer.interest(), position, upTo);
    }
    long failoversAtStart = failovers.getAsLong();
    RuntimeLogTurn turn =
        new RuntimeLogTurn(
            new RuntimeLogTurn.Context(
                consumer.key(),
                claim,
                lease,
                consumer.interest(),
                reader,
                positions,
                settings,
                upTo,
                timeIsUp,
                events,
                () -> failovers.getAsLong() != failoversAtStart),
            position,
            attempts >= InterruptedTurnGuard.CAREFUL_AT);
    TurnResult result = consumer.drain(turn);
    claim.commitFinal(
        tx -> {
          turn.writeFinal(tx);
          positions.clearOpening(tx, consumer.key());
          return null;
        },
        settings.server());
    return result;
  }

  // Retention may have deleted events a consumer that was off never read: its position moves to
  // the oldest event kept, and what it lost is counted.
  private long startingPosition(LogConsumer consumer, TurnClaim claim) throws LeaseLost {
    long position = positions.position(consumer.key()).orElse(reader.newestOffset());
    long oldest = reader.oldestOffset();
    if (oldest > 0 && position < oldest - 1) {
      long kept = oldest - 1;
      claim.commit(
          tx -> {
            positions.commit(tx, consumer.key(), kept);
            return null;
          });
      events.lostToRetention(consumer.key(), kept - position);
      position = kept;
    }
    return position;
  }

  private TurnResult driveTimed(
      TimedConsumer consumer, TurnClaim claim, TurnLease lease, BooleanSupplier timeIsUp)
      throws Exception {
    TurnResult result =
        consumer.run(
            new RuntimeTimedTurn(claim, lease, positions.previousRun(consumer.key()), timeIsUp));
    claim.commitFinal(tx -> null, settings.server());
    return result;
  }

  // A database failover ends every running turn: it reads again from its committed position.
  private BooleanSupplier timeIsUp(long started) {
    long deadline = started + settings.turnLength().toNanos();
    long failoversAtStart = failovers.getAsLong();
    return () ->
        stopping.getAsBoolean()
            || clock.nanos() >= deadline
            || failovers.getAsLong() != failoversAtStart;
  }

  /** When a failed consumer may run again. */
  long backoffUntil(ConsumerSlot slot) {
    return clock.nanos() + backoff.after(slot.failures() + 1).toNanos();
  }

  private Duration elapsedSince(long started) {
    return Duration.ofNanos(clock.nanos() - started);
  }

  static long untilNanos(Instant when, MonotonicClock clock) {
    long millis = Math.max(0, when.toEpochMilli() - System.currentTimeMillis());
    return clock.nanos() + Duration.ofMillis(millis).toNanos();
  }
}
