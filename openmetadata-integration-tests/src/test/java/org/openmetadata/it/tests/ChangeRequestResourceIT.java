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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.*;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.governance.WithdrawChangeRequest;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.tasks.CreateTaskComment;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.ai.Env;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.ChangeRequestKeys;
import org.openmetadata.service.governance.workflows.WorkflowHandler;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class ChangeRequestResourceIT extends BaseWorkflowDefinitionIT {
  @Test
  void reviewerCanFindTheRegistryTaskWhileAMetadataEditIsHeld(TestNamespace ns) throws Exception {
    final var skill =
        ns.trackRoot(
            Entity.AI_SKILL,
            SdkClients.adminClient()
                .aiSkills()
                .create(
                    new CreateAISkill()
                        .withName(ns.shortPrefix("concurrentReviews"))
                        .withInstructions("Review the documentation.")
                        .withReviewers(List.of(SharedEntities.get().USER1_REF))));
    final var submission =
        sendAsAdmin(
            "POST",
            "/v1/aiGovernance/aiSkill/" + skill.getId() + "/submitForReview",
            "application/json",
            "{}");
    assertEquals(200, submission.statusCode(), submission.body());
    final Task registryReview = awaitOpenApprovalTask(skill.getFullyQualifiedName());

    deployHookWorkflowFor(
        ns,
        Entity.AI_SKILL,
        INCLUDE_DESCRIPTION,
        "",
        filterScopedTo(Entity.AI_SKILL, skill.getFullyQualifiedName()));
    final var edit =
        sendAsAdmin(
            "PATCH",
            "/v1/aiSkills/" + skill.getId(),
            "application/json-patch+json",
            """
        [{"op":"add","path":"/description","value":"Proposed metadata edit"}]
        """);
    assertEquals(202, edit.statusCode(), edit.body());
    awaitApprovalTaskCount(skill.getFullyQualifiedName(), 2);

    final var page =
        SdkClients.user1Client()
            .tasks()
            .listWithFilters(
                Map.of(
                    "aboutEntityIds",
                    skill.getId().toString(),
                    "status",
                    "Open",
                    "category",
                    "Approval",
                    "type",
                    "RequestApproval",
                    "limit",
                    "1",
                    "workflowDefinitionName",
                    "AIAssetApprovalWorkflow"));
    assertEquals(1, page.getTotal());
    assertEquals(
        List.of(registryReview.getId()), page.getData().stream().map(Task::getId).toList());
  }

  @Test
  void mcpApprovalKeepsTheConnectionMaskedFromProposalToApproval(TestNamespace ns)
      throws Exception {
    final String secret = "mcp-approval-secret";
    final McpConnectionConfig config =
        new McpConnectionConfig()
            .withUrl("https://example.com/?token=" + secret)
            .withArgs(List.of("package-name", "--token=" + secret))
            .withEnv(new Env().withAdditionalProperty("SETTING", secret))
            .withTimeout(1000);
    final McpService service =
        ns.trackRoot(
            Entity.MCP_SERVICE,
            SdkClients.adminClient()
                .getHttpClient()
                .execute(
                    HttpMethod.POST,
                    "/v1/services/mcpServices",
                    new CreateMcpService()
                        .withName(ns.prefix("mcp-approval-service"))
                        .withServiceType(CreateMcpService.McpServiceType.Mcp),
                    McpService.class));
    final McpServer server =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/mcpServers",
                new CreateMcpServer()
                    .withName(ns.prefix("mcp-approval"))
                    .withService(service.getName())
                    .withServerType(McpServerType.Database)
                    .withTransportType(McpTransportType.Stdio)
                    .withConnectionConfig(config),
                McpServer.class);
    deployWorkflowAssigning(
        ns,
        Entity.MCP_SERVER,
        "\"description\"",
        "",
        filterScopedTo(Entity.MCP_SERVER, server.getFullyQualifiedName()),
        SharedEntities.get().USER1.getEntityReference());
    final String patch =
        """
        [{"op":"add","path":"/description","value":"approved edit"},
         {"op":"replace","path":"/connectionConfig/timeout","value":4000}]
        """;
    final var preview =
        sendAsAdmin(
            "POST",
            "/v1/changeRequests/preview/mcpServer/" + server.getId(),
            "application/json-patch+json",
            patch);
    assertEquals(200, preview.statusCode());
    assertTrue(JsonUtils.readTree(preview.body()).path("requiresApproval").asBoolean());
    assertFalse(preview.body().contains(secret));
    final var staged =
        sendAsAdmin(
            "PATCH", "/v1/mcpServers/" + server.getId(), "application/json-patch+json", patch);
    assertEquals(202, staged.statusCode());
    assertFalse(staged.body().contains(secret));

    final ChangeRequest request = onlyPendingRequest(server.getId());
    for (String path :
        List.of(
            "/v1/changeRequests/" + request.getId(),
            "/v1/changeRequests/" + request.getId() + "/revisions",
            "/v1/changeRequests?entityId=" + server.getId())) {
      assertFalse(
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(HttpMethod.GET, path, null)
              .contains(secret));
    }
    // The request is staged from the saved server, whose connection is stored masked.
    // ADR:2026-12-15-an-mcp-servers-connection-is-stored-masked
    assertFalse(
        JsonUtils.pojoToJson(
                Entity.getCollectionDAO()
                    .changeRevisionDAO()
                    .findById(request.getActiveRevisionId()))
            .contains(secret));
    final Task task = awaitOpenApprovalTask(server.getFullyQualifiedName());
    assertFalse(taskPayloadJson(task.getId()).contains(secret));
    resolveAs(SdkClients.user1Client(), task, "approve", TaskResolutionType.Approved, 1);
    Awaitility.await("the MCP connection update is published")
        .atMost(Duration.ofSeconds(60))
        .until(
            () ->
                Entity.getCollectionDAO()
                        .mcpServerDAO()
                        .findEntityById(server.getId())
                        .getConnectionConfig()
                        .getTimeout()
                    == 4000);
    final McpConnectionConfig stored =
        Entity.getCollectionDAO()
            .mcpServerDAO()
            .findEntityById(server.getId())
            .getConnectionConfig();
    assertEquals(4000, stored.getTimeout());
    assertEquals(List.of(PASSWORD_MASK, PASSWORD_MASK), stored.getArgs());
    assertEquals(Map.of("SETTING", PASSWORD_MASK), stored.getEnv().getAdditionalProperties());
    assertEquals(PASSWORD_MASK, stored.getUrl());
  }

  private Glossary gated(TestNamespace ns) {
    Glossary glossary =
        gatedGlossaryOwnedBy(ns, "dn", SharedEntities.get().USER2.getEntityReference());
    deployHookWorkflow(ns, "\"description\"", "", filterScopedTo(glossary.getFullyQualifiedName()));
    return glossary;
  }

  private ChangeRequest stageAsUser2(Glossary glossary) {
    patchAs(
        SdkClients.user2Client(),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"staged\"}]");
    return onlyPendingRequest(glossary.getId());
  }

  private static int visibleCount(OpenMetadataClient client, UUID entityId) {
    String body =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/changeRequests?entityId=%s".formatted(entityId), null);
    JsonNode data = JsonUtils.readTree(body).path("data");
    return data.size();
  }

  private static ChangeRequest withdraw(OpenMetadataClient client, UUID id, int revision) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/changeRequests/%s/withdraw".formatted(id),
            new WithdrawChangeRequest().withExpectedRevision(revision),
            ChangeRequest.class);
  }

  @Test
  void anUngatedDescriptionEditIsPreviewedWithItsOpsAndNothingIsSaved(TestNamespace ns)
      throws Exception {
    Glossary glossary = gatedGlossary(ns);

    var preview =
        sendAsAdmin(
            "POST",
            "/v1/changeRequests/preview/glossary/" + glossary.getId(),
            "application/json-patch+json",
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"previewed\"}]");

    assertEquals(200, preview.statusCode());
    JsonNode body = JsonUtils.readTree(preview.body());
    assertFalse(body.path("requiresApproval").asBoolean());
    JsonNode op = body.path("ops").get(0);
    assertEquals("description", op.path("field").asText());
    assertEquals("previewed", JsonUtils.readTree(op.path("value").asText()).asText());
    assertEquals(PUBLISHED, JsonUtils.readTree(op.path("baseValue").asText()).asText());
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    assertEquals(0, visibleCount(SdkClients.adminClient(), glossary.getId()));
  }

  @Test
  void anUngatedDescriptionIsPreviewedAsThePatchSavesIt(TestNamespace ns) throws Exception {
    Glossary glossary = gatedGlossary(ns);
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/description\","
            + "\"value\":\"<a href=\\\"https://example.com\\\" target=\\\"_blank\\\">link</a>\"}]";

    var preview =
        sendAsAdmin(
            "POST",
            "/v1/changeRequests/preview/glossary/" + glossary.getId(),
            "application/json-patch+json",
            patch);
    assertEquals(200, preview.statusCode());
    String previewed =
        JsonUtils.readTree(
                JsonUtils.readTree(preview.body()).path("ops").get(0).path("value").asText())
            .asText();
    patch(glossary.getId(), patch);

    assertEquals(descriptionOf(glossary.getId()), previewed);
    assertFalse(previewed.contains("target="));
  }

  @Test
  void aDescriptionPreviewDoesNotReportATagTheTableInherits(TestNamespace ns) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    var tagged =
        sendAsAdmin(
            "PATCH",
            "/v1/databases/" + database.getId(),
            "application/json-patch+json",
            """
            [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.NonSensitive",
              "source":"Classification","labelType":"Manual","state":"Confirmed"}]}]
            """);
    assertEquals(200, tagged.statusCode());
    var read =
        sendAsAdmin("GET", "/v1/tables/" + table.getId() + "?fields=tags", "application/json", "");
    assertTrue(
        read.body().contains("\"tagFQN\":\"PII.NonSensitive\"")
            && read.body().contains("\"labelType\":\"Derived\""),
        "the table must inherit the database tag for this test to mean anything: " + read.body());

    var preview =
        sendAsAdmin(
            "POST",
            "/v1/changeRequests/preview/table/" + table.getId(),
            "application/json-patch+json",
            "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"previewed\"}]");

    assertEquals(200, preview.statusCode());
    List<String> fields = new java.util.ArrayList<>();
    JsonUtils.readTree(preview.body())
        .path("ops")
        .forEach(op -> fields.add(op.path("field").asText()));
    assertEquals(List.of("description"), fields, preview.body());
  }

  @Test
  void anUngatedEditBeyondDescriptiveMetadataIsPreviewedWithoutOps(TestNamespace ns)
      throws Exception {
    Glossary glossary = gatedGlossary(ns);

    var preview =
        sendAsAdmin(
            "POST",
            "/v1/changeRequests/preview/glossary/" + glossary.getId(),
            "application/json-patch+json",
            """
            [{"op":"replace","path":"/description","value":"previewed"},
             {"op":"add","path":"/mutuallyExclusive","value":true}]
            """);

    assertEquals(200, preview.statusCode());
    JsonNode body = JsonUtils.readTree(preview.body());
    assertFalse(body.path("requiresApproval").asBoolean());
    assertEquals(0, body.path("ops").size());
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
  }

  /**
   * A preview is refused exactly when the edit would be: a caller who cannot make the edit gets 403
   * on both. Row "ungated": the glossary holds no edits. Row "gated": its description is held, and
   * for an owner the preview then reports which edits would be held, without submitting any.
   */
  @ParameterizedTest(name = "{0} glossary")
  @ValueSource(strings = {"ungated", "gated"})
  void aPreviewIsRefusedToACallerWhoCannotMakeTheEdit(String gate, TestNamespace ns)
      throws Exception {
    SharedEntities shared = SharedEntities.get();
    boolean gated = "gated".equals(gate);
    Glossary glossary;
    String patch;
    if (gated) {
      // Owned by USER2 only, so USER3 is an ordinary non-owner here.
      glossary =
          SdkClients.adminClient()
              .glossaries()
              .create(
                  new CreateGlossary()
                      .withName(ns.prefix("previewAuth"))
                      .withDescription(PUBLISHED_DESCRIPTION)
                      .withOwners(List.of(shared.USER2_REF))
                      .withReviewers(List.of(shared.USER1_REF)));
      deployEntityGate(
          SdkClients.adminClient(),
          "glossary",
          glossary.getFullyQualifiedName(),
          List.of("description"));
      patch =
          "[{\"op\":\"add\",\"path\":\"/owners/0\",\"value\":{\"id\":\"%s\",\"type\":\"user\"}}]"
              .formatted(shared.USER1.getId());
    } else {
      glossary = gatedGlossary(ns);
      patch = "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"previewed\"}]";
    }
    String email = shared.USER3.getEmail();
    String consumer = JwtAuthProvider.tokenFor(email, email, new String[] {}, 600);

    var save =
        sendWithToken(
            consumer,
            "PATCH",
            "/v1/glossaries/" + glossary.getId(),
            "application/json-patch+json",
            patch);
    var preview =
        sendWithToken(
            consumer,
            "POST",
            "/v1/changeRequests/preview/glossary/" + glossary.getId(),
            "application/json-patch+json",
            patch);

    assertEquals(403, save.statusCode(), "the caller must lack the edit for this test to mean it");
    assertEquals(403, preview.statusCode(), preview.body());
    if (gated) {
      JsonNode allowed = preview(SdkClients.user2Client(), glossary, patch);
      assertFalse(allowed.get("requiresApproval").asBoolean(), "owners are not gated here");
      JsonNode held = preview(SdkClients.user2Client(), glossary, descriptionPatch("gated"));
      assertTrue(held.get("requiresApproval").asBoolean(), "description is gated here");
      assertEquals(0, changeRequestsOn(glossary).size(), "a preview never submits");
    }
  }

  @Test
  void ungatedTagOwnerAndColumnEditsArePreviewedAsThePatchSavesThem(TestNamespace ns)
      throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String owner = SharedEntities.get().USER1.getId().toString();

    JsonNode tags =
        previewThenSave(
            table,
            "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":[{\"tagFQN\":\"PII.Sensitive\","
                + "\"source\":\"Classification\",\"labelType\":\"Manual\",\"state\":\"Confirmed\"}]}]");
    assertEquals(
        identities(savedTable(table).path("tags"), "tagFQN"),
        previewedIdentities(tags, "tagFQN"),
        tags.toString());

    JsonNode owners =
        previewThenSave(
            table,
            "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\""
                + owner
                + "\",\"type\":\"user\"}]}]");
    assertEquals(
        identities(savedTable(table).path("owners"), "id"),
        previewedIdentities(owners, "id"),
        owners.toString());

    JsonNode column =
        previewThenSave(
            table, "[{\"op\":\"add\",\"path\":\"/columns/0/description\",\"value\":\"the key\"}]");
    assertEquals(
        savedTable(table).path("columns").get(0).path("description").asText(),
        previewedValue(column).get(0).path("description").asText(),
        column.toString());
  }

  /** Previews {@code patch} on the table, saves it, and returns the preview. */
  private static JsonNode previewThenSave(Table table, String patch) throws Exception {
    var preview =
        sendAsAdmin(
            "POST",
            "/v1/changeRequests/preview/table/" + table.getId(),
            "application/json-patch+json",
            patch);
    assertEquals(200, preview.statusCode(), preview.body());
    JsonNode body = JsonUtils.readTree(preview.body());
    assertEquals(1, body.path("ops").size(), preview.body());
    var saved =
        sendAsAdmin("PATCH", "/v1/tables/" + table.getId(), "application/json-patch+json", patch);
    assertEquals(200, saved.statusCode(), saved.body());
    return body;
  }

  private static JsonNode previewedValue(JsonNode preview) {
    return JsonUtils.readTree(preview.path("ops").get(0).path("value").asText());
  }

  private static JsonNode savedTable(Table table) throws Exception {
    return JsonUtils.readTree(
        sendAsAdmin(
                "GET",
                "/v1/tables/" + table.getId() + "?fields=tags,owners,columns",
                "application/json",
                "")
            .body());
  }

  /** The list a preview's op leaves: the keys it adds, or the elements it sets. */
  private static Set<String> previewedIdentities(JsonNode preview, String identity) {
    JsonNode op = preview.path("ops").get(0);
    return "add".equals(op.path("op").asText())
        ? Set.of(op.path("key").asText())
        : identities(previewedValue(preview), identity);
  }

  private static Set<String> identities(JsonNode list, String identity) {
    Set<String> values = new java.util.TreeSet<>();
    list.forEach(element -> values.add(element.path(identity).asText()));
    return values;
  }

  @Test
  void requesterAndReviewerSeeTheRequestButOthersDoNot(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary);
    assertEquals(1, visibleCount(SdkClients.user2Client(), glossary.getId()));
    assertEquals(1, visibleCount(SdkClients.user1Client(), glossary.getId()));
    assertEquals(0, visibleCount(SdkClients.user3Client(), glossary.getId()));
  }

  @Test
  void anAssigneeOfTheReviewTaskSeesTheRequestButOthersDoNot(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, "dn");
    String fqn = glossary.getFullyQualifiedName();
    User assignee = SharedEntities.get().USER3;
    deployWorkflowAssigning(
        ns,
        Entity.GLOSSARY,
        "\"description\"",
        "",
        filterScopedTo(fqn),
        assignee.getEntityReference());
    patchDescription(glossary.getId(), "staged");
    UUID requestId = onlyPendingRequest(glossary.getId()).getId();
    Task task = awaitOpenApprovalTask(fqn);
    assertEquals(Set.of(assignee.getName()), taskAssigneeNames(fqn, task.getId()));

    assertEquals(requestId, getAs(SdkClients.user3Client(), requestId).getId());
    assertEquals(1, visibleCount(SdkClients.user3Client(), glossary.getId()));
    assertThrows(ForbiddenException.class, () -> getAs(SdkClients.user2Client(), requestId));
    assertEquals(0, visibleCount(SdkClients.user2Client(), glossary.getId()));
  }

  @Test
  void theReviewTaskCarriesTheRequestFieldsOnlyForThoseWhoMayViewTheRequest(TestNamespace ns) {
    Glossary glossary = gated(ns);
    String fqn = glossary.getFullyQualifiedName();
    String staged = ns.prefix("staged-description");
    patchAs(
        SdkClients.user2Client(),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(staged));
    UUID requestId = onlyPendingRequest(glossary.getId()).getId();
    Task task = awaitOpenApprovalTask(fqn);

    for (OpenMetadataClient client :
        List.of(SdkClients.adminClient(), SdkClients.user2Client(), SdkClients.user1Client())) {
      assertTrue(taskJsonAs(client, task.getId()).contains(staged));
      assertTrue(openEntityTasksJsonAs(client, fqn).contains(staged));
    }
    String single = taskJsonAs(SdkClients.user3Client(), task.getId());
    String listed = openEntityTasksJsonAs(SdkClients.user3Client(), fqn);
    // A comment's response carries the whole task, so commenting is refused rather than redacted.
    assertThrows(
        ForbiddenException.class,
        () ->
            SdkClients.user3Client()
                .tasks()
                .addComment(task.getId().toString(), "Looks fine to me"));
    assertTrue(listed.contains(task.getId().toString()));
    for (String body : List.of(single, listed)) {
      assertFalse(body.contains(staged));
      assertFalse(body.contains(requestId.toString()));
    }
  }

  @Test
  void anAssigneeOfTheReviewTaskReadsItsRequestFieldsButOthersDoNot(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, "dn");
    String fqn = glossary.getFullyQualifiedName();
    deployWorkflowAssigning(
        ns,
        Entity.GLOSSARY,
        "\"description\"",
        "",
        filterScopedTo(fqn),
        SharedEntities.get().USER3.getEntityReference());
    String staged = ns.prefix("staged-description");
    patchDescription(glossary.getId(), staged);
    onlyPendingRequest(glossary.getId());
    Task task = awaitOpenApprovalTask(fqn);

    assertTrue(taskJsonAs(SdkClients.user3Client(), task.getId()).contains(staged));
    assertTrue(openEntityTasksJsonAs(SdkClients.user3Client(), fqn).contains(staged));
    assertFalse(taskJsonAs(SdkClients.user2Client(), task.getId()).contains(staged));
    assertFalse(openEntityTasksJsonAs(SdkClients.user2Client(), fqn).contains(staged));
  }

  @Test
  void theDomainTaskListCarriesTheRequestFieldsOnlyForThoseWhoMayViewTheRequest(TestNamespace ns) {
    String domainFqn = SharedEntities.get().DOMAIN.getFullyQualifiedName();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            SdkClients.adminClient()
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("domainGlossary"))
                        .withDescription("Glossary in a domain")
                        .withOwners(List.of(SharedEntities.get().USER2.getEntityReference()))
                        .withReviewers(List.of(SharedEntities.get().USER1.getEntityReference()))
                        .withDomains(List.of(domainFqn))));
    deployHookWorkflow(ns, "\"description\"", "", filterScopedTo(glossary.getFullyQualifiedName()));
    String staged = ns.prefix("staged-description");
    patchAs(
        SdkClients.user2Client(),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(staged));
    onlyPendingRequest(glossary.getId());
    awaitOpenApprovalTask(glossary.getFullyQualifiedName());

    assertTrue(domainTasksJsonAs(SdkClients.adminClient(), domainFqn).contains(staged));
    assertFalse(domainTasksJsonAs(SdkClients.user3Client(), domainFqn).contains(staged));
  }

  private static String domainTasksJsonAs(OpenMetadataClient client, String domainFqn) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/domains/%s/tasks?limit=100".formatted(domainFqn),
            null,
            RequestOptions.builder().build());
  }

  private static String taskJsonAs(OpenMetadataClient client, UUID taskId) {
    return JsonUtils.pojoToJson(client.tasks().get(taskId.toString()));
  }

  private static String openEntityTasksJsonAs(OpenMetadataClient client, String entityFqn) {
    return JsonUtils.pojoToJson(
        client
            .tasks()
            .listWithFilters(
                Map.of("aboutEntity", entityFqn, "statusGroup", "open", "limit", "100"))
            .getData());
  }

  private static ChangeRequest getAs(OpenMetadataClient client, UUID id) {
    return client
        .getHttpClient()
        .execute(HttpMethod.GET, "/v1/changeRequests/%s".formatted(id), null, ChangeRequest.class);
  }

  @Test
  void requesterWithdrawsAndTheReviewTaskCloses(TestNamespace ns) {
    Glossary glossary = gated(ns);
    ChangeRequest request = stageAsUser2(glossary);
    Task task = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    ChangeRequest withdrawn = withdraw(SdkClients.user2Client(), request.getId(), 1);
    assertEquals(ChangeRequestStatus.WITHDRAWN, withdrawn.getStatus());
    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    Awaitility.await("withdrawn request's task closed")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(
            () ->
                SdkClients.adminClient().tasks().get(task.getId().toString()).getStatus()
                    != TaskEntityStatus.Open);
    WorkflowInstance run = awaitWorkflowInstanceOf(task, WorkflowInstance.WorkflowStatus.CANCELLED);
    assertEquals("Withdrawn by the requester", run.getVariables().get("terminationReason"));
  }

  @Test
  void aSuspendedHookWorkflowNeitherHoldsNorBlocksAnother(TestNamespace ns) {
    Glossary glossary = gated(ns);
    WorkflowDefinition suspended =
        deployWorkflow(
            ns,
            Entity.GLOSSARY,
            "\"description\"",
            "",
            filterScopedTo(glossary.getFullyQualifiedName()));
    suspendWorkflow(suspended);

    ChangeRequest request = stageAsUser2(glossary);
    assertNotEquals(suspended.getId(), request.getWorkflowDefinitionId());
    awaitOpenApprovalTask(glossary.getFullyQualifiedName());
  }

  // A request admitted while its workflow was active can be delivered after a suspend: a delayed
  // first attempt or a retry. The trigger stays active while suspended, so delivery must still find
  // no workflow to take it and fail, which keeps the request queued for the resume to redeliver.
  @Test
  void aChangeRequestSignalFindsNoListenerWhileItsWorkflowIsSuspended(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns);
    WorkflowDefinition workflow =
        deployWorkflow(
            ns,
            Entity.GLOSSARY,
            "\"description\"",
            "",
            filterScopedTo(glossary.getFullyQualifiedName()));
    String signal = ChangeRequestKeys.submittedSignalId(workflow.getName(), Entity.GLOSSARY);
    assertTrue(
        WorkflowHandler.getInstance()
                .getRuntimeService()
                .createEventSubscriptionQuery()
                .eventType("signal")
                .eventName(signal)
                .count()
            > 0,
        "the workflow listens for " + signal);

    suspendWorkflow(workflow);

    assertThrows(
        IllegalStateException.class,
        () -> WorkflowHandler.getInstance().triggerWithRequiredSignal(signal, Map.of()));
  }

  @Test
  void aNewRevisionSupersedesTheEarlierRun(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary);
    Task first = awaitOpenApprovalTask(glossary.getFullyQualifiedName());
    patchAs(
        SdkClients.user2Client(),
        glossary.getId(),
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"revised\"}]");
    WorkflowInstance run =
        awaitWorkflowInstanceOf(first, WorkflowInstance.WorkflowStatus.SUPERSEDED);
    assertEquals("Superseded by revision 2", run.getVariables().get("terminationReason"));
  }

  @Test
  void onlyTheRequesterCanWithdraw(TestNamespace ns) {
    Glossary glossary = gated(ns);
    ChangeRequest request = stageAsUser2(glossary);
    assertThrows(
        ForbiddenException.class, () -> withdraw(SdkClients.user1Client(), request.getId(), 1));
  }

  @Test
  void withdrawingAMovedRevisionConflicts(TestNamespace ns) {
    Glossary glossary = gated(ns);
    ChangeRequest request = stageAsUser2(glossary);
    assertThrows(
        ConflictException.class, () -> withdraw(SdkClients.user2Client(), request.getId(), 2));
  }

  @Test
  void listingNeedsAFilter() {
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/changeRequests", null));
  }

  @Test
  void statusGroupOpenReturnsOnlyOpenRequests(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary);
    UUID entityId = glossary.getId();

    // The staged edit is Pending; the open group returns it.
    assertEquals(1, visibleCount(SdkClients.adminClient(), entityId, "open"));
    // No status group returns the same pending request (legacy all-statuses listing).
    assertEquals(1, visibleCount(SdkClients.adminClient(), entityId));
  }

  @Test
  void unknownStatusGroupReturnsBadRequest() {
    // An unknown group -> 400 (no silent empty page).
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/changeRequests?entityId=%s&statusGroup=Nope".formatted(UUID.randomUUID()),
                    null));
  }

  @Test
  void openGroupCombinedWithRequestedByIsRejected() {
    // The open group is the per-asset listing; combining it with requestedBy is a 400 so a caller
    // learns the filter was not silently ignored.
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/changeRequests?requestedBy=foo&statusGroup=open", null));
  }

  // Regression for the reported bug, and end-to-end coverage of the visibility check the reported
  // bug hid open requests behind. An asset with 50+ closed change requests and one open request
  // must still surface the open one when the client asks for the open group (as the asset-page
  // indicator does), even though the unfiltered page is full of closed rows. Run as the non-admin
  // author (user2) and a non-privileged viewer (user3) so the per-caller visibility filter, not
  // only the admin path, is exercised.
  @Test
  void openRequestRemainsVisibleBesideFiftyClosed(TestNamespace ns) {
    Glossary glossary = gated(ns);
    stageAsUser2(glossary);
    UUID entityId = glossary.getId();

    // Plant 50 closed rows newer than the pending one, as update() does on every decision.
    long base = System.currentTimeMillis();
    for (int i = 0; i < 50; i++) {
      ChangeRequest closed =
          new ChangeRequest()
              .withId(UUID.randomUUID())
              .withEntityType(Entity.GLOSSARY)
              .withEntityId(entityId)
              .withEntityFullyQualifiedName(glossary.getFullyQualifiedName())
              .withRequestedBy("closer" + i)
              .withOrigin(
                  org.openmetadata.schema.governance.changeRequest.ChangeRequestOrigin.INTERCEPTED)
              .withWorkflowDefinitionId(UUID.randomUUID())
              .withStatus(ChangeRequestStatus.APPLIED)
              .withActiveRevisionId(UUID.randomUUID())
              .withActiveRevisionNumber(1)
              .withCreatedAt(base + 10_000L + i)
              .withUpdatedAt(base + 10_000L + i);
      Entity.getCollectionDAO().changeRequestDAO().insert(closed);
    }

    // The open-group list still returns the one open request, beside the wall of closed rows.
    assertEquals(
        1,
        visibleCount(SdkClients.adminClient(), entityId, "open"),
        "the open request must surface beside 50 closed rows");
    // The author (user2, also the owner here) sees their own open request over the open group.
    assertEquals(
        1,
        visibleCount(SdkClients.user2Client(), entityId, "open"),
        "the author sees their own open request");
    // A non-privileged viewer (user3, no request of its own, not owner or reviewer) sees nothing
    // over the open group: the visibility filter, applied over the whole open set, keeps other
    // users' requests hidden.
    assertEquals(
        0,
        visibleCount(SdkClients.user3Client(), entityId, "open"),
        "a non-privileged viewer sees no open requests");
    // The legacy unfiltered page is full of closed rows, so the open request is hidden without the
    // open group — the pre-fix behavior the indicator suffered from.
    assertEquals(
        50,
        visibleCount(SdkClients.adminClient(), entityId),
        "the unfiltered page is the 50 newest (all closed)");
  }

  // A plain author (a data steward, not owner, reviewer or task assignee) sees only their own open
  // request, even when another user's open request on the asset is newer and the requested page
  // holds one row: the open group is read whole before the visibility check.
  @Test
  void plainAuthorSeesOwnOpenRequestBesideNewerOthers(TestNamespace ns) {
    Glossary glossary = gated(ns);
    UUID entityId = glossary.getId();
    OpenMetadataClient author = steward(ns, "author");
    patchAs(author, entityId, describe("from author"));
    UUID authorRequest = onlyPendingRequest(entityId).getId();
    patchAs(steward(ns, "other"), entityId, describe("from other"));

    assertEquals(
        List.of(authorRequest),
        openIds(author, entityId, 1),
        "the author sees exactly their own open request");
    assertEquals(2, openIds(SdkClients.user2Client(), entityId, 1).size(), "the owner sees both");
  }

  private static OpenMetadataClient steward(TestNamespace ns, String base) {
    String userName = ns.shortPrefix(base);
    String email = "%s@test.om.org".formatted(userName);
    Role dataSteward = SdkClients.adminClient().roles().getByName("DataSteward");
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(userName)
                .withEmail(email)
                .withRoles(List.of(dataSteward.getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static String describe(String description) {
    return "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]"
        .formatted(description);
  }

  private static List<UUID> openIds(OpenMetadataClient client, UUID entityId, int limit) {
    String body =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeRequests?entityId=%s&statusGroup=open&limit=%d"
                    .formatted(entityId, limit),
                null);
    List<UUID> ids = new ArrayList<>();
    JsonUtils.readTree(body)
        .path("data")
        .forEach(request -> ids.add(UUID.fromString(request.path("id").asText())));
    return ids;
  }

  private static int visibleCount(OpenMetadataClient client, UUID entityId, String statusGroup) {
    String body =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeRequests?entityId=%s&statusGroup=%s".formatted(entityId, statusGroup),
                null);
    JsonNode data = JsonUtils.readTree(body).path("data");
    return data.size();
  }

  @Test
  void enforcedEntityTypesListAnEnforceWorkflowWhileSuspendedUntilItIsDeleted(TestNamespace ns) {
    // The filter excludes every stored procedure, so no concurrent test's edit is held.
    String holdsNothing = JsonUtils.pojoToJson(Map.of(Entity.STORED_PROCEDURE, "{\"==\":[1,1]}"));
    WorkflowDefinition workflow =
        deployWorkflow(ns, Entity.STORED_PROCEDURE, INCLUDE_DESCRIPTION, "", holdsNothing);

    assertTrue(enforcedEntityTypes(SdkClients.user2Client()).contains(Entity.STORED_PROCEDURE));

    // A suspended workflow's requests stay open until it resumes, so its type stays listed.
    suspendWorkflow(workflow);
    assertTrue(enforcedEntityTypes(SdkClients.user2Client()).contains(Entity.STORED_PROCEDURE));

    SdkClients.adminClient().workflowDefinitions().delete(workflow.getId().toString());
    assertFalse(enforcedEntityTypes(SdkClients.user2Client()).contains(Entity.STORED_PROCEDURE));
  }

  private static List<String> enforcedEntityTypes(OpenMetadataClient client) {
    String body =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/metadata/types/workflows/approvalEnforcedEntityTypes", null);
    return List.of(JsonUtils.readValue(body, String[].class));
  }

  @Test
  void test_changeRequestHistoryListsRevisionsDecisionsAndEvents(TestNamespace ns)
      throws Exception {
    Glossary glossary = reviewedGlossary(ns, "history");
    String requestId = submitDescription(glossary, "first draft");
    awaitRequestTask(requestId, glossary);
    assertEquals(requestId, submitDescription(glossary, "second draft"));
    await("revision 2 of " + requestId)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertEquals(2, changeRequest(requestId).get("activeRevisionNumber").asInt()));
    approve(awaitRequestTask(requestId, glossary));
    awaitRequestStatus(requestId, "Applied");

    JsonNode revisions = requestHistory(requestId, "revisions");
    assertEquals(2, revisions.size());
    assertEquals("Superseded", revisions.get(0).get("status").asText());
    assertEquals(2, revisions.get(1).get("revisionNumber").asInt());

    JsonNode decisions = requestHistory(requestId, "decisions");
    assertEquals(1, decisions.size());
    assertEquals("Approve", decisions.get(0).get("decision").asText());
    assertEquals(SharedEntities.get().USER1.getName(), decisions.get(0).get("decidedBy").asText());

    JsonNode events = requestHistory(requestId, "events");
    assertEquals(List.of("Submitted", "Revised", "Approved", "Applied"), eventTypes(events));
    for (int i = 0; i < events.size(); i++) {
      assertEquals(i + 1, events.get(i).get("sequence").asInt());
    }
    assertEquals("Applied", events.get(events.size() - 1).get("toStatus").asText());
  }

  @Test
  void test_previewReportsWhetherAnEditWouldBeHeld(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = createReviewedGlossary(ns, "preview");
    String workflowId =
        deployEntityGate(
            client, "glossary", glossary.getFullyQualifiedName(), List.of("description"));

    JsonNode held = preview(SdkClients.user2Client(), glossary, descriptionPatch("previewed"));
    assertTrue(held.get("requiresApproval").asBoolean());
    assertEquals(workflowId, held.get("workflowDefinitionId").asText());
    assertEquals("description", held.get("ops").get(0).get("field").asText());

    JsonNode published =
        preview(
            SdkClients.user2Client(),
            glossary,
            "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"previewed\"}]");
    assertFalse(published.get("requiresApproval").asBoolean());
    assertFalse(
        preview(SdkClients.ingestionBotClient(), glossary, descriptionPatch("by bot"))
            .get("requiresApproval")
            .asBoolean());

    assertEquals(PUBLISHED_DESCRIPTION, currentDescriptionOf(glossary));
    assertEquals(0, changeRequestsOn(glossary).size(), "A preview must not submit anything");
  }

  @Test
  void test_taskReadsShowAPendingValueOnlyToWhoMaySeeItsChangeRequest(TestNamespace ns)
      throws Exception {
    SharedEntities shared = SharedEntities.get();
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("taskReadVisibility"))
                    .withDescription(PUBLISHED_DESCRIPTION)
                    .withReviewers(List.of(shared.USER1_REF)));
    deployDescriptionGate(glossary, 1, true);
    Task task = awaitRequestTask(submitDescription(glossary, "held proposal"), glossary);
    String taskPath = "/v1/tasks/" + task.getId();
    String entityTasksPath =
        "/v1/tasks?statusGroup=open&limit=100&aboutEntity="
            + URLEncoder.encode(glossary.getFullyQualifiedName(), StandardCharsets.UTF_8);

    // USER3 neither made the edit nor owns, reviews or may resolve its task: it sees the task, as
    // every viewer of the glossary does, but not the proposed value.
    OpenMetadataClient reader = SdkClients.user3Client();
    String readerTask = reader.getHttpClient().executeForString(HttpMethod.GET, taskPath, null);
    assertTrue(readerTask.contains(task.getId().toString()));
    assertFalse(readerTask.contains("held proposal"));
    String readerList =
        reader.getHttpClient().executeForString(HttpMethod.GET, entityTasksPath, null);
    assertTrue(readerList.contains(task.getId().toString()));
    assertFalse(readerList.contains("held proposal"));
    String countPath =
        "/v1/tasks/count?aboutEntity="
            + URLEncoder.encode(glossary.getFullyQualifiedName(), StandardCharsets.UTF_8);
    assertEquals(1, openTaskCount(reader, countPath));
    OpenMetadataException commentRefused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                reader
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.POST,
                        taskPath + "/comments",
                        new CreateTaskComment().withMessage("a comment")));
    assertEquals(403, commentRefused.getStatusCode(), commentRefused.getMessage());
    OpenMetadataException versionsRefused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                reader
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, taskPath + "/versions", null));
    assertEquals(403, versionsRefused.getStatusCode(), versionsRefused.getMessage());

    // The requester and the reviewer the task is assigned to read the proposed value.
    for (OpenMetadataClient allowed : List.of(SdkClients.user2Client(), SdkClients.user1Client())) {
      assertTrue(
          allowed
              .getHttpClient()
              .executeForString(HttpMethod.GET, taskPath, null)
              .contains("held proposal"));
      assertTrue(
          allowed
              .getHttpClient()
              .executeForString(HttpMethod.GET, entityTasksPath, null)
              .contains("held proposal"));
      assertEquals(1, openTaskCount(allowed, countPath));
      assertTrue(
          allowed
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST,
                  taskPath + "/comments",
                  new CreateTaskComment().withMessage("a comment"))
              .contains("held proposal"));
    }

    // A revision closes the first review task and unlinks it from the request; its value still
    // reaches only those who may read the request.
    Task revised = awaitRequestTask(submitDescription(glossary, "revised proposal"), glossary);
    assertNotEquals(task.getId(), revised.getId());
    assertFalse(
        reader
            .getHttpClient()
            .executeForString(HttpMethod.GET, taskPath, null)
            .contains("held proposal"));
    assertTrue(
        SdkClients.user2Client()
            .getHttpClient()
            .executeForString(HttpMethod.GET, taskPath, null)
            .contains("held proposal"));
  }
}
