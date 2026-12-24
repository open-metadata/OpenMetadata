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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.migration.ProcessInstanceMigrationValidationResult;
import org.flowable.engine.runtime.ProcessInstance;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.UnitOfWork;

/**
 * Moves the open runs of each workflow that were deployed before its nodes waited on a timer, or
 * before its batch nodes ran outside, onto a version where they do. Such a run's waiting node has no
 * loop, so it would refuse the run with "run it again", and its batch node would hold the lock the
 * batch's own threads wait for.
 *
 * <p>The {@code migrate} command calls it after every versioned step, as it rebuilds the search
 * indexes: the version the runs move to is built by this server's code, which a versioned step may
 * not reach (ADR:2026-11-11-a-data-migration-carries-its-own-logic). It runs on every {@code
 * migrate} and checks first: a workflow none of whose runs is on a version without the loop is
 * neither deployed nor touched, so after the upgrade that moved them it does nothing. A run
 * Flowable cannot move is logged and left; the next {@code migrate} tries it again, and a run still
 * left when it reaches its waiting node fails there. It can be removed once upgrades from a release
 * before 2.2 are no longer supported.
 */
@Slf4j
public final class WaitLoopUpgrade {

  private WaitLoopUpgrade() {}

  /** How many runs moved, and how many were left on their version. */
  public record Moved(int moved, int left) {
    Moved plus(Moved other) {
      return new Moved(moved + other.moved, left + other.left);
    }
  }

  public static Moved moveOpenRuns(
      WorkflowHandler handler, List<WorkflowDefinition> workflowDefinitions) {
    Moved total = new Moved(0, 0);
    for (WorkflowDefinition workflowDefinition : workflowDefinitions) {
      total = total.plus(moveOpenRuns(handler, workflowDefinition));
    }
    return total;
  }

  // A failure leaves the workflow's runs where they are, so the other workflows and migrate go on.
  private static Moved moveOpenRuns(WorkflowHandler handler, WorkflowDefinition definition) {
    String workflow = definition.getFullyQualifiedName();
    Moved result = new Moved(0, 0);
    try {
      List<String> runs = runsOnOldVersions(handler, workflow);
      if (!runs.isEmpty()) {
        UnitOfWork.run(() -> handler.deployIfChanged(definition, false));
        result = moveToLatest(handler, workflow, runs);
      }
    } catch (RuntimeException e) {
      LOG.error(
          "Workflow '{}': its runs deployed before its nodes waited were not moved", workflow, e);
    }
    return result;
  }

  private static List<String> runsOnOldVersions(WorkflowHandler handler, String workflow) {
    Map<String, List<String>> runsByVersion =
        handler
            .getRuntimeService()
            .createProcessInstanceQuery()
            .processDefinitionKey(workflow)
            .list()
            .stream()
            .collect(
                Collectors.groupingBy(
                    ProcessInstance::getProcessDefinitionId,
                    Collectors.mapping(ProcessInstance::getId, Collectors.toList())));
    return runsByVersion.entrySet().stream()
        .filter(version -> isOld(handler, version.getKey()))
        .flatMap(version -> version.getValue().stream())
        .toList();
  }

  private static Moved moveToLatest(WorkflowHandler handler, String workflow, List<String> runs) {
    String latest =
        handler
            .getRepositoryService()
            .createProcessDefinitionQuery()
            .processDefinitionKey(workflow)
            .latestVersion()
            .singleResult()
            .getId();
    Moved result = new Moved(0, runs.size());
    if (!isOld(handler, latest)) {
      int moved = (int) runs.stream().filter(run -> move(handler, workflow, run, latest)).count();
      result = new Moved(moved, runs.size() - moved);
    }
    LOG.info(
        "Workflow '{}': {} run(s) deployed before its nodes waited moved to its latest version,"
            + " {} left",
        workflow,
        result.moved(),
        result.left());
    return result;
  }

  private static boolean isOld(WorkflowHandler handler, String version) {
    return OutsideStep.isMissingIn(handler.getRepositoryService().getBpmnModel(version));
  }

  private static boolean move(
      WorkflowHandler handler, String workflow, String runId, String latest) {
    boolean moved = false;
    try {
      ProcessInstanceMigrationValidationResult validation =
          handler
              .getProcessMigrationService()
              .createProcessInstanceMigrationBuilder()
              .migrateToProcessDefinition(latest)
              .validateMigration(runId);
      if (validation.isMigrationValid()) {
        handler
            .getProcessMigrationService()
            .createProcessInstanceMigrationBuilder()
            .migrateToProcessDefinition(latest)
            .migrate(runId);
        moved = true;
      } else {
        LOG.warn(
            "Workflow '{}': run {} stays on its version: {}",
            workflow,
            runId,
            validation.getValidationMessages());
      }
    } catch (FlowableException e) {
      LOG.warn("Workflow '{}': run {} stays on its version: {}", workflow, runId, e.getMessage());
    }
    return moved;
  }
}
