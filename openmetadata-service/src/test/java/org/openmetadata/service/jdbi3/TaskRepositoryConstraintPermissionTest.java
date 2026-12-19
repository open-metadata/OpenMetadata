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
package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.feed.TaskFormSchema;
import org.openmetadata.schema.entity.feed.UiSchema;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

/**
 * The right to resolve a suggestion task on its table comes from the suggested change. A task form
 * bound to the task's category can narrow it for a description suggestion, never for a table
 * constraint.
 */
class TaskRepositoryConstraintPermissionTest {
  private static final String TABLE_FQN = "svc.db.schema.orders";
  private MockedStatic<Entity> entity;
  private Authorizer authorizer;
  private SecurityContext securityContext;
  private TaskFormSchemaRepository formRepository;

  @BeforeEach
  void setUp() {
    formRepository = mock(TaskFormSchemaRepository.class);
    when(formRepository.resolve(anyString(), any(), any()))
        .thenReturn(Optional.of(formWithPermission("EditDescription")));
    entity = mockStatic(Entity.class);
    entity
        .when(() -> Entity.getEntityRepository(Entity.TASK_FORM_SCHEMA))
        .thenAnswer(i -> formRepository);
    authorizer = mock(Authorizer.class);
    Principal principal = mock(Principal.class);
    when(principal.getName()).thenReturn("shared_user2");
    securityContext = mock(SecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(principal);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void aConstraintSuggestion_needsEditAllOnTheTableWhateverPermissionTheFormNames() {
    TaskRepository repository = mock(TaskRepository.class, CALLS_REAL_METHODS);

    repository.checkPermissionsForResolveTask(
        authorizer, suggestion("TableConstraint"), false, securityContext);

    ArgumentCaptor<OperationContext> tableOperation =
        ArgumentCaptor.forClass(OperationContext.class);
    verify(authorizer, times(2))
        .authorize(any(SecurityContext.class), tableOperation.capture(), any());
    OperationContext table = tableOperation.getAllValues().get(1);
    assertEquals(Entity.TABLE, table.getResource());
    assertEquals(
        List.of(MetadataOperation.EDIT_ALL), table.getOperations((ResourceContextInterface) null));
    verify(authorizer, never()).authorizeRequests(any(), any(), any());
  }

  @Test
  void aDescriptionSuggestion_stillAsksForThePermissionTheFormNames() {
    TaskRepository repository = mock(TaskRepository.class, CALLS_REAL_METHODS);

    repository.checkPermissionsForResolveTask(
        authorizer, suggestion("Description"), false, securityContext);

    ArgumentCaptor<List<AuthRequest>> requests = ArgumentCaptor.forClass(List.class);
    verify(authorizer).authorizeRequests(any(), requests.capture(), any());
    assertEquals(
        List.of(MetadataOperation.EDIT_DESCRIPTION, MetadataOperation.EDIT_ALL),
        requests.getValue().stream()
            .map(
                request ->
                    request
                        .operationContext()
                        .getOperations((ResourceContextInterface) null)
                        .get(0))
            .toList());
  }

  private static TaskFormSchema formWithPermission(String permission) {
    return new TaskFormSchema()
        .withUiSchema(
            new UiSchema()
                .withAdditionalProperty(
                    "ui:handler", Map.of("type", "suggestion", "permission", permission)));
  }

  private static Task suggestion(String suggestionType) {
    return new Task()
        .withId(UUID.randomUUID())
        .withType(TaskEntityType.Suggestion)
        .withAbout(
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType(Entity.TABLE)
                .withFullyQualifiedName(TABLE_FQN))
        .withPayload(
            Map.of(
                "suggestionType",
                suggestionType,
                "fieldPath",
                suggestionType.equals("Description") ? "description" : "tableConstraints",
                "suggestedValue",
                "x"));
  }
}
