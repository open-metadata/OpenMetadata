package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/**
 * The counter is a measuring instrument: if it miscounts, every SQL-count assertion built on it is
 * quietly wrong. These exercise the match, the scope and the restore with no database — {@link
 * Jdbi#create(org.jdbi.v3.core.ConnectionFactory)} never opens a connection.
 */
class SqlQueryCounterTest {

  private static Jdbi unconnectedJdbi() {
    return Jdbi.create(
        () -> {
          throw new UnsupportedOperationException("unit test: no database");
        });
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
  void forRequestsCountsOnlyStatementsMatchingItsCorrelationId() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = SqlQueryCounter.forRequests(jdbi, "entity_relationship")) {
      final String scopeId = TestRequestScope.currentId();
      assertFalse(
          counter.record(null, "select * from entity_relationship"),
          "no request in flight, so there is nothing to attribute the statement to");
      assertEquals(0, counter.count());

      RequestLatencyContext.startRequest("/v1/test", "GET", "/v1/test", null);
      try {
        assertFalse(
            counter.record(null, "select * from entity_relationship"),
            "an uncorrelated concurrent request must not be counted");
      } finally {
        RequestLatencyContext.clearContext();
      }

      RequestLatencyContext.startRequest("/v1/test", "GET", "/v1/test", "other-test-id");
      try {
        assertFalse(
            counter.record(null, "select * from entity_relationship"),
            "another test's correlated request must not be counted");
      } finally {
        RequestLatencyContext.clearContext();
      }

      RequestLatencyContext.startRequest("/v1/test", "GET", "/v1/test", scopeId);
      try {
        assertTrue(counter.record(null, "select * from entity_relationship"));
      } finally {
        RequestLatencyContext.clearContext();
      }
      assertEquals(1, counter.count());

      assertFalse(
          counter.record(null, "select * from entity_relationship"),
          "the request ended, so later statements fall back out of scope");
      assertEquals(1, counter.count());
    }
    assertNull(TestRequestScope.currentId(), "closing counter clears thread scope");
  }

  @Test
  void forRequestsReleasesScopeWhenConstructionFails() {
    assertThrows(NullPointerException.class, () -> SqlQueryCounter.forRequests(null, "select"));
    assertNull(
        TestRequestScope.currentId(),
        "failed counter construction must not leak TestRequestScope on the thread");
  }

  @Test
  void nestedForRequestsCountersShareCorrelationId() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var outer = SqlQueryCounter.forRequests(jdbi, "entity_relationship");
        var inner = SqlQueryCounter.forRequests(jdbi, "select")) {
      final String scopeId = TestRequestScope.currentId();
      RequestLatencyContext.startRequest("/v1/test", "GET", "/v1/test", scopeId);
      try {
        assertTrue(outer.record(null, "select * from entity_relationship"));
        assertTrue(inner.record(null, "select * from entity_relationship"));
      } finally {
        RequestLatencyContext.clearContext();
      }
      assertEquals(1, outer.count());
      assertEquals(1, inner.count());
    }
    assertNull(TestRequestScope.currentId());
  }

  @Test
  void forRequestsStillHonoursTheCallerPredicate() {
    final Jdbi jdbi = unconnectedJdbi();
    try (var counter = SqlQueryCounter.forRequests(jdbi, "entity_relationship", ignored -> false)) {
      RequestLatencyContext.startRequest(
          "/v1/test", "GET", "/v1/test", TestRequestScope.currentId());
      try {
        assertFalse(
            counter.record(null, "select * from entity_relationship"),
            "a request is in flight with matching correlation ID but the predicate rejects it");
      } finally {
        RequestLatencyContext.clearContext();
      }
      assertEquals(0, counter.count());
    }
  }
}
