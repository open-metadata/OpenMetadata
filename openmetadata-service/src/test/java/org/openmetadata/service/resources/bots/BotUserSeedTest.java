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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class BotUserSeedTest {
  private static final String DOMAIN = "open-metadata.org";
  private static final String SEEDED_ROLE = "IngestionBotRole";
  private static final String OTHER_ROLE = "DataConsumer";
  private static final Map<String, Role> ROLES =
      Map.of(SEEDED_ROLE, role(SEEDED_ROLE), OTHER_ROLE, role(OTHER_ROLE));

  private MockedStatic<Entity> entity;

  @BeforeEach
  void stubRoleLookups() {
    entity = mockStatic(Entity.class);
    ROLES.forEach(
        (name, role) ->
            entity
                .when(
                    () ->
                        Entity.getEntityByName(Entity.ROLE, name, "id", Include.NON_DELETED, true))
                .thenReturn(role));
  }

  @AfterEach
  void closeStubs() {
    entity.close();
  }

  @Test
  void seededBotUserKeepsTheSeedDisplayName() {
    User seed =
        new User().withName("AIAutomationApplicationBot").withDisplayName("AI Automation Bot");

    User user = BotUserSeeder.toNewBotUser(seed, DOMAIN);

    assertEquals("AI Automation Bot", user.getDisplayName());
    assertEquals("aiautomationapplicationbot", user.getName());
    assertTrue(user.getIsBot());
  }

  @Test
  void seededBotUserWithoutDisplayNameHasNone() {
    User seed = new User().withName("ingestion-bot");

    User user = BotUserSeeder.toNewBotUser(seed, DOMAIN);

    assertNull(user.getDisplayName());
  }

  @Test
  void aBotCreatedFromASeedIsUnchangedByARestartWithThatSeed() {
    User stored = storedBot();

    assertFalse(BotUserSeeder.needsWrite(stored, reseed(stored, seed())));
  }

  @Test
  void aRestartThatWritesKeepsWhatTheSeedDoesNotOwn() {
    User stored = storedBot().withDisplayName("Renamed by an admin");

    User reseeded = rewritten(stored, seed());

    assertEquals(stored.getTeams(), reseeded.getTeams());
    assertEquals(stored.getDescription(), reseeded.getDescription());
    // config is untyped, so a copy holds the same JSON as a map: compare the JSON.
    assertTrue(
        JsonUtils.areEquals(
            stored.getAuthenticationMechanism(), reseeded.getAuthenticationMechanism()));
    assertEquals(stored.getAllowImpersonation(), reseeded.getAllowImpersonation());
  }

  @Test
  void aRestartReappliesEverySeedOwnedField() {
    User seed = seed();
    User renamed = storedBot().withDisplayName("Renamed by an admin");
    User admin = storedBot().withIsAdmin(true);
    User otherRole = storedBot().withRoles(List.of(storedReference(ROLES.get(OTHER_ROLE))));

    assertEquals(seed.getDisplayName(), rewritten(renamed, seed).getDisplayName());
    assertFalse(rewritten(admin, seed).getIsAdmin());
    assertEquals(
        Set.of(ROLES.get(SEEDED_ROLE).getId()), roleIds(rewritten(otherRole, seed).getRoles()));
  }

  @Test
  void aBotWithoutATokenIsWrittenSoItGetsOne() {
    User stored = storedBot().withAuthenticationMechanism(null);

    assertTrue(BotUserSeeder.needsWrite(stored, reseed(stored, seed())));
  }

  private static User seed() {
    return new User()
        .withName("ingestion-bot")
        .withDisplayName("Ingestion Bot")
        .withAllowImpersonation(true)
        .withRoles(List.of(new EntityReference().withName(SEEDED_ROLE).withType(Entity.ROLE)));
  }

  // The bot a read returns after its first start, with what the server and an admin added since:
  // an id and version, a token, a team, a description, a revoked impersonation grant, and role
  // references carrying more fields than the seed's.
  private static User storedBot() {
    User bot = BotUserSeeder.toNewBotUser(seed(), DOMAIN);
    return bot.withVersion(0.2)
        .withDescription("Set by an admin")
        .withAllowImpersonation(false)
        .withTeams(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEAM)))
        .withAuthenticationMechanism(
            new AuthenticationMechanism()
                .withAuthType(AuthenticationMechanism.AuthType.JWT)
                .withConfig(new JWTAuthMechanism().withJWTToken("stored-token")))
        .withRoles(List.of(storedReference(ROLES.get(SEEDED_ROLE))));
  }

  private static User reseed(User stored, User seed) {
    return BotUserSeeder.applySeed(JsonUtils.deepCopy(stored, User.class), seed);
  }

  // The bot a restart writes, after checking that it does write.
  private static User rewritten(User stored, User seed) {
    User reseeded = reseed(stored, seed);
    assertTrue(BotUserSeeder.needsWrite(stored, reseeded), "The restart wrote nothing");
    return reseeded;
  }

  private static EntityReference storedReference(Role role) {
    return role.getEntityReference().withHref(URI.create("http://localhost/roles/" + role.getId()));
  }

  private static Role role(String name) {
    return new Role().withId(UUID.randomUUID()).withName(name).withFullyQualifiedName(name);
  }

  private static Set<UUID> roleIds(List<EntityReference> roles) {
    return roles.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
