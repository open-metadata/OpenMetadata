/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.HikariCPDataSourceFactory.PoolWorkload;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * ADR:2026-12-20-every-connection-runs-at-read-committed. Every MySQL pool, the request pool and
 * each subsystem pool alike, opens its connections at READ COMMITTED. Postgres already opens there,
 * so its pools leave the driver default alone. The MySQL request pool also bounds each
 * connection's row-lock wait by the request budget; Postgres bounds it per unit instead. No test
 * here opens a socket.
 */
class HikariCPDataSourceFactoryIsolationTest {

  private static final String READ_COMMITTED = "TRANSACTION_READ_COMMITTED";

  private static HikariCPDataSourceFactory factory(String url, String driver) {
    HikariCPDataSourceFactory factory = new HikariCPDataSourceFactory();
    factory.setUrl(url);
    factory.setUser("openmetadata_user");
    factory.setPassword("openmetadata_password");
    factory.setDriverClass(driver);
    return factory;
  }

  private static HikariCPDataSourceFactory mysql() {
    return factory("jdbc:mysql://localhost:3306/openmetadata_db", ConnectionType.MYSQL.label);
  }

  private static HikariCPDataSourceFactory postgres() {
    return factory(
        "jdbc:postgresql://localhost:5432/openmetadata_db", ConnectionType.POSTGRES.label);
  }

  @Test
  void mysqlRequestPoolOpensAtReadCommitted() {
    assertEquals(READ_COMMITTED, mysql().buildHikariConfig("request").getTransactionIsolation());
  }

  @Test
  void mysqlSubsystemPoolOpensAtReadCommitted() {
    try (HikariDataSource pool =
        mysql().buildSubsystemPool("engine", 4, PoolWorkload.LONG_CHECKOUTS)) {
      assertEquals(READ_COMMITTED, pool.getTransactionIsolation());
    }
  }

  @Test
  void postgresPoolsKeepTheDriverDefault() {
    assertNull(postgres().buildHikariConfig("request").getTransactionIsolation());
    try (HikariDataSource pool =
        postgres().buildSubsystemPool("engine", 4, PoolWorkload.LONG_CHECKOUTS)) {
      assertNull(pool.getTransactionIsolation());
    }
  }

  @Test
  void mysqlRequestPoolWaitsAtMostTheRequestBudgetForARowLock() {
    assertEquals(
        "SET SESSION innodb_lock_wait_timeout = 5",
        mysql().buildHikariConfig("request").getConnectionInitSql());
  }

  @Test
  void subsystemPoolsAndPostgresSetNoLockWaitOnTheConnection() {
    assertNull(postgres().buildHikariConfig("request").getConnectionInitSql());
    try (HikariDataSource pool =
        mysql().buildSubsystemPool("engine", 4, PoolWorkload.LONG_CHECKOUTS)) {
      assertNull(pool.getConnectionInitSql());
    }
  }

  @Test
  void mysqlEnginePoolWaitsAtMostTheEngineBudgetForARowLock() {
    try (HikariDataSource pool = mysql().buildEnginePool("engine", 4)) {
      assertEquals("SET SESSION innodb_lock_wait_timeout = 10", pool.getConnectionInitSql());
      assertEquals(READ_COMMITTED, pool.getTransactionIsolation());
    }
    try (HikariDataSource pool = postgres().buildEnginePool("engine", 4)) {
      assertNull(pool.getConnectionInitSql());
    }
  }
}
