package org.openmetadata.it.util;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.openmetadata.service.Entity;
import org.openmetadata.service.projection.CaptureStatements;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.policyevaluator.SubjectCache;

/** Counts matching SQL statements via a thread-safe multiplexed {@link SqlLogger}. */
public final class SqlQueryCounter implements SqlLogger, AutoCloseable {
  record Frame(String className, String methodName) {}

  private static final StackWalker STACK_WALKER = StackWalker.getInstance();
  private static final ThreadLocal<List<Frame>> TEST_STACK_FRAMES = new ThreadLocal<>();
  private static final String SUBJECT_CACHE_CLASS_PREFIX = SubjectCache.class.getName();
  private static final String SETTINGS_LOADER_CLASS =
      SettingsCache.class.getName() + "$SettingsLoader";
  private static final String SHARED_OWNER_POLICIES_SCOPE_METHOD = "withOwnerTeamPoliciesShared";
  private static final Predicate<StatementContext> EXCLUDING_CACHE_RELOADS =
      excludingFrames(frame -> isSubjectCacheReloadFrame(frame) || isSettingsReloadFrame(frame));

  private final JdbiSqlLoggerRegistry.Registration registration;
  private final TestRequestScope.Scope requestScope;
  private final String fragment;
  private final Predicate<StatementContext> inScope;
  private final Predicate<StatementContext> statementFilter;
  private final AtomicInteger count = new AtomicInteger();

  /**
   * Counts statements issued on the calling thread, excluding {@link SubjectCache} and {@link
   * SettingsCache} reloads: both caches expire, and concurrent tests invalidate them.
   */
  public SqlQueryCounter(final Jdbi jdbi, final String fragment) {
    this(jdbi, fragment, callingThread(), EXCLUDING_CACHE_RELOADS, null);
  }

  /**
   * Counts statements issued while serving HTTP requests sent by the calling test thread.
   *
   * <p>Opens a re-entrant {@link TestRequestScope} so outbound requests carry {@code X-OM-Test-Id}
   * and only statements belonging to this test's correlated requests are counted. Statements
   * executed inside {@link SubjectCache} and {@link SettingsCache} reloads are excluded by default.
   */
  public static SqlQueryCounter forRequests(final Jdbi jdbi, final String fragment) {
    return forRequests(jdbi, fragment, EXCLUDING_CACHE_RELOADS);
  }

  /** As {@link #forRequests(Jdbi, String)}, on the server's own {@link Jdbi} (R2c). */
  public static SqlQueryCounter forRequests(final String fragment) {
    return forRequests(Entity.getJdbi(), fragment);
  }

  /** As {@link #forRequests(Jdbi, String, Predicate)}, on the server's own {@link Jdbi} (R2c). */
  public static SqlQueryCounter forRequests(
      final String fragment, final Predicate<StatementContext> statement) {
    return forRequests(Entity.getJdbi(), fragment, statement);
  }

  /**
   * As {@link #forRequests(Jdbi, String)}, narrowing the match further with {@code statement} on
   * top of the active {@link TestRequestScope} correlation ID and the default exclusion of cache
   * reloads.
   */
  public static SqlQueryCounter forRequests(
      final Jdbi jdbi, final String fragment, final Predicate<StatementContext> statement) {
    Objects.requireNonNull(jdbi, "jdbi");
    Objects.requireNonNull(fragment, "fragment");
    Objects.requireNonNull(statement, "statement");
    final Predicate<StatementContext> filter =
        statement == EXCLUDING_CACHE_RELOADS
            ? EXCLUDING_CACHE_RELOADS
            : EXCLUDING_CACHE_RELOADS.and(statement);
    final TestRequestScope.Scope scope = TestRequestScope.open();
    final String scopeId = scope.id();
    try {
      return new SqlQueryCounter(
          jdbi,
          fragment,
          ignored -> TestRequestScope.matchesCurrentRequest(scopeId),
          filter,
          scope);
    } catch (final Throwable failure) {
      scope.close();
      throw failure;
    }
  }

