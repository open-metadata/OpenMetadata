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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;

/**
 * Nobody edited the entity a parent's change starts, so its runs act as the governance bot: a
 * reviewer who edited the parent is never taken for the entity's editor.
 */
class InheritedChangeDispatcherTest {
  private static final InheritedChange CHANGE =
      new InheritedChange("glossary", UUID.randomUUID(), List.of("reviewers"));

  @Test
  void aRunAParentsChangeStartsActsAsTheGovernanceBot() {
    Map<String, Object> variables =
        InheritedChangeDispatcher.variables(
            "glossaryTerm", UUID.randomUUID(), "Business.Revenue", CHANGE, null);

    assertEquals(WorkflowEventConsumer.GOVERNANCE_BOT, variables.get("global_updatedBy"));
    assertFalse(variables.containsKey("global_changedByBot"));
  }

  @Test
  void aBotsParentChangeStillNamesTheBotForTheWorkflowsThatListIt() {
    Map<String, Object> variables =
        InheritedChangeDispatcher.variables(
            "glossaryTerm", UUID.randomUUID(), "Business.Revenue", CHANGE, "ScraperBot");

    assertEquals(WorkflowEventConsumer.GOVERNANCE_BOT, variables.get("global_updatedBy"));
    assertEquals("ScraperBot", variables.get("global_changedByBot"));
  }
}
