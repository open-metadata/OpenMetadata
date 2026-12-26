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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;
import static org.openmetadata.service.governance.workflows.elements.TriggerFactory.getTriggerWorkflowId;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.impl.cfg.TransactionContext;
import org.flowable.common.engine.impl.cfg.TransactionListener;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.context.Context;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.DataAccessRequestPayload;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.SuggestionPayload;
import org.openmetadata.schema.type.TaskAvailableTransition;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskPriority;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.handlers.IncidentTcrsSyncHandler;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.governance.approval.ChangeRequestReview;
import org.openmetadata.service.governance.approval.ChangeRequestTasks;
import org.openmetadata.service.governance.workflows.OntologyApprovalWorkflow;
import org.openmetadata.service.governance.workflows.StatusUpdateTasks;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowInstanceTerminator;
import org.openmetadata.service.governance.workflows.WorkflowInstanceTerminator.TaskCloseRequest;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.FieldRelationshipDAO.FieldRelationship;
import org.openmetadata.service.resources.feeds.MessageParser;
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
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;
import org.openmetadata.service.tasks.IncidentWorkflowStages;
import org.openmetadata.service.tasks.TableConstraintSuggestion;
import org.openmetadata.service.tasks.TaskFieldTarget;
import org.openmetadata.service.tasks.TaskFieldValidator;
import org.openmetadata.service.tasks.TaskFormExecutionResolver;
import org.openmetadata.service.tasks.TaskIdGenerator;
import org.openmetadata.service.tasks.TaskResolutionScope;
import org.openmetadata.service.tasks.TaskReviewVotes;
import org.openmetadata.service.tasks.TaskTargetOperations;
import org.openmetadata.service.tasks.TaskWorkflowHandler;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver;
import org.openmetadata.service.tasks.TaskWorkflowLifecycleResolver.WorkflowStartVariables;
import org.openmetadata.service.tasks.TestCaseSuggestion;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil.PutResponse;

@Slf4j
@Repository
public class TaskRepository extends EntityRepository<Task> {

  public static final String COLLECTION_PATH = "/v1/tasks";
  private static final String NO_MATCH_DOMAIN_ID = "'00000000-0000-0000-0000-000000000000'";
  public static final String FIELD_ASSIGNEES = "assignees";
  public static final Comparator<EntityReference> ASSIGNEE_ORDER =
      Comparator.comparing(EntityReference::getName, Comparator.nullsLast(String::compareTo))
          .thenComparing(EntityUtil.compareEntityReferenceById);

  public static final String FIELD_REVIEWERS = "reviewers";
  public static final String FIELD_REVIEW_VOTES = "reviewVotes";
  private static final int REVIEW_VOTE_WRITE_ATTEMPTS = 3;
  public static final String FIELD_WATCHERS = "watchers";
  public static final String FIELD_ABOUT = "about";
  public static final String FIELD_COMMENTS = "comments";
  public static final String FIELD_RESOLUTION = "resolution";
  public static final String FIELD_CREATED_BY = "createdBy";
  public static final String FIELD_PAYLOAD = "payload";

  public static final List<TaskEntityStatus> OPEN_TASK_STATUSES =
      List.of(TaskEntityStatus.Open, TaskEntityStatus.InProgress, TaskEntityStatus.Pending);

  // Stage a workflow-managed task holds after being persisted but before its Flowable instance
  // starts.
  public static final String PENDING_WORKFLOW_START_STAGE_ID = "pending-workflow-start";
  public static final String WORKFLOW_START_FAILED_STAGE_ID = "workflow-start-failed";

  private static final Set<TaskEntityStatus> ALREADY_OPEN_STATUSES =
      Set.of(TaskEntityStatus.Open, TaskEntityStatus.InProgress);

  /**
   * Statuses for which a task is still live (non-terminal): work can still progress. Approved and
   * Granted are intermediate stages in multi-stage approval/grant workflows, not terminal states.
   * ManualRevoke means access was granted at the source and the workflow is parked waiting for a
   * human to confirm the revoke — the access is still live, so a new DAR against the same entity
   * must be blocked. Every other status — Rejected, Revoked, Completed, Cancelled, Failed,
   * Expired — is terminal and frees the creator to file a new Data Access Request for the same
   * entity. Must stay in sync with the canonical {@code CreateTask.isTerminalTaskStatus} predicate
   * and the {@code active} status group in {@link ListFilter}.
   */
  public static final List<TaskEntityStatus> NON_TERMINAL_TASK_STATUSES =
      List.of(
          TaskEntityStatus.Open,
          TaskEntityStatus.InProgress,
          TaskEntityStatus.Pending,
          TaskEntityStatus.Approved,
          TaskEntityStatus.Granted,
          TaskEntityStatus.ManualRevoke);

  /**
   * Set view of {@link #NON_TERMINAL_TASK_STATUSES} for O(1) membership checks. Derived from the
   * canonical list so the two cannot drift — the DAR duplicate-check test guards the list, and this
   * inherits that guarantee automatically.
   */
  public static final Set<TaskEntityStatus> NON_TERMINAL_STATUSES =
      Set.copyOf(NON_TERMINAL_TASK_STATUSES);

  public static boolean isTerminalStatus(TaskEntityStatus status) {
    return status != null && !NON_TERMINAL_STATUSES.contains(status);
  }

  private static final List<String> NON_TERMINAL_TASK_STATUS_VALUES =
      NON_TERMINAL_TASK_STATUSES.stream().map(TaskEntityStatus::value).toList();

  public TaskRepository() {
    super(
        COLLECTION_PATH,
        Entity.TASK,
        Task.class,
        Entity.getCollectionDAO().taskDAO(),
        "assignees,reviewers,watchers,about,createdBy,comments",
        "assignees,reviewers,watchers,about,createdBy,comments");
    supportsSearch = true;
    quoteFqn = false;
    this.allowedFields.add(FIELD_ASSIGNEES);
    this.allowedFields.add(FIELD_REVIEWERS);
    this.allowedFields.add(FIELD_WATCHERS);
    this.allowedFields.add(FIELD_ABOUT);
    this.allowedFields.add(FIELD_COMMENTS);
    this.allowedFields.add(FIELD_RESOLUTION);
    this.allowedFields.add(FIELD_DOMAINS);
    this.allowedFields.add(FIELD_CREATED_BY);
    this.allowedFields.add(FIELD_PAYLOAD);
  }

  public TaskRepository(Jdbi jdbi) {
    super(
        COLLECTION_PATH,
        Entity.TASK,
        Task.class,
        initializeTaskDao(jdbi),
        "assignees,reviewers,watchers,about,createdBy,comments",
        "assignees,reviewers,watchers,about,createdBy,comments");
    supportsSearch = true;
    quoteFqn = false;
    this.allowedFields.add(FIELD_ASSIGNEES);
    this.allowedFields.add(FIELD_REVIEWERS);
    this.allowedFields.add(FIELD_WATCHERS);
    this.allowedFields.add(FIELD_ABOUT);
    this.allowedFields.add(FIELD_COMMENTS);
    this.allowedFields.add(FIELD_RESOLUTION);
    this.allowedFields.add(FIELD_DOMAINS);
    this.allowedFields.add(FIELD_CREATED_BY);
    this.allowedFields.add(FIELD_PAYLOAD);
  }

  @Override
  public ResultList<Task> listAfter(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String after) {
    applyTaskDomainFilter(filter);
    return super.listAfter(uriInfo, fields, filter, limitParam, after);
  }

  @Override
  public ResultList<Task> listBefore(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String before) {
    applyTaskDomainFilter(filter);
    return super.listBefore(uriInfo, fields, filter, limitParam, before);
  }

  /**
   * Timestamp listings carry the selected timestamp in the name cursor's slot. The search reindex
   * still uses the name cursor that it seeds by offset.
   */
  @Override
  public String getCursorValue(Task entity, ListFilter filter) {
    if (!TaskListOrder.isRequestedBy(filter)) {
      return super.getCursorValue(entity, filter);
    }
    Long timestamp =
        TaskListOrder.usesUpdatedAt(filter) ? entity.getUpdatedAt() : entity.getCreatedAt();
    return getCursorValue(String.valueOf(timestamp), String.valueOf(entity.getId()));
  }

  public ResultList<Task> listDataAccessRequests(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limit, int offset, String sortOrder) {
    applyTaskDomainFilter(filter);
    String direction = "ASC".equalsIgnoreCase(sortOrder) ? "ASC" : "DESC";
    CollectionDAO.TaskDAO taskDAO = (CollectionDAO.TaskDAO) dao;
    int total = taskDAO.listTasksByCreatedAtCount(filter.getCondition(), filter.getQueryParams());
    List<String> jsons =
        taskDAO.listTasksByCreatedAt(
            filter.getCondition(), filter.getQueryParams(), direction, limit, offset);
    List<Task> entities = JsonUtils.readObjects(jsons, Task.class);
    setFieldsInBulk(fields, entities);
    entities.forEach(entity -> withHref(uriInfo, entity));
    return new ResultList<>(entities, offset, limit, total);
  }

