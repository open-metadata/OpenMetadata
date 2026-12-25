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

package org.openmetadata.it.governance;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance.WorkflowStatus;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/**
 * How a governance workflow's approval runs end (#40982): a redeploy closes the tasks of the runs it
 * ends, a periodic batch filter is a search query checked on save, Set Entity Attribute on a field
 * the entity lacks fails the run, and an inherited change starts no run on a child created after
 * it. Every workflow a test deploys admits only entities that test created, so the class runs next
 * to the others.
 */
@ExtendWith(TestNamespaceExtension.class)
class WorkflowApprovalRunIT {

  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final String BASE_PATH = "/v1/governance/workflowDefinitions";
  private static final String WORKFLOW_DEFINITION = "workflowDefinition";
  private static final String TAG = "tag";
  private static final Duration RUN_TIMEOUT = Duration.ofMinutes(3);
  private static final Duration DEPLOY_TIMEOUT = Duration.ofMinutes(2);
  private static final Duration TASK_TIMEOUT = Duration.ofMinutes(2);
  private static final Duration FAN_OUT_TIMEOUT = Duration.ofMinutes(2);
  private static final Duration SINGLE_TASK_WINDOW = Duration.ofSeconds(5);
  private static final Duration SINGLE_TASK_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration POLL = Duration.ofSeconds(1);

