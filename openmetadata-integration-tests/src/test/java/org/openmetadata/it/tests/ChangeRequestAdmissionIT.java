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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.it.tests.ChangeRequestITSupport.*;
import static org.openmetadata.it.util.SearchDocs.tagFqns;
import static org.openmetadata.service.util.RestUtil.PENDING_CHANGE_HEADER;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.ChangeEventLog.EventAuthor;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.changeRequest.DeliveryStatus;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.approval.MutationPlanner;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.RestUtil;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class ChangeRequestAdmissionIT extends BaseWorkflowDefinitionIT {
  private static final String INCLUDE_DESCRIPTION = "\"description\"";
  private static final String NO_EXCLUDE = "";
  private static final String REGISTRY_WORKFLOW = "AIAssetApprovalWorkflow";

  private Glossary gated(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, "original display name", user1().ref());
    deployHookWorkflow(
        ns, INCLUDE_DESCRIPTION, NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));
    return glossary;
  }

  @Test
  void registrySubmissionReturnsPendingChangeHeaders(TestNamespace ns) throws Exception {
    final AISkill skill = registrySkill(ns);
    deployHookWorkflowFor(
        ns,
        Entity.AI_SKILL,
        "\"entityStatus\"",
        NO_EXCLUDE,
        filterScopedTo(Entity.AI_SKILL, skill.getFullyQualifiedName()));
    final String submit = "/v1/aiGovernance/aiSkill/" + skill.getId() + "/submitForReview";
    final HttpResponse<String> response =
        sendAsAdmin("POST", submit, "application/json", "{\"comment\":\"Hold for legal review\"}");
    assertEquals(202, response.statusCode(), response.body());
    assertEquals(
        onlyPendingRequest(skill.getId()).getId().toString(),
        response.headers().firstValue(RestUtil.PENDING_CHANGE_HEADER).orElseThrow());
    final HttpResponse<String> retry =
        sendAsAdmin("POST", submit, "application/json", "{\"comment\":\"Replacement\"}");
    assertEquals(202, retry.statusCode(), retry.body());
    assertEquals(
        response.headers().firstValue(RestUtil.PENDING_CHANGE_HEADER),
        retry.headers().firstValue(RestUtil.PENDING_CHANGE_HEADER));
    assertEquals(1, onlyPendingRequest(skill.getId()).getActiveRevisionNumber());
    final var assigned = awaitOpenApprovalTask(skill.getFullyQualifiedName());
    final var thread =
        user1().client().tasks().get(assigned.getId().toString(), "comments,assignees");
    assertTrue(
        thread.getAssignees().stream().anyMatch(ref -> user1().ref().getId().equals(ref.getId())));
    assertEquals(1, thread.getComments().size());
    assertEquals("Hold for legal review", thread.getComments().getFirst().getMessage());
    assertEquals(
        SdkClients.adminClient().users().getByName("admin").getId(),
        thread.getComments().getFirst().getAuthor().getId());
    assertTrue(response.headers().firstValue(HttpHeaders.ETAG).isPresent());
    assertEquals(
        EntityStatus.DRAFT, JsonUtils.readValue(response.body(), AISkill.class).getEntityStatus());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void registrySubmissionAndRetryRespectCatalogVisibility(boolean held, TestNamespace ns)
      throws Exception {
    final Table hiddenTable = ShortStackFactory.table(ns);
    final var file =
        new AISkillFile()
            .withPath("reference.md")
            .withKind("Reference")
            .withContent(ns.shortPrefix("contents"));
    final var definition =
        new CreateAISkill()
            .withName(ns.shortPrefix("restricted"))
            .withInstructions(ns.shortPrefix("instructions"))
            .withFiles(List.of(file))
            .withDataSources(List.of(hiddenTable.getEntityReference()))
            .withReviewers(List.of(user1().ref()));
    final AISkill skill =
        ns.trackRoot(Entity.AI_SKILL, SdkClients.adminClient().aiSkills().create(definition));
    if (held) {
      deployHookWorkflowFor(
          ns,
          Entity.AI_SKILL,
          "\"entityStatus\"",
          NO_EXCLUDE,
          filterScopedTo(Entity.AI_SKILL, skill.getFullyQualifiedName()));
    }
    final Role role = skillEditorRole(ns);
    final String editor = skillEditorToken(ns, role);
    final String path = "/v1/aiSkills/" + skill.getId() + "?fields=dataSources";
    final String submit = "/v1/aiGovernance/aiSkill/" + skill.getId() + "/submitForReview";
    try (var organization = excludeEditorFromInheritedView("OrganizationPolicy", role);
        var dataConsumer = excludeEditorFromInheritedView("DataConsumerPolicy", role)) {
      final var catalog = sendWithToken(editor, "GET", path, "application/json", "");
      assertEquals(200, catalog.statusCode(), catalog.body());
      final var readable = JsonUtils.readTree(catalog.body());
      assertEquals("********", readable.path("instructions").asText());
      assertThat(readable.path("dataSources").size()).isZero();
      for (int attempt = 0; attempt < 2; attempt++) {
        final var response = sendWithToken(editor, "POST", submit, "application/json", "{}");
        assertEquals(held ? 202 : 200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue(HttpHeaders.ETAG).isPresent());
        assertEquals(
            held, response.headers().firstValue(RestUtil.PENDING_CHANGE_HEADER).isPresent());
        final var change =
            held || attempt > 0 ? EventType.ENTITY_NO_CHANGE : EventType.ENTITY_UPDATED;
        assertEquals(
            change.value(),
            response.headers().firstValue(RestUtil.CHANGE_CUSTOM_HEADER).orElseThrow());
        final var body = JsonUtils.readTree(response.body());
        assertEquals(skill.getId().toString(), body.path("id").asText());
        assertEquals(
            (held ? EntityStatus.DRAFT : EntityStatus.IN_REVIEW).value(),
            body.path("entityStatus").asText());
        assertEquals(readable.path("instructions"), body.path("instructions"));
        assertThat(body.has("files")).isFalse();
        assertThat(response.body())
            .doesNotContain(
                skill.getInstructions(),
                file.getContent(),
                hiddenTable.getId().toString(),
                hiddenTable.getFullyQualifiedName());
      }
    }
    final var detailed = sendWithToken(editor, "POST", submit, "application/json", "{}");
    assertEquals(held ? 202 : 200, detailed.statusCode(), detailed.body());
    assertThat(detailed.body())
        .contains(skill.getInstructions(), file.getContent())
        .doesNotContain(hiddenTable.getId().toString(), hiddenTable.getFullyQualifiedName());
    assertThat(readSkill(path).getDataSources())
        .extracting(EntityReference::getId)
        .containsExactly(hiddenTable.getId());
  }

  private Role skillEditorRole(TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final var editSkill =
        new Rule()
            .withName("EditSkillMetadata")
            .withResources(List.of(Entity.AI_SKILL))
            .withOperations(List.of(MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.ALLOW);
    final var hideTable =
        new Rule()
            .withName("HideTable")
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.DENY);
    final var policy =
        new CreatePolicy()
            .withName(ns.shortPrefix("editorPolicy"))
            .withRules(List.of(editSkill, hideTable));
    final var created = ns.trackRoot(Entity.POLICY, admin.policies().create(policy));
    final var role =
        new CreateRole()
            .withName(ns.shortPrefix("editorRole"))
            .withPolicies(List.of(created.getFullyQualifiedName()));
    return ns.trackRoot(Entity.ROLE, admin.roles().create(role));
  }

  private String skillEditorToken(TestNamespace ns, Role role) {
    final String name = ns.shortPrefix("editor");
    final var user =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.openmetadata.org")
            .withRoles(List.of(role.getId()));
    final var editor = ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(user));
    return JwtAuthProvider.tokenFor(editor.getEmail(), editor.getEmail(), new String[] {}, 3600);
  }

  // Human editors inherit two seeded ViewAll grants. Limit those grants only for this test role.
  private AutoCloseable excludeEditorFromInheritedView(String policyName, Role editor) {
    final var policies = SdkClients.adminClient().policies();
    final var policy = policies.getByName(policyName, "rules");
    final Rule grant =
        policy.getRules().stream()
            .filter(rule -> rule.getOperations().contains(MetadataOperation.VIEW_ALL))
            .findFirst()
            .orElseThrow();
    final String previous = grant.getCondition();
    grant.setCondition("!hasAnyRole('" + editor.getName() + "')");
    policies.update(policy.getId(), policy);
    return () -> {
      grant.setCondition(previous);
      policies.update(policy.getId(), policy);
    };
  }

  @Test
  void heldInstructionEditNeedsASeparatePackageApproval(TestNamespace ns) throws Exception {
    final AISkill skill = registrySkill(ns);
    final String path = "/v1/aiSkills/" + skill.getId();
    final String published = path + "/published";
    approveRegistryPackage(skill);
    deployHookWorkflowFor(
        ns,
        Entity.AI_SKILL,
        "\"instructions\"",
        NO_EXCLUDE,
        filterScopedTo(Entity.AI_SKILL, skill.getFullyQualifiedName()));
    final String replacement = "Held replacement instructions";
    final HttpResponse<String> held =
        sendAsAdmin(
            "PATCH",
            path,
            "application/json-patch+json",
            "[{\"op\":\"replace\",\"path\":\"/instructions\",\"value\":\"" + replacement + "\"}]");
    assertEquals(202, held.statusCode(), held.body());
    assertEquals(skill.getInstructions(), readSkill(published).getInstructions());
    final var request = onlyPendingRequest(skill.getId());
    resolveAs(
        user1().client(),
        awaitOpenApprovalTask(skill.getFullyQualifiedName()),
        "approve",
        TaskResolutionType.Approved,
        request.getActiveRevisionNumber());
    Awaitility.await("held edit applied to catalog draft")
        .atMost(Duration.ofSeconds(120))
        .untilAsserted(
            () -> {
              AISkill changed = readSkill(path);
              assertEquals(replacement, changed.getInstructions());
              assertEquals(EntityStatus.DRAFT, changed.getEntityStatus());
            });
    assertEquals(skill.getInstructions(), readSkill(published).getInstructions());
    approveRegistryPackage(skill);
    assertEquals(replacement, readSkill(published).getInstructions());
  }

  @Test
  void supersededReviewerCannotPublishTheEditedPackage(TestNamespace ns) throws Exception {
    final AISkill skill = registrySkill(ns);
    final String path = "/v1/aiSkills/" + skill.getId();
    final HttpResponse<String> submitted = submitRegistrySkill(skill);
    assertEquals(200, submitted.statusCode(), submitted.body());
    final AISkill firstSubmission = JsonUtils.readValue(submitted.body(), AISkill.class);
    final Task oldReview = awaitOpenApprovalTask(skill.getFullyQualifiedName());
    final String edit =
        "[{\"op\":\"add\",\"path\":\"/files\",\"value\":[{\"kind\":\"Reference\",\"path\":\"facts.md\",\"content\":\"edited during review\"}]}]";
    final HttpResponse<String> changed =
        sendAsAdmin("PATCH", path, "application/json-patch+json", edit);
    assertEquals(200, changed.statusCode(), changed.body());
    resolveAs(user1().client(), oldReview, "approve", TaskResolutionType.Approved, null);
    assertEquals(EntityStatus.DRAFT, readSkill(path).getEntityStatus());
    assertEquals(404, sendAsAdmin("GET", path + "/published", "application/json", "").statusCode());
    assertEquals(200, submitRegistrySkill(skill).statusCode());
    final Task review = awaitOpenApprovalTask(skill.getFullyQualifiedName());
    replayRegistryEvent(skill, EventType.ENTITY_CREATED);
    assertEquals(review.getId(), awaitOpenApprovalTask(skill.getFullyQualifiedName()).getId());
    replayRegistryEvent(firstSubmission, EventType.ENTITY_UPDATED);
    assertEquals(review.getId(), awaitOpenApprovalTask(skill.getFullyQualifiedName()).getId());
    approveRegistryTask(skill, review);
    assertEquals(
        "edited during review", readSkill(path + "/published").getFiles().getFirst().getContent());
  }

  private void replayRegistryEvent(AISkill snapshot, EventType type) throws Exception {
    final ChangeEvent event =
        new ChangeEvent()
            .withEventType(type)
            .withEntityType(Entity.AI_SKILL)
            .withEntityId(snapshot.getId())
            .withEntityFullyQualifiedName(snapshot.getFullyQualifiedName())
            .withCurrentVersion(snapshot.getVersion())
            .withChangeDescription(snapshot.getChangeDescription())
            .withUserName(snapshot.getUpdatedBy())
            .withEntity(snapshot);
    new WorkflowEventConsumer(new EventSubscription(), new SubscriptionDestination())
        .sendMessage(event, Set.of());
  }

  private AISkill readSkill(String path) throws Exception {
    final HttpResponse<String> response = sendAsAdmin("GET", path, "application/json", "");
    assertEquals(200, response.statusCode(), response.body());
    return JsonUtils.readValue(response.body(), AISkill.class);
  }

  private void approveRegistryPackage(AISkill skill) throws Exception {
    final HttpResponse<String> response = submitRegistrySkill(skill);
    assertEquals(200, response.statusCode(), response.body());
    approveRegistryTask(skill, awaitOpenApprovalTask(skill.getFullyQualifiedName()));
  }

  private void approveRegistryTask(AISkill skill, Task review) {
    resolveAs(user1().client(), review, "approve", TaskResolutionType.Approved, null);
    Awaitility.await("registry approval applied")
        .atMost(Duration.ofMinutes(1))
        .untilAsserted(
            () ->
                assertEquals(
                    EntityStatus.APPROVED,
                    readSkill("/v1/aiSkills/" + skill.getId()).getEntityStatus()));
  }

  @Test
  void suspendedRegistryWorkflowRefusesSubmissionAndLeavesDraft(TestNamespace ns) throws Exception {
    final AISkill skill = registrySkill(ns);
    final String workflow = "/v1/governance/workflowDefinitions/name/" + REGISTRY_WORKFLOW + "/";
    final HttpResponse<String> suspended =
        sendAsAdmin("PUT", workflow + "suspend", "application/json", "{}");
    assertEquals(200, suspended.statusCode(), suspended.body());
    try {
      final HttpResponse<String> response = submitRegistrySkill(skill);
      assertEquals(409, response.statusCode(), response.body());
      assertTrue(response.body().contains(REGISTRY_WORKFLOW));
      assertEquals(
          EntityStatus.DRAFT,
          SdkClients.adminClient().aiSkills().get(skill.getId().toString()).getEntityStatus());
    } finally {
      final HttpResponse<String> resumed =
          sendAsAdmin("PUT", workflow + "resume", "application/json", "{}");
      assertEquals(200, resumed.statusCode(), resumed.body());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"approve", "reject"})
  void legacyMcpDecisionsMaskConnectionsWhenRegistryWorkflowIsSuspended(
      String action, TestNamespace ns) throws Exception {
    McpServerResourceIT.ensureMcpService();
    final var workflows = SdkClients.adminClient().workflowDefinitions();
    workflows.suspend(REGISTRY_WORKFLOW);
    try {
      McpServerResourceIT.assertGovernanceMasksLegacyConnection(action, ns);
    } finally {
      workflows.resume(REGISTRY_WORKFLOW);
    }
  }

  @Test
  void retiringAPackageRevokesItsPublicationUntilANewWorkflowApproval(TestNamespace ns)
      throws Exception {
    final AISkill skill = registrySkill(ns);
    approveRegistryPackage(skill);
    final String path = "/v1/aiSkills/" + skill.getId();
    final String workflow = "/v1/governance/workflowDefinitions/name/" + REGISTRY_WORKFLOW + "/";
    assertEquals(
        200, sendAsAdmin("PUT", workflow + "suspend", "application/json", "{}").statusCode());
    try {
      for (EntityStatus stage : List.of(EntityStatus.ARCHIVED, EntityStatus.APPROVED)) {
        final HttpResponse<String> changed =
            sendAsAdmin(
                "PATCH",
                path,
                "application/json-patch+json",
                "[{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\""
                    + stage.value()
                    + "\"}]");
        assertEquals(200, changed.statusCode(), changed.body());
        assertEquals(
            404, sendAsAdmin("GET", path + "/published", "application/json", "").statusCode());
      }
    } finally {
      assertEquals(
          200, sendAsAdmin("PUT", workflow + "resume", "application/json", "{}").statusCode());
    }
    approveRegistryPackage(skill);
    assertEquals(skill.getInstructions(), readSkill(path + "/published").getInstructions());
  }

  private AISkill registrySkill(TestNamespace ns) {
    return ns.trackRoot(
        Entity.AI_SKILL,
        SdkClients.adminClient()
            .aiSkills()
            .create(
                new CreateAISkill()
                    .withName(ns.shortPrefix("registry"))
                    .withInstructions("Check the documentation.")
                    .withReviewers(List.of(user1().ref()))));
  }

  private HttpResponse<String> submitRegistrySkill(AISkill skill) throws Exception {
    return sendAsAdmin(
        "POST",
        "/v1/aiGovernance/aiSkill/" + skill.getId() + "/submitForReview",
        "application/json",
        "{}");
  }

  @Test
  void humanPatchOfGatedFieldIsStagedNotPublished(TestNamespace ns) {
    Glossary glossary = gated(ns);
    patchDescription(glossary.getId(), "proposed");
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    assertEquals(glossary.getVersion(), fetch(glossary.getId()).getVersion());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    assertEquals("admin", request.getRequestedBy());
    assertEquals(
        Set.of("description"), MutationPlanner.fieldsOf(request.getActiveRevision().getOps()));
    // Delivery is synchronous, but a signal fans out to every hook workflow on the entity type, and
    // a parallel test tearing its workflow down makes that attempt fail and retry after backoff.
    Awaitility.await("change request delivered")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                ChangeRequestService.get(request.getId()).getDeliveryStatus()
                    == DeliveryStatus.DELIVERED);
  }

  @Test
  void humanPutOfGatedFieldIsStagedNotPublished(TestNamespace ns) {
    Glossary glossary = gated(ns);
    putDescription(glossary.getId(), "proposed via put");
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    onlyPendingRequest(glossary.getId());
  }

  @Test
  void heldPatchAnswersAcceptedWithThePublishedEntity(TestNamespace ns) throws Exception {
    Glossary glossary = gated(ns);
    HttpResponse<String> response =
        rawPatch(
            glossary.getId(),
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"proposed\"}]");
    assertHeldResponse(response, glossary);
  }

  @Test
  void heldPutAnswersAcceptedWithThePublishedEntity(TestNamespace ns) throws Exception {
    Glossary glossary = gated(ns);
    HttpResponse<String> response =
        rawPutDescription(glossary, "proposed via raw put", user1().ref());
    assertHeldResponse(response, glossary);
  }

  @Test
  void publishedPatchAnswersOkWithoutPendingChangeHeader(TestNamespace ns) throws Exception {
    Glossary glossary = gated(ns);
    HttpResponse<String> response =
        rawPatch(
            glossary.getId(), "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"n\"}]");
    assertEquals(Response.Status.OK.getStatusCode(), response.statusCode(), response.body());
    assertTrue(response.headers().firstValue(RestUtil.PENDING_CHANGE_HEADER).isEmpty());
  }

  // A held edit answers 202 with the unchanged entity, its ETag, and the change request id.
  private static void assertHeldResponse(HttpResponse<String> response, Glossary glossary) {
    assertEquals(Response.Status.ACCEPTED.getStatusCode(), response.statusCode(), response.body());
    assertEquals(
        onlyPendingRequest(glossary.getId()).getId().toString(),
        response.headers().firstValue(RestUtil.PENDING_CHANGE_HEADER).orElseThrow());
    assertTrue(response.headers().firstValue(HttpHeaders.ETAG).isPresent());
    assertEquals(PUBLISHED, JsonUtils.readValue(response.body(), Glossary.class).getDescription());
  }

  @Test
  void mixedRequestIsStagedWhole(TestNamespace ns) {
    Glossary glossary = gated(ns);
    patch(
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"d\"},"
            + "{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"n\"}]");
    assertEquals("original display name", displayNameOf(glossary.getId()));
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    assertEquals(
        Set.of("description", "displayName"),
        MutationPlanner.fieldsOf(request.getActiveRevision().getOps()));
  }

  @Test
  void nonGatedOnlyRequestPublishesImmediately(TestNamespace ns) {
    Glossary glossary = gated(ns);
    patch(glossary.getId(), "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"n\"}]");
    assertEquals("n", displayNameOf(glossary.getId()));
    assertTrue(requestsFor(glossary.getId()).isEmpty());
  }

  @Test
  void gatedChangeCombinedWithRenameIsStagedWhole(TestNamespace ns) {
    Glossary glossary = gated(ns);
    patch(
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"d\"},"
            + "{\"op\":\"replace\",\"path\":\"/name\",\"value\":\"renamed\"}]");
    Glossary after = fetch(glossary.getId());
    assertEquals(PUBLISHED, after.getDescription());
    assertEquals(glossary.getName(), after.getName());
    assertEquals(
        Set.of("description", "name"),
        MutationPlanner.fieldsOf(
            onlyPendingRequest(glossary.getId()).getActiveRevision().getOps()));
  }

  @Test
  void botWithoutImpersonationPublishesAsToday(TestNamespace ns) {
    Glossary glossary = gated(ns);
    patchAs(
        SdkClients.botClient(),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"from bot\"}]");
    assertEquals("from bot", descriptionOf(glossary.getId()));
    assertTrue(requestsFor(glossary.getId()).isEmpty());
  }

  @Test
  void botImpersonatingHumanIsGatedAsThatHuman(TestNamespace ns) {
    Glossary glossary = gated(ns);
    User botUser = createBotUser(ns, "cr");
    createBot(ns.prefix("cr_bot"), botUser, true);
    User human = user2().user();
    OpenMetadataClient asHuman = impersonationClient(generateBotToken(botUser), human.getName());
    patchAs(
        asHuman,
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"impersonated\"}]");
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    assertEquals(human.getName(), request.getRequestedBy());
    assertEquals(botUser.getName(), request.getImpersonatedBy());
  }

  @Test
  void directAndImpersonatedEditsAwaitSeparateApprovals(TestNamespace ns) throws Exception {
    final Glossary glossary = gated(ns);
    final User botUser = createBotUser(ns, "crpub");
    createBot(ns.prefix("crpub_bot"), botUser, true);
    final User human = SdkClients.adminClient().users().getByName("admin");
    final long since = System.currentTimeMillis();
    patchAs(
        SdkClients.adminClient(),
        glossary.getId(),
        """
        [
          {"op":"replace","path":"/description","value":"human description"},
          {"op":"replace","path":"/displayName","value":"human display name"}
        ]
        """);
    final ChangeRequest direct = onlyPendingRequest(glossary.getId());
    final UUID firstTaskId = awaitOpenApprovalTask(glossary.getFullyQualifiedName()).getId();
    patchAs(
        impersonationClient(generateBotToken(botUser), human.getName()),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"impersonated\"}]");
    final List<ChangeRequest> pending =
        requestsFor(glossary.getId()).stream()
            .filter(request -> request.getStatus() == ChangeRequestStatus.PENDING)
            .toList();
    assertEquals(2, pending.size());
    final ChangeRequest staged =
        pending.stream()
            .filter(request -> botUser.getName().equals(request.getImpersonatedBy()))
            .findFirst()
            .orElseThrow();
    assertEquals(
        Set.of("description"),
        MutationPlanner.fieldsOf(ChangeRequestService.activeRevision(staged).getOps()));

    final Task botTask = awaitNewOpenApprovalTask(glossary.getFullyQualifiedName(), firstTaskId);
    Awaitility.await("the bot's task is linked to its own request")
        .atMost(Duration.ofSeconds(30))
        .until(() -> botTask.getId().equals(ChangeRequestService.get(staged.getId()).getTaskId()));
    assertEquals(
        TaskEntityStatus.Open,
        SdkClients.adminClient().tasks().get(firstTaskId.toString()).getStatus());
    resolveAs(
        user1().client(),
        botTask,
        "approve",
        TaskResolutionType.Approved,
        staged.getActiveRevisionNumber());
    Awaitility.await("approved description published")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> "impersonated".equals(descriptionOf(glossary.getId())));

    final Glossary published = fetch(glossary.getId());
    assertEquals(glossary.getDisplayName(), published.getDisplayName());
    assertEquals(ChangeRequestStatus.PENDING, ChangeRequestService.get(direct.getId()).getStatus());
    assertEquals(human.getName(), published.getUpdatedBy());
    assertEquals(botUser.getName(), published.getImpersonatedBy());
    assertEquals(
        new EventAuthor(human.getName(), botUser.getName()),
        ChangeEventLog.awaitUpdateAuthor(Entity.GLOSSARY, glossary.getId(), "description", since));
  }

  @Test
  void entityOutsideTheFilterIsNotGated(TestNamespace ns) {
    Glossary gatedOne = gated(ns);
    Glossary other = gatedGlossary(ns, "other", user1().ref());
    patchDescription(other.getId(), "free edit");
    assertEquals("free edit", descriptionOf(other.getId()));
    assertTrue(requestsFor(other.getId()).isEmpty());
    assertTrue(requestsFor(gatedOne.getId()).isEmpty());
  }

  @Test
  void changeGatedByTwoWorkflowsIsRejected(TestNamespace ns) {
    Glossary glossary = gated(ns);
    deployHookWorkflow(
        ns, "\"displayName\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () ->
                patch(
                    glossary.getId(),
                    "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"d\"},"
                        + "{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"n\"}]"));
    assertTrue(error.getMessage().contains("different approval workflows"));
    assertTrue(requestsFor(glossary.getId()).isEmpty());
  }

  @Test
  void laterEditReviewedByAnotherWorkflowLeavesThePendingRequestAlone(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, "original display name", user1().ref());
    String scope = filterScopedTo(glossary.getFullyQualifiedName());
    WorkflowDefinition descriptionReview =
        deployWorkflow(ns, Entity.GLOSSARY, INCLUDE_DESCRIPTION, NO_EXCLUDE, scope);
    deployWorkflow(ns, Entity.GLOSSARY, "\"displayName\"", NO_EXCLUDE, scope);
    patchDescription(glossary.getId(), "proposed description");
    assertEquals(
        descriptionReview.getId(), onlyPendingRequest(glossary.getId()).getWorkflowDefinitionId());

    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () ->
                patch(
                    glossary.getId(),
                    "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"n\"}]"));

    assertTrue(error.getMessage().contains("another approval workflow"), error.getMessage());
    ChangeRequest pending = onlyPendingRequest(glossary.getId());
    assertEquals(descriptionReview.getId(), pending.getWorkflowDefinitionId());
    assertEquals(1, pending.getActiveRevisionNumber());
    assertEquals("original display name", displayNameOf(glossary.getId()));
  }

  @Test
  void onlyTheReviewingWorkflowStartsForARequest(TestNamespace ns) {
    Glossary glossary = gated(ns);
    deployHookWorkflow(
        ns, "\"displayName\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));
    patchDescription(glossary.getId(), "only description");
    onlyPendingRequest(glossary.getId());
    assertEquals(1, awaitApprovalTaskCount(glossary.getFullyQualifiedName(), 1).size());
    assertNoSecondTaskFor(glossary.getFullyQualifiedName());
  }

  @Test
  void hookWorkflowWithElasticsearchFilterIsRejected(TestNamespace ns) {
    String esFilter =
        JsonUtils.pojoToJson(java.util.Map.of("glossary", "{\"query\":{\"match_all\":{}}}"));
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () -> deployHookWorkflow(ns, INCLUDE_DESCRIPTION, NO_EXCLUDE, esFilter));
    assertTrue(error.getMessage().contains("JSON Logic"));
  }

  @Test
  void reactiveWorkflowDoesNotStartOnStagedChange(TestNamespace ns) {
    Glossary glossary = gated(ns);
    patchDescription(glossary.getId(), "staged only");
    onlyPendingRequest(glossary.getId());
    awaitApprovalTaskCount(glossary.getFullyQualifiedName(), 1);
  }

  @Test
  void newHookWorkflowGatesImmediatelyWithoutWaitingForCacheExpiry(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, "dn", user1().ref());
    patchDescription(glossary.getId(), "free before workflow");
    assertEquals("free before workflow", descriptionOf(glossary.getId()));
    deployHookWorkflow(
        ns, INCLUDE_DESCRIPTION, NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));
    patchDescription(glossary.getId(), "gated after workflow");
    assertEquals("free before workflow", descriptionOf(glossary.getId()));
    onlyPendingRequest(glossary.getId());
  }

  @Test
  void patchClearingGatedOwnersIsHeld(TestNamespace ns) throws Exception {
    EntityReference owner = user2().ref();
    Glossary glossary = gatedGlossaryOwnedBy(ns, ORIGINAL_DN, owner, user1().ref());
    deployHookWorkflow(
        ns, "\"owners\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));

    HttpResponse<String> response =
        rawPatch(glossary.getId(), "[{\"op\":\"replace\",\"path\":\"/owners\",\"value\":null}]");

    assertEquals(Response.Status.ACCEPTED.getStatusCode(), response.statusCode(), response.body());
    assertEquals(List.of(owner.getId()), ids(withRelations(glossary.getId()).getOwners()));
    MutationOp op = onlyOpOn(glossary.getId(), "owners");
    assertEquals(MutationOpType.REMOVE, op.getOp());
    assertEquals(owner.getId().toString(), op.getKey());
  }

  @Test
  void patchClearingGatedTagsIsHeld(TestNamespace ns) throws Exception {
    TagLabel tag = createTagLabels(ns).get(0);
    Glossary glossary = glossaryTagged(ns, tag);
    deployHookWorkflow(
        ns, "\"tags\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));

    HttpResponse<String> response =
        rawPatch(glossary.getId(), "[{\"op\":\"replace\",\"path\":\"/tags\",\"value\":null}]");

    assertEquals(Response.Status.ACCEPTED.getStatusCode(), response.statusCode(), response.body());
    assertEquals(List.of(tag.getTagFQN()), tagFqns(glossary.getId()));
    assertEquals(MutationOpType.REMOVE, onlyOpOn(glossary.getId(), "tags").getOp());
  }

  @Test
  void approvedPutAddsTheTagItSendsAndKeepsTheStoredOnes(TestNamespace ns) throws Exception {
    List<TagLabel> labels = createTagLabels(ns);
    TagLabel stored = labels.get(1);
    TagLabel sent = labels.get(0);
    Glossary glossary = glossaryTagged(ns, stored);
    deployHookWorkflow(
        ns, "\"tags\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));

    HttpResponse<String> response = rawPut(putOf(glossary).withTags(List.of(sent)));

    assertEquals(Response.Status.ACCEPTED.getStatusCode(), response.statusCode(), response.body());
    MutationOp op = onlyOpOn(glossary.getId(), "tags");
    assertEquals(MutationOpType.ADD, op.getOp());
    assertEquals(sent.getTagFQN(), op.getKey());
    resolveAs(
        user1().client(),
        awaitOpenApprovalTask(glossary.getFullyQualifiedName()),
        "approve",
        TaskResolutionType.Approved,
        null);
    Awaitility.await("approved tag published beside the stored one")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> tagFqns(glossary.getId()).contains(sent.getTagFQN()));
    assertEquals(
        Set.of(stored.getTagFQN(), sent.getTagFQN()), Set.copyOf(tagFqns(glossary.getId())));
  }

  @Test
  void putTagExcludingAStoredTagIsRejected(TestNamespace ns) throws Exception {
    List<String> exclusive = createMutuallyExclusiveTags(ns);
    Glossary glossary = glossaryTagged(ns, classificationTag(exclusive.get(0)));
    deployHookWorkflow(
        ns, "\"tags\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));

    HttpResponse<String> response =
        rawPut(putOf(glossary).withTags(List.of(classificationTag(exclusive.get(1)))));

    assertEquals(
        Response.Status.BAD_REQUEST.getStatusCode(), response.statusCode(), response.body());
    assertTrue(requestsFor(glossary.getId()).isEmpty());
    assertEquals(List.of(exclusive.get(0)), tagFqns(glossary.getId()));
  }

  @Test
  void putSendingNoOwnersKeepsThemWithoutHolding(TestNamespace ns) throws Exception {
    EntityReference owner = user2().ref();
    Glossary glossary = gatedGlossaryOwnedBy(ns, ORIGINAL_DN, owner, user1().ref());
    deployHookWorkflow(
        ns, "\"owners\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));

    ObjectNode body = (ObjectNode) JsonUtils.valueToTree(putOf(glossary));
    body.putArray("owners");

    HttpResponse<String> response =
        sendAsAdmin("PUT", "/v1/glossaries", "application/json", body.toString());

    assertEquals(Response.Status.OK.getStatusCode(), response.statusCode(), response.body());
    assertTrue(requestsFor(glossary.getId()).isEmpty());
    assertEquals(List.of(owner.getId()), ids(withRelations(glossary.getId()).getOwners()));
  }

  @Test
  void putOmittingGatedReviewersIsHeld(TestNamespace ns) throws Exception {
    Glossary ungoverned = gatedGlossary(ns, ORIGINAL_DN, user1().ref());
    rawPut(putOf(ungoverned).withReviewers(null));
    assertTrue(
        withRelations(ungoverned.getId()).getReviewers().isEmpty(),
        "a PUT clears omitted reviewers");

    Glossary glossary = gatedGlossary(ns, ORIGINAL_DN, user1().ref());
    deployHookWorkflow(
        ns, "\"reviewers\"", NO_EXCLUDE, filterScopedTo(glossary.getFullyQualifiedName()));

    HttpResponse<String> response = rawPut(putOf(glossary).withReviewers(null));

    assertEquals(Response.Status.ACCEPTED.getStatusCode(), response.statusCode(), response.body());
    assertEquals(List.of(user1().id()), ids(withRelations(glossary.getId()).getReviewers()));
    assertEquals(MutationOpType.REMOVE, onlyOpOn(glossary.getId(), "reviewers").getOp());
  }

  private Glossary glossaryTagged(TestNamespace ns, TagLabel tag) {
    Glossary glossary = gatedGlossary(ns, ORIGINAL_DN, user1().ref());
    patch(
        glossary.getId(),
        "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[%s]}]"
            .formatted(tagLabelJson(tag.getTagFQN())));
    return withRelations(glossary.getId());
  }

  private static TagLabel classificationTag(String tagFqn) {
    return JsonUtils.readValue(tagLabelJson(tagFqn), TagLabel.class);
  }

  /** The glossary's create request as a PUT body, carrying its reviewer and published values. */
  private CreateGlossary putOf(Glossary glossary) {
    return new CreateGlossary()
        .withName(glossary.getName())
        .withDisplayName(glossary.getDisplayName())
        .withDescription(glossary.getDescription())
        .withReviewers(List.of(user1().ref()));
  }

  private static HttpResponse<String> rawPut(CreateGlossary create) throws Exception {
    return sendAsAdmin("PUT", "/v1/glossaries", "application/json", JsonUtils.pojoToJson(create));
  }

  private static Glossary withRelations(UUID glossaryId) {
    return SdkClients.adminClient()
        .glossaries()
        .get(glossaryId.toString(), "owners,reviewers,tags");
  }

  private static List<String> tagFqns(UUID glossaryId) {
    return listOrEmpty(withRelations(glossaryId).getTags()).stream()
        .map(TagLabel::getTagFQN)
        .toList();
  }

  private static List<UUID> ids(List<EntityReference> refs) {
    return listOrEmpty(refs).stream().map(EntityReference::getId).toList();
  }

  // A glossary PUT also restates its ontology configuration, so only the field under test is read.
  private static MutationOp onlyOpOn(UUID glossaryId, String field) {
    List<MutationOp> ops =
        onlyPendingRequest(glossaryId).getActiveRevision().getOps().stream()
            .filter(op -> field.equals(op.getField()))
            .toList();
    assertEquals(1, ops.size(), ops.toString());
    return ops.get(0);
  }

  @Test
  void test_anEditThatLeavesTheFilterIsHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "leavesFilter");
    deployEntityGate(
        admin,
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"),
        List.of(),
        NO_APPROVAL_MARKER_RULE);

    submitDescription(glossary, "Draft notes, no-approval");

    assertEquals(
        PUBLISHED_DESCRIPTION,
        admin.glossaries().get(glossary.getId().toString()).getDescription());
  }

  /** An edit of the field the filter reads that keeps the glossary excluded publishes at once. */
  @Test
  void test_anEditThatStaysOutsideTheFilterIsNotHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "staysOutsideFilter");
    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(descriptionPatch("First, no-approval")));
    deployEntityGate(
        admin,
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description"),
        List.of(),
        NO_APPROVAL_MARKER_RULE);

    patchEntityAs(user2().client(), glossary, descriptionPatch("Second, no-approval"));

    assertEquals(
        "Second, no-approval",
        admin.glossaries().get(glossary.getId().toString()).getDescription());
    assertEquals(0, changeRequestsOf(admin, glossary.getId()).size());
  }

  @Test
  void test_customPropertyChangeIsHeldForApproval(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String property = "wfGate" + UUID.randomUUID().toString().substring(0, 8);
    Type glossaryType =
        MAPPER.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/metadata/types/name/glossary?fields=customProperties",
                    null,
                    RequestOptions.builder().build()),
            Type.class);
    Type stringType =
        MAPPER.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/metadata/types/name/string",
                    null,
                    RequestOptions.builder().build()),
            Type.class);
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + glossaryType.getId(),
            new CustomProperty()
                .withName(property)
                .withDescription("Custom property gated by an approval workflow")
                .withPropertyType(stringType.getEntityReference()),
            Type.class);
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("cpGate"))
                    .withDescription("glossary")
                    .withReviewers(List.of(user1().ref())));
    deployEntityGate(
        client, "glossary", glossary.getFullyQualifiedName(), List.of("extension." + property));

    client
        .glossaries()
        .patch(
            glossary.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/extension\",\"value\":{\"%s\":\"proposed\"}}]"
                    .formatted(property)));

    awaitOpenApprovalTaskAssignedTo(client, glossary.getFullyQualifiedName(), user1().id());
    assertNull(
        client.glossaries().get(glossary.getId().toString(), "extension").getExtension(),
        "The custom property change must be held, not published");
    JsonNode request = onlyChangeRequest(client, glossary.getId());
    assertEquals("Pending", request.get("status").asText());
    assertEquals(
        "extension", request.get("activeRevision").get("ops").get(0).get("field").asText());
  }

  private static final String PORT_ADD_HELD = "an input port add the trigger includes";
  private static final String PORT_ADD_BY_A_BOT = "an input port add by a bot";
  private static final String PORT_ADD_OUTSIDE_INCLUDE =
      "an input port add outside the included fields";
  private static final String PORT_ADD_EXCLUDED = "an input port add on the excluded fields";
  private static final String PORT_ADD_FILTERED_OUT =
      "an input port add the trigger filter leaves out";

  /**
   * A data product port edit is held exactly when the trigger gates it: one row per trigger shape.
   * The held add is applied as one new version once approved; the other rows write the port at
   * once, and hold only what their trigger does gate.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        PORT_ADD_HELD,
        PORT_ADD_BY_A_BOT,
        PORT_ADD_OUTSIDE_INCLUDE,
        PORT_ADD_EXCLUDED,
        PORT_ADD_FILTERED_OUT
      })
  void test_dataProductPortAddIsHeldUntilApproved(String row, TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String tag =
        switch (row) {
          case PORT_ADD_HELD -> "portAdd";
          case PORT_ADD_BY_A_BOT -> "portBot";
          case PORT_ADD_OUTSIDE_INCLUDE -> "portInclude";
          case PORT_ADD_EXCLUDED -> "portExclude";
          case PORT_ADD_FILTERED_OUT -> "portFiltered";
          default -> throw new IllegalArgumentException("No row named " + row);
        };
    DataProduct product = reviewedDataProduct(admin, ns, tag);
    Table table = portTable(admin, ns, PORT_ADD_EXCLUDED.equals(row) ? "portExcludeIn" : tag);
    Table outputTable = null;
    OpenMetadataClient writer = admin;
    User stagingBot = null;
    String productFqn = product.getFullyQualifiedName();
    switch (row) {
      case PORT_ADD_HELD -> {
        deployEntityGate(admin, DATA_PRODUCT, productFqn, List.of(INPUT_PORTS));
        stagingBot = createBotUser(ns, "portApproval");
        createBot(ns.prefix("portApprovalBot"), stagingBot, true);
        writer = impersonationClient(generateBotToken(stagingBot), product.getUpdatedBy());
      }
      case PORT_ADD_BY_A_BOT -> {
        deployEntityGate(admin, DATA_PRODUCT, productFqn, List.of(INPUT_PORTS));
        writer = SdkClients.ingestionBotClient();
      }
      case PORT_ADD_OUTSIDE_INCLUDE -> deployEntityGate(
          admin, DATA_PRODUCT, productFqn, List.of("description"));
      case PORT_ADD_EXCLUDED -> {
        outputTable = portTable(admin, ns, "portExcludeOut");
        // An output port must be one of the data product's own assets.
        addAsAsset(admin, product, outputTable);
        deployEntityGate(admin, DATA_PRODUCT, productFqn, List.of(), List.of(INPUT_PORTS), null);
      }
      case PORT_ADD_FILTERED_OUT -> {
        patchEntityDescription(admin, product, "Experimental product, no-approval");
        deployEntityGate(
            admin, DATA_PRODUCT, productFqn, List.of(), List.of(), NO_APPROVAL_MARKER_RULE);
      }
      default -> throw new IllegalArgumentException("No row named " + row);
    }

    final long since = System.currentTimeMillis();
    BulkOperationResult written =
        writer.dataProducts().inputPorts(product.getId()).add(portsOf(table));

    boolean held = PORT_ADD_HELD.equals(row);
    assertEquals(held ? 1 : 0, written.getNumberOfRowsPendingApproval());
    assertEquals(
        held ? List.of() : List.of(table.getId().toString()), inputPortIds(admin, product));
    switch (row) {
      case PORT_ADD_HELD -> {
        final DataProduct applied = theHeldPortIsAddedOnApproval(admin, product, table, written);
        assertEquals(stagingBot.getName(), applied.getImpersonatedBy());
        assertEquals(
            new EventAuthor(product.getUpdatedBy(), stagingBot.getName()),
            ChangeEventLog.awaitUpdateAuthor(DATA_PRODUCT, product.getId(), INPUT_PORTS, since));
      }
      case PORT_ADD_OUTSIDE_INCLUDE -> {
        patchEntityDescription(admin, product, "held description");
        assertEquals(
            "Data product whose ports are gated",
            admin.dataProducts().get(product.getId().toString(), "").getDescription());
        assertEquals(List.of("description"), heldFields(onlyChangeRequest(admin, product.getId())));
      }
      case PORT_ADD_EXCLUDED -> {
        BulkOperationResult heldOutput =
            admin.dataProducts().outputPorts(product.getId()).add(portsOf(outputTable));
        assertEquals(1, heldOutput.getNumberOfRowsPendingApproval());
        assertTrue(outputPortIds(admin, product).isEmpty(), "The output port must be held");
        assertEquals(List.of(OUTPUT_PORTS), heldFields(onlyChangeRequest(admin, product.getId())));
      }
      case PORT_ADD_FILTERED_OUT -> assertEquals(
          0, changeRequestsOf(admin, product.getId()).size());
      case PORT_ADD_BY_A_BOT -> {
        // A bot's edit is written as is.
      }
      default -> throw new IllegalArgumentException("No row named " + row);
    }
  }

  private DataProduct theHeldPortIsAddedOnApproval(
      OpenMetadataClient admin, DataProduct product, Table table, BulkOperationResult held)
      throws Exception {
    assertTrue(
        held.getSuccessRequest().get(0).getMessage().startsWith("Pending approval: change request"),
        held.getSuccessRequest().get(0).getMessage());
    JsonNode request = onlyChangeRequest(admin, product.getId());
    JsonNode op = request.get("activeRevision").get("ops").get(0);
    assertEquals(INPUT_PORTS, op.get("field").asText());
    assertEquals("add", op.get("op").asText());
    assertEquals(table.getId().toString(), op.get("key").asText());

    approveAs(
        user1().client(),
        awaitOpenApprovalTaskAssignedTo(admin, product.getFullyQualifiedName(), user1().id()));

    awaitRequestStatus(request.get("id").asText(), "Applied");
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
    DataProduct applied = admin.dataProducts().get(product.getId().toString());
    assertEquals(EntityUtil.nextVersion(product.getVersion()), applied.getVersion());
    assertEquals(product.getUpdatedBy(), applied.getUpdatedBy());
    assertEquals(
        product.getDescription(),
        admin.dataProducts().getVersion(product.getId(), product.getVersion()).getDescription());
    return applied;
  }

  @Test
  void test_glossaryTermMoveIsHeldForApproval(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveHeld");
    String workflowId = deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", fixture.costs());

    assertEquals(202, response.statusCode(), response.body());
    assertFalse(MAPPER.readTree(response.body()).hasNonNull("jobId"), "A held move starts no job");
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    JsonNode request = changeRequest(requestId);
    assertEquals("Pending", request.get("status").asText());
    assertEquals(workflowId, request.get("workflowDefinitionId").asText());
    assertEquals(List.of("parent"), changedFields(request));
    assertEquals(
        fixture.moved().getFullyQualifiedName(), termById(fixture.moved()).getFullyQualifiedName());

    approve(awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName()));

    awaitRequestStatus(requestId, "Applied");
    String movedFqn =
        "%s.%s".formatted(fixture.costs().getFullyQualifiedName(), fixture.moved().getName());
    assertEquals(movedFqn, termById(fixture.moved()).getFullyQualifiedName());
    assertEquals(
        "%s.%s".formatted(movedFqn, fixture.grandchild().getName()),
        termById(fixture.grandchild()).getFullyQualifiedName());
  }

  @Test
  void test_glossaryTermMoveOutsideTheGatedFieldsRunsAsAJob(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveUngated");
    deployTermGateWorkflow(fixture.moved(), List.of("description"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", fixture.costs());

    assertEquals(202, response.statusCode(), response.body());
    assertTrue(response.headers().firstValue(PENDING_CHANGE_HEADER).isEmpty());
    assertTrue(MAPPER.readTree(response.body()).hasNonNull("jobId"));
    String movedFqn =
        "%s.%s".formatted(fixture.costs().getFullyQualifiedName(), fixture.moved().getName());
    await("move of " + fixture.moved().getName())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> assertEquals(movedFqn, termById(fixture.moved()).getFullyQualifiedName()));
    assertEquals(0, changeRequestsFor(fixture.moved().getId()).size());
  }

  // Changing the stage of a held asset is a request like any other edit: it waits for approval and
  // the review applies it, even though the workflow owns the stage.
  @Test
  void test_stageChangeOfHeldAssetWaitsForApproval(TestNamespace ns) throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "stageRequest");
    String workflowName = "stageRequest" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                hookWorkflowJson(
                    workflowName, "glossary", glossary.getFullyQualifiedName(), List.of()));
    // Setting the stage when a request is rejected makes the workflow own the glossary stage.
    ((ArrayNode) workflow.get("nodes")).add(statusNode("SetDraft", "Draft", "global"));
    ArrayNode edges = workflow.putArray("edges");
    addEdge(edges, "Start", "Approve", null);
    addEdge(edges, "Approve", "ApprovedEnd", "approve");
    addEdge(edges, "Approve", "SetDraft", "reject");
    addEdge(edges, "SetDraft", "RejectedEnd", null);
    createWorkflow(workflow, workflowName);
    EntityStatus published = glossaryById(glossary).getEntityStatus();

    String requestId =
        submit(
            glossary, "[{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\"Deprecated\"}]");

    assertEquals(
        published,
        glossaryById(glossary).getEntityStatus(),
        "The stage stays until the request is approved");
    approve(awaitRequestTask(requestId, glossary));
    awaitRequestStatus(requestId, "Applied");
    assertEquals(EntityStatus.DEPRECATED, glossaryById(glossary).getEntityStatus());
  }
}
