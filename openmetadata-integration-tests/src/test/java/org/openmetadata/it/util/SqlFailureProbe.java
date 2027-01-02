package org.openmetadata.it.util;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.openmetadata.service.Entity;

/**
 * Fails a real SQL operation after execution, once, without affecting background jobs.
 *
 * <p>The failure is thrown from {@code logAfterExecution}, so the statement really did run before
 * the caller sees the error — which is what makes it usable for atomicity tests: the rollback has
 * something to undo.
 */
public final class SqlFailureProbe implements SqlLogger, AutoCloseable {
  private final JdbiSqlLoggerRegistry.Registration registration;
  private final TestRequestScope.Scope requestScope;
  private final String fragment;
  private final Supplier<RuntimeException> failure;
  private final Predicate<StatementContext> inScope;

  /**
   * Exactly-once is a contract, not an optimisation: a probe that fires twice fails an operation the
   * test never intended to fail, and the resulting assertion error points at the wrong place.
   * Claiming it with {@code compareAndSet} keeps that true no matter which thread runs the
   * statement, and makes the flag visible to the thread that reads {@link #injected()}.
   */
  private final AtomicBoolean injected = new AtomicBoolean();

  private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  /** Fails the first matching statement issued on the calling thread. */
  public SqlFailureProbe(
      final Jdbi jdbi, final String fragment, final Supplier<RuntimeException> failure) {
    this(jdbi, fragment, failure, callingThread(), null);
  }

  /**
   * Fails the first matching statement issued on the calling thread so concurrent tests and worker
   * threads cannot trigger or consume the injection.
   */
  public static SqlFailureProbe forCallingThread(
      final Jdbi jdbi, final String fragment, final Supplier<RuntimeException> failure) {
    return new SqlFailureProbe(jdbi, fragment, failure);
  }

  /**
   * Fails the first matching statement issued while serving an HTTP request sent by the calling
   * test thread. Opens a re-entrant {@link TestRequestScope} so concurrent sibling requests cannot
   * consume this test's failure injection.
   */
  public static SqlFailureProbe forRequests(
      final Jdbi jdbi,
      final String fragment,
      final Supplier<RuntimeException> failure,
      final Predicate<StatementContext> statement) {
    Objects.requireNonNull(jdbi, "jdbi");
    Objects.requireNonNull(fragment, "fragment");
    Objects.requireNonNull(failure, "failure");
    Objects.requireNonNull(statement, "statement");
    final TestRequestScope.Scope scope = TestRequestScope.open();
    final String scopeId = scope.id();
    try {
      return new SqlFailureProbe(
          jdbi,
          fragment,
          failure,
          context -> TestRequestScope.matchesCurrentRequest(scopeId) && statement.test(context),
          scope);
    } catch (final Throwable constructionFailure) {
      scope.close();
      throw constructionFailure;
    }
  }

  /**
   * As {@link #forRequests(Jdbi, String, Supplier, Predicate)}, on the server's own {@link Jdbi}: a
   * probe on {@code TestSuiteBootstrap.getJdbi()} sees none of the server's statements.
   */
  public static SqlFailureProbe forRequests(
      final String fragment,
      final Supplier<RuntimeException> failure,
      final Predicate<StatementContext> statement) {
    return forRequests(Entity.getJdbi(), fragment, failure, statement);
  }

  /**
   * The failure shape {@code DeadlockRetry} replays — SQLSTATE 40001, vendor code 1213 — for use as
   * the {@code failure} argument of any constructor here.
   *
   * <p>Deliberately a supplier rather than a pre-built probe. A {@code deadlockOnce(jdbi, fragment)}
   * convenience would have to pick a scope, and picking the wrong one fails silently: a
   * calling-thread probe never fires for a statement a REST call runs on a Jetty worker, so the test
   * passes without ever exercising the replay. Composing the failure with an explicit scope makes
   * that mistake impossible to make by accident:
   *
   * <pre>{@code
   * // statement issued on this thread
   * new SqlFailureProbe(jdbi, "update chart_entity", deadlock())
   *
   * // statement issued while serving a request the caller identifies
   * SqlFailureProbe.forRequests(jdbi, "update chart_entity", deadlock(), mine::matches)
   * }</pre>
   *
   * <p>To both count statements and inject, nest a {@link SqlQueryCounter} around the probe — both
   * register through {@link JdbiSqlLoggerRegistry}, so they compose safely even concurrently.
   */
  public static Supplier<RuntimeException> deadlock() {
    return () ->
        new RuntimeException(
            "Injected deadlock after SQL write", new SQLException("Deadlock", "40001", 1213));
  }

  SqlFailureProbe(
      final Jdbi jdbi,
      final String fragment,
      final Supplier<RuntimeException> failure,
      final Predicate<StatementContext> inScope) {
    this(jdbi, fragment, failure, inScope, null);
  }

  private SqlFailureProbe(
      final Jdbi jdbi,
      final String fragment,
      final Supplier<RuntimeException> failure,
      final Predicate<StatementContext> inScope,
      final TestRequestScope.Scope requestScope) {
    this.fragment = matchable(fragment);
    this.failure = failure;
    this.inScope = inScope;
    this.requestScope = requestScope;
    this.registration = JdbiSqlLoggerRegistry.register(jdbi, this);
  }

  /** Whether the failure has already been injected. */
  public boolean injected() {
    return injected.get();
  }

  /**
   * Claims the single injection for a statement, or declines it. Separated from {@link
   * #logAfterExecution} so the match, the scope and the exactly-once claim can be exercised without
   * a database.
   */
  boolean claimInjection(final StatementContext context, final String renderedSql) {
    return inScope.test(context)
        && matchable(renderedSql).contains(fragment)
        && injected.compareAndSet(false, true);
  }

  /**
   * The failure this probe would raise for a statement, or {@code null} when it declines to claim
   * it. Lets a test assert on the configured failure without a database to trigger it.
   */
  RuntimeException failureFor(final StatementContext context, final String renderedSql) {
    return claimInjection(context, renderedSql) ? failure.get() : null;
  }

  /**
   * Lower-cased SQL with block comments removed and whitespace collapsed, so a fragment such as
   * {@code "delete from chart_entity"} still matches a statement whose optimizer hint sits between
   * {@code DELETE} and {@code FROM}, as {@code EntityDAO.deleteByIds} emits.
   */
  static String matchable(final String sql) {
    final String withoutComments = BLOCK_COMMENT.matcher(sql).replaceAll(" ");
    return WHITESPACE.matcher(withoutComments).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
  }

  private static Predicate<StatementContext> callingThread() {
    final Thread owner = Thread.currentThread();
    return ignored -> Thread.currentThread() == owner;
  }

  @Override
  public void logAfterExecution(final StatementContext context) {
    final RuntimeException injectedFailure = failureFor(context, context.getRenderedSql());
    if (injectedFailure != null) {
      throw injectedFailure;
    }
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
