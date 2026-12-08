/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * Owner auto-assignment switched off on the incident workflow.
 *
 * <p>Runs alone: it turns off {@code autoAssignOwners} on the seeded {@code
 * TestCaseResolutionTaskWorkflow}, the one workflow every test case incident on the server goes
 * through. The setting has no per-test scope, so any incident another class opens meanwhile would
 * skip its owner assignment.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class AutoAssignIncidentDisabledIT {

  @Test
  void ownedTestCase_autoAssignDisabled_incidentStaysNew(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String id = ns.shortPrefix();

    User owner = UserTestFactory.createUser(ns, "dis" + id);
    setWorkflowAutoAssignOwners(client, false);
    try {
      TestCase testCase = AutoAssignIncidentIT.createFailingTestCaseOwnedBy(client, ns, id, owner);

      Task task = AutoAssignIncidentIT.awaitIncidentTask(client, testCase);
      assertEquals(
          AutoAssignIncidentIT.NEW_STAGE_ID,
          task.getWorkflowStageId(),
          "With owner auto-assignment off, an owned test case's incident must stay New");
      assertTrue(
          task.getAssignees() == null || task.getAssignees().isEmpty(),
          "With owner auto-assignment off, the incident must not be assigned to the owner");
    } finally {
      setWorkflowAutoAssignOwners(client, true);
    }
  }

  private void setWorkflowAutoAssignOwners(OpenMetadataClient client, boolean enabled) {
    CreateWorkflowDefinition request = AutoAssignIncidentIT.incidentWorkflowRequest(client);
    request.getConfig().setAutoAssignOwners(enabled);
    assertEquals(
        enabled, client.workflowDefinitions().upsert(request).getConfig().getAutoAssignOwners());
  }
}
