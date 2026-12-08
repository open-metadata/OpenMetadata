package org.openmetadata.it.util;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.openmetadata.service.monitoring.RequestLatencyContext;

/**
 * Counts the matching statements in its scope. It joins {@link JdbiDecoratorStack}, so counters and
 * probes of concurrent tests never drop one another; the scope keeps their statements out.
 */
public final class SqlQueryCounter implements SqlLogger, AutoCloseable {
  private final String fragment;
  private final Predicate<StatementContext> inScope;
  private final AtomicInteger count = new AtomicInteger();
  private final JdbiDecoratorStack.Registration registration;

  /** Counts statements issued on the calling thread, so background jobs cannot contribute. */
  public SqlQueryCounter(Jdbi jdbi, String fragment) {
    this(jdbi, fragment, callingThread());
  }

  /**
   * Counts statements issued while serving an HTTP request, for tests that drive the server over
   * REST and so cannot use the calling thread as the scope.
   *
   * <p>This matches <em>any</em> in-flight request. {@link RequestLatencyContext} carries no test
   * identity, so if another request can run a statement matching {@code fragment} concurrently, use
   * {@link #forRequests(Jdbi, String, Predicate)} with a {@link StatementScopes} predicate.
   */
  public static SqlQueryCounter forRequests(final Jdbi jdbi, final String fragment) {
    return forRequests(jdbi, fragment, ignored -> true);
  }

  /**
   * As {@link #forRequests(Jdbi, String)}, but the caller narrows the scope further by inspecting
   * the statement — its rendered SQL, bindings or attributes — so a concurrent request cannot be
   * counted as if it were the one under test.
   */
  public static SqlQueryCounter forRequests(
      final Jdbi jdbi, final String fragment, final Predicate<StatementContext> statement) {
    return new SqlQueryCounter(
        jdbi,
        fragment,
        context -> RequestLatencyContext.getContext() != null && statement.test(context));
  }

  SqlQueryCounter(Jdbi jdbi, String fragment, Predicate<StatementContext> inScope) {
    this.inScope = inScope;
    this.fragment = SqlFailureProbe.matchable(fragment);
    this.registration = JdbiDecoratorStack.addSqlLogger(jdbi, this);
  }

  public int count() {
    return count.get();
  }

  /**
   * Counts a statement if it matches and is in scope. The scope is asked only about matching
   * statements, since it may read the bindings. Separated from {@link #logBeforeExecution} so the
   * match and the scope can be exercised without a database.
   */
  boolean record(final StatementContext context, final String renderedSql) {
    if (SqlFailureProbe.matchable(renderedSql).contains(fragment) && inScope.test(context)) {
      count.incrementAndGet();
      return true;
    }
    return false;
  }

  private static Predicate<StatementContext> callingThread() {
    final Thread owner = Thread.currentThread();
    return ignored -> Thread.currentThread() == owner;
  }

  @Override
  public void logBeforeExecution(StatementContext context) {
    record(context, context.getRenderedSql());
  }

  @Override
  public void close() {
    registration.close();
  }
}
