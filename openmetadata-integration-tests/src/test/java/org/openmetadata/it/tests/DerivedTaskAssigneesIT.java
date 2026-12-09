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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * An open task whose assignees were derived from an entity follows that entity's owners and
 * reviewers when they change, including a change it inherits from a parent; a task whose assignees
 * a person picked does not (ADR:2026-12-09-derived-task-assignees-follow-the-entity).
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class DerivedTaskAssigneesIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL = Duration.ofSeconds(2);
  private static final Duration HOLD = Duration.ofSeconds(15);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String REVIEWERS_RULE =
      "{\"addReviewers\": true, \"addOwners\": false, \"candidates\": []}";
  private static final String OWNERS_RULE =
      "{\"addReviewers\": false, \"addOwners\": true, \"candidates\": []}";

  private static SharedEntities shared() {
    return SharedEntities.get();
  }

  @Test
  void glossaryReviewerChange_movesOpenApprovalsOfTermsAndSubTerms(TestNamespace ns)
      throws Exception {
    User first = shared().USER1;
    User second = shared().USER2;
    Glossary glossary = createGlossary(ns, first);
    GlossaryTerm term = createTerm(glossary, null, "term", List.of(), List.of());
    GlossaryTerm subTerm = createTerm(glossary, term, "sub_term", List.of(), List.of());
    Task termTask = awaitOpenTask(term.getFullyQualifiedName(), Set.of(first.getId()));
    Task subTermTask = awaitOpenTask(subTerm.getFullyQualifiedName(), Set.of(first.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(second));

    assertEquals(
        termTask.getId(),
        awaitOpenTask(term.getFullyQualifiedName(), Set.of(second.getId())).getId());
    assertEquals(
        subTermTask.getId(),
        awaitOpenTask(subTerm.getFullyQualifiedName(), Set.of(second.getId())).getId());
    assertEquals(EntityStatus.IN_REVIEW, termStatus(term.getId()));

    // A second change only follows when the first one moved the step too, not just the task row.
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER3));
    assertEquals(
        termTask.getId(),
        awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER3.getId())).getId());
    SdkClients.user3Client()
        .tasks()
        .resolve(
            termTask.getId().toString(),
            new ResolveTask()
                .withTransitionId("approve")
                .withResolutionType(TaskResolutionType.Approved));
    Awaitility.await("the newest reviewer's approval closes the step")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> termStatus(term.getId()), EntityStatus.APPROVED::equals);
  }

  @Test
  void termMovedToAnotherParent_movesItsSubTermsApprovalToTheNewReviewers(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER3);
    GlossaryTerm first = createTerm(glossary, null, "first", List.of(shared().USER1), List.of());
    GlossaryTerm second = createTerm(glossary, null, "second", List.of(shared().USER2), List.of());
    GlossaryTerm moved = createTerm(glossary, first, "moved", List.of(), List.of());
    GlossaryTerm child = createTerm(glossary, moved, "child", List.of(), List.of());
    Task childTask =
        awaitOpenTask(
            child.getFullyQualifiedName(), Set.of(shared().USER1.getId(), shared().USER3.getId()));

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/" + moved.getId() + "/moveAsync",
            new MoveGlossaryTermRequest()
                .withParent(
                    new EntityReference().withId(second.getId()).withType(Entity.GLOSSARY_TERM)));

    // The child records no change of its own; it now inherits the new parent's reviewer.
    String movedChild =
        FullyQualifiedName.add(
            FullyQualifiedName.add(second.getFullyQualifiedName(), "moved"), "child");
    assertEquals(
        childTask.getId(),
        awaitOpenTask(movedChild, Set.of(shared().USER2.getId(), shared().USER3.getId())).getId());
  }

  @Test
  void glossaryReviewerChange_neverMovesAnApprovalReassignedByHand(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm reassigned = createTerm(glossary, null, "reassigned", List.of(), List.of());
    GlossaryTerm untouched = createTerm(glossary, null, "untouched", List.of(), List.of());
    Task handled =
        awaitOpenTask(reassigned.getFullyQualifiedName(), Set.of(shared().USER1.getId()));
    Task followed =
        awaitOpenTask(untouched.getFullyQualifiedName(), Set.of(shared().USER1.getId()));
    SdkClients.adminClient()
        .tasks()
        .patch(
            handled.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/assignees\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
                    .formatted(shared().USER3.getId())));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER2));

    awaitAssignees(followed.getId(), Set.of(shared().USER2.getId()));
    holdAssignees(handled.getId(), Set.of(shared().USER3.getId()));
  }

  @Test
  void enforceReviewNeedingTwoApprovals_needsTwoAgainOnceASecondReviewerReturns(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));
    GlossaryTerm term = createTerm(glossary, null, "two_again", List.of(), List.of());
    WorkflowDefinition review = deployTwoApprovalReview(ns, term.getFullyQualifiedName());
    patch(
        SdkClients.adminClient(),
        Entity.GLOSSARY_TERM,
        term.getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"held until two approve\"}]");
    Task task =
        awaitReviewTask(
            term.getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId(), shared().USER2.getId()));
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1));
    awaitReviewTask(term.getFullyQualifiedName(), review.getId(), Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER3));
    awaitReviewTask(
        term.getFullyQualifiedName(),
        review.getId(),
        Set.of(shared().USER1.getId(), shared().USER3.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(), task, "approve", TaskResolutionType.Approved, null);

    // One approval no longer closes it: the threshold lowered while one reviewer was left is back.
    awaitAssignees(task.getId(), Set.of(shared().USER3.getId()));
    assertEquals(TaskEntityStatus.Open, readTask(task.getId()).getStatus());
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null);
    Awaitility.await("the held edit is published by the second approval")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient()
                    .glossaryTerms()
                    .get(term.getId().toString())
                    .getDescription(),
            "held until two approve"::equals);
  }

  @Test
  void enforceReviewWithARejection_isNotOpenedToOneApprovalByAnUnrelatedOwnerChange(
      TestNamespace ns) throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));
    GlossaryTerm term = createTerm(glossary, null, "rejected_once", List.of(), List.of());
    WorkflowDefinition review = deployTwoApprovalReview(ns, term.getFullyQualifiedName());
    patch(
        SdkClients.adminClient(),
        Entity.GLOSSARY_TERM,
        term.getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"held after a rejection\"}]");
    Task task =
        awaitReviewTask(
            term.getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId(), shared().USER2.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user1Client(), task, "reject", TaskResolutionType.Rejected, null);
    awaitAssignees(task.getId(), Set.of(shared().USER2.getId()));

    // The glossary's owners change: the review's reviewers stay as they are, so nothing is moved
    // and the rejection still counts against the two approvals it needs.
    replaceOwners(SdkClients.adminClient(), Entity.GLOSSARY, glossary.getId(), shared().USER3);
    holdAssignees(task.getId(), Set.of(shared().USER2.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user2Client(), task, "approve", TaskResolutionType.Approved, null);

    Awaitility.await("one approval after a rejection does not publish the edit")
        .during(HOLD)
        .atMost(HOLD.plus(POLL.multipliedBy(5)))
        .pollInterval(POLL)
        .until(
            () ->
                readTask(task.getId()).getStatus() == TaskEntityStatus.Open
                    && !"held after a rejection"
                        .equals(
                            SdkClients.adminClient()
                                .glossaryTerms()
                                .get(term.getId().toString())
                                .getDescription()));
  }

  @Test
  void enforceReviewNeedingTwoApprovals_isPublishedByTheOneReviewerLeft(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER1, shared().USER2));
    GlossaryTerm term = createTerm(glossary, null, "two_approvals", List.of(), List.of());
    WorkflowDefinition review = deployTwoApprovalReview(ns, term.getFullyQualifiedName());
    patch(
        SdkClients.adminClient(),
        Entity.GLOSSARY_TERM,
        term.getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"held for two approvals\"}]");
    Task task =
        awaitReviewTask(
            term.getFullyQualifiedName(),
            review.getId(),
            Set.of(shared().USER1.getId(), shared().USER2.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER3));
    awaitReviewTask(term.getFullyQualifiedName(), review.getId(), Set.of(shared().USER3.getId()));
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null);

    Awaitility.await("the held edit is published by the one reviewer left")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient()
                    .glossaryTerms()
                    .get(term.getId().toString())
                    .getDescription(),
            "held for two approvals"::equals);
  }

  @Test
  void glossaryReviewerChange_keepsATermsOwnReviewer(TestNamespace ns) throws Exception {
    User own = shared().USER3;
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "own_reviewer", List.of(own), List.of());
    awaitOpenTask(term.getFullyQualifiedName(), Set.of(own.getId(), shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of(shared().USER2));

    awaitOpenTask(term.getFullyQualifiedName(), Set.of(own.getId(), shared().USER2.getId()));
  }

  @Test
  void termsOwnReviewerChange_isLeftToTheWorkflowRunItStartsAgain(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "own_change", List.of(), List.of());
    Task first = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    patch(
        SdkClients.adminClient(),
        Entity.GLOSSARY_TERM,
        term.getId(),
        "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
            .formatted(shared().USER2.getId()));

    Task second =
        awaitOpenTask(
            term.getFullyQualifiedName(), Set.of(shared().USER1.getId(), shared().USER2.getId()));
    Task superseded = readTask(first.getId());
    assertTrue(!second.getId().equals(first.getId()), "the workflow run must open a new task");
    assertEquals(TaskEntityStatus.Cancelled, superseded.getStatus());
    assertEquals(Set.of(shared().USER1.getId()), ids(superseded.getAssignees()));
  }

  @Test
  void glossaryReviewersCleared_movesTheApprovalToTheTermsOwner(TestNamespace ns) throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "owned", List.of(), List.of(shared().USER3));
    Task task = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of());

    assertEquals(
        task.getId(),
        awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER3.getId())).getId());
  }

  @Test
  void glossaryReviewersCleared_approvesATermNobodyElseCanReview(TestNamespace ns)
      throws Exception {
    Glossary glossary = createGlossary(ns, shared().USER1);
    GlossaryTerm term = createTerm(glossary, null, "unowned", List.of(), List.of());
    Task task = awaitOpenTask(term.getFullyQualifiedName(), Set.of(shared().USER1.getId()));

    replaceReviewers(Entity.GLOSSARY, glossary.getId(), List.of());

    Awaitility.await("term approved once nobody is left to review it")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> termStatus(term.getId()), EntityStatus.APPROVED::equals);
    // The term's own status change may close the task before its resolution is recorded, so the
    // task is checked only to be closed; its final status is not what this refresh decides.
    Awaitility.await("the approval task is closed")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> readTask(task.getId()).getStatus() != TaskEntityStatus.Open);
    Awaitility.await("the run records the step as approved with nobody to ask")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> automaticReasons(term.getFullyQualifiedName()).contains("NoAssignees"));
  }

  @Test
  void databaseOwnerChange_movesTableReviewItsRuleAssignedThroughSchema(TestNamespace ns)
      throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Task review = openTableReview(ns, hierarchy.table(), shared().USER1);

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, hierarchy.database().getId(), shared().USER2);

    awaitAssignees(review.getId(), Set.of(shared().USER2.getId()));
  }

  @Test
  void databaseOwnerChange_leavesTablesUnderASchemaWithItsOwnOwners(TestNamespace ns)
      throws Exception {
    Hierarchy inheriting = createHierarchy(ns, shared().USER1, null);
    DatabaseSchema ownedSchema =
        DatabaseSchemaTestFactory.create(
            inheriting.database().getFullyQualifiedName(), ns.shortPrefix("owned_schema"));
    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE_SCHEMA, ownedSchema.getId(), shared().USER3);
    Table ownedTable = TableTestFactory.createSimple(ns, ownedSchema.getFullyQualifiedName());
    Task inheritingReview = openTableReview(ns, inheriting.table(), shared().USER1);
    Task ownedReview = openTableReview(ns, ownedTable, shared().USER3);

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, inheriting.database().getId(), shared().USER2);

    awaitAssignees(inheritingReview.getId(), Set.of(shared().USER2.getId()));
    holdAssignees(ownedReview.getId(), Set.of(shared().USER3.getId()));
  }

  @Test
  void ownerChange_leavesTasksNoEntityWorkflowHolds(TestNamespace ns) throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Task review = openTableReview(ns, hierarchy.table(), shared().USER1);
    Task described = createDescriptionTask(ns, hierarchy.table(), List.of());
    Task picked = createDescriptionTask(ns, hierarchy.table(), List.of(shared().USER3));
    Set<UUID> describedAssignees = ids(described.getAssignees());

    replaceOwners(
        SdkClients.adminClient(), Entity.DATABASE, hierarchy.database().getId(), shared().USER2);

    awaitAssignees(review.getId(), Set.of(shared().USER2.getId()));
    holdAssignees(described.getId(), describedAssignees);
    holdAssignees(picked.getId(), Set.of(shared().USER3.getId()));
  }

  @Test
  void ingestionBotOwnerChange_movesTableReviewToo(TestNamespace ns) throws Exception {
    Hierarchy hierarchy = createHierarchy(ns, shared().USER1, null);
    Task review = openTableReview(ns, hierarchy.table(), shared().USER1);

    replaceOwners(
        SdkClients.ingestionBotClient(),
        Entity.DATABASE,
        hierarchy.database().getId(),
        shared().USER2);

    awaitAssignees(review.getId(), Set.of(shared().USER2.getId()));
  }

  /** Opens an owner review of a description edit on the table, held under an Enforce workflow. */
  private Task openTableReview(TestNamespace ns, Table table, User expectedOwner) throws Exception {
    WorkflowDefinition review =
        deployReview(ns, Entity.TABLE, table.getFullyQualifiedName(), OWNERS_RULE, 1);
    patch(
        SdkClients.adminClient(),
        Entity.TABLE,
        table.getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"held for the owner\"}]");
    return awaitReviewTask(
        table.getFullyQualifiedName(), review.getId(), Set.of(expectedOwner.getId()));
  }

  private record Hierarchy(
      DatabaseService service, Database database, DatabaseSchema schema, Table table) {}

  private Hierarchy createHierarchy(TestNamespace ns, User databaseOwner, User schemaOwner)
      throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    replaceOwners(SdkClients.adminClient(), Entity.DATABASE, database.getId(), databaseOwner);
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    if (schemaOwner != null) {
      replaceOwners(SdkClients.adminClient(), Entity.DATABASE_SCHEMA, schema.getId(), schemaOwner);
    }
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    return new Hierarchy(service, database, schema, table);
  }

  private Glossary createGlossary(TestNamespace ns, User reviewer) {
    return ns.trackRoot(
        Entity.GLOSSARY,
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("derived"))
                    .withDescription("Glossary whose reviewers its terms inherit")
                    .withReviewers(List.of(reviewer.getEntityReference()))));
  }

  private GlossaryTerm createTerm(
      Glossary glossary,
      GlossaryTerm parent,
      String name,
      List<User> reviewers,
      List<User> owners) {
    CreateGlossaryTerm create =
        new CreateGlossaryTerm()
            .withName(name)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("A term that needs approval")
            .withReviewers(reviewers.stream().map(User::getEntityReference).toList())
            .withOwners(owners.stream().map(User::getEntityReference).toList());
    if (parent != null) {
      create.withParent(parent.getFullyQualifiedName());
    }
    return SdkClients.adminClient().glossaryTerms().create(create);
  }

  private Task createDescriptionTask(TestNamespace ns, Table table, List<User> assignees) {
    CreateTask create =
        new CreateTask()
            .withName(ns.prefix("describe"))
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.DescriptionUpdate)
            .withAbout(TaskResourceIT.entityLink(Entity.TABLE, table.getFullyQualifiedName()))
            .withAssignees(assignees.stream().map(User::getFullyQualifiedName).toList())
            .withPayload(
                new DescriptionUpdatePayload()
                    .withFieldPath("description")
                    .withCurrentDescription(table.getDescription())
                    .withNewDescription("A better description"));
    Task task = SdkClients.adminClient().tasks().create(create);
    TaskResourceIT.awaitTaskReadyForWorkflowResolution(task.getId());
    return readTask(task.getId());
  }

  private void replaceReviewers(String entityType, UUID id, List<User> reviewers) throws Exception {
    String value =
        reviewers.stream()
            .map(user -> "{\"id\":\"%s\",\"type\":\"user\"}".formatted(user.getId()))
            .collect(Collectors.joining(",", "[", "]"));
    patch(
        SdkClients.adminClient(),
        entityType,
        id,
        "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":%s}]".formatted(value));
  }

  private void replaceOwners(OpenMetadataClient client, String entityType, UUID id, User owner)
      throws Exception {
    patch(
        client,
        entityType,
        id,
        "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
            .formatted(owner.getId()));
  }

  private void patch(OpenMetadataClient client, String entityType, UUID id, String patch)
      throws Exception {
    var json = MAPPER.readTree(patch);
    switch (entityType) {
      case Entity.GLOSSARY -> client.glossaries().patch(id.toString(), json);
      case Entity.DATABASE -> client.databases().patch(id.toString(), json);
      case Entity.DATABASE_SCHEMA -> client.databaseSchemas().patch(id.toString(), json);
      case Entity.GLOSSARY_TERM -> client.glossaryTerms().patch(id.toString(), json);
      case Entity.TABLE -> client.tables().patch(id.toString(), json);
      default -> throw new IllegalArgumentException("Unsupported type %s".formatted(entityType));
    }
  }

  /** An Enforce review of the one term that needs two approvals from its reviewers. */
  private WorkflowDefinition deployTwoApprovalReview(TestNamespace ns, String termFqn)
      throws Exception {
    return deployReview(ns, Entity.GLOSSARY_TERM, termFqn, REVIEWERS_RULE, 2);
  }

  private WorkflowDefinition deployReview(
      TestNamespace ns, String entityType, String fqn, String assigneeRule, int threshold)
      throws Exception {
    String name = "Wf" + ns.shortPrefix("review" + UUID.randomUUID().toString().substring(0, 8));
    String json =
        """
        {
          "name": "%s",
          "displayName": "Description review",
          "description": "Holds description edits until the review approves them.",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "Enforce",
              "entityTypes": ["%s"],
              "events": ["Updated"],
              "exclude": [],
              "include": ["description"],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": %s,
                        "approvalThreshold": %d, "rejectionThreshold": %d, "stageId": "review",
                        "stageDisplayName": "Review", "taskStatus": "Open",
                        "assigneeStrategy": "reviewers-and-assignees",
                        "transitionMetadata": [
                          {"id": "approve", "label": "Approve", "targetStageId": "approved",
                           "targetTaskStatus": "Approved", "resolutionType": "Approved",
                           "formRef": "approve", "requiresComment": false},
                          {"id": "reject", "label": "Reject", "targetStageId": "rejected",
                           "targetTaskStatus": "Rejected", "resolutionType": "Rejected",
                           "formRef": "reject", "requiresComment": true}]},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
          ],
          "edges": [
            {"from": "Start", "to": "Approve"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
          ]
        }
        """
            .formatted(
                name,
                entityType,
                ChangeRequestITSupport.filterScopedTo(entityType, fqn),
                assigneeRule,
                threshold,
                threshold);
    WorkflowDefinition workflow =
        ns.trackRoot(
            Entity.WORKFLOW_DEFINITION,
            SdkClients.adminClient()
                .workflowDefinitions()
                .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
    Awaitility.await("workflow %s deployed".formatted(name))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                Boolean.TRUE.equals(
                    SdkClients.adminClient()
                        .workflowDefinitions()
                        .get(workflow.getId().toString(), "deployed")
                        .getDeployed()));
    return workflow;
  }

  /** The open task the given workflow holds about exactly this entity, once it has these users. */
  private Task awaitReviewTask(String aboutFqn, UUID workflowId, Set<UUID> expectedAssignees) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "assignees,about");
    return Awaitility.await("review on %s assigned to %s".formatted(aboutFqn, expectedAssignees))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
                    .filter(task -> aboutFqn.equals(task.getAbout().getFullyQualifiedName()))
                    .filter(task -> workflowId.equals(task.getWorkflowDefinitionId()))
                    .findFirst()
                    .map(task -> readTask(task.getId()))
                    .orElse(null),
            task -> task != null && expectedAssignees.equals(ids(task.getAssignees())));
  }

  /** The one open task about exactly this entity, once its assignees are the expected users. */
  private Task awaitOpenTask(String aboutFqn, Set<UUID> expectedAssignees) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntity",
            aboutFqn,
            "fields",
            "assignees,about");
    return Awaitility.await("open task on %s assigned to %s".formatted(aboutFqn, expectedAssignees))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () -> openTaskAbout(filters, aboutFqn),
            task -> task != null && expectedAssignees.equals(ids(task.getAssignees())));
  }

  private Task openTaskAbout(Map<String, String> filters, String aboutFqn) {
    return SdkClients.adminClient().tasks().listWithFilters(filters).getData().stream()
        .filter(task -> aboutFqn.equals(task.getAbout().getFullyQualifiedName()))
        .findFirst()
        .map(task -> readTask(task.getId()))
        .orElse(null);
  }

  private void awaitAssignees(UUID taskId, Set<UUID> expected) {
    Awaitility.await("task %s assigned to %s".formatted(taskId, expected))
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> ids(readTask(taskId).getAssignees()), expected::equals);
  }

  /** The task keeps these assignees for as long as a refresh could still be walking to it. */
  private void holdAssignees(UUID taskId, Set<UUID> expected) {
    Awaitility.await("task %s keeps %s".formatted(taskId, expected))
        .during(HOLD)
        .atMost(HOLD.plus(POLL.multipliedBy(5)))
        .pollInterval(POLL)
        .until(() -> ids(readTask(taskId).getAssignees()), expected::equals);
  }

  private Task readTask(UUID taskId) {
    return SdkClients.adminClient().tasks().get(taskId.toString(), "assignees,about");
  }

  private EntityStatus termStatus(UUID termId) {
    return SdkClients.adminClient().glossaryTerms().get(termId.toString()).getEntityStatus();
  }

  /** The automatic reasons recorded on the approval outcomes of the term's workflow runs. */
  private static Set<String> automaticReasons(String termFqn) throws Exception {
    long now = System.currentTimeMillis();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityLink", "<#E::%s::%s>".formatted(Entity.GLOSSARY_TERM, termFqn))
            .queryParam("startTs", String.valueOf(now - Duration.ofHours(1).toMillis()))
            .queryParam("endTs", String.valueOf(now + Duration.ofHours(1).toMillis()))
            .queryParam("limit", "50")
            .build();
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/governance/workflowInstances", null, options);
    Set<String> reasons = new HashSet<>();
    for (JsonNode run : MAPPER.readTree(response).path("data")) {
      for (JsonNode approval : run.path("variables").path("approvals")) {
        if (approval.hasNonNull("automaticReason")) {
          reasons.add(approval.get("automaticReason").asText());
        }
      }
    }
    return reasons;
  }

  private static Set<UUID> ids(List<EntityReference> references) {
    return references == null
        ? Set.of()
        : references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
