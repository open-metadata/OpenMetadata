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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.OwnedUser;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.tasks.TaskService;
import org.openmetadata.service.Entity;

/**
 * Runs alone because skill reviews use the seeded AIAssetApprovalWorkflow by name. Soft-deleting
 * that definition stops new submissions server-wide, so a namespaced copy cannot exercise this path.
 * See ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class AIRegistrySoftDeleteApprovalIT {
  private static final Duration TIMEOUT = Duration.ofMinutes(2);
  private static final Duration POLL = Duration.ofSeconds(1);

  @Test
  void onlyAnAssignedHumanCanPublishAfterTheRegistryWorkflowIsSoftDeleted(TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final var workflows = admin.workflowDefinitions();
    final UUID registryId = workflows.getByName("AIAssetApprovalWorkflow").getId();
    // The catalog task can appear before Flowable commits. A reviewer without ViewBasic on
    // the skill only sees the task once its review is active in Flowable.
    final var reviewer = RestrictedCallers.userDenied(ns, "reviewer", Entity.AI_SKILL, null);
    final TaskService inbox = RestrictedCallers.of(reviewer).client().tasks();
    final OwnedUser bot = createBotReviewer(ns);
    final UUID skillId = submitSkill(ns, List.of(reviewer.getEntityReference(), bot.ref()));
    final Task task = awaitOpenTask(inbox, skillId);
    assertEquals(registryId, task.getWorkflowDefinitionId());
    assertThat(task.getAssignees())
        .extracting(EntityReference::getId)
        .containsExactlyInAnyOrder(bot.id(), reviewer.getId());

    try {
      workflows.delete(registryId);
      final String taskId = task.getId().toString();
      final ResolveTask approve =
          new ResolveTask()
              .withTransitionId("approve")
              .withResolutionType(TaskResolutionType.Approved);
      final ForbiddenException denied =
          assertThrows(
              ForbiddenException.class, () -> bot.client().tasks().resolve(taskId, approve));
      assertEquals(
          "Only an assigned human reviewer may decide a skill package review", denied.getMessage());
      assertEquals(TaskEntityStatus.Open, admin.tasks().get(taskId).getStatus());

      inbox.resolve(taskId, approve);
      assertEquals(EntityStatus.APPROVED, admin.aiSkills().get(skillId).getEntityStatus());
      final AISkill published =
          admin
              .getHttpClient()
              .execute(
                  HttpMethod.GET, "/v1/aiSkills/" + skillId + "/published", null, AISkill.class);
      assertEquals(skillId, published.getId());
    } finally {
      workflows.restore(registryId);
    }
  }

  private static OwnedUser createBotReviewer(TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final String name = "reviewbot" + ns.shortPrefix();
    // Bots do not inherit team policies. DataConsumer grants ResolveTask to assignees so the
    // request reaches the workflow's human-only check.
    final var request =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.com")
            .withIsBot(true)
            .withRoles(List.of(admin.roles().getByName("DataConsumer").getId()))
            .withAuthenticationMechanism(
                new AuthenticationMechanism()
                    .withAuthType(AuthenticationMechanism.AuthType.JWT)
                    .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Seven)));
    final var user = ns.trackRoot(Entity.USER, admin.users().create(request));
    ns.trackRoot(
        Entity.BOT,
        admin.bots().create(new CreateBot().withName(ns.prefix("bot")).withBotUser(name)));
    final String token =
        admin.users().generateToken(user.getId(), JWTTokenExpiry.Seven).getJWTToken();
    final var config =
        OpenMetadataConfig.builder().serverUrl(SdkClients.baseUrl()).accessToken(token).build();
    return new OwnedUser(user, new OpenMetadataClient(config));
  }

  private static UUID submitSkill(TestNamespace ns, List<EntityReference> reviewers) {
    final var admin = SdkClients.adminClient();
    final var request =
        new CreateAISkill()
            .withName(ns.shortPrefix("skill"))
            .withInstructions("Review the documentation.")
            .withReviewers(reviewers);
    final UUID id = ns.trackRoot(Entity.AI_SKILL, admin.aiSkills().create(request)).getId();
    admin
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/aiGovernance/aiSkill/" + id + "/submitForReview",
            null,
            AISkill.class);
    return id;
  }

  private static Task awaitOpenTask(TaskService tasks, UUID skillId) {
    final var filters =
        Map.of("aboutEntityIds", skillId.toString(), "status", "Open", "fields", "assignees");
    return Awaitility.await("open skill review task for " + skillId)
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> tasks.listWithFilters(filters).getData(), matches -> !matches.isEmpty())
        .getFirst();
  }
}
