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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.*;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;
import static org.openmetadata.it.util.SearchDocs.tagFqns;
import static org.openmetadata.service.util.RestUtil.PENDING_CHANGE_HEADER;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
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
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.ChangeEventLog.EventAuthor;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeApplication;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeApplyService;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.util.EntityUtil;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class ChangeRequestApplyIT extends BaseWorkflowDefinitionIT {
  private Glossary gatedOn(TestNamespace ns, String include) {
    Glossary glossary = gatedGlossaryOwnedBy(ns, "dn", user2().ref(), user1().ref());
    deployHookWorkflow(ns, include, "", filterScopedTo(glossary.getFullyQualifiedName()));
    return glossary;
  }

  private ChangeRequest awaitStatus(UUID requestId, ChangeRequestStatus status) {
    Awaitility.await("change request %s reaches %s".formatted(requestId, status))
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> ChangeRequestService.get(requestId).getStatus() == status);
    return ChangeRequestService.get(requestId);
  }

  private ChangeRequest stageThenApprove(
      Glossary glossary, String opsJson, Runnable beforeApproval) {
    patchAs(user2().client(), glossary.getId(), opsJson);
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    beforeApproval.run();
    resolveAs(
        user1().client(),
        task,
        "approve",
        TaskResolutionType.Approved,
        request.getActiveRevisionNumber());
    return request;
  }

  private static String replace(String path, String value) {
    return "[{\"op\":\"replace\",\"path\":\"/%s\",\"value\":\"%s\"}]".formatted(path, value);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void publishingALegacyRequestCreditsOnlyKnownWriters(boolean replaceAll, TestNamespace ns)
      throws Exception {
    final Glossary glossary = gatedOn(ns, "\"description\"");
    final User bot = createBotUser(ns, "crlegacy");
    createBot(ns.shortPrefix("crlegacy_bot"), bot, true);
    final String requester = user2().name();
    final OpenMetadataClient writer = impersonationClient(generateBotToken(bot), requester);
    patchAs(
        writer,
        glossary.getId(),
        """
        [
          {"op":"replace","path":"/description","value":"legacy description"},
          {"op":"replace","path":"/displayName","value":"legacy display name"}
        ]
        """);
    final ChangeRequest legacy = onlyPendingRequest(glossary.getId());
    final Task priorTask = awaitRequestTask(legacy.getId().toString(), glossary);

    // Recreate a pre-upgrade request whose revision has no verified writer.
    TestSuiteBootstrap.getJdbi()
        .useTransaction(
            handle -> {
              handle.execute(
                  "UPDATE change_request SET activeInterceptKey = ? WHERE id = ?",
                  "%s:%s".formatted(glossary.getId(), requester),
                  legacy.getId().toString());
              handle.execute(
                  "UPDATE change_revision SET stagingBot = NULL WHERE id = ?",
                  legacy.getActiveRevisionId().toString());
            });

    final String patch =
        replaceAll
            ? """
              [
                {"op":"replace","path":"/description","value":"new description"},
                {"op":"replace","path":"/displayName","value":"new display name"}
              ]
              """
            : replace("description", "new description");
    patchAs(writer, glossary.getId(), patch);

    final ChangeRequest revised = onlyPendingRequest(glossary.getId());
    assertEquals(legacy.getId(), revised.getId());
    assertEquals(2, revised.getActiveRevisionNumber());
    final long since = System.currentTimeMillis();
    resolveAs(
        user1().client(),
        awaitNewOpenApprovalTask(glossary.getFullyQualifiedName(), priorTask.getId()),
        "approve",
        TaskResolutionType.Approved,
        revised.getActiveRevisionNumber());
    awaitStatus(revised.getId(), ChangeRequestStatus.APPLIED);

    final Glossary published = fetch(glossary.getId());
    final String expectedBot = replaceAll ? bot.getName() : null;
    assertEquals("new description", published.getDescription());
    assertEquals(
        replaceAll ? "new display name" : "legacy display name", published.getDisplayName());
    assertEquals(requester, published.getUpdatedBy());
    assertEquals(expectedBot, published.getImpersonatedBy());
    assertEquals(
        new EventAuthor(requester, expectedBot),
        ChangeEventLog.awaitUpdateAuthor(Entity.GLOSSARY, glossary.getId(), "description", since));
  }

  @Test
  void approvedChangeIsPublishedAsRequester(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    ChangeRequest request =
        stageThenApprove(glossary, replace("description", "approved text"), () -> {});
    awaitStatus(request.getId(), ChangeRequestStatus.APPLIED);
    ChangeApplication application =
        Entity.getCollectionDAO()
            .changeApplicationDAO()
            .listByRevision(ChangeRequestService.get(request.getId()).getActiveRevisionId())
            .getFirst();
    assertNotNull(application);
    Glossary published =
        SdkClients.adminClient()
            .glossaries()
            .getVersion(glossary.getId(), application.getResultingEntityVersion());
    assertEquals("approved text", published.getDescription());
    assertEquals(user2().name(), published.getUpdatedBy());
    assertTrue(published.getVersion() > glossary.getVersion());
    assertEquals("approved text", descriptionOf(glossary.getId()));
  }

  @Test
  void rejectedChangeIsNeverPublished(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    patchAs(user2().client(), glossary.getId(), replace("description", "rejected text"));
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    resolveAs(user1().client(), task, "reject", TaskResolutionType.Rejected, 1);
    awaitStatus(request.getId(), ChangeRequestStatus.REJECTED);
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
  }

  @Test
  void changeWhoseGatedFieldWasPublishedSinceIsSupersededAndCanBeProposedAgain(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    patchAs(user2().client(), glossary.getId(), replace("description", "stale proposal"));
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    patchAs(SdkClients.botClient(), glossary.getId(), replace("description", "newer by bot"));

    awaitStatus(request.getId(), ChangeRequestStatus.SUPERSEDED);
    assertEquals("newer by bot", descriptionOf(glossary.getId()));

    // The requester proposes the change again against the current value, as a new request.
    patchAs(user2().client(), glossary.getId(), replace("description", "rebased proposal"));
    Task next = awaitNewOpenApprovalTask(glossary.getFullyQualifiedName(), task.getId());
    ChangeRequest again = onlyPendingRequest(glossary.getId());
    assertTrue(!again.getId().equals(request.getId()));
    resolveAs(user1().client(), next, "approve", TaskResolutionType.Approved, 1);
    awaitStatus(again.getId(), ChangeRequestStatus.APPLIED);
    assertEquals("rebased proposal", descriptionOf(glossary.getId()));
  }

  @Test
  void nonGatedDriftIsDroppedAndGatedPartApplies(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    String mixed =
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"gated part\"},"
            + "{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"carried part\"}]";
    ChangeRequest request =
        stageThenApprove(
            glossary,
            mixed,
            () -> patchAs(user2().client(), glossary.getId(), replace("displayName", "newer dn")));
    awaitStatus(request.getId(), ChangeRequestStatus.APPLIED);
    assertEquals("gated part", descriptionOf(glossary.getId()));
    assertEquals("newer dn", displayNameOf(glossary.getId()));
    ChangeApplication application =
        Entity.getCollectionDAO()
            .changeApplicationDAO()
            .listByRevision(ChangeRequestService.get(request.getId()).getActiveRevisionId())
            .getFirst();
    assertEquals("displayName", application.getDroppedOps().get(0).getField());
  }

  @Test
  void unrelatedChangeSurvivesApply(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    ChangeRequest request =
        stageThenApprove(
            glossary,
            replace("description", "approved"),
            () ->
                patchAs(user2().client(), glossary.getId(), replace("displayName", "independent")));
    awaitStatus(request.getId(), ChangeRequestStatus.APPLIED);
    assertEquals("approved", descriptionOf(glossary.getId()));
    assertEquals("independent", displayNameOf(glossary.getId()));
  }

  @Test
  void ownerRenameDoesNotConflict(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"owners\"");
    User user3 = user3().user();
    String addOwner =
        "[{\"op\":\"add\",\"path\":\"/owners/-\",\"value\":{\"id\":\"%s\",\"type\":\"user\"}}]"
            .formatted(user3.getId());
    ChangeRequest request =
        stageThenApprove(
            glossary,
            addOwner,
            () ->
                SdkClients.adminClient()
                    .users()
                    .patch(
                        user3.getId().toString(),
                        org.openmetadata.schema.utils.JsonUtils.readTree(
                            "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"%s\"}]"
                                .formatted(ns.shortPrefix("renamed")))));
    awaitStatus(request.getId(), ChangeRequestStatus.APPLIED);
    assertTrue(
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "owners")
            .getOwners()
            .stream()
            .anyMatch(owner -> owner.getId().equals(user3.getId())));
  }

  @Test
  void cumulativeRevisionAppliesMergedOps(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\",\"displayName\"");
    patchAs(user2().client(), glossary.getId(), replace("description", "rev1 description"));
    Task first = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    patchAs(user2().client(), glossary.getId(), replace("displayName", "rev2 name"));
    Task second = awaitNewOpenApprovalTask(glossary.getFullyQualifiedName(), first.getId());
    ChangeRequest request = onlyPendingRequest(glossary.getId());
    resolveAs(user1().client(), second, "approve", TaskResolutionType.Approved, 2);
    awaitStatus(request.getId(), ChangeRequestStatus.APPLIED);
    assertEquals("rev1 description", descriptionOf(glossary.getId()));
    assertEquals("rev2 name", displayNameOf(glossary.getId()));
  }

  @Test
  void reapplyIsIdempotent(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    ChangeRequest request = stageThenApprove(glossary, replace("description", "once"), () -> {});
    awaitStatus(request.getId(), ChangeRequestStatus.APPLIED);
    Double version = fetch(glossary.getId()).getVersion();
    ChangeApplyService.apply(request.getId());
    assertEquals(version, fetch(glossary.getId()).getVersion());
  }

  @Test
  void reviewerSeesTheRevisionOpsInTheTaskPayload(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"description\"");
    patchAs(user2().client(), glossary.getId(), replace("description", "visible to reviewer"));
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    Awaitility.await("revision ops in task payload")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                taskPayloadJson(task.getId()).contains("proposedChanges")
                    && taskPayloadJson(task.getId()).contains("visible to reviewer"));
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
  }

  // A request records the reviewer as the editor sent it, only its id and type; the reviewer must
  // still see who is being added, not the raw reference.
  @Test
  void reviewerSeesTheNameOfAReviewerTheRequestAdds(TestNamespace ns) {
    Glossary glossary = gatedOn(ns, "\"reviewers\"");
    User added = user3().user();
    patchAs(
        user2().client(),
        glossary.getId(),
        "[{\"op\":\"add\",\"path\":\"/reviewers/-\",\"value\":{\"id\":\"%s\",\"type\":\"user\"}}]"
            .formatted(added.getId()));
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    Awaitility.await("revision ops in task payload")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> taskPayloadJson(task.getId()).contains("proposedChanges"));
    String payload = taskPayloadJson(task.getId());
    assertTrue(payload.contains(added.getFullyQualifiedName()), payload);
    assertFalse(payload.contains(added.getId().toString()), payload);
  }

  @Test
  void changeWithOnlyTheRequesterAsReviewerIsApprovedAutomatically(TestNamespace ns) {
    EntityReference user2 = user2().ref();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            SdkClients.adminClient()
                .glossaries()
                .create(
                    new org.openmetadata.schema.api.data.CreateGlossary()
                        .withName(ns.shortPrefix("selfrev"))
                        .withDescription(PUBLISHED)
                        .withOwners(java.util.List.of(user2))
                        .withReviewers(java.util.List.of(user2))));
    deployHookWorkflow(ns, "\"description\"", "", filterScopedTo(glossary.getFullyQualifiedName()));
    patchAs(user2().client(), glossary.getId(), replace("description", "self-reviewed"));
    ChangeRequest request = onlyPendingRequest(glossary.getId());

    // The requester is its only reviewer and the node sets no empty-assignee strategy, so no one
    // is left to review it and the run approves it as governance-bot.
    Awaitility.await("self-reviewed change approved automatically")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                ChangeRequestService.get(request.getId()).getStatus()
                    == ChangeRequestStatus.APPLIED);
    assertEquals("self-reviewed", descriptionOf(glossary.getId()));
  }

  private void deployDraftOnRejectWorkflow(TestNamespace ns, Glossary glossary) {
    String json =
        """
        {
          "name": "Wf%s",
          "displayName": "Draft on reject",
          "description": "Rejecting discards the request, then sets Draft and a display name.",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "Enforce",
              "entityTypes": ["glossary"],
              "events": ["Updated"],
              "exclude": [],
              "include": ["description", "displayName"],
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
            {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "SetDraft",
             "config": {"fieldName": "entityStatus", "fieldValue": "Draft"},
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}},
            {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "MarkRejected",
             "config": {"fieldName": "displayName", "fieldValue": "rejected by review"},
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"}
          ],
          "edges": [
            {"from": "Start", "to": "Approve"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "SetDraft", "condition": "reject"},
            {"from": "SetDraft", "to": "MarkRejected"},
            {"from": "MarkRejected", "to": "RejectedEnd"}
          ]
        }
        """
            .formatted(
                ns.shortPrefix("draftdiscard"), filterScopedTo(glossary.getFullyQualifiedName()));
    ns.trackRoot(
        Entity.WORKFLOW_DEFINITION,
        SdkClients.adminClient()
            .workflowDefinitions()
            .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
  }

  @Test
  void rejectSetsDraftAndDiscardsWhileWorkflowAutomationPublishes(TestNamespace ns) {
    Glossary glossary = gatedGlossaryOwnedBy(ns, "dn", user2().ref(), user1().ref());
    deployDraftOnRejectWorkflow(ns, glossary);
    patchAs(user2().client(), glossary.getId(), replace("description", "never published"));
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest request = onlyPendingRequest(glossary.getId());

    resolveAs(user1().client(), task, "reject", TaskResolutionType.Rejected, null);

    awaitStatus(request.getId(), ChangeRequestStatus.REJECTED);
    // The approval step discards the request; the steps after the reject flow run next.
    Awaitility.await("steps after the rejection ran")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> "rejected by review".equals(fetch(glossary.getId()).getDisplayName()));
    Glossary after = fetch(glossary.getId());
    assertEquals(PUBLISHED, after.getDescription());
    assertEquals(EntityStatus.DRAFT, after.getEntityStatus());
    // The workflow's own write of a gated field publishes; it is automation, not a new proposal.
    assertEquals("rejected by review", after.getDisplayName());
    assertTrue(
        requestsFor(glossary.getId()).stream()
            .noneMatch(r -> r.getStatus() == ChangeRequestStatus.PENDING));
  }

  // Accepting a held move rewrites the term's tagged assets after the review returns, as an unheld
  // move does: an update-by-query across every index can outlast the request on a large cluster.
  @Test
  void test_approvedGlossaryTermMoveRewritesTaggedAssetsInSearch(TestNamespace ns)
      throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveTagged");
    // Only an Approved term can be applied to an asset, so the term is approved before tagging.
    OpenMetadataClient admin = SdkClients.adminClient();
    approve(awaitOwnApprovalTask(admin, fixture.moved()));
    awaitGlossaryTermStatus(admin, fixture.moved(), EntityStatus.APPROVED);
    Table table = tableTaggedWith(ns, fixture.moved());
    awaitDoc(
        "table_search_index",
        table.getId(),
        doc -> tagFqns(doc).contains(fixture.moved().getFullyQualifiedName()));
    deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossaryTerm", fixture.costs());

    assertEquals(202, response.statusCode(), response.body());
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    approve(awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName()));
    awaitRequestStatus(requestId, "Applied");
    String movedFqn =
        "%s.%s".formatted(fixture.costs().getFullyQualifiedName(), fixture.moved().getName());
    JsonNode doc =
        awaitDoc("table_search_index", table.getId(), d -> tagFqns(d).contains(movedFqn));
    assertFalse(tagFqns(doc).contains(fixture.moved().getFullyQualifiedName()));
  }

  @Test
  void test_dataProductPortCannotBecomeBothKindsThroughOneRequest(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portBothKinds");
    Table table = portTable(admin, ns, "portBothKinds");
    addAsAsset(admin, product, table);
    deployEntityGate(
        admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS, OUTPUT_PORTS));

    // Neither port is published yet, so each is checked alone at submission and both are held.
    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    admin.dataProducts().outputPorts(product.getId()).add(portsOf(table));
    JsonNode request = onlyChangeRequest(admin, product.getId());
    Task task =
        awaitOpenApprovalTaskAssignedTo(admin, product.getFullyQualifiedName(), user1().id());

    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> approveAs(user1().client(), task));
    assertTrue(
        refused.getMessage().contains("cannot be both an input and an output port"),
        refused.getMessage());
    assertEquals("Pending", changeRequest(request.get("id").asText()).get("status").asText());
    assertTrue(inputPortIds(admin, product).isEmpty(), "No input port is added");
    assertTrue(
        admin.dataProducts().outputPorts(product.getId()).list().getData().isEmpty(),
        "No output port is added");
  }

  @Test
  void test_dataProductPortRemovalIsHeldAndARejectionKeepsThePort(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portRemove");
    Table table = portTable(admin, ns, "portRemove");
    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    deployEntityGate(admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS));

    BulkOperationResult held =
        admin.dataProducts().inputPorts(product.getId()).remove(portsOf(table));

    assertEquals(1, held.getNumberOfRowsPendingApproval());
    JsonNode request = onlyChangeRequest(admin, product.getId());
    assertEquals("remove", request.get("activeRevision").get("ops").get(0).get("op").asText());
    user1()
        .client()
        .tasks()
        .resolve(
            awaitOpenApprovalTaskAssignedTo(admin, product.getFullyQualifiedName(), user1().id())
                .getId()
                .toString(),
            new ResolveTask()
                .withResolutionType(TaskResolutionType.Rejected)
                .withComment("keep this port"));

    awaitRequestStatus(request.get("id").asText(), "Rejected");
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
  }

  @Test
  void test_heldDescriptionAndPortChangesApplyTogether(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portMixed");
    Table table = portTable(admin, ns, "portMixed");
    deployEntityGate(
        admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of("description", INPUT_PORTS));

    admin
        .dataProducts()
        .patch(
            product.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"held together\"}]"));
    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));

    JsonNode request = onlyChangeRequest(admin, product.getId());
    List<String> fields = new ArrayList<>();
    request.get("activeRevision").get("ops").forEach(op -> fields.add(op.get("field").asText()));
    assertEquals(List.of("description", INPUT_PORTS), fields.stream().sorted().toList());
    // The port joined the description's request as its second revision, which supersedes the first
    // and gets a review task of its own.
    approveAs(user1().client(), awaitReviewTaskOfRevision(admin, request.get("id").asText(), 2));

    awaitRequestStatus(request.get("id").asText(), "Applied");
    DataProduct applied = admin.dataProducts().get(product.getId().toString(), "");
    assertEquals("held together", applied.getDescription());
    assertEquals(List.of(table.getId().toString()), inputPortIds(admin, product));
    assertEquals(EntityUtil.nextVersion(product.getVersion()), applied.getVersion());
    assertEquals(
        List.of("description", INPUT_PORTS), changedFields(applied.getChangeDescription()));
  }

  @Test
  void test_heldPortToAnAssetDeletedBeforeApprovalIsNotAdded(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    DataProduct product = reviewedDataProduct(admin, ns, "portDeleted");
    Table table = portTable(admin, ns, "portDeleted");
    deployEntityGate(admin, DATA_PRODUCT, product.getFullyQualifiedName(), List.of(INPUT_PORTS));

    admin.dataProducts().inputPorts(product.getId()).add(portsOf(table));
    JsonNode request = onlyChangeRequest(admin, product.getId());
    Task task =
        awaitOpenApprovalTaskAssignedTo(admin, product.getFullyQualifiedName(), user1().id());
    admin
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    OpenMetadataException refused =
        assertThrows(OpenMetadataException.class, () -> approveAs(user1().client(), task));
    assertTrue(refused.getMessage().contains("no longer exists"), refused.getMessage());
    assertEquals("Pending", changeRequest(request.get("id").asText()).get("status").asText());
    assertTrue(inputPortIds(admin, product).isEmpty(), "No port to the deleted asset is added");
  }

  @Test
  void test_heldRequestWithRenameIsAppliedWholeOnApproval(TestNamespace ns) throws Exception {
    Glossary glossary = reviewedGlossary(ns, "rename");
    String renamed = ns.prefix("renamedGlossary");
    String requestId =
        submit(
            glossary,
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"renamed and described\"},"
                + "{\"op\":\"replace\",\"path\":\"/name\",\"value\":\"%s\"}]".formatted(renamed));
    assertEquals(glossary.getName(), glossaryById(glossary).getName());

    approve(awaitRequestTask(requestId, glossary));

    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals(renamed, after.getName());
    assertEquals("renamed and described", after.getDescription());
  }

  @Test
  void test_ownerApprovesAChangeThatAddsReviewersAndTheStatusStepSucceeds(TestNamespace ns)
      throws Exception {
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("addsReviewer"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withOwners(List.of(user2().ref(), user3().ref())));
    deployStatusHookWorkflow(glossary);

    // USER2 adds USER1 as a reviewer; with no reviewers yet, the other owner (USER3) reviews it.
    String requestId =
        submit(
            glossary,
            "[{\"op\":\"add\",\"path\":\"/reviewers\",\"value\":[{\"id\":\"%s\",\"type\":\"user\"}]}]"
                .formatted(user1().id()));
    Task task = awaitRequestTask(requestId, glossary);
    user3()
        .client()
        .tasks()
        .resolve(
            task.getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Approved));

    awaitRequestStatus(requestId, "Applied");
    await("glossary marked Approved after the reviewer list changed")
        .atMost(Duration.ofMinutes(1))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    EntityStatus.APPROVED,
                    SdkClients.adminClient()
                        .glossaries()
                        .get(glossary.getId().toString(), "reviewers")
                        .getEntityStatus()));
    assertEquals(
        List.of(user1().id()),
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "reviewers")
            .getReviewers()
            .stream()
            .map(EntityReference::getId)
            .toList());
  }

  @Test
  void test_partlyPublishedRequestWhoseRestAnotherChangePublishedIsApplied(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "elsewhereRest", 1, List.of("tags"));
    String requestId = submit(glossary, tagsPatch("PII.Sensitive", "PersonalData.Personal"));
    Task task = awaitRequestTask(requestId, glossary);
    resolveChanges(task, TaskResolutionType.Approved, approve("tags").withKey("PII.Sensitive"));
    await("tag PII.Sensitive of " + requestId + " published")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals("Applied", outcomeOf(requestId, "tags", "PII.Sensitive")));

    patchEntityAs(
        SdkClients.ingestionBotClient(),
        glossary,
        tagsPatch("PII.Sensitive", "PersonalData.Personal"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals("AlreadyPublished", outcomeOf(requestId, "tags", "PersonalData.Personal"));
    awaitTaskClosed(glossary, task);
  }

  @Test
  void test_rejectedGlossaryTermMoveLeavesTheTermInPlace(TestNamespace ns) throws Exception {
    MoveFixture fixture = moveFixture(ns, "moveRejected");
    Glossary target = createReviewedGlossary(ns, "moveTarget");
    deployTermGateWorkflow(fixture.moved(), List.of("parent", "glossary"));

    HttpResponse<String> response = moveTerm(fixture.moved(), "glossary", target);

    assertEquals(202, response.statusCode(), response.body());
    String requestId = response.headers().firstValue(PENDING_CHANGE_HEADER).orElseThrow();
    assertEquals(List.of("glossary", "parent"), changedFields(changeRequest(requestId)));
    user1()
        .client()
        .tasks()
        .resolve(
            awaitRequestTask(requestId, fixture.moved().getFullyQualifiedName()).getId().toString(),
            new ResolveTask().withResolutionType(TaskResolutionType.Rejected));

    awaitRequestStatus(requestId, "Rejected");
    assertEquals(
        fixture.moved().getFullyQualifiedName(), termById(fixture.moved()).getFullyQualifiedName());
    assertEquals(
        fixture.grandchild().getFullyQualifiedName(),
        termById(fixture.grandchild()).getFullyQualifiedName());
  }

  @Test
  void test_requestEveryChangeOfWhichAnotherChangePublishedIsCancelled(TestNamespace ns)
      throws Exception {
    Glossary glossary = partialDecisionGlossary(ns, "elsewhereAll", 1, List.of("tags"));
    String requestId = submit(glossary, tagsPatch("PII.Sensitive"));
    Task task = awaitRequestTask(requestId, glossary);

    patchEntityAs(SdkClients.ingestionBotClient(), glossary, tagsPatch("PII.Sensitive"));

    awaitRequestStatus(requestId, "Cancelled");
    assertTrue(
        changeRequest(requestId)
            .path("statusReason")
            .asText()
            .contains("Nothing is left to review"));
    awaitTaskClosed(glossary, task);
  }

  @Test
  void test_supersededChangeLeavesTheReviewAndTheOtherChangeIsStillApproved(TestNamespace ns)
      throws Exception {
    Glossary glossary = createReviewedGlossary(ns, "restate");
    deployEntityGate(
        SdkClients.adminClient(),
        "glossary",
        glossary.getFullyQualifiedName(),
        List.of("description", "displayName"));
    String requestId = submit(glossary, descriptionAndDisplayName("requested text", "new name"));
    Task task = awaitRequestTask(requestId, glossary);
    patchEntityAs(
        SdkClients.ingestionBotClient(), glossary, descriptionPatch("ingested description"));

    await("description of " + requestId + " superseded")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals("Superseded", outcomeOf(requestId, "description")));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    assertEquals("Pending", outcomeOf(requestId, "displayName"));
    await("comment on " + task.getId())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertTrue(taskCommentContains(task, "Still waiting for review: displayName")));
    Task same = awaitRequestTask(requestId, glossary);
    assertEquals(task.getId(), same.getId());

    approve(same);
    awaitRequestStatus(requestId, "Applied");
    Glossary after = glossaryById(glossary);
    assertEquals("ingested description", after.getDescription());
    assertEquals("new name", after.getDisplayName());
  }

  /**
   * A held change another edit publishes in the meantime leaves the request as AlreadyPublished,
   * and the rest of the request stays under review: one row per field. The tags row then shows
   * what is left on the same task and applies it on approval.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"tags", "owners"})
  void test_tagAnotherChangePublishedLeavesTheRequestAndTheRestStaysUnderReview(
      String field, TestNamespace ns) throws Exception {
    boolean tags = "tags".equals(field);
    Glossary glossary =
        partialDecisionGlossary(ns, tags ? "elsewhereTag" : "elsewhereOwner", 1, List.of(field));
    String submitted =
        tags
            ? tagsPatch("PII.Sensitive", "PersonalData.Personal")
            : ownersPatch(user2().ref(), user1().ref(), user3().ref());
    String publishedElsewhere =
        tags ? tagsPatch("PII.Sensitive") : ownersPatch(user2().ref(), user1().ref());
    String publishedKey = tags ? "PII.Sensitive" : user1().ref().getId().toString();
    String pendingKey = tags ? "PersonalData.Personal" : user3().ref().getId().toString();
    String requestId = submit(glossary, submitted);
    Task task = awaitRequestTask(requestId, glossary);

    patchEntityAs(SdkClients.ingestionBotClient(), glossary, publishedElsewhere);

    await(field + " " + publishedKey + " of " + requestId + " published elsewhere")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals("AlreadyPublished", outcomeOf(requestId, field, publishedKey)));
    assertEquals("Pending", outcomeOf(requestId, field, pendingKey));
    assertEquals("Pending", changeRequest(requestId).get("status").asText());
    if (tags) {
      theRestOfTheTagsRequestStaysOnItsTaskAndIsApplied(requestId, task, glossary);
    }
  }

  private void theRestOfTheTagsRequestStaysOnItsTaskAndIsApplied(
      String requestId, Task task, Glossary glossary) throws Exception {
    await("task " + task.getId() + " shows what is left")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              Task refreshed = SdkClients.adminClient().tasks().get(task.getId().toString(), "*");
              assertTrue(
                  refreshed.getComments().stream()
                      .anyMatch(
                          comment ->
                              comment
                                  .getMessage()
                                  .contains(
                                      "Still waiting for review: tags PersonalData.Personal")));
              JsonNode tagsDiff = proposedChanges(refreshed).path("tags");
              assertEquals(List.of("PersonalData.Personal"), texts(tagsDiff.path("added")));
            });
    assertEquals(task.getId(), awaitRequestTask(requestId, glossary).getId());

    resolveChanges(
        task, TaskResolutionType.Approved, approve("tags").withKey("PersonalData.Personal"));

    awaitRequestStatus(requestId, "Applied");
    assertEquals(
        Set.of("PII.Sensitive", "PersonalData.Personal"),
        SdkClients.adminClient()
            .glossaries()
            .get(glossary.getId().toString(), "tags")
            .getTags()
            .stream()
            .map(TagLabel::getTagFQN)
            .collect(Collectors.toSet()));
  }
}
