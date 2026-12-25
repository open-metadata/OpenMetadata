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

import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.LIFECYCLE_RESTART_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Starts the lifecycle that owns an entity again once an approved status request moved it, so the
 * lifecycle carries on from the new stage at once instead of on the entity's next edit. Only an
 * approved request restarts it: a person decided the move, so no chain of moves can loop on its
 * own. ADR:2026-11-16-a-lifecycle-request-triggers-only-lifecycle-playbooks
 */
@Slf4j
public final class LifecycleRestart {
  private static final String SIGNAL = "lifecycleRequestApplied-%s-%s";
  static final String FOLLOW_UP = "restartLifecycle";

  /** What {@link #FOLLOW_UP} is written with. */
  record Moved(EntityReference about, String to, String approver) {}

  private LifecycleRestart() {}

  /** Flowable signal that starts one lifecycle's trigger for one entity type. */
  public static String signalId(String workflowName, String entityType) {
    return SIGNAL.formatted(workflowName, entityType);
  }

  /**
   * Starts the lifecycle once the open unit, which moved the entity to {@code movedTo}, commits. An
   * entity moved on again by then is left to the change that moved it.
   */
  public static void afterApprovedRequest(EntityReference about, String movedTo, String approver) {
    FollowUps.write(FOLLOW_UP, JsonUtils.pojoToJson(new Moved(about, movedTo, approver)));
  }

  static void restartLater(String configuration) {
    Moved moved = JsonUtils.readValue(configuration, Moved.class);
    EntityReference about = moved.about();
    EntityInterface<?> entity;
    // The move may have been committed by another server.
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      entity = Entity.getEntityOrNull(about.getType(), about.getId(), "*", Include.NON_DELETED);
    }
    // The generated status enums print their value.
    if (entity != null && moved.to().equals(String.valueOf(entity.getEntityStatus()))) {
      restart(about, entity, moved.approver());
    } else {
      LOG.info(
          "[Lifecycle] {} '{}' is no longer in {}; its lifecycle was not restarted",
          about.getType(),
          about.getId(),
          moved.to());
    }
  }

  private static void restart(EntityReference about, EntityInterface<?> entity, String approver) {
    EntityStatusWorkflows.ACTIVE.owningStageOf(about.getType(), entity).stream()
        .findFirst()
        .flatMap(EntityStatusWorkflows::playbookWithTransitions)
        .ifPresentOrElse(
            playbook -> {
              LOG.info(
                  "[Lifecycle] Restarting {} for {} '{}' after an approved request",
                  playbook.getName(),
                  about.getType(),
                  entity.getFullyQualifiedName());
              Map<String, Object> variables =
                  new HashMap<>(
                      WorkflowEventConsumer.runVariables(about.getType(), entity, approver));
              variables.put(
                  getNamespacedVariableName(GLOBAL_NAMESPACE, LIFECYCLE_RESTART_VARIABLE), true);
              WorkflowHandler.getInstance()
                  .triggerWithSignal(signalId(playbook.getName(), about.getType()), variables);
            },
            () ->
                LOG.debug(
                    "[Lifecycle] No lifecycle with transitions owns {} '{}'",
                    about.getType(),
                    entity.getFullyQualifiedName()));
  }
}
