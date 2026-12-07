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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.tasks.BulkTaskOperation;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.feed.FormSchema;
import org.openmetadata.schema.entity.feed.TaskFormSchema;
import org.openmetadata.schema.entity.feed.UiSchema;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.BulkTaskOperationParams;
import org.openmetadata.schema.type.BulkTaskOperationResult;
import org.openmetadata.schema.type.BulkTaskOperationType;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.schema.type.TableConstraint.RelationshipType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * A suggestion task can propose a table constraint. Approving it needs EditAll on the table and adds
 * the constraint as the approver; rejecting it leaves the table as it was.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TaskTableConstraintSuggestionIT {
  private static final String TABLE_FIELDS = "tableConstraints,tags,description";

  @Test
  void approvingAsAnOwnerAddsThePrimaryKeyToTheTable(TestNamespace ns) {
    Table table = ownedTable(ns, "pk");
    Task task = suggest(ns, table, "pk", constraint(ConstraintType.PRIMARY_KEY, "id"), null);

    Task approved = apply(SdkClients.user3Client(), task);

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    List<TableConstraint> constraints = constraintsOf(table);
    assertEquals(1, constraints.size());
    assertEquals(ConstraintType.PRIMARY_KEY, constraints.get(0).getConstraintType());
    assertEquals(List.of("id"), constraints.get(0).getColumns());
  }

  @Test
  void approvingAForeignKeyToAnotherTablesColumnAddsItWithItsRelationshipType(TestNamespace ns) {
    Table orders = adminTable(ns, "orders");
    Table customers = adminTable(ns, "customers");
    String customerId = FullyQualifiedName.add(customers.getFullyQualifiedName(), "id");
    TableConstraint foreignKey =
        constraint(ConstraintType.FOREIGN_KEY, "id")
            .withReferredColumns(List.of(customerId))
            .withRelationshipType(RelationshipType.MANY_TO_ONE);
    Task task = suggest(ns, orders, "fk", foreignKey, null);

    Task approved = apply(SdkClients.adminClient(), task);

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    List<TableConstraint> constraints = constraintsOf(orders);
    assertEquals(1, constraints.size());
    assertEquals(ConstraintType.FOREIGN_KEY, constraints.get(0).getConstraintType());
    assertEquals(List.of("id"), constraints.get(0).getColumns());
    assertEquals(List.of(customerId), constraints.get(0).getReferredColumns());
    assertEquals(RelationshipType.MANY_TO_ONE, constraints.get(0).getRelationshipType());
  }

  @Test
  void approvingWithoutEditAllIsForbiddenAndLeavesTheTableAndTaskAsTheyWere(TestNamespace ns) {
    Table table = ownedTable(ns, "denied");
    Task task =
        suggest(
            ns,
            table,
            "denied",
            constraint(ConstraintType.UNIQUE, "name"),
            List.of(SharedEntities.get().USER2.getFullyQualifiedName()));

    ForbiddenException denied =
        assertThrows(ForbiddenException.class, () -> apply(SdkClients.user2Client(), task));

    assertTrue(denied.getMessage().contains("EditAll"), denied.getMessage());
    assertEquals(List.of(), constraintsOf(table));
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
  }

  @Test
  void approvingWhenAnEqualConstraintIsPresentLeavesOneConstraint(TestNamespace ns) {
    Table table = adminTable(ns, "equal");
    addConstraint(table, constraint(ConstraintType.UNIQUE, "name"));
    Task task = suggest(ns, table, "equal", constraint(ConstraintType.UNIQUE, "name"), null);

    Task approved = apply(SdkClients.adminClient(), task);

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    assertEquals(1, constraintsOf(table).size());
    assertEquals(ConstraintType.UNIQUE, constraintsOf(table).get(0).getConstraintType());
  }

  @Test
  void rejectingLeavesTheTableAsItWasAndTheRejectionIsListedByTableAndStatus(TestNamespace ns) {
    Table table = adminTable(ns, "reject");
    TableConstraint proposed = constraint(ConstraintType.PRIMARY_KEY, "id");
    Task task = suggest(ns, table, "reject", proposed, null);
    awaitWorkflowTask(task);
    addConstraint(table, constraint(ConstraintType.PRIMARY_KEY, "name"));

    Task rejected =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("id is not unique"));

    assertEquals(TaskEntityStatus.Rejected, rejected.getStatus());
    List<TableConstraint> kept = constraintsOf(table);
    assertEquals(1, kept.size());
    assertEquals(ConstraintType.PRIMARY_KEY, kept.get(0).getConstraintType());
    assertEquals(List.of("name"), kept.get(0).getColumns());
    ListParams params = new ListParams();
    params.addFilter("aboutEntity", table.getFullyQualifiedName());
    params.addFilter("type", "Suggestion");
    params.addFilter("status", "Rejected");
    List<Task> listed = SdkClients.adminClient().tasks().list(params).getData();
    assertEquals(1, listed.size());
    assertEquals(task.getId(), listed.get(0).getId());
    Map<?, ?> payload = JsonUtils.convertValue(listed.get(0).getPayload(), Map.class);
    assertEquals("TableConstraint", payload.get("suggestionType"));
    assertEquals(JsonUtils.pojoToJson(proposed), payload.get("suggestedValue"));
  }

  @Test
  void aSecondPrimaryKeyIsRefusedNamingTheExistingOneAndTheTaskStaysOpen(TestNamespace ns) {
    Table table = adminTable(ns, "second");
    addConstraint(table, constraint(ConstraintType.PRIMARY_KEY, "id"));
    Task task = suggest(ns, table, "second", constraint(ConstraintType.PRIMARY_KEY, "name"), null);

    InvalidRequestException refused =
        assertThrows(InvalidRequestException.class, () -> apply(SdkClients.adminClient(), task));

    assertTrue(
        refused
            .getMessage()
            .contains(
                "Table '"
                    + table.getFullyQualifiedName()
                    + "' already has a primary key on columns [id]; a table has one primary key"),
        refused.getMessage());
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
    assertEquals(1, constraintsOf(table).size());
    assertEquals(List.of("id"), constraintsOf(table).get(0).getColumns());
  }

  @Test
  void aSuggestionThatNamesNoValidConstraintIsRefusedWhenFiled(TestNamespace ns) {
    Table table = adminTable(ns, "invalid");
    String tableFqn = table.getFullyQualifiedName();

    assertEquals(
        "Table constraint type SORT_KEY cannot be suggested; use PRIMARY_KEY, UNIQUE or FOREIGN_KEY",
        fileRefused(
            ns, table, "sort", JsonUtils.pojoToJson(constraint(ConstraintType.SORT_KEY, "id"))));
    assertEquals(
        "Column 'missing' is not a column of table '" + tableFqn + "'",
        fileRefused(
            ns,
            table,
            "column",
            JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "missing"))));
    assertEquals(
        "Referred column '"
            + tableFqn
            + ".ghost' does not resolve to a column of an existing table",
        fileRefused(
            ns,
            table,
            "referred",
            JsonUtils.pojoToJson(
                constraint(ConstraintType.FOREIGN_KEY, "id")
                    .withReferredColumns(List.of(tableFqn + ".ghost")))));
    assertEquals(
        "Suggested value is not a table constraint: not a constraint",
        fileRefused(ns, table, "malformed", "not a constraint"));
  }

  @Test
  void listingBySuggestionTypeCountsAndPagesOnlyThoseTypes(TestNamespace ns) {
    Table table = adminTable(ns, "bytype");
    file(
        ns,
        table,
        "pk",
        payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "id"))),
        null);
    Task description =
        file(
            ns,
            table,
            "description",
            Map.of(
                "suggestionType", "Description",
                "fieldPath", "description",
                "suggestedValue", "Orders placed by customers"),
            null);
    Task tag =
        file(
            ns,
            table,
            "tag",
            Map.of(
                "suggestionType", "Tag",
                "fieldPath", "tags",
                "suggestedValue", "[{\"tagFQN\":\"PII.Sensitive\",\"source\":\"Classification\"}]"),
            null);

    ListParams params = suggestionsAbout(table, "Description,Tag").setLimit(1);
    ListResponse<Task> first = SdkClients.adminClient().tasks().list(params);
    assertEquals(2, first.getPaging().getTotal());
    assertEquals(1, first.getData().size());

    ListResponse<Task> second =
        SdkClients.adminClient().tasks().list(params.setAfter(first.getPaging().getAfter()));
    assertEquals(2, second.getPaging().getTotal());
    assertEquals(1, second.getData().size());
    assertEquals(
        Set.of(description.getId(), tag.getId()),
        Set.of(first.getData().get(0).getId(), second.getData().get(0).getId()));

    ListResponse<Task> all = SdkClients.adminClient().tasks().list(suggestionsAbout(table, null));
    assertEquals(3, all.getPaging().getTotal());
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient().tasks().list(suggestionsAbout(table, "Description,NotAType")));
  }

  private static ListParams suggestionsAbout(Table table, String suggestionType) {
    ListParams params = new ListParams();
    params.addFilter("aboutEntity", table.getFullyQualifiedName());
    params.addFilter("type", "Suggestion");
    if (suggestionType != null) {
      params.addFilter("suggestionType", suggestionType);
    }
    return params;
  }

  @Test
  void aDescriptionAndATagSuggestionStillApply(TestNamespace ns) {
    Table table = adminTable(ns, "others");
    Task description =
        file(
            ns,
            table,
            "description",
            Map.of(
                "suggestionType", "Description",
                "fieldPath", "description",
                "suggestedValue", "Orders placed by customers"),
            null);
    Task tag =
        file(
            ns,
            table,
            "tag",
            Map.of(
                "suggestionType", "Tag",
                "fieldPath", "tags",
                "suggestedValue",
                    "[{\"tagFQN\":\"PII.Sensitive\",\"source\":\"Classification\","
                        + "\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]"),
            null);

    assertEquals(
        TaskEntityStatus.Approved, apply(SdkClients.adminClient(), description).getStatus());
    assertEquals(TaskEntityStatus.Approved, apply(SdkClients.adminClient(), tag).getStatus());

    Table updated =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), TABLE_FIELDS);
    assertEquals("Orders placed by customers", updated.getDescription());
    assertEquals(
        List.of("PII.Sensitive"), updated.getTags().stream().map(t -> t.getTagFQN()).toList());
  }

  private static final String TYPE_CHANGE_REFUSED =
      "A resolution cannot change the suggestion type of a task to or from TableConstraint: "
          + "the task is '%s', the resolution says '%s'";

  @Test
  void aDescriptionSuggestionCannotBeResolvedIntoAConstraintByAnAssigneeWhoMayOnlyEditDescriptions(
      TestNamespace ns) {
    Table table = adminTable(ns, "switch");
    String before = descriptionOf(table);
    Task task =
        file(
            ns,
            table,
            "switch",
            Map.of(
                "suggestionType", "Description",
                "fieldPath", "description",
                "suggestedValue", "a description"),
            List.of(SharedEntities.get().USER2.getFullyQualifiedName()));
    awaitWorkflowTask(task);

    InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class,
            () ->
                resolve(
                    SdkClients.user2Client(),
                    task,
                    payload(JsonUtils.pojoToJson(constraint(ConstraintType.PRIMARY_KEY, "id")))));

    assertTrue(
        refused
            .getMessage()
            .contains(TYPE_CHANGE_REFUSED.formatted("Description", "TableConstraint")),
        refused.getMessage());
    assertEquals(List.of(), constraintsOf(table));
    assertEquals(before, descriptionOf(table));
    assertStillOpen(task);
  }

  @Test
  void aConstraintSuggestionCannotBeResolvedAsAnotherType(TestNamespace ns) {
    Table table = adminTable(ns, "asowner");
    Task task = suggest(ns, table, "asowner", constraint(ConstraintType.PRIMARY_KEY, "id"), null);
    awaitWorkflowTask(task);

    InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class,
            () -> resolve(SdkClients.adminClient(), task, Map.of("suggestionType", "Owner")));

    assertTrue(
        refused.getMessage().contains(TYPE_CHANGE_REFUSED.formatted("TableConstraint", "Owner")),
        refused.getMessage());
    assertEquals(List.of(), constraintsOf(table));
    assertStillOpen(task);
  }

  @Test
  void aDescriptionSuggestionResolvedWithATagPayloadStillAppliesTheTags(TestNamespace ns) {
    Table table = ownedTable(ns, "todescription");
    String before = descriptionOf(table);
    Task task =
        file(
            ns,
            table,
            "totag",
            Map.of(
                "suggestionType", "Description",
                "fieldPath", "description",
                "suggestedValue", "a description"),
            List.of(SharedEntities.get().USER3.getFullyQualifiedName()));
    awaitWorkflowTask(task);
    Map<String, Object> tagPayload = new LinkedHashMap<>();
    tagPayload.put("suggestionType", "Tag");
    tagPayload.put("fieldPath", "tags");
    tagPayload.put(
        "suggestedValue",
        "[{\"tagFQN\":\"PII.Sensitive\",\"source\":\"Classification\","
            + "\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]");

    Task resolved = resolve(SdkClients.user3Client(), task, tagPayload);

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    Table updated =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), TABLE_FIELDS);
    assertEquals(
        List.of("PII.Sensitive"), updated.getTags().stream().map(t -> t.getTagFQN()).toList());
    assertEquals(before, descriptionOf(table));
  }

  @Test
  void approvingIsRefusedWhileAnExistingForeignKeyReferstoADeletedTableAndTheTaskCanBeRejected(
      TestNamespace ns) {
    Table orders = adminTable(ns, "stuckorders");
    Table customers = adminTable(ns, "stuckcustomers");
    String customerId = FullyQualifiedName.add(customers.getFullyQualifiedName(), "id");
    addConstraint(
        orders,
        constraint(ConstraintType.FOREIGN_KEY, "id")
            .withReferredColumns(List.of(customerId))
            .withRelationshipType(RelationshipType.MANY_TO_ONE));
    SdkClients.adminClient()
        .tables()
        .delete(customers.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    Task task = suggest(ns, orders, "stuck", constraint(ConstraintType.UNIQUE, "name"), null);
    awaitWorkflowTask(task);

    InvalidRequestException refused =
        assertThrows(InvalidRequestException.class, () -> apply(SdkClients.adminClient(), task));

    assertTrue(
        refused.getMessage().contains("Table not found: " + customers.getFullyQualifiedName()),
        refused.getMessage());
    assertEquals(1, constraintsOf(orders).size());
    assertStillOpen(task);
    assertTrue(WorkflowHandler.getInstance().hasActiveRuntimeTask(task.getId()));

    Task rejected =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask().withResolutionType(TaskResolutionType.Rejected));

    assertEquals(TaskEntityStatus.Rejected, rejected.getStatus());
  }

  private static String descriptionOf(Table table) {
    return SdkClients.adminClient()
        .tables()
        .getByName(table.getFullyQualifiedName(), TABLE_FIELDS)
        .getDescription();
  }

  /**
   * A form that applies suggestions to a custom task, and lets a user who may only edit descriptions
   * resolve it, gives that user no way to add a table constraint. The form is bound to custom tasks
   * of the Review category, which no other test files, so it cannot change another test's task.
   */
  @Test
  void aCustomTaskCarryingAConstraintPayloadAddsNoConstraintForAUserWhoMayOnlyEditDescriptions(
      TestNamespace ns) {
    User editor = UserTestFactory.createUser(ns, "constraint_editor");
    OpenMetadataClient editorClient =
        SdkClients.createClient(editor.getName(), editor.getEmail(), new String[] {});
    String assignee = editor.getFullyQualifiedName();
    Table filed = adminTable(ns, "customfiled");
    Table switched = adminTable(ns, "customswitched");
    TaskFormSchema form = createSuggestionForm(ns);
    try {
      Task constraintTask =
          fileCustom(
              ns,
              filed,
              "filed",
              payload(JsonUtils.pojoToJson(constraint(ConstraintType.SORT_KEY, "id"))),
              assignee);
      Task descriptionTask =
          fileCustom(
              ns,
              switched,
              "switched",
              Map.of(
                  "suggestionType", "Description",
                  "fieldPath", "description",
                  "suggestedValue", "a description"),
              assignee);
      String filedUpdatedBy = updatedByOf(filed);
      String switchedUpdatedBy = updatedByOf(switched);

      Task approvedConstraint =
          editorClient
              .tasks()
              .resolve(
                  constraintTask.getId().toString(),
                  new ResolveTask().withResolutionType(TaskResolutionType.Approved));
      Task approvedSwitch =
          resolve(
              editorClient,
              descriptionTask,
              payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))));

      assertEquals(TaskEntityStatus.Approved, approvedConstraint.getStatus());
      assertEquals(
          TaskEntityStatus.Approved,
          SdkClients.adminClient().tasks().get(constraintTask.getId().toString()).getStatus());
      assertEquals(List.of(), constraintsOf(filed));
      assertEquals(filedUpdatedBy, updatedByOf(filed));
      assertEquals(TaskEntityStatus.Approved, approvedSwitch.getStatus());
      assertEquals(
          TaskEntityStatus.Approved,
          SdkClients.adminClient().tasks().get(descriptionTask.getId().toString()).getStatus());
      assertEquals(List.of(), constraintsOf(switched));
      assertEquals(switchedUpdatedBy, updatedByOf(switched));
    } finally {
      SdkClients.adminClient()
          .taskFormSchemas()
          .delete(form.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    }
  }

  /** A form is found by its task type and category, so two forms for one pair must not coexist. */
  private static final String REVIEW_FORMS = "suggestionReviewForms";

  private static final String EDIT_ALL_REQUIRED =
      "Principal: CatalogPrincipal{name='shared_user2'} operations [EditAll] not allowed";

  /**
   * A task form bound to the category of a constraint suggestion can narrow the right to resolve
   * the task. It cannot narrow the right to add a table constraint: that stays EditAll on the table
   * for each way of resolving. Another test also binds a form to suggestions of the Review
   * category, so the two hold {@link #REVIEW_FORMS} and never run together.
   */
  @Test
  @ResourceLock(REVIEW_FORMS)
  void aFormNamingEditDescriptionDoesNotLowerTheRightToApproveAConstraintSuggestion(
      TestNamespace ns) {
    String user2 = SharedEntities.get().USER2.getFullyQualifiedName();
    OpenMetadataClient user2Client = SdkClients.user2Client();
    Table table = ownedTable(ns, "formperm");
    Table applied = ownedTable(ns, "formpermapply");
    Table bulked = ownedTable(ns, "formpermbulk");
    TaskFormSchema form = createSuggestionFormFor(ns, TaskCategory.Review, "suggestion", null);
    try {
      Task resolved = fileConstraint(ns, TaskCategory.Review, table, "resolve", user2);
      Task viaApply = fileConstraint(ns, TaskCategory.Review, applied, "apply", user2);
      Task viaBulk = fileConstraint(ns, TaskCategory.Review, bulked, "bulk", user2);
      String updatedBy = updatedByOf(table);
      awaitWorkflowTask(resolved);
      awaitWorkflowTask(viaApply);
      awaitWorkflowTask(viaBulk);

      ForbiddenException resolveDenied =
          assertThrows(
              ForbiddenException.class,
              () ->
                  user2Client
                      .tasks()
                      .resolve(
                          resolved.getId().toString(),
                          new ResolveTask().withResolutionType(TaskResolutionType.Approved)));
      ForbiddenException applyDenied =
          assertThrows(ForbiddenException.class, () -> apply(user2Client, viaApply));
      BulkTaskOperationResult bulkResult = bulkApprove(user2Client, viaBulk);

      assertEquals(EDIT_ALL_REQUIRED, resolveDenied.getMessage());
      assertEquals(EDIT_ALL_REQUIRED, applyDenied.getMessage());
      assertEquals(0, bulkResult.getSuccessful());
      assertEquals(1, bulkResult.getFailed());
      assertEquals(EDIT_ALL_REQUIRED, bulkResult.getResults().get(0).getError());
      for (Task task : List.of(resolved, viaApply, viaBulk)) {
        assertStillOpen(task);
      }
      assertEquals(List.of(), constraintsOf(table));
      assertEquals(List.of(), constraintsOf(applied));
      assertEquals(List.of(), constraintsOf(bulked));
      assertEquals(updatedBy, updatedByOf(table));

      Task approved =
          SdkClients.user3Client()
              .tasks()
              .resolve(
                  resolved.getId().toString(),
                  new ResolveTask().withResolutionType(TaskResolutionType.Approved));

      assertEquals(TaskEntityStatus.Approved, approved.getStatus());
      List<TableConstraint> constraints = constraintsOf(table);
      assertEquals(1, constraints.size());
      assertEquals(ConstraintType.UNIQUE, constraints.get(0).getConstraintType());
      assertEquals(List.of("name"), constraints.get(0).getColumns());
      assertEquals("shared_user3", updatedByOf(table));
    } finally {
      deleteForm(form);
    }
  }

  /**
   * What approving a constraint suggestion does comes from the suggestion, not from a form bound to
   * its category: under a form that names another handler, no action, or an action that writes
   * another field, approving adds the constraint and nothing else, and rejecting writes nothing.
   * Each form has a category of its own that no other test files a suggestion under.
   */
  @Test
  void aFormNamingAnotherHandlerOrActionsChangesNothingApprovingAConstraintSuggestionDoes(
      TestNamespace ns) {
    Object noActions = List.of();
    Object patchesTheDescription =
        List.of(
            Map.of(
                "type",
                "patchEntityField",
                "entityField",
                "description",
                "value",
                "from the form"));
    Object[][] forms = {
      {TaskCategory.Approval, "approval", noActions},
      {TaskCategory.Incident, "suggestion", patchesTheDescription},
      {TaskCategory.Custom, "custom", List.of(Map.of("type", "setDescription"))}
    };
    for (Object[] bound : forms) {
      TaskCategory category = (TaskCategory) bound[0];
      Table approvedTable = ownedTable(ns, "approve" + category.value().toLowerCase());
      Table rejectedTable = ownedTable(ns, "reject" + category.value().toLowerCase());
      TaskFormSchema form = createSuggestionFormFor(ns, category, (String) bound[1], bound[2]);
      try {
        Task approving = fileConstraint(ns, category, approvedTable, "approve", null);
        Task rejecting = fileConstraint(ns, category, rejectedTable, "reject", null);
        awaitWorkflowTask(approving);
        awaitWorkflowTask(rejecting);
        String descriptionBefore = descriptionOf(approvedTable);

        Task approved =
            SdkClients.user3Client()
                .tasks()
                .resolve(
                    approving.getId().toString(),
                    new ResolveTask().withResolutionType(TaskResolutionType.Approved));
        Task rejected =
            SdkClients.user3Client()
                .tasks()
                .resolve(
                    rejecting.getId().toString(),
                    new ResolveTask().withResolutionType(TaskResolutionType.Rejected));

        assertEquals(TaskEntityStatus.Approved, approved.getStatus(), category.value());
        List<TableConstraint> constraints = constraintsOf(approvedTable);
        assertEquals(1, constraints.size(), category.value());
        assertEquals(ConstraintType.UNIQUE, constraints.get(0).getConstraintType());
        assertEquals(List.of("name"), constraints.get(0).getColumns());
        assertEquals(descriptionBefore, descriptionOf(approvedTable), category.value());
        assertEquals(TaskEntityStatus.Rejected, rejected.getStatus(), category.value());
        assertEquals(List.of(), constraintsOf(rejectedTable), category.value());
        assertEquals(descriptionBefore, descriptionOf(rejectedTable), category.value());
      } finally {
        deleteForm(form);
      }
    }
  }

  /**
   * A task of another type that carries a constraint payload keeps what its form says: the form's
   * action runs, and no constraint is added. The form is bound to custom tasks of the Incident
   * category, which no other test files.
   */
  @Test
  void aCustomTaskCarryingAConstraintPayloadStillRunsItsFormsActionsAndAddsNoConstraint(
      TestNamespace ns) {
    Table table = adminTable(ns, "customactions");
    TaskFormSchema form =
        createFormFor(
            ns,
            TaskEntityType.CustomTask,
            TaskCategory.Incident,
            List.of(
                Map.of(
                    "type",
                    "patchEntityField",
                    "entityField",
                    "description",
                    "value",
                    "from form")));
    try {
      Task task =
          SdkClients.adminClient()
              .tasks()
              .create(
                  new CreateTask()
                      .withName(ns.prefix("custom-actions"))
                      .withCategory(TaskCategory.Incident)
                      .withType(TaskEntityType.CustomTask)
                      .withAbout(String.format("<#E::table::%s>", table.getFullyQualifiedName()))
                      .withPayload(
                          payload(
                              JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name")))));

      Task approved =
          SdkClients.adminClient()
              .tasks()
              .resolve(
                  task.getId().toString(),
                  new ResolveTask().withResolutionType(TaskResolutionType.Approved));

      assertEquals(TaskEntityStatus.Approved, approved.getStatus());
      assertEquals("from form", descriptionOf(table));
      assertEquals(List.of(), constraintsOf(table));
    } finally {
      deleteForm(form);
    }
  }

  private static final String KEYS_REFUSED =
      "A table constraint suggestion carries only the keys of the suggestion payload (confidence, "
          + "currentValue, fieldPath, reasoning, source, suggestedValue, suggestionType); not allowed: ";

  @Test
  void aSuggestionNamingAChangeRequestIsRefusedWhenFiledAndNoTaskIsStored(TestNamespace ns) {
    Table table = ownedTable(ns, "crkey");

    assertEquals(
        KEYS_REFUSED + "changeRequestId",
        fileWithExtraKey(ns, table, "crkey", "changeRequestId", UUID.randomUUID().toString()));

    assertEquals(List.of(), tasksAbout(table));
    assertEquals(List.of(), constraintsOf(table));
  }

  @Test
  void aSuggestionCarryingTheKeyOfAFormActionIsRefusedWhenFiledAndNoTaskIsStored(TestNamespace ns) {
    Table table = ownedTable(ns, "ownerskey");
    List<Map<String, String>> newOwners =
        List.of(Map.of("id", SharedEntities.get().USER2.getId().toString(), "type", "user"));

    assertEquals(
        KEYS_REFUSED + "newOwners",
        fileWithExtraKey(ns, table, "ownerskey", "newOwners", newOwners));

    assertEquals(List.of(), tasksAbout(table));
  }

  @Test
  void aKeyThatDiffersFromADeclaredKeyOnlyInCaseIsRefused(TestNamespace ns) {
    Table table = ownedTable(ns, "casekey");

    assertEquals(
        KEYS_REFUSED + "SuggestedValue",
        fileWithExtraKey(ns, table, "casekey", "SuggestedValue", "x"));
    assertEquals(List.of(), tasksAbout(table));
  }

  @Test
  void aSuggestionCarryingEveryDeclaredKeyIsFiledAndApprovingAddsExactlyItsConstraint(
      TestNamespace ns) {
    Table table = ownedTable(ns, "allkeys");
    Map<String, Object> payload =
        payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name")));
    payload.put("currentValue", "[]");

    Task task =
        file(
            ns,
            table,
            "allkeys",
            payload,
            List.of(SharedEntities.get().USER3.getFullyQualifiedName()));

    assertEquals(
        List.of(
            "confidence",
            "currentValue",
            "fieldPath",
            "reasoning",
            "source",
            "suggestedValue",
            "suggestionType"),
        storedPayloadKeys(task));
    awaitWorkflowTask(task);
    Task approved = resolve(SdkClients.user3Client(), task, null);

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    List<TableConstraint> constraints = constraintsOf(table);
    assertEquals(1, constraints.size());
    assertEquals(ConstraintType.UNIQUE, constraints.get(0).getConstraintType());
    assertEquals(List.of("name"), constraints.get(0).getColumns());
    assertEquals(null, constraints.get(0).getReferredColumns());
    assertEquals("shared_user3", updatedByOf(table));
  }

  @Test
  void approvingWithANewValueAddsTheFiledConstraintAndTheCommentNamesIt(TestNamespace ns) {
    Table table = ownedTable(ns, "newvalue");
    Task task =
        file(
            ns,
            table,
            "newvalue",
            payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))),
            List.of(SharedEntities.get().USER3.getFullyQualifiedName()));
    awaitWorkflowTask(task);
    String otherConstraint = JsonUtils.pojoToJson(constraint(ConstraintType.PRIMARY_KEY, "id"));

    Task approved =
        SdkClients.user3Client()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue(otherConstraint));

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    List<TableConstraint> constraints = constraintsOf(table);
    assertEquals(1, constraints.size());
    assertEquals(ConstraintType.UNIQUE, constraints.get(0).getConstraintType());
    assertEquals(List.of("name"), constraints.get(0).getColumns());
    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
    assertEquals(otherConstraint, stored.getResolution().getNewValue());
    assertEquals(
        List.of("Added table constraint: UNIQUE on [name]"),
        stored.getComments().stream().map(comment -> comment.getMessage()).toList());
    assertEquals(
        List.of("shared_user3"),
        stored.getComments().stream().map(comment -> comment.getAuthor().getName()).toList());
  }

  @Test
  void approvingWithAnotherConstraintInThePayloadAddsItAndTheCommentNamesIt(TestNamespace ns) {
    Table table = ownedTable(ns, "otherconstraint");
    TableConstraint filed = constraint(ConstraintType.UNIQUE, "name");
    String primaryKey = JsonUtils.pojoToJson(constraint(ConstraintType.PRIMARY_KEY, "id"));
    Task task = suggest(ns, table, "otherconstraint", filed, null);
    awaitWorkflowTask(task);

    Task approved = resolve(SdkClients.adminClient(), task, Map.of("suggestedValue", primaryKey));

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    List<TableConstraint> constraints = constraintsOf(table);
    assertEquals(1, constraints.size());
    assertEquals(ConstraintType.PRIMARY_KEY, constraints.get(0).getConstraintType());
    assertEquals(List.of("id"), constraints.get(0).getColumns());
    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
    assertEquals(
        Map.of("suggestedValue", primaryKey),
        JsonUtils.getMap(stored.getResolution().getPayload()));
    assertEquals(
        JsonUtils.pojoToJson(filed), JsonUtils.getMap(stored.getPayload()).get("suggestedValue"));
    assertEquals(
        List.of("Added table constraint: PRIMARY_KEY on [id]"),
        stored.getComments().stream().map(comment -> comment.getMessage()).toList());
    assertEquals(
        List.of("admin"),
        stored.getComments().stream().map(comment -> comment.getAuthor().getName()).toList());
  }

  @Test
  void anApprovalWhoseApplyFailsLeavesNoCommentAndTheTaskOpen(TestNamespace ns) {
    Table table = ownedTable(ns, "applyfails");
    Tag tag = createTag(ns, "applyfails");
    table.setTags(List.of(tagLabelOf(tag)));
    table = SdkClients.adminClient().tables().update(table.getId().toString(), table);
    Task task = suggest(ns, table, "applyfails", constraint(ConstraintType.UNIQUE, "name"), null);
    awaitWorkflowTask(task);
    tag.setDisabled(true);
    SdkClients.adminClient().tags().update(tag.getId().toString(), tag);

    InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class, () -> resolve(SdkClients.adminClient(), task, null));

    assertEquals(
        "Tag label "
            + tag.getFullyQualifiedName()
            + " is disabled and can't be assigned to a data asset.",
        refused.getMessage());
    assertEquals(400, refused.getStatusCode());
    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
    assertEquals(TaskEntityStatus.Open, stored.getStatus());
    assertEquals(List.of(), stored.getComments() == null ? List.of() : stored.getComments());
    assertEquals(List.of(), constraintsOf(table));
  }

  @Test
  void aRejectionStoresNoCommentAndAddsNoConstraint(TestNamespace ns) {
    Table table = adminTable(ns, "rejectnocomment");
    Task task =
        suggest(ns, table, "rejectnocomment", constraint(ConstraintType.UNIQUE, "name"), null);
    awaitWorkflowTask(task);

    Task rejected =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("Not unique"));

    assertEquals(TaskEntityStatus.Rejected, rejected.getStatus());
    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
    assertEquals(TaskEntityStatus.Rejected, stored.getStatus());
    assertEquals(List.of(), stored.getComments() == null ? List.of() : stored.getComments());
    assertEquals(List.of(), constraintsOf(table));
  }

  @Test
  void approvingADescriptionUpdateWithAValueStoresItsCommentAndWritesTheValue(TestNamespace ns) {
    Table table = adminTable(ns, "descriptioncomment");
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("description-update-comment"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(String.format("<#E::table::%s>", table.getFullyQualifiedName()))
            .withPayload(
                new DescriptionUpdatePayload()
                    .withFieldPath("description")
                    .withCurrentDescription(table.getDescription())
                    .withNewDescription("A filed description"));
    Task task = SdkClients.adminClient().tasks().create(request);

    Task approved =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue("An edited description"));

    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
    assertEquals("An edited description", descriptionOf(table));
    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
    assertEquals(
        List.of("Resolved with description: An edited description"),
        stored.getComments().stream().map(comment -> comment.getMessage()).toList());
  }

  @Test
  void theKeysOfAnOpenSuggestionCannotChangeAfterItIsFiled(TestNamespace ns) {
    Table table = ownedTable(ns, "frozen");
    Task task =
        file(
            ns,
            table,
            "frozen",
            payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))),
            List.of(SharedEntities.get().USER3.getFullyQualifiedName()));
    awaitWorkflowTask(task);
    List<String> filed = storedPayloadKeys(task);

    assertEquals(
        KEYS_REFUSED + "changeRequestId",
        patchRefused(
            task,
            "[{\"op\":\"add\",\"path\":\"/payload/changeRequestId\",\"value\":\""
                + UUID.randomUUID()
                + "\"}]"));
    assertEquals(filed, storedPayloadKeys(task));
    assertEquals(
        KEYS_REFUSED + "newOwners",
        patchRefused(task, "[{\"op\":\"add\",\"path\":\"/payload/newOwners\",\"value\":[]}]"));
    assertEquals(filed, storedPayloadKeys(task));
    assertEquals(filed, storedPayloadKeys(task));
    assertStillOpen(task);

    patchAccepted(
        task, "[{\"op\":\"replace\",\"path\":\"/payload/reasoning\",\"value\":\"edited\"}]");
    assertEquals(
        "edited",
        JsonUtils.getMap(
                SdkClients.adminClient().tasks().get(task.getId().toString(), "*").getPayload())
            .get("reasoning"));
    assertStillOpen(task);
  }

  @Test
  void aResolutionThatAddsAKeyIsRefusedAndTheTaskStaysOpen(TestNamespace ns) {
    Table table = ownedTable(ns, "reskey");
    Task task =
        file(
            ns,
            table,
            "reskey",
            payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))),
            List.of(SharedEntities.get().USER3.getFullyQualifiedName()));
    awaitWorkflowTask(task);
    Map<String, Object> extra = Map.of("changeRequestId", UUID.randomUUID().toString());

    assertEquals(
        KEYS_REFUSED + "changeRequestId",
        assertThrows(
                InvalidRequestException.class, () -> resolve(SdkClients.user3Client(), task, extra))
            .getMessage());
    assertEquals(
        KEYS_REFUSED + "changeRequestId",
        assertThrows(
                InvalidRequestException.class,
                () ->
                    SdkClients.adminClient()
                        .tasks()
                        .resolve(
                            task.getId().toString(),
                            new ResolveTask()
                                .withResolutionType(TaskResolutionType.Rejected)
                                .withPayload(
                                    JsonUtils.convertValue(
                                        extra, org.openmetadata.schema.api.tasks.Payload.class))))
            .getMessage());

    assertEquals(List.of(), constraintsOf(table));
    assertStillOpen(task);
    assertEquals(
        List.of(),
        storedPayloadKeys(task).stream().filter(k -> k.equals("changeRequestId")).toList());
  }

  @Test
  void aSuggestionFiledByPutWithAKeyOutsideTheSchemaIsRefusedAndNoTaskIsStored(TestNamespace ns) {
    Table table = ownedTable(ns, "putkey");
    CreateTask put =
        new CreateTask()
            .withName(ns.prefix("constraint-putkey"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.Suggestion)
            .withAbout(String.format("<#E::table::%s>", table.getFullyQualifiedName()))
            .withPayload(
                withKey(
                    payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))),
                    "newOwners",
                    List.of()));

    assertEquals(
        KEYS_REFUSED + "newOwners",
        assertThrows(
                InvalidRequestException.class,
                () ->
                    SdkClients.adminClient()
                        .getHttpClient()
                        .execute(HttpMethod.PUT, "/v1/tasks", put, Task.class))
            .getMessage());

    assertEquals(List.of(), tasksAbout(table));
  }

  @Test
  void aPatchThatTurnsADescriptionSuggestionIntoAConstraintCannotAddAKey(TestNamespace ns) {
    Table table = ownedTable(ns, "typepatch");
    Task task =
        file(
            ns,
            table,
            "typepatch",
            Map.of(
                "suggestionType", "Description",
                "fieldPath", "description",
                "suggestedValue", "Orders placed by customers"),
            List.of(SharedEntities.get().USER3.getFullyQualifiedName()));
    awaitWorkflowTask(task);
    List<String> filed = storedPayloadKeys(task);

    assertEquals(
        KEYS_REFUSED + "newOwners",
        patchRefused(
            task,
            "[{\"op\":\"replace\",\"path\":\"/payload/suggestionType\",\"value\":\"TableConstraint\"},"
                + "{\"op\":\"replace\",\"path\":\"/payload/fieldPath\",\"value\":\"tableConstraints\"},"
                + "{\"op\":\"replace\",\"path\":\"/payload/suggestedValue\",\"value\":"
                + JsonUtils.pojoToJson(
                    JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name")))
                + "},{\"op\":\"add\",\"path\":\"/payload/newOwners\",\"value\":[]}]"));

    Map<String, Object> stored =
        JsonUtils.getMap(
            SdkClients.adminClient().tasks().get(task.getId().toString(), "*").getPayload());
    assertEquals("Description", stored.get("suggestionType"));
    assertEquals(filed, storedPayloadKeys(task));
    assertStillOpen(task);
  }

  @Test
  @ResourceLock(REVIEW_FORMS)
  void aVoteThatWouldWriteAKeyOutsideTheSchemaIsRefusedWhateverItDecidesAndTheTaskStaysOpen(
      TestNamespace ns) {
    String workflowName = "constraintVotes" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode workflow = createVotingWorkflow(workflowName);
    TaskFormSchema form = null;
    try {
      form = createVotingForm(ns, workflowName, "changeRequestId");
      Table table = ownedTable(ns, "votes");
      Task task = fileForVotes(ns, table, "votes");
      List<String> filed = storedPayloadKeys(task);

      assertEquals(
          KEYS_REFUSED + "changeRequestId",
          assertThrows(
                  InvalidRequestException.class,
                  () ->
                      vote(
                          SdkClients.user3Client(),
                          task,
                          TaskResolutionType.Rejected,
                          UUID.randomUUID().toString()))
              .getMessage());
      assertEquals(filed, storedPayloadKeys(task));
      assertStillOpen(task);

      assertEquals(
          TaskEntityStatus.Open,
          vote(SdkClients.user3Client(), task, TaskResolutionType.Rejected, null).getStatus());
      assertEquals(filed, storedPayloadKeys(task));
      assertStillOpen(task);
      assertEquals(List.of(), constraintsOf(table));

      Table approvedTable = ownedTable(ns, "votesapproved");
      Task approving = fileForVotes(ns, approvedTable, "votesapproved");
      vote(SdkClients.user3Client(), approving, TaskResolutionType.Approved, null);
      Task approved = vote(SdkClients.adminClient(), approving, TaskResolutionType.Approved, null);

      assertEquals(TaskEntityStatus.Approved, approved.getStatus());
      List<TableConstraint> constraints = constraintsOf(approvedTable);
      assertEquals(1, constraints.size());
      assertEquals(ConstraintType.UNIQUE, constraints.get(0).getConstraintType());
      assertEquals(List.of("name"), constraints.get(0).getColumns());
    } finally {
      if (form != null) {
        deleteForm(form);
      }
      deleteWorkflow(workflow);
    }
  }

  private static JsonNode createVotingWorkflow(String name) {
    ObjectNode workflow;
    try (InputStream in =
        TaskTableConstraintSuggestionIT.class.getResourceAsStream(
            "/json/data/governance/workflows/SuggestionTaskWorkflow.json")) {
      workflow =
          (ObjectNode) JsonUtils.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    workflow.put("name", name).put("displayName", name);
    workflow.remove("fullyQualifiedName");
    ObjectNode review = (ObjectNode) workflow.get("nodes").get(1).get("config");
    review.put("approvalThreshold", 2).put("rejectionThreshold", 2);
    return JsonUtils.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/governance/workflowDefinitions",
                JsonUtils.convertValue(workflow, Map.class),
                RequestOptions.builder().build()));
  }

  private static void deleteWorkflow(JsonNode workflow) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/governance/workflowDefinitions/"
                + workflow.get("id").asText()
                + "?hardDelete=true&recursive=true",
            null,
            RequestOptions.builder().build());
  }

  private static TaskFormSchema createVotingForm(
      TestNamespace ns, String workflowName, String valueField) {
    return SdkClients.adminClient()
        .taskFormSchemas()
        .create(
            new TaskFormSchema()
                .withId(UUID.randomUUID())
                .withName(ns.prefix("form-votes"))
                .withTaskType(TaskEntityType.Suggestion.value())
                .withTaskCategory(TaskCategory.Review.value())
                .withWorkflowDefinitionRef(workflowName)
                .withFormSchema(
                    new FormSchema()
                        .withAdditionalProperty("type", "object")
                        .withAdditionalProperty("properties", Map.of()))
                .withUiSchema(
                    new UiSchema()
                        .withAdditionalProperty(
                            "ui:handler",
                            Map.of(
                                "type",
                                "suggestion",
                                "permission",
                                "EditAll",
                                "valueField",
                                valueField))));
  }

  /** Files a constraint suggestion for the voting workflow, assigned to two users. */
  private static Task fileForVotes(TestNamespace ns, Table table, String label) {
    Task task =
        fileConstraintTo(
            ns,
            TaskCategory.Review,
            table,
            label,
            List.of(SharedEntities.get().USER3.getFullyQualifiedName(), "admin"));
    awaitWorkflowTask(task);
    return task;
  }

  private static Task vote(
      OpenMetadataClient client, Task task, TaskResolutionType type, String newValue) {
    ResolveTask request = new ResolveTask().withResolutionType(type).withComment("vote");
    if (newValue != null) {
      request.setNewValue(newValue);
    }
    return client.tasks().resolve(task.getId().toString(), request);
  }

  private static Map<String, Object> withKey(
      Map<String, Object> payload, String key, Object value) {
    payload.put(key, value);
    return payload;
  }

  private static String fileWithExtraKey(
      TestNamespace ns, Table table, String label, String key, Object value) {
    return assertThrows(
            InvalidRequestException.class,
            () ->
                file(
                    ns,
                    table,
                    label,
                    withKey(
                        payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))),
                        key,
                        value),
                    List.of(SharedEntities.get().USER3.getFullyQualifiedName())))
        .getMessage();
  }

  private static List<Task> tasksAbout(Table table) {
    ListParams params = new ListParams();
    params.addFilter("aboutEntity", table.getFullyQualifiedName());
    return SdkClients.adminClient().tasks().list(params).getData();
  }

  private static List<String> storedPayloadKeys(Task task) {
    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
    return JsonUtils.getMap(stored.getPayload()).keySet().stream().sorted().toList();
  }

  private static String patchRefused(Task task, String patch) {
    return assertThrows(InvalidRequestException.class, () -> patchTask(task, patch)).getMessage();
  }

  private static void patchAccepted(Task task, String patch) {
    patchTask(task, patch);
  }

  private static void patchTask(Task task, String patch) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tasks/" + task.getId(),
            patch,
            org.openmetadata.sdk.network.RequestOptions.builder()
                .header("Content-Type", "application/json-patch+json")
                .build());
  }

  private static Task fileConstraint(
      TestNamespace ns, TaskCategory category, Table table, String label, String assignee) {
    return fileConstraintTo(
        ns, category, table, label, assignee == null ? null : List.of(assignee));
  }

  private static Task fileConstraintTo(
      TestNamespace ns, TaskCategory category, Table table, String label, List<String> assignees) {
    return fileIn(
        ns,
        category,
        table,
        label,
        payload(JsonUtils.pojoToJson(constraint(ConstraintType.UNIQUE, "name"))),
        assignees);
  }

  private static TaskFormSchema createSuggestionFormFor(
      TestNamespace ns, TaskCategory category, String handler, Object approveActions) {
    return createFormFor(ns, TaskEntityType.Suggestion, category, handler, approveActions);
  }

  private static TaskFormSchema createFormFor(
      TestNamespace ns, TaskEntityType type, TaskCategory category, Object approveActions) {
    return createFormFor(ns, type, category, "custom", approveActions);
  }

  private static TaskFormSchema createFormFor(
      TestNamespace ns,
      TaskEntityType type,
      TaskCategory category,
      String handler,
      Object approveActions) {
    UiSchema ui =
        new UiSchema()
            .withAdditionalProperty(
                "ui:handler", Map.of("type", handler, "permission", "EditDescription"));
    if (approveActions != null) {
      ui.withAdditionalProperty(
          "ui:execution", Map.of("approve", Map.of("actions", approveActions)));
    }
    return SdkClients.adminClient()
        .taskFormSchemas()
        .create(
            new TaskFormSchema()
                .withId(UUID.randomUUID())
                .withName(ns.prefix("form-" + type.value() + "-" + category.value().toLowerCase()))
                .withTaskType(type.value())
                .withTaskCategory(category.value())
                .withFormSchema(
                    new FormSchema()
                        .withAdditionalProperty("type", "object")
                        .withAdditionalProperty("properties", Map.of()))
                .withUiSchema(ui));
  }

  private static void deleteForm(TaskFormSchema form) {
    SdkClients.adminClient()
        .taskFormSchemas()
        .delete(form.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
  }

  private static BulkTaskOperationResult bulkApprove(OpenMetadataClient client, Task task) {
    BulkTaskOperation operation =
        new BulkTaskOperation()
            .withTaskIds(List.of(task.getId().toString()))
            .withOperation(BulkTaskOperationType.Approve)
            .withParams(new BulkTaskOperationParams().withComment("approve"));
    return client
        .getHttpClient()
        .execute(HttpMethod.POST, "/v1/tasks/bulk", operation, BulkTaskOperationResult.class);
  }

  private static TaskFormSchema createSuggestionForm(TestNamespace ns) {
    return SdkClients.adminClient()
        .taskFormSchemas()
        .create(
            new TaskFormSchema()
                .withId(UUID.randomUUID())
                .withName(ns.prefix("suggestion-form"))
                .withTaskType(TaskEntityType.CustomTask.value())
                .withTaskCategory(TaskCategory.Review.value())
                .withFormSchema(
                    new FormSchema()
                        .withAdditionalProperty("type", "object")
                        .withAdditionalProperty("properties", Map.of()))
                .withUiSchema(
                    new UiSchema()
                        .withAdditionalProperty(
                            "ui:handler",
                            Map.of("type", "suggestion", "permission", "EditDescription"))));
  }

  private static Task fileCustom(
      TestNamespace ns, Table table, String label, Map<String, Object> payload, String assignee) {
    return SdkClients.adminClient()
        .tasks()
        .create(
            new CreateTask()
                .withName(ns.prefix("custom-" + label))
                .withCategory(TaskCategory.Review)
                .withType(TaskEntityType.CustomTask)
                .withAbout(String.format("<#E::table::%s>", table.getFullyQualifiedName()))
                .withPayload(payload)
                .withAssignees(List.of(assignee)));
  }

  private static String updatedByOf(Table table) {
    return SdkClients.adminClient()
        .tables()
        .getByName(table.getFullyQualifiedName(), TABLE_FIELDS)
        .getUpdatedBy();
  }

  private static void assertStillOpen(Task task) {
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
    assertTrue(WorkflowHandler.getInstance().hasActiveRuntimeTask(task.getId()));
  }

  private static Task resolve(OpenMetadataClient client, Task task, Map<String, Object> payload) {
    return client
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Approved)
                .withPayload(
                    JsonUtils.convertValue(
                        payload, org.openmetadata.schema.api.tasks.Payload.class)));
  }

  private static String fileRefused(
      TestNamespace ns, Table table, String label, String suggestedValue) {
    return assertThrows(
            InvalidRequestException.class,
            () -> file(ns, table, label, payload(suggestedValue), null))
        .getMessage();
  }

  private static Tag createTag(TestNamespace ns, String name) {
    Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION,
            SdkClients.adminClient()
                .classifications()
                .create(
                    new CreateClassification()
                        .withName(ns.shortPrefix("cls_" + name))
                        .withDescription("A classification a table is tagged with")));
    return SdkClients.adminClient()
        .tags()
        .create(
            new CreateTag()
                .withName(ns.shortPrefix("tag_" + name))
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("A tag a table is tagged with"));
  }

  private static TagLabel tagLabelOf(Tag tag) {
    return new TagLabel()
        .withTagFQN(tag.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static Table adminTable(TestNamespace ns, String label) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    return TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), label);
  }

  /** A table the shared third user owns, which gives that user EditAll on it. */
  private static Table ownedTable(TestNamespace ns, String label) {
    Table table = adminTable(ns, label);
    table.setOwners(List.of(SharedEntities.get().USER3_REF));
    return SdkClients.adminClient().tables().update(table.getId().toString(), table);
  }

  private static void addConstraint(Table table, TableConstraint constraint) {
    SdkClients.adminClient()
        .tables()
        .patch(
            table.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/tableConstraints\",\"value\":["
                    + JsonUtils.pojoToJson(constraint)
                    + "]}]"));
  }

  private static List<TableConstraint> constraintsOf(Table table) {
    Table stored =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), TABLE_FIELDS);
    return stored.getTableConstraints() == null ? List.of() : stored.getTableConstraints();
  }

  private static TableConstraint constraint(ConstraintType type, String... columns) {
    return new TableConstraint().withConstraintType(type).withColumns(List.of(columns));
  }

  private static Task suggest(
      TestNamespace ns,
      Table table,
      String label,
      TableConstraint constraint,
      List<String> assignees) {
    return file(ns, table, label, payload(JsonUtils.pojoToJson(constraint)), assignees);
  }

  private static Map<String, Object> payload(String suggestedValue) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("suggestionType", "TableConstraint");
    payload.put("fieldPath", "tableConstraints");
    payload.put("suggestedValue", suggestedValue);
    payload.put("source", "Agent");
    payload.put("confidence", 80.0);
    payload.put("reasoning", "The column is unique in the sampled rows");
    return payload;
  }

  private static Task file(
      TestNamespace ns,
      Table table,
      String label,
      Map<String, Object> payload,
      List<String> assignees) {
    return fileIn(ns, TaskCategory.MetadataUpdate, table, label, payload, assignees);
  }

  private static Task fileIn(
      TestNamespace ns,
      TaskCategory category,
      Table table,
      String label,
      Map<String, Object> payload,
      List<String> assignees) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("constraint-" + label))
            .withCategory(category)
            .withType(TaskEntityType.Suggestion)
            .withAbout(String.format("<#E::table::%s>", table.getFullyQualifiedName()))
            .withPayload(payload);
    if (assignees != null) {
      request.setAssignees(assignees);
    }
    return SdkClients.adminClient().tasks().create(request);
  }

  private static Task apply(OpenMetadataClient client, Task task) {
    awaitWorkflowTask(task);
    return client
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/tasks/" + task.getId() + "/suggestion/apply", null, Task.class);
  }

  private static void awaitWorkflowTask(Task task) {
    UUID taskId = task.getId();
    Awaitility.await("workflow task for " + taskId)
        .atMost(Duration.ofSeconds(20))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              Task stored =
                  SdkClients.adminClient()
                      .tasks()
                      .get(taskId.toString(), "status,workflowDefinitionId,workflowStageId");
              assertNotNull(stored.getWorkflowStageId());
              assertTrue(WorkflowHandler.getInstance().hasActiveRuntimeTask(taskId));
            });
  }
}
