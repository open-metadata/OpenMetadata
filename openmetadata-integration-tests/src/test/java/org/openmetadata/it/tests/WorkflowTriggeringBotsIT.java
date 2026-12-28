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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ChangeRequestITSupport.PUBLISHED;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.descriptionOf;
import static org.openmetadata.it.tests.ChangeRequestITSupport.filterScopedTo;
import static org.openmetadata.it.tests.ChangeRequestITSupport.gatedGlossary;
import static org.openmetadata.it.tests.ChangeRequestITSupport.generateBotToken;
import static org.openmetadata.it.tests.ChangeRequestITSupport.listTasks;
import static org.openmetadata.it.tests.ChangeRequestITSupport.onlyPendingRequest;
import static org.openmetadata.it.tests.ChangeRequestITSupport.openTaskFilters;
import static org.openmetadata.it.tests.ChangeRequestITSupport.patchAs;
import static org.openmetadata.it.tests.ChangeRequestITSupport.requestsFor;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * A bot's change starts only the workflows that list the bot in {@code triggeringBots}, and only a
 * bot an admin created can be listed.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class WorkflowTriggeringBotsIT {

  // The test's own reviewer, who can do everything through a role of its own.
  private OwnedUser reviewer;

  @BeforeEach
  void createReviewer(TestNamespace ns) {
    reviewer = OwnedUser.createAllowAll(ns, "reviewer");
  }

  private static final AtomicInteger SEQUENCE = new AtomicInteger();
  private static final String DEFAULT_MODE = "Default";
  private static final String ENFORCE_MODE = "Enforce";
  private static final String FROM_BOT = "from bot";
  private static final String DESCRIPTION_PATCH =
      "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]".formatted(FROM_BOT);
  private static final String WORKFLOWS_PATH = "/v1/governance/workflowDefinitions";

  @Test
  void listedBotsEditIsHeldForApproval(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    TestBot bot = TestBot.create(ns, "held");
    deployWorkflow(ns, ENFORCE_MODE, glossary, List.of(bot.name()));

    patchAs(bot.client(), glossary.getId(), DESCRIPTION_PATCH);

    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    assertEquals(bot.userName(), onlyPendingRequest(glossary.getId()).getRequestedBy());
  }

  @Test
  void everyBotAWorkflowListsHasItsEditHeld(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    TestBot first = TestBot.create(ns, "mfa");
    TestBot second = TestBot.create(ns, "mfb");
    deployWorkflow(ns, ENFORCE_MODE, glossary, List.of(first.name(), second.name()));

    patchAs(first.client(), glossary.getId(), DESCRIPTION_PATCH);
    patchAs(second.client(), glossary.getId(), DESCRIPTION_PATCH);

    assertEquals(PUBLISHED, descriptionOf(glossary.getId()));
    assertEquals(
        Set.of(first.userName(), second.userName()),
        requestsFor(glossary.getId()).stream()
            .map(ChangeRequest::getRequestedBy)
            .collect(Collectors.toSet()));
  }

  @Test
  void unlistedBotsEditPublishesAsBefore(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    TestBot listed = TestBot.create(ns, "lst");
    TestBot other = TestBot.create(ns, "oth");
    deployWorkflow(ns, ENFORCE_MODE, glossary, List.of(listed.name()));

    patchAs(other.client(), glossary.getId(), DESCRIPTION_PATCH);

    assertEquals(FROM_BOT, descriptionOf(glossary.getId()));
    assertTrue(requestsFor(glossary.getId()).isEmpty());
  }

  @Test
  void listedBotsChangeStartsOnlyTheWorkflowThatListsIt(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    TestBot bot = TestBot.create(ns, "dfl");
    WorkflowDefinition listing = deployWorkflow(ns, DEFAULT_MODE, glossary, List.of(bot.name()));
    deployWorkflow(ns, DEFAULT_MODE, glossary, List.of());

    patchAs(bot.client(), glossary.getId(), DESCRIPTION_PATCH);

    String fqn = glossary.getFullyQualifiedName();
    Task task = awaitOpenApprovalTask(fqn);
    assertEquals(listing.getId(), task.getWorkflowDefinitionId());
    Awaitility.await("only the workflow that lists the bot runs")
        .during(Duration.ofSeconds(10))
        .atMost(Duration.ofSeconds(30))
        .until(() -> listTasks(openTaskFilters(fqn)).size() == 1);
  }

  @Test
  void systemBotCannotBeListed(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () -> deployWorkflow(ns, DEFAULT_MODE, glossary, List.of("ingestion-bot")));
    assertTrue(error.getMessage().contains("is a system bot"), error.getMessage());
  }

  @Test
  void applicationsBotCannotBeListed(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    String applicationBot = applicationBotName("SearchIndexingApplication");
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () -> deployWorkflow(ns, DEFAULT_MODE, glossary, List.of(applicationBot)));
    assertTrue(error.getMessage().contains("is an application's bot"), error.getMessage());
  }

  @Test
  void updateThatListsASystemBotIsRefused(TestNamespace ns) {
    Glossary glossary = gatedGlossary(ns, reviewer.ref());
    WorkflowDefinition workflow = deployWorkflow(ns, DEFAULT_MODE, glossary, List.of());
    CreateWorkflowDefinition update =
        workflowRequest(workflow.getName(), DEFAULT_MODE, glossary, List.of("governance-bot"));
    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(HttpMethod.PUT, WORKFLOWS_PATH, update, WorkflowDefinition.class));
    assertTrue(error.getMessage().contains("is a system bot"), error.getMessage());
  }

  private static String applicationBotName(String applicationName) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/apps/name/%s?fields=bot".formatted(applicationName),
            null,
            App.class)
        .getBot()
        .getName();
  }

  private static WorkflowDefinition deployWorkflow(
      TestNamespace ns, String approvalMode, Glossary glossary, List<String> triggeringBots) {
    // The workflow name becomes the BPMN process id, which must be a valid XML NCName.
    String name =
        "Wf%s".formatted(ns.shortPrefix("trigbots%d".formatted(SEQUENCE.incrementAndGet())));
    return ns.trackRoot(
        Entity.WORKFLOW_DEFINITION,
        SdkClients.adminClient()
            .workflowDefinitions()
            .create(workflowRequest(name, approvalMode, glossary, triggeringBots)));
  }

  /** Start -> Approve -> ApprovedEnd / RejectedEnd, on updates of {@code glossary} only. */
  private static CreateWorkflowDefinition workflowRequest(
      String name, String approvalMode, Glossary glossary, List<String> triggeringBots) {
    String json =
        """
        {
          "name": "%s",
          "displayName": "Triggering Bots Test Workflow",
          "description": "Reviews glossary edits, including those of the listed bots.",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "approvalMode": "%s",
              "entityTypes": ["glossary"],
              "events": ["Updated"],
              "include": ["description"],
              "filter": %s,
              "triggeringBots": %s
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
        """
            .formatted(
                name,
                approvalMode,
                filterScopedTo(Entity.GLOSSARY, glossary.getFullyQualifiedName()),
                JsonUtils.pojoToJson(triggeringBots));
    return JsonUtils.readValue(json, CreateWorkflowDefinition.class);
  }

  /** A bot an admin created, with a client that writes as it. */
  record TestBot(String name, String userName, OpenMetadataClient client) {
    static TestBot create(TestNamespace ns, String suffix) {
      // JwtFilter resolves a bot's user name from its email local-part, so the two match.
      String userName = "trigbot%s%s".formatted(suffix, ns.shortPrefix());
      User user = SdkClients.adminClient().users().create(botUserRequest(userName));
      String botName = ns.prefix("trigbot_%s".formatted(suffix));
      SdkClients.adminClient()
          .bots()
          .create(
              new CreateBot()
                  .withName(botName)
                  .withDescription("Bot whose changes a workflow lists")
                  .withBotUser(user.getName()));
      OpenMetadataConfig config =
          OpenMetadataConfig.builder()
              .serverUrl(SdkClients.baseUrl())
              .accessToken(generateBotToken(user))
              .build();
      return new TestBot(botName, user.getName(), new OpenMetadataClient(config));
    }

    // Admin, so the bot may edit any glossary without a policy set up for the test.
    private static CreateUser botUserRequest(String userName) {
      return new CreateUser()
          .withName(userName)
          .withEmail("%s@test.com".formatted(userName))
          .withDescription("Bot user for triggering-bot tests")
          .withIsBot(true)
          .withIsAdmin(true)
          .withAuthenticationMechanism(
              new AuthenticationMechanism()
                  .withAuthType(AuthenticationMechanism.AuthType.JWT)
                  .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited)));
    }
  }
}
