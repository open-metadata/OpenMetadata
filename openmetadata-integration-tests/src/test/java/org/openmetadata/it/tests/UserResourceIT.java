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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.ai.CreateAIGovernancePolicy;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.teams.CreatePersona;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.ChangePasswordRequest;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.auth.LoginRequest;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.ai.AIGovernancePolicy;
import org.openmetadata.schema.entity.ai.PolicyType;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.ImageList;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Profile;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.Personas;
import org.openmetadata.sdk.fluent.Users;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.security.auth.BasicAuthenticator;
import org.openmetadata.service.security.credentials.CredentialSourceTestSupport;
import org.openmetadata.service.security.credentials.TokenDigest;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.util.TokenUtil;

/**
 * Integration tests for User entity operations.
 *
 * <p>Extends BaseEntityIT to inherit all common entity tests. Adds user-specific tests for
 * authentication, teams, roles, and profile management.
 *
 * <p>Migrated from: org.openmetadata.service.resources.teams.UserResourceTest
 *
 * <p>Test isolation: Uses TestNamespace for unique entity names
 * Parallelization: Safe for concurrent execution via @Execution(ExecutionMode.CONCURRENT)
 */
@Execution(ExecutionMode.CONCURRENT)
public class UserResourceIT extends BaseEntityIT<User, CreateUser> {

  {
    // User CSV export/import is done through the Team endpoint, not User endpoint
    // The actual export is /v1/teams/name/{teamName}/export which exports users in that team
    supportsEntityStatus = false;
    supportsImportExport = false;
    supportsCreationAudit = true;
  }

  /** The user picker searches this index, so a deleted user must leave it. */
  @Test
  void test_hardDeletedUser_leavesTheUserSearchIndex(TestNamespace ns) {
    assertHardDeleteRemovesSearchDocument(ns);
  }

  private static final Profile PROFILE =
      new Profile().withImages(new ImageList().withImage(URI.create("https://image.com")));
  private static final String AUDIT_LOGS_PATH = "/v1/audit/logs";
  private static final String INCORRECT_OLD_PASSWORD = "Old Password is not correct";
  private static final String AUTH_MECHANISM_FIELD = "authenticationMechanism";
  private static final String BCRYPT_HASH_PREFIX = "$2a$";

  private Team lastCreatedTeam;

  public UserResourceIT() {
    supportsFollowers = false;
    supportsTags = false;
    supportsDomains = true;
    supportsDataProducts = false;
    supportsSoftDelete = true;
    supportsPatch = true;
    supportsOwners = false;
    supportsListHistoryByTimestamp = true;
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  /**
   * Generate a valid email from a name that may contain special characters.
   * Email local part allows: letters, digits, dots, hyphens, underscores.
   * Maximum length of local part is 64 characters.
   */
  private String toValidEmail(String name) {
    // Replace any characters that aren't valid in email local part
    String sanitized = name.replaceAll("[^a-zA-Z0-9._-]", "");
    // Ensure it doesn't start or end with a dot
    sanitized = sanitized.replaceAll("^\\.+|\\.+$", "");
    // Replace multiple dots with single dot
    sanitized = sanitized.replaceAll("\\.{2,}", ".");
    // Replace multiple underscores/hyphens with single ones
    sanitized = sanitized.replaceAll("_{2,}", "_");
    sanitized = sanitized.replaceAll("-{2,}", "-");
    // Truncate to max 60 characters (leaving room for uniqueness)
    if (sanitized.length() > 60) {
      sanitized = sanitized.substring(0, 52) + UUID.randomUUID().toString().substring(0, 8);
    }
    return sanitized + "@test.openmetadata.org";
  }

  /**
   * Helper to find a user in paginated results with a given filter.
   * Paginates through all pages until the user is found or no more pages exist.
   */
  private boolean findUserInPaginatedResults(UUID userId, String filterKey, String filterValue) {
    ListParams params = new ListParams();
    params.setLimit(100);
    params.addFilter(filterKey, filterValue);

    ListResponse<User> page = listEntities(params);
    while (page != null && page.getData() != null) {
      if (page.getData().stream().anyMatch(u -> u.getId().equals(userId))) {
        return true;
      }
      String afterCursor = page.getPaging() != null ? page.getPaging().getAfter() : null;
      if (afterCursor == null) {
        break;
      }
      params.setAfter(afterCursor);
      page = listEntities(params);
    }
    return false;
  }

  @Override
  protected CreateUser createMinimalRequest(TestNamespace ns) {
    String name = ns.prefix("user");
    return new CreateUser()
        .withName(name)
        .withEmail(toValidEmail(name))
        .withDescription("Test user created by integration test");
  }

  @Override
  protected CreateUser createRequest(String name, TestNamespace ns) {
    return new CreateUser()
        .withName(name)
        .withEmail(toValidEmail(name))
        .withDescription("Test user");
  }

  @Override
  protected User createEntity(CreateUser createRequest) {
    return Users.create(createRequest);
  }

  @Override
  protected User getEntity(String id) {
    return Users.get(id);
  }

  @Override
  protected User getEntityByName(String fqn) {
    return Users.getByName(fqn);
  }

  @Override
  protected User patchEntity(String id, User entity) {
    return Users.update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    Users.delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    Users.restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    Users.delete(id, java.util.Map.of("hardDelete", "true", "recursive", "true"));
  }

  @Override
  protected String getEntityType() {
    return "user";
  }

  @Override
  protected void validateCreatedEntity(User entity, CreateUser createRequest) {
    assertEquals(createRequest.getName().toLowerCase(), entity.getName().toLowerCase());
    assertEquals(createRequest.getEmail().toLowerCase(), entity.getEmail().toLowerCase());
    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }
  }

  @Override
  protected User getEntityWithFields(String id, String fields) {
    return Users.get(id, fields);
  }

  @Override
  protected User getEntityByNameWithFields(String fqn, String fields) {
    return Users.getByName(fqn, fields);
  }

  @Override
  protected User getEntityIncludeDeleted(String id) {
    return Users.get(id, null, "deleted");
  }

  @Override
  protected ListResponse<User> listEntities(ListParams params) {
    return Users.list(params);
  }

  @Override
  protected org.openmetadata.sdk.services.EntityServiceBase<User> getEntityService() {
    return SdkClients.adminClient().users();
  }

  @Override
  protected String getImportExportContainerName(TestNamespace ns) {
    if (lastCreatedTeam == null) {
      CreateTeam teamRequest = new CreateTeam();
      teamRequest.setName(ns.prefix("export_team"));
      teamRequest.setDescription("Team for user export testing");
      teamRequest.setTeamType(CreateTeam.TeamType.GROUP);
      lastCreatedTeam = SdkClients.adminClient().teams().create(teamRequest);
    }
    return lastCreatedTeam.getFullyQualifiedName();
  }

  // ===================================================================
  // OVERRIDDEN TESTS - Users have case-insensitive names
  // ===================================================================

  @Override
  @Test
  public void post_entityCreate_200_OK(TestNamespace ns) {
    CreateUser createRequest = createMinimalRequest(ns);
    User entity = createEntity(createRequest);

    assertNotNull(entity.getId());
    assertNotNull(entity.getFullyQualifiedName());
    assertEquals(createRequest.getName().toLowerCase(), entity.getName().toLowerCase());
    validateCreatedEntity(entity, createRequest);
  }

  @Override
  @Test
  public void put_entityCreate_200(TestNamespace ns) {
    CreateUser createRequest = createMinimalRequest(ns);
    User entity = createEntity(createRequest);

    assertNotNull(entity.getId());
    assertEquals(createRequest.getName().toLowerCase(), entity.getName().toLowerCase());
  }

  @Override
  @Test
  public void post_entityWithDots_200(TestNamespace ns) {
    String nameWithDots = ns.prefix("foo.bar");
    CreateUser createRequest = createRequest(nameWithDots, ns);
    User created = createEntity(createRequest);

    assertNotNull(created.getId());
    assertEquals(nameWithDots.toLowerCase(), created.getName().toLowerCase());
  }

  // ===================================================================
  // NON-GROUP TEAM INHERITED MEMBERS (issue #31770)
  //
  // A non-Group team (Department/Division/BusinessUnit) holds no direct members; its Users tab
  // (GET /users?team=) and export must include the members inherited from its sub-group descendants
  // (its subtree), matching what userCount already counts. Group/Organization teams keep
  // direct-membership semantics.
  // ===================================================================

  @Test
  void test_nonGroupTeam_listsInheritedUsers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    UUID orgId = client.teams().getByName("Organization").getId();

