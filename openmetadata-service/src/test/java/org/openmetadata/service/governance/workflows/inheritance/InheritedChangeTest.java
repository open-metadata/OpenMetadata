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

package org.openmetadata.service.governance.workflows.inheritance;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.elements.WorkflowNodeDefinitionInterface;
import org.openmetadata.schema.governance.workflows.elements.WorkflowTriggerInterface;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * A parent's change never re-decides an asset whose review ended, but only the workflow that owns
 * its status is held back: any other workflow on the asset still starts.
 */
class InheritedChangeTest {
  private static final String TRIGGER =
      "{\"type\":\"eventBasedEntity\",\"config\":{\"entityTypes\":[\"glossaryTerm\"],"
          + "\"events\":[\"Created\",\"Updated\"]}}";
  private static final String STATUS_NODE =
      "{\"type\":\"automatedTask\",\"subType\":\"setEntityAttributeTask\",\"name\":\"SetApproved\","
          + "\"config\":{\"fieldName\":\"status\",\"fieldValue\":\"Approved\"}}";
  private static final String SINK_NODE =
      "{\"type\":\"automatedTask\",\"subType\":\"sinkTask\",\"name\":\"Sync\","
          + "\"config\":{\"sinkType\":\"webhook\",\"sinkConfig\":{}}}";

  @Test
  void aWorkflowOwningTheStatusLeavesAnAssetWhoseReviewEndedAlone() {
    WorkflowDefinition approval = workflow(STATUS_NODE);

    for (EntityStatus decided :
        List.of(
            EntityStatus.APPROVED,
            EntityStatus.REJECTED,
            EntityStatus.DEPRECATED,
            EntityStatus.ARCHIVED)) {
      assertTrue(InheritedChange.leavesDecided(approval, term(decided)), decided.value());
    }
  }

  @Test
  void aWorkflowOwningTheStatusStillRunsForAnAssetInProgress() {
    WorkflowDefinition approval = workflow(STATUS_NODE);

    for (EntityStatus open :
        List.of(EntityStatus.DRAFT, EntityStatus.IN_REVIEW, EntityStatus.UNPROCESSED)) {
      assertFalse(InheritedChange.leavesDecided(approval, term(open)), open.value());
    }
  }

  @Test
  void anAssetWithNoStageYetStillRuns() {
    assertFalse(InheritedChange.leavesDecided(workflow(STATUS_NODE), term(null)));
  }

  @Test
  void aWorkflowThatDoesNotSetTheStatusStillRunsForADecidedAsset() {
    assertFalse(InheritedChange.leavesDecided(workflow(SINK_NODE), term(EntityStatus.APPROVED)));
  }

  private static WorkflowDefinition workflow(String... nodeJson) {
    List<WorkflowNodeDefinitionInterface> nodes = new ArrayList<>();
    for (String node : nodeJson) {
      nodes.add(JsonUtils.readValue(node, WorkflowNodeDefinitionInterface.class));
    }
    return new WorkflowDefinition()
        .withName("wf")
        .withTrigger(JsonUtils.readValue(TRIGGER, WorkflowTriggerInterface.class))
        .withNodes(nodes);
  }

  private static GlossaryTerm term(EntityStatus status) {
    return new GlossaryTerm().withId(UUID.randomUUID()).withName("term").withEntityStatus(status);
  }
}
