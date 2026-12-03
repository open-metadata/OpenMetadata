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

package org.openmetadata.service.governance.approval;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGE_REQUEST_REVISION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.DeliveryStatus;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.GovernanceDAOs.ChangeRequestDAO;

class ChangeRequestDeliveryTest {
  private static final UUID REQUEST = UUID.randomUUID();
  private static final UUID ASSET = UUID.randomUUID();
  private static final UUID WORKFLOW = UUID.randomUUID();
  private static final String REQUESTER = "requester";

  private MockedStatic<Entity> entities;
  private MockedStatic<WorkflowHandler> handlers;
  private ChangeRequestDAO requests;
  private WorkflowHandler handler;

  @BeforeEach
  void setUp() {
    final CollectionDAO dao = mock(CollectionDAO.class);
    requests = mock(ChangeRequestDAO.class);
    when(dao.changeRequestDAO()).thenReturn(requests);
    when(requests.claimForDelivery(eq(REQUEST), anyString(), anyLong(), anyLong())).thenReturn(1);
    when(requests.findById(REQUEST))
        .thenReturn(
            new ChangeRequest()
                .withId(REQUEST)
                .withWorkflowDefinitionId(WORKFLOW)
                .withEntityType(Entity.TABLE)
                .withEntityId(ASSET)
                .withEntityFullyQualifiedName("catalog.schema.asset")
                .withDataProductId(UUID.randomUUID())
                .withRequestedBy(REQUESTER)
                .withActiveRevisionNumber(2)
                .withDeliveryAttempts(1));
    entities = mockStatic(Entity.class);
    entities.when(Entity::getCollectionDAO).thenReturn(dao);
    handlers = mockStatic(WorkflowHandler.class);
    handler = mock(WorkflowHandler.class);
    handlers.when(WorkflowHandler::getInstance).thenReturn(handler);
  }

  @AfterEach
  void tearDown() {
    handlers.close();
    entities.close();
  }

  @Test
  void eligibleMembershipHandoffStartsTheBuiltInWorkflowWithTheCommittedRevision() {
    useWorkflow(DataProductMembershipApproval.WORKFLOW_NAME);
    final UUID ownerId = UUID.randomUUID();
    stubOwners(List.of(new EntityReference().withType(Entity.USER).withId(ownerId)));
    entities
        .when(() -> Entity.getEntityOrNull(Entity.USER, ownerId, "", Include.NON_DELETED))
        .thenReturn(new User().withName("asset-owner"));

    ChangeRequestDelivery.deliver(REQUEST);

    verify(handler)
        .triggerByKey(
            eq(getTriggerWorkflowId(DataProductMembershipApproval.WORKFLOW_NAME)),
            anyString(),
            argThat(
                variables ->
                    REQUEST.toString().equals(variables.get(global(CHANGE_REQUEST_ID_VARIABLE)))
                        && Integer.valueOf(2)
                            .equals(variables.get(global(CHANGE_REQUEST_REVISION_VARIABLE)))));
    verify(requests).completeDelivery(eq(REQUEST), anyString());
  }

  @Test
  void membershipHandoffStaysRetryableWhenTheAssetHasLostItsOwner() {
    useWorkflow(DataProductMembershipApproval.WORKFLOW_NAME);
    stubOwners(List.of());

    ChangeRequestDelivery.deliver(REQUEST);

    verifyNoInteractions(handler);
    verify(requests, never()).completeDelivery(eq(REQUEST), anyString());
    verify(requests)
        .releaseDelivery(eq(REQUEST), anyString(), eq(DeliveryStatus.PENDING.value()), anyLong());
  }

  @Test
  void customApprovalStillDeliversThroughTheWorkflowSignal() {
    final String workflow = "CustomApproval";
    useWorkflow(workflow);

    ChangeRequestDelivery.deliver(REQUEST);

    verify(handler)
        .triggerWithRequiredSignal(
            eq(ChangeRequestKeys.submittedSignalId(workflow, Entity.TABLE)),
            argThat(
                variables ->
                    REQUEST.toString().equals(variables.get(global(CHANGE_REQUEST_ID_VARIABLE)))));
    verify(requests).completeDelivery(eq(REQUEST), anyString());
  }

  private void useWorkflow(String name) {
    entities
        .when(() -> Entity.getEntityOrNull(Entity.WORKFLOW_DEFINITION, WORKFLOW, "", Include.ALL))
        .thenReturn(new WorkflowDefinition().withName(name));
  }

  private void stubOwners(List<EntityReference> owners) {
    entities
        .when(() -> Entity.getEntity(Entity.TABLE, ASSET, Entity.FIELD_OWNERS, Include.NON_DELETED))
        .thenReturn(new Table().withOwners(owners));
  }

  private static String global(String name) {
    return getNamespacedVariableName(GLOBAL_NAMESPACE, name);
  }
}
