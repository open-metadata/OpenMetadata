package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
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
 *
 * <p>The step runs on a scratch database holding this test's bot user and the two roles. It still
 * lists the bots through the server's bot repository, read only; the bot users of the other bots
 * are not in the scratch database, so it skips them and writes nothing for them.
 *
 * <p>Serial: that listing reads every bot on the server with all its fields, and a bot another test
 * deletes meanwhile can fail it; the step swallows the failure and restores nothing.
 */
@Tag(TestLane.SERIAL)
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

    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, "user_entity", "role_entity", "entity_relationship");
          ScratchTables.copyRows(handle, "user_entity", "id", List.of(userId));
          ScratchTables.copyRows(handle, "role_entity", "id", List.of(defaultRoleId, otherRoleId));

          replaceRoles(handle, userId, otherRoleId);
          runRestore(handle);
          assertEquals(List.of(otherRoleId), roleIds(handle, userId));

          replaceRoles(handle, userId, null);
          runRestore(handle);
          assertEquals(List.of(defaultRoleId), roleIds(handle, userId));
        });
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

  private static void runRestore(Handle handle) {
    MigrationUtil.restoreBotUserRolesIfMissing(handle, ScratchDatabase.dialect());
  }

  private static void replaceRoles(Handle handle, String userId, String roleId) {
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
  }

  private static List<String> roleIds(Handle handle, String userId) {
    return handle
        .createQuery(
            "SELECT toId FROM entity_relationship WHERE fromId = :userId"
                + " AND fromEntity = 'user' AND toEntity = 'role' ORDER BY toId")
        .bind("userId", userId)
        .mapTo(String.class)
        .list();
  }
}
