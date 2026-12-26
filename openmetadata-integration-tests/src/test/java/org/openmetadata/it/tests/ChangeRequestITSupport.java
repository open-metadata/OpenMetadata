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

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.classification.ClassificationService;
import org.openmetadata.sdk.services.classification.TagService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestService;

/** Shared fixtures for the change request integration tests. */
public final class ChangeRequestITSupport {
  private ChangeRequestITSupport() {}

  // shortPrefix is deterministic per test; the sequence keeps several fixtures in one test
  // distinct.
  private static final AtomicInteger SEQUENCE = new AtomicInteger();
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final Duration TASK_PREPARED_TIMEOUT = Duration.ofSeconds(60);

  static final String PUBLISHED = "approved baseline description";
  static final String ORIGINAL_DN = "original display name";
  public static final String INCLUDE_DESCRIPTION = "\"description\"";
  static final String EXCLUDE_STATUS = "\"entityStatus\"";
  // Object-form filter whose JsonLogic is always TRUE -> the entity is excluded, nothing is held.
  static final String FILTER_EXCLUDES_ALL =
      JsonUtils.pojoToJson(Map.of("glossary", "{\"==\":[1,1]}"));

  // Object-form filter that excludes every glossary except the one with this FQN, so a workflow
  // only
  // gates its own test's glossary even when other tests run concurrently.
  static String filterScopedTo(String fqn) {
    String logic = "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}".formatted(fqn);
    return JsonUtils.pojoToJson(Map.of("glossary", logic));
  }

  /**
   * Deploys a workflow in Enforce approval mode: Start -> Approve -> (approve) ApprovedEnd,
   * (reject) RejectedEnd. The approval step publishes the held edit on approve and drops it on
   * reject.
   */
  static void deployHookWorkflow(TestNamespace ns, String include, String exclude, String filter) {
    deployWorkflow(ns, Entity.GLOSSARY, include, exclude, filter);
  }

  public static void deployHookWorkflowFor(
      TestNamespace ns, String entityType, String include, String exclude, String filter) {
    deployWorkflow(ns, entityType, include, exclude, filter);
  }

  public static String filterScopedTo(String entityType, String fqn) {
    String logic = "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}".formatted(fqn);
    return JsonUtils.pojoToJson(Map.of(entityType, logic));
  }

  static WorkflowDefinition deployWorkflow(
      TestNamespace ns, String entityType, String include, String exclude, String filter) {
    return deployWorkflow(
        ns,
        entityType,
        include,
        exclude,
        filter,
        "{\"addReviewers\": true, \"addOwners\": false, \"candidates\": []}");
  }

  /** A workflow whose approval step is assigned to {@code candidate} alone. */
  static WorkflowDefinition deployWorkflowAssigning(
      TestNamespace ns,
      String entityType,
      String include,
      String exclude,
      String filter,
      EntityReference candidate) {
    String assignees =
        "{\"addReviewers\": false, \"addOwners\": false, \"candidates\": [{\"id\": \"%s\", \"type\": \"%s\", \"fullyQualifiedName\": \"%s\"}]}"
            .formatted(candidate.getId(), candidate.getType(), candidate.getFullyQualifiedName());
    return deployWorkflow(ns, entityType, include, exclude, filter, assignees);
  }

  private static WorkflowDefinition deployWorkflow(
      TestNamespace ns,
      String entityType,
      String include,
      String exclude,
      String filter,
      String assignees) {
    // Workflow name becomes the BPMN process id, which must be a valid XML NCName (no leading
    // digit).
    String name = "Wf" + ns.shortPrefix("pendinghook" + SEQUENCE.incrementAndGet());
    String json =
        """
        {
          "name": "%s",
          "displayName": "Pending Change Hook Test Workflow",
          "description": "Holds edits on glossaries and resolves them on approval.",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "Enforce",
              "entityTypes": ["%s"],
              "events": ["Updated"],
              "exclude": [%s],
              "include": [%s],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": %s,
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
        """
            .formatted(name, entityType, exclude, include, filter, assignees);
    CreateWorkflowDefinition request = JsonUtils.readValue(json, CreateWorkflowDefinition.class);
    return ns.trackRoot(
        Entity.WORKFLOW_DEFINITION, SdkClients.adminClient().workflowDefinitions().create(request));
  }

