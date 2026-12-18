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

package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.apache.ibatis.transaction.Transaction;
import org.apache.ibatis.transaction.jdbc.JdbcTransaction;
import org.apache.ibatis.transaction.managed.ManagedTransaction;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.cfg.TransactionContext;
import org.flowable.common.engine.impl.cfg.TransactionPropagation;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.context.Context;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandConfig;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.common.engine.impl.interceptor.CommandExecutor;
import org.flowable.common.engine.impl.interceptor.CommandInterceptor;
import org.flowable.common.engine.impl.query.AbstractQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.TransactionRollbackTracker;
import org.openmetadata.service.jdbi3.WorkflowConnections;
import org.openmetadata.service.jdbi3.WorkflowTransaction;
import org.openmetadata.service.util.PostCommitActionQueue;

/** Which commands join the OpenMetadata transaction, and what a joined one may do with it. */
class OmTransactionBridgeTest {

  private final Connection omConnection = mock(Connection.class);
  private final DataSource enginePool = mock(DataSource.class);
  private final CommandExecutor executor = mock(CommandExecutor.class);
  private final AtomicReference<Transaction> sessionTransaction = new AtomicReference<>();
  private final List<String> workflowTransactions = new ArrayList<>();
  private final List<Boolean> enginePoolRoutes = new ArrayList<>();
  private OmTransactionBridge bridge;
  private MockedStatic<WorkflowTransaction> transaction;
  private boolean omTransactionOpen;

  @BeforeEach
  void setUp() {
    transaction = mockStatic(WorkflowTransaction.class);
    transaction
        .when(() -> WorkflowTransaction.run(any()))
        .thenAnswer(
            invocation -> {
              workflowTransactions.add("run");
              omTransactionOpen = true;
              try {
                return invocation.<Supplier<?>>getArgument(0).get();
              } finally {
                omTransactionOpen = false;
              }
            });
    transaction
        .when(WorkflowTransaction::currentConnection)
        .thenAnswer(invocation -> omTransactionOpen ? Optional.of(omConnection) : Optional.empty());
    bridge = new OmTransactionBridge();
    // Stands in for the rest of the chain: opens the command's MyBatis session as Flowable would.
    CommandInterceptor next = mock(CommandInterceptor.class);
    when(next.execute(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              enginePoolRoutes.add(WorkflowConnections.isOnEnginePool());
              sessionTransaction.set(bridge.newTransaction(enginePool, null, false));
              return "done";
            });
    bridge.setNext(next);
    WorkflowConnections.register(enginePool);
  }

  @AfterEach
  void tearDown() {
    transaction.close();
    PostCommitActionQueue.clear();
    WorkflowConnections.unregister(enginePool);
  }

  private String execute(CommandConfig config) {
    return bridge.execute(config, context -> "unused", executor);
  }

  @Test
  void aRequiredCommandRunsInTheOmTransactionOnItsConnection() throws Exception {
    assertEquals("done", execute(new CommandConfig()));

    assertEquals(List.of("run"), workflowTransactions);
    ManagedTransaction joined =
        assertInstanceOf(ManagedTransaction.class, sessionTransaction.get());
    assertSame(omConnection, joined.getConnection());
    joined.commit();
    joined.rollback();
    joined.close();
    verify(omConnection, never()).commit();
    verify(omConnection, never()).rollback();
    verify(omConnection, never()).close();
  }

  @Test
  void aTransactionTheBridgeOpensTakesItsConnectionFromTheEnginePool() {
    execute(new CommandConfig());

    assertEquals(List.of(true), enginePoolRoutes);
    assertFalse(WorkflowConnections.isOnEnginePool(), "the route ends with the command");
  }

  @Test
  void aJoinedCommandStaysOnTheConnectionOfTheTransactionItJoins() {
    omTransactionOpen = true;

    execute(new CommandConfig());

    assertEquals(List.of(false), enginePoolRoutes);
  }

  @Test
  void aFailedCommandTheBridgeOpenedLeavesTheThreadOffTheEnginePool() {
    transaction
        .when(() -> WorkflowTransaction.run(any()))
        .thenThrow(new IllegalStateException("deadlock retries exhausted"));

    assertThrows(IllegalStateException.class, () -> execute(new CommandConfig()));

    assertFalse(WorkflowConnections.isOnEnginePool());
  }

  @Test
  void aRequiredCommandJoinsTheOmTransactionOpenOnTheThreadAsItIs() throws Exception {
    omTransactionOpen = true;

    assertEquals("done", execute(new CommandConfig()));

    assertTrue(workflowTransactions.isEmpty(), "no nested boundary, so no savepoint");
    ManagedTransaction joined =
        assertInstanceOf(ManagedTransaction.class, sessionTransaction.get());
    assertSame(omConnection, joined.getConnection());
  }

  @Test
  void aRequiresNewCommandKeepsItsOwnTransactionOnTheEnginePool() {
    execute(new CommandConfig(false, TransactionPropagation.REQUIRES_NEW));

    assertTrue(workflowTransactions.isEmpty());
    assertInstanceOf(JdbcTransaction.class, sessionTransaction.get());
  }

