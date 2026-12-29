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

package org.openmetadata.service.resources.tasks;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.tasks.BatchApprovalSummary;
import org.openmetadata.schema.api.tasks.BulkTaskOperation;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.CreateTaskComment;
import org.openmetadata.schema.api.tasks.DecideBatchItems;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.tasks.TaskCount;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.BatchApprovalItem;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.BatchApprovalItemStatus;
import org.openmetadata.schema.type.BulkTaskOperationParams;
import org.openmetadata.schema.type.BulkTaskOperationResult;
import org.openmetadata.schema.type.BulkTaskOperationResultItem;
import org.openmetadata.schema.type.BulkTaskOperationType;
import org.openmetadata.schema.type.DataAccessType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.SuggestionPayload;
import org.openmetadata.schema.type.TaskAvailableTransition;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskPriority;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.context.review.MemoryConflictResolution;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.governance.approval.ChangeRequestReview;
import org.openmetadata.service.governance.approval.ChangeRequestVisibility;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.OntologyApprovalWorkflow;
import org.openmetadata.service.governance.workflows.StatusUpdateTasks;
import org.openmetadata.service.governance.workflows.batchapproval.BatchApprovalService;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TaskListOrder;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.TaskResourceContext;
import org.openmetadata.service.tasks.IncidentWorkflowStages;
import org.openmetadata.service.tasks.TableConstraintSuggestion;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RestUtil;

@Slf4j
@Path("/v1/tasks")
@Tag(name = "Tasks", description = "Tasks for data governance workflows")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "tasks", order = 8)
public class TaskResource extends EntityResource<Task, TaskRepository> {

  public static final String COLLECTION_PATH = "v1/tasks/";
  static final String FIELDS =
      "assignees,reviewers,watchers,about,domains,comments,createdBy,payload,availableTransitions";

  /**
   * Lightweight default for list endpoints — enough for the UI card (assignee, target entity,
   * author) without pulling {@code comments} / {@code payload} / {@code domains} / {@code watchers}
   * for every row. These three relationship fields are bulk-hydrated in a single query via
   * {@code setFieldsInBulk}, so the default stays O(1) queries per page even at the maximum page
   * size.
   */
  static final String LIST_FIELDS = "assignees,about,createdBy";

  static final String SERVER_OPENED_REVIEW =
      "Memory conflict reviews are opened and kept by the server: record the conflict as disputes"
          + " on the memory instead";

  static final String SERVER_OPENED_COMPLETION =
      "Metadata completion tasks are opened and kept by lifecycle workflows: fill in the asset's"
          + " missing fields instead";

  static final String SERVER_OPENED_BATCH_APPROVAL =
      "Batch approval tasks are opened and kept by the workflow run: decide their items through"
          + " /batchItems/decide instead";

  /** Task types only the server opens and edits, with why a client may not. */
  private static final Map<TaskEntityType, String> SERVER_OPENED_TYPES =
      Map.of(
          TaskEntityType.MemoryConflictReview, SERVER_OPENED_REVIEW,
          TaskEntityType.MetadataCompletion, SERVER_OPENED_COMPLETION,
          TaskEntityType.BatchApproval, SERVER_OPENED_BATCH_APPROVAL);

  private static final String TASK_SEARCH_DESCRIPTION =
      "Free-text search. Database-only (tasks are not indexed into Elasticsearch). "
          + "Matches case-insensitive against task name, displayName, the request "
          + "reason in the payload, and the about-entity displayName / "
          + "fullyQualifiedName.";

  private static final String TASK_SORT_ORDER_DESCRIPTION =
      "Order by creation time: 'desc' (default) lists the newest tasks first, 'asc' the oldest. "
          + "Keep the same sortOrder when following a paging cursor.";

  private static final String COUNT_VIEW_ALL = "all";
  private static final String COUNT_VIEW_VISIBLE = "visible";
  private static final String COUNT_VIEW_ASSIGNED = "assigned";
  private static final String COUNT_VIEW_OWNED = "owned";
  private static final String COUNT_VIEW_CREATED = "created";
  private static final String COUNT_VIEW_MENTIONED = "mentioned";
  private static final String COUNT_VIEW_ENTITY = "entity";

  private final TaskAboutVisibility aboutVisibility;
  private final BatchApprovalService batchApprovals = new BatchApprovalService();

