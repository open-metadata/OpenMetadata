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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlFailureProbe;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ChartRepository;

@ExtendWith(TestNamespaceExtension.class)
@Isolated("Injects a SQL failure and checks concurrent relationship transactions")
class EntityRelationshipAtomicityIT {
  private static final String PRODUCT_FIELDS = "domains,dataProducts";

  @BeforeAll
  static void initialize() {
    SdkClients.adminClient();
  }

  @Test
  void failedFollowerInsertRollsBackTheRelationship(TestNamespace ns) {
    final Chart chart = fixture(ns);
    final var user = UserTestFactory.createUser(ns, "followerRollback");
    try (var failure =
        new SqlFailureProbe(
            Entity.getJdbi(),
            "insert into entity_relationship",
            () -> new IllegalStateException("Fail after the relationship SQL executed"))) {
      assertThrows(
          RuntimeException.class,
          () -> repository().addFollower("admin", chart.getId(), user.getId()));
      assertTrue(failure.injected());
    }
    assertEquals(0, relationships(user.getId(), chart.getId()));
  }

  @Test
  void creationFailureRemovesTheEntityAndEarlierRelationships(TestNamespace ns) {
    final var owner = UserTestFactory.createUser(ns, "ownerRollback");
    final var service = DashboardServiceTestFactory.createMetabase(ns);
    final Chart chart =
        newChart(ns)
            .withService(service.getEntityReference())
            .withOwners(List.of(owner.getEntityReference()));
    final var failing = new FailingChartRepository();
    final var failure =
        assertThrows(IllegalStateException.class, () -> failing.createInternal(chart));
    assertEquals("Failure after owner and service relationships", failure.getMessage());
    assertNull(stored(chart.getId()));
    assertEquals(0, relationships(owner.getId(), chart.getId()));
    assertEquals(0, relationships(service.getId(), chart.getId()));
  }

  @Test
  void relationshipCannotBeAddedAfterAnEndpointWasDeleted(TestNamespace ns) {
    final Chart source = fixture(ns);
    final Chart target = fixture(ns);
    repository().deleteInternal("admin", target.getId(), false, true);
    assertThrows(EntityNotFoundException.class, () -> relate(source, target));
    assertEquals(0, relationships(source.getId(), target.getId()));
  }

  @Test
  void bulkWriteRejectsTheWholeBatchWhenOneTargetIsGone(TestNamespace ns) {
    final Chart source = fixture(ns);
    final Chart target = fixture(ns);
    final UUID missing = UUID.randomUUID();
    assertThrows(
        EntityNotFoundException.class,
        () ->
            repository()
                .bulkAddToRelationship(
                    source.getId(),
                    List.of(target.getId(), missing),
                    Entity.CHART,
                    Entity.CHART,
                    Relationship.RELATED_TO));
    assertEquals(0, relationships(source.getId(), target.getId()));
    assertEquals(0, relationships(source.getId(), missing));
  }

