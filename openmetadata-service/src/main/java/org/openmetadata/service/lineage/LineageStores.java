package org.openmetadata.service.lineage;

import java.util.function.Consumer;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.lineage.sql.LineageFactRepository;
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

  private LineageStores() {}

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
    return OpenMetadataApplicationConfigHolder.isInitialized()
        && OpenMetadataApplicationConfigHolder.getInstance()
            .getLineageConfiguration()
            .isWriteTables();
  }

  private static boolean isBot(final String userName) {
    final User user =
        userName == null
            ? null
            : Entity.getUserRepository().findByNameOrNull(userName, Include.ALL);
    return user != null && Boolean.TRUE.equals(user.getIsBot());
  }
}