  public TaskResource(Authorizer authorizer, Limits limits) {
    super(Entity.TASK, authorizer, limits);
    this.aboutVisibility = new TaskAboutVisibility(authorizer);
    // PATCH on assignees / priority must require ReassignTask, not the default EditAll.
    // Without this, any holder of EditAll on the task resource (filer, assignees, reviewers via
    // TaskAuthorPolicy) could reassign or change priority through a JSON Patch, bypassing the
    // entity-owner-only guard enforced in bulk operations.
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, "assignees", MetadataOperation.REASSIGN_TASK);
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, "priority", MetadataOperation.REASSIGN_TASK);
    // PATCH on status / resolution / approvedBy / approvedAt must require ResolveTask. Without
    // this, the filer's EditAll allow rule would let them PATCH /status to a terminal value
    // (Approved, Rejected, …) and bypass the self-approval deny on ResolveTask. The dedicated
    // /resolve endpoint and the bulk Approve/Reject path remain the only state-transition routes.
    ResourceRegistry.mapEntityFieldOperation(Entity.TASK, "status", MetadataOperation.RESOLVE_TASK);
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, "resolution", MetadataOperation.RESOLVE_TASK);
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, "approvedBy", MetadataOperation.RESOLVE_TASK);
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, "approvedById", MetadataOperation.RESOLVE_TASK);
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, "approvedAt", MetadataOperation.RESOLVE_TASK);
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, TaskRepository.FIELD_REVIEW_VOTES, MetadataOperation.RESOLVE_TASK);
    // PATCH on description must require EditAll, not the default EditDescription. `description`
    // is the task's body text, and DataConsumerPolicy grants EditDescription on every resource to
    // every authenticated user — without this any user could rewrite any task's text (issue
    // #18158). EditAll still reaches the filer (TaskAuthorPolicy) and the target entity's owners.
    ResourceRegistry.mapEntityFieldOperation(
        Entity.TASK, Entity.FIELD_DESCRIPTION, MetadataOperation.EDIT_ALL);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    return List.of(
        MetadataOperation.RESOLVE_TASK,
        MetadataOperation.CLOSE_TASK,
        MetadataOperation.REASSIGN_TASK);
  }

  public static class TaskList extends ResultList<Task> {
    /* Required for serde */
  }

  @GET
  @Operation(
      operationId = "listTasks",
      summary = "List tasks",
      description =
          "Get a list of tasks with filters for status, category, type, domain, and assignee.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of tasks",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskList.class)))
      })
  public ResultList<Task> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(LIST_FIELDS)
          String fieldsParam,
      @Parameter(description = "Filter by task status") @QueryParam("status")
          TaskEntityStatus status,
      @Parameter(
              description =
                  "Filter by status group: 'open' for Open tasks, 'closed' for Approved/Rejected/Completed/Cancelled/Failed tasks")
          @QueryParam("statusGroup")
          String statusGroup,
      @Parameter(description = "Filter by task category") @QueryParam("category")
          TaskCategory category,
      @Parameter(description = "Filter by task type") @QueryParam("type") TaskEntityType type,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Filter by priority") @QueryParam("priority") TaskPriority priority,
      @Parameter(description = "Filter by assignee (user or team FQN)") @QueryParam("assignee")
          String assignee,
      @Parameter(description = "Filter by creator FQN") @QueryParam("createdBy") String createdBy,
      @Parameter(description = "Filter by creator user id") @QueryParam("createdById")
          UUID createdById,
      @Parameter(description = "Filter by entity FQN the task is about") @QueryParam("aboutEntity")
          String aboutEntity,
      @Parameter(
              description =
                  "Comma-separated entity UUIDs; matches those entities exactly, excluding descendants")
          @QueryParam("aboutEntityIds")
          String aboutEntityIds,
      @Parameter(description = "Filter by the FQN of the workflow definition bound to the task")
          @QueryParam("workflowDefinitionName")
          String workflowDefinitionName,
      @Parameter(description = "Filter by parent service FQN of the entity the task is about")
          @QueryParam("aboutService")
          String aboutService,
      @Parameter(description = "Filter by approver FQN (user who approved the task)")
          @QueryParam("approver")
          String approver,
      @Parameter(description = "Filter by approver user id") @QueryParam("approverId")
          UUID approverId,
      @Parameter(description = "Filter by user FQN who was mentioned in task comments")
          @QueryParam("mentionedUser")
          String mentionedUser,
      @Parameter(
              description =
                  "Comma-separated suggestion types, for example Description,Tag; matches Suggestion tasks"
                      + " whose payload carries one of them")
          @QueryParam("suggestionType")
          String suggestionType,
      @Parameter(description = TASK_SEARCH_DESCRIPTION) @QueryParam("q") String q,
      @Parameter(description = "Limit the number results", schema = @Schema(type = "integer"))
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000000)
          int limitParam,
      @Parameter(description = "Returns list of tasks before this cursor") @QueryParam("before")
          String before,
      @Parameter(description = "Returns list of tasks after this cursor") @QueryParam("after")
          String after,
      @Parameter(description = "Filter by tasks created on or after this timestamp (epoch millis)")
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Filter by tasks created on or before this timestamp (epoch millis)")
          @QueryParam("endTs")
          Long endTs,
      @Parameter(
              description =
                  "Filter by tasks last updated on or after this timestamp (epoch millis)")
          @QueryParam("updatedSince")
          Long updatedSince,
      @Parameter(
              description = "Timestamp to sort by: createdAt or updatedAt (defaults to createdAt)")
          @QueryParam("sortBy")
          String sortBy,
      @Parameter(
              description = TASK_SORT_ORDER_DESCRIPTION,
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {TaskListOrder.ASC, TaskListOrder.DESC}))
          @QueryParam("sortOrder")
          @DefaultValue(TaskListOrder.DESC)
          String sortOrder,
      @Parameter(description = "Include deleted tasks")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = new ListFilter(include);
    if (statusGroup != null) {
      filter.addQueryParam("taskStatusGroup", statusGroup);
    } else if (status != null) {
      filter.addQueryParam("taskStatus", status.value());
    }
    applyTaskTimeRange(filter, startTs, endTs);
    if (updatedSince != null) {
      filter.addQueryParam("taskUpdatedSince", updatedSince.toString());
    }
    if (category != null) {
      filter.addQueryParam("category", category.value());
    }
    if (type != null) {
      filter.addQueryParam("taskType", type.value());
    }
    repository.addDomainFilter(filter, domain);
    if (priority != null) {
      filter.addQueryParam("taskPriority", priority.value());
    }
    if (assignee != null) {
      filter.addQueryParam("assignee", assignee);
    }
    if (createdBy != null) {
      filter.addQueryParam("createdBy", createdBy);
    }
    if (createdById != null) {
      filter.addQueryParam("createdById", createdById.toString());
    }
    if (aboutEntity != null) {
      filter.addQueryParam("aboutEntity", aboutEntity);
    }
    if (aboutEntityIds != null) {
      filter.addQueryParam(
          "aboutEntityIds",
          Arrays.stream(aboutEntityIds.split(","))
              .map(String::trim)
              .map(UUID::fromString)
              .map(UUID::toString)
              .collect(Collectors.joining(",")));
    }
    if (workflowDefinitionName != null) {
      filter.addQueryParam("taskWorkflowDefinitionName", workflowDefinitionName);
    }
    if (aboutService != null) {
      filter.addQueryParam("aboutService", aboutService);
    }
    if (approver != null) {
      filter.addQueryParam("approver", approver);
    }
    if (approverId != null) {
      filter.addQueryParam("approverId", approverId.toString());
    }
    if (mentionedUser != null) {
      filter.addQueryParam("mentionedUser", mentionedUser);
    }
    if (suggestionType != null) {
      validateCsvAgainstEnum(
          "suggestionType", suggestionType, SuggestionPayload.SuggestionType.class);
      filter.addQueryParam("suggestionType", suggestionType);
    }
    applyTaskSearch(filter, q);

    TaskListOrder.fromParam(sortOrder).applyTo(filter, sortBy);
    return withoutUnreadableValues(
        securityContext,
        aboutVisibility.retainViewable(
            securityContext,
            listInternal(
                uriInfo, securityContext, fieldsParam, filter, limitParam, before, after)));
  }

  // Every viewer of the entity sees its tasks; a change request's proposed values reach only the
  // users who may read the request.
  private ResultList<Task> withoutUnreadableValues(
      SecurityContext securityContext, ResultList<Task> page) {
    ChangeRequestVisibility.withoutUnreadableValues(
        authorizer, securityContext, listOrEmpty(page.getData()));
    return page;
  }

  private void applyTaskSearch(ListFilter filter, String q) {
    if (!nullOrEmpty(q)) {
      filter.addQueryParam("taskSearch", q);
    }
  }

  private void applyTaskTimeRange(ListFilter filter, Long startTs, Long endTs) {
    if (startTs != null && endTs != null && startTs > endTs) {
      throw BadRequestException.of("startTs must be less than or equal to endTs");
    }
    if (startTs != null) {
      filter.addQueryParam("taskStartTs", startTs.toString());
    }
    if (endTs != null) {
      filter.addQueryParam("taskEndTs", endTs.toString());
    }
  }

  @GET
  @Path("/count")
  @Operation(
      operationId = "getTaskCount",
      summary = "Get task counts by status",
      description = "Get counts of tasks grouped by status with optional filters.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Task counts",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskCount.class)))
      })
  public Response getTaskCount(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Filter by assignee FQN") @QueryParam("assignee") String assignee,
      @Parameter(description = "Filter by creator FQN") @QueryParam("createdBy") String createdBy,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(
              description =
                  "Count view: visible, assigned, owned, created, mentioned, entity, or all")
          @QueryParam("view")
          String view,
      @Parameter(description = "Filter by entity FQN the task is about") @QueryParam("aboutEntity")
          String aboutEntity,
      @Parameter(description = "Filter by user FQN who was mentioned in task comments")
          @QueryParam("mentionedUser")
          String mentionedUser) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        new ResourceContext<>(entityType));
    ListFilter baseFilter =
        buildCountFilter(
            uriInfo,
            securityContext,
            assignee,
            createdBy,
            aboutEntity,
            mentionedUser,
            domain,
            view);
    repository.applyTaskDomainFilter(baseFilter);

    CollectionDAO.TaskDAO.TaskCountSummary countSummary =
        repository
            .getDaoCollection()
            .taskDAO()
            .getTaskCountSummary(baseFilter.getCondition(), baseFilter.getQueryParams());

    TaskCount response =
        new TaskCount()
            .withOpen(countSummary.getOpen())
            .withCompleted(countSummary.getCompleted())
            .withInProgress(countSummary.getInProgress())
            .withApproved(countSummary.getApproved())
            .withGranted(countSummary.getGranted())
            .withTotal(countSummary.getTotal());

    return Response.ok(response).build();
  }

  @GET
  @Path("/dataAccessRequests")
  @Operation(
      operationId = "listDataAccessRequests",
      summary = "List data access requests",
      description =
          "Get a paginated list of Data Access Request tasks with DAR-specific filters. "
              + "Pre-applies category=DataAccess and type=DataAccessRequest. "
              + "Pagination is offset-based and results are sorted by createdAt (default DESC).",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Data Access Requests",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskList.class)))
      })
  public ResultList<Task> listDataAccessRequests(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(LIST_FIELDS)
          String fieldsParam,
      @Parameter(
              description =
                  "Filter by task status. Accepts a comma-separated list (e.g. 'Approved,Granted') which is matched as SQL IN(...). Allowed values match TaskEntityStatus.")
          @QueryParam("status")
          String status,
      @Parameter(
              description =
                  "Filter by status group. 'open' = Open/InProgress/Pending only (still awaiting review). "
                      + "'active' = Open/InProgress/Pending/Approved/Granted (full non-terminal DAR lifecycle — use this when looking for "
                      + "DARs that are still 'in progress', including awaiting-grant and granted-with-active-access). "
                      + "'closed' = Approved/Rejected/Completed/Cancelled/Failed/Revoked (mirrors the legacy closed bucket, which includes "
                      + "Approved for backward compatibility with non-DAR workflows where Approved is terminal).",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"open", "active", "closed"}))
          @QueryParam("statusGroup")
          String statusGroup,
      @Parameter(
              description =
                  "Filter by dataset FQN (entity the DAR is about). Accepts a comma-separated list; matches each via FQN-hash prefix and OR's the results.")
          @QueryParam("dataset")
          String dataset,
      @Parameter(
              description =
                  "Filter by parent service FQN of the dataset. Accepts a comma-separated list (OR-joined).")
          @QueryParam("service")
          String service,
      @Parameter(
              description = "Filter by requester FQN. Accepts a comma-separated list (OR-joined).")
          @QueryParam("requestedBy")
          String requestedBy,
      @Parameter(
              description =
                  "Filter by requester user id. Accepts a comma-separated list of UUIDs matched via SQL IN(...).")
          @QueryParam("requestedById")
          String requestedById,
      @Parameter(
              description = "Filter by approver FQN. Accepts a comma-separated list (OR-joined).")
          @QueryParam("approver")
          String approver,
      @Parameter(
              description =
                  "Filter by approver user id. Accepts a comma-separated list of UUIDs matched via SQL IN(...).")
          @QueryParam("approverId")
          String approverId,
      @Parameter(
              description =
                  "Filter by access type. Accepts a comma-separated list (e.g. 'FullAccess,Masked') matched via SQL IN(...). Allowed values match DataAccessType.")
          @QueryParam("accessType")
          String accessType,
      @Parameter(
              description =
                  "Filter by assignee FQN (user or team). Accepts a comma-separated list (OR-joined).")
          @QueryParam("assignee")
          String assignee,
      @Parameter(description = "Filter by assignee user/team id (single UUID).")
          @QueryParam("assigneeId")
          UUID assigneeId,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(
              description =
                  "Free-text search. Database-only (DARs are not indexed into Elasticsearch). "
                      + "Matches case-insensitive against task name, displayName, payload.reason, about.displayName, and about.fullyQualifiedName.")
          @QueryParam("q")
          String q,
      @Parameter(
              description = "Sort order on createdAt",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"asc", "desc"}))
          @QueryParam("sortOrder")
          @DefaultValue("desc")
          String sortOrder,
      @Parameter(description = "Limit the number of results", schema = @Schema(type = "integer"))
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000000)
          int limitParam,
      @Parameter(description = "Offset into the result set", schema = @Schema(type = "integer"))
          @DefaultValue("0")
          @QueryParam("offset")
          @Min(0)
          int offset,
      @Parameter(description = "Include deleted tasks")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = new ListFilter(include);
    filter.addQueryParam("category", TaskCategory.DataAccess.value());
    filter.addQueryParam("taskType", TaskEntityType.DataAccessRequest.value());

    if (statusGroup != null) {
      filter.addQueryParam("taskStatusGroup", statusGroup);
    } else if (!nullOrEmpty(status)) {
      validateCsvAgainstEnum("status", status, TaskEntityStatus.class);
      filter.addQueryParam("taskStatus", status);
    }
    if (!nullOrEmpty(dataset)) {
      filter.addQueryParam("aboutEntity", dataset);
    }
    if (!nullOrEmpty(service)) {
      filter.addQueryParam("aboutService", service);
    }
    if (!nullOrEmpty(requestedBy)) {
      filter.addQueryParam("createdBy", requestedBy);
    }
    if (!nullOrEmpty(requestedById)) {
      filter.addQueryParam("createdById", requestedById);
    }
    if (!nullOrEmpty(approver)) {
      filter.addQueryParam("approver", approver);
    }
    if (!nullOrEmpty(approverId)) {
      filter.addQueryParam("approverId", approverId);
    }
    if (!nullOrEmpty(accessType)) {
      validateCsvAgainstAccessType(accessType);
      filter.addQueryParam("accessType", accessType);
    }
    if (!nullOrEmpty(assignee)) {
      filter.addQueryParam("assignee", assignee);
    }
    if (assigneeId != null) {
      filter.addQueryParam("assigneeId", assigneeId.toString());
    }
    applyTaskSearch(filter, q);
    repository.addDomainFilter(filter, domain);

    Fields fields = getFields(fieldsParam);
    // Mirror the auth + domain-scoping that listInternal applies on the generic /v1/tasks
    // endpoint. We don't reuse listInternal directly because this endpoint is offset-paginated
    // and sorts by createdAt rather than the cursor-based (name, id) pagination listInternal uses.
    OperationContext operationContext = new OperationContext(entityType, getViewOperations(fields));
    ResourceContextInterface resourceContext = filter.getResourceContext(entityType);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    EntityUtil.addDomainQueryParam(securityContext, filter, entityType);

    return withoutUnreadableValues(
        securityContext,
        aboutVisibility.retainViewable(
            securityContext,
            repository.listDataAccessRequests(
                uriInfo, fields, filter, limitParam, offset, sortOrder)));
  }

  @GET
  @Path("/assigned")
  @Operation(
      operationId = "listMyAssignedTasks",
      summary = "List tasks assigned to the current user",
      description =
          "Get tasks assigned to the current user or their teams. "
              + "Includes tasks where the user is a direct assignee or a member of an assigned team.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of assigned tasks",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskList.class)))
      })
  public ResultList<Task> listMyAssignedTasks(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(LIST_FIELDS)
          String fieldsParam,
      @Parameter(description = "Filter by task status") @QueryParam("status")
          TaskEntityStatus status,
      @Parameter(
              description =
                  "Filter by status group: 'open' for open tasks, 'closed' for terminal tasks")
          @QueryParam("statusGroup")
          String statusGroup,
      @Parameter(description = "Filter by task type") @QueryParam("type") TaskEntityType type,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Limit the number results", schema = @Schema(type = "integer"))
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000000)
          int limitParam,
      @Parameter(description = "Returns list of tasks before this cursor") @QueryParam("before")
          String before,
      @Parameter(description = "Returns list of tasks after this cursor") @QueryParam("after")
          String after,
      @Parameter(description = "Filter by tasks created on or after this timestamp (epoch millis)")
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Filter by tasks created on or before this timestamp (epoch millis)")
          @QueryParam("endTs")
          Long endTs,
      @Parameter(description = TASK_SEARCH_DESCRIPTION) @QueryParam("q") String q,
      @Parameter(
              description = TASK_SORT_ORDER_DESCRIPTION,
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {TaskListOrder.ASC, TaskListOrder.DESC}))
          @QueryParam("sortOrder")
          @DefaultValue(TaskListOrder.DESC)
          String sortOrder,
      @Parameter(description = "Include deleted tasks")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = buildTaskListFilter(include, status, statusGroup, type, domain);
    applyTaskSearch(filter, q);
    filter.addQueryParam("assigneeIds", getCurrentUserAssigneeIds(securityContext));
    applyTaskTimeRange(filter, startTs, endTs);

    TaskListOrder.fromParam(sortOrder).applyTo(filter);
    return withoutUnreadableValues(
        securityContext,
        aboutVisibility.retainViewable(
            securityContext,
            listInternal(
                uriInfo, securityContext, fieldsParam, filter, limitParam, before, after)));
  }

  @GET
  @Path("/visible")
  @Operation(
      operationId = "listMyVisibleTasks",
      summary = "List tasks visible to the current user",
      description =
          "Get tasks visible to the current user. "
              + "This includes tasks assigned to the user or their teams, "
              + "and tasks about entities owned by the user or their teams.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of visible tasks",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskList.class)))
      })
  public ResultList<Task> listMyVisibleTasks(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(LIST_FIELDS)
          String fieldsParam,
      @Parameter(description = "Filter by task status") @QueryParam("status")
          TaskEntityStatus status,
      @Parameter(
              description =
                  "Filter by status group: 'open' for open tasks, 'closed' for terminal tasks")
          @QueryParam("statusGroup")
          String statusGroup,
      @Parameter(description = "Filter by task type") @QueryParam("type") TaskEntityType type,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Limit the number results", schema = @Schema(type = "integer"))
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000000)
          int limitParam,
      @Parameter(description = "Returns list of tasks before this cursor") @QueryParam("before")
          String before,
      @Parameter(description = "Returns list of tasks after this cursor") @QueryParam("after")
          String after,
      @Parameter(description = "Filter by tasks created on or after this timestamp (epoch millis)")
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Filter by tasks created on or before this timestamp (epoch millis)")
          @QueryParam("endTs")
          Long endTs,
      @Parameter(description = TASK_SEARCH_DESCRIPTION) @QueryParam("q") String q,
      @Parameter(
              description = TASK_SORT_ORDER_DESCRIPTION,
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {TaskListOrder.ASC, TaskListOrder.DESC}))
          @QueryParam("sortOrder")
          @DefaultValue(TaskListOrder.DESC)
          String sortOrder,
      @Parameter(description = "Include deleted tasks")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = buildTaskListFilter(include, status, statusGroup, type, domain);
    applyTaskSearch(filter, q);
    addCurrentUserVisibleFilters(filter, uriInfo, securityContext);
    applyTaskTimeRange(filter, startTs, endTs);

    TaskListOrder.fromParam(sortOrder).applyTo(filter);
    return withoutUnreadableValues(
        securityContext,
        aboutVisibility.retainViewable(
            securityContext,
            listInternal(
                uriInfo, securityContext, fieldsParam, filter, limitParam, before, after)));
  }

  @GET
  @Path("/owned")
  @Operation(
      operationId = "listMyOwnedTasks",
      summary = "List tasks for entities owned by the current user",
      description =
          "Get tasks for entities owned by the current user or their teams. "
              + "Includes tasks where the task target entity is owned by the user or their teams.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of owned tasks",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskList.class)))
      })
  public ResultList<Task> listMyOwnedTasks(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(LIST_FIELDS)
          String fieldsParam,
      @Parameter(description = "Filter by task status") @QueryParam("status")
          TaskEntityStatus status,
      @Parameter(
              description =
                  "Filter by status group: 'open' for open tasks, 'closed' for terminal tasks")
          @QueryParam("statusGroup")
          String statusGroup,
      @Parameter(description = "Filter by task type") @QueryParam("type") TaskEntityType type,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Limit the number results", schema = @Schema(type = "integer"))
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000000)
          int limitParam,
      @Parameter(description = "Returns list of tasks before this cursor") @QueryParam("before")
          String before,
      @Parameter(description = "Returns list of tasks after this cursor") @QueryParam("after")
          String after,
      @Parameter(description = "Filter by tasks created on or after this timestamp (epoch millis)")
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Filter by tasks created on or before this timestamp (epoch millis)")
          @QueryParam("endTs")
          Long endTs,
      @Parameter(description = TASK_SEARCH_DESCRIPTION) @QueryParam("q") String q,
      @Parameter(
              description = TASK_SORT_ORDER_DESCRIPTION,
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {TaskListOrder.ASC, TaskListOrder.DESC}))
          @QueryParam("sortOrder")
          @DefaultValue(TaskListOrder.DESC)
          String sortOrder,
      @Parameter(description = "Include deleted tasks")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    String userName = securityContext.getUserPrincipal().getName();
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    User user = userRepository.getByName(uriInfo, userName, userRepository.getFields("email"));
    List<EntityReference> groupTeams =
        userRepository.getGroupTeams(uriInfo, securityContext, user.getEmail());

    List<String> ownerIds = new ArrayList<>();
    ownerIds.add("'" + user.getId() + "'");
    if (groupTeams != null) {
      ownerIds.addAll(groupTeams.stream().map(team -> "'" + team.getId() + "'").toList());
    }

    ListFilter filter = buildTaskListFilter(include, status, statusGroup, type, domain);
    applyTaskSearch(filter, q);
    filter.addQueryParam("ownedByIds", String.join(",", ownerIds));
    applyTaskTimeRange(filter, startTs, endTs);

    TaskListOrder.fromParam(sortOrder).applyTo(filter);
    return withoutUnreadableValues(
        securityContext,
        aboutVisibility.retainViewable(
            securityContext,
            listInternal(
                uriInfo, securityContext, fieldsParam, filter, limitParam, before, after)));
  }

  @GET
  @Path("/created")
  @Operation(
      operationId = "listMyCreatedTasks",
      summary = "List tasks created by the current user",
      description = "Get tasks created by the current user.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of created tasks",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TaskList.class)))
      })
  public ResultList<Task> listMyCreatedTasks(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(LIST_FIELDS)
          String fieldsParam,
      @Parameter(description = "Filter by task status") @QueryParam("status")
          TaskEntityStatus status,
      @Parameter(
              description =
                  "Filter by status group: 'open' for open tasks, 'closed' for terminal tasks")
          @QueryParam("statusGroup")
          String statusGroup,
      @Parameter(description = "Filter by task type") @QueryParam("type") TaskEntityType type,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Limit the number results", schema = @Schema(type = "integer"))
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000000)
          int limitParam,
      @Parameter(description = "Returns list of tasks before this cursor") @QueryParam("before")
          String before,
      @Parameter(description = "Returns list of tasks after this cursor") @QueryParam("after")
          String after,
      @Parameter(description = "Filter by tasks created on or after this timestamp (epoch millis)")
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Filter by tasks created on or before this timestamp (epoch millis)")
          @QueryParam("endTs")
          Long endTs,
      @Parameter(description = TASK_SEARCH_DESCRIPTION) @QueryParam("q") String q,
      @Parameter(
              description = TASK_SORT_ORDER_DESCRIPTION,
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {TaskListOrder.ASC, TaskListOrder.DESC}))
          @QueryParam("sortOrder")
          @DefaultValue(TaskListOrder.DESC)
          String sortOrder,
      @Parameter(description = "Include deleted tasks")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    String userName = securityContext.getUserPrincipal().getName();
    User user = Entity.getEntityByName(Entity.USER, userName, "", Include.NON_DELETED);

    ListFilter filter = buildTaskListFilter(include, status, statusGroup, type, domain);
    applyTaskSearch(filter, q);
    filter.addQueryParam("createdById", user.getId().toString());
    applyTaskTimeRange(filter, startTs, endTs);

    TaskListOrder.fromParam(sortOrder).applyTo(filter);
    return withoutUnreadableValues(
        securityContext,
        aboutVisibility.retainViewable(
            securityContext,
            listInternal(
                uriInfo, securityContext, fieldsParam, filter, limitParam, before, after)));
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getTaskById",
      summary = "Get a task by id",
      description = "Get a task by `id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task for instance {id} is not found")
      })
  public Task get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(FIELDS)
          String fieldsParam,
      @Parameter(description = "Include deleted task")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    Task task = getInternal(uriInfo, securityContext, id, fieldsParam, include);
    task = aboutVisibility.readableTask(securityContext, task, aboutOf(id));
    ChangeRequestVisibility.withoutUnreadableValues(authorizer, securityContext, List.of(task));
    return task;
  }

  @GET
  @Path("/name/{taskId}")
  @Operation(
      operationId = "getTaskByTaskId",
      summary = "Get a task by task ID",
      description = "Get a task by human-readable task ID (e.g., TASK-00001).",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task not found")
      })
  public Task getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task ID (e.g., TASK-00001)") @PathParam("taskId") String taskId,
      @Parameter(description = "Fields to include in response", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue(FIELDS)
          String fieldsParam,
      @Parameter(description = "Include deleted task")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    Task task = getByNameInternal(uriInfo, securityContext, taskId, fieldsParam, include);
    task = aboutVisibility.readableTask(securityContext, task, aboutOf(task.getId()));
    ChangeRequestVisibility.withoutUnreadableValues(authorizer, securityContext, List.of(task));
    return task;
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listTaskVersions",
      summary = "List task versions",
      description = "Get a list of all the versions of a task identified by `id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of task versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    EntityHistory history = super.listVersionsInternal(securityContext, id);
    authorizeViewOnAboutEntity(securityContext, aboutOf(id));
    // A version carries the task's payload as stored, so it is not shown without the values.
    ChangeRequestVisibility.requireTaskVisible(authorizer, securityContext, id);
    return history;
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getTaskVersion",
      summary = "Get a specific version of the task",
      description = "Get a version of the task by given `id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Task for instance {id} and version {version} is not found")
      })
  public Task getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Parameter(
              description = "Task version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    Task task = super.getVersionInternal(securityContext, id, version);
    authorizeViewOnAboutEntity(securityContext, aboutOf(id));
    ChangeRequestVisibility.requireTaskVisible(authorizer, securityContext, id);
    return task;
  }

  @POST
  @Operation(
      operationId = "createTask",
      summary = "Create a task",
      description = "Create a new task for data governance workflows.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "400", description = "Bad request"),
        @ApiResponse(
            responseCode = "403",
            description = "Domain-only user cannot create task on entity outside their domain")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateTask create) {
    // Report M11: POST /tasks with an empty body arrived as create=null, hit an NPE inside
    // getTask, and surfaced as a 500 whose class/method leaked in the log line. Convert the
    // "no body" case to a clean 400 up front.
    if (create == null) {
      throw BadRequestException.of("Request body is required to create a task.");
    }
    requireCreatableThroughApi(create);
    Task task = getTask(create, securityContext.getUserPrincipal().getName());
    enforceDomainOnlyPolicyForTask(securityContext, task);
    authorizeCreateTaskOnAboutEntity(securityContext, task);
    return StatusUpdateTasks.raising(task, () -> create(uriInfo, securityContext, task));
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateTask",
      summary = "Create or update a task",
      description = "Create a task if it does not exist, otherwise update existing.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "400", description = "Bad request"),
        @ApiResponse(
            responseCode = "403",
            description = "Domain-only user cannot create task on entity outside their domain")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateTask create) {
    if (create == null) {
      throw BadRequestException.of("Request body is required to create or update a task.");
    }
    requireCreatableThroughApi(create);
    Task task = getTask(create, securityContext.getUserPrincipal().getName());
    enforceDomainOnlyPolicyForTask(securityContext, task);
    authorizeCreateTaskOnAboutEntity(securityContext, task);
    return StatusUpdateTasks.raising(task, () -> createOrUpdate(uriInfo, securityContext, task));
  }

  /**
   * A client raises a memory conflict by recording it as {@code disputes} on the Draft memory, which
   * needs the right to edit that memory, and the server then opens the review. Filing the task
   * directly would skip that check: resolving it approves or rejects the memory, and being assigned
   * the task is the authorization
   * (ADR:2026-10-13-a-memory-conflict-opens-a-review-task-and-approving-it-supersedes-the-disputed-memory).
   */
  private static void requireCreatableThroughApi(CreateTask create) {
    if (isServerOpenedType(create.getType())) {
      throw BadRequestException.of(SERVER_OPENED_TYPES.get(create.getType()));
    }
  }

  /**
   * Enforce {@code CreateTask} on the target entity referenced by {@code task.about}, in addition
   * to the resource-level {@code Create} check on the {@code task} resource performed by
   * {@link org.openmetadata.service.resources.EntityResource#create}. Both must pass when an
   * {@code about} entity is set, which lets policy authors restrict task filing per target entity
   * (e.g. {@code isOwner()}-conditional rules on the table). Tasks without an {@code about} field
   * (rare; admin/bot-created) bypass the per-entity check and rely on the resource-level grant.
   */
  private void authorizeCreateTaskOnAboutEntity(SecurityContext securityContext, Task task) {
    EntityReference aboutRef = task.getAbout();
    if (aboutRef == null || aboutRef.getType() == null || aboutRef.getId() == null) {
      return;
    }
    ResourceContext<?> resourceContext =
        new ResourceContext<>(aboutRef.getType(), aboutRef.getId(), null);
    OperationContext operationContext =
        new OperationContext(aboutRef.getType(), MetadataOperation.CREATE_TASK);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    if (OntologyApprovalWorkflow.isReview(task) || isApprovalTaskType(task.getType())) {
      EntityReference target = aboutRef;
      if (Entity.ONTOLOGY_RELEASE.equals(aboutRef.getType())) {
        OntologyRelease release = Entity.getEntity(aboutRef, "", Include.NON_DELETED);
        target = release.getOntology();
      }
      authorizer.authorize(
          securityContext,
          new OperationContext(target.getType(), MetadataOperation.EDIT_ALL),
          new ResourceContext<>(target.getType(), target.getId(), null));
    }
  }

  /**
   * Resolving one of these approves the entity it is about, so filing one through the API takes
   * the edit rights that approval exercises. Governance workflows open them on their own path.
   */
  private static final Set<TaskEntityType> APPROVAL_TASK_TYPES =
      Set.of(TaskEntityType.GlossaryApproval, TaskEntityType.RequestApproval);

  private static boolean isApprovalTaskType(TaskEntityType type) {
    return type != null && APPROVAL_TASK_TYPES.contains(type);
  }

  /** Authorization needs the recorded target even when the response omits the about field. */
  private EntityReference aboutOf(UUID taskId) {
    return repository
        .get(null, taskId, repository.getFields(TaskRepository.FIELD_ABOUT), Include.ALL, false)
        .getAbout();
  }

  private void authorizeViewOnAboutEntity(
      SecurityContext securityContext, EntityReference aboutRef) {
    if (aboutRef == null || aboutRef.getType() == null || aboutRef.getId() == null) {
      return;
    }
    authorizer.authorize(
        securityContext,
        new OperationContext(aboutRef.getType(), MetadataOperation.VIEW_BASIC),
        new ResourceContext<>(aboutRef.getType(), aboutRef.getId(), null, Include.ALL));
  }

  /**
   * Enforce domain-only policy: Users with DOMAIN_ONLY_ACCESS_ROLE can only create tasks on entities
   * within their domains.
   */
  private void enforceDomainOnlyPolicyForTask(SecurityContext securityContext, Task task) {
    SubjectContext subjectContext = getSubjectContext(securityContext);

    if (subjectContext.isAdmin() || !subjectContext.hasDomainOnlyAccessRole()) {
      return;
    }

    EntityReference about = task.getAbout();
    if (about == null) {
      return;
    }

    List<EntityReference> targetDomains = getEntityDomains(about);
    if (nullOrEmpty(targetDomains)) {
      throw new AuthorizationException(
          String.format(
              "User with domain-only access cannot create task on entity '%s' with no domain",
              about.getFullyQualifiedName()));
    }

    List<EntityReference> userDomains = subjectContext.getUserDomains();
    if (nullOrEmpty(userDomains)) {
      throw new AuthorizationException(
          String.format(
              "User with domain-only access has no assigned domains and cannot create task on '%s'",
              about.getFullyQualifiedName()));
    }

    boolean hasMatchingDomain =
        targetDomains.stream().anyMatch(targetDomain -> isDomainAllowed(targetDomain, userDomains));

    if (!hasMatchingDomain) {
      throw new AuthorizationException(
          String.format(
              "User with domain-only access cannot create task on entity '%s' in domains [%s]",
              about.getFullyQualifiedName(),
              targetDomains.stream()
                  .map(EntityReference::getFullyQualifiedName)
                  .filter(name -> !nullOrEmpty(name))
                  .reduce((a, b) -> a + ", " + b)
                  .orElse("unknown")));
    }
  }

  private boolean isDomainAllowed(
      EntityReference targetDomain, List<EntityReference> allowedDomains) {
    return allowedDomains.stream().anyMatch(domain -> domain.getId().equals(targetDomain.getId()));
  }

  @SuppressWarnings("unchecked")
  private List<EntityReference> getEntityDomains(EntityReference entityRef) {
    try {
      EntityRepository<?> repo = Entity.getEntityRepository(entityRef.getType());
      // Drop the field where the target type does not declare it (e.g. a Domain has none).
      Object entity =
          repo.get(null, entityRef.getId(), repo.getOnlySupportedFields(Entity.FIELD_DOMAINS));

      java.lang.reflect.Method getDomainsMethod = entity.getClass().getMethod("getDomains");
      Object domains = getDomainsMethod.invoke(entity);
      if (domains instanceof List<?> domainList && !domainList.isEmpty()) {
        return domainList.stream()
            .filter(EntityReference.class::isInstance)
            .map(EntityReference.class::cast)
            .toList();
      }
    } catch (Exception e) {
      throw new AuthorizationException(
          String.format(
              "Could not evaluate domain policy for entity '%s': %s",
              entityRef.getId(), e.getMessage()));
    }
    return List.of();
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchTask",
      summary = "Update a task",
      description = "Update an existing task using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject(
                            "[{\"op\": \"add\", \"path\": \"/status\", \"value\": \"InProgress\"}]")
                      }))
          JsonPatch patch) {
    // Null-body guard: a `null` body would NPE inside JsonUtils.applyPatch. Matches the same
    // clean-400 handling POST /tasks got in M11.
    if (patch == null) {
      throw BadRequestException.of("PATCH body must be a non-empty JSON-Patch document.");
    }
    // H4 / H5 / H6: apply the patch to an in-memory copy, then run diff-based checks against
    // the original before persisting. Compared to the previous JsonPatch op-walking approach,
    // this reads fields off typed getters (no path-string / JsonValue casting) and closes the
    // gap where a `move`/`copy` op or an empty JSON-Pointer whole-doc replace could sneak
    // restricted-field edits past a path-based check. The check is scoped to the PATCH endpoint
    // — TaskRepository.update() (used by the workflow's CreateTask node) intentionally
    // bypasses this.
    //
    // Fetch with the same patchFields set patchInternal uses internally, so any relationship-
    // hydrated field the client might address in an "add"/"remove" op (e.g. /assignees/-) is
    // populated and JsonUtils.applyPatch does not blow up on a null list. The diff-based
    // checks in validateTaskPatch read a subset of these anyway.
    Task original = repository.get(uriInfo, id, repository.getPatchFields());
    // Authorize against TaskResourceContext for the same reason DELETE does: the generic
    // ResourceContext leaves createdBy null and resolves isOwner() to the Task's own owners
    // rather than the target entity's, so both isTaskFiler() and the entity-owner rule would
    // silently fail to match on PATCH while matching on DELETE.
    List<AuthRequest> authRequests =
        List.of(
            new AuthRequest(
                new OperationContext(Entity.TASK, patch), new TaskResourceContext(original)));
    // Authorize before simulating the patch: its errors quote the stored task.
    authorizer.authorizeRequests(securityContext, authRequests, AuthorizationLogic.ALL);
    // The response returns the task with its proposed values.
    ChangeRequestVisibility.requireTaskVisible(authorizer, securityContext, original);
    Task patched = JsonUtils.applyPatch(original, patch, Task.class);
    validateTaskPatch(original, patched, isAdmin(securityContext));
    JsonPatch effectivePatch = keepWorkflowBinding(original, patched, patch);
    List<AuthRequest> effectiveAuthRequests =
        List.of(
            new AuthRequest(
                new OperationContext(Entity.TASK, effectivePatch),
                new TaskResourceContext(original)));
    return patchInternal(
        uriInfo,
        securityContext,
        effectiveAuthRequests,
        AuthorizationLogic.ALL,
        id,
        effectivePatch);
  }

  private boolean isAdmin(SecurityContext securityContext) {
    SubjectContext subject = getSubjectContext(securityContext);
    return subject != null && subject.isAdmin();
  }

  /**
   * Statuses that mean an authorization / resolution decision has been made. PATCH must not be
   * allowed to land the task in any of these — those transitions carry authorization
   * side-effects (PolicyAgent grant / revoke, revoke boundary timer, notifications) that only
   * the {@code /resolve} and {@code /close} endpoints run. Progress markers (Open / InProgress
   * / Pending) stay PATCH-able for admin state-repair / test setup.
   */
  private static final Set<TaskEntityStatus> WORKFLOW_DECISION_STATUSES =
      Set.of(
          TaskEntityStatus.Approved,
          TaskEntityStatus.Rejected,
          TaskEntityStatus.Granted,
          TaskEntityStatus.ManualRevoke,
          TaskEntityStatus.Cancelled,
          TaskEntityStatus.Completed,
          TaskEntityStatus.Failed,
          TaskEntityStatus.Revoked,
          TaskEntityStatus.Expired);

  /**
   * H4 / H5 / H6 diff-based patch checks. Operates on the pre-persistence typed Task rather
   * than the raw JSON-Patch operation list.
   *
   * <p>Kept at the resource layer (not TaskUpdater) because the workflow's CreateTask node
   * legitimately writes {@code availableTransitions}, {@code status}, and {@code payload} via
   * {@code TaskRepository.update()}. Firing these guards inside TaskUpdater would block the
   * workflow's own writes.
   */
  private void validateTaskPatch(Task original, Task patched, boolean callerIsAdmin) {
    rejectForgeAttributionEdits(original, patched);
    rejectStatusChangeToWorkflowDecision(original, patched);
    rejectAvailableTransitionsEditByNonAdmin(original, patched, callerIsAdmin);
    rejectPayloadOrAboutEditAfterOpen(original, patched);
    StatusUpdateTasks.requireUneditedRequest(original, patched, callerIsAdmin);
    rejectServerOpenedTaskEdit(original, patched);
    rejectWorkflowBindingEdits(original, patched);
    rejectUndeclaredConstraintKeys(original, patched);
  }

  /** A table constraint suggestion's payload holds only the keys the suggestion payload declares. */
  private static void rejectUndeclaredConstraintKeys(Task original, Task patched) {
    if (!Objects.equals(original.getPayload(), patched.getPayload())) {
      TableConstraintSuggestion.requireDeclaredKeys(patched);
    }
  }

  /** The type and category of a task decide which resolve rules apply to it. */
  private void rejectWorkflowBindingEdits(Task original, Task patched) {
    if (!Objects.equals(original.getType(), patched.getType())) {
      throw workflowOwnedFieldRejection("type");
    }
    if (!Objects.equals(original.getCategory(), patched.getCategory())) {
      throw workflowOwnedFieldRejection("category");
    }
  }

  /**
   * The workflow instance and change request a task belongs to are the server's: a PATCH keeps
   * them. A client that diffs a copy taken before the workflow recorded them would otherwise remove
   * them, so they are restored rather than refused, and the PATCH is rebuilt only when it touched
   * them.
   */
  private static JsonPatch keepWorkflowBinding(Task original, Task patched, JsonPatch patch) {
    JsonPatch effective = patch;
    boolean keepsBinding =
        Objects.equals(original.getWorkflowInstanceId(), patched.getWorkflowInstanceId())
            && Objects.equals(changeRequestIdOf(original), changeRequestIdOf(patched));
    if (!keepsBinding) {
      patched.setWorkflowInstanceId(original.getWorkflowInstanceId());
      patched.setPayload(withChangeRequestId(patched.getPayload(), changeRequestIdOf(original)));
      effective = JsonUtils.getJsonPatch(original, patched);
    }
    return effective;
  }

  private static Object changeRequestIdOf(Task task) {
    return task.getPayload() == null
        ? null
        : JsonUtils.getMap(task.getPayload()).get(ChangePreviewUtils.CHANGE_REQUEST_ID_KEY);
  }

  private static Object withChangeRequestId(Object payload, Object changeRequestId) {
    Object result = payload;
    if (payload != null) {
      Map<String, Object> fields = new LinkedHashMap<>(JsonUtils.getMap(payload));
      if (changeRequestId == null) {
        fields.remove(ChangePreviewUtils.CHANGE_REQUEST_ID_KEY);
      } else {
        fields.put(ChangePreviewUtils.CHANGE_REQUEST_ID_KEY, changeRequestId);
      }
      result = fields;
    }
    return result;
  }

  /**
   * A memory conflict review is the server's: its payload names the memories a decision acts on
   * and its assignees are who may decide, so no PATCH edits one, and no task becomes one.
   */
  private static void rejectServerOpenedTaskEdit(Task original, Task patched) {
    if (isServerOpenedType(original.getType())) {
      throw BadRequestException.of(SERVER_OPENED_TYPES.get(original.getType()));
    }
    if (isServerOpenedType(patched.getType())) {
      throw BadRequestException.of(SERVER_OPENED_TYPES.get(patched.getType()));
    }
  }

  /** Bulk edits reach a task the way PATCH does, so a memory conflict review refuses them too. */
  private static void requireEditableThroughApi(Task task) {
    if (isServerOpenedType(task.getType())) {
      throw BadRequestException.of(SERVER_OPENED_TYPES.get(task.getType()));
    }
  }

  /**
   * Only an open review can still end its memory's review; a closed one, such as a review a delete
   * cancelled before a restore reopened another, closes or deletes freely.
   */
  private static void requireClosable(Task task) {
    if (MemoryConflictResolution.decides(task) && task.getStatus() == TaskEntityStatus.Open) {
      MemoryConflictResolution.requireReviewEnded(task);
    }
  }

  private static final Set<String> ASSIGNMENT_TRANSITIONS =
      Set.of(
          IncidentWorkflowStages.ASSIGN_TRANSITION_ID,
          IncidentWorkflowStages.REASSIGN_TRANSITION_ID);

  private static boolean isServerOpenedType(TaskEntityType type) {
    return type != null && SERVER_OPENED_TYPES.containsKey(type);
  }

  private void rejectForgeAttributionEdits(Task original, Task patched) {
    if (!Objects.equals(original.getResolution(), patched.getResolution())) {
      throw workflowOwnedFieldRejection("resolution");
    }
    if (!Objects.equals(original.getApprovedBy(), patched.getApprovedBy())) {
      throw workflowOwnedFieldRejection("approvedBy");
    }
    if (!Objects.equals(original.getApprovedById(), patched.getApprovedById())) {
      throw workflowOwnedFieldRejection("approvedById");
    }
    if (!Objects.equals(original.getApprovedAt(), patched.getApprovedAt())) {
      throw workflowOwnedFieldRejection("approvedAt");
    }
    if (!Objects.equals(original.getReviewVotes(), patched.getReviewVotes())) {
      throw workflowOwnedFieldRejection(TaskRepository.FIELD_REVIEW_VOTES);
    }
    if (!Objects.equals(original.getAboutFqnHash(), patched.getAboutFqnHash())) {
      throw workflowOwnedFieldRejection("aboutFqnHash");
    }
  }

  private void rejectStatusChangeToWorkflowDecision(Task original, Task patched) {
    if (Objects.equals(original.getStatus(), patched.getStatus()) || patched.getStatus() == null) {
      return;
    }
    if (WORKFLOW_DECISION_STATUSES.contains(patched.getStatus())) {
      throw BadRequestException.of(
          ("Status '%s' can only be reached through the workflow /resolve or /close endpoints"
                  + " — PATCH cannot skip the authorization / notification side-effects those"
                  + " transitions run.")
              .formatted(patched.getStatus()));
    }
  }

  private void rejectAvailableTransitionsEditByNonAdmin(
      Task original, Task patched, boolean callerIsAdmin) {
    if (Objects.equals(original.getAvailableTransitions(), patched.getAvailableTransitions())) {
      return;
    }
    if (!callerIsAdmin) {
      throw BadRequestException.of(
          "Field '/availableTransitions' is workflow-owned and cannot be changed via PATCH.");
    }
  }

  private void rejectPayloadOrAboutEditAfterOpen(Task original, Task patched) {
    if (original.getStatus() == TaskEntityStatus.Open) {
      return;
    }
    if (!Objects.equals(original.getPayload(), patched.getPayload())) {
      throw frozenAfterOpenRejection("payload", original);
    }
    if (!Objects.equals(original.getAbout(), patched.getAbout())) {
      throw frozenAfterOpenRejection("about", original);
    }
  }

  private BadRequestException workflowOwnedFieldRejection(String field) {
    return BadRequestException.of(
        "Field '/%s' is workflow- or audit-owned and cannot be changed via PATCH."
            .formatted(field));
  }

  private BadRequestException frozenAfterOpenRejection(String field, Task original) {
    return BadRequestException.of(
        "Field '/%s' is frozen once task '%s' has left status Open (currently '%s')."
            .formatted(field, original.getId(), original.getStatus()));
  }

  @GET
  @Path("/{id}/batchItems")
  @Operation(
      operationId = "listBatchApprovalItems",
      summary = "List the entities of a batch approval task",
      responses = {
        @ApiResponse(responseCode = "200", description = "A page of the task's items"),
        @ApiResponse(responseCode = "404", description = "No batch approval task with this id")
      })
  public ResultList<BatchApprovalItem> listBatchApprovalItems(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @QueryParam("status") BatchApprovalItemStatus status,
      @QueryParam("offset") @DefaultValue("0") @Min(0) int offset,
      @QueryParam("limit") @DefaultValue("50") @Min(1) @Max(1000) int limit) {
    authorizeBatchApprovalRead(uriInfo, securityContext, id);
    return viewableItems(securityContext, batchApprovals.items(id, status, offset, limit));
  }

  @GET
  @Path("/{id}/batchItems/summary")
  @Operation(
      operationId = "getBatchApprovalSummary",
      summary = "Count the pending, approved and rejected entities of a batch approval task",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The counts",
            content = @Content(schema = @Schema(implementation = BatchApprovalSummary.class))),
        @ApiResponse(responseCode = "404", description = "No batch approval task with this id")
      })
  public BatchApprovalSummary getBatchApprovalSummary(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    authorizeBatchApprovalRead(uriInfo, securityContext, id);
    return batchApprovals.summary(id);
  }

  @POST
  @Path("/{id}/batchItems/decide")
  @Operation(
      operationId = "decideBatchApprovalItems",
      summary = "Approve or reject entities of a batch approval task",
      description =
          "Records the caller's decision on the listed items, or on every pending item. Only"
              + " items the caller may decide are recorded.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The counts after the decision",
            content = @Content(schema = @Schema(implementation = BatchApprovalSummary.class))),
        @ApiResponse(responseCode = "403", description = "The caller may decide none of the items"),
        @ApiResponse(responseCode = "409", description = "The run is still adding entities")
      })
  public BatchApprovalSummary decideBatchApprovalItems(
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Valid @NotNull DecideBatchItems decision) {
    return batchApprovals.decide(
        id,
        decision,
        securityContext.getUserPrincipal().getName(),
        getSubjectContext(securityContext).isAdmin());
  }

  // Whoever may read the task may read its items, as GET /{id} decides.
  private void authorizeBatchApprovalRead(
      UriInfo uriInfo, SecurityContext securityContext, UUID id) {
    getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED);
  }

  // Each item names an entity; the caller sees the items whose entity they may view.
  private ResultList<BatchApprovalItem> viewableItems(
      SecurityContext securityContext, ResultList<BatchApprovalItem> page) {
    Set<UUID> viewable =
        viewPermissionFilter.viewableIds(
            securityContext, page.getData().stream().map(BatchApprovalItem::getEntity).toList());
    page.setData(
        page.getData().stream()
            .filter(item -> viewable.contains(item.getEntity().getId()))
            .toList());
    return page;
  }

  @POST
  @Path("/{id}/resolve")
  @Operation(
      operationId = "resolveTask",
      summary = "Resolve a task",
      description = "Resolve a task with approval, rejection, or completion.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The resolved task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task not found"),
        @ApiResponse(responseCode = "403", description = "User not authorized to resolve task")
      })
  public Response resolveTask(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Valid ResolveTask resolveTask) {
    String userName = securityContext.getUserPrincipal().getName();
    Fields fields = getFields(FIELDS);
    Task task = repository.get(uriInfo, id, fields);

    repository.checkPermissionsForResolveTask(
        authorizer,
        task,
        false,
        securityContext,
        new TaskRepository.TaskResolutionInput(
            resolveTask.getPayload(), resolveTask.getNewValue()));
    validateTaskCanBeResolved(task);
    if (task.getType() == TaskEntityType.BatchApproval) {
      throw BadRequestException.of(
          "Task '%s' is decided entity by entity, through /v1/tasks/%s/batchItems/decide"
              .formatted(task.getId(), task.getId()));
    }

    // Use TaskWorkflowHandler to resolve the task and apply entity changes. The strict-transition
    // validation only fires when the caller explicitly named a transitionId — legacy callers that
    // pass resolutionType alone stay on the workflow handler's positive/negative default path (used
    // heavily by generic-workflow ITs and the recognizer-feedback flow). H1 still rejects the
    // empty-body exploit below via requireExplicitResolveIntent.
    //
    // Normalize blank transitionId to null once up-front so requireExplicitResolveIntent (which
    // rejects blank) and the follow-up "did the caller name a transitionId?" branches (which
    // used to only null-check) agree — otherwise transitionId="" + a valid resolutionType would
    // land in a 400 from validateTransition instead of the intended resolutionType-only path.
    String requestedTransitionId =
        nullOrEmpty(resolveTask.getTransitionId()) ? null : resolveTask.getTransitionId();
    requireExplicitResolveIntent(task, requestedTransitionId, resolveTask.getResolutionType());
    String transitionId =
        requestedTransitionId != null
            ? requestedTransitionId
            : TaskWorkflowLifecycleResolver.defaultTransitionId(
                task, resolveTask.getResolutionType());
    if (requestedTransitionId != null) {
      validateTransition(task, requestedTransitionId, resolveTask.getResolutionType());
    }
    String newValue = resolveTask.getNewValue();
    Object resolvedPayload = resolveTask.getPayload();
    String comment = resolveTask.getComment();
    validateTransitionComment(task, transitionId, comment);
    requireReassignForPayloadAssignees(task, transitionId, resolvedPayload, securityContext);

    Task resolvedTask =
        repository.resolveTaskWithWorkflow(
            task,
            transitionId,
            resolveTask.getResolutionType(),
            newValue,
            resolvedPayload,
            comment,
            userName,
            ChangeRequestReview.of(resolveTask));
    final boolean restrictedRegistryTarget =
        task.getAbout() != null
            && AIAssetApprovalWorkflow.ASSET_TYPES.contains(task.getAbout().getType())
            && !viewPermissionFilter.canView(securityContext, task.getAbout());
    return Response.ok(
            restrictedRegistryTarget
                ? TaskAboutVisibility.reviewSummary(resolvedTask)
                : resolvedTask)
        .build();
  }

  /**
   * The assign and reassign transitions carry their new assignees in the payload. On any other
   * transition, a payload that names different assignees changes who decides the task, which PATCH
   * and bulk Assign reserve to ReassignTask.
   */
  private void requireReassignForPayloadAssignees(
      Task task, String transitionId, Object payload, SecurityContext securityContext) {
    if (!isAssignmentTransition(transitionId) && changesAssignees(task, payload)) {
      repository.checkPermissionsForOwnerOnlyAction(
          authorizer, securityContext, task, "reassignTask");
    }
  }

  private static boolean isAssignmentTransition(String transitionId) {
    return transitionId != null && ASSIGNMENT_TRANSITIONS.contains(transitionId);
  }

  static boolean changesAssignees(Task task, Object payload) {
    JsonNode requested =
        payload == null ? MissingNode.getInstance() : JsonUtils.valueToTree(payload);
    JsonNode assignees = requested.path("assignees");
    boolean changes = false;
    if (assignees.isArray() && !assignees.isEmpty()) {
      Set<String> current = new HashSet<>();
      listOrEmpty(task.getAssignees())
          .forEach(
              assignee -> {
                current.add(String.valueOf(assignee.getId()));
                current.add(assignee.getName());
              });
      Set<String> wanted = new HashSet<>();
      assignees.forEach(
          assignee ->
              wanted.add(
                  assignee.hasNonNull("id")
                      ? assignee.get("id").asText()
                      : assignee.path("name").asText()));
      changes =
          !current.containsAll(wanted) || wanted.size() != listOrEmpty(task.getAssignees()).size();
    }
    return changes;
  }

  private ListFilter buildTaskListFilter(
      Include include,
      TaskEntityStatus status,
      String statusGroup,
      TaskEntityType type,
      String domain) {
    ListFilter filter = new ListFilter(include);
    if (statusGroup != null) {
      filter.addQueryParam("taskStatusGroup", statusGroup);
    } else if (status != null) {
      filter.addQueryParam("taskStatus", status.value());
    }
    if (type != null) {
      filter.addQueryParam("taskType", type.value());
    }
    repository.addDomainFilter(filter, domain);

    return filter;
  }

  private ListFilter buildCountFilter(
      UriInfo uriInfo,
      SecurityContext securityContext,
      String assignee,
      String createdBy,
      String aboutEntity,
      String mentionedUser,
      String domain,
      String view) {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    repository.addDomainFilter(filter, domain);

    String normalizedView = view == null ? null : view.trim().toLowerCase(Locale.ROOT);

    if (nullOrEmpty(normalizedView)) {
      applyLegacyCountFilters(filter, assignee, createdBy, aboutEntity, mentionedUser);

      return filter;
    }

    switch (normalizedView) {
      case COUNT_VIEW_ALL, COUNT_VIEW_VISIBLE -> {
        boolean hasLegacyUserFilter =
            assignee != null || createdBy != null || mentionedUser != null;

        if (hasLegacyUserFilter) {
          applyLegacyCountFilters(filter, assignee, createdBy, aboutEntity, mentionedUser);
        } else {
          addCurrentUserVisibleFilters(filter, uriInfo, securityContext);
          if (aboutEntity != null) {
            filter.addQueryParam("aboutEntity", aboutEntity);
          }
        }
      }
      case COUNT_VIEW_ASSIGNED -> filter.addQueryParam(
          "assigneeIds", getCurrentUserAssigneeIds(securityContext));
      case COUNT_VIEW_OWNED -> filter.addQueryParam(
          "ownedByIds", getCurrentUserOwnedIds(uriInfo, securityContext));
      case COUNT_VIEW_CREATED -> filter.addQueryParam(
          "createdById", getCurrentUserId(securityContext));
      case COUNT_VIEW_MENTIONED -> filter.addQueryParam(
          "mentionedUser", getCurrentUserMentionedFqn(securityContext));
      case COUNT_VIEW_ENTITY -> {
        // aboutEntity is applied below when present.
      }
      default -> applyLegacyCountFilters(filter, assignee, createdBy, aboutEntity, mentionedUser);
    }

    if (aboutEntity != null) {
      filter.addQueryParam("aboutEntity", aboutEntity);
    }

    return filter;
  }

  private void applyLegacyCountFilters(
      ListFilter filter,
      String assignee,
      String createdBy,
      String aboutEntity,
      String mentionedUser) {
    if (assignee != null) {
      filter.addQueryParam("assignee", assignee);
    }
    if (createdBy != null) {
      filter.addQueryParam("createdBy", createdBy);
    }
    if (aboutEntity != null) {
      filter.addQueryParam("aboutEntity", aboutEntity);
    }
    if (mentionedUser != null) {
      filter.addQueryParam("mentionedUser", mentionedUser);
    }
  }

  private void addCurrentUserVisibleFilters(
      ListFilter filter, UriInfo uriInfo, SecurityContext securityContext) {
    filter.addQueryParam("visibleAssigneeIds", getCurrentUserAssigneeIds(securityContext));
    filter.addQueryParam("visibleOwnedByIds", getCurrentUserOwnedIds(uriInfo, securityContext));
  }

  private String getCurrentUserAssigneeIds(SecurityContext securityContext) {
    String userName = securityContext.getUserPrincipal().getName();
    User user = Entity.getEntityByName(Entity.USER, userName, "teams", Include.NON_DELETED);

    List<String> assigneeIds = new ArrayList<>();
    assigneeIds.add("'" + user.getId() + "'");
    if (user.getTeams() != null) {
      assigneeIds.addAll(user.getTeams().stream().map(team -> "'" + team.getId() + "'").toList());
    }

    return String.join(",", assigneeIds);
  }

  private String getCurrentUserOwnedIds(UriInfo uriInfo, SecurityContext securityContext) {
    String userName = securityContext.getUserPrincipal().getName();
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    User user = userRepository.getByName(uriInfo, userName, userRepository.getFields("email"));
    List<EntityReference> groupTeams =
        userRepository.getGroupTeams(uriInfo, securityContext, user.getEmail());

    List<String> ownerIds = new ArrayList<>();
    ownerIds.add("'" + user.getId() + "'");
    if (groupTeams != null) {
      ownerIds.addAll(groupTeams.stream().map(team -> "'" + team.getId() + "'").toList());
    }

    return String.join(",", ownerIds);
  }

  private String getCurrentUserId(SecurityContext securityContext) {
    String userName = securityContext.getUserPrincipal().getName();
    User user = Entity.getEntityByName(Entity.USER, userName, "", Include.NON_DELETED);

    return user.getId().toString();
  }

  private String getCurrentUserMentionedFqn(SecurityContext securityContext) {
    String userName = securityContext.getUserPrincipal().getName();
    User user = Entity.getEntityByName(Entity.USER, userName, "", Include.NON_DELETED);

    return nullOrEmpty(user.getFullyQualifiedName())
        ? user.getName()
        : user.getFullyQualifiedName();
  }

  @POST
  @Path("/{id}/close")
  @Operation(
      operationId = "closeTask",
      summary = "Close a task without resolution",
      description =
          "Close a task without applying any changes. Only the creator or assignee can close.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The closed task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task not found"),
        @ApiResponse(responseCode = "403", description = "User not authorized to close task")
      })
  public Response closeTask(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Parameter(description = "Comment for closing the task") @QueryParam("comment")
          String comment) {
    String userName = securityContext.getUserPrincipal().getName();
    Fields fields = getFields(FIELDS);
    Task task = repository.get(uriInfo, id, fields);

    repository.checkPermissionsForResolveTask(authorizer, task, true, securityContext);
    validateTaskCanBeClosed(task);
    requireClosable(task);

    Task closedTask = repository.closeTaskAndCancelWorkflowRun(task, userName, comment);
    return Response.ok(closedTask).build();
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteTask",
      summary = "Delete a task",
      description = "Delete a task by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Task not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the task")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    // Use TaskResourceContext so isTaskFiler() can read task.createdBy. The default
    // EntityResource.delete builds a generic ResourceContext that loads only owners/tags/domains,
    // which would leave createdBy null and prevent the filer-delete-own-task TaskAuthorPolicy
    // rule from matching. Include.ALL so a hardDelete request can fetch a previously soft-deleted
    // task for the authorization check.
    Task task = repository.get(uriInfo, id, getFields(FIELDS), Include.ALL, false);
    OperationContext operationContext = new OperationContext(Entity.TASK, MetadataOperation.DELETE);
    authorizer.authorize(securityContext, operationContext, new TaskResourceContext(task));
    requireClosable(task);
    RestUtil.DeleteResponse<Task> response =
        repository.delete(securityContext.getUserPrincipal().getName(), id, false, hardDelete);
    if (hardDelete) {
      limits.invalidateCache(entityType);
    }
    addHref(uriInfo, response.entity());
    ChangeRequestVisibility.withoutUnreadableValues(
        authorizer, securityContext, List.of(response.entity()));
    return response.toResponse();
  }

  // ========================= Suggestion Endpoints =========================

  @PUT
  @Path("/{id}/suggestion/apply")
  @Operation(
      operationId = "applySuggestion",
      summary = "Apply a suggestion task",
      description =
          "Apply a suggestion task to its target entity. "
              + "This approves the suggestion and applies the suggested change to the entity. "
              + "Only works for tasks with type=Suggestion and SuggestionPayload.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The applied suggestion task",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "400", description = "Task is not a suggestion task"),
        @ApiResponse(responseCode = "404", description = "Task not found"),
        @ApiResponse(responseCode = "403", description = "User not authorized to apply suggestion")
      })
  public Response applySuggestion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Parameter(description = "Comment for the approval") @QueryParam("comment") String comment) {
    String userName = securityContext.getUserPrincipal().getName();
    Fields fields = getFields(FIELDS);
    Task task = repository.get(uriInfo, id, fields);

    if (task.getType() != TaskEntityType.Suggestion) {
      throw new IllegalArgumentException("Task is not a suggestion task. Type: " + task.getType());
    }

    if (task.getPayload() == null) {
      throw new IllegalArgumentException("Task does not have a payload");
    }

    repository.checkPermissionsForResolveTask(authorizer, task, false, securityContext);
    validateTaskCanBeResolved(task);

    // Match /resolve's guard: validateTransition only fires when defaultTransitionId resolves
    // to a concrete id the workflow actually exposes. A task that has not yet stamped
    // availableTransitions (still at PENDING_WORKFLOW_START_STAGE_ID, or a workflow whose
    // approve/reject transition is named differently) returns null / an unmatchable literal
    // here — findTransition would then throw 400 and break approvals that used to succeed.
    String suggestionApproveTransitionId =
        TaskWorkflowLifecycleResolver.defaultTransitionId(task, TaskResolutionType.Approved);
    if (suggestionApproveTransitionId != null) {
      validateTransition(task, suggestionApproveTransitionId, TaskResolutionType.Approved);
    }
    validateTransitionComment(task, suggestionApproveTransitionId, comment);
    Task resolvedTask =
        repository.resolveTaskWithWorkflow(
            task,
            suggestionApproveTransitionId,
            TaskResolutionType.Approved,
            null,
            null,
            comment,
            userName);
    return Response.ok(resolvedTask).build();
  }

  // ========================= Bulk Operations Endpoint =========================

  @POST
  @Path("/bulk")
  @Operation(
      operationId = "bulkTaskOperation",
      summary = "Perform bulk operations on tasks",
      description =
          "Perform bulk operations on multiple tasks. Supported operations: "
              + "Approve, Reject, Assign, UpdatePriority, Cancel. "
              + "For suggestion tasks, Approve will also apply the suggestion to the target entity.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Bulk operation results",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkTaskOperationResult.class))),
        @ApiResponse(responseCode = "400", description = "Invalid operation or parameters")
      })
  public Response bulkOperation(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid BulkTaskOperation bulkOperation) {
    String userName = securityContext.getUserPrincipal().getName();

    List<BulkTaskOperationResultItem> results = new ArrayList<>();
    int successful = 0;
    int failed = 0;

    for (String taskIdStr : bulkOperation.getTaskIds()) {
      BulkTaskOperationResultItem result = new BulkTaskOperationResultItem();
      result.setTaskId(taskIdStr);

      try {
        if (taskIdStr == null || taskIdStr.isBlank()) {
          throw new IllegalArgumentException("Task ID must not be empty");
        }

        UUID taskId;
        try {
          taskId = UUID.fromString(taskIdStr);
        } catch (IllegalArgumentException e) {
          Task task =
              repository.getByName(
                  uriInfo, taskIdStr, getFields(FIELDS), Include.NON_DELETED, false);
          taskId = task.getId();
        }

        Fields fields = getFields(FIELDS);
        Task task = repository.get(uriInfo, taskId, fields);

        processBulkOperation(uriInfo, task, bulkOperation, userName, securityContext);

        result.setStatus(BulkTaskOperationResultItem.Status.SUCCESS);
        successful++;
      } catch (Exception e) {
        result.setStatus(BulkTaskOperationResultItem.Status.FAILED);
        String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        result.setError(errorMsg);
        failed++;
        LOG.warn("Bulk operation failed for task {}: {}", taskIdStr, errorMsg, e);
      }

      results.add(result);
    }

    BulkTaskOperationResult response = new BulkTaskOperationResult();
    response.setTotalRequested(bulkOperation.getTaskIds().size());
    response.setSuccessful(successful);
    response.setFailed(failed);
    response.setResults(results);

    return Response.ok(response).build();
  }

  private void processBulkOperation(
      UriInfo uriInfo,
      Task task,
      BulkTaskOperation bulkOperation,
      String userName,
      SecurityContext securityContext) {
    BulkTaskOperationType operation = bulkOperation.getOperation();
    BulkTaskOperationParams params = bulkOperation.getParams();
    String comment = params != null ? params.getComment() : null;

    switch (operation) {
      case Approve -> {
        repository.checkPermissionsForResolveTask(authorizer, task, false, securityContext);
        validateTaskCanBeResolved(task);
        String approveTransitionId =
            TaskWorkflowLifecycleResolver.defaultTransitionId(task, TaskResolutionType.Approved);
        // Same guard as /resolve — only validate when defaultTransitionId resolved. See the
        // comment on applySuggestion for the exact scenarios this covers.
        if (approveTransitionId != null) {
          validateTransition(task, approveTransitionId, TaskResolutionType.Approved);
        }
        validateTransitionComment(task, approveTransitionId, comment);
        repository.resolveTaskWithWorkflow(
            task, approveTransitionId, TaskResolutionType.Approved, null, null, comment, userName);
      }
      case Reject -> {
        repository.checkPermissionsForResolveTask(authorizer, task, false, securityContext);
        validateTaskCanBeResolved(task);
        String rejectTransitionId =
            TaskWorkflowLifecycleResolver.defaultTransitionId(task, TaskResolutionType.Rejected);
        if (rejectTransitionId != null) {
          validateTransition(task, rejectTransitionId, TaskResolutionType.Rejected);
        }
        validateTransitionComment(task, rejectTransitionId, comment);
        repository.resolveTaskWithWorkflow(
            task, rejectTransitionId, TaskResolutionType.Rejected, null, null, comment, userName);
      }
      case Assign -> {
        if (params == null || params.getAssignees() == null || params.getAssignees().isEmpty()) {
          throw new IllegalArgumentException("Assignees required for Assign operation");
        }
        requireEditableThroughApi(task);
        repository.checkPermissionsForOwnerOnlyAction(
            authorizer, securityContext, task, "reassignTask");
        StatusUpdateTasks.requireReassignableBy(task, isAdmin(securityContext));
        List<EntityReference> newAssignees =
            params.getAssignees().stream().map(this::resolveUserOrTeam).toList();
        task.setAssignees(newAssignees);
        task.setUpdatedBy(userName);
        task.setUpdatedAt(System.currentTimeMillis());
        updateTaskInBulk(uriInfo, task, userName);
      }
      case UpdatePriority -> {
        if (params == null || params.getPriority() == null) {
          throw new IllegalArgumentException("Priority required for UpdatePriority operation");
        }
        requireEditableThroughApi(task);
        repository.checkPermissionsForOwnerOnlyAction(
            authorizer, securityContext, task, "changeTaskPriority");
        task.setPriority(params.getPriority());
        task.setUpdatedBy(userName);
        task.setUpdatedAt(System.currentTimeMillis());
        updateTaskInBulk(uriInfo, task, userName);
      }
      case Cancel -> {
        repository.checkPermissionsForResolveTask(authorizer, task, true, securityContext);
        validateTaskCanBeClosed(task);
        requireClosable(task);
        repository.closeTaskAndCancelWorkflowRun(task, userName, comment);
      }
    }
  }

  /**
   * A bulk response carries no single task for the REST response filter to record, so each
   * updated task records its own change event, as an async delete does.
   */
  private void updateTaskInBulk(UriInfo uriInfo, Task task, String userName) {
    RestUtil.PutResponse<Task> response = repository.createOrUpdate(uriInfo, task, userName);
    repository.storeChangeEventForAsyncOperation(
        response.getEntity(), response.getChangeType(), false, userName);
  }

  /**
   * Per-token validation for a comma-separated enum query param. Surfaces a 400 if any token
   * isn't a recognized {@link Enum} value in the form the API takes (the enum's {@code toString()},
   * which is the schema value for generated enums), so callers see a clear error instead of an opaque
   * empty result set or a downstream SQL surprise.
   */
  private <E extends Enum<E>> void validateCsvAgainstEnum(
      String paramName, String csv, Class<E> enumClass) {
    Set<String> allowed =
        Arrays.stream(enumClass.getEnumConstants()).map(Enum::toString).collect(Collectors.toSet());
    Arrays.stream(csv.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .forEach(
            token -> {
              if (!allowed.contains(token)) {
                throw BadRequestException.of(
                    String.format(
                        "Invalid '%s' value '%s'. Allowed values: %s", paramName, token, allowed));
              }
            });
  }

  /**
   * Per-token validation for the {@code accessType} CSV. Reuses the schema-generated
   * {@link DataAccessType} enum.
   */
  private void validateCsvAgainstAccessType(String csv) {
    validateCsvAgainstEnum("accessType", csv, DataAccessType.class);
  }

  /**
   * Rejects unknown transitionIds at the API boundary and cross-checks that any caller-supplied
   * {@code resolutionType} matches the transition's declared resolutionType. Without this the
   * resolve endpoint accepted an empty transitionId (silently approving via the workflow's
   * "positive" default) and allowed {@code {"transitionId":"reject","resolutionType":"Approved"}}
   * to override the intended action and approve a request through the reject button.
   */
  private void validateTransition(
      final Task task,
      final String transitionId,
      final TaskResolutionType requestedResolutionType) {
    final TaskAvailableTransition transition =
        TaskWorkflowLifecycleResolver.findTransition(task, transitionId);
    if (transition == null) {
      throw BadRequestException.of(
          "Transition '%s' is not available for task '%s'.".formatted(transitionId, task.getId()));
    }
    final TaskResolutionType declared = transition.getResolutionType();
    if (requestedResolutionType != null
        && declared != null
        && requestedResolutionType != declared) {
      throw BadRequestException.of(
          "Transition '%s' resolves as '%s'; resolutionType '%s' conflicts."
              .formatted(transitionId, declared, requestedResolutionType));
    }
  }

  /**
   * Reject an empty resolve body ({@code POST /resolve} with no {@code transitionId} and no
   * {@code resolutionType}) — that used to fall through to the workflow handler's positive default
   * and silently approve. Any caller must state intent by naming a transition or a resolutionType;
   * the workflow handler still picks the concrete transition when only resolutionType is supplied
   * so legacy generic-workflow callers keep working.
   */
  private void requireExplicitResolveIntent(
      final Task task,
      final String requestedTransitionId,
      final TaskResolutionType requestedResolutionType) {
    boolean anyIntent =
        (requestedTransitionId != null && !requestedTransitionId.isBlank())
            || requestedResolutionType != null;
    if (!anyIntent) {
      throw BadRequestException.of(
          "Task '%s' resolve requires a transitionId or resolutionType.".formatted(task.getId()));
    }
  }

  /**
   * Enforces the workflow's {@code requiresComment=true} contract at the API boundary — scoped to
   * DataAccessRequest tasks only. DAR reject / revoke without a reason strands the requester with
   * no feedback loop (see the DAR QA report), so the backend rejects those with a 400. Other task
   * families (Description / Owner / Tier / Glossary / Custom / Suggestion / IncidentResolution)
   * declare {@code requiresComment=true} in their workflow JSON as a UI hint only — their reject
   * paths remain callable with an empty comment. Enforcing globally regressed every non-DAR reject
   * spec on OSS + Collate; keep the guard narrow to the flow whose UX actually needs it.
   */
  private void validateTransitionComment(
      final Task task, final String transitionId, final String comment) {
    if (task.getType() != TaskEntityType.DataAccessRequest) {
      return;
    }
    final TaskAvailableTransition transition =
        TaskWorkflowLifecycleResolver.findTransition(task, transitionId);
    if (transition != null
        && Boolean.TRUE.equals(transition.getRequiresComment())
        && (comment == null || comment.isBlank())) {
      throw BadRequestException.of(
          String.format(
              "Transition '%s' on task '%s' requires a non-empty comment.",
              transitionId, task.getId()));
    }
  }

  /**
   * A {@code Granted} DAR still holds live access on the source system, so "close" is not a
   * valid teardown path — the caller must go through the {@code revoke} transition on
   * {@code /resolve} which drives the PolicyAgent revoke enforcement. Closing a Granted task
   * used to mark it {@code Cancelled} while leaving access on and wedging the task so no
   * further transition would fire. Same argument for {@code Approved} / {@code ManualRevoke}
   * whose workflows still expose open transitions.
   */
  private void validateTaskCanBeClosed(final Task task) {
    final TaskEntityStatus status = task.getStatus();
    final boolean liveOrPendingRevoke =
        status == TaskEntityStatus.Granted
            || status == TaskEntityStatus.Approved
            || status == TaskEntityStatus.ManualRevoke;
    if (liveOrPendingRevoke) {
      throw BadRequestException.of(
          "Task '%s' is '%s' — close is not allowed; use the revoke transition instead."
              .formatted(task.getId(), status));
    }
  }

  private void validateTaskCanBeResolved(Task task) {
    TaskEntityStatus status = task.getStatus();
    if (status == TaskEntityStatus.Open
        || status == TaskEntityStatus.InProgress
        || status == TaskEntityStatus.Pending) {
      return;
    }

    // Approved / Granted / ManualRevoke are non-terminal only for workflows that expose further
    // transitions out of them (Data Access Request: Approved → markAsGranted/revoke,
    // Granted → revoke, ManualRevoke → markAsRevoked). For workflows where these are terminal
    // (Glossary, DescriptionUpdate, etc.), availableTransitions is empty and the task must stay
    // closed — re-resolving it would re-run postUpdate hooks and clobber resolution.
    if ((status == TaskEntityStatus.Approved
            || status == TaskEntityStatus.Granted
            || status == TaskEntityStatus.ManualRevoke)
        && task.getAvailableTransitions() != null
        && !task.getAvailableTransitions().isEmpty()) {
      return;
    }

    throw BadRequestException.of(
        String.format("Task '%s' is already in status '%s'", task.getId(), status));
  }

  // ========================= Comment Endpoints =========================

  @POST
  @Path("/{id}/comments")
  @Operation(
      operationId = "addTaskComment",
      summary = "Add a comment to a task",
      description = "Add a comment to a task. Anyone who can view the task can add comments.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task with the new comment",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task not found")
      })
  public Response addComment(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Valid CreateTaskComment createComment) {
    String userName = securityContext.getUserPrincipal().getName();
    Fields fields = getFields(FIELDS);
    Task task = repository.get(uriInfo, id, fields);

    // The response returns the full Task (payload, assignees, comment history), so adding a
    // comment discloses the task's target entity. Require the same ViewBasic the entity itself
    // requires — otherwise a caller denied access to the entity reads its task through this
    // endpoint (issue #18158). A task with no target has nothing to gate.
    authorizeViewOnAboutEntity(securityContext, task.getAbout());
    // The response also returns the task's proposed values, which only those who may read its
    // change request see.
    ChangeRequestVisibility.requireTaskVisible(authorizer, securityContext, task);

    TaskComment comment =
        new TaskComment()
            .withId(UUID.randomUUID())
            .withMessage(createComment.getMessage())
            .withAuthor(Entity.getEntityReferenceByName(Entity.USER, userName, Include.NON_DELETED))
            .withCreatedAt(System.currentTimeMillis());

    Task updatedTask = repository.addComment(task, comment);
    return Response.ok(updatedTask)
        .header(RestUtil.CHANGE_CUSTOM_HEADER, EventType.ENTITY_UPDATED.value())
        .build();
  }

  @PATCH
  @Path("/{id}/comments/{commentId}")
  @Operation(
      operationId = "editTaskComment",
      summary = "Edit a task comment",
      description = "Edit a comment on a task. Only the comment author can edit their own comment.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task with the updated comment",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task or comment not found"),
        @ApiResponse(responseCode = "403", description = "User not authorized to edit this comment")
      })
  public Response editComment(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Parameter(description = "Comment Id", schema = @Schema(type = "UUID"))
          @PathParam("commentId")
          UUID commentId,
      @Valid CreateTaskComment updateComment) {
    String userName = securityContext.getUserPrincipal().getName();
    Fields fields = getFields(FIELDS);
    Task task = repository.get(uriInfo, id, fields);
    ChangeRequestVisibility.requireTaskVisible(authorizer, securityContext, task);

    Task updatedTask =
        repository.editComment(task, commentId, updateComment.getMessage(), userName);
    return Response.ok(updatedTask).build();
  }

  @DELETE
  @Path("/{id}/comments/{commentId}")
  @Operation(
      operationId = "deleteTaskComment",
      summary = "Delete a task comment",
      description =
          "Delete a comment from a task. The comment author or an admin can delete a comment.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The task with the comment removed",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Task.class))),
        @ApiResponse(responseCode = "404", description = "Task or comment not found"),
        @ApiResponse(
            responseCode = "403",
            description = "User not authorized to delete this comment")
      })
  public Response deleteComment(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Task Id", schema = @Schema(type = "UUID")) @PathParam("id") UUID id,
      @Parameter(description = "Comment Id", schema = @Schema(type = "UUID"))
          @PathParam("commentId")
          UUID commentId) {
    String userName = securityContext.getUserPrincipal().getName();
    User user = Entity.getEntityByName(Entity.USER, userName, "", Include.NON_DELETED);
    boolean isAdmin = Boolean.TRUE.equals(user.getIsAdmin());

    Fields fields = getFields(FIELDS);
    Task task = repository.get(uriInfo, id, fields);
    ChangeRequestVisibility.requireTaskVisible(authorizer, securityContext, task);

    Task updatedTask = repository.deleteComment(task, commentId, userName, isAdmin);
    return Response.ok(updatedTask).build();
  }

  private Task getTask(CreateTask create, String user) {
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withName(create.getName())
            .withDisplayName(create.getDisplayName())
            .withDescription(create.getDescription())
            .withCategory(create.getCategory())
            .withType(create.getType())
            .withStatus(TaskEntityStatus.Open)
            .withPriority(create.getPriority() != null ? create.getPriority() : TaskPriority.Medium)
            .withPayload(create.getPayload())
            .withDueDate(create.getDueDate())
            .withExternalReference(create.getExternalReference())
            .withTags(create.getTags())
            .withCreatedBy(Entity.getEntityReferenceByName(Entity.USER, user, Include.NON_DELETED))
            .withCreatedAt(System.currentTimeMillis())
            .withUpdatedBy(user)
            .withUpdatedAt(System.currentTimeMillis());

    if (create.getAbout() != null) {
      EntityLink link = EntityLink.parse(create.getAbout());
      EntityUtil.rejectColumnInTableFqn(link, Include.NON_DELETED);
      task.setAbout(
          Entity.getEntityReferenceByName(
              link.getEntityType(), link.getEntityFQN(), Include.NON_DELETED));
    }

    // Note: domains are inherited from the target entity (about) automatically in
    // TaskRepository.prepare()
    // No need to set domains manually here

    if (create.getAssignees() != null) {
      task.setAssignees(create.getAssignees().stream().map(this::resolveUserOrTeam).toList());
    }

    if (create.getReviewers() != null) {
      task.setReviewers(create.getReviewers().stream().map(this::resolveUserOrTeam).toList());
    }

    return task;
  }

  private EntityReference resolveUserOrTeam(String fqn) {
    try {
      return Entity.getEntityReferenceByName(Entity.USER, fqn, Include.NON_DELETED);
    } catch (Exception e) {
      return Entity.getEntityReferenceByName(Entity.TEAM, fqn, Include.NON_DELETED);
    }
  }
}
