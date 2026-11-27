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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import jakarta.json.JsonPatch;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.schema.type.TableConstraint.RelationshipType;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;

class TableConstraintSuggestionTest {
  private static final String ORDERS = "svc.db.schema.orders";
  private static final String CUSTOMERS = "svc.db.schema.customers";
  private MockedStatic<Entity> entity;
  private Table orders;

  @BeforeEach
  void setUp() {
    orders = table("orders", ORDERS, "order_id", "customer_id", "email");
    Table customers = table("customers", CUSTOMERS, "id");
    entity = mockStatic(Entity.class);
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
    verify(repository)
        .patch(any(), eq(orders.getId()), eq("approver"), patch.capture(), any(), (String) any());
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

    verify(repository, never())
        .patch(any(), any(UUID.class), anyString(), any(), any(), (String) any());
    assertEquals(1, orders.getTableConstraints().size());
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
