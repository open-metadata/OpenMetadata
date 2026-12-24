package org.openmetadata.service.lineage;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.config.LineageConfiguration;
import org.openmetadata.service.lineage.cache.LineageCache;
import org.openmetadata.service.lineage.cache.LineageMemoryLimits;
import org.openmetadata.service.lineage.metrics.MeasuredEdgeStore;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LargeWalks;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.WalkBudget;
import org.openmetadata.service.lineage.sql.EdgeDetailRows;
import org.openmetadata.service.lineage.sql.EdgeHistory;
import org.openmetadata.service.lineage.sql.LineageFactRepository;
import org.openmetadata.service.lineage.sql.SqlChanges;
import org.openmetadata.service.lineage.sql.SqlColumnEdgeStore;
import org.openmetadata.service.lineage.sql.SqlEdgeStore;
import org.openmetadata.service.lineage.sql.SqlNodeStore;
import org.openmetadata.service.lineage.store.LineageEdgeStore;
import org.openmetadata.service.lineage.store.LineageNodeStore;
import org.openmetadata.service.lineage.sync.LineageChangeLog;
import org.openmetadata.service.lineage.write.LineageWriter;

/** The only place that decides which stores this server keeps lineage in. */
public final class LineageStores {
  private static final EdgeHistory HISTORY = new EdgeHistory();

  private static final LineageWriter WRITER =
      new LineageWriter(
          new LineageFactRepository(HISTORY),
          new LineageChangeLog(
              System::currentTimeMillis, HISTORY, () -> settings().getHistoryDays()),
          LineageStores::isBot,
          System::currentTimeMillis);

  /** A question for the lineage tables. */
  @FunctionalInterface
  public interface Question<T, E extends Exception> {
    T ask(LineageReads reads) throws E;
  }

  /** What the settings decide once, when lineage is first read. */
  private static final class Reading {
    private static final LineageEdgeStore SQL_EDGES = new MeasuredEdgeStore(new SqlEdgeStore());
    private static final LineageEdgeStore COLUMN_EDGES =
        new MeasuredEdgeStore(new SqlColumnEdgeStore());
    private static final LineageNodeStore SQL_NODES = new SqlNodeStore();
    private static final EdgeDetailsReader DETAILS = new EdgeDetailsReader(new EdgeDetailRows());
    private static final LargeWalks LARGE_WALKS = new LargeWalks(settings().getMaxLargeWalks());
    private static final Optional<LineageCache> CACHE =
        settings().getCachePercent() == 0
            ? Optional.empty()
            : Optional.of(
                new LineageCache(
                    SQL_EDGES,
                    SQL_NODES,
                    LineageMemoryLimits.ofHeap(
                        Runtime.getRuntime().maxMemory(), settings().getCachePercent()),
                    new SqlChanges()));

    private static LineageReads reads(final LargeWalks.Turn turn) {
      final Optional<LineageCache> cache = CACHE.filter(LineageCache::catchUp);
      return new LineageReads(
          cache.map(LineageCache::edges).orElse(SQL_EDGES),
          COLUMN_EDGES,
          cache.map(LineageCache::nodes).orElse(SQL_NODES),
          DETAILS,
          HISTORY::since,
          walkBudget(),
          turn);
    }
  }

  private LineageStores() {}

  /**
   * What the lineage tables answer, or empty when lineage is read from search. The tables are only
   * read while they are also written: without that they fall behind. {@code bot} is whether a bot
   * asks.
   */
  public static <T, E extends Exception> Optional<T> ask(
      final boolean bot, final Question<T, E> question) throws E {
    Optional<T> answer = Optional.empty();
    if (readsTables()) {
      try (LargeWalks.Turn turn = Reading.LARGE_WALKS.turn(bot)) {
        answer = Optional.of(question.ask(Reading.reads(turn)));
      }
    }
    return answer;
  }

  /** Whether lineage is read from the lineage tables. */
  public static boolean readsTables() {
    return writesTables() && settings().isReadTables();
  }

  private static WalkBudget walkBudget() {
    final LineageConfiguration settings = settings();
    return new WalkBudget(
        settings.getMaxWalkNodes(),
        settings.getMaxWalkEdges(),
        Duration.ofMillis(settings.getMaxWalkMillis()));
  }

  /**
   * Does {@code write} unless the lineage tables are switched off ({@code lineage.writeTables}).
   * Lineage written while they are off is missing from them until {@code
   * openmetadata-ops.sh check-lineage --repair} adds it.
   */
  public static void writeTables(final Consumer<LineageWriter> write) {
    if (writesTables()) {
      write.accept(WRITER);
    }
  }

  // Code run against stubbed data access has no configuration and no tables.
  private static boolean writesTables() {
    return OpenMetadataApplicationConfigHolder.isInitialized() && settings().isWriteTables();
  }

  private static LineageConfiguration settings() {
    return OpenMetadataApplicationConfigHolder.getInstance().getLineageConfiguration();
  }

  private static boolean isBot(final String userName) {
    final User user =
        userName == null
            ? null
            : Entity.getUserRepository().findByNameOrNull(userName, Include.ALL);
    return user != null && Boolean.TRUE.equals(user.getIsBot());
  }
}
