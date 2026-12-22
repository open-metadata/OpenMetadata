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

import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.EntityStatusAdapter;
import org.openmetadata.service.governance.workflows.metadata.MetadataCollectionService;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * A transition moves an asset besides its lifecycle's onboarding path, so the lifecycle's runs on
 * that asset no longer apply: their approval tasks close and their runs end, and the asset's open
 * tasks for other stages close. It holds whatever made the move, an approved status request or any
 * other write. A move along the onboarding path matches no transition and leaves the
 * path's own tasks as the path decides. ADR:2026-11-16-a-lifecycle-request-triggers-only-lifecycle-playbooks
 */
@Slf4j
public final class LifecycleTransitionRuns {
  static final String ENDED_BY_TRANSITION = "The lifecycle moved this asset to %s";

  private LifecycleTransitionRuns() {}

  /**
   * Called once the entity's stage has changed from {@code from} to {@code to}. The owning
   * lifecycle is chosen from the asset as it stood before the move, fully read, as the request that
   * offered the move chose it: a trigger filter that excludes the new stage still leaves the
   * lifecycle that owned the asset. The asset is read only once a lifecycle on its type has a
   * transition making this move.
   */
  public static void endRuns(EntityInterface<?> entity, String entityType, String from, String to) {
    if (EntityStatusWorkflows.ACTIVE.anyTransitionMoves(entityType, from, to)) {
      EntityStatusWorkflows.ACTIVE.owningStageOf(entityType, asBeforeTheMove(entity, from)).stream()
          .findFirst()
          .flatMap(EntityStatusWorkflows::playbookWithTransitions)
          .filter(playbook -> EntityStatusWorkflows.makesTransition(playbook, from, to))
          .ifPresent(playbook -> endRuns(entity, to, playbook));
    }
  }

  private static void endRuns(
      EntityInterface<?> entity, String stage, WorkflowDefinition playbook) {
    TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    tasks
        .listNonTerminalTasksByEntityAndCategory(
            entity.getFullyQualifiedName(), TaskCategory.Approval)
        .stream()
        .filter(task -> isRunOf(task, playbook.getId()))
        .forEach(task -> endRun(tasks, task, stage, playbook.getName()));
    new MetadataCollectionService(
            tasks,
            Entity.getEntityReferenceByName(Entity.USER, GOVERNANCE_BOT, Include.NON_DELETED))
        .closeTasksOutside(entity, stage);
  }

  private static EntityInterface<?> asBeforeTheMove(EntityInterface<?> entity, String from) {
    EntityInterface<?> asset =
        Entity.getEntity(entity.getEntityReference(), "*", Include.NON_DELETED);
    EntityStatusAdapter.forEntityType(asset.getClass()).write(asset, from);
    return asset;
  }

  static boolean isRunOf(Task task, UUID workflowDefinitionId) {
    return workflowDefinitionId.equals(task.getWorkflowDefinitionId())
        && task.getWorkflowInstanceId() != null;
  }

  private static void endRun(TaskRepository tasks, Task task, String stage, String workflowName) {
    LOG.info(
        "[Lifecycle] Ending run '{}' of {}: the asset moved to {}",
        task.getWorkflowInstanceId(),
        workflowName,
        stage);
    // The run ends in a follow-up written with the close, so it ends once the close commits. A
    // reviewer who decided the task first keeps the decision, and its run carries on.
    WorkflowUnit.forTask(task.getId())
        .ifUndecided(
            current -> {
              tasks.closeTask(current, GOVERNANCE_BOT, ENDED_BY_TRANSITION.formatted(stage));
              FollowUps.endRun(current.getWorkflowInstanceId(), workflowName, RunEnd.SUPERSEDED);
            });
  }
}
