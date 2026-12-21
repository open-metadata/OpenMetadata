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

import io.micrometer.core.instrument.Metrics;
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
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.jdbi3.WorkflowConnections;

/**
 * Runs every Flowable command that needs a transaction inside an OpenMetadata {@link UnitOfWork},
 * joining the unit open on the thread or opening one, as Flowable's Spring integration does. It is
 * installed through Flowable's configuration hooks (a command interceptor, the MyBatis transaction
 * factory and the transaction context factory); Flowable still believes it manages its own
 * transactions.
 *
 * <p>The decision is taken per command that gets its own command context and read by the two
 * factories when that context opens its transaction context and its MyBatis session. A joined
 * command flushes on the unit's connection and never commits, rolls back or closes it. {@code
 * REQUIRES_NEW} commands (after-commit listeners) and {@code NOT_SUPPORTED} ones keep their own
 * connection from the engine's pool and commit on their own. A unit the bridge opens runs on the
 * engine's pool ({@link WorkflowConnections}), so a job, a timer or an acquisition never takes a
 * connection from the pool API requests use.
 */
final class OmTransactionBridge extends AbstractCommandInterceptor
    implements TransactionFactory, TransactionContextFactory {

  /** Per thread, innermost first: how each command with its own context runs. */
  private static final ThreadLocal<Deque<Join>> JOINED = ThreadLocal.withInitial(ArrayDeque::new);

  /** How a command with its own context relates to the OpenMetadata unit. */
  private enum Join {
    /** Its own connection and transaction from the engine's pool. */
    OWN,
    /** The bridge opened the unit for it; the engine answers its conflicts. */
    OPENED,
    /** It joined a unit OpenMetadata had open; a conflict replays that whole unit. */
    ENCLOSED
  }

  private static final String SERIALIZATION_FAILURE = "40001";

  private final Units units;
  private final TransactionFactory ownTransactions = new JdbcTransactionFactory();
  private final TransactionContextFactory ownContexts =
      new StandaloneMybatisTransactionContextFactory();

  OmTransactionBridge(Units units) {
    this.units = units;
  }

  static void install(ProcessEngineConfigurationImpl configuration) {
    OmTransactionBridge bridge = new OmTransactionBridge(Units.OM);
    configuration.addCustomPreCommandInterceptor(bridge);
    configuration.setTransactionFactory(bridge);
    configuration.setTransactionContextFactory(bridge);
    configuration.setDelegateInterceptor(new StepSavepoints(Units.OM, Metrics.globalRegistry));
  }

  @Override
  public <T> T execute(CommandConfig config, Command<T> command, CommandExecutor executor) {
    return opensItsOwnContext(config)
        ? runInOwnContext(config, command, executor)
        : next.execute(config, command, executor);
  }

  /**
   * A {@code REQUIRED} command joins the unit open on this thread as it is, or opens one. A query
   * with no unit open reads on its own connection: it writes nothing, so it needs no unit.
   */
  private <T> T runInOwnContext(
      CommandConfig config, Command<T> command, CommandExecutor executor) {
    boolean required = config.getTransactionPropagation() == TransactionPropagation.REQUIRED;
    boolean enclosed = units.current().isPresent();
    Join join =
        !required || (!enclosed && command instanceof AbstractQuery<?, ?>)
            ? Join.OWN
            : enclosed ? Join.ENCLOSED : Join.OPENED;
    return join == Join.OPENED
        ? WorkflowConnections.onEnginePool(
            () -> units.run(() -> runMarked(join, config, command, executor)))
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
        ? new ManagedTransaction(units.current().orElseThrow().handle().getConnection(), false)
        : ownTransactions.newTransaction(dataSource, level, autoCommit);
  }

  @Override
  public TransactionContext openTransactionContext(CommandContext commandContext) {
    return joined()
        ? new JoinedTransactionContext(
            commandContext, units.current().orElseThrow(), JOINED.get().peek() == Join.ENCLOSED)
        : ownContexts.openTransactionContext(commandContext);
  }

  /** A joined command's transaction, which its unit commits or rolls back at its boundary. */
  private static final class JoinedTransactionContext implements TransactionContext {
    private final CommandContext commandContext;
    private final UnitOfWork unit;
    private final boolean enclosed;
    private final Map<TransactionState, List<TransactionListener>> listeners =
        new EnumMap<>(TransactionState.class);

    private JoinedTransactionContext(
        CommandContext commandContext, UnitOfWork unit, boolean enclosed) {
      this.commandContext = commandContext;
      this.unit = unit;
      this.enclosed = enclosed;
    }

    @Override
    public void addTransactionListener(TransactionState state, TransactionListener listener) {
      listeners.computeIfAbsent(state, ignored -> new ArrayList<>()).add(listener);
    }

    /**
     * After-commit listeners wait for the unit's commit, and run in a command of their own as
     * Flowable runs them, with the executor captured now: none is bound to the thread then.
     */
    @Override
    public void commit() {
      fire(TransactionState.COMMITTING);
      List<TransactionListener> committed =
          listeners.getOrDefault(TransactionState.COMMITTED, List.of());
      if (!committed.isEmpty()) {
        CommandExecutor executor = commandContext.getCommandExecutor();
        unit.afterCommit(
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
      unit.markRollbackOnly(replayable(commandContext.getException()));
      fire(TransactionState.ROLLED_BACK);
    }

    /**
     * An optimistic-lock conflict means another transaction committed the same engine row first.
     * The engine's answer is to run the command again; in an enclosing unit that is the whole
     * unit, so it is recorded as the serialization failure ({@code 40001}) the unit replays. In a
     * unit the bridge opened it stays as it is and goes back to the engine, which retries its own
     * job or acquisition.
     */
    private Throwable replayable(Throwable failure) {
      Throwable cause = failure;
      if (failure == null) {
        cause = new IllegalStateException("A Flowable command rolled back its transaction");
      } else if (enclosed && failure instanceof FlowableOptimisticLockingException) {
        cause =
            new SQLTransactionRollbackException(
                failure.getMessage(), SERIALIZATION_FAILURE, failure);
      }
      return cause;
    }

    private void fire(TransactionState state) {
      listeners
          .getOrDefault(state, List.of())
          .forEach(listener -> listener.execute(commandContext));
    }
  }
}
