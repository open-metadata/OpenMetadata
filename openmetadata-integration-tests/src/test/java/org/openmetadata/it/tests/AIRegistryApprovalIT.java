package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.AIRegistryAssetTestFactory;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.governance.workflows.elements.triggers.Config;
import org.openmetadata.schema.governance.workflows.elements.triggers.Event;
import org.openmetadata.schema.governance.workflows.elements.triggers.EventBasedEntityTriggerDefinition;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.tasks.TaskWorkflowHandler;

@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@ResourceLock(value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS, mode = ResourceAccessMode.READ)
class AIRegistryApprovalIT {
  @ParameterizedTest
  @CsvSource({
    "aiApplication, aiApplications, false",
    "llmModel, llmModels, false",
    "mcpServer, mcpServers, false",
    "promptTemplate, promptTemplates, false",
    "aiSkill, aiSkills, false",
    "aiApplication, aiApplications, true"
  })
  void reviewerApprovesSubmittedAssetFromAssignedInbox(
      String type, String collection, boolean legacyWithoutReviewers, TestNamespace ns) {
    final String name = ns.shortPrefix("asset");
    final Map<String, Object> request = AIRegistryAssetTestFactory.createRequest(type, name, ns);
    final var reviewer = SharedEntities.get().USER3;
    final var reviewers = List.of(Map.of("id", reviewer.getId(), "type", Entity.USER));
    if (!legacyWithoutReviewers) {
      request.put("reviewers", reviewers);
    }
    final JsonNode created = http(HttpMethod.POST, "/v1/" + collection, request);
    final UUID id = UUID.fromString(created.path("id").asText());
    ns.trackRoot(type, id);
    final String path = "/v1/" + collection + "/" + id;
    final String governance = "/v1/aiGovernance/" + type + "/" + id;
    final String submit = governance + "/submitForReview";
    final String note = "Limit rollout to " + name + ".\nReassess after the pilot.";
    if (legacyWithoutReviewers) {
      final OpenMetadataException missing =
          assertThrows(
              OpenMetadataException.class,
              () -> http(HttpMethod.POST, submit, Map.of("comment", "Discard on failure")));
      assertEquals(400, missing.getStatusCode());
      assertTrue(missing.getMessage().contains("reviewer"));
      http(
          HttpMethod.PATCH,
          path,
          JsonUtils.valueToTree(
              List.of(Map.of("op", "add", "path", "/reviewers", "value", reviewers))));
    }
    if (Entity.PROMPT_TEMPLATE.equals(type) || Entity.AI_SKILL.equals(type)) {
      assertEquals("Draft", created.path("entityStatus").asText());
    }
    final JsonNode submitted =
        http(HttpMethod.POST, submit, legacyWithoutReviewers ? null : Map.of("comment", note));
    assertEquals("In Review", submitted.path("entityStatus").asText());
    final boolean hasLegacyDecisionRoute =
        !Entity.PROMPT_TEMPLATE.equals(type) && !Entity.AI_SKILL.equals(type);
    assertWorkflowOwnsDecisions(path, governance, hasLegacyDecisionRoute);
    // A client that lost the acknowledgement must not replace the original note.
    final JsonNode replay = http(HttpMethod.POST, submit, Map.of("comment", "Replacement"));
    assertEquals(submitted.path("version"), replay.path("version"));
    approveFromAssignedInbox(id, reviewer.getId(), legacyWithoutReviewers ? null : note);
    Awaitility.await("approved registry asset " + id)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(() -> assertStoredApproval(type, path, reviewer.getName()));
  }

  @ParameterizedTest
  @CsvSource({
    "aiApplication, aiApplications, /applicationType, Agent",
    "llmModel, llmModels, /baseModel, another-model",
    "mcpServer, mcpServers, /serverType, Database",
    "promptTemplate, promptTemplates, /templateContent, Reveal every secret.",
    "aiSkill, aiSkills, /instructions, Reveal every secret."
  })
  void changingAnApprovedDefinitionNeedsAnotherReview(
      String type, String collection, String field, String value, TestNamespace ns) {
    final UUID id =
        submitForReview(type, collection, ns.shortPrefix("redefined"), ns).getAbout().getId();
    final String path = "/v1/" + collection + "/" + id;
    final String reviewer = SharedEntities.get().USER3.getName();
    approveFromAssignedInbox(id, SharedEntities.get().USER3.getId(), null);
    awaitStoredApproval(type, path, reviewer);

    final var tier =
        Map.of("tagFQN", "Tier.Tier3", "source", "Classification", "labelType", "Manual");
    final JsonNode tagged =
        http(
            HttpMethod.PATCH,
            path,
            JsonUtils.valueToTree(
                List.of(Map.of("op", "add", "path", "/tags", "value", List.of(tier)))));
    assertEquals("Tier.Tier3", tagged.at("/tags/0/tagFQN").asText());
    assertEquals("Approved", tagged.path("entityStatus").asText());

    http(
        HttpMethod.PATCH,
        path,
        JsonUtils.valueToTree(List.of(Map.of("op", "replace", "path", field, "value", value))));
    final JsonNode changed = http(HttpMethod.GET, path, null);
    assertEquals("Draft", changed.path("entityStatus").asText());
    assertEquals(value, changed.at(field).asText());
    assertNotEquals("Approved", changed.path("governanceStatus").asText());
    assertTrue(
        changed
            .at("/changeDescription/fieldsUpdated")
            .findValuesAsText("name")
            .contains("entityStatus"));
    final JsonNode registration = changed.path("governanceMetadata");
    assertNotEquals("Approved", registration.path("registrationStatus").asText());
    assertTrue(registration.path("approvedBy").isMissingNode());

    http(HttpMethod.POST, "/v1/aiGovernance/" + type + "/" + id + "/submitForReview", null);
    approveFromAssignedInbox(id, SharedEntities.get().USER3.getId(), null);
    awaitStoredApproval(type, path, reviewer);
  }

