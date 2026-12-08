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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.targets;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyCheckReconcileQueue;

/**
 * What a reconcile costs in statements and time for 1, 10 and 100 classes that each have one
 * check: the run that proposes every check, and the run that finds nothing to write. The numbers
 * are printed, and the second run is asserted to write nothing.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SqlQueryCounter.JDBI_DECORATORS)
@ExtendWith(TestNamespaceExtension.class)
class OntologyCheckReconcileCostIT extends BaseOntologyApprovalIT {
  private static final String JOB = "ontology-check-reconcile";

  /**
   * What a run costs for each class, with the margin the shared lane's caches can move it by. CI
   * measured 179 to 197 statements per class across every lane and engine at 1, 10 and 100
   * classes.
   */
  private static final int FIRST_RUN_STATEMENTS_PER_CLASS = 210;

  private static final int SECOND_RUN_STATEMENTS_PER_CLASS = 45;
  private static final int FIXED_STATEMENTS = 40;

  /**
   * Counts the statements of the runs of one ontology on the reconcile threads. A run starts with
   * the read of the state of its ontology, so a thread counts from that statement until the read
   * of another ontology's state starts the next run. Runs of other ontologies in the same lane are
   * not counted.
   */
  private static final class JobCounter implements SqlLogger {
    private static final String STATE = "from ontology_state";
    private final String ontologyId;
    private final AtomicInteger count = new AtomicInteger();
    private final ThreadLocal<Boolean> mine = ThreadLocal.withInitial(() -> Boolean.FALSE);

    JobCounter(final String ontologyId) {
      this.ontologyId = ontologyId;
    }

    @Override
    public void logBeforeExecution(final StatementContext context) {
      if (!Thread.currentThread().getName().equals(JOB)) {
        return;
      }
      if (context.getRenderedSql().toLowerCase(java.util.Locale.ROOT).contains(STATE)) {
        mine.set(context.getBinding().toString().contains(ontologyId));
      }
      if (mine.get()) {
        count.incrementAndGet();
      }
    }
  }

  private static void settle() throws InterruptedException {
    assertTrue(OntologyCheckReconcileQueue.instance().awaitIdle(600, TimeUnit.SECONDS));
  }

  @Test
  void one(final TestNamespace ns) throws InterruptedException {
    measure(ns, 1);
  }

  @Test
  void ten(final TestNamespace ns) throws InterruptedException {
    measure(ns, 10);
  }

  @Test
  void hundred(final TestNamespace ns) throws InterruptedException {
    measure(ns, 100);
  }

  private static void measure(final TestNamespace ns, final int classes)
      throws InterruptedException {
    final Ontology ontology = createOntology(ns, "k" + classes);
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, targets("k" + classes, classes, null))) {
      fixture.bindAll();
      for (int i = 0; i < classes; i++) {
        declare(
            ontology,
            fixture,
            "S" + i,
            "Target" + i,
            on(fixture, "t" + i, "title" + i).withIn(literals("x")));
      }
      final OntologyRelease release = capture(ontology);
      final var task = submit(ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
      org.openmetadata.it.util.SdkClients.user1Client()
          .tasks()
          .resolve(task.getId().toString(), decision(TaskResolutionType.Approved));
      final Jdbi jdbi = Entity.getJdbi();
      final SqlLogger previous =
          jdbi.getConfig(org.jdbi.v3.core.statement.SqlStatements.class).getSqlLogger();
      final JobCounter counter = new JobCounter(ontology.getId().toString());
      jdbi.setSqlLogger(counter);
      try {
        final OntologyCheckReconcileQueue queue = OntologyCheckReconcileQueue.instance();
        long started = System.nanoTime();
        org.openmetadata.it.util.SdkClients.adminClient()
            .ontologies()
            .activate(
                ontology.getId(),
                new ActivateOntologyRelease()
                    .withReleaseId(release.getId())
                    .withExpectedActivationRevision(0L));
        settle();
        final long firstMs = (System.nanoTime() - started) / 1_000_000;
        final int firstStatements = counter.count.getAndSet(0);
        final int firstWrites = queue.writesMade(ontology.getId());

        started = System.nanoTime();
        queue.afterActivation(ontology.getId(), "admin");
        settle();
        final long secondMs = (System.nanoTime() - started) / 1_000_000;
        final int secondStatements = counter.count.get();

        System.out.printf(
            "RECONCILE-COST classes=%d first: statements=%d ms=%d writes=%d | second: statements=%d ms=%d writes=%d%n",
            classes,
            firstStatements,
            firstMs,
            firstWrites,
            secondStatements,
            secondMs,
            queue.writesMade(ontology.getId()) - firstWrites);
        assertEquals(classes, firstWrites);
        assertEquals(firstWrites, queue.writesMade(ontology.getId()));
        assertTrue(
            firstStatements <= FIRST_RUN_STATEMENTS_PER_CLASS * classes + FIXED_STATEMENTS,
            "first run " + firstStatements);
        assertTrue(
            secondStatements <= SECOND_RUN_STATEMENTS_PER_CLASS * classes + FIXED_STATEMENTS,
            "second run " + secondStatements);
      } finally {
        jdbi.setSqlLogger(previous);
      }
    }
  }
}
