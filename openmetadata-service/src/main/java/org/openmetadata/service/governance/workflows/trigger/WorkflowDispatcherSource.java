package org.openmetadata.service.governance.workflows.trigger;

import io.micrometer.core.instrument.Metrics;
import java.util.List;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerSource;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.WorkflowEventChecks;

/** The workflow dispatcher and its pending-start retrier, with the server's parts. */
public final class WorkflowDispatcherSource implements ConsumerSource {
  private static final String VERSION = "1";

  @Override
  public List<ConsumerDefinition> list() {
    return List.of(
        new ConsumerDefinition(WorkflowDispatcher.KEY, VERSION, Priority.SYSTEM),
        new ConsumerDefinition(PendingStartRetrier.KEY, VERSION, Priority.SYSTEM));
  }

  @Override
  public ChangeEventConsumer build(ConsumerDefinition definition) {
    WorkflowStarters.Shared shared = WorkflowStarters.shared();
    JdbiPendingStarts pending = new JdbiPendingStarts(Entity.getJdbi());
    return WorkflowDispatcher.KEY.equals(definition.key())
        ? new WorkflowDispatcher(
            new WorkflowDispatcher.Parts(
                GovernanceApprovalRegistry::epoch,
                TriggerIndexBuilder.fromStoredBots()::current,
                new EntityAtEventReader(),
                shared.starter(),
                pending,
                WorkflowEventChecks::handleTagRecognizerFeedback,
                WorkflowEventChecks::handleParentChange,
                shared.subscriptions()::atEpoch,
                WorkflowDispatcher.quickRetry(),
                Metrics.globalRegistry))
        : new PendingStartRetrier(pending, shared.starter());
  }
}
