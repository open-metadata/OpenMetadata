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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.ImageList;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Profile;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Integration tests for Team entity operations.
 *
 * <p>Extends BaseEntityIT to inherit all common entity tests. Adds team-specific tests for
 * hierarchy, users, roles, policies, and team types.
 *
 * <p>Migrated from: org.openmetadata.service.resources.teams.TeamResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class TeamResourceIT extends BaseEntityIT<Team, CreateTeam> {

  private static final String DIRECT_USER_ASSIGNMENT_ERROR =
      "Team is of type Department. Direct users can only be assigned to teams of type Group.";

  {
    supportsEntityStatus = false;
    supportsImportExport = true;
    supportsCreationAudit = true;
    supportsBatchImport = true;
    supportsRecursiveImport =
        true; // Team supports recursive import with hierarchical relationships
  }

  private static final Profile PROFILE =
      new Profile().withImages(new ImageList().withImage(URI.create("https://image.com")));

  private Team lastCreatedTeam;

  public TeamResourceIT() {
    supportsFollowers = false;
    supportsTags = false;
    supportsDomains = true;
    supportsDataProducts = false;
    supportsSoftDelete = true;
    supportsPatch = true;
    supportsOwners = true;
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected CreateTeam createMinimalRequest(TestNamespace ns) {
    return new CreateTeam()
        .withName(ns.prefix("team"))
        .withTeamType(TeamType.GROUP)
        .withProfile(PROFILE)
        .withDescription("Test team created by integration test");
  }

  @Override
  protected CreateTeam createRequest(String name, TestNamespace ns) {
    return new CreateTeam()
        .withName(name)
        .withTeamType(TeamType.GROUP)
        .withProfile(PROFILE)
        .withDescription("Test team");
  }

  @Override
  protected Team createEntity(CreateTeam createRequest) {
    return SdkClients.adminClient().teams().create(createRequest);
  }

  @Override
  protected Team getEntity(String id) {
    return SdkClients.adminClient().teams().get(id);
  }

  @Override
  protected Team getEntityByName(String fqn) {
    return SdkClients.adminClient().teams().getByName(fqn);
  }

  @Override
  protected Team patchEntity(String id, Team entity) {
    entity.setChildrenCount(null);
    entity.setUserCount(null);
    return SdkClients.adminClient().teams().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().teams().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().teams().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    SdkClients.adminClient()
        .teams()
        .delete(id, java.util.Map.of("hardDelete", "true", "recursive", "true"));
  }

  @Override
  protected String getEntityType() {
    return "team";
  }

  @Override
  protected void validateCreatedEntity(Team entity, CreateTeam createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertEquals(createRequest.getTeamType(), entity.getTeamType());
    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }
  }

  @Override
  protected Team getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().teams().get(id, fields);
  }

  @Override
  protected Team getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().teams().getByName(fqn, fields);
  }

  @Override
  protected Team getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().teams().get(id, null, "deleted");
  }

  @Override
  protected ListResponse<Team> listEntities(ListParams params) {
    return SdkClients.adminClient().teams().list(params);
  }

  // ===================================================================
  // TEAM-SPECIFIC TESTS
  // ===================================================================

  @Test
  void test_createTeamWithDifferentTypes(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    TeamType[] types = {
      TeamType.GROUP, TeamType.DEPARTMENT, TeamType.DIVISION, TeamType.BUSINESS_UNIT
    };

    for (TeamType type : types) {
      CreateTeam create =
          new CreateTeam()
              .withName(ns.prefix("team_" + type.value()))
              .withTeamType(type)
              .withDescription("Team of type " + type.value());

      Team team = createEntity(create);
      assertEquals(type, team.getTeamType());
    }
  }

  @Test
  void test_createOrganizationNotAllowed(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("org_test"))
            .withTeamType(TeamType.ORGANIZATION)
            .withDescription("Organization team");

    assertThrows(
        Exception.class,
        () -> createEntity(create),
        "Creating an Organization team should not be allowed");
  }

  @Test
  void test_deleteOrganizationNotAllowed(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team org = client.teams().getByName("Organization");
    assertNotNull(org);

    assertThrows(
        Exception.class,
        () -> deleteEntity(org.getId().toString()),
        "Deleting the Organization team should not be allowed");
  }

  @Test
  void test_createTeamWithUsers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    User user1 = createTestUser(ns, "teamUser1");
    User user2 = createTestUser(ns, "teamUser2");

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithUsers"))
            .withTeamType(TeamType.GROUP)
            .withUsers(List.of(user1.getId(), user2.getId()))
            .withDescription("Team with users");

    Team team = createEntity(create);
    assertNotNull(team.getId());

    Team fetched = client.teams().get(team.getId().toString(), "users");
    assertNotNull(fetched.getUsers());
    assertEquals(2, fetched.getUsers().size());
  }

  @Test
  void test_departmentRejectsDirectUsersOnCreate(TestNamespace ns) {
    User user = createTestUser(ns, "departmentCreateUser");
    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("departmentWithUsers"))
            .withTeamType(TeamType.DEPARTMENT)
            .withUsers(List.of(user.getId()))
            .withDescription("Department cannot have direct users");

    Exception exception = assertThrows(Exception.class, () -> createEntity(create));

    assertEquals(DIRECT_USER_ASSIGNMENT_ERROR, exception.getMessage());
  }

  @Test
  void test_putCreateDepartmentRejectsDirectUsers(TestNamespace ns) {
    User user = createTestUser(ns, "departmentPutCreateUser");
    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("departmentPutWithUsers"))
            .withTeamType(TeamType.DEPARTMENT)
            .withUsers(List.of(user.getId()))
            .withDescription("Department cannot have direct users");

    Exception exception =
        assertThrows(
            Exception.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(HttpMethod.PUT, "/v1/teams", create, Team.class));

    assertEquals(DIRECT_USER_ASSIGNMENT_ERROR, exception.getMessage());
  }

  /** SCIM links a team to an identity provider group through its external id. */
  @Test
  void test_externalIdIsStoredAndKeptByPut(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team = createEntity(createRequest(ns.prefix("externalIdTeam"), ns));
    String teamPath = "/v1/teams/" + team.getId();

    client
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, teamPath, addOp("/externalId", "idp-group-1"));
    Team linked = client.teams().get(team.getId().toString());
    assertEquals("idp-group-1", linked.getExternalId());
    assertTrue(linked.getVersion() > team.getVersion());

    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/teams",
            createRequest(team.getName(), ns).withDescription("edited by PUT"),
            Team.class);
    Team afterPut = client.teams().get(team.getId().toString());
    assertEquals("edited by PUT", afterPut.getDescription());
    assertEquals("idp-group-1", afterPut.getExternalId());

    client.getHttpClient().executeForString(HttpMethod.PATCH, teamPath, removeOp("/externalId"));
    assertNull(client.teams().get(team.getId().toString()).getExternalId());
  }

  @Test
  void test_createAndPutCarryExternalId(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team =
        createEntity(
            createRequest(ns.prefix("externalIdCreate"), ns).withExternalId("idp-group-a"));
    assertEquals("idp-group-a", client.teams().get(team.getId().toString()).getExternalId());

    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/teams",
            createRequest(team.getName(), ns).withExternalId("idp-group-b"),
            Team.class);
    assertEquals("idp-group-b", client.teams().get(team.getId().toString()).getExternalId());
  }

  @Test
  void test_departmentRejectsDirectUsersOnPatch(TestNamespace ns) {
    Team department =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("departmentPatch"))
                .withTeamType(TeamType.DEPARTMENT)
                .withDescription("Department cannot have direct users"));
    User user = createTestUser(ns, "departmentPatchUser");

    Team update = SdkClients.adminClient().teams().get(department.getId().toString(), "users");
    update.setUsers(List.of(user.getEntityReference()));

    Exception exception =
        assertThrows(Exception.class, () -> patchEntity(update.getId().toString(), update));

    assertEquals(DIRECT_USER_ASSIGNMENT_ERROR, exception.getMessage());
  }

  @Test
  void test_departmentCanUpdateMetadataWithoutChangingUsers(TestNamespace ns) {
    Team department =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("departmentMetadata"))
                .withTeamType(TeamType.DEPARTMENT)
                .withDescription("Initial description"));
    department.setDescription("Updated description");

    Team updated =
        SdkClients.adminClient().teams().update(department.getId().toString(), department);

    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_userCannotBeAssignedToDepartment(TestNamespace ns) {
    Team department =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("departmentUser"))
                .withTeamType(TeamType.DEPARTMENT)
                .withDescription("Department cannot have direct users"));
    CreateUser create =
        new CreateUser()
            .withName(ns.prefix("assignedDepartmentUser"))
            .withEmail(toValidEmail(ns.prefix("assignedDepartmentUser")))
            .withTeams(List.of(department.getId()));

    Exception exception =
        assertThrows(Exception.class, () -> SdkClients.adminClient().users().create(create));

    assertEquals(DIRECT_USER_ASSIGNMENT_ERROR, exception.getMessage());
  }

  @Test
  void test_departmentRejectsBulkUserAddition(TestNamespace ns) {
    Team department =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("departmentBulk"))
                .withTeamType(TeamType.DEPARTMENT)
                .withDescription("Department cannot have direct users"));
    User user = createTestUser(ns, "departmentBulkUser");
    BulkAssets request = new BulkAssets().withAssets(List.of(user.getEntityReference()));

    Exception exception =
        assertThrows(
            Exception.class,
            () -> bulkAddAssetsWithResult(SdkClients.adminClient(), department.getName(), request));

    assertEquals(DIRECT_USER_ASSIGNMENT_ERROR, exception.getMessage());
  }

  @Test
  void test_userCannotBeUpdatedToDepartment(TestNamespace ns) {
    Team department =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("departmentUserUpdate"))
                .withTeamType(TeamType.DEPARTMENT)
                .withDescription("Department cannot have direct users"));
    User user = createTestUser(ns, "departmentUserUpdate");
    User update = SdkClients.adminClient().users().get(user.getId().toString(), "teams");
    update.setTeams(List.of(department.getEntityReference()));

    Exception exception =
        assertThrows(
            Exception.class,
            () -> SdkClients.adminClient().users().update(user.getId().toString(), update));

    assertEquals(DIRECT_USER_ASSIGNMENT_ERROR, exception.getMessage());
  }

  @Test
  void test_groupCanUpdateUsers(TestNamespace ns) {
    Team group =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("groupUpdateUsers"))
                .withTeamType(TeamType.GROUP)
                .withDescription("Group can update direct users"));
    User user = createTestUser(ns, "groupUpdateUser");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/teams/" + group.getId() + "/users",
            List.of(user.getEntityReference()),
            null);

    Team updated = SdkClients.adminClient().teams().get(group.getId().toString(), "users");
    assertTrue(updated.getUsers().stream().anyMatch(member -> member.getId().equals(user.getId())));
  }

  @Test
  void test_updateTeamUsersRecordsOnlyMembershipChanges(TestNamespace ns) throws Exception {
    User kept = createTestUser(ns, "usersPutKept");
    User removed = createTestUser(ns, "usersPutRemoved");
    User added = createTestUser(ns, "usersPutAdded");
    Team group =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("usersPutChanges"))
                .withTeamType(TeamType.GROUP)
                .withUsers(List.of(kept.getId(), removed.getId()))
                .withDescription("Team users PUT records only what changed"));
    List<EntityReference> members = List.of(kept.getEntityReference(), added.getEntityReference());

    JsonNode changed = putTeamUsers(group, members);
    JsonNode unchanged = putTeamUsers(group, members);

    assertEquals(List.of(added.getId().toString()), changedUserIds(changed, "fieldsAdded"));
    assertEquals(List.of(removed.getId().toString()), changedUserIds(changed, "fieldsDeleted"));
    assertEquals("entityNoChange", unchanged.path("eventType").asText());
  }

  private JsonNode putTeamUsers(Team team, List<EntityReference> users) throws Exception {
    return PATCH_MAPPER.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.PUT, "/v1/teams/" + team.getId() + "/users", users, null));
  }

  private List<String> changedUserIds(JsonNode changeEvent, String changeList) throws Exception {
    List<String> ids = new ArrayList<>();
    for (JsonNode change : changeEvent.at("/changeDescription/" + changeList)) {
      JsonNode value = change.has("newValue") ? change.get("newValue") : change.get("oldValue");
      JsonNode users = value.isTextual() ? PATCH_MAPPER.readTree(value.asText()) : value;
      users.forEach(user -> ids.add(user.path("id").asText()));
    }
    return ids;
  }

  @Test
  void test_groupCanRemoveUser(TestNamespace ns) {
    User user = createTestUser(ns, "groupRemoveUser");
    Team group =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("groupRemoveUser"))
                .withTeamType(TeamType.GROUP)
                .withUsers(List.of(user.getId()))
                .withDescription("Group can remove direct users"));

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE, "/v1/teams/" + group.getId() + "/users/" + user.getId(), null, null);

    Team updated = SdkClients.adminClient().teams().get(group.getId().toString(), "users");
    assertTrue(
        updated.getUsers() == null
            || updated.getUsers().stream()
                .noneMatch(member -> member.getId().equals(user.getId())));
  }

  @Test
  void test_userCountStaleAfterMemberSoftDeleted(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    User user = createTestUser(ns, "staleCountUser");

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("staleCountTeam"))
            .withTeamType(TeamType.GROUP)
            .withUsers(List.of(user.getId()))
            .withDescription("Repro: userCount stays inflated after a member is soft-deleted");

    Team team = createEntity(create);
    String teamId = team.getId().toString();

    Team before = client.teams().get(teamId, "users,userCount");
    assertEquals(1, before.getUsers().size());
    assertEquals(1, before.getUserCount());

    client.users().delete(user.getId().toString());

    Team after = client.teams().get(teamId, "users,userCount");
    int visibleMembers = after.getUsers() == null ? 0 : after.getUsers().size();
    assertEquals(0, visibleMembers, "Soft-deleted member must not appear in the team's users list");
    assertEquals(
        visibleMembers,
        after.getUserCount(),
        "userCount must match the visible users after a member is soft-deleted");
  }

  @Test
  void test_createTeamWithDefaultRoles(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    UUID roleId = dataStewardRole().getId();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithRoles"))
            .withTeamType(TeamType.GROUP)
            .withDefaultRoles(List.of(roleId))
            .withDescription("Team with default roles");

    Team team = createEntity(create);
    assertNotNull(team.getId());

    Team fetched = client.teams().get(team.getId().toString(), "defaultRoles");
    assertNotNull(fetched.getDefaultRoles());
    assertTrue(fetched.getDefaultRoles().size() >= 1);
    assertTrue(fetched.getDefaultRoles().stream().anyMatch(r -> r.getId().equals(roleId)));
  }

  @Test
  void test_createTeamWithPolicies(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    UUID policy1Id = shared().POLICY1.getId();
    UUID policy2Id = shared().POLICY2.getId();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithPolicies"))
            .withTeamType(TeamType.GROUP)
            .withPolicies(List.of(policy1Id, policy2Id))
            .withDescription("Team with policies");

    Team team = createEntity(create);
    assertNotNull(team.getId());

    Team fetched = client.teams().get(team.getId().toString(), "policies");
    assertNotNull(fetched.getPolicies());
    assertEquals(2, fetched.getPolicies().size());
  }

  @Test
  void test_createTeamWithProfile(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithProfile"))
            .withTeamType(TeamType.GROUP)
            .withProfile(PROFILE)
            .withDescription("Team with profile");

    Team team = createEntity(create);
    assertNotNull(team.getProfile());
    assertNotNull(team.getProfile().getImages());
  }

  @Test
  void test_createTeamWithEmail(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String email = toValidEmail(ns.prefix("emailTeam"));
    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithEmail"))
            .withTeamType(TeamType.GROUP)
            .withEmail(email)
            .withDescription("Team with email");

    Team team = createEntity(create);
    assertEquals(email, team.getEmail());
  }

  private String toValidEmail(String name) {
    String sanitized = name.replaceAll("[^a-zA-Z0-9._-]", "");
    sanitized = sanitized.replaceAll("^\\.+|\\.+$", "");
    sanitized = sanitized.replaceAll("\\.{2,}", ".");
    sanitized = sanitized.replaceAll("_{2,}", "_");
    sanitized = sanitized.replaceAll("-{2,}", "-");
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    return sanitized + "@openmetadata.org";
  }

  @Test
  void test_createTeamIsJoinable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam createJoinable =
        new CreateTeam()
            .withName(ns.prefix("joinableTeam"))
            .withTeamType(TeamType.GROUP)
            .withIsJoinable(true)
            .withDescription("Joinable team");

    Team joinableTeam = createEntity(createJoinable);
    assertTrue(joinableTeam.getIsJoinable());

    CreateTeam createNotJoinable =
        new CreateTeam()
            .withName(ns.prefix("notJoinableTeam"))
            .withTeamType(TeamType.GROUP)
            .withIsJoinable(false)
            .withDescription("Not joinable team");

    Team notJoinableTeam = createEntity(createNotJoinable);
    assertFalse(notJoinableTeam.getIsJoinable());
  }

  @Test
  void test_teamHierarchy_parentChild(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team orgTeam = client.teams().getByName("Organization");

    CreateTeam createBu =
        new CreateTeam()
            .withName(ns.prefix("bu"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("Business unit");

    Team bu = createEntity(createBu);
    assertNotNull(bu.getId());

    CreateTeam createDiv =
        new CreateTeam()
            .withName(ns.prefix("div"))
            .withTeamType(TeamType.DIVISION)
            .withParents(List.of(bu.getId()))
            .withDescription("Division under BU");

    Team div = createEntity(createDiv);

    CreateTeam createDept =
        new CreateTeam()
            .withName(ns.prefix("dept"))
            .withTeamType(TeamType.DEPARTMENT)
            .withParents(List.of(div.getId()))
            .withDescription("Department under division");

    Team dept = createEntity(createDept);

    Team fetchedBu = client.teams().get(bu.getId().toString(), "children");
    assertNotNull(fetchedBu.getChildren());
    assertTrue(fetchedBu.getChildren().stream().anyMatch(c -> c.getId().equals(div.getId())));

    Team fetchedDiv = client.teams().get(div.getId().toString(), "parents,children");
    assertNotNull(fetchedDiv.getParents());
    assertTrue(fetchedDiv.getParents().stream().anyMatch(p -> p.getId().equals(bu.getId())));
    assertNotNull(fetchedDiv.getChildren());
    assertTrue(fetchedDiv.getChildren().stream().anyMatch(c -> c.getId().equals(dept.getId())));
  }

  @Test
  void test_descendantTeams_recursiveSubtree(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    UUID orgId = client.teams().getByName("Organization").getId();

    Team bu =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("dbu"))
                .withTeamType(TeamType.BUSINESS_UNIT)
                .withParents(List.of(orgId)));
    Team div =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("ddiv"))
                .withTeamType(TeamType.DIVISION)
                .withParents(List.of(bu.getId())));
    Team dept =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("ddept"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(div.getId())));
    Team group =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("dgrp"))
                .withTeamType(TeamType.GROUP)
                .withParents(List.of(dept.getId())));

    // descendantTeams is the whole subtree below the team (recursive), excluding itself and any
    // ancestor. For the Division that is the Department plus the nested Group.
    Team fetchedDiv = client.teams().get(div.getId().toString(), "descendantTeams");
    assertNotNull(fetchedDiv.getDescendantTeams());
    List<UUID> descendantIds =
        fetchedDiv.getDescendantTeams().stream().map(EntityReference::getId).toList();
    assertTrue(descendantIds.contains(dept.getId()), "descendants should include the Department");
    assertTrue(
        descendantIds.contains(group.getId()), "descendants should include the nested Group");
    assertFalse(descendantIds.contains(div.getId()), "descendants must exclude the team itself");
    assertFalse(descendantIds.contains(bu.getId()), "descendants must exclude ancestors");

    // A Group (leaf) team has no descendant teams.
    Team fetchedGroup = client.teams().get(group.getId().toString(), "descendantTeams");
    assertNotNull(fetchedGroup.getDescendantTeams());
    assertTrue(
        fetchedGroup.getDescendantTeams().isEmpty(), "a leaf Group team has no descendant teams");
  }

  @Test
  void test_descendantTeams_diamondHierarchyDedupes(TestNamespace ns) {
    // Teams form a DAG: a Department can have multiple parents. A team reachable through more than
    // one path (a diamond) must be listed once, not once per path.
    OpenMetadataClient client = SdkClients.adminClient();
    UUID orgId = client.teams().getByName("Organization").getId();

    Team bu =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("diamond-bu"))
                .withTeamType(TeamType.BUSINESS_UNIT)
                .withParents(List.of(orgId)));
    Team div1 =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("diamond-div1"))
                .withTeamType(TeamType.DIVISION)
                .withParents(List.of(bu.getId())));
    Team div2 =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("diamond-div2"))
                .withTeamType(TeamType.DIVISION)
                .withParents(List.of(bu.getId())));
    Team dept =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("diamond-dept"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(div1.getId(), div2.getId())));

    Team fetchedBu = client.teams().get(bu.getId().toString(), "descendantTeams");
    assertNotNull(fetchedBu.getDescendantTeams());
    List<UUID> descendantIds =
        fetchedBu.getDescendantTeams().stream().map(EntityReference::getId).toList();
    assertTrue(descendantIds.contains(div1.getId()));
    assertTrue(descendantIds.contains(div2.getId()));
    assertEquals(
        1,
        descendantIds.stream().filter(id -> id.equals(dept.getId())).count(),
        "the shared Department must appear exactly once despite two parent paths");
  }

  @Test
  void test_invalidHierarchy_groupCannotHaveChildren(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam createGroup =
        new CreateTeam()
            .withName(ns.prefix("groupParent"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Group team");

    Team group = createEntity(createGroup);

    CreateTeam createChild =
        new CreateTeam()
            .withName(ns.prefix("childOfGroup"))
            .withTeamType(TeamType.GROUP)
            .withChildren(List.of(group.getId()))
            .withDescription("Child of group");

    assertThrows(
        Exception.class, () -> createEntity(createChild), "Groups cannot have team children");
  }

  @Test
  void test_invalidHierarchy_departmentCannotBeParentOfDivision(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam createDept =
        new CreateTeam()
            .withName(ns.prefix("deptParent"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDescription("Department team");

    Team dept = createEntity(createDept);

    CreateTeam createDiv =
        new CreateTeam()
            .withName(ns.prefix("divUnderDept"))
            .withTeamType(TeamType.DIVISION)
            .withParents(List.of(dept.getId()))
            .withDescription("Division under department");

    assertThrows(
        Exception.class, () -> createEntity(createDiv), "Department cannot be parent of Division");
  }

  @Test
  void test_updateTeamDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create = createMinimalRequest(ns);
    Team team = createEntity(create);

    team.setDisplayName("Updated Team Name");
    Team updated = patchEntity(team.getId().toString(), team);

    assertEquals("Updated Team Name", updated.getDisplayName());
  }

  @Test
  void test_updateTeamDescription(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create = createMinimalRequest(ns);
    Team team = createEntity(create);

    team.setDescription("Updated description");
    Team updated = patchEntity(team.getId().toString(), team);

    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_updateTeamIsJoinable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("joinableUpdate"))
            .withTeamType(TeamType.GROUP)
            .withIsJoinable(false)
            .withDescription("Initially not joinable");

    Team team = createEntity(create);
    assertFalse(team.getIsJoinable());

    team.setIsJoinable(true);
    Team updated = patchEntity(team.getId().toString(), team);

    assertTrue(updated.getIsJoinable());
  }

  @Test
  void test_addUserToTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("addUserTeam"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team to add user");

    Team team = createEntity(create);

    User user = createTestUser(ns, "addedUser");

    Team fetched = client.teams().get(team.getId().toString(), "users");
    fetched.setUsers(List.of(user.getEntityReference()));
    Team updated = patchEntity(fetched.getId().toString(), fetched);

    Team verifyFetch = client.teams().get(updated.getId().toString(), "users");
    assertNotNull(verifyFetch.getUsers());
    assertTrue(verifyFetch.getUsers().stream().anyMatch(u -> u.getId().equals(user.getId())));
  }

  @Test
  void test_addDefaultRoleToTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("addRoleTeam"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team to add role");

    Team team = createEntity(create);

    EntityReference roleRef = dataStewardRole().getEntityReference();

    Team fetched = client.teams().get(team.getId().toString(), "defaultRoles");
    fetched.setDefaultRoles(List.of(roleRef));
    Team updated = patchEntity(fetched.getId().toString(), fetched);

    Team verifyFetch = client.teams().get(updated.getId().toString(), "defaultRoles");
    assertNotNull(verifyFetch.getDefaultRoles());
    assertTrue(
        verifyFetch.getDefaultRoles().stream().anyMatch(r -> r.getId().equals(roleRef.getId())));
  }

  @Test
  void test_addPolicyToTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("addPolicyTeam"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team to add policy");

    Team team = createEntity(create);

    EntityReference policyRef = shared().POLICY1.getEntityReference();

    Team fetched = client.teams().get(team.getId().toString(), "policies");
    fetched.setPolicies(List.of(policyRef));
    Team updated = patchEntity(fetched.getId().toString(), fetched);

    Team verifyFetch = client.teams().get(updated.getId().toString(), "policies");
    assertNotNull(verifyFetch.getPolicies());
    assertTrue(
        verifyFetch.getPolicies().stream().anyMatch(p -> p.getId().equals(policyRef.getId())));
  }

  @Test
  void test_updateTeamEmail(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("emailUpdate"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team for email update");

    Team team = createEntity(create);
    assertNull(team.getEmail());

    String newEmail = toValidEmail("updated_" + ns.prefix("team"));
    team.setEmail(newEmail);
    Team updated = patchEntity(team.getId().toString(), team);

    assertEquals(newEmail, updated.getEmail());
  }

  @Test
  void test_deleteTeamRecursive(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team orgTeam = client.teams().getByName("Organization");

    CreateTeam createBu =
        new CreateTeam()
            .withName(ns.prefix("deleteBu"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("BU for delete test");

    Team bu = createEntity(createBu);

    CreateTeam createDiv =
        new CreateTeam()
            .withName(ns.prefix("deleteDiv"))
            .withTeamType(TeamType.DIVISION)
            .withParents(List.of(bu.getId()))
            .withDescription("Division for delete test");

    Team div = createEntity(createDiv);

    hardDeleteEntity(bu.getId().toString());

    String buId = bu.getId().toString();
    assertThrows(Exception.class, () -> getEntity(buId), "Parent team should be deleted");

    String divId = div.getId().toString();
    assertThrows(Exception.class, () -> getEntity(divId), "Child team should be cascade deleted");
  }

  @Test
  void test_hardDeleteRecursive_threeLevelHierarchy_deletesEveryTeam(TestNamespace ns) {
    // The middle team's cleanup used to read the children loaded before the cascade deleted them,
    // and 404ed on the grandchild, leaving the top of the hierarchy behind.
    Team orgTeam = SdkClients.adminClient().teams().getByName("Organization");
    Team bu =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deepDeleteBu"))
                .withTeamType(TeamType.BUSINESS_UNIT)
                .withParents(List.of(orgTeam.getId())));
    Team div =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deepDeleteDiv"))
                .withTeamType(TeamType.DIVISION)
                .withParents(List.of(bu.getId())));
    Team dept =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deepDeleteDept"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(div.getId())));

    hardDeleteEntity(bu.getId().toString());

    String buId = bu.getId().toString();
    String divId = div.getId().toString();
    String deptId = dept.getId().toString();
    assertThrows(
        Exception.class, () -> getEntityIncludeDeleted(buId), "Business unit should be deleted");
    assertThrows(
        Exception.class, () -> getEntityIncludeDeleted(divId), "Division should be deleted");
    assertThrows(
        Exception.class, () -> getEntityIncludeDeleted(deptId), "Department should be deleted");
  }

  @Test
  void test_softDeleteAndRestoreTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create = createMinimalRequest(ns);
    Team team = createEntity(create);
    String teamId = team.getId().toString();

    deleteEntity(teamId);

    assertThrows(
        Exception.class, () -> getEntity(teamId), "Deleted team should not be retrievable");

    Team deleted = getEntityIncludeDeleted(teamId);
    assertTrue(deleted.getDeleted());

    restoreEntity(teamId);

    Team restored = getEntity(teamId);
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_teamVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create = createMinimalRequest(ns);
    Team team = createEntity(create);
    assertEquals(0.1, team.getVersion(), 0.001);

    team.setDescription("Updated description v1");
    Team v2 = patchEntity(team.getId().toString(), team);
    assertEquals(0.2, v2.getVersion(), 0.001);

    v2.setDescription("Updated description v2");
    Team v3 = patchEntity(v2.getId().toString(), v2);
    assertTrue(v3.getVersion() >= 0.2);

    var history = client.teams().getVersionList(team.getId());
    assertNotNull(history);
    assertNotNull(history.getVersions());
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void test_teamWithDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String domainFqn = testDomain().getFullyQualifiedName();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithDomain"))
            .withTeamType(TeamType.GROUP)
            .withDomains(List.of(domainFqn))
            .withDescription("Team with domain");

    Team team = createEntity(create);
    assertNotNull(team.getId());

    Team fetched = client.teams().get(team.getId().toString(), "domains");
    assertNotNull(fetched.getDomains());
    assertFalse(fetched.getDomains().isEmpty());
    assertTrue(
        fetched.getDomains().stream().anyMatch(d -> d.getFullyQualifiedName().equals(domainFqn)));
  }

  @Test
  void test_inheritedRoles(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team orgTeam = client.teams().getByName("Organization", "defaultRoles");

    CreateTeam createDept =
        new CreateTeam()
            .withName(ns.prefix("inheritDept"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDescription("Department to check role inheritance");

    Team dept = createEntity(createDept);

    Team fetchedDept = client.teams().get(dept.getId().toString(), "defaultRoles");
    assertNotNull(fetchedDept.getInheritedRoles());
    assertTrue(fetchedDept.getInheritedRoles().size() >= 1);
  }

  @Test
  void test_teamsDefaultToOrganizationParent(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("noParentTeam"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDescription("Team without explicit parent");

    Team team = createEntity(create);

    Team fetched = client.teams().get(team.getId().toString(), "parents");
    assertNotNull(fetched.getParents());
    assertTrue(fetched.getParents().stream().anyMatch(p -> p.getName().equals("Organization")));
  }

  @Test
  void test_listTeams(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 3; i++) {
      CreateTeam create =
          new CreateTeam()
              .withName(ns.prefix("listTeam" + i))
              .withTeamType(TeamType.GROUP)
              .withDescription("Team for list test");
      createEntity(create);
    }

    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<Team> response = listEntities(params);

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 3);
  }

  @Test
  void test_listTeamsWithParentTeamFilter(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create parent team
    CreateTeam createParent =
        new CreateTeam()
            .withName(ns.prefix("parentForList"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDescription("Parent team for filter test");
    Team parent = createEntity(createParent);

    // Create child teams
    CreateTeam createChild1 =
        new CreateTeam()
            .withName(ns.prefix("child1ForList"))
            .withTeamType(TeamType.GROUP)
            .withParents(List.of(parent.getId()))
            .withDescription("Child 1");
    Team child1 = createEntity(createChild1);

    CreateTeam createChild2 =
        new CreateTeam()
            .withName(ns.prefix("child2ForList"))
            .withTeamType(TeamType.GROUP)
            .withParents(List.of(parent.getId()))
            .withDescription("Child 2");
    Team child2 = createEntity(createChild2);

    // List teams with parent filter
    ListParams params = new ListParams();
    params.setLimit(100);
    params.addFilter("parentTeam", parent.getName());
    ListResponse<Team> response = listEntities(params);

    assertNotNull(response.getData());
    assertEquals(2, response.getData().size());
    assertTrue(response.getData().stream().anyMatch(t -> t.getId().equals(child1.getId())));
    assertTrue(response.getData().stream().anyMatch(t -> t.getId().equals(child2.getId())));
  }

  @Test
  void test_inheritDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create parent team with domain
    String domainFqn = testDomain().getFullyQualifiedName();
    CreateTeam createParent =
        new CreateTeam()
            .withName(ns.prefix("parentWithDomain"))
            .withTeamType(TeamType.DEPARTMENT)
            .withDomains(List.of(domainFqn))
            .withDescription("Parent with domain");
    Team parent = createEntity(createParent);

    // Create child team without domain - should inherit from parent
    CreateTeam createChild =
        new CreateTeam()
            .withName(ns.prefix("childInheritDomain"))
            .withTeamType(TeamType.GROUP)
            .withParents(List.of(parent.getId()))
            .withDescription("Child without explicit domain");
    Team child = createEntity(createChild);

    // Fetch child with domains field
    Team fetchedChild = client.teams().get(child.getId().toString(), "domains");
    assertNotNull(fetchedChild.getDomains());
    assertFalse(fetchedChild.getDomains().isEmpty());
    assertTrue(
        fetchedChild.getDomains().stream()
            .anyMatch(d -> d.getFullyQualifiedName().equals(domainFqn)));
  }

  @Test
  void test_updateTeamParent(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team orgTeam = client.teams().getByName("Organization");

    // Create two business units
    CreateTeam createBu1 =
        new CreateTeam()
            .withName(ns.prefix("bu1ForParentUpdate"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("BU 1");
    Team bu1 = createEntity(createBu1);

    CreateTeam createBu2 =
        new CreateTeam()
            .withName(ns.prefix("bu2ForParentUpdate"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("BU 2");
    Team bu2 = createEntity(createBu2);

    // Create division under bu1
    CreateTeam createDiv =
        new CreateTeam()
            .withName(ns.prefix("divForParentUpdate"))
            .withTeamType(TeamType.DIVISION)
            .withParents(List.of(bu1.getId()))
            .withDescription("Division under BU1");
    Team div = createEntity(createDiv);

    // Verify initial parent
    Team fetchedDiv = client.teams().get(div.getId().toString(), "parents");
    assertTrue(fetchedDiv.getParents().stream().anyMatch(p -> p.getId().equals(bu1.getId())));

    // Update division parent from bu1 to bu2
    fetchedDiv.setParents(List.of(bu2.getEntityReference()));
    Team updated = patchEntity(fetchedDiv.getId().toString(), fetchedDiv);

    // Verify parent changed
    Team verifyDiv = client.teams().get(updated.getId().toString(), "parents");
    assertTrue(verifyDiv.getParents().stream().anyMatch(p -> p.getId().equals(bu2.getId())));
    assertFalse(verifyDiv.getParents().stream().anyMatch(p -> p.getId().equals(bu1.getId())));
  }

  @Test
  void test_listTeams_ownsEntityTypeFilter_preservesDomainsAndFiltersOwns(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    String domainFqn = testDomain().getFullyQualifiedName();
    CreateTeam createTeam =
        new CreateTeam()
            .withName(ns.prefix("ownsFilterTeam"))
            .withTeamType(TeamType.GROUP)
            .withDomains(List.of(domainFqn))
            .withDescription("Team for ownsEntityType filter regression test (#28381)");
    Team team = createEntity(createTeam);

    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    CreatePipeline createPipeline =
        new CreatePipeline()
            .withName(ns.prefix("ownedPipeline"))
            .withService(service.getFullyQualifiedName())
            .withOwners(List.of(team.getEntityReference()));
    Pipeline pipeline = client.pipelines().create(createPipeline);

    ListParams params = new ListParams();
    params.setLimit(1000000);
    params.setFields("owns,domains");
    params.addFilter("ownsEntityType", "pipeline");
    ListResponse<Team> response = listEntities(params);

    Team listed =
        response.getData().stream()
            .filter(t -> t.getId().equals(team.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(listed, "Team must be present in the list response");

    // Regression guard (#28381): the ownsEntityType filter must not drop relationship-bulk
    // fields like domains, which Team populates only via the batched relationship fetch.
    assertNotNull(
        listed.getDomains(), "domains must not be dropped when the ownsEntityType filter is set");
    assertTrue(
        listed.getDomains().stream().anyMatch(d -> d.getFullyQualifiedName().equals(domainFqn)),
        "Team domains should be preserved alongside the ownsEntityType filter");

    assertNotNull(listed.getOwns(), "owns should be populated");
    assertTrue(
        listed.getOwns().stream().anyMatch(o -> o.getId().equals(pipeline.getId())),
        "owns should include the owned pipeline");
    assertTrue(
        listed.getOwns().stream().allMatch(o -> "pipeline".equals(o.getType())),
        "owns should contain only pipelines when ownsEntityType=pipeline");
  }

  @Test
  void test_teamWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("teamWithOwner"))
            .withTeamType(TeamType.GROUP)
            .withOwners(List.of(testUser1().getEntityReference()))
            .withDescription("Team with owner");

    Team team = createEntity(create);
    assertNotNull(team.getId());

    // Fetch with owners field
    Team fetched = client.teams().get(team.getId().toString(), "owners");
    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());
    assertEquals(testUser1().getId(), fetched.getOwners().get(0).getId());
  }

  @Test
  void test_departmentCanHaveMultipleParents(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team orgTeam = client.teams().getByName("Organization");

    // Create two divisions
    CreateTeam createDiv1 =
        new CreateTeam()
            .withName(ns.prefix("div1MultiParent"))
            .withTeamType(TeamType.DIVISION)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("Division 1");
    Team div1 = createEntity(createDiv1);

    CreateTeam createDiv2 =
        new CreateTeam()
            .withName(ns.prefix("div2MultiParent"))
            .withTeamType(TeamType.DIVISION)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("Division 2");
    Team div2 = createEntity(createDiv2);

    // Create department with multiple parents
    CreateTeam createDept =
        new CreateTeam()
            .withName(ns.prefix("deptMultiParent"))
            .withTeamType(TeamType.DEPARTMENT)
            .withParents(List.of(div1.getId(), div2.getId()))
            .withDescription("Department with multiple parents");
    Team dept = createEntity(createDept);

    // Verify department has both parents
    Team fetched = client.teams().get(dept.getId().toString(), "parents");
    assertNotNull(fetched.getParents());
    assertEquals(2, fetched.getParents().size());
    assertTrue(fetched.getParents().stream().anyMatch(p -> p.getId().equals(div1.getId())));
    assertTrue(fetched.getParents().stream().anyMatch(p -> p.getId().equals(div2.getId())));
  }

  @Test
  void test_businessUnitCanOnlyHaveOneParent(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Team orgTeam = client.teams().getByName("Organization");

    // Create first BU
    CreateTeam createBu1 =
        new CreateTeam()
            .withName(ns.prefix("bu1SingleParent"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withParents(List.of(orgTeam.getId()))
            .withDescription("BU 1");
    Team bu1 = createEntity(createBu1);

    // Try to create BU with multiple parents - should fail
    CreateTeam createBu2 =
        new CreateTeam()
            .withName(ns.prefix("buInvalidMultiParent"))
            .withTeamType(TeamType.BUSINESS_UNIT)
            .withParents(List.of(orgTeam.getId(), bu1.getId()))
            .withDescription("BU with multiple parents - invalid");

    assertThrows(
        Exception.class, () -> createEntity(createBu2), "Business Unit can only have one parent");
  }

  @Test
  void test_bulkAddRemoveAssets(TestNamespace ns) {
    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("bulkAssetsTeam"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team for bulk assets test");

    Team team = createEntity(create);

    User user1 = createTestUser(ns, "bulkUser1");
    User user2 = createTestUser(ns, "bulkUser2");
    User user3 = createTestUser(ns, "bulkUser3");

    BulkAssets addRequest =
        new BulkAssets()
            .withAssets(
                List.of(
                    user1.getEntityReference(),
                    user2.getEntityReference(),
                    user3.getEntityReference()));

    BulkOperationResult addResult =
        bulkAddAssetsWithResult(SdkClients.adminClient(), team.getName(), addRequest);

    assertNotNull(addResult);
    assertEquals(3, addResult.getNumberOfRowsProcessed());
    assertEquals(3, addResult.getNumberOfRowsPassed());

    Team fetched = SdkClients.adminClient().teams().get(team.getId().toString(), "users");
    assertNotNull(fetched.getUsers());
    assertEquals(3, fetched.getUsers().size());

    BulkAssets removeRequest =
        new BulkAssets()
            .withAssets(
                List.of(
                    user1.getEntityReference(),
                    user2.getEntityReference(),
                    user3.getEntityReference()));

    BulkOperationResult removeResult =
        bulkRemoveAssetsWithResult(SdkClients.adminClient(), team.getName(), removeRequest);

    assertNotNull(removeResult);
    assertEquals(3, removeResult.getNumberOfRowsProcessed());
    assertEquals(3, removeResult.getNumberOfRowsPassed());

    Team fetchedAfterRemove =
        SdkClients.adminClient().teams().get(team.getId().toString(), "users");
    assertTrue(fetchedAfterRemove.getUsers() == null || fetchedAfterRemove.getUsers().isEmpty());
  }

  @Test
  void test_bulkAddAssets_permissionDenied(TestNamespace ns) {
    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix("bulkAssetsPermTeam"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team for permission test");

    Team team = createEntity(create);

    User user1 = createTestUser(ns, "permUser1");

    BulkAssets addRequest = new BulkAssets().withAssets(List.of(user1.getEntityReference()));

    // testUserClient has no admin/special roles - should get 403 for EDIT_USERS operation
    ForbiddenException exception =
        assertThrows(
            ForbiddenException.class,
            () -> bulkAddAssetsWithResult(SdkClients.testUserClient(), team.getName(), addRequest),
            "Non-admin user should not be able to bulk add assets");
    assertEquals(403, exception.getStatusCode(), "Should return 403 Forbidden");
  }

  @Test
  void test_bulkAssetsAreAuthorizedAsEditUsers(TestNamespace ns) {
    User member = createTestUser(ns, "editUsersMember");
    User candidate = createTestUser(ns, "editUsersCandidate");
    Team team =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("editUsersTeam"))
                .withTeamType(TeamType.GROUP)
                .withUsers(List.of(member.getId()))
                .withDescription("Team for EditUsers authorization"));
    Rule allowEditAll = teamRule(ns, "allowEdit", MetadataOperation.EDIT_ALL, Rule.Effect.ALLOW);
    Rule denyEditUsers = teamRule(ns, "denyUsers", MetadataOperation.EDIT_USERS, Rule.Effect.DENY);
    OpenMetadataClient denied = userWithRules(ns, "editUsersDenied", allowEditAll, denyEditUsers);
    OpenMetadataClient allowed = userWithRules(ns, "editUsersAllowed", allowEditAll);
    BulkAssets addCandidate = new BulkAssets().withAssets(List.of(candidate.getEntityReference()));
    BulkAssets removeMember = new BulkAssets().withAssets(List.of(member.getEntityReference()));

    assertThrows(
        ForbiddenException.class,
        () -> bulkAddAssetsWithResult(denied, team.getName(), addCandidate));
    assertThrows(
        ForbiddenException.class,
        () -> bulkRemoveAssetsWithResult(denied, team.getName(), removeMember));
    assertEquals(List.of(member.getId()), memberIds(team));

    bulkAddAssetsWithResult(allowed, team.getName(), addCandidate);
    bulkRemoveAssetsWithResult(allowed, team.getName(), removeMember);
    assertEquals(List.of(candidate.getId()), memberIds(team));
  }

  @Test
  void test_membershipEndpointsApplyToPermissionsImmediately(TestNamespace ns) {
    Policy createGlossary =
        SdkClients.adminClient()
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_glossaryCreate"))
                    .withRules(
                        List.of(
                            new Rule()
                                .withName(ns.shortPrefix("createGlossary"))
                                .withResources(List.of(Entity.GLOSSARY))
                                .withOperations(List.of(MetadataOperation.CREATE))
                                .withEffect(Rule.Effect.ALLOW))));
    User deleted = loginUser(ns, "deleted");
    User replaced = loginUser(ns, "replaced");
    User bulkRemoved = loginUser(ns, "bulkremoved");
    User bulkAdded = loginUser(ns, "bulkadded");
    Team team =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("glossaryAuthors"))
                .withTeamType(TeamType.GROUP)
                .withPolicies(List.of(createGlossary.getId()))
                .withUsers(List.of(deleted.getId(), replaced.getId(), bulkRemoved.getId()))
                .withDescription("Members may create glossaries"));

    assertCanCreateGlossary(ns, deleted, true);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/teams/" + team.getId() + "/users/" + deleted.getId(),
            null,
            null);
    assertCanCreateGlossary(ns, deleted, false);

    assertCanCreateGlossary(ns, replaced, true);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/teams/" + team.getId() + "/users",
            List.of(bulkRemoved.getEntityReference()),
            null);
    assertCanCreateGlossary(ns, replaced, false);

    assertCanCreateGlossary(ns, bulkRemoved, true);
    bulkRemoveAssetsWithResult(
        SdkClients.adminClient(),
        team.getName(),
        new BulkAssets().withAssets(List.of(bulkRemoved.getEntityReference())));
    assertCanCreateGlossary(ns, bulkRemoved, false);

    assertCanCreateGlossary(ns, bulkAdded, false);
    bulkAddAssetsWithResult(
        SdkClients.adminClient(),
        team.getName(),
        new BulkAssets().withAssets(List.of(bulkAdded.getEntityReference())));
    assertCanCreateGlossary(ns, bulkAdded, true);
  }

  private static Rule teamRule(
      TestNamespace ns, String name, MetadataOperation operation, Rule.Effect effect) {
    return new Rule()
        .withName(ns.shortPrefix(name))
        .withResources(List.of(Entity.TEAM))
        .withOperations(List.of(operation))
        .withEffect(effect);
  }

  private OpenMetadataClient userWithRules(TestNamespace ns, String name, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy().withName(ns.shortPrefix("p_" + name)).withRules(List.of(rules)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.shortPrefix("r_" + name))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = ns.shortPrefix("u_" + name).toLowerCase();
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  /** A user whose name is its email's local part, which is how a token resolves to it. */
  private static User loginUser(TestNamespace ns, String suffix) {
    String userName = ns.shortPrefix("u_" + suffix).toLowerCase();
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
  }

  private static List<UUID> memberIds(Team team) {
    Team fetched = SdkClients.adminClient().teams().get(team.getId().toString(), "users");
    return fetched.getUsers() == null
        ? List.of()
        : fetched.getUsers().stream().map(EntityReference::getId).toList();
  }

  private static void assertCanCreateGlossary(TestNamespace ns, User user, boolean expected) {
    OpenMetadataClient client =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix("g_" + UUID.randomUUID().toString().substring(0, 8)))
            .withDescription("Created by a team member");
    if (expected) {
      ns.trackRoot(Entity.GLOSSARY, client.glossaries().create(create));
    } else {
      assertThrows(ForbiddenException.class, () -> client.glossaries().create(create));
    }
  }

  @Test
  void test_exportListsEachTeamOfAMultiParentHierarchyOnce(TestNamespace ns) {
    // Each layer's two departments are both parents of the next layer's two, so the number of
    // paths to a team doubles per layer while the number of teams grows by two.
    final int layers = 4;
    User member = createTestUser(ns, "latticeMember");
    Team group =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("latticeGroup"))
                .withTeamType(TeamType.GROUP)
                .withUsers(List.of(member.getId())));
    List<UUID> children = List.of(group.getId());
    for (int layer = layers; layer >= 1; layer--) {
      children =
          List.of(
              createLatticeDepartment(ns, "a" + layer, children).getId(),
              createLatticeDepartment(ns, "b" + layer, children).getId());
    }
    Team top = createLatticeDepartment(ns, "top", children);

    String teamCsv =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/teams/name/" + top.getName() + "/export", null);
    String userCsv =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/users/export?team=" + top.getName(), null);

    assertEquals(2 * layers + 1, teamCsv.lines().count() - 1, teamCsv);
    assertEquals(1, userCsv.lines().count() - 1, userCsv);
    assertSubtreeUnderEveryParent(top, layers);
  }

  /** In the hierarchy listing, both teams of a layer list the next layer with its subtree. */
  private static void assertSubtreeUnderEveryParent(Team top, int layers) {
    String json =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/teams/hierarchy", null);
    JsonNode node = null;
    for (JsonNode root : JsonUtils.readTree(json).path("data")) {
      if (top.getName().equals(root.path("name").asText())) {
        node = root;
      }
    }
    assertNotNull(node, "the lattice root is listed");
    assertFullLayers(node, layers);
  }

  private static void assertFullLayers(JsonNode node, int layersBelow) {
    if (layersBelow > 0) {
      assertEquals(2, node.path("children").size(), node.path("name").asText());
      node.path("children").forEach(child -> assertFullLayers(child, layersBelow - 1));
    }
  }

  private Team createLatticeDepartment(TestNamespace ns, String name, List<UUID> children) {
    return createEntity(
        new CreateTeam()
            .withName(ns.prefix("lattice_" + name))
            .withTeamType(TeamType.DEPARTMENT)
            .withChildren(children));
  }

  @Test
  void test_exportLeavesOutTeamsTheExporterMayNotView(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule ownedTeamsOnly =
        new Rule()
            .withName(ns.shortPrefix("ownedTeamsOnly"))
            .withResources(List.of(Entity.TEAM))
            .withOperations(List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.DENY)
            .withCondition("!isOwner()");
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_teamExport"))
                    .withRules(List.of(ownedTeamsOnly)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.shortPrefix("r_teamExport"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String userName = ns.shortPrefix("u_teamExport").toLowerCase();
    User exporter =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId())));
    List<EntityReference> owners = List.of(exporter.getEntityReference());
    Team visible =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("exportVisible"))
                .withTeamType(TeamType.GROUP)
                .withOwners(owners));
    Team hidden =
        createEntity(
            new CreateTeam().withName(ns.prefix("exportHidden")).withTeamType(TeamType.GROUP));
    Team top =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("exportTop"))
                .withTeamType(TeamType.DEPARTMENT)
                .withOwners(owners)
                .withChildren(List.of(visible.getId(), hidden.getId())));
    OpenMetadataClient client =
        SdkClients.createClient(exporter.getName(), exporter.getEmail(), new String[] {});

    String csv =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/teams/name/" + top.getName() + "/export", null);

    assertTrue(csv.contains(visible.getName()), csv);
    assertFalse(csv.contains(hidden.getName()), csv);
  }

  @Test
  void test_getAllTeamsWithAssetsCount_includesInheritedOwnership(TestNamespace ns)
      throws InterruptedException {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateTeam createTeam =
        new CreateTeam()
            .withName(ns.prefix("teamWithAssets"))
            .withTeamType(TeamType.GROUP)
            .withDescription("Team for asset count test");

    Team team = createEntity(createTeam);

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = createDatabase(ns, service);

    CreateDatabaseSchema createSchema = new CreateDatabaseSchema();
    createSchema.setName(ns.prefix("schemaForTeam"));
    createSchema.setDatabase(database.getFullyQualifiedName());
    createSchema.setOwners(List.of(team.getEntityReference()));

    DatabaseSchema schema = client.databaseSchemas().create(createSchema);

    CreateTable createTable1 = new CreateTable();
    createTable1.setName(ns.prefix("table1"));
    createTable1.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable1.setColumns(
        List.of(
            new org.openmetadata.schema.type.Column()
                .withName("id")
                .withDataType(org.openmetadata.schema.type.ColumnDataType.BIGINT)));
    client.tables().create(createTable1);

    CreateTable createTable2 = new CreateTable();
    createTable2.setName(ns.prefix("table2"));
    createTable2.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable2.setColumns(
        List.of(
            new org.openmetadata.schema.type.Column()
                .withName("id")
                .withDataType(org.openmetadata.schema.type.ColumnDataType.BIGINT)));
    client.tables().create(createTable2);

    org.awaitility.Awaitility.await()
        .atMost(30, java.util.concurrent.TimeUnit.SECONDS)
        .pollInterval(1, java.util.concurrent.TimeUnit.SECONDS)
        .until(
            () -> {
              java.util.Map<String, Integer> counts = client.teams().getAllTeamsWithAssetsCount();
              Integer teamCount = counts.get(team.getFullyQualifiedName());
              return teamCount != null && teamCount >= 3;
            });

    java.util.Map<String, Integer> assetsCount = client.teams().getAllTeamsWithAssetsCount();

    assertNotNull(assetsCount);
    assertEquals(
        3,
        assetsCount.get(team.getFullyQualifiedName()),
        "Team should have 3 assets: 1 schema + 2 inherited tables (columns excluded from counts)");
  }

  private Database createDatabase(TestNamespace ns, DatabaseService service) {
    CreateDatabase dbRequest = new CreateDatabase();
    dbRequest.setName(ns.prefix("database"));
    dbRequest.setService(service.getFullyQualifiedName());
    return SdkClients.adminClient().databases().create(dbRequest);
  }

  @Test
  void test_ownerCannotAddRolesOrPoliciesToOwnTeam(TestNamespace ns) {
    User owner = createLoginUser(ns, "grantowner");
    Team team = createOwnedTeam(ns, "grantTeam", TeamType.GROUP, owner);
    OpenMetadataClient ownerClient = clientFor(owner);

    assertTeamPatchForbidden(
        ownerClient, team, addRefsOp("/defaultRoles", dataStewardRole().getEntityReference()));
    assertTeamPatchForbidden(
        ownerClient, team, addRefsOp("/policies", shared().POLICY1.getEntityReference()));
    ownerClient
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/teams/" + team.getId(), replaceOp("/description", "owned"));

    Team reread =
        SdkClients.adminClient().teams().get(team.getId().toString(), "defaultRoles,policies");
    assertTrue(reread.getDefaultRoles() == null || reread.getDefaultRoles().isEmpty());
    assertTrue(reread.getPolicies() == null || reread.getPolicies().isEmpty());
    assertEquals("owned", reread.getDescription());
  }

  @Test
  void test_ownerCannotAddRolesToOwnTeamThroughPut(TestNamespace ns) {
    User owner = createLoginUser(ns, "putgrantowner");
    Team team = createOwnedTeam(ns, "putGrantTeam", TeamType.GROUP, owner);
    CreateTeam update =
        new CreateTeam()
            .withName(team.getName())
            .withTeamType(TeamType.GROUP)
            .withOwners(List.of(owner.getEntityReference()))
            .withDefaultRoles(List.of(dataStewardRole().getId()));

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                clientFor(owner)
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/teams", update));
    assertEquals(403, exception.getStatusCode(), exception.getMessage());
  }

  @Test
  void test_ownerCanOnlyMoveOwnTeamUnderTeamTheyCanEdit(TestNamespace ns) {
    User owner = createLoginUser(ns, "parentowner");
    Team group = createOwnedTeam(ns, "movedGroup", TeamType.GROUP, owner);
    Team foreignDepartment =
        createEntity(
            new CreateTeam().withName(ns.prefix("foreignDept")).withTeamType(TeamType.DEPARTMENT));
    Team ownedDepartment = createOwnedTeam(ns, "ownedDept", TeamType.DEPARTMENT, owner);
    OpenMetadataClient ownerClient = clientFor(owner);

    assertTeamPatchForbidden(
        ownerClient, group, replaceRefsOp("/parents", foreignDepartment.getEntityReference()));
    ownerClient
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/teams/" + group.getId(),
            replaceRefsOp("/parents", ownedDepartment.getEntityReference()));

    Team reread = SdkClients.adminClient().teams().get(group.getId().toString(), "parents");
    assertEquals(
        List.of(ownedDepartment.getId()),
        reread.getParents().stream().map(EntityReference::getId).toList());
  }

  @Test
  void test_importCsv_ownerCannotAddRolesToTeams(TestNamespace ns) {
    User owner = createLoginUser(ns, "csvgrantowner");
    Team department = createOwnedTeam(ns, "csvGrantDept", TeamType.DEPARTMENT, owner);
    String group = ns.prefix("csvGrantGroup");
    String csv =
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n"
            + String.format(
                "%s,%s,,Group,%s,,false,%s,\n",
                group, group, department.getName(), dataStewardRole().getName());

    String result = clientFor(owner).teams().importCsv(department.getName(), csv, false);

    assertTrue(result.contains("Only an admin can add defaultRoles"), result);
    assertThrows(
        OpenMetadataException.class, () -> SdkClients.adminClient().teams().getByName(group));
  }

  @Test
  void test_importCsv_ownerCannotPlaceTeamUnderTeamTheyCannotEdit(TestNamespace ns) {
    User owner = createLoginUser(ns, "csvparentowner");
    Team department = createOwnedTeam(ns, "csvParentDept", TeamType.DEPARTMENT, owner);
    Team subTeam =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("csvParentSub"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(department.getId())));
    Team group = createOwnedTeam(ns, "csvParentGroup", TeamType.GROUP, owner);
    // Naming the existing sub-team in an earlier row must not count as creating it
    String csv =
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n"
            + String.format(
                "%s,%s,,Department,%s,,false,,\n",
                subTeam.getName(), subTeam.getName(), department.getName())
            + String.format(
                "%s,%s,,Group,%s,user:%s,false,,\n",
                group.getName(), group.getName(), subTeam.getName(), owner.getName());

    String result = clientFor(owner).teams().importCsv(department.getName(), csv, false);

    assertTrue(result.contains("which you cannot edit"), result);
    Team stored = SdkClients.adminClient().teams().get(group.getId().toString(), "parents");
    assertTrue(
        stored.getParents().stream().noneMatch(p -> p.getId().equals(subTeam.getId())),
        "Group must not be placed under a team its owner cannot edit");
  }

  @Test
  void test_importCsv_ownerDryRunReimportsNestedHierarchy(TestNamespace ns) {
    User owner = createLoginUser(ns, "csvreimportowner");
    Team department = createOwnedTeam(ns, "csvReimportDept", TeamType.DEPARTMENT, owner);
    // Teams do not inherit owners and every row needs EDIT_ALL on its own team
    // (ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write), so the owner owns each
    // team the export lists.
    Team subTeam =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("csvReimportSub"))
                .withTeamType(TeamType.DEPARTMENT)
                .withOwners(List.of(owner.getEntityReference()))
                .withParents(List.of(department.getId())));
    createEntity(
        new CreateTeam()
            .withName(ns.prefix("csvReimportGroup"))
            .withTeamType(TeamType.GROUP)
            .withOwners(List.of(owner.getEntityReference()))
            .withParents(List.of(subTeam.getId())));
    OpenMetadataClient client = clientFor(owner);
    String csv = client.teams().exportCsv(department.getName());

    // An unchanged export keeps every parent, so no row needs a new permission
    String result = client.teams().importCsv(department.getName(), csv, true);

    assertTrue(result.contains("\"numberOfRowsFailed\":0"), result);
  }

  // Signed in by email, so the name must match the email's local part to resolve the user.
  private User createLoginUser(TestNamespace ns, String base) {
    String localPart = base + ns.shortPrefix();
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(localPart).withEmail(localPart + "@open-metadata.org"));
  }

  private Team createOwnedTeam(TestNamespace ns, String name, TeamType type, User owner) {
    return createEntity(
        new CreateTeam()
            .withName(ns.prefix(name))
            .withTeamType(type)
            .withOwners(List.of(owner.getEntityReference())));
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static void assertTeamPatchForbidden(
      OpenMetadataClient client, Team team, ArrayNode patch) {
    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.PATCH, "/v1/teams/" + team.getId(), patch));
    assertEquals(403, exception.getStatusCode(), exception.getMessage());
  }

  private static ArrayNode replaceOp(String path, String value) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject().put("op", "replace").put("path", path).put("value", value);
    return ops;
  }

  private static ArrayNode addOp(String path, String value) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject().put("op", "add").put("path", path).put("value", value);
    return ops;
  }

  private static ArrayNode removeOp(String path) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject().put("op", "remove").put("path", path);
    return ops;
  }

  private static ArrayNode addRefsOp(String path, EntityReference ref) {
    return refsOp("add", path, ref);
  }

  private static ArrayNode replaceRefsOp(String path, EntityReference ref) {
    return refsOp("replace", path, ref);
  }

  private static ArrayNode refsOp(String op, String path, EntityReference ref) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ObjectNode operation = ops.addObject().put("op", op).put("path", path);
    operation
        .putArray("value")
        .addObject()
        .put("id", ref.getId().toString())
        .put("type", ref.getType());
    return ops;
  }

  private static final ObjectMapper PATCH_MAPPER = new ObjectMapper();

  private User createTestUser(TestNamespace ns, String suffix) {
    String name = ns.prefix(suffix);
    String sanitized = name.replaceAll("[^a-zA-Z0-9._-]", "");
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    String email = sanitized + "@test.openmetadata.org";

    CreateUser createUser =
        new CreateUser()
            .withName(name)
            .withEmail(email)
            .withDescription("Test user for team tests");

    return SdkClients.adminClient().users().create(createUser);
  }

  private BulkOperationResult bulkAddAssetsWithResult(
      OpenMetadataClient client, String teamName, BulkAssets request) {
    String path = "/v1/teams/" + teamName + "/assets/add";
    return client.getHttpClient().execute(HttpMethod.PUT, path, request, BulkOperationResult.class);
  }

  private BulkOperationResult bulkRemoveAssetsWithResult(
      OpenMetadataClient client, String teamName, BulkAssets request) {
    String path = "/v1/teams/" + teamName + "/assets/remove";
    return client.getHttpClient().execute(HttpMethod.PUT, path, request, BulkOperationResult.class);
  }

  // ===================================================================
  // VERSION HISTORY SUPPORT
  // ===================================================================

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().teams().getVersionList(id);
  }

  @Override
  protected Team getVersion(UUID id, Double version) {
    return SdkClients.adminClient().teams().getVersion(id.toString(), version);
  }

  @Override
  protected org.openmetadata.sdk.services.EntityServiceBase<Team> getEntityService() {
    return SdkClients.adminClient().teams();
  }

  @Override
  protected String getImportExportContainerName(TestNamespace ns) {
    if (lastCreatedTeam == null) {
      CreateTeam request = createMinimalRequest(ns);
      request.setName(ns.prefix("export_team"));
      lastCreatedTeam = createEntity(request);
    }
    return lastCreatedTeam.getFullyQualifiedName();
  }

  @Test
  void test_importCsv_cannotEditTeamOutsideCallerPermissions(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("teamCsvOwner");
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    Team ownedTeam =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("ownedTeam"))
                    .withTeamType(TeamType.DEPARTMENT)
                    .withOwners(List.of(owner.getEntityReference())));
    Team otherTeam =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("otherTeam"))
                    .withTeamType(TeamType.GROUP)
                    .withDescription("Original team description"));

    String csv =
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n"
            + String.format(
                "%s,%s,Rewritten by another team import,Group,%s,,false,,",
                otherTeam.getName(), otherTeam.getName(), ownedTeam.getName());
    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});
    String result = ownerClient.teams().importCsv(ownedTeam.getName(), csv, false);

    assertTrue(result.contains("failure"), result);
    assertEquals(
        "Original team description",
        admin.teams().get(otherTeam.getId().toString()).getDescription());
  }

  @Test
  void test_importCsv_teamOwnerCreatesSubTeam(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("teamNestOwner");
    User owner =
        admin
            .users()
            .create(
                new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org"));
    Team ownedTeam =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("ownedDept"))
                    .withTeamType(TeamType.DEPARTMENT)
                    .withOwners(List.of(owner.getEntityReference())));
    String subTeam = ns.prefix("subGroup");
    String csv =
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n"
            + String.format(
                "%s,%s,New sub team,Group,%s,,false,,", subTeam, subTeam, ownedTeam.getName());
    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});

    for (boolean dryRun : List.of(true, false)) {
      String result = ownerClient.teams().importCsv(ownedTeam.getName(), csv, dryRun);
      assertFalse(result.contains("failure"), result);
    }
    assertNotNull(admin.teams().getByName(subTeam));
  }

  @Test
  void test_importCsv_circularDependency_dryRun(TestNamespace ns) {
    String parentName = ns.prefix("ParentTeam");
    String childName = ns.prefix("ChildTeam");
    String eTeamName = ns.prefix("ETeam");

    String csv =
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n"
            + String.format("%s,%s,,Department,Organization,,false,,\n", parentName, parentName)
            + String.format("%s,%s,,Department,%s,,false,,\n", childName, childName, parentName)
            + String.format("%s,%s,,Department,%s,,false,,\n", parentName, parentName, childName)
            + String.format("%s,%s,,Group,%s,,false,,", eTeamName, childName, eTeamName);

    OpenMetadataClient client = SdkClients.adminClient();
    String container = "Organization";

    // Dry Run
    try {
      String result = client.teams().importCsv(container, csv, true);
      assertNotNull(result);
      assertTrue(result.contains("failure"), "Result should contain failure status");
      assertTrue(
          result.contains("Circular reference detected")
              || result.contains("participates in a loop"),
          "Dry run should detect circular dependency. Result: " + result);
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("Circular reference detected")
              || e.getMessage().contains("participates in a loop"),
          "Expected circular dependency error but got: " + e.getMessage());
    }
  }

  @Test
  void test_importCsv_circularDependency_trueRun(TestNamespace ns) {
    String parentName = ns.prefix("ParentTeamTrue");
    String childName = ns.prefix("ChildTeamTrue");
    String eTeamName = ns.prefix("ETeamTrue");

    String csv =
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n"
            + String.format("%s,%s,,Department,Organization,,false,,\n", parentName, parentName)
            + String.format("%s,%s,,Department,%s,,false,,\n", childName, childName, parentName)
            + String.format("%s,%s,,Department,%s,,false,,\n", parentName, parentName, childName)
            + String.format("%s,%s,,Group,%s,,false,,", eTeamName, childName, eTeamName);

    OpenMetadataClient client = SdkClients.adminClient();
    String container = "Organization";

    // True Run
    // We expect it to NOT crash (StackOverflow) and report the error
    try {
      String result = client.teams().importCsv(container, csv, false);
      assertNotNull(result);
      assertTrue(result.contains("failure"), "Result should contain failure status");
      assertTrue(
          result.contains("Circular reference detected")
              || result.contains("participates in a loop"),
          "True run should detect circular dependency. Result: " + result);
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("Circular reference detected")
              || e.getMessage().contains("participates in a loop"),
          "Expected circular dependency error but got: " + e.getMessage());
    }
  }

  @Test
  void test_teamHierarchy_childCannotBeAncestor(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team org = client.teams().getByName("Organization");

    Team grandParent =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deptGrandParent"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(org.getId()))
                .withDescription("Grand parent department"));

    Team parent =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deptParent"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(grandParent.getId()))
                .withDescription("Parent department"));

    Team child =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deptChild"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(parent.getId()))
                .withDescription("Child department"));

    Team toUpdate = client.teams().get(child.getId().toString(), "parents,children");
    toUpdate.setChildren(List.of(grandParent.getEntityReference()));

    Exception ex =
        assertThrows(
            Exception.class,
            () -> patchEntity(child.getId().toString(), toUpdate),
            "Adding an ancestor as a child must be rejected as a circular reference");
    assertTrue(
        ex.getMessage().contains("Circular reference detected"),
        "Expected circular reference error but got: " + ex.getMessage());
  }

  @Test
  void test_teamHierarchy_parentAndChildOverlapRejected(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team org = client.teams().getByName("Organization");

    Team other =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deptOther"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(org.getId()))
                .withDescription("Other department"));

    CreateTeam createLoop =
        new CreateTeam()
            .withName(ns.prefix("deptLoop"))
            .withTeamType(TeamType.DEPARTMENT)
            .withParents(List.of(other.getId()))
            .withChildren(List.of(other.getId()))
            .withDescription("Team declaring the same team as parent and child");

    Exception ex =
        assertThrows(
            Exception.class,
            () -> createEntity(createLoop),
            "The same team as both parent and child must be rejected");
    assertTrue(
        ex.getMessage().contains("Circular reference detected"),
        "Expected circular reference error but got: " + ex.getMessage());
  }

  @Test
  void test_teamHierarchy_createWithChildThatIsAncestorRejected(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team org = client.teams().getByName("Organization");

    Team grandParent =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deptCrossGrandParent"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(org.getId()))
                .withDescription("Grand parent department"));

    Team parent =
        createEntity(
            new CreateTeam()
                .withName(ns.prefix("deptCrossParent"))
                .withTeamType(TeamType.DEPARTMENT)
                .withParents(List.of(grandParent.getId()))
                .withDescription("Parent department"));

    // New team declares parent=parent and child=grandParent; grandParent is already an ancestor of
    // parent, so this closes the loop grandParent -> parent -> newTeam -> grandParent even though
    // the new team is not persisted yet.
    CreateTeam createLoop =
        new CreateTeam()
            .withName(ns.prefix("deptCrossLoop"))
            .withTeamType(TeamType.DEPARTMENT)
            .withParents(List.of(parent.getId()))
            .withChildren(List.of(grandParent.getId()))
            .withDescription("Cross-edge cycle declared on create");

    Exception ex =
        assertThrows(
            Exception.class,
            () -> createEntity(createLoop),
            "Creating a team whose child is an ancestor of its parent must be rejected");
    assertTrue(
        ex.getMessage().contains("Circular reference detected"),
        "Expected circular reference error but got: " + ex.getMessage());
  }

  // ===================================================================
  // CSV IMPORT/EXPORT SUPPORT
  // ===================================================================

  protected String generateValidCsvData(TestNamespace ns, List<Team> entities) {
    if (entities == null || entities.isEmpty()) {
      return null;
    }

    StringBuilder csv = new StringBuilder();
    csv.append(
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n");

    for (Team team : entities) {
      csv.append(escapeCSVValue(team.getName())).append(",");
      csv.append(escapeCSVValue(team.getDisplayName())).append(",");
      csv.append(escapeCSVValue(team.getDescription())).append(",");
      csv.append(
              escapeCSVValue(team.getTeamType() != null ? team.getTeamType().toString() : "Group"))
          .append(",");
      csv.append(escapeCSVValue(formatParentsForCsv(team.getParents()))).append(",");
      csv.append(escapeCSVValue(formatOwnersForCsv(team.getOwners()))).append(",");
      csv.append(
              escapeCSVValue(
                  team.getIsJoinable() != null ? team.getIsJoinable().toString() : "false"))
          .append(",");
      csv.append(escapeCSVValue(formatDefaultRolesForCsv(team.getDefaultRoles()))).append(",");
      csv.append(escapeCSVValue(formatPoliciesForCsv(team.getPolicies())));
      csv.append("\n");
    }

    return csv.toString();
  }

  protected String generateInvalidCsvData(TestNamespace ns) {
    StringBuilder csv = new StringBuilder();
    csv.append(
        "name*,displayName,description,teamType*,parents*,Owner,isJoinable,defaultRoles,policies\n");
    // Row 1: Missing required name field
    csv.append(",Test Team,Description,Group,Organization,,false,,\n");
    // Row 2: Missing required teamType field
    csv.append("invalid_team,Invalid Team,Description,,Organization,,false,,\n");
    // Row 3: Missing required parents field
    csv.append("invalid_team2,Invalid Team 2,Description,Group,,,false,,\n");
    // Row 4: Invalid teamType value
    csv.append("invalid_team3,Invalid Team 3,Description,InvalidType,Organization,,false,,\n");
    return csv.toString();
  }

  protected List<String> getRequiredCsvHeaders() {
    return List.of("name", "teamType", "parents");
  }

  protected List<String> getAllCsvHeaders() {
    return List.of(
        "name*",
        "displayName",
        "description",
        "teamType*",
        "parents*",
        "Owner",
        "isJoinable",
        "defaultRoles",
        "policies");
  }

  protected boolean validateCsvRow(String[] row, List<String> headers) {
    if (row.length != headers.size()) {
      return false;
    }

    int nameIndex = headers.indexOf("name");
    int teamTypeIndex = headers.indexOf("teamType");
    int parentsIndex = headers.indexOf("parents");

    if (nameIndex >= 0 && (row[nameIndex] == null || row[nameIndex].trim().isEmpty())) {
      return false;
    }

    if (teamTypeIndex >= 0 && (row[teamTypeIndex] == null || row[teamTypeIndex].trim().isEmpty())) {
      return false;
    }

    if (parentsIndex >= 0 && (row[parentsIndex] == null || row[parentsIndex].trim().isEmpty())) {
      return false;
    }

    // Validate team type
    if (teamTypeIndex >= 0 && !row[teamTypeIndex].trim().isEmpty()) {
      String teamType = row[teamTypeIndex].trim();
      if (!teamType.equals("Group")
          && !teamType.equals("Department")
          && !teamType.equals("Division")
          && !teamType.equals("BusinessUnit")) {
        return false;
      }
    }

    return true;
  }

  private String formatParentsForCsv(List<EntityReference> parents) {
    if (parents == null || parents.isEmpty()) {
      return "Organization"; // Default parent
    }
    return parents.stream()
        .map(EntityReference::getName)
        .reduce((a, b) -> a + ";" + b)
        .orElse("Organization");
  }

  private String formatOwnersForCsv(List<EntityReference> owners) {
    if (owners == null || owners.isEmpty()) {
      return "";
    }
    return owners.stream().map(EntityReference::getName).reduce((a, b) -> a + ";" + b).orElse("");
  }

  private String formatDefaultRolesForCsv(List<EntityReference> defaultRoles) {
    if (defaultRoles == null || defaultRoles.isEmpty()) {
      return "";
    }
    return defaultRoles.stream()
        .map(EntityReference::getName)
        .reduce((a, b) -> a + ";" + b)
        .orElse("");
  }

  private String formatPoliciesForCsv(List<EntityReference> policies) {
    if (policies == null || policies.isEmpty()) {
      return "";
    }
    return policies.stream().map(EntityReference::getName).reduce((a, b) -> a + ";" + b).orElse("");
  }

  private String escapeCSVValue(String value) {
    if (value == null) {
      return "";
    }
    if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
      return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    return value;
  }

  @Override
  protected void validateCsvDataPersistence(
      List<Team> originalEntities, String csvData, CsvImportResult result) {
    super.validateCsvDataPersistence(originalEntities, csvData, result);

    if (result.getStatus() != ApiStatus.SUCCESS) {
      return;
    }

    if (originalEntities != null) {
      for (Team originalEntity : originalEntities) {
        Team updatedEntity =
            getEntityByNameWithFields(
                originalEntity.getName(), "parents,owners,defaultRoles,policies");
        assertNotNull(
            updatedEntity, "Team " + originalEntity.getName() + " should exist after CSV import");

        validateTeamFieldsAfterImport(originalEntity, updatedEntity);
      }
    }
  }

  private void validateTeamFieldsAfterImport(Team original, Team imported) {
    assertEquals(original.getName(), imported.getName(), "Team name should match");
    assertEquals(original.getTeamType(), imported.getTeamType(), "Team type should match");

    if (original.getDisplayName() != null) {
      assertEquals(
          original.getDisplayName(),
          imported.getDisplayName(),
          "Team displayName should be preserved");
    }

    if (original.getDescription() != null) {
      assertEquals(
          original.getDescription(),
          imported.getDescription(),
          "Team description should be preserved");
    }

    if (original.getIsJoinable() != null) {
      assertEquals(
          original.getIsJoinable(),
          imported.getIsJoinable(),
          "Team isJoinable flag should be preserved");
    }

    if (original.getParents() != null && !original.getParents().isEmpty()) {
      assertNotNull(imported.getParents(), "Team parents should be preserved");
      assertEquals(
          original.getParents().size(),
          imported.getParents().size(),
          "Team parent count should match");
      assertEquals(
          original.getParents().get(0).getId(),
          imported.getParents().get(0).getId(),
          "Team parent should match");
    }

    if (original.getOwners() != null && !original.getOwners().isEmpty()) {
      assertNotNull(imported.getOwners(), "Team owners should be preserved");
      assertEquals(
          original.getOwners().size(),
          imported.getOwners().size(),
          "Team owner count should match");
    }

    if (original.getDefaultRoles() != null && !original.getDefaultRoles().isEmpty()) {
      assertNotNull(imported.getDefaultRoles(), "Team default roles should be preserved");
      assertEquals(
          original.getDefaultRoles().size(),
          imported.getDefaultRoles().size(),
          "Team default roles count should match");
    }

    if (original.getPolicies() != null && !original.getPolicies().isEmpty()) {
      assertNotNull(imported.getPolicies(), "Team policies should be preserved");
      assertEquals(
          original.getPolicies().size(),
          imported.getPolicies().size(),
          "Team policies count should match");
    }
  }

  // ===================================================================
  // BULK REMOVE ASSETS — dryRun behavior (issue #27954)
  // ===================================================================

  @Test
  void test_bulkRemoveAssets_dryRunTrue_doesNotDetachUser(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team = createTeam(ns, "dr_true");
    User user = createTestUser(ns, "dr_true_user");

    BulkAssets addRequest =
        new BulkAssets().withAssets(List.of(user.getEntityReference())).withDryRun(false);
    bulkAddAssetsWithResult(client, team.getName(), addRequest);

    BulkAssets dryRunRemove =
        new BulkAssets().withAssets(List.of(user.getEntityReference())).withDryRun(true);
    BulkOperationResult result = bulkRemoveAssetsWithResult(client, team.getName(), dryRunRemove);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "Result must propagate dryRun=true");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());

    User refreshed = client.users().get(user.getId().toString(), "teams");
    assertNotNull(refreshed.getTeams(), "User teams field must be populated");
    assertTrue(
        refreshed.getTeams().stream().anyMatch(t -> team.getId().equals(t.getId())),
        "User must still belong to the team after dryRun=true remove");
  }

  @Test
  void test_bulkRemoveAssets_dryRunFalse_detachesUser(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team = createTeam(ns, "dr_false");
    User user = createTestUser(ns, "dr_false_user");

    BulkAssets addRequest =
        new BulkAssets().withAssets(List.of(user.getEntityReference())).withDryRun(false);
    bulkAddAssetsWithResult(client, team.getName(), addRequest);

    BulkAssets realRemove =
        new BulkAssets().withAssets(List.of(user.getEntityReference())).withDryRun(false);
    BulkOperationResult result = bulkRemoveAssetsWithResult(client, team.getName(), realRemove);

    assertNotNull(result);
    assertFalse(Boolean.TRUE.equals(result.getDryRun()));
    assertEquals(1, result.getNumberOfRowsPassed());

    User refreshed = client.users().get(user.getId().toString(), "teams");
    assertTrue(
        refreshed.getTeams() == null
            || refreshed.getTeams().stream().noneMatch(t -> team.getId().equals(t.getId())),
        "User should no longer belong to the team when dryRun=false");
  }

  @Test
  void test_bulkAddAssets_dryRunTrue_doesNotAttachUser(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team = createTeam(ns, "add_dr_true");
    User user = createTestUser(ns, "add_dr_true_user");

    BulkAssets dryRunAdd =
        new BulkAssets().withAssets(List.of(user.getEntityReference())).withDryRun(true);
    BulkOperationResult result = bulkAddAssetsWithResult(client, team.getName(), dryRunAdd);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "Result must propagate dryRun=true");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());

    User refreshed = client.users().get(user.getId().toString(), "teams");
    assertTrue(
        refreshed.getTeams() == null
            || refreshed.getTeams().stream().noneMatch(t -> team.getId().equals(t.getId())),
        "User must NOT belong to the team on dryRun=true add");
  }

  @Test
  void test_bulkRemoveAssets_dryRunOmitted_defaultsToDetachUser(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team = createTeam(ns, "dr_omit");
    User user = createTestUser(ns, "dr_omit_user");

    BulkAssets addRequest =
        new BulkAssets().withAssets(List.of(user.getEntityReference())).withDryRun(false);
    bulkAddAssetsWithResult(client, team.getName(), addRequest);

    String rawBody = "{\"assets\":[{\"id\":\"" + user.getId() + "\",\"type\":\"user\"}]}";
    String path = "/v1/teams/" + team.getName() + "/assets/remove";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, rawBody, BulkOperationResult.class);

    assertNotNull(result);
    assertFalse(
        Boolean.TRUE.equals(result.getDryRun()),
        "Omitted dryRun must deserialize to schema default=false (destructive)");
    assertEquals(1, result.getNumberOfRowsPassed());

    User refreshed = client.users().get(user.getId().toString(), "teams");
    assertTrue(
        refreshed.getTeams() == null
            || refreshed.getTeams().stream().noneMatch(t -> team.getId().equals(t.getId())),
        "User should be detached when dryRun is omitted (default destructive)");
  }

  @Test
  void test_bulkAssets_omittedAssets_returnsNothingToValidate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team team = createTeam(ns, "no_assets");

    String rawBody = "{\"dryRun\":true}";
    String path = "/v1/teams/" + team.getName() + "/assets/remove";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, rawBody, BulkOperationResult.class);

    assertNotNull(result, "Request with omitted assets must not NPE");
    assertEquals(0, result.getNumberOfRowsProcessed());
    assertEquals(0, result.getNumberOfRowsPassed());
  }

  @Test
  void test_customPropertyValueSurvivesCreatePatchAndRead(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String property = ns.prefix("teamCostCentre");
    CustomPropertyTestSupport.registerStringProperty(client, "team", property);
    try {
      Team team =
          client
              .teams()
              .create(
                  new CreateTeam()
                      .withName(ns.prefix("cpTeam"))
                      .withTeamType(TeamType.GROUP)
                      .withDescription("Team carrying a custom property")
                      .withExtension(Map.of(property, "cc-100")));
      String id = team.getId().toString();

      Team created = client.teams().get(id, "extension");
      assertEquals(
          "cc-100",
          CustomPropertyTestSupport.extensionValue(created.getExtension(), property),
          "extension supplied on create must survive the round trip");

      created.setChildrenCount(null);
      created.setUserCount(null);
      created.setExtension(Map.of(property, "cc-200"));
      client.teams().update(id, created);

      assertEquals(
          "cc-200",
          CustomPropertyTestSupport.extensionValue(
              client.teams().get(id, "extension").getExtension(), property),
          "PATCHing the extension must replace the stored value");
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "team", property);
    }
  }

  /**
   * Members hold a team's default roles and policies, so a bot impersonating the team's owner may
   * not change them, though it may edit the team otherwise.
   */
  @Test
  void test_impersonatedOwner_cannotChangeDefaultRolesOrPolicies(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String ownerName = "grantowner" + ns.shortPrefix();
    String ownerEmail = ownerName + "@test.openmetadata.org";
    User owner =
        ns.trackRoot(
            Entity.USER,
            admin.users().create(new CreateUser().withName(ownerName).withEmail(ownerEmail)));
    Team team =
        ns.trackRoot(
            Entity.TEAM,
            admin
                .teams()
                .create(
                    new CreateTeam()
                        .withName(ns.prefix("grantTeam"))
                        .withTeamType(TeamType.GROUP)
                        .withOwners(List.of(owner.getEntityReference()))));
    String addRole =
        "[{\"op\":\"add\",\"path\":\"/defaultRoles/-\",\"value\":{\"id\":\""
            + dataStewardRole().getId()
            + "\",\"type\":\"role\"}}]";
    Bot bot = createImpersonatingBot(ns);
    try {
      OpenMetadataClient asOwner = impersonating(bot, ownerName);
      ForbiddenException patchRefused =
          assertThrows(
              ForbiddenException.class,
              () -> patchTeam(asOwner, team, addRole),
              "an impersonated PATCH must not add a default role");
      assertTrue(
          patchRefused.getMessage().contains("default roles or policies"),
          patchRefused.getMessage());
      CreateTeam withPolicy =
          new CreateTeam()
              .withName(team.getName())
              .withTeamType(TeamType.GROUP)
              .withPolicies(List.of(admin.policies().getByName("DataConsumerPolicy").getId()));
      ForbiddenException putRefused =
          assertThrows(
              ForbiddenException.class,
              () ->
                  asOwner.getHttpClient().executeForString(HttpMethod.PUT, "/v1/teams", withPolicy),
              "an impersonated PUT must not attach a policy");
      assertTrue(
          putRefused.getMessage().contains("default roles or policies"), putRefused.getMessage());
      patchTeam(
          asOwner, team, "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"impersonated\"}]");

      Team stored = admin.teams().get(team.getId().toString(), "defaultRoles,policies");
      assertTrue(nullOrEmpty(stored.getDefaultRoles()), "no default role may be added");
      assertTrue(nullOrEmpty(stored.getPolicies()), "no policy may be attached");
      assertEquals("impersonated", stored.getDescription());
    } finally {
      admin
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE, "/v1/bots/" + bot.getId() + "?hardDelete=true", null);
    }
  }

  private static void patchTeam(OpenMetadataClient client, Team team, String patch) {
    client
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/teams/" + team.getId(), JsonUtils.readTree(patch));
  }

  /** A bot allowed to impersonate users; its bot user is removed with it. */
  private static Bot createImpersonatingBot(TestNamespace ns) {
    String botName = "grantbot" + ns.shortPrefix();
    User botUser =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(botName)
                    .withEmail(botName + "@test.com")
                    .withIsBot(true)
                    .withAuthenticationMechanism(
                        new AuthenticationMechanism()
                            .withAuthType(AuthenticationMechanism.AuthType.JWT)
                            .withConfig(
                                new JWTAuthMechanism()
                                    .withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
    ns.trackRoot(Entity.USER, botUser);
    return SdkClients.adminClient()
        .bots()
        .create(
            new CreateBot()
                .withName(botName)
                .withBotUser(botUser.getName())
                .withAllowImpersonation(true));
  }

  private static OpenMetadataClient impersonating(Bot bot, String userName) {
    String token =
        SdkClients.adminClient()
            .users()
            .generateToken(bot.getBotUser().getId(), JWTTokenExpiry.Seven)
            .getJWTToken();
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(token)
            .header("X-Impersonate-User", userName)
            .build());
  }

  private Team createTeam(TestNamespace ns, String suffix) {
    return SdkClients.adminClient()
        .teams()
        .create(
            new CreateTeam()
                .withName(ns.prefix("br_team_" + suffix))
                .withTeamType(TeamType.GROUP)
                .withProfile(PROFILE)
                .withDescription("Team for bulk remove dryRun test"));
  }
}
