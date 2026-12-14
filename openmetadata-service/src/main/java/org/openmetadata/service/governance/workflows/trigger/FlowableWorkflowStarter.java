package org.openmetadata.service.governance.workflows.trigger;

import java.util.LinkedHashMap;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.HistoryService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.repository.ProcessDefinition;
import org.openmetadata.service.governance.workflows.WorkflowSignalDispatcher;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Starts a run through its trigger's start subscription, as the signal dispatcher does, keeping its
 * handling of redeploys and suspended workflows, with the run id as the business key. Each start
 * goes through {@link StartRecords}, so a run is made once per run id.
 */
@Slf4j
public final class FlowableWorkflowStarter implements WorkflowStarter {
  // Each re-read follows one redeploy that happened during the start
  // (ADR:2026-10-29-a-workflow-redeploy-deploys-before-it-drains).
  private static final int MAX_REREADS = 3;

  private final RuntimeService runtime;
  private final RepositoryService repository;
  private final HistoryService history;
  private final SignalSubscriptions subscriptions;
  private final StartRecords records;

  public FlowableWorkflowStarter(
      RuntimeService runtime,
      RepositoryService repository,
      HistoryService history,
      SignalSubscriptions subscriptions,
      StartRecords records) {
    this.runtime = runtime;
    this.repository = repository;
    this.history = history;
    this.subscriptions = subscriptions;
    this.records = records;
  }

  @Override
  public Outcome start(WorkflowStart start) {
    Outcome outcome = null;
    for (int reread = 0; outcome == null && reread <= MAX_REREADS; reread++) {
      outcome = tryStart(start);
      if (outcome == null) {
        subscriptions.forget(start.signal());
      }
    }
    if (outcome == null) {
      LOG.warn(
          "Workflow {} was redeployed {} times while run {} started; it did not start",
          start.workflowKey(),
          MAX_REREADS,
          start.runId());
      outcome = Outcome.NOT_LISTENING;
    }
    return outcome;
  }

  // Null when the subscription's version was deleted by a redeploy, to read again.
  private Outcome tryStart(WorkflowStart start) {
    List<SignalSubscriptions.StartSubscription> starts =
        subscriptions.of(start.signal(), start.triggerProcessKey());
    if (starts.isEmpty()) {
      // A cached absence is read again once: the trigger may have deployed since.
      subscriptions.forget(start.signal());
      starts = subscriptions.of(start.signal(), start.triggerProcessKey());
    }
    Outcome outcome = Outcome.NOT_LISTENING;
    if (!starts.isEmpty()) {
      SignalSubscriptions.StartSubscription subscription = starts.getFirst();
      ProcessDefinition definition = definitionOf(subscription.processDefinitionId());
      outcome = definition == null ? null : startOn(start, subscription, definition);
    }
    return outcome;
  }

  private Outcome startOn(
      WorkflowStart start,
      SignalSubscriptions.StartSubscription subscription,
      ProcessDefinition definition) {
    Outcome outcome = Outcome.SUSPENDED;
    if (WorkflowSignalDispatcher.takesSignal(repository, subscription.subscription(), definition)) {
      try {
        outcome =
            records.startOnce(start, () -> hasRun(start), () -> run(start, subscription))
                ? Outcome.STARTED
                : Outcome.ALREADY_STARTED;
      } catch (RuntimeException startFailure) {
        // A redeploy's drain can delete this version between the lookup and the start.
        if (definitionOf(subscription.processDefinitionId()) != null) {
          throw startFailure;
        }
        outcome = null;
      }
    }
    return outcome;
  }

  // A run's first steps execute inside the start and decide on what they read, such as whether a
  // change request is still pending, so they read past every cache, as signalled starts did.
  private void run(WorkflowStart start, SignalSubscriptions.StartSubscription subscription) {
    try (FreshReadScope.Handle ignored = WorkflowReadContext.freshReads()) {
      runtime
          .createProcessInstanceBuilder()
          .processDefinitionId(subscription.processDefinitionId())
          .startEventId(subscription.subscription().getActivityId())
          .businessKey(start.runId().toString())
          .variables(new LinkedHashMap<>(start.variables()))
          .transientVariables(new LinkedHashMap<>(start.transientVariables()))
          .start();
    }
  }

  private boolean hasRun(WorkflowStart start) {
    return history
            .createHistoricProcessInstanceQuery()
            .processInstanceBusinessKey(start.runId().toString())
            .count()
        > 0;
  }

  private ProcessDefinition definitionOf(String processDefinitionId) {
    return repository
        .createProcessDefinitionQuery()
        .processDefinitionId(processDefinitionId)
        .singleResult();
  }
}
