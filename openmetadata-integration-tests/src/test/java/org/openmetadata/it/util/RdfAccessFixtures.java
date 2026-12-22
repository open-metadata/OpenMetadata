/*
 *  Copyright 2021 Collate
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

package org.openmetadata.it.util;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.RdfProjectionHealth;
import org.openmetadata.service.rdf.RdfProjectionStateResolver;

/**
 * Users, bots, roles and the readiness marker an RDF integration test needs, each removed by {@link
 * #close()} in reverse order of creation.
 *
 * <p>The Data Consumer policy may ship an {@code ExecuteSparqlQuery} rule, which makes every user
 * "granted". {@link #withoutDefaultSparqlGrant} takes it out for the duration of a body, and does
 * nothing when the rule is not seeded, so a test written against it passes either way.
 */
public final class RdfAccessFixtures implements AutoCloseable {
  private static final String STATUS = AppExtension.ExtensionType.STATUS.toString();
  public static final String RDF_INDEX_APP = "RdfIndexApp";
  private static final String TEST_EMAIL_DOMAIN = "@test.openmetadata.org";
  private static final String DATA_CONSUMER_POLICY = "DataConsumerPolicy";
  private static final String DATA_CONSUMER_GRANT_RULE =
      "DataConsumerPolicy-ExecuteSparqlQuery-Rule";
  private static final long TOKEN_TTL_SECONDS = 3600;

  private final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
  private final String prefix;
  private final OpenMetadataClient admin = SdkClients.adminClient();
  private final Deque<Runnable> cleanup = new ArrayDeque<>();
  private final List<String> principals = new ArrayList<>();
  private long lastRunTimestamp;

  private enum BotAccess {
    OWN_POLICIES,
    ADMINISTRATOR,
    IMPERSONATION
  }

  public RdfAccessFixtures(final String prefix) {
    this.prefix = prefix;
  }

  /** Unique per instance, for names and IRIs that must not collide across runs. */
  public String suffix() {
    return suffix;
  }

  private static String emailOf(final String userName) {
    return userName + TEST_EMAIL_DOMAIN;
  }

  public Role allowRole(final MetadataOperation operation, final String resource) {
    return role("allow" + operation.value(), operation, resource, Rule.Effect.ALLOW);
  }

