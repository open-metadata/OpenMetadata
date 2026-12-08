package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.core.transaction.TransactionHandler;
import org.junit.jupiter.api.Test;

/**
 * Concurrent tests open and close decorators on the server's one Jdbi in any order. Each must see
 * every statement from its registration to its own close, whatever the others do. Statements are
 * driven through the installed logger by hand, so no database is needed.
 */
class JdbiDecoratorStackTest {

  private static Jdbi unconnectedJdbi() {
    return Jdbi.create(
        () -> {
          throw new UnsupportedOperationException("unit test: no database");
        });
  }

  private static SqlLogger installed(final Jdbi jdbi) {
    return jdbi.getConfig(SqlStatements.class).getSqlLogger();
  }

  @Test
  void decoratorsClosedOutOfOrderEachSeeStatementsUntilTheirOwnClose() {
    final Jdbi jdbi = unconnectedJdbi();
    final var server = new Recording();
    jdbi.setSqlLogger(server);
    final var first = new Recording();
    final var second = new Recording();
    final var firstRegistration = JdbiDecoratorStack.addSqlLogger(jdbi, first);
    final var secondRegistration = JdbiDecoratorStack.addSqlLogger(jdbi, second);
    final SqlLogger stack = installed(jdbi);

    stack.logBeforeExecution(null);
    firstRegistration.close();
    stack.logBeforeExecution(null);
    secondRegistration.close();
    stack.logBeforeExecution(null);

    assertEquals(3, server.statements.get(), "the server's own logger sees every statement");
    assertEquals(1, first.statements.get());
    assertEquals(2, second.statements.get(), "closing the first must not drop the second");
    assertSame(stack, installed(jdbi), "the stack stays installed once every decorator closed");
  }

  @Test
  void aDecoratorThatThrowsDoesNotHideTheStatementFromTheOthers() {
    final Jdbi jdbi = unconnectedJdbi();
    final var failing = new Recording(new IllegalStateException("injected"));
    final var watching = new Recording();
    try (var probe = JdbiDecoratorStack.addSqlLogger(jdbi, failing);
        var counter = JdbiDecoratorStack.addSqlLogger(jdbi, watching)) {
      final var thrown =
          assertThrows(IllegalStateException.class, () -> installed(jdbi).logAfterExecution(null));

      assertEquals("injected", thrown.getMessage());
      assertEquals(1, watching.statements.get());
    }
  }

  @Test
  void decoratorsOpenedAndClosedFromManyThreadsShareOneStackAndLeaveNoneBehind()
      throws InterruptedException {
    final Jdbi jdbi = unconnectedJdbi();
    final var server = new Recording();
    jdbi.setSqlLogger(server);
    final int threads = 8;
    final int rounds = 200;
    final var observed = new Observed();
    final var start = new CountDownLatch(1);
    final List<Thread> workers = new ArrayList<>();
    for (int index = 0; index < threads; index++) {
      workers.add(Thread.ofPlatform().start(() -> openLogAndClose(jdbi, rounds, start, observed)));
    }
    start.countDown();
    for (final Thread worker : workers) {
      worker.join();
    }
    final Map<Recording, Integer> before = observed.counts();

    installed(jdbi).logBeforeExecution(null);

    assertTrue(observed.misses.isEmpty(), observed.misses.toString());
    assertEquals(Set.of(installed(jdbi)), observed.stacks, "every thread joined the same stack");
    assertEquals(before, observed.counts(), "a closed decorator saw a later statement");
    assertEquals(threads * rounds + 1, server.statements.get());
  }

  @Test
  void transactionListenersShareOneHandlerAroundTheServers() {
    final Jdbi jdbi = unconnectedJdbi();
    final TransactionHandler server = jdbi.getTransactionHandler();
    final var listener = new CountingTransactions();
    final var first = JdbiDecoratorStack.addTransactionListener(jdbi, listener);
    final TransactionHandler stack = jdbi.getTransactionHandler();
    final var second = JdbiDecoratorStack.addTransactionListener(jdbi, listener);

    assertNotSame(server, stack);
    assertSame(stack, jdbi.getTransactionHandler());
    first.close();
    second.close();
    assertSame(stack, jdbi.getTransactionHandler());
  }

  private static void openLogAndClose(
      final Jdbi jdbi, final int rounds, final CountDownLatch start, final Observed observed) {
    awaitStart(start);
    for (int round = 0; round < rounds; round++) {
      final var own = new Recording();
      observed.decorators.add(own);
      try (var registration = JdbiDecoratorStack.addSqlLogger(jdbi, own)) {
        final SqlLogger stack = installed(jdbi);
        observed.stacks.add(stack);
        stack.logBeforeExecution(null);
      }
      if (own.statements.get() == 0) {
        observed.misses.add("a decorator missed a statement logged while it was registered");
      }
    }
  }

  private static void awaitStart(final CountDownLatch start) {
    try {
      start.await();
    } catch (final InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  /** What the worker threads saw: the installed loggers, their decorators and any misses. */
  private static final class Observed {
    private final Set<SqlLogger> stacks = ConcurrentHashMap.newKeySet();
    private final Queue<Recording> decorators = new ConcurrentLinkedQueue<>();
    private final Queue<String> misses = new ConcurrentLinkedQueue<>();

    Map<Recording, Integer> counts() {
      final Map<Recording, Integer> counts = new HashMap<>();
      decorators.forEach(decorator -> counts.put(decorator, decorator.statements.get()));
      return counts;
    }
  }

  private static final class Recording implements SqlLogger {
    private final AtomicInteger statements = new AtomicInteger();
    private final RuntimeException failure;

    Recording() {
      this(null);
    }

    Recording(final RuntimeException failure) {
      this.failure = failure;
    }

    @Override
    public void logBeforeExecution(final StatementContext context) {
      statements.incrementAndGet();
    }

    @Override
    public void logAfterExecution(final StatementContext context) {
      statements.incrementAndGet();
      if (failure != null) {
        throw failure;
      }
    }
  }

  private static final class CountingTransactions
      implements JdbiDecoratorStack.TransactionListener {
    private final AtomicInteger events = new AtomicInteger();

    @Override
    public void committed() {
      events.incrementAndGet();
    }

    @Override
    public void rolledBack() {
      events.incrementAndGet();
    }
  }
}
