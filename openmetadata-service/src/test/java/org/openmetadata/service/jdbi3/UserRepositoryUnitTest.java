package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;

class UserRepositoryUnitTest {

  @Test
  void test_taskCleanupRetryDelayBacksOffExponentially() {
    assertEquals(100L, UserRepository.getTaskCleanupRetryDelayMillis(1));
    assertEquals(200L, UserRepository.getTaskCleanupRetryDelayMillis(2));
    assertEquals(400L, UserRepository.getTaskCleanupRetryDelayMillis(3));
  }

  @Test
  void test_taskCleanupRetryDelayIsCapped() {
    assertEquals(1000L, UserRepository.getTaskCleanupRetryDelayMillis(5));
    assertEquals(1000L, UserRepository.getTaskCleanupRetryDelayMillis(8));
  }

  /**
   * A PATCH cannot replace a user's authentication mechanism: {@code preparePatched} ends in
   * {@code restorePatchAttributes}, which puts the stored mechanism back before the updater runs,
   * so the token a patch carries is never stored and the stored token stays the current one.
   */
  @Test
  void test_restorePatchAttributes_keepsTheStoredAuthenticationMechanism() {
    UserRepository repository = mock(UserRepository.class, CALLS_REAL_METHODS);
    User original = bot("stored-token");
    User patched = JsonUtils.applyPatch(original, replaceMechanism("patched-token"), User.class);
    assertEquals("patched-token", jwtTokenOf(patched));

    repository.restorePatchAttributes(original, patched);

    assertEquals("stored-token", jwtTokenOf(patched));
  }

  /** A team hard-deleted between listing its parent's children and reading it is skipped. */
  @Test
  void test_getGroupTeams_skipsATeamDeletedDuringTheWalk() {
    UserRepository repository = mock(UserRepository.class, CALLS_REAL_METHODS);
    User user = new User().withId(UUID.randomUUID()).withName("viewer");
    Team department = team("engineering", TeamType.DEPARTMENT);
    Team group = team("data-platform", TeamType.GROUP);
    EntityReference deleted =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEAM).withName("gone");
    doReturn(user).when(repository).getLoggedInUserByNameAndEmail(any(), any(), any(), any());
    doReturn(List.of(department.getEntityReference())).when(repository).getTeams(user);
    doReturn(List.of(deleted, group.getEntityReference()))
        .when(repository)
        .findTo(department.getId(), Entity.TEAM, Relationship.PARENT_OF, Entity.TEAM);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      Entity.TEAM, Entity.ORGANIZATION_NAME, Include.ALL))
          .thenReturn(team(Entity.ORGANIZATION_NAME, TeamType.ORGANIZATION).getEntityReference());
      stubTeamRead(entity, department);
      stubTeamRead(entity, group);
      stubDeletedTeamRead(entity, deleted.getId());

      List<EntityReference> groupTeams =
          repository.getGroupTeams(null, securityContext("viewer"), "viewer@test.com");

      assertEquals(List.of(group.getEntityReference()), groupTeams);
    }
  }

  private static Team team(String name, TeamType type) {
    return new Team()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name)
        .withTeamType(type);
  }

  private static void stubTeamRead(MockedStatic<Entity> entity, Team team) {
    entity
        .when(() -> Entity.getEntity(Entity.TEAM, team.getId(), "teamType", Include.ALL))
        .thenReturn(team);
    entity
        .when(() -> Entity.getEntityOrNull(Entity.TEAM, team.getId(), "teamType", Include.ALL))
        .thenReturn(team);
  }

  private static void stubDeletedTeamRead(MockedStatic<Entity> entity, UUID id) {
    entity
        .when(() -> Entity.getEntity(Entity.TEAM, id, "teamType", Include.ALL))
        .thenThrow(EntityNotFoundException.byId(id.toString()));
    entity
        .when(() -> Entity.getEntityOrNull(Entity.TEAM, id, "teamType", Include.ALL))
        .thenReturn(null);
  }

  private static SecurityContext securityContext(String userName) {
    Principal principal = mock(Principal.class);
    when(principal.getName()).thenReturn(userName);
    SecurityContext context = mock(SecurityContext.class);
    when(context.getUserPrincipal()).thenReturn(principal);
    return context;
  }

  private static User bot(String jwtToken) {
    return new User()
        .withId(UUID.randomUUID())
        .withName("bot")
        .withFullyQualifiedName("bot")
        .withEmail("bot@test.com")
        .withIsBot(true)
        .withAuthenticationMechanism(jwtMechanism(jwtToken));
  }

  private static AuthenticationMechanism jwtMechanism(String jwtToken) {
    return new AuthenticationMechanism()
        .withAuthType(AuthenticationMechanism.AuthType.JWT)
        .withConfig(
            new JWTAuthMechanism().withJWTToken(jwtToken).withJWTTokenExpiry(JWTTokenExpiry.Seven));
  }

  /** The same single operation {@code UserResourceIT} sends. */
  private static JsonPatch replaceMechanism(String jwtToken) {
    return Json.createPatchBuilder()
        .replace("/authenticationMechanism", JsonUtils.getJsonStructure(jwtMechanism(jwtToken)))
        .build();
  }

  private static String jwtTokenOf(User user) {
    return JsonUtils.convertValue(
            user.getAuthenticationMechanism().getConfig(), JWTAuthMechanism.class)
        .getJWTToken();
  }
}
