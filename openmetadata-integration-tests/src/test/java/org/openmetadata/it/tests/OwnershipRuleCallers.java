/*
 *  Copyright 2026 Collate.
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

import static org.openmetadata.it.tests.ChangeRequestITSupport.createBot;
import static org.openmetadata.it.tests.ChangeRequestITSupport.createBotUser;
import static org.openmetadata.it.tests.ChangeRequestITSupport.generateBotToken;

import java.util.List;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * The callers a test of an ownership rule asks with, as bearer tokens:
 *
 * <ul>
 *   <li>{@code ownerBot}: a bot whose one role allows ViewAll when {@code isOwner()}. A user also
 *       holds the organization's unconditional ViewAll through their team; a bot holds only its own
 *       roles, so this caller may view only what it owns.
 *   <li>{@code ownerUser}: a user denied ViewAll on {@code ownedOnlyTypes} they do not own, the same
 *       caller written as a deny.
 *   <li>{@code impersonator}: a bot allowed to impersonate, to ask as {@code ownerUser}.
 *   <li>{@code plainUser}: a user with no role, who views everything through the organization.
 *   <li>{@code noViewBot}: a bot that may view tables and nothing else.
 *   <li>{@code deniedUser}: a user denied ViewAll on {@code deniedTypes} whatever they own.
 *   <li>{@code teamDeniedUser}: a user denied ViewAll on {@code deniedTypes} by a condition that
 *       reads only the caller, {@code inAnyTeam('Organization')}, which holds for every user.
 * </ul>
 *
 * Entities owned by {@link #owners()} are owned by both {@code ownerBot} and {@code ownerUser}.
 */
final class OwnershipRuleCallers {
  private final User ownerBot;
  private final User ownerUser;
  private final String ownerBotToken;
  private final String ownerUserToken;
  private final String impersonatorToken;
  private final String plainUserToken;
  private final String noViewBotToken;
  private final String deniedUserToken;
  private final String teamDeniedUserToken;

  private OwnershipRuleCallers(
      TestNamespace namespace, List<String> ownedOnlyTypes, List<String> deniedTypes) {
    Role ownerView =
        role(
            namespace,
            "owner_view",
            rule(Rule.Effect.ALLOW, List.of("All"), "isOwner()", MetadataOperation.VIEW_ALL));
    Role tableView =
        role(
            namespace,
            "table_view",
            rule(Rule.Effect.ALLOW, List.of(Entity.TABLE), null, MetadataOperation.VIEW_ALL));
    Role unownedDenied =
        role(
            namespace,
            "unowned_denied",
            rule(Rule.Effect.DENY, ownedOnlyTypes, "!isOwner()", MetadataOperation.VIEW_ALL));
    Role denied =
        role(
            namespace,
            "denied",
            rule(Rule.Effect.DENY, deniedTypes, null, MetadataOperation.VIEW_ALL));
    Role teamDenied =
        role(
            namespace,
            "team_denied",
            rule(
                Rule.Effect.DENY,
                deniedTypes,
                "inAnyTeam('Organization')",
                MetadataOperation.VIEW_ALL));
    ownerBot = botWithOnly(namespace, ownerView, "own");
    ownerUser = userWith(namespace, unownedDenied, "owner");
    User impersonator = createBotUser(namespace, "imp");
    namespace.trackRoot(Entity.USER, impersonator.getId());
    createBot(namespace.prefix("imp_bot"), impersonator, true);
    ownerBotToken = bearerFor(ownerBot);
    ownerUserToken = bearerFor(ownerUser);
    impersonatorToken = "Bearer " + generateBotToken(impersonator);
    plainUserToken = bearerFor(UserTestFactory.createUser(namespace, "plain"));
    noViewBotToken = bearerFor(botWithOnly(namespace, tableView, "nov"));
    deniedUserToken = bearerFor(userWith(namespace, denied, "denied"));
    teamDeniedUserToken = bearerFor(userWith(namespace, teamDenied, "team_denied"));
  }

  static OwnershipRuleCallers create(
      TestNamespace namespace, List<String> ownedOnlyTypes, List<String> deniedTypes) {
    return new OwnershipRuleCallers(namespace, ownedOnlyTypes, deniedTypes);
  }

  List<EntityReference> owners() {
    return List.of(reference(ownerBot), reference(ownerUser));
  }

  String ownerBotToken() {
    return ownerBotToken;
  }

  String ownerUserToken() {
    return ownerUserToken;
  }

  String ownerUserName() {
    return ownerUser.getName();
  }

  String impersonatorToken() {
    return impersonatorToken;
  }

  String plainUserToken() {
    return plainUserToken;
  }

  String noViewBotToken() {
    return noViewBotToken;
  }

  String deniedUserToken() {
    return deniedUserToken;
  }

  String teamDeniedUserToken() {
    return teamDeniedUserToken;
  }

  static String callerWithFalseTeamAllow(
      TestNamespace namespace, String teamName, List<String> types, boolean hasViewBasic) {
    String name = hasViewBasic ? "basic_view" : "conditional_view";
    Rule conditional =
        rule(Rule.Effect.ALLOW, types, "inAnyTeam('" + teamName + "')", MetadataOperation.VIEW_ALL);
    Role role =
        hasViewBasic
            ? role(
                namespace,
                name,
                conditional,
                rule(Rule.Effect.ALLOW, types, null, MetadataOperation.VIEW_BASIC)
                    .withName("basic"))
            : role(namespace, name, conditional);
    return bearerFor(botWithOnly(namespace, role, name));
  }

  private static Role role(TestNamespace namespace, String name, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        namespace.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(namespace.prefix(name))
                        .withDescription("Ownership rule test policy")
                        .withRules(List.of(rules))));
    return namespace.trackRoot(
        Entity.ROLE,
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(namespace.prefix(name + "_role"))
                    .withDescription("Ownership rule test role")
                    .withPolicies(List.of(policy.getFullyQualifiedName()))));
  }

  private static Rule rule(
      Rule.Effect effect, List<String> resources, String condition, MetadataOperation operation) {
    return new Rule()
        .withName("rule")
        .withEffect(effect)
        .withResources(resources)
        .withOperations(List.of(operation))
        .withCondition(condition);
  }

  /** A bot is created with the default bot role, which views everything, so it is replaced. */
  private static User botWithOnly(TestNamespace namespace, Role role, String suffix) {
    User bot = createBotUser(namespace, suffix);
    namespace.trackRoot(Entity.USER, bot.getId());
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + bot.getId(),
            "[{\"op\":\"replace\",\"path\":\"/roles\",\"value\":[{\"id\":\""
                + role.getId()
                + "\",\"type\":\"role\"}]}]",
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
    return bot;
  }

  private static User userWith(TestNamespace namespace, Role role, String base) {
    String name = namespace.shortPrefix(base);
    return namespace.trackRoot(
        Entity.USER,
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId()))));
  }

  private static String bearerFor(User user) {
    return "Bearer "
        + JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[0], 3600);
  }

  private static EntityReference reference(User user) {
    return new EntityReference().withId(user.getId()).withType(Entity.USER);
  }
}
