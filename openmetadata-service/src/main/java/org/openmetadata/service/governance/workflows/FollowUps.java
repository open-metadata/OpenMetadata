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

import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEntityEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.job.api.Job;
import org.flowable.job.service.JobService;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.approval.ChangeRequestTasks;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * Work that must happen once a unit commits, written as a Flowable job in that unit's transaction.
 * The job row commits or rolls back with the unit, so the work is never lost after a commit (a
 * crash or a restart in between leaves the job) and never runs after a rollback. Flowable's async
 * executor runs it on the engine pool in a unit of its own ({@link WorkflowFollowUp}), retries it
 * three times and then keeps it as a dead-letter job an admin can see and retry. The engine's job
 * table is the outbox: no table and no poller of our own.
 *
 * <p>Best-effort work (a search write, a cache eviction) is not a follow-up: it is an after-commit
 * effect of the unit.
 */
public final class FollowUps {
  public static final String DEADLETTER = "workflow.followup.deadletter";
  private static final Map<String, Consumer<String>> KINDS = new ConcurrentHashMap<>();

  private FollowUps() {}

  /** What a follow-up job of {@code type} does with the configuration it was written with. */
  public static void register(String type, Consumer<String> work) {
    KINDS.put(type, work);
  }

  public static void unregister(String type) {
    KINDS.remove(type);
  }

  /**
   * Writes a follow-up of {@code type} in the open unit's transaction. It runs after that unit
   * commits, in a unit of its own.
   */
  public static void write(String type, String configuration) {
    UnitOfWork.current()
        .orElseThrow(
            () -> new IllegalStateException("A follow-up is written inside a unit of work"));
    String handlerConfiguration = JsonUtils.pojoToJson(new FollowUp(type, configuration));
    WorkflowHandler.getInstance()
        .getManagementService()
        .executeCommand(
            context -> {
              JobService jobs = CommandContextUtil.getJobService(context);
              JobEntity job = jobs.createJob();
              job.setJobHandlerType(WorkflowFollowUp.TYPE);
              job.setJobHandlerConfiguration(handlerConfiguration);
              jobs.createAsyncJob(job, false);
              jobs.scheduleAsyncJob(job);
              return null;
            });
  }

  /**
   * Ends a run by deleting its main workflow process once the open unit commits, in a unit of its
   * own ({@link RunEnding}).
   */
  public static void endRun(UUID runId, String mainWorkflowName, RunEnd end) {
    write(
        RunEnding.FOLLOW_UP,
        JsonUtils.pojoToJson(new RunEnding.Later(runId, mainWorkflowName, end)));
  }

  static void install(ProcessEngineConfigurationImpl configuration) {
    register(
        RunEnding.FOLLOW_UP,
        later ->
            RunEnding.forCurrentEngine()
                .endLater(JsonUtils.readValue(later, RunEnding.Later.class)));
    register(WorkflowTaskCloser.FOLLOW_UP, WorkflowTaskCloser::closeLater);
    register(WorkflowTaskHooks.FOLLOW_UP, WorkflowTaskHooks::endRunLater);
    register(LifecycleRestart.FOLLOW_UP, LifecycleRestart::restartLater);
    register(ChangeRequestTasks.FOLLOW_UP, ChangeRequestTasks::closeLater);
    configuration.setCustomJobHandlers(List.of(new WorkflowFollowUp()));
    configuration.setTypedEventListeners(
        Map.of(
            FlowableEngineEventType.JOB_MOVED_TO_DEADLETTER.name(),
            List.of(new DeadLetterCounter())));
  }

  static Consumer<String> kind(String type) {
    Consumer<String> work = KINDS.get(type);
    if (work == null) {
      throw new IllegalStateException("No follow-up of type '" + type + "' is registered");
    }
    return work;
  }

  /** The job's configuration: which follow-up, and what it was written with. */
  record FollowUp(String type, String configuration) {}

  /** Counts follow-up jobs that ran out of retries, the ones an admin has to look at. */
  private static final class DeadLetterCounter implements FlowableEventListener {
    @Override
    public void onEvent(FlowableEvent event) {
      if (event instanceof FlowableEntityEvent entityEvent
          && entityEvent.getEntity() instanceof Job job
          && WorkflowFollowUp.TYPE.equals(job.getJobHandlerType())) {
        Metrics.counter(DEADLETTER).increment();
      }
    }

    @Override
    public boolean isFailOnException() {
      return false;
    }

    @Override
    public boolean isFireOnTransactionLifecycleEvent() {
      return false;
    }

    @Override
    public String getOnTransaction() {
      return null;
    }
  }
}
