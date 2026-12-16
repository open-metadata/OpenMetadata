/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.json.JsonPatch;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.feed.TaskFormSchema;
import org.openmetadata.schema.entity.feed.UiSchema;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.schema.type.TableConstraint.RelationshipType;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ApprovalDecisionService;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.TaskFormSchemaRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

class TableConstraintSuggestionTest {
  private static final String ORDERS = "svc.db.schema.orders";
  private static final String CUSTOMERS = "svc.db.schema.customers";
  private MockedStatic<Entity> entity;
  private MockedStatic<WorkflowTransaction> transaction;
  private Table orders;
  private TableRepository tableRepository;
  private TaskFormSchemaRepository formRepository;

  @BeforeEach
  void setUp() {
    orders = table("orders", ORDERS, "order_id", "customer_id", "email");
    Table customers = table("customers", CUSTOMERS, "id");
    tableRepository = mock(TableRepository.class);
    formRepository = mock(TaskFormSchemaRepository.class);
    transaction = mockStatic(WorkflowTransaction.class);
    transaction
        .when(() -> WorkflowTransaction.run(any()))
        .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
    entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenAnswer(i -> tableRepository);
    entity
        .when(() -> Entity.getEntityRepository(Entity.TASK_FORM_SCHEMA))
        .thenAnswer(i -> formRepository);
    // A resolution re-reads its task as committed; none is stored, so the request's copy stands.
    TaskRepository taskRepository = mock(TaskRepository.class);
    entity.when(() -> Entity.getEntityRepository(Entity.TASK)).thenAnswer(i -> taskRepository);
    entity
        .when(() -> Entity.getEntity(any(EntityReference.class), anyString(), any(Include.class)))
        .thenAnswer(invocation -> orders);
    entity
        .when(() -> Entity.getEntityByName(eq(Entity.TABLE), anyString(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              String fqn = invocation.getArgument(1);
              if (CUSTOMERS.equals(fqn)) {
                return customers;
              }
              throw EntityNotFoundException.byName(fqn);
            });
  }

  @AfterEach
  void tearDown() {
    entity.close();
    transaction.close();
  }

  @Test
  void aPrimaryKeyOnExistingColumns_isAccepted() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.PRIMARY_KEY, List.of("order_id")));

    assertDoesNotThrow(() -> TableConstraintSuggestion.require(task));
  }

  @Test
  void aForeignKeyToAnotherTablesColumn_isAccepted() {
    TableConstraint foreignKey =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
            .withReferredColumns(List.of(CUSTOMERS + ".id"))
            .withRelationshipType(RelationshipType.MANY_TO_ONE);

    assertDoesNotThrow(() -> TableConstraintSuggestion.require(task(Entity.TABLE, foreignKey)));
  }

  @Test
  void aTaskAboutAnotherEntityType_isRefused() {
    Task task = task(Entity.DASHBOARD, constraint(ConstraintType.UNIQUE, List.of("email")));

    BadRequestException e =
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task));

    assertEquals(
        "A table constraint suggestion must be about a table, not dashboard", e.getMessage());
  }

  @Test
  void aSuggestedValueThatIsNotAConstraint_isRefused() {
    Task task = taskWithValue("not json at all");

    BadRequestException e =
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task));

    assertEquals("Suggested value is not a table constraint: not json at all", e.getMessage());
  }

  @Test
  void aConstraintWithoutAType_isRefused() {
    Task task = taskWithValue("{\"columns\":[\"email\"]}");

    BadRequestException e =
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task));

    assertEquals(
        "Suggested value is not a table constraint: it has no constraintType", e.getMessage());
  }

  @Test
  void aColumnTheTableDoesNotHave_isRefused() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("missing")));

    BadRequestException e =
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task));

    assertEquals("Column 'missing' is not a column of table '" + ORDERS + "'", e.getMessage());
  }

  @Test
  void aReferredColumnThatResolvesToNothing_isRefused() {
    TableConstraint missingTable =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
            .withReferredColumns(List.of("svc.db.schema.ghosts.id"));
    TableConstraint missingColumn =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
            .withReferredColumns(List.of(CUSTOMERS + ".nope"));

    assertEquals(
        "Referred column 'svc.db.schema.ghosts.id' does not resolve to a column of an existing table",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.require(task(Entity.TABLE, missingTable)))
            .getMessage());
    assertEquals(
        "Referred column '"
            + CUSTOMERS
            + ".nope' does not resolve to a column of an existing table",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.require(task(Entity.TABLE, missingColumn)))
            .getMessage());
  }

  @Test
  void aSortKey_isRefused() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.SORT_KEY, List.of("order_id")));

    BadRequestException e =
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task));

    assertEquals(
        "Table constraint type SORT_KEY cannot be suggested; use PRIMARY_KEY, UNIQUE or FOREIGN_KEY",
        e.getMessage());
  }

  @Test
  void aFieldPathOtherThanTableConstraints_isRefused() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));
    @SuppressWarnings("unchecked")
    Map<String, Object> payload = (Map<String, Object>) task.getPayload();
    payload.put("fieldPath", "description");

    BadRequestException e =
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task));

    assertEquals(
        "Field path of a table constraint suggestion must be 'tableConstraints', not 'description'",
        e.getMessage());
  }

  @Test
  void aSecondPrimaryKey_isRefusedAtApprovalNamingTheExistingOne() {
    orders.setTableConstraints(
        List.of(constraint(ConstraintType.PRIMARY_KEY, List.of("order_id"))));
    Task task = task(Entity.TABLE, constraint(ConstraintType.PRIMARY_KEY, List.of("email")));

    BadRequestException e =
        assertThrows(
            BadRequestException.class,
            () -> TableConstraintSuggestion.requireToApply(task, null, null));

    assertEquals(
        "Table '"
            + ORDERS
            + "' already has a primary key on columns [order_id]; "
            + "a table has one primary key",
        e.getMessage());
  }

  @Test
  void anEqualConstraintAlreadyOnTheTable_addsNothing() {
    TableConstraint present = constraint(ConstraintType.PRIMARY_KEY, List.of("order_id"));
    orders.setTableConstraints(List.of(present));

    assertEquals(
        Optional.empty(),
        TableConstraintSuggestion.toAdd(
            orders, constraint(ConstraintType.PRIMARY_KEY, List.of("order_id"))));
  }

  @Test
  void aUniqueConstraintBesidesAPrimaryKey_isAdded() {
    orders.setTableConstraints(
        List.of(constraint(ConstraintType.PRIMARY_KEY, List.of("order_id"))));
    TableConstraint unique = constraint(ConstraintType.UNIQUE, List.of("email"));

    assertEquals(Optional.of(unique), TableConstraintSuggestion.toAdd(orders, unique));
  }

  @Test
  void applyingASuggestion_addsTheConstraintToTheTableAsTheApprover() throws Exception {
    EntityRepository<?> repository = mock(EntityRepository.class);
    TableConstraint foreignKey =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
            .withReferredColumns(List.of(CUSTOMERS + ".id"))
            .withRelationshipType(RelationshipType.MANY_TO_ONE);

    invokeApplySuggestion(task(Entity.TABLE, foreignKey), orders, repository, "approver");

    ArgumentCaptor<JsonPatch> patch = ArgumentCaptor.forClass(JsonPatch.class);
    verify(repository).patch(any(), eq(orders.getId()), eq("approver"), patch.capture(), any());
    String operations = patch.getValue().toJsonArray().toString();
    assertTrue(operations.contains("\"op\":\"add\""), operations);
    assertTrue(operations.contains("\"path\":\"/tableConstraints\""), operations);
    assertTrue(operations.contains("\"relationshipType\":\"MANY_TO_ONE\""), operations);
    assertTrue(operations.contains("\"referredColumns\":[\"" + CUSTOMERS + ".id\"]"), operations);
  }

  @Test
  void applyingASuggestionTheTableAlreadyHas_writesNothing() throws Exception {
    EntityRepository<?> repository = mock(EntityRepository.class);
    orders.setTableConstraints(
        new ArrayList<>(List.of(constraint(ConstraintType.UNIQUE, List.of("email")))));

    invokeApplySuggestion(
        task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))),
        orders,
        repository,
        "approver");

    verify(repository, never()).patch(any(), any(UUID.class), anyString(), any(), any());
    assertEquals(1, orders.getTableConstraints().size());
  }

  @Test
  void aForeignKeyOnTheSameColumnsReferringToAnotherColumn_isNotTheSuggestedOne() {
    TableConstraint present =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
            .withReferredColumns(List.of(CUSTOMERS + ".other"));
    orders.setTableConstraints(List.of(present));
    TableConstraint suggested =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
            .withReferredColumns(List.of(CUSTOMERS + ".id"));

    assertEquals(Optional.of(suggested), TableConstraintSuggestion.toAdd(orders, suggested));
  }

  @Test
  void aForeignKeyOfTwoColumnsWithOneReferredColumn_isRefused() {
    TableConstraint foreignKey =
        constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id", "order_id"))
            .withReferredColumns(List.of(CUSTOMERS + ".id"));

    assertEquals(
        "A foreign key needs one referred column for each of its 2 columns, not 1",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.require(task(Entity.TABLE, foreignKey)))
            .getMessage());
  }

  @Test
  void aForeignKeyWithNoReferredColumns_isRefused() {
    TableConstraint foreignKey = constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"));

    assertEquals(
        "A foreign key needs one referred column for each of its 1 columns, not 0",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.require(task(Entity.TABLE, foreignKey)))
            .getMessage());
  }

  @Test
  void aUniqueConstraintWithReferredColumns_isRefused() {
    TableConstraint unique =
        constraint(ConstraintType.UNIQUE, List.of("email"))
            .withReferredColumns(List.of(CUSTOMERS + ".id"));

    assertEquals(
        "Only a foreign key has referredColumns, not UNIQUE",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.require(task(Entity.TABLE, unique)))
            .getMessage());
  }

  @Test
  void aFailureWhileApplying_escapesWithItsCause() throws Exception {
    EntityRepository<?> repository = mock(EntityRepository.class);
    doThrow(new IllegalStateException("write failed"))
        .when(repository)
        .patch(any(), any(UUID.class), anyString(), any(), any());
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    java.lang.reflect.InvocationTargetException thrown =
        assertThrows(
            java.lang.reflect.InvocationTargetException.class,
            () -> invokeApplySuggestion(task, orders, repository, "approver"));

    assertEquals("write failed", thrown.getCause().getMessage());
  }

  @ParameterizedTest
  @EnumSource(
      value = TaskEntityType.class,
      names = {"CustomTask", "DescriptionUpdate"})
  void aTaskOfAnotherTypeCarryingAConstraintPayload_getsNoCheckNoWriteAndNoRethrow(
      TaskEntityType otherType) throws Exception {
    Task unchecked = taskWithValue("not json at all").withType(otherType);
    EntityRepository<?> repository = mock(EntityRepository.class);
    doThrow(new IllegalStateException("write failed"))
        .when(repository)
        .patch(any(), any(UUID.class), anyString(), any(), any());
    Task applied =
        task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))).withType(otherType);

    assertEquals(false, TableConstraintSuggestion.isTableConstraint(unchecked));
    assertDoesNotThrow(() -> TableConstraintSuggestion.require(unchecked));
    assertDoesNotThrow(() -> TableConstraintSuggestion.requireToApply(unchecked, null, null));
    assertDoesNotThrow(() -> invokeApplySuggestion(applied, orders, repository, "approver"));
    verify(repository, never()).patch(any(), any(UUID.class), anyString(), any(), any());

    Task suggestion = applied.withType(TaskEntityType.Suggestion);
    java.lang.reflect.InvocationTargetException thrown =
        assertThrows(
            java.lang.reflect.InvocationTargetException.class,
            () -> invokeApplySuggestion(suggestion, orders, repository, "approver"));
    assertEquals("write failed", thrown.getCause().getMessage());
  }

  private static final String KEYS_REFUSED =
      "A table constraint suggestion carries only the keys of the suggestion payload (confidence, "
          + "currentValue, fieldPath, reasoning, source, suggestedValue, suggestionType); not allowed: ";

  @ParameterizedTest
  @ValueSource(
      strings = {
        "changeRequestId",
        "newOwners",
        "feedback",
        "expirationDate",
        "lifecycleMove",
        "proposedChanges",
        "assignees",
        "SuggestedValue",
        "suggestedvalue",
        " suggestedValue"
      })
  void aKeyTheSuggestionPayloadDoesNotDeclare_isRefusedWhenFiledAndWhenApproved(String key) {
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));
    payloadOf(task).put(key, "x");

    assertEquals(
        KEYS_REFUSED + key,
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task))
            .getMessage());
    assertEquals(
        KEYS_REFUSED + key,
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.requireToApply(task, null, null))
            .getMessage());
  }

  @Test
  void everyKeyTheSuggestionPayloadDeclares_isAccepted() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));
    Map<String, Object> payload = payloadOf(task);
    payload.put("currentValue", "[]");
    payload.put("confidence", 80.0);
    payload.put("source", "Agent");
    payload.put("reasoning", "The column is unique in the sampled rows");

    assertEquals(7, payload.size());
    assertDoesNotThrow(() -> TableConstraintSuggestion.require(task));
    assertDoesNotThrow(() -> TableConstraintSuggestion.requireToApply(task, null, null));
  }

  @Test
  void severalUndeclaredKeys_areAllNamedInOrder() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));
    payloadOf(task).put("newOwners", "x");
    payloadOf(task).put("changeRequestId", "y");

    assertEquals(
        KEYS_REFUSED + "changeRequestId, newOwners",
        assertThrows(BadRequestException.class, () -> TableConstraintSuggestion.require(task))
            .getMessage());
  }

  @Test
  void aResolutionPayloadThatAddsAnUndeclaredKey_isRefusedForAConstraintSuggestionOnly() {
    Task constraintTask = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));
    Task descriptionTask = descriptionTask();
    Map<String, Object> resolution = Map.of("changeRequestId", "x");

    assertEquals(
        KEYS_REFUSED + "changeRequestId",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.requireNoNewKeys(constraintTask, resolution, null))
            .getMessage());
    assertDoesNotThrow(
        () ->
            TableConstraintSuggestion.requireNoNewKeys(
                constraintTask, Map.of("source", "User"), null));
    assertDoesNotThrow(
        () -> TableConstraintSuggestion.requireNoNewKeys(constraintTask, null, null));
    assertDoesNotThrow(
        () -> TableConstraintSuggestion.requireNoNewKeys(descriptionTask, resolution, null));
  }

  @ParameterizedTest
  @EnumSource(
      value = TaskResolutionType.class,
      names = {"Approved", "Rejected"})
  void aNewValueUnderAnUndeclaredValueField_isRefusedForEveryResolution(TaskResolutionType type) {
    boundTo(form(Map.of("type", "suggestion", "valueField", "changeRequestId"), Map.of()));
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    BadRequestException refused =
        assertThrows(
            BadRequestException.class, () -> resolve(task, type, UUID.randomUUID().toString()));

    assertEquals(KEYS_REFUSED + "changeRequestId", refused.getMessage());
  }

  @Test
  void aRejectionWithNoNewValueUnderAnUndeclaredValueField_passesTheKeyCheck() {
    boundTo(form(Map.of("type", "suggestion", "valueField", "changeRequestId"), Map.of()));
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    assertEquals(DECISION_REACHED, resolveToTheDecision(task, TaskResolutionType.Rejected, null));
  }

  @Test
  void aNewValueUnderADeclaredValueField_passesTheKeyCheck() {
    boundTo(form(Map.of("type", "suggestion", "valueField", "reasoning"), Map.of()));
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    assertEquals(DECISION_REACHED, resolveToTheDecision(task, TaskResolutionType.Rejected, "why"));
  }

  @Test
  void aStoredLifecycleMove_doesNotStopARejectionAndStopsApproval() {
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));
    payloadOf(task).put("lifecycleMove", "Archive");

    assertEquals(DECISION_REACHED, resolveToTheDecision(task, TaskResolutionType.Rejected, null));
    assertEquals(
        KEYS_REFUSED + "lifecycleMove",
        assertThrows(
                BadRequestException.class, () -> resolve(task, TaskResolutionType.Approved, null))
            .getMessage());
  }

  private static final String DECISION_REACHED = "the decision was recorded";

  private static void resolve(Task task, TaskResolutionType type, String newValue) {
    TaskWorkflowHandler.getInstance()
        .resolveTask(task, null, type, newValue, null, null, "approver");
  }

  /** Runs a resolution up to the point where it would record the resolver's decision. */
  private static String resolveToTheDecision(Task task, TaskResolutionType type, String newValue) {
    try (MockedStatic<ApprovalDecisionService> decisions =
        mockStatic(ApprovalDecisionService.class)) {
      decisions
          .when(() -> ApprovalDecisionService.recordForTask(any(), any(), any(), any(), any()))
          .thenThrow(new IllegalStateException(DECISION_REACHED));
      resolve(task, type, newValue);
      return "the resolution went on";
    } catch (IllegalStateException reached) {
      return reached.getMessage();
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> payloadOf(Task task) {
    return (Map<String, Object>) task.getPayload();
  }

  @Test
  void aResolutionCannotTurnADescriptionSuggestionIntoAConstraint() {
    Task description = descriptionTask();
    Map<String, Object> resolution =
        Map.of(
            "suggestionType",
            "TableConstraint",
            "fieldPath",
            "tableConstraints",
            "suggestedValue",
            JsonUtils.pojoToJson(constraint(ConstraintType.PRIMARY_KEY, List.of("order_id"))));

    assertEquals(
        "A resolution cannot change the suggestion type of a task to or from TableConstraint: "
            + "the task is 'Description', the resolution says 'TableConstraint'",
        assertThrows(
                BadRequestException.class,
                () -> TableConstraintSuggestion.requireSameSuggestionType(description, resolution))
            .getMessage());
  }

  @Test
  void aResolutionCannotTurnAConstraintSuggestionIntoAnotherType() {
    Task constraintTask = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    assertEquals(
        "A resolution cannot change the suggestion type of a task to or from TableConstraint: "
            + "the task is 'TableConstraint', the resolution says 'Owner'",
        assertThrows(
                BadRequestException.class,
                () ->
                    TableConstraintSuggestion.requireSameSuggestionType(
                        constraintTask, Map.of("suggestionType", "Owner")))
            .getMessage());
  }

  @Test
  void aResolutionBetweenOtherTypesOrOfTheSameType_isNotRefusedHere() {
    Task constraintTask = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    assertDoesNotThrow(
        () ->
            TableConstraintSuggestion.requireSameSuggestionType(
                descriptionTask(), Map.of("suggestionType", "Tag")));
    assertDoesNotThrow(
        () ->
            TableConstraintSuggestion.requireSameSuggestionType(
                constraintTask, Map.of("suggestionType", "TableConstraint")));
    assertDoesNotThrow(
        () -> TableConstraintSuggestion.requireSameSuggestionType(constraintTask, null));
    assertDoesNotThrow(
        () ->
            TableConstraintSuggestion.requireSameSuggestionType(
                constraintTask, Map.of("reasoning", "no type given")));
    assertEquals(
        "A resolution cannot change the suggestion type of a task to or from TableConstraint: "
            + "the task is 'Description', the resolution says 'TableConstraint'",
        assertThrows(
                BadRequestException.class,
                () ->
                    TableConstraintSuggestion.requireSameSuggestionType(
                        descriptionTask(), Map.of("suggestionType", "TableConstraint")))
            .getMessage());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "tableconstraint",
        "Tableconstraint",
        "TABLECONSTRAINT",
        " TableConstraint",
        "TableConstraint "
      })
  void aResolutionNamingTheTypeWithAnotherCaseOrSpacing_isRefused(String spelling) {
    Task constraintTask = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    assertEquals(
        "A resolution cannot change the suggestion type of a task to or from TableConstraint: "
            + "the task is 'TableConstraint', the resolution says '"
            + spelling
            + "'",
        assertThrows(
                BadRequestException.class,
                () ->
                    TableConstraintSuggestion.requireSameSuggestionType(
                        constraintTask, Map.of("suggestionType", spelling)))
            .getMessage());
  }

  @Test
  void approving_runsTheTableRepositoryValidationOnTheConstraintsWithTheNewOneAdded() {
    TableConstraint present = constraint(ConstraintType.UNIQUE, List.of("order_id"));
    orders.setTableConstraints(List.of(present));
    TableConstraint suggested = constraint(ConstraintType.UNIQUE, List.of("email"));

    TableConstraintSuggestion.requireToApply(task(Entity.TABLE, suggested), null, null);

    ArgumentCaptor<Table> validated = ArgumentCaptor.forClass(Table.class);
    verify(tableRepository).validateTableConstraints(validated.capture(), eq(Set.of()));
    assertEquals(List.of(present, suggested), validated.getValue().getTableConstraints());
  }

  @Test
  void aTableRepositoryRefusalOfTheConstraints_refusesApproving() {
    doThrow(new IllegalArgumentException("Table not found: " + CUSTOMERS))
        .when(tableRepository)
        .validateTableConstraints(any(Table.class), any());
    Task task = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email")));

    assertEquals(
        "Table not found: " + CUSTOMERS,
        assertThrows(
                IllegalArgumentException.class,
                () -> TableConstraintSuggestion.requireToApply(task, null, null))
            .getMessage());
  }

  @Test
  void approvingAnEqualConstraint_doesNotValidateTheTable() {
    orders.setTableConstraints(List.of(constraint(ConstraintType.UNIQUE, List.of("email"))));
    doThrow(new IllegalArgumentException("Table not found: " + CUSTOMERS))
        .when(tableRepository)
        .validateTableConstraints(any(Table.class), any());

    TableConstraintSuggestion.requireToApply(
        task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))), null, null);

    verify(tableRepository, never()).validateTableConstraints(any(Table.class), any());
    Task notThereYet = task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("order_id")));
    assertEquals(
        "Table not found: " + CUSTOMERS,
        assertThrows(
                IllegalArgumentException.class,
                () -> TableConstraintSuggestion.requireToApply(notThereYet, null, null))
            .getMessage());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "approval handler with no approve actions",
        "suggestion handler with the approve action setDescription",
        "suggestion handler with the approve action patchEntityField",
        "custom handler with the approve action replaceOwners"
      })
  void approving_underAnyForm_addsTheConstraintAndMakesNoOtherChange(String formName)
      throws Exception {
    boundTo(formName);
    EntityRepository<?> repository = tableRepository;
    TableConstraint unique = constraint(ConstraintType.UNIQUE, List.of("email"));
    Task approved = task(Entity.TABLE, unique);
    payloadOf(approved)
        .put(
            "newOwners",
            List.of(
                Map.of("id", UUID.randomUUID().toString(), "type", "user", "name", "newcomer")));

    invokeApplyEntityChanges(approved, true, repository);

    ArgumentCaptor<JsonPatch> patch = ArgumentCaptor.forClass(JsonPatch.class);
    verify(repository, times(1))
        .patch(any(), eq(orders.getId()), eq("approver"), patch.capture(), any());
    assertEquals(
        "[{\"op\":\"add\",\"path\":\"/tableConstraints\",\"value\":[{\"constraintType\":\"UNIQUE\","
            + "\"columns\":[\"email\"]}]}]",
        patch.getValue().toJsonArray().toString());
    assertEquals(null, orders.getDescription());
    assertEquals(null, orders.getOwners());
  }

  @Test
  void approving_withTheDefaultForm_addsTheSameConstraint() throws Exception {
    EntityRepository<?> repository = tableRepository;

    invokeApplyEntityChanges(
        task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))), true, repository);

    verify(repository, times(1))
        .patch(any(), eq(orders.getId()), eq("approver"), any(JsonPatch.class), any());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "approval handler with no approve actions",
        "suggestion handler with the approve action setDescription"
      })
  void rejecting_underAnyForm_writesNothing(String formName) throws Exception {
    boundTo(formName);
    EntityRepository<?> repository = tableRepository;

    invokeApplyEntityChanges(
        task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))), false, repository);

    verify(repository, never()).patch(any(), any(UUID.class), anyString(), any(), any());
  }

  @Test
  void rejecting_underAFormWhoseRejectActionAppliesTheSuggestion_writesNothing() throws Exception {
    when(formRepository.resolve(anyString(), any(), any()))
        .thenReturn(
            Optional.of(
                form(
                    Map.of("type", "suggestion"),
                    Map.of(
                        "reject", Map.of("actions", List.of(Map.of("type", "applySuggestion")))))));
    EntityRepository<?> repository = tableRepository;

    invokeApplyEntityChanges(
        task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))), false, repository);

    verify(repository, never()).patch(any(), any(UUID.class), anyString(), any(), any());
  }

  @Test
  void aFailureWhileApprovingUnderAnyForm_escapesSoTheTaskStaysOpen() throws Exception {
    boundTo("approval handler with no approve actions");
    doThrow(new IllegalStateException("write failed"))
        .when(tableRepository)
        .patch(any(), any(UUID.class), anyString(), any(), any());

    java.lang.reflect.InvocationTargetException thrown =
        assertThrows(
            java.lang.reflect.InvocationTargetException.class,
            () ->
                invokeApplyEntityChanges(
                    task(Entity.TABLE, constraint(ConstraintType.UNIQUE, List.of("email"))),
                    true,
                    tableRepository));

    assertEquals("write failed", thrown.getCause().getMessage());
  }

  @Test
  void aDescriptionSuggestionUnderTheDefaultForm_isStillAppliedByTheSameCall() throws Exception {
    ArgumentCaptor<JsonPatch> patch = ArgumentCaptor.forClass(JsonPatch.class);

    invokeApplyEntityChanges(descriptionTask(), true, tableRepository);

    verify(tableRepository, times(1))
        .patch(any(), eq(orders.getId()), eq("approver"), patch.capture(), any());
    assertTrue(patch.getValue().toJsonArray().toString().contains("/description"));
  }

  private void boundTo(TaskFormSchema form) {
    when(formRepository.resolve(anyString(), any(), any())).thenReturn(Optional.of(form));
  }

  private void boundTo(String formName) {
    TaskFormSchema form =
        switch (formName) {
          case "approval handler with no approve actions" -> form(
              Map.of("type", "approval"), Map.of("approve", Map.of("actions", List.of())));
          case "suggestion handler with the approve action setDescription" -> form(
              Map.of("type", "suggestion"),
              Map.of("approve", Map.of("actions", List.of(Map.of("type", "setDescription")))));
          case "suggestion handler with the approve action patchEntityField" -> form(
              Map.of("type", "suggestion"),
              Map.of(
                  "approve",
                  Map.of(
                      "actions",
                      List.of(
                          Map.of(
                              "type",
                              "patchEntityField",
                              "entityField",
                              "description",
                              "value",
                              "patched by the form")))));
          default -> form(
              Map.of("type", "custom"),
              Map.of("approve", Map.of("actions", List.of(Map.of("type", "replaceOwners")))));
        };
    when(formRepository.resolve(anyString(), any(), any())).thenReturn(Optional.of(form));
  }

  private static TaskFormSchema form(Map<String, Object> handler, Map<String, Object> execution) {
    return new TaskFormSchema()
        .withUiSchema(
            new UiSchema()
                .withAdditionalProperty("ui:handler", handler)
                .withAdditionalProperty("ui:execution", execution));
  }

  private static void invokeApplyEntityChanges(
      Task task, boolean approved, EntityRepository<?> repository) throws Exception {
    Method applyEntityChanges =
        TaskWorkflowHandler.class.getDeclaredMethod(
            "applyEntityChanges",
            Task.class,
            boolean.class,
            String.class,
            Object.class,
            String.class);
    applyEntityChanges.setAccessible(true);
    applyEntityChanges.invoke(
        TaskWorkflowHandler.getInstance(), task, approved, null, null, "approver");
  }

  private Task descriptionTask() {
    Map<String, Object> payload = new java.util.LinkedHashMap<>();
    payload.put("suggestionType", "Description");
    payload.put("fieldPath", "description");
    payload.put("suggestedValue", "a description");
    return new Task()
        .withId(UUID.randomUUID())
        .withType(TaskEntityType.Suggestion)
        .withAbout(
            new EntityReference()
                .withId(orders.getId())
                .withType(Entity.TABLE)
                .withFullyQualifiedName(ORDERS))
        .withPayload(payload);
  }

  private static void invokeApplySuggestion(
      Task task, Table table, EntityRepository<?> repository, String user) throws Exception {
    Method applySuggestion =
        TaskWorkflowHandler.class.getDeclaredMethod(
            "applySuggestion",
            Task.class,
            Object.class,
            EntityInterface.class,
            EntityRepository.class,
            String.class);
    applySuggestion.setAccessible(true);
    applySuggestion.invoke(
        TaskWorkflowHandler.getInstance(), task, task.getPayload(), table, repository, user);
  }

  private static final String FILED = "{\"constraintType\":\"UNIQUE\",\"columns\":[\"email\"]}";
  private static final String OTHER =
      "{\"constraintType\":\"PRIMARY_KEY\",\"columns\":[\"order_id\"]}";

  @Test
  void anApprovalWithANewValue_namesTheFiledConstraintNotTheNewValue() {
    Task task = taskWithValue(FILED);

    assertEquals(
        Optional.of("Added table constraint: UNIQUE on [email]"),
        TaskWorkflowHandler.resolutionComment(task, true, null, OTHER));
  }

  @Test
  void anApprovalWhosePayloadCarriesAnotherConstraint_namesThatConstraint() {
    assertEquals(
        Optional.of("Added table constraint: PRIMARY_KEY on [order_id]"),
        TaskWorkflowHandler.resolutionComment(
            taskWithValue(FILED), true, Map.of("suggestedValue", OTHER), null));
  }

  @Test
  void anApprovalWithoutANewValue_namesTheFiledConstraint() {
    Task task = taskWithValue(FILED);

    assertEquals(
        Optional.of("Added table constraint: UNIQUE on [email]"),
        TaskWorkflowHandler.resolutionComment(task, true, null, null));
  }

  @Test
  void anApprovalOfAForeignKey_namesItsReferredColumns() {
    Task task =
        task(
            Entity.TABLE,
            constraint(ConstraintType.FOREIGN_KEY, List.of("customer_id"))
                .withReferredColumns(List.of(CUSTOMERS + ".id")));

    assertEquals(
        Optional.of(
            "Added table constraint: FOREIGN_KEY on [customer_id] referring to [svc.db.schema.customers.id]"),
        TaskWorkflowHandler.resolutionComment(task, true, null, null));
  }

  @Test
  void anApprovalOfAConstraintTheTableHas_saysSo() {
    orders.setTableConstraints(List.of(constraint(ConstraintType.UNIQUE, List.of("email"))));

    assertEquals(
        Optional.of("Table already has constraint: UNIQUE on [email]"),
        TaskWorkflowHandler.resolutionComment(taskWithValue(FILED), true, null, null));
  }

  @Test
  void aRejectionWithANewValue_leavesNoComment() {
    assertEquals(
        Optional.empty(),
        TaskWorkflowHandler.resolutionComment(taskWithValue(FILED), false, null, OTHER));
  }

  @Test
  void aDescriptionSuggestionsComment_keepsItsText() {
    Task description =
        new Task()
            .withId(UUID.randomUUID())
            .withType(TaskEntityType.Suggestion)
            .withPayload(
                Map.of(
                    "suggestionType",
                    "Description",
                    "fieldPath",
                    "description",
                    "suggestedValue",
                    "The filed text"));

    assertEquals(
        Optional.of("Resolved with value: The approver's text"),
        TaskWorkflowHandler.resolutionComment(description, true, null, "The approver's text"));
    assertEquals(
        Optional.empty(),
        TaskWorkflowHandler.resolutionComment(description, true, null, "The filed text"));
  }

  private static Table table(String name, String fqn, String... columns) {
    List<Column> columnList = new ArrayList<>();
    for (String column : columns) {
      columnList.add(new Column().withName(column));
    }
    return new Table()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(fqn)
        .withColumns(columnList);
  }

  private static TableConstraint constraint(ConstraintType type, List<String> columns) {
    return new TableConstraint().withConstraintType(type).withColumns(columns);
  }

  private Task task(String aboutType, TableConstraint constraint) {
    return taskWithValue(aboutType, JsonUtils.pojoToJson(constraint));
  }

  private Task taskWithValue(String value) {
    return taskWithValue(Entity.TABLE, value);
  }

  private Task taskWithValue(String aboutType, String value) {
    Map<String, Object> payload = new java.util.LinkedHashMap<>();
    payload.put("suggestionType", "TableConstraint");
    payload.put("fieldPath", "tableConstraints");
    payload.put("suggestedValue", value);
    return new Task()
        .withId(UUID.randomUUID())
        .withType(TaskEntityType.Suggestion)
        .withAbout(
            new EntityReference()
                .withId(orders.getId())
                .withType(aboutType)
                .withFullyQualifiedName(ORDERS))
        .withPayload(payload);
  }
}
