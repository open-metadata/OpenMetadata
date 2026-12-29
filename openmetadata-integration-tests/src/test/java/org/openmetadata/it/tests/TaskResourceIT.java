/*
 *  Copyright 2024 Collate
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

import static org.junit.jupiter.api.Assertions.*;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.ContainerServiceTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTopic;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.tasks.BulkTaskOperation;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.Payload;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.tasks.TaskCount;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.FormSchema;
import org.openmetadata.schema.entity.feed.TaskFormSchema;
import org.openmetadata.schema.entity.feed.UiSchema;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.APIRequestMethod;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.BulkTaskOperationParams;
import org.openmetadata.schema.type.BulkTaskOperationResult;
import org.openmetadata.schema.type.BulkTaskOperationResultItem;
import org.openmetadata.schema.type.BulkTaskOperationType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.DataAccessPermission;
import org.openmetadata.schema.type.DataAccessRequestPayload;
import org.openmetadata.schema.type.DataAccessType;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskPriority;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.TierUpdatePayload;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * Integration tests for Task entity operations.
 *
 * <p>Tests the new Task entity system that provides first-class task management for governance
 * workflows including approvals, metadata updates, and suggestions.
 */
@Execution(ExecutionMode.CONCURRENT)
public class TaskResourceIT extends BaseEntityIT<Task, CreateTask> {

  // A form binds to every task of its type and category on the server. These tests bind theirs to
  // custom tasks of the MetadataUpdate category, which no other test files and no workflow creates;
  // the lock keeps them from installing two forms on that pair at once.
  private static final TaskCategory OWN_FORM_CATEGORY = TaskCategory.MetadataUpdate;
  private static final String OWN_FORM_LOCK = "task-form-schema-custom-task-metadata-update";
  private static final String SORT_ORDER_ASC = "asc";

  private static final String REQUESTED_DESCRIPTION = "Description requested by the creator";

  static String entityLink(String entityType, String entityFqn) {
    return String.format("<#E::%s::%s>", entityType, entityFqn);
  }

  public TaskResourceIT() {
    supportsEntityStatus = false;
    supportsRestore = false;
    supportsFollowers = false;
    supportsTags = true;
    supportsDomains = false;
    supportsDataProducts = false;
    supportsSoftDelete = true;
    supportsPatch = true;
    supportsOwners = false;
    supportsSearchIndex = true;
    supportsVersionHistory = false;
    supportsGetByVersion = false;
  }

  @Override
  @org.junit.jupiter.api.Disabled(
      "Tasks allow duplicate names - multiple tasks can have the same name")
  public void post_duplicateEntity_409(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled(
      "Tasks allow duplicate names - multiple tasks can have the same name")
  public void post_entityAlreadyExists_409_conflict(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task entity does not support restore operation")
  public void test_sdkOnlyAsyncOperations(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task FQN uses sequential ID format (TASK-00001)")
  public void post_entityWithDots_200(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task entity version increments differently on delete")
  public void get_deletedVersion(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task search index may have timing issues in parallel tests")
  public void checkIndexCreated(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task search index may have timing issues in parallel tests")
  public void checkCreatedEntity(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task search index may have timing issues in parallel tests")
  public void checkDeletedEntity(TestNamespace ns) {}

  @Override
  @org.junit.jupiter.api.Disabled("Task search index may have timing issues in parallel tests")
  public void updateDescriptionAndCheckInSearch(TestNamespace ns) {}

  @Override
  protected CreateTask createMinimalRequest(TestNamespace ns) {
    return new CreateTask()
        .withName(ns.prefix("task"))
        .withDescription("Test task created by integration test")
        .withCategory(TaskCategory.Approval)
        .withType(TaskEntityType.GlossaryApproval);
  }

  @Override
  protected CreateTask createRequest(String name, TestNamespace ns) {
    return new CreateTask()
        .withName(name)
        .withDescription("Test task")
        .withCategory(TaskCategory.Approval)
        .withType(TaskEntityType.GlossaryApproval);
  }

  @Override
  protected Task createEntity(CreateTask createRequest) {
    return SdkClients.adminClient().tasks().create(createRequest);
  }

  @Override
  protected Task getEntity(String id) {
    return SdkClients.adminClient().tasks().get(id);
  }

  @Override
  protected Task getEntityByName(String fqn) {
    return SdkClients.adminClient().tasks().getByName(fqn);
  }

  @Override
  protected Task patchEntity(String id, Task entity) {
    return SdkClients.adminClient().tasks().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().tasks().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().tasks().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    SdkClients.adminClient()
        .tasks()
        .delete(id, java.util.Map.of("hardDelete", "true", "recursive", "true"));
  }

  @Override
  protected String getEntityType() {
    return "task";
  }

  @Override
  protected ListResponse<Task> listEntities(ListParams params) {
    return SdkClients.adminClient().tasks().list(params);
  }

  @Override
  protected Task getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().tasks().get(id, fields);
  }

  @Override
  protected Task getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().tasks().getByName(fqn, fields);
  }

  @Override
  protected Task getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().tasks().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().tasks().getVersionList(id);
  }

  @Override
  protected Task getVersion(UUID id, Double version) {
    return SdkClients.adminClient().tasks().getVersion(id.toString(), version);
  }

  @Override
  protected void validateCreatedEntity(Task created, CreateTask request) {
    assertEquals(request.getName(), created.getName());
    assertEquals(request.getDescription(), created.getDescription());
    assertEquals(request.getCategory(), created.getCategory());
    assertEquals(request.getType(), created.getType());
    assertEquals(TaskEntityStatus.Open, created.getStatus());
    assertNotNull(created.getTaskId());
    assertTrue(created.getTaskId().startsWith("TASK-"));
  }

  // ==================== Task-Specific Tests ====================

  @Test
  void testCreateTaskAboutDotNotationColumnIsRejected(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());
    String tableFqn = table.getFullyQualifiedName();
    String columnName = table.getColumns().getFirst().getName();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("dot-column-task"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout("<#E::table::%s.%s>".formatted(tableFqn, columnName));

    InvalidRequestException error =
        assertThrows(InvalidRequestException.class, () -> createEntity(request));

    String expectedLink = "<#E::table::%s::columns::%s>".formatted(tableFqn, columnName);
    assertTrue(error.getMessage().contains(expectedLink), error.getMessage());
  }

  @Test
  void testCreateTaskWithPriority(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("priority-task"))
            .withDescription("High priority task")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withPriority(TaskPriority.High);

    Task task = createEntity(request);

    assertNotNull(task);
    assertEquals(TaskPriority.High, task.getPriority());
  }

  @Test
  void testCreateMetadataUpdateTask(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("metadata-task"))
            .withDescription("Metadata update task")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate);

    Task task = createEntity(request);

    assertEquals(TaskCategory.MetadataUpdate, task.getCategory());
    assertEquals(TaskEntityType.DescriptionUpdate, task.getType());
  }

  @Test
  @ResourceLock(OWN_FORM_LOCK)
  void testCreateTaskValidatesPayloadAgainstTaskFormSchema(TestNamespace ns) {
    TaskFormSchema schemaOverride =
        new TaskFormSchema()
            .withTaskType(TaskEntityType.CustomTask.value())
            .withTaskCategory(OWN_FORM_CATEGORY.value())
            .withFormSchema(requiringReviewNotes());
    TaskFormSchemaOverrideContext schemaOverrideContext =
        overrideTaskFormSchema(schemaOverride, ns);

    try {
      CreateTask invalidRequest =
          new CreateTask()
              .withName(ns.prefix("invalid-custom-task"))
              .withCategory(OWN_FORM_CATEGORY)
              .withType(TaskEntityType.CustomTask)
              .withPayload(Map.of("approved", true));

      assertThrows(
          InvalidRequestException.class,
          () -> SdkClients.adminClient().tasks().create(invalidRequest));

      CreateTask validRequest =
          new CreateTask()
              .withName(ns.prefix("valid-custom-task"))
              .withCategory(OWN_FORM_CATEGORY)
              .withType(TaskEntityType.CustomTask)
              .withPayload(Map.of("reviewNotes", "ready for approval"));

      Task task = SdkClients.adminClient().tasks().create(validRequest);

      assertNotNull(task);
      assertEquals("ready for approval", ((Map<?, ?>) task.getPayload()).get("reviewNotes"));
    } finally {
      restoreTaskFormSchema(schemaOverrideContext);
    }
  }

  @Test
  @ResourceLock(OWN_FORM_LOCK)
  void testResolveTaskUsesSchemaDrivenPayloadAndExecution(TestNamespace ns) {
    TaskFormSchema schemaOverride =
        new TaskFormSchema()
            .withTaskType(TaskEntityType.CustomTask.value())
            .withTaskCategory(OWN_FORM_CATEGORY.value())
            .withFormSchema(
                new FormSchema()
                    .withAdditionalProperty("type", "object")
                    .withAdditionalProperty("required", List.of("targetField", "proposedText"))
                    .withAdditionalProperty(
                        "properties",
                        Map.of(
                            "targetField", Map.of("type", "string"),
                            "proposedText", Map.of("type", "string"),
                            "reviewNotes", Map.of("type", "string"))))
            .withUiSchema(
                new UiSchema()
                    .withAdditionalProperty(
                        "ui:handler",
                        Map.of(
                            "type",
                            "custom",
                            "permission",
                            "EDIT_DESCRIPTION",
                            "fieldPathField",
                            "targetField",
                            "valueField",
                            "proposedText"))
                    .withAdditionalProperty("ui:resolution", Map.of("mode", "payload"))
                    .withAdditionalProperty(
                        "ui:execution",
                        Map.of(
                            "approve",
                            Map.of(
                                "actions",
                                List.of(
                                    Map.of(
                                        "type",
                                        "setDescription",
                                        "fieldPathField",
                                        "targetField",
                                        "valueField",
                                        "proposedText"))),
                            "reject",
                            Map.of("actions", List.of()))));
    TaskFormSchemaOverrideContext schemaOverrideContext =
        overrideTaskFormSchema(schemaOverride, ns);

    try {
      DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
      DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
      Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());

      Task task =
          SdkClients.adminClient()
              .tasks()
              .create(
                  new CreateTask()
                      .withName(ns.prefix("custom-resolution-task"))
                      .withCategory(OWN_FORM_CATEGORY)
                      .withType(TaskEntityType.CustomTask)
                      .withAbout(entityLink("table", table.getFullyQualifiedName()))
                      .withPayload(
                          Map.of(
                              "targetField",
                              "description",
                              "proposedText",
                              "Initial schema text")));

      ResolveTask resolveRequest =
          new ResolveTask()
              .withResolutionType(TaskResolutionType.Approved)
              .withPayload(
                  new Payload()
                      .withAdditionalProperty("targetField", "description")
                      .withAdditionalProperty("proposedText", "Schema-driven description update")
                      .withAdditionalProperty("reviewNotes", "approved from configurable form"));

      Task resolvedTask =
          SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);
      Table updatedTable =
          SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName());

      assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());
      assertEquals("Schema-driven description update", updatedTable.getDescription());
    } finally {
      restoreTaskFormSchema(schemaOverrideContext);
    }
  }

  @Test
  @ResourceLock(OWN_FORM_LOCK)
  void testResolveTaskValidatesResolutionPayloadAgainstTaskFormSchema(TestNamespace ns) {
    TaskFormSchema schemaOverride =
        new TaskFormSchema()
            .withTaskType(TaskEntityType.CustomTask.value())
            .withTaskCategory(OWN_FORM_CATEGORY.value())
            .withFormSchema(
                new FormSchema()
                    .withAdditionalProperty("type", "object")
                    .withAdditionalProperty("required", List.of("targetField", "proposedText"))
                    .withAdditionalProperty(
                        "properties",
                        Map.of(
                            "targetField", Map.of("type", "string"),
                            "proposedText", Map.of("type", "string"))))
            .withUiSchema(
                new UiSchema()
                    .withAdditionalProperty(
                        "ui:handler",
                        Map.of(
                            "type",
                            "custom",
                            "permission",
                            "EDIT_DESCRIPTION",
                            "fieldPathField",
                            "targetField",
                            "valueField",
                            "proposedText"))
                    .withAdditionalProperty(
                        "ui:execution",
                        Map.of(
                            "approve",
                            Map.of(
                                "actions",
                                List.of(
                                    Map.of(
                                        "type",
                                        "setDescription",
                                        "fieldPathField",
                                        "targetField",
                                        "valueField",
                                        "proposedText"))))));
    TaskFormSchemaOverrideContext schemaOverrideContext =
        overrideTaskFormSchema(schemaOverride, ns);

    try {
      DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
      DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
      Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());

      Task task =
          SdkClients.adminClient()
              .tasks()
              .create(
                  new CreateTask()
                      .withName(ns.prefix("custom-resolution-invalid"))
                      .withCategory(OWN_FORM_CATEGORY)
                      .withType(TaskEntityType.CustomTask)
                      .withAbout(entityLink("table", table.getFullyQualifiedName()))
                      .withPayload(
                          Map.of(
                              "targetField",
                              "description",
                              "proposedText",
                              "Initial schema text")));

      ResolveTask invalidResolve =
          new ResolveTask()
              .withResolutionType(TaskResolutionType.Approved)
              .withPayload(
                  new Payload()
                      .withAdditionalProperty("targetField", "description")
                      .withAdditionalProperty("proposedText", 42));

      assertThrows(
          InvalidRequestException.class,
          () -> SdkClients.adminClient().tasks().resolve(task.getId().toString(), invalidResolve));
    } finally {
      restoreTaskFormSchema(schemaOverrideContext);
    }
  }

  @Test
  @ResourceLock(OWN_FORM_LOCK)
  void aDeletedTaskFormNoLongerValidatesNewTasks(TestNamespace ns) {
    TaskFormSchema form =
        SdkClients.adminClient()
            .taskFormSchemas()
            .create(
                new TaskFormSchema()
                    .withId(UUID.randomUUID())
                    .withName(ns.prefix("deleted-form"))
                    .withTaskType(TaskEntityType.CustomTask.value())
                    .withTaskCategory(OWN_FORM_CATEGORY.value())
                    .withFormSchema(requiringReviewNotes()));
    try {
      assertThrows(
          InvalidRequestException.class,
          () -> createOwnFormTask(ns.prefix("before-delete")),
          "the form requires reviewNotes");
    } finally {
      SdkClients.adminClient()
          .taskFormSchemas()
          .delete(form.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    }

    assertNotNull(createOwnFormTask(ns.prefix("after-delete")).getId());
  }

  private static Task createOwnFormTask(String name) {
    return SdkClients.adminClient()
        .tasks()
        .create(
            new CreateTask()
                .withName(name)
                .withCategory(OWN_FORM_CATEGORY)
                .withType(TaskEntityType.CustomTask)
                .withPayload(Map.of("approved", true)));
  }

  private static FormSchema requiringReviewNotes() {
    return new FormSchema()
        .withAdditionalProperty("type", "object")
        .withAdditionalProperty("required", List.of("reviewNotes"))
        .withAdditionalProperty("properties", Map.of("reviewNotes", Map.of("type", "string")));
  }

  @Test
  void testResolveTaskWithApproval(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("resolve-approve-task"))
            .withDescription("Task to be approved")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task task = createEntity(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved by integration test");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());
    assertNotNull(resolvedTask.getResolution());
    assertEquals(TaskResolutionType.Approved, resolvedTask.getResolution().getType());
  }

  @Test
  void testResolveTaskWithRejection(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("resolve-reject-task"))
            .withDescription("Task to be rejected")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task task = createEntity(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Rejected)
            .withComment("Rejected by integration test");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Rejected, resolvedTask.getStatus());
    assertEquals(TaskResolutionType.Rejected, resolvedTask.getResolution().getType());
  }

  /**
   * A non-DAR task (here DescriptionUpdate on a table) whose reject transition declares {@code
   * requiresComment=true} must still be rejectable without a comment — the flag is a UI hint, and
   * backend comment enforcement is scoped to DataAccessRequest (TaskResource) + metric approvals.
   * #30896 added a global guard that 400'd every non-metric commentless reject (tables, dashboards,
   * incidents, suggestions); this test locks the commentless reject open.
   */
  @Test
  void testResolveDescriptionUpdateRejectWithoutCommentSucceeds(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());
    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(table.getDescription())
            .withNewDescription("Description rejected without a comment");
    Task task =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("resolve-reject-no-comment"))
                .withDescription("Non-DAR reject must not require a comment")
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.DescriptionUpdate)
                .withAbout(entityLink("table", table.getFullyQualifiedName()))
                .withPayload(payload));
    awaitTaskReadyForWorkflowResolution(task.getId());
    ResolveTask resolveRequest = new ResolveTask().withResolutionType(TaskResolutionType.Rejected);

    // Load-bearing: a commentless reject on a non-DAR task must NOT 400.
    SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    Awaitility.await("DescriptionUpdate reject without a comment reaches Rejected")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () ->
                assertEquals(
                    TaskEntityStatus.Rejected,
                    SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus()));
  }

  @Test
  void testListTasksByStatus(TestNamespace ns) {
    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("status-task-1"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("status-task-2"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    createEntity(request1);
    createEntity(request2);

    ListResponse<Task> openTasks =
        SdkClients.adminClient().tasks().listByStatus(TaskEntityStatus.Open);

    assertNotNull(openTasks);
    assertFalse(openTasks.getData().isEmpty());
    for (Task task : openTasks.getData()) {
      assertEquals(TaskEntityStatus.Open, task.getStatus());
    }
  }

  @Test
  void testTaskIdAutoGeneration(TestNamespace ns) {
    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("autogen-task-1"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("autogen-task-2"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task task1 = createEntity(request1);
    Task task2 = createEntity(request2);

    assertNotEquals(task1.getTaskId(), task2.getTaskId());
    assertTrue(task1.getTaskId().matches("TASK-\\d{5}"));
    assertTrue(task2.getTaskId().matches("TASK-\\d{5}"));
  }

  @Test
  void testGetTaskByTaskId(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("get-by-taskid"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.OwnershipUpdate);

    Task createdTask = createEntity(request);
    Task fetchedTask = getEntityByName(createdTask.getTaskId());

    assertEquals(createdTask.getId(), fetchedTask.getId());
    assertEquals(createdTask.getTaskId(), fetchedTask.getTaskId());
  }

  @Test
  void testEveryBuiltInCategoryCreatesAnOpenTask(TestNamespace ns) {
    record Kind(TaskCategory category, TaskEntityType type, Object payload) {}
    DataAccessRequestPayload darPayload =
        new DataAccessRequestPayload()
            .withAccessType(DataAccessType.FullAccess)
            .withReason("integration-test")
            .withExpirationDate(System.currentTimeMillis() + 14L * 24 * 60 * 60 * 1000);
    List<Kind> kinds =
        List.of(
            new Kind(TaskCategory.Approval, TaskEntityType.GlossaryApproval, null),
            new Kind(TaskCategory.DataAccess, TaskEntityType.DataAccessRequest, darPayload),
            new Kind(TaskCategory.MetadataUpdate, TaskEntityType.DescriptionUpdate, null),
            new Kind(TaskCategory.Incident, TaskEntityType.IncidentResolution, null),
            new Kind(TaskCategory.Review, TaskEntityType.DataQualityReview, null));

    for (Kind kind : kinds) {
      Task task =
          createEntity(
              new CreateTask()
                  .withName(ns.prefix("category-" + kind.category().value()))
                  .withCategory(kind.category())
                  .withType(kind.type())
                  .withPayload(kind.payload()));

      assertEquals(kind.category(), task.getCategory());
      assertEquals(kind.type(), task.getType());
      assertEquals(TaskEntityStatus.Open, task.getStatus());
      assertTrue(task.getTaskId().matches("TASK-\\d+"), task.getTaskId());
    }
  }

  @Test
  void testEveryPriorityLevelIsKept(TestNamespace ns) {
    for (TaskPriority priority : TaskPriority.values()) {
      Task task =
          createEntity(
              new CreateTask()
                  .withName(ns.prefix("priority-" + priority.value()))
                  .withCategory(TaskCategory.MetadataUpdate)
                  .withType(TaskEntityType.TierUpdate)
                  .withPriority(priority));

      assertEquals(priority, task.getPriority());
      assertEquals(priority, getEntity(task.getId().toString()).getPriority());
    }
  }

  @Test
  void testTaskIdsIncreaseInCreationOrder(TestNamespace ns) {
    Task first =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("sequence-1"))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.TagUpdate));
    Task second =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("sequence-2"))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.TagUpdate));

    assertTrue(
        Long.parseLong(second.getTaskId().substring(5))
            > Long.parseLong(first.getTaskId().substring(5)),
        first.getTaskId() + " then " + second.getTaskId());
  }

  @Test
  void testRejectingADataAccessRequestMarksItRejected(TestNamespace ns) {
    Task task =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("dar-reject"))
                .withCategory(TaskCategory.DataAccess)
                .withType(TaskEntityType.DataAccessRequest)
                .withPayload(
                    new DataAccessRequestPayload()
                        .withAccessType(DataAccessType.FullAccess)
                        .withReason("integration-test")
                        .withExpirationDate(
                            System.currentTimeMillis() + 14L * 24 * 60 * 60 * 1000)));

    Task rejected =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("Insufficient justification provided"));

    assertEquals(TaskEntityStatus.Rejected, rejected.getStatus());
    assertEquals(
        TaskEntityStatus.Rejected,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
  }

  @Test
  void testIncidentTaskIsReadByIdAndTaskIdUntilDeleted(TestNamespace ns) {
    Task task =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("incident-crud"))
                .withDescription("Initial description")
                .withCategory(TaskCategory.Incident)
                .withType(TaskEntityType.IncidentResolution)
                .withPriority(TaskPriority.Low));
    String id = task.getId().toString();

    assertEquals("Initial description", task.getDescription());
    assertEquals(task.getId(), getEntity(id).getId());
    assertEquals(task.getId(), getEntityByName(task.getTaskId()).getId());

    SdkClients.adminClient().tasks().delete(id);

    assertThrows(ApiException.class, () -> getEntity(id));
  }

  @Test
  void testResolvingAClosedTaskLeavesItCancelled(TestNamespace ns) {
    Table table = createTableWithDomainAndOwners(ns, null, List.of());
    Task task =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("closed-then-resolved"))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.DescriptionUpdate)
                .withAbout(entityLink("table", table.getFullyQualifiedName()))
                .withPayload(
                    new DescriptionUpdatePayload()
                        .withFieldPath("description")
                        .withCurrentDescription(table.getDescription())
                        .withNewDescription("Trying to resolve closed task")));
    String id = task.getId().toString();
    assertEquals(
        TaskEntityStatus.Cancelled,
        SdkClients.adminClient().tasks().close(id, "Closing for test").getStatus());

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .tasks()
                .resolve(
                    id,
                    new ResolveTask()
                        .withResolutionType(TaskResolutionType.Approved)
                        .withNewValue("Trying to resolve closed task")));

    assertEquals(TaskEntityStatus.Cancelled, getEntity(id).getStatus());
    assertNotEquals(
        "Trying to resolve closed task",
        SdkClients.adminClient().tables().get(table.getId().toString()).getDescription());
  }

  @Test
  void testOwnerAssigneeResolvesDescriptionTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = createTableWithDomainAndOwners(ns, null, List.of(shared.USER1_REF));
    Task task =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("owner-resolves"))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.DescriptionUpdate)
                .withAbout(entityLink("table", table.getFullyQualifiedName()))
                .withAssignees(List.of(shared.USER1.getFullyQualifiedName()))
                .withPayload(
                    new DescriptionUpdatePayload()
                        .withFieldPath("description")
                        .withCurrentDescription(table.getDescription())
                        .withNewDescription("Description approved by owner")));

    Task resolved =
        SdkClients.user1Client()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue("Description approved by owner"));

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertEquals(
        "Description approved by owner",
        SdkClients.adminClient().tables().get(table.getId().toString()).getDescription());
  }

  @Test
  void testAssigneeWithoutEditOnTheAssetCannotResolveItsDescriptionOrTagTask(TestNamespace ns) {
    Table table = createTableWithDomainAndOwners(ns, null, List.of());
    User assignee =
        createUserDenied(
            "noedit",
            List.of(
                org.openmetadata.schema.type.MetadataOperation.EDIT_ALL,
                org.openmetadata.schema.type.MetadataOperation.EDIT_DESCRIPTION,
                org.openmetadata.schema.type.MetadataOperation.EDIT_TAGS));
    OpenMetadataClient client =
        SdkClients.createClient(assignee.getEmail(), assignee.getEmail(), new String[] {});
    String about = entityLink("table", table.getFullyQualifiedName());
    Task descriptionTask =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("noedit-description"))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.DescriptionUpdate)
                .withAbout(about)
                .withAssignees(List.of(assignee.getName()))
                .withPayload(
                    new DescriptionUpdatePayload()
                        .withFieldPath("description")
                        .withCurrentDescription(table.getDescription())
                        .withNewDescription("Suggested description text")));
    Task tagTask =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("noedit-tags"))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.TagUpdate)
                .withAbout(about)
                .withAssignees(List.of(assignee.getName()))
                .withPayload(
                    Map.of(
                        "tagsToAdd",
                        List.of(
                            new TagLabel()
                                .withTagFQN("PII.Sensitive")
                                .withSource(TagLabel.TagSource.CLASSIFICATION)
                                .withLabelType(TagLabel.LabelType.MANUAL)
                                .withState(TagLabel.State.CONFIRMED)),
                        "operation",
                        "Add",
                        "currentTags",
                        List.of())));

    for (Task task : List.of(descriptionTask, tagTask)) {
      assertThrows(
          ForbiddenException.class,
          () ->
              client
                  .tasks()
                  .resolve(
                      task.getId().toString(),
                      new ResolveTask().withResolutionType(TaskResolutionType.Approved)),
          task.getType() + " task");
      assertEquals(TaskEntityStatus.Open, getEntity(task.getId().toString()).getStatus());
    }
  }

  // ==================== Permission Tests ====================

  @Test
  void testAssigneeCanResolveTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("assignee-resolve"))
            .withDescription("Task assigned to user1")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved by assignee");

    Task resolvedTask =
        SdkClients.user1Client().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());
  }

  @Test
  void testTeamMemberCanResolveTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("team-resolve"))
            .withDescription("Task assigned to team")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.TEAM1.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved by team member");

    Task resolvedTask =
        SdkClients.user1Client().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());
  }

  @Test
  void testCreatorCanCloseTask(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("creator-close"))
            .withDescription("Task to be closed by creator")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task task = SdkClients.user1Client().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    Task closedTask = SdkClients.user1Client().tasks().close(task.getId().toString());

    assertEquals(TaskEntityStatus.Cancelled, closedTask.getStatus());
  }

  @Test
  void testNonAssigneeCannotResolveTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("non-assignee-resolve"))
            .withDescription("Task assigned to user1 only")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Attempting to approve without permission");

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().tasks().resolve(task.getId().toString(), resolveRequest));
  }

  @Test
  void testNonAssigneeCannotCloseTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("non-assignee-close"))
            .withDescription("Task assigned to user1, created by admin")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().tasks().close(task.getId().toString()));
  }

  @Test
  void testFilerCannotResolveOwnTask(TestNamespace ns) {
    // user2 (non-admin) files a task and tries to approve it themselves.
    // TaskAuthorPolicy's deny rule (isTaskFiler() && operations=ResolveTask) must reject.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-no-self-approve"))
            .withDescription("Filer cannot approve own task")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);
    assertEquals(shared.USER2.getName(), task.getCreatedBy().getName());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Should be denied");

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().tasks().resolve(task.getId().toString(), resolveRequest));
  }

  @Test
  void testFilerCannotRejectOwnTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-no-self-reject"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);

    ResolveTask rejectRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Rejected)
            .withComment("Should also be denied");

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().tasks().resolve(task.getId().toString(), rejectRequest));
  }

  @Test
  void testFilerCanCloseOwnTask(TestNamespace ns) {
    // user2 (non-admin) files a task and cancels it. CloseTask must be allowed by the filer.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-close-own"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);
    Task closedTask = SdkClients.user2Client().tasks().close(task.getId().toString());

    assertEquals(TaskEntityStatus.Cancelled, closedTask.getStatus());
  }

  @Test
  void testFilerCanDeleteOwnTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-delete-own"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);
    SdkClients.user2Client().tasks().delete(task.getId().toString());

    assertThrows(
        ApiException.class, () -> SdkClients.adminClient().tasks().get(task.getId().toString()));
  }

  @Test
  void testCreatorWhoIsAlsoAssigneeCannotApprove(TestNamespace ns) {
    // The headline self-approval bug: user2 files the task AND is also in the assignees list.
    // Old behaviour allowed self-approval because assignee check passed. New behaviour: deny rule
    // on isTaskFiler() short-circuits ResolveTask regardless of assignee status.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-also-assignee"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(
                List.of(
                    shared.USER1.getFullyQualifiedName(), shared.USER2.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);
    assertEquals(shared.USER2.getName(), task.getCreatedBy().getName());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Filer-assignee should not be able to approve");

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().tasks().resolve(task.getId().toString(), resolveRequest));

    // Sanity check: a *different* assignee (USER1) can still approve the same task.
    Task approved =
        SdkClients.user1Client()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withComment("Approved by USER1"));
    assertEquals(TaskEntityStatus.Approved, approved.getStatus());
  }

  @Test
  void testFilerCannotBulkApproveOwnTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-bulk-no-self-approve"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(
                List.of(
                    shared.USER1.getFullyQualifiedName(), shared.USER2.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);

    BulkTaskOperation bulkOp =
        new BulkTaskOperation()
            .withTaskIds(List.of(task.getId().toString()))
            .withOperation(BulkTaskOperationType.Approve)
            .withParams(new BulkTaskOperationParams().withComment("Bulk self-approval attempt"));

    BulkTaskOperationResult result =
        SdkClients.user2Client()
            .getHttpClient()
            .execute(HttpMethod.POST, "/v1/tasks/bulk", bulkOp, BulkTaskOperationResult.class);

    assertNotNull(result);
    assertEquals(0, result.getSuccessful());
    assertEquals(1, result.getFailed());
  }

  @Test
  void testAssigneeCannotDeleteTask(TestNamespace ns) {
    // user2 is the assignee (and admin filed it). Assignees can resolve but must not delete.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("assignee-no-delete"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER2.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);

    assertThrows(
        ForbiddenException.class,
        () -> SdkClients.user2Client().tasks().delete(task.getId().toString()));
  }

  @Test
  void testFilerCannotReassignOwnTaskViaPatch(TestNamespace ns) {
    // Regression: PATCH /assignees must require ReassignTask (entity-owner-only), not the default
    // EditAll. Without the per-entity field mapping, filers could reassign their own task via PATCH
    // since TaskAuthorPolicy grants them EditAll on the task.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-patch-assignees"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);

    String patch =
        "[{\"op\":\"add\",\"path\":\"/assignees/-\",\"value\":{\"id\":\""
            + shared.USER3.getId()
            + "\",\"type\":\"user\",\"name\":\""
            + shared.USER3.getName()
            + "\"}}]";

    assertThrows(
        ForbiddenException.class,
        () ->
            SdkClients.user2Client()
                .getHttpClient()
                .executeForString(
                    HttpMethod.PATCH,
                    "/v1/tasks/" + task.getId(),
                    patch,
                    org.openmetadata.sdk.network.RequestOptions.builder()
                        .header("Content-Type", "application/json-patch+json")
                        .build()));
  }

  @Test
  void testPatchAssigneesWithMinimalReferences(TestNamespace ns) {
    // Regression: an EntityReference only requires id and type, which is exactly what the re-assign
    // dialog sends. Two or more such references used to fail with a 500 because the updater sorts
    // assignees by name and the references were never hydrated.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("patch-multi-assignee"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = createEntity(request);

    String patch =
        String.format(
            "[{\"op\":\"replace\",\"path\":\"/assignees\",\"value\":"
                + "[{\"id\":\"%s\",\"type\":\"user\"},{\"id\":\"%s\",\"type\":\"team\"}]}]",
            shared.USER2.getId(), shared.TEAM1.getId());

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tasks/" + task.getId(),
            patch,
            org.openmetadata.sdk.network.RequestOptions.builder()
                .header("Content-Type", "application/json-patch+json")
                .build());

    Task fetched = SdkClients.adminClient().tasks().get(task.getId().toString(), "assignees");

    assertEquals(2, fetched.getAssignees().size(), "Both assignees should be persisted");
    assertTrue(
        fetched.getAssignees().stream().anyMatch(ref -> ref.getId().equals(shared.USER2.getId())),
        "Newly added user assignee should be persisted");
    assertTrue(
        fetched.getAssignees().stream().anyMatch(ref -> ref.getId().equals(shared.TEAM1.getId())),
        "Newly added team assignee should be persisted");
  }

  @Test
  void testPatchReviewersWithMinimalReferences(TestNamespace ns) {
    // Reviewers are diffed and sorted exactly like assignees, so they carry the same regression.
    // Unlike assignees they cannot mix a team with users, so this uses two users.
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("patch-multi-reviewer"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()))
            .withReviewers(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = createEntity(request);

    String patch =
        String.format(
            "[{\"op\":\"replace\",\"path\":\"/reviewers\",\"value\":"
                + "[{\"id\":\"%s\",\"type\":\"user\"},{\"id\":\"%s\",\"type\":\"user\"}]}]",
            shared.USER2.getId(), shared.USER3.getId());

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tasks/" + task.getId(),
            patch,
            org.openmetadata.sdk.network.RequestOptions.builder()
                .header("Content-Type", "application/json-patch+json")
                .build());

    Task fetched = SdkClients.adminClient().tasks().get(task.getId().toString(), "reviewers");

    assertEquals(2, fetched.getReviewers().size(), "Both reviewers should be persisted");
    assertTrue(
        fetched.getReviewers().stream().anyMatch(ref -> ref.getId().equals(shared.USER2.getId())),
        "First reviewer should be persisted");
    assertTrue(
        fetched.getReviewers().stream().anyMatch(ref -> ref.getId().equals(shared.USER3.getId())),
        "Second reviewer should be persisted");
  }

  @Test
  void testTaskRemainsEditableAfterAssigneeIsHardDeleted(TestNamespace ns) {
    // A user can be permanently deleted while tasks still reference them. Hydration must label the
    // dangling reference rather than reject it, otherwise every later edit of an unrelated field
    // would fail and the task would be stuck.
    SharedEntities shared = SharedEntities.get();
    String userName = "orphanassignee_" + UUID.randomUUID().toString().substring(0, 8);
    String email = userName + "@test.om.org";
    User victim =
        SdkClients.adminClient()
            .users()
            .create(new CreateUser().withName(userName).withEmail(email));

    Task task =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("orphan-assignee-task"))
                .withCategory(TaskCategory.Approval)
                .withType(TaskEntityType.GlossaryApproval)
                .withAssignees(
                    List.of(victim.getFullyQualifiedName(), shared.USER1.getFullyQualifiedName())));

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/users/" + victim.getId() + "?hardDelete=true&recursive=false",
            null,
            org.openmetadata.sdk.network.RequestOptions.builder().build());

    String patch = "[{\"op\":\"replace\",\"path\":\"/priority\",\"value\":\"High\"}]";
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tasks/" + task.getId(),
            patch,
            org.openmetadata.sdk.network.RequestOptions.builder()
                .header("Content-Type", "application/json-patch+json")
                .build());

    Task fetched = SdkClients.adminClient().tasks().get(task.getId().toString(), "assignees");
    assertEquals(
        TaskPriority.High,
        fetched.getPriority(),
        "Unrelated field edits must still succeed when an assignee no longer resolves");
  }

  @Test
  void testFilerCannotChangePriorityViaPatch(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("filer-patch-priority"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()))
            .withPriority(TaskPriority.Medium);

    Task task = SdkClients.user2Client().tasks().create(request);

    String patch = "[{\"op\":\"replace\",\"path\":\"/priority\",\"value\":\"High\"}]";

    assertThrows(
        ForbiddenException.class,
        () ->
            SdkClients.user2Client()
                .getHttpClient()
                .executeForString(
                    HttpMethod.PATCH,
                    "/v1/tasks/" + task.getId(),
                    patch,
                    org.openmetadata.sdk.network.RequestOptions.builder()
                        .header("Content-Type", "application/json-patch+json")
                        .build()));
  }

  @Test
  void testAssignedEndpointReturnsUserTasks(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("assigned-test-1"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("assigned-test-2"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER2.getFullyQualifiedName()));

    Task task1 = SdkClients.adminClient().tasks().create(request1);
    SdkClients.adminClient().tasks().create(request2);

    // listAssigned defaults to limit=10. Under heavy concurrent load (multiple tests sharing
    // USER1) the just-created task may not appear in the first page, so request a wider page
    // explicitly. Awaitility rides out any write-visibility race on top.
    Awaitility.await("User1's assigned tasks include task1")
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              ListResponse<Task> user1Tasks =
                  SdkClients.user1Client().tasks().listAssigned(null, null, null, null, 1000);
              assertNotNull(user1Tasks);
              assertTrue(
                  user1Tasks.getData().stream().anyMatch(t -> t.getId().equals(task1.getId())),
                  "User1's assigned tasks should include task1");
            });
  }

  @Test
  void testAssignedEndpointListsTasksAssignedToTheCallersTeam(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("assigned-to-team"))
                    .withCategory(TaskCategory.Approval)
                    .withType(TaskEntityType.GlossaryApproval)
                    .withAssignees(List.of(shared.TEAM11.getFullyQualifiedName())));

    // USER1 is in TEAM11; USER2 is in TEAM21. A wide page, as other tests share both users.
    Awaitility.await("TEAM11's task is assigned to its member")
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () ->
                assertTrue(
                    SdkClients.user1Client()
                        .tasks()
                        .listAssigned(null, null, null, null, 1000)
                        .getData()
                        .stream()
                        .anyMatch(t -> t.getId().equals(task.getId())),
                    "a member of the assigned team should list the task as assigned"));
    assertFalse(
        SdkClients.user2Client()
            .tasks()
            .listAssigned(null, null, null, null, 1000)
            .getData()
            .stream()
            .anyMatch(t -> t.getId().equals(task.getId())),
        "a user outside the assigned team should not list the task as assigned");
  }

  @Test
  void testCreatedEndpointReturnsUserTasks(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("created-test"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task createdTask = SdkClients.user1Client().tasks().create(request);

    // listCreated defaults to limit=10. Under heavy concurrent load (multiple tests sharing
    // USER1) the just-created task may not appear in the first page, so request a wider page
    // explicitly. Awaitility rides out any write-visibility race on top.
    Awaitility.await("User1's created tasks include the task they created")
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              ListResponse<Task> user1CreatedTasks =
                  SdkClients.user1Client().tasks().listCreated(null, null, null, null, 1000);
              assertNotNull(user1CreatedTasks);
              assertTrue(
                  user1CreatedTasks.getData().stream()
                      .anyMatch(t -> t.getId().equals(createdTask.getId())),
                  "User1's created tasks should include the task they created");
            });
  }

  @Test
  void testAssignedEndpointSupportsStatusFilter(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask openRequest =
        new CreateTask()
            .withName(ns.prefix("assigned-open"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    CreateTask closedRequest =
        new CreateTask()
            .withName(ns.prefix("assigned-closed"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task openTask = SdkClients.adminClient().tasks().create(openRequest);
    Task closedTask = SdkClients.adminClient().tasks().create(closedRequest);

    SdkClients.user1Client().tasks().close(closedTask.getId().toString());

    // Wider page + Awaitility — see testAssignedEndpointReturnsUserTasks for rationale.
    Awaitility.await("status-filtered listAssigned reflects both tasks")
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              ListResponse<Task> openTasks =
                  SdkClients.user1Client()
                      .tasks()
                      .listAssigned(TaskEntityStatus.Open, null, null, null, 1000);
              ListResponse<Task> cancelledTasks =
                  SdkClients.user1Client()
                      .tasks()
                      .listAssigned(TaskEntityStatus.Cancelled, null, null, null, 1000);

              assertNotNull(openTasks);
              assertTrue(
                  openTasks.getData().stream().anyMatch(t -> t.getId().equals(openTask.getId())),
                  "Open assigned tasks should include open task");
              assertFalse(
                  openTasks.getData().stream().anyMatch(t -> t.getId().equals(closedTask.getId())),
                  "Open assigned tasks should not include cancelled task");

              assertNotNull(cancelledTasks);
              assertTrue(
                  cancelledTasks.getData().stream()
                      .anyMatch(t -> t.getId().equals(closedTask.getId())),
                  "Cancelled assigned tasks should include cancelled task");
              assertFalse(
                  cancelledTasks.getData().stream()
                      .anyMatch(t -> t.getId().equals(openTask.getId())),
                  "Cancelled assigned tasks should not include open task");
            });
  }

  @Test
  void testAssignedOpenStatusGroupIncludesInProgressTasks(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = createDomain(ns, "assigned-inprogress-domain");
    Table table =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER1_REF));

    CreateTask openRequest =
        createTaskRequestAboutTable(ns, "assigned-inprogress-open", table)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));
    CreateTask inProgressRequest =
        createTaskRequestAboutTable(ns, "assigned-inprogress-active", table)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task openTask = SdkClients.adminClient().tasks().create(openRequest);
    Task inProgressTask = SdkClients.adminClient().tasks().create(inProgressRequest);
    inProgressTask.setStatus(TaskEntityStatus.InProgress);
    SdkClients.adminClient().tasks().update(inProgressTask.getId().toString(), inProgressTask);

    ListResponse<Task> openTasks =
        SdkClients.user1Client()
            .tasks()
            .listAssigned(null, "open", domain.getFullyQualifiedName(), "about,domains");
    TaskCount assignedCount =
        SdkClients.user1Client()
            .tasks()
            .getCount(null, null, null, "assigned", domain.getFullyQualifiedName());

    assertTrue(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(openTask.getId())),
        "Open assigned tasks should include Open tasks");
    assertTrue(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(inProgressTask.getId())),
        "Open assigned tasks should include InProgress tasks");
    assertEquals(2, assignedCount.getOpen(), "Open count should include InProgress tasks");
    assertEquals(0, assignedCount.getCompleted(), "Completed count should exclude active tasks");
    assertEquals(2, assignedCount.getTotal(), "Total count should include both active tasks");
  }

  @Test
  void testCreatedEndpointSupportsStatusFilter(TestNamespace ns) {
    CreateTask openRequest =
        new CreateTask()
            .withName(ns.prefix("created-open"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    CreateTask closedRequest =
        new CreateTask()
            .withName(ns.prefix("created-closed"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task openTask = SdkClients.user1Client().tasks().create(openRequest);
    Task closedTask = SdkClients.user1Client().tasks().create(closedRequest);

    SdkClients.user1Client().tasks().close(closedTask.getId().toString());

    ListResponse<Task> openCreated =
        SdkClients.user1Client().tasks().listCreated(TaskEntityStatus.Open);
    ListResponse<Task> cancelledCreated =
        SdkClients.user1Client().tasks().listCreated(TaskEntityStatus.Cancelled);

    assertNotNull(openCreated);
    assertTrue(
        openCreated.getData().stream().anyMatch(t -> t.getId().equals(openTask.getId())),
        "Open created tasks should include open task");
    assertFalse(
        openCreated.getData().stream().anyMatch(t -> t.getId().equals(closedTask.getId())),
        "Open created tasks should not include cancelled task");

    assertNotNull(cancelledCreated);
    assertTrue(
        cancelledCreated.getData().stream().anyMatch(t -> t.getId().equals(closedTask.getId())),
        "Cancelled created tasks should include cancelled task");
    assertFalse(
        cancelledCreated.getData().stream().anyMatch(t -> t.getId().equals(openTask.getId())),
        "Cancelled created tasks should not include open task");
  }

  @Test
  void testListReturnsEachTasksReviewersAndDomainsAsAGetByIdDoes(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domainA = createDomain(ns, "bulk-fields-domain-a");
    Domain domainB = createDomain(ns, "bulk-fields-domain-b");
    Table tableInDomainA =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of(shared.USER1_REF));
    Table tableInDomainB =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of(shared.USER1_REF));
    Task taskA =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "bulk-fields-a", tableInDomainA)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName()))
                    .withReviewers(List.of(shared.USER2.getFullyQualifiedName())));
    Task taskB =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "bulk-fields-b", tableInDomainB)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName()))
                    .withReviewers(List.of(shared.USER3.getFullyQualifiedName())));
    String goneName = "bulkgone" + UUID.randomUUID().toString().substring(0, 8);
    User gone =
        SdkClients.adminClient()
            .users()
            .create(new CreateUser().withName(goneName).withEmail(goneName + "@test.om.org"));
    Task taskWithDeletedReviewer =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "bulk-fields-gone", tableInDomainA)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName()))
                    .withReviewers(List.of(gone.getFullyQualifiedName())));
    Task taskWithoutReviewer =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "bulk-fields-none", tableInDomainB)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    SdkClients.adminClient().users().delete(gone.getId());

    ListResponse<Task> listed =
        SdkClients.user1Client()
            .tasks()
            .listAssigned(
                null,
                "open",
                domainA.getFullyQualifiedName() + "," + domainB.getFullyQualifiedName(),
                "reviewers,domains");

    Task listedA = taskIn(listed, taskA);
    Task listedB = taskIn(listed, taskB);
    Task listedGone = taskIn(listed, taskWithDeletedReviewer);
    Task listedNone = taskIn(listed, taskWithoutReviewer);
    assertEquals(
        List.of(goneName),
        listedGone.getReviewers().stream().map(EntityReference::getName).toList());
    assertEquals(
        List.of(Boolean.TRUE),
        listedGone.getReviewers().stream().map(EntityReference::getDeleted).toList());
    assertEquals(List.of(), listedNone.getReviewers());
    assertEquals(
        List.of(shared.USER2.getName()),
        listedA.getReviewers().stream().map(EntityReference::getName).toList());
    assertEquals(
        List.of(domainA.getFullyQualifiedName()),
        listedA.getDomains().stream().map(EntityReference::getFullyQualifiedName).toList());
    assertEquals(
        List.of(shared.USER3.getName()),
        listedB.getReviewers().stream().map(EntityReference::getName).toList());
    assertEquals(
        List.of(domainB.getFullyQualifiedName()),
        listedB.getDomains().stream().map(EntityReference::getFullyQualifiedName).toList());
    for (Task listedTask : List.of(listedA, listedB, listedGone, listedNone)) {
      Task byId =
          SdkClients.adminClient().tasks().get(listedTask.getId().toString(), "reviewers,domains");
      assertEquals(
          byId.getReviewers().stream().map(EntityReference::getName).toList(),
          listedTask.getReviewers().stream().map(EntityReference::getName).toList());
      assertEquals(
          byId.getReviewers().stream().map(EntityReference::getDeleted).toList(),
          listedTask.getReviewers().stream().map(EntityReference::getDeleted).toList());
      assertEquals(
          byId.getDomains().stream().map(EntityReference::getName).toList(),
          listedTask.getDomains().stream().map(EntityReference::getName).toList());
    }
  }

  @Test
  void testListReturnsEachTasksAssigneesCreatorAndAboutAsAGetByIdDoes(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = createTableWithDomainAndOwners(ns, null, List.of(shared.USER1_REF));
    String goneName = "bulkgoneassignee" + UUID.randomUUID().toString().substring(0, 8);
    User gone =
        SdkClients.adminClient()
            .users()
            .create(new CreateUser().withName(goneName).withEmail(goneName + "@test.om.org"));
    Task manyAssignees =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "bulk-assignees-many", table)
                    .withAssignees(
                        List.of(
                            shared.USER2.getFullyQualifiedName(),
                            shared.TEAM1.getFullyQualifiedName(),
                            shared.USER1.getFullyQualifiedName())));
    Task deletedAssignee =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "bulk-assignees-gone", table)
                    .withAssignees(List.of(gone.getFullyQualifiedName())));
    SdkClients.adminClient().users().delete(gone.getId());
    String fields = "about,assignees,createdBy";

    ListResponse<Task> listed =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", table.getFullyQualifiedName(), "fields", fields));

    Task listedGone = taskIn(listed, deletedAssignee);
    assertEquals(List.of(goneName), namesOf(listedGone.getAssignees()));
    assertEquals(
        List.of(Boolean.TRUE),
        listedGone.getAssignees().stream().map(EntityReference::getDeleted).toList());
    for (Task listedTask : List.of(taskIn(listed, manyAssignees), listedGone)) {
      Task byId = SdkClients.adminClient().tasks().get(listedTask.getId().toString(), fields);
      assertEquals(namesOf(byId.getAssignees()), namesOf(listedTask.getAssignees()));
      assertEquals(
          byId.getAssignees().stream().map(EntityReference::getType).toList(),
          listedTask.getAssignees().stream().map(EntityReference::getType).toList());
      assertEquals(byId.getCreatedBy().getId(), listedTask.getCreatedBy().getId());
      assertEquals(table.getFullyQualifiedName(), listedTask.getAbout().getFullyQualifiedName());
      assertEquals(byId.getAbout().getId(), listedTask.getAbout().getId());
    }
    assertEquals(3, taskIn(listed, manyAssignees).getAssignees().size());
  }

  @Test
  void testListBatchedFieldsMatchGetForSharedPeopleFieldSubsetsAndNoAssignees(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = createTableWithDomainAndOwners(ns, null, List.of(shared.USER1_REF));
    List<String> user1 = List.of(shared.USER1.getFullyQualifiedName());
    Task first =
        SdkClients.user1Client()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "shared-people-1", table).withAssignees(user1));
    Task second =
        SdkClients.user1Client()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "shared-people-2", table).withAssignees(user1));
    // Owners become the default assignees, so only a task about an unowned table has none.
    Table unownedTable = createTableWithDomainAndOwners(ns, null, List.of());
    Task unassigned =
        SdkClients.adminClient()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "no-assignees", unownedTable));
    String allFields = "about,assignees,createdBy";

    ListResponse<Task> listed =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", table.getFullyQualifiedName(), "fields", allFields));

    for (Task created : List.of(first, second)) {
      Task listedTask = taskIn(listed, created);
      Task byId = SdkClients.adminClient().tasks().get(created.getId().toString(), allFields);
      assertEquals(
          List.of(shared.USER1.getId()),
          listedTask.getAssignees().stream().map(EntityReference::getId).toList());
      assertEquals(referencesOf(byId.getAssignees()), referencesOf(listedTask.getAssignees()));
      assertEquals(
          referencesOf(List.of(byId.getCreatedBy())),
          referencesOf(List.of(listedTask.getCreatedBy())));
    }
    ListResponse<Task> listedUnowned =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", unownedTable.getFullyQualifiedName(), "fields", allFields));
    Task unassignedById =
        SdkClients.adminClient().tasks().get(unassigned.getId().toString(), allFields);
    assertTrue(listOrEmpty(unassignedById.getAssignees()).isEmpty());
    assertEquals(
        listOrEmpty(unassignedById.getAssignees()),
        listOrEmpty(taskIn(listedUnowned, unassigned).getAssignees()));

    ListResponse<Task> assigneesOnly =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", table.getFullyQualifiedName(), "fields", "assignees"));
    Task subset = taskIn(assigneesOnly, first);
    Task subsetById = SdkClients.adminClient().tasks().get(first.getId().toString(), "assignees");
    assertEquals(namesOf(subsetById.getAssignees()), namesOf(subset.getAssignees()));
    assertNull(subset.getAbout());
    assertNull(subset.getCreatedBy());
    assertEquals(subsetById.getAbout(), subset.getAbout());
    assertEquals(subsetById.getCreatedBy(), subset.getCreatedBy());
  }

  @Test
  void testListGivesReviewersAndDomainsInTheOrderAGetDoes(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    String assignee = shared.USER1.getFullyQualifiedName();
    List<Domain> domains =
        Stream.of("e", "d", "c", "b", "a")
            .map(letter -> createDomain(ns, "order-" + letter))
            .toList();
    Domain firstDomain = domains.getFirst();
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String aboutName = "orderabout" + suffix;
    User about =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(aboutName)
                    .withEmail(aboutName + "@test.om.org")
                    .withDomains(domains.stream().map(Domain::getFullyQualifiedName).toList()));
    List<String> reviewersCreated =
        Stream.of("f", "e", "d", "c", "b", "a")
            .map(letter -> "orderrev" + letter + suffix)
            .toList();
    List<String> reviewersInOrder =
        List.of(
            "orderreva" + suffix,
            "orderrevb" + suffix,
            "orderrevc" + suffix,
            "orderrevd" + suffix,
            "orderreve" + suffix,
            "orderrevf" + suffix);
    for (String name : reviewersCreated) {
      SdkClients.adminClient()
          .users()
          .create(new CreateUser().withName(name).withEmail(name + "@test.om.org"));
    }
    Table inDomainZ =
        createTableWithDomainAndOwners(
            ns, firstDomain.getEntityReference(), List.of(shared.USER1_REF));
    Table withoutDomain = createTableWithDomainAndOwners(ns, null, List.of(shared.USER1_REF));
    Task aboutUser =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "order-user", inDomainZ)
                    .withAbout(entityLink("user", about.getFullyQualifiedName()))
                    .withAssignees(List.of(assignee)));
    Task twoReviewers =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "order-reviewers", inDomainZ)
                    .withAssignees(List.of(assignee))
                    .withReviewers(reviewersCreated));
    Task noDomain =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "order-none", withoutDomain)
                    .withAssignees(List.of(assignee)));
    String filter =
        domains.stream().map(Domain::getFullyQualifiedName).collect(Collectors.joining(","));

    ListResponse<Task> assigned =
        SdkClients.user1Client()
            .tasks()
            .listAssigned(null, "open", filter, "reviewers,domains", 1000);
    ListResponse<Task> assignedUnfiltered =
        SdkClients.user1Client()
            .tasks()
            .listAssigned(null, "open", null, "reviewers,domains", 1000);
    ListResponse<Task> created =
        SdkClients.adminClient()
            .tasks()
            .listCreated(null, "open", filter, "reviewers,domains", 1000);
    ListResponse<Task> owned =
        SdkClients.user1Client().tasks().listOwned(null, "open", filter, "reviewers,domains");

    List<String> domainsOfUser = domains.reversed().stream().map(Domain::getName).toList();
    for (ListResponse<Task> listed : List.of(assigned, created)) {
      assertEquals(domainsOfUser, namesOf(taskIn(listed, aboutUser).getDomains()));
      assertEquals(reviewersInOrder, namesOf(taskIn(listed, twoReviewers).getReviewers()));
    }
    assertEquals(reviewersInOrder, namesOf(taskIn(owned, twoReviewers).getReviewers()));
    assertEquals(List.of(), taskIn(assignedUnfiltered, noDomain).getDomains());
    assertEquals(List.of(), taskIn(assignedUnfiltered, noDomain).getReviewers());
    for (Task listedTask :
        List.of(
            taskIn(assigned, aboutUser),
            taskIn(assigned, twoReviewers),
            taskIn(created, aboutUser),
            taskIn(created, twoReviewers),
            taskIn(assignedUnfiltered, noDomain))) {
      Task byId =
          SdkClients.adminClient().tasks().get(listedTask.getId().toString(), "reviewers,domains");
      assertEquals(namesOf(byId.getDomains()), namesOf(listedTask.getDomains()));
      assertEquals(namesOf(byId.getReviewers()), namesOf(listedTask.getReviewers()));
    }
    assertEquals(
        domainsOfUser,
        namesOf(
            SdkClients.adminClient()
                .tasks()
                .get(aboutUser.getId().toString(), "domains")
                .getDomains()));
    ListResponse<Task> domainsOnly =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", about.getFullyQualifiedName(), "fields", "domains"));
    assertEquals(
        List.of("order-a", "order-b", "order-c", "order-d", "order-e").stream()
            .map(ns::prefix)
            .toList(),
        namesOf(taskIn(domainsOnly, aboutUser).getDomains()));
    ListResponse<Task> reviewersOnly =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", inDomainZ.getFullyQualifiedName(), "fields", "reviewers"));
    assertEquals(reviewersInOrder, namesOf(taskIn(reviewersOnly, twoReviewers).getReviewers()));
  }

  private static List<String> namesOf(List<EntityReference> references) {
    return references == null ? null : references.stream().map(EntityReference::getName).toList();
  }

  private static Task taskIn(ListResponse<Task> listed, Task wanted) {
    return listed.getData().stream()
        .filter(task -> task.getId().equals(wanted.getId()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("task " + wanted.getName() + " is not in the list"));
  }

  @Test
  void testAssignedEndpointSupportsStatusGroupAndDomainFilter(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain domainA = createDomain(ns, "assigned-endpoint-domain-a");
    Domain domainB = createDomain(ns, "assigned-endpoint-domain-b");

    Table tableInDomainA =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of(shared.USER1_REF));
    Table tableInDomainB =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of(shared.USER1_REF));

    Task openDomainTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "assigned-domain-open", tableInDomainA)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    Task closedDomainTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "assigned-domain-closed", tableInDomainA)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    Task otherDomainTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "assigned-domain-other", tableInDomainB)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));

    SdkClients.adminClient().tasks().close(closedDomainTask.getId().toString());

    ListResponse<Task> openTasks =
        SdkClients.user1Client()
            .tasks()
            .listAssigned(null, "open", domainA.getFullyQualifiedName(), "domains,about");
    ListResponse<Task> closedTasks =
        SdkClients.user1Client()
            .tasks()
            .listAssigned(null, "closed", domainA.getFullyQualifiedName(), "domains,about");

    assertTrue(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Open assigned tasks should include the open task in the selected domain");
    assertFalse(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Open assigned tasks should exclude closed tasks");
    assertFalse(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Open assigned tasks should exclude tasks from other domains");

    assertTrue(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Closed assigned tasks should include the closed task in the selected domain");
    assertFalse(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Closed assigned tasks should exclude open tasks");
    assertFalse(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Closed assigned tasks should exclude tasks from other domains");
  }

  @Test
  void testCreatedEndpointSupportsStatusGroupAndDomainFilter(TestNamespace ns) {
    Domain domainA = createDomain(ns, "created-endpoint-domain-a");
    Domain domainB = createDomain(ns, "created-endpoint-domain-b");

    Table tableInDomainA =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of());
    Table tableInDomainB =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of());

    Task openDomainTask =
        SdkClients.user1Client()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "created-domain-open", tableInDomainA));
    Task closedDomainTask =
        SdkClients.user1Client()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "created-domain-closed", tableInDomainA));
    Task otherDomainTask =
        SdkClients.user1Client()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "created-domain-other", tableInDomainB));

    SdkClients.user1Client().tasks().close(closedDomainTask.getId().toString());

    ListResponse<Task> openTasks =
        SdkClients.user1Client()
            .tasks()
            .listCreated(null, "open", domainA.getFullyQualifiedName(), "domains,about");
    ListResponse<Task> closedTasks =
        SdkClients.user1Client()
            .tasks()
            .listCreated(null, "closed", domainA.getFullyQualifiedName(), "domains,about");

    assertTrue(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Open created tasks should include the open task in the selected domain");
    assertFalse(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Open created tasks should exclude closed tasks");
    assertFalse(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Open created tasks should exclude tasks from other domains");

    assertTrue(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Closed created tasks should include the closed task in the selected domain");
    assertFalse(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Closed created tasks should exclude open tasks");
    assertFalse(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Closed created tasks should exclude tasks from other domains");
  }

  @Test
  void testOwnedEndpointSupportsStatusGroupAndDomainFilter(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain domainA = createDomain(ns, "owned-endpoint-domain-a");
    Domain domainB = createDomain(ns, "owned-endpoint-domain-b");

    Table tableInDomainA =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of(shared.USER1_REF));
    Table tableInDomainB =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of(shared.USER1_REF));

    Task openDomainTask = createTaskAboutTable(ns, "owned-domain-open", tableInDomainA);
    Task closedDomainTask = createTaskAboutTable(ns, "owned-domain-closed", tableInDomainA);
    Task otherDomainTask = createTaskAboutTable(ns, "owned-domain-other", tableInDomainB);

    SdkClients.user1Client().tasks().close(closedDomainTask.getId().toString());

    ListResponse<Task> openTasks =
        SdkClients.user1Client()
            .tasks()
            .listOwned(null, "open", domainA.getFullyQualifiedName(), "domains,about");
    ListResponse<Task> closedTasks =
        SdkClients.user1Client()
            .tasks()
            .listOwned(null, "closed", domainA.getFullyQualifiedName(), "domains,about");

    assertTrue(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Open owned tasks should include the open task in the selected domain");
    assertFalse(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Open owned tasks should exclude closed tasks");
    assertFalse(
        openTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Open owned tasks should exclude tasks from other domains");

    assertTrue(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Closed owned tasks should include the closed task in the selected domain");
    assertFalse(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Closed owned tasks should exclude open tasks");
    assertFalse(
        closedTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Closed owned tasks should exclude tasks from other domains");
  }

  @Test
  void testListTasksSupportsDomainFilter(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain domainA = createDomain(ns, "task-domain-a");
    Domain domainB = createDomain(ns, "task-domain-b");

    Table domainTable =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of(shared.USER1_REF));
    Table otherDomainTable =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of(shared.USER2_REF));

    Task domainTask = createTaskAboutTable(ns, "domain-filter-main", domainTable);
    Task otherDomainTask = createTaskAboutTable(ns, "domain-filter-other", otherDomainTable);

    ListResponse<Task> domainTasks =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of(
                    "domain",
                    domainA.getFullyQualifiedName(),
                    "limit",
                    "1000",
                    "fields",
                    "domains,about"));

    assertNotNull(domainTasks);
    assertTrue(
        domainTasks.getData().stream().anyMatch(t -> t.getId().equals(domainTask.getId())),
        "Domain-filtered tasks should include the task in the selected domain");
    assertFalse(
        domainTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Domain-filtered tasks should not include tasks from a different domain");
  }

  @Test
  void testOwnedEndpointReturnsTasksForOwnedEntities(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = createDomain(ns, "owned-visibility-domain");

    Table userOwnedTable =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER1_REF));
    Table teamOwnedTable =
        createTableWithDomainAndOwners(
            ns, domain.getEntityReference(), List.of(shared.TEAM11.getEntityReference()));
    Table otherOwnedTable =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER2_REF));

    Task userOwnedTask = createTaskAboutTable(ns, "owned-by-user", userOwnedTable);
    Task teamOwnedTask = createTaskAboutTable(ns, "owned-by-team", teamOwnedTable);
    Task otherOwnedTask = createTaskAboutTable(ns, "owned-by-other", otherOwnedTable);

    ListResponse<Task> user1OwnedTasks =
        SdkClients.user1Client()
            .tasks()
            .listOwned(null, "open", domain.getFullyQualifiedName(), "domains,about");

    assertNotNull(user1OwnedTasks);
    assertTrue(
        user1OwnedTasks.getData().stream().anyMatch(t -> t.getId().equals(userOwnedTask.getId())),
        "Owned tasks should include tasks for entities owned by the user");
    assertTrue(
        user1OwnedTasks.getData().stream().anyMatch(t -> t.getId().equals(teamOwnedTask.getId())),
        "Owned tasks should include tasks for entities owned by user's teams");
    assertFalse(
        user1OwnedTasks.getData().stream().anyMatch(t -> t.getId().equals(otherOwnedTask.getId())),
        "Owned tasks should not include tasks for entities owned by others");
  }

  @Test
  void testDomainTasksEndpointReturnsTasksForGivenDomain(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain domainA = createDomain(ns, "domain-endpoint-a");
    Domain domainB = createDomain(ns, "domain-endpoint-b");

    Table domainTable =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of(shared.USER1_REF));
    Table otherDomainTable =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of(shared.USER1_REF));

    Task openDomainTask = createTaskAboutTable(ns, "domain-endpoint-open", domainTable);
    Task closedDomainTask = createTaskAboutTable(ns, "domain-endpoint-closed", domainTable);
    Task otherDomainTask = createTaskAboutTable(ns, "domain-endpoint-other", otherDomainTable);

    SdkClients.adminClient().tasks().close(closedDomainTask.getId().toString());

    ListResponse<Task> domainTasks =
        SdkClients.adminClient().domains().listTasks(domainA.getFullyQualifiedName(), null, 1000);

    assertNotNull(domainTasks);
    assertTrue(
        domainTasks.getData().stream().anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Domain endpoint should include open tasks from the selected domain");
    assertTrue(
        domainTasks.getData().stream().anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Domain endpoint should include closed tasks from the selected domain");
    assertFalse(
        domainTasks.getData().stream().anyMatch(t -> t.getId().equals(otherDomainTask.getId())),
        "Domain endpoint should not include tasks from a different domain");

    ListResponse<Task> cancelledDomainTasks =
        Awaitility.await("cancelled domain task visibility for " + closedDomainTask.getId())
            .atMost(Duration.ofSeconds(20))
            .pollInterval(Duration.ofMillis(250))
            .until(
                () ->
                    SdkClients.adminClient()
                        .domains()
                        .listTasks(
                            domainA.getFullyQualifiedName(), TaskEntityStatus.Cancelled, 1000),
                response ->
                    response.getData() != null
                        && response.getData().stream()
                            .anyMatch(t -> t.getId().equals(closedDomainTask.getId())));

    assertTrue(
        cancelledDomainTasks.getData().stream()
            .anyMatch(t -> t.getId().equals(closedDomainTask.getId())),
        "Domain endpoint status filter should include cancelled task");
    assertFalse(
        cancelledDomainTasks.getData().stream()
            .anyMatch(t -> t.getId().equals(openDomainTask.getId())),
        "Domain endpoint status filter should exclude open task");
  }

  @Test
  void testDomainOnlyUserCanOnlyListTasksFromAllowedDomains(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain allowedDomain = createDomain(ns, "domain-only-allowed");
    Domain blockedDomain = createDomain(ns, "domain-only-blocked");

    Table allowedTable =
        createTableWithDomainAndOwners(
            ns, allowedDomain.getEntityReference(), List.of(shared.USER1_REF));
    Table blockedTable =
        createTableWithDomainAndOwners(
            ns, blockedDomain.getEntityReference(), List.of(shared.USER1_REF));

    Task allowedTask = createTaskAboutTable(ns, "domain-only-visible", allowedTable);
    Task blockedTask = createTaskAboutTable(ns, "domain-only-hidden", blockedTable);

    OpenMetadataClient domainOnlyClient = createDomainOnlyTaskUserClient(ns, allowedDomain);

    ListResponse<Task> visibleTasks =
        domainOnlyClient
            .tasks()
            .listWithFilters(Map.of("limit", "1000", "fields", "domains,about"));

    assertTrue(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(allowedTask.getId())),
        "Domain-only user should see tasks from their allowed domain");
    assertFalse(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(blockedTask.getId())),
        "Domain-only user should not see tasks from other domains");

    ListResponse<Task> blockedDomainFilter =
        domainOnlyClient
            .tasks()
            .listWithFilters(
                Map.of(
                    "limit",
                    "1000",
                    "domain",
                    blockedDomain.getFullyQualifiedName(),
                    "fields",
                    "domains,about"));

    assertTrue(
        blockedDomainFilter.getData().isEmpty(),
        "Domain-only user should not get tasks when filtering by an inaccessible domain");
  }

  @Test
  void testAdminListsTasksAboutAssetsOfEveryDomain(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    for (String domainName : List.of("admin-tasks-a", "admin-tasks-b")) {
      Domain domain = createDomain(ns, domainName);
      Table table =
          createTableWithDomainAndOwners(
              ns, domain.getEntityReference(), List.of(shared.USER1_REF));
      Task task = createTaskAboutTable(ns, domainName, table);

      ListParams params = new ListParams();
      params.addFilter("aboutEntity", table.getFullyQualifiedName());
      assertTrue(
          SdkClients.adminClient().tasks().list(params).getData().stream()
              .anyMatch(t -> t.getId().equals(task.getId())),
          "Admin should list the task about a table in " + domain.getName());
    }
  }

  @Test
  void testDomainOnlyUserWithoutDomainsCannotListRequestedDomainTasks(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain requestedDomain = createDomain(ns, "domain-only-requested");
    Table requestedTable =
        createTableWithDomainAndOwners(
            ns, requestedDomain.getEntityReference(), List.of(shared.USER1_REF));
    Task requestedTask = createTaskAboutTable(ns, "domain-only-requested", requestedTable);
    OpenMetadataClient domainOnlyClient = createDomainOnlyTaskUserClient(ns, List.of());

    assertThrows(
        ForbiddenException.class,
        () -> domainOnlyClient.tasks().get(requestedTask.getId().toString()));

    ListResponse<Task> unfilteredTasks =
        domainOnlyClient
            .tasks()
            .listWithFilters(Map.of("limit", "1000", "fields", "domains,about"));
    assertTrue(
        unfilteredTasks.getData().isEmpty(),
        "Domain-only user without domains should not list tasks");

    ListResponse<Task> requestedDomainTasks =
        domainOnlyClient
            .tasks()
            .listWithFilters(
                Map.of(
                    "limit",
                    "1000",
                    "domain",
                    requestedDomain.getFullyQualifiedName(),
                    "fields",
                    "domains,about,payload,assignees,createdBy"));

    assertTrue(
        requestedDomainTasks.getData().isEmpty(),
        "Requested domain must not replace the user's no-domain restriction");
    assertEquals(0, requestedDomainTasks.getTotal());
  }

  @Test
  void testDomainOnlyUserCannotCreateTaskOutsideAllowedDomain(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain allowedDomain = createDomain(ns, "create-allowed-domain");
    Domain blockedDomain = createDomain(ns, "create-blocked-domain");

    Table allowedTable =
        createTableWithDomainAndOwners(
            ns, allowedDomain.getEntityReference(), List.of(shared.USER1_REF));
    Table blockedTable =
        createTableWithDomainAndOwners(
            ns, blockedDomain.getEntityReference(), List.of(shared.USER1_REF));

    OpenMetadataClient domainOnlyClient = createDomainOnlyTaskUserClient(ns, allowedDomain);

    Task createdTask =
        domainOnlyClient
            .tasks()
            .create(createTaskRequestAboutTable(ns, "domain-only-create-allowed", allowedTable));

    assertNotNull(createdTask.getId(), "Domain-only user should create tasks in allowed domains");

    assertThrows(
        ForbiddenException.class,
        () ->
            domainOnlyClient
                .tasks()
                .create(
                    createTaskRequestAboutTable(ns, "domain-only-create-blocked", blockedTable)),
        "Domain-only user should not create tasks in inaccessible domains");
  }

  @Test
  void testDomainOnlyUserDoesNotListTasksWithoutDomains(TestNamespace ns) {
    Domain allowedDomain = createDomain(ns, "domain-only-list-allowed");
    OpenMetadataClient domainOnlyClient = createDomainOnlyTaskUserClient(ns, allowedDomain);

    Task noDomainTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("domain-only-no-domain-task"))
                    .withDescription("Task with no target entity and no domains")
                    .withCategory(TaskCategory.Approval)
                    .withType(TaskEntityType.GlossaryApproval));

    ListResponse<Task> visibleTasks =
        domainOnlyClient
            .tasks()
            .listWithFilters(Map.of("limit", "1000", "fields", "domains,about"));

    assertFalse(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(noDomainTask.getId())),
        "Domain-only user should not receive tasks without domains");
  }

  @Test
  void testCloseEndpointWithComment(TestNamespace ns) {
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("close-with-comment"))
            .withDescription("Task to close with comment")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    Task task = SdkClients.adminClient().tasks().create(request);

    Task closedTask =
        SdkClients.adminClient().tasks().close(task.getId().toString(), "Closing this task");

    assertEquals(TaskEntityStatus.Cancelled, closedTask.getStatus());
  }

  @Test
  void testDefaultAssigneeFromEntityOwners(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table ownedTable = createTableWithDomainAndOwners(ns, null, List.of(shared.USER1_REF));

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("default-assignee"))
            .withDescription("Task with about entity that has owners")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", ownedTable.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);

    assertNotNull(task.getAssignees(), "Task should have assignees from entity owners");
    assertFalse(task.getAssignees().isEmpty(), "Assignees should not be empty");
    assertTrue(
        task.getAssignees().stream().anyMatch(ref -> ref.getId().equals(shared.USER1_REF.getId())),
        "Task assignees should include the target entity owner");
  }

  @Test
  void testAssigneeCanCloseTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("assignee-close"))
            .withDescription("Task that assignee can close")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.adminClient().tasks().create(request);

    Task closedTask = SdkClients.user1Client().tasks().close(task.getId().toString());

    assertEquals(TaskEntityStatus.Cancelled, closedTask.getStatus());
  }

  @Test
  void testAdminCanResolveAnyTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("admin-resolve"))
            .withDescription("Task assigned to user1, admin should resolve")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user1Client().tasks().create(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Admin approving task");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());
  }

  @Test
  void testAdminCanCloseAnyTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("admin-close"))
            .withDescription("Task assigned to user1, admin should close")
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user1Client().tasks().create(request);

    Task closedTask = SdkClients.adminClient().tasks().close(task.getId().toString());

    assertEquals(TaskEntityStatus.Cancelled, closedTask.getStatus());
  }

  // ==================== Count API Tests ====================

  @Test
  void testGetCountReturnsCorrectTotals(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    TaskCount initialCount =
        SdkClients.adminClient().tasks().getCountByAboutEntity(table.getFullyQualifiedName());
    int initialTotal = initialCount.getTotal();
    int initialOpen = initialCount.getOpen();

    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("count-test-1"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("count-test-2"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    createEntity(request1);
    createEntity(request2);

    TaskCount afterCount =
        SdkClients.adminClient().tasks().getCountByAboutEntity(table.getFullyQualifiedName());

    assertTrue(
        afterCount.getTotal() >= initialTotal + 2,
        "Total count should increase by at least 2 (parallel tests may add more)");
    assertTrue(
        afterCount.getOpen() >= initialOpen + 2,
        "Open count should increase by at least 2 (parallel tests may add more)");
  }

  @Test
  void testGetCountByAboutEntity(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    TaskCount initialCount =
        SdkClients.adminClient().tasks().getCountByAboutEntity(table.getFullyQualifiedName());
    assertEquals(0, initialCount.getTotal(), "Initially there should be no tasks about the table");

    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("about-entity-task-1"))
            .withDescription("Task about table")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("about-entity-task-2"))
            .withDescription("Another task about table")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.OwnershipUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    Task task1 = createEntity(request1);
    Task task2 = createEntity(request2);

    assertNotNull(task1.getAbout(), "Task should have about reference set");
    assertEquals(
        table.getFullyQualifiedName(),
        task1.getAbout().getFullyQualifiedName(),
        "About FQN should match table FQN");

    TaskCount countByAbout =
        SdkClients.adminClient().tasks().getCountByAboutEntity(table.getFullyQualifiedName());

    assertEquals(2, countByAbout.getTotal(), "Should have 2 tasks about the table");
    assertEquals(2, countByAbout.getOpen(), "Both tasks should be open");
    assertEquals(0, countByAbout.getCompleted(), "No tasks should be completed yet");
  }

  @Test
  void testGetCountByAboutEntityWithResolvedTasks(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("resolved-count-1"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("resolved-count-2"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    Task task1 = createEntity(request1);
    Task task2 = createEntity(request2);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved for count test");

    SdkClients.adminClient().tasks().resolve(task1.getId().toString(), resolveRequest);

    TaskCount countByAbout =
        SdkClients.adminClient().tasks().getCountByAboutEntity(table.getFullyQualifiedName());

    assertEquals(2, countByAbout.getTotal(), "Should have 2 tasks about the table");
    assertEquals(1, countByAbout.getOpen(), "One task should still be open");
    assertEquals(1, countByAbout.getCompleted(), "The resolved task should be completed");
  }

  /**
   * The count SQL buckets rows row-aware on {@code type} so {@code Approved} lands in Open for
   * DataAccessRequest (non-terminal — awaiting grant) and in Completed for non-DAR task types
   * where it is terminal. This keeps openCount + completedCount = total across a mixed inbox
   * and was the regression that produced Open(10) + Closed(4) &gt; All(13) when the UI mapped
   * Open to the {@code active} bucket. See ListFilter.buildTaskStatusGroupCondition and
   * CollectionDAO.TaskDAO#getTaskCountSummary.
   */
  @Test
  void testGetCount_ApprovedDarInOpenBucket_ApprovedGlossaryInClosedBucket(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String tableFqn = table.getFullyQualifiedName();
    String tableLink = entityLink("table", tableFqn);

    Task glossaryTask =
        createEntity(
            new CreateTask()
                .withName(ns.prefix("bucket-glossary-approved"))
                .withCategory(TaskCategory.Approval)
                .withType(TaskEntityType.GlossaryApproval)
                .withAbout(tableLink));

    DataAccessRequestPayload darPayload =
        new DataAccessRequestPayload()
            .withAccessType(DataAccessType.FullAccess)
            .withRequestedAccess(DataAccessPermission.Read)
            .withReason("integration-test")
            .withExpirationDate(System.currentTimeMillis() + 14L * 24 * 60 * 60 * 1000);

    Task darTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("bucket-dar-approved"))
                    .withCategory(TaskCategory.DataAccess)
                    .withType(TaskEntityType.DataAccessRequest)
                    .withAbout(tableLink)
                    .withPayload(darPayload));

    ResolveTask approve =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved for bucket test");

    Task resolvedGlossary =
        SdkClients.adminClient().tasks().resolve(glossaryTask.getId().toString(), approve);
    Task resolvedDar =
        SdkClients.adminClient().tasks().resolve(darTask.getId().toString(), approve);

    assertEquals(TaskEntityStatus.Approved, resolvedGlossary.getStatus());
    assertEquals(TaskEntityStatus.Approved, resolvedDar.getStatus());

    TaskCount count = SdkClients.adminClient().tasks().getCountByAboutEntity(tableFqn);

    assertEquals(2, count.getTotal(), "Both tasks are about the same table");
    assertEquals(1, count.getOpen(), "DAR row with status=Approved must land in the open bucket");
    assertEquals(
        1,
        count.getCompleted(),
        "Glossary row with status=Approved must land in the completed bucket");
    assertEquals(
        count.getTotal(),
        count.getOpen() + count.getCompleted(),
        "openCount + completedCount must reconcile with total for a mixed inbox");
    assertEquals(
        2,
        count.getApproved(),
        "approvedCount is a raw status counter — both rows have status=Approved and land here"
            + " regardless of the row-aware open/completed bucket routing");
  }

  @Test
  void testTaskAboutFqnHashIsStoredCorrectly(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("fqn-hash-test"))
            .withDescription("Test aboutFqnHash storage")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()));

    Task created = createEntity(request);

    assertNotNull(created.getAbout(), "Created task should have about reference");
    assertEquals(
        table.getFullyQualifiedName(),
        created.getAbout().getFullyQualifiedName(),
        "About FQN should match");

    Task fetched = SdkClients.adminClient().tasks().get(created.getId().toString(), "about");
    assertNotNull(fetched.getAbout(), "Fetched task should have about reference");
    assertEquals(
        table.getFullyQualifiedName(),
        fetched.getAbout().getFullyQualifiedName(),
        "Fetched about FQN should match");

    ListParams params = new ListParams();
    params.addFilter("aboutEntity", table.getFullyQualifiedName());
    ListResponse<Task> filtered = SdkClients.adminClient().tasks().list(params);

    assertNotNull(filtered.getData(), "Filter results should not be null");
    assertTrue(
        filtered.getData().stream().anyMatch(t -> t.getId().equals(created.getId())),
        "Filtered tasks should include the task about the table");
  }

  /** A column's task is about its table, so the table's list, count and search all include it. */
  @Test
  void testColumnTaskIsListedUnderItsTablesAboutEntity(TestNamespace ns) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table =
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "column_task_table");
    Table otherTable =
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "other_column_table");
    Task columnTask = createColumnDescriptionTask(ns, "column-task", table);
    Task otherColumnTask = createColumnDescriptionTask(ns, "other-column-task", otherTable);

    assertEquals(table.getFullyQualifiedName(), columnTask.getAbout().getFullyQualifiedName());

    ListParams params = new ListParams();
    params.addFilter("aboutEntity", table.getFullyQualifiedName());
    List<UUID> listed =
        SdkClients.adminClient().tasks().list(params).getData().stream().map(Task::getId).toList();
    assertTrue(listed.contains(columnTask.getId()), "The table lists its column's task");
    assertFalse(
        listed.contains(otherColumnTask.getId()), "Another table's column task is not listed");
    assertEquals(
        1,
        SdkClients.adminClient()
            .tasks()
            .getCountByAboutEntity(table.getFullyQualifiedName())
            .getTotal(),
        "The table's count includes its column's task and not another table's");

    List<UUID> searched = searchTaskIdsAbout(table.getFullyQualifiedName(), columnTask.getName());
    assertTrue(searched.contains(columnTask.getId()), "Search about the table finds it");
    assertFalse(searched.contains(otherColumnTask.getId()));
  }

  private Task createColumnDescriptionTask(TestNamespace ns, String name, Table table) {
    String columnName = table.getColumns().getFirst().getName();
    return createEntity(
        new CreateTask()
            .withName(ns.prefix(name))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(
                "<#E::table::%s::columns::%s>"
                    .formatted(table.getFullyQualifiedName(), columnName)));
  }

  @Test
  void testTaskUpdatePreservesAboutReference(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("preserve-about"))
            .withDescription("Ensure task updates keep the target entity linkage")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task created = createEntity(request);
    created.setAssignees(List.of(shared.USER2_REF));

    SdkClients.adminClient().tasks().update(created.getId().toString(), created);

    Task fetched =
        SdkClients.adminClient()
            .tasks()
            .get(created.getId().toString(), "about,assignees,createdBy,domains");

    assertNotNull(fetched.getAbout(), "Updated task should still have an about reference");
    assertEquals(
        table.getFullyQualifiedName(),
        fetched.getAbout().getFullyQualifiedName(),
        "Updated task should still point to the original entity");
    assertEquals(
        List.of(shared.USER2.getFullyQualifiedName()),
        fetched.getAssignees().stream().map(EntityReference::getFullyQualifiedName).toList(),
        "Updated task assignees should be persisted");

    ListParams params = new ListParams();
    params.addFilter("aboutEntity", table.getFullyQualifiedName());
    ListResponse<Task> filtered = SdkClients.adminClient().tasks().list(params);

    assertTrue(
        filtered.getData().stream().anyMatch(task -> task.getId().equals(created.getId())),
        "Updated task should still be returned by aboutEntity filtering");
  }

  @Test
  void testGetCountByCreatedBy(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("createdby-count"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval);

    SdkClients.user1Client().tasks().create(request);

    TaskCount count =
        SdkClients.adminClient().tasks().getCount(null, shared.USER1.getFullyQualifiedName(), null);

    assertTrue(count.getTotal() >= 1, "Should have at least 1 task created by user1");
  }

  @Test
  void testGetCountByAssignee(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("assignee-count"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAssignees(List.of(shared.USER2.getFullyQualifiedName()));

    SdkClients.adminClient().tasks().create(request);

    TaskCount count =
        SdkClients.adminClient().tasks().getCount(shared.USER2.getFullyQualifiedName(), null, null);

    assertTrue(count.getTotal() >= 1, "Should have at least 1 task assigned to user2");
  }

  @Test
  void testGetCountSupportsViewAndDomainFilter(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();

    Domain domainA = createDomain(ns, "count-view-domain-a");
    Domain domainB = createDomain(ns, "count-view-domain-b");

    Table tableInDomainA =
        createTableWithDomainAndOwners(ns, domainA.getEntityReference(), List.of(shared.USER1_REF));
    Table tableInDomainB =
        createTableWithDomainAndOwners(ns, domainB.getEntityReference(), List.of(shared.USER1_REF));

    SdkClients.user1Client()
        .tasks()
        .create(
            createTaskRequestAboutTable(ns, "count-view-domain-task-a", tableInDomainA)
                .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    SdkClients.user1Client()
        .tasks()
        .create(
            createTaskRequestAboutTable(ns, "count-view-domain-task-b", tableInDomainB)
                .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));

    TaskCount assignedDomainACount =
        SdkClients.user1Client()
            .tasks()
            .getCount(null, null, null, "assigned", domainA.getFullyQualifiedName());
    TaskCount createdDomainACount =
        SdkClients.user1Client()
            .tasks()
            .getCount(null, null, null, "created", domainA.getFullyQualifiedName());
    TaskCount ownedDomainACount =
        SdkClients.user1Client()
            .tasks()
            .getCount(null, null, null, "owned", domainA.getFullyQualifiedName());
    TaskCount entityDomainACount =
        SdkClients.user1Client()
            .tasks()
            .getCount(
                null,
                null,
                tableInDomainA.getFullyQualifiedName(),
                "entity",
                domainA.getFullyQualifiedName());
    TaskCount mismatchedEntityCount =
        SdkClients.user1Client()
            .tasks()
            .getCount(
                null,
                null,
                tableInDomainB.getFullyQualifiedName(),
                "entity",
                domainA.getFullyQualifiedName());

    assertEquals(1, assignedDomainACount.getTotal(), "Assigned count should be domain scoped");
    assertEquals(1, createdDomainACount.getTotal(), "Created count should be domain scoped");
    assertEquals(1, ownedDomainACount.getTotal(), "Owned count should be domain scoped");
    assertEquals(1, entityDomainACount.getTotal(), "Entity count should include matching domain");
    assertEquals(
        0,
        mismatchedEntityCount.getTotal(),
        "Entity count should exclude tasks when domain filter does not match");
  }

  @Test
  void testVisibleEndpointAndAllViewCountReturnVisibleTaskUnion(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = createDomain(ns, "visible-view-domain");

    Table ownedOnlyTable =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER1_REF));
    Table assignedOnlyTable =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER2_REF));
    Table invisibleTable =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER2_REF));

    Task ownedOnlyTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "visible-owned-only", ownedOnlyTable)
                    .withAssignees(List.of(shared.USER2.getFullyQualifiedName())));
    Task assignedOnlyTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "visible-assigned-only", assignedOnlyTable)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    Task bothVisibleTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "visible-both", ownedOnlyTable)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    Task invisibleTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "visible-hidden", invisibleTable)
                    .withAssignees(List.of(shared.USER2.getFullyQualifiedName())));

    ListResponse<Task> visibleTasks =
        SdkClients.user1Client()
            .tasks()
            .listVisible(null, "open", domain.getFullyQualifiedName(), "about,assignees,domains");
    TaskCount visibleCount =
        SdkClients.user1Client()
            .tasks()
            .getCount(null, null, null, "all", domain.getFullyQualifiedName());

    assertTrue(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(ownedOnlyTask.getId())),
        "Visible tasks should include owned-only tasks");
    assertTrue(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(assignedOnlyTask.getId())),
        "Visible tasks should include assigned-only tasks");
    assertTrue(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(bothVisibleTask.getId())),
        "Visible tasks should include tasks that are both assigned and owned");
    assertFalse(
        visibleTasks.getData().stream().anyMatch(t -> t.getId().equals(invisibleTask.getId())),
        "Visible tasks should exclude tasks that are neither assigned nor owned");
    assertEquals(3, visibleTasks.getData().size(), "Visible list should de-duplicate the union");
    assertEquals(3, visibleCount.getTotal(), "All-view count should match the visible task union");
    assertEquals(3, visibleCount.getOpen(), "All-view open count should match visible open tasks");
  }

  @Test
  void testVisibleEndpointSearchMatchesTextAsTyped(TestNamespace ns) throws Exception {
    SharedEntities shared = SharedEntities.get();
    Table table =
        createTableWithDomainAndOwners(
            ns, createDomain(ns, "visible-search-domain").getEntityReference(), List.of());
    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "visible-search", table)
                    .withDisplayName("Review the customer's order " + ns.prefix("search"))
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));

    // `q` is a bound LIKE value: an apostrophe must match as typed, not doubled.
    assertTrue(
        searchVisibleTaskIds("customer's order " + ns.prefix("search")).contains(task.getId()),
        "An apostrophe in the search text should match as typed");
    // `%` and `_` are escaped, so they cannot act as wildcards.
    assertFalse(
        searchVisibleTaskIds("%").contains(task.getId()), "A bare % should not match every task");
    assertFalse(
        searchVisibleTaskIds("no-such-task-" + ns.prefix("search")).contains(task.getId()),
        "Unrelated text should not match");
  }

  @Test
  void testListEndpointSearchesWithinEntity(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "list-search-domain");
    Table table = createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of());
    Table otherTable = createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of());
    String text = "Backfill refunds " + ns.prefix("search");
    Task match = createTaskWithDisplayName(ns, "list-search-match", table, text);
    Task noMatch = createTaskWithDisplayName(ns, "list-search-other", table, "Unrelated work");
    Task otherEntity = createTaskWithDisplayName(ns, "list-search-elsewhere", otherTable, text);

    List<UUID> found = searchTaskIdsAbout(table.getFullyQualifiedName(), text);

    assertTrue(found.contains(match.getId()), "A matching task on the entity is returned");
    assertFalse(found.contains(noMatch.getId()), "A task on the entity that does not match is not");
    assertFalse(
        found.contains(otherEntity.getId()), "A matching task on another entity is not returned");
    assertTrue(
        searchTaskIdsAbout(table.getFullyQualifiedName(), null)
            .containsAll(List.of(match.getId(), noMatch.getId())),
        "Without q the entity's tasks are all listed");
  }

  @Test
  void testListEndpointSearchPagesBothWays(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "list-search-paging-domain");
    Table table = createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of());
    String about = table.getFullyQualifiedName();
    String text = "Reconcile ledgers " + ns.prefix("paging");
    List<UUID> matching = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      matching.add(createTaskWithDisplayName(ns, "list-search-page-" + i, table, text).getId());
    }
    createTaskWithDisplayName(ns, "list-search-page-other", table, "Unrelated work");

    JsonNode first = searchPage(about, text, "after", null);
    JsonNode second = searchPage(about, text, "after", first.path("paging").path("after").asText());
    JsonNode third = searchPage(about, text, "after", second.path("paging").path("after").asText());
    List<UUID> forward = new ArrayList<>(pageIds(first));
    forward.addAll(pageIds(second));
    forward.addAll(pageIds(third));

    assertEquals(3, forward.size(), "Each page holds one match");
    assertTrue(forward.containsAll(matching), "Paging forward visits every match once");
    assertEquals(
        pageIds(second),
        pageIds(searchPage(about, text, "before", third.path("paging").path("before").asText())),
        "Paging back returns the previous page");
  }

  @Test
  void testListPagesNewestFirstBothWays(TestNamespace ns) throws Exception {
    final Domain domain = createDomain(ns, "list-order-domain");
    final Table table = createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of());
    final List<Task> created = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      created.add(createTaskWithDisplayName(ns, "list-order-" + i, table, "Order check " + i));
    }

    assertCreationOrderPaging(table.getFullyQualifiedName(), null, created);
  }

  @Test
  void testListPagesRecentTaskUpdates(TestNamespace ns) throws Exception {
    final Domain domain = createDomain(ns, "task-update-order-domain");
    final Table table = createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of());
    final Task stale = createTaskWithDisplayName(ns, "stale", table, "Stale task");
    final Task first = createTaskWithDisplayName(ns, "first", table, "Recent task first");
    final Task second = createTaskWithDisplayName(ns, "second", table, "Recent task second");
    for (Task task : List.of(stale, first, second)) {
      awaitTaskReadyForWorkflowResolution(task.getId());
    }
    final long updatedSince =
        SdkClients.adminClient().tasks().get(stale.getId().toString()).getUpdatedAt() + 1;
    Task secondUpdated =
        SdkClients.adminClient().tasks().addComment(second.getId().toString(), "Recent comment");
    Task firstUpdated =
        SdkClients.adminClient()
            .tasks()
            .addComment(first.getId().toString(), "New comment on older task");
    List<UUID> expected =
        List.of(firstUpdated, secondUpdated).stream()
            .sorted(
                Comparator.comparing(Task::getUpdatedAt)
                    .thenComparing(task -> task.getId().toString())
                    .reversed())
            .map(Task::getId)
            .toList();

    for (String query : List.of("", "Recent task")) {
      RequestOptions.Builder options =
          RequestOptions.builder()
              .queryParam("aboutEntity", table.getFullyQualifiedName())
              .queryParam("sortBy", "updatedAt")
              .queryParam("updatedSince", Long.toString(updatedSince))
              .queryParam("limit", "1");
      if (!query.isEmpty()) {
        options.queryParam("q", query);
      }
      RequestOptions baseOptions = options.build();
      JsonNode latest = taskListPage("/v1/tasks", baseOptions);
      assertEquals(List.of(expected.getFirst()), pageIds(latest));
      assertEquals(2, latest.path("paging").path("total").asInt());
      JsonNode next =
          taskListPage(
              "/v1/tasks",
              options.queryParam("after", latest.path("paging").path("after").asText()).build());
      assertEquals(List.of(expected.getLast()), pageIds(next));
      JsonNode back =
          taskListPage(
              "/v1/tasks",
              RequestOptions.builder()
                  .queryParams(baseOptions.getQueryParams())
                  .queryParam("before", next.path("paging").path("before").asText())
                  .build());
      assertEquals(pageIds(latest), pageIds(back));
    }
  }

  @Test
  void testListSearchPagesNewestFirstBothWays(TestNamespace ns) throws Exception {
    final Domain domain = createDomain(ns, "list-search-order-domain");
    final Table table = createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of());
    final String text = "Rotate credentials " + ns.prefix("order");
    final List<Task> matching = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      matching.add(createTaskWithDisplayName(ns, "list-search-order-" + i, table, text));
    }
    createTaskWithDisplayName(ns, "list-search-order-other", table, "Unrelated work");

    assertCreationOrderPaging(table.getFullyQualifiedName(), text, matching);
  }

  @Test
  void testScopedListsReturnNewestFirst(TestNamespace ns) throws Exception {
    final Domain domain = createDomain(ns, "scoped-order-domain");
    final ScopedOrderTasks tasks = createScopedOrderTasks(ns, domain);
    final String domainFqn = domain.getFullyQualifiedName();

    assertScopedListNewestFirst("/assigned", domainFqn, tasks.assigned());
    assertScopedListNewestFirst("/created", domainFqn, tasks.created());
    assertScopedListNewestFirst("/owned", domainFqn, tasks.all());
    assertScopedListNewestFirst("/visible", domainFqn, tasks.all());
  }

  @Test
  void testListRejectsNameCursorAndUnknownSortOrder(TestNamespace ns) {
    final NameCursor cursor = new NameCursor("TASK-00001", UUID.randomUUID().toString());
    final String nameCursor =
        Base64.getUrlEncoder()
            .encodeToString(JsonUtils.pojoToJson(cursor).getBytes(StandardCharsets.UTF_8));

    assertListRejects(
        "after", nameCursor, "A name cursor issued before creation-time paging is rejected");
    assertListRejects("sortOrder", "sideways", "An unknown sortOrder is rejected");
  }

  /** The cursor shape issued before task lists paged by creation time. */
  private record NameCursor(String name, String id) {}

  /**
   * Admin-filed tasks assigned to user1 reach /assigned and user1's own tasks reach /created. All
   * of them are about a user1-owned table, so /owned and /visible hold every one.
   */
  private record ScopedOrderTasks(List<Task> assigned, List<Task> created) {
    List<Task> all() {
      final List<Task> all = new ArrayList<>(assigned);
      all.addAll(created);
      return all;
    }
  }

  private ScopedOrderTasks createScopedOrderTasks(TestNamespace ns, Domain domain) {
    final Table ownedTable =
        createTableWithDomainAndOwners(
            ns, domain.getEntityReference(), List.of(SharedEntities.get().USER1_REF));
    final List<Task> assigned = new ArrayList<>();
    final List<Task> created = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      assigned.add(createTaskAssignedToUser1(ns, "scoped-order-assigned-" + i, ownedTable));
      created.add(createTaskAsUser1(ns, "scoped-order-created-" + i, ownedTable));
    }
    return new ScopedOrderTasks(assigned, created);
  }

  @Test
  void testDescriptionTaskAboutAnotherUserNeedsEditAllOnThatUser(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    String userName = "profileowner_" + UUID.randomUUID().toString().substring(0, 8);
    User profileOwner =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.om.org")
                    .withDescription("Original profile text"));
    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("user-profile-description"))
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout(entityLink("user", profileOwner.getFullyQualifiedName()))
                    .withAssignees(List.of(shared.USER2.getFullyQualifiedName()))
                    .withPayload(
                        new DescriptionUpdatePayload()
                            .withFieldPath("description")
                            .withCurrentDescription(profileOwner.getDescription())
                            .withNewDescription("Profile text from a task")));

    assertThrows(
        ForbiddenException.class,
        () ->
            SdkClients.user2Client()
                .tasks()
                .resolve(
                    task.getId().toString(),
                    new ResolveTask()
                        .withResolutionType(TaskResolutionType.Approved)
                        .withNewValue("Profile text from a task")));

    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
    assertEquals(
        "Original profile text",
        SdkClients.adminClient().users().get(profileOwner.getId().toString()).getDescription());
  }

  @Test
  void testResolvePayloadNamingDifferentAssigneesNeedsReassignTask(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String newDescription = "Description from a two-assignee task - " + ns.shortPrefix();
    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "payload-assignees", table)
                    .withAssignees(
                        List.of(
                            shared.USER2.getFullyQualifiedName(),
                            shared.USER3.getFullyQualifiedName()))
                    .withPayload(
                        new DescriptionUpdatePayload()
                            .withFieldPath("description")
                            .withCurrentDescription(table.getDescription())
                            .withNewDescription(newDescription)));

    assertThrows(
        ForbiddenException.class,
        () ->
            SdkClients.user2Client()
                .tasks()
                .resolve(
                    task.getId().toString(),
                    approvalWithAssignees(newDescription, List.of(shared.USER2))));

    Task unchanged = SdkClients.adminClient().tasks().get(task.getId().toString(), "assignees");
    assertEquals(TaskEntityStatus.Open, unchanged.getStatus());
    assertEquals(2, unchanged.getAssignees().size());

    Task resolved =
        SdkClients.user2Client()
            .tasks()
            .resolve(
                task.getId().toString(),
                approvalWithAssignees(newDescription, List.of(shared.USER3, shared.USER2)));
    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
  }

  @Test
  void testTaskTypeIsRefusedAndWorkflowBindingIsKeptOnPatch(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    Task task =
        SdkClients.user1Client()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "binding-fields", table)
                    .withPayload(
                        new DescriptionUpdatePayload()
                            .withFieldPath("description")
                            .withNewDescription("First proposal")));

    for (String patch :
        List.of(
            "[{\"op\":\"replace\",\"path\":\"/type\",\"value\":\"TagUpdate\"}]",
            "[{\"op\":\"replace\",\"path\":\"/category\",\"value\":\"Approval\"}]")) {
      InvalidRequestException refused =
          assertThrows(InvalidRequestException.class, () -> patchTaskAsUser1(task, patch), patch);
      assertTrue(
          refused.getMessage().contains("cannot be changed via PATCH"), refused.getMessage());
    }

    awaitTaskReadyForWorkflowResolution(task.getId());
    UUID workflowInstanceId =
        SdkClients.adminClient().tasks().get(task.getId().toString()).getWorkflowInstanceId();
    patchTaskAsUser1(
        task,
        ("[{\"op\":\"add\",\"path\":\"/payload/changeRequestId\",\"value\":\"%s\"},"
                + "{\"op\":\"remove\",\"path\":\"/workflowInstanceId\"},"
                + "{\"op\":\"replace\",\"path\":\"/payload/newDescription\",\"value\":\"Second proposal\"}]")
            .formatted(UUID.randomUUID()));

    Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "payload");
    JsonNode storedPayload = JsonUtils.valueToTree(stored.getPayload());
    assertEquals(TaskEntityType.DescriptionUpdate, stored.getType());
    assertEquals(workflowInstanceId, stored.getWorkflowInstanceId());
    assertTrue(storedPayload.path("changeRequestId").isMissingNode(), storedPayload.toString());
    assertEquals("Second proposal", storedPayload.path("newDescription").asText());
  }

  @Test
  void testFilingAnApprovalTaskAboutAnEntityNeedsEditAllOnIt(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    // The owner holds EditAll on the table through the organization's owner rule.
    Table table = createTableWithDomainAndOwners(ns, null, List.of(shared.USER3_REF));
    String user1 = shared.USER1.getFullyQualifiedName();

    for (TaskEntityType type :
        List.of(TaskEntityType.GlossaryApproval, TaskEntityType.RequestApproval)) {
      CreateTask request =
          new CreateTask()
              .withName(ns.prefix("approval-filing-" + type.value()))
              .withCategory(TaskCategory.Approval)
              .withType(type)
              .withAbout(entityLink("table", table.getFullyQualifiedName()))
              .withAssignees(List.of(user1));

      assertThrows(
          ForbiddenException.class,
          () -> SdkClients.user2Client().tasks().create(request),
          type.value());
      assertNotNull(SdkClients.user3Client().tasks().create(request).getId(), type.value());
    }
  }

  @Test
  void testTagTaskFieldMustBeATaggedFieldOfItsEntity(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());

    InvalidRequestException unknownField =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .tasks()
                    .create(
                        tagTaskRequest(ns, "unknown-field", table, "columns.no_such_column.tags")));
    assertTrue(unknownField.getMessage().contains("names no field"), unknownField.getMessage());

    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(tagTaskRequest(ns, "removed-field", table, "columns.created_at.tags"));
    awaitTaskReadyForWorkflowResolution(task.getId());
    SdkClients.adminClient()
        .tables()
        .patch(
            table.getId().toString(),
            JsonUtils.readTree("[{\"op\":\"remove\",\"path\":\"/columns/2\"}]"));

    InvalidRequestException removedField =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .tasks()
                    .resolve(
                        task.getId().toString(),
                        new ResolveTask().withResolutionType(TaskResolutionType.Approved)));
    assertTrue(removedField.getMessage().contains("names no field"), removedField.getMessage());
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());

    Task rejected =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("The column is gone"));
    assertEquals(TaskEntityStatus.Rejected, rejected.getStatus());
  }

  /**
   * The UI approves a TagUpdate with newValue set to the previewed final list (currentTags minus
   * tagsToRemove plus tagsToAdd). A Replace inside a mutually exclusive classification must leave
   * only the new tag on the column.
   */
  @Test
  void testApproveColumnTagReplaceWithNewValueLeavesOnlyTheNewTag(TestNamespace ns) {
    List<TagLabel> tags = createClassificationTags(ns, "replace-me", true, "a", "b");
    TagLabel original = tags.get(0);
    TagLabel replacement = tags.get(1);
    Table table = createTableWithFirstColumnTags(ns, List.of(original));
    String fieldPath = "columns.%s.tags".formatted(table.getColumns().get(0).getName());

    Map<String, Object> payload =
        tagUpdatePayload(
            fieldPath, "Replace", List.of(original), List.of(replacement), List.of(original));
    Task resolved = approveTagUpdateAsTheUiDoes(ns, "tag-replace", table, payload, replacement);

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertEquals(
        List.of(replacement.getTagFQN()),
        firstColumnTagFqns(table),
        "Replace must swap the tag, not add next to it");
  }

  /**
   * The column's tag was swapped for another tag of the same mutually exclusive classification
   * after the task was filed. Approving the task applies the reviewer's tag in its place instead of
   * failing on the conflict.
   */
  @Test
  void testApproveColumnTagReplaceAfterAConcurrentSwapAppliesTheApprovedTag(TestNamespace ns) {
    List<TagLabel> tags = createClassificationTags(ns, "swap-me", true, "a", "b", "c");
    TagLabel original = tags.get(0);
    TagLabel replacement = tags.get(1);
    TagLabel swappedIn = tags.get(2);
    Table table = createTableWithFirstColumnTags(ns, List.of(original));
    String fieldPath = "columns.%s.tags".formatted(table.getColumns().get(0).getName());

    Map<String, Object> payload =
        tagUpdatePayload(
            fieldPath, "Replace", List.of(original), List.of(replacement), List.of(original));
    Task task = createTagUpdateTask(ns, "tag-swap", table, payload);
    setFirstColumnTags(table, List.of(swappedIn));
    Task resolved = resolveAsTheUiDoes(task, payload, replacement);

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertEquals(List.of(replacement.getTagFQN()), firstColumnTagFqns(table));
  }

  /**
   * A Remove approved from the UI must drop the removed tag, and a tag added to the column after
   * the task was filed is not the reviewer's to drop.
   */
  @Test
  void testApproveColumnTagRemoveWithNewValueDropsOnlyTheRemovedTag(TestNamespace ns) {
    List<TagLabel> tags = createClassificationTags(ns, "remove", false, "kept", "dropped", "later");
    TagLabel kept = tags.get(0);
    TagLabel dropped = tags.get(1);
    TagLabel addedLater = tags.get(2);
    Table table = createTableWithFirstColumnTags(ns, List.of(kept, dropped));
    String fieldPath = "columns.%s.tags".formatted(table.getColumns().get(0).getName());

    Map<String, Object> payload =
        tagUpdatePayload(fieldPath, "Remove", List.of(kept, dropped), List.of(), List.of(dropped));
    Task task = createTagUpdateTask(ns, "tag-remove", table, payload);
    setFirstColumnTags(table, List.of(kept, dropped, addedLater));
    Task resolved = resolveAsTheUiDoes(task, payload, kept);

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertEquals(
        List.of(kept.getTagFQN(), addedLater.getTagFQN()),
        firstColumnTagFqns(table),
        "Remove must drop the removed tag and keep the tag added after the task");
  }

  /**
   * A task filed through the API without a currentTags snapshot records nothing the reviewer saw,
   * so resolving it with newValue adds the approved tags and leaves the column's other tags alone.
   */
  @Test
  void testApproveColumnTagAddWithoutSnapshotKeepsTheColumnsOtherTags(TestNamespace ns) {
    List<TagLabel> tags = createClassificationTags(ns, "no-snapshot", false, "x", "y", "z");
    Table table = createTableWithFirstColumnTags(ns, List.of(tags.get(0), tags.get(1)));
    String fieldPath = "columns.%s.tags".formatted(table.getColumns().get(0).getName());

    Task task =
        createTagUpdateTask(
            ns,
            "tag-no-snapshot",
            table,
            Map.of("fieldPath", fieldPath, "operation", "Add", "tagsToAdd", List.of(tags.get(2))));
    Task resolved =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue(JsonUtils.pojoToJson(List.of(tags.get(2)))));

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    assertEquals(
        tags.stream().map(TagLabel::getTagFQN).sorted().toList(), firstColumnTagFqns(table));
  }

  private static List<TagLabel> createClassificationTags(
      TestNamespace ns, String name, boolean mutuallyExclusive, String... tagNames) {
    Classification classification =
        SdkClients.adminClient()
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.prefix(name))
                    .withDescription("TagUpdate resolution test classification")
                    .withMutuallyExclusive(mutuallyExclusive));
    return Arrays.stream(tagNames)
        .map(
            tagName ->
                SdkClients.adminClient()
                    .tags()
                    .create(
                        new CreateTag()
                            .withName(tagName)
                            .withDescription("TagUpdate resolution test tag")
                            .withClassification(classification.getName())))
        .map(
            tag ->
                new TagLabel()
                    .withTagFQN(tag.getFullyQualifiedName())
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withLabelType(TagLabel.LabelType.MANUAL)
                    .withState(TagLabel.State.CONFIRMED))
        .toList();
  }

  private static Table createTableWithFirstColumnTags(TestNamespace ns, List<TagLabel> tags) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());
    setFirstColumnTags(table, tags);
    return table;
  }

  private static void setFirstColumnTags(Table table, List<TagLabel> tags) {
    String patch =
        "[{\"op\":\"add\",\"path\":\"/columns/0/tags\",\"value\":%s}]"
            .formatted(JsonUtils.pojoToJson(tags));
    SdkClients.adminClient().tables().patch(table.getId().toString(), JsonUtils.readTree(patch));
  }

  private static Map<String, Object> tagUpdatePayload(
      String fieldPath,
      String operation,
      List<TagLabel> currentTags,
      List<TagLabel> tagsToAdd,
      List<TagLabel> tagsToRemove) {
    return Map.of(
        "fieldPath", fieldPath,
        "operation", operation,
        "currentTags", currentTags,
        "tagsToAdd", tagsToAdd,
        "tagsToRemove", tagsToRemove);
  }

  private static Task createTagUpdateTask(
      TestNamespace ns, String name, Table table, Map<String, Object> payload) {
    return SdkClients.adminClient()
        .tasks()
        .create(
            new CreateTask()
                .withName(ns.prefix(name))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.TagUpdate)
                .withAbout(entityLink("table", table.getFullyQualifiedName()))
                .withPayload(payload));
  }

  private static Task approveTagUpdateAsTheUiDoes(
      TestNamespace ns,
      String name,
      Table table,
      Map<String, Object> payload,
      TagLabel... finalTags) {
    return resolveAsTheUiDoes(createTagUpdateTask(ns, name, table, payload), payload, finalTags);
  }

  // The UI resolves with the payload and newValue = the previewed final list
  // (TaskFormSchemaUtils.mergeResolutionTags).
  private static Task resolveAsTheUiDoes(
      Task task, Map<String, Object> payload, TagLabel... finalTags) {
    return SdkClients.adminClient()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Approved)
                .withNewValue(JsonUtils.pojoToJson(List.of(finalTags)))
                .withPayload(JsonUtils.convertValue(payload, Payload.class)));
  }

  private static List<String> firstColumnTagFqns(Table table) {
    Table updated =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns,tags");
    return listOrEmpty(updated.getColumns().get(0).getTags()).stream()
        .map(TagLabel::getTagFQN)
        .sorted()
        .toList();
  }

  private static CreateTask tagTaskRequest(
      TestNamespace ns, String name, Table table, String fieldPath) {
    TagLabel tag =
        new TagLabel()
            .withTagFQN("PersonalData.Personal")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    return new CreateTask()
        .withName(ns.prefix(name))
        .withCategory(TaskCategory.MetadataUpdate)
        .withType(TaskEntityType.TagUpdate)
        .withAbout(entityLink("table", table.getFullyQualifiedName()))
        .withPayload(
            Map.of(
                "fieldPath",
                fieldPath,
                "tagsToAdd",
                List.of(tag),
                "tagsToRemove",
                List.of(),
                "currentTags",
                List.of(),
                "operation",
                "Add"));
  }

  private static ResolveTask approvalWithAssignees(String newValue, List<User> assignees) {
    List<Map<String, String>> references =
        assignees.stream()
            .map(
                user ->
                    Map.of("id", user.getId().toString(), "type", "user", "name", user.getName()))
            .toList();
    return new ResolveTask()
        .withResolutionType(TaskResolutionType.Approved)
        .withNewValue(newValue)
        .withPayload(JsonUtils.convertValue(Map.of("assignees", references), Payload.class));
  }

  private static void patchTaskAsUser1(Task task, String patch) {
    SdkClients.user1Client()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tasks/" + task.getId(),
            patch,
            org.openmetadata.sdk.network.RequestOptions.builder()
                .header("Content-Type", "application/json-patch+json")
                .build());
  }

  private Task createTaskAssignedToUser1(TestNamespace ns, String name, Table table) {
    final String user1 = SharedEntities.get().USER1.getFullyQualifiedName();
    return SdkClients.adminClient()
        .tasks()
        .create(createTaskRequestAboutTable(ns, name, table).withAssignees(List.of(user1)));
  }

  private Task createTaskAsUser1(TestNamespace ns, String name, Table table) {
    return SdkClients.user1Client().tasks().create(createTaskRequestAboutTable(ns, name, table));
  }

  /**
   * Lists one of user1's scoped endpoints within the test's own domain, so tasks other concurrent
   * tests file for user1 cannot satisfy or break the check, and requires every expected task on
   * the page in non-increasing createdAt order.
   */
  private static void assertScopedListNewestFirst(
      String path, String domainFqn, List<Task> expected) throws Exception {
    final JsonNode page = listAsUser1InDomain(path, domainFqn);

    assertTrue(
        pageIds(page).containsAll(expected.stream().map(Task::getId).toList()),
        "%s lists every task filed for this test".formatted(path));
    assertNewestFirst(createdAtsOf(page), "%s lists the newest task first".formatted(path));
  }

  private static JsonNode listAsUser1InDomain(String path, String domainFqn) throws Exception {
    final RequestOptions options =
        RequestOptions.builder().queryParam("domain", domainFqn).queryParam("limit", "100").build();
    final String response =
        SdkClients.user1Client()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/tasks" + path, null, options);
    return JsonUtils.readTree(response);
  }

  private static List<Long> createdAtsOf(JsonNode page) {
    final List<Long> createdAts = new ArrayList<>();
    page.path("data").forEach(node -> createdAts.add(node.path("createdAt").asLong()));
    return createdAts;
  }

  private static void assertNewestFirst(List<Long> createdAts, String message) {
    assertEquals(
        createdAts.stream().sorted(Comparator.reverseOrder()).toList(), createdAts, message);
  }

  private static void assertListRejects(String param, String value, String message) {
    final RequestOptions options = RequestOptions.builder().queryParam(param, value).build();
    assertThrows(InvalidRequestException.class, () -> taskListPage("/v1/tasks", options), message);
  }

  /**
   * Walks the tasks about one entity a row at a time in both orders and checks each walk, and a
   * step back from its last page, against the creation times of {@code expected}.
   */
  private void assertCreationOrderPaging(String aboutEntity, String query, List<Task> expected)
      throws Exception {
    final List<JsonNode> descPages = walkTaskPages(aboutEntity, query, null);
    final List<JsonNode> ascPages = walkTaskPages(aboutEntity, query, SORT_ORDER_ASC);
    final List<UUID> newestFirst = idsOf(descPages);

    assertVisitsNewestFirst(expected, newestFirst);
    assertEquals(newestFirst.reversed(), idsOf(ascPages), "sortOrder=asc lists the oldest first");
    assertPagesBackTo(aboutEntity, query, null, descPages);
    assertPagesBackTo(aboutEntity, query, SORT_ORDER_ASC, ascPages);
  }

  /**
   * Rows created in the same millisecond are ordered by id under the database's collation, so the
   * walk is checked on createdAt rather than against a Java id sort.
   */
  private static void assertVisitsNewestFirst(List<Task> expected, List<UUID> visited) {
    final Map<UUID, Long> createdAtById =
        expected.stream().collect(Collectors.toMap(Task::getId, Task::getCreatedAt));

    assertEquals(expected.size(), visited.size(), "Paging visits every task exactly once");
    assertEquals(createdAtById.keySet(), Set.copyOf(visited), "Paging visits every task once");
    assertNewestFirst(
        visited.stream().map(createdAtById::get).toList(),
        "Default order lists the newest task first");
  }

  private void assertPagesBackTo(
      String aboutEntity, String query, String sortOrder, List<JsonNode> pages) throws Exception {
    final RequestOptions.Builder options = orderedPageOptions(aboutEntity, query, sortOrder);
    options.queryParam("before", pages.getLast().path("paging").path("before").asText());
    assertEquals(
        pageIds(pages.get(pages.size() - 2)),
        pageIds(taskListPage("/v1/tasks", options.build())),
        "Paging back from the last page returns the one before it");
  }

  private List<JsonNode> walkTaskPages(String aboutEntity, String query, String sortOrder)
      throws Exception {
    final List<JsonNode> pages = new ArrayList<>();
    String after = null;
    do {
      final RequestOptions.Builder options = orderedPageOptions(aboutEntity, query, sortOrder);
      if (after != null) {
        options.queryParam("after", after);
      }
      final JsonNode page = taskListPage("/v1/tasks", options.build());
      pages.add(page);
      after = page.path("paging").path("after").asText(null);
    } while (after != null && pages.size() < 10);
    return pages;
  }

  private static RequestOptions.Builder orderedPageOptions(
      String aboutEntity, String query, String sortOrder) {
    final RequestOptions.Builder options =
        RequestOptions.builder().queryParam("aboutEntity", aboutEntity).queryParam("limit", "1");
    if (query != null) {
      options.queryParam("q", query);
    }
    if (sortOrder != null) {
      options.queryParam("sortOrder", sortOrder);
    }
    return options;
  }

  private static List<UUID> idsOf(List<JsonNode> pages) {
    return pages.stream().flatMap(page -> pageIds(page).stream()).toList();
  }

  private static JsonNode taskListPage(String path, RequestOptions options) throws Exception {
    final String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, path, null, options);
    return JsonUtils.readTree(response);
  }

  private JsonNode searchPage(String aboutEntity, String query, String cursorParam, String cursor)
      throws Exception {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("aboutEntity", aboutEntity)
            .queryParam("q", query)
            .queryParam("limit", "1");
    if (cursor != null) {
      options.queryParam(cursorParam, cursor);
    }
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/tasks", null, options.build());
    return JsonUtils.readTree(response);
  }

  private static List<UUID> pageIds(JsonNode page) {
    List<UUID> ids = new ArrayList<>();
    page.path("data").forEach(node -> ids.add(UUID.fromString(node.path("id").asText())));
    return ids;
  }

  private Task createTaskWithDisplayName(
      TestNamespace ns, String name, Table table, String displayName) {
    return SdkClients.adminClient()
        .tasks()
        .create(createTaskRequestAboutTable(ns, name, table).withDisplayName(displayName));
  }

  private static RequestOptions searchOptions(String aboutEntity, String query) {
    RequestOptions.Builder options =
        RequestOptions.builder().queryParam("aboutEntity", aboutEntity).queryParam("limit", "100");
    if (query != null) {
      options.queryParam("q", query);
    }
    return options.build();
  }

  private List<UUID> searchTaskIdsAbout(String aboutEntity, String query) throws Exception {
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/tasks", null, searchOptions(aboutEntity, query));
    List<UUID> ids = new ArrayList<>();
    JsonUtils.readTree(response)
        .path("data")
        .forEach(node -> ids.add(UUID.fromString(node.path("id").asText())));
    return ids;
  }

  private List<UUID> searchVisibleTaskIds(String query) throws Exception {
    String response =
        SdkClients.user1Client()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/tasks/visible",
                null,
                RequestOptions.builder()
                    .queryParam("q", query)
                    .queryParam("statusGroup", "open")
                    .queryParam("limit", "100")
                    .build());
    List<UUID> ids = new ArrayList<>();
    JsonUtils.readTree(response)
        .path("data")
        .forEach(node -> ids.add(UUID.fromString(node.path("id").asText())));
    return ids;
  }

  @Test
  void testScopedTaskEndpointsHonorTimeRange(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Domain domain = createDomain(ns, "time-range-domain");
    Table ownedTable =
        createTableWithDomainAndOwners(ns, domain.getEntityReference(), List.of(shared.USER1_REF));

    Task assignedTask =
        SdkClients.adminClient()
            .tasks()
            .create(
                createTaskRequestAboutTable(ns, "time-range-assigned", ownedTable)
                    .withAssignees(List.of(shared.USER1.getFullyQualifiedName())));
    Task createdTask =
        SdkClients.user1Client()
            .tasks()
            .create(createTaskRequestAboutTable(ns, "time-range-created", ownedTable));

    // assignedTask is visible to user1 both via /visible and /owned (about a
    // user1-owned table); createdTask exercises /created (createdBy user1). Scoped to this
    // test's domain so tasks other concurrent tests give user1 cannot move total vs page.
    assertTimeRangeFilters(
        (startTs, endTs) ->
            SdkClients.user1Client()
                .tasks()
                .listVisible(
                    null,
                    null,
                    domain.getFullyQualifiedName(),
                    "assignees,about",
                    1000,
                    startTs,
                    endTs),
        assignedTask.getId(),
        assignedTask.getCreatedAt());
    assertTimeRangeFilters(
        (startTs, endTs) ->
            SdkClients.user1Client()
                .tasks()
                .listOwned(
                    null, null, domain.getFullyQualifiedName(), "about", 1000, startTs, endTs),
        assignedTask.getId(),
        assignedTask.getCreatedAt());
    assertTimeRangeFilters(
        (startTs, endTs) ->
            SdkClients.user1Client()
                .tasks()
                .listCreated(
                    null, null, domain.getFullyQualifiedName(), "about", 1000, startTs, endTs),
        createdTask.getId(),
        createdTask.getCreatedAt());

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.user1Client()
                .tasks()
                .listVisible(null, null, null, null, null, 2000L, 1000L),
        "Inverted startTs > endTs should return 400");
  }

  private void assertTimeRangeFilters(
      BiFunction<Long, Long, ListResponse<Task>> lister, UUID taskId, long createdAt) {
    ListResponse<Task> inRange = lister.apply(createdAt - 1000, createdAt + 1000);
    assertTrue(
        inRange.getData().stream().anyMatch(t -> t.getId().equals(taskId)),
        "Task should appear when its createdAt is inside the window");
    assertEquals(
        inRange.getData().size(),
        inRange.getTotal(),
        "paging.total must reflect the time-filtered rows, not an unfiltered count");

    ListResponse<Task> boundary = lister.apply(createdAt, createdAt);
    assertTrue(
        boundary.getData().stream().anyMatch(t -> t.getId().equals(taskId)),
        "Task should appear when the window bounds equal its createdAt (bounds are inclusive)");

    ListResponse<Task> pastRange = lister.apply(createdAt - 5000, createdAt - 1000);
    assertFalse(
        pastRange.getData().stream().anyMatch(t -> t.getId().equals(taskId)),
        "Task should be excluded when the window ends before its createdAt (endTs upper bound)");

    ListResponse<Task> futureRange = lister.apply(createdAt + 1000, createdAt + 5000);
    assertFalse(
        futureRange.getData().stream().anyMatch(t -> t.getId().equals(taskId)),
        "Task should be excluded when the window starts after its createdAt (startTs lower bound)");
  }

  // ==================== Entity Change Application Tests ====================

  @Test
  void testResolveTagUpdateTaskAppliesTags(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    // Verify table has no tags initially
    Table initialTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "tags");
    assertTrue(
        initialTable.getTags() == null || initialTable.getTags().isEmpty(),
        "Table should have no tags initially");

    // Create a TagUpdate task with tags to add
    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PersonalData.Personal")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("Personal"));

    Map<String, Object> payload =
        Map.of("tagsToAdd", tagsToAdd, "operation", "Add", "currentTags", List.of());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("tag-update-apply"))
            .withDescription("Add PersonalData.Personal tag to table")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TagUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    // Resolve the task with approval
    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved - apply tags");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    // Verify tags were applied to the table
    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "tags");

    assertNotNull(updatedTable.getTags(), "Table should have tags after task resolution");
    assertTrue(
        updatedTable.getTags().stream()
            .anyMatch(tag -> "PersonalData.Personal".equals(tag.getTagFQN())),
        "Table should have PersonalData.Personal tag");
  }

  @Test
  void testResolveColumnTagUpdateBumpsVersionAndRecordsChangeDescription(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());
    String columnName = table.getColumns().get(0).getName();
    String fieldPath = "columns." + columnName + ".tags";
    Double initialVersion = table.getVersion();
    long resolveStartTs = System.currentTimeMillis();

    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PersonalData.Personal")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("Personal"));

    Map<String, Object> payloadMap =
        Map.of(
            "fieldPath",
            fieldPath,
            "tagsToAdd",
            tagsToAdd,
            "tagsToRemove",
            List.of(),
            "currentTags",
            List.of(),
            "operation",
            "Add");
    Payload resolvePayload = JsonUtils.convertValue(payloadMap, Payload.class);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("col-tag-update-audit"))
            .withDescription("Add tag to column and expect versioned audit")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TagUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payloadMap);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(JsonUtils.pojoToJson(tagsToAdd))
            .withPayload(resolvePayload)
            .withComment("Approved - apply column tag");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);
    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient()
            .tables()
            .getByName(table.getFullyQualifiedName(), "tags,columns,changeDescription");

    assertTrue(
        updatedTable.getVersion() > initialVersion,
        "Column-level TagUpdate must bump the entity version: "
            + initialVersion
            + " -> "
            + updatedTable.getVersion());

    assertNotNull(
        updatedTable.getChangeDescription(),
        "Column-level TagUpdate must populate changeDescription");
    boolean columnTagsInAdded =
        updatedTable.getChangeDescription().getFieldsAdded().stream()
            .anyMatch(f -> fieldPath.equals(f.getName()));
    assertTrue(
        columnTagsInAdded,
        "changeDescription.fieldsAdded must record '"
            + fieldPath
            + "'; got: "
            + updatedTable.getChangeDescription().getFieldsAdded());

    List<TagLabel> columnTags = updatedTable.getColumns().get(0).getTags();
    assertNotNull(columnTags, "Column should have tags after task resolution");
    assertTrue(
        columnTags.stream().anyMatch(t -> "PersonalData.Personal".equals(t.getTagFQN())),
        "Column must carry the applied tag");
    assertTrue(
        columnTags.stream()
            .filter(t -> "PersonalData.Personal".equals(t.getTagFQN()))
            .findFirst()
            .map(t -> "admin".equals(t.getAppliedBy()))
            .orElse(false),
        "Applied tag must record appliedBy=admin (versioned path); got: " + columnTags);

    assertEquals(
        2,
        SdkClients.adminClient().tables().getVersionList(updatedTable.getId()).getVersions().size(),
        "Version history must contain both 0.1 (baseline) and the post-TagUpdate bump");

    assertOneUpdateBy("admin", "table", table.getFullyQualifiedName(), resolveStartTs);

    // Search by id (single UUID term) instead of fullyQualifiedName phrase — long dotted FQNs
    // can inflate the boolean-clause count under parallel test load and trip the shard-level
    // maxClauseCount limit ([search_phase_execution_exception] all shards failed).
    Awaitility.await("search index reflects column tag after TagUpdate")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              String searchJson =
                  SdkClients.adminClient()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/search/query",
                          null,
                          RequestOptions.builder()
                              .queryParam("index", "table_search_index")
                              .queryParam("q", "id:" + table.getId().toString())
                              .build());
              JsonNode search = JsonUtils.readTree(searchJson);
              JsonNode hits = search.path("hits").path("hits");
              assertTrue(hits.size() > 0, "Search hit for table must be present");
              JsonNode columns = hits.get(0).path("_source").path("columns");
              assertTrue(columns.size() > 0, "Search doc must include columns");
              JsonNode searchTags = columns.get(0).path("tags");
              boolean searchHasTag = false;
              for (JsonNode t : searchTags) {
                if ("PersonalData.Personal".equals(t.path("tagFQN").asText())) {
                  searchHasTag = true;
                  break;
                }
              }
              assertTrue(
                  searchHasTag,
                  "Column-level TagUpdate must reindex the parent table; got tags: " + searchTags);
            });
  }

  @Test
  void testResolveDescriptionUpdateTaskAppliesDescription(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    String newDescription = "Updated description from task resolution - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(table.getDescription())
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("desc-update-apply"))
            .withDescription("Update table description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved - apply description");

    long resolvedAt = System.currentTimeMillis();
    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable = SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName());

    assertEquals(
        newDescription,
        updatedTable.getDescription(),
        "Table description should be updated after task resolution");
    assertOneUpdateBy("admin", "table", table.getFullyQualifiedName(), resolvedAt);
    awaitOneAuditedUpdateBy("admin", "table", table.getFullyQualifiedName(), resolvedAt);
  }

  @Test
  void testResolveColumnDescriptionUpdateTaskAppliesDescription(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());

    String columnName = table.getColumns().get(0).getName();
    String newDescription = "Updated column description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("columns." + columnName + ".description")
            .withCurrentDescription(table.getColumns().get(0).getDescription())
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("col-desc-update"))
            .withDescription("Update column description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved - apply column description");

    long resolvedAt = System.currentTimeMillis();
    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns");

    String updatedColumnDesc =
        updatedTable.getColumns().stream()
            .filter(c -> c.getName().equals(columnName))
            .findFirst()
            .map(c -> c.getDescription())
            .orElse(null);

    assertEquals(
        newDescription,
        updatedColumnDesc,
        "Column description should be updated after task resolution");
    assertOneUpdateBy("admin", "table", table.getFullyQualifiedName(), resolvedAt);
  }

  @Test
  void testResolveDescriptionUpdateTaskOnATopicRecordsTheTopicsChange(TestNamespace ns) {
    Topic topic = TopicTestFactory.createSimple(ns);
    String newDescription = "Topic description from task resolution - " + ns.shortPrefix();

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("topic-desc-update"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("topic", topic.getFullyQualifiedName()))
            .withPayload(
                new org.openmetadata.schema.type.DescriptionUpdatePayload()
                    .withFieldPath("description")
                    .withCurrentDescription(topic.getDescription())
                    .withNewDescription(newDescription));
    Task task = SdkClients.adminClient().tasks().create(request);

    long resolvedAt = System.currentTimeMillis();
    SdkClients.adminClient()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Approved)
                .withNewValue(newDescription));

    assertEquals(
        newDescription,
        SdkClients.adminClient().topics().get(topic.getId().toString()).getDescription());
    assertOneUpdateBy("admin", "topic", topic.getFullyQualifiedName(), resolvedAt);
  }

  @Test
  void testRejectDescriptionUpdateTaskDoesNotApplyChanges(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    String originalDescription = table.getDescription();
    String newDescription = "This description should not be applied - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(originalDescription)
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("desc-update-reject"))
            .withDescription("Update table description - to be rejected")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Rejected)
            .withComment("Rejected - do not apply description");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Rejected, resolvedTask.getStatus());

    Table updatedTable = SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName());

    assertEquals(
        originalDescription,
        updatedTable.getDescription(),
        "Table description should remain unchanged after task rejection");
  }

  @Test
  void testResolveDescriptionUpdateTaskWithoutAvailableTransitions(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    String newDescription = "Fallback approval without transitions - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(table.getDescription())
            .withNewDescription(newDescription);

    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("desc-update-no-transitions"))
                    .withDescription("Update table description without materialized transitions")
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout(entityLink("table", table.getFullyQualifiedName()))
                    .withPayload(payload));

    awaitTaskReadyForWorkflowResolution(task.getId());
    Task taskWithoutTransitions =
        SdkClients.adminClient()
            .tasks()
            .get(
                task.getId().toString(),
                "assignees,reviewers,watchers,about,domains,comments,createdBy,payload");
    taskWithoutTransitions.setAvailableTransitions(List.of());
    Task updatedTask =
        SdkClients.adminClient()
            .tasks()
            .update(taskWithoutTransitions.getId().toString(), taskWithoutTransitions);

    Task resolvedTask =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                updatedTask.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue(newDescription)
                    .withComment("Approved without task transitions"));

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table refreshedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName());
    assertEquals(newDescription, refreshedTable.getDescription());
  }

  @Test
  void testRejectSuggestionTaskWithoutAvailableTransitions(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String originalDescription = table.getDescription();

    Map<String, Object> rawSuggestionPayload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "description",
            "suggestedValue", "Should be rejected",
            "source", "Agent",
            "confidence", 70.0);

    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("suggestion-reject-no-transitions"))
                    .withDescription("Reject suggestion without materialized transitions")
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.Suggestion)
                    .withAbout(entityLink("table", table.getFullyQualifiedName()))
                    .withPayload(rawSuggestionPayload));

    awaitTaskReadyForWorkflowResolution(task.getId());
    Task taskWithoutTransitions =
        SdkClients.adminClient()
            .tasks()
            .get(
                task.getId().toString(),
                "assignees,reviewers,watchers,about,domains,comments,createdBy,payload");
    taskWithoutTransitions.setAvailableTransitions(List.of());
    Task updatedTask =
        SdkClients.adminClient()
            .tasks()
            .update(taskWithoutTransitions.getId().toString(), taskWithoutTransitions);

    Task rejectedTask =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                updatedTask.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("Rejected without task transitions"));

    assertEquals(TaskEntityStatus.Rejected, rejectedTask.getStatus());

    Table refreshedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "description");
    assertEquals(originalDescription, refreshedTable.getDescription());
  }

  @Test
  void testRejectingTaskDoesNotApplyChanges(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    // Create a TagUpdate task
    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PersonalData.Personal")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("Personal"));

    Map<String, Object> payload =
        Map.of("tagsToAdd", tagsToAdd, "operation", "Add", "currentTags", List.of());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("tag-update-reject"))
            .withDescription("Tag update to be rejected")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TagUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    // Reject the task
    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Rejected)
            .withComment("Rejected - do not apply");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Rejected, resolvedTask.getStatus());

    // Verify tags were NOT applied
    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "tags");

    assertTrue(
        updatedTable.getTags() == null || updatedTable.getTags().isEmpty(),
        "Table should have no tags after task rejection");
  }

  // ==================== OwnershipUpdate Task Tests ====================

  @Test
  void testResolveOwnershipUpdateTaskAppliesOwners(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    org.openmetadata.schema.type.OwnershipUpdatePayload payload =
        new org.openmetadata.schema.type.OwnershipUpdatePayload()
            .withCurrentOwners(table.getOwners())
            .withNewOwners(List.of(shared.USER2_REF))
            .withReason("Transferring ownership for project handover");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("ownership-update-apply"))
            .withDescription("Transfer ownership to user2")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.OwnershipUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved - transfer ownership");

    long resolvedAt = System.currentTimeMillis();
    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "owners");

    assertNotNull(updatedTable.getOwners(), "Table should have owners after task resolution");
    assertTrue(
        updatedTable.getOwners().stream().anyMatch(o -> o.getName().equals(shared.USER2.getName())),
        "Table should have USER2 as owner after ownership update");
    assertOneUpdateBy("admin", "table", table.getFullyQualifiedName(), resolvedAt);
  }

  @Test
  void testRejectOwnershipUpdateTaskDoesNotApplyChanges(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    List<org.openmetadata.schema.type.EntityReference> originalOwners = table.getOwners();

    org.openmetadata.schema.type.OwnershipUpdatePayload payload =
        new org.openmetadata.schema.type.OwnershipUpdatePayload()
            .withCurrentOwners(originalOwners)
            .withNewOwners(List.of(shared.USER3_REF))
            .withReason("Should not be applied");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("ownership-update-reject"))
            .withDescription("Ownership update to be rejected")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.OwnershipUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Rejected)
            .withComment("Rejected - do not transfer ownership");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Rejected, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "owners");

    assertFalse(
        updatedTable.getOwners() != null
            && updatedTable.getOwners().stream()
                .anyMatch(o -> o.getName().equals(shared.USER3.getName())),
        "Table should NOT have USER3 as owner after rejection");
  }

  // ==================== TierUpdate Task Tests ====================

  @Test
  void testRejectTierUpdateTaskDoesNotApplyTier(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    TierUpdatePayload payload =
        new TierUpdatePayload()
            .withNewTier(
                new TagLabel()
                    .withTagFQN("Tier.Tier2")
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withLabelType(TagLabel.LabelType.MANUAL)
                    .withState(TagLabel.State.CONFIRMED)
                    .withName("Tier2"))
            .withReason("Should not be applied");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("tier-update-reject"))
            .withDescription("Tier update to be rejected")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TierUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    Task resolvedTask =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Rejected)
                    .withComment("Rejected - keep the current tier"));

    assertEquals(TaskEntityStatus.Rejected, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "tags");

    assertFalse(
        updatedTable.getTags() != null
            && updatedTable.getTags().stream()
                .anyMatch(tag -> "Tier.Tier2".equals(tag.getTagFQN())),
        "Table should NOT have Tier2 after rejection: " + updatedTable.getTags());
  }

  @Test
  void testResolveTierUpdateTaskReplacesTierAndRecordsChange(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    TagLabel currentTier =
        new TagLabel()
            .withTagFQN("Tier.Tier3")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED)
            .withName("Tier3");
    TagLabel newTier =
        new TagLabel()
            .withTagFQN("Tier.Tier1")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED)
            .withName("Tier1");

    Table table =
        Tables.create()
            .name(ns.prefix("tier_update_table"))
            .inSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))
            .withTags(List.of(currentTier))
            .execute();
    Double initialVersion = table.getVersion();

    TierUpdatePayload payload =
        new TierUpdatePayload()
            .withCurrentTier(currentTier)
            .withNewTier(newTier)
            .withReason("Promoting table to Tier1 for critical business data");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("tier-update-apply"))
            .withDescription("Update table tier to Tier1")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TierUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved - set tier to Tier1");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient()
            .tables()
            .getByName(table.getFullyQualifiedName(), "tags,changeDescription");

    List<String> tierFqns =
        updatedTable.getTags().stream()
            .map(TagLabel::getTagFQN)
            .filter(tagFqn -> tagFqn.startsWith("Tier."))
            .toList();
    assertEquals(List.of("Tier.Tier1"), tierFqns, "Approval must replace the existing tier");
    assertTrue(
        updatedTable.getVersion() > initialVersion,
        "TierUpdate approval must bump the entity version");
    assertNotNull(
        updatedTable.getChangeDescription(), "TierUpdate approval must populate changeDescription");
    assertTrue(
        updatedTable.getChangeDescription().getFieldsAdded().stream()
            .anyMatch(field -> "tags".equals(field.getName())),
        "changeDescription must record the new tier");
    assertTrue(
        updatedTable.getChangeDescription().getFieldsDeleted().stream()
            .anyMatch(field -> "tags".equals(field.getName())),
        "changeDescription must record the removed tier");

    String updatedDescription = "Description update after approved tier change";
    updatedTable.setDescription(updatedDescription);
    Table descriptionUpdated =
        SdkClients.adminClient().tables().update(updatedTable.getId().toString(), updatedTable);
    assertEquals(updatedDescription, descriptionUpdated.getDescription());
  }

  // ==================== DomainUpdate Task Tests ====================

  @Test
  void testResolveDomainUpdateTaskAppliesDomain(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    org.openmetadata.schema.type.EntityReference currentDomain =
        (table.getDomains() != null && !table.getDomains().isEmpty())
            ? table.getDomains().get(0)
            : null;

    org.openmetadata.schema.type.DomainUpdatePayload payload =
        new org.openmetadata.schema.type.DomainUpdatePayload()
            .withCurrentDomain(currentDomain)
            .withNewDomain(shared.DOMAIN.getEntityReference())
            .withReason("Assigning table to Engineering domain");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("domain-update-apply"))
            .withDescription("Assign table to domain")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DomainUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    assertEquals(TaskEntityStatus.Open, task.getStatus());
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved - assign to domain");

    long resolvedAt = System.currentTimeMillis();
    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "domains");

    assertNotNull(updatedTable.getDomains(), "Table should have domains after task resolution");
    assertFalse(updatedTable.getDomains().isEmpty(), "Table domains should not be empty");
    assertTrue(
        updatedTable.getDomains().stream()
            .anyMatch(d -> d.getFullyQualifiedName().equals(shared.DOMAIN.getFullyQualifiedName())),
        "Table domains should include the assigned domain");
    assertOneUpdateBy("admin", "table", table.getFullyQualifiedName(), resolvedAt);
  }

  @Test
  void testRejectDomainUpdateTaskDoesNotApplyChanges(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    org.openmetadata.schema.type.EntityReference originalDomain =
        (table.getDomains() != null && !table.getDomains().isEmpty())
            ? table.getDomains().get(0)
            : null;

    org.openmetadata.schema.type.DomainUpdatePayload payload =
        new org.openmetadata.schema.type.DomainUpdatePayload()
            .withCurrentDomain(originalDomain)
            .withNewDomain(shared.SUB_DOMAIN.getEntityReference())
            .withReason("Should not be applied");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("domain-update-reject"))
            .withDescription("Domain update to be rejected")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DomainUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Rejected)
            .withComment("Rejected - do not change domain");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Rejected, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "domains");

    if (originalDomain == null) {
      assertTrue(
          updatedTable.getDomains() == null
              || updatedTable.getDomains().isEmpty()
              || updatedTable.getDomains().stream()
                  .noneMatch(
                      d ->
                          d.getFullyQualifiedName()
                              .equals(shared.SUB_DOMAIN.getFullyQualifiedName())),
          "Table should NOT have SUB_DOMAIN after rejection");
    }
  }

  // ==================== Topic Entity Tests ====================

  @Test
  void testResolveTopicDescriptionUpdateTask(TestNamespace ns) {
    MessagingService service = MessagingServiceTestFactory.createKafka(ns);

    CreateTopic topicRequest = new CreateTopic();
    topicRequest.setName(ns.prefix("topic_desc_task"));
    topicRequest.setService(service.getFullyQualifiedName());
    topicRequest.setPartitions(1);
    topicRequest.setDescription("Original topic description");

    Topic topic = SdkClients.adminClient().topics().create(topicRequest);

    String newDescription = "Updated topic description from task - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(topic.getDescription())
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("topic-desc-update"))
            .withDescription("Update topic description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("topic", topic.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Topic updatedTopic = SdkClients.adminClient().topics().getByName(topic.getFullyQualifiedName());

    assertEquals(newDescription, updatedTopic.getDescription());
  }

  @Test
  void testResolveTopicSchemaFieldDescriptionUpdateTask(TestNamespace ns) {
    MessagingService service = MessagingServiceTestFactory.createKafka(ns);

    List<Field> schemaFields =
        Arrays.asList(
            new Field()
                .withName("user_id")
                .withDataType(FieldDataType.STRING)
                .withDescription("Original user ID description"),
            new Field()
                .withName("event_type")
                .withDataType(FieldDataType.STRING)
                .withDescription("Event type field"));

    MessageSchema schema =
        new MessageSchema()
            .withSchemaText("{\"type\":\"record\",\"name\":\"Event\"}")
            .withSchemaType(SchemaType.Avro)
            .withSchemaFields(schemaFields);

    CreateTopic topicRequest = new CreateTopic();
    topicRequest.setName(ns.prefix("topic_schema_task"));
    topicRequest.setService(service.getFullyQualifiedName());
    topicRequest.setPartitions(1);
    topicRequest.setMessageSchema(schema);

    Topic topic = SdkClients.adminClient().topics().create(topicRequest);

    String newDescription = "Updated user_id field description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("messageSchema.schemaFields.user_id.description")
            .withCurrentDescription("Original user ID description")
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("topic-field-desc"))
            .withDescription("Update topic schema field description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("topic", topic.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved schema field update");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Topic updatedTopic =
        SdkClients.adminClient().topics().getByName(topic.getFullyQualifiedName(), "messageSchema");

    assertNotNull(updatedTopic.getMessageSchema());
    assertNotNull(updatedTopic.getMessageSchema().getSchemaFields());

    String updatedFieldDesc =
        updatedTopic.getMessageSchema().getSchemaFields().stream()
            .filter(f -> "user_id".equals(f.getName()))
            .findFirst()
            .map(Field::getDescription)
            .orElse(null);

    assertEquals(newDescription, updatedFieldDesc);
  }

  // ==================== Nested Column Tests ====================

  @Test
  void testResolveNestedColumnDescriptionUpdateTask(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    Column childColumn =
        new Column()
            .withName("street")
            .withDataType(ColumnDataType.VARCHAR)
            .withDataLength(255)
            .withDescription("Original street description");

    Column parentColumn =
        new Column()
            .withName("address")
            .withDataType(ColumnDataType.STRUCT)
            .withDescription("Address struct")
            .withChildren(List.of(childColumn));

    List<Column> columns =
        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT), parentColumn);

    Table table =
        org.openmetadata.sdk.fluent.Tables.create()
            .name(ns.prefix("nested_col_table"))
            .inSchema(schema.getFullyQualifiedName())
            .withColumns(columns)
            .execute();

    String newDescription = "Updated nested street description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("columns.address.street.description")
            .withCurrentDescription("Original street description")
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("nested-col-desc"))
            .withDescription("Update nested column description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved nested column update");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns");

    Column addressCol =
        updatedTable.getColumns().stream()
            .filter(c -> "address".equals(c.getName()))
            .findFirst()
            .orElse(null);

    assertNotNull(addressCol, "Address column should exist");
    assertNotNull(addressCol.getChildren(), "Address should have children");

    String updatedChildDesc =
        addressCol.getChildren().stream()
            .filter(c -> "street".equals(c.getName()))
            .findFirst()
            .map(Column::getDescription)
            .orElse(null);

    assertEquals(newDescription, updatedChildDesc);
    assertEquals("Address struct", addressCol.getDescription(), "the parent column is untouched");
  }

  // ==================== Field Path Format ====================

  @Test
  void testTaskWhosePathIsNotAFieldOfTheEntity_isRefusedWhenFiled(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Column street = new Column().withName("street").withDataType(ColumnDataType.VARCHAR);
    Column address =
        new Column()
            .withName("address")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(street.withDataLength(255)));
    Table table =
        org.openmetadata.sdk.fluent.Tables.create()
            .name(ns.prefix("field_path_format_table"))
            .inSchema(schema.getFullyQualifiedName())
            .withColumns(
                List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT), address))
            .execute();

    for (String fieldPath :
        List.of(
            "columns::id::description",
            "columns.address.street",
            "columns.street.description",
            "columns.id.tags",
            "columns.missing.description")) {
      CreateTask request =
          new CreateTask()
              .withName(ns.prefix("field-path-format"))
              .withCategory(TaskCategory.MetadataUpdate)
              .withType(TaskEntityType.DescriptionUpdate)
              .withAbout(entityLink("table", table.getFullyQualifiedName()))
              .withPayload(
                  new org.openmetadata.schema.type.DescriptionUpdatePayload()
                      .withFieldPath(fieldPath)
                      .withNewDescription("x"));

      InvalidRequestException refused =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().tasks().create(request),
              fieldPath);
      assertTrue(refused.getMessage().contains(fieldPath), refused.getMessage());
    }
  }

  @Test
  void testEditingATaskPathToOneThatIsNotAFieldOfTheEntity_isRefused(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());
    String columnPath = "columns." + table.getColumns().get(0).getName() + ".description";
    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("field-path-edit"))
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout(entityLink("table", table.getFullyQualifiedName()))
                    .withPayload(
                        new org.openmetadata.schema.type.DescriptionUpdatePayload()
                            .withFieldPath(columnPath)
                            .withNewDescription("x")));

    InvalidRequestException refused =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PATCH,
                        "/v1/tasks/" + task.getId(),
                        "[{\"op\":\"replace\",\"path\":\"/payload/fieldPath\","
                            + "\"value\":\"columns.missing.description\"}]",
                        org.openmetadata.sdk.network.RequestOptions.builder()
                            .header("Content-Type", "application/json-patch+json")
                            .build()));
    assertTrue(refused.getMessage().contains("columns.missing.description"), refused.getMessage());
  }

  // ==================== Multiple Columns Same Task ====================

  @Test
  void testMultipleColumnDescriptionTasksOnSameTable(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());

    String col1Name = table.getColumns().get(0).getName();
    String col2Name = table.getColumns().get(1).getName();

    String newDesc1 = "First column updated - " + ns.shortPrefix();
    String newDesc2 = "Second column updated - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload1 =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("columns." + col1Name + ".description")
            .withNewDescription(newDesc1);

    CreateTask request1 =
        new CreateTask()
            .withName(ns.prefix("multi-col-task-1"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload1);

    org.openmetadata.schema.type.DescriptionUpdatePayload payload2 =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("columns." + col2Name + ".description")
            .withNewDescription(newDesc2);

    CreateTask request2 =
        new CreateTask()
            .withName(ns.prefix("multi-col-task-2"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(payload2);

    Task task1 = SdkClients.adminClient().tasks().create(request1);
    Task task2 = SdkClients.adminClient().tasks().create(request2);

    awaitTaskReadyForWorkflowResolution(task1.getId());
    awaitTaskReadyForWorkflowResolution(task2.getId());

    ResolveTask resolve =
        new ResolveTask().withResolutionType(TaskResolutionType.Approved).withComment("Approved");

    SdkClients.adminClient()
        .tasks()
        .resolve(task1.getId().toString(), resolve.withNewValue(newDesc1));
    SdkClients.adminClient()
        .tasks()
        .resolve(task2.getId().toString(), resolve.withNewValue(newDesc2));

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns");

    String col1Desc =
        updatedTable.getColumns().stream()
            .filter(c -> c.getName().equals(col1Name))
            .findFirst()
            .map(Column::getDescription)
            .orElse(null);

    String col2Desc =
        updatedTable.getColumns().stream()
            .filter(c -> c.getName().equals(col2Name))
            .findFirst()
            .map(Column::getDescription)
            .orElse(null);

    assertEquals(newDesc1, col1Desc, "First column should have updated description");
    assertEquals(newDesc2, col2Desc, "Second column should have updated description");
  }

  // ==================== Dashboard Entity Tests ====================

  @Test
  void testResolveDashboardDescriptionUpdateTask(TestNamespace ns) {
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);

    CreateDashboard dashboardRequest =
        new CreateDashboard()
            .withName(ns.prefix("dashboard_task"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Original dashboard description");

    Dashboard dashboard = SdkClients.adminClient().dashboards().create(dashboardRequest);

    String newDescription = "Updated dashboard description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(dashboard.getDescription())
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("dashboard-desc-task"))
            .withDescription("Update dashboard description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("dashboard", dashboard.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);

    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Dashboard updatedDashboard =
        SdkClients.adminClient().dashboards().getByName(dashboard.getFullyQualifiedName());

    assertEquals(newDescription, updatedDashboard.getDescription());
  }

  @Test
  void testResolveDashboardTagUpdateTask(TestNamespace ns) {
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);

    CreateDashboard dashboardRequest =
        new CreateDashboard()
            .withName(ns.prefix("dashboard_tag_task"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Dashboard for tag update");

    Dashboard dashboard = SdkClients.adminClient().dashboards().create(dashboardRequest);

    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PersonalData.Personal")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("Personal"));

    Map<String, Object> tagPayload =
        Map.of("tagsToAdd", tagsToAdd, "operation", "Add", "currentTags", List.of());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("dashboard-tag-task"))
            .withDescription("Add tags to dashboard")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TagUpdate)
            .withAbout(entityLink("dashboard", dashboard.getFullyQualifiedName()))
            .withPayload(tagPayload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved tags");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Dashboard updatedDashboard =
        SdkClients.adminClient().dashboards().getByName(dashboard.getFullyQualifiedName(), "tags");

    assertNotNull(updatedDashboard.getTags());
    assertTrue(
        updatedDashboard.getTags().stream()
            .anyMatch(t -> "PersonalData.Personal".equals(t.getTagFQN())));
  }

  // ==================== Pipeline Entity Tests ====================

  @Test
  void testResolvePipelineDescriptionUpdateTask(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    CreatePipeline pipelineRequest =
        new CreatePipeline()
            .withName(ns.prefix("pipeline_task"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Original pipeline description");

    Pipeline pipeline = SdkClients.adminClient().pipelines().create(pipelineRequest);

    String newDescription = "Updated pipeline description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(pipeline.getDescription())
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("pipeline-desc-task"))
            .withDescription("Update pipeline description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("pipeline", pipeline.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Pipeline updatedPipeline =
        SdkClients.adminClient().pipelines().getByName(pipeline.getFullyQualifiedName());

    assertEquals(newDescription, updatedPipeline.getDescription());
  }

  @Test
  void testResolvePipelineTaskDescriptionUpdate(TestNamespace ns) {
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);

    org.openmetadata.schema.type.Task pipelineTask =
        new org.openmetadata.schema.type.Task()
            .withName("extract_data")
            .withDescription("Original extract task description");

    CreatePipeline pipelineRequest =
        new CreatePipeline()
            .withName(ns.prefix("pipeline_with_tasks"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Pipeline with tasks")
            .withTasks(List.of(pipelineTask));

    Pipeline pipeline = SdkClients.adminClient().pipelines().create(pipelineRequest);

    String newDescription = "Updated extract task description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("tasks.extract_data.description")
            .withCurrentDescription("Original extract task description")
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("pipeline-task-desc"))
            .withDescription("Update pipeline task description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("pipeline", pipeline.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved task description");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Pipeline updatedPipeline =
        SdkClients.adminClient().pipelines().getByName(pipeline.getFullyQualifiedName(), "tasks");

    assertNotNull(updatedPipeline.getTasks());

    String updatedTaskDesc =
        updatedPipeline.getTasks().stream()
            .filter(t -> "extract_data".equals(t.getName()))
            .findFirst()
            .map(org.openmetadata.schema.type.Task::getDescription)
            .orElse(null);

    assertEquals(newDescription, updatedTaskDesc);
  }

  // ==================== Container Entity Tests ====================

  @Test
  void testResolveContainerDescriptionUpdateTask(TestNamespace ns) {
    StorageService service = ContainerServiceTestFactory.createS3(ns);

    CreateContainer containerRequest =
        new CreateContainer()
            .withName(ns.prefix("container_task"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Original container description");

    Container container = SdkClients.adminClient().containers().create(containerRequest);

    String newDescription = "Updated container description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("description")
            .withCurrentDescription(container.getDescription())
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("container-desc-task"))
            .withDescription("Update container description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("container", container.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Container updatedContainer =
        SdkClients.adminClient().containers().getByName(container.getFullyQualifiedName());

    assertEquals(newDescription, updatedContainer.getDescription());
  }

  @Test
  void testResolveContainerDataModelColumnDescriptionUpdate(TestNamespace ns) {
    StorageService service = ContainerServiceTestFactory.createS3(ns);

    List<Column> dataModelColumns =
        List.of(
            new Column()
                .withName("customer_id")
                .withDataType(ColumnDataType.BIGINT)
                .withDescription("Original customer ID description"),
            new Column()
                .withName("customer_name")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(255)
                .withDescription("Customer name"));

    ContainerDataModel dataModel =
        new ContainerDataModel().withColumns(dataModelColumns).withIsPartitioned(false);

    CreateContainer containerRequest =
        new CreateContainer()
            .withName(ns.prefix("container_datamodel"))
            .withService(service.getFullyQualifiedName())
            .withDescription("Container with data model")
            .withDataModel(dataModel);

    Container container = SdkClients.adminClient().containers().create(containerRequest);

    String newDescription = "Updated customer_id column description - " + ns.shortPrefix();

    org.openmetadata.schema.type.DescriptionUpdatePayload payload =
        new org.openmetadata.schema.type.DescriptionUpdatePayload()
            .withFieldPath("dataModel.columns.customer_id.description")
            .withCurrentDescription("Original customer ID description")
            .withNewDescription(newDescription);

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("container-col-desc"))
            .withDescription("Update container dataModel column description")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("container", container.getFullyQualifiedName()))
            .withPayload(payload);

    Task task = SdkClients.adminClient().tasks().create(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withNewValue(newDescription)
            .withComment("Approved column description");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Container updatedContainer =
        SdkClients.adminClient()
            .containers()
            .getByName(container.getFullyQualifiedName(), "dataModel");

    assertNotNull(updatedContainer.getDataModel());
    assertNotNull(updatedContainer.getDataModel().getColumns());

    String updatedColDesc =
        updatedContainer.getDataModel().getColumns().stream()
            .filter(c -> "customer_id".equals(c.getName()))
            .findFirst()
            .map(Column::getDescription)
            .orElse(null);

    assertEquals(newDescription, updatedColDesc);
  }

  // ==================== Cross-Entity Tag Update Tests ====================

  @Test
  void testResolveTableTagUpdateTask(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PII.Sensitive")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("Sensitive"));

    Map<String, Object> tagPayload =
        Map.of("tagsToAdd", tagsToAdd, "operation", "Add", "currentTags", List.of());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("table-pii-tag"))
            .withDescription("Add PII tag to table")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TagUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withPayload(tagPayload);

    Task task = SdkClients.adminClient().tasks().create(request);

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved PII tag");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "tags");

    assertNotNull(updatedTable.getTags());
    assertTrue(
        updatedTable.getTags().stream().anyMatch(t -> "PII.Sensitive".equals(t.getTagFQN())));
  }

  @Test
  void testResolveTopicTagUpdateTask(TestNamespace ns) {
    MessagingService service = MessagingServiceTestFactory.createKafka(ns);

    CreateTopic topicRequest = new CreateTopic();
    topicRequest.setName(ns.prefix("topic_tag_task"));
    topicRequest.setService(service.getFullyQualifiedName());
    topicRequest.setPartitions(1);
    topicRequest.setDescription("Topic for tag update");

    Topic topic = SdkClients.adminClient().topics().create(topicRequest);

    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PersonalData.Personal")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("Personal"));

    Map<String, Object> tagPayload =
        Map.of("tagsToAdd", tagsToAdd, "operation", "Add", "currentTags", List.of());

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("topic-tag-task"))
            .withDescription("Add tag to topic")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.TagUpdate)
            .withAbout(entityLink("topic", topic.getFullyQualifiedName()))
            .withPayload(tagPayload);

    Task task = SdkClients.adminClient().tasks().create(request);
    awaitTaskReadyForWorkflowResolution(task.getId());

    ResolveTask resolveRequest =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved topic tag");

    Task resolvedTask =
        SdkClients.adminClient().tasks().resolve(task.getId().toString(), resolveRequest);

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    Topic updatedTopic =
        SdkClients.adminClient().topics().getByName(topic.getFullyQualifiedName(), "tags");

    assertNotNull(updatedTopic.getTags());
    assertTrue(
        updatedTopic.getTags().stream()
            .anyMatch(t -> "PersonalData.Personal".equals(t.getTagFQN())));
  }

  @Test
  void testResolveApiEndpointRequestSchemaTagUpdateTask(TestNamespace ns) {
    ApiService service = APIServiceTestFactory.createRest(ns);
    APICollection apiCollection =
        SdkClients.adminClient()
            .apiCollections()
            .create(
                new CreateAPICollection()
                    .withName(ns.prefix("api_collection"))
                    .withDescription("Collection for request schema tag task")
                    .withService(service.getFullyQualifiedName()));

    List<Field> requestSchemaFields =
        List.of(
            new Field()
                .withName("default")
                .withDataType(FieldDataType.RECORD)
                .withChildren(
                    List.of(
                        new Field()
                            .withName("name")
                            .withDataType(FieldDataType.RECORD)
                            .withChildren(
                                List.of(
                                    new Field()
                                        .withName("last_name")
                                        .withDataType(FieldDataType.STRING))))));

    APIEndpoint apiEndpoint =
        SdkClients.adminClient()
            .apiEndpoints()
            .create(
                new CreateAPIEndpoint()
                    .withName(ns.prefix("endpoint_request_schema_tag"))
                    .withDescription("Endpoint with request schema field tags")
                    .withApiCollection(apiCollection.getFullyQualifiedName())
                    .withEndpointURL(java.net.URI.create("https://localhost:8585/api/v1/users"))
                    .withRequestMethod(APIRequestMethod.POST)
                    .withRequestSchema(new APISchema().withSchemaFields(requestSchemaFields)));

    List<TagLabel> tagsToAdd =
        List.of(
            new TagLabel()
                .withTagFQN("PII.None")
                .withSource(TagLabel.TagSource.CLASSIFICATION)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)
                .withName("None"));

    org.openmetadata.schema.type.TagUpdatePayload payload =
        new org.openmetadata.schema.type.TagUpdatePayload()
            .withFieldPath("requestSchema.schemaFields.default.name.last_name.tags")
            .withCurrentTags(List.of())
            .withTagsToAdd(tagsToAdd)
            .withTagsToRemove(List.of());

    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("api-endpoint-request-schema-tag"))
                    .withDescription("Add tag to API endpoint request schema field")
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.TagUpdate)
                    .withAbout(entityLink("apiEndpoint", apiEndpoint.getFullyQualifiedName()))
                    .withPayload(payload));

    Task resolvedTask =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withComment("Approved request schema field tag"));

    assertEquals(TaskEntityStatus.Approved, resolvedTask.getStatus());

    APIEndpoint updatedEndpoint =
        SdkClients.adminClient()
            .apiEndpoints()
            .getByName(apiEndpoint.getFullyQualifiedName(), "requestSchema,tags");

    Field defaultField = updatedEndpoint.getRequestSchema().getSchemaFields().get(0);
    Field nameField = defaultField.getChildren().get(0);
    Field lastNameField = nameField.getChildren().get(0);

    assertNotNull(lastNameField.getTags(), "Request schema field should have tags after approval");
    assertTrue(
        lastNameField.getTags().stream().anyMatch(t -> "PII.None".equals(t.getTagFQN())),
        "Request schema field should include the approved tag");
  }

  private static List<List<Object>> referencesOf(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(
            reference ->
                Arrays.<Object>asList(
                    reference.getId(),
                    reference.getType(),
                    reference.getName(),
                    reference.getFullyQualifiedName(),
                    reference.getDisplayName()))
        .toList();
  }

  private Table createTableWithDomainAndOwners(
      TestNamespace ns, EntityReference domainRef, List<EntityReference> owners) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    if (domainRef != null) {
      table.setDomains(List.of(domainRef));
    }
    table.setOwners(owners);

    return SdkClients.adminClient().tables().update(table.getId().toString(), table);
  }

  private Domain createDomain(TestNamespace ns, String baseName) {
    CreateDomain request =
        new CreateDomain()
            .withName(ns.prefix(baseName))
            .withDescription("Task integration test domain " + baseName)
            .withDomainType(CreateDomain.DomainType.AGGREGATE);
    return SdkClients.adminClient().domains().create(request);
  }

  private OpenMetadataClient createDomainOnlyTaskUserClient(
      TestNamespace ns, Domain allowedDomain) {
    return createDomainOnlyTaskUserClient(ns, List.of(allowedDomain.getFullyQualifiedName()));
  }

  private OpenMetadataClient createDomainOnlyTaskUserClient(
      TestNamespace ns, List<String> domains) {
    Role domainOnlyRole = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    Role elevatedRole = getElevatedRoleForTaskTests();
    String userName = "domtask_" + UUID.randomUUID().toString().substring(0, 8);
    String email = userName + "@test.om.org";

    CreateUser request =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withDescription("Domain-only task test user")
            .withDomains(domains)
            .withRoles(List.of(domainOnlyRole.getId(), elevatedRole.getId()));

    SdkClients.adminClient().users().create(request);

    return SdkClients.createClient(email, email, new String[] {});
  }

  private Role getElevatedRoleForTaskTests() {
    try {
      return SdkClients.adminClient().roles().getByName("shared_test_admin_role");
    } catch (Exception ignored) {
      return SdkClients.adminClient().roles().getByName("DataSteward");
    }
  }

  private Task createTaskAboutTable(TestNamespace ns, String namePrefix, Table table) {
    return SdkClients.adminClient()
        .tasks()
        .create(createTaskRequestAboutTable(ns, namePrefix, table));
  }

  private CreateTask createTaskRequestAboutTable(TestNamespace ns, String namePrefix, Table table) {
    return new CreateTask()
        .withName(ns.prefix(namePrefix))
        .withDescription("Task for " + table.getFullyQualifiedName())
        .withCategory(TaskCategory.MetadataUpdate)
        .withType(TaskEntityType.DescriptionUpdate)
        .withAbout(entityLink("table", table.getFullyQualifiedName()));
  }

  private TaskFormSchemaOverrideContext overrideTaskFormSchema(
      TaskFormSchema schemaOverride, TestNamespace ns) {
    List<TaskFormSchema> schemas =
        SdkClients.adminClient()
            .taskFormSchemas()
            .list(
                new ListParams()
                    .addQueryParam("taskType", schemaOverride.getTaskType())
                    .addQueryParam("taskCategory", schemaOverride.getTaskCategory())
                    .withLimit(1))
            .getData();

    if (schemas != null && !schemas.isEmpty()) {
      TaskFormSchema existingSchema = schemas.get(0);
      TaskFormSchema originalSchema =
          JsonUtils.readValue(JsonUtils.pojoToJson(existingSchema), TaskFormSchema.class);
      TaskFormSchema updatedSchema =
          JsonUtils.readValue(JsonUtils.pojoToJson(existingSchema), TaskFormSchema.class);

      updatedSchema.setFormSchema(schemaOverride.getFormSchema());
      updatedSchema.setUiSchema(schemaOverride.getUiSchema());

      SdkClients.adminClient()
          .taskFormSchemas()
          .update(existingSchema.getId().toString(), updatedSchema);

      return new TaskFormSchemaOverrideContext(originalSchema, null);
    }

    TaskFormSchema createdSchema =
        SdkClients.adminClient()
            .taskFormSchemas()
            .create(
                JsonUtils.readValue(
                    JsonUtils.pojoToJson(
                        schemaOverride
                            .withId(UUID.randomUUID())
                            .withName(ns.prefix("custom-task-form-override"))),
                    TaskFormSchema.class));

    return new TaskFormSchemaOverrideContext(null, createdSchema.getId().toString());
  }

  private void restoreTaskFormSchema(TaskFormSchemaOverrideContext context) {
    if (context.originalSchema != null) {
      SdkClients.adminClient()
          .taskFormSchemas()
          .update(context.originalSchema.getId().toString(), context.originalSchema);
    } else if (context.createdSchemaId != null) {
      SdkClients.adminClient()
          .taskFormSchemas()
          .delete(context.createdSchemaId, Map.of("hardDelete", "true", "recursive", "true"));
    }
  }

  private record TaskFormSchemaOverrideContext(
      TaskFormSchema originalSchema, String createdSchemaId) {}

  @Test
  void testApplySuggestionEndpointUsesSuggestionSpecificSchemaResolution(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    String suggestedDescription = "Suggested description from apply endpoint";
    Map<String, Object> rawSuggestionPayload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "description",
            "suggestedValue", suggestedDescription,
            "source", "Agent",
            "confidence", 85.0);

    Task task =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks",
                Map.of(
                    "name", ns.prefix("apply-suggestion"),
                    "description", "Apply suggestion endpoint should work",
                    "category", TaskCategory.MetadataUpdate.value(),
                    "type", TaskEntityType.Suggestion.value(),
                    "about", entityLink("table", table.getFullyQualifiedName()),
                    "payload", rawSuggestionPayload),
                Task.class);

    long appliedAt = System.currentTimeMillis();
    Task appliedTask =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/tasks/" + task.getId() + "/suggestion/apply",
                null,
                Task.class);

    assertEquals(TaskEntityStatus.Approved, appliedTask.getStatus());

    Table updatedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "description");
    assertEquals(suggestedDescription, updatedTable.getDescription());
    assertOneUpdateBy("admin", "table", table.getFullyQualifiedName(), appliedAt);
  }

  @Test
  void testApprovingAColumnTagSuggestionTagsTheColumn(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String column = table.getColumns().get(0).getName();

    Task task =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks",
                Map.of(
                    "name", ns.prefix("column-tag-suggestion"),
                    "category", TaskCategory.MetadataUpdate.value(),
                    "type", TaskEntityType.Suggestion.value(),
                    "about", entityLink("table", table.getFullyQualifiedName()),
                    "payload",
                        Map.of(
                            "source",
                            "Agent",
                            "suggestionType",
                            "Tag",
                            "fieldPath",
                            "columns." + column + ".tags",
                            "suggestedValue",
                            "[{\"tagFQN\":\"PII.Sensitive\",\"source\":\"Classification\","
                                + "\"labelType\":\"Generated\",\"state\":\"Suggested\"}]")),
                Task.class);
    awaitTaskReadyForWorkflowResolution(task.getId());

    Task resolved =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    Table updated =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "columns,tags");
    assertEquals(
        List.of("PII.Sensitive"),
        listOrEmpty(updated.getColumns().get(0).getTags()).stream()
            .map(TagLabel::getTagFQN)
            .toList());
  }

  @Test
  void testApplySuggestionEndpointRefusesANonSuggestionTask(TestNamespace ns) {
    Task task = createDescriptionUpdateTask(ns, "apply-non-suggestion");

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .execute(
                    HttpMethod.PUT,
                    "/v1/tasks/" + task.getId() + "/suggestion/apply",
                    null,
                    Task.class));
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus());
  }

  @Test
  void testBulkAssignReplacesTheAssignees(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Task task = createDescriptionUpdateTask(ns, "bulk-assign");

    BulkTaskOperationResult result =
        runBulk(
            new BulkTaskOperation()
                .withTaskIds(List.of(task.getId().toString()))
                .withOperation(BulkTaskOperationType.Assign)
                .withParams(
                    new BulkTaskOperationParams()
                        .withAssignees(List.of(shared.USER2.getFullyQualifiedName()))));

    assertEquals(1, result.getSuccessful());
    assertEquals(0, result.getFailed());
    Task reassigned = SdkClients.adminClient().tasks().get(task.getId().toString(), "assignees");
    assertEquals(
        List.of(shared.USER2.getName()),
        reassigned.getAssignees().stream().map(EntityReference::getName).toList());
  }

  @Test
  void testBulkOperationReportsEachTasksOutcome(TestNamespace ns) {
    Task task = createDescriptionUpdateTask(ns, "bulk-partial");
    awaitTaskReadyForWorkflowResolution(task.getId());
    String missing = "00000000-0000-0000-0000-000000000000";

    BulkTaskOperationResult result =
        runBulk(
            new BulkTaskOperation()
                .withTaskIds(List.of(task.getId().toString(), missing))
                .withOperation(BulkTaskOperationType.Approve));

    assertEquals(2, result.getTotalRequested());
    assertEquals(1, result.getSuccessful());
    assertEquals(1, result.getFailed());
    Map<String, BulkTaskOperationResultItem> byTask =
        result.getResults().stream()
            .collect(Collectors.toMap(BulkTaskOperationResultItem::getTaskId, item -> item));
    assertEquals(
        BulkTaskOperationResultItem.Status.SUCCESS,
        byTask.get(task.getId().toString()).getStatus());
    assertEquals(BulkTaskOperationResultItem.Status.FAILED, byTask.get(missing).getStatus());
    assertNotNull(byTask.get(missing).getError());
  }

  /** A description update about a new table, assigned to shared user1. */
  private Task createDescriptionUpdateTask(TestNamespace ns, String name) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    return SdkClients.adminClient()
        .tasks()
        .create(
            new CreateTask()
                .withName(ns.prefix(name))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(TaskEntityType.DescriptionUpdate)
                .withAbout(entityLink("table", table.getFullyQualifiedName()))
                .withAssignees(List.of(SharedEntities.get().USER1.getFullyQualifiedName()))
                .withPayload(
                    new DescriptionUpdatePayload()
                        .withFieldPath("description")
                        .withNewDescription("Description from " + name)));
  }

  private static BulkTaskOperationResult runBulk(BulkTaskOperation operation) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.POST, "/v1/tasks/bulk", operation, BulkTaskOperationResult.class);
  }

  @Test
  void testBulkApproveSuggestionTasksHandlesGenericPayloads(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createWithColumns(ns, schema.getFullyQualifiedName());
    Map<String, Object> taskOnePayload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "columns.id.description",
            "suggestedValue", "Column id description",
            "source", "Agent",
            "confidence", 90.0);
    Map<String, Object> taskTwoPayload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "columns.name.description",
            "suggestedValue", "Column name description",
            "source", "Agent",
            "confidence", 88.0);

    Task taskOne =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks",
                Map.of(
                    "name", ns.prefix("bulk-approve-suggestion-1"),
                    "description", "Approve suggestion one",
                    "category", TaskCategory.MetadataUpdate.value(),
                    "type", TaskEntityType.Suggestion.value(),
                    "about", entityLink("table", table.getFullyQualifiedName()),
                    "payload", taskOnePayload),
                Task.class);

    Task taskTwo =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks",
                Map.of(
                    "name", ns.prefix("bulk-approve-suggestion-2"),
                    "description", "Approve suggestion two",
                    "category", TaskCategory.MetadataUpdate.value(),
                    "type", TaskEntityType.Suggestion.value(),
                    "about", entityLink("table", table.getFullyQualifiedName()),
                    "payload", taskTwoPayload),
                Task.class);

    awaitTaskReadyForWorkflowResolution(taskOne.getId());
    awaitTaskReadyForWorkflowResolution(taskTwo.getId());

    BulkTaskOperationResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks/bulk",
                new BulkTaskOperation()
                    .withTaskIds(List.of(taskOne.getId().toString(), taskTwo.getId().toString()))
                    .withOperation(BulkTaskOperationType.Approve)
                    .withParams(
                        new BulkTaskOperationParams().withComment("Bulk approve suggestions")),
                BulkTaskOperationResult.class);

    assertEquals(2, result.getSuccessful());
    assertEquals(0, result.getFailed());

    Task updatedTaskOne = SdkClients.adminClient().tasks().get(taskOne.getId().toString());
    Task updatedTaskTwo = SdkClients.adminClient().tasks().get(taskTwo.getId().toString());
    assertEquals(TaskEntityStatus.Approved, updatedTaskOne.getStatus());
    assertEquals(TaskEntityStatus.Approved, updatedTaskTwo.getStatus());
  }

  @Test
  void testBulkRejectSuggestionTasksHandlesGenericPayloads(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    Map<String, Object> taskOnePayload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "description",
            "suggestedValue", "Not good 1",
            "source", "Agent",
            "confidence", 10.0);
    Map<String, Object> taskTwoPayload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "description",
            "suggestedValue", "Not good 2",
            "source", "Agent",
            "confidence", 15.0);

    Task taskOne =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks",
                Map.of(
                    "name", ns.prefix("bulk-reject-suggestion-1"),
                    "description", "Reject suggestion one",
                    "category", TaskCategory.MetadataUpdate.value(),
                    "type", TaskEntityType.Suggestion.value(),
                    "about", entityLink("table", table.getFullyQualifiedName()),
                    "payload", taskOnePayload),
                Task.class);

    Task taskTwo =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks",
                Map.of(
                    "name", ns.prefix("bulk-reject-suggestion-2"),
                    "description", "Reject suggestion two",
                    "category", TaskCategory.MetadataUpdate.value(),
                    "type", TaskEntityType.Suggestion.value(),
                    "about", entityLink("table", table.getFullyQualifiedName()),
                    "payload", taskTwoPayload),
                Task.class);

    awaitTaskReadyForWorkflowResolution(taskOne.getId());
    awaitTaskReadyForWorkflowResolution(taskTwo.getId());

    BulkTaskOperationResult result =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/tasks/bulk",
                new BulkTaskOperation()
                    .withTaskIds(List.of(taskOne.getId().toString(), taskTwo.getId().toString()))
                    .withOperation(BulkTaskOperationType.Reject)
                    .withParams(
                        new BulkTaskOperationParams().withComment("Bulk reject suggestions")),
                BulkTaskOperationResult.class);

    assertEquals(2, result.getSuccessful());
    assertEquals(0, result.getFailed());

    Task updatedTaskOne = SdkClients.adminClient().tasks().get(taskOne.getId().toString());
    Task updatedTaskTwo = SdkClients.adminClient().tasks().get(taskTwo.getId().toString());
    assertEquals(TaskEntityStatus.Rejected, updatedTaskOne.getStatus());
    assertEquals(TaskEntityStatus.Rejected, updatedTaskTwo.getStatus());

    Table unchangedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "description");
    assertNull(unchangedTable.getDescription());
  }

  @Test
  void testDeletingBotCreatorCleansUpOpenSuggestionTasks(TestNamespace ns) {
    BotWithUser botWithUser = createBotWithJwtUser(ns, "suggestion_cleanup");
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    Map<String, Object> payload =
        Map.of(
            "suggestionType", "Description",
            "fieldPath", "description",
            "suggestedValue", "Suggestion from deleted bot creator",
            "source", "Agent",
            "confidence", 90.0);

    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withName(ns.prefix("deleted-bot-suggestion"))
            .withDescription("Deleted bot creators should not leave orphaned tasks")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.Suggestion)
            .withStatus(TaskEntityStatus.Open)
            .withPriority(TaskPriority.Medium)
            .withPayload(payload)
            .withAbout(
                Entity.getEntityReferenceByName(
                    Entity.TABLE, table.getFullyQualifiedName(), Include.NON_DELETED))
            .withCreatedBy(
                Entity.getEntityReferenceByName(
                    Entity.USER, botWithUser.user().getName(), Include.NON_DELETED))
            .withCreatedAt(System.currentTimeMillis())
            .withUpdatedAt(System.currentTimeMillis())
            .withUpdatedBy(botWithUser.user().getName());
    task = taskRepository.create(null, task);

    assertNotNull(task.getId(), "Suggestion task should be created");
    Task storedTask = SdkClients.adminClient().tasks().get(task.getId().toString(), "createdBy");
    assertNotNull(storedTask.getCreatedBy(), "Suggestion task should track its creator");
    assertEquals(
        botWithUser.user().getId(),
        storedTask.getCreatedBy().getId(),
        "Suggestion task should be created by the bot user");

    SdkClients.adminClient()
        .bots()
        .delete(
            botWithUser.bot().getId().toString(),
            Map.of("hardDelete", "true", "recursive", "true"));

    awaitSuggestionTaskDeleted(
        botWithUser.user().getId(), table.getFullyQualifiedName(), task.getId());

    Table unchangedTable =
        SdkClients.adminClient().tables().getByName(table.getFullyQualifiedName(), "description");
    assertNull(
        unchangedTable.getDescription(),
        "Deleting the bot creator should not apply the suggestion payload");
  }

  private record BotWithUser(Bot bot, User user) {}

  private BotWithUser createBotWithJwtUser(TestNamespace ns, String suffix) {
    String uniqueId = UUID.randomUUID().toString().substring(0, 8);
    String userName = ns.prefix("botuser_" + suffix + "_" + uniqueId);
    String email = "botuser" + suffix + uniqueId + "@test.com";

    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    User botUser =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(email)
                    .withDescription("Bot user for suggestion cleanup test")
                    .withIsBot(true)
                    .withAuthenticationMechanism(authMechanism));

    Bot bot =
        SdkClients.adminClient()
            .bots()
            .create(
                new CreateBot()
                    .withName(ns.prefix("bot_" + suffix + "_" + uniqueId))
                    .withDescription("Bot for suggestion cleanup test")
                    .withBotUser(botUser.getName()));

    return new BotWithUser(bot, botUser);
  }

  private void awaitSuggestionTaskDeleted(UUID creatorId, String aboutEntity, UUID taskId) {
    Awaitility.await("suggestion task cleanup for creator " + creatorId)
        // 30s window gives the bot-delete cascade headroom under heavy parallel load. The
        // cleanup is synchronous in postDelete, but the bot+user cascade itself runs through
        // the entity-cache hot path — under the postgres-os-redis profile it can take 2–3s
        // for the bot delete alone, which leaves little slack inside a 15s budget.
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              ListParams params =
                  new ListParams()
                      .withLimit(25)
                      .addQueryParam("createdById", creatorId.toString())
                      .addFilter("aboutEntity", aboutEntity);

              ListResponse<Task> remainingTasks = SdkClients.adminClient().tasks().list(params);
              assertTrue(
                  remainingTasks.getData() == null || remainingTasks.getData().isEmpty(),
                  "Suggestion tasks for the deleted creator should be removed synchronously");
              assertThrows(
                  ApiException.class,
                  () -> SdkClients.adminClient().tasks().get(taskId.toString()),
                  "Deleted suggestion task should no longer be retrievable");
            });
  }

  @Test
  void testSoftDeletingCreatorKeepsTheirTasks(TestNamespace ns) {
    CreatorWithTasks creator = createUserWithMetadataTasks(ns, "soft_delete_creator");
    String creatorId = creator.user().getId().toString();

    SdkClients.adminClient().users().delete(creatorId);
    assertTasksKeptWithCreator(creator);

    SdkClients.adminClient().users().restore(creatorId);
    assertTasksKeptWithCreator(creator);
  }

  @Test
  void testHardDeletingCreatorRemovesOnlyTheirSuggestions(TestNamespace ns) {
    CreatorWithTasks creator = createUserWithMetadataTasks(ns, "hard_delete_creator");

    SdkClients.adminClient()
        .users()
        .delete(
            creator.user().getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    for (Task suggestion : List.of(creator.openSuggestion(), creator.closedSuggestion())) {
      ApiException notFound =
          assertThrows(
              ApiException.class,
              () -> SdkClients.adminClient().tasks().get(suggestion.getId().toString()));
      assertEquals(
          404,
          notFound.getStatusCode(),
          "The deleted creator's suggestion " + suggestion.getName() + " should be removed");
    }
    Task resolvedRequest =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                creator.descriptionRequest().getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue(REQUESTED_DESCRIPTION));
    assertEquals(TaskEntityStatus.Approved, resolvedRequest.getStatus());
  }

  private record CreatorWithTasks(
      User user, Task descriptionRequest, Task openSuggestion, Task closedSuggestion) {
    List<Task> tasks() {
      return List.of(descriptionRequest, openSuggestion, closedSuggestion);
    }
  }

  private CreatorWithTasks createUserWithMetadataTasks(TestNamespace ns, String baseName) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String about = entityLink("table", table.getFullyQualifiedName());
    User user = UserTestFactory.createUser(ns, baseName);
    OpenMetadataClient creatorClient =
        SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
    DescriptionUpdatePayload request =
        new DescriptionUpdatePayload()
            .withFieldPath("description")
            .withNewDescription(REQUESTED_DESCRIPTION);
    Task descriptionRequest =
        createMetadataTask(creatorClient, ns, about, TaskEntityType.DescriptionUpdate, request);
    Task openSuggestion =
        createMetadataTask(creatorClient, ns, about, TaskEntityType.Suggestion, suggestion());
    Task closedSuggestion =
        createMetadataTask(creatorClient, ns, about, TaskEntityType.Suggestion, suggestion());
    SdkClients.adminClient().tasks().close(closedSuggestion.getId().toString());
    return new CreatorWithTasks(user, descriptionRequest, openSuggestion, closedSuggestion);
  }

  private Task createMetadataTask(
      OpenMetadataClient client,
      TestNamespace ns,
      String about,
      TaskEntityType type,
      Object payload) {
    return client
        .tasks()
        .create(
            new CreateTask()
                .withName(ns.prefix(type.value() + "-" + UUID.randomUUID()))
                .withCategory(TaskCategory.MetadataUpdate)
                .withType(type)
                .withAbout(about)
                .withPayload(payload));
  }

  private static Map<String, Object> suggestion() {
    return Map.of(
        "suggestionType", "Description",
        "fieldPath", "description",
        "suggestedValue", "Description suggested by the creator",
        "source", "User");
  }

  private void assertTasksKeptWithCreator(CreatorWithTasks creator) {
    for (Task task : creator.tasks()) {
      Task stored = SdkClients.adminClient().tasks().get(task.getId().toString(), "createdBy");
      assertEquals(
          creator.user().getId(),
          stored.getCreatedBy().getId(),
          "Soft-deleting the creator should keep the task " + task.getName());
    }
  }

  @Test
  void testCreateTask_perEntityCreateTaskDenied_403(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());

    OpenMetadataClient denied = createUserWithDenyCreateTask("ptd");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("per-entity-denied-task"))
            .withCategory(TaskCategory.DataAccess)
            .withType(TaskEntityType.DataAccessRequest)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withAssignees(List.of(SharedEntities.get().USER1.getFullyQualifiedName()))
            .withPayload(Map.of("accessType", "FullAccess", "requestedAccess", "Read"));

    assertThrows(
        ForbiddenException.class,
        () -> denied.tasks().create(request),
        "User with DENY CreateTask on All must not create task entities targeting any entity");
  }

  @Test
  void testCreateTask_perEntityCreateTaskAllowed_200(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());

    SharedEntities shared = SharedEntities.get();
    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("per-entity-allowed-task"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withAssignees(List.of(shared.USER1.getFullyQualifiedName()));

    Task task = SdkClients.user2Client().tasks().create(request);

    assertNotNull(task.getId(), "default DataConsumer with TaskRule grant should create task");
    assertNotNull(task.getAbout(), "about should be populated");
    assertEquals(table.getId(), task.getAbout().getId());
  }

  @Test
  void testPutCreate_userWithDenyCreateTask_403(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema dbSchema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, dbSchema.getFullyQualifiedName());

    OpenMetadataClient denied = createUserWithDenyCreateTask("ptcd");

    CreateTask request =
        new CreateTask()
            .withName(ns.prefix("put-create-denied"))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.GlossaryApproval)
            .withAbout(entityLink("table", table.getFullyQualifiedName()))
            .withAssignees(List.of(SharedEntities.get().USER1.getFullyQualifiedName()));

    assertThrows(
        ForbiddenException.class,
        () -> denied.getHttpClient().execute(HttpMethod.PUT, "/v1/tasks", request, Task.class),
        "PUT-as-create must still enforce CreateTask on the about-entity");
  }

  private OpenMetadataClient createUserWithDenyCreateTask(String label) {
    User user =
        createUserDenied(
            label, List.of(org.openmetadata.schema.type.MetadataOperation.CREATE_TASK));
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private User createUserDenied(
      String label, List<org.openmetadata.schema.type.MetadataOperation> operations) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String shortId = UUID.randomUUID().toString().substring(0, 8);
    String prefix = label + "_" + shortId;

    org.openmetadata.schema.entity.policies.accessControl.Rule denyRule =
        new org.openmetadata.schema.entity.policies.accessControl.Rule();
    denyRule.setName(prefix + "_deny");
    denyRule.setResources(List.of("All"));
    denyRule.setOperations(operations);
    denyRule.setEffect(org.openmetadata.schema.entity.policies.accessControl.Rule.Effect.DENY);

    org.openmetadata.schema.api.policies.CreatePolicy createPolicy =
        new org.openmetadata.schema.api.policies.CreatePolicy()
            .withName(prefix + "_policy")
            .withDescription("Deny " + operations + " for task IT")
            .withRules(List.of(denyRule));
    org.openmetadata.schema.entity.policies.Policy policy = admin.policies().create(createPolicy);

    org.openmetadata.schema.api.teams.CreateRole createRole =
        new org.openmetadata.schema.api.teams.CreateRole()
            .withName(prefix + "_role")
            .withPolicies(List.of(policy.getFullyQualifiedName()));
    org.openmetadata.schema.entity.teams.Role role = admin.roles().create(createRole);

    org.openmetadata.schema.api.teams.CreateTeam createTeam =
        new org.openmetadata.schema.api.teams.CreateTeam();
    createTeam.setName(prefix + "_team");
    createTeam.setTeamType(org.openmetadata.schema.api.teams.CreateTeam.TeamType.GROUP);
    createTeam.setDefaultRoles(List.of(role.getId()));
    org.openmetadata.schema.entity.teams.Team team = admin.teams().create(createTeam);

    String userName = prefix + "u";
    String userEmail = userName + "@test.openmetadata.org";
    CreateUser createUser = new CreateUser();
    createUser.setName(userName);
    createUser.setEmail(userEmail);
    createUser.setTeams(List.of(team.getId()));
    return admin.users().create(createUser);
  }

  // An approved task's change is the changed entity's own change event, recorded once and by the
  // user who approved it, as a direct edit by that user would be.
  private static void assertOneUpdateBy(
      String user, String entityType, String entityFqn, long since) {
    String eventsJson =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/events",
                null,
                RequestOptions.builder()
                    .queryParam("entityUpdated", entityType)
                    .queryParam("timestamp", Long.toString(since))
                    .queryParam("limit", "1000")
                    .build());
    List<JsonNode> updates = new ArrayList<>();
    for (JsonNode event : JsonUtils.readTree(eventsJson).path("data")) {
      if (user.equals(event.path("userName").asText())
          && entityFqn.equals(event.path("entityFullyQualifiedName").asText())
          && "entityUpdated".equals(event.path("eventType").asText())) {
        updates.add(event);
      }
    }
    assertEquals(1, updates.size(), "entityUpdated events of " + entityFqn + ": " + updates);
  }

  // The audit log is written from the change events in the background, so wait for the approver's
  // entry, then check it is the only one.
  private static void awaitOneAuditedUpdateBy(
      String user, String entityType, String entityFqn, long since) {
    RequestOptions query =
        RequestOptions.builder()
            .queryParam("userName", user)
            .queryParam("entityType", entityType)
            .queryParam("entityFQN", entityFqn)
            .queryParam("eventType", "entityUpdated")
            .queryParam("startTs", Long.toString(since))
            .queryParam("limit", "10")
            .build();
    JsonNode entries =
        Awaitility.await("audit log entry for the update of " + entityFqn)
            .atMost(Duration.ofSeconds(60))
            .pollInterval(Duration.ofSeconds(1))
            .until(
                () ->
                    JsonUtils.readTree(
                            SdkClients.adminClient()
                                .getHttpClient()
                                .executeForString(HttpMethod.GET, "/v1/audit/logs", null, query))
                        .path("data"),
                data -> data.size() > 0);
    assertEquals(1, entries.size(), "audit log entries of " + entityFqn + ": " + entries);
  }

  static void awaitTaskReadyForWorkflowResolution(UUID taskId) {
    Awaitility.await("task workflow materialization for " + taskId)
        .atMost(Duration.ofSeconds(20))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              Task task =
                  SdkClients.adminClient()
                      .tasks()
                      .get(
                          taskId.toString(),
                          "status,workflowDefinitionId,workflowInstanceId,workflowStageId,availableTransitions");

              assertNotNull(task.getWorkflowDefinitionId(), "workflow definition should be bound");
              assertTrue(
                  org.openmetadata.service.governance.workflows.WorkflowHandler.getInstance()
                      .hasActiveRuntimeTask(taskId),
                  "workflow runtime task should be active before resolution");
              assertNotNull(task.getWorkflowStageId(), "workflow stage should be materialized");
              assertNotNull(task.getAvailableTransitions(), "workflow transitions should exist");
              assertFalse(
                  task.getAvailableTransitions().isEmpty(),
                  "workflow transitions should be available before bulk resolution");
            });
  }

  // NOTE: The row-aware statusGroup + task-count tests for DAR-Granted moved to
  // collate-integration-tests/src/test/java/io/collate/it/governance/DarStatusGroupIT.java —
  // they need the DAR workflow + policyAgentTask handler that Collate seeds via MigrationUtil
  // 2.0.0, so they cannot run against the OSS OpenMetadataApplication used by this file.
}
