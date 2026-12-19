package org.openmetadata.it.util;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;

/** Counts matching SQL statements via a thread-safe multiplexed {@link SqlLogger}. */
public final class SqlQueryCounter implements SqlLogger, AutoCloseable {
  private final JdbiSqlLoggerRegistry.Registration registration;
  private final TestRequestScope.Scope requestScope;
  private final String fragment;
  private final Predicate<StatementContext> inScope;
  private final AtomicInteger count = new AtomicInteger();

  /** Counts statements issued on the calling thread, so background jobs cannot contribute. */
  public SqlQueryCounter(final Jdbi jdbi, final String fragment) {
    this(jdbi, fragment, callingThread(), null);
  }

  /**
   * Counts statements issued while serving HTTP requests sent by the calling test thread.
   *
   * <p>Opens a re-entrant {@link TestRequestScope} so outbound requests carry {@code X-OM-Test-Id}
   * and only statements belonging to this test's correlated requests are counted.
   */
  public static SqlQueryCounter forRequests(final Jdbi jdbi, final String fragment) {
    return forRequests(jdbi, fragment, ignored -> true);
  }

  /**
   * As {@link #forRequests(Jdbi, String)}, narrowing the match further with {@code statement} on
   * top of the active {@link TestRequestScope} correlation ID.
   */
  public static SqlQueryCounter forRequests(
      final Jdbi jdbi, final String fragment, final Predicate<StatementContext> statement) {
    Objects.requireNonNull(jdbi, "jdbi");
    Objects.requireNonNull(fragment, "fragment");
    Objects.requireNonNull(statement, "statement");
    final TestRequestScope.Scope scope = TestRequestScope.open();
    final String scopeId = scope.id();
    try {
      return new SqlQueryCounter(
          jdbi,
          fragment,
          context -> TestRequestScope.matchesCurrentRequest(scopeId) && statement.test(context),
          scope);
    } catch (final Throwable failure) {
      scope.close();
      throw failure;
    }
  }

  SqlQueryCounter(
      final Jdbi jdbi, final String fragment, final Predicate<StatementContext> inScope) {
    this(jdbi, fragment, inScope, null);
  }

  private SqlQueryCounter(
      final Jdbi jdbi,
      final String fragment,
      final Predicate<StatementContext> inScope,
      final TestRequestScope.Scope requestScope) {
    this.inScope = inScope;
    this.requestScope = requestScope;
    this.fragment = SqlFailureProbe.matchable(fragment);
    this.registration = JdbiSqlLoggerRegistry.register(jdbi, this);
  }

  public int count() {
    return count.get();
  }

  /**
   * Counts a statement if it is in scope and matches. Separated from {@link #logBeforeExecution} so
   * the match and the scope can be exercised without a database.
   */
  boolean record(final StatementContext context, final String renderedSql) {
    final boolean matched =
        inScope.test(context) && SqlFailureProbe.matchable(renderedSql).contains(fragment);
    if (matched) {
      count.incrementAndGet();
    }
    return matched;
  }

  private static Predicate<StatementContext> callingThread() {
    final Thread owner = Thread.currentThread();
    return ignored -> Thread.currentThread() == owner;
  }

  @Override
  public void logBeforeExecution(final StatementContext context) {
    record(context, context.getRenderedSql());
  }

  @Override
  public void close() {
    try {
      registration.close();
    } finally {
      if (requestScope != null) {
        requestScope.close();
      }
    }
  }
}