  /** A role whose single policy holds every rule in {@code rules}, which must have distinct names. */
  public Role roleWithRules(final String name, final List<Rule> rules) {
    final Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy().withName(prefix + name + "Policy" + suffix).withRules(rules));
    cleanup.push(() -> admin.policies().delete(policy.getId()));
    final Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + name + "Role" + suffix)
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    cleanup.push(() -> admin.roles().delete(role.getId()));
    return role;
  }

  public static Rule allowRule(
      final String ruleName, final MetadataOperation operation, final String resource) {
    return new Rule()
        .withName(ruleName)
        .withOperations(List.of(operation))
        .withResources(List.of(resource))
        .withEffect(Rule.Effect.ALLOW);
  }

  public Role denyRole(final MetadataOperation operation, final String resource) {
    return role("deny" + operation.value(), operation, resource, Rule.Effect.DENY, null);
  }

  public Role denyRole(
      final MetadataOperation operation, final String resource, final String condition) {
    return role("deny" + operation.value(), operation, resource, Rule.Effect.DENY, condition);
  }

  public String userToken(final String name, final List<UUID> roleIds) {
    final String userName = userName(name);
    final User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(emailOf(userName))
                    .withRoles(roleIds));
    cleanup.push(() -> admin.users().delete(user.getId()));
    principals.add(userName);
    final String email = emailOf(userName);
    return JwtAuthProvider.tokenFor(email, email, new String[] {}, TOKEN_TTL_SECONDS);
  }

  /** The login name {@link #userToken} gives the user created under {@code name}. */
  public String userName(final String name) {
    return (prefix + name + suffix).toLowerCase(Locale.ROOT);
  }

  /** The login name {@link #botToken} gives the bot user created under {@code name}. */
  public String botUserName(final String name) {
    return prefix + name + suffix;
  }

  /** A bot without an impersonation grant. */
  public String botToken(final String name, final List<UUID> roleIds) {
    return botToken(name, roleIds, BotAccess.OWN_POLICIES);
  }

  /** A bot whose account is an administrator when {@code administrator} is set. */
  public String botToken(final String name, final List<UUID> roleIds, final boolean administrator) {
    return botToken(
        name, roleIds, administrator ? BotAccess.ADMINISTRATOR : BotAccess.OWN_POLICIES);
  }

  /** A bot with the impersonation grant. */
  public String impersonatingBotToken(final String name, final List<UUID> roleIds) {
    return botToken(name, roleIds, BotAccess.IMPERSONATION);
  }

  private String botToken(final String name, final List<UUID> roleIds, final BotAccess access) {
    final String botUserName = botUserName(name);
    final User botUser =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(botUserName)
                    .withEmail(botUserName + "@test.com")
                    .withIsBot(true)
                    .withIsAdmin(access == BotAccess.ADMINISTRATOR)
                    .withRoles(roleIds)
                    .withAuthenticationMechanism(
                        new AuthenticationMechanism()
                            .withAuthType(AuthenticationMechanism.AuthType.JWT)
                            .withConfig(
                                new JWTAuthMechanism()
                                    .withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
    cleanup.push(() -> admin.users().delete(botUser.getId()));
    principals.add(botUser.getName());
    final Bot bot =
        admin
            .bots()
            .create(
                new CreateBot()
                    .withName(botUserName + "_bot")
                    .withBotUser(botUser.getName())
                    .withAllowImpersonation(
                        access == BotAccess.IMPERSONATION ? Boolean.TRUE : null));
    cleanup.push(() -> admin.bots().delete(bot.getId()));
    return admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven).getJWTToken();
  }

  /**
   * The projection state resolver reads the latest {@code RdfIndexApp} run, so a fresh success row
   * makes the shared projection read as ready regardless of what earlier classes left behind.
   * Also waits for transient live-write queue lag from concurrent RDF tests to drain so subsequent
   * SPARQL queries see {@link RdfProjectionState#READY}.
   */
  public void markProjectionReady() {
    recordProjectionRun(AppRunRecord.Status.SUCCESS);
    RdfProjectionHealth.markReady();
    Awaitility.await("RDF projection READY")
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .until(
            () -> {
              RdfProjectionHealth.markReady();
              return RdfProjectionStateResolver.resolveConfigured() == RdfProjectionState.READY;
            });
  }

  /**
   * Records an {@code RdfIndexApp} run with the given status, newer than every run this fixture
   * recorded before, so the resolver reads it as the latest: {@code RUNNING} is a rebuild in
   * progress, {@code FAILED} a degraded projection, {@code SUCCESS} a ready one.
   */
  public void recordProjectionRun(final AppRunRecord.Status status) {
    final UUID appId = UUID.randomUUID();
    lastRunTimestamp = Math.max(System.currentTimeMillis(), lastRunTimestamp + 1);
    final AppRunRecord run =
        new AppRunRecord()
            .withAppId(appId)
            .withAppName(RDF_INDEX_APP)
            .withStatus(status)
            .withTimestamp(lastRunTimestamp)
            .withStartTime(lastRunTimestamp)
            .withExtension(STATUS);
    if (status == AppRunRecord.Status.SUCCESS) {
      // A successful run stands for a rebuilt projection, which carries the current version.
      run.setSuccessContext(RdfProjectionStateResolver.successContextForProjection(null, true));
    }
    Entity.getCollectionDAO().appExtensionTimeSeriesDao().insert(JsonUtils.pojoToJson(run), STATUS);
    cleanup.push(
        () ->
            Entity.getCollectionDAO().appExtensionTimeSeriesDao().delete(appId.toString(), STATUS));
  }

  /**
   * The test class must run alone ({@code @Tag(TestLane.SERIAL)}): the policy is shared and edited
   * while {@code body} runs.
   */
  public void withoutDefaultSparqlGrant(final ThrowingRunnable body) throws Exception {
    final Optional<Rule> removed = removeDefaultGrant();
    try {
      body.run();
    } finally {
      removed.ifPresent(this::restoreDefaultGrant);
    }
  }

  @Override
  public void close() {
    while (!cleanup.isEmpty()) {
      cleanup.pop().run();
    }
  }

  private Role role(
      final String name,
      final MetadataOperation operation,
      final String resource,
      final Rule.Effect effect) {
    return role(name, operation, resource, effect, null);
  }

  private Role role(
      final String name,
      final MetadataOperation operation,
      final String resource,
      final Rule.Effect effect,
      final String condition) {
    final Rule rule =
        new Rule()
            .withName(prefix + effect.value())
            .withOperations(List.of(operation))
            .withResources(List.of(resource))
            .withEffect(effect)
            .withCondition(condition);
    return roleWithRules(name, List.of(rule));
  }

  private Optional<Rule> removeDefaultGrant() {
    final Policy policy = admin.policies().getByName(DATA_CONSUMER_POLICY, "rules");
    final Optional<Rule> grant =
        policy.getRules().stream()
            .filter(rule -> DATA_CONSUMER_GRANT_RULE.equals(rule.getName()))
            .findFirst();
    grant.ifPresent(
        rule -> {
          policy.getRules().remove(rule);
          admin.policies().update(policy.getId(), policy);
          refreshPrincipalPermissions();
        });
    return grant;
  }

  private void restoreDefaultGrant(final Rule grant) {
    final Policy current = admin.policies().getByName(DATA_CONSUMER_POLICY, "rules");
    current.getRules().add(grant);
    admin.policies().update(current.getId(), current);
    refreshPrincipalPermissions();
  }

  /**
   * Reads each created principal's effective permissions straight after a policy edit. A principal
   * authorized before the edit can keep the removed rule in its per-user policy cache
   * ({@code SubjectCache}) when its first request after the edit arrives via /mcp; this read forces
   * a fresh evaluation. A test-side workaround, not a statement about the product; see #34826.
   */
  private void refreshPrincipalPermissions() {
    for (final String principal : principals) {
      admin
          .getHttpClient()
          .executeForString(HttpMethod.GET, "/v1/permissions/rdf?user=" + principal, null);
      admin
          .getHttpClient()
          .executeForString(HttpMethod.GET, "/v1/permissions/debug/user/" + principal, null);
    }
  }

  @FunctionalInterface
  public interface ThrowingRunnable {
    void run() throws Exception;
  }
}
