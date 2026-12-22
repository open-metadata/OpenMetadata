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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ChangeRequestITSupport.createBotUser;
import static org.openmetadata.it.tests.ChangeRequestITSupport.generateBotToken;
import static org.openmetadata.it.tests.ChangeRequestITSupport.resolveAs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.AIRegistryAssetTestFactory;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * An AI skill review whose {@code AIAssetApprovalWorkflow} is soft-deleted while its task is open
 * resolves normally: the assigned-human gate stays in force, {@code reviewedSkill} is recorded, and
 * the run publishes the skill instead of dying in {@code EXCEPTION}. An assigned bot that the generic
 * assignee gate lets through is still rejected (403). Mirrors the generic guarantee
 * {@code WorkflowSuspendOpenTasksIT} proves for glossary workflows, for the AI-registry path whose
 * {@code AIAssetApprovalWorkflow.recordSkillReview} gate is the AI-skill-specific fork.
 * ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started.
 *
 * <p>Runs alone ({@link TestLane#SERIAL}): it soft-deletes the seeded {@code AIAssetApprovalWorkflow}
 * and restores it in a finally block. That server-wide mutation cannot be scoped to TestNamespace, and
 * a concurrent skill submission while the workflow is suspended would see its trigger suspended, so the
 * class holds its shard to itself while the workflow is deleted.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class AIRegistrySoftDeleteApprovalIT {
  private static final String REGISTRY_WORKFLOW = "AIAssetApprovalWorkflow";
  private static final String WORKFLOWS_PATH = "/v1/governance/workflowDefinitions";
  private static final Duration TIMEOUT = Duration.ofMinutes(3);

  @Test
  void anAssignedHumanPublishesAndAnAssignedBotIsBlockedAfterTheRegistryWorkflowIsSoftDeleted(
      TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final WorkflowDefinition registry = admin.workflowDefinitions().getByName(REGISTRY_WORKFLOW);

    // An automation bot that is among the task's assignees: the generic assignee gate lets bots
    // through, so only recordSkillReview's dedicated gate can reject it. The bot must stay rejected
    // even after the registry workflow is soft-deleted.
    final User botUser = createBotUser(ns, "skbot");
    ns.trackRoot(
        Entity.BOT,
        admin
            .bots()
            .create(new CreateBot().withName(ns.prefix("skbot")).withBotUser(botUser.getName())));
    ns.trackRoot(Entity.USER, botUser);
    final OpenMetadataClient botClient =
        new OpenMetadataClient(
            OpenMetadataConfig.builder()
                .serverUrl(SdkClients.baseUrl())
                .accessToken(generateBotToken(botUser))
                .build());

    final String name = ns.shortPrefix("softdeletedskill");
    final var request = AIRegistryAssetTestFactory.createRequest(Entity.AI_SKILL, name, ns);
    final OwnedUser reviewer = OwnedUser.createAllowAll(ns, "reviewer");
    request.put("reviewers", List.of(reviewer.ref(), botUser.getEntityReference()));
    final UUID id =
        UUID.fromString(
            admin
                .getHttpClient()
                .execute(HttpMethod.POST, "/v1/aiSkills", request, JsonNode.class)
                .path("id")
                .asText());
    ns.trackRoot(Entity.AI_SKILL, id);
    final String path = "/v1/aiSkills/" + id;
    admin
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/aiGovernance/aiSkill/" + id + "/submitForReview",
            null,
            JsonNode.class);
    final Task task = awaitOpenTask(admin, id);

    try {
      softDelete(registry);

      // The assigned bot resolves approve; recordSkillReview must reject it with 403 even though
      // the
      // registry workflow is soft-deleted. The task stays open for the human reviewer.
      final var botResolve =
          new ResolveTask()
              .withTransitionId("approve")
              .withResolutionType(TaskResolutionType.Approved);
      assertThrows(
          ForbiddenException.class,
          () -> botClient.tasks().resolve(task.getId().toString(), botResolve));
      assertEquals(TaskEntityStatus.Open, admin.tasks().get(task.getId().toString()).getStatus());

      // The assigned human reviewer's approve records reviewedSkill and publishes the skill,
      // instead
      // of stranding the run in EXCEPTION as the Include.NON_DELETED lookup did before the fix.
      resolveAs(reviewer.client(), task, "approve", TaskResolutionType.Approved, null);
      Awaitility.await("skill " + id + " published after a soft-deleted-workflow review")
          .atMost(TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () ->
                  assertEquals(
                      id.toString(),
                      admin
                          .getHttpClient()
                          .execute(HttpMethod.GET, path + "/published", null, JsonNode.class)
                          .path("id")
                          .asText()));
      assertEquals(
          "Approved",
          admin
              .getHttpClient()
              .execute(HttpMethod.GET, path, null, JsonNode.class)
              .path("entityStatus")
              .asText());
    } finally {
      restore(registry);
    }
  }

  private static Task awaitOpenTask(OpenMetadataClient admin, UUID id) {
    return Awaitility.await("open skill review task for " + id)
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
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
                    .filter(t -> t.getAbout() != null && id.equals(t.getAbout().getId()))
                    .findFirst()
                    .orElse(null),
            Objects::nonNull);
  }

  private static void softDelete(WorkflowDefinition workflow) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE, "%s/%s".formatted(WORKFLOWS_PATH, workflow.getId()), null);
  }

  private static void restore(WorkflowDefinition workflow) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "%s/restore".formatted(WORKFLOWS_PATH),
            new RestoreEntity().withId(workflow.getId()));
  }
}
