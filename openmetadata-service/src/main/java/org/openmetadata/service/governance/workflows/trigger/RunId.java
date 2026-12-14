package org.openmetadata.service.governance.workflows.trigger;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The id of one run: derived from what starts it and the workflow, so the same start made twice has
 * the same id. It is the Flowable business key, which the run keeps as its workflow instance id.
 */
public final class RunId {
  private RunId() {}

  /** The run a change event starts in a workflow. */
  public static UUID of(UUID eventId, String definitionKey) {
    return named("event:" + eventId + ":" + definitionKey);
  }

  /** The run a revision of a change request starts in the workflow that reviews it. */
  public static UUID ofChangeRequest(UUID changeRequestId, Object revision, String workflow) {
    return named("changeRequest:" + changeRequestId + ":" + revision + ":" + workflow);
  }

  private static UUID named(String name) {
    return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
  }
}
