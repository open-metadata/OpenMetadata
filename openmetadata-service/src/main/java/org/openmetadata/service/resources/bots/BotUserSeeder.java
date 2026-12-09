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

package org.openmetadata.service.resources.bots;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.util.UserUtil;

/**
 * Seeds a bot user from its {@code json/data/botUser} file on every start. The seed owns only the
 * fields {@link #applySeed} sets: a restart applies them to the stored bot, keeps everything else,
 * and writes nothing when they already hold
 * (ADR:2026-12-09-a-restart-reapplies-only-the-seed-owned-bot-user-fields).
 */
public final class BotUserSeeder {

  private BotUserSeeder() {}

  public static void seed(User botUser, String domain) {
    User stored = findStoredBotUser(botUser.getName());
    if (stored == null) {
      UserUtil.addOrUpdateBotUser(toNewBotUser(botUser, domain));
    } else {
      User reseeded = applySeed(JsonUtils.deepCopy(stored, User.class), botUser);
      if (needsWrite(stored, reseeded)) {
        UserUtil.addOrUpdateBotUser(reseeded);
      }
    }
  }

  /**
   * The bot a seed creates. Its identity and impersonation grant are set here only: a restart
   * keeps the stored values.
   */
  static User toNewBotUser(User botUser, String domain) {
    User user =
        UserUtil.user(botUser.getName(), domain, botUser.getName())
            .withAllowImpersonation(botUser.getAllowImpersonation());
    return applySeed(user, botUser);
  }

  /**
   * The fields a bot user seed owns, set on creation and re-applied on every start. displayName is
   * one of them (ADR:2026-11-12-seeded-bot-display-name-is-reapplied-on-every-start). Roles are
   * replaced only when they name different roles, so equal roles compare equal.
   */
  static User applySeed(User user, User botUser) {
    List<EntityReference> roles = seededRoles(botUser);
    user.withDisplayName(botUser.getDisplayName()).withIsBot(true).withIsAdmin(false);
    if (!roleIds(user.getRoles()).equals(roleIds(roles))) {
      user.setRoles(roles);
    }
    return user;
  }

  /** A bot with no token is written even when the seed already holds, so it gets one. */
  static boolean needsWrite(User stored, User reseeded) {
    return stored.getAuthenticationMechanism() == null || !JsonUtils.areEquals(stored, reseeded);
  }

  // Read with every field a write carries, so writing the bot back keeps all of them.
  private static User findStoredBotUser(String botName) {
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    User stored = null;
    try {
      stored =
          userRepository.getByName(
              null, botName.toLowerCase(Locale.ROOT), userRepository.getPatchFields());
    } catch (EntityNotFoundException e) {
      // First start: no stored bot yet.
    }
    return stored;
  }

  private static List<EntityReference> seededRoles(User botUser) {
    return listOrEmpty(botUser.getRoles()).stream().map(BotUserSeeder::toRoleReference).toList();
  }

  private static EntityReference toRoleReference(EntityReference roleReference) {
    Role role =
        Entity.getEntityByName(
            Entity.ROLE, roleReference.getName(), "id", Include.NON_DELETED, true);
    return role.getEntityReference();
  }

  private static Set<UUID> roleIds(List<EntityReference> roles) {
    return listOrEmpty(roles).stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
