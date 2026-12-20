package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Locale;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * ADR:2026-12-20-every-connection-runs-at-read-committed. The server's own pool hands out
 * connections the database reports at READ COMMITTED, outside a transaction and inside one. The
 * level is asked of the server, not of the driver, which may only echo what it was told.
 */
@Execution(ExecutionMode.CONCURRENT)
class TransactionIsolationIT {

  private static final String READ_COMMITTED = "READ COMMITTED";

  @Test
  void requestPoolConnectionsRunAtReadCommitted() {
    assertEquals(READ_COMMITTED, Entity.getJdbi().withHandle(TransactionIsolationIT::isolation));
  }

  @Test
  void transactionsOnTheRequestPoolRunAtReadCommitted() {
    assertEquals(READ_COMMITTED, Entity.getJdbi().inTransaction(TransactionIsolationIT::isolation));
  }

  private static String isolation(Handle handle) {
    String sql =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL
            ? "SELECT @@transaction_isolation"
            : "SHOW transaction_isolation";
    // MySQL answers READ-COMMITTED, Postgres read committed.
    return handle
        .createQuery(sql)
        .mapTo(String.class)
        .one()
        .replace('-', ' ')
        .toUpperCase(Locale.ROOT);
  }
}
