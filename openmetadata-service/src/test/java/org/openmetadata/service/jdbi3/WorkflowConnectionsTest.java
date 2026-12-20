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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.dropwizard.db.ManagedDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.databases.DatasourceConfig;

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

  @Test
  void threadsFromTheEngineFactoryRouteToTheEnginePool() throws InterruptedException {
    AtomicBoolean routed = new AtomicBoolean();
    Thread thread =
        WorkflowConnections.enginePoolThreads("engine-job-")
            .newThread(() -> routed.set(WorkflowConnections.isOnEnginePool()));
    thread.start();
    thread.join();

    assertEquals("engine-job-1", thread.getName());
    assertTrue(routed.get());
  }

  @Test
  void anEngineThreadsUnitTakesOneConnectionFromTheEnginePoolAndNoneFromTheRequestPool()
      throws SQLException {
    PreparedStatement statement = mock(PreparedStatement.class);
    when(engineConnection.getAutoCommit()).thenReturn(true);
    when(engineConnection.prepareStatement(anyString(), anyInt(), anyInt())).thenReturn(statement);
    Jdbi previousJdbi = Entity.getJdbi();
    Jdbi routedJdbi = Jdbi.create(router).installPlugin(new SqlObjectPlugin());
    Entity.setJdbi(routedJdbi);
    Entity.setCollectionDAO(routedJdbi.onDemand(CollectionDAO.class));
    AtomicReference<Connection> joined = new AtomicReference<>();
    try (MockedStatic<DatasourceConfig> datasource = mockStatic(DatasourceConfig.class)) {
      WorkflowConnections.onEnginePool(
          () ->
              UnitOfWork.run(
                  () -> {
                    routedJdbi.useHandle(handle -> handle.execute("UPDATE a SET b = 1"));
                    UnitOfWork.run(
                        () -> routedJdbi.useHandle(handle -> joined.set(handle.getConnection())));
                    return null;
                  }));
    } finally {
      Entity.setJdbi(previousJdbi);
      Entity.setCollectionDAO(null);
    }

    assertSame(engineConnection, joined.get(), "nested work joins the unit's connection");
    verify(enginePool, times(1)).getConnection();
    verify(requestPool, never()).getConnection();
    verify(engineConnection).commit();
  }

  private Connection routedConnection() {
    try {
      return router.getConnection();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
