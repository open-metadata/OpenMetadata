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

import java.sql.Connection;
import java.sql.SQLTransactionRollbackException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.apache.ibatis.session.TransactionIsolationLevel;
import org.apache.ibatis.transaction.Transaction;
import org.apache.ibatis.transaction.TransactionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.ibatis.transaction.managed.ManagedTransaction;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.cfg.TransactionContext;
import org.flowable.common.engine.impl.cfg.TransactionContextFactory;
import org.flowable.common.engine.impl.cfg.TransactionListener;
import org.flowable.common.engine.impl.cfg.TransactionPropagation;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.cfg.standalone.StandaloneMybatisTransactionContextFactory;
import org.flowable.common.engine.impl.context.Context;
import org.flowable.common.engine.impl.interceptor.AbstractCommandInterceptor;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandConfig;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.common.engine.impl.interceptor.CommandExecutor;
import org.flowable.common.engine.impl.query.AbstractQuery;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.openmetadata.service.jdbi3.TransactionRollbackTracker;
import org.openmetadata.service.jdbi3.WorkflowConnections;
import org.openmetadata.service.jdbi3.WorkflowTransaction;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Runs every Flowable command that needs a transaction inside the OpenMetadata one, joining the
 * transaction open on the thread or opening a {@link WorkflowTransaction}, as Flowable's Spring
 * integration does (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction).
 *
 * <p>The decision is taken per command that gets its own command context and read by the two
 * factories when that context opens its transaction context and its MyBatis session. A joined
 * command flushes on the OpenMetadata connection and never commits, rolls back or closes it.
 * {@code REQUIRES_NEW} commands (the id generator, after-commit listeners) and {@code
 * NOT_SUPPORTED} ones keep their own connection from the engine's pool and commit on their own.
 * A transaction the bridge opens runs on the engine's pool too ({@link WorkflowConnections}): a
 * job, a timer or an acquisition never takes a connection from the pool API requests use.
 */