  public void addDomainFilter(ListFilter filter, String domainFilter) {
    if (nullOrEmpty(domainFilter)) {
      return;
    }

    List<EntityReference> domains =
        Arrays.stream(domainFilter.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(domain -> Entity.getEntityReferenceByName(DOMAIN, domain, NON_DELETED))
            .toList();

    // A domain covers its sub-domains, as the navbar pick does.
    if (!nullOrEmpty(domains)) {
      filter.addQueryParam(
          "requestedDomainId",
          domains.stream()
              .map(EntityUtil::domainAndSubDomainIds)
              .collect(java.util.stream.Collectors.joining(",")));
    }
  }

  private static CollectionDAO.TaskDAO initializeTaskDao(Jdbi jdbi) {
    if (Entity.getJdbi() == null) {
      Entity.setJdbi(jdbi);
    }
    if (Entity.getCollectionDAO() == null) {
      Entity.setCollectionDAO(jdbi.onDemand(CollectionDAO.class));
    }
    return Entity.getCollectionDAO().taskDAO();
  }

  public void applyTaskDomainFilter(ListFilter filter) {
    String requestedDomainId = filter.getQueryParam("requestedDomainId");
    String domainId = filter.getQueryParam("domainId");
    boolean domainAccessControl = Boolean.parseBoolean(filter.getQueryParam("domainAccessControl"));

    if (requestedDomainId != null) {
      String effectiveDomainId =
          domainId != null ? intersectDomainIds(requestedDomainId, domainId) : requestedDomainId;
      filter.addQueryParam("domainId", effectiveDomainId);
      domainId = effectiveDomainId;
    }

    if (domainId == null) {
      filter.removeQueryParam("requestedDomainId");
      return;
    }

    // Task queries should only return tasks in the effective domain set. Unlike generic entity
    // listing, no-domain fallback should not apply once task domain scoping is in effect.
    if (ListFilter.NULL_PARAM.equals(domainId) || nullOrEmpty(domainId)) {
      filter.addQueryParam("domainId", NO_MATCH_DOMAIN_ID);
      filter.removeQueryParam("entityType");
    }

    if (domainAccessControl) {
      filter.removeQueryParam("domainAccessControl");
    }
    filter.removeQueryParam("requestedDomainId");
  }

  static String intersectDomainIds(String requestedDomainId, String allowedDomainId) {
    if (ListFilter.NULL_PARAM.equals(allowedDomainId)) {
      return ListFilter.NULL_PARAM;
    }

    // The requested ids come bare (a domain and its sub-domains), the role's scope quoted.
    List<String> requestedIds = bareIds(requestedDomainId);
    Set<String> allowedIds = new LinkedHashSet<>(bareIds(allowedDomainId));
    List<String> intersection = requestedIds.stream().filter(allowedIds::contains).toList();

    return intersection.isEmpty() ? ListFilter.NULL_PARAM : String.join(",", intersection);
  }

  private static List<String> bareIds(String ids) {
    return Arrays.stream(ids.replace("'", "").split(","))
        .map(String::trim)
        .filter(id -> !id.isEmpty())
        .toList();
  }

  @Override
  public void setFields(Task task, Fields fields, RelationIncludes relationIncludes) {
    task.setAssignees(fields.contains(FIELD_ASSIGNEES) ? getAssignees(task) : task.getAssignees());
    task.setReviewers(
        fields.contains(FIELD_REVIEWERS) ? getTaskReviewers(task) : task.getReviewers());
    task.setWatchers(fields.contains(FIELD_WATCHERS) ? getWatchers(task) : task.getWatchers());
    task.setAbout(fields.contains(FIELD_ABOUT) ? getAboutEntity(task) : task.getAbout());
    task.setDomains(fields.contains(FIELD_DOMAINS) ? getDomains(task) : task.getDomains());
    task.setComments(fields.contains(FIELD_COMMENTS) ? getComments(task) : task.getComments());
    task.setCreatedBy(
        fields.contains(FIELD_CREATED_BY) ? getTaskCreatedBy(task) : task.getCreatedBy());
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<Task> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    fetchAndSetFields(entities, withoutBatched(fields));
    setDomainsAndReviewers(entities, fields);
    setBatchedReferences(entities, fields);
    setInheritedFields(entities, fields);
    RelationIncludes defaultIncludes = RelationIncludes.fromInclude(NON_DELETED);
    final Fields perTask = withoutBatched(fields);
    for (Task entity : entities) {
      setFields(entity, perTask, defaultIncludes);
      clearFieldsInternal(entity, fields);
    }
  }

  /**
   * Reads the domains and the reviewers of all the tasks in one statement, and gives each task what
   * a GET of it gives. A GET returns reviewers that were soft deleted, which the batched read of
   * the base class leaves out.
   */
  private void setDomainsAndReviewers(final List<Task> tasks, final Fields fields) {
    final boolean domains = fields.contains(FIELD_DOMAINS);
    final boolean reviewers = fields.contains(FIELD_REVIEWERS);
    if (!domains && !reviewers) {
      return;
    }
    final List<Integer> relations = new ArrayList<>();
    if (domains) {
      relations.add(Relationship.HAS.ordinal());
    }
    if (reviewers) {
      relations.add(Relationship.REVIEWS.ordinal());
    }
    final List<EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatchWithRelations(
                entityListToStrings(tasks), Entity.TASK, relations, Include.ALL)
            .stream()
            .filter(
                record ->
                    record.getRelation() == Relationship.REVIEWS.ordinal()
                        || DOMAIN.equals(record.getFromEntity()))
            .toList();
    final Map<UUID, EntityReference> references = referencesOf(records);
    final Map<UUID, List<EntityReference>> domainsOf = new HashMap<>();
    final Map<UUID, List<EntityReference>> reviewersOf = new HashMap<>();
    for (EntityRelationshipObject record : records) {
      final EntityReference source = references.get(UUID.fromString(record.getFromId()));
      if (source == null) {
        continue;
      }
      final UUID taskId = UUID.fromString(record.getToId());
      if (record.getRelation() == Relationship.REVIEWS.ordinal()) {
        reviewersOf.computeIfAbsent(taskId, id -> new ArrayList<>()).add(source);
      } else if (DOMAIN.equals(record.getFromEntity())) {
        domainsOf.computeIfAbsent(taskId, id -> new ArrayList<>()).add(source);
      }
    }
    for (Task task : tasks) {
      if (domains) {
        task.setDomains(
            domainsOf.getOrDefault(task.getId(), List.of()).stream()
                .sorted(EntityUtil.compareEntityReference)
                .collect(Collectors.toList()));
      }
      if (reviewers) {
        task.setReviewers(
            reviewersOf.getOrDefault(task.getId(), List.of()).stream()
                .sorted(EntityUtil.compareEntityReference)
                .collect(Collectors.toList()));
      }
    }
  }

  /** A domain is looked up as the base class does, a reviewer as a GET does: deleted included. */
  private static Map<UUID, EntityReference> referencesOf(
      final List<EntityRelationshipObject> records) {
    final Map<String, List<UUID>> idsByType = new LinkedHashMap<>();
    for (EntityRelationshipObject record : records) {
      idsByType
          .computeIfAbsent(record.getFromEntity(), type -> new ArrayList<>())
          .add(UUID.fromString(record.getFromId()));
    }
    final Map<UUID, EntityReference> references = new HashMap<>();
    idsByType.forEach(
        (type, ids) ->
            Entity.getEntityReferencesByIds(
                    type, ids, DOMAIN.equals(type) ? NON_DELETED : Include.ALL)
                .forEach(reference -> references.put(reference.getId(), reference)));
    return references;
  }

  /**
   * Reads the assignees, the creator and the entity of all the tasks in one statement, instead of
   * three reads per task, and gives each task what a GET of it gives: live edges, references
   * resolved deleted included, sorted, the first one for a single-valued field.
   */
  private void setBatchedReferences(final List<Task> tasks, final Fields fields) {
    final Set<Relationship> relations = batchedRelations(fields);
    if (!relations.isEmpty()) {
      final List<EntityRelationshipObject> edges =
          daoCollection
              .relationshipDAO()
              .findFromBatchWithRelations(
                  entityListToStrings(tasks),
                  Entity.TASK,
                  relations.stream().map(Relationship::ordinal).toList(),
                  NON_DELETED);
      final Map<UUID, Map<Relationship, List<EntityReference>>> byTask =
          referencesByTask(edges, sourceReferences(edges));
      tasks.forEach(
          task -> applyReferences(task, relations, byTask.getOrDefault(task.getId(), Map.of())));
    }
  }

  /** The relations of the requested fields that are read for the whole list. */
  private static Set<Relationship> batchedRelations(final Fields fields) {
    final Set<Relationship> relations = EnumSet.noneOf(Relationship.class);
    if (fields.contains(FIELD_ASSIGNEES) && !isLockingAssigneeReadActive()) {
      relations.add(Relationship.ASSIGNED_TO);
    }
    if (fields.contains(FIELD_CREATED_BY)) {
      relations.add(Relationship.CREATED);
    }
    if (fields.contains(FIELD_ABOUT)) {
      relations.add(Relationship.MENTIONED_IN);
    }
    return relations;
  }

  /** Each source entity of the edges, resolved once however many tasks point at it. */
  private static Map<UUID, EntityReference> sourceReferences(
      final List<EntityRelationshipObject> edges) {
    final Map<UUID, EntityRelationshipRecord> sources = new LinkedHashMap<>();
    for (EntityRelationshipObject edge : edges) {
      final UUID sourceId = UUID.fromString(edge.getFromId());
      sources.putIfAbsent(
          sourceId,
          EntityRelationshipRecord.builder().id(sourceId).type(edge.getFromEntity()).build());
    }
    return EntityUtil.getEntityReferences(new ArrayList<>(sources.values())).stream()
        .collect(Collectors.toMap(EntityReference::getId, reference -> reference, (a, b) -> a));
  }

  private static Map<UUID, Map<Relationship, List<EntityReference>>> referencesByTask(
      final List<EntityRelationshipObject> edges, final Map<UUID, EntityReference> references) {
    final Map<UUID, Map<Relationship, List<EntityReference>>> byTask = new HashMap<>();
    for (EntityRelationshipObject edge : edges) {
      final EntityReference reference = references.get(UUID.fromString(edge.getFromId()));
      if (reference != null) {
        byTask
            .computeIfAbsent(
                UUID.fromString(edge.getToId()), id -> new EnumMap<>(Relationship.class))
            .computeIfAbsent(Relationship.values()[edge.getRelation()], r -> new ArrayList<>())
            .add(reference);
      }
    }
    byTask.values().forEach(lists -> lists.values().forEach(TaskRepository::sortReferences));
    return byTask;
  }

  private static void sortReferences(final List<EntityReference> references) {
    references.sort(EntityUtil.compareEntityReference);
  }

  private static void applyReferences(
      final Task task,
      final Set<Relationship> relations,
      final Map<Relationship, List<EntityReference>> references) {
    if (relations.contains(Relationship.ASSIGNED_TO)) {
      task.setAssignees(references.getOrDefault(Relationship.ASSIGNED_TO, List.of()));
    }
    if (relations.contains(Relationship.CREATED)) {
      task.setCreatedBy(firstOrNull(references.get(Relationship.CREATED)));
    }
    if (relations.contains(Relationship.MENTIONED_IN)) {
      task.setAbout(firstOrNull(references.get(Relationship.MENTIONED_IN)));
    }
  }

  private static EntityReference firstOrNull(final List<EntityReference> references) {
    return nullOrEmpty(references) ? null : references.getFirst();
  }

  /** The fields set for the whole list in one read, which the per-task pass then skips. */
  private static Fields withoutBatched(final Fields fields) {
    final Set<String> rest = new HashSet<>(fields.getFieldList());
    rest.remove(Entity.FIELD_DOMAINS);
    rest.remove(Entity.FIELD_REVIEWERS);
    rest.remove(FIELD_CREATED_BY);
    rest.remove(FIELD_ABOUT);
    if (!isLockingAssigneeReadActive()) {
      rest.remove(FIELD_ASSIGNEES);
    }
    return new Fields(rest);
  }

  @Override
  public void clearFields(Task task, Fields fields) {
    task.setAssignees(fields.contains(FIELD_ASSIGNEES) ? task.getAssignees() : null);
    task.setReviewers(fields.contains(FIELD_REVIEWERS) ? task.getReviewers() : null);
    task.setWatchers(fields.contains(FIELD_WATCHERS) ? task.getWatchers() : null);
    task.setAbout(fields.contains(FIELD_ABOUT) ? task.getAbout() : null);
    task.setDomains(fields.contains(FIELD_DOMAINS) ? task.getDomains() : null);
    task.setComments(fields.contains(FIELD_COMMENTS) ? task.getComments() : null);
    task.setCreatedBy(fields.contains(FIELD_CREATED_BY) ? task.getCreatedBy() : null);
  }

  @Override
  public void setFullyQualifiedName(Task task) {
    // FQN is based on taskId (TASK-XXXXX) since that's the unique identifier for lookup via API
    // The name field is a display name that can be customized by users
    task.setFullyQualifiedName(FullyQualifiedName.quoteName(task.getTaskId()));
  }

  @Override
  public void prepare(Task task, boolean update) {
    if (task.getTaskId() == null) {
      task.setTaskId(TaskIdGenerator.generateTaskId(daoCollection));
    }
    if (task.getName() == null) {
      task.setName(task.getTaskId());
    }
    if (task.getStatus() == null) {
      task.setStatus(TaskEntityStatus.Open);
    }
    if (task.getPriority() == null) {
      task.setPriority(TaskPriority.Medium);
    }

    if (!update) {
      setDefaultAssigneesFromEntityOwners(task);
    }
    TaskFieldValidator.validateAssignees(task.getAssignees());
    TaskFieldValidator.validateReviewers(task.getReviewers());
    // A reference is only required to carry id and type, so populate the rest before the updater
    // diffs these lists — it sorts them by name.
    task.setAssignees(EntityUtil.populateEntityReferences(task.getAssignees()));
    task.setReviewers(EntityUtil.populateEntityReferences(task.getReviewers()));
    TaskFieldValidator.validatePayloadAgainstFormSchema(task);
    TaskFieldValidator.validateDataAccessCapabilities(task);

    // Duplicate check re-runs on PATCH/PUT so an existing task can't be repointed at an entity
    // that already has an active DAR (H6). Expiry future-check stays create-only: a task that
    // sat in Open past its own deadline (H7 gray-zone) must still be editable by its filer up
    // until close; the JSON-schema bound on expirationDate plus the "payload frozen after Open"
    // patch guard together stop the year-9999 / Infinity / past-date exploits on PATCH.
    if (!update) {
      TaskFieldValidator.validateDataAccessRequestExpiry(task);
      TaskFieldTarget.fillDefault(task);
      TaskFieldTarget.require(task);
      TableConstraintSuggestion.require(task);
      TestCaseSuggestion.require(task);
    }
    validateNoDuplicateActiveDataAccessRequest(task);

    // Compute aboutFqnHash for efficient querying by target entity FQN
    computeAboutFqnHash(task);

    StatusUpdateTasks.prepare(task, update);
    initializeWorkflowManagedTask(task, update);
    OntologyApprovalWorkflow.prepare(task, update);

    // Task domains MUST be inherited from the target entity (about field)
    // This ensures tasks follow domain-based data isolation policies
    inheritDomainsFromTargetEntity(task);
  }

  /**
   * Compute and store the hash of the target entity's FQN for efficient querying.
   * The hash preserves hierarchical structure for prefix queries (e.g., all tasks for tables in a schema).
   */
  private void computeAboutFqnHash(Task task) {
    EntityReference about = task.getAbout();
    if (about == null || about.getFullyQualifiedName() == null) {
      task.setAboutFqnHash(null);
      return;
    }
    String fqnHash = FullyQualifiedName.buildHash(about.getFullyQualifiedName());
    task.setAboutFqnHash(fqnHash);
  }

  /**
   * Enforce the business rule that a user may have only one active Data Access Request per target
   * entity. A request is "active" while it is non-terminal
   * ({@link #NON_TERMINAL_TASK_STATUS_VALUES}); creation is rejected when the same creator already has an
   * active request for the same entity, regardless of the entry point used to submit it.
   */
  private void validateNoDuplicateActiveDataAccessRequest(Task task) {
    if (isDuplicateDataAccessRequestCheckable(task)) {
      String entityFqn = task.getAbout().getFullyQualifiedName();
      Task existing = findActiveDataAccessRequestByCreator(entityFqn, task.getCreatedBy().getId());
      // Exclude the task's own row so re-running the check on PATCH/PUT (needed to catch H6:
      // repointing task B's `about` at task A's entity) doesn't fire on the task's own record.
      boolean collides =
          existing != null && (task.getId() == null || !existing.getId().equals(task.getId()));
      if (collides) {
        throw new IllegalArgumentException(
            String.format(
                "An active data access request (%s) already exists for '%s'. "
                    + "Resolve or cancel the existing request before submitting another.",
                existing.getTaskId(), entityFqn));
      }
    }
  }

  private boolean isDuplicateDataAccessRequestCheckable(Task task) {
    return task.getType() == TaskEntityType.DataAccessRequest
        && task.getAbout() != null
        && !nullOrEmpty(task.getAbout().getFullyQualifiedName())
        && task.getCreatedBy() != null
        && task.getCreatedBy().getId() != null;
  }

  private Task findActiveDataAccessRequestByCreator(String entityFqn, UUID createdById) {
    String json =
        ((CollectionDAO.TaskDAO) dao)
            .findActiveByAboutTypeAndCreator(
                entityFqn,
                TaskEntityType.DataAccessRequest.value(),
                createdById.toString(),
                NON_TERMINAL_TASK_STATUS_VALUES);
    return json == null ? null : JsonUtils.readValue(json, Task.class);
  }

  /**
   * If no assignees are specified and the target entity has owners, set the entity owners as default
   * assignees. This ensures tasks about owned entities are automatically routed to the right people.
   * The task's creator is never one of them: TaskAuthorPolicy denies a filer ResolveTask, so a task
   * handed back to its creator could only be resolved by an admin
   * (ADR:2026-11-25-an-approval-never-goes-to-its-requester).
   */
  public void setDefaultAssigneesFromEntityOwners(Task task) {
    if (!nullOrEmpty(task.getAssignees())
        || Boolean.FALSE.equals(task.getUseEntityOwnerFallback())) {
      return;
    }

    EntityReference about = task.getAbout();
    if (about == null || about.getId() == null) {
      return;
    }

    try {
      List<EntityReference> owners = Entity.getOwners(about);
      if (!nullOrEmpty(owners)) {
        List<EntityReference> expandedAssignees =
            withoutCreator(expandTeamsToUsers(owners), task.getCreatedBy());
        task.setAssignees(expandedAssignees);
        LOG.debug(
            "Task {} defaulting assignees to entity owners: {}",
            task.getTaskId(),
            expandedAssignees.stream().map(EntityReference::getName).toList());
      }
    } catch (Exception e) {
      LOG.debug(
          "Could not resolve owners for task {} from target entity {}: {}",
          task.getTaskId(),
          about.getId(),
          e.getMessage());
    }
  }

  private static List<EntityReference> withoutCreator(
      List<EntityReference> owners, EntityReference creator) {
    final UUID creatorId = creator == null ? null : creator.getId();
    return new ArrayList<>(
        owners.stream().filter(owner -> !owner.getId().equals(creatorId)).toList());
  }

  private List<EntityReference> expandTeamsToUsers(List<EntityReference> refs) {
    List<EntityReference> expanded = new ArrayList<>();
    for (EntityReference ref : refs) {
      if (Entity.TEAM.equals(ref.getType())) {
        appendTeamMembers(ref, expanded);
      } else {
        expanded.add(ref);
      }
    }
    return dedupById(expanded);
  }

  private void appendTeamMembers(EntityReference teamRef, List<EntityReference> expanded) {
    try {
      Team team = Entity.getEntity(Entity.TEAM, teamRef.getId(), "users", Include.NON_DELETED);
      if (!nullOrEmpty(team.getUsers())) {
        expanded.addAll(team.getUsers());
      }
      // A team with no members intentionally contributes no assignees: for workflow-managed tasks
      // (e.g. Data Access Requests) an empty assignee list triggers the node's
      // emptyAssigneeStrategy (assignAdmins) in SetApprovalAssigneesImpl, so it routes to
      // platform admins rather than being pinned to a member-less team.
    } catch (Exception e) {
      LOG.debug(
          "Failed to expand team {} to users: {}", teamRef.getFullyQualifiedName(), e.getMessage());
    }
  }

  // Dedup by id so a user who is both a direct owner and a member of an owning team — or a member
  // of two owning teams — appears once in the task's assignees. LinkedHashMap preserves insertion
  // order so the original owner-list order carries through.
  static List<EntityReference> dedupById(List<EntityReference> refs) {
    Map<UUID, EntityReference> byId = new LinkedHashMap<>();
    refs.forEach(ref -> byId.putIfAbsent(ref.getId(), ref));
    return new ArrayList<>(byId.values());
  }

  /** A task takes its domains from the entity it is about on every write, never from its author. */
  @Override
  protected boolean authorDecidesDomains() {
    return false;
  }

  /**
   * Inherit domains from the target entity that this task is about.
   * Tasks must belong to the same domains as their target entity for proper data isolation.
   */
  private void inheritDomainsFromTargetEntity(Task task) {
    EntityReference about = task.getAbout();
    if (about == null || about.getId() == null) {
      // No target entity, task has no domains
      task.setDomains(null);
      return;
    }

    try {
      // Get the target entity to extract its domains
      EntityRepository<?> targetRepo = Entity.getEntityRepository(about.getType());
      Object targetEntity =
          targetRepo.get(null, about.getId(), targetRepo.getOnlySupportedFields(FIELD_DOMAINS));

      // Extract domains from target entity using reflection
      List<EntityReference> targetDomains = extractDomainsFromEntity(targetEntity);
      task.setDomains(targetDomains);

      if (!nullOrEmpty(targetDomains)) {
        LOG.debug(
            "Task {} inheriting domains {} from target entity {}",
            task.getTaskId(),
            targetDomains.stream().map(EntityReference::getFullyQualifiedName).toList(),
            about.getFullyQualifiedName());
      }
    } catch (Exception e) {
      LOG.warn(
          "Could not resolve domains for task {} from target entity {}: {}",
          task.getTaskId(),
          about.getId(),
          e.getMessage());
      task.setDomains(null);
    }
  }

  /**
   * Extract domains list from an entity object.
   */
  @SuppressWarnings("unchecked")
  private List<EntityReference> extractDomainsFromEntity(Object entity) {
    if (entity == null) {
      return null;
    }

    try {
      // Use reflection to get domains field - most entities have getDomains()
      java.lang.reflect.Method getDomainsMethod = entity.getClass().getMethod("getDomains");
      Object domains = getDomainsMethod.invoke(entity);
      if (domains instanceof List) {
        return (List<EntityReference>) domains;
      }
    } catch (NoSuchMethodException e) {
      // Entity doesn't have domains field, which is fine
      LOG.debug("Entity {} does not have domains field", entity.getClass().getSimpleName());
    } catch (Exception e) {
      LOG.warn("Error extracting domains from entity: {}", e.getMessage());
    }
    return null;
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(FIELD_ABOUT, FIELD_CREATED_BY, FIELD_ASSIGNEES, FIELD_WATCHERS);
  }

  @Override
  public void storeEntity(Task task, boolean update) {
    if (!update && OntologyApprovalWorkflow.isReview(task)) {
      OntologyApprovalWorkflow.lockTarget(task);
    }
    List<EntityReference> domains = task.getDomains();
    EntityReference about = task.getAbout();
    EntityReference createdBy = task.getCreatedBy();
    List<EntityReference> assignees = task.getAssignees();
    List<EntityReference> reviewers = task.getReviewers();
    List<EntityReference> watchers = task.getWatchers();

    // Preserve createdById in JSON for the generated column index
    if (createdBy != null && createdBy.getId() != null) {
      task.setCreatedById(createdBy.getId().toString());
    }

    task.withDomains(null)
        .withAbout(null)
        .withCreatedBy(null)
        .withAssignees(null)
        .withReviewers(null)
        .withWatchers(null);

    if (update) {
      daoCollection
          .taskDAO()
          .update(task.getId(), task.getFullyQualifiedName(), JsonUtils.pojoToJson(task));
    } else {
      daoCollection
          .taskDAO()
          .insertTask(
              task.getId().toString(), JsonUtils.pojoToJson(task), task.getFullyQualifiedName());
    }

    task.withDomains(domains)
        .withAbout(about)
        .withCreatedBy(createdBy)
        .withAssignees(assignees)
        .withReviewers(reviewers)
        .withWatchers(watchers);
  }

  @Override
  public void storeRelationships(Task task) {
    // Store domain relationships (task can belong to multiple domains)
    if (!nullOrEmpty(task.getDomains())) {
      for (EntityReference domain : task.getDomains()) {
        addRelationship(domain.getId(), task.getId(), DOMAIN, Entity.TASK, Relationship.HAS);
      }
    }

    storeAssignees(task);
    storeReviewers(task);
    storeWatchers(task);

    if (task.getCreatedBy() != null) {
      addRelationship(
          task.getCreatedBy().getId(),
          task.getId(),
          Entity.USER,
          Entity.TASK,
          Relationship.CREATED);
    }

    if (task.getAbout() != null) {
      addRelationship(
          task.getAbout().getId(),
          task.getId(),
          task.getAbout().getType(),
          Entity.TASK,
          Relationship.MENTIONED_IN);
    }
    OntologyApprovalWorkflow.start(task);
  }

  @Override
  protected void preDelete(Task task, String deletedBy, boolean hardDelete) {
    OntologyApprovalWorkflow.requireDeletable(task);
  }

  private void storeAssignees(Task task) {
    for (EntityReference assignee : listOrEmpty(task.getAssignees())) {
      addRelationship(
          assignee.getId(),
          task.getId(),
          assignee.getType(),
          Entity.TASK,
          Relationship.ASSIGNED_TO);
    }
  }

  private void storeReviewers(Task task) {
    for (EntityReference reviewer : listOrEmpty(task.getReviewers())) {
      addRelationship(
          reviewer.getId(), task.getId(), reviewer.getType(), Entity.TASK, Relationship.REVIEWS);
    }
  }

  private void storeWatchers(Task task) {
    for (EntityReference watcher : listOrEmpty(task.getWatchers())) {
      addRelationship(
          watcher.getId(), task.getId(), watcher.getType(), Entity.TASK, Relationship.FOLLOWS);
    }
  }

  /**
   * When set, assignee hydration ({@link #getAssignees}) reads the {@code ASSIGNED_TO} edges with a
   * locking current read ({@link #getLockedAssignees}) instead of the plain
   * consistent read. This makes the cleanup's locked read-modify-write see the latest committed
   * edges rather than the transaction's REPEATABLE READ snapshot, which a {@code FOR UPDATE} lock on
   * the task row neither creates nor refreshes (see {@code TaskAssigneeCleanup}). Scoped to the
   * cleanup path because every other reader is either outside a locking window or already on a fresh
   * snapshot.
   */
  private static final ThreadLocal<Boolean> LOCKING_ASSIGNEE_READ = new ThreadLocal<>();

  /**
   * Runs {@code action} with {@link #LOCKING_ASSIGNEE_READ} active, so every assignee hydration on
   * this thread &mdash; including {@link EntityRepository#setFieldsInternal}'s re-hydration of the
   * baseline inside {@code update} &mdash; reads committed {@code ASSIGNED_TO} edges under the task
   * row lock. Nesting restores the prior state.
   */
  public <R> R runWithLockingAssigneeRead(Supplier<R> action) {
    Boolean previous = LOCKING_ASSIGNEE_READ.get();
    LOCKING_ASSIGNEE_READ.set(Boolean.TRUE);
    try {
      return action.get();
    } finally {
      if (Boolean.TRUE.equals(previous)) {
        LOCKING_ASSIGNEE_READ.set(previous);
      } else {
        LOCKING_ASSIGNEE_READ.remove();
      }
    }
  }

  /** Visible for tests: whether assignee hydration on this thread uses locking reads. */
  public static boolean isLockingAssigneeReadActive() {
    return Boolean.TRUE.equals(LOCKING_ASSIGNEE_READ.get());
  }

  private List<EntityReference> getAssignees(Task task) {
    return isLockingAssigneeReadActive()
        ? getLockedAssignees(task.getId())
        : findFromRecordsByRelationship(task.getId(), Entity.TASK, Relationship.ASSIGNED_TO);
  }

  private List<EntityReference> getTaskReviewers(Task task) {
    return findFromRecordsByRelationship(task.getId(), Entity.TASK, Relationship.REVIEWS);
  }

  private List<EntityReference> getWatchers(Task task) {
    return findFromRecordsByRelationship(task.getId(), Entity.TASK, Relationship.FOLLOWS);
  }

  private EntityReference getTaskCreatedBy(Task task) {
    List<EntityReference> refs =
        findFromRecordsByRelationship(task.getId(), Entity.TASK, Relationship.CREATED);
    return nullOrEmpty(refs) ? null : refs.get(0);
  }

  private EntityReference getAboutEntity(Task task) {
    List<EntityReference> refs =
        findFromRecordsByRelationship(task.getId(), Entity.TASK, Relationship.MENTIONED_IN);
    return nullOrEmpty(refs) ? null : refs.get(0);
  }

  @Override
  protected List<EntityReference> getDomains(Task task) {
    return findFrom(task.getId(), Entity.TASK, Relationship.HAS, DOMAIN);
  }

  private List<org.openmetadata.schema.type.TaskComment> getComments(Task task) {
    // Comments are stored in the task JSON blob - already loaded with the entity
    return listOrEmpty(task.getComments());
  }

  /**
   * Add a comment to a task.
   * Anyone who can view the task can add comments.
   */
  public Task addComment(Task task, TaskComment comment) {
    return executeInTransaction(
        () -> {
          // The caller's snapshot may predate a comment or task edit that already committed.
          Task current = lockCurrentTask(task);
          Task original = JsonUtils.deepCopy(current, Task.class);
          appendComment(current, comment);
          PostCommitActionQueue.runOrDefer(() -> postUpdate(original, current));
          return current;
        });
  }

  /** The task's committed row, read under its row lock; call inside a transaction. */
  Task lockCurrentTask(Task task) {
    UUID taskId = task.getId();
    Task current = dao.jsonToEntity(dao.findJsonByIdForUpdate(taskId, NON_DELETED), taskId);
    Fields fields = getFields("*");
    setFieldsInternal(current, fields);
    setInheritedFields(current, fields);
    current.setHref(task.getHref());
    return current;
  }

  private void appendComment(Task task, TaskComment comment) {
    List<TaskComment> comments = new ArrayList<>(listOrEmpty(task.getComments()));
    comments.add(comment);
    task.setComments(comments);
    task.setCommentCount(comments.size());
    task.setUpdatedAt(System.currentTimeMillis());
    if (comment.getAuthor() != null && comment.getAuthor().getName() != null) {
      EntityUtil.recordWriter(task, comment.getAuthor().getName());
    }
    storeEntity(task, true);
    storeMentions(task, comment.getMessage());
    invalidate(task);

    // Record the new comment in the change delta so the event is self-describing: the notification
    // pipeline resolves mentions from this comment only, and the email template renders it as a
    // reply rather than treating every task update as a comment. Attached only after storing: it
    // describes this request, not a task version, and a stored copy would be replayed by the next
    // event that reads the task's changeDescription.
    task.setChangeDescription(
        new ChangeDescription()
            .withPreviousVersion(task.getVersion())
            .withFieldsAdded(
                List.of(
                    new FieldChange()
                        .withName(FIELD_COMMENTS)
                        .withNewValue(comment.getMessage()))));
  }

  /**
   * Store mention relationships for users/teams mentioned in task comments.
   * This enables querying tasks where a user was mentioned.
   */
  private void storeMentions(Task task, String message) {
    if (message == null || message.isEmpty()) {
      return;
    }

    List<EntityLink> mentions = MessageParser.getEntityLinks(message);
    String taskId = task.getId().toString();
    String taskIdHash = FullyQualifiedName.buildHash(taskId);

    List<FieldRelationship> relationships =
        mentions.stream()
            .distinct()
            .map(
                mention -> {
                  FieldRelationship relationship = new FieldRelationship();
                  relationship.setFromFQNHash(
                      FullyQualifiedName.buildHash(mention.getFullyQualifiedFieldValue()));
                  relationship.setToFQNHash(taskIdHash);
                  relationship.setFromFQN(mention.getFullyQualifiedFieldValue());
                  relationship.setToFQN(taskId);
                  relationship.setFromType(mention.getFullyQualifiedFieldType());
                  relationship.setToType(Entity.TASK);
                  relationship.setRelation(Relationship.MENTIONED_IN.ordinal());
                  return relationship;
                })
            .toList();

    if (!relationships.isEmpty()) {
      daoCollection.fieldRelationshipDAO().insertMany(relationships);
    }
  }

  /**
   * Edit a comment on a task.
   * Only the comment author can edit their own comment.
   */
  public Task editComment(Task task, UUID commentId, String newMessage, String userName) {
    return executeInTransaction(
        () -> {
          Task current = lockCurrentTask(task);
          TaskComment comment = findComment(current, commentId);
          if (!isCommentAuthor(comment, userName)) {
            throw new AuthorizationException(
                String.format("User %s is not authorized to edit this comment", userName));
          }
          comment.setMessage(newMessage);
          storeCommentMutation(current);
          storeMentions(current, newMessage);
          return current;
        });
  }

  /**
   * Delete a comment from a task.
   * The comment author or an admin can delete a comment.
   */
  public Task deleteComment(Task task, UUID commentId, String userName, boolean isAdmin) {
    return executeInTransaction(
        () -> {
          Task current = lockCurrentTask(task);
          TaskComment comment = findComment(current, commentId);
          if (!isAdmin && !isCommentAuthor(comment, userName)) {
            throw new AuthorizationException(
                String.format("User %s is not authorized to delete this comment", userName));
          }
          List<TaskComment> comments = new ArrayList<>(getComments(current));
          comments.remove(comment);
          current.setComments(comments);
          current.setCommentCount(comments.size());
          storeCommentMutation(current);
          return current;
        });
  }

  private TaskComment findComment(Task task, UUID commentId) {
    return getComments(task).stream()
        .filter(comment -> commentId.equals(comment.getId()))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Comment not found: " + commentId));
  }

  private void storeCommentMutation(Task task) {
    task.setUpdatedAt(System.currentTimeMillis());
    storeEntity(task, true);
    invalidate(task);
  }

  private boolean isCommentAuthor(TaskComment comment, String userName) {
    EntityReference author = comment.getAuthor();
    return author != null && author.getName() != null && author.getName().equals(userName);
  }

  /**
   * Resolve a task with workflow integration.
   *
   * <p>This method handles both workflow-managed tasks (Flowable) and standalone tasks.
   * For workflow-managed tasks, it coordinates with WorkflowHandler for multi-approval.
   *
   * @param task The task to resolve
   * @param transitionId ID of the transition to follow (from availableTransitions)
   * @param resolutionType The resolution type (Approved, Rejected, etc.)
   * @param newValue Optional new value to apply (for update tasks)
   * @param resolvedPayload Optional structured payload for the resolution
   * @param comment Optional comment from the resolver
   * @param user The user resolving the task
   * @return The updated task, or null if still waiting for more approvals
   */
  public Task resolveTaskWithWorkflow(
      Task task,
      String transitionId,
      TaskResolutionType resolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user) {
    return resolveTaskWithWorkflow(
        task, transitionId, resolutionType, newValue, resolvedPayload, comment, user, null);
  }

  public Task resolveTaskWithWorkflow(
      Task task,
      String transitionId,
      TaskResolutionType resolutionType,
      String newValue,
      Object resolvedPayload,
      String comment,
      String user,
      ChangeRequestReview review) {
    TaskFieldValidator.validateResolutionPayloadAgainstFormSchema(
        task, transitionId, resolvedPayload, newValue);
    StatusUpdateTasks.requireUnchangedRequest(task, resolvedPayload);
    if (resolutionType == TaskResolutionType.Approved || "approve".equals(transitionId)) {
      StatusUpdateTasks.requireStillOffered(task);
    }
    boolean clearingIncidentAssignment =
        task.getType() == TaskEntityType.TestCaseResolution
            && (IncidentWorkflowStages.NEW_TRANSITION_ID.equals(transitionId)
                || (IncidentWorkflowStages.ACK_TRANSITION_ID.equals(transitionId)
                    && IncidentWorkflowStages.ASSIGNED_STAGE_ID.equals(task.getWorkflowStageId())));
    List<EntityReference> previousAssignees = List.of();
    if (clearingIncidentAssignment) {
      Task current = get(null, task.getId(), getFields("*"));
      requireIncidentReturnTransition(current, transitionId);
      previousAssignees = listOrEmpty(current.getAssignees());
      ObjectNode payload =
          resolvedPayload == null
              ? JsonUtils.getObjectMapper().createObjectNode()
              : (ObjectNode) JsonUtils.valueToTree(resolvedPayload);
      payload.putArray("assignees");
      resolvedPayload = payload;
      task = current;
    }
    try {
      return TaskWorkflowHandler.getInstance()
          .resolveTask(
              task, transitionId, resolutionType, newValue, resolvedPayload, comment, user, review);
    } catch (RuntimeException failure) {
      // The stage callback clears assignment in the same write as the stage change. If it never
      // commits, restore only the process variables; the persisted assignment is still intact.
      if (clearingIncidentAssignment) {
        Task current = get(null, task.getId(), getFields("*"));
        if (Objects.equals(current.getWorkflowStageId(), task.getWorkflowStageId())) {
          WorkflowHandler handler = WorkflowHandler.getInstance();
          handler.setProcessVariable(
              task.getId(),
              WorkflowStartVariables.TASK_ASSIGNEES,
              JsonUtils.pojoToJson(previousAssignees));
          handler.setProcessVariable(
              task.getId(),
              WorkflowStartVariables.INCIDENT_ASSIGNEES_CLEARED,
              previousAssignees.isEmpty());
        }
      }
      throw failure;
    }
  }

  private static void requireIncidentReturnTransition(Task task, String transitionId) {
    if (isTerminalStatus(task.getStatus())) {
      rejectReopeningIncident(task);
    }
    if (TaskWorkflowLifecycleResolver.findTransition(task, transitionId) == null) {
      throw new IllegalArgumentException(
          String.format(
              "Incident task %s cannot transition to %s from its current stage; its workflow does not support this transition",
              task.getId(), transitionId));
    }
  }

  /**
   * Reopen a previously resolved task. A task that is already open is returned unchanged.
   */
  public Task reopenTask(Task task, String user) {
    if (ALREADY_OPEN_STATUSES.contains(task.getStatus())) {
      LOG.warn("Task '{}' is already open", task.getId());
      return task;
    }
    Task original = get(null, task.getId(), getFields("*"));
    rejectReopeningIncident(original);
    Task updated = JsonUtils.deepCopy(original, Task.class);
    updated.setStatus(TaskEntityStatus.Open);
    updated.setResolution(null);
    return persistLifecycleChange(original, updated, user);
  }

  // A resolved incident is final: a later failure of the same test case opens a new incident task.
  private static void rejectReopeningIncident(Task task) {
    if (task.getType() == TaskEntityType.TestCaseResolution) {
      throw new IllegalArgumentException(
          String.format(
              "Incident task %s is resolved and cannot be reopened; a new test failure opens a new incident",
              task.getId()));
    }
  }

  /**
   * Reopen a resolved workflow-managed task and restart its governance workflow. The prior Flowable
   * instance ended at the workflow's end event and can't be resumed, so it is re-triggered from
   * scratch on the same task.
   */
  public Task reopenTaskWithWorkflow(Task task, String user) {
    Task terminalSnapshot = JsonUtils.deepCopy(task, Task.class);
    Task reopened = reopenTask(task, user);
    if (reopened.getWorkflowDefinitionId() == null) {
      return reopened;
    }

    Task openSnapshot = JsonUtils.deepCopy(reopened, Task.class);
    reopened.setWorkflowInstanceId(null);
    reopened.setWorkflowStageId(PENDING_WORKFLOW_START_STAGE_ID);
    reopened.setWorkflowStageDisplayName("Starting");
    reopened.setAvailableTransitions(List.of());
    EntityUtil.recordWriter(reopened, user);
    reopened.setUpdatedAt(System.currentTimeMillis());
    storeEntity(reopened, true);
    postUpdate(openSnapshot, reopened);

    boolean started = triggerWorkflowManagedTask(reopened);

    Task refreshed =
        get(
            null,
            reopened.getId(),
            getFields(
                "assignees,reviewers,watchers,about,domains,createdBy,payload,resolution,availableTransitions"));
    // Use the trigger's own success signal: a null workflowInstanceId would also appear if the
    // workflow started then immediately completed, and the failure-marker stage is brittle to
    // match.
    if (!started) {
      // Roll back to the prior terminal state so no Open task is left without a live workflow.
      restoreTerminalTask(terminalSnapshot, refreshed, user);
      throw new IllegalStateException(
          String.format("Workflow restart failed for reopened task %s", reopened.getId()));
    }
    return refreshed;
  }

  private void restoreTerminalTask(Task terminalSnapshot, Task current, String user) {
    Task original = get(null, current.getId(), getFields("*"));
    Task restored = JsonUtils.deepCopy(original, Task.class);
    restored.setStatus(terminalSnapshot.getStatus());
    restored.setResolution(terminalSnapshot.getResolution());
    restored.setWorkflowInstanceId(terminalSnapshot.getWorkflowInstanceId());
    restored.setWorkflowStageId(terminalSnapshot.getWorkflowStageId());
    restored.setWorkflowStageDisplayName(terminalSnapshot.getWorkflowStageDisplayName());
    restored.setAvailableTransitions(terminalSnapshot.getAvailableTransitions());
    persistLifecycleChange(original, restored, user);
  }

  /**
   * Close a task without applying any entity changes.
   */
  public Task closeTask(Task task, String user, String comment) {
    return TaskWorkflowHandler.getInstance().closeTask(task, user, comment);
  }

  /**
   * Close a task on a user's request and end the workflow process waiting on it, per
   * ADR:2026-11-17-closing-a-workflow-task-ends-only-the-process-holding-it. Not for a close made
   * from inside a running workflow command, where deleting the process would end the command that
   * is executing.
   */
  public Task closeTaskAndCancelWorkflowRun(Task task, String user, String comment) {
    AtomicReference<Task> closed = new AtomicReference<>();
    boolean held =
        TaskResolutionScope.holdExclusively(
            task.getId(), () -> closed.set(closeUndecidedTaskAndItsRun(task, user, comment)));
    if (!held) {
      throw TaskStateConflictException.of(
          "Task '%s' is being resolved; retry the close".formatted(task.getId()));
    }
    return closed.get();
  }

  // Runs holding the task against resolutions: one a reviewer decided since the caller read it
  // keeps the decision and the run that carries it. Only an open task is closed: Approved, Granted
  // and ManualRevoke are not terminal, but a close would erase the decision they carry.
  private Task closeUndecidedTaskAndItsRun(Task task, String user, String comment) {
    Task committed = findCommittedTask(task.getId());
    if (committed != null && !OPEN_TASK_STATUSES.contains(committed.getStatus())) {
      throw TaskStateConflictException.of(
          "Task '%s' is already in status '%s'".formatted(task.getId(), committed.getStatus()));
    }
    Task closed = closeTask(task, user, comment);
    if (closed.getWorkflowInstanceId() != null) {
      endWorkflowProcess(closed, user);
    }
    return closed;
  }

  /**
   * Best effort: the task is already closed, so a failure leaves its process running and is logged
   * rather than failing the close.
   */
  private void endWorkflowProcess(Task closed, String user) {
    try {
      boolean endedRun =
          WorkflowInstanceTerminator.forCurrentEngine(
                  (WorkflowInstanceRepository)
                      Entity.getEntityTimeSeriesRepository(Entity.WORKFLOW_INSTANCE))
              .endClosedTaskProcess(
                  new TaskCloseRequest(closed.getId(), closed.getWorkflowInstanceId(), user));
      if (endedRun) {
        closeOtherOpenTasksOfRun(closed, user);
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "Closed task {} but could not end its workflow process: {}",
          closed.getId(),
          e.getMessage(),
          e);
    }
  }

  /**
   * Closes the tasks the ended run still had open about the same entity, such as an approval in a
   * parallel branch. Each is held and closed only while still open, so a reviewer's decision on it
   * stands.
   */
  private void closeOtherOpenTasksOfRun(Task closed, String user) {
    String comment = "Task %s was closed by %s".formatted(closed.getId(), user);
    listOtherOpenTasksOfRun(closed).forEach(task -> closeIfStillOpen(task.getId(), user, comment));
  }

  /**
   * The tasks of {@code task}'s run still open about the same entity, other than {@code task}.
   * Flowable keeps each task's id as a process-wide variable, so parallel branches of one process
   * overwrite each other's and only the run identifies its other tasks.
   */
  public List<Task> listOtherOpenTasksOfRun(Task task) {
    List<Task> others = List.of();
    if (task.getAbout() != null
        && task.getCategory() != null
        && task.getWorkflowInstanceId() != null) {
      others =
          listNonTerminalTasksByEntityAndCategory(
                  task.getAbout().getFullyQualifiedName(), task.getCategory())
              .stream()
              .filter(
                  other ->
                      other.getAbout() != null
                          && EntityUtil.entityReferenceMatch.test(
                              task.getAbout(), other.getAbout()))
              .filter(other -> task.getWorkflowInstanceId().equals(other.getWorkflowInstanceId()))
              .filter(other -> !task.getId().equals(other.getId()))
              .filter(other -> OPEN_TASK_STATUSES.contains(other.getStatus()))
              .toList();
    }
    return others;
  }

  /**
   * Authorize a user to resolve or close a task.
   *
   * <p>Delegates to the policy engine using the {@code ResolveTask} or {@code CloseTask}
   * operation on the {@link Entity#TASK} resource. The seed {@code TaskAuthorPolicy} rules
   * combined with {@link TaskResourceContext} translate the operation into the right outcome:
   * filers can close (but not resolve) their own task, assignees/reviewers can resolve, and the
   * target entity owner can do both (via {@code OrganizationPolicy} {@code isOwner()} rule).
   *
   * <p>After the policy passes for a resolve, {@link #validateUnderlyingEntityPermission} is
   * called so that, for tasks whose resolution applies a change to the target entity (e.g.
   * {@code DescriptionUpdate}), the user must additionally have rights to apply that change.
   * This is the orthogonal "execution-time" check and is intentionally separate from "who can
   * resolve the task".
   *
   * <p>For incident-style tasks ({@code TestCaseResolution}, {@code IncidentResolution}) a
   * fallback is permitted: a non-filer user with {@code EditStatus}, {@code EditTests} or
   * {@code EditAll} on the related entity can resolve the task even if the task policy alone would
   * deny — preserving the historical behaviour that test owners can act on incidents, and letting
   * {@code EditStatus} alone grant incident management without test case edit rights. The filer
   * check is intentional:
   * mixing the task policy and the incident fallback in a single {@code AuthorizationLogic.ANY}
   * call would let a filer who also owns the related entity bypass the {@code isTaskFiler()} deny
   * rule and approve their own task. The two checks are therefore evaluated sequentially with the
   * task policy acting as a hard gate.
   */
  public void checkPermissionsForResolveTask(
      Authorizer authorizer, Task task, boolean closeTask, SecurityContext securityContext) {
    checkPermissionsForResolveTask(
        authorizer, task, closeTask, securityContext, TaskResolutionInput.NONE);
  }

  /** What a resolve request adds to the task's own payload before the resolution applies it. */
  public record TaskResolutionInput(Object payload, String newValue) {
    public static final TaskResolutionInput NONE = new TaskResolutionInput(null, null);
  }

  /**
   * A voter already counted on a multi-approval task is refused before the policy runs: a direct
   * assignee is pruned from the assignees once they vote, so the policy would answer them 403 where a
   * team member gets 409. The refusal tells the caller only about their own vote.
   * ADR:2026-11-19-a-repeat-vote-on-a-multi-approval-task-is-refused-with-409
   */
  public void checkPermissionsForResolveTask(
      Authorizer authorizer,
      Task task,
      boolean closeTask,
      SecurityContext securityContext,
      TaskResolutionInput input) {
    if (!closeTask) {
      rejectRepeatVote(task, securityContext.getUserPrincipal().getName());
    }
    checkPolicyForResolveTask(authorizer, task, closeTask, securityContext, input);
  }

  private static void rejectRepeatVote(Task task, String userName) {
    if (isRepeatVote(task, userName)) {
      throw TaskStateConflictException.of(
          CatalogExceptionMessage.alreadyVoted(userName, task.getId()));
    }
  }

  private static boolean isRepeatVote(Task task, String userName) {
    return task.getWorkflowInstanceId() != null
        && WorkflowHandler.getInstance().hasVoted(task.getId(), userName);
  }

  /**
   * The policy half of {@link #checkPermissionsForResolveTask}, without the vote check: deciding
   * what a reviewer may read must not fail because they have already voted.
   */
  public void checkPolicyForResolveTask(
      Authorizer authorizer,
      Task task,
      boolean closeTask,
      SecurityContext securityContext,
      TaskResolutionInput input) {
    MetadataOperation operation =
        closeTask ? MetadataOperation.CLOSE_TASK : MetadataOperation.RESOLVE_TASK;
    OperationContext taskOp = new OperationContext(Entity.TASK, operation);
    ResourceContextInterface taskResource = new TaskResourceContext(task);
    AuthorizationException taskDenial = null;
    try {
      authorizer.authorize(securityContext, taskOp, taskResource);
    } catch (AuthorizationException denied) {
      taskDenial = denied;
    }

    if (taskDenial != null) {
      if (!isIncidentTask(task) || isUserTaskFiler(task, securityContext)) {
        throw taskDenial;
      }
      List<AuthRequest> incidentRequests = new ArrayList<>();
      addIncidentEditRequests(incidentRequests, task);
      if (incidentRequests.isEmpty()) {
        throw taskDenial;
      }
      try {
        authorizer.authorizeRequests(securityContext, incidentRequests, AuthorizationLogic.ANY);
      } catch (AuthorizationException fallbackDenied) {
        // Surface the original task-level denial so the client sees a consistent task permission
        // error rather than an unrelated underlying-entity permission error. The fallback denial
        // is logged at debug for diagnostics.
        LOG.debug(
            "Incident-fallback denied for task '{}': {}",
            task.getId(),
            fallbackDenied.getMessage());
        throw taskDenial;
      }
    }

    // Approval-style tasks (GlossaryApproval, RequestApproval, DataAccessRequest) intentionally
    // skip the underlying entity permission check. The approval itself IS the authorization to
    // change the target entity state — reviewers do not also need EditAll on it. Without this
    // short-circuit, workflow-managed approval tasks fail for reviewers because the task form
    // schemas declare permission: EDIT_ALL, which TaskFormExecutionResolver surfaces via
    // getOperationForTask.
    if (!closeTask && !isApprovalTask(task) && !isStatusRequest(task)) {
      validateUnderlyingEntityPermission(authorizer, securityContext, task, input);
    }

    if (!closeTask && isWorkflowApproval(task)) {
      requireAssigneeForWorkflowApproval(task, securityContext);
    } else if (!closeTask) {
      enforceReviewerForApprovalStatusTask(task, securityContext);
    }
  }

  /** A stage move or held change that a workflow asks its assignees to decide. */
  private static boolean isWorkflowApproval(Task task) {
    return isStatusRequest(task)
        || (task.getWorkflowInstanceId() != null
            && (task.getType() == TaskEntityType.RequestApproval
                || ChangeRequestTasks.reviewsChangeRequest(task)));
  }

  /**
   * A requested lifecycle move, decided by the approvers its transition names; {@link
   * StatusUpdateTasks#prepare} assigns them when the request is raised.
   */
  private static boolean isStatusRequest(Task task) {
    return task.getType() == TaskEntityType.StatusUpdate;
  }

  /**
   * A workflow's approval is decided by its assignees and only by them: an admin or owner who is not
   * assigned cannot decide it, and an assignee can, whether or not the asset also has reviewers. The
   * workflow already chose who decides (reviewers, owners or named users), and its own status write
   * is exempt from the reviewer rule. Bots keep access; the engine resolves tasks on its own path.
   */
  private void requireAssigneeForWorkflowApproval(Task task, SecurityContext securityContext) {
    final String userName = securityContext.getUserPrincipal().getName();
    final SubjectContext subject = SubjectContext.getSubjectContext(userName);
    if (!subject.isBot() && !subject.isOwner(task.getAssignees())) {
      throw new AuthorizationException(CatalogExceptionMessage.notTaskAssignee(userName));
    }
  }

  private boolean isApprovalTask(Task task) {
    TaskEntityType taskType = task.getType();
    return taskType == TaskEntityType.GlossaryApproval
        || taskType == TaskEntityType.RequestApproval
        || taskType == TaskEntityType.DataAccessRequest;
  }

  /**
   * Resolving an approval task on a governed entity that is IN_REVIEW drives the reviewer-gated
   * status transition enforced by {@link EntityRepository.EntityUpdater#checkUpdatedByReviewer}.
   * Mirror that gate here so a non-reviewer is rejected with 403 up front, instead of resolving the
   * task and letting the governance workflow instance fail on the status update downstream. The
   * check no-ops when the entity has no reviewers (preserving the admin/owner approval path) and
   * when the target is not a governed, in-review entity (so DAR and non-status approvals are
   * unaffected — their targets return a null entityStatus).
   */
  private void enforceReviewerForApprovalStatusTask(Task task, SecurityContext securityContext) {
    // A change request's review task approves the held edit, not a status transition; its
    // reviewers (including the admin fallback) are decided by the review workflow.
    if (task.getAbout() == null
        || !isApprovalTask(task)
        || ChangeRequestTasks.reviewsChangeRequest(task)) {
      return;
    }
    // Entity types with no reviewers field (e.g. a table) can never be reviewer-gated, so skip them
    // before requesting the field — otherwise Entity.getEntity(..., "reviewers") throws
    // "Invalid field name reviewers" for those types.
    EntityRepository<?> targetRepository = Entity.getEntityRepository(task.getAbout().getType());
    if (!targetRepository.getAllowedFields().contains(Entity.FIELD_REVIEWERS)) {
      return;
    }
    EntityInterface target = Entity.getEntity(task.getAbout(), Entity.FIELD_REVIEWERS, NON_DELETED);
    if (target.getEntityStatus() == EntityStatus.IN_REVIEW && !nullOrEmpty(target.getReviewers())) {
      EntityRepository.checkUpdatedByReviewer(target, securityContext.getUserPrincipal().getName());
    }
  }

  private boolean isUserTaskFiler(Task task, SecurityContext securityContext) {
    return task.getCreatedBy() != null
        && task.getCreatedBy().getName() != null
        && task.getCreatedBy().getName().equals(securityContext.getUserPrincipal().getName());
  }

  /**
   * Authorize a user to reassign a task or change its priority. Delegates to the policy engine
   * using the {@code ReassignTask} operation. The default {@code OrganizationPolicy} owner
   * rule grants this to admins and target entity owners; assignees and creators are not
   * authorized to reassign or change priority.
   */
  public void checkPermissionsForOwnerOnlyAction(
      Authorizer authorizer, SecurityContext securityContext, Task task, String action) {
    OperationContext operationContext =
        new OperationContext(Entity.TASK, MetadataOperation.REASSIGN_TASK);
    ResourceContextInterface resourceContext = new TaskResourceContext(task);
    try {
      authorizer.authorize(securityContext, operationContext, resourceContext);
    } catch (AuthorizationException e) {
      String userName = securityContext.getUserPrincipal().getName();
      throw new AuthorizationException(
          CatalogExceptionMessage.taskOperationNotAllowed(userName, action));
    }
  }

  private boolean isIncidentTask(Task task) {
    TaskEntityType taskType = task.getType();
    return taskType == TaskEntityType.TestCaseResolution
        || taskType == TaskEntityType.IncidentResolution;
  }

  private void addIncidentEditRequests(List<AuthRequest> requests, Task task) {
    EntityReference about = task.getAbout();
    if (about == null || about.getId() == null || !Entity.TEST_CASE.equals(about.getType())) {
      return;
    }
    try {
      TestCase testCase =
          Entity.getEntity(Entity.TEST_CASE, about.getId(), "entityLink", Include.ALL);
      if (testCase == null) {
        return;
      }
      requests.addAll(buildIncidentEditRequests(testCase));
    } catch (Exception e) {
      LOG.warn(
          "[TaskRepository] Failed to build incident permission fallback for task '{}': {}",
          task.getId(),
          e.getMessage());
    }
  }

  /**
   * Auth requests accepted for the task-first incident fallback. {@code EditStatus} on the test
   * case is the Incident Manager grant: it lets a user drive incident transitions (status,
   * severity, assignment) without holding edit rights on the test case itself. The historical
   * {@code EditTests}/{@code EditAll} grants — on the test case and on the entity under test —
   * remain accepted.
   */
  static List<AuthRequest> buildIncidentEditRequests(TestCase testCase) {
    List<AuthRequest> requests = new ArrayList<>();
    ResourceContextInterface testCaseResourceContext =
        TestCaseResourceContext.builder().name(testCase.getFullyQualifiedName()).build();
    EntityLink entityLink = MessageParser.EntityLink.parse(testCase.getEntityLink());
    if (entityLink != null) {
      ResourceContextInterface entityResourceContext =
          TestCaseResourceContext.builder().entityLink(entityLink).build();
      requests.add(
          new AuthRequest(
              new OperationContext(entityLink.getEntityType(), MetadataOperation.EDIT_TESTS),
              entityResourceContext));
      requests.add(
          new AuthRequest(
              new OperationContext(entityLink.getEntityType(), MetadataOperation.EDIT_ALL),
              entityResourceContext));
    }
    requests.add(
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.EDIT_STATUS),
            testCaseResourceContext));
    requests.add(
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.EDIT_TESTS),
            testCaseResourceContext));
    requests.add(
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.EDIT_ALL),
            testCaseResourceContext));
    return requests;
  }

  private void validateUnderlyingEntityPermission(
      Authorizer authorizer,
      SecurityContext securityContext,
      Task task,
      TaskResolutionInput input) {
    EntityReference about = task.getAbout();
    if (about == null) {
      return;
    }

    ResourceContext<?> resourceContext =
        new ResourceContext<>(about.getType(), about.getId(), null);

    Set<MetadataOperation> operations = new LinkedHashSet<>();
    MetadataOperation taskOperation =
        TaskTargetOperations.forTarget(
            about, getOperationForTask(task), securityContext.getUserPrincipal().getName());
    if (taskOperation != null) {
      operations.add(taskOperation);
    }
    operations.addAll(TaskTargetOperations.forTagLabels(task, input.payload(), input.newValue()));
    for (MetadataOperation operation : operations) {
      authorizeOperationOrEditAll(
          authorizer, securityContext, about.getType(), operation, resourceContext);
    }
  }

  private static void authorizeOperationOrEditAll(
      Authorizer authorizer,
      SecurityContext securityContext,
      String entityType,
      MetadataOperation operation,
      ResourceContext<?> resourceContext) {
    if (operation == MetadataOperation.EDIT_ALL) {
      authorizer.authorize(
          securityContext, new OperationContext(entityType, operation), resourceContext);
    } else {
      // Allow either the specific operation OR EDIT_ALL (which encompasses all edit permissions)
      authorizer.authorizeRequests(
          securityContext,
          List.of(
              new AuthRequest(new OperationContext(entityType, operation), resourceContext),
              new AuthRequest(
                  new OperationContext(entityType, MetadataOperation.EDIT_ALL), resourceContext)),
          AuthorizationLogic.ANY);
    }
  }

  private MetadataOperation getOperationForTask(Task task) {
    TaskEntityType taskType = task.getType();
    if (taskType == null) {
      return null;
    }

    // No task form lowers the right to add a table constraint: whatever form the task's category
    // matches, approving needs EditAll on the table.
    if (TableConstraintSuggestion.isTableConstraint(task)) {
      return MetadataOperation.EDIT_ALL;
    }
    if (TestCaseSuggestion.isTestCase(task)) {
      return MetadataOperation.CREATE_TESTS;
    }

    MetadataOperation schemaBoundOperation =
        TaskFormExecutionResolver.resolve(task).permissionOperation();
    if (schemaBoundOperation != null) {
      return schemaBoundOperation;
    }

    // For Suggestion tasks, determine operation from payload's suggestionType
    if (taskType == TaskEntityType.Suggestion) {
      return getOperationForSuggestion(task);
    }

    return switch (taskType) {
      case DescriptionUpdate -> MetadataOperation.EDIT_DESCRIPTION;
      case TagUpdate -> MetadataOperation.EDIT_TAGS;
      case OwnershipUpdate -> MetadataOperation.EDIT_OWNERS;
      case TierUpdate -> MetadataOperation.EDIT_TIER;
      case DomainUpdate, StatusUpdate -> MetadataOperation.EDIT_ALL;
      default -> null;
    };
  }

  private MetadataOperation getOperationForSuggestion(Task task) {
    Object payload = task.getPayload();
    if (payload == null) {
      return MetadataOperation.EDIT_ALL;
    }

    SuggestionPayload suggestionPayload;
    if (payload instanceof SuggestionPayload sp) {
      suggestionPayload = sp;
    } else {
      try {
        suggestionPayload = JsonUtils.convertValue(payload, SuggestionPayload.class);
      } catch (Exception e) {
        return MetadataOperation.EDIT_ALL;
      }
    }

    SuggestionPayload.SuggestionType suggestionType = suggestionPayload.getSuggestionType();
    if (suggestionType == null) {
      return MetadataOperation.EDIT_ALL;
    }

    return switch (suggestionType) {
      case DESCRIPTION -> MetadataOperation.EDIT_DESCRIPTION;
      case TAG -> MetadataOperation.EDIT_TAGS;
      case OWNER -> MetadataOperation.EDIT_OWNERS;
      case TIER -> MetadataOperation.EDIT_TIER;
      case DOMAIN -> MetadataOperation.EDIT_ALL;
      case CUSTOM_PROPERTY -> MetadataOperation.EDIT_CUSTOM_FIELDS;
        // No narrower operation covers tableConstraints: a PATCH of that field needs EditAll.
      case TABLE_CONSTRAINT -> MetadataOperation.EDIT_ALL;
      case TEST_CASE -> MetadataOperation.CREATE_TESTS;
    };
  }

  /**
   * Internal method to update task resolution status.
   * Called by TaskWorkflowHandler after workflow processing.
   */
  public Task persistApprover(UUID taskId, EntityReference approver, String updatedBy) {
    Task original = get(null, taskId, getFields("*"));
    Task updated = JsonUtils.deepCopy(original, Task.class);
    updated.setApprovedBy(approver);
    updated.setApprovedById(approver.getId() != null ? approver.getId().toString() : null);
    updated.setApprovedAt(System.currentTimeMillis());
    EntityUtil.recordWriter(updated, updatedBy);
    updated.setUpdatedAt(System.currentTimeMillis());
    storeEntity(updated, true);
    postUpdate(original, updated);
    return updated;
  }

  public Task resolveTask(Task task, TaskResolution resolution, String updatedBy) {
    return resolveTask(task, resolution, null, updatedBy);
  }

  /**
   * Resolve a task, moving it to the target stage of {@code transition} when one is given.
   *
   * <p>The committed task is re-read and only its lifecycle fields change: callers hand in
   * partially loaded tasks, and saving one of those whole would erase the fields it was not loaded
   * with.
   */
  public Task resolveTask(
      Task task, TaskResolution resolution, TaskAvailableTransition transition, String updatedBy) {
    return resolveTask(task, resolution, transition, updatedBy, null);
  }

  /**
   * {@code reviewVotes}, when given, merges with the task's counted votes in the same write as the
   * decision, so earlier stages' votes survive and the deciding vote commits with the decision.
   */
  public Task resolveTask(
      Task task,
      TaskResolution resolution,
      TaskAvailableTransition transition,
      String updatedBy,
      List<TaskReviewVote> reviewVotes) {
    if (resolution == null) {
      throw new IllegalArgumentException("Resolution cannot be null");
    }
    // Read under the row lock inside the transaction: a deadlock replay re-runs this body, and a
    // writer that committed in between, such as an assignee cleanup, must be the base of the
    // update, or its version check fails the resolve with 412.
    return executeInTransaction(
        () -> {
          Task original = lockCurrentTask(task);
          return isCancelledReviewCancelledAgain(original, resolution)
              ? original
              : resolveLockedTask(original, resolution, transition, updatedBy, reviewVotes);
        });
  }

  private static boolean isCancelledReviewCancelledAgain(Task task, TaskResolution resolution) {
    return OntologyApprovalWorkflow.isReview(task)
        && task.getStatus() == TaskEntityStatus.Cancelled
        && resolution.getType() == TaskResolutionType.Cancelled;
  }

  private Task resolveLockedTask(
      Task original,
      TaskResolution resolution,
      TaskAvailableTransition transition,
      String updatedBy,
      List<TaskReviewVote> reviewVotes) {
    Task updated = JsonUtils.deepCopy(original, Task.class);
    updated.setStatus(mapResolutionToStatus(resolution.getType()));
    updated.setResolution(resolution);
    if (reviewVotes != null) {
      updated.setReviewVotes(TaskReviewVotes.merge(original.getReviewVotes(), reviewVotes));
    } else if ((original.getWorkflowInstanceId() != null || !nullOrEmpty(original.getReviewVotes()))
        && TaskReviewVotes.isDecision(resolution.getType())) {
      updated.setReviewVotes(
          TaskReviewVotes.record(
              original.getReviewVotes(),
              TaskReviewVotes.vote(
                  original,
                  resolution.getResolvedBy(),
                  TaskReviewVotes.decision(resolution.getType()),
                  resolution.getComment(),
                  resolution.getResolvedAt())));
    }
    applyTransitionTarget(updated, transition, resolution.getResolvedBy());
    Task resolved = persistLifecycleChange(original, updated, updatedBy);
    return addIncidentResolutionComment(original, resolved, resolution, updatedBy);
  }

  private Task addIncidentResolutionComment(
      Task original, Task resolved, TaskResolution resolution, String updatedBy) {
    String note = resolution.getComment();
    String previousNote =
        original.getResolution() == null ? null : original.getResolution().getComment();
    if (resolved.getType() != TaskEntityType.TestCaseResolution
        || nullOrEmpty(note)
        || note.equals(previousNote)
        || (TestCaseResultRepository.AUTO_RESOLVED_COMMENT.equals(note)
            && WorkflowEventConsumer.GOVERNANCE_BOT.equals(updatedBy))) {
      return resolved;
    }
    Task commented =
        addComment(
            resolved,
            new TaskComment()
                .withId(UUID.randomUUID())
                .withMessage(resolution.getComment())
                .withAuthor(resolution.getResolvedBy())
                .withCreatedAt(resolution.getResolvedAt()));
    // Resolution has no response-header event: publish the normal comment delta for mentions.
    if (!WorkflowHandler.isMigrationContext()) {
      storeChangeEventForAsyncOperation(commented, EventType.ENTITY_UPDATED, false, updatedBy);
    }
    return commented;
  }

  /** Project durable workflow votes, retrying when a concurrent task update wins. */
  public Task recordReviewVotes(
      final UUID taskId, final List<TaskReviewVote> votes, final String updatedBy) {
    Task persisted = null;
    int attempt = 1;
    while (persisted == null) {
      try {
        persisted = tryRecordReviewVotes(taskId, votes, updatedBy);
      } catch (final PreconditionFailedException conflict) {
        if (attempt >= REVIEW_VOTE_WRITE_ATTEMPTS) {
          throw conflict;
        }
        attempt++;
      }
    }
    return persisted;
  }

  private Task tryRecordReviewVotes(
      final UUID taskId, final List<TaskReviewVote> votes, final String updatedBy) {
    final Task result;
    // Enter a fresh scope per attempt so a Task cached earlier in the HTTP request (or by a
    // conflicted attempt) cannot feed a stale version into optimistic locking.
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      final Task original = get(null, taskId, getFields("*"));
      final List<TaskReviewVote> merged = TaskReviewVotes.merge(original.getReviewVotes(), votes);
      if (Objects.equals(listOrEmpty(original.getReviewVotes()), merged)) {
        result = original;
      } else {
        final Task updated = JsonUtils.deepCopy(original, Task.class);
        updated.setReviewVotes(merged);
        result = persistLifecycleChange(original, updated, updatedBy);
      }
    }
    return result;
  }

  private void applyTransitionTarget(
      Task task, TaskAvailableTransition transition, EntityReference resolvedBy) {
    if (transition != null) {
      task.setWorkflowStageId(transition.getTargetStageId());
      task.setWorkflowStageDisplayName(transition.getTargetStageId());
      task.setAvailableTransitions(List.of());
      if (TaskWorkflowLifecycleResolver.isApproveTransition(transition)) {
        task.setApprovedBy(resolvedBy);
        task.setApprovedById(resolvedBy.getId().toString());
        task.setApprovedAt(System.currentTimeMillis());
      }
    }
  }

  /**
   * Persist a status or resolution change through the {@link EntityUpdater}, so it gets its own
   * version and a changeDescription that describes exactly this change, and record its change
   * event.
   */
  Task persistLifecycleChange(final Task original, final Task updated, final String user) {
    final PutResponse<Task> response = update(null, original, updated, user);
    recordTaskChangeEvent(response, user);
    return response.getEntity();
  }

  /**
   * Persist a stage change made by the task's governance workflow. It records a change event like
   * any other lifecycle change, except when it binds a just-created task to its workflow: that
   * write completes the creation and is not a change a subscriber should hear about.
   */
  public Task updateWorkflowStage(Task current, Task desired, String user) {
    PutResponse<Task> response = update(null, current, desired, user);
    if (!PENDING_WORKFLOW_START_STAGE_ID.equals(current.getWorkflowStageId())) {
      recordTaskChangeEvent(response, user);
    }
    return response.getEntity();
  }

  /**
   * Task lifecycle changes come from internal callers (workflows, incidents, bulk operations,
   * timers) as well as REST calls, so the event is recorded here rather than by the REST response
   * filter. Migrations replay historical task state and record nothing, like every other
   * migration write.
   */
  private void recordTaskChangeEvent(PutResponse<Task> response, String user) {
    if (!WorkflowHandler.isMigrationContext()) {
      storeChangeEventForAsyncOperation(
          response.getEntity(), response.getChangeType(), false, user);
    }
  }

  private TaskEntityStatus mapResolutionToStatus(TaskResolutionType resolutionType) {
    return switch (resolutionType) {
      case Approved, AutoApproved -> TaskEntityStatus.Approved;
      case Rejected, AutoRejected -> TaskEntityStatus.Rejected;
      case Completed -> TaskEntityStatus.Completed;
      case Cancelled -> TaskEntityStatus.Cancelled;
      case Revoked -> TaskEntityStatus.Revoked;
      case TimedOut -> TaskEntityStatus.Failed;
      case Expired -> TaskEntityStatus.Expired;
    };
  }

  public List<EntityReference> findFromRecordsByRelationship(
      UUID toId, String toEntity, Relationship relationship) {
    return EntityUtil.getEntityReferences(
        daoCollection.relationshipDAO().findFrom(toId, toEntity, relationship.ordinal()));
  }

  private List<EntityReference> getLockedAssignees(UUID taskId) {
    final var edges =
        daoCollection
            .relationshipDAO()
            .findFromForUpdate(taskId, Entity.TASK, Relationship.ASSIGNED_TO.ordinal());
    List<EntityReference> assignees = EntityUtil.getEntityReferences(edges);
    if (assignees.size() < edges.size()) {
      // The reference lookup can miss a newly created principal in the older snapshot.
      // The locked edge still establishes the assignment.
      final Set<UUID> hydratedIds = new HashSet<>();
      assignees.forEach(assignee -> hydratedIds.add(assignee.getId()));
      assignees = new ArrayList<>(assignees);
      for (var edge : edges) {
        if (hydratedIds.add(edge.getId())) {
          assignees.add(new EntityReference().withId(edge.getId()).withType(edge.getType()));
        }
      }
      assignees.sort(ASSIGNEE_ORDER);
    }
    return assignees;
  }

  /**
   * Find an open task for the given entity and task type.
   *
   * @param entityFqn Fully qualified name of the target entity
   * @param taskType The type of task to find
   * @return The task if found, or null
   */
  public Task findTaskByEntityTypeAndStatuses(
      String entityFqn, TaskEntityType taskType, List<TaskEntityStatus> statuses) {
    List<String> statusValues = statuses.stream().map(TaskEntityStatus::value).toList();
    String json =
        daoCollection
            .taskDAO()
            .findByAboutAndTypeAndStatuses(entityFqn, taskType.value(), statusValues);
    if (json == null) {
      return null;
    }
    return hydrateStoredTask(JsonUtils.readValue(json, Task.class));
  }

  public Task findOpenTaskByEntityAndType(String entityFqn, TaskEntityType taskType) {
    return findTaskByEntityTypeAndStatuses(entityFqn, taskType, OPEN_TASK_STATUSES);
  }

  /** The entity's open tasks of a type, newest first, at most {@code limit} of them. */
  public List<Task> listOpenTasksByEntityAndType(
      String entityFqn, TaskEntityType taskType, int limit) {
    List<String> statusValues = OPEN_TASK_STATUSES.stream().map(TaskEntityStatus::value).toList();
    return daoCollection
        .taskDAO()
        .listByAboutAndTypeAndStatuses(entityFqn, taskType.value(), statusValues, limit)
        .stream()
        .map(json -> hydrateStoredTask(JsonUtils.readValue(json, Task.class)))
        .toList();
  }

  public Task findTaskByEntityTypeAndStatus(
      String entityFqn, TaskEntityType taskType, TaskEntityStatus status) {
    return findTaskByEntityTypeAndStatuses(entityFqn, taskType, List.of(status));
  }

  /**
   * Reads the task straight from the database (bypassing the entity cache) so callers observe the
   * latest committed state rather than a possibly-stale cached snapshot. Returns null if the task
   * does not exist.
   */
  public Task findCommittedTask(UUID taskId) {
    try {
      return dao.findEntityById(taskId, Include.ALL);
    } catch (EntityNotFoundException e) {
      return null;
    }
  }

  /** The run managing a task, or null for an unknown task or one no run manages. */
  public UUID findWorkflowInstanceId(UUID taskId) {
    Task task = findCommittedTask(taskId);
    return task == null ? null : task.getWorkflowInstanceId();
  }

  public List<Task> listNonTerminalTasksByEntityAndCategory(
      String entityFqn, TaskCategory category) {
    return listTasksByEntityAndCategory(entityFqn, category, NON_TERMINAL_TASK_STATUS_VALUES);
  }

  private List<Task> listTasksByEntityAndCategory(
      String entityFqn, TaskCategory category, List<String> statuses) {
    return daoCollection
        .taskDAO()
        .listByAboutAndCategoryAndStatuses(entityFqn, category.value(), statuses)
        .stream()
        .map(json -> hydrateStoredTask(JsonUtils.readValue(json, Task.class)))
        .toList();
  }

  /**
   * One page, in id order after {@code afterId}, of the open tasks about the entity or anything
   * under it by FQN, as stored: relationship fields such as the assignees are not read.
   */
  public List<Task> listOpenTasksUnder(String entityFqn, String afterId, int limit) {
    return daoCollection
        .taskDAO()
        .listUnderAboutByStatuses(
            FullyQualifiedName.buildHash(entityFqn) + "%",
            NON_TERMINAL_TASK_STATUS_VALUES,
            afterId,
            limit)
        .stream()
        .map(json -> JsonUtils.readValue(json, Task.class))
        .toList();
  }

  /**
   * Stores assignees a refresh derived again from the entity, as the governance bot, and records
   * the change so the new assignees are notified. Call under the task's row lock.
   */
  public Task writeDerivedAssignees(Task original, Task updated) {
    PutResponse<Task> response =
        update(
            null,
            original,
            updated,
            WorkflowEventConsumer.GOVERNANCE_BOT,
            null,
            Set.of(FIELD_ASSIGNEES));
    recordTaskChangeEvent(response, WorkflowEventConsumer.GOVERNANCE_BOT);
    return response.getEntity();
  }

  public Task hydrateStoredTask(Task task) {
    if (task == null || task.getId() == null) {
      return task;
    }

    return get(
        null,
        task.getId(),
        getFields("assignees,reviewers,watchers,about,domains,createdBy,payload,resolution"));
  }

  /** Close the entity's status reviews when its stage leaves review. */
  public void closeApprovalTasksForEntity(EntityReference about, String user, String comment) {
    List<String> statuses = OPEN_TASK_STATUSES.stream().map(TaskEntityStatus::value).toList();
    listTasksByEntityAndCategory(about.getFullyQualifiedName(), TaskCategory.Approval, statuses)
        .stream()
        .filter(
            task ->
                task.getAbout() != null
                    && EntityUtil.entityReferenceMatch.test(about, task.getAbout()))
        .filter(task -> !ChangeRequestTasks.reviewsChangeRequest(task))
        .forEach(task -> closeUnlessResolving(task.getId(), user, comment));
  }

  /**
   * A task being resolved is closed only if its resolution leaves it open
   * (ADR:2026-12-09-resolving-a-task-is-never-cancelled-by-its-own-entity-change).
   */
  private void closeUnlessResolving(UUID taskId, String user, String comment) {
    Runnable close = () -> closeIfStillOpen(taskId, user, comment, true);
    if (!TaskResolutionScope.deferClose(taskId, close)) {
      close.run();
    }
  }

  /**
   * Re-reads the task and closes it only while it is still open, so an outcome recorded since it
   * was looked up is never overwritten. Approved counts as non-terminal for the access-request
   * lifecycle, so "still open" is the open statuses the close looks the task up by. The task is
   * held against resolutions on every server while it is read and closed, so a reviewer resolving
   * it finishes first and the close sees the outcome; a resolution this thread cannot wait for
   * closes it when it ends, if it leaves it open. Returns whether it closed the task now.
   */
  public boolean closeIfStillOpen(UUID taskId, String user, String comment) {
    return closeIfStillOpen(taskId, user, comment, false);
  }

  private boolean closeIfStillOpen(
      UUID taskId, String user, String comment, boolean endStatusReview) {
    AtomicBoolean closed = new AtomicBoolean();
    boolean held =
        TaskResolutionScope.holdOrDefer(
            taskId, () -> closed.set(closeIfOpenNow(taskId, user, comment, endStatusReview)));
    if (!held) {
      LOG.info("[TaskRepository] Task {} is held by another server and stays open", taskId);
    }
    return closed.get();
  }

  private boolean closeIfOpenNow(
      UUID taskId, String user, String comment, boolean endStatusReview) {
    return executeInTransaction(
        () -> {
          Task current =
              JsonUtils.readValue(dao.findJsonByIdForUpdate(taskId, NON_DELETED), Task.class);
          boolean stillOpen = current != null && OPEN_TASK_STATUSES.contains(current.getStatus());
          if (stillOpen) {
            Task closed = closeTask(current, user, comment);
            if (endStatusReview && closed.getWorkflowInstanceId() != null) {
              PostCommitActionQueue.runOrDefer(() -> endStatusReviewProcess(closed, user));
            }
          }
          return stillOpen;
        });
  }

  /** The catalog cancellation has committed even if the surrounding Flowable command rolls back. */
  private void endStatusReviewProcess(Task closed, String user) {
    TransactionContext transaction = Context.getTransactionContext();
    if (transaction == null) {
      endWorkflowProcess(closed, user);
    } else {
      TransactionListener endWaitingProcess = ignored -> endWorkflowProcess(closed, user);
      transaction.addTransactionListener(TransactionState.COMMITTED, endWaitingProcess);
      transaction.addTransactionListener(TransactionState.ROLLED_BACK, endWaitingProcess);
    }
  }

  @Override
  public TaskUpdater getUpdater(
      Task original,
      Task updated,
      Operation operation,
      org.openmetadata.schema.type.change.ChangeSource changeSource) {
    return new TaskUpdater(original, updated, operation, changeSource);
  }

  @Override
  protected void postCreate(Task entity) {
    super.postCreate(entity);
    triggerWorkflowManagedTask(entity);
    IncidentTcrsSyncHandler.sync(entity);
  }

  @Override
  protected void postUpdate(Task original, Task updated) {
    super.postUpdate(original, updated);
    IncidentTcrsSyncHandler.sync(updated);
  }

  @Override
  protected void flushInOneTransaction(final List<Task> tasks, final Runnable work) {
    if (tasks.stream().anyMatch(OntologyApprovalWorkflow::isReview)) {
      executeInTransaction(
          () -> {
            work.run();
            return null;
          });
    } else {
      super.flushInOneTransaction(tasks, work);
    }
  }

  private void initializeWorkflowManagedTask(Task task, boolean update) {
    if (update || !shouldCreateWorkflowManagedTask(task)) {
      return;
    }

    TaskWorkflowLifecycleResolver.resolveBinding(task)
        .ifPresent(
            binding -> {
              WorkflowDefinition workflowDefinition =
                  Entity.findByNameOrNull(
                      Entity.WORKFLOW_DEFINITION, binding.workflowDefinitionRef(), NON_DELETED);
              if (workflowDefinition == null) {
                return;
              }

              task.setCategory(
                  TaskWorkflowLifecycleResolver.resolveDefaultTaskCategory(
                      task.getType(), task.getCategory()));
              task.setTaskFormSchemaId(binding.schema() != null ? binding.schema().getId() : null);
              task.setTaskFormSchemaVersion(
                  binding.schema() != null ? binding.schema().getVersion() : null);
              task.setWorkflowDefinitionId(workflowDefinition.getId());
              task.setWorkflowStageId(PENDING_WORKFLOW_START_STAGE_ID);
              task.setWorkflowStageDisplayName("Starting");
              task.setAvailableTransitions(List.of());
            });
  }

  /** Returns true only if the Flowable workflow instance was started successfully. */
  private boolean triggerWorkflowManagedTask(Task task) {
    if (!isPendingWorkflowManagedTask(task)) {
      return false;
    }

    try {
      LOG.info(
          "[TaskRepository] triggerWorkflowManagedTask taskId='{}' draftAssignees={} createdBy='{}' updatedBy='{}'",
          task.getId(),
          task.getAssignees() != null
              ? task.getAssignees().stream().map(EntityReference::getName).toList()
              : null,
          task.getCreatedBy() != null ? task.getCreatedBy().getName() : null,
          task.getUpdatedBy());
      WorkflowDefinition workflowDefinition =
          Entity.getEntity(
              Entity.WORKFLOW_DEFINITION,
              task.getWorkflowDefinitionId(),
              Entity.FIELD_FULLY_QUALIFIED_NAME,
              NON_DELETED);

      Map<String, Object> variables = new LinkedHashMap<>();
      variables.putAll(TaskWorkflowLifecycleResolver.buildWorkflowStartVariables(task));
      variables.putAll(OntologyApprovalWorkflow.startVariables(task));
      if (task.getAbout() != null && !nullOrEmpty(task.getAbout().getFullyQualifiedName())) {
        variables.put(
            getNamespacedVariableName(GLOBAL_NAMESPACE, RELATED_ENTITY_VARIABLE),
            EntityUtil.buildEntityLink(
                task.getAbout().getType(), task.getAbout().getFullyQualifiedName()));
      }
      variables.put(
          getNamespacedVariableName(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE), task.getUpdatedBy());
      variables.put(
          WorkflowStartVariables.TASK_FORM_SCHEMA_ID,
          task.getTaskFormSchemaId() != null ? task.getTaskFormSchemaId().toString() : null);
      variables.put(
          WorkflowStartVariables.TASK_FORM_SCHEMA_VERSION, task.getTaskFormSchemaVersion());
      variables.put(
          WorkflowStartVariables.WORKFLOW_DEFINITION_ID, workflowDefinition.getId().toString());
      variables.put(
          WorkflowStartVariables.AUTO_ASSIGN_OWNERS,
          TaskWorkflowLifecycleResolver.isOwnerAutoAssignmentEnabled(workflowDefinition));

      WorkflowHandler.getInstance()
          .triggerByKey(
              getTriggerWorkflowId(workflowDefinition.getFullyQualifiedName()),
              task.getId().toString(),
              variables);
      return true;
    } catch (Exception e) {
      LOG.error(
          "Failed to trigger workflow-managed task {} using workflow definition {}",
          task.getId(),
          task.getWorkflowDefinitionId(),
          e);
      markWorkflowTriggerFailure(task);
      return false;
    }
  }

  private void markWorkflowTriggerFailure(Task task) {
    try {
      task.setWorkflowStageId(WORKFLOW_START_FAILED_STAGE_ID);
      task.setWorkflowStageDisplayName("Workflow start failed");
      task.setUpdatedAt(System.currentTimeMillis());
      storeEntity(task, true);
    } catch (Exception persistenceException) {
      LOG.error(
          "Failed to persist workflow trigger failure state for task {}",
          task.getId(),
          persistenceException);
    }
  }

  private boolean shouldCreateWorkflowManagedTask(Task task) {
    return task != null
        && task.getType() != null
        && task.getAbout() != null
        && !nullOrEmpty(task.getAbout().getType())
        && !nullOrEmpty(task.getAbout().getFullyQualifiedName())
        && task.getWorkflowInstanceId() == null;
  }

  private boolean isPendingWorkflowManagedTask(Task task) {
    return shouldCreateWorkflowManagedTask(task)
        && task.getWorkflowDefinitionId() != null
        && PENDING_WORKFLOW_START_STAGE_ID.equals(task.getWorkflowStageId());
  }

  /**
   * Update domains for all open tasks related to a target entity using bulk operations.
   * Called when an entity's domains change to keep tasks in sync.
   *
   * @param entityId The ID of the entity whose domains changed
   * @param entityType The type of the entity
   * @param newDomains The new domains list (can be null/empty if domains removed)
   */
  public void syncTaskDomainsForEntity(
      UUID entityId, String entityType, List<EntityReference> newDomains) {
    LOG.info(
        "Syncing task domains for entity {} ({}) to domains {}",
        entityId,
        entityType,
        nullOrEmpty(newDomains)
            ? "null"
            : newDomains.stream().map(EntityReference::getFullyQualifiedName).toList());

    // Find all tasks for this entity
    List<CollectionDAO.EntityRelationshipRecord> taskRecords =
        daoCollection
            .relationshipDAO()
            .findTo(entityId, entityType, Relationship.MENTIONED_IN.ordinal(), Entity.TASK);

    if (taskRecords.isEmpty()) {
      LOG.debug("No tasks found for entity {} ({})", entityId, entityType);
      return;
    }

    // Filter to only open/in-progress/pending tasks
    List<UUID> openTaskIds = new ArrayList<>();
    for (CollectionDAO.EntityRelationshipRecord record : taskRecords) {
      try {
        Task task = get(null, record.getId(), getFields("status"));
        if (task.getStatus() == TaskEntityStatus.Open
            || task.getStatus() == TaskEntityStatus.InProgress
            || task.getStatus() == TaskEntityStatus.Pending) {
          openTaskIds.add(record.getId());
        }
      } catch (Exception e) {
        LOG.warn("Could not check task status for {}: {}", record.getId(), e.getMessage());
      }
    }

    if (openTaskIds.isEmpty()) {
      LOG.debug("No open tasks found for entity {} ({})", entityId, entityType);
      return;
    }

    List<String> taskIdStrings = openTaskIds.stream().map(UUID::toString).toList();

    // Bulk delete existing domain relationships for these tasks
    daoCollection.taskDAO().bulkRemoveDomainRelationships(taskIdStrings);

    // Bulk insert new domain relationships for each domain
    if (!nullOrEmpty(newDomains)) {
      for (EntityReference domain : newDomains) {
        daoCollection
            .relationshipDAO()
            .bulkInsertToRelationship(
                domain.getId(), openTaskIds, DOMAIN, Entity.TASK, Relationship.HAS.ordinal());
      }
    }

    LOG.info(
        "Bulk updated {} task domains to {}",
        openTaskIds.size(),
        nullOrEmpty(newDomains)
            ? "null"
            : newDomains.stream().map(EntityReference::getFullyQualifiedName).toList());
  }

  public class TaskUpdater extends EntityUpdater {
    public TaskUpdater(
        Task original,
        Task updated,
        Operation operation,
        org.openmetadata.schema.type.change.ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
      setUseOptimisticLocking(
          OntologyApprovalWorkflow.isReview(original)
              || !Objects.equals(original.getReviewVotes(), updated.getReviewVotes()));
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      OntologyApprovalWorkflow.requireUnchangedTarget(original, updated);
      OntologyApprovalWorkflow.cancel(updated);
      preserveComments();
      updateAssignees();
      updateTaskReviewers();
      updateWorkflowMetadata();
      updateStatus();
      updatePriority();
      updatePayload();
      updateResolution();
      updateReviewVotes();
      updateWorkflowFields();
    }

    // Votes are recorded by the workflow handler and the decision; a write that omits them keeps
    // the recorded list, and PATCH rejects any client change to them.
    private void updateReviewVotes() {
      if (updated.getReviewVotes() == null) {
        updated.setReviewVotes(original.getReviewVotes());
        return;
      }
      recordChange(FIELD_REVIEW_VOTES, original.getReviewVotes(), updated.getReviewVotes());
    }

    // Comments are mutated only via the comment endpoints; a generic PATCH/PUT must preserve them.
    private void preserveComments() {
      updated.setComments(original.getComments());
      updated.setCommentCount(original.getCommentCount());
    }

    private void updateAssignees() {
      List<EntityReference> origAssignees = new ArrayList<>(listOrEmpty(original.getAssignees()));
      List<EntityReference> updatedAssignees = new ArrayList<>(listOrEmpty(updated.getAssignees()));

      if (operation == Operation.PUT && updated.getAssignees() == null) {
        updated.setAssignees(origAssignees);
        updatedAssignees = new ArrayList<>(origAssignees);
      }

      origAssignees.sort(ASSIGNEE_ORDER);
      updatedAssignees.sort(ASSIGNEE_ORDER);

      List<EntityReference> added = new ArrayList<>(updatedAssignees);
      List<EntityReference> removed = new ArrayList<>(origAssignees);
      added.removeAll(origAssignees);
      removed.removeAll(updatedAssignees);

      if (!added.isEmpty() || !removed.isEmpty()) {
        for (EntityReference assignee : added) {
          addRelationship(
              assignee.getId(),
              updated.getId(),
              assignee.getType(),
              Entity.TASK,
              Relationship.ASSIGNED_TO);
        }
        for (EntityReference assignee : removed) {
          deleteRelationship(
              assignee.getId(),
              assignee.getType(),
              updated.getId(),
              Entity.TASK,
              Relationship.ASSIGNED_TO);
        }
        recordChange(FIELD_ASSIGNEES, origAssignees, updatedAssignees);
      }
    }

    private void updateTaskReviewers() {
      List<EntityReference> origReviewers = new ArrayList<>(listOrEmpty(original.getReviewers()));
      List<EntityReference> updatedReviewers = new ArrayList<>(listOrEmpty(updated.getReviewers()));

      if (operation == Operation.PUT && updated.getReviewers() == null) {
        updated.setReviewers(origReviewers);
        updatedReviewers = new ArrayList<>(origReviewers);
      }

      origReviewers.sort(EntityUtil.compareEntityReference);
      updatedReviewers.sort(EntityUtil.compareEntityReference);

      List<EntityReference> added = new java.util.ArrayList<>(updatedReviewers);
      List<EntityReference> removed = new java.util.ArrayList<>(origReviewers);
      added.removeAll(origReviewers);
      removed.removeAll(updatedReviewers);

      if (!added.isEmpty() || !removed.isEmpty()) {
        for (EntityReference reviewer : added) {
          addRelationship(
              reviewer.getId(),
              updated.getId(),
              reviewer.getType(),
              Entity.TASK,
              Relationship.REVIEWS);
        }
        for (EntityReference reviewer : removed) {
          deleteRelationship(
              reviewer.getId(),
              reviewer.getType(),
              updated.getId(),
              Entity.TASK,
              Relationship.REVIEWS);
        }
        recordChange(FIELD_REVIEWERS, origReviewers, updatedReviewers);
      }
    }

    private void updateStatus() {
      if (recordChange("status", original.getStatus(), updated.getStatus())) {
        if (isTerminalStatus(original.getStatus()) && !isTerminalStatus(updated.getStatus())) {
          rejectReopeningIncident(original);
        }
        // Only stamp a fallback Completed resolution when the task is actually moving to a
        // terminal status. Transitional statuses (Approved awaiting grant, Granted awaiting
        // revoke, ManualRevoke awaiting human action, plus the existing Open/InProgress/Pending)
        // are still in-flight — a Completed resolution at that point misrepresents the lifecycle
        // and leaks into downstream consumers / reporting.
        if (isTerminalStatus(updated.getStatus())) {
          updated.setResolution(
              updated.getResolution() != null
                  ? updated.getResolution()
                  : new TaskResolution()
                      .withType(TaskResolutionType.Completed)
                      .withResolvedAt(System.currentTimeMillis()));
        }
      }
    }

    private void updatePriority() {
      recordChange("priority", original.getPriority(), updated.getPriority());
    }

    private void updateWorkflowMetadata() {
      recordChange(
          "workflowInstanceId",
          original.getWorkflowInstanceId(),
          updated.getWorkflowInstanceId(),
          false,
          Objects::equals,
          false);
      recordChange(
          "workflowStageId",
          original.getWorkflowStageId(),
          updated.getWorkflowStageId(),
          false,
          Objects::equals,
          false);
      recordChange(
          "workflowStageDisplayName",
          original.getWorkflowStageDisplayName(),
          updated.getWorkflowStageDisplayName(),
          false,
          Objects::equals,
          false);
      recordChange(
          "availableTransitions",
          original.getAvailableTransitions(),
          updated.getAvailableTransitions(),
          true,
          Objects::equals,
          false);
      recordChange(
          "taskFormSchemaId",
          original.getTaskFormSchemaId(),
          updated.getTaskFormSchemaId(),
          false,
          Objects::equals,
          false);
      recordChange(
          "taskFormSchemaVersion",
          original.getTaskFormSchemaVersion(),
          updated.getTaskFormSchemaVersion(),
          false,
          Objects::equals,
          false);
    }

    private void updatePayload() {
      // Report M7 (past date on PATCH) + Copilot follow-up (10-year horizon cap on PATCH):
      // create-time validation rejects both a past expirationDate and one beyond the ten-year
      // horizon, but the update path used to accept either. If the field actually changes,
      // re-run the same create-time check so the same 400 fires whether the caller lands the
      // bad value on POST or on PATCH. Skip when expirationDate is untouched so unrelated
      // payload edits (columns, reason) on an already-expired-but-still-Open task remain
      // possible.
      if (updated.getType() == TaskEntityType.DataAccessRequest) {
        Long previousExpiry = readExpirationDate(original.getPayload());
        Long nextExpiry = readExpirationDate(updated.getPayload());
        if (!Objects.equals(previousExpiry, nextExpiry)) {
          TaskFieldValidator.validateDataAccessRequestExpiry(updated);
        }
      }
      TaskFieldTarget.fillDefault(updated);
      TaskFieldTarget.requireChanged(original, updated);
      recordChange(
          FIELD_PAYLOAD, original.getPayload(), updated.getPayload(), true, Objects::equals, false);
    }

    private Long readExpirationDate(Object payload) {
      Long expirationDate = null;
      if (payload != null) {
        try {
          DataAccessRequestPayload typed =
              JsonUtils.convertValue(payload, DataAccessRequestPayload.class);
          expirationDate = typed == null ? null : typed.getExpirationDate();
        } catch (IllegalArgumentException malformed) {
          // Malformed payload is separately caught at the API boundary by
          // TaskFieldValidator.readDataAccessPayload; here we just refuse to compare instead
          // of surfacing the parse failure twice.
          expirationDate = null;
        }
      }
      return expirationDate;
    }

    private void updateResolution() {
      recordChange(FIELD_RESOLUTION, original.getResolution(), updated.getResolution());
    }

    private void updateWorkflowFields() {
      recordChange("workflowStageId", original.getWorkflowStageId(), updated.getWorkflowStageId());
      recordChange(
          "workflowStageDisplayName",
          original.getWorkflowStageDisplayName(),
          updated.getWorkflowStageDisplayName());
      recordChange(
          "workflowInstanceId", original.getWorkflowInstanceId(), updated.getWorkflowInstanceId());
      recordChange(
          "availableTransitions",
          original.getAvailableTransitions(),
          updated.getAvailableTransitions());
    }
  }
}