  /**
   * Edits of one session are folded into one version: the second starts from the version before the
   * first, which still names the owner the first removed.
   */
  @Test
  void anEditStillWorksAfterAFormerOwnerWasDeletedInTheSameSession(TestNamespace ns) {
    final var owner = UserTestFactory.createUser(ns, "formerOwner");
    final var service = DashboardServiceTestFactory.createMetabase(ns);
    final var charts = SdkClients.adminClient().charts();
    final Chart chart =
        charts.create(
            new CreateChart()
                .withName(ns.prefix("formerOwner"))
                .withService(service.getFullyQualifiedName())
                .withOwners(List.of(owner.getEntityReference())));
    final String id = chart.getId().toString();

    charts.update(id, charts.get(id, "owners").withOwners(List.of()));
    SdkClients.adminClient().users().delete(owner.getId().toString(), Map.of("hardDelete", "true"));
    charts.update(id, charts.get(id, "owners").withDescription("edited after the deletion"));

    final Chart edited = charts.get(id, "owners");
    assertEquals("edited after the deletion", edited.getDescription());
    assertTrue(edited.getOwners().isEmpty());
    assertEquals(0, relationships(owner.getId(), chart.getId()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void committedWriterIsCleanedUpByConcurrentDeletion(boolean bulk, TestNamespace ns)
      throws Exception {
    final Chart source = fixture(ns);
    final Chart target = fixture(ns);
    race(() -> relate(source, target), () -> delete(target, bulk), "FOR UPDATE");
    assertNull(stored(target.getId()));
    assertEquals(0, relationships(source.getId(), target.getId()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void writerRejectsAnEndpointDeletedByAnotherTransaction(boolean bulk, TestNamespace ns)
      throws Exception {
    final Chart source = fixture(ns);
    final Chart target = fixture(ns);
    race(
        () -> delete(target, bulk),
        () -> assertThrows(EntityNotFoundException.class, () -> relate(source, target)),
        "SHARE");
    assertNull(stored(target.getId()));
    assertEquals(0, relationships(source.getId(), target.getId()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void followerWaitsForDeletionOfEitherEndpoint(boolean deleteUser, TestNamespace ns)
      throws Exception {
    final Chart target = fixture(ns);
    final var user = UserTestFactory.createUser(ns, "racingFollower");
    final Runnable deleteEndpoint =
        deleteUser
            ? () ->
                Entity.getEntityRepository(Entity.USER)
                    .deleteInternal("admin", user.getId(), false, true)
            : () -> delete(target, false);
    race(
        deleteEndpoint,
        () ->
            assertThrows(
                EntityNotFoundException.class,
                () -> repository().addFollower("admin", target.getId(), user.getId())),
        deleteUser ? "FROM user_entity " : "FROM chart_entity ");
    assertEquals(0, relationships(user.getId(), target.getId()));
  }

  @Test
  void followerCannotUseSoftDeletedTarget(TestNamespace ns) {
    final Chart target = fixture(ns);
    final var user = UserTestFactory.createUser(ns, "softDeleteFollower");
    repository().deleteInternal("admin", target.getId(), false, false);
    assertThrows(
        EntityNotFoundException.class,
        () -> repository().addFollower("admin", target.getId(), user.getId()));
    assertEquals(0, relationships(user.getId(), target.getId()));
  }

  @Test
  void concurrentUpdatesOfOneEntityQueueInsteadOfDeadlocking(TestNamespace ns) throws Exception {
    final Chart chart = fixture(ns);
    final var owner = UserTestFactory.createUser(ns, "queuedOwner");
    final AtomicInteger attempts = new AtomicInteger();
    final AtomicInteger contenderFailures = new AtomicInteger();
    final CountDownLatch attempted = new CountDownLatch(1);
    final ChartRepository charts = repository();
    try (var executor = Executors.newSingleThreadExecutor()) {
      final Future<?> contender =
          charts.executeInTransaction(
              () -> {
                attempts.incrementAndGet();
                // What an update holds once it has written a relationship of its own entity: the
                // rewrite lock it takes first, then the endpoint lock of the relationship.
                lockForRewrite(chart);
                charts
                    .getDao()
                    .lockEndpointIds(
                        charts.getDao().getTableName(), List.of(chart.getId().toString()));
                final Future<?> update =
                    executor.submit(
                        () ->
                            Entity.getJdbi()
                                .useHandle(
                                    handle -> {
                                      handle
                                          .getConfig(SqlStatements.class)
                                          .setSqlLogger(
                                              new LockAttempt(
                                                  "FROM chart_entity",
                                                  attempted,
                                                  contenderFailures));
                                      assignOwner(chart, owner.getEntityReference());
                                    }));
                await(attempted);
                assertThrows(TimeoutException.class, () -> update.get(250, TimeUnit.MILLISECONDS));
                // The same update then rewrites the row.
                lockForRewrite(chart);
                return update;
              });
      contender.get(30, TimeUnit.SECONDS);
    }
    assertEquals(1, attempts.get(), "the first update must not be replayed after a deadlock");
    assertEquals(0, contenderFailures.get(), "the second update must not lose a deadlock");
    assertEquals(1, relationships(owner.getId(), chart.getId()));
  }

  /**
   * Two updates that each link the other's entity, both past their own rewrite lock before either
   * links. On PostgreSQL the endpoint lock does not wait for the other's rewrite lock; MySQL has no
   * such pair of modes, so the database picks a deadlock victim and the outermost boundary replays
   * it (ADR:2026-12-23-entity-writes-lock-their-own-row-then-share-lock-relationship-endpoints).
   */
  @Test
  void updatesOfTwoEntitiesThatLinkEachOtherBothCommit(TestNamespace ns) throws Exception {
    final Chart first = fixture(ns);
    final Chart second = fixture(ns);
    final CyclicBarrier bothRewriting = new CyclicBarrier(2);
    final AtomicInteger firstAttempts = new AtomicInteger();
    final AtomicInteger secondAttempts = new AtomicInteger();
    try (var executor = Executors.newFixedThreadPool(2)) {
      final Future<?> linkFirst =
          executor.submit(() -> rewriteThenLink(first, second, firstAttempts, bothRewriting));
      final Future<?> linkSecond =
          executor.submit(() -> rewriteThenLink(second, first, secondAttempts, bothRewriting));
      linkFirst.get(60, TimeUnit.SECONDS);
      linkSecond.get(60, TimeUnit.SECONDS);
    }
    assertEquals(1, relationships(first.getId(), second.getId()));
    assertEquals(1, relationships(second.getId(), first.getId()));
    final int attempts = firstAttempts.get() + secondAttempts.get();
    if (onPostgres()) {
      assertEquals(2, attempts, "neither update may wait for the other on PostgreSQL");
    } else {
      assertEquals(3, attempts, "MySQL replays the deadlock victim once");
    }
  }

  /** The data-product form of {@link #anEditStillWorksAfterAFormerOwnerWasDeletedInTheSameSession}. */
  @Test
  void anEditStillWorksAfterAFormerDataProductWasDeletedInTheSameSession(TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("formerProductDomain"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain of a data product deleted mid-session"));
    final DataProduct product =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.shortPrefix("formerProduct"))
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withDescription("Deleted while a chart's session is open"));
    final var service = DashboardServiceTestFactory.createMetabase(ns);
    final var charts = client.charts();
    final Chart chart =
        charts.create(
            new CreateChart()
                .withName(ns.prefix("formerProduct"))
                .withService(service.getFullyQualifiedName())
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDataProducts(List.of(product.getFullyQualifiedName())));
    final String id = chart.getId().toString();

    charts.update(id, charts.get(id, PRODUCT_FIELDS).withDataProducts(List.of()));
    client.dataProducts().delete(product.getId().toString(), Map.of("hardDelete", "true"));
    charts.update(id, charts.get(id, PRODUCT_FIELDS).withDescription("edited after the deletion"));

    final Chart edited = charts.get(id, PRODUCT_FIELDS);
    assertEquals("edited after the deletion", edited.getDescription());
    assertTrue(edited.getDataProducts().isEmpty());
    assertEquals(0, relationships(product.getId(), chart.getId()));
  }

  private static void rewriteThenLink(
      final Chart own,
      final Chart other,
      final AtomicInteger attempts,
      final CyclicBarrier barrier) {
    repository()
        .executeInTransaction(
            () -> {
              lockForRewrite(own);
              // Only the first attempt waits: a replayed victim finds the other update gone.
              if (attempts.incrementAndGet() == 1) {
                awaitBarrier(barrier);
              }
              relate(own, other);
              return null;
            });
  }

  private static void lockForRewrite(final Chart chart) {
    final var dao = repository().getDao();
    dao.lockIdsForRewrite(dao.getTableName(), List.of(chart.getId().toString()));
  }

  private static boolean onPostgres() throws SQLException {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle.getConnection().getMetaData().getDatabaseProductName().contains("Postgre"));
  }

  private static void awaitBarrier(final CyclicBarrier barrier) {
    try {
      barrier.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    } catch (BrokenBarrierException | TimeoutException failure) {
      throw new IllegalStateException("Timed out coordinating transactions", failure);
    }
  }

  private static void assignOwner(final Chart chart, final EntityReference owner) {
    final Chart original = repository().get(null, chart.getId(), repository().getFields("owners"));
    final Chart updated = JsonUtils.deepCopy(original, Chart.class).withOwners(List.of(owner));
    repository().update(null, original, updated, "admin");
  }

  // Hold the first transaction open until the competitor reaches the conflicting SQL.
  // A task merely starting does not prove that the database operations overlapped.
  private static void race(Runnable first, Runnable second, String statement) throws Exception {
    final CountDownLatch attempted = new CountDownLatch(1);
    try (var executor = Executors.newSingleThreadExecutor()) {
      final Future<?> contender =
          repository()
              .executeInTransaction(
                  () -> {
                    first.run();
                    final Future<?> competingWrite =
                        executor.submit(() -> runContender(second, statement, attempted));
                    await(attempted);
                    assertThrows(
                        TimeoutException.class,
                        () -> competingWrite.get(250, TimeUnit.MILLISECONDS));
                    return competingWrite;
                  });
      contender.get(30, TimeUnit.SECONDS);
    }
  }

  private static void runContender(Runnable second, String statement, CountDownLatch attempted) {
    Entity.getJdbi()
        .useHandle(
            handle -> {
              handle
                  .getConfig(SqlStatements.class)
                  .setSqlLogger(new LockAttempt(statement, attempted, new AtomicInteger()));
              second.run();
            });
  }

  private static final Pattern LOCKING_READ =
      Pattern.compile("FOR (NO KEY UPDATE|UPDATE|KEY SHARE|SHARE)\\b");

  private record LockAttempt(String statement, CountDownLatch attempted, AtomicInteger failures)
      implements SqlLogger {
    @Override
    public void logBeforeExecution(StatementContext context) {
      final String sql = context.getRenderedSql();
      if (sql.contains(statement) && LOCKING_READ.matcher(sql).find()) {
        attempted.countDown();
      }
    }

    @Override
    public void logException(StatementContext context, SQLException failure) {
      failures.incrementAndGet();
    }
  }

  private static void relate(Chart source, Chart target) {
    repository()
        .addRelationship(
            source.getId(), target.getId(), Entity.CHART, Entity.CHART, Relationship.RELATED_TO);
  }

  private static void delete(Chart chart, boolean bulk) {
    if (bulk) {
      repository().bulkHardDeleteSubtree(List.of(chart.getId()), "admin");
    } else {
      repository().deleteInternal("admin", chart.getId(), false, true);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(30, TimeUnit.SECONDS), "Timed out coordinating transactions");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  private static ChartRepository repository() {
    return (ChartRepository) Entity.getEntityRepository(Entity.CHART);
  }

  private static Chart fixture(TestNamespace ns) {
    final var service = DashboardServiceTestFactory.createMetabase(ns);
    return repository().createInternal(newChart(ns).withService(service.getEntityReference()));
  }

  private static Chart newChart(TestNamespace ns) {
    return new Chart()
        .withId(UUID.randomUUID())
        .withName(ns.prefix("relationshipChart"))
        .withVersion(0.1)
        .withUpdatedBy("admin")
        .withUpdatedAt(System.currentTimeMillis());
  }

  private static String stored(UUID id) {
    final var dao = Entity.getCollectionDAO().chartDAO();
    return dao.findById(dao.getTableName(), id, "");
  }

  private static int relationships(UUID from, UUID to) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM entity_relationship WHERE fromId = :from AND toId = :to")
                    .bind("from", from.toString())
                    .bind("to", to.toString())
                    .mapTo(Integer.class)
                    .one());
  }

  private static final class FailingChartRepository extends ChartRepository {
    private FailingChartRepository() {
      super(false);
    }

    @Override
    public void storeRelationships(Chart chart) {
      super.storeRelationships(chart);
      throw new IllegalStateException("Failure after owner and service relationships");
    }
  }
}
