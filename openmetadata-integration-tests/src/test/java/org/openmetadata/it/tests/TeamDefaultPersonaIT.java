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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreatePersona;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Integration tests for team-level default persona support and user inherited personas.
 *
 * <p>Tests cover:
 * <ul>
 *   <li>Creating Group teams with a defaultPersona</li>
 *   <li>Updating defaultPersona via PUT/PATCH</li>
 *   <li>Validation: only Group teams can have defaultPersona</li>
 *   <li>User inheritedPersonas from team membership</li>
 *   <li>Backward compatibility: existing persona/defaultPersona behavior unchanged</li>
 *   <li>Teams without defaultPersona remain unaffected</li>
 *   <li>Multiple teams with different personas</li>
 *   <li>Deduplication of inherited personas</li>
 * </ul>
 */
@Execution(ExecutionMode.CONCURRENT)
@org.junit.jupiter.api.extension.ExtendWith(TestNamespaceExtension.class)
public class TeamDefaultPersonaIT {

  private static final RequestOptions JSON_PATCH_OPTIONS =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  // ===================================================================
  // HELPER METHODS
  // ===================================================================

  private Persona createPersona(TestNamespace ns, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreatePersona request =
        new CreatePersona().withName(ns.prefix(suffix)).withDescription("Test persona: " + suffix);
    return client.personas().create(request);
  }

  private Team createGroupTeam(TestNamespace ns, String suffix) {
    return createGroupTeam(ns, suffix, null);
  }

