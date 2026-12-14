package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;

/** Who a parent's change is judged as made by, for the entities under it. */
class WorkflowEventChecksTest {

  @Test
  void aBotsParentChangeKeepsTheBotForTheTypesBelowToCheck() {
    ParentChange.Author author =
        WorkflowEventChecks.parentChangeAuthor(new ChangeEvent().withUserName("sync-bot"), true);

    assertTrue(author.startsWorkflows());
    assertEquals("sync-bot", author.triggeringBot());
  }

  @Test
  void workflowAutomationsParentChangeStartsNothingBelow() {
    ChangeEvent event = new ChangeEvent().withUserName(WorkflowEventChecks.GOVERNANCE_BOT);

    assertFalse(WorkflowEventChecks.parentChangeAuthor(event, true).startsWorkflows());
  }

  @Test
  void aPersonsParentChangeNamesNoBot() {
    ParentChange.Author author =
        WorkflowEventChecks.parentChangeAuthor(new ChangeEvent().withUserName("alice"), false);

    assertTrue(author.startsWorkflows());
    assertNull(author.triggeringBot());
  }
}
