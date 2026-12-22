package org.openmetadata.service.events.lifecycle;

import java.util.List;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.events.lifecycle.OrderedLaneExecutor.OrderedTask;

/**
 * Ordered work for several entities of one lane, carrying each entity's locator so a failed or shed
 * task is retried for every one of them, as an {@link OrderedLaneTask} is for its one entity. {@code
 * whenShed} runs once the executor has handed a task it will not run to the retry queue.
 */
public record OrderedLaneBatchTask(
    Runnable work, String operation, List<EntityReference> entities, Runnable whenShed)
    implements OrderedTask {

  public OrderedLaneBatchTask(Runnable work, String operation, List<EntityReference> entities) {
    this(work, operation, entities, () -> {});
  }

  @Override
  public void run() {
    work.run();
  }

  @Override
  public void shed() {
    whenShed.run();
  }
}
