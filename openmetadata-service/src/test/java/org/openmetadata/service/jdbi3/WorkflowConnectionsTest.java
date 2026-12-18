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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.dropwizard.db.ManagedDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkflowConnectionsTest {
  private final ManagedDataSource requestPool = mock(ManagedDataSource.class);
  private final DataSource enginePool = mock(DataSource.class);
  private final Connection requestConnection = mock(Connection.class);
  private final Connection engineConnection = mock(Connection.class);
  private final ManagedDataSource router = WorkflowConnections.route(requestPool);

  @BeforeEach
  void setUp() throws SQLException {
    when(requestPool.getConnection()).thenReturn(requestConnection);
    when(enginePool.getConnection()).thenReturn(engineConnection);
    WorkflowConnections.register(enginePool);
  }

  @AfterEach
  void tearDown() {
    WorkflowConnections.unregister(enginePool);
  }

  @Test
  void aConnectionComesFromTheRequestPoolUnlessTheThreadIsOnTheEnginePool() throws Exception {
    assertSame(requestConnection, router.getConnection());
    assertSame(engineConnection, WorkflowConnections.onEnginePool(this::routedConnection));
    assertSame(requestConnection, router.getConnection());
  }

  @Test
  void aNestedRouteKeepsTheEnginePoolUntilTheOutermostReturns() {
    WorkflowConnections.onEnginePool(
        () -> {
          WorkflowConnections.onEnginePool(() -> null);
          assertTrue(WorkflowConnections.isOnEnginePool());
          return null;
        });
    assertFalse(WorkflowConnections.isOnEnginePool());
  }

  @Test
  void aFailingRouteClearsTheEnginePool() {
    assertThrows(
        IllegalStateException.class,
        () ->
            WorkflowConnections.onEnginePool(
                () -> {
                  throw new IllegalStateException("fails");
                }));
    assertFalse(WorkflowConnections.isOnEnginePool());
  }

  @Test
  void withNoEnginePoolRegisteredEveryConnectionComesFromTheRequestPool() {
    WorkflowConnections.unregister(enginePool);
    assertSame(requestConnection, WorkflowConnections.onEnginePool(this::routedConnection));
  }

  @Test
  void unregisteringAnOlderPoolKeepsTheNewerOne() throws SQLException {
    DataSource newer = mock(DataSource.class);
    WorkflowConnections.register(newer);
    WorkflowConnections.unregister(enginePool);
    WorkflowConnections.onEnginePool(this::routedConnection);
    WorkflowConnections.unregister(newer);
    verify(newer).getConnection();
    verify(enginePool, never()).getConnection();
  }

  @Test
  void theLifecycleIsTheRequestPools() throws Exception {
    router.start();
    router.stop();
    verify(requestPool).start();
    verify(requestPool).stop();
  }

  private Connection routedConnection() {
    try {
      return router.getConnection();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
