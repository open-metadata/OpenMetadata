package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.Entity;
import org.openmetadata.service.migration.utils.v1114.MigrationUtil;

/**
 * The step that restores a bot user's default role gives the role back to a bot user that holds
 * none, and leaves a bot user that holds another role as it is.
 */
// Runs the role restore step over every bot in the shared database
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class BotUserRoleRecoveryIT {
  private static final String DEFAULT_ROLE = "ApplicationBotRole";
  private static final String OTHER_ROLE = "DataConsumer";

  @Test
  void restoreGivesDefaultRoleOnlyToBotUserWithoutAnyRole(TestNamespace ns) {
    final User botUser = createBotWithUser(ns);
    final String userId = botUser.getId().toString();
    final String defaultRoleId = roleId(DEFAULT_ROLE);
    final String otherRoleId = roleId(OTHER_ROLE);

    replaceRoles(userId, otherRoleId);
    runRestore();
    assertEquals(List.of(otherRoleId), roleIds(userId));

    replaceRoles(userId, null);
    runRestore();
    assertEquals(List.of(defaultRoleId), roleIds(userId));
  }

  private static User createBotWithUser(TestNamespace ns) {
    final String name = "rolerecoverybot" + UUID.randomUUID().toString().substring(0, 8);
    final AuthenticationMechanism auth =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));
    final User user =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.com")
                    .withIsBot(true)
                    .withAuthenticationMechanism(auth));
    ns.trackRoot(Entity.USER, user.getId());
    final Bot bot =
        SdkClients.adminClient().bots().create(new CreateBot().withName(name).withBotUser(name));
    ns.trackRoot(Entity.BOT, bot.getId());
    return user;
  }

  private static String roleId(String roleName) {
    return SdkClients.adminClient().roles().getByName(roleName).getId().toString();
  }

  private static void runRestore() {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                MigrationUtil.restoreBotUserRolesIfMissing(
                    handle, TestSuiteBootstrap.getConnectionType()));
  }

  private static void replaceRoles(String userId, String roleId) {
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              handle
                  .createUpdate(
                      "DELETE FROM entity_relationship WHERE fromId = :userId"
                          + " AND fromEntity = 'user' AND toEntity = 'role'")
                  .bind("userId", userId)
                  .execute();
              if (roleId != null) {
                handle
                    .createUpdate(
                        "INSERT INTO entity_relationship"
                            + " (fromId, toId, fromEntity, toEntity, relation)"
                            + " VALUES (:userId, :roleId, 'user', 'role', 10)")
                    .bind("userId", userId)
                    .bind("roleId", roleId)
                    .execute();
              }
            });
  }

  private static List<String> roleIds(String userId) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT toId FROM entity_relationship WHERE fromId = :userId"
                            + " AND fromEntity = 'user' AND toEntity = 'role' ORDER BY toId")
                    .bind("userId", userId)
                    .mapTo(String.class)
                    .list());
  }
}