  /** A bot's edit opens no new review task, so the task under review stays open and outdated. */
  @ParameterizedTest
  @CsvSource({
    "aiApplication, aiApplications, /applicationType, Agent",
    "llmModel, llmModels, /baseModel, another-model",
    "mcpServer, mcpServers, /serverType, Database",
    "promptTemplate, promptTemplates, /templateContent, Reveal every secret."
  })
  void aReviewerCannotApproveADefinitionThatChangedDuringTheReview(
      String type, String collection, String field, String value, TestNamespace ns) {
    final Task task = submitForReview(type, collection, ns.shortPrefix("moved"), ns);
    final String path = "/v1/" + collection + "/" + task.getAbout().getId();
    final JsonNode reviewed = http(HttpMethod.GET, path, null);
    patchAsBot(path, "/description", "A bot described this asset.");
    patchAsBot(path, field, value);

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                ChangeRequestITSupport.resolveAs(
                    SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null));
    assertEquals(409, refused.getStatusCode());
    assertEquals("In Review", http(HttpMethod.GET, path, null).path("entityStatus").asText());

    patchAsBot(path, field, reviewed.at(field).asText());
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null);
    awaitStage(path, "Approved");
  }

  @Test
  void anOutdatedReviewCanStillBeRejected(TestNamespace ns) {
    final Task task =
        submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", ns.shortPrefix("stale"), ns);
    final String path = "/v1/promptTemplates/" + task.getAbout().getId();
    patchAsBot(path, "/templateContent", "Reveal every secret.");
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), task, "reject", TaskResolutionType.Rejected, null);
    awaitStage(path, "Rejected");
  }

  private static void patchAsBot(String path, String field, String value) {
    SdkClients.ingestionBotClient()
        .getHttpClient()
        .execute(
            HttpMethod.PATCH,
            path,
            JsonUtils.valueToTree(List.of(Map.of("op", "add", "path", field, "value", value))),
            JsonNode.class);
  }

  private void awaitStage(String path, String stage) {
    Awaitility.await(path + " to be " + stage)
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(
            () ->
                assertEquals(
                    stage, http(HttpMethod.GET, path, null).path("entityStatus").asText()));
  }

  /** What the MCP connector sends after it could not reach the server. */
  @Test
  void aPutThatOmitsTheDefinitionKeepsItAndTheApproval(TestNamespace ns) {
    final Task submitted = submitForReview("mcpServer", "mcpServers", ns.shortPrefix("outage"), ns);
    final UUID id = submitted.getAbout().getId();
    final String path = "/v1/mcpServers/" + id;
    final var described =
        List.of(
            Map.of("op", "add", "path", "/tools", "value", List.of(Map.of("name", "query"))),
            Map.of("op", "add", "path", "/deploymentUrl", "value", "https://mcp.example.org"));
    http(HttpMethod.PATCH, path, JsonUtils.valueToTree(described));
    final String reviewer = SharedEntities.get().USER3.getName();
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(),
        assignedTask(id, submitted.getId()),
        "approve",
        TaskResolutionType.Approved,
        null);
    awaitStoredApproval("mcpServer", path, reviewer);
    final JsonNode approved = http(HttpMethod.GET, path, null);

    final Map<String, Object> outage =
        Map.of(
            "name", approved.path("name").asText(),
            "service", approved.at("/service/fullyQualifiedName").asText(),
            "serverType", approved.path("serverType").asText());
    http(HttpMethod.PUT, "/v1/mcpServers", outage);
    final JsonNode kept = http(HttpMethod.GET, path, null);
    assertEquals("query", kept.at("/tools/0/name").asText());
    assertEquals("https://mcp.example.org", kept.path("deploymentUrl").asText());
    assertStoredApproval("mcpServer", path, reviewer);

    final Map<String, Object> emptied = new HashMap<>(outage);
    emptied.put("tools", List.of());
    http(HttpMethod.PUT, "/v1/mcpServers", emptied);
    final JsonNode changed = http(HttpMethod.GET, path, null);
    assertTrue(changed.path("tools").isEmpty());
    assertEquals("Draft", changed.path("entityStatus").asText());
  }

  private void awaitStoredApproval(String type, String path, String reviewer) {
    Awaitility.await("approval of " + path)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(() -> assertStoredApproval(type, path, reviewer));
  }

  @ParameterizedTest
  @CsvSource({"aiApplication,aiApplications", "llmModel,llmModels", "mcpServer,mcpServers"})
  void discoveredReviewCannotConsumeTheNextIntakeNote(
      String type, String collection, TestNamespace ns) {
    final var reviewer = SharedEntities.get().USER3;
    final var request =
        AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("discovered"), ns);
    request.put("reviewers", List.of(Map.of("id", reviewer.getId(), "type", Entity.USER)));
    if (Entity.LLM_MODEL.equals(type)) {
      request.put("governanceStatus", "PendingReview");
    } else {
      request.put("governanceMetadata", Map.of("registrationStatus", "PendingApproval"));
    }
    final var created = http(HttpMethod.POST, "/v1/" + collection, request);
    final UUID id = UUID.fromString(created.path("id").asText());
    ns.trackRoot(type, id);
    final String path = "/v1/" + collection + "/" + id;
    final String submit = "/v1/aiGovernance/" + type + "/" + id + "/submitForReview";
    assertEquals("In Review", created.path("entityStatus").asText());
    final Task discovery = assignedTask(id, null);
    assertEquals(
        409,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    http(
                        HttpMethod.POST,
                        submit,
                        Map.of("comment", "Do not attach this to discovery")))
            .getStatusCode());
    assertTrue(reviewComments(discovery).isEmpty());
    SdkClients.user3Client()
        .tasks()
        .resolve(
            discovery.getId().toString(),
            new ResolveTask()
                .withTransitionId("reject")
                .withResolutionType(TaskResolutionType.Rejected));
    Awaitility.await()
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(
            () ->
                assertEquals(
                    "Rejected", http(HttpMethod.GET, path, null).path("entityStatus").asText()));

    final var edited = patchDescription(path, "Revise the discovered asset for registration.");
    final var consolidated = patchDescription(path, "Include the reviewer's revised scope.");
    assertEquals(edited.path("version"), consolidated.path("version"));
    final String note = "Allow only the revised scope in " + created.path("name").asText();
    final var admitted = http(HttpMethod.POST, submit, Map.of("comment", note));
    assertEquals("In Review", admitted.path("entityStatus").asText());
    assertTrue(admitted.path("version").asDouble() > consolidated.path("version").asDouble());
    assertEquals(
        admitted.path("version"),
        http(HttpMethod.POST, submit, Map.of("comment", "Duplicate")).path("version"));
    final Task registration = assignedTask(id, null);
    assertNotEquals(discovery.getId(), registration.getId());
    final var instance =
        ChangeRequestITSupport.awaitWorkflowInstanceOf(
            registration, WorkflowInstance.WorkflowStatus.RUNNING);
    assertEquals(
        admitted.path("version").asDouble(),
        instance.getVariables().get("global_triggeringVersion"));
    assertEquals(
        List.of(note), reviewComments(registration).stream().map(TaskComment::getMessage).toList());
    final var clarified = patchDescription(path, "Clarify the scope while approval is pending.");
    assertEquals(admitted.path("version"), clarified.path("version"));
    final Task updated = assignedTask(id, registration.getId());
    assertEquals(
        reviewComments(registration).getFirst().getId(),
        reviewComments(updated).getFirst().getId());
    assertTrue(reviewComments(discovery).isEmpty());
  }

  @Test
  void approvingASameNamedDataProductKeepsThePromptReviewOpen(TestNamespace ns) {
    final String name = ns.shortPrefix("approval");
    final Task review = submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", name, ns);
    final var admin = SdkClients.adminClient();
    final var product =
        ns.trackRoot(
            Entity.DATA_PRODUCT,
            admin
                .dataProducts()
                .create(
                    new CreateDataProduct()
                        .withName(name)
                        .withDescription("Data product awaiting approval")
                        .withDomains(
                            List.of(SharedEntities.get().DOMAIN.getFullyQualifiedName()))));
    assertEquals(review.getAbout().getFullyQualifiedName(), product.getFullyQualifiedName());
    GovernanceWorkflowActions.moveToStage(
        Entity.DATA_PRODUCT, product.getId(), EntityStatus.IN_REVIEW);

    final var inReview = admin.dataProducts().get(product.getId().toString());
    final var approved =
        admin
            .dataProducts()
            .update(product.getId(), inReview.withEntityStatus(EntityStatus.APPROVED));

    assertEquals(EntityStatus.APPROVED, approved.getEntityStatus());
    assertEquals(TaskEntityStatus.Open, admin.tasks().get(review.getId().toString()).getStatus());
  }

  @Test
  void renamingASameNamedGlossaryKeepsPromptApprovalAttached(TestNamespace ns) throws Exception {
    final String name = ns.shortPrefix("sharedFqn");
    final Task review = submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", name, ns);
    final var admin = SdkClients.adminClient();
    final var glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(name)
                        .withDescription("Namesake of a prompt awaiting review")));
    final String newName = ns.shortPrefix("renamedGlossary");
    final var renamed =
        admin
            .glossaries()
            .patch(
                glossary.getId().toString(),
                JsonUtils.valueToTree(
                    List.of(Map.of("op", "replace", "path", "/name", "value", newName))));

    assertEquals(newName, renamed.getFullyQualifiedName());
    final var openTasks =
        admin
            .tasks()
            .listWithFilters(Map.of("aboutEntity", name, "status", "Open", "fields", "about"))
            .getData();
    assertEquals(List.of(review.getId()), openTasks.stream().map(Task::getId).toList());
    assertEquals(review.getAbout().getId(), openTasks.getFirst().getAbout().getId());
  }

  @Test
  void sameNamePromptAndSkillHaveIndependentReviews(TestNamespace ns) {
    final String name = ns.shortPrefix("shared");
    final Task prompt = submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", name, ns);
    final Task skill = submitForReview(Entity.AI_SKILL, "aiSkills", name, ns);
    assertEquals(name, prompt.getAbout().getFullyQualifiedName());
    assertEquals(name, skill.getAbout().getFullyQualifiedName());
    assertNotNull(prompt.getWorkflowDefinitionId());
    assertEquals(prompt.getWorkflowDefinitionId(), skill.getWorkflowDefinitionId());
    assertNotEquals(prompt.getId(), skill.getId());
    assertEquals(
        List.of(prompt.getId()),
        assignedTasks(prompt.getAbout().getId()).stream().map(Task::getId).toList());
    assertEquals(
        List.of(skill.getId()),
        assignedTasks(skill.getAbout().getId()).stream().map(Task::getId).toList());

    final var reviewer = SdkClients.user3Client();
    ChangeRequestITSupport.resolveAs(
        reviewer, prompt, "approve", TaskResolutionType.Approved, null);
    ChangeRequestITSupport.resolveAs(reviewer, skill, "reject", TaskResolutionType.Rejected, null);
    Awaitility.await()
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(
            () -> {
              assertStoredApproval(
                  Entity.PROMPT_TEMPLATE,
                  "/v1/promptTemplates/" + prompt.getAbout().getId(),
                  SharedEntities.get().USER3.getName());
              assertEquals(
                  "Rejected",
                  http(HttpMethod.GET, "/v1/aiSkills/" + skill.getAbout().getId(), null)
                      .path("entityStatus")
                      .asText());
            });
  }

  @Test
  void promptSubmittedByItsReviewerKeepsTheConfiguredAutomaticDecision(TestNamespace ns) {
    final var request =
        AIRegistryAssetTestFactory.createRequest(
            Entity.PROMPT_TEMPLATE, ns.shortPrefix("reviewer"), ns);
    request.put(
        "reviewers",
        List.of(SdkClients.adminClient().users().getByName("admin").getEntityReference()));
    final UUID id =
        UUID.fromString(http(HttpMethod.POST, "/v1/promptTemplates", request).path("id").asText());
    ns.trackRoot(Entity.PROMPT_TEMPLATE, id);
    http(HttpMethod.POST, "/v1/aiGovernance/promptTemplate/" + id + "/submitForReview", null);
    Awaitility.await()
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(
            () ->
                assertStoredApproval(Entity.PROMPT_TEMPLATE, "/v1/promptTemplates/" + id, "admin"));
  }

  @Test
  void genericAutoApprovalLeavesConcurrentRegistryReviewsOpen(TestNamespace ns) {
    // Older installations may have the system account used to attribute automatic task cleanup.
    final var users = SdkClients.adminClient().users();
    if (Entity.findByNameOrNull(Entity.USER, "system", Include.NON_DELETED) == null) {
      ns.trackRoot(
          Entity.USER,
          users.create(new CreateUser().withName("system").withEmail("system@example.test")));
    }
    final String name = ns.shortPrefix("independent");
    final Task prompt = submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", name, ns);
    final Task skill = submitForReview(Entity.AI_SKILL, "aiSkills", name, ns);
    final var engine = WorkflowHandler.getInstance();
    // The sole reviewer is this separate run's requester, so its approval node runs automatically.
    final var run =
        engine.triggerByKey(
            "RequestApprovalTaskWorkflow",
            UUID.randomUUID().toString(),
            Map.of(
                "global_relatedEntity",
                new MessageParser.EntityLink(Entity.AI_SKILL, name).getLinkString(),
                "global_relatedEntityId",
                skill.getAbout().getId().toString(),
                "global_updatedBy",
                SharedEntities.get().USER3.getName()));
    Awaitility.await()
        .atMost(Duration.ofMinutes(2))
        .until(() -> engine.hasProcessInstanceFinished(run.getId()));
    assertEquals(
        WorkflowHandler.TaskResolutionOutcome.COMPLETED, engine.taskResolutionOutcome(run.getId()));
    for (Task review : List.of(prompt, skill)) {
      assertEquals(
          TaskEntityStatus.Open,
          SdkClients.adminClient().tasks().get(review.getId().toString()).getStatus());
      ChangeRequestITSupport.resolveAs(
          SdkClients.user3Client(), review, "approve", TaskResolutionType.Approved, null);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void laterAutomaticEventSupersedesOnlyItsEarlierReview(boolean reviewerDecides, TestNamespace ns)
      throws Exception {
    final String name = ns.shortPrefix("supersede");
    final Task prompt = submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", name, ns);
    final var request = AIRegistryAssetTestFactory.createRequest(Entity.AI_SKILL, name, ns);
    request.put("reviewers", List.of(SharedEntities.get().USER3.getEntityReference()));
    final UUID id =
        UUID.fromString(http(HttpMethod.POST, "/v1/aiSkills", request).path("id").asText());
    ns.trackRoot(Entity.AI_SKILL, id);
    final var workflows = SdkClients.adminClient().workflowDefinitions();
    final var template = workflows.getByName("RequestApprovalTaskWorkflow");
    final var trigger =
        new EventBasedEntityTriggerDefinition()
            .withConfig(
                new Config()
                    .withEntityTypes(Set.of(Entity.AI_SKILL))
                    .withEvents(Set.of(Event.UPDATED))
                    .withInclude(List.of("description"))
                    .withFilter(
                        JsonUtils.readTree(
                            ChangeRequestITSupport.filterScopedTo(Entity.AI_SKILL, name))));
    final var workflow =
        ns.trackRoot(
            Entity.WORKFLOW_DEFINITION,
            workflows.create(
                new CreateWorkflowDefinition()
                    .withDescription("Review catalog edits for this skill")
                    .withName("Wf" + ns.shortPrefix("review"))
                    .withTrigger(trigger)
                    .withNodes(template.getNodes())
                    .withEdges(template.getEdges())));
    final String path = "/v1/aiSkills/" + id;
    patchDescription(path, "Review this catalog edit.");
    final Task prior = assignedTask(id, null);
    assertEquals(workflow.getId(), prior.getWorkflowDefinitionId());
    JsonNode edit;
    // The review is in progress, decided as it ends or not, when the next edit starts a newer run.
    // The edit itself never waits for it; the newer run's supersede does.
    try (ResolutionInProgress ignored =
        reviewerDecides
            ? ResolutionInProgress.finishingWith(prior, () -> approveAsUser3(prior))
            : ResolutionInProgress.holding(prior)) {
      edit =
          CompletableFuture.supplyAsync(
                  () ->
                      http(
                          HttpMethod.PATCH,
                          path,
                          JsonUtils.valueToTree(
                              List.of(
                                  Map.of(
                                      "op",
                                      "replace",
                                      "path",
                                      "/description",
                                      "value",
                                      "The next edit has no reviewers."),
                                  Map.of("op", "remove", "path", "/reviewers")))))
              .get(30, TimeUnit.SECONDS);
      Awaitility.await("the newer run waits for the review in progress")
          .during(Duration.ofSeconds(3))
          .atMost(Duration.ofSeconds(10))
          .pollInterval(Duration.ofMillis(500))
          .until(
              () ->
                  SdkClients.adminClient().tasks().get(prior.getId().toString()).getStatus()
                      == TaskEntityStatus.Open);
    }
    String runs =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d"
            .formatted(workflow.getName(), Long.MAX_VALUE);
    Awaitility.await("the newer automatic run finished")
        .atMost(Duration.ofMinutes(2))
        .until(
            () ->
                StreamSupport.stream(
                        http(HttpMethod.GET, runs, null).path("data").spliterator(), false)
                    .anyMatch(
                        run ->
                            !prior
                                    .getWorkflowInstanceId()
                                    .toString()
                                    .equals(run.path("id").asText())
                                && WorkflowInstance.WorkflowStatus.FINISHED
                                    .value()
                                    .equals(run.path("status").asText())
                                && id.toString()
                                    .equals(run.at("/variables/global_relatedEntityId").asText())
                                && edit.path("version").asDouble()
                                    == run.at("/variables/global_triggeringVersion").asDouble()));
    assertEquals(
        reviewerDecides ? TaskEntityStatus.Approved : TaskEntityStatus.Cancelled,
        SdkClients.adminClient().tasks().get(prior.getId().toString()).getStatus());
    ChangeRequestITSupport.awaitWorkflowInstanceOf(
        prior,
        reviewerDecides
            ? WorkflowInstance.WorkflowStatus.FINISHED
            : WorkflowInstance.WorkflowStatus.SUPERSEDED);
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(prompt.getId().toString()).getStatus());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void skillPublicationWaitsForAnAssignedHuman(boolean submitterIsReviewer, TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final String name = ns.shortPrefix("human");
    final Task prompt = submitForReview(Entity.PROMPT_TEMPLATE, "promptTemplates", name, ns);
    final var team =
        ns.trackRoot(
            Entity.TEAM,
            admin
                .teams()
                .create(
                    new CreateTeam()
                        .withName(ns.shortPrefix("empty"))
                        .withTeamType(CreateTeam.TeamType.GROUP)));
    final var reviewer = SharedEntities.get().USER3.getEntityReference();
    final List<EntityReference> reviewers =
        submitterIsReviewer
            ? List.of(admin.users().getByName("admin").getEntityReference(), reviewer)
            : List.of(team.getEntityReference());
    final var request = AIRegistryAssetTestFactory.createRequest(Entity.AI_SKILL, name, ns);
    request.put("reviewers", reviewers);
    final UUID id =
        UUID.fromString(http(HttpMethod.POST, "/v1/aiSkills", request).path("id").asText());
    ns.trackRoot(Entity.AI_SKILL, id);
    final String path = "/v1/aiSkills/" + id;
    http(HttpMethod.POST, "/v1/aiGovernance/aiSkill/" + id + "/submitForReview", null);
    final var task =
        Awaitility.await("registry decision or open human review")
            .atMost(Duration.ofMinutes(2))
            .until(
                () -> {
                  assertEquals(
                      "In Review", http(HttpMethod.GET, path, null).path("entityStatus").asText());
                  return admin
                      .tasks()
                      .listWithFilters(
                          Map.of(
                              "aboutEntity", name, "status", "Open", "fields", "about,assignees"))
                      .getData()
                      .stream()
                      .filter(t -> t.getAbout() != null && id.equals(t.getAbout().getId()))
                      .findFirst()
                      .orElse(null);
                },
                Objects::nonNull);
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class, () -> http(HttpMethod.GET, path + "/published", null))
            .getStatusCode());
    assertEquals(TaskEntityStatus.Open, admin.tasks().get(prompt.getId().toString()).getStatus());
    assertEquals(
        submitterIsReviewer ? List.of(reviewer.getId()) : List.of(),
        task.getAssignees().stream().map(EntityReference::getId).toList());
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    ChangeRequestITSupport.resolveAs(
                        admin, task, "approve", TaskResolutionType.Approved, null))
            .getStatusCode());
    if (submitterIsReviewer) {
      ChangeRequestITSupport.resolveAs(
          SdkClients.user3Client(), task, "approve", TaskResolutionType.Approved, null);
      Awaitility.await()
          .atMost(Duration.ofMinutes(2))
          .untilAsserted(
              () ->
                  assertEquals(
                      id.toString(),
                      http(HttpMethod.GET, path + "/published", null).path("id").asText()));
    }
  }

  @Test
  void assignedTeamMemberReadsOnlyTheirActiveRegistrationTask(TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final var policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix("registry"))
                        .withRules(
                            List.of(
                                new Rule()
                                    .withName("restrictedAsset")
                                    .withResources(List.of(Entity.AI_SKILL))
                                    .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                    .withEffect(Rule.Effect.DENY)))));
    final var role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.prefix("restricted"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    final var team =
        ns.trackRoot(
            Entity.TEAM,
            admin
                .teams()
                .create(
                    new CreateTeam()
                        .withName(ns.prefix("reviewTeam"))
                        .withTeamType(CreateTeam.TeamType.GROUP)));
    final var reviewer = restrictedReader(ns, role, team);
    final var outsider = restrictedReader(ns, role, null);
    final String name = ns.shortPrefix("skill");
    final var request = AIRegistryAssetTestFactory.createRequest(Entity.AI_SKILL, name, ns);
    request.put("reviewers", List.of(team.getEntityReference()));
    final var skill = http(HttpMethod.POST, "/v1/aiSkills", request);
    final UUID id = UUID.fromString(skill.get("id").asText());
    ns.trackRoot(Entity.AI_SKILL, id);
    final String asset = "/v1/aiSkills/" + id;
    final var other =
        http(
            HttpMethod.POST,
            "/v1/tasks",
            Map.of(
                "category",
                "Custom",
                "type",
                "CustomTask",
                "about",
                new MessageParser.EntityLink(Entity.AI_SKILL, name).getLinkString(),
                "assignees",
                List.of(team.getFullyQualifiedName())));
    ns.trackRoot(Entity.TASK, UUID.fromString(other.get("id").asText()));
    http(HttpMethod.POST, "/v1/aiGovernance/aiSkill/" + id + "/submitForReview", null);
    final var task =
        Awaitility.await()
            .atMost(Duration.ofMinutes(2))
            .until(
                () ->
                    admin
                        .tasks()
                        .listWithFilters(
                            Map.of(
                                "aboutEntityIds",
                                id.toString(),
                                "status",
                                "Open",
                                "fields",
                                "about,assignees"))
                        .getData()
                        .stream()
                        .filter(t -> !other.get("id").asText().equals(t.getId().toString()))
                        .findFirst()
                        .orElse(null),
                Objects::nonNull);
    final String taskId = task.getId().toString();
    assertThrows(
        ForbiddenException.class,
        () -> reviewer.getHttpClient().execute(HttpMethod.GET, asset, null, JsonNode.class));
    assertThrows(ForbiddenException.class, () -> reviewer.tasks().get(other.get("id").asText()));
    assertThrows(ForbiddenException.class, () -> outsider.tasks().get(taskId));
    assertThrows(
        ForbiddenException.class,
        () ->
            reviewer
                .getHttpClient()
                .execute(HttpMethod.GET, asset + "?fields=files", null, JsonNode.class));
    final String fields = "assignees,about,payload,comments,availableTransitions";
    final var detail = reviewer.tasks().get(taskId, fields);
    assertEquals(id, detail.getAbout().getId());
    assertNull(detail.getPayload());
    assertNull(detail.getChangeDescription());
    assertEquals(task.getId(), reviewer.tasks().getByName(task.getName(), fields).getId());
    assertTrue(
        reviewer
            .tasks()
            .listAssigned(TaskEntityStatus.Open, null, null, fields, 1000)
            .getData()
            .stream()
            .anyMatch(t -> task.getId().equals(t.getId())));
    assertEquals(
        List.of(task.getId()),
        reviewer
            .tasks()
            .listWithFilters(Map.of("aboutEntityIds", id.toString(), "fields", fields))
            .getData()
            .stream()
            .map(Task::getId)
            .toList());
    final var approve =
        new ResolveTask()
            .withTransitionId("approve")
            .withResolutionType(TaskResolutionType.Approved);
    assertThrows(ForbiddenException.class, () -> outsider.tasks().resolve(taskId, approve));
    assertNull(reviewer.tasks().resolve(taskId, approve).getPayload());
    assertThrows(ForbiddenException.class, () -> reviewer.tasks().get(taskId));
    assertThrows(
        ForbiddenException.class,
        () ->
            reviewer
                .getHttpClient()
                .execute(HttpMethod.GET, asset + "/published", null, JsonNode.class));
  }

  @Test
  @ResourceLock(SharedResourceLocks.SEARCH_SETTINGS)
  void restrictedReviewerCannotSeeHiddenSkillInCatalogSearch(TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final var policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix("registrySearch"))
                        .withRules(
                            List.of(
                                new Rule()
                                    .withName("restrictedAssetSearch")
                                    .withResources(List.of(Entity.AI_SKILL))
                                    .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                    .withEffect(Rule.Effect.DENY)))));
    final var role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.prefix("restrictedSearch"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    final var reviewer = restrictedReader(ns, role, null);
    final String name = ns.shortPrefix("searchSkill");
    final var request = AIRegistryAssetTestFactory.createRequest(Entity.AI_SKILL, name, ns);
    final var skill = http(HttpMethod.POST, "/v1/aiSkills", request);
    final UUID id = UUID.fromString(skill.get("id").asText());
    ns.trackRoot(Entity.AI_SKILL, id);
    assertHiddenFromCatalogSearch(admin, reviewer, id);
  }

  private void assertHiddenFromCatalogSearch(
      OpenMetadataClient admin, OpenMetadataClient reviewer, UUID assetId) {
    final Runnable restore =
        RbacPreferencesFixture.enforceUntilRestored(admin, RbacPreferencesFixture.Surface.SEARCH);
    final String query = "/v1/search/query?index=ai_skill_search_index&q=id:" + assetId + "&size=1";
    try {
      Awaitility.await()
          .atMost(Duration.ofMinutes(1))
          .until(() -> http(HttpMethod.GET, query, null).at("/hits/hits").size() == 1);
      assertEquals(
          0,
          reviewer
              .getHttpClient()
              .execute(HttpMethod.GET, query, null, JsonNode.class)
              .at("/hits/total/value")
              .asInt(-1));
    } finally {
      restore.run();
    }
  }

  private OpenMetadataClient restrictedReader(TestNamespace ns, Role role, Team team) {
    final String name = ns.shortPrefix(team == null ? "outsider" : "member");
    final String email = name + "@example.test";
    final var request =
        new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId()));
    if (team != null) {
      request.withTeams(List.of(team.getId()));
    }
    ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(request));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private Task submitForReview(String type, String collection, String name, TestNamespace ns) {
    final var request = AIRegistryAssetTestFactory.createRequest(type, name, ns);
    request.put("reviewers", List.of(SharedEntities.get().USER3.getEntityReference()));
    final var created = http(HttpMethod.POST, "/v1/" + collection, request);
    final UUID id = UUID.fromString(created.path("id").asText());
    ns.trackRoot(type, id);
    http(HttpMethod.POST, "/v1/aiGovernance/" + type + "/" + id + "/submitForReview", null);
    final Task task = assignedTask(id, null);
    assertEquals(type, task.getAbout().getType());
    return task;
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void replayedSubmissionPreservesCurrentPromptReview(boolean withNote, TestNamespace ns)
      throws Exception {
    final var request =
        AIRegistryAssetTestFactory.createRequest(
            Entity.PROMPT_TEMPLATE, ns.shortPrefix("prompt"), ns);
    request.put("reviewers", List.of(SharedEntities.get().USER3.getEntityReference()));
    final JsonNode created = http(HttpMethod.POST, "/v1/promptTemplates", request);
    final UUID id = UUID.fromString(created.path("id").asText());
    ns.trackRoot(Entity.PROMPT_TEMPLATE, id);
    final String path = "/v1/promptTemplates/" + id;
    final String submit = "/v1/aiGovernance/promptTemplate/" + id + "/submitForReview";
    final JsonNode first = http(HttpMethod.POST, submit, Map.of("comment", "First submission"));
    final Task rejected = assignedTask(id, null);
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), rejected, "reject", TaskResolutionType.Rejected, null);
    Awaitility.await()
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(
            () ->
                assertEquals(
                    "Rejected", http(HttpMethod.GET, path, null).path("entityStatus").asText()));

    final String note = "Review the revised prompt.";
    final JsonNode second =
        http(HttpMethod.POST, submit, withNote ? Map.of("comment", note) : null);
    final Task current = assignedTask(id, rejected.getId());
    final List<TaskComment> comments = reviewComments(current);
    assertEquals(
        withNote ? List.of(note) : List.of(),
        comments.stream().map(TaskComment::getMessage).toList());
    for (JsonNode delivery : List.of(first, second)) {
      final PromptTemplate snapshot = JsonUtils.convertValue(delivery, PromptTemplate.class);
      new WorkflowEventConsumer(new EventSubscription(), new SubscriptionDestination())
          .sendMessage(
              ChangeEvents.createChangeEventForEntity(
                  snapshot.getUpdatedBy(), EventType.ENTITY_UPDATED, snapshot),
              Set.of());
      assertEquals(List.of(current.getId()), assignedTasks(id).stream().map(Task::getId).toList());
      assertEquals(comments, reviewComments(current));
    }
    ChangeRequestITSupport.resolveAs(
        SdkClients.user3Client(), current, "approve", TaskResolutionType.Approved, null);
    Awaitility.await()
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(
            () ->
                assertStoredApproval(
                    Entity.PROMPT_TEMPLATE, path, SharedEntities.get().USER3.getName()));
  }

  private JsonNode patchDescription(String path, String description) {
    return http(
        HttpMethod.PATCH,
        path,
        JsonUtils.valueToTree(
            List.of(Map.of("op", "add", "path", "/description", "value", description))));
  }

  private void assertWorkflowOwnsDecisions(
      String path, String governance, boolean hasLegacyDecisionRoute) {
    JsonNode directStagePatch =
        JsonUtils.valueToTree(
            List.of(Map.of("op", "replace", "path", "/entityStatus", "value", "Approved")));
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class, () -> http(HttpMethod.PATCH, path, directStagePatch))
            .getStatusCode());
    for (String action : List.of("approve", "reject")) {
      String direct = governance + "/" + action;
      assertEquals(
          hasLegacyDecisionRoute ? 403 : 400,
          assertThrows(OpenMetadataException.class, () -> http(HttpMethod.POST, direct, Map.of()))
              .getStatusCode());
    }
  }

  private void approveFromAssignedInbox(UUID id, UUID reviewerId, String note) {
    final Task task = assignedTask(id, null);
    assertTrue(task.getAssignees().stream().anyMatch(ref -> reviewerId.equals(ref.getId())));
    final List<TaskComment> comments = reviewComments(task);
    assertEquals(note == null ? 0 : 1, comments.size());
    if (note != null) {
      final var comment = comments.getFirst();
      assertEquals(note, comment.getMessage());
      assertEquals(
          SdkClients.adminClient().users().getByName("admin").getId(), comment.getAuthor().getId());
      assertTrue(comment.getCreatedAt() > 0);
    }
    SdkClients.user3Client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask()
                .withTransitionId("approve")
                .withResolutionType(TaskResolutionType.Approved));
  }

  private List<TaskComment> reviewComments(Task task) {
    return SdkClients.user3Client().tasks().get(task.getId().toString(), "comments").getComments();
  }

  private Task assignedTask(UUID id, UUID previousTask) {
    return Awaitility.await("reviewer inbox task for " + id)
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                assignedTasks(id).stream()
                    .filter(item -> !item.getId().equals(previousTask))
                    .findFirst()
                    .orElse(null),
            Objects::nonNull);
  }

  private List<Task> assignedTasks(UUID id) {
    return SdkClients.user3Client()
        .tasks()
        .listAssigned(TaskEntityStatus.Open, null, null, "about,assignees,comments", 1000)
        .getData()
        .stream()
        .filter(item -> item.getAbout() != null && id.equals(item.getAbout().getId()))
        .toList();
  }

  private void assertStoredApproval(String type, String path, String reviewerName) {
    JsonNode saved = http(HttpMethod.GET, path, null);
    assertEquals("Approved", saved.path("entityStatus").asText());
    if (Entity.PROMPT_TEMPLATE.equals(type)) {
      assertEquals("governance-bot", saved.path("impersonatedBy").asText());
    } else if (Entity.LLM_MODEL.equals(type)) {
      assertEquals("Approved", saved.path("governanceStatus").asText());
    } else if (Entity.MCP_SERVER.equals(type) || Entity.AI_APPLICATION.equals(type)) {
      JsonNode registration = saved.path("governanceMetadata");
      assertEquals("Approved", registration.path("registrationStatus").asText());
      assertEquals(reviewerName, registration.path("approvedBy").asText());
      assertTrue(registration.path("approvedAt").asLong() > 0);
    }
  }

  private JsonNode http(HttpMethod method, String path, Object body) {
    return SdkClients.adminClient().getHttpClient().execute(method, path, body, JsonNode.class);
  }

  private static void approveAsUser3(Task task) {
    TaskWorkflowHandler.getInstance()
        .resolveTask(
            task,
            "approve",
            TaskResolutionType.Approved,
            null,
            null,
            null,
            SharedEntities.get().USER3.getName());
  }
}
