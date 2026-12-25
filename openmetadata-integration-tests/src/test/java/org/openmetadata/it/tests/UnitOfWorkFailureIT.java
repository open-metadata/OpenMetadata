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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;
import org.jdbi.v3.core.transaction.LocalTransactionHandler;
import org.jdbi.v3.core.transaction.TransactionException;
import org.jdbi.v3.core.transaction.TransactionHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowUnit;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * What a unit of work does with each kind of failure, on the real database and engine: it replays
 * when the database refused it, even if the code in between hid the error, loses only the part that
 * {@link UnitOfWork#contained} wraps, replays for the part {@link UnitOfWork#isolated} wraps, and
 * never repeats a commit that may have applied.
 *
 * <p>Serial: one test replaces the transaction handler every connection of the server uses.
 */
@Tag(TestLane.SERIAL)
class UnitOfWorkFailureIT {
  private static final String TABLE =
      "it_unit_failure_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

  private static final String WAITING_PROCESS =
      """
      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="it">
        <process id="itUnitOfWorkFailure" isExecutable="true">
          <startEvent id="s"/><sequenceFlow id="f1" sourceRef="s" targetRef="u"/>
          <userTask id="u"/><sequenceFlow id="f2" sourceRef="u" targetRef="e"/><endEvent id="e"/>
        </process>
      </definitions>""";

  @BeforeAll
  static void createTable() {
    jdbi()
        .useHandle(
            handle ->
                handle.execute("CREATE TABLE " + TABLE + " (id VARCHAR(64) PRIMARY KEY, n INT)"));
  }

  @AfterAll
  static void dropTable() {
    jdbi().useHandle(handle -> handle.execute("DROP TABLE " + TABLE));
  }

  @Test
  void aCallToAnotherSystemIsCountedOnlyWhileTheUnitHoldsALock() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    Metrics.addRegistry(meters);
    try {
      UnitOfWork.noteOutsideCall("outside");
      UnitOfWork.run(
          () -> {
            UnitOfWork.noteOutsideCall("unlocked");
            WorkflowUnit.lockSubject(
                new EntityReference().withType(Entity.GLOSSARY_TERM).withId(UUID.randomUUID()));
            UnitOfWork.noteOutsideCall("locked");
          });

      List<String> counted =
          meters.find(UnitOfWork.OUTSIDE_CALLS_UNDER_LOCK).counters().stream()
              .map(counter -> counter.getId().getTag("call"))
              .toList();
      assertEquals(List.of("locked"), counted);
    } finally {
      Metrics.removeRegistry(meters);
    }
  }

  @Test
  void aLockWaitTheStepHidesReplaysTheUnit() throws Exception {
    insert("hidden");
    AtomicInteger attempts = new AtomicInteger();

    whileLocked(
        "hidden",
        release ->
            UnitOfWork.run(
                () -> {
                  attempts.incrementAndGet();
                  UnitOfWork unit = UnitOfWork.current().orElseThrow();
                  unit.savepoint(
                      () -> {
                        try {
                          return increment(unit.handle(), "hidden");
                        } catch (JdbiException lockWait) {
                          release.run();
                          throw new BpmnError("workflowRuntimeException", "the step failed");
                        }
                      });
                }));

    assertEquals(2, attempts.get());
    assertEquals(1, valueOf("hidden"));
  }

  @Test
  void aLockWaitInContainedWorkLosesOnlyThatWork() throws Exception {
    insert("contained");
    insert("kept");
    AtomicInteger attempts = new AtomicInteger();

    whileLocked(
        "contained",
        release ->
            UnitOfWork.run(
                () -> {
                  attempts.incrementAndGet();
                  Handle handle = UnitOfWork.current().orElseThrow().handle();
                  increment(handle, "kept");
                  assertThrows(
                      JdbiException.class,
                      () -> UnitOfWork.contained(() -> increment(handle, "contained")));
                  increment(handle, "kept");
                }));

    assertEquals(1, attempts.get());
    assertEquals(2, valueOf("kept"), "Postgres would refuse this without the savepoint");
    assertEquals(0, valueOf("contained"));
  }

  @Test
  void aLockWaitInIsolatedWorkReplaysTheUnitEvenIfItsFailureIsCaught() throws Exception {
    insert("isolated");
    insert("beside");
    AtomicInteger attempts = new AtomicInteger();

    whileLocked(
        "isolated",
        release ->
            UnitOfWork.run(
                () -> {
                  attempts.incrementAndGet();
                  Handle handle = UnitOfWork.current().orElseThrow().handle();
                  try {
                    UnitOfWork.isolated(() -> increment(handle, "isolated"));
                  } catch (JdbiException lockWait) {
                    release.run();
                  }
                  increment(handle, "beside");
                }));

    assertEquals(2, attempts.get());
    assertEquals(1, valueOf("isolated"));
    assertEquals(1, valueOf("beside"), "the first attempt must leave nothing");
  }

  @Test
  void aCommitThatMayHaveAppliedIsNotRepeated() {
    insert("commit");
    AtomicInteger attempts = new AtomicInteger();

    TransactionException unknown =
        withConnectionLostAfterTheCommit(
            () ->
                assertThrows(
                    TransactionException.class,
                    () ->
                        UnitOfWork.run(
                            () -> {
                              attempts.incrementAndGet();
                              increment(UnitOfWork.current().orElseThrow().handle(), "commit");
                            })));

    assertEquals(1, attempts.get());
    assertEquals(1, valueOf("commit"));
    assertTrue(unknown.getMessage().contains("may be saved"), unknown.getMessage());
  }

  @Test
  void anEngineRowChangedMeanwhileReplaysTheUnitEvenIfTheConflictIsCaught() {
    RuntimeService runtime = WorkflowHandler.getInstance().getRuntimeService();
    String process = startWaitingProcess();
    AtomicInteger attempts = new AtomicInteger();

    try {
      UnitOfWork.run(
          () -> {
            if (attempts.incrementAndGet() == 1) {
              assertThrows(
                  FlowableOptimisticLockingException.class,
                  () -> changeAfterAnotherThreadDid(process));
            }
          });
    } finally {
      runtime.deleteProcessInstance(process, "test done");
    }

    assertEquals(2, attempts.get());
  }

  @Test
  void anEngineErrorInContainedWorkLeavesTheUnitToCommit() {
    insert("engine");
    RuntimeService runtime = WorkflowHandler.getInstance().getRuntimeService();

    UnitOfWork.run(
        () -> {
          assertThrows(
              FlowableObjectNotFoundException.class,
              () -> UnitOfWork.contained(() -> runtime.getVariable("ended run", "any")));
          increment(UnitOfWork.current().orElseThrow().handle(), "engine");
        });

    assertEquals(1, valueOf("engine"));
  }

  /** Runs {@code work} while another transaction holds {@code id}, until it asks for a release. */
  private static void whileLocked(String id, LockedWork work) throws Exception {
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Void> holder =
        CompletableFuture.runAsync(
            () ->
                jdbi()
                    .useTransaction(
                        handle -> {
                          handle.execute(
                              "SELECT id FROM " + TABLE + " WHERE id = ? FOR UPDATE", id);
                          held.countDown();
                          await(release);
                        }));
    try {
      await(held);
      work.run(
          () -> {
            release.countDown();
            holder.join();
          });
    } finally {
      release.countDown();
      holder.get(1, TimeUnit.MINUTES);
    }
  }

  private interface LockedWork {
    void run(Runnable release);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(2, TimeUnit.MINUTES));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** Commits for real, then fails this thread's first commit as a dropped connection does. */
  private static <T> T withConnectionLostAfterTheCommit(Supplier<T> work) {
    TransactionHandler original = jdbi().getTransactionHandler();
    Thread unit = Thread.currentThread();
    AtomicBoolean lost = new AtomicBoolean();
    jdbi()
        .setTransactionHandler(
            new LocalTransactionHandler() {
              @Override
              public void commit(Handle handle) {
                super.commit(handle);
                if (Thread.currentThread() == unit && lost.compareAndSet(false, true)) {
                  throw new TransactionException(
                      "Failed to commit transaction",
                      new SQLException("Communications link failure", "08S01"));
                }
              }

              @Override
              public TransactionHandler specialize(Handle handle) {
                return this;
              }
            });
    try {
      return work.get();
    } finally {
      jdbi().setTransactionHandler(original);
    }
  }

  private static String startWaitingProcess() {
    WorkflowHandler handler = WorkflowHandler.getInstance();
    handler
        .getRepositoryService()
        .createDeployment()
        .addString("itUnitOfWorkFailure.bpmn20.xml", WAITING_PROCESS)
        .deploy();
    return handler.getRuntimeService().startProcessInstanceByKey("itUnitOfWorkFailure").getId();
  }

  private static void changeAfterAnotherThreadDid(String process) {
    ManagementService management = WorkflowHandler.getInstance().getManagementService();
    RuntimeService runtime = WorkflowHandler.getInstance().getRuntimeService();
    management.executeCommand(
        context -> {
          ExecutionEntity run =
              (ExecutionEntity)
                  CommandContextUtil.getExecutionEntityManager(context).findById(process);
          CompletableFuture.runAsync(() -> runtime.updateBusinessKey(process, "theirs")).join();
          run.setBusinessKey("ours");
          return null;
        });
  }

  private static void insert(String id) {
    jdbi()
        .useHandle(handle -> handle.execute("INSERT INTO " + TABLE + " (id, n) VALUES (?, 0)", id));
  }

  private static int increment(Handle handle, String id) {
    return handle.execute("UPDATE " + TABLE + " SET n = n + 1 WHERE id = ?", id);
  }

  private static int valueOf(String id) {
    return jdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT n FROM " + TABLE + " WHERE id = ?")
                    .bind(0, id)
                    .mapTo(Integer.class)
                    .one());
  }

  private static Jdbi jdbi() {
    return Entity.getJdbi();
  }
}
