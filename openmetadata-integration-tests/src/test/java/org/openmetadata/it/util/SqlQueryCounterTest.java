package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.policyevaluator.SubjectCache;

/**
 * The counter is a measuring instrument: if it miscounts, every SQL-count assertion built on it is
 * quietly wrong. These exercise the match, the scope and the restore with no database — {@link
 * Jdbi#create(org.jdbi.v3.core.ConnectionFactory)} never opens a connection.
 */
class SqlQueryCounterTest {

  private static final String TEST_PATH = "/v1/test";
  private static final String HTTP_GET = "GET";
  private static final String OTHER_TEST_ID = "other-test-id";
  private static final String ENTITY_RELATIONSHIP = "entity_relationship";
  private static final String SELECT_ENTITY_RELATIONSHIP = "select * from entity_relationship";
  private static final String SELECT_FRAGMENT = "select";

  private static Jdbi unconnectedJdbi() {
    return Jdbi.create(
        () -> {
          throw new UnsupportedOperationException("unit test: no database");
        });
  }

  private static Jdbi failingRegistrationJdbi() {
    final Jdbi jdbi = Mockito.mock(Jdbi.class);
    Mockito.when(jdbi.getConfig(SqlStatements.class))
        .thenThrow(new IllegalStateException("logger registration failed"));
    return jdbi;
  }

  private static void runWithRequestCorrelation(final String correlationId, final Runnable action) {
    RequestLatencyContext.startRequest(TEST_PATH, HTTP_GET, TEST_PATH, correlationId);
    try {
      action.run();
    } finally {
      RequestLatencyContext.clearContext();
    }
  }

  @Test
  void countsOnlyStatementsContainingTheFragment() {
    Jdbi jdbi = unconnectedJdbi();
    try (var counter = new SqlQueryCounter(jdbi, "entity_relationship")) {
      assertTrue(counter.record(null, "SELECT * FROM entity_relationship WHERE fromId = ?"));
      assertTrue(counter.record(null, "delete from entity_relationship"));
      assertFalse(counter.record(null, "select * from table_entity"));

      assertEquals(2, counter.count());
    }
  }

  @Test
  void countsAStatementWhoseOptimizerHintSplitsTheFragment() {
    Jdbi jdbi = unconnectedJdbi();
    try (var counter = new SqlQueryCounter(jdbi, "delete from test_case")) {
      assertTrue(
          counter.record(
              null, "DELETE /*+ INDEX(test_case PRIMARY) */ FROM test_case WHERE id IN (?)"));
      assertEquals(1, counter.count());
    }
  }

  @Test
  void matchesTheFragmentWithoutRegardToCase() {
    Jdbi jdbi = unconnectedJdbi();
    try (var counter = new SqlQueryCounter(jdbi, "FROM Entity_Relationship")) {
      assertTrue(counter.record(null, "select 1 from entity_relationship"));
      assertEquals(1, counter.count());
    }
  }

  @Test
  void ignoresStatementsFromOtherThreads() throws Exception {
    Jdbi jdbi = unconnectedJdbi();
    try (var counter = new SqlQueryCounter(jdbi, "entity_relationship")) {
      Thread background =
          new Thread(() -> counter.record(null, "select * from entity_relationship"));
      background.start();
      background.join();

      assertEquals(
          0,
          counter.count(),
          "a background job running the same statement must not pollute the count");

      counter.record(null, "select * from entity_relationship");
      assertEquals(1, counter.count());
    }
  }

  @Test
  void countsEveryConcurrentStatementWhenTheScopeAdmitsThem() throws Exception {
    Jdbi jdbi = unconnectedJdbi();
    int threads = 8;
    int perThread = 500;
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(threads);

    try (var counter = new SqlQueryCounter(jdbi, "entity_relationship", ignored -> true)) {
      for (int i = 0; i < threads; i++) {
        new Thread(
                () -> {
                  try {
                    start.await();
                    for (int n = 0; n < perThread; n++) {
                      counter.record(null, "select * from entity_relationship");
                    }
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  } finally {
                    done.countDown();
                  }
                })
            .start();
      }
      start.countDown();
      assertTrue(done.await(30, TimeUnit.SECONDS));

      assertEquals(threads * perThread, counter.count(), "no increment may be lost to a race");
    }
  }

