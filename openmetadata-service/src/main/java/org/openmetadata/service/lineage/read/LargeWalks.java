package org.openmetadata.service.lineage.read;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Lets only a few requests hold a large lineage in memory at once. The others wait a little and are
 * then told that lineage is busy, which is better than a server that runs out of memory for all.
 */
public final class LargeWalks {
  private final Semaphore places;
  private final Semaphore placesForBots;

  /** Bots, which ask without anyone waiting for the answer, get half of the places at most. */
  public LargeWalks(final int places) {
    this.places = new Semaphore(places);
    this.placesForBots = new Semaphore(Math.max(1, places / 2));
  }

  public Turn turn(final boolean bot) {
    return new Turn(bot);
  }

  /** The place of one request. It is taken when a walk gets large and kept until the answer is. */
  public final class Turn implements AutoCloseable {
    private final boolean bot;
    private boolean taken;

    private Turn(final boolean bot) {
      this.bot = bot;
    }

    /** False when no place got free within {@code wait}. A request needs only one place. */
    boolean take(final Duration wait) {
      if (!taken) {
        taken = acquire(wait);
      }
      return taken;
    }

    private boolean acquire(final Duration wait) {
      final boolean mayTry = !bot || acquire(placesForBots, wait);
      final boolean acquired = mayTry && acquire(places, wait);
      if (mayTry && !acquired) {
        releaseBotPlace();
      }
      return acquired;
    }

    private static boolean acquire(final Semaphore semaphore, final Duration wait) {
      boolean acquired = false;
      try {
        acquired = semaphore.tryAcquire(wait.toNanos(), TimeUnit.NANOSECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return acquired;
    }

    @Override
    public void close() {
      if (taken) {
        taken = false;
        places.release();
        releaseBotPlace();
      }
    }

    private void releaseBotPlace() {
      if (bot) {
        placesForBots.release();
      }
    }
  }
}
