package org.openmetadata.service.events.consumer.kit;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.openmetadata.service.events.consumer.api.ConsumerFailure;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Lease;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryLogReader;
import org.openmetadata.service.events.consumer.runtime.port.TurnClaim;

/**
 * A turn the kit controls: after how many reads it asks to stop, after how many reads its lease is
 * lost, whether commits fail as after a lost lease. It records every read, every commit, every
 * commit it refused, and what the consumer said its turn came to.
 */
final class KitTurn implements LogTurn {
  final List<Long> commits = new ArrayList<>();
  final List<Integer> readsAfterStop = new ArrayList<>();
  final List<String> refusedCommits = new ArrayList<>();
  Optional<TurnResult> result = Optional.empty();
  private final InMemoryLogReader reader;
  private final TurnClaim claim;
  private final Interest interest;
  private final Settings settings;
  private long cursor;
  private long handedOut;
  private long committed;
  private int reads;

  KitTurn(InMemoryLogReader reader, TurnClaim claim, Interest interest, Settings settings) {
    this.reader = reader;
    this.claim = claim;
    this.interest = interest;
    this.settings = settings;
    this.cursor = settings.from();
    this.handedOut = settings.from();
    this.committed = settings.from();
  }

  /**
   * From where the turn reads, after how many reads it asks to stop, after how many reads its lease
   * is no longer held, and whether its commits fail as after a lost lease.
   */
  record Settings(long from, int stopAfterReads, int leaseLostAfterReads, boolean commitsFail) {
    /** A turn that holds its lease and never asks to stop. */
    static Settings holdingTheLease() {
      return new Settings(0, Integer.MAX_VALUE, Integer.MAX_VALUE, false);
    }
  }

  /** Lets the consumer drain this turn; a lost lease ends the turn, as it does on the runtime. */
  void drainedBy(LogConsumer consumer) throws ConsumerFailure {
    try {
      result = Optional.of(consumer.drain(this));
    } catch (LeaseLost lost) {
      // the turn ends here; its events are handed out again on the next one
    }
  }

  @Override
  public Lease lease() {
    return this::leaseHeld;
  }

  @Override
  public boolean shouldStop() {
    return reads >= settings.stopAfterReads() || !leaseHeld();
  }

  @Override
  public <T> T fenced(FencedWork<T> work) throws LeaseLost {
    failIfLost();
    return claim.commit(work);
  }

  @Override
  public List<LogEvent> read(int maxEvents) {
    if (shouldStop()) {
      readsAfterStop.add(reads);
    }
    reads++;
    List<LogEvent> events =
        reader.read(interest, cursor, Long.MAX_VALUE, Math.max(1, maxEvents), Long.MAX_VALUE);
    if (!events.isEmpty()) {
      cursor = events.getLast().offset();
      handedOut = cursor;
    }
    return events;
  }

  @Override
  public void commit(long offset) throws LeaseLost {
    commit(offset, tx -> null);
  }

  @Override
  public <T> T commit(long offset, FencedWork<T> work) throws LeaseLost {
    failIfLost();
    Optional<String> refusal = refusalOf(offset);
    if (refusal.isPresent()) {
      refusedCommits.add(refusal.get());
      throw new IllegalArgumentException(refusal.get());
    }
    T result = claim.commit(work);
    commits.add(offset);
    committed = offset;
    return result;
  }

  @Override
  public void rewindTo(long offset) {
    cursor = offset;
  }

  private boolean leaseHeld() {
    return reads < settings.leaseLostAfterReads();
  }

  // A position never moves backwards and never past the last event handed out.
  private Optional<String> refusalOf(long offset) {
    Optional<String> refusal = Optional.empty();
    if (offset > handedOut) {
      refusal = Optional.of("committed " + offset + " past the last event handed out " + handedOut);
    }
    if (offset < committed) {
      refusal = Optional.of("committed " + offset + " after " + committed);
    }
    return refusal;
  }

  private void failIfLost() throws LeaseLost {
    if (settings.commitsFail()) {
      throw new LeaseLost("the kit took the lease away");
    }
  }

  static TurnClaim claimFor(InMemoryClaimStore claims, ConsumerKey key) {
    claims.ensure(List.of(key));
    return claims.take(key).orElseThrow();
  }
}