  private Team createGroupTeam(TestNamespace ns, String suffix, UUID defaultPersonaId) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateTeam request =
        new CreateTeam()
            .withName(ns.prefix(suffix))
            .withTeamType(TeamType.GROUP)
            .withDefaultPersona(defaultPersonaId)
            .withDescription("Test group team: " + suffix);
    return client.teams().create(request);
  }

  private User createTestUser(TestNamespace ns, String suffix) {
    return createTestUser(ns, suffix, null);
  }

  private User createTestUser(TestNamespace ns, String suffix, List<UUID> teamIds) {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.prefix(suffix);
    String sanitized = name.replaceAll("[^a-zA-Z0-9._-]", "");
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    String email = sanitized + "@test.openmetadata.org";

    CreateUser request =
        new CreateUser()
            .withName(name)
            .withEmail(email)
            .withTeams(teamIds)
            .withDescription("Test user: " + suffix);

    return client.users().create(request);
  }

  // ===================================================================
  // TEAM DEFAULT PERSONA - CRUD TESTS
  // ===================================================================

  @Test
  void test_createGroupTeamWithDefaultPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "persona1");

    Team team = createGroupTeam(ns, "teamWithPersona", persona.getId());
    assertNotNull(team.getId());

    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona.getId(), fetched.getDefaultPersona().getId());
  }

  @Test
  void test_createGroupTeamWithoutDefaultPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team team = createGroupTeam(ns, "teamNoPersona");
    assertNotNull(team.getId());

    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNull(fetched.getDefaultPersona());
  }

  @Test
  void test_updateDefaultPersonaViaPatch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona1 = createPersona(ns, "patchPersona1");
    Persona persona2 = createPersona(ns, "patchPersona2");

    Team team = createGroupTeam(ns, "teamPatchPersona", persona1.getId());

    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona1.getId(), fetched.getDefaultPersona().getId());

    // Update to persona2 via PATCH (update)
    fetched.setDefaultPersona(persona2.getEntityReference());
    fetched.setChildrenCount(null);
    fetched.setUserCount(null);
    client.teams().update(fetched.getId().toString(), fetched);

    Team updated = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNotNull(updated.getDefaultPersona());
    assertEquals(persona2.getId(), updated.getDefaultPersona().getId());
  }

  /**
   * Regression test for the CheckChangeDescription governance-rule bypass: when a PATCH sends a
   * schema-valid but "sparse" {@code EntityReference} (only {@code id} + {@code type}, the only
   * fields the {@code EntityReference} schema requires) for {@code defaultPersona}, the team
   * repository must hydrate the reference via {@code validateDefaultPersona} so the recorded {@code
   * ChangeDescription} carries a {@code fullyQualifiedName}. Without this, {@code
   * FieldChangeValueExtractor} cannot extract a matchable value from the new value and governance
   * rules keyed on {@code defaultPersona} are silently skipped (the rule never triggers).
   *
   * <p>The assertion is on the {@link ChangeDescription} returned by the PATCH itself, not on a
   * later GET: a GET rebuilds {@code defaultPersona} from the stored persona relationship (see
   * {@code getDefaultPersona}), so it always carries a {@code fullyQualifiedName} regardless of
   * whether the PATCH recorded a sparse reference. Asserting on the GET would therefore leave the
   * original bug uncovered.
   */
  @Test
  void test_sparseRefPatchIsHydratedWithFullyQualifiedName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "sparsePersona");
    Team team = createGroupTeam(ns, "sparseRefTeam");

    // PATCH /v1/teams/{id} with the exact sparse shape a Python-SDK / curl client sends:
    // [{"op":"add","path":"/defaultPersona","value":{"id":"<uuid>","type":"persona"}}]
    // No fullyQualifiedName, no name — yet the schema accepts it.
    Team patched =
        JsonUtils.readValue(
            patchAndReturn(client, "/v1/teams/" + team.getId(), setDefaultPersonaPatch(persona)),
            Team.class);

    // The recorded ChangeDescription (not a later GET) is what governance rules match against.
    ChangeDescription change = patched.getChangeDescription();
    assertNotNull(change, "PATCH response must include the recorded changeDescription");
    FieldChange defaultPersonaChange =
        change.getFieldsAdded().stream()
            .filter(fc -> "defaultPersona".equals(fc.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(
        defaultPersonaChange,
        "defaultPersona must appear in the PATCH's recorded fieldsAdded; was: "
            + change.getFieldsAdded());
    String recordedNewValue = (String) defaultPersonaChange.getNewValue();
    assertNotNull(recordedNewValue, "recorded defaultPersona newValue must not be null");
    EntityReference recordedRef = JsonUtils.readValue(recordedNewValue, EntityReference.class);
    assertNotNull(
        recordedRef.getFullyQualifiedName(),
        "the recorded ChangeDescription's defaultPersona newValue must carry a "
            + "fullyQualifiedName after validateDefaultPersona hydrates the sparse reference; "
            + "without hydration, governance rules keyed on defaultPersona are silently bypassed. "
            + "Recorded newValue was: "
            + recordedNewValue);
    assertEquals(persona.getFullyQualifiedName(), recordedRef.getFullyQualifiedName());

    // Sanity-check the stored entity too: a subsequent GET returns the hydrated reference.
    Team updated = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNotNull(updated.getDefaultPersona(), "defaultPersona should be set after the PATCH");
    assertEquals(persona.getId(), updated.getDefaultPersona().getId());
    assertEquals(
        persona.getFullyQualifiedName(), updated.getDefaultPersona().getFullyQualifiedName());
  }

  @Test
  void test_removeDefaultPersonaViaPatch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "removePersona");

    Team team = createGroupTeam(ns, "teamRemovePersona", persona.getId());

    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNotNull(fetched.getDefaultPersona());

    // Remove default persona via update — the SDK's snapshot-based diff detects the removal
    fetched.setDefaultPersona(null);
    fetched.setChildrenCount(null);
    fetched.setUserCount(null);
    client.teams().update(fetched.getId().toString(), fetched);

    Team updated = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNull(updated.getDefaultPersona());
  }

  @Test
  void test_defaultPersonaReturnedByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "byNamePersona");
    Team team = createGroupTeam(ns, "teamByName", persona.getId());

    Team fetched = client.teams().getByName(team.getName(), "defaultPersona");
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona.getId(), fetched.getDefaultPersona().getId());
  }

  @Test
  void test_defaultPersonaNotReturnedWithoutField(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "noFieldPersona");
    Team team = createGroupTeam(ns, "teamNoField", persona.getId());

    // Fetch without the defaultPersona field
    Team fetched = client.teams().get(team.getId().toString());
    assertNull(fetched.getDefaultPersona());
  }

  // ===================================================================
  // VALIDATION - GROUP TYPE ONLY
  // ===================================================================

  @Test
  void test_defaultPersonaRejectedForDepartment(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "deptPersona");

    CreateTeam request =
        new CreateTeam()
            .withName(ns.prefix("deptWithPersona"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDefaultPersona(persona.getId())
            .withDescription("Department team with persona - should fail");

    assertThrows(Exception.class, () -> client.teams().create(request));
  }

  @Test
  void test_defaultPersonaRejectedForDivision(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "divPersona");

    CreateTeam request =
        new CreateTeam()
            .withName(ns.prefix("divWithPersona"))
            .withTeamType(TeamType.DIVISION)
            .withDefaultPersona(persona.getId())
            .withDescription("Division team with persona - should fail");

    assertThrows(Exception.class, () -> client.teams().create(request));
  }

  @Test
  void test_defaultPersonaRejectedForBusinessUnit(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "buPersona");

    CreateTeam request =
        new CreateTeam()
            .withName(ns.prefix("buWithPersona"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withDefaultPersona(persona.getId())
            .withDescription("Business unit with persona - should fail");

    assertThrows(Exception.class, () -> client.teams().create(request));
  }

  // ===================================================================
  // USER INHERITED PERSONAS
  // ===================================================================

  @Test
  void test_userInheritsPersonaFromGroupTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "inheritPersona");
    Team team = createGroupTeam(ns, "teamForInherit", persona.getId());

    User user = createTestUser(ns, "inheritUser", List.of(team.getId()));

    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(fetched.getInheritedPersonas());
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(persona.getId(), fetched.getInheritedPersonas().get(0).getId());
  }

  @Test
  void test_userInheritsPersonasFromMultipleTeams(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona1 = createPersona(ns, "multiPersona1");
    Persona persona2 = createPersona(ns, "multiPersona2");

    Team team1 = createGroupTeam(ns, "multiTeam1", persona1.getId());
    Team team2 = createGroupTeam(ns, "multiTeam2", persona2.getId());

    User user = createTestUser(ns, "multiInheritUser", List.of(team1.getId(), team2.getId()));

    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(fetched.getInheritedPersonas());
    assertEquals(2, fetched.getInheritedPersonas().size());
    assertTrue(
        fetched.getInheritedPersonas().stream().anyMatch(p -> p.getId().equals(persona1.getId())));
    assertTrue(
        fetched.getInheritedPersonas().stream().anyMatch(p -> p.getId().equals(persona2.getId())));
  }

  @Test
  void test_userInheritedPersonasDeduplication(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "dedupPersona");

    // Two teams both point to the same persona
    Team team1 = createGroupTeam(ns, "dedupTeam1", persona.getId());
    Team team2 = createGroupTeam(ns, "dedupTeam2", persona.getId());

    User user = createTestUser(ns, "dedupUser", List.of(team1.getId(), team2.getId()));

    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(fetched.getInheritedPersonas());
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(persona.getId(), fetched.getInheritedPersonas().get(0).getId());
  }

  @Test
  void test_userNoInheritedPersonasFromTeamWithoutPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team team = createGroupTeam(ns, "noPersonaTeam");

    User user = createTestUser(ns, "noInheritUser", List.of(team.getId()));

    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(fetched.getInheritedPersonas());
    assertTrue(fetched.getInheritedPersonas().isEmpty());
  }

  @Test
  void test_userCannotBeDirectlyAssignedToNonGroupTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam deptRequest =
        new CreateTeam()
            .withName(ns.prefix("deptNoInherit"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDescription("Department without persona");
    Team dept = client.teams().create(deptRequest);

    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> createTestUser(ns, "noInheritDeptUser", List.of(dept.getId())));

    assertTrue(exception.getMessage().contains("Department"));
  }

  @Test
  void test_inheritedPersonasNotReturnedWithoutPersonasField(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "noFieldInheritPersona");
    Team team = createGroupTeam(ns, "noFieldInheritTeam", persona.getId());
    User user = createTestUser(ns, "noFieldInheritUser", List.of(team.getId()));

    // Fetch without the personas field
    User fetched = client.users().get(user.getId().toString(), "teams");
    assertNull(fetched.getInheritedPersonas());
  }

  // ===================================================================
  // BACKWARD COMPATIBILITY
  // ===================================================================

  @Test
  void test_existingDirectPersonasBehaviorUnchanged(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona directPersona = createPersona(ns, "directPersona");
    Persona teamPersona = createPersona(ns, "teamPersona");

    Team team = createGroupTeam(ns, "bcTeam", teamPersona.getId());

    // Create user with direct persona AND team membership
    String userName = ns.prefix("bcUser");
    String sanitized = userName.replaceAll("[^a-zA-Z0-9._-]", "");
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    String email = sanitized + "@test.openmetadata.org";
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withTeams(List.of(team.getId()))
            .withPersonas(List.of(directPersona.getEntityReference()))
            .withDescription("User with direct and inherited personas");

    User user = client.users().create(userRequest);

    User fetched = client.users().get(user.getId().toString(), "personas,teams");

    // Direct personas should still work as before
    assertNotNull(fetched.getPersonas());
    assertEquals(1, fetched.getPersonas().size());
    assertEquals(directPersona.getId(), fetched.getPersonas().get(0).getId());

    // Inherited personas should come from team
    assertNotNull(fetched.getInheritedPersonas());
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(teamPersona.getId(), fetched.getInheritedPersonas().get(0).getId());
  }

  @Test
  void test_existingDefaultPersonaBehaviorUnchanged(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona1 = createPersona(ns, "existingDefault1");
    Persona persona2 = createPersona(ns, "existingDefault2");
    Persona teamPersona = createPersona(ns, "existingTeamPersona");

    Team team = createGroupTeam(ns, "existingDefaultTeam", teamPersona.getId());

    // Create user with an explicit default persona and team membership
    String userName = ns.prefix("existingDefaultUser");
    String sanitized = userName.replaceAll("[^a-zA-Z0-9._-]", "");
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    String email = sanitized + "@test.openmetadata.org";
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withTeams(List.of(team.getId()))
            .withPersonas(List.of(persona1.getEntityReference(), persona2.getEntityReference()))
            .withDefaultPersona(persona1.getEntityReference())
            .withDescription("User with explicit default persona");

    User user = client.users().create(userRequest);

    User fetched = client.users().get(user.getId().toString(), "personas,defaultPersona");

    // User's explicitly set default persona should be unaffected
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona1.getId(), fetched.getDefaultPersona().getId());

    // Inherited personas should include team persona
    assertNotNull(fetched.getInheritedPersonas());
    assertTrue(
        fetched.getInheritedPersonas().stream()
            .anyMatch(p -> p.getId().equals(teamPersona.getId())));
  }

  @Test
  void test_teamWithoutDefaultPersonaBackwardCompatible(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Creating a team without defaultPersona (existing behavior)
    Team team = createGroupTeam(ns, "bcNoPersonaTeam");

    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona,defaultRoles");
    assertNull(fetched.getDefaultPersona());
    // defaultRoles should still work
    assertNotNull(fetched.getDefaultRoles());
  }

  @Test
  void test_userWithNoTeamsHasNoInheritedPersonas(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    User user = createTestUser(ns, "noTeamUser");

    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(fetched.getInheritedPersonas());
    assertTrue(fetched.getInheritedPersonas().isEmpty());
  }

  // ===================================================================
  // TEAM DEFAULT PERSONA UPDATE REFLECTS ON USERS
  // ===================================================================

  @Test
  void test_updatingTeamDefaultPersonaReflectsOnUsers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona1 = createPersona(ns, "reflectPersona1");
    Persona persona2 = createPersona(ns, "reflectPersona2");

    Team team = createGroupTeam(ns, "reflectTeam", persona1.getId());

    User user = createTestUser(ns, "reflectUser", List.of(team.getId()));

    // Verify initial inherited persona
    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(persona1.getId(), fetched.getInheritedPersonas().get(0).getId());

    // Update team's default persona
    Team teamFetched = client.teams().get(team.getId().toString(), "defaultPersona");
    teamFetched.setDefaultPersona(persona2.getEntityReference());
    teamFetched.setChildrenCount(null);
    teamFetched.setUserCount(null);
    client.teams().update(teamFetched.getId().toString(), teamFetched);

    // User's inherited persona should now reflect the updated team persona
    User refetched = client.users().get(user.getId().toString(), "personas,teams");
    assertEquals(1, refetched.getInheritedPersonas().size());
    assertEquals(persona2.getId(), refetched.getInheritedPersonas().get(0).getId());
  }

  @Test
  void test_removingTeamDefaultPersonaReflectsOnUsers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "removeReflectPersona");
    Team team = createGroupTeam(ns, "removeReflectTeam", persona.getId());

    User user = createTestUser(ns, "removeReflectUser", List.of(team.getId()));

    // Verify initial inherited persona exists
    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertEquals(1, fetched.getInheritedPersonas().size());

    // Remove default persona from team via update
    Team teamFetched = client.teams().get(team.getId().toString(), "defaultPersona");
    teamFetched.setDefaultPersona(null);
    teamFetched.setChildrenCount(null);
    teamFetched.setUserCount(null);
    client.teams().update(teamFetched.getId().toString(), teamFetched);

    // User's inherited personas should now be empty
    User refetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(refetched.getInheritedPersonas());
    assertTrue(refetched.getInheritedPersonas().isEmpty());
  }

  // ===================================================================
  // VERSION HISTORY
  // ===================================================================

  @Test
  void test_teamVersionIncreasesOnDefaultPersonaChange(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team team = createGroupTeam(ns, "versionTeam");
    double initialVersion = team.getVersion();

    Persona persona = createPersona(ns, "versionPersona");

    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona");
    fetched.setDefaultPersona(persona.getEntityReference());
    fetched.setChildrenCount(null);
    fetched.setUserCount(null);
    client.teams().update(fetched.getId().toString(), fetched);

    Team updated = client.teams().get(team.getId().toString(), "defaultPersona");
    assertTrue(
        updated.getVersion() > initialVersion,
        "Version should increase after setting defaultPersona");
    assertNotNull(updated.getDefaultPersona());
    assertEquals(persona.getId(), updated.getDefaultPersona().getId());
  }

  // ===================================================================
  // BACKWARD COMPATIBILITY — USER DEFAULT PERSONA (existing behavior)
  // These tests verify that the existing User.defaultPersona feature
  // (user picks their own default from assigned personas) continues
  // to work exactly as before, unaffected by team-level personas.
  // ===================================================================

  @Test
  void test_userDefaultPersonaFromDirectAssignment(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona1 = createPersona(ns, "userDirect1");
    Persona persona2 = createPersona(ns, "userDirect2");

    String userName = ns.prefix("directDefaultUser");
    String email = toEmail(userName);
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withPersonas(List.of(persona1.getEntityReference(), persona2.getEntityReference()))
            .withDefaultPersona(persona1.getEntityReference())
            .withDescription("User with direct default persona");

    User user = client.users().create(userRequest);

    User fetched = client.users().get(user.getId().toString(), "personas,defaultPersona");
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona1.getId(), fetched.getDefaultPersona().getId());
    assertNotNull(fetched.getPersonas());
    assertEquals(2, fetched.getPersonas().size());
  }

  @Test
  void test_userUpdateDefaultPersonaPreservesExistingBehavior(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona1 = createPersona(ns, "updateDirect1");
    Persona persona2 = createPersona(ns, "updateDirect2");

    String userName = ns.prefix("updateDefaultUser");
    String email = toEmail(userName);
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withPersonas(List.of(persona1.getEntityReference(), persona2.getEntityReference()))
            .withDefaultPersona(persona1.getEntityReference())
            .withDescription("User for update default persona test");

    User user = client.users().create(userRequest);

    // Fetch and change default persona
    User fetched = client.users().get(user.getId().toString(), "personas,defaultPersona");
    assertEquals(persona1.getId(), fetched.getDefaultPersona().getId());

    fetched.setDefaultPersona(persona2.getEntityReference());
    client.users().update(fetched.getId().toString(), fetched);

    User updated = client.users().get(user.getId().toString(), "defaultPersona");
    assertNotNull(updated.getDefaultPersona());
    assertEquals(persona2.getId(), updated.getDefaultPersona().getId());
  }

  @Test
  void test_userDefaultPersonaIndependentOfTeamPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona userPersona = createPersona(ns, "userOwnPersona");
    Persona teamPersona = createPersona(ns, "teamOwnPersona");

    Team team = createGroupTeam(ns, "indepTeam", teamPersona.getId());

    String userName = ns.prefix("indepUser");
    String email = toEmail(userName);
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withTeams(List.of(team.getId()))
            .withPersonas(List.of(userPersona.getEntityReference()))
            .withDefaultPersona(userPersona.getEntityReference())
            .withDescription("User with own default persona + team persona");

    User user = client.users().create(userRequest);

    User fetched = client.users().get(user.getId().toString(), "personas,defaultPersona,teams");

    // User's chosen default persona is their own, NOT overridden by team
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(userPersona.getId(), fetched.getDefaultPersona().getId());

    // Direct personas are separate from inherited
    assertNotNull(fetched.getPersonas());
    assertEquals(1, fetched.getPersonas().size());
    assertEquals(userPersona.getId(), fetched.getPersonas().get(0).getId());

    // Team persona appears in inherited
    assertNotNull(fetched.getInheritedPersonas());
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(teamPersona.getId(), fetched.getInheritedPersonas().get(0).getId());
  }

  // ===================================================================
  // TEAM PERSONA AS THE DEFAULT OF A MEMBER WITHOUT ONE
  // ADR:2026-12-17-a-users-default-persona-falls-back-to-their-team-persona
  // ===================================================================

  @Test
  void test_memberWithoutOwnDefaultDefaultsToTeamPersona(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "teamDefaultPersona");
    Team team = createGroupTeam(ns, "teamDefaultTeam", teamPersona.getId());
    User user = createTestUser(ns, "teamDefaultUser", List.of(team.getId()));

    EntityReference single =
        SdkClients.adminClient()
            .users()
            .get(user.getId().toString(), "defaultPersona")
            .getDefaultPersona();
    List<User> listed = listTeamMembers(team, "personas,defaultPersona");
    List<User> listedPersonasOnly = listTeamMembers(team, "personas");

    assertEquals(teamPersona.getId(), single.getId());
    assertEquals(Boolean.TRUE, single.getInherited());
    assertEquals(1, listed.size(), "The group should list exactly its one member");
    assertEquals(teamPersona.getId(), listed.get(0).getDefaultPersona().getId());
    assertEquals(Boolean.TRUE, listed.get(0).getDefaultPersona().getInherited());
    assertEquals(
        List.of(teamPersona.getId()),
        listed.get(0).getInheritedPersonas().stream().map(EntityReference::getId).toList());
    assertEquals(
        List.of(teamPersona.getId()),
        listedPersonasOnly.get(0).getInheritedPersonas().stream()
            .map(EntityReference::getId)
            .toList());
  }

  private static List<User> listTeamMembers(Team team, String fields) {
    ListParams params =
        new ListParams().setFields(fields).setLimit(10).addFilter("team", team.getName());
    return SdkClients.adminClient().users().list(params).getData();
  }

  @Test
  void test_teamsThatShareAPersonaGiveItAsDefault(TestNamespace ns) {
    Persona persona = createPersona(ns, "sharedTeamPersona");
    Team team1 = createGroupTeam(ns, "sharedPersonaTeam1", persona.getId());
    Team team2 = createGroupTeam(ns, "sharedPersonaTeam2", persona.getId());
    User user = createTestUser(ns, "sharedPersonaUser", List.of(team1.getId(), team2.getId()));

    assertEquals(persona.getId(), defaultPersonaOf(user).getId());
  }

  /** The fallback is then the system default, global state this test does not own. */
  @Test
  void test_teamsWithDifferentPersonasGiveNoTeamDefault(TestNamespace ns) {
    Persona persona1 = createPersona(ns, "splitTeamPersona1");
    Persona persona2 = createPersona(ns, "splitTeamPersona2");
    Team team1 = createGroupTeam(ns, "splitPersonaTeam1", persona1.getId());
    Team team2 = createGroupTeam(ns, "splitPersonaTeam2", persona2.getId());
    User user = createTestUser(ns, "splitPersonaUser", List.of(team1.getId(), team2.getId()));

    EntityReference fallback = defaultPersonaOf(user);

    assertTrue(
        fallback == null || !List.of(persona1.getId(), persona2.getId()).contains(fallback.getId()),
        "Teams that disagree must not pick a default for the member");
  }

  @Test
  void test_softDeletedTeamGivesNoDefaultOnSingleOrListRead(TestNamespace ns) {
    Persona persona = createPersona(ns, "deletedTeamPersona");
    Team deletedTeam = createGroupTeam(ns, "deletedPersonaTeam", persona.getId());
    Team liveTeam = createGroupTeam(ns, "livePersonaTeam");
    User user =
        createTestUser(ns, "deletedTeamUser", List.of(deletedTeam.getId(), liveTeam.getId()));
    SdkClients.adminClient().teams().delete(deletedTeam.getId().toString());

    EntityReference single = defaultPersonaOf(user);
    List<User> listed = listTeamMembers(liveTeam, "defaultPersona");

    assertEquals(1, listed.size(), "The live group should list exactly its one member");
    // Both reads fall through to the organization default, which other classes change
    // concurrently, so assert only that neither gives the deleted team's persona.
    for (EntityReference resolved : Arrays.asList(single, listed.get(0).getDefaultPersona())) {
      assertNotEquals(persona.getId(), resolved == null ? null : resolved.getId());
      assertNotEquals(Boolean.TRUE, resolved == null ? null : resolved.getInherited());
    }
  }

  @Test
  void test_teamChangeResponseCarriesTheNewTeamDefault(TestNamespace ns) {
    Persona oldPersona = createPersona(ns, "moveOldPersona");
    Persona newPersona = createPersona(ns, "moveNewPersona");
    Team oldTeam = createGroupTeam(ns, "moveOldTeam", oldPersona.getId());
    Team newTeam = createGroupTeam(ns, "moveNewTeam", newPersona.getId());
    User user = createTestUser(ns, "moveUser", List.of(oldTeam.getId()));

    User response =
        JsonUtils.readValue(
            patchAndReturn(
                SdkClients.adminClient(),
                "/v1/users/" + user.getId(),
                "[{\"op\":\"replace\",\"path\":\"/teams\",\"value\":[{\"id\":\""
                    + newTeam.getId()
                    + "\",\"type\":\"team\"}]}]"),
            User.class);

    assertEquals(newPersona.getId(), response.getDefaultPersona().getId());
    assertEquals(Boolean.TRUE, response.getDefaultPersona().getInherited());
    assertEquals(
        List.of(newPersona.getId()),
        response.getInheritedPersonas().stream().map(EntityReference::getId).toList());
  }

  /**
   * Edits by the same admin within the session are consolidated: the later ones diff the version
   * from before the team change, whose teams are not the ones the default was resolved from.
   */
  @Test
  void test_sessionEditsAfterATeamChangeDoNotStoreTheTeamDefault(TestNamespace ns) {
    Persona oldPersona = createPersona(ns, "sessionOldPersona");
    Persona newPersona = createPersona(ns, "sessionNewPersona");
    Team oldTeam = createGroupTeam(ns, "sessionOldTeam", oldPersona.getId());
    Team newTeam = createGroupTeam(ns, "sessionNewTeam", newPersona.getId());
    User user = createTestUser(ns, "sessionUser", List.of(oldTeam.getId()));
    OpenMetadataClient admin = SdkClients.adminClient();
    String path = "/v1/users/" + user.getId();

    patch(
        admin,
        path,
        "[{\"op\":\"replace\",\"path\":\"/teams\",\"value\":[{\"id\":\""
            + newTeam.getId()
            + "\",\"type\":\"team\"}]}]");
    patch(admin, path, "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"Session\"}]");
    EntityReference whileInNewTeam = defaultPersonaOf(user);
    patch(admin, path, "[{\"op\":\"replace\",\"path\":\"/teams\",\"value\":[]}]");
    EntityReference afterLeaving = defaultPersonaOf(user);

    assertEquals(newPersona.getId(), whileInNewTeam.getId());
    assertEquals(Boolean.TRUE, whileInNewTeam.getInherited());
    assertNotEquals(newPersona.getId(), afterLeaving == null ? null : afterLeaving.getId());
  }

  /**
   * A consolidated edit that sends back the team default replays the version from before the team's
   * persona changed, which holds the earlier team persona.
   */
  @Test
  void test_sessionEditsAcrossATeamPersonaChangeKeepFollowingTheTeam(TestNamespace ns) {
    Persona firstPersona = createPersona(ns, "followFirstPersona");
    Persona secondPersona = createPersona(ns, "followSecondPersona");
    Persona thirdPersona = createPersona(ns, "followThirdPersona");
    Team team = createGroupTeam(ns, "followTeam", firstPersona.getId());
    User user = createTestUser(ns, "followUser", List.of(team.getId()));
    OpenMetadataClient admin = SdkClients.adminClient();
    String userPath = "/v1/users/" + user.getId();
    String teamPath = "/v1/teams/" + team.getId();

    patch(admin, userPath, "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"First\"}]");
    patch(admin, teamPath, setDefaultPersonaPatch(secondPersona));
    patch(admin, userPath, setDefaultPersonaPatch(secondPersona));
    patch(admin, teamPath, setDefaultPersonaPatch(thirdPersona));

    EntityReference resolved = defaultPersonaOf(user);
    assertEquals(thirdPersona.getId(), resolved.getId());
    assertEquals(Boolean.TRUE, resolved.getInherited());
  }

  /** Clearing an own default in a consolidated edit leaves the member following the team. */
  @Test
  void test_sessionClearOfOwnDefaultFallsBackToTheTeam(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "clearTeamPersona");
    Persona ownPersona = createPersona(ns, "clearOwnPersona");
    Team team = createGroupTeam(ns, "clearTeam", teamPersona.getId());
    User user = createTestUser(ns, "clearUser", List.of(team.getId()));
    OpenMetadataClient admin = SdkClients.adminClient();
    String path = "/v1/users/" + user.getId();

    patch(admin, path, setDefaultPersonaPatch(ownPersona));
    patch(admin, path, "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"Clear\"}]");
    patch(admin, path, "[{\"op\":\"remove\",\"path\":\"/defaultPersona\"}]");
    EntityReference afterClear = defaultPersonaOf(user);
    patch(admin, path, "[{\"op\":\"replace\",\"path\":\"/teams\",\"value\":[]}]");
    EntityReference afterLeaving = defaultPersonaOf(user);

    assertEquals(teamPersona.getId(), afterClear.getId());
    assertEquals(Boolean.TRUE, afterClear.getInherited());
    assertNotEquals(teamPersona.getId(), afterLeaving == null ? null : afterLeaving.getId());
  }

  @Test
  void test_sendingBackTheTeamDefaultDoesNotStoreIt(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "readBackPersona");
    Team team = createGroupTeam(ns, "readBackTeam", teamPersona.getId());
    User user = createTestUser(ns, "readBackUser", List.of(team.getId()));
    OpenMetadataClient admin = SdkClients.adminClient();

    User response =
        JsonUtils.readValue(
            patchAndReturn(admin, "/v1/users/" + user.getId(), setDefaultPersonaPatch(teamPersona)),
            User.class);
    assertEquals(teamPersona.getId(), response.getDefaultPersona().getId());
    assertEquals(
        Boolean.TRUE,
        response.getDefaultPersona().getInherited(),
        "A PATCH that changes nothing still answers with the team default marked inherited");

    User member = admin.users().get(user.getId().toString(), "teams");
    member.setTeams(new ArrayList<>());
    admin.users().update(member.getId().toString(), member);

    EntityReference afterLeaving = defaultPersonaOf(user);
    assertTrue(
        afterLeaving == null || !teamPersona.getId().equals(afterLeaving.getId()),
        "The team default read back and sent unchanged must not become the member's own");
  }

  @Test
  void test_choosingOneOfSeveralTeamPersonasIsStored(TestNamespace ns) {
    Persona persona1 = createPersona(ns, "chooseTeamPersona1");
    Persona persona2 = createPersona(ns, "chooseTeamPersona2");
    Team team1 = createGroupTeam(ns, "chooseTeam1", persona1.getId());
    Team team2 = createGroupTeam(ns, "chooseTeam2", persona2.getId());
    User user = createTestUser(ns, "chooseUser", List.of(team1.getId(), team2.getId()));

    patch(SdkClients.adminClient(), "/v1/users/" + user.getId(), setDefaultPersonaPatch(persona2));

    EntityReference chosen = defaultPersonaOf(user);
    assertEquals(persona2.getId(), chosen.getId());
    assertNotEquals(Boolean.TRUE, chosen.getInherited(), "A stored choice is the member's own");
  }

  @Test
  void test_userWithoutDefaultPersonaStillGetsSystemDefault(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a user without any explicit default persona
    String userName = ns.prefix("sysDefaultUser");
    String email = toEmail(userName);
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withDescription("User relying on system default persona");

    User user = client.users().create(userRequest);

    // Fetch with defaultPersona field - should get system default if one exists
    User fetched = client.users().get(user.getId().toString(), "defaultPersona");
    // System default persona may or may not exist in this test env,
    // but the field should be populated or null — NOT throw an error
    // This validates backward compat: the system default lookup still works
  }

  @Test
  void test_userDirectPersonasNotAffectedByTeamMembership(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona directPersona = createPersona(ns, "stayDirectPersona");
    Persona teamPersona = createPersona(ns, "stayTeamPersona");

    Team team = createGroupTeam(ns, "stayTeam", teamPersona.getId());

    String userName = ns.prefix("stayUser");
    String email = toEmail(userName);
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withTeams(List.of(team.getId()))
            .withPersonas(List.of(directPersona.getEntityReference()))
            .withDescription("User - direct personas stay separate");

    User user = client.users().create(userRequest);

    User fetched = client.users().get(user.getId().toString(), "personas,teams");

    // Direct personas list should contain ONLY the directly assigned persona
    assertNotNull(fetched.getPersonas());
    assertEquals(1, fetched.getPersonas().size());
    assertEquals(directPersona.getId(), fetched.getPersonas().get(0).getId());

    // Team persona should NOT leak into the direct personas list
    assertTrue(
        fetched.getPersonas().stream().noneMatch(p -> p.getId().equals(teamPersona.getId())),
        "Team persona should not appear in user's direct personas list");

    // It should only appear in inheritedPersonas
    assertNotNull(fetched.getInheritedPersonas());
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(teamPersona.getId(), fetched.getInheritedPersonas().get(0).getId());
  }

  @Test
  void test_addingUserToTeamWithPersonaAddsInheritedPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona teamPersona = createPersona(ns, "addTeamPersona");
    Team team = createGroupTeam(ns, "addTeam", teamPersona.getId());

    // Create user without any teams
    String userName = ns.prefix("addTeamUser");
    String email = toEmail(userName);
    CreateUser userRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withDescription("User to be added to team later");

    User user = client.users().create(userRequest);

    // Verify no inherited personas initially
    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(fetched.getInheritedPersonas());
    assertTrue(fetched.getInheritedPersonas().isEmpty());

    // Add user to the team
    fetched.setTeams(List.of(team.getEntityReference()));
    client.users().update(fetched.getId().toString(), fetched);

    // Now user should inherit the team's persona
    User updated = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(updated.getInheritedPersonas());
    assertEquals(1, updated.getInheritedPersonas().size());
    assertEquals(teamPersona.getId(), updated.getInheritedPersonas().get(0).getId());
  }

  @Test
  void test_removingUserFromTeamRemovesInheritedPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona teamPersona = createPersona(ns, "removeTeamPersona");
    Team team = createGroupTeam(ns, "removeTeam", teamPersona.getId());

    User user = createTestUser(ns, "removeTeamUser", List.of(team.getId()));

    // Verify inherited persona exists
    User fetched = client.users().get(user.getId().toString(), "personas,teams");
    assertEquals(1, fetched.getInheritedPersonas().size());

    // Remove user from the team (set teams to empty)
    fetched.setTeams(new java.util.ArrayList<>());
    client.users().update(fetched.getId().toString(), fetched);

    // Inherited persona should be gone
    User updated = client.users().get(user.getId().toString(), "personas,teams");
    assertNotNull(updated.getInheritedPersonas());
    assertTrue(updated.getInheritedPersonas().isEmpty());
  }

  // ===================================================================
  // SOFT-DELETED PERSONA FILTERING
  // ===================================================================

  @Test
  void test_softDeletedPersonaExcludedFromInheritedPersonas(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "softDelPersona");
    Team team = createGroupTeam(ns, "softDelTeam", persona.getId());
    User user = createTestUser(ns, "softDelUser", List.of(team.getId()));

    // Verify inherited persona exists
    User fetched = client.users().get(user.getId().toString(), "personas");
    assertEquals(1, fetched.getInheritedPersonas().size());
    assertEquals(persona.getId(), fetched.getInheritedPersonas().get(0).getId());

    // Soft-delete the persona
    client.personas().delete(persona.getId());

    // Inherited personas should no longer include the deleted persona
    User afterDelete = client.users().get(user.getId().toString(), "personas");
    assertNotNull(afterDelete.getInheritedPersonas());
    assertTrue(afterDelete.getInheritedPersonas().isEmpty());
  }

  @Test
  void test_softDeletedPersonaExcludedFromTeamDefaultPersona(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Persona persona = createPersona(ns, "softDelTeamPersona");
    Team team = createGroupTeam(ns, "softDelTeamDp", persona.getId());

    // Verify team has defaultPersona
    Team fetched = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona.getId(), fetched.getDefaultPersona().getId());

    // Soft-delete the persona
    client.personas().delete(persona.getId());

    // Team's defaultPersona should be null since the persona is deleted
    Team afterDelete = client.teams().get(team.getId().toString(), "defaultPersona");
    assertNull(afterDelete.getDefaultPersona());
  }

  // ===================================================================
  // WHO MAY SET A TEAM'S DEFAULT PERSONA
  // Members inherit it and holding a persona opens its AI context, so only an admin sets it, even
  // for a team the caller owns (ADR:2026-11-03-only-admins-assign-personas)
  // ===================================================================

  @Test
  void test_groupOwnerCannotSetDefaultPersonaViaPatch(TestNamespace ns) {
    Persona persona = createPersona(ns, "ownerPatchPersona");
    User owner = createLoginUser(ns, "ownerpatch");
    Team team = createOwnedGroupTeam(ns, "ownerPatchTeam", owner, null);

    assertForbidden(
        () -> patch(owner, "/v1/teams/" + team.getId(), setDefaultPersonaPatch(persona)));

    assertNull(defaultPersonaOf(team));
  }

  @Test
  void test_groupOwnerCannotSetDefaultPersonaViaPut(TestNamespace ns) {
    Persona persona = createPersona(ns, "ownerPutPersona");
    User owner = createLoginUser(ns, "ownerput");
    Team team = createOwnedGroupTeam(ns, "ownerPutTeam", owner, null);
    String body =
        "{\"name\":\""
            + team.getName()
            + "\",\"teamType\":\"Group\",\"defaultPersona\":\""
            + persona.getId()
            + "\"}";

    assertForbidden(
        () -> clientFor(owner).getHttpClient().executeForString(HttpMethod.PUT, "/v1/teams", body));

    assertNull(defaultPersonaOf(team));
  }

  @Test
  void test_groupOwnerStillEditsTeamAndKeepsItsPersona(TestNamespace ns) {
    Persona persona = createPersona(ns, "ownerKeepsPersona");
    User owner = createLoginUser(ns, "ownerkeeps");
    Team team = createOwnedGroupTeam(ns, "ownerKeepsTeam", owner, persona.getId());

    patch(
        owner,
        "/v1/teams/" + team.getId(),
        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"Edited by owner\"}]");

    Team stored = SdkClients.adminClient().teams().get(team.getId().toString(), "defaultPersona");
    assertEquals("Edited by owner", stored.getDescription());
    assertEquals(persona.getId(), stored.getDefaultPersona().getId());
  }

  @Test
  void test_memberCanDefaultToPersonaInheritedFromTeam(TestNamespace ns) {
    Persona persona = createPersona(ns, "inheritedDefault");
    Team team = createGroupTeam(ns, "inheritedDefaultTeam", persona.getId());
    String localPart = "inheritdefault" + ns.shortPrefix();
    User member =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(localPart)
                    .withEmail(localPart + "@test.openmetadata.org")
                    .withTeams(List.of(team.getId())));

    patch(member, "/v1/users/" + member.getId(), setDefaultPersonaPatch(persona));

    User stored = SdkClients.adminClient().users().get(member.getId().toString(), "defaultPersona");
    assertEquals(persona.getId(), stored.getDefaultPersona().getId());
  }

  // ===================================================================
  // UNASSIGNING A PERSONA THAT IS THE USER'S OWN DEFAULT
  // ADR:2026-12-21-unassigning-a-persona-drops-it-as-the-users-default
  // ===================================================================

  @Test
  void test_unassigningTheOwnDefaultPersonaFallsBackToTheTeam(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "unassignTeamPersona");
    Persona ownPersona = createPersona(ns, "unassignOwnPersona");
    Team team = createGroupTeam(ns, "unassignTeam", teamPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignUser", team, ownPersona);

    User response = patchUser(user, "[{\"op\":\"remove\",\"path\":\"/personas/0\"}]");
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(teamPersona.getId(), response.getDefaultPersona().getId());
    assertEquals(Boolean.TRUE, response.getDefaultPersona().getInherited());
    assertTrue(
        recordsDeletedField(response, "defaultPersona"),
        "The dropped default is recorded although the PATCH named only personas");
    assertEquals(teamPersona.getId(), afterRead.getId());
    assertEquals(Boolean.TRUE, afterRead.getInherited());
  }

  @Test
  void test_putWithoutTheOwnDefaultPersonaFallsBackToTheTeam(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "unassignPutTeamPersona");
    Persona ownPersona = createPersona(ns, "unassignPutOwnPersona");
    Team team = createGroupTeam(ns, "unassignPutTeam", teamPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignPutUser", team, ownPersona);
    String body =
        "{\"name\":\""
            + user.getName()
            + "\",\"email\":\""
            + user.getEmail()
            + "\",\"teams\":[\""
            + team.getId()
            + "\"],\"personas\":[]}";

    SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.PUT, "/v1/users", body);
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(teamPersona.getId(), afterRead.getId());
    assertEquals(
        Boolean.TRUE,
        afterRead.getInherited(),
        "The team fallback is resolved on read, not stored as the user's own default");
  }

  @Test
  void test_removingTheUserFromThePersonaFallsBackToTheTeam(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "unassignFromPersonaTeamPersona");
    Persona ownPersona = createPersona(ns, "unassignFromPersonaOwnPersona");
    Team team = createGroupTeam(ns, "unassignFromPersonaTeam", teamPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignFromPersonaUser", team, ownPersona);

    removeAllUsersFromPersona(ownPersona);
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(teamPersona.getId(), afterRead.getId());
    assertEquals(Boolean.TRUE, afterRead.getInherited());
  }

  @Test
  void test_removingTheUserFromAPersonaTheTeamStillGivesKeepsTheDefault(TestNamespace ns) {
    Persona sharedPersona = createPersona(ns, "unassignFromSharedPersona");
    Team team = createGroupTeam(ns, "unassignFromSharedTeam", sharedPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignFromSharedUser", team, sharedPersona);

    removeAllUsersFromPersona(sharedPersona);
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(sharedPersona.getId(), afterRead.getId());
    assertNotEquals(Boolean.TRUE, afterRead.getInherited());
  }

  @Test
  void test_unassigningTheOwnDefaultAfterAnotherSessionEditKeepsTheTeamFallback(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "unassignAfterEditTeamPersona");
    Persona ownPersona = createPersona(ns, "unassignAfterEditOwnPersona");
    Team team = createGroupTeam(ns, "unassignAfterEditTeam", teamPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignAfterEditUser", team, ownPersona);

    patchUser(user, "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"Edited\"}]");
    patchUser(user, "[{\"op\":\"remove\",\"path\":\"/personas/0\"}]");
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(teamPersona.getId(), afterRead.getId());
    assertEquals(
        Boolean.TRUE,
        afterRead.getInherited(),
        "Replaying the session must not store the team fallback as the user's own default");
  }

  @Test
  void test_addingAnotherUserToThePersonaInTheSameSessionKeepsTheDefault(TestNamespace ns) {
    Persona persona = createPersona(ns, "addInSessionPersona");
    User first = createTestUser(ns, "addInSessionFirst");
    User second = createTestUser(ns, "addInSessionSecond");

    setPersonaUsers(persona, first);
    User chosen =
        patchUser(
            first,
            "[{\"op\":\"add\",\"path\":\"/defaultPersona\",\"value\":"
                + personaRefJson(persona)
                + "}]");
    assertEquals(persona.getId(), chosen.getDefaultPersona().getId());
    setPersonaUsers(persona, first, second);
    EntityReference afterRead = defaultPersonaOf(first);

    assertEquals(
        persona.getId(),
        afterRead == null ? null : afterRead.getId(),
        "Replaying the persona's earlier users is not an unassignment");
  }

  @Test
  void test_aDefaultChosenAfterAnUnassignmentSurvivesALaterUserEdit(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "chosenAfterUserUnassignTeamPersona");
    Persona ownPersona = createPersona(ns, "chosenAfterUserUnassignOwnPersona");
    Team team = createGroupTeam(ns, "chosenAfterUserUnassignTeam", teamPersona.getId());
    User user = createUserHoldingDefault(ns, "chosenAfterUserUnassignUser", team, ownPersona);

    patchUser(user, "[{\"op\":\"remove\",\"path\":\"/personas/0\"}]");
    patchUser(
        user,
        "[{\"op\":\"add\",\"path\":\"/defaultPersona\",\"value\":"
            + personaRefJson(ownPersona)
            + "}]");
    patchUser(user, "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"Edited\"}]");
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(ownPersona.getId(), afterRead.getId());
    assertNotEquals(Boolean.TRUE, afterRead.getInherited());
  }

  @Test
  void test_unassigningTheOwnDefaultPersonaStaysDroppedAcrossSessionEdits(TestNamespace ns) {
    Persona teamPersona = createPersona(ns, "unassignSessionTeamPersona");
    Persona ownPersona = createPersona(ns, "unassignSessionOwnPersona");
    Team team = createGroupTeam(ns, "unassignSessionTeam", teamPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignSessionUser", team, ownPersona);

    patchUser(user, "[{\"op\":\"replace\",\"path\":\"/personas\",\"value\":[]}]");
    patchUser(user, "[{\"op\":\"add\",\"path\":\"/displayName\",\"value\":\"Unassigned\"}]");

    assertEquals(teamPersona.getId(), defaultPersonaOf(user).getId());
  }

  @Test
  void test_unassigningAPersonaTheTeamStillGivesKeepsTheDefault(TestNamespace ns) {
    Persona sharedPersona = createPersona(ns, "unassignSharedPersona");
    Team team = createGroupTeam(ns, "unassignSharedTeam", sharedPersona.getId());
    User user = createUserHoldingDefault(ns, "unassignSharedUser", team, sharedPersona);

    patchUser(user, "[{\"op\":\"replace\",\"path\":\"/personas\",\"value\":[]}]");

    assertEquals(sharedPersona.getId(), defaultPersonaOf(user).getId());
  }

  @Test
  void test_unassigningAnotherPersonaKeepsTheOwnDefault(TestNamespace ns) {
    Persona ownPersona = createPersona(ns, "keepOwnPersona");
    Persona otherPersona = createPersona(ns, "keepOtherPersona");
    Team team = createGroupTeam(ns, "keepTeam");
    User user = createUserHoldingDefault(ns, "keepUser", team, ownPersona, otherPersona);

    patchUser(
        user,
        "[{\"op\":\"replace\",\"path\":\"/personas\",\"value\":["
            + personaRefJson(ownPersona)
            + "]}]");
    EntityReference afterRead = defaultPersonaOf(user);

    assertEquals(ownPersona.getId(), afterRead.getId());
    assertNotEquals(Boolean.TRUE, afterRead.getInherited());
  }

  @Test
  void test_unassigningTheDefaultWhileChoosingANewOneKeepsTheChoice(TestNamespace ns) {
    Persona oldPersona = createPersona(ns, "swapOldPersona");
    Persona newPersona = createPersona(ns, "swapNewPersona");
    Team team = createGroupTeam(ns, "swapTeam");
    User user = createUserHoldingDefault(ns, "swapUser", team, oldPersona, newPersona);

    patchUser(
        user,
        "[{\"op\":\"replace\",\"path\":\"/personas\",\"value\":["
            + personaRefJson(newPersona)
            + "]},{\"op\":\"replace\",\"path\":\"/defaultPersona\",\"value\":"
            + personaRefJson(newPersona)
            + "}]");

    assertEquals(newPersona.getId(), defaultPersonaOf(user).getId());
  }

  /** A team member assigned {@code personas}, the first of which is set as their own default. */
  private User createUserHoldingDefault(
      TestNamespace ns, String suffix, Team team, Persona... personas) {
    String name = ns.prefix(suffix);
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(toEmail(name))
                .withTeams(List.of(team.getId()))
                .withPersonas(Arrays.stream(personas).map(Persona::getEntityReference).toList())
                .withDefaultPersona(personas[0].getEntityReference()));
  }

  private static User patchUser(User user, String jsonPatch) {
    return JsonUtils.readValue(
        patchAndReturn(SdkClients.adminClient(), "/v1/users/" + user.getId(), jsonPatch),
        User.class);
  }

  /** The users change the persona's Users tab makes when its last user is removed. */
  private static void removeAllUsersFromPersona(Persona persona) {
    patchAndReturn(
        SdkClients.adminClient(),
        "/v1/personas/" + persona.getId(),
        "[{\"op\":\"replace\",\"path\":\"/users\",\"value\":[]}]");
  }

  private static void setPersonaUsers(Persona persona, User... users) {
    patchAndReturn(
        SdkClients.adminClient(),
        "/v1/personas/" + persona.getId(),
        "[{\"op\":\"add\",\"path\":\"/users\",\"value\":"
            + JsonUtils.pojoToJson(Arrays.stream(users).map(User::getEntityReference).toList())
            + "}]");
  }

  private static boolean recordsDeletedField(User user, String field) {
    return Stream.of(user.getChangeDescription(), user.getIncrementalChangeDescription())
        .filter(Objects::nonNull)
        .flatMap(change -> change.getFieldsDeleted().stream())
        .anyMatch(change -> field.equals(change.getName()));
  }

  private static String personaRefJson(Persona persona) {
    return JsonUtils.pojoToJson(persona.getEntityReference());
  }

  // JwtFilter resolves the caller by the email local part, so the name must equal it.
  private User createLoginUser(TestNamespace ns, String base) {
    String localPart = base + ns.shortPrefix();
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser().withName(localPart).withEmail(localPart + "@test.openmetadata.org"));
  }

  private Team createOwnedGroupTeam(
      TestNamespace ns, String suffix, User owner, UUID defaultPersonaId) {
    return SdkClients.adminClient()
        .teams()
        .create(
            new CreateTeam()
                .withName(ns.prefix(suffix))
                .withTeamType(TeamType.GROUP)
                .withOwners(List.of(owner.getEntityReference()))
                .withDefaultPersona(defaultPersonaId));
  }

  private static String setDefaultPersonaPatch(Persona persona) {
    return "[{\"op\":\"add\",\"path\":\"/defaultPersona\",\"value\":{\"id\":\""
        + persona.getId()
        + "\",\"type\":\"persona\"}}]";
  }

  private static void patch(User caller, String path, String jsonPatch) {
    clientFor(caller)
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, path, jsonPatch, JSON_PATCH_OPTIONS);
  }

  private static void patch(OpenMetadataClient client, String path, String jsonPatch) {
    client.getHttpClient().executeForString(HttpMethod.PATCH, path, jsonPatch, JSON_PATCH_OPTIONS);
  }

  private static String patchAndReturn(OpenMetadataClient client, String path, String jsonPatch) {
    return client
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, path, jsonPatch, JSON_PATCH_OPTIONS);
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static EntityReference defaultPersonaOf(Team team) {
    return SdkClients.adminClient()
        .teams()
        .get(team.getId().toString(), "defaultPersona")
        .getDefaultPersona();
  }

  private static EntityReference defaultPersonaOf(User user) {
    return SdkClients.adminClient()
        .users()
        .get(user.getId().toString(), "defaultPersona")
        .getDefaultPersona();
  }

  private static void assertForbidden(Executable request) {
    OpenMetadataException exception = assertThrows(OpenMetadataException.class, request);
    assertEquals(403, exception.getStatusCode(), exception.getMessage());
  }

  private String toEmail(String name) {
    String sanitized = name.replaceAll("[^a-zA-Z0-9._-]", "");
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    return sanitized + "@test.openmetadata.org";
  }
}