  /** Owner approval on tag creation; takes the workflow name and its trigger filter JSON. */
  private static final String OWNER_APPROVAL_TAG_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Owner Tag Approval",
        "description": "Approval task assigned to the tag's owners on creation",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {"entityTypes": ["tag"], "events": ["Created"], "filter": %s},
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "ApproveTag",
            "displayName": "Approve Tag",
            "type": "userTask",
            "subType": "userApprovalTask",
            "config": {
              "assignees": {"addReviewers": false, "addOwners": true, "candidates": []},
              "approvalThreshold": 1,
              "rejectionThreshold": 1,
              "stageId": "review",
              "stageDisplayName": "Review",
              "taskStatus": "Open",
              "assigneeStrategy": "reviewers-and-assignees",
              "transitionMetadata": [
                {"id": "approve", "label": "Approve", "targetStageId": "approved", "targetTaskStatus": "Approved", "resolutionType": "Approved", "formRef": "approve", "requiresComment": false},
                {"id": "reject", "label": "Reject", "targetStageId": "rejected", "targetTaskStatus": "Rejected", "resolutionType": "Rejected", "formRef": "reject", "requiresComment": true}
              ]
            },
            "inputNamespaceMap": {"relatedEntity": "global"}
          },
          {"name": "endApproved", "displayName": "End Approved", "type": "endEvent", "subType": "endEvent"},
          {"name": "endRejected", "displayName": "End Rejected", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "ApproveTag"},
          {"from": "ApproveTag", "to": "endApproved", "condition": "approve"},
          {"from": "ApproveTag", "to": "endRejected", "condition": "reject"}
        ],
        "config": {"storeStageStatus": true}
      }
      """;

  /** A periodic batch over tags; takes the workflow name and its {@code filters} JSON value. */
  private static final String PERIODIC_TAG_FILTER_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Periodic Tag Filter",
        "description": "Periodic batch over tags that checks each tag's description",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["tag"],
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 10,
            "filters": %s
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "hasDescription",
            "displayName": "Has Description",
            "type": "automatedTask",
            "subType": "checkEntityAttributesTask",
            "config": {"rules": "{\\"!!\\":[{\\"var\\":\\"description\\"}]}"},
            "inputNamespaceMap": {"relatedEntity": "global"}
          },
          {"name": "described", "displayName": "Described", "type": "endEvent", "subType": "endEvent"},
          {"name": "undescribed", "displayName": "Undescribed", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [
          {"from": "start", "to": "hasDescription"},
          {"from": "hasDescription", "to": "described", "condition": "true"},
          {"from": "hasDescription", "to": "undescribed", "condition": "false"}
        ],
        "config": {"storeStageStatus": false}
      }
      """;

  /** Set Entity Attribute on domain creation; takes the workflow name and the domain's name. */
  private static final String UNKNOWN_FIELD_DOMAIN_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Unknown field",
        "description": "Sets a field domains do not have",
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "entityTypes": ["domain"],
            "events": ["Created"],
            "filter": {"domain": "{\\"!\\":[{\\"in\\":[\\"%s\\",{\\"var\\":\\"name\\"}]}]}"}
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "setUnknown",
            "displayName": "Set Unknown",
            "type": "automatedTask",
            "subType": "setEntityAttributeTask",
            "config": {"fieldName": "noSuchField", "fieldValue": "x"},
            "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}
          },
          {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [{"from": "start", "to": "setUnknown"}, {"from": "setUnknown", "to": "end"}],
        "config": {"storeStageStatus": true}
      }
      """;

  // Enforce mode holds a description edit of the glossary until a reviewer approves it.
  private static final String HELD_EDIT_REVIEW_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Held edit review",
        "description": "Holds description edits until a reviewer approves them",
        "config": {"storeStageStatus": true},
        "trigger": {
          "type": "eventBasedEntity",
          "config": {
            "approvalMode": "Enforce",
            "entityTypes": ["glossary"],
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
           "config": {"assignees": {"addReviewers": true, "addOwners": false, "candidates": []},
                      "approvalThreshold": 1, "rejectionThreshold": 1, "stageId": "review",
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
      """;

  /**
   * A redeploy ends the workflow's running runs; the tasks they had open are closed with the reason
   * and the runs are recorded as CANCELLED, so approving the old task is refused instead of
   * returning 200 and changing nothing (#40983,
   * ADR:2026-12-18-a-workflow-redeploy-closes-the-tasks-of-the-runs-it-ends).
   */
  @Test
  void redeployCancelsTheRunAndClosesItsOpenTask(TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final User tagOwner = createUser(client, "redeployowner");
    final Classification classification = createClassification(client, ns, "redeploy");
    final JsonNode workflow = deploy(client, ns, ownerApprovalWorkflow(classification));
    final String workflowName = workflow.path("name").asText();
    final Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("redeployedTag")
                    .withClassification(classification.getFullyQualifiedName())
                    .withDescription("Tag whose approval run a redeploy ends")
                    .withOwners(List.of(tagOwner.getEntityReference())));
    final Task task = awaitOpenApprovalTask(client, tag.getFullyQualifiedName());
    final String runId = task.getWorkflowInstanceId().toString();

    request(
        client,
        HttpMethod.POST,
        "%s/%s/redeploy".formatted(BASE_PATH, workflow.path("id").asText()));

    awaitClosed(client, tag);
    final JsonNode run =
        StreamSupport.stream(workflowRuns(client, workflowName).spliterator(), false)
            .filter(candidate -> runId.equals(candidate.path("id").asText()))
            .findFirst()
            .orElseThrow();
    assertEquals(WorkflowStatus.CANCELLED.value(), run.path("status").asText(), run.toString());
    final OpenMetadataClient assignee =
        SdkClients.createClient(tagOwner.getName(), tagOwner.getEmail(), new String[] {});
    final OpenMetadataException approveAfterRedeploy =
        assertThrows(
            OpenMetadataException.class,
            () ->
                request(
                    assignee,
                    HttpMethod.POST,
                    "/v1/tasks/%s/resolve".formatted(task.getId()),
                    new ResolveTask().withResolutionType(TaskResolutionType.Approved)),
            "approving the task the redeploy closed");
    assertEquals(400, approveAfterRedeploy.getStatusCode(), approveAfterRedeploy.getMessage());
  }

  /**
   * A redeploy that ends the review of a held edit hands the edit back to the workflow, so a new run
   * reviews it, instead of leaving the request pending with no open task (#40983,
   * ADR:2026-12-18-a-workflow-redeploy-closes-the-tasks-of-the-runs-it-ends).
   */
  @Test
  void redeployHandsAHeldEditToANewReview(TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final User reviewer = createUser(client, "heldreviewer");
    final User editor = createUser(client, "heldeditor");
    final Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("heldEdit"))
                    .withDescription("Published description")
                    .withOwners(List.of(editor.getEntityReference()))
                    .withReviewers(List.of(reviewer.getEntityReference())));
    final String glossaryFqn = glossary.getFullyQualifiedName();
    final JsonNode workflow = deploy(client, ns, heldEditReviewWorkflow(glossaryFqn));
    SdkClients.createClient(editor.getName(), editor.getEmail(), new String[] {})
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                """
                [{"op": "replace", "path": "/description", "value": "Held description"}]
                """));
    final UUID endedReview = awaitOpenTasksAbout(client, glossaryFqn).getFirst().getId();

    request(
        client,
        HttpMethod.POST,
        "%s/%s/redeploy".formatted(BASE_PATH, workflow.path("id").asText()));

    await("a new review of the held edit to %s after the redeploy".formatted(glossaryFqn))
        .atMost(TASK_TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () -> openTasksAbout(client, glossaryFqn).stream().map(Task::getId).toList(),
            open -> open.size() == 1 && !open.contains(endedReview));
  }

  /** A run that commits while the redeploy waits for it is ended by that redeploy, task included. */
  @Test
  void aRedeployEndsARunThatIsStarting(TestNamespace ns) throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Holds a transaction open in the server's JVM");
    final OpenMetadataClient client = SdkClients.adminClient();
    final JsonNode workflow =
        deploy(client, ns, ownerApprovalWorkflow(createClassification(client, ns, "racing")));
    final Tag tag = tagNoWorkflowAdmits(client, ns, "startingTag", createUser(client, "raceowner"));

    try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
      final CountDownLatch started = new CountDownLatch(1);
      final CountDownLatch commit = new CountDownLatch(1);
      final Future<?> run =
          callers.submit(() -> holdOpen(() -> startApproval(workflow, tag), started, commit));
      assertTrue(started.await(1, TimeUnit.MINUTES), "the run started");
      final Future<?> redeploy = callers.submit(() -> redeploy(client, workflow));
      awaitBlocked(redeploy, "the redeploy waits for the run that is starting");
      commit.countDown();
      run.get(1, TimeUnit.MINUTES);
      redeploy.get(1, TimeUnit.MINUTES);
    }

    awaitClosed(client, tag);
  }

  /** A run that starts on the version a redeploy is deleting saves nothing, its task included. */
  @Test
  void aRunThatStartsDuringARedeployLeavesNoTask(TestNamespace ns) throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Holds a transaction open in the server's JVM");
    final OpenMetadataClient client = SdkClients.adminClient();
    final JsonNode workflow =
        deploy(client, ns, ownerApprovalWorkflow(createClassification(client, ns, "racing")));
    final Tag tag = tagNoWorkflowAdmits(client, ns, "lateTag", createUser(client, "raceowner"));

    try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
      final CountDownLatch deleted = new CountDownLatch(1);
      final CountDownLatch commit = new CountDownLatch(1);
      final Future<?> redeploy =
          callers.submit(
              () ->
                  holdOpen(
                      () -> WorkflowHandler.getInstance().redeploy(definitionOf(workflow)),
                      deleted,
                      commit));
      assertTrue(deleted.await(1, TimeUnit.MINUTES), "the redeploy deleted the version");
      final Future<?> run = callers.submit(() -> startApproval(workflow, tag));
      awaitBlocked(run, "the run waits for the redeploy");
      commit.countDown();
      redeploy.get(1, TimeUnit.MINUTES);
      assertThrows(ExecutionException.class, () -> run.get(1, TimeUnit.MINUTES), "the late run");
    }

    assertEquals(List.of(), taskStatusesAbout(client, tag.getFullyQualifiedName()));
    startApproval(workflow, tag);
    awaitOpenApprovalTask(client, tag.getFullyQualifiedName());
  }

  /** A redeploy that fails after it ended the runs keeps them, with a task that still decides. */
  @Test
  void aRedeployThatFailsKeepsTheRunAndItsTask(TestNamespace ns) throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Fails a transaction in the server's JVM");
    final OpenMetadataClient client = SdkClients.adminClient();
    final JsonNode workflow =
        deploy(client, ns, ownerApprovalWorkflow(createClassification(client, ns, "racing")));
    final User owner = createUser(client, "raceowner");
    final Tag tag = tagNoWorkflowAdmits(client, ns, "keptTag", owner);
    startApproval(workflow, tag);
    final Task task = awaitOpenApprovalTask(client, tag.getFullyQualifiedName());

    assertThrows(
        IllegalStateException.class,
        () ->
            UnitOfWork.run(
                () -> {
                  WorkflowHandler.getInstance().redeploy(definitionOf(workflow));
                  throw new IllegalStateException("Injected failure after the redeploy");
                }));

    assertEquals(
        List.of(TaskEntityStatus.Open.value()),
        taskStatusesAbout(client, tag.getFullyQualifiedName()));
    request(
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {}),
        HttpMethod.POST,
        "/v1/tasks/%s/resolve".formatted(task.getId()),
        new ResolveTask().withResolutionType(TaskResolutionType.Approved));
    assertEquals(
        List.of(TaskEntityStatus.Approved.value()),
        taskStatusesAbout(client, tag.getFullyQualifiedName()));
  }

  /**
   * A periodic batch filter that is not a search query is rejected on save, for the string form and
   * for an entity type's value (#40984).
   */
  @ParameterizedTest(name = "rejects filters {0}")
  @ValueSource(
      strings = {
        "\"not json\"",
        "{\"tag\": \"fullyQualifiedName:a.b\"}",
        "{\"tag\": \"{\\\"and\\\":[{\\\"!!\\\":{\\\"var\\\":\\\"description\\\"}}]}\"}"
      })
  void periodicBatchFilterThatIsNotASearchQueryIsRejected(String filters) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final CreateWorkflowDefinition create =
        JsonUtils.readValue(
            PERIODIC_TAG_FILTER_WORKFLOW.formatted(workflowName("badFilter"), filters),
            CreateWorkflowDefinition.class);
    final OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () -> request(client, HttpMethod.POST, BASE_PATH, create),
            filters);
    assertEquals(400, rejected.getStatusCode(), rejected.getMessage());
    assertTrue(rejected.getMessage().contains("search query"), rejected.getMessage());
  }

  /**
   * A search query stored as the string form of {@code filters} reaches search as the query, so the
   * run finishes instead of failing on a double-encoded filter (#40984).
   */
  @Test
  void periodicBatchFilterStoredAsAStringRuns(TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Classification classification = createClassification(client, ns, "strFilter");
    final String query =
        "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"classification.id\":\"%s\"}}]}}}"
            .formatted(classification.getId());
    final String workflowName =
        deploy(
                client,
                ns,
                PERIODIC_TAG_FILTER_WORKFLOW.formatted(
                    workflowName("strFilter"), MAPPER.writeValueAsString(query)))
            .path("name")
            .asText();

    request(
        client, HttpMethod.POST, "%s/name/%s/trigger".formatted(BASE_PATH, workflowName), Map.of());

    final JsonNode run = awaitOnlyRunEnded(client, workflowName);
    assertEquals(WorkflowStatus.FINISHED.value(), run.path("status").asText(), run.toString());
  }

  /**
   * A Set Entity Attribute step naming a field the entity does not have fails the run with the
   * field's name and leaves the entity unchanged (#40985,
   * ADR:2026-12-18-set-entity-attribute-on-a-missing-field-fails-the-run).
   */
  @Test
  void setEntityAttributeWithAnUnknownFieldFailsTheRun(TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String domainName = ns.prefix("unknownField");
    final String workflowName =
        deploy(
                client,
                ns,
                UNKNOWN_FIELD_DOMAIN_WORKFLOW.formatted(workflowName("unknownField"), domainName))
            .path("name")
            .asText();

    final Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(domainName)
                    .withDescription("Domain the workflow cannot set")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE));

    final JsonNode run = awaitRunEndedFor(client, workflowName, domain.getFullyQualifiedName());
    assertNotEquals(WorkflowStatus.FINISHED.value(), run.path("status").asText(), run.toString());
    assertTrue(run.toString().contains("noSuchField"), run.toString());
    assertEquals(
        domain.getVersion(),
        client.domains().get(domain.getId().toString()).getVersion(),
        "the domain's version after the failed run");
  }

  /**
   * A term created by its glossary's owner right after the owner was added starts one approval run:
   * the owner change's fan-out, which runs after the term exists, skips it (#40986,
   * ADR:2026-12-18-an-inherited-change-starts-no-run-on-a-child-created-after-it).
   */
  @Test
  void termCreatedJustAfterItsGlossaryChangedStartsOneApprovalRun(TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final User reviewer = createUser(client, "glossaryreviewer");
    final User owner = createUser(client, "glossaryowner");
    final Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("ownerCreatesTerm"))
                    .withDescription("Glossary its owner adds a term to")
                    .withReviewers(List.of(reviewer.getEntityReference())));
    final long jobsBeforeOwnerChange = latestBackgroundJobId();
    client
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                """
                [{"op": "add", "path": "/owners", "value": [{"id": "%s", "type": "user"}]}]
                """
                    .formatted(owner.getId())));
    final GlossaryTerm term =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {})
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withName("ownersTerm")
                    .withDescription("Term the glossary owner creates"));

    awaitOpenApprovalTask(client, term.getFullyQualifiedName());
    awaitFanOutCompletedAfter(jobsBeforeOwnerChange, glossary.getId());
    await("the term %s to keep exactly one task, open".formatted(term.getFullyQualifiedName()))
        .during(SINGLE_TASK_WINDOW)
        .atMost(SINGLE_TASK_TIMEOUT)
        .pollInterval(POLL)
        .until(
            () -> taskStatusesAbout(client, term.getFullyQualifiedName()),
            statuses -> statuses.equals(List.of(TaskEntityStatus.Open.value())));
  }

  /** Runs {@code work} in one transaction that stays open, its work done, until {@code commit}. */
  private static void holdOpen(Runnable work, CountDownLatch done, CountDownLatch commit) {
    UnitOfWork.run(
        () -> {
          work.run();
          done.countDown();
          try {
            assertTrue(commit.await(1, TimeUnit.MINUTES), "released");
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
          }
        });
  }

  private static void awaitBlocked(Future<?> call, String reason) {
    await(reason)
        .during(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(3))
        .pollInterval(Duration.ofMillis(200))
        .until(() -> !call.isDone());
  }

  /** Starts the approval itself, past the trigger, so the test decides when it runs. */
  private static void startApproval(JsonNode workflow, Tag tag) {
    WorkflowHandler.getInstance()
        .triggerByKey(
            workflow.path("name").asText(),
            UUID.randomUUID().toString(),
            Map.of(
                "global_relatedEntity",
                new EntityLink(TAG, tag.getFullyQualifiedName()).getLinkString(),
                "global_relatedEntityId",
                tag.getId().toString(),
                "global_updatedBy",
                "admin"));
  }

  private static void redeploy(OpenMetadataClient client, JsonNode workflow) {
    request(
        client,
        HttpMethod.POST,
        "%s/%s/redeploy".formatted(BASE_PATH, workflow.path("id").asText()));
  }

  private static WorkflowDefinition definitionOf(JsonNode workflow) {
    return new WorkflowDefinition().withId(UUID.fromString(workflow.path("id").asText()));
  }

  private static Tag tagNoWorkflowAdmits(
      OpenMetadataClient client, TestNamespace ns, String name, User owner) {
    return client
        .tags()
        .create(
            new CreateTag()
                .withName(name)
                .withClassification(
                    createClassification(client, ns, "other").getFullyQualifiedName())
                .withDescription("Tag whose approval the test starts itself")
                .withOwners(List.of(owner.getEntityReference())));
  }

  private static String ownerApprovalWorkflow(Classification classification) {
    final String ownTags =
        JsonUtils.pojoToJson(
            Map.of(
                TAG,
                JsonUtils.pojoToJson(
                    Map.of(
                        "!",
                        Map.of(
                            "in",
                            List.of(
                                classification.getFullyQualifiedName() + ".",
                                Map.of("var", "fullyQualifiedName")))))));
    return OWNER_APPROVAL_TAG_WORKFLOW.formatted(workflowName("redeployCloses"), ownTags);
  }

  // A workflow name is a BPMN process key: it starts with a letter, so no namespace prefix.
  private static String workflowName(String stem) {
    return "%s%s".formatted(stem, UUID.randomUUID().toString().replace("-", "").substring(0, 8));
  }

  private static JsonNode deploy(OpenMetadataClient client, TestNamespace ns, String workflowJson)
      throws Exception {
    final CreateWorkflowDefinition create =
        JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class);
    final JsonNode created = MAPPER.readTree(request(client, HttpMethod.POST, BASE_PATH, create));
    ns.trackRoot(WORKFLOW_DEFINITION, UUID.fromString(created.path("id").asText()));
    await("workflow %s to deploy".formatted(create.getName()))
        .atMost(DEPLOY_TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                Boolean.TRUE.equals(
                    client
                        .workflowDefinitions()
                        .getByName(create.getName(), "deployed")
                        .getDeployed()));
    return created;
  }

  private static String request(OpenMetadataClient client, HttpMethod method, String path) {
    return request(client, method, path, null);
  }

  private static String request(
      OpenMetadataClient client, HttpMethod method, String path, Object body) {
    return client
        .getHttpClient()
        .executeForString(method, path, body, RequestOptions.builder().build());
  }

  private static User createUser(OpenMetadataClient client, String stem) {
    final String name = "%s_%s".formatted(stem, UUID.randomUUID().toString().substring(0, 8));
    return client
        .users()
        .create(new CreateUser().withName(name).withEmail("%s@example.com".formatted(name)));
  }

  private static Classification createClassification(
      OpenMetadataClient client, TestNamespace ns, String stem) {
    return client
        .classifications()
        .create(
            new CreateClassification()
                .withName(ns.shortPrefix(stem))
                .withDescription("Classification of a workflow approval run test"));
  }

  private static JsonNode workflowRuns(OpenMetadataClient client, String workflowName)
      throws Exception {
    final String path =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
            .formatted(workflowName, System.currentTimeMillis());
    return MAPPER.readTree(request(client, HttpMethod.GET, path)).path("data");
  }

  private static JsonNode awaitOnlyRunEnded(OpenMetadataClient client, String workflowName) {
    return await("the only run of %s to end".formatted(workflowName))
        .atMost(RUN_TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () -> workflowRuns(client, workflowName),
            runs ->
                runs.size() == 1
                    && !WorkflowStatus.RUNNING.value().equals(runs.get(0).path("status").asText()))
        .get(0);
  }

  // A trigger evaluates its filter inside the run, so a domain another test creates while this
  // workflow is deployed records a run of its own that ends FINISHED; only this test's entity
  // counts.
  private static JsonNode awaitRunEndedFor(
      OpenMetadataClient client, String workflowName, String entityFqn) {
    final String ownEntity = "::%s>".formatted(entityFqn);
    return await("the run of %s for %s to end".formatted(workflowName, entityFqn))
        .atMost(RUN_TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(
            () ->
                StreamSupport.stream(workflowRuns(client, workflowName).spliterator(), false)
                    .filter(
                        run ->
                            run.path("variables")
                                .path("global_relatedEntity")
                                .asText()
                                .endsWith(ownEntity))
                    .toList(),
            own ->
                own.size() == 1
                    && !WorkflowStatus.RUNNING
                        .value()
                        .equals(own.getFirst().path("status").asText()))
        .getFirst();
  }

  private static String heldEditReviewWorkflow(String glossaryFqn) {
    final String otherGlossaries =
        JsonUtils.pojoToJson(
            Map.of(
                "glossary",
                JsonUtils.pojoToJson(
                    Map.of("!=", List.of(Map.of("var", "fullyQualifiedName"), glossaryFqn)))));
    return HELD_EDIT_REVIEW_WORKFLOW.formatted(workflowName("heldEditReview"), otherGlossaries);
  }

  private static List<Task> awaitOpenTasksAbout(OpenMetadataClient client, String entityFqn) {
    return await("an open task about %s".formatted(entityFqn))
        .atMost(TASK_TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> openTasksAbout(client, entityFqn), tasks -> !tasks.isEmpty());
  }

  private static List<Task> openTasksAbout(OpenMetadataClient client, String entityFqn)
      throws Exception {
    return client
        .tasks()
        .listWithFilters(Map.of("status", TaskEntityStatus.Open.value(), "aboutEntity", entityFqn))
        .getData();
  }

  private static Task awaitOpenApprovalTask(OpenMetadataClient client, String entityFqn) {
    return await("an open approval task about %s".formatted(entityFqn))
        .atMost(TASK_TIMEOUT)
        .pollInterval(POLL)
        .ignoreExceptions()
        .until(() -> openApprovalTasks(client, entityFqn), tasks -> !tasks.isEmpty())
        .getFirst();
  }

  private static List<Task> openApprovalTasks(OpenMetadataClient client, String entityFqn)
      throws Exception {
    return client
        .tasks()
        .listWithFilters(
            Map.of(
                "status",
                TaskEntityStatus.Open.value(),
                "category",
                TaskCategory.Approval.value(),
                "aboutEntity",
                entityFqn,
                "fields",
                "assignees,about"))
        .getData();
  }

  // A follow-up of the redeploy closes the tasks of the runs it ended, just after it commits.
  private static void awaitClosed(OpenMetadataClient client, Tag tag) {
    await("the ended run's task is closed")
        .atMost(TASK_TIMEOUT)
        .pollInterval(Duration.ofMillis(200))
        .until(
            () -> taskStatusesAbout(client, tag.getFullyQualifiedName()),
            List.of(TaskEntityStatus.Cancelled.value())::equals);
  }

  private static List<String> taskStatusesAbout(OpenMetadataClient client, String entityFqn)
      throws Exception {
    final String path =
        "/v1/tasks?limit=100&aboutEntity=%s"
            .formatted(URLEncoder.encode(entityFqn, StandardCharsets.UTF_8));
    return StreamSupport.stream(
            MAPPER.readTree(request(client, HttpMethod.GET, path)).path("data").spliterator(),
            false)
        .map(task -> task.path("status").asText())
        .toList();
  }

  // No API reports the inherited-change fan-out, so its completion is read from its own job row
  // (R2a/I12 interim): jobs queued after the owner change whose arguments name this glossary.
  private static long latestBackgroundJobId() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COALESCE(MAX(id), 0) FROM background_jobs")
                    .mapTo(Long.class)
                    .one());
  }

  private static void awaitFanOutCompletedAfter(long jobId, UUID parentId) {
    await("the inherited-change fan-out under %s to complete".formatted(parentId))
        .atMost(FAN_OUT_TIMEOUT)
        .pollInterval(POLL)
        .until(() -> completedFanOutJobsAfter(jobId, parentId) > 0);
  }

  // CONCAT reads jobArgs as text on both engines: JSON on MySQL, JSONB on PostgreSQL.
  private static int completedFanOutJobsAfter(long jobId, UUID parentId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        """
                        SELECT COUNT(*) FROM background_jobs
                        WHERE id > :jobId AND jobType = 'INHERITED_CHANGE_FAN_OUT'
                          AND status = 'COMPLETED' AND CONCAT('', jobArgs) LIKE :parent""")
                    .bind("jobId", jobId)
                    .bind("parent", "%%%s%%".formatted(parentId))
                    .mapTo(Integer.class)
                    .one());
  }
}
