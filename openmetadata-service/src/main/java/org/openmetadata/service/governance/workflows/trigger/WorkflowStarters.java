package org.openmetadata.service.governance.workflows.trigger;

import org.flowable.engine.ProcessEngineConfiguration;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.WorkflowHandler;

/** The server's one starter, built once Flowable is up, over the shared subscription cache. */
public final class WorkflowStarters {
  private static volatile Shared shared;

  private WorkflowStarters() {}

  /** The starter and the cache it reads subscriptions from. */
  public record Shared(SignalSubscriptions subscriptions, WorkflowStarter starter) {}

  public static Shared shared() {
    Shared current = shared;
    if (current == null) {
      current = build();
    }
    return current;
  }

  /** The starter, with the cache checked against the workflow definitions' epoch now. */
  public static WorkflowStarter current() {
    Shared current = shared();
    current.subscriptions().atEpoch(GovernanceApprovalRegistry.epoch());
    return current.starter();
  }

  private static synchronized Shared build() {
    if (shared == null) {
      ProcessEngineConfiguration engine =
          WorkflowHandler.getInstance().getProcessEngineConfiguration();
      SignalSubscriptions subscriptions =
          new SignalSubscriptions(engine.getRuntimeService(), engine.getRepositoryService());
      shared =
          new Shared(
              subscriptions,
              new FlowableWorkflowStarter(
                  engine.getRuntimeService(),
                  engine.getRepositoryService(),
                  engine.getHistoryService(),
                  subscriptions,
                  new JdbiStartRecords(Entity.getJdbi())));
    }
    return shared;
  }
}