  @Test
  void aNotSupportedCommandKeepsItsOwnTransactionOnTheEnginePool() {
    execute(new CommandConfig(false, TransactionPropagation.NOT_SUPPORTED));

    assertTrue(workflowTransactions.isEmpty());
    assertInstanceOf(JdbcTransaction.class, sessionTransaction.get());
  }

  @Test
  void aCommandReusingTheCurrentContextOpensNoTransactionOfItsOwn() {
    Context.setCommandContext(mock(CommandContext.class));
    try {
      execute(new CommandConfig());
    } finally {
      Context.removeCommandContext();
    }

    assertTrue(workflowTransactions.isEmpty());
  }

  @Test
  void outsideAnyCommandTheEngineKeepsItsOwnTransactions() {
    assertInstanceOf(JdbcTransaction.class, bridge.newTransaction(enginePool, null, false));
  }

  @Test
  void afterCommitListenersWaitForTheOmCommitAndRunInACommandOfTheirOwn() {
    CommandContext commandContext = mock(CommandContext.class);
    when(commandContext.getCommandExecutor()).thenReturn(executor);
    List<String> fired = new ArrayList<>();
    TransactionContext joined = joinedContext(commandContext);
    joined.addTransactionListener(TransactionState.COMMITTING, context -> fired.add("committing"));
    joined.addTransactionListener(TransactionState.COMMITTED, context -> fired.add("committed"));
    PostCommitActionQueue.begin();

    joined.commit();

    assertEquals(List.of("committing"), fired);
    verify(executor, never()).execute(any(CommandConfig.class), any(Command.class));
    PostCommitActionQueue.run(PostCommitActionQueue.drain());
    verify(executor)
        .execute(
            argThat(
                (CommandConfig config) ->
                    config.getTransactionPropagation() == TransactionPropagation.REQUIRES_NEW),
            any(Command.class));
  }

  @Test
  void aFailedCommandMarksTheOmAttemptRollbackOnly() {
    CommandContext commandContext = mock(CommandContext.class);
    IllegalStateException failure = new IllegalStateException("delegate failed");
    when(commandContext.getException()).thenReturn(failure);
    TransactionContext joined = joinedContext(commandContext);

    try (MockedStatic<TransactionRollbackTracker> tracker =
        mockStatic(TransactionRollbackTracker.class)) {
      joined.rollback();

      tracker.verify(() -> TransactionRollbackTracker.recordRollback(failure));
    }
  }

  @Test
  void anEnclosedCommandsOptimisticConflictReplaysTheWholeUnit() {
    omTransactionOpen = true;
    FlowableOptimisticLockingException conflict =
        new FlowableOptimisticLockingException("updated by another transaction");

    Throwable recorded = rollBackWith(conflict);

    assertTrue(DeadlockRetry.isDeadlock(recorded), "the outermost boundary replays it");
    assertSame(conflict, recorded.getCause());
  }

  @Test
  void anOptimisticConflictInATransactionTheBridgeOpenedGoesBackToTheEngine() {
    FlowableOptimisticLockingException jobTaken =
        new FlowableOptimisticLockingException("job locked by another server");

    Throwable recorded = rollBackWith(jobTaken);

    assertSame(jobTaken, recorded);
    assertFalse(DeadlockRetry.isDeadlock(recorded));
  }

  @Test
  void aQueryWithNoTransactionOpenReadsOnItsOwnConnection() {
    bridge.execute(new CommandConfig(), mock(AbstractQuery.class), executor);

    assertTrue(workflowTransactions.isEmpty());
    assertInstanceOf(JdbcTransaction.class, sessionTransaction.get());
  }

  @Test
  void aQueryInsideTheOmTransactionJoinsItToSeeItsWrites() {
    omTransactionOpen = true;

    bridge.execute(new CommandConfig(), mock(AbstractQuery.class), executor);

    assertInstanceOf(ManagedTransaction.class, sessionTransaction.get());
  }

  private Throwable rollBackWith(Throwable failure) {
    CommandContext commandContext = mock(CommandContext.class);
    when(commandContext.getException()).thenReturn(failure);
    TransactionContext joined = joinedContext(commandContext);
    AtomicReference<Throwable> recorded = new AtomicReference<>();
    try (MockedStatic<TransactionRollbackTracker> tracker =
        mockStatic(TransactionRollbackTracker.class)) {
      tracker
          .when(() -> TransactionRollbackTracker.recordRollback(any()))
          .thenAnswer(
              invocation -> {
                recorded.set(invocation.getArgument(0));
                return null;
              });
      joined.rollback();
    }
    return recorded.get();
  }

  /** The context a joined command gets: opened while the bridge marks the command joined. */
  private TransactionContext joinedContext(CommandContext commandContext) {
    AtomicReference<TransactionContext> opened = new AtomicReference<>();
    CommandInterceptor next = mock(CommandInterceptor.class);
    when(next.execute(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              opened.set(bridge.openTransactionContext(commandContext));
              return null;
            });
    bridge.setNext(next);
    execute(new CommandConfig());
    return opened.get();
  }
}
