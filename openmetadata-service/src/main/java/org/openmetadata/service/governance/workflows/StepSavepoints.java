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

package org.openmetadata.service.governance.workflows;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import org.flowable.engine.impl.delegate.invocation.DelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.JavaDelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.TaskListenerInvocation;
import org.flowable.engine.impl.interceptor.DelegateInterceptor;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * Runs each workflow step, a service task's delegate or a user task's listener, in a savepoint of
 * its unit. A failed step leaves none of its writes. A permanent failure goes on to Flowable, which
 * takes the node's error path in the same transaction. A transient one (a deadlock, a lock wait, a
 * dropped connection) also fails the unit, even if the node catches it: a request replays the
 * unit, and Flowable retries a job three times and then keeps it as a dead-letter job. Execution
 * listeners take no error path and run as they are.
 */
final class StepSavepoints implements DelegateInterceptor {
  static final String FAILURES = "workflow.step.failures";

  private final Units units;
  private final MeterRegistry meters;

  StepSavepoints(Units units, MeterRegistry meters) {
    this.units = units;
    this.meters = meters;
  }

  @Override
  public void handleInvocation(DelegateInvocation invocation) {
    Optional<UnitOfWork> unit = units.current();
    boolean step =
        invocation instanceof JavaDelegateInvocation
            || invocation instanceof TaskListenerInvocation;
    if (step && unit.isPresent()) {
      inSavepoint(unit.get(), invocation);
    } else {
      invocation.proceed();
    }
  }

  private void inSavepoint(UnitOfWork unit, DelegateInvocation invocation) {
    try {
      unit.savepoint(
          () -> {
            invocation.proceed();
            return null;
          });
    } catch (RuntimeException | Error failure) {
      boolean transientFailure = DeadlockRetry.isTransient(failure);
      if (transientFailure) {
        unit.markRollbackOnly(failure);
      }
      meters
          .counter(
              FAILURES,
              "step",
              step(invocation),
              "kind",
              transientFailure ? "transient" : "permanent")
          .increment();
      throw failure;
    }
  }

  /** The step's delegate or listener class: a fixed set, so the tag stays bounded. */
  private static String step(DelegateInvocation invocation) {
    return invocation.getTarget().getClass().getSimpleName();
  }
}