  SqlQueryCounter(
      final Jdbi jdbi, final String fragment, final Predicate<StatementContext> inScope) {
    this(jdbi, fragment, inScope, EXCLUDING_CACHE_RELOADS, null);
  }

  private SqlQueryCounter(
      final Jdbi jdbi,
      final String fragment,
      final Predicate<StatementContext> inScope,
      final Predicate<StatementContext> statementFilter,
      final TestRequestScope.Scope requestScope) {
    this.inScope = inScope;
    this.statementFilter = statementFilter;
    this.requestScope = requestScope;
    this.fragment = SqlFailureProbe.matchable(fragment);
    this.registration = JdbiSqlLoggerRegistry.register(jdbi, this);
  }

  public int count() {
    return count.get();
  }

  /**
   * Counts a statement if it is in scope and matches. Statements the projection journal's capture
   * issues are never counted: budgets guard the request's own reads. Separated from {@link #logBeforeExecution} so
   * the match and the scope can be exercised without a database.
   */
  boolean record(final StatementContext context, final String renderedSql) {
    // Check thread/request scope and SQL fragment before running statementFilter so stack walking
    // only happens on candidate statements belonging to this test.
    final boolean matched =
        !CaptureStatements.capturing()
            && inScope.test(context)
            && SqlFailureProbe.matchable(renderedSql).contains(fragment)
            && statementFilter.test(context);
    if (matched) {
      count.incrementAndGet();
    }
    return matched;
  }

  /**
   * Matches statements not executed inside a {@link SubjectCache} or {@link SettingsCache} reload. Applied by default on
   * {@link #SqlQueryCounter(Jdbi, String)} and {@link #forRequests(Jdbi, String, Predicate)}.
   */
  public static Predicate<StatementContext> excludingCacheReloads() {
    return EXCLUDING_CACHE_RELOADS;
  }

  static Predicate<StatementContext> excludingClassPrefix(final String classPrefix) {
    Objects.requireNonNull(classPrefix, "classPrefix");
    return excludingFrames(frame -> frame.className().startsWith(classPrefix));
  }

  private static Predicate<StatementContext> excludingFrames(final Predicate<Frame> excludedFrame) {
    return ignored -> !hasStackFrame(excludedFrame);
  }

  private static boolean hasStackFrame(final Predicate<Frame> predicate) {
    final List<Frame> override = TEST_STACK_FRAMES.get();
    final boolean matched;
    if (override != null) {
      matched = override.stream().anyMatch(predicate);
    } else {
      matched =
          STACK_WALKER.walk(
              frames ->
                  frames.anyMatch(
                      frame ->
                          predicate.test(new Frame(frame.getClassName(), frame.getMethodName()))));
    }
    return matched;
  }

  // ViewPermissionFilter wraps row-level authorization in SubjectCache.withOwnerTeamPoliciesShared,
  // so that scope helper itself is not a cache reload and must not hide endpoint SQL inside it.
  private static boolean isSubjectCacheReloadFrame(final Frame frame) {
    return frame.className().startsWith(SUBJECT_CACHE_CLASS_PREFIX)
        && !SHARED_OWNER_POLICIES_SCOPE_METHOD.equals(frame.methodName());
  }

  // SettingsCache.inTransaction runs its caller's SQL, so only the loader itself is a reload.
  private static boolean isSettingsReloadFrame(final Frame frame) {
    return SETTINGS_LOADER_CLASS.equals(frame.className());
  }

  static void withStackFramesForTest(final List<Frame> frames, final Runnable work) {
    final List<Frame> previous = TEST_STACK_FRAMES.get();
    TEST_STACK_FRAMES.set(frames);
    try {
      work.run();
    } finally {
      if (previous == null) {
        TEST_STACK_FRAMES.remove();
      } else {
        TEST_STACK_FRAMES.set(previous);
      }
    }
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
