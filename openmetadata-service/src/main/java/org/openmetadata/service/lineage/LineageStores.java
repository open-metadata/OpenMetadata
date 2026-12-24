package org.openmetadata.service.lineage;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.config.LineageConfiguration;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.read.WalkBudget;
import org.openmetadata.service.lineage.sql.EdgeDetailRows;
import org.openmetadata.service.lineage.sql.LineageFactRepository;
import org.openmetadata.service.lineage.sql.SqlEdgeStore;
import org.openmetadata.service.lineage.sql.SqlNodeStore;
import org.openmetadata.service.lineage.sync.LineageChangeLog;
import org.openmetadata.service.lineage.write.LineageWriter;

/** The only place that decides which stores this server keeps lineage in. */
public final class LineageStores {
  private static final LineageWriter WRITER =
      new LineageWriter(
          new LineageFactRepository(),
          new LineageChangeLog(System::currentTimeMillis),
          LineageStores::isBot,
          System::currentTimeMillis);

  private static final LineageReads READS =
      new LineageReads(
          new SqlEdgeStore(),
          new SqlNodeStore(),
          new EdgeDetailsReader(new EdgeDetailRows()),
          LineageStores::walkBudget);

  private LineageStores() {}

  /**
   * What lineage is read with, or empty when it is read from search. The tables are only read while
   * they are also written: without that they fall behind.
   */
  public static Optional<LineageReads> reads() {
    return writesTables() && settings().isReadTables() ? Optional.of(READS) : Optional.empty();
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
