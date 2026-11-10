package org.openmetadata.it.util;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * Holds a row lock on a connection of its own to stop a request part-way through its transaction,
 * so that two requests interleave the same way on every run instead of racing.
 */
public final class RowLocks {
  private static final Duration BLOCKED_WITHIN = Duration.ofSeconds(60);

  /**
   * InnoDB answers innodb_trx from a buffer that it refreshes only after 0.1 s without a read, so
   * a poll that reads it more often than that never sees a new waiter.
   */
  private static final Duration BETWEEN_READS = Duration.ofMillis(150);

  private static final String MYSQL_LOCK_WAITS =
      """
      SELECT trx_query FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'""";
  private static final String POSTGRES_LOCK_WAITS =
      """
      SELECT query FROM pg_stat_activity
      WHERE wait_event_type = 'Lock' AND datname = current_database()""";

  /** Built on first use, once the suite has started its database. */
  private static final class LockProbe {
    private static final Jdbi JDBI = lockProbe();
  }

  private RowLocks() {}

  /** Opens a transaction that holds {@code id}'s row in {@code table} until it is released. */
  public static Handle holdRow(String table, String id) {
    Handle handle = TestSuiteBootstrap.getJdbi().open();
    handle.begin();
    handle
        .createQuery("SELECT id FROM %s WHERE id = :id FOR UPDATE".formatted(table))
        .bind("id", id)
        .mapTo(String.class)
        .one();
    return handle;
  }

  public static void release(Handle holder) {
    holder.rollback();
    holder.close();
  }

  /**
   * Waits until {@code request} has returned or {@code waiters} statements are waiting on a row
   * lock. MySQL shows the bound values, so its statements are matched on the ids; Postgres shows
   * placeholders, so its statements are matched on the tables.
   */
  public static void awaitBlocked(
      CompletableFuture<?> request, int waiters, List<String> ids, List<String> tables) {
    boolean mysql = TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
    List<String> needles = mysql ? ids : tables;
    Awaitility.await("request done or %d statements waiting on a row lock".formatted(waiters))
        .pollInterval(BETWEEN_READS)
        .atMost(BLOCKED_WITHIN)
        .until(() -> request.isDone() || lockWaiters(mysql, needles) >= waiters);
  }

  private static long lockWaiters(boolean mysql, List<String> needles) {
    String waiting = mysql ? MYSQL_LOCK_WAITS : POSTGRES_LOCK_WAITS;
    List<String> statements =
        LockProbe.JDBI.withHandle(h -> h.createQuery(waiting).mapTo(String.class).list());
    return statements.stream()
        .filter(sql -> sql != null && needles.stream().anyMatch(sql::contains))
        .count();
  }

  /** innodb_trx needs the PROCESS privilege, which the suite's own test user does not have. */
  private static Jdbi lockProbe() {
    Jdbi probe = TestSuiteBootstrap.getJdbi();
    if (TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL) {
      JdbcDatabaseContainer<?> mysql =
          (JdbcDatabaseContainer<?>) TestSuiteBootstrap.getDatabaseContainer();
      probe = Jdbi.create(mysql.getJdbcUrl(), "root", mysql.getPassword());
    }
    return probe;
  }
}