  static void suspendWorkflow(WorkflowDefinition workflow) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/governance/workflowDefinitions/name/%s/suspend".formatted(workflow.getName()),
            null);
  }

  static Glossary gatedGlossary(TestNamespace ns, EntityReference reviewer) {
    return gatedGlossary(ns, null, reviewer);
  }

  static Glossary gatedGlossary(TestNamespace ns, String displayName, EntityReference reviewer) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix("pgl" + SEQUENCE.incrementAndGet()))
            .withDisplayName(displayName)
            .withDescription(PUBLISHED)
            .withReviewers(List.of(reviewer));
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(create));
  }

  // The reviewer approves. Owners let a non-admin editor patch the glossary, so the per-requester
  // tests can drive two distinct editors, neither of whom is the reviewer.
  static Glossary gatedGlossaryOwnedBy(
      TestNamespace ns, String displayName, EntityReference owner, EntityReference reviewer) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix("pgl" + SEQUENCE.incrementAndGet()))
            .withDisplayName(displayName)
            .withDescription(PUBLISHED)
            .withOwners(List.of(owner))
            .withReviewers(List.of(reviewer));
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(create));
  }

  static void patchAs(OpenMetadataClient client, UUID glossaryId, String opsJson) {
    client.glossaries().patch(glossaryId.toString(), JsonUtils.readTree(opsJson));
  }

  static List<Task> awaitApprovalTaskCount(String glossaryFqn, int expected) {
    Map<String, String> filters = openTaskFilters(glossaryFqn);
    Awaitility.await("%d approval task(s) for %s".formatted(expected, glossaryFqn))
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> listTasks(filters).size() == expected);
    return listTasks(filters);
  }

  // Create a mutually-exclusive classification with two tags; returns their FQNs. Tracking the
  // classification cleans up its tags with it.
  static List<String> createMutuallyExclusiveTags(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    ClassificationService classifications = new ClassificationService(admin.getHttpClient());
    TagService tags = new TagService(admin.getHttpClient());
    String classificationName = ns.shortPrefix("mecls");
    Classification classification =
        classifications.create(
            new CreateClassification()
                .withName(classificationName)
                .withDescription("Mutually exclusive tags for pending-change IT")
                .withMutuallyExclusive(true));
    ns.trackRoot(Entity.CLASSIFICATION, classification);
    Tag alpha =
        tags.create(
            new CreateTag()
                .withName("Alpha")
                .withClassification(classificationName)
                .withDescription("a"));
    Tag beta =
        tags.create(
            new CreateTag()
                .withName("Beta")
                .withClassification(classificationName)
                .withDescription("b"));
    return List.of(alpha.getFullyQualifiedName(), beta.getFullyQualifiedName());
  }

  // Two tags of one classification that is not mutually exclusive, so an entity may carry both.
  static List<TagLabel> createTagLabels(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    ClassificationService classifications = new ClassificationService(admin.getHttpClient());
    TagService tags = new TagService(admin.getHttpClient());
    String classificationName = ns.shortPrefix("cls");
    ns.trackRoot(
        Entity.CLASSIFICATION,
        classifications.create(
            new CreateClassification()
                .withName(classificationName)
                .withDescription("Tags for change-request IT")));
    return List.of("Sensitive", "PersonalData").stream()
        .map(
            name ->
                tags.create(
                    new CreateTag()
                        .withName(name)
                        .withClassification(classificationName)
                        .withDescription(name)))
        .map(
            tag ->
                new TagLabel()
                    .withTagFQN(tag.getFullyQualifiedName())
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withLabelType(TagLabel.LabelType.MANUAL))
        .toList();
  }

  static String tagLabelJson(String tagFqn) {
    return "{\"tagFQN\":\"%s\",\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}"
        .formatted(tagFqn);
  }

  static Glossary fetch(UUID glossaryId) {
    return SdkClients.adminClient().glossaries().get(glossaryId.toString(), "reviewers");
  }

  static String descriptionOf(UUID glossaryId) {
    return fetch(glossaryId).getDescription();
  }

  static String displayNameOf(UUID glossaryId) {
    return fetch(glossaryId).getDisplayName();
  }

  static void patch(UUID glossaryId, String opsJson) {
    SdkClients.adminClient().glossaries().patch(glossaryId.toString(), JsonUtils.readTree(opsJson));
  }

  static void patchDescription(UUID glossaryId, String value) {
    patch(
        glossaryId,
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(value));
  }

  static void putDescription(UUID glossaryId, String value) {
    Glossary current = fetch(glossaryId);
    current.setDescription(value);
    SdkClients.adminClient().glossaries().update(glossaryId.toString(), current);
  }

  /**
   * Sends a glossary edit over plain HTTP. The SDK client returns only the body, and the held-edit
   * tests check the status code and headers.
   */
  static HttpResponse<String> sendAsAdmin(
      String method, String path, String contentType, String body)
      throws IOException, InterruptedException {
    return sendWithToken(SdkClients.getAdminToken(), method, path, contentType, body);
  }

  /** {@link #sendAsAdmin}, as the user the token belongs to. */
  static HttpResponse<String> sendWithToken(
      String token, String method, String path, String contentType, String body)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", contentType)
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .build();
    return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
  }

  static HttpResponse<String> rawPatch(UUID glossaryId, String opsJson)
      throws IOException, InterruptedException {
    return sendAsAdmin(
        "PATCH", "/v1/glossaries/%s".formatted(glossaryId), "application/json-patch+json", opsJson);
  }

  /** PUT /v1/glossaries with the glossary's own create request and a new description. */
  static HttpResponse<String> rawPutDescription(
      Glossary glossary, String value, EntityReference reviewer)
      throws IOException, InterruptedException {
    CreateGlossary create =
        new CreateGlossary()
            .withName(glossary.getName())
            .withDisplayName(glossary.getDisplayName())
            .withDescription(value)
            .withReviewers(List.of(reviewer));
    return sendAsAdmin("PUT", "/v1/glossaries", "application/json", JsonUtils.pojoToJson(create));
  }

  static Map<String, String> openTaskFilters(String glossaryFqn) {
    return Map.of(
        "limit", "100", "status", TaskEntityStatus.Open.value(), "aboutEntity", glossaryFqn);
  }

  public static Task awaitOpenApprovalTask(String glossaryFqn) {
    Map<String, String> filters = openTaskFilters(glossaryFqn);
    Awaitility.await("open approval task for " + glossaryFqn)
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> !listTasks(filters).isEmpty());
    return listTasks(filters).get(0);
  }

  /** The workflow instance of the run that created {@code task}, once it has the given status. */
  static WorkflowInstance awaitWorkflowInstanceOf(
      Task task, WorkflowInstance.WorkflowStatus status) {
    String definitionName =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/governance/workflowDefinitions/%s".formatted(task.getWorkflowDefinitionId()),
                null,
                WorkflowDefinition.class)
            .getName();
    String path =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=100"
            .formatted(definitionName, Long.MAX_VALUE);
    Awaitility.await("workflow instance %s %s".formatted(task.getWorkflowInstanceId(), status))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> workflowInstance(path, task.getWorkflowInstanceId()).getStatus() == status);
    return workflowInstance(path, task.getWorkflowInstanceId());
  }

  private static WorkflowInstance workflowInstance(String path, UUID instanceId) {
    String body =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
    return JsonUtils.readObjects(
            JsonUtils.readTree(body).path("data").toString(), WorkflowInstance.class)
        .stream()
        .filter(instance -> instanceId.equals(instance.getId()))
        .findFirst()
        .orElseThrow();
  }

  static void assertNoOpenApprovalTask(String glossaryFqn) {
    Map<String, String> filters = openTaskFilters(glossaryFqn);
    Awaitility.await("no approval task for " + glossaryFqn)
        .during(Duration.ofSeconds(10))
        .atMost(Duration.ofSeconds(12))
        .until(() -> listTasks(filters).isEmpty());
  }

  static List<Task> listTasks(Map<String, String> filters) {
    List<Task> tasks;
    try {
      ListResponse<Task> response = SdkClients.adminClient().tasks().listWithFilters(filters);
      tasks = response.getData() == null ? List.of() : response.getData();
    } catch (RuntimeException e) {
      tasks = List.of();
    }
    return tasks;
  }

  static java.util.Set<String> taskAssigneeNames(String glossaryFqn, UUID taskId) {
    Map<String, String> filters = new java.util.HashMap<>(openTaskFilters(glossaryFqn));
    filters.put("fields", "assignees");
    return listTasks(filters).stream()
        .filter(task -> task.getId().equals(taskId))
        .flatMap(task -> task.getAssignees().stream())
        .map(org.openmetadata.schema.type.EntityReference::getName)
        .collect(java.util.stream.Collectors.toSet());
  }

  static String taskPayloadJson(UUID taskId) {
    Task task = SdkClients.adminClient().tasks().get(taskId.toString());
    return task.getPayload() == null ? "" : JsonUtils.pojoToJson(task.getPayload());
  }

  static void resolve(
      OpenMetadataClient reviewer,
      UUID taskId,
      String transitionId,
      TaskResolutionType resolution) {
    ResolveTask resolve =
        new ResolveTask()
            .withTransitionId(transitionId)
            .withResolutionType(resolution)
            .withComment("pending-change IT");
    resolveOncePrepared(reviewer, taskId, resolve);
  }

  // The task row commits before the workflow run behind it, so a resolution sent in between gets a
  // 409 that asks to retry. Any other conflict is the caller's to see. Remove this retry once the
  // server saves the task and its run together.
  private static void resolveOncePrepared(
      OpenMetadataClient client, UUID taskId, ResolveTask resolve) {
    Awaitility.await("resolution of task " + taskId)
        .atMost(TASK_PREPARED_TIMEOUT)
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptionsMatching(
            e ->
                e instanceof ConflictException
                    && e.getMessage().contains("The workflow is still preparing task"))
        .until(
            () -> {
              client.tasks().resolve(taskId.toString(), resolve);
              return true;
            });
  }

  static void awaitDescription(UUID glossaryId, String expected, String reason) {
    Awaitility.await(reason)
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> expected.equals(descriptionOf(glossaryId)));
  }

  static void awaitStaysAt(UUID glossaryId, String expected, String reason) {
    Awaitility.await(reason)
        .during(Duration.ofSeconds(3))
        .atMost(Duration.ofSeconds(30))
        .until(() -> expected.equals(descriptionOf(glossaryId)));
  }

  static User createBotUser(TestNamespace ns, String suffix) {
    // The bot authenticates with its own JWT, and JwtFilter resolves the bot's username from the
    // email local-part. The stored name must equal that local-part so impersonation lookups (by the
    // resolved bot name) resolve. Keep it short and alphanumeric for a valid email.
    String localPart = "impbot" + suffix + ns.shortPrefix();

    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser request =
        new CreateUser()
            .withName(localPart)
            .withEmail(localPart + "@test.com")
            .withDescription("Bot user for impersonation tests")
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism);

    return SdkClients.adminClient().users().create(request);
  }

  static Bot createBot(String botName, User botUser, Boolean allowImpersonation) {
    CreateBot request =
        new CreateBot()
            .withName(botName)
            .withDescription("Bot for impersonation tests")
            .withBotUser(botUser.getName())
            .withAllowImpersonation(allowImpersonation);
    return SdkClients.adminClient().bots().create(request);
  }

  static String generateBotToken(User botUser) {
    JWTAuthMechanism auth =
        SdkClients.adminClient().users().generateToken(botUser.getId(), JWTTokenExpiry.Seven);
    assertNotNull(auth.getJWTToken(), "Bot token generation must return a token");
    return auth.getJWTToken();
  }

  static OpenMetadataClient impersonationClient(String botToken, String targetUserName) {
    OpenMetadataConfig config =
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(botToken)
            .header(IMPERSONATE_HEADER, targetUserName)
            .readTimeout(300000)
            .writeTimeout(300000)
            .build();
    return new OpenMetadataClient(config);
  }

  static final String IMPERSONATE_HEADER = "X-Impersonate-User";

  static List<ChangeRequest> requestsFor(UUID entityId) {
    return Entity.getCollectionDAO().changeRequestDAO().listByEntity(entityId, 50);
  }

  static ChangeRequest onlyPendingRequest(UUID entityId) {
    List<ChangeRequest> pending =
        Entity.getCollectionDAO()
            .changeRequestDAO()
            .listByEntitiesAndStatuses(
                List.of(entityId.toString()), List.of(ChangeRequestStatus.PENDING.value()));
    assertEquals(1, pending.size(), "exactly one pending change request");
    return ChangeRequestService.get(pending.get(0).getId());
  }

  public static void resolveAs(
      OpenMetadataClient client,
      Task task,
      String transition,
      TaskResolutionType type,
      Integer revision) {
    ResolveTask resolve =
        new ResolveTask()
            .withTransitionId(transition)
            .withResolutionType(type)
            .withComment("change-request IT")
            .withChangeRequestRevision(revision);
    resolveOncePrepared(client, task.getId(), resolve);
  }

  static Task awaitNewOpenApprovalTask(String fqn, UUID notThisTask) {
    Map<String, String> filters = openTaskFilters(fqn);
    Awaitility.await("a new open approval task for " + fqn)
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> listTasks(filters).stream().anyMatch(t -> !t.getId().equals(notThisTask)));
    return listTasks(filters).stream()
        .filter(t -> !t.getId().equals(notThisTask))
        .findFirst()
        .orElseThrow();
  }

  static void assertNoSecondTaskFor(String fqn) {
    Awaitility.await("still exactly one approval task for " + fqn)
        .during(Duration.ofSeconds(10))
        .atMost(Duration.ofSeconds(12))
        .until(() -> listTasks(openTaskFilters(fqn)).size() == 1);
  }
}
