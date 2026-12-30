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

package org.openmetadata.service.migration.utils.v212;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.utils.JsonUtils;

class ServiceAndDomainOwnersStrategyMigrationTest {

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"none", "assignAdmins", "wait", "serviceAndDomainOwners"})
  void aStepWithTheCascadeOnStoresTheStrategyWhateverItWasPairedWith(final String strategy) {
    final JsonNode assignees =
        approvalAssignees(
            ServiceAndDomainOwnersStrategyMigration.withoutCascadeOwners(workflow(true, strategy)));
    assertFalse(assignees.has("cascadeOwners"));
    assertEquals("serviceAndDomainOwners", assignees.path("emptyAssigneeStrategy").asText());
    assertEquals(true, assignees.path("addReviewers").asBoolean());
  }

  @ParameterizedTest
  @ValueSource(strings = {"none", "assignAdmins", "wait"})
  void aStepWithTheCascadeOffKeepsItsStrategy(final String strategy) {
    final JsonNode assignees =
        approvalAssignees(
            ServiceAndDomainOwnersStrategyMigration.withoutCascadeOwners(
                workflow(false, strategy)));
    assertFalse(assignees.has("cascadeOwners"));
    assertEquals(strategy, assignees.path("emptyAssigneeStrategy").asText());
  }

  @Test
  void aStepWithoutTheFlagIsLeftAsItIs() {
    final ObjectNode stored = workflow(null, "assignAdmins");
    assertEquals(stored, ServiceAndDomainOwnersStrategyMigration.withoutCascadeOwners(stored));
  }

  @Test
  void runningAgainChangesNothing() {
    final ObjectNode once =
        ServiceAndDomainOwnersStrategyMigration.withoutCascadeOwners(workflow(true, "none"));
    assertEquals(once, ServiceAndDomainOwnersStrategyMigration.withoutCascadeOwners(once));
  }

  @Test
  void everyApprovalStepOfAWorkflowIsRewritten() {
    final ObjectNode stored = workflow(true, "assignAdmins");
    final ObjectNode second = stored.path("nodes").get(1).deepCopy();
    second.put("name", "SecondReview");
    ((ArrayNode) stored.path("nodes")).add(second);
    final JsonNode migrated = ServiceAndDomainOwnersStrategyMigration.withoutCascadeOwners(stored);
    migrated
        .path("nodes")
        .forEach(
            node -> {
              final JsonNode assignees = node.path("config").path("assignees");
              if (assignees.isObject()) {
                assertFalse(assignees.has("cascadeOwners"));
                assertEquals(
                    "serviceAndDomainOwners", assignees.path("emptyAssigneeStrategy").asText());
              }
            });
  }

  private static ObjectNode workflow(final Boolean cascadeOwners, final String strategy) {
    final ObjectNode workflow =
        (ObjectNode)
            JsonUtils.readTree(
                """
                {"name": "SuggestionTaskWorkflow", "nodes": [
                  {"type": "startEvent", "subType": "startEvent", "name": "TaskStart"},
                  {"type": "userTask", "subType": "userApprovalTask", "name": "TaskReview",
                   "config": {"approvalThreshold": 1, "assignees": {"addReviewers": true}}}]}
                """);
    final ObjectNode assignees =
        (ObjectNode) workflow.path("nodes").get(1).path("config").path("assignees");
    if (cascadeOwners != null) {
      assignees.put("cascadeOwners", cascadeOwners);
    }
    if (strategy != null) {
      assignees.put("emptyAssigneeStrategy", strategy);
    }
    return workflow;
  }

  private static JsonNode approvalAssignees(final JsonNode workflow) {
    return workflow.path("nodes").get(1).path("config").path("assignees");
  }
}