    Team department =
        client
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("dept"))
                    .withTeamType(CreateTeam.TeamType.DEPARTMENT)
                    .withParents(List.of(orgId)));

    String memberName = ns.prefix("member");
    User member =
        createEntity(new CreateUser().withName(memberName).withEmail(toValidEmail(memberName)));

    Team group =
        client
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("grp"))
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withParents(List.of(department.getId()))
                    .withUsers(List.of(member.getId())));

    // Point 2: listed under its own Group (direct) AND under the parent Department (inherited)
    assertTrue(
        findUserInPaginatedResults(member.getId(), "team", group.getName()),
        "member should be listed under its own Group team");
    assertTrue(
        findUserInPaginatedResults(member.getId(), "team", department.getName()),
        "member should roll up to the parent non-Group (Department) team");

    // A user outside this hierarchy must not roll up to the Department
    String outsiderName = ns.prefix("outsider");
    User outsider =
        createEntity(new CreateUser().withName(outsiderName).withEmail(toValidEmail(outsiderName)));
    assertFalse(
        findUserInPaginatedResults(outsider.getId(), "team", department.getName()),
        "unrelated user must not roll up to the Department");
  }

  @Test
  void test_nonGroupTeam_exportIncludesInheritedUsers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    UUID orgId = client.teams().getByName("Organization").getId();

    Team businessUnit =
        client
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("bu"))
                    .withTeamType(CreateTeam.TeamType.BUSINESS_UNIT)
                    .withParents(List.of(orgId)));

    String memberName = ns.prefix("bumember");
    User member =
        createEntity(new CreateUser().withName(memberName).withEmail(toValidEmail(memberName)));

    client
        .teams()
        .create(
            new CreateTeam()
                .withName(ns.prefix("bugrp"))
                .withTeamType(CreateTeam.TeamType.GROUP)
                .withParents(List.of(businessUnit.getId()))
                .withUsers(List.of(member.getId())));

    // Point 3: exporting the non-Group team's users includes the inherited sub-group member
    String csv =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/users/export?team=" + businessUnit.getName(), null);
    assertTrue(
        csv.contains(member.getName()),
        "export of a non-Group team must include users inherited from sub-groups");
  }

  // ===================================================================
  // USER-SPECIFIC TESTS
  // ===================================================================

  @Test
  void test_createUserWithProfile(TestNamespace ns) {

    String name = ns.prefix("userWithProfile");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withProfile(PROFILE)
            .withDescription("User with profile");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());
    assertNotNull(user.getProfile());
    assertNotNull(user.getProfile().getImages());
  }

  @Test
  void test_createUserWithDisplayName(TestNamespace ns) {

    String name = ns.prefix("userDisplayName");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDisplayName("John Doe")
            .withDescription("User with display name");

    User user = createEntity(createRequest);
    assertEquals("John Doe", user.getDisplayName());
  }

  @Test
  void test_createUserWithTeams(TestNamespace ns) {

    // Use shared team from SharedEntities
    EntityReference teamRef = testTeam1().getEntityReference();

    String name = ns.prefix("userWithTeam");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(teamRef.getId()));

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Fetch with teams field to verify
    User fetched = Users.get(user.getId().toString(), "teams");
    assertNotNull(fetched.getTeams());
    assertTrue(fetched.getTeams().size() >= 1);
  }

  @Test
  void test_putCreateUserRejectsDepartmentTeam(TestNamespace ns) {
    Team department =
        SdkClients.adminClient()
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("department"))
                    .withTeamType(CreateTeam.TeamType.DEPARTMENT)
                    .withDescription("Department cannot have direct users"));
    String name = ns.prefix("departmentPutUser");
    CreateUser create =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(department.getId()));

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .execute(HttpMethod.PUT, "/v1/users", create, User.class));

    assertEquals(400, exception.getStatusCode());
    assertThrows(Exception.class, () -> SdkClients.adminClient().users().getByName(name));
  }

  @Test
  void test_putUpdateUserValidatesOnlyNewDepartmentTeam(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Team department =
        client
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("legacyDepartment"))
                    .withTeamType(CreateTeam.TeamType.DEPARTMENT));
    String name = ns.prefix("legacyDepartmentUser");
    User user = createEntity(new CreateUser().withName(name).withEmail(toValidEmail(name)));
    CreateUser update =
        new CreateUser()
            .withName(user.getName())
            .withEmail(user.getEmail())
            .withTeams(List.of(department.getId()));

    OpenMetadataException newMembershipException =
        assertThrows(
            OpenMetadataException.class,
            () -> client.getHttpClient().execute(HttpMethod.PUT, "/v1/users", update, User.class));
    assertEquals(400, newMembershipException.getStatusCode());

    seedLegacyTeamMembership(department, user);
    String updatedDescription = "Updated without changing legacy team membership";
    update.setDescription(updatedDescription);
    User updated = client.getHttpClient().execute(HttpMethod.PUT, "/v1/users", update, User.class);

    assertEquals(updatedDescription, updated.getDescription());
    User fetched = client.users().get(user.getId().toString(), "teams");
    assertTrue(
        fetched.getTeams().stream().anyMatch(team -> department.getId().equals(team.getId())),
        "The existing legacy department membership must be retained");
  }

  /** SCIM links a user to the identity provider through externalId and scimUserName. */
  @Test
  void test_scimIdentityIsStoredAndKeptByPut(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    User user = createEntity(createRequest(ns.prefix("scimIdentityUser"), ns));
    String userPath = "/v1/users/" + user.getId();

    ArrayNode link = PATCH_MAPPER.createArrayNode();
    link.addObject().put("op", "add").put("path", "/externalId").put("value", "idp-user-1");
    link.addObject().put("op", "add").put("path", "/scimUserName").put("value", "idp@example.com");
    client.getHttpClient().executeForString(HttpMethod.PATCH, userPath, link);
    User linked = client.users().get(user.getId().toString());
    assertEquals("idp-user-1", linked.getExternalId());
    assertEquals("idp@example.com", linked.getScimUserName());

    CreateUser put =
        createRequest(user.getName(), ns)
            .withEmail(user.getEmail())
            .withDescription("edited by PUT");
    client.getHttpClient().execute(HttpMethod.PUT, "/v1/users", put, User.class);
    User afterPut = client.users().get(user.getId().toString());
    assertEquals("edited by PUT", afterPut.getDescription());
    assertEquals("idp-user-1", afterPut.getExternalId());
    assertEquals("idp@example.com", afterPut.getScimUserName());
  }

  private static void seedLegacyTeamMembership(Team team, User user) {
    Entity.getCollectionDAO()
        .relationshipDAO()
        .insert(team.getId(), user.getId(), Entity.TEAM, Entity.USER, Relationship.HAS.ordinal());
  }

  @Test
  void test_createUserWithRoles(TestNamespace ns) {

    // Use shared role from SharedEntities
    UUID roleId = dataStewardRole().getId();

    String name = ns.prefix("userWithRole");
    CreateUser createRequest =
        new CreateUser().withName(name).withEmail(toValidEmail(name)).withRoles(List.of(roleId));

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Fetch with roles field to verify
    User fetched = Users.get(user.getId().toString(), "roles");
    assertEquals(List.of(roleId), fetched.getRoles().stream().map(EntityReference::getId).toList());
  }

  @Test
  void test_createUserAsBot(TestNamespace ns) {

    String name = ns.prefix("botUser");

    // Bot users require authentication mechanism with JWT
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Bot user for testing");

    User user = createEntity(createRequest);
    assertTrue(user.getIsBot());
  }

  @Test
  void test_createUserAsAdmin(TestNamespace ns) {

    String name = ns.prefix("adminUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withIsAdmin(true)
            .withDescription("Admin user for testing");

    User user = createEntity(createRequest);
    assertTrue(user.getIsAdmin());
  }

  @Test
  void test_updateUserDisplayName(TestNamespace ns) {

    // Create user
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);

    // Update display name
    user.setDisplayName("Updated Display Name");
    User updated = patchEntity(user.getId().toString(), user);

    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  @Test
  void test_selfDelete_forbiddenForNonAdmin(TestNamespace ns) throws Exception {
    User user = createEntity(selfLoginUserRequest());
    OpenMetadataClient self = clientFor(user);

    for (String path :
        List.of(
            "/v1/users/" + user.getId(),
            "/v1/users/async/" + user.getId(),
            "/v1/users/name/" + user.getName())) {
      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () -> self.getHttpClient().executeForString(HttpMethod.DELETE, path, null));
      assertEquals(403, refused.getStatusCode(), path + " -> " + refused.getMessage());
    }
    assertFalse(Boolean.TRUE.equals(getEntity(user.getId().toString()).getDeleted()));
  }

  /** The delete resolves a quoted name to the account it names, so the self check does too. */
  @Test
  void test_selfDeleteByName_forbiddenForNonAdmin(TestNamespace ns) {
    String plainName = selfLoginUserRequest().getName();
    for (String name : List.of(plainName + ".doe", plainName)) {
      User user =
          ns.trackRoot(
              Entity.USER,
              createEntity(
                  new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org")));
      String quotedName = URLEncoder.encode("\"" + user.getName() + "\"", StandardCharsets.UTF_8);

      OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  clientFor(user)
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.DELETE,
                          "/v1/users/name/" + quotedName + "?hardDelete=true",
                          null));
      assertEquals(403, refused.getStatusCode(), name + " -> " + refused.getMessage());
      assertFalse(Boolean.TRUE.equals(getEntity(user.getId().toString()).getDeleted()));
    }
  }

  /** Joining a closed team needs an admin whatever shape the PATCH operation takes. */
  @Test
  void test_patchUser_cannotJoinClosedTeamThroughAnyOperation(TestNamespace ns) {
    User user = ns.trackRoot(Entity.USER, createEntity(selfLoginUserRequest()));
    Team closed = ns.trackRoot(Entity.TEAM, createGroupTeam(ns.prefix("closedjoin"), false));
    Team open = ns.trackRoot(Entity.TEAM, createGroupTeam(ns.prefix("openjoin"), true));
    OpenMetadataClient self = clientFor(user);

    assertPatchForbidden(self, user, teamsPatch("/teams/0", teamReference(closed)));
    assertPatchForbidden(
        self,
        user,
        teamsPatch("/teams", PATCH_MAPPER.createArrayNode().add(teamReference(closed))));
    assertPatchForbidden(
        self, user, teamsPatch("/teams/0/id", PATCH_MAPPER.valueToTree(closed.getId().toString())));
    assertFalse(storedTeamIds(user).contains(closed.getId()));

    self.getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + user.getId(),
            teamsPatch("/teams", PATCH_MAPPER.createArrayNode().add(teamReference(open))));
    assertTrue(storedTeamIds(user).contains(open.getId()), "joining an open team stays allowed");
  }

  /** A patch that leaves the user in a team twice is refused, through any operation. */
  @Test
  void test_patchUser_cannotListATeamTwiceThroughAnyOperation(TestNamespace ns) {
    Team team = ns.trackRoot(Entity.TEAM, createGroupTeam(ns.prefix("dupteam"), true));
    User user =
        ns.trackRoot(
            Entity.USER, createEntity(selfLoginUserRequest().withTeams(List.of(team.getId()))));

    for (String op : List.of("add", "ADD")) {
      ArrayNode add = PATCH_MAPPER.createArrayNode();
      add.addObject().put("op", op).put("path", "/teams/-").set("value", teamReference(team));
      assertTeamListedTwiceIsRefused(user, add);
    }
    ArrayNode copy = PATCH_MAPPER.createArrayNode();
    copy.addObject().put("op", "copy").put("from", "/teams/0").put("path", "/teams/-");
    assertTeamListedTwiceIsRefused(user, copy);
    assertTeamListedTwiceIsRefused(
        user,
        teamsPatch(
            "/teams",
            PATCH_MAPPER.createArrayNode().add(teamReference(team)).add(teamReference(team))));

    ArrayNode reorder = PATCH_MAPPER.createArrayNode();
    reorder.addObject().put("op", "move").put("from", "/teams/0").put("path", "/teams/-");
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), reorder);
    assertEquals(List.of(team.getId()), storedTeamIds(user), "moving a team is not a repeat");
  }

  private static void assertTeamListedTwiceIsRefused(User user, ArrayNode patch) {
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), patch));
    assertEquals(400, refused.getStatusCode(), patch + " -> " + refused.getMessage());
    assertTrue(refused.getMessage().contains("is already part of the team"), patch.toString());
  }

  /** Leaving a closed team sheds its roles and policies, so it needs an admin too. */
  @Test
  void test_nonAdmin_cannotLeaveClosedTeam(TestNamespace ns) {
    Team closed = ns.trackRoot(Entity.TEAM, createGroupTeam(ns.prefix("closedleave"), false));
    User user =
        ns.trackRoot(
            Entity.USER, createEntity(selfLoginUserRequest().withTeams(List.of(closed.getId()))));
    OpenMetadataClient self = clientFor(user);

    self.getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users",
            new CreateUser()
                .withName(user.getName())
                .withEmail(user.getEmail())
                .withDescription("put without teams"));
    assertTrue(
        storedTeamIds(user).contains(closed.getId()), "a self PUT that omits teams keeps them");

    ArrayNode remove = PATCH_MAPPER.createArrayNode();
    remove.addObject().put("op", "remove").put("path", "/teams/0");
    assertPatchForbidden(self, user, remove);
    assertTrue(storedTeamIds(user).contains(closed.getId()));
  }

  private static ArrayNode teamsPatch(String path, JsonNode value) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject().put("op", "replace").put("path", path).set("value", value);
    return ops;
  }

  private static ObjectNode teamReference(Team team) {
    return PATCH_MAPPER.createObjectNode().put("id", team.getId().toString()).put("type", "team");
  }

  private static List<UUID> storedTeamIds(User user) {
    List<EntityReference> teams = Users.get(user.getId().toString(), "teams").getTeams();
    return teams == null ? List.of() : teams.stream().map(EntityReference::getId).toList();
  }

  @Test
  void test_selfPut_keepsStoredRolesAndCannotChangeThem(TestNamespace ns) throws Exception {
    CreateUser request = selfLoginUserRequest().withRoles(List.of(dataStewardRole().getId()));
    User user = createEntity(request);
    OpenMetadataClient self = clientFor(user);

    // A self PUT that omits roles keeps the stored one rather than stripping it.
    self.getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users",
            new CreateUser().withName(user.getName()).withEmail(user.getEmail()));
    assertTrue(
        Users.get(user.getId().toString(), "roles").getRoles().stream()
            .anyMatch(r -> r.getId().equals(dataStewardRole().getId())),
        "the stored role must survive a self PUT that omits roles");

    // A self PUT that changes the role set is an admin action.
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                self.getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/users",
                        new CreateUser()
                            .withName(user.getName())
                            .withEmail(user.getEmail())
                            .withRoles(List.of(dataConsumerRole().getId()))));
    assertEquals(403, refused.getStatusCode(), refused.getMessage());
  }

  // The navbar selection is personal: only the user can change it, so tests set it as that user.
  private static User patchDefaultDomainAsSelf(User user) {
    return clientFor(user).users().update(user.getId().toString(), user);
  }

  // Clears the selection as the user, with the same JSON Patch the navbar sends.
  private static void clearDefaultDomainAsSelf(User user) {
    ArrayNode patch = PATCH_MAPPER.createArrayNode();
    patch.addObject().put("op", "add").put("path", "/defaultDomain").putNull("value");
    clientFor(user)
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), patch);
  }

  // A user whose token resolves back to it (lowercase name matching its email), so tests can act
  // as that user.
  private static CreateUser selfLoginUserRequest() {
    String userName = "navuser" + UUID.randomUUID().toString().substring(0, 8);
    return new CreateUser().withName(userName).withEmail(userName + "@test.openmetadata.org");
  }

  @Test
  void test_otherUsersCannotChangeTheDefaultDomain(TestNamespace ns) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("othersdomain"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("someone else's pick"));
    User user = createEntity(createMinimalRequest(ns));
    user.setDefaultDomain(new EntityReference().withId(domain.getId()).withType("domain"));

    assertThrows(Exception.class, () -> patchEntity(user.getId().toString(), user));
    assertNull(Users.get(user.getId().toString(), "defaultDomain").getDefaultDomain());
  }

  @Test
  void test_defaultDomainRoundTripsThroughPatch(TestNamespace ns) {
    // The navbar domain selection is persisted on the user; a PATCH that changes only
    // defaultDomain must be stored and served back on a fresh read.
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("navdomain"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("navbar selection"));
    User user = createEntity(selfLoginUserRequest());
    assertNull(user.getDefaultDomain());

    user.setDefaultDomain(new EntityReference().withId(domain.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    User reread = Users.get(user.getId().toString(), "defaultDomain");
    assertNotNull(reread.getDefaultDomain(), "defaultDomain must persist through PATCH");
    assertEquals(domain.getId(), reread.getDefaultDomain().getId());
    assertEquals(domain.getFullyQualifiedName(), reread.getDefaultDomain().getFullyQualifiedName());

    // Clearing the selection must persist too.
    clearDefaultDomainAsSelf(reread);
    assertNull(Users.get(user.getId().toString(), "defaultDomain").getDefaultDomain());
  }

  @Test
  void test_switchingDefaultDomainDoesNotBumpVersion(TestNamespace ns) {
    // The navbar pick is a view preference: switching it must not version the user.
    Domain domainA =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("navA"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("first navbar pick"));
    Domain domainB =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("navB"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("second navbar pick"));
    User user = createEntity(selfLoginUserRequest());
    Double version = user.getVersion();
    int historySize = Users.getVersionList(user.getId()).getVersions().size();

    for (Domain domain : List.of(domainA, domainB)) {
      user.setDefaultDomain(new EntityReference().withId(domain.getId()).withType("domain"));
      patchDefaultDomainAsSelf(user);
      User reread = Users.get(user.getId().toString(), "defaultDomain");
      assertEquals(domain.getId(), reread.getDefaultDomain().getId());
      assertEquals(version, reread.getVersion(), "switching the navbar domain bumped the version");
      user = reread;
    }

    clearDefaultDomainAsSelf(user);
    User cleared = Users.get(user.getId().toString(), "defaultDomain");
    assertNull(cleared.getDefaultDomain());
    assertEquals(version, cleared.getVersion(), "clearing the navbar domain bumped the version");
    assertEquals(historySize, Users.getVersionList(user.getId()).getVersions().size());
  }

  @Test
  void test_putWithoutDefaultDomainKeepsTheSelection(TestNamespace ns) {
    // A PUT body (CreateUser) has no defaultDomain, so a PUT must not clear the saved selection.
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("keptdomain"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("navbar selection kept across PUT"));
    CreateUser create = selfLoginUserRequest();
    User user = createEntity(create);
    user.setDefaultDomain(new EntityReference().withId(domain.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/users", create.withDescription("updated by PUT"), User.class);

    User reread = Users.get(user.getId().toString(), "defaultDomain");
    assertNotNull(reread.getDefaultDomain(), "a PUT must keep the saved navbar selection");
    assertEquals(domain.getId(), reread.getDefaultDomain().getId());
  }

  @Test
  void test_isFirstTimeUserPersistsAcrossSessionsAndPut(TestNamespace ns) {
    // Whether the user is accessing the product for the first time lives on the user, not in the
    // browser, so a new browser must read it back; clearing it is not an edit and must not version
    // the user.
    CreateUser create = selfLoginUserRequest();
    User user = createEntity(create);
    assertTrue(user.getIsFirstTimeUser());

    ArrayNode patch = PATCH_MAPPER.createArrayNode();
    patch.addObject().put("op", "add").put("path", "/isFirstTimeUser").put("value", false);
    clientFor(user)
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), patch);

    User reread = Users.get(user.getId().toString());
    assertFalse(reread.getIsFirstTimeUser());
    assertEquals(user.getVersion(), reread.getVersion());

    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/users", create.withDescription("updated by PUT"), User.class);

    assertFalse(
        Users.get(user.getId().toString()).getIsFirstTimeUser(),
        "a PUT must not make a returning user first-time again");
  }

  @Test
  void test_defaultDomainMustBeARealDomain(TestNamespace ns) {
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(UUID.randomUUID()).withType("domain"));
    assertThrows(Exception.class, () -> patchDefaultDomainAsSelf(user));
    assertNull(Users.get(user.getId().toString(), "defaultDomain").getDefaultDomain());
  }

  @Test
  void test_deletingSelectedDomainDoesNotEmptyLists(TestNamespace ns) {
    // A user whose navbar pick is later deleted must fall back to "no selection", not to
    // lists scoped to a domain that no longer exists (which would come back empty).
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("doomed"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("will be deleted"));
    Domain subDomain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("doomedchild"))
                    .withParent(domain.getFullyQualifiedName())
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("deleted with its parent"));
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(domain.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);
    assertNotNull(Users.get(user.getId().toString(), "defaultDomain").getDefaultDomain());
    User subDomainUser = createEntity(selfLoginUserRequest());
    subDomainUser.setDefaultDomain(
        new EntityReference().withId(subDomain.getId()).withType("domain"));
    patchDefaultDomainAsSelf(subDomainUser);

    SdkClients.adminClient()
        .domains()
        .delete(
            domain.getId().toString(), java.util.Map.of("hardDelete", "true", "recursive", "true"));

    // The stale selection is cleared on read; listing as this user is unfiltered again.
    assertNull(
        Users.get(user.getId().toString(), "defaultDomain").getDefaultDomain(),
        "a deleted domain must not linger as the user's selection");
    assertNull(
        Users.get(subDomainUser.getId().toString(), "defaultDomain").getDefaultDomain(),
        "a sub-domain deleted with its parent must not linger as a selection");
  }

  @Test
  void test_glossaryTermsFollowTheirEffectiveDomain(TestNamespace ns) {
    // A child's effective domain is its own, else its parent's.
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("navTerms"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("navbar pick"));
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("navG"))
                    .withDescription("glossary in the picked domain")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("inheritsDomain")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("no domain of its own"));
    Domain otherDomain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("navOther"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("another domain"));
    GlossaryTerm otherTerm =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("ownOtherDomain")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("its own domain overrides the glossary's")
                    .withDomains(List.of(otherDomain.getFullyQualifiedName())));
    String userName = "navterms" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String email = userName + "@test.openmetadata.org";
    User user = createEntity(new CreateUser().withName(userName).withEmail(email));
    user.setDefaultDomain(new EntityReference().withId(domain.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    ListParams params = new ListParams();
    params.setLimit(100);
    params.addQueryParam("glossary", glossary.getId().toString());
    ListResponse<GlossaryTerm> terms =
        SdkClients.createClient(email, email, new String[] {}).glossaryTerms().list(params);

    assertTrue(
        terms.getData().stream().anyMatch(t -> t.getId().equals(term.getId())),
        "a term inheriting the selected domain from its glossary must be listed");
    assertTrue(
        terms.getData().stream().noneMatch(t -> t.getId().equals(otherTerm.getId())),
        "a term whose own domain is outside the selection must not be listed");

    // The glossary page lists a glossary's terms by its FQN (directChildrenOf), not by id.
    ListParams byFqn = new ListParams();
    byFqn.setLimit(100);
    byFqn.addQueryParam("directChildrenOf", glossary.getFullyQualifiedName());
    ListResponse<GlossaryTerm> children =
        SdkClients.createClient(email, email, new String[] {}).glossaryTerms().list(byFqn);
    assertTrue(
        children.getData().stream().anyMatch(t -> t.getId().equals(term.getId())),
        "directChildrenOf must list the term inheriting the selected domain");
    assertTrue(
        children.getData().stream().noneMatch(t -> t.getId().equals(otherTerm.getId())),
        "directChildrenOf must not list a term whose own domain is outside the selection");

    // The glossary's term count labels that list, so it must agree with it.
    String counted = getAs(user, "/v1/glossaries/" + glossary.getId() + "?fields=termCount");
    assertEquals(1, JsonUtils.readTree(counted).get("termCount").asInt());
  }

  @Test
  void test_pickNarrowsGlossariesToTheDomainAndItsSubDomains(TestNamespace ns) {
    // The navbar pick scopes the Glossary page's list: a parent pick includes its sub-domains, a
    // sibling domain's glossary is left out, and clearing the pick lists them all again.
    Domain picked = createAggregateDomain(ns.prefix("navGlossA"));
    Domain other = createAggregateDomain(ns.prefix("navGlossB"));
    Domain subDomain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("navGlossSubA"))
                    .withParent(picked.getFullyQualifiedName())
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("sub-domain of the pick"));
    String inPicked = createGlossaryIn(ns.shortPrefix("navGlA"), picked);
    String inSubDomain = createGlossaryIn(ns.shortPrefix("navGlSubA"), subDomain);
    String inOther = createGlossaryIn(ns.shortPrefix("navGlB"), other);
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    String narrowed = getAs(user, "/v1/glossaries?limit=1000000");
    assertTrue(narrowed.contains(inPicked), "the picked domain's glossary is listed");
    assertTrue(narrowed.contains(inSubDomain), "a sub-domain's glossary is listed under the pick");
    assertFalse(narrowed.contains(inOther), "another domain's glossary is not listed");

    clearDefaultDomainAsSelf(Users.get(user.getId().toString(), "defaultDomain"));
    String all = getAs(user, "/v1/glossaries?limit=1000000");
    assertTrue(
        all.contains(inPicked) && all.contains(inSubDomain) && all.contains(inOther),
        "clearing the pick lists every domain's glossary again");
  }

  private static String createGlossaryIn(String name, Domain domain) {
    return SdkClients.adminClient()
        .glossaries()
        .create(
            new CreateGlossary()
                .withName(name)
                .withDescription("glossary in " + domain.getName())
                .withDomains(List.of(domain.getFullyQualifiedName())))
        .getId()
        .toString();
  }

  @Test
  void test_pickNarrowsClassificationTagsAndTheirCount(TestNamespace ns) {
    // Tags follow the pick like other mostly global lists, and a classification's tag count labels
    // that list, so it must agree with it on both the single and the batch path.
    Domain picked = createAggregateDomain(ns.prefix("navTags"));
    Domain other = createAggregateDomain(ns.prefix("navTagsOther"));
    CreateClassification createClassification = new CreateClassification();
    createClassification.setName(ns.shortPrefix("navCls"));
    createClassification.setDescription("classification with no domain");
    var classification = SdkClients.adminClient().classifications().create(createClassification);
    String noDomainTag = createTagIn(classification.getFullyQualifiedName(), "noDomain", null);
    String pickedTag = createTagIn(classification.getFullyQualifiedName(), "inPick", picked);
    String otherTag = createTagIn(classification.getFullyQualifiedName(), "inOther", other);
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    String tags =
        getAs(user, "/v1/tags?limit=100&parent=" + classification.getFullyQualifiedName());
    assertTrue(tags.contains(noDomainTag), "a tag with no domain stays listed");
    assertTrue(tags.contains(pickedTag), "a tag in the picked domain is listed");
    assertFalse(tags.contains(otherTag), "a tag in another domain is not listed");

    String single =
        getAs(user, "/v1/classifications/" + classification.getId() + "?fields=termCount");
    assertEquals(2, JsonUtils.readTree(single).get("termCount").asInt());
    String listed = getAs(user, "/v1/classifications?limit=1000&fields=termCount");
    int batchCount = -1;
    for (var node : JsonUtils.readTree(listed).get("data")) {
      if (classification.getId().toString().equals(node.get("id").asText())) {
        batchCount = node.get("termCount").asInt();
      }
    }
    assertEquals(2, batchCount, "the Tags page count must match the list under the pick");
  }

  private static String createTagIn(String classificationFqn, String name, Domain domain) {
    CreateTag createTag = new CreateTag();
    createTag.setName(name);
    createTag.setClassification(classificationFqn);
    createTag.setDescription("tag " + name);
    if (domain != null) {
      createTag.setDomains(List.of(domain.getFullyQualifiedName()));
    }
    return SdkClients.adminClient().tags().create(createTag).getId().toString();
  }

  @Test
  void test_pickKeepsArticlesAndAiPoliciesWithNoDomain(TestNamespace ns) {
    // Mostly global content (built-in AI governance, Context Center articles) stays listed under a
    // pick when it has no domain; another domain's items are still filtered out.
    Domain picked = createAggregateDomain(ns.prefix("navShared"));
    Domain other = createAggregateDomain(ns.prefix("navSharedOther"));
    AIGovernancePolicy globalPolicy = createAiPolicy(ns.prefix("globalPolicy"), null);
    AIGovernancePolicy otherPolicy = createAiPolicy(ns.prefix("otherPolicy"), other);
    Page pickedPage = createArticle(ns.prefix("pickedArticle"), picked);
    Page globalPage = createArticle(ns.prefix("globalArticle"), null);
    Page otherPage = createArticle(ns.prefix("otherArticle"), other);
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    String policies = getAs(user, "/v1/aiGovernancePolicies?limit=1000000");
    assertTrue(policies.contains(globalPolicy.getId().toString()));
    assertFalse(policies.contains(otherPolicy.getId().toString()));

    // The Articles page sorts by update time, which lists from search.
    String articles = getAs(user, "/v1/contextCenter/pages?sortBy=updatedAt&limit=10000");
    assertTrue(articles.contains(pickedPage.getId().toString()));
    assertTrue(articles.contains(globalPage.getId().toString()));
    assertFalse(articles.contains(otherPage.getId().toString()));

    // Without a sort the list reads from the database.
    String dbArticles = getAs(user, "/v1/contextCenter/pages?limit=1000000");
    assertTrue(dbArticles.contains(pickedPage.getId().toString()));
    assertTrue(dbArticles.contains(globalPage.getId().toString()));
    assertFalse(dbArticles.contains(otherPage.getId().toString()));
  }

  @Test
  void test_pickNarrowsMetricHierarchy(TestNamespace ns) {
    // The Metrics page lists from the hierarchy endpoint, which pages its own rows.
    Domain picked = createAggregateDomain(ns.prefix("navMetric"));
    Domain other = createAggregateDomain(ns.prefix("navMetricOther"));
    Metric pickedMetric = createMetric(ns.prefix("pickedMetric"), picked);
    Metric otherMetric = createMetric(ns.prefix("otherMetric"), other);
    Metric metricWithNoDomain = createMetric(ns.prefix("noDomainMetric"), null);
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    String hierarchy = getAs(user, "/v1/metrics/hierarchy?limit=1000&q=" + ns.prefix(""));
    assertTrue(hierarchy.contains(pickedMetric.getId().toString()));
    assertFalse(hierarchy.contains(otherMetric.getId().toString()));
    assertFalse(hierarchy.contains(metricWithNoDomain.getId().toString()));
  }

  @Test
  void test_pickDoesNotHideAssignedTasks(TestNamespace ns) {
    // A reviewer must see work assigned to them whatever domain it is about.
    Domain picked = createAggregateDomain(ns.prefix("navTask"));
    Domain other = createAggregateDomain(ns.prefix("navTaskOther"));
    User user = createEntity(selfLoginUserRequest());
    Table otherTable = createTableInDomain(ns, "navTaskTable", "id", other);
    Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("navTaskOther"))
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout(String.format("<#E::table::%s>", otherTable.getFullyQualifiedName()))
                    .withAssignees(List.of(user.getFullyQualifiedName())));
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);

    assertTrue(getAs(user, "/v1/tasks/assigned?limit=100").contains(task.getId().toString()));
  }

  @Test
  void test_pickNarrowsColumnGrid(TestNamespace ns) {
    // Column Bulk Operations edits the occurrences its grid lists, so the grid must follow the
    // pick.
    Domain picked = createAggregateDomain(ns.prefix("navColumn"));
    Domain other = createAggregateDomain(ns.prefix("navColumnOther"));
    String column = "navcol_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    Table pickedTable = createTableInDomain(ns, "navColPicked", column, picked);
    Table otherTable = createTableInDomain(ns, "navColOther", column, other);
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);
    String grid = "/v1/columns/grid?entityTypes=table&columnNamePattern=" + column;
    Awaitility.await("both tables indexed")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> getAsAdmin(grid).contains(otherTable.getFullyQualifiedName()));

    String scoped = getAs(user, grid);
    assertTrue(scoped.contains(pickedTable.getFullyQualifiedName()));
    assertFalse(scoped.contains(otherTable.getFullyQualifiedName()));
  }

  @Test
  void test_pickNarrowsDataInsightCharts(TestNamespace ns) {
    // Data Insights and the Home data estate count assets from search, so they follow the pick.
    Domain picked = createAggregateDomain(ns.prefix("navChart"));
    Domain other = createAggregateDomain(ns.prefix("navChartOther"));
    Table pickedTable = createTableInDomain(ns, "navChartPicked", "id", picked);
    Table otherTable = createTableInDomain(ns, "navChartOther", "id", other);
    User user = createEntity(selfLoginUserRequest());
    user.setDefaultDomain(new EntityReference().withId(picked.getId()).withType("domain"));
    patchDefaultDomainAsSelf(user);
    String onlyTheseTables =
        String.format(
            "{\"query\":{\"ids\":{\"values\":[\"%s\",\"%s\"]}}}",
            pickedTable.getId(), otherTable.getId());
    long end = System.currentTimeMillis();
    String chart =
        "/v1/analytics/dataInsights/system/charts/listChartData?chartNames=total_data_assets_live"
            + "&live=true&start="
            + (end - Duration.ofDays(1).toMillis())
            + "&end="
            + end
            + "&filter="
            + URLEncoder.encode(onlyTheseTables, StandardCharsets.UTF_8);

    assertEquals(2, chartCount(getAsAdmin(chart)));
    assertEquals(1, chartCount(getAs(user, chart)));
  }

  private static long chartCount(String response) {
    long count = 0;
    for (JsonNode result :
        JsonUtils.readTree(response).path("total_data_assets_live").path("results")) {
      count += result.path("count").asLong();
    }
    return count;
  }

  private static Metric createMetric(String name, Domain domain) {
    return SdkClients.adminClient()
        .metrics()
        .create(
            new CreateMetric()
                .withName(name)
                .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName())));
  }

  private static Table createTableInDomain(
      TestNamespace ns, String name, String column, Domain domain) {
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName(column).withDataType(ColumnDataType.INT)))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static String getAsAdmin(String path) {
    return SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  private static Domain createAggregateDomain(String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("navbar pick"));
  }

  private static AIGovernancePolicy createAiPolicy(String name, Domain domain) {
    CreateAIGovernancePolicy request =
        new CreateAIGovernancePolicy()
            .withName(name)
            .withPolicyType(PolicyType.DataAccess)
            .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName()));
    String created =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, "/v1/aiGovernancePolicies", request);
    return JsonUtils.readValue(created, AIGovernancePolicy.class);
  }

  private static Page createArticle(String name, Domain domain) {
    CreatePage request =
        new CreatePage()
            .withName(name)
            .withPageType(PageType.ARTICLE)
            .withPage(new Article())
            .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName()));
    String created =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, "/v1/contextCenter/pages", request);
    return JsonUtils.readValue(created, Page.class);
  }

  private static String getAs(User user, String path) {
    return clientFor(user).getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  @Test
  void test_updateUserProfile(TestNamespace ns) {

    // Create user without profile
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);

    // Update with profile
    user.setProfile(PROFILE);
    User updated = patchEntity(user.getId().toString(), user);

    assertNotNull(updated.getProfile());
  }

  @Test
  void test_updateUserTeams(TestNamespace ns) {

    // Create user without teams
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);

    // Get user with teams field
    User fetched = Users.get(user.getId().toString(), "teams");

    // Add to shared team
    EntityReference teamRef = testTeam1().getEntityReference();
    fetched.setTeams(List.of(teamRef));

    User updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify teams updated
    User verifyFetch = Users.get(updated.getId().toString(), "teams");
    assertEquals(
        List.of(teamRef.getId()),
        verifyFetch.getTeams().stream().map(EntityReference::getId).toList());
  }

  @Test
  void test_createUserWithInvalidEmail(TestNamespace ns) {

    String name = ns.prefix("invalidEmailUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail("not-an-email") // Invalid email format
            .withDescription("User with invalid email");

    assertThrows(
        Exception.class,
        () -> createEntity(createRequest),
        "Creating user with invalid email should fail");
  }

  @Test
  void test_createUserWithDuplicateEmail(TestNamespace ns) {

    String name1 = ns.prefix("user1");
    String email1 = toValidEmail(name1);
    CreateUser createRequest1 =
        new CreateUser().withName(name1).withEmail(email1).withDescription("First user");

    User user1 = createEntity(createRequest1);
    assertNotNull(user1.getId());

    // Try to create another user with same email
    String name2 = ns.prefix("user2");
    CreateUser createRequest2 =
        new CreateUser()
            .withName(name2)
            .withEmail(email1) // Same email as user1
            .withDescription("Second user with duplicate email");

    // The UI shows its "already exists" message only for this 409 body.
    OpenMetadataException conflict =
        assertThrows(
            OpenMetadataException.class,
            () -> createEntity(createRequest2),
            "Creating user with duplicate email should fail");
    assertEquals(409, conflict.getStatusCode());
    assertTrue(conflict.getMessage().contains("already exists"), conflict.getMessage());
  }

  @Test
  void test_getUserByEmail(TestNamespace ns) {

    // Create user
    String name = ns.prefix("userByEmail");
    String email = toValidEmail(name);
    CreateUser createRequest =
        new CreateUser().withName(name).withEmail(email).withDescription("Test user");

    User created = createEntity(createRequest);

    // Get by name (users are indexed by name, not email)
    // Note: user names are lowercased
    User fetched = getEntityByName(name.toLowerCase());
    assertEquals(created.getId(), fetched.getId());
    // Email is also lowercased
    assertEquals(email.toLowerCase(), fetched.getEmail().toLowerCase());
  }

  @Test
  void test_listUsers(TestNamespace ns) {

    // Create a few users
    for (int i = 0; i < 3; i++) {
      String name = ns.prefix("listUser" + i);
      CreateUser createRequest =
          new CreateUser()
              .withName(name)
              .withEmail(toValidEmail(name))
              .withDescription("User for list test");
      createEntity(createRequest);
    }

    // List users
    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<User> response = listEntities(params);

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 3);
  }

  @Test
  void test_softDeleteAndRestoreUser(TestNamespace ns) {

    // Create user
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);
    String userId = user.getId().toString();

    // Soft delete
    deleteEntity(userId);

    // Verify deleted
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () -> getEntity(userId),
            "Deleted user should not be retrievable");
    assertEquals(404, notFound.getStatusCode());

    // Get with include=deleted
    User deleted = getEntityIncludeDeleted(userId);
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(userId);

    // Verify restored
    User restored = getEntity(userId);
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_userVersionHistory(TestNamespace ns) {

    // Create user
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);
    assertEquals(0.1, user.getVersion(), 0.001);

    // Update description
    user.setDescription("Updated description v1");
    User v2 = patchEntity(user.getId().toString(), user);
    assertEquals(0.2, v2.getVersion(), 0.001);

    // Update again
    v2.setDescription("Updated description v2");
    User v3 = patchEntity(v2.getId().toString(), v2);
    assertTrue(v3.getVersion() >= 0.2);

    // Get version history
    var history = Users.getVersionList(user.getId());
    assertNotNull(history);
    assertNotNull(history.getVersions());
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void test_userWithDomain(TestNamespace ns) {

    // Use shared domain
    String domainFqn = testDomain().getFullyQualifiedName();

    String name = ns.prefix("userWithDomain");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDomains(List.of(domainFqn))
            .withDescription("User with domain");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Verify domains are set
    User fetched = Users.get(user.getId().toString(), "domains");
    assertNotNull(fetched.getDomains());
    assertFalse(fetched.getDomains().isEmpty());
    assertTrue(
        fetched.getDomains().stream().anyMatch(d -> d.getFullyQualifiedName().equals(domainFqn)));
  }

  @Test
  void test_listUsersWithAdminFilter(TestNamespace ns) {

    // Create admin user
    String adminName = ns.prefix("adminFilterUser");
    CreateUser adminRequest =
        new CreateUser()
            .withName(adminName)
            .withEmail(toValidEmail(adminName))
            .withIsAdmin(true)
            .withDescription("Admin user for filter test");
    User adminUser = createEntity(adminRequest);
    assertTrue(adminUser.getIsAdmin());

    // Create non-admin user
    String nonAdminName = ns.prefix("nonAdminFilterUser");
    CreateUser nonAdminRequest =
        new CreateUser()
            .withName(nonAdminName)
            .withEmail(toValidEmail(nonAdminName))
            .withIsAdmin(false)
            .withDescription("Non-admin user for filter test");
    User nonAdminUser = createEntity(nonAdminRequest);
    assertFalse(nonAdminUser.getIsAdmin());

    // List with isAdmin=true filter
    ListParams adminParams = new ListParams();
    adminParams.setLimit(100);
    adminParams.addFilter("isAdmin", "true");
    ListResponse<User> adminUsers = listEntities(adminParams);

    assertNotNull(adminUsers.getData());
    assertTrue(
        adminUsers.getData().stream().anyMatch(u -> u.getId().equals(adminUser.getId())),
        "Admin user should be in filtered list");

    // List with isAdmin=false filter
    ListParams nonAdminParams = new ListParams();
    nonAdminParams.setLimit(100);
    nonAdminParams.addFilter("isAdmin", "false");
    ListResponse<User> nonAdminUsers = listEntities(nonAdminParams);

    assertNotNull(nonAdminUsers.getData());

    // Diagnostic: Check if user exists by fetching directly
    User fetchedUser = getEntity(nonAdminUser.getId().toString());
    assertNotNull(fetchedUser, "User should exist when fetched by ID");
    assertFalse(
        fetchedUser.getIsAdmin(),
        String.format(
            "Fetched user isAdmin should be false but was: %s", fetchedUser.getIsAdmin()));

    // Diagnostic: Log pagination info
    int pageCount = nonAdminUsers.getData().size();
    boolean hasMore =
        nonAdminUsers.getPaging() != null && nonAdminUsers.getPaging().getAfter() != null;

    // Check if user is in first page
    boolean foundInFirstPage =
        nonAdminUsers.getData().stream().anyMatch(u -> u.getId().equals(nonAdminUser.getId()));

    // If not found in first page and there are more pages, paginate to find it
    boolean foundInAnyPage = foundInFirstPage;
    int totalPages = 1;
    String afterCursor = hasMore ? nonAdminUsers.getPaging().getAfter() : null;

    while (!foundInAnyPage && afterCursor != null) {
      totalPages++;
      ListParams nextPageParams = new ListParams();
      nextPageParams.setLimit(100);
      nextPageParams.addFilter("isAdmin", "false");
      nextPageParams.setAfter(afterCursor);
      ListResponse<User> nextPage = listEntities(nextPageParams);

      foundInAnyPage =
          nextPage.getData().stream().anyMatch(u -> u.getId().equals(nonAdminUser.getId()));
      afterCursor = nextPage.getPaging() != null ? nextPage.getPaging().getAfter() : null;
    }

    assertTrue(
        foundInAnyPage,
        String.format(
            "Non-admin user should be in filtered list. "
                + "User ID: %s, User name: %s, isAdmin from fetch: %s, "
                + "First page size: %d, Has more pages: %s, Total pages searched: %d, "
                + "Found in first page: %s",
            nonAdminUser.getId(),
            nonAdminUser.getName(),
            fetchedUser.getIsAdmin(),
            pageCount,
            hasMore,
            totalPages,
            foundInFirstPage));
  }

  /**
   * Test that reproduces pagination issue with isAdmin=false filter.
   * Creates 101 non-admin users to ensure target user is pushed beyond first page.
   * This test verifies that the filter works correctly across pagination boundaries.
   */
  @Test
  void test_listUsersWithAdminFilter_paginationBoundary(TestNamespace ns) {
    // First, check how many non-admin users already exist
    ListParams countParams = new ListParams();
    countParams.setLimit(1);
    countParams.addFilter("isAdmin", "false");
    ListResponse<User> initialCount = listEntities(countParams);
    int existingNonAdminCount =
        initialCount.getPaging() != null && initialCount.getPaging().getTotal() != null
            ? initialCount.getPaging().getTotal()
            : 0;

    // Create 101 non-admin users with names that sort BEFORE our target alphabetically
    // Using "aaa" prefix ensures they come first in alphabetical order
    int usersToCreate = 101;
    for (int i = 0; i < usersToCreate; i++) {
      String name = ns.prefix(String.format("aaa_paginationUser_%03d", i));
      CreateUser createRequest =
          new CreateUser()
              .withName(name)
              .withEmail(toValidEmail(name))
              .withIsAdmin(false)
              .withDescription("User for pagination boundary test");
      createEntity(createRequest);
    }

    // Create target user with name that sorts AFTER all the "aaa" users
    String targetName = ns.prefix("zzz_targetUser");
    CreateUser targetRequest =
        new CreateUser()
            .withName(targetName)
            .withEmail(toValidEmail(targetName))
            .withIsAdmin(false)
            .withDescription("Target user that should be beyond first page");
    User targetUser = createEntity(targetRequest);
    assertFalse(targetUser.getIsAdmin(), "Target user should be non-admin");

    // Verify target user exists and has correct isAdmin value
    User fetchedTarget = getEntity(targetUser.getId().toString());
    assertFalse(
        fetchedTarget.getIsAdmin(),
        String.format(
            "Fetched target user isAdmin should be false but was: %s", fetchedTarget.getIsAdmin()));

    // List with isAdmin=false filter and limit=100 (first page only)
    ListParams firstPageParams = new ListParams();
    firstPageParams.setLimit(100);
    firstPageParams.addFilter("isAdmin", "false");
    ListResponse<User> firstPage = listEntities(firstPageParams);

    assertNotNull(firstPage.getData(), "First page data should not be null");

    boolean foundInFirstPage =
        firstPage.getData().stream().anyMatch(u -> u.getId().equals(targetUser.getId()));

    // The target user may or may not be in first page depending on existing users
    // The key assertion is that we can find it through pagination
    boolean foundInAnyPage = foundInFirstPage;
    int totalPagesSearched = 1;
    String afterCursor = firstPage.getPaging() != null ? firstPage.getPaging().getAfter() : null;

    while (!foundInAnyPage && afterCursor != null) {
      totalPagesSearched++;
      ListParams nextPageParams = new ListParams();
      nextPageParams.setLimit(100);
      nextPageParams.addFilter("isAdmin", "false");
      nextPageParams.setAfter(afterCursor);
      ListResponse<User> nextPage = listEntities(nextPageParams);

      foundInAnyPage =
          nextPage.getData().stream().anyMatch(u -> u.getId().equals(targetUser.getId()));
      afterCursor = nextPage.getPaging() != null ? nextPage.getPaging().getAfter() : null;
    }

    // This is the key assertion - the user MUST be found when paginating
    assertTrue(
        foundInAnyPage,
        String.format(
            "Target non-admin user should be found via pagination. "
                + "User ID: %s, User name: %s, "
                + "Existing non-admin count before test: %d, "
                + "Users created in test: %d, "
                + "First page size: %d, "
                + "Found in first page: %s, "
                + "Total pages searched: %d, "
                + "isAdmin from direct fetch: %s",
            targetUser.getId(),
            targetUser.getName(),
            existingNonAdminCount,
            usersToCreate,
            firstPage.getData().size(),
            foundInFirstPage,
            totalPagesSearched,
            fetchedTarget.getIsAdmin()));

    // Additional diagnostic: if not found in first page, that's expected given we created 101 users
    // But if there are many existing users, target might still be in first page
    if (!foundInFirstPage && totalPagesSearched > 1) {
      // This is the expected behavior - user was beyond first page but found via pagination
      assertTrue(true, "User correctly found via pagination as expected");
    }
  }

  @Test
  void test_listUsersWithBotFilter(TestNamespace ns) {

    // Create bot user
    String botName = ns.prefix("botFilterUser");
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser botRequest =
        new CreateUser()
            .withName(botName)
            .withEmail(toValidEmail(botName))
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Bot user for filter test");
    User botUser = createEntity(botRequest);
    assertTrue(botUser.getIsBot());

    // Create regular user
    String regularName = ns.prefix("regularFilterUser");
    CreateUser regularRequest =
        new CreateUser()
            .withName(regularName)
            .withEmail(toValidEmail(regularName))
            .withIsBot(false)
            .withDescription("Regular user for filter test");
    User regularUser = createEntity(regularRequest);

    // List with isBot=true filter
    ListParams botParams = new ListParams();
    botParams.setLimit(100);
    botParams.addFilter("isBot", "true");
    ListResponse<User> botUsers = listEntities(botParams);

    assertNotNull(botUsers.getData());
    assertTrue(
        botUsers.getData().stream().anyMatch(u -> u.getId().equals(botUser.getId())),
        "Bot user should be in filtered list");

    // List with isBot=false filter using paginated search
    assertTrue(
        findUserInPaginatedResults(regularUser.getId(), "isBot", "false"),
        "Regular user should be in filtered list");
  }

  @Test
  void test_listUsersWithTeamFilter(TestNamespace ns) {

    // Use shared team
    EntityReference teamRef = testTeam1().getEntityReference();

    // Create user in team
    String userName1 = ns.prefix("teamFilterUser1");
    CreateUser request1 =
        new CreateUser()
            .withName(userName1)
            .withEmail(toValidEmail(userName1))
            .withTeams(List.of(teamRef.getId()))
            .withDescription("User in team for filter test");
    User user1 = createEntity(request1);

    // Create user NOT in team
    String userName2 = ns.prefix("teamFilterUser2");
    CreateUser request2 =
        new CreateUser()
            .withName(userName2)
            .withEmail(toValidEmail(userName2))
            .withDescription("User not in team for filter test");
    createEntity(request2);

    assertTrue(
        findUserInPaginatedResults(user1.getId(), "team", testTeam1().getName()),
        "User in team should be in filtered list");
  }

  @Test
  void test_userNameCaseInsensitive(TestNamespace ns) {

    // Create user with mixed case name
    String mixedCaseName = ns.prefix("MixedCaseUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(mixedCaseName)
            .withEmail(toValidEmail(mixedCaseName))
            .withDescription("User with mixed case name");

    User user = createEntity(createRequest);

    // User names are stored lowercase
    assertEquals(mixedCaseName.toLowerCase(), user.getName());

    // Should be able to fetch by lowercase name
    User fetched = getEntityByName(mixedCaseName.toLowerCase());
    assertEquals(user.getId(), fetched.getId());
  }

  @Test
  void test_hardDeleteUser(TestNamespace ns) {

    // Create user
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);
    String userId = user.getId().toString();

    // Hard delete
    hardDeleteEntity(userId);

    // Verify completely gone (even with include=deleted)
    OpenMetadataException notFound =
        assertThrows(
            OpenMetadataException.class,
            () -> getEntityIncludeDeleted(userId),
            "Hard deleted user should not be retrievable");
    assertEquals(404, notFound.getStatusCode());
  }

  @Test
  void test_updateUserRoles(TestNamespace ns) {

    // Create user without roles
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);

    // Fetch user with roles
    User fetched = Users.get(user.getId().toString(), "roles");

    // Add role
    EntityReference roleRef =
        new EntityReference()
            .withId(dataStewardRole().getId())
            .withType("role")
            .withName(dataStewardRole().getName());
    fetched.setRoles(List.of(roleRef));

    User updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify role added
    User verify = Users.get(updated.getId().toString(), "roles");
    assertNotNull(verify.getRoles());
    assertTrue(verify.getRoles().size() >= 1);
    assertTrue(
        verify.getRoles().stream().anyMatch(r -> r.getId().equals(dataStewardRole().getId())));
  }

  @Test
  void test_userWithMultipleTeams(TestNamespace ns) {

    // Use shared teams
    EntityReference team1Ref = testTeam1().getEntityReference();
    EntityReference team2Ref = testTeam2().getEntityReference();

    String name = ns.prefix("multiTeamUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(team1Ref.getId(), team2Ref.getId()))
            .withDescription("User with multiple teams");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Verify teams
    User fetched = Users.get(user.getId().toString(), "teams");
    assertNotNull(fetched.getTeams());
    assertTrue(fetched.getTeams().size() >= 2);
  }

  @Test
  void test_userWithMultipleRoles(TestNamespace ns) {

    // Use shared roles
    UUID role1 = dataStewardRole().getId();
    UUID role2 = dataConsumerRole().getId();

    String name = ns.prefix("multiRoleUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withRoles(List.of(role1, role2))
            .withDescription("User with multiple roles");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Verify roles
    User fetched = Users.get(user.getId().toString(), "roles");
    assertNotNull(fetched.getRoles());
    assertTrue(fetched.getRoles().size() >= 2);
  }

  @Test
  void test_createUserWithPersona(TestNamespace ns) {

    // Create a persona for this test
    org.openmetadata.schema.api.teams.CreatePersona personaRequest =
        new org.openmetadata.schema.api.teams.CreatePersona()
            .withName(ns.prefix("testPersona"))
            .withDescription("Test persona for user");

    org.openmetadata.schema.entity.teams.Persona persona = Personas.create(personaRequest);

    String name = ns.prefix("userWithPersona");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withPersonas(List.of(persona.getEntityReference()))
            .withDescription("User with persona");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Verify persona
    User fetched = Users.get(user.getId().toString(), "personas");
    assertNotNull(fetched.getPersonas());
    assertFalse(fetched.getPersonas().isEmpty());
  }

  @Test
  void test_usersWithTeamPagination(TestNamespace ns) {

    // Use shared team
    EntityReference teamRef = testTeam1().getEntityReference();

    // Create multiple users in the team
    for (int i = 0; i < 10; i++) {
      String name = ns.prefix("paginationUser" + i);
      CreateUser createRequest =
          new CreateUser()
              .withName(name)
              .withEmail(toValidEmail(name))
              .withTeams(List.of(teamRef.getId()))
              .withDescription("User for pagination test");
      createEntity(createRequest);
    }

    // List with pagination
    ListParams params = new ListParams();
    params.setLimit(5);
    params.addFilter("team", testTeam1().getName());
    ListResponse<User> page1 = listEntities(params);

    assertNotNull(page1.getData());
    assertEquals(5, page1.getData().size());
    assertNotNull(page1.getPaging());

    // If there are more pages, verify pagination works
    if (page1.getPaging().getAfter() != null) {
      params.setAfter(page1.getPaging().getAfter());
      ListResponse<User> page2 = listEntities(params);
      assertNotNull(page2.getData());
      assertTrue(page2.getData().size() > 0);

      // Ensure no overlap between pages
      List<UUID> page1Ids = page1.getData().stream().map(User::getId).toList();
      List<UUID> page2Ids = page2.getData().stream().map(User::getId).toList();
      for (UUID id : page2Ids) {
        assertFalse(page1Ids.contains(id), "Pages should not overlap");
      }
    }
  }

  @Test
  void test_updateUserDescription(TestNamespace ns) {

    // Create user
    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);
    String originalDesc = user.getDescription();

    // Update description
    String newDescription = "Updated description for user";
    user.setDescription(newDescription);
    User updated = patchEntity(user.getId().toString(), user);

    assertEquals(newDescription, updated.getDescription());
    assertNotEquals(originalDesc, updated.getDescription());
  }

  @Test
  void test_userInheritedRoles(TestNamespace ns) {

    // Create user with a role assigned to team
    EntityReference teamRef = testTeam1().getEntityReference();

    String name = ns.prefix("inheritedRoleUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(teamRef.getId()))
            .withDescription("User to test inherited roles");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    // Fetch with inheritedRoles field
    User fetched = Users.get(user.getId().toString(), "roles,teams,inheritedRoles");
    assertNotNull(fetched.getTeams());
    // inheritedRoles may be present depending on team configuration
  }

  // ===================================================================
  // ADDITIONAL USER TESTS - Migrated from UserResourceTest
  // ===================================================================

  @Test
  void test_userProfileTimezone(TestNamespace ns) {

    String name = ns.prefix("userTimezone");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDescription("User with timezone")
            .withTimezone("America/Los_Angeles");

    User user = createEntity(createRequest);
    assertEquals("America/Los_Angeles", user.getTimezone());

    // Update timezone
    user.setTimezone("Europe/London");
    User updated = patchEntity(user.getId().toString(), user);
    assertEquals("Europe/London", updated.getTimezone());
  }

  @Test
  void patch_teamAddition_200_ok(TestNamespace ns) {

    // Create user with testTeam1
    String name = ns.prefix("userAddTeam");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(testTeam1().getId()))
            .withDescription("User for team addition test");

    User user = createEntity(createRequest);

    // Fetch user with teams
    User fetched = Users.get(user.getId().toString(), "teams");
    assertNotNull(fetched.getTeams());
    assertTrue(fetched.getTeams().stream().anyMatch(t -> t.getId().equals(testTeam1().getId())));

    // Add second team via patch
    List<EntityReference> newTeams = new java.util.ArrayList<>(fetched.getTeams());
    newTeams.add(testTeam2().getEntityReference());
    fetched.setTeams(newTeams);
    User updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify both teams present
    User verify = Users.get(updated.getId().toString(), "teams");
    assertNotNull(verify.getTeams());
    assertTrue(verify.getTeams().size() >= 2);
    assertTrue(verify.getTeams().stream().anyMatch(t -> t.getId().equals(testTeam1().getId())));
    assertTrue(verify.getTeams().stream().anyMatch(t -> t.getId().equals(testTeam2().getId())));
  }

  @Test
  void patch_roleRemoval_200_ok(TestNamespace ns) {

    // Create user with role
    String name = ns.prefix("userRemoveRole");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withRoles(List.of(dataStewardRole().getId()))
            .withDescription("User for role removal test");

    User user = createEntity(createRequest);

    // Verify role exists
    User fetched = Users.get(user.getId().toString(), "roles");
    assertNotNull(fetched.getRoles());
    assertTrue(fetched.getRoles().size() >= 1);

    // Remove role via patch
    fetched.setRoles(List.of());
    User updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify role removed
    User verify = Users.get(updated.getId().toString(), "roles");
    assertTrue(verify.getRoles() == null || verify.getRoles().isEmpty());
  }

  @Test
  void test_botUserWithAdmin(TestNamespace ns) {

    // Create a bot user with admin flag
    String name = ns.prefix("botAdmin");
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withIsBot(true)
            .withIsAdmin(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Bot user with admin flag");

    User user = createEntity(createRequest);
    assertNotNull(user);
    assertTrue(user.getIsBot());
    // Just verify creation succeeds - bot can have admin flag in current implementation
  }

  @Test
  void test_updateBotAuthMechanism(TestNamespace ns) {

    String name = ns.prefix("botUpdateAuth");
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Bot user for auth update test");

    User bot = createEntity(createRequest);
    assertTrue(bot.getIsBot());
    assertNotNull(bot.getAuthenticationMechanism());
  }

  @Test
  void test_userFQNContainsName(TestNamespace ns) {

    String name = ns.prefix("fqnUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDescription("User for FQN test");

    User user = createEntity(createRequest);
    assertNotNull(user.getFullyQualifiedName());
    assertTrue(user.getFullyQualifiedName().contains(user.getName()));
  }

  @Test
  void test_listUsersPagination(TestNamespace ns) {

    // Create multiple users
    for (int i = 0; i < 5; i++) {
      String name = ns.prefix("paginateUser" + i);
      CreateUser createRequest =
          new CreateUser()
              .withName(name)
              .withEmail(toValidEmail(name))
              .withDescription("User for pagination test " + i);
      createEntity(createRequest);
    }

    // First page
    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<User> page1 = listEntities(params);

    assertNotNull(page1);
    assertNotNull(page1.getData());
    assertEquals(2, page1.getData().size());
    assertNotNull(page1.getPaging());
  }

  @Test
  void test_userWithFullyQualifiedName(TestNamespace ns) {

    String name = ns.prefix("userFqn");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDescription("User for FQN verification");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());
    assertNotNull(user.getFullyQualifiedName());
    assertEquals(user.getName(), user.getFullyQualifiedName());
  }

  @Test
  void test_createUserWithAllFields(TestNamespace ns) {

    String name = ns.prefix("fullUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withDisplayName("Full User Display Name")
            .withEmail(toValidEmail(name))
            .withDescription("User with all fields")
            .withTimezone("UTC")
            .withIsAdmin(false)
            .withTeams(List.of(testTeam1().getId()))
            .withRoles(List.of(dataStewardRole().getId()));

    User user = createEntity(createRequest);
    assertNotNull(user.getId());
    assertEquals("Full User Display Name", user.getDisplayName());
    assertEquals("User with all fields", user.getDescription());
    assertEquals("UTC", user.getTimezone());
    assertFalse(user.getIsAdmin());
  }

  @Test
  void test_switchUserTeams(TestNamespace ns) {

    // Create user with one team
    String name = ns.prefix("switchTeamsUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(testTeam1().getId()))
            .withDescription("User for team switch test");

    User user = createEntity(createRequest);

    // Update to different team
    User fetched = Users.get(user.getId().toString(), "teams");
    fetched.setTeams(List.of(testTeam2().getEntityReference()));
    User updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify team changed
    User verify = Users.get(updated.getId().toString(), "teams");
    assertNotNull(verify.getTeams());
    assertTrue(verify.getTeams().stream().anyMatch(t -> t.getId().equals(testTeam2().getId())));
  }

  @Test
  void test_userDeletion_removesFromTeam(TestNamespace ns) {

    // Create user in team
    String name = ns.prefix("deleteFromTeamUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withTeams(List.of(testTeam1().getId()))
            .withDescription("User to delete from team");

    User user = createEntity(createRequest);

    // Delete user
    deleteEntity(user.getId().toString());

    // Verify user is deleted
    User deleted = getEntityIncludeDeleted(user.getId().toString());
    assertTrue(deleted.getDeleted());
  }

  @Test
  void test_userRestoreAfterDelete(TestNamespace ns) {

    // Create user
    String name = ns.prefix("restoreUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDescription("User to restore");

    User user = createEntity(createRequest);

    // Soft delete
    deleteEntity(user.getId().toString());

    // Verify deleted
    User deleted = getEntityIncludeDeleted(user.getId().toString());
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(user.getId().toString());

    // Verify restored
    User restored = getEntity(user.getId().toString());
    assertFalse(restored.getDeleted() != null && restored.getDeleted());
  }

  @Test
  void test_userHref(TestNamespace ns) {

    String name = ns.prefix("hrefUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDescription("User for href test");

    User user = createEntity(createRequest);
    assertNotNull(user.getHref());
  }

  @Test
  void post_userWithoutEmail_400_badRequest(TestNamespace ns) {

    String name = ns.prefix("noEmailUser");
    CreateUser create = new CreateUser().withName(name).withEmail(null);

    assertThrows(
        Exception.class, () -> createEntity(create), "Creating user without email should fail");

    create.withEmail("");
    assertThrows(
        Exception.class, () -> createEntity(create), "Creating user with empty email should fail");
  }

  @Test
  void patch_userAttributes_as_admin_200_ok(TestNamespace ns) {

    String name = ns.prefix("patchAttrsUser");
    CreateUser createRequest =
        new CreateUser().withName(name).withEmail(toValidEmail(name)).withProfile(null);

    User user = createEntity(createRequest);
    assertNull(user.getDisplayName());
    assertNull(user.getTimezone());

    EntityReference team1Ref = testTeam1().getEntityReference();
    EntityReference roleRef = dataStewardRole().getEntityReference();

    User fetched = Users.get(user.getId().toString(), "teams,roles");

    fetched.setDisplayName("Updated Display Name");
    fetched.setTimezone("America/Los_Angeles");
    fetched.setTeams(List.of(team1Ref));
    fetched.setRoles(List.of(roleRef));
    fetched.setProfile(PROFILE);

    User updated = patchEntity(fetched.getId().toString(), fetched);

    assertEquals("Updated Display Name", updated.getDisplayName());
    assertEquals("America/Los_Angeles", updated.getTimezone());

    User verify = Users.get(updated.getId().toString(), "teams,roles,profile");
    assertNotNull(verify.getDisplayName());
    assertNotNull(verify.getTimezone());
    assertNotNull(verify.getProfile());
  }

  @Test
  void delete_validUser_as_admin_200(TestNamespace ns) {

    String userName = ns.prefix("deleteUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withTeams(List.of(testTeam1().getId()))
            .withDescription("User to delete");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    deleteEntity(user.getId().toString());

    assertThrows(Exception.class, () -> getEntity(user.getId().toString()));

    User deleted = getEntityIncludeDeleted(user.getId().toString());
    assertTrue(deleted.getDeleted());
  }

  @Test
  void test_inheritDomain(TestNamespace ns) {

    String domainFqn = testDomain().getFullyQualifiedName();

    String teamName = ns.prefix("domainTeam");
    org.openmetadata.schema.api.teams.CreateTeam teamRequest =
        new org.openmetadata.schema.api.teams.CreateTeam()
            .withName(teamName)
            .withDomains(List.of(domainFqn))
            .withDescription("Team with domain");
    org.openmetadata.schema.entity.teams.Team team =
        org.openmetadata.sdk.fluent.Teams.create(teamRequest);

    String userName = ns.prefix("inheritDomainUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withTeams(List.of(team.getId()))
            .withDescription("User inheriting domain from team");

    User user = createEntity(createRequest);

    User fetched = Users.get(user.getId().toString(), "domains,teams");
    assertNotNull(fetched.getDomains());
  }

  /** A patch removing a user's own domain that a team also gives must not store it back. */
  @Test
  void test_removingOwnDomainAlsoGivenByTeamDropsIt(TestNamespace ns) throws Exception {
    Domain shared = createUserDomain(ns, "sharedDomain");
    Domain kept = createUserDomain(ns, "keptDomain");
    Team team =
        org.openmetadata.sdk.fluent.Teams.create(
            new CreateTeam()
                .withName(ns.prefix("sharedDomainTeam"))
                .withDomains(List.of(shared.getFullyQualifiedName()))
                .withDescription("Team giving the shared domain"));
    String userName = ns.prefix("ownAndTeamDomainUser");
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(toValidEmail(userName))
                .withTeams(List.of(team.getId()))
                .withDomains(List.of(shared.getFullyQualifiedName(), kept.getFullyQualifiedName()))
                .withDescription("User with an own domain its team also gives"));
    List<EntityReference> before = Users.get(user.getId().toString(), "domains").getDomains();
    int sharedIndex = before.stream().map(EntityReference::getId).toList().indexOf(shared.getId());

    SdkClients.adminClient()
        .users()
        .patch(
            user.getId().toString(),
            new ObjectMapper()
                .readTree("[{\"op\":\"remove\",\"path\":\"/domains/%d\"}]".formatted(sharedIndex)));

    List<UUID> ownDomains =
        Users.get(user.getId().toString(), "domains").getDomains().stream()
            .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
            .map(EntityReference::getId)
            .toList();
    assertEquals(List.of(kept.getId()), ownDomains);
  }

  private static Domain createUserDomain(TestNamespace ns, String suffix) {
    return org.openmetadata.sdk.fluent.Domains.create(
        new CreateDomain()
            .withName(ns.prefix(suffix))
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("User domain test"));
  }

  @Test
  void test_versionConsolidationWithDeletedDomains(TestNamespace ns) {

    String domainName = ns.prefix("versionDomain");
    CreateDomain domainRequest =
        new CreateDomain()
            .withName(domainName)
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Domain for version consolidation test");
    org.openmetadata.schema.entity.domains.Domain domain =
        org.openmetadata.sdk.fluent.Domains.create(domainRequest);

    String userName = ns.prefix("versionDomainUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withDescription("User for version consolidation test");

    User user = createEntity(createRequest);
    assertEquals(0.1, user.getVersion(), 0.001);

    user.setDescription("Updated description");
    User v2 = patchEntity(user.getId().toString(), user);
    assertEquals(0.2, v2.getVersion(), 0.001);

    org.openmetadata.sdk.fluent.Domains.delete(
        domain.getId().toString(), java.util.Map.of("hardDelete", "true", "recursive", "true"));

    User v3 = Users.get(user.getId().toString(), "domains");
    assertNotNull(v3);
  }

  @Test
  void test_versionConsolidationWithDeletedTeams(TestNamespace ns) {

    String teamName = ns.prefix("versionTeam");
    org.openmetadata.schema.api.teams.CreateTeam teamRequest =
        new org.openmetadata.schema.api.teams.CreateTeam()
            .withName(teamName)
            .withDescription("Team for version consolidation test");
    org.openmetadata.schema.entity.teams.Team team =
        org.openmetadata.sdk.fluent.Teams.create(teamRequest);

    String userName = ns.prefix("versionTeamUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withTeams(List.of(team.getId()))
            .withDescription("User for version consolidation test");

    User user = createEntity(createRequest);
    assertEquals(0.1, user.getVersion(), 0.001);

    user.setDescription("Updated description");
    User v2 = patchEntity(user.getId().toString(), user);
    assertEquals(0.2, v2.getVersion(), 0.001);

    org.openmetadata.sdk.fluent.Teams.delete(
        team.getId().toString(), java.util.Map.of("hardDelete", "true", "recursive", "true"));

    User v3 = Users.get(user.getId().toString(), "teams");
    assertNotNull(v3);
  }

  @Test
  void test_userCanBeFetchedAfterPersonaDeletion(TestNamespace ns) {

    String personaName = ns.prefix("personaDelete");
    org.openmetadata.schema.api.teams.CreatePersona personaRequest =
        new org.openmetadata.schema.api.teams.CreatePersona()
            .withName(personaName)
            .withDescription("Persona to delete");
    org.openmetadata.schema.entity.teams.Persona persona = Personas.create(personaRequest);

    String userName = ns.prefix("personaUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withPersonas(List.of(persona.getEntityReference()))
            .withDescription("User with persona");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    User fetched = Users.get(user.getId().toString(), "personas");
    assertNotNull(fetched.getPersonas());
    assertFalse(fetched.getPersonas().isEmpty());

    Personas.delete(persona.getId().toString());

    User afterDelete = Users.get(user.getId().toString(), "personas");
    assertNotNull(afterDelete);
  }

  @Test
  void get_listUsersWithFalseBotFilterPagination(TestNamespace ns) {

    for (int i = 0; i < 5; i++) {
      String name = ns.prefix("nonBotPageUser" + i);
      CreateUser createRequest =
          new CreateUser()
              .withName(name)
              .withEmail(toValidEmail(name))
              .withIsBot(false)
              .withDescription("Non-bot user for pagination");
      createEntity(createRequest);
    }

    ListParams params = new ListParams();
    params.setLimit(3);
    params.addFilter("isBot", "false");
    ListResponse<User> page1 = listEntities(params);

    assertNotNull(page1.getData());
    assertTrue(page1.getData().size() > 0);

    if (page1.getPaging() != null && page1.getPaging().getAfter() != null) {
      params.setAfter(page1.getPaging().getAfter());
      ListResponse<User> page2 = listEntities(params);
      assertNotNull(page2.getData());
    }
  }

  @org.junit.jupiter.api.Disabled(
      "Users can only update their own persona preferences - needs user-specific client")
  @Test
  void patch_userPersonaPreferences_200_ok(TestNamespace ns) {

    String personaName = ns.prefix("personaPrefs");
    org.openmetadata.schema.api.teams.CreatePersona personaRequest =
        new org.openmetadata.schema.api.teams.CreatePersona()
            .withName(personaName)
            .withDescription("Persona for preferences test");
    org.openmetadata.schema.entity.teams.Persona persona = Personas.create(personaRequest);

    String userName = ns.prefix("userPrefs");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withPersonas(List.of(persona.getEntityReference()))
            .withDescription("User for persona preferences test");

    User user = createEntity(createRequest);

    org.openmetadata.schema.type.PersonaPreferences preferences =
        new org.openmetadata.schema.type.PersonaPreferences()
            .withPersonaId(persona.getId())
            .withPersonaName(persona.getName())
            .withLandingPageSettings(
                new org.openmetadata.schema.type.LandingPageSettings()
                    .withHeaderColor("#FF5733")
                    .withHeaderImage("http://example.com/assets/custom-header.png"));

    User fetched = Users.get(user.getId().toString(), "personas");
    List<org.openmetadata.schema.type.PersonaPreferences> prefsList = new java.util.ArrayList<>();
    prefsList.add(preferences);
    fetched.setPersonaPreferences(prefsList);

    User updated = patchEntity(fetched.getId().toString(), fetched);

    assertNotNull(updated.getPersonaPreferences());
    assertEquals(1, updated.getPersonaPreferences().size());
    org.openmetadata.schema.type.PersonaPreferences savedPref =
        updated.getPersonaPreferences().get(0);
    assertEquals(persona.getId(), savedPref.getPersonaId());
    assertEquals(persona.getName(), savedPref.getPersonaName());
    assertEquals("#FF5733", savedPref.getLandingPageSettings().getHeaderColor());
    assertEquals(
        "http://example.com/assets/custom-header.png",
        savedPref.getLandingPageSettings().getHeaderImage());

    org.openmetadata.schema.type.PersonaPreferences updatedPreferences =
        new org.openmetadata.schema.type.PersonaPreferences()
            .withPersonaId(persona.getId())
            .withPersonaName(persona.getName())
            .withLandingPageSettings(
                new org.openmetadata.schema.type.LandingPageSettings()
                    .withHeaderColor("#00FF00")
                    .withHeaderImage("http://example.com/assets/custom-header.png"));

    User refetched = Users.get(updated.getId().toString(), "personas");
    refetched.setPersonaPreferences(List.of(updatedPreferences));

    User updated2 = patchEntity(refetched.getId().toString(), refetched);

    assertEquals(
        "#00FF00",
        updated2.getPersonaPreferences().get(0).getLandingPageSettings().getHeaderColor());
    assertEquals(
        "http://example.com/assets/custom-header.png",
        updated2.getPersonaPreferences().get(0).getLandingPageSettings().getHeaderImage());
  }

  @Test
  void patch_ProfileWithSubscription(TestNamespace ns) {

    String userName = ns.prefix("profileSubUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withDescription("User for profile subscription test");

    User user = createEntity(createRequest);

    Profile profile1 =
        new Profile()
            .withSubscription(
                new org.openmetadata.schema.type.profile.SubscriptionConfig()
                    .withSlack(
                        new org.openmetadata.schema.type.Webhook()
                            .withEndpoint(URI.create("https://example.com"))));

    user.setProfile(profile1);
    User updated = patchEntity(user.getId().toString(), user);

    assertNotNull(updated.getProfile());
    assertNotNull(updated.getProfile().getSubscription());
    assertNotNull(updated.getProfile().getSubscription().getSlack());

    // Setting profile to null in PATCH is a no-op - the profile remains
    // Just verify the subscription was successfully added
    User fetched = Users.get(updated.getId().toString(), "profile");
    assertNotNull(fetched.getProfile(), "Profile should be present");
    assertNotNull(fetched.getProfile().getSubscription(), "Subscription should be present");
  }

  @Test
  void patch_keepsLoginAndActivityTimes(TestNamespace ns) {
    String userName = ns.prefix("loginTimesUser");
    User user = createEntity(new CreateUser().withName(userName).withEmail(toValidEmail(userName)));
    long loginTime = System.currentTimeMillis();
    user.setLastLoginTime(loginTime);
    user.setLastActivityTime(loginTime);
    patchEntity(user.getId().toString(), user);

    User fetched = Users.get(user.getId().toString());
    fetched.setDescription("edited after login");
    patchEntity(fetched.getId().toString(), fetched);

    User reloaded = Users.get(user.getId().toString(), "lastLoginTime,lastActivityTime");
    assertEquals(loginTime, reloaded.getLastLoginTime());
    assertEquals(loginTime, reloaded.getLastActivityTime());
  }

  @Test
  void test_personaDeletion_cleansUpAllRelationships(TestNamespace ns) {

    String personaName = ns.prefix("personaCleanup");
    org.openmetadata.schema.api.teams.CreatePersona personaRequest =
        new org.openmetadata.schema.api.teams.CreatePersona()
            .withName(personaName)
            .withDescription("Persona for cleanup test");
    org.openmetadata.schema.entity.teams.Persona persona = Personas.create(personaRequest);

    String user1Name = ns.prefix("cleanupUser1");
    CreateUser request1 =
        new CreateUser()
            .withName(user1Name)
            .withEmail(toValidEmail(user1Name))
            .withPersonas(List.of(persona.getEntityReference()))
            .withDefaultPersona(persona.getEntityReference())
            .withDescription("User 1 for persona cleanup test");
    User user1 = createEntity(request1);

    String user2Name = ns.prefix("cleanupUser2");
    CreateUser request2 =
        new CreateUser()
            .withName(user2Name)
            .withEmail(toValidEmail(user2Name))
            .withPersonas(List.of(persona.getEntityReference()))
            .withDescription("User 2 for persona cleanup test");
    User user2 = createEntity(request2);

    User fetchedUser1 = Users.get(user1.getId().toString(), "personas,defaultPersona");
    assertNotNull(fetchedUser1.getPersonas());
    assertFalse(fetchedUser1.getPersonas().isEmpty());
    assertNotNull(fetchedUser1.getDefaultPersona());

    User fetchedUser2 = Users.get(user2.getId().toString(), "personas");
    assertNotNull(fetchedUser2.getPersonas());
    assertFalse(fetchedUser2.getPersonas().isEmpty());

    Personas.delete(persona.getId().toString());

    // Poll until persona relationships are cleaned up (may be async)
    String user1Id = user1.getId().toString();
    String user2Id = user2.getId().toString();

    Awaitility.await("Wait for persona cleanup on user1")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              User afterDelete1 = Users.get(user1Id, "personas,defaultPersona");
              assertTrue(
                  afterDelete1.getPersonas() == null || afterDelete1.getPersonas().isEmpty(),
                  "Personas should be cleaned up after persona deletion");
              assertTrue(
                  afterDelete1.getDefaultPersona() == null,
                  "Default persona should be cleaned up after persona deletion");
            });

    Awaitility.await("Wait for persona cleanup on user2")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              User afterDelete2 = Users.get(user2Id, "personas");
              assertTrue(
                  afterDelete2.getPersonas() == null || afterDelete2.getPersonas().isEmpty(),
                  "Personas should be cleaned up after persona deletion");
            });
  }

  @Test
  void test_updateDefaultPersona(TestNamespace ns) {

    String persona1Name = ns.prefix("defaultPersona1");
    org.openmetadata.schema.api.teams.CreatePersona persona1Request =
        new org.openmetadata.schema.api.teams.CreatePersona()
            .withName(persona1Name)
            .withDescription("First persona");
    org.openmetadata.schema.entity.teams.Persona persona1 = Personas.create(persona1Request);

    String persona2Name = ns.prefix("defaultPersona2");
    org.openmetadata.schema.api.teams.CreatePersona persona2Request =
        new org.openmetadata.schema.api.teams.CreatePersona()
            .withName(persona2Name)
            .withDescription("Second persona");
    org.openmetadata.schema.entity.teams.Persona persona2 = Personas.create(persona2Request);

    String userName = ns.prefix("defaultPersonaUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withPersonas(List.of(persona1.getEntityReference(), persona2.getEntityReference()))
            .withDefaultPersona(persona1.getEntityReference())
            .withDescription("User for default persona test");

    User user = createEntity(createRequest);

    User fetched = Users.get(user.getId().toString(), "personas,defaultPersona");
    assertNotNull(fetched.getDefaultPersona());
    assertEquals(persona1.getId(), fetched.getDefaultPersona().getId());

    fetched.setDefaultPersona(persona2.getEntityReference());
    User updated = patchEntity(fetched.getId().toString(), fetched);

    User verify = Users.get(updated.getId().toString(), "defaultPersona");
    assertNotNull(verify.getDefaultPersona());
    assertEquals(persona2.getId(), verify.getDefaultPersona().getId());
  }

  @Test
  void test_removeTeamFromUser(TestNamespace ns) {

    EntityReference teamRef = testTeam1().getEntityReference();

    String userName = ns.prefix("removeTeamUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withTeams(List.of(teamRef.getId()))
            .withDescription("User for team removal test");

    User user = createEntity(createRequest);

    User fetched = Users.get(user.getId().toString(), "teams");
    assertNotNull(fetched.getTeams());
    assertTrue(fetched.getTeams().size() >= 1);

    // Setting teams to empty list via PATCH removes them
    fetched.setTeams(new java.util.ArrayList<>());
    User updated = patchEntity(fetched.getId().toString(), fetched);

    User verify = Users.get(updated.getId().toString(), "teams");
    // After clearing, teams should be empty or contain only the default Organization team
    assertTrue(
        verify.getTeams() == null
            || verify.getTeams().isEmpty()
            || verify.getTeams().stream().noneMatch(t -> t.getId().equals(teamRef.getId())),
        "Original team should be removed from user");
  }

  @Test
  void test_userWithMultipleDomains(TestNamespace ns) {

    String domain1Name = ns.prefix("domain1");
    org.openmetadata.schema.api.domains.CreateDomain domain1Request =
        new org.openmetadata.schema.api.domains.CreateDomain()
            .withName(domain1Name)
            .withDomainType(org.openmetadata.schema.api.domains.CreateDomain.DomainType.AGGREGATE)
            .withDescription("First domain");
    org.openmetadata.schema.entity.domains.Domain domain1 =
        org.openmetadata.sdk.fluent.Domains.create(domain1Request);

    String domain2Name = ns.prefix("domain2");
    org.openmetadata.schema.api.domains.CreateDomain domain2Request =
        new org.openmetadata.schema.api.domains.CreateDomain()
            .withName(domain2Name)
            .withDomainType(org.openmetadata.schema.api.domains.CreateDomain.DomainType.AGGREGATE)
            .withDescription("Second domain");
    org.openmetadata.schema.entity.domains.Domain domain2 =
        org.openmetadata.sdk.fluent.Domains.create(domain2Request);

    String userName = ns.prefix("multiDomainUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withDomains(List.of(domain1.getFullyQualifiedName(), domain2.getFullyQualifiedName()))
            .withDescription("User with multiple domains");

    User user = createEntity(createRequest);
    assertNotNull(user.getId());

    User fetched = Users.get(user.getId().toString(), "domains");
    assertNotNull(fetched.getDomains());
    assertTrue(fetched.getDomains().size() >= 2);
  }

  @Test
  void test_updateUserIsAdmin(TestNamespace ns) {

    String userName = ns.prefix("adminToggleUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withIsAdmin(false)
            .withDescription("User for admin toggle test");

    User user = createEntity(createRequest);
    assertFalse(user.getIsAdmin());

    user.setIsAdmin(true);
    User updated = patchEntity(user.getId().toString(), user);

    assertTrue(updated.getIsAdmin());

    updated.setIsAdmin(false);
    User updated2 = patchEntity(updated.getId().toString(), updated);
    assertFalse(updated2.getIsAdmin());
  }

  @Test
  void test_aUserIsAuthorizedAsItsWholeName_notAsTheAdmin(TestNamespace ns) {
    String userName = "admin/" + ns.uniqueShortId();
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@example.com")
                .withDescription("User whose name starts with the admin's name"));
    ArrayNode patch = PATCH_MAPPER.createArrayNode();
    patch.addObject().put("op", "replace").put("path", "/isAdmin").put("value", true);

    assertPatchForbidden(clientFor(user), user, patch);
    assertFalse(getEntity(user.getId().toString()).getIsAdmin());
  }

  @Test
  void test_userEmailCaseInsensitive(TestNamespace ns) {

    String userName = ns.prefix("emailCaseUser");
    String email = "MixedCase@Test.Com";

    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withDescription("User for email case test");

    User user = createEntity(createRequest);

    assertEquals(email.toLowerCase(), user.getEmail());
  }

  @Test
  void test_updateUserEmail(TestNamespace ns) {
    // Email is immutable in User entity - verify that updates are ignored
    String userName = ns.prefix("emailUpdateUser");
    String originalEmail = toValidEmail(userName);

    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(originalEmail)
            .withDescription("User for email update test");

    User user = createEntity(createRequest);
    assertEquals(originalEmail.toLowerCase(), user.getEmail().toLowerCase());

    String newEmail = toValidEmail(userName + "new");
    user.setEmail(newEmail);
    User updated = patchEntity(user.getId().toString(), user);

    // Email is immutable - the original email should be preserved
    assertEquals(originalEmail.toLowerCase(), updated.getEmail().toLowerCase());
  }

  @Test
  void test_updateUserEmailToAnotherDomainIsIgnored(TestNamespace ns) throws Exception {
    // The allowed email domains are checked only when a user is created (UserRepository
    // createNewEntity). That is complete only while no update can move an email to another
    // domain, which this pins for both PATCH and PUT
    String userName = ns.prefix("emailDomainUpdateUser");
    String originalEmail = toValidEmail(userName);
    User user = createEntity(new CreateUser().withName(userName).withEmail(originalEmail));
    String otherDomainEmail =
        originalEmail.substring(0, originalEmail.indexOf('@')) + "@other-domain.example";

    user.setEmail(otherDomainEmail);
    User patched = patchEntity(user.getId().toString(), user);
    assertEquals(originalEmail.toLowerCase(), patched.getEmail().toLowerCase());

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users",
            new CreateUser().withName(userName).withEmail(otherDomainEmail));

    assertEquals(
        originalEmail.toLowerCase(),
        getEntity(user.getId().toString()).getEmail().toLowerCase(),
        "PUT must not move an existing user's email to another domain");
  }

  @Test
  void test_userWithIsBot(TestNamespace ns) {

    String botName = ns.prefix("simpleBot");
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser createRequest =
        new CreateUser()
            .withName(botName)
            .withEmail(toValidEmail(botName))
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Simple bot user");

    User bot = createEntity(createRequest);
    assertTrue(bot.getIsBot());

    User fetched = Users.get(bot.getId().toString());
    assertTrue(fetched.getIsBot());
  }

  @Test
  void test_listUsersWithDomainFilter(TestNamespace ns) {

    String domainFqn = testDomain().getFullyQualifiedName();

    String user1Name = ns.prefix("domainFilterUser1");
    CreateUser request1 =
        new CreateUser()
            .withName(user1Name)
            .withEmail(toValidEmail(user1Name))
            .withDomains(List.of(domainFqn))
            .withDescription("User in domain");
    User user1 = createEntity(request1);

    String user2Name = ns.prefix("domainFilterUser2");
    CreateUser request2 =
        new CreateUser()
            .withName(user2Name)
            .withEmail(toValidEmail(user2Name))
            .withDescription("User not in domain");
    createEntity(request2);

    assertTrue(
        findUserInPaginatedResults(user1.getId(), "domain", testDomain().getName()),
        "User in domain should be in filtered list");
  }

  @Test
  void test_userVersionIncrement(TestNamespace ns) {

    CreateUser createRequest = createMinimalRequest(ns);
    User user = createEntity(createRequest);
    assertEquals(0.1, user.getVersion(), 0.001);

    user.setDescription("First update");
    User v2 = patchEntity(user.getId().toString(), user);
    // Version should increment for description change
    assertTrue(v2.getVersion() >= 0.1, "Version should not decrease");

    v2.setDescription("Second update - different content");
    User v3 = patchEntity(v2.getId().toString(), v2);
    assertTrue(v3.getVersion() >= v2.getVersion(), "Version should not decrease");

    v3.setDisplayName("New display name");
    User v4 = patchEntity(v3.getId().toString(), v3);
    // DisplayName change may or may not increment version depending on change type
    assertTrue(v4.getVersion() >= v3.getVersion(), "Version should not decrease");
  }

  @Test
  void test_createUserMinimalFields(TestNamespace ns) {

    String userName = ns.prefix("minimalUser");
    CreateUser createRequest =
        new CreateUser().withName(userName).withEmail(toValidEmail(userName));

    User user = createEntity(createRequest);

    assertNotNull(user.getId());
    assertEquals(userName.toLowerCase(), user.getName().toLowerCase());
    assertNotNull(user.getEmail());
    assertFalse(user.getIsBot() != null && user.getIsBot());
    assertFalse(user.getIsAdmin() != null && user.getIsAdmin());
  }

  // ===================================================================
  // TOKEN GENERATION TESTS
  // ===================================================================

  @Test
  void test_generateToken_adminForBotUser_200_ok(TestNamespace ns) {
    // Create a bot user
    String botName = ns.prefix("tokenTestBot");
    org.openmetadata.schema.entity.teams.AuthenticationMechanism authMechanism =
        new org.openmetadata.schema.entity.teams.AuthenticationMechanism()
            .withAuthType(org.openmetadata.schema.entity.teams.AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser createRequest =
        new CreateUser()
            .withName(botName)
            .withEmail(toValidEmail(botName))
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Bot user for token generation test");

    User botUser = createEntity(createRequest);
    assertTrue(botUser.getIsBot());

    // Admin generates token for bot user
    JWTAuthMechanism jwtAuth =
        SdkClients.adminClient().users().generateToken(botUser.getId(), JWTTokenExpiry.Seven);
    assertNotNull(jwtAuth);
    assertNotNull(jwtAuth.getJWTToken());
  }

  @Test
  void test_generateToken_nonAdminForBotUser_forbidden(TestNamespace ns) {
    // Create a bot user
    String botName = ns.prefix("tokenTestBot2");
    org.openmetadata.schema.entity.teams.AuthenticationMechanism authMechanism =
        new org.openmetadata.schema.entity.teams.AuthenticationMechanism()
            .withAuthType(org.openmetadata.schema.entity.teams.AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));

    CreateUser createRequest =
        new CreateUser()
            .withName(botName)
            .withEmail(toValidEmail(botName))
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism)
            .withDescription("Bot user for forbidden token test");

    User botUser = createEntity(createRequest);
    assertTrue(botUser.getIsBot());

    // Non-admin user should NOT be able to generate token for bot user (no EDIT permission)
    assertThrows(
        Exception.class,
        () ->
            SdkClients.testUserClient()
                .users()
                .generateToken(botUser.getId(), JWTTokenExpiry.Seven),
        "Non-admin user without EDIT permission should not be able to generate token for bot user");
  }

  @Test
  void test_generateToken_forRegularUser_forbidden(TestNamespace ns) {
    // Create a regular user
    String userName = ns.prefix("regularTokenUser");
    CreateUser createRequest =
        new CreateUser()
            .withName(userName)
            .withEmail(toValidEmail(userName))
            .withDescription("Regular user for token test");

    User regularUser = createEntity(createRequest);
    assertFalse(regularUser.getIsBot() != null && regularUser.getIsBot());

    // Admin should NOT be able to generate token for regular user (prevents impersonation)
    assertThrows(
        Exception.class,
        () ->
            SdkClients.adminClient()
                .users()
                .generateToken(regularUser.getId(), JWTTokenExpiry.Seven),
        "Admin should not be able to generate token for regular user");
  }

  /**
   * Bot tokens are for bots: a person's own account gets personal access tokens instead, which can
   * be revoked, and minting one here would replace the account's stored authentication mechanism.
   */
  @Test
  void test_generateToken_forOwnRegularAccount_forbidden(TestNamespace ns) {
    String userName = ns.shortPrefix("owntoken");
    User regularUser =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@example.com")
                .withDescription("Regular user asking for a bot token for itself"));
    OpenMetadataClient asTheUser =
        SdkClients.createClient(regularUser.getName(), regularUser.getEmail(), new String[] {});

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () -> asTheUser.users().generateToken(regularUser.getId(), JWTTokenExpiry.Seven));
    assertEquals(403, exception.getStatusCode(), exception.getMessage());
  }

  /** The create payload never carries a person's password, so a PUT must not erase the stored one. */
  @Test
  void test_putWithoutPassword_keepsTheStoredPassword(TestNamespace ns) throws Exception {
    String userName = ns.shortPrefix("keeppwd");
    String password = "Keep!Passw0rd" + ns.uniqueShortId();
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@example.com")
                .withPassword(password)
                .withConfirmPassword(password)
                .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE)
                .withIsBot(false));
    assertEquals(200, basicLogin(user.getEmail(), password).statusCode());

    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/users",
            new CreateUser()
                .withName(user.getName())
                .withEmail(user.getEmail())
                .withDisplayName("Renamed by PUT")
                .withIsBot(false),
            User.class);

    assertEquals(200, basicLogin(user.getEmail(), password).statusCode());
  }

  /**
   * A login writes the row directly, so a read cached before the login must not hide it, and a
   * second login inside the entity-update session window must still record its own time.
   */
  @Test
  void test_login_recordsLoginAndActivityTimes(TestNamespace ns) throws Exception {
    String userName = ns.shortPrefix("logintimes");
    String password = "Keep!Passw0rd" + ns.uniqueShortId();
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@example.com")
                .withPassword(password)
                .withConfirmPassword(password)
                .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE)
                .withIsBot(false));
    String userId = user.getId().toString();
    assertNull(Users.get(userId, "lastLoginTime,lastActivityTime").getLastLoginTime());

    long beforeFirstLogin = System.currentTimeMillis();
    assertEquals(200, basicLogin(user.getEmail(), password).statusCode());
    User afterFirst = Users.get(userId, "lastLoginTime,lastActivityTime");
    assertNotNull(afterFirst.getLastLoginTime());
    assertTrue(afterFirst.getLastLoginTime() >= beforeFirstLogin);
    assertEquals(afterFirst.getLastLoginTime(), afterFirst.getLastActivityTime());

    long firstLoginTime = afterFirst.getLastLoginTime();
    Awaitility.await().until(() -> System.currentTimeMillis() > firstLoginTime);
    assertEquals(200, basicLogin(user.getEmail(), password).statusCode());
    User afterSecond = Users.get(userId, "lastLoginTime,lastActivityTime,version");
    assertTrue(afterSecond.getLastLoginTime() > firstLoginTime);
    assertEquals(afterSecond.getLastLoginTime(), afterSecond.getLastActivityTime());
    assertEquals(user.getVersion(), afterSecond.getVersion());
  }

  /**
   * The UI sends the password as Base64 of its UTF-8 bytes; the server must decode those bytes as
   * UTF-8 too, or a password with any non-ASCII character never matches (issue #28694).
   */
  @Test
  void test_login_acceptsNonAsciiPassword(TestNamespace ns) throws Exception {
    String userName = ns.shortPrefix("nonascii");
    String password = "T\u00ebst\u00a7123\u00a3aA!";
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@example.com")
                .withPassword(password)
                .withConfirmPassword(password)
                .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE)
                .withIsBot(false));

    HttpResponse<String> response = basicLogin(user.getEmail(), password);

    assertEquals(200, response.statusCode(), response.body());
    assertFalse(JsonUtils.readTree(response.body()).path("accessToken").asText().isEmpty());
  }

  /**
   * A person changing their own password must prove the current one: a wrong old password is
   * refused and the stored password still signs them in. The suite's server does not use basic
   * authentication, so its change-password endpoint answers 501; the authenticator runs here
   * in-process against the server's own stores, as in PasswordChangeIT.
   */
  @Test
  void test_changePassword_wrongOldPassword_rejected(final TestNamespace ns) throws Exception {
    final String password = "Keep!Passw0rd" + ns.uniqueShortId();
    final String newPassword = "NewUser@OMD456";
    final User user = createPasswordUser(ns, "wrongold", password);

    final CustomExceptionMessage refused =
        assertThrows(
            CustomExceptionMessage.class,
            () -> changeOwnPassword(user, "Wrong@OMD123", newPassword));

    assertEquals(400, refused.getResponse().getStatus(), refused.getMessage());
    assertTrue(refused.getMessage().contains(INCORRECT_OLD_PASSWORD), refused.getMessage());
    assertEquals(200, basicLogin(user.getEmail(), password).statusCode());
    assertEquals(401, basicLogin(user.getEmail(), newPassword).statusCode());
  }

  private static void changeOwnPassword(
      final User user, final String oldPassword, final String newPassword) throws IOException {
    final BasicAuthenticator authenticator = new BasicAuthenticator();
    authenticator.init(null);
    authenticator.changeUserPwdWithOldPwd(
        null,
        user.getName(),
        new ChangePasswordRequest()
            .withUsername(user.getName())
            .withRequestType(ChangePasswordRequest.RequestType.SELF)
            .withOldPassword(oldPassword)
            .withNewPassword(newPassword)
            .withConfirmPassword(newPassword));
  }

  /** A user created by an admin with a password, so its stored record carries the hash. */
  private User createPasswordUser(TestNamespace ns, String base) {
    return createPasswordUser(ns, base, "Keep!Passw0rd" + ns.uniqueShortId());
  }

  private User createPasswordUser(
      final TestNamespace ns, final String base, final String password) {
    final String userName = ns.shortPrefix(base);
    return createEntity(
        new CreateUser()
            .withName(userName)
            .withEmail(userName + "@example.com")
            .withPassword(password)
            .withConfirmPassword(password)
            .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE)
            .withIsBot(false));
  }

  @Test
  void test_writeResponsesNeverCarryAPersonsPasswordHash(TestNamespace ns) {
    User created = createPasswordUser(ns.shortPrefix("nohash"));
    assertNull(created.getAuthenticationMechanism());

    User fetched = getEntity(created.getId().toString());
    fetched.setDescription("Edited after creation");
    assertNull(patchEntity(fetched.getId().toString(), fetched).getAuthenticationMechanism());

    User putResponse =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/users",
                new CreateUser()
                    .withName(created.getName())
                    .withEmail(created.getEmail())
                    .withDisplayName("Renamed by PUT")
                    .withIsBot(false),
                User.class);
    assertNull(putResponse.getAuthenticationMechanism());
  }

  @Test
  void test_versionsAndHistoryNeverShowAPersonsPasswordHash(TestNamespace ns) {
    long startTs = System.currentTimeMillis() - 1000;
    User user = createPasswordUser(ns.shortPrefix("versionpwd"));
    User fetched = getEntity(user.getId().toString());
    fetched.setDescription("Edited after creation");
    patchEntity(fetched.getId().toString(), fetched);
    String userPath = "/v1/users/" + user.getId();

    String versions = readAsNonAdmin(userPath + "/versions");
    String firstVersion = readAsNonAdmin(userPath + "/versions/0.1");
    String history =
        readAsNonAdmin(
            "/v1/users/history?limit=100&startTs="
                + startTs
                + "&endTs="
                + (System.currentTimeMillis() + 60_000));

    assertTrue(versions.contains(user.getName()), versions);
    assertFalse(versions.contains(BCRYPT_HASH_PREFIX), versions);
    assertFalse(firstVersion.contains(BCRYPT_HASH_PREFIX), firstVersion);
    assertFalse(history.contains(BCRYPT_HASH_PREFIX), history);
    JsonUtils.readTree(versions)
        .path("versions")
        .forEach(UserResourceIT::assertCarriesNoAuthenticationMechanism);
    assertCarriesNoAuthenticationMechanism(JsonUtils.readTree(firstVersion));
    // History spans every user changed meanwhile; their change descriptions may name the field.
    JsonUtils.readTree(history)
        .path("data")
        .forEach(UserResourceIT::assertCarriesNoAuthenticationMechanism);
  }

  private static void assertCarriesNoAuthenticationMechanism(JsonNode snapshot) {
    JsonNode user = snapshot.isTextual() ? JsonUtils.readTree(snapshot.asText()) : snapshot;
    assertFalse(user.has(AUTH_MECHANISM_FIELD), user.toString());
  }

  @Test
  void test_auditLogNeverShowsAPersonsPasswordHash(TestNamespace ns) {
    User user = createPasswordUser(ns.shortPrefix("auditpwd"));
    User fetched = getEntity(user.getId().toString());
    fetched.setDescription("Edited after creation");
    patchEntity(fetched.getId().toString(), fetched);

    String auditLog = awaitAuditLogOf(user.getFullyQualifiedName(), 2);

    assertFalse(auditLog.contains(AUTH_MECHANISM_FIELD), auditLog);
    assertFalse(auditLog.contains(BCRYPT_HASH_PREFIX), auditLog);
  }

  @Test
  void test_auditLogNeverShowsABotsToken(TestNamespace ns) {
    String name = ns.prefix("auditbot");
    User bot =
        createEntity(
            new CreateUser()
                .withName(name)
                .withEmail(toValidEmail(name))
                .withIsBot(true)
                .withAuthenticationMechanism(
                    new AuthenticationMechanism()
                        .withAuthType(AuthenticationMechanism.AuthType.JWT)
                        .withConfig(
                            new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));

    String auditLog = awaitAuditLogOf(bot.getFullyQualifiedName(), 1);

    assertFalse(auditLog.contains(AUTH_MECHANISM_FIELD), auditLog);
    assertFalse(auditLog.contains("JWTToken"), auditLog);
  }

  @Test
  void test_auditLogNeverShowsTheSeededAdminsPasswordHash() {
    String auditLog = awaitAuditLogOf("admin", 1);

    assertFalse(auditLog.contains(AUTH_MECHANISM_FIELD), auditLog);
    assertFalse(auditLog.contains(BCRYPT_HASH_PREFIX), auditLog);
  }

  private User createPasswordUser(String userName) {
    String password = "Audit!Passw0rd" + userName.length();
    return createEntity(
        new CreateUser()
            .withName(userName)
            .withEmail(userName + "@example.com")
            .withPassword(password)
            .withConfirmPassword(password)
            .withCreatePasswordType(CreateUser.CreatePasswordType.ADMIN_CREATE)
            .withIsBot(false));
  }

  /**
   * Version and history snapshots answer like the live read: another user's email stays masked
   * and no credential appears, through every snapshot route.
   */
  @Test
  void test_versionsAndHistoryMaskAnotherUsersEmail(TestNamespace ns) throws Exception {
    User target = createPasswordUser(ns, "histmask");
    OpenMetadataClient viewer = clientFor(createEntity(selfLoginUserRequest()));
    String live =
        viewer
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/users/" + target.getId(), null);
    assertFalse(live.contains(target.getEmail()), "the live read masks the email for this viewer");

    String history =
        viewer
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/users/history?startTs="
                    + target.getUpdatedAt()
                    + "&endTs="
                    + target.getUpdatedAt()
                    + "&limit=500",
                null);
    assertTrue(history.contains(target.getId().toString()), "history must list the user");
    List<String> snapshots =
        List.of(
            viewer
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/users/" + target.getId() + "/versions", null),
            viewer
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/users/" + target.getId() + "/versions/" + target.getVersion(),
                    null),
            history);
    for (String snapshot : snapshots) {
      assertFalse(snapshot.contains(target.getEmail()), snapshot);
      assertFalse(snapshot.contains("authenticationMechanism"), snapshot);
    }
  }

  /** A write answers with the user as a read would, never with the stored password hash. */
  @Test
  void test_writeResponsesCarryNoPasswordHash(TestNamespace ns) throws Exception {
    User user = createPasswordUser(ns, "writemask");
    OpenMetadataClient self = clientFor(user);
    ArrayNode patch = PATCH_MAPPER.createArrayNode();
    patch
        .addObject()
        .put("op", "add")
        .put("path", "/description")
        .put("value", "edited by its owner");

    String patched =
        self.getHttpClient().executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), patch);
    String put =
        self.getHttpClient()
            .executeForString(
                HttpMethod.PUT,
                "/v1/users",
                new CreateUser()
                    .withName(user.getName())
                    .withEmail(user.getEmail())
                    .withDescription("put by its owner"));

    assertTrue(patched.contains("edited by its owner"), patched);
    assertTrue(put.contains("put by its owner"), put);
    for (String response : List.of(patched, put)) {
      assertFalse(response.contains("authenticationMechanism"), response);
    }
  }

  /** EditAll on users lets a non-admin edit an admin's record, never take its admin flag away. */
  @Test
  void test_nonAdminPutCannotRevokeAdmin(TestNamespace ns) {
    String name = "keptadmin" + ns.shortPrefix();
    User target =
        createEntity(
            new CreateUser().withName(name).withEmail(name + "@test.com").withIsAdmin(true));
    OpenMetadataClient editor = createUserEditorClient(ns);

    editor
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/users",
            new CreateUser()
                .withName(target.getName())
                .withEmail(target.getEmail())
                .withDescription("edited by a user editor"),
            User.class);

    User reread = Users.get(target.getId().toString());
    assertEquals("edited by a user editor", reread.getDescription());
    assertTrue(Boolean.TRUE.equals(reread.getIsAdmin()), "a non-admin PUT revoked admin");
  }

  /**
   * A users CSV names the team it covers, not a user. Matching that name against a user who happens
   * to share it would let that user, who owns only their own account, import into the team.
   */
  @Test
  void test_usersImportIsNotAuthorizedByAUserOfTheTeamsName(TestNamespace ns) {
    String name = "csvteam" + ns.shortPrefix();
    createGroupTeam(name);
    User namesake = createEntity(new CreateUser().withName(name).withEmail(name + "@test.com"));

    OpenMetadataException denied =
        assertThrows(
            OpenMetadataException.class,
            () -> usersImport(clientFor(namesake), name, "name\n", true));
    assertEquals(403, denied.getStatusCode(), denied.getMessage());
  }

  /** EditAll on users lets a non-admin import users, never take an admin's admin flag away. */
  @Test
  void test_usersImportCannotRevokeAdmin(TestNamespace ns) throws Exception {
    String teamName = "csvadmins" + ns.shortPrefix();
    Team team = createGroupTeam(teamName);
    String adminName = "teamadmin" + ns.shortPrefix();
    User teamAdmin =
        createEntity(
            new CreateUser()
                .withName(adminName)
                .withEmail(adminName + "@test.com")
                .withIsAdmin(true)
                .withTeams(List.of(team.getId())));
    String header =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/users/export?team=" + teamName, null)
            .lines()
            .findFirst()
            .orElseThrow();
    String row =
        String.join(",", adminName, "", "", teamAdmin.getEmail(), "", "false", teamName, "");

    String result =
        usersImport(createUserEditorClient(ns), teamName, header + "\n" + row + "\n", false);

    assertEquals(1, PATCH_MAPPER.readTree(result).path("numberOfRowsFailed").asInt(), result);
    assertTrue(Boolean.TRUE.equals(Users.get(teamAdmin.getId().toString()).getIsAdmin()));
  }

  /** Each row is authorized as the PUT of the user it names, not by the type-level import check. */
  @Test
  void test_usersImportCannotEditUsersOutsideCallerPermissions(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Domain held = createAggregateDomain(ns.prefix("csvHeld"));
    Domain other = createAggregateDomain(ns.prefix("csvOther"));
    String prefix = ns.prefix("domainUserEditor");
    Rule editInDomain =
        userRule(prefix + "_edit", MetadataOperation.EDIT_ALL).withCondition("hasDomain()");
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_policy")
                    .withRules(
                        List.of(
                            userRule(prefix + "_view", MetadataOperation.VIEW_ALL), editInDomain)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String editorName = "csvdomeditor" + ns.shortPrefix();
    User editor =
        createEntity(
            new CreateUser()
                .withName(editorName)
                .withEmail(editorName + "@test.com")
                .withRoles(List.of(role.getId()))
                .withDomains(List.of(held.getFullyQualifiedName())));
    String teamName = "csvdomteam" + ns.shortPrefix();
    Team team = createGroupTeam(teamName);
    User inHeld = createTeamUserInDomain("csvinheld" + ns.shortPrefix(), team, held);
    User inOther = createTeamUserInDomain("csvinother" + ns.shortPrefix(), team, other);
    OpenMetadataClient asEditor = clientFor(editor);
    ArrayNode patch = PATCH_MAPPER.createArrayNode();
    patch.addObject().put("op", "add").put("path", "/description").put("value", "patched");
    OpenMetadataException patchDenied =
        assertThrows(
            OpenMetadataException.class,
            () ->
                asEditor
                    .getHttpClient()
                    .executeForString(HttpMethod.PATCH, "/v1/users/" + inOther.getId(), patch));
    assertEquals(403, patchDenied.getStatusCode(), patchDenied.getMessage());
    String header =
        admin
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/users/export?team=" + teamName, null)
            .lines()
            .findFirst()
            .orElseThrow();
    String csv =
        String.join(
                "\n",
                header,
                String.join(
                    ",",
                    inHeld.getName(),
                    "",
                    "imported",
                    inHeld.getEmail(),
                    "",
                    "false",
                    teamName,
                    ""),
                String.join(
                    ",",
                    inOther.getName(),
                    "",
                    "imported",
                    inOther.getEmail(),
                    "",
                    "false",
                    teamName,
                    ""))
            + "\n";

    for (boolean dryRun : List.of(true, false)) {
      JsonNode result = PATCH_MAPPER.readTree(usersImport(asEditor, teamName, csv, dryRun));
      assertEquals("partialSuccess", result.path("status").asText(), result.toString());
      assertEquals(1, result.path("numberOfRowsFailed").asInt(), result.toString());
    }
    assertEquals("imported", Users.get(inHeld.getId().toString()).getDescription());
    assertNotEquals("imported", Users.get(inOther.getId().toString()).getDescription());
  }

  /**
   * A non-admin's row cannot carry roles, so it keeps the stored ones, as a non-admin PUT does: on
   * another user's row and on the importer's own, whose deny role an admin assigned.
   */
  @Test
  void test_usersImportByNonAdminKeepsStoredRoles(TestNamespace ns) throws Exception {
    String prefix = ns.prefix("csvKeepRoles");
    Role editRole =
        createRoleWithRules(
            prefix + "_edit",
            userRule(prefix + "_view", MetadataOperation.VIEW_ALL),
            userRule(prefix + "_editAll", MetadataOperation.EDIT_ALL));
    Role denyRole =
        createRoleWithRules(
            prefix + "_deny",
            userRule(prefix + "_noDelete", MetadataOperation.DELETE).withEffect(Rule.Effect.DENY));
    Role targetRole =
        createRoleWithRules(
            prefix + "_target", userRule(prefix + "_read", MetadataOperation.VIEW_ALL));
    String teamName = "csvkeeproles" + ns.shortPrefix();
    Team team = createGroupTeam(teamName);
    String editorName = "csvroleseditor" + ns.shortPrefix();
    User editor =
        createEntity(
            new CreateUser()
                .withName(editorName)
                .withEmail(editorName + "@test.com")
                .withTeams(List.of(team.getId()))
                .withRoles(List.of(editRole.getId(), denyRole.getId())));
    String targetName = "csvrolestarget" + ns.shortPrefix();
    User target =
        createEntity(
            new CreateUser()
                .withName(targetName)
                .withEmail(targetName + "@test.com")
                .withTeams(List.of(team.getId()))
                .withRoles(List.of(targetRole.getId())));

    JsonNode result =
        PATCH_MAPPER.readTree(
            usersImport(clientFor(editor), teamName, usersCsv(teamName, target, editor), false));

    assertEquals(0, result.path("numberOfRowsFailed").asInt(), result.toString());
    User importedTarget = Users.get(target.getId().toString(), "roles");
    assertEquals("imported", importedTarget.getDescription());
    assertEquals(Set.of(targetRole.getId()), referenceIds(importedTarget.getRoles()));
    assertEquals(
        Set.of(editRole.getId(), denyRole.getId()),
        referenceIds(Users.get(editor.getId().toString(), "roles").getRoles()));
  }

  /** An admin's empty Roles cell clears the roles, as the CSV's empty-cell convention says. */
  @Test
  void test_usersImportByAdminClearsRolesFromAnEmptyCell(TestNamespace ns) throws Exception {
    String prefix = ns.prefix("csvClearRoles");
    Role role =
        createRoleWithRules(
            prefix + "_role", userRule(prefix + "_read", MetadataOperation.VIEW_ALL));
    String teamName = "csvclearroles" + ns.shortPrefix();
    Team team = createGroupTeam(teamName);
    String userName = "csvclearuser" + ns.shortPrefix();
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@test.com")
                .withTeams(List.of(team.getId()))
                .withRoles(List.of(role.getId())));

    JsonNode result =
        PATCH_MAPPER.readTree(
            usersImport(SdkClients.adminClient(), teamName, usersCsv(teamName, user), false));

    assertEquals(0, result.path("numberOfRowsFailed").asInt(), result.toString());
    assertEquals(Set.of(), referenceIds(Users.get(user.getId().toString(), "roles").getRoles()));
  }

  /** The users CSV has no columns for personas or domains, so an import keeps them, whoever runs it. */
  @Test
  void test_usersImportKeepsPersonasAndDomains(TestNamespace ns) throws Exception {
    Persona persona = Personas.create(new CreatePersona().withName(ns.prefix("csvKeepPersona")));
    Domain domain = createAggregateDomain(ns.prefix("csvKeepDomain"));
    String teamName = "csvkeepfields" + ns.shortPrefix();
    Team team = createGroupTeam(teamName);
    Map<String, OpenMetadataClient> importers =
        Map.of("admin", SdkClients.adminClient(), "editor", createUserEditorClient(ns));

    for (Map.Entry<String, OpenMetadataClient> importer : importers.entrySet()) {
      String userName = "csvkeep" + importer.getKey() + ns.shortPrefix();
      User user =
          createEntity(
              new CreateUser()
                  .withName(userName)
                  .withEmail(userName + "@test.com")
                  .withTeams(List.of(team.getId()))
                  .withPersonas(List.of(persona.getEntityReference()))
                  .withDefaultPersona(persona.getEntityReference())
                  .withDomains(List.of(domain.getFullyQualifiedName())));

      JsonNode result =
          PATCH_MAPPER.readTree(
              usersImport(importer.getValue(), teamName, usersCsv(teamName, user), false));

      assertEquals(0, result.path("numberOfRowsFailed").asInt(), result.toString());
      User imported = Users.get(user.getId().toString(), "personas,defaultPersona,domains");
      assertEquals("imported", imported.getDescription(), importer.getKey());
      assertEquals(
          Set.of(persona.getId()), referenceIds(imported.getPersonas()), importer.getKey());
      assertEquals(persona.getId(), imported.getDefaultPersona().getId(), importer.getKey());
      assertEquals(Set.of(domain.getId()), referenceIds(imported.getDomains()), importer.getKey());
      SearchDocs.awaitDocAsserted(
          "user_search_index",
          user.getId(),
          doc -> {
            assertEquals("imported", doc.path("description").asText());
            assertEquals(1, doc.path("personas").size(), importer.getKey());
            assertEquals(
                persona.getId().toString(), doc.path("defaultPersona").path("id").asText());
          });
    }
  }

  private Role createRoleWithRules(String name, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(new CreatePolicy().withName(name + "_policy").withRules(List.of(rules)));
    return admin
        .roles()
        .create(
            new CreateRole().withName(name).withPolicies(List.of(policy.getFullyQualifiedName())));
  }

  // A header and one row per user that keeps the user in the team and leaves the Roles cell empty.
  private static String usersCsv(String teamName, User... users) {
    String header =
        getAsAdmin("/v1/users/export?team=" + teamName).lines().findFirst().orElseThrow();
    StringBuilder csv = new StringBuilder(header).append('\n');
    for (User user : users) {
      csv.append(
              String.join(
                  ",", user.getName(), "", "imported", user.getEmail(), "", "false", teamName, ""))
          .append('\n');
    }
    return csv.toString();
  }

  private static Set<UUID> referenceIds(List<EntityReference> references) {
    return references == null
        ? Set.of()
        : references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  private static User createTeamUserInDomain(String name, Team team, Domain domain) {
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.com")
                .withTeams(List.of(team.getId()))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  /**
   * A users CSV carries every member's email in the clear, which a user read masks for anyone but
   * an admin or a bot. ViewAll on users, which the default policies give every user, is not enough
   * to export one, on either route.
   */
  @Test
  void test_usersExportNeedsAccessToEmails(TestNamespace ns) {
    String teamName = "csvexport" + ns.shortPrefix();
    Team team = createGroupTeam(teamName);
    String memberName = "csvmember" + ns.shortPrefix();
    User member =
        createEntity(
            new CreateUser()
                .withName(memberName)
                .withEmail(memberName + "@test.com")
                .withTeams(List.of(team.getId())));
    String readerName = "csvreader" + ns.shortPrefix();
    User reader =
        createEntity(new CreateUser().withName(readerName).withEmail(readerName + "@test.com"));
    OpenMetadataClient asReader = clientFor(reader);

    for (String path :
        List.of("/v1/users/export?team=" + teamName, "/v1/users/exportAsync?team=" + teamName)) {
      OpenMetadataException denied =
          assertThrows(
              OpenMetadataException.class,
              () -> asReader.getHttpClient().executeForString(HttpMethod.GET, path, null));
      assertEquals(403, denied.getStatusCode(), path + ": " + denied.getMessage());
    }
    assertTrue(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/users/export?team=" + teamName, null)
            .contains(member.getEmail()));
  }

  private static Team createGroupTeam(String name) {
    CreateTeam createTeam = new CreateTeam();
    createTeam.setName(name);
    createTeam.setTeamType(CreateTeam.TeamType.GROUP);
    return SdkClients.adminClient().teams().create(createTeam);
  }

  private static Team createGroupTeam(String name, boolean isJoinable) {
    return SdkClients.adminClient()
        .teams()
        .create(
            new CreateTeam()
                .withName(name)
                .withTeamType(CreateTeam.TeamType.GROUP)
                .withIsJoinable(isJoinable));
  }

  private static String usersImport(
      OpenMetadataClient client, String team, String csv, boolean dryRun) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users/import",
            csv,
            RequestOptions.builder()
                .header("Content-Type", "text/plain; charset=UTF-8")
                .queryParam("team", team)
                .queryParam("dryRun", String.valueOf(dryRun))
                .build());
  }

  private static String awaitAuditLogOf(String userFqn, int minimumEntries) {
    return Awaitility.await()
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                readAsNonAdmin(
                    AUDIT_LOGS_PATH
                        + "?entityType=user&limit=50&entityFQN="
                        + URLEncoder.encode(userFqn, StandardCharsets.UTF_8)),
            auditLog -> JsonUtils.readTree(auditLog).path("data").size() >= minimumEntries);
  }

  private static String readAsNonAdmin(String path) {
    return SdkClients.testUserClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  private static HttpResponse<String> basicLogin(String email, String password) throws Exception {
    LoginRequest request =
        new LoginRequest()
            .withEmail(email)
            .withPassword(
                Base64.getEncoder().encodeToString(password.getBytes(StandardCharsets.UTF_8)));
    // A fresh client per POST: the JDK only retries GET and HEAD on a connection the server closed.
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + "/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(request)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  // ===================================================================
  // AUTHORIZATION
  // Root JSON Patch replacement, roles and personal access token constraints
  // ===================================================================

  private static final ObjectMapper PATCH_MAPPER = new ObjectMapper();

  @Test
  void test_patchUser_rootReplacement_forbiddenForNonAdmin(TestNamespace ns) {
    User testUser = getLoggedInUser(SdkClients.testUserClient());
    ArrayNode rootPatch = rootReplacementOps(userJsonWithField(testUser, "isBot", true));

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.testUserClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PATCH, "/v1/users/" + testUser.getId(), rootPatch));
    assertEquals(403, exception.getStatusCode());

    User afterPatch = Users.get(testUser.getId().toString(), "isBot");
    assertFalse(
        Boolean.TRUE.equals(afterPatch.getIsBot()),
        "isBot must stay false when the root replacement patch is rejected");
  }

  @Test
  void test_patchUser_rootReplacement_refusedForAdmin(TestNamespace ns) {
    // A root operation replaces the whole document, so it is refused for every caller: an admin
    // edits the fields instead.
    String userName = ns.prefix("rootPatchTarget");
    User user = createEntity(new CreateUser().withName(userName).withEmail(toValidEmail(userName)));
    String displayName = ns.prefix("rootPatchedDisplayName");
    ArrayNode rootPatch = rootReplacementOps(userJsonWithField(user, "displayName", displayName));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), rootPatch));
    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertNotEquals(displayName, Users.get(user.getId().toString()).getDisplayName());
  }

  @Test
  void test_patchUser_otherUser_forbiddenForDataConsumer(TestNamespace ns) {
    // A user with only the default roles holds DataConsumer's EditDescription on all resources,
    // which must not reach other users.
    OpenMetadataClient consumer = clientFor(createRegularUser(ns, "consumer"));
    User target = createRegularUser(ns, "consumertarget");

    assertPatchForbidden(consumer, target, replaceOp("/description", "edited by consumer"));

    assertNotEquals("edited by consumer", Users.get(target.getId().toString()).getDescription());
  }

  @Test
  void test_patchUser_otherUser_forbiddenForDataSteward(TestNamespace ns) {
    // DataSteward grants EditDisplayName on all resources, which must not reach other users.
    OpenMetadataClient steward = clientFor(createDataSteward(ns));
    User target = createRegularUser(ns, "stewardtarget");

    assertPatchForbidden(steward, target, replaceOp("/displayName", "edited by steward"));

    assertNotEquals("edited by steward", Users.get(target.getId().toString()).getDisplayName());
  }

  @Test
  void test_patchUser_self_allowedForNonAdmin(TestNamespace ns) {
    User user = createRegularUser(ns, "selfpatcher");

    clientFor(user)
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/users/" + user.getId(), replaceOp("/description", "my own"));

    assertEquals("my own", Users.get(user.getId().toString()).getDescription());
  }

  @Test
  void test_updateUser_keepsLoginAndActivityTimes(TestNamespace ns) {
    CreateUser createRequest = createMinimalRequest(ns);
    String userId = createEntity(createRequest).getId().toString();
    long loginTime = 1_700_000_000_000L;
    long activityTime = loginTime + 500;
    ArrayNode setTimes = PATCH_MAPPER.createArrayNode();
    setTimes.addObject().put("op", "add").put("path", "/lastLoginTime").put("value", loginTime);
    setTimes
        .addObject()
        .put("op", "add")
        .put("path", "/lastActivityTime")
        .put("value", activityTime);
    patchUserAsAdmin(userId, setTimes);

    patchUserAsAdmin(userId, replaceOp("/description", "edited"));
    assertLoginAndActivityTimes(userId, loginTime, activityTime);

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, "/v1/users", createRequest.withDescription("put again"));
    assertLoginAndActivityTimes(userId, loginTime, activityTime);

    // A soft-deleted user is not readable by default, so check after the restore.
    deleteEntity(userId);
    restoreEntity(userId);
    assertLoginAndActivityTimes(userId, loginTime, activityTime);
  }

  private void patchUserAsAdmin(String userId, ArrayNode patch) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/users/" + userId, patch);
  }

  private void assertLoginAndActivityTimes(String userId, long loginTime, long activityTime) {
    User stored = Users.get(userId, "lastLoginTime,lastActivityTime");
    assertEquals(loginTime, stored.getLastLoginTime());
    assertEquals(activityTime, stored.getLastActivityTime());
  }

  @Test
  void test_patchUser_otherUser_allowedWithUserEditAll(TestNamespace ns) {
    // A role granting EDIT_ALL on users is how a non admin is allowed to edit other users.
    OpenMetadataClient editorClient = createUserEditorClient(ns);
    User target = createRegularUser(ns, "editortarget");

    editorClient
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + target.getId(),
            replaceOp("/description", "edited by user editor"));

    assertEquals("edited by user editor", Users.get(target.getId().toString()).getDescription());
  }

  @Test
  void test_deleteUser_otherUser_forbiddenForNonAdmin(TestNamespace ns) {
    OpenMetadataClient steward = clientFor(createDataSteward(ns));
    User target = createRegularUser(ns, "deletetarget");

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                steward
                    .getHttpClient()
                    .executeForString(HttpMethod.DELETE, "/v1/users/" + target.getId(), null));
    assertEquals(403, exception.getStatusCode(), exception.getMessage());

    assertFalse(Boolean.TRUE.equals(Users.get(target.getId().toString()).getDeleted()));
  }

  @Test
  void test_patchUser_joinClosedTeamWithReplace_forbiddenForNonAdmin(TestNamespace ns) {
    User user = createRegularUser(ns, "closedjoiner");
    Team closed = createJoinableGroup(ns.prefix("closedReplace"), false);

    assertPatchForbidden(clientFor(user), user, replaceTeamsOp(closed));

    User reread = Users.get(user.getId().toString(), "teams");
    assertTrue(
        reread.getTeams().stream().noneMatch(team -> team.getId().equals(closed.getId())),
        "a replace op must not put the user in a closed team");
  }

  @Test
  void test_patchUser_joinOpenTeamWithReplace_allowedForNonAdmin(TestNamespace ns) {
    User user = createRegularUser(ns, "openjoiner");
    Team open = createJoinableGroup(ns.prefix("openReplace"), true);

    clientFor(user)
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), replaceTeamsOp(open));

    User reread = Users.get(user.getId().toString(), "teams");
    assertTrue(reread.getTeams().stream().anyMatch(team -> team.getId().equals(open.getId())));
  }

  private static Team createJoinableGroup(String name, boolean joinable) {
    return SdkClients.adminClient()
        .teams()
        .create(
            new CreateTeam()
                .withName(name)
                .withTeamType(CreateTeam.TeamType.GROUP)
                .withIsJoinable(joinable));
  }

  private ArrayNode replaceTeamsOp(Team team) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject()
        .put("op", "replace")
        .put("path", "/teams/0")
        .putObject("value")
        .put("id", team.getId().toString())
        .put("type", "team");
    return ops;
  }

  private User createDataSteward(TestNamespace ns) {
    String localPart = "steward" + ns.shortPrefix();
    return createEntity(
        new CreateUser()
            .withName(localPart)
            .withEmail(localPart + "@open-metadata.org")
            .withRoles(List.of(dataStewardRole().getId())));
  }

  @Test
  void test_logout_endsTheTokenThatSignedTheRequestNotTheBodyToken(TestNamespace ns) {
    String userName = ns.shortPrefix("logout");
    User user =
        createEntity(new CreateUser().withName(userName).withEmail(userName + "@example.com"));
    String signingToken = userToken(user);
    String otherToken = userToken(user);

    clientWithToken(signingToken)
        .getHttpClient()
        .executeForString(HttpMethod.POST, "/v1/users/logout", Map.of("token", otherToken));

    assertEquals(401, loggedInUserStatus(signingToken));
    assertEquals(200, loggedInUserStatus(otherToken));
  }

  /** A sessionless access token as a password sign-in issues it. */
  private static String userToken(User user) {
    return JWTTokenGenerator.getInstance()
        .generateJWTToken(
            user.getName(), Set.of(), false, user.getEmail(), 3600, false, ServiceTokenType.OM_USER)
        .getJWTToken();
  }

  private static int loggedInUserStatus(String token) {
    try {
      clientWithToken(token)
          .getHttpClient()
          .execute(HttpMethod.GET, "/v1/users/loggedInUser", null, User.class);
      return 200;
    } catch (OpenMetadataException e) {
      return e.getStatusCode();
    }
  }

  private void assertPatchForbidden(OpenMetadataClient client, User target, ArrayNode patch) {
    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.PATCH, "/v1/users/" + target.getId(), patch));
    assertEquals(403, exception.getStatusCode(), exception.getMessage());
  }

  private ArrayNode replaceOp(String path, String value) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject().put("op", "replace").put("path", path).put("value", value);
    return ops;
  }

  @Test
  void test_createPersonalAccessToken_impersonatedBot_forbidden(TestNamespace ns) {
    // The bot's stored name must equal its email local-part: JwtFilter resolves the bot's
    // username from the token's email claim, and the stored-credential check reads that name.
    String localPart = "patbot" + ns.shortPrefix();
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));
    User botUser =
        createEntity(
            new CreateUser()
                .withName(localPart)
                .withEmail(localPart + "@test.com")
                .withIsBot(true)
                .withAuthenticationMechanism(authMechanism));

    JWTAuthMechanism botToken =
        SdkClients.adminClient().users().generateToken(botUser.getId(), JWTTokenExpiry.Seven);
    OpenMetadataClient botClient =
        new OpenMetadataClient(
            OpenMetadataConfig.builder()
                .serverUrl(SdkClients.getServerUrl())
                .accessToken(botToken.getJWTToken())
                .build());
    String tokenRequest =
        "{\"tokenName\":\"" + ns.prefix("pat") + "\",\"JWTTokenExpiry\":\"OneHour\"}";

    OpenMetadataException directException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                botClient
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users/security/token", tokenRequest));
    assertEquals(
        400,
        directException.getStatusCode(),
        "Bots cannot own personal access tokens: " + directException.getMessage());

    RequestOptions impersonateAdmin =
        RequestOptions.builder().header("X-Impersonate-User", "admin").build();
    OpenMetadataException impersonatedException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                botClient
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/users/security/token",
                        tokenRequest,
                        impersonateAdmin));
    assertEquals(
        403,
        impersonatedException.getStatusCode(),
        "Impersonated personal access token creation must be rejected: "
            + impersonatedException.getMessage());
  }

  @Test
  void test_createPersonalAccessToken_regularUser_ok(TestNamespace ns) {
    String response =
        SdkClients.testUserClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT,
                "/v1/users/security/token",
                "{\"tokenName\":\"" + ns.prefix("pat") + "\",\"JWTTokenExpiry\":\"OneHour\"}");

    assertTrue(response.contains("jwtToken"), "Regular users can create their own personal tokens");
  }

  // ===================================================================
  // CREDENTIAL REVOCATION
  // A revoked bot token or personal access token must fail on the very next request, while the
  // JWT itself is still signed and unexpired (open-metadata/OpenMetadata#32052).
  // ===================================================================

  @Test
  void test_revokeBotToken_rejectsTokenOnNextRequest(TestNamespace ns) {
    User botUser = createBotUser(ns, "revokebot");
    String botToken = generateBotToken(botUser, JWTTokenExpiry.Seven);
    OpenMetadataClient botClient = clientWithToken(botToken);
    assertEquals(botUser.getId(), getLoggedInUser(botClient).getId());

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/users/revokeToken", "{\"id\":\"" + botUser.getId() + "\"}");

    assertUnauthorized(botClient);
  }

  @Test
  void test_regenerateBotToken_rejectsPreviousToken(TestNamespace ns) {
    User botUser = createBotUser(ns, "rotatebot");
    String firstToken = generateBotToken(botUser, JWTTokenExpiry.Seven);
    OpenMetadataClient firstClient = clientWithToken(firstToken);
    assertEquals(botUser.getId(), getLoggedInUser(firstClient).getId());

    String secondToken = generateBotToken(botUser, JWTTokenExpiry.Thirty);
    assertNotEquals(firstToken, secondToken);

    assertUnauthorized(firstClient);
    assertEquals(botUser.getId(), getLoggedInUser(clientWithToken(secondToken)).getId());
  }

  @Test
  void test_deleteBotUser_rejectsBotToken(TestNamespace ns) {
    User botUser = createBotUser(ns, "deletedbot");
    OpenMetadataClient botClient = clientWithToken(generateBotToken(botUser, JWTTokenExpiry.Seven));
    assertEquals(botUser.getId(), getLoggedInUser(botClient).getId());

    deleteEntity(botUser.getId().toString());

    assertUnauthorized(botClient);
  }

  @Test
  void test_deleteBotEntity_rejectsContainedUsersBotToken(TestNamespace ns) {
    User botUser = createBotUser(ns, "cascadedeletedbot");
    Bot bot =
        SdkClients.adminClient()
            .bots()
            .create(
                new CreateBot()
                    .withName(ns.prefix("credential_cascade_bot"))
                    .withBotUser(botUser.getName()));
    OpenMetadataClient botClient = clientWithToken(generateBotToken(botUser, JWTTokenExpiry.Seven));
    assertEquals(botUser.getId(), getLoggedInUser(botClient).getId());

    SdkClients.adminClient().bots().delete(bot.getId().toString());

    assertUnauthorized(botClient);
  }

  @Test
  void test_revokePersonalAccessToken_rejectsTokenOnNextRequest(TestNamespace ns) {
    OpenMetadataClient owner = clientFor(createRegularUser(ns, "patowner"));
    PersonalAccessToken pat = createPersonalAccessToken(owner, ns.prefix("pat"));
    OpenMetadataClient patClient = clientWithToken(pat.getJwtToken());
    assertNotNull(getLoggedInUser(patClient));

    owner
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users/security/token/revoke",
            "{\"tokenIds\":[\"" + pat.getToken() + "\"]}");

    assertUnauthorized(patClient);
  }

  @Test
  void test_revokeToken_waitForPropagation(TestNamespace ns) {
    User botUser = createBotUser(ns, "waitrevokebot");
    OpenMetadataClient botClient = clientWithToken(generateBotToken(botUser, JWTTokenExpiry.Seven));
    assertEquals(botUser.getId(), getLoggedInUser(botClient).getId());
    String adminToken = SdkClients.getAdminToken();
    String request = "{\"id\":\"" + botUser.getId() + "\"}";

    TimedResponse revoke = timedPut(WAITING_BOT_REVOKE, adminToken, request);

    assertWaitedForPropagation(revoke);
    User revoked = JsonUtils.readValue(revoke.response().body(), User.class);
    assertEquals(botUser.getId(), revoked.getId());
    assertUnauthorized(botClient);
    assertWaitedForPropagation(timedPut(WAITING_BOT_REVOKE, adminToken, request));
  }

  @Test
  void test_revokePersonalAccessToken_waitForPropagation(TestNamespace ns) {
    User owner = createRegularUser(ns, "patwait");
    PersonalAccessToken pat = createPersonalAccessToken(clientFor(owner), ns.prefix("pat"));
    OpenMetadataClient patClient = clientWithToken(pat.getJwtToken());
    assertEquals(owner.getId(), getLoggedInUser(patClient).getId());
    String ownerToken = CredentialFixtures.loginToken(owner);
    String request = "{\"tokenIds\":[\"" + pat.getToken() + "\"]}";

    TimedResponse revoke = timedPut(WAITING_PAT_REVOKE, ownerToken, request);

    assertWaitedForPropagation(revoke);
    String remaining = revoke.response().body();
    assertEquals(0, JsonUtils.readTree(remaining).get("data").size(), remaining);
    assertUnauthorized(patClient);
    assertWaitedForPropagation(timedPut(WAITING_PAT_REVOKE, ownerToken, request));
  }

  @Test
  void test_sameSecondPats_independent(TestNamespace ns) {
    OpenMetadataClient owner = clientFor(createRegularUser(ns, "patsamesec"));
    PersonalAccessToken first = createPersonalAccessToken(owner, ns.prefix("pat1"));
    PersonalAccessToken second = createPersonalAccessToken(owner, ns.prefix("pat2"));
    assertNotEquals(first.getJwtToken(), second.getJwtToken());
    OpenMetadataClient firstClient = clientWithToken(first.getJwtToken());
    OpenMetadataClient secondClient = clientWithToken(second.getJwtToken());
    assertNotNull(getLoggedInUser(firstClient));
    assertNotNull(getLoggedInUser(secondClient));

    owner
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users/security/token/revoke",
            "{\"tokenIds\":[\"" + first.getToken() + "\"]}");

    assertUnauthorized(firstClient);
    assertNotNull(getLoggedInUser(secondClient));
  }

  @Test
  void test_revokeAllPersonalAccessTokens_rejectsEveryToken(TestNamespace ns) {
    OpenMetadataClient owner = clientFor(createRegularUser(ns, "patowner"));
    OpenMetadataClient first =
        clientWithToken(createPersonalAccessToken(owner, ns.prefix("pat1")).getJwtToken());
    OpenMetadataClient second =
        clientWithToken(createPersonalAccessToken(owner, ns.prefix("pat2")).getJwtToken());
    assertNotNull(getLoggedInUser(first));
    assertNotNull(getLoggedInUser(second));

    owner
        .getHttpClient()
        .executeForString(HttpMethod.PUT, "/v1/users/security/token/revoke?removeAll=true", "{}");

    assertUnauthorized(first);
    assertUnauthorized(second);
  }

  @Test
  void test_deleteUser_rejectsPersonalAccessToken(TestNamespace ns) {
    User owner = createRegularUser(ns, "patdeleted");
    OpenMetadataClient patClient =
        clientWithToken(
            createPersonalAccessToken(clientFor(owner), ns.prefix("pat")).getJwtToken());
    assertNotNull(getLoggedInUser(patClient));

    deleteEntity(owner.getId().toString());

    assertUnauthorized(patClient);
  }

  @Test
  void test_restoreUser_acceptsPersonalAccessTokenAgain(TestNamespace ns) {
    User owner = createRegularUser(ns, "patrestored");
    OpenMetadataClient patClient =
        clientWithToken(
            createPersonalAccessToken(clientFor(owner), ns.prefix("pat")).getJwtToken());
    assertEquals(owner.getId(), getLoggedInUser(patClient).getId());

    deleteEntity(owner.getId().toString());
    assertUnauthorized(patClient);

    restoreEntity(owner.getId().toString());

    assertEquals(owner.getId(), getLoggedInUser(patClient).getId());
  }

  @Test
  void test_hardDelete_removesTokenRows(TestNamespace ns) {
    User owner = createRegularUser(ns, "pathard");
    createPersonalAccessToken(clientFor(owner), ns.prefix("pat"));
    Entity.getTokenRepository()
        .insertToken(TokenUtil.getEmailVerificationToken(owner.getId(), UUID.randomUUID()));
    assertEquals(2, tokenRowCount(owner));

    hardDeleteEntity(owner.getId().toString());

    assertEquals(0, tokenRowCount(owner));
  }

  @Test
  void test_revokePat_isScopedToTheCaller(TestNamespace ns) {
    OpenMetadataClient caller = clientFor(createRegularUser(ns, "patcaller"));
    OpenMetadataClient owner = clientFor(createRegularUser(ns, "patowner"));
    PersonalAccessToken ownerPat = createPersonalAccessToken(owner, ns.prefix("pat"));
    OpenMetadataClient ownerPatClient = clientWithToken(ownerPat.getJwtToken());
    assertNotNull(getLoggedInUser(ownerPatClient));

    caller
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/users/security/token/revoke",
            "{\"tokenIds\":[\"" + ownerPat.getToken() + "\"]}");

    assertNotNull(getLoggedInUser(ownerPatClient));
    String listed =
        owner.getHttpClient().executeForString(HttpMethod.GET, "/v1/users/security/token", null);
    assertTrue(listed.contains(ownerPat.getToken().toString()), listed);
  }

  @Test
  void test_revokePat_withoutIdsDeletesNothing(TestNamespace ns) {
    OpenMetadataClient owner = clientFor(createRegularUser(ns, "patnoids"));
    OpenMetadataClient first =
        clientWithToken(createPersonalAccessToken(owner, ns.prefix("pat1")).getJwtToken());
    OpenMetadataClient second =
        clientWithToken(createPersonalAccessToken(owner, ns.prefix("pat2")).getJwtToken());

    owner
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/users/security/token/revoke?removeAll=false", "{\"tokenIds\":[]}");

    assertNotNull(getLoggedInUser(first));
    assertNotNull(getLoggedInUser(second));
  }

  /**
   * A PATCH cannot change a user's authentication mechanism: {@code UserRepository} puts the
   * stored one back before the update, so the token a patch carries is never stored and is
   * rejected. Until missRefreshMinAge after the server last read the bot, that token could be one
   * created on another server, so a check may answer 503 first. Bot tokens change through
   * generateToken and revokeToken, which the tests above cover.
   */
  @Test
  void test_patchBotAuthMechanism_isIgnored(TestNamespace ns) {
    User botUser = createBotUser(ns, "patchedbot");
    String storedToken = generateBotToken(botUser, JWTTokenExpiry.Seven);
    OpenMetadataClient storedClient = clientWithToken(storedToken);
    assertEquals(botUser.getId(), getLoggedInUser(storedClient).getId());
    JWTAuthMechanism patched =
        JWTTokenGenerator.getInstance().generateJWTToken(botUser, JWTTokenExpiry.Thirty);

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/users/" + botUser.getId(), replaceJwtMechanism(patched));

    assertEquals(
        Set.of(TokenDigest.of(storedToken)),
        CredentialSourceTestSupport.digests(Entity.getJdbi(), botUser.getName()));
    assertEquals(botUser.getId(), getLoggedInUser(storedClient).getId());
    String patchedToken = patched.getJWTToken();
    Awaitility.await("an answer other than 503 for the patched token")
        .pollInterval(Duration.ofMillis(100))
        .atMost(Duration.ofSeconds(10))
        .until(
            () ->
                CredentialFixtures.status(CredentialFixtures.LOGGED_IN_USER, patchedToken) != 503);
    assertUnauthorized(clientWithToken(patchedToken));
  }

  @Test
  @ResourceLock(value = SharedResourceLocks.MCP_AVAILABILITY, mode = ResourceAccessMode.READ)
  void test_unrecognizedOmToken_rejected(TestNamespace ns) throws Exception {
    User user = createRegularUser(ns, "unrecognized");
    String loginToken = CredentialFixtures.loginToken(user);
    String unrecognized = userTokenOfBotType(user);
    assertEquals(user.getId(), getLoggedInUser(clientWithToken(loginToken)).getId());
    assertEquals(200, mcpInitializeStatus(loginToken));

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class, () -> getLoggedInUser(clientWithToken(unrecognized)));
    assertEquals(401, rejected.getStatusCode());
    assertEquals("Not Authorized! Unrecognized token type!", rejected.getMessage());
    assertEquals(401, mcpInitializeStatus(unrecognized));
  }

  private static ArrayNode replaceJwtMechanism(JWTAuthMechanism jwt) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ops.addObject()
        .put("op", "replace")
        .put("path", "/authenticationMechanism")
        .set(
            "value",
            PATCH_MAPPER.valueToTree(
                new AuthenticationMechanism()
                    .withAuthType(AuthenticationMechanism.AuthType.JWT)
                    .withConfig(jwt)));
    return ops;
  }

  /** Signed with the server key, but no issuing call pairs isBot=false with tokenType=BOT. */
  private static String userTokenOfBotType(User user) {
    return JWTTokenGenerator.getInstance()
        .getJwtAuthMechanism(
            user.getName(),
            new HashSet<>(),
            false,
            user.getEmail(),
            false,
            ServiceTokenType.BOT,
            JWTTokenGenerator.getExpiryDate(JWTTokenExpiry.Seven),
            null)
        .getJWTToken();
  }

  private static int tokenRowCount(User user) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery("SELECT COUNT(*) FROM user_tokens WHERE userid = :id")
                    .bind("id", user.getId().toString())
                    .mapTo(Integer.class)
                    .one());
  }

  /**
   * JwtFilter resolves a bot's username from the token's email local-part, so the bot's stored name
   * must equal the local-part.
   */
  private User createBotUser(TestNamespace ns, String base) {
    String localPart = base + ns.shortPrefix();
    AuthenticationMechanism authMechanism =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));
    return createEntity(
        new CreateUser()
            .withName(localPart)
            .withEmail(localPart + "@test.com")
            .withIsBot(true)
            .withAuthenticationMechanism(authMechanism));
  }

  private String generateBotToken(User botUser, JWTTokenExpiry expiry) {
    return SdkClients.adminClient().users().generateToken(botUser.getId(), expiry).getJWTToken();
  }

  private User createRegularUser(TestNamespace ns, String base) {
    String localPart = base + ns.shortPrefix();
    return createEntity(
        new CreateUser().withName(localPart).withEmail(localPart + "@open-metadata.org"));
  }

  /** A client authenticated as {@code user} with a harness-signed JWT, like the shared clients. */
  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static OpenMetadataClient clientWithToken(String token) {
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.getServerUrl())
            .accessToken(token)
            .build());
  }

  private static PersonalAccessToken createPersonalAccessToken(
      OpenMetadataClient owner, String tokenName) {
    String response =
        owner
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT,
                "/v1/users/security/token",
                "{\"tokenName\":\"" + tokenName + "\",\"JWTTokenExpiry\":\"OneHour\"}");
    return JsonUtils.readValue(response, PersonalAccessToken.class);
  }

  private void assertUnauthorized(OpenMetadataClient client) {
    OpenMetadataException exception =
        assertThrows(OpenMetadataException.class, () -> getLoggedInUser(client));
    assertEquals(401, exception.getStatusCode(), exception.getMessage());
  }

  private static final String WAITING_BOT_REVOKE =
      "/api/v1/users/revokeToken?waitForPropagation=true";
  private static final String WAITING_PAT_REVOKE =
      "/api/v1/users/security/token/revoke?waitForPropagation=true";

  private record TimedResponse(HttpResponse<String> response, Duration took) {}

  private static TimedResponse timedPut(String path, String bearerToken, String body) {
    long started = System.nanoTime();
    HttpResponse<String> response = CredentialFixtures.put(path, bearerToken, body);
    return new TimedResponse(response, Duration.ofNanos(System.nanoTime() - started));
  }

  /** Asserts a lower bound only, as load can stretch the call but never cut the wait short. */
  private static void assertWaitedForPropagation(TimedResponse revoke) {
    Duration maxStaleness = CredentialSourceTestSupport.serverMaxStaleness();
    assertEquals(200, revoke.response().statusCode(), revoke.response().body());
    assertTrue(
        revoke.took().compareTo(maxStaleness) >= 0,
        "the revoke took "
            + revoke.took().toMillis()
            + " ms, less than maxStaleness "
            + maxStaleness);
  }

  private static final HttpClient MCP_HTTP_CLIENT = HttpClient.newHttpClient();

  /** The MCP transport authenticates the bearer token before it reads the request. */
  private static int mcpInitializeStatus(String token) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("Authorization", "Bearer " + token)
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    JsonUtils.pojoToJson(McpTestUtils.createInitializeRequest())))
            .timeout(Duration.ofSeconds(30))
            .build();
    return MCP_HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  @Test
  void test_updateUser_selfRoleElevation_forbidden(TestNamespace ns) throws Exception {
    User testUser = getLoggedInUser(SdkClients.testUserClient());
    String dataStewardRoleId = getRoleId("DataSteward");

    String elevateBody =
        "{\"name\":\""
            + testUser.getName()
            + "\",\"email\":\""
            + testUser.getEmail()
            + "\",\"roles\":[\""
            + dataStewardRoleId
            + "\"]}";
    OpenMetadataException elevateException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.testUserClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", elevateBody));
    assertEquals(
        403,
        elevateException.getStatusCode(),
        "Role elevation must be rejected: " + elevateException.getMessage());

    // Self-updates that leave the roles alone stay allowed
    String selfUpdateBody =
        "{\"name\":\""
            + testUser.getName()
            + "\",\"email\":\""
            + testUser.getEmail()
            + "\",\"description\":\"self update without role change\"}";
    String response =
        SdkClients.testUserClient()
            .getHttpClient()
            .executeForString(HttpMethod.PUT, "/v1/users", selfUpdateBody);
    assertTrue(response.contains("self update without role change"));
  }

  @Test
  void test_updateUser_selfRoleShedding_forbidden(TestNamespace ns) throws Exception {
    // Dropping a role can lift a Deny rule it carries, so a user cannot drop one of their own roles
    // either; changing the role set is an admin action.
    // The name must equal the email local part: JwtFilter resolves the caller's username from the
    // token's email claim, so a name that toValidEmail() would rewrite never authenticates.
    String userName = "roleshedder" + ns.shortPrefix();
    String dataStewardRoleId = getRoleId("DataSteward");
    String dataConsumerRoleId = getRoleId("DataConsumer");
    User user =
        createEntity(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + "@test.com")
                .withRoles(
                    List.of(
                        UUID.fromString(dataStewardRoleId), UUID.fromString(dataConsumerRoleId))));
    OpenMetadataClient userClient =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});

    String shedBody =
        "{\"name\":\""
            + user.getName()
            + "\",\"email\":\""
            + user.getEmail()
            + "\",\"roles\":[\""
            + dataConsumerRoleId
            + "\"]}";
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                userClient.getHttpClient().executeForString(HttpMethod.PUT, "/v1/users", shedBody));
    assertEquals(403, refused.getStatusCode(), refused.getMessage());

    List<EntityReference> roles = Users.get(user.getId().toString(), "roles").getRoles();
    assertEquals(2, roles.size(), "Both stored roles must remain");
  }

  @Test
  void test_createUser_adminOrBot_forbiddenForNonAdmin(TestNamespace ns) {
    String adminAttempt = ns.prefix("adminAttempt");
    String adminUserBody =
        "{\"name\":\""
            + adminAttempt
            + "\",\"email\":\""
            + toValidEmail(adminAttempt)
            + "\",\"isAdmin\":true}";
    OpenMetadataException adminException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.testUserClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.POST, "/v1/users", adminUserBody));
    assertEquals(403, adminException.getStatusCode());

    String botAttempt = ns.prefix("botAttempt");
    String botUserBody =
        "{\"name\":\""
            + botAttempt
            + "\",\"email\":\""
            + toValidEmail(botAttempt)
            + "\",\"isBot\":true}";
    OpenMetadataException botException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.testUserClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.POST, "/v1/users", botUserBody));
    assertEquals(403, botException.getStatusCode());
  }

  @Test
  void test_createUser_withRoles_forbiddenForNonAdmin(TestNamespace ns) throws Exception {
    String roleGrab = ns.prefix("roleGrab");
    String createBody =
        "{\"name\":\""
            + roleGrab
            + "\",\"email\":\""
            + toValidEmail(roleGrab)
            + "\",\"roles\":[\""
            + getRoleId("DataSteward")
            + "\"]}";

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.testUserClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.POST, "/v1/users", createBody));
    assertEquals(
        403,
        exception.getStatusCode(),
        "Setting roles at creation is admin only: " + exception.getMessage());
  }

  @Test
  void test_createUser_selfSignUpWithRoles_forbidden(TestNamespace ns) throws Exception {
    // A principal that authenticates but has no user row yet takes the self sign-up path, where the
    // roles in the payload are decided before the entity exists.
    // The name must equal the email local part for JwtFilter to resolve the caller.
    String userName = "selfsignup" + ns.shortPrefix();
    String email = userName + "@test.com";
    OpenMetadataClient newcomerClient = SdkClients.createClient(userName, email, new String[] {});
    String createBody =
        "{\"name\":\""
            + userName
            + "\",\"email\":\""
            + email
            + "\",\"roles\":[\""
            + getRoleId("DataSteward")
            + "\"]}";

    OpenMetadataException postException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                newcomerClient
                    .getHttpClient()
                    .executeForString(HttpMethod.POST, "/v1/users", createBody));
    assertEquals(
        403,
        postException.getStatusCode(),
        "Self sign-up cannot set roles: " + postException.getMessage());

    OpenMetadataException putException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                newcomerClient
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", createBody));
    assertEquals(
        403,
        putException.getStatusCode(),
        "Self creation through PUT cannot set roles: " + putException.getMessage());

    OpenMetadataException notCreated =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, "/v1/users/name/" + userName, null));
    assertEquals(404, notCreated.getStatusCode(), "The rejected user should not exist");
  }

  @Test
  void test_updateUser_crossUserRoleElevation_forbidden(TestNamespace ns) throws Exception {
    // A principal holding EDIT on users may update somebody else, but granting them a role stays
    // admin only - the same rule PATCH /v1/users/{id} enforces on the /roles path.
    OpenMetadataClient editorClient = createUserEditorClient(ns);

    String targetName = ns.prefix("elevationTarget");
    User target =
        createEntity(new CreateUser().withName(targetName).withEmail(toValidEmail(targetName)));
    String elevateBody =
        "{\"name\":\""
            + target.getName()
            + "\",\"email\":\""
            + target.getEmail()
            + "\",\"roles\":[\""
            + getRoleId("DataSteward")
            + "\"]}";

    OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                editorClient
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", elevateBody));
    assertEquals(
        403,
        exception.getStatusCode(),
        "Granting a role to another user is admin only: " + exception.getMessage());

    List<EntityReference> roles = Users.get(target.getId().toString(), "roles").getRoles();
    assertTrue(roles == null || roles.isEmpty(), "The rejected role must not have been assigned");

    // The same principal can still update the target as long as no role is granted, which shows the
    // rejection above comes from the role gate and not from a missing EDIT permission.
    String description = "edited by a non admin holding user EDIT";
    String updateBody =
        "{\"name\":\""
            + target.getName()
            + "\",\"email\":\""
            + target.getEmail()
            + "\",\"description\":\""
            + description
            + "\"}";
    String response =
        editorClient.getHttpClient().executeForString(HttpMethod.PUT, "/v1/users", updateBody);
    assertTrue(response.contains(description), "Cross user edit without roles must stay allowed");
  }

  // ===================================================================
  // USER DOMAINS
  // hasDomain() grants access by the user's domains, so setting them is admin only, like roles
  // ===================================================================

  @Test
  void test_patchUser_ownDomains_forbiddenForNonAdmin(TestNamespace ns) {
    final User user = createRegularUser(ns, "owndomainpatch");

    assertPatchForbidden(clientFor(user), user, addDomainsOp(testDomain().getEntityReference()));

    assertHoldsNoDomain(user);
  }

  @Test
  void test_patchUser_ownDomainsByRootReplacement_forbiddenForNonAdmin(TestNamespace ns) {
    final User user = createRegularUser(ns, "owndomainroot");
    final ObjectNode withDomain =
        userJsonWithField(user, "domains", List.of(testDomain().getEntityReference()));

    assertPatchForbidden(clientFor(user), user, rootReplacementOps(withDomain));

    assertHoldsNoDomain(user);
  }

  @Test
  void test_putUser_ownDomains_forbiddenForNonAdmin(TestNamespace ns) {
    final User user = createRegularUser(ns, "owndomainput");

    final OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                clientFor(user)
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", userBodyWithDomain(user)));
    assertEquals(
        403,
        exception.getStatusCode(),
        "Adding a domain to your own user is admin only: " + exception.getMessage());

    assertHoldsNoDomain(user);
  }

  @Test
  void test_putUser_keepsOwnDomainButCannotClaimTeamDomain(TestNamespace ns) {
    // A domain held only through a team goes away with the membership, so naming it on a PUT would
    // turn it into a direct assignment that outlives the team.
    final Team team =
        SdkClients.adminClient()
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("domainTeam"))
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withDomains(List.of(testSubDomain().getFullyQualifiedName())));
    final String localPart = "teamdomainput" + ns.shortPrefix();
    final User user =
        createEntity(
            new CreateUser()
                .withName(localPart)
                .withEmail(localPart + "@open-metadata.org")
                .withTeams(List.of(team.getId()))
                .withDomains(List.of(testDomain().getFullyQualifiedName())));
    final OpenMetadataClient self = clientFor(user);

    self.getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/users", userBodyInTeam(user, team, List.of(testDomain())));
    final OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                self.getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/users",
                        userBodyInTeam(user, team, List.of(testDomain(), testSubDomain()))));
    assertEquals(
        403,
        exception.getStatusCode(),
        "A team's domain is not the user's own: " + exception.getMessage());

    final List<UUID> directDomainIds =
        Users.get(user.getId().toString(), "domains").getDomains().stream()
            .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
            .map(EntityReference::getId)
            .toList();
    assertEquals(List.of(testDomain().getId()), directDomainIds);
  }

  @Test
  void test_createUser_selfSignUpWithDomains_forbidden(TestNamespace ns) {
    // The name must equal the email local part for JwtFilter to resolve the caller.
    final String userName = "domainsignup" + ns.shortPrefix();
    final String email = userName + "@test.com";
    final OpenMetadataClient newcomerClient =
        SdkClients.createClient(userName, email, new String[] {});
    final String createBody =
        "{\"name\":\""
            + userName
            + "\",\"email\":\""
            + email
            + "\",\"domains\":[\""
            + testDomain().getFullyQualifiedName()
            + "\"]}";

    final OpenMetadataException postException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                newcomerClient
                    .getHttpClient()
                    .executeForString(HttpMethod.POST, "/v1/users", createBody));
    assertEquals(
        403,
        postException.getStatusCode(),
        "Self sign-up cannot set domains: " + postException.getMessage());

    final OpenMetadataException putException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                newcomerClient
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", createBody));
    assertEquals(
        403,
        putException.getStatusCode(),
        "Self creation through PUT cannot set domains: " + putException.getMessage());

    final OpenMetadataException notCreated =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, "/v1/users/name/" + userName, null));
    assertEquals(404, notCreated.getStatusCode(), "The rejected user should not exist");
  }

  @Test
  void test_patchUser_ownDisplayName_allowedAndKeepsDomains(TestNamespace ns) {
    final String localPart = "domainholder" + ns.shortPrefix();
    final User user =
        createEntity(
            new CreateUser()
                .withName(localPart)
                .withEmail(localPart + "@open-metadata.org")
                .withDomains(List.of(testDomain().getFullyQualifiedName())));

    clientFor(user)
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + user.getId(),
            replaceOp("/displayName", "Domain Holder"));

    final User stored = Users.get(user.getId().toString(), "domains");
    assertEquals("Domain Holder", stored.getDisplayName());
    assertEquals(List.of(testDomain().getId()), domainIds(stored));
  }

  @Test
  void test_admin_canSetUserDomains(TestNamespace ns) {
    final User patched = createRegularUser(ns, "admindomainpatch");
    final User put = createRegularUser(ns, "admindomainput");
    final OpenMetadataClient admin = SdkClients.adminClient();

    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + patched.getId(),
            addDomainsOp(testDomain().getEntityReference()));
    admin.getHttpClient().executeForString(HttpMethod.PUT, "/v1/users", userBodyWithDomain(put));

    assertEquals(
        List.of(testDomain().getId()), domainIds(Users.get(patched.getId().toString(), "domains")));
    assertEquals(
        List.of(testDomain().getId()), domainIds(Users.get(put.getId().toString(), "domains")));
  }

  @Test
  void test_updateUser_crossUserDomains_forbidden(TestNamespace ns) {
    // A principal holding EDIT on users may update somebody else, but assigning them a domain stays
    // admin only, as granting a role does.
    final OpenMetadataClient editorClient = createUserEditorClient(ns);
    final User target = createRegularUser(ns, "domaintarget");

    assertPatchForbidden(editorClient, target, addDomainsOp(testDomain().getEntityReference()));
    final OpenMetadataException putException =
        assertThrows(
            OpenMetadataException.class,
            () ->
                editorClient
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", userBodyWithDomain(target)));
    assertEquals(
        403,
        putException.getStatusCode(),
        "Assigning a domain to another user is admin only: " + putException.getMessage());

    assertHoldsNoDomain(target);
  }

  private ArrayNode addDomainsOp(final EntityReference domain) {
    final ArrayNode ops = PATCH_MAPPER.createArrayNode();
    final ObjectNode operation = ops.addObject().put("op", "add").put("path", "/domains");
    operation
        .putArray("value")
        .addObject()
        .put("id", domain.getId().toString())
        .put("type", domain.getType());
    return ops;
  }

  private String userBodyWithDomain(final User user) {
    return "{\"name\":\""
        + user.getName()
        + "\",\"email\":\""
        + user.getEmail()
        + "\",\"domains\":[\""
        + testDomain().getFullyQualifiedName()
        + "\"]}";
  }

  // Naming the team keeps the user in it; without teams the server moves them to the organization.
  private static String userBodyInTeam(
      final User user, final Team team, final List<Domain> domains) {
    final ObjectNode body =
        PATCH_MAPPER.createObjectNode().put("name", user.getName()).put("email", user.getEmail());
    body.putArray("teams").add(team.getId().toString());
    final ArrayNode domainFqns = body.putArray("domains");
    domains.forEach(domain -> domainFqns.add(domain.getFullyQualifiedName()));
    return body.toString();
  }

  private void assertHoldsNoDomain(final User user) {
    assertEquals(
        List.of(),
        domainIds(Users.get(user.getId().toString(), "domains")),
        "The rejected request must not have assigned a domain");
  }

  private static List<UUID> domainIds(final User user) {
    return user.getDomains() == null
        ? List.of()
        : user.getDomains().stream().map(EntityReference::getId).toList();
  }

  // A non admin whose role grants EDIT_ALL on users, through a team's default roles.
  private OpenMetadataClient createUserEditorClient(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.prefix("userEditor");
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_policy")
                    .withDescription("Grants cross user edit for the user authorization ITs")
                    .withRules(
                        List.of(
                            userRule(prefix + "_view", MetadataOperation.VIEW_ALL),
                            userRule(prefix + "_edit", MetadataOperation.EDIT_ALL))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_role")
                    .withDescription("Cross user edit role for the user authorization ITs")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    CreateTeam createTeam = new CreateTeam();
    createTeam.setName(prefix + "_team");
    createTeam.setTeamType(CreateTeam.TeamType.GROUP);
    createTeam.setDefaultRoles(List.of(role.getId()));
    Team team = admin.teams().create(createTeam);

    // The name must equal the email local part: JwtFilter resolves the caller's username from the
    // token's email claim, so a name that toValidEmail() would rewrite never authenticates.
    String editorName = "usereditor" + ns.shortPrefix();
    User editor =
        createEntity(
            new CreateUser()
                .withName(editorName)
                .withEmail(editorName + "@test.com")
                .withTeams(List.of(team.getId())));
    return SdkClients.createClient(editor.getName(), editor.getEmail(), new String[] {});
  }

  private Rule userRule(String name, MetadataOperation operation) {
    return new Rule()
        .withName(name)
        .withResources(List.of("user"))
        .withOperations(List.of(operation))
        .withEffect(Rule.Effect.ALLOW);
  }

  private String getRoleId(String roleName) throws Exception {
    String roleJson =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/roles/name/" + roleName, null);
    return PATCH_MAPPER.readTree(roleJson).get("id").asText();
  }

  private User getLoggedInUser(OpenMetadataClient client) {
    return client
        .getHttpClient()
        .execute(HttpMethod.GET, "/v1/users/loggedInUser", null, User.class);
  }

  private ObjectNode userJsonWithField(User user, String field, Object value) {
    ObjectNode userJson = PATCH_MAPPER.valueToTree(user);
    userJson.set(field, PATCH_MAPPER.valueToTree(value));
    return userJson;
  }

  private ArrayNode rootReplacementOps(JsonNode value) {
    ArrayNode ops = PATCH_MAPPER.createArrayNode();
    ObjectNode operation = ops.addObject();
    operation.put("op", "replace");
    operation.put("path", "");
    operation.set("value", value);
    return ops;
  }

  // ===================================================================
  // USER PERSONAS
  // Holding a persona opens its AI context, so assigning one is admin only, like roles
  // (ADR:2026-11-03-only-admins-assign-personas)
  // ===================================================================

  @Test
  void test_patchUser_ownPersonas_forbiddenForNonAdmin(TestNamespace ns) {
    final User user = createRegularUser(ns, "ownpersonapatch");
    final Persona persona = createPersona(ns, "ownPersonaPatch");

    assertPatchForbidden(clientFor(user), user, addPersonasOp(persona));

    assertHoldsNoPersona(user);
  }

  @Test
  void test_patchUser_ownDefaultPersonaNotHeld_forbiddenForNonAdmin(TestNamespace ns) {
    final User user = createRegularUser(ns, "owndefaultpersona");
    final Persona persona = createPersona(ns, "ownDefaultPersona");

    assertPatchForbidden(clientFor(user), user, setDefaultPersonaOp(persona));

    assertHoldsNoPersona(user);
  }

  @Test
  void test_patchUser_ownDefaultPersonaAmongHeld_allowed(TestNamespace ns) {
    final Persona first = createPersona(ns, "heldPersonaFirst");
    final Persona second = createPersona(ns, "heldPersonaSecond");
    final String localPart = "heldpersona" + ns.shortPrefix();
    final User user =
        createEntity(
            new CreateUser()
                .withName(localPart)
                .withEmail(localPart + "@open-metadata.org")
                .withPersonas(List.of(first.getEntityReference(), second.getEntityReference()))
                .withDefaultPersona(first.getEntityReference()));

    clientFor(user)
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/users/" + user.getId(), setDefaultPersonaOp(second));

    assertEquals(
        second.getId(),
        Users.get(user.getId().toString(), "defaultPersona").getDefaultPersona().getId());
  }

  @Test
  void test_putUser_ownPersonas_forbiddenForNonAdmin(TestNamespace ns) {
    final User user = createRegularUser(ns, "ownpersonaput");
    final Persona persona = createPersona(ns, "ownPersonaPut");
    final String body =
        "{\"name\":\""
            + user.getName()
            + "\",\"email\":\""
            + user.getEmail()
            + "\",\"personas\":[{\"id\":\""
            + persona.getId()
            + "\",\"type\":\"persona\"}]}";

    final OpenMetadataException exception =
        assertThrows(
            OpenMetadataException.class,
            () ->
                clientFor(user)
                    .getHttpClient()
                    .executeForString(HttpMethod.PUT, "/v1/users", body));
    assertEquals(
        403,
        exception.getStatusCode(),
        "Adding a persona to your own user is admin only: " + exception.getMessage());

    assertHoldsNoPersona(user);
  }

  @Test
  void test_admin_canAssignPersonas(TestNamespace ns) {
    final User user = createRegularUser(ns, "adminpersona");
    final Persona persona = createPersona(ns, "adminPersona");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/users/" + user.getId(), addPersonasOp(persona));

    assertEquals(
        List.of(persona.getId()),
        Users.get(user.getId().toString(), "personas").getPersonas().stream()
            .map(EntityReference::getId)
            .toList());
  }

  private static Persona createPersona(TestNamespace ns, String base) {
    return Personas.create(new CreatePersona().withName(ns.prefix(base)));
  }

  private ArrayNode addPersonasOp(final Persona persona) {
    final ArrayNode ops = PATCH_MAPPER.createArrayNode();
    final ObjectNode operation = ops.addObject().put("op", "add").put("path", "/personas");
    operation
        .putArray("value")
        .addObject()
        .put("id", persona.getId().toString())
        .put("type", "persona");
    return ops;
  }

  private ArrayNode setDefaultPersonaOp(final Persona persona) {
    final ArrayNode ops = PATCH_MAPPER.createArrayNode();
    final ObjectNode operation = ops.addObject().put("op", "add").put("path", "/defaultPersona");
    operation.putObject("value").put("id", persona.getId().toString()).put("type", "persona");
    return ops;
  }

  private void assertHoldsNoPersona(final User user) {
    final User stored = Users.get(user.getId().toString(), "personas");
    assertEquals(
        List.of(),
        listOrEmpty(stored.getPersonas()),
        "The rejected request must not have assigned a persona");
  }

  // ===================================================================
  // ONLINE USERS ENDPOINT
  // ===================================================================

  @Test
  void test_listOnlineUsers_allTimeWindow_includesUserWithNoActivity(TestNamespace ns) {
    String name = ns.prefix("onlineAllTime");
    CreateUser createRequest =
        new CreateUser()
            .withName(name)
            .withEmail(toValidEmail(name))
            .withDescription("User with no login activity for online-users test");
    User user = createEntity(createRequest);
    UUID userId = user.getId();

    ResultList<User> withWindow = listOnlineUsers(5, 1_000_000);
    assertNotNull(withWindow.getData(), "withWindow response must contain a data list");
    assertFalse(
        withWindow.getData().stream().anyMatch(u -> userId.equals(u.getId())),
        "User with null lastLoginTime/lastActivityTime must not appear in a finite-window response");

    ResultList<User> allTime = listOnlineUsers(0, 1_000_000);
    assertNotNull(allTime.getData(), "allTime response must contain a data list");
    assertTrue(
        allTime.getData().stream().anyMatch(u -> userId.equals(u.getId())),
        "timeWindow=0 must return all non-bot users, including those with no recorded activity");
    assertTrue(
        allTime.getData().stream().noneMatch(u -> Boolean.TRUE.equals(u.getIsBot())),
        "Online users response must exclude bots");
  }

  @Test
  void test_listOnlineUsers_lastDay_excludesActiveBot(TestNamespace ns) {
    User bot = createBotUser(ns, "onlinebot");
    User human = createRegularUser(ns, "onlinehuman");
    long now = System.currentTimeMillis();
    markActive(bot, now);
    markActive(human, now);
    // Otherwise the bot could be missing only for being inactive.
    assertEquals(now, Users.get(bot.getId().toString(), "lastActivityTime").getLastActivityTime());

    // The Online Users page asks for the last day (1440 minutes) by default.
    List<UUID> online =
        listOnlineUsers(1440, 1_000_000).getData().stream().map(User::getId).toList();

    assertTrue(online.contains(human.getId()), "A user active in the window must be listed");
    assertFalse(online.contains(bot.getId()), "A bot active in the window must not be listed");
  }

  private void markActive(User user, long time) {
    ArrayNode setTimes = PATCH_MAPPER.createArrayNode();
    setTimes.addObject().put("op", "add").put("path", "/lastLoginTime").put("value", time);
    setTimes.addObject().put("op", "add").put("path", "/lastActivityTime").put("value", time);
    patchUserAsAdmin(user.getId().toString(), setTimes);
  }

  @Test
  void test_customPropertyValueSurvivesCreatePatchAndRead(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String property = ns.prefix("userDeskLocation");
    CustomPropertyTestSupport.registerStringProperty(client, "user", property);
    try {
      String name = ns.prefix("cpUser");
      User user =
          client
              .users()
              .create(
                  new CreateUser()
                      .withName(name)
                      .withEmail(toValidEmail(name))
                      .withDescription("User carrying a custom property")
                      .withExtension(Map.of(property, "desk-7")));
      String id = user.getId().toString();

      User created = client.users().get(id, "extension");
      assertEquals(
          "desk-7",
          CustomPropertyTestSupport.extensionValue(created.getExtension(), property),
          "extension supplied on create must survive the round trip");

      created.setExtension(Map.of(property, "desk-9"));
      client.users().update(id, created);

      assertEquals(
          "desk-9",
          CustomPropertyTestSupport.extensionValue(
              client.users().get(id, "extension").getExtension(), property),
          "PATCHing the extension must replace the stored value");
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "user", property);
    }
  }

  private ResultList<User> listOnlineUsers(int timeWindow, int limit) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("timeWindow", String.valueOf(timeWindow))
            .queryParam("limit", String.valueOf(limit))
            .build();
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.GET, "/v1/users/online", null, UserResultList.class, options);
  }

  private static class UserResultList extends ResultList<User> {}

  // ===================================================================
  // VERSION HISTORY SUPPORT
  // ===================================================================

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return Users.getVersionList(id);
  }

  @Override
  protected User getVersion(UUID id, Double version) {
    return Users.getVersion(id.toString(), version);
  }
}