  @Test
  void restoresTheApplicationSqlLoggerOnClose() {
    Jdbi jdbi = unconnectedJdbi();
    SqlLogger original = jdbi.getConfig(SqlStatements.class).getSqlLogger();

    try (var counter = new SqlQueryCounter(jdbi, "entity_relationship")) {
      assertNotSame(original, jdbi.getConfig(SqlStatements.class).getSqlLogger());
    }

    assertSame(original, jdbi.getConfig(SqlStatements.class).getSqlLogger());
  }

  @Test
  void interleavedCloseRestoresOriginalOnlyAfterLastCounterCloses() {
    Jdbi jdbi = unconnectedJdbi();
    SqlLogger original = jdbi.getConfig(SqlStatements.class).getSqlLogger();

    var first = new SqlQueryCounter(jdbi, "first");
    var second = new SqlQueryCounter(jdbi, "second");
    SqlLogger installed = jdbi.getConfig(SqlStatements.class).getSqlLogger();
    assertNotSame(original, installed);

    first.close();
    first.close();
    assertSame(
        installed,
        jdbi.getConfig(SqlStatements.class).getSqlLogger(),
        "closing the first counter twice must not disrupt the second active counter");

    final StatementContext matchingBoth = Mockito.mock(StatementContext.class);
    Mockito.when(matchingBoth.getRenderedSql()).thenReturn("select * from first join second");
    installed.logBeforeExecution(matchingBoth);
    assertEquals(0, first.count(), "closed counter must stop receiving callbacks");
    assertEquals(1, second.count(), "remaining counter must continue receiving callbacks");

    second.close();
    assertSame(original, jdbi.getConfig(SqlStatements.class).getSqlLogger());
  }

  @Test
  void theScopePredicateIsConsultedPerStatement() {
    // The reason the scope is a Predicate<StatementContext> rather than a plain boolean: a fragment
    // alone cannot tell the request under test apart from a concurrent one running the same SQL, so
    // the caller has to get a look at each candidate statement.
    Jdbi jdbi = unconnectedJdbi();
    AtomicInteger consulted = new AtomicInteger();
    AtomicBoolean admit = new AtomicBoolean(true);

    try (var counter =
        new SqlQueryCounter(
            jdbi,
            "entity_relationship",
            context -> {
              consulted.incrementAndGet();
              return admit.get();
            })) {
      assertTrue(counter.record(null, "select * from entity_relationship"));

      admit.set(false);
      assertFalse(
          counter.record(null, "select * from entity_relationship"),
          "a matching statement the predicate rejects must not be counted");

      assertEquals(1, counter.count());
      assertEquals(2, consulted.get(), "every matching candidate is offered to the predicate");
    }
  }

