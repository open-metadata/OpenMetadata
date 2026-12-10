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

package org.openmetadata.service.ontology;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyCheckReconciler.Outcome;
import org.openmetadata.service.ontology.OntologyCheckReconciler.Scope;

/**
 * Runs the reconcile of shape checks after the commit that asked for it, one job at a time for each
 * ontology (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test). A request that
 * arrives while a job of its ontology runs is merged with the others that wait and runs after that
 * job, so a write that lands during a run is always read by a later one. The queue is in memory:
 * a request lost with the server is made good by the next one for the ontology, because every run
 * derives its writes from the state it reads.
 */
@Slf4j
public final class OntologyCheckReconcileQueue {
  private static final int THREADS = 2;
  private static volatile OntologyCheckReconcileQueue instance;

  private final OntologyCheckReconciler reconciler;
  private final ExecutorService executor;
  private final Map<UUID, Pending> pending = new HashMap<>();
  private final Set<UUID> running = new HashSet<>();
  private final Map<UUID, Outcome> totals = new HashMap<>();

  private record Pending(Scope scope, String user) {
    Pending merge(final Pending later) {
      return new Pending(scope.merge(later.scope), later.user);
    }
  }

  OntologyCheckReconcileQueue(final OntologyCheckReconciler reconciler) {
    this.reconciler = reconciler;
    this.executor =
        Executors.newFixedThreadPool(
            THREADS,
            task -> {
              final Thread thread = new Thread(task, "ontology-check-reconcile");
              thread.setDaemon(true);
              return thread;
            });
  }

  /** The queue of this server. */
  public static OntologyCheckReconcileQueue instance() {
    OntologyCheckReconcileQueue current = instance;
    if (current == null) {
      synchronized (OntologyCheckReconcileQueue.class) {
        if (instance == null) {
          instance =
              new OntologyCheckReconcileQueue(
                  new OntologyCheckReconciler(Entity.getCollectionDAO(), Entity.getAuthorizer()));
        }
        current = instance;
      }
    }
    return current;
  }

  /** A release was activated, an older one included: every class of the ontology is looked at. */
  public void afterActivation(final UUID ontologyId, final String user) {
    submit(ontologyId, new Pending(Scope.everything(), user));
  }

  /** A write moved the binding revision of a class. */
  public void afterBindingWrite(final UUID ontologyId, final UUID conceptId, final String user) {
    submit(ontologyId, new Pending(Scope.of(Set.of(conceptId)), user));
  }

  private synchronized void submit(final UUID ontologyId, final Pending request) {
    pending.merge(ontologyId, request, Pending::merge);
    if (running.add(ontologyId)) {
      executor.execute(() -> drain(ontologyId));
    }
  }

  private void drain(final UUID ontologyId) {
    while (true) {
      final Pending next;
      synchronized (this) {
        next = pending.remove(ontologyId);
        if (next == null) {
          running.remove(ontologyId);
          notifyAll();
          return;
        }
      }
      run(ontologyId, next);
    }
  }

  private void run(final UUID ontologyId, final Pending request) {
    try {
      final Outcome outcome = reconciler.run(ontologyId, request.scope(), request.user());
      synchronized (this) {
        totals.merge(ontologyId, outcome, Outcome::plus);
      }
      LOG.info("[OntologyChecks] Reconciled ontology {}: {}", ontologyId, outcome);
    } catch (final RuntimeException failed) {
      LOG.warn("[OntologyChecks] The reconcile of ontology {} failed", ontologyId, failed);
    }
  }

  /** The writes that the jobs of an ontology have made on this server so far, by kind. */
  public synchronized Outcome outcomeSoFar(final UUID ontologyId) {
    return totals.getOrDefault(ontologyId, Outcome.NONE);
  }

  /** How many writes the jobs of an ontology have made on this server so far. */
  public int writesMade(final UUID ontologyId) {
    return outcomeSoFar(ontologyId).writes();
  }

  /** Waits until no job runs or waits, and says whether that happened within the time. */
  public boolean awaitIdle(final long timeout, final TimeUnit unit) throws InterruptedException {
    final long deadline = System.nanoTime() + unit.toNanos(timeout);
    synchronized (this) {
      while (!running.isEmpty()) {
        final long left = deadline - System.nanoTime();
        if (left <= 0) {
          return false;
        }
        TimeUnit.NANOSECONDS.timedWait(this, left);
      }
      return true;
    }
  }
}
