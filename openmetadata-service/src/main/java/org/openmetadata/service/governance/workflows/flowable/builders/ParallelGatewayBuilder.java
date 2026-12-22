package org.openmetadata.service.governance.workflows.flowable.builders;

import org.flowable.bpmn.model.ParallelGateway;

public class ParallelGatewayBuilder extends FlowableElementBuilder<ParallelGatewayBuilder> {

  private boolean async = true;
  // A branch's arrival at a join bumps its run's row, so it waits for the run's lock like every
  // other job of the run; unlocked, it failed a step's job mid-pass, and the retry ran the step
  // again (ADR:2026-10-22-a-workflow-run-never-ends-with-a-branch-waiting-at-a-join).
  private boolean exclusive = true;

  public ParallelGatewayBuilder setAsync(boolean async) {
    this.async = async;
    return this;
  }

  public ParallelGatewayBuilder exclusive(boolean exclusive) {
    this.exclusive = exclusive;
    return this;
  }

  @Override
  public ParallelGateway build() {
    ParallelGateway gateway = new ParallelGateway();
    gateway.setId(id);
    gateway.setName(id);
    gateway.setAsynchronous(async);
    gateway.setExclusive(exclusive);
    return gateway;
  }
}
