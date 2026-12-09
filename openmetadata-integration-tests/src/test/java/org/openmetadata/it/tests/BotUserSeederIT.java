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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.resources.bots.BotUserSeeder;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RequestEntityCache;

/**
 * Seeding a bot user on a restart. The seed carries no teams, and writing it as a whole user used to
 * remove the bot's team memberships, write a new version and reindex the bot on every start.
 */
@ExtendWith(TestNamespaceExtension.class)
public class BotUserSeederIT {

  private static final String DOMAIN = "open-metadata.org";
  private static final String SEEDED_ROLE = "DataConsumer";
  private static final String CHANGED_ROLE = "DataSteward";

  @Test
  void aRestartWithAnUnchangedSeedWritesNothing(final TestNamespace namespace) {
    String botName = botName(namespace);
    Team team = startAndJoinATeam(namespace, botName);
    User beforeRestart = readBot(botName);
    long lastEventBeforeRestart = Entity.getCollectionDAO().changeEventDAO().getLatestOffset();

    start(seed(botName, SEEDED_ROLE));

    User afterRestart = readBot(botName);
    assertEquals(beforeRestart.getVersion(), afterRestart.getVersion(), "The restart wrote");
    assertEquals(
        0, eventsFor(beforeRestart, lastEventBeforeRestart), "The restart recorded a change");
    assertTrue(isMember(afterRestart, team), "Team removed: " + afterRestart.getTeams());
  }

  @Test
  void aRestartWithAChangedSeedKeepsTheBotsTeams(final TestNamespace namespace) {
    String botName = botName(namespace);
    Team team = startAndJoinATeam(namespace, botName);
    User beforeRestart = readBot(botName);

    start(seed(botName, CHANGED_ROLE));

    User afterRestart = readBot(botName);
    assertNotEquals(beforeRestart.getVersion(), afterRestart.getVersion(), "Seed not applied");
    assertEquals(roleId(CHANGED_ROLE), onlyRoleId(afterRestart));
    assertTrue(isMember(afterRestart, team), "Team removed: " + afterRestart.getTeams());
  }

  // First start: the bot is created from its seed, then an admin adds it to a team.
  private static Team startAndJoinATeam(TestNamespace namespace, String botName) {
    start(seed(botName, SEEDED_ROLE));
    User bot = readBot(botName);
    namespace.trackRoot(Entity.USER, bot.getId());
    assertNotNull(bot.getAuthenticationMechanism(), "Setup: the bot has no token");
    TeamRepository teamRepository = (TeamRepository) Entity.getEntityRepository(Entity.TEAM);
    Team team =
        namespace.trackRoot(
            Entity.TEAM,
            teamRepository.create(
                null,
                new Team()
                    .withId(UUID.randomUUID())
                    .withName(namespace.prefix("bot-team"))
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    // The repository sorts this list in place.
                    .withUsers(new ArrayList<>(List.of(bot.getEntityReference())))
                    .withUpdatedBy("admin")
                    .withUpdatedAt(System.currentTimeMillis())));
    User member = readBot(botName);
    assertTrue(isMember(member, team), "Setup: the bot is not in the team: " + member.getTeams());
    return team;
  }

  // Each start runs in a new server, whose request cache is empty.
  private static void start(User seed) {
    RequestEntityCache.clear();
    BotUserSeeder.seed(seed, DOMAIN);
  }

  // As a json/data/botUser file declares it.
  private static User seed(String botName, String roleName) {
    return new User()
        .withName(botName)
        .withRoles(List.of(new EntityReference().withName(roleName).withType(Entity.ROLE)));
  }

  // Bot user names are stored lowercased.
  private static String botName(TestNamespace namespace) {
    return namespace.prefix("seeded-bot").toLowerCase(Locale.ROOT);
  }

  // authenticationMechanism is not an API field, so it is named directly, as UserUtil reads it.
  // Each read is a request of its own: nothing this thread cached earlier answers it.
  private static User readBot(String botName) {
    RequestEntityCache.clear();
    UserRepository userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    return userRepository.getByName(
        null, botName, new Fields(Set.of("teams", "roles", "authenticationMechanism")));
  }

  // Other tests write events concurrently, so only this bot's events count.
  private static long eventsFor(User bot, long afterOffset) {
    return Entity.getCollectionDAO().changeEventDAO().listUnprocessedEvents(afterOffset).stream()
        .map(json -> JsonUtils.readValue(json, ChangeEvent.class))
        .filter(event -> bot.getId().equals(event.getEntityId()))
        .count();
  }

  private static UUID roleId(String roleName) {
    Role role = Entity.getEntityByName(Entity.ROLE, roleName, "id", Include.NON_DELETED, true);
    return role.getId();
  }

  private static UUID onlyRoleId(User bot) {
    assertEquals(1, bot.getRoles().size(), "Roles: " + bot.getRoles());
    return bot.getRoles().get(0).getId();
  }

  private static boolean isMember(User bot, Team team) {
    return bot.getTeams() != null
        && bot.getTeams().stream().anyMatch(t -> team.getId().equals(t.getId()));
  }
}
