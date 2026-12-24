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

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.job.api.Job;
import org.flowable.job.service.JobProcessor;
import org.flowable.job.service.JobProcessorContext;
import org.openmetadata.schema.type.EntityReference;

/**
 * Takes the workflow lock of the entity a job's run is about before the job writes anything: in the
 * job's transaction, once the engine has read the job and before it runs it. A job, a timer and a
 * user's step on the same entity then run one at a time, and none holds an engine row another one
 * waits for. A run about no single entity, such as a periodic batch trigger, takes no lock here; its
 * steps lock each entity as they reach it. Nor does the job of an {@code OutsideStep}, the only one
 * that is not exclusive: it may call another system for minutes
 * (ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first).
 */
final class JobsLockTheirSubjectFirst implements JobProcessor {
  private final Function<String, Optional<EntityReference>> subjectOfRun;
  private final Consumer<EntityReference> lockSubject;

  JobsLockTheirSubjectFirst() {
    this(JobsLockTheirSubjectFirst::subjectOfRun, WorkflowUnit::lockSubject);
  }

  JobsLockTheirSubjectFirst(
      Function<String, Optional<EntityReference>> subjectOfRun,
      Consumer<EntityReference> lockSubject) {
    this.subjectOfRun = subjectOfRun;
    this.lockSubject = lockSubject;
  }

  @Override
  public void process(JobProcessorContext context) {
    // Every executable job is a Job; a history job carries no process instance.
    String run =
        context.getJobEntity() instanceof Job job && job.isExclusive()
            ? job.getProcessInstanceId()
            : null;
    if (context.isInPhase(JobProcessorContext.Phase.BEFORE_EXECUTE) && run != null) {
      subjectOfRun.apply(run).ifPresent(lockSubject);
    }
  }

  /** The entity the run's variables name; empty for a run gone or about no single entity. */
  private static Optional<EntityReference> subjectOfRun(String processInstanceId) {
    ExecutionEntity run =
        CommandContextUtil.getExecutionEntityManager().findById(processInstanceId);
    return run == null ? Optional.empty() : RunSubjects.of(run::getVariable);
  }
}