  @Test
  void forRequestsIgnoresStatementsOutsideItsCorrelationId() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = SqlQueryCounter.forRequests(jdbi, ENTITY_RELATIONSHIP)) {
      assertFalse(
          counter.record(null, SELECT_ENTITY_RELATIONSHIP),
          "no request in flight, so there is nothing to attribute the statement to");
      runWithRequestCorrelation(
          null,
          () ->
              assertFalse(
                  counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                  "an uncorrelated concurrent request must not be counted"));
      runWithRequestCorrelation(
          OTHER_TEST_ID,
          () ->
              assertFalse(
                  counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                  "another test's correlated request must not be counted"));
      assertEquals(0, counter.count());
    }
  }

  @Test
  void forRequestsCountsMatchingCorrelationIdAndClearsScopeOnClose() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = SqlQueryCounter.forRequests(jdbi, ENTITY_RELATIONSHIP)) {
      runWithRequestCorrelation(
          TestRequestScope.currentId(),
          () -> assertTrue(counter.record(null, SELECT_ENTITY_RELATIONSHIP)));
      assertFalse(
          counter.record(null, SELECT_ENTITY_RELATIONSHIP),
          "the request ended, so later statements fall back out of scope");
      assertEquals(1, counter.count());
    }
    assertNull(TestRequestScope.currentId(), "closing counter clears thread scope");
  }

  @Test
  void forRequestsRejectsNullJdbiWithoutOpeningScope() {
    assertThrows(
        NullPointerException.class, () -> SqlQueryCounter.forRequests(null, SELECT_FRAGMENT));
    assertNull(
        TestRequestScope.currentId(),
        "failed argument validation must not leave TestRequestScope open on the thread");
  }

  @Test
  void forRequestsReleasesScopeWhenRegistrationFails() {
    assertThrows(
        IllegalStateException.class,
        () -> SqlQueryCounter.forRequests(failingRegistrationJdbi(), SELECT_FRAGMENT));
    assertNull(
        TestRequestScope.currentId(),
        "registration failure after TestRequestScope.open() must close the opened scope");
  }

  @Test
  void forRequestsPreservesOuterScopeWhenRegistrationFails() {
    try (var outer = TestRequestScope.open()) {
      assertThrows(
          IllegalStateException.class,
          () -> SqlQueryCounter.forRequests(failingRegistrationJdbi(), SELECT_FRAGMENT));
      assertEquals(
          outer.id(),
          TestRequestScope.currentId(),
          "failed inner counter must leave outer scope intact");
    }
    assertNull(
        TestRequestScope.currentId(),
        "closing outer scope must clear thread state once failed inner scope released its ref");
  }

  @Test
  void nestedForRequestsCountersShareCorrelationId() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var outer = SqlQueryCounter.forRequests(jdbi, ENTITY_RELATIONSHIP);
        var inner = SqlQueryCounter.forRequests(jdbi, SELECT_FRAGMENT)) {
      runWithRequestCorrelation(
          TestRequestScope.currentId(),
          () -> {
            assertTrue(outer.record(null, SELECT_ENTITY_RELATIONSHIP));
            assertTrue(inner.record(null, SELECT_ENTITY_RELATIONSHIP));
          });
      assertEquals(1, outer.count());
      assertEquals(1, inner.count());
    }
    assertNull(TestRequestScope.currentId());
  }

  @Test
  void forRequestsStillHonoursTheCallerPredicate() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = SqlQueryCounter.forRequests(jdbi, ENTITY_RELATIONSHIP, ignored -> false)) {
      runWithRequestCorrelation(
          TestRequestScope.currentId(),
          () ->
              assertFalse(
                  counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                  "a matching correlation ID must still respect the caller predicate"));
      assertEquals(0, counter.count());
    }
  }

  @Test
  void excludingClassPrefixFiltersStatementsExecutedInsideThatClass() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter =
        SqlQueryCounter.forRequests(
            jdbi,
            ENTITY_RELATIONSHIP,
            SqlQueryCounter.excludingClassPrefix(FakeSubjectCacheLoader.class.getName()))) {
      final String scopeId = TestRequestScope.currentId();
      FakeSubjectCacheLoader.load(
          () ->
              runWithRequestCorrelation(
                  scopeId,
                  () ->
                      assertFalse(
                          counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                          "statements executed inside an excluded class prefix must not count")));
      runWithRequestCorrelation(
          scopeId,
          () ->
              assertTrue(
                  counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                  "statements outside the excluded class prefix must still count"));
      assertEquals(1, counter.count());
    }
  }

  @Test
  void statementFilterIsSkippedForOutOfScopeOrNonMatchingStatements() {
    final Jdbi jdbi = unconnectedJdbi();
    final AtomicInteger filterInvocations = new AtomicInteger();
    try (var counter =
        SqlQueryCounter.forRequests(
            jdbi,
            ENTITY_RELATIONSHIP,
            ignored -> {
              filterInvocations.incrementAndGet();
              return true;
            })) {
      final String scopeId = TestRequestScope.currentId();
      assertFalse(counter.record(null, SELECT_ENTITY_RELATIONSHIP));
      runWithRequestCorrelation(
          scopeId, () -> assertFalse(counter.record(null, "SELECT 1 FROM table_entity")));
      assertEquals(
          0,
          filterInvocations.get(),
          "statementFilter should not walk the stack when scope or SQL fragment does not match");
      runWithRequestCorrelation(
          scopeId, () -> assertTrue(counter.record(null, SELECT_ENTITY_RELATIONSHIP)));
      assertEquals(1, filterInvocations.get());
      assertEquals(1, counter.count());
    }
  }

  @Test
  void excludingCacheReloadsReturnsSharedPredicateInstance() {
    assertSame(SqlQueryCounter.excludingCacheReloads(), SqlQueryCounter.excludingCacheReloads());
  }

  @Test
  void constructorExcludesSubjectCacheReloadsByDefaultWhileCountingOrdinarySql() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = new SqlQueryCounter(jdbi, ENTITY_RELATIONSHIP)) {
      assertTrue(
          counter.record(null, SELECT_ENTITY_RELATIONSHIP),
          "ordinary matching SQL on the calling thread must count");
      assertTrue(
          SubjectCache.withOwnerTeamPoliciesShared(
              () -> counter.record(null, SELECT_ENTITY_RELATIONSHIP)),
          "SQL inside SubjectCache.withOwnerTeamPoliciesShared scope wrapper must still count");
      SqlQueryCounter.withStackFramesForTest(
          List.of(new SqlQueryCounter.Frame(SubjectCache.class.getName(), "loadPoliciesFresh")),
          () ->
              assertFalse(
                  counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                  "SubjectCache reload SQL must be excluded by default"));
      SqlQueryCounter.withStackFramesForTest(
          List.of(
              new SqlQueryCounter.Frame(
                  SubjectCache.class.getName() + "$UserPoliciesLoader", "load")),
          () ->
              assertFalse(
                  counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                  "SubjectCache inner-class reload SQL must be excluded by default"));
      assertEquals(2, counter.count());
    }
  }

  @Test
  void aSettingsReloadIsNotCountedButTheSqlOfASettingsTransactionIs() {
    try (var counter = new SqlQueryCounter(unconnectedJdbi(), ENTITY_RELATIONSHIP)) {
      SqlQueryCounter.withStackFramesForTest(
          List.of(
              new SqlQueryCounter.Frame(SettingsCache.class.getName() + "$SettingsLoader", "load"),
              new SqlQueryCounter.Frame(SettingsCache.class.getName(), "getSetting")),
          () -> assertFalse(counter.record(null, SELECT_ENTITY_RELATIONSHIP)));
      SqlQueryCounter.withStackFramesForTest(
          List.of(new SqlQueryCounter.Frame(SettingsCache.class.getName(), "inTransaction")),
          () -> assertTrue(counter.record(null, SELECT_ENTITY_RELATIONSHIP)));
      assertEquals(1, counter.count());
    }
  }

  @Test
  void twoArgForRequestsExcludesSubjectCacheReloadsByDefaultWhileCountingOrdinarySql() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = SqlQueryCounter.forRequests(jdbi, ENTITY_RELATIONSHIP)) {
      final String scopeId = TestRequestScope.currentId();
      runWithRequestCorrelation(
          scopeId,
          () -> {
            assertTrue(
                counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                "ordinary matching SQL for the correlated request must count");
            assertTrue(
                SubjectCache.withOwnerTeamPoliciesShared(
                    () -> counter.record(null, SELECT_ENTITY_RELATIONSHIP)),
                "SQL inside SubjectCache.withOwnerTeamPoliciesShared must still count");
            SqlQueryCounter.withStackFramesForTest(
                List.of(
                    new SqlQueryCounter.Frame(
                        SubjectCache.class.getName(), "loadUserContextFresh")),
                () ->
                    assertFalse(
                        counter.record(null, SELECT_ENTITY_RELATIONSHIP),
                        "SubjectCache reload SQL must be excluded by default"));
          });
      assertEquals(2, counter.count());
    }
  }

  private static final class FakeSubjectCacheLoader {
    private static void load(final Runnable work) {
      work.run();
    }
  }
}
