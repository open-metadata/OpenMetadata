package org.openmetadata.service.search.vector;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.openmetadata.service.search.vector.ChunkSetHealRunner.Lease;
import org.openmetadata.service.search.vector.VectorIndexService.LiveEntities;

/**
 * What the chunk index's cleanups check against and where their pass runs. {@code live} is the
 * database's word on which entities exist and are not soft deleted. {@code background} runs a
 * {@link ChunkSetHealRunner} under the lease {@code lease} makes, until the live chunk index records
 * both of its one-time cleanups. {@code watch} runs a check every {@link #WATCH_PERIOD} for as long
 * as the server runs: when the live index lacks a record, the same runner makes a pass under the
 * same lease, so a pass the server that swapped in a generation did not finish is finished by
 * another.
 */
public record ChunkIndexCleanup(
    LiveEntities live, Supplier<Lease> lease, Executor background, Watch watch) {

  static final Duration WATCH_PERIOD = Duration.ofMinutes(1);

  /** Runs {@code check} every {@code period}, for as long as the server runs. */
  @FunctionalInterface
  public interface Watch {
    void every(Duration period, Runnable check);
  }

  /** This server's: its repositories, the lease every server shares, virtual threads. */
  public static ChunkIndexCleanup forCluster() {
    return new ChunkIndexCleanup(
        new RepositoryLiveEntities(),
        ChunkSetHealLease::forCluster,
        pass -> Thread.ofVirtual().name("vector-chunk-heal").start(pass),
        ChunkIndexCleanup::everyOnAVirtualThread);
  }

  private static void everyOnAVirtualThread(Duration period, Runnable check) {
    Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("vector-chunk-cleanup-watch").factory())
        .scheduleWithFixedDelay(check, period.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS);
  }

  void startOn(VectorIndexService service) {
    background.execute(new ChunkSetHealRunner(service, lease.get(), live));
  }

  void watchOn(VectorIndexService service) {
    ChunkSetHealRunner runner = new ChunkSetHealRunner(service, lease.get(), live);
    watch.every(WATCH_PERIOD, runner::runIfUnrecorded);
  }
}