final class OmTransactionBridge extends AbstractCommandInterceptor
    implements TransactionFactory, TransactionContextFactory {

  /** Per thread, innermost first: how each command with its own context runs. */
  private static final ThreadLocal<Deque<Join>> JOINED = ThreadLocal.withInitial(ArrayDeque::new);

  /** How a command with its own context relates to the OpenMetadata transaction. */
  private enum Join {
    /** Its own connection and transaction from the engine's pool. */
    OWN,
    /** The bridge opened the OpenMetadata transaction for it; the engine answers its conflicts. */
    OPENED,
    /** It joined a transaction OpenMetadata had open; a conflict replays that whole unit. */
    ENCLOSED
  }

  private static final String SERIALIZATION_FAILURE = "40001";

  private final TransactionFactory ownTransactions = new JdbcTransactionFactory();
  private final TransactionContextFactory ownContexts =
      new StandaloneMybatisTransactionContextFactory();

  static void install(ProcessEngineConfigurationImpl configuration) {
    OmTransactionBridge bridge = new OmTransactionBridge();
    configuration.addCustomPreCommandInterceptor(bridge);
    configuration.setTransactionFactory(bridge);
    configuration.setTransactionContextFactory(bridge);
    configuration.setDelegateInterceptor(new StepSavepoints());
  }

  @Override
  public <T> T execute(CommandConfig config, Command<T> command, CommandExecutor executor) {
    return opensItsOwnContext(config)
        ? runInOwnContext(config, command, executor)
        : next.execute(config, command, executor);
  }

  /**
   * A {@code REQUIRED} command joins the transaction open on this thread as it is, or opens one. A
   * joined command takes no savepoint: its failure fails the whole attempt, so a savepoint would
   * undo nothing the attempt keeps. A query with no transaction open reads on its own connection,
   * as it did before the bridge: it writes nothing, so it needs no OpenMetadata transaction.
   */
  private <T> T runInOwnContext(
      CommandConfig config, Command<T> command, CommandExecutor executor) {
    boolean required = config.getTransactionPropagation() == TransactionPropagation.REQUIRED;
    boolean enclosed = WorkflowTransaction.currentConnection().isPresent();
    Join join =
        !required || (!enclosed && command instanceof AbstractQuery<?, ?>)
            ? Join.OWN
            : enclosed ? Join.ENCLOSED : Join.OPENED;
    return join == Join.OPENED
        ? WorkflowConnections.onEnginePool(
            () -> WorkflowTransaction.run(() -> runMarked(join, config, command, executor)))
        : runMarked(join, config, command, executor);
  }

  /** The rule {@code CommandContextInterceptor} applies next in the chain. */
  private static boolean opensItsOwnContext(CommandConfig config) {
    CommandContext current = Context.getCommandContext();
    return !config.isContextReusePossible() || current == null || current.getException() != null;
  }

  private <T> T runMarked(
      Join join, CommandConfig config, Command<T> command, CommandExecutor executor) {
    Deque<Join> decisions = JOINED.get();
    decisions.push(join);
    try {
      return next.execute(config, command, executor);
    } finally {
      decisions.pop();
    }
  }

  private static boolean joined() {
    Join join = JOINED.get().peek();
    return join != null && join != Join.OWN;
  }

  @Override
  public Transaction newTransaction(Connection connection) {
    return ownTransactions.newTransaction(connection);
  }

  @Override
  public Transaction newTransaction(
      DataSource dataSource, TransactionIsolationLevel level, boolean autoCommit) {
    return joined()
        ? new ManagedTransaction(WorkflowTransaction.currentConnection().orElseThrow(), false)
        : ownTransactions.newTransaction(dataSource, level, autoCommit);
  }

  @Override
  public TransactionContext openTransactionContext(CommandContext commandContext) {
    return joined()
        ? new JoinedTransactionContext(commandContext, JOINED.get().peek() == Join.ENCLOSED)
        : ownContexts.openTransactionContext(commandContext);
  }

  /** A joined command's transaction, which OpenMetadata commits or rolls back at its boundary. */
  private static final class JoinedTransactionContext implements TransactionContext {
    private final CommandContext commandContext;
    private final boolean enclosed;
    private final Map<TransactionState, List<TransactionListener>> listeners =
        new EnumMap<>(TransactionState.class);

    private JoinedTransactionContext(CommandContext commandContext, boolean enclosed) {
      this.commandContext = commandContext;
      this.enclosed = enclosed;
    }

    @Override
    public void addTransactionListener(TransactionState state, TransactionListener listener) {
      listeners.computeIfAbsent(state, ignored -> new ArrayList<>()).add(listener);
    }

    /**
     * After-commit listeners wait for the OpenMetadata commit, and run in a command of their own
     * as Flowable runs them, with the executor captured now: none is bound to the thread then.
     */
    @Override
    public void commit() {
      fire(TransactionState.COMMITTING);
      List<TransactionListener> committed =
          listeners.getOrDefault(TransactionState.COMMITTED, List.of());
      if (!committed.isEmpty()) {
        CommandExecutor executor = commandContext.getCommandExecutor();
        PostCommitActionQueue.runOrDefer(
            () ->
                executor.execute(
                    new CommandConfig(false, TransactionPropagation.REQUIRES_NEW),
                    context -> {
                      committed.forEach(listener -> listener.execute(context));
                      return null;
                    }));
      }
    }

    @Override
    public void rollback() {
      fire(TransactionState.ROLLINGBACK);
      TransactionRollbackTracker.recordRollback(replayable(commandContext.getException()));
      fire(TransactionState.ROLLED_BACK);
    }

    /**
     * An optimistic-lock conflict means another transaction committed the same engine row first.
     * The engine's answer is to run the command again; in an enclosing OpenMetadata transaction that
     * is the whole unit, so it is recorded as the serialization failure ({@code 40001}) the
     * outermost boundary replays. In a transaction the bridge opened it stays as it is and goes back
     * to the engine, which retries its own job or acquisition.
     */
    private Throwable replayable(Throwable failure) {
      return enclosed && failure instanceof FlowableOptimisticLockingException
          ? new SQLTransactionRollbackException(
              failure.getMessage(), SERIALIZATION_FAILURE, failure)
          : failure;
    }

    private void fire(TransactionState state) {
      listeners
          .getOrDefault(state, List.of())
          .forEach(listener -> listener.execute(commandContext));
    }
  }
}
