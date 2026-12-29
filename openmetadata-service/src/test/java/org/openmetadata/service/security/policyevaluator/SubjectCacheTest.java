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
package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheInvalidationPubSub;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.PolicyRepository;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.util.RequestEntityCache;

public class SubjectCacheTest {
  private static List<Role> team1Roles;
  private static List<Policy> team1Policies;
  private static List<Role> team11Roles;
  private static List<Policy> team11Policies;
  private static List<Role> userRoles;
  private static User user;
  private static Team team1;
  private static Team team11;
  private static UserRepository userRepository;
  private static PolicyRepository policyRepository;

  @BeforeAll
  public static void setup() {
    userRepository = mock(UserRepository.class);
    Entity.registerEntity(User.class, Entity.USER, userRepository);
    Mockito.when(
            userRepository.getByName(
                isNull(), anyString(), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_NAME.get(
                        new ImmutablePair<>(Entity.USER, i.getArgument(1))),
                    User.class));

    TeamRepository teamRepository = mock(TeamRepository.class);
    Entity.registerEntity(Team.class, Entity.TEAM, teamRepository);
    Mockito.when(
            teamRepository.get(
                isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.TEAM, i.getArgument(1))),
                    Team.class));

    RoleRepository roleRepository = mock(RoleRepository.class);
    Entity.registerEntity(Role.class, Entity.ROLE, roleRepository);
    Mockito.when(
            roleRepository.get(
                isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.ROLE, i.getArgument(1))),
                    Role.class));

    policyRepository = mock(PolicyRepository.class);
    Entity.registerEntity(Policy.class, Entity.POLICY, policyRepository);
    Mockito.when(
            policyRepository.get(
                isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.POLICY, i.getArgument(1))),
                    Policy.class));

    // TeamHierarchyResolver reads the team graph out of entity_relationship rather than loading a
    // Team per node, so the graph has to exist as relationship rows, not only as cached entities.
    TeamGraphFixture.install();
    TeamGraphFixture.stubReferences(teamRepository, Entity.TEAM);
    TeamGraphFixture.stubReferences(roleRepository, Entity.ROLE);
    TeamGraphFixture.stubReferences(policyRepository, Entity.POLICY);

    // Create team hierarchy: team1 -> team11 -> user
    team1Roles = getRoles("team1");
    team1Policies = getPolicies("team1");
    team1 = createTeam("team1", team1Roles, team1Policies, null);

    team11Roles = getRoles("team11");
    team11Policies = getPolicies("team11");
    team11 = createTeam("team11", team11Roles, team11Policies, List.of(team1));

    userRoles = getRoles("user");
    List<EntityReference> userRolesRef = toEntityReferences(userRoles);
    user =
        new User()
            .withName("testUser")
            .withRoles(userRolesRef)
            .withTeams(List.of(team11.getEntityReference()));
    EntityRepository.CACHE_WITH_NAME.put(
        new ImmutablePair<>(Entity.USER, "testUser"), JsonUtils.pojoToJson(user));
  }

  @BeforeEach
  public void resetCache() {
    SubjectCache.invalidateAll();
    clearInvocations(userRepository);
  }

  @AfterAll
  static void tearDownAll() {
    TeamGraphFixture.uninstall();
  }

  /**
   * Issue #19778: {@code inAnyTeam()} and {@code hasAnyRole()} are rule conditions, so they run
   * once per rule per entity in a listing. Resolving the subject's team hierarchy on each call is
   * what turned a page load for a member of many teams into thousands of queries.
   */
  @Test
  void testRepeatedRuleConditionsResolveTheTeamHierarchyOnce() {
    SubjectContext subjectContext = SubjectContext.getSubjectContext("testUser");
    assertTrue(subjectContext.isUserUnderTeam("team1"));
    TeamGraphFixture.resetQueryCount();

    for (int i = 0; i < 20; i++) {
      assertTrue(subjectContext.isUserUnderTeam("team11"));
      assertTrue(subjectContext.isUserUnderTeam("team1"));
      assertFalse(subjectContext.isUserUnderTeam("unrelatedTeam"));
      assertTrue(subjectContext.hasAnyRole("team1_role_1"));
      assertTrue(subjectContext.hasAnyRole("user_role_1"));
      assertFalse(subjectContext.hasAnyRole("unrelatedRole"));
    }

    assertEquals(
        0,
        TeamGraphFixture.queryCount(),
        "The subject's team hierarchy must be resolved once, not once per condition");
  }

  @Test
  void testRepeatedSubjectContextReadsLoadUserOnce() {
    SubjectContext first = SubjectContext.getSubjectContext("testUser");
    SubjectContext second = SubjectContext.getSubjectContext("testUser");

    assertSame(first.user(), second.user());
    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  @Test
  void testUserContextInvalidationLeavesPolicyCacheWarm() {
    SubjectCache.getPolicies("testUser");
    SubjectCache.getUserContext("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidateUserContext("testUser");
    SubjectCache.getPolicies("testUser");
    SubjectCache.getUserContext("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  @Test
  void testIdOnlyReferenceInvalidatesAllUserContexts() {
    SubjectCache.getUserContext("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidateUserContexts(List.of(new EntityReference().withId(UUID.randomUUID())));
    SubjectCache.getUserContext("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  @Test
  void testRemoteUserWriteDropsThatUserContext() {
    SubjectCache.getUserContext("testUser");
    clearInvocations(userRepository);

    // A user's FQN is the lower-cased name while the cache is keyed by the principal name as the
    // request presented it, so the match has to be case-insensitive to hit anything at all.
    SubjectCache.invalidator().invalidate(Entity.USER, UUID.randomUUID(), "testuser");
    SubjectCache.getUserContext("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  /**
   * The policy entry carries the team names and inherited role names that {@code inAnyTeam()} and
   * {@code hasAnyRole()} answer from, and both used to be read from the database on every
   * evaluation. A peer's team write has to drop it, or this pod keeps authorizing against the
   * hierarchy as it was before that write.
   */
  @Test
  void testRemoteTeamWriteDropsPolicies() {
    SubjectCache.getPolicies("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidator().invalidate(Entity.TEAM, UUID.randomUUID(), "team11");
    SubjectCache.getPolicies("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  /** Role names reach the summary the same way, so a rename on a peer has to drop it too. */
  @Test
  void testRemoteRoleWriteDropsPolicies() {
    SubjectCache.getPolicies("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidator().invalidate(Entity.ROLE, UUID.randomUUID(), "DataSteward");
    SubjectCache.getPolicies("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  /** A membership or role change reaches peers as a user write; the policy entry holds both. */
  @Test
  void testRemoteUserWriteDropsThatUsersPolicies() {
    SubjectCache.getPolicies("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidator().invalidate(Entity.USER, UUID.randomUUID(), "testuser");
    SubjectCache.getPolicies("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  @Test
  void testRemotePersonaWriteDropsAllUserContexts() {
    SubjectCache.getUserContext("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidator().invalidate(Entity.PERSONA, UUID.randomUUID(), "analyst");
    SubjectCache.getUserContext("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  /** A domain rename reaches peers as this signal: every shard reloads, policies stay cached. */
  @Test
  void testUserContextsSignalReloadsUsersInEveryShardAndKeepsPoliciesWarm() {
    String first = "signalUser";
    String second = nameInAnotherShard(first);
    storeUserInDomain(first, "Finance");
    storeUserInDomain(second, "Finance");
    SubjectCache.getUserContext(first);
    SubjectCache.getUserContext(second);
    List<PolicyContext> policies = SubjectCache.getPolicies("testUser");
    storeUserInDomain(first, "Finance-EU");
    storeUserInDomain(second, "Finance-EU");
    clearInvocations(userRepository);

    SubjectCache.invalidator().invalidate(CacheInvalidationPubSub.TYPE_USER_CONTEXTS, null, null);

    assertEquals("Finance-EU", domainOf(SubjectCache.getUserContext(first)));
    assertEquals("Finance-EU", domainOf(SubjectCache.getUserContext(second)));
    assertSame(policies, SubjectCache.getPolicies("testUser"));
    verify(userRepository, never())
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  private static String nameInAnotherShard(String name) {
    int shard = shardOf(name);
    int suffix = 0;
    while (shardOf(name + suffix) == shard) {
      suffix++;
    }
    return name + suffix;
  }

  private static int shardOf(String name) {
    return Math.floorMod(name.toLowerCase(Locale.ROOT).hashCode(), RevocableLoadingCache.SHARDS);
  }

  private static void storeUserInDomain(String name, String domain) {
    User stored =
        new User()
            .withName(name)
            .withDomains(
                List.of(
                    new EntityReference()
                        .withId(UUID.nameUUIDFromBytes(domain.getBytes()))
                        .withType(Entity.DOMAIN)
                        .withName(domain)
                        .withFullyQualifiedName(domain)));
    EntityRepository.CACHE_WITH_NAME.put(
        new ImmutablePair<>(Entity.USER, name), JsonUtils.pojoToJson(stored));
  }

  private static String domainOf(User user) {
    return user.getDomains().getFirst().getFullyQualifiedName();
  }

  @Test
  void testRemoteTeamWriteDropsAllUserContexts() {
    // A team's defaultPersona reaches users as inheritedPersonas, and membership/hierarchy edits
    // change which teams contribute — all of which arrive as a TEAM message, not a PERSONA one.
    SubjectCache.getUserContext("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidator().invalidate(Entity.TEAM, UUID.randomUUID(), "team11");
    SubjectCache.getUserContext("testUser");

    verify(userRepository, times(1))
        .getByName(isNull(), eq("testUser"), isNull(), any(Include.class), anyBoolean());
  }

  @Test
  void testRemoteUnrelatedWriteLeavesUserContextWarm() {
    SubjectCache.getUserContext("testUser");
    clearInvocations(userRepository);

    SubjectCache.invalidator()
        .invalidate(Entity.TABLE, UUID.randomUUID(), "service.database.schema.table");
    SubjectCache.getUserContext("testUser");

    verify(userRepository, never())
        .getByName(isNull(), anyString(), isNull(), any(Include.class), anyBoolean());
  }

  @Test
  void testCachedPoliciesMatchExpectedOrder() {
    // Get policies through cache
    List<PolicyContext> cachedPolicies = SubjectCache.getPolicies("testUser");

    assertNotNull(cachedPolicies);
    assertFalse(cachedPolicies.isEmpty());

    // Build expected policy order: user roles -> team11 (roles + policies) -> team1 (roles +
    // policies)
    List<String> expectedPolicyNames = new ArrayList<>();
    // User's direct roles
    for (Role role : userRoles) {
      for (EntityReference policyRef : role.getPolicies()) {
        expectedPolicyNames.add(policyRef.getName());
      }
    }
    // Team11's roles and policies
    for (Role role : team11Roles) {
      for (EntityReference policyRef : role.getPolicies()) {
        expectedPolicyNames.add(policyRef.getName());
      }
    }
    for (Policy policy : team11Policies) {
      expectedPolicyNames.add(policy.getName());
    }
    // Team1's roles and policies
    for (Role role : team1Roles) {
      for (EntityReference policyRef : role.getPolicies()) {
        expectedPolicyNames.add(policyRef.getName());
      }
    }
    for (Policy policy : team1Policies) {
      expectedPolicyNames.add(policy.getName());
    }

    // Verify order matches
    assertEquals(expectedPolicyNames.size(), cachedPolicies.size());
    for (int i = 0; i < expectedPolicyNames.size(); i++) {
      assertEquals(expectedPolicyNames.get(i), cachedPolicies.get(i).getPolicyName());
    }
  }

  @Test
  void testCacheReturnsConsistentResults() {
    // First call - populates cache
    List<PolicyContext> firstCall = SubjectCache.getPolicies("testUser");

    // Second call - should return from cache
    List<PolicyContext> secondCall = SubjectCache.getPolicies("testUser");

    // Both should have same policies in same order
    assertEquals(firstCall.size(), secondCall.size());
    for (int i = 0; i < firstCall.size(); i++) {
      assertEquals(firstCall.get(i).getPolicyName(), secondCall.get(i).getPolicyName());
      assertEquals(firstCall.get(i).getRoleName(), secondCall.get(i).getRoleName());
    }
  }

  @Test
  void testCacheInvalidationForUser() {
    // Populate cache
    List<PolicyContext> beforeInvalidation = SubjectCache.getPolicies("testUser");
    assertNotNull(beforeInvalidation);

    // Invalidate specific user
    SubjectCache.invalidateUser("testUser");

    // Next call should reload from repositories
    List<PolicyContext> afterInvalidation = SubjectCache.getPolicies("testUser");
    assertNotNull(afterInvalidation);

    // Results should still be consistent
    assertEquals(beforeInvalidation.size(), afterInvalidation.size());
  }

  @Test
  void testCacheInvalidateAll() {
    // Populate cache
    SubjectCache.getPolicies("testUser");

    // Invalidate all
    SubjectCache.invalidateAll();

    // Should still work after invalidation
    List<PolicyContext> afterInvalidation = SubjectCache.getPolicies("testUser");
    assertNotNull(afterInvalidation);
    assertFalse(afterInvalidation.isEmpty());
  }

  @Test
  void testSubjectContextUsesCache() {
    // Get policies via SubjectContext (which now uses SubjectCache)
    SubjectContext subjectContext = SubjectContext.getSubjectContext("testUser");
    Iterator<PolicyContext> policyIterator = subjectContext.getPolicies(null);

    // Collect policies from iterator
    List<String> policiesFromContext = new ArrayList<>();
    while (policyIterator.hasNext()) {
      policiesFromContext.add(policyIterator.next().getPolicyName());
    }

    // Get policies directly from cache
    List<PolicyContext> cachedPolicies = SubjectCache.getPolicies("testUser");
    List<String> policiesFromCache = new ArrayList<>();
    for (PolicyContext pc : cachedPolicies) {
      policiesFromCache.add(pc.getPolicyName());
    }

    // Both should match
    assertEquals(policiesFromCache.size(), policiesFromContext.size());
    for (int i = 0; i < policiesFromCache.size(); i++) {
      assertEquals(policiesFromCache.get(i), policiesFromContext.get(i));
    }
  }

  @Test
  void testSubjectContextWithResourceOwner() {
    // Create a resource owner team that user doesn't belong to
    List<Role> ownerTeamRoles = getRoles("ownerTeam");
    List<Policy> ownerTeamPolicies = getPolicies("ownerTeam");
    Team ownerTeam = createTeam("ownerTeam", ownerTeamRoles, ownerTeamPolicies, null);

    SubjectContext subjectContext = SubjectContext.getSubjectContext("testUser");
    Iterator<PolicyContext> policyIterator =
        subjectContext.getPolicies(List.of(ownerTeam.getEntityReference()));

    List<String> allPolicies = new ArrayList<>();
    while (policyIterator.hasNext()) {
      allPolicies.add(policyIterator.next().getPolicyName());
    }

    // Should include user's cached policies plus owner team's policies
    List<PolicyContext> userPolicies = SubjectCache.getPolicies("testUser");

    // Owner team policies should be added
    assertTrue(allPolicies.size() > userPolicies.size());

    // Verify owner team policies are included
    for (Policy policy : ownerTeamPolicies) {
      assertTrue(allPolicies.contains(policy.getName()));
    }
  }

  @Test
  void testDisabledPolicyContributesNoRules() {
    Policy disabled =
        new Policy()
            .withName("disabled_policy")
            .withId(UUID.randomUUID())
            .withEnabled(false)
            .withRules(getRules("disabled_policy"));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.POLICY, disabled.getId()), JsonUtils.pojoToJson(disabled));
    putUserWithPolicy("disabledPolicyUser", disabled);

    List<PolicyContext> policies = SubjectCache.getPolicies("disabledPolicyUser");

    assertEquals(1, policies.size());
    assertEquals("disabled_policy", policies.get(0).getPolicyName());
    assertTrue(policies.get(0).getRules().isEmpty());
  }

  @Test
  void testOwnerTeamOfAResourceContributesOnlyItsDenyRules() {
    Policy mixed =
        new Policy()
            .withName("owner_team_mixed_policy")
            .withId(UUID.randomUUID())
            .withRules(
                List.of(
                    new Rule().withName("owner_team_allow").withEffect(Rule.Effect.ALLOW),
                    new Rule().withName("owner_team_deny").withEffect(Rule.Effect.DENY)));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.POLICY, mixed.getId()), JsonUtils.pojoToJson(mixed));
    Team ownerTeam = createTeam("mixedOwnerTeam", List.of(), List.of(mixed), null);

    Iterator<PolicyContext> policies =
        SubjectContext.getSubjectContext("testUser")
            .getPolicies(List.of(ownerTeam.getEntityReference()));

    List<String> ownerTeamRules = new ArrayList<>();
    while (policies.hasNext()) {
      PolicyContext policy = policies.next();
      if (policy.getPolicyName().equals("owner_team_mixed_policy")) {
        policy.getRules().forEach(rule -> ownerTeamRules.add(rule.getName()));
      }
    }
    assertEquals(List.of("owner_team_deny"), ownerTeamRules);
  }

  @Test
  void testBotUserDoesNotInheritTeamPolicies() {
    // Create a bot user
    List<Role> botRoles = getRoles("bot");
    User botUser =
        new User()
            .withName("botUser")
            .withRoles(toEntityReferences(botRoles))
            .withTeams(List.of(team11.getEntityReference()))
            .withIsBot(true);
    EntityRepository.CACHE_WITH_NAME.put(
        new ImmutablePair<>(Entity.USER, "botUser"), JsonUtils.pojoToJson(botUser));

    List<PolicyContext> botPolicies = SubjectCache.getPolicies("botUser");

    // Bot should only have its direct role policies, not team policies
    int expectedPolicyCount = 0;
    for (Role role : botRoles) {
      expectedPolicyCount += role.getPolicies().size();
    }

    assertEquals(expectedPolicyCount, botPolicies.size());
  }

  /**
   * A policy load that has read the pre-edit rules when the edit commits and the caches are
   * invalidated must not become what the next authorization decision is made from.
   */
  @Test
  void testPolicyLoadCrossingInvalidationDoesNotServeTheRemovedRule() throws Exception {
    Policy policy = twoRulePolicy();
    putUserWithPolicy("racingUser", policy);
    CountDownLatch loadReadOldRules = new CountDownLatch(1);
    CountDownLatch invalidationDone = new CountDownLatch(1);
    pauseFirstReadOf(policy, loadReadOldRules, invalidationDone);

    try {
      CompletableFuture<List<PolicyContext>> inFlight =
          CompletableFuture.supplyAsync(() -> SubjectCache.getPolicies("racingUser"));
      assertTrue(loadReadOldRules.await(10, TimeUnit.SECONDS));

      EntityRepository.CACHE_WITH_ID.put(
          new ImmutablePair<>(Entity.POLICY, policy.getId()),
          JsonUtils.pojoToJson(policy.withRules(List.of(policy.getRules().getFirst()))));
      SubjectCache.invalidateAll();
      invalidationDone.countDown();
      inFlight.get(10, TimeUnit.SECONDS);
    } finally {
      invalidationDone.countDown();
      restorePolicyReads();
    }

    List<PolicyContext> afterEdit = SubjectCache.getPolicies("racingUser");
    assertEquals(1, afterEdit.size());
    assertEquals(1, afterEdit.getFirst().getRules().size());
  }

  /**
   * The request entity cache is thread-local and outlives a request on pool threads. A policy load
   * must not read from it, or the rules cached before an edit are compiled into the shared cache
   * again, including on the retry that follows an invalidation.
   */
  @Test
  void testLoadIgnoresPolicyLeftInTheThreadsRequestCache() {
    Policy policy = twoRulePolicy();
    putUserWithPolicy("leakyUser", policy);
    Policy leaked = JsonUtils.readValue(JsonUtils.pojoToJson(policy), Policy.class);
    answerPolicyReadsLikeTheRepository();

    try {
      EntityRepository.CACHE_WITH_ID.put(
          new ImmutablePair<>(Entity.POLICY, policy.getId()),
          JsonUtils.pojoToJson(policy.withRules(List.of(policy.getRules().getFirst()))));
      RequestEntityCache.putById(
          Entity.POLICY, policy.getId(), null, null, false, leaked, Policy.class);

      List<PolicyContext> loaded = SubjectCache.getPolicies("leakyUser");

      assertEquals(1, loaded.size());
      assertEquals(1, loaded.getFirst().getRules().size());
    } finally {
      RequestEntityCache.clear();
      restorePolicyReads();
    }
  }

  /** Reads the request cache first and fills it, as {@code EntityRepository.get} does. */
  private static void answerPolicyReadsLikeTheRepository() {
    doAnswer(
            invocation -> {
              UUID id = invocation.getArgument(1);
              Policy cached =
                  RequestEntityCache.getById(Entity.POLICY, id, null, null, false, Policy.class);
              Policy loaded =
                  cached != null
                      ? cached
                      : JsonUtils.readValue(
                          EntityRepository.CACHE_WITH_ID.get(
                              new ImmutablePair<>(Entity.POLICY, id)),
                          Policy.class);
              RequestEntityCache.putById(
                  Entity.POLICY, id, null, null, false, loaded, Policy.class);
              return loaded;
            })
        .when(policyRepository)
        .get(isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean());
  }

  private static Policy twoRulePolicy() {
    Policy policy =
        new Policy()
            .withName("racing_policy")
            .withId(UUID.randomUUID())
            .withRules(getRules("racing_policy").subList(0, 2));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.POLICY, policy.getId()), JsonUtils.pojoToJson(policy));
    return policy;
  }

  private static void putUserWithPolicy(String userName, Policy policy) {
    Role role =
        new Role()
            .withName(userName + "_role")
            .withId(UUID.randomUUID())
            .withPolicies(toEntityReferences(List.of(policy)));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.ROLE, role.getId()), JsonUtils.pojoToJson(role));
    User racingUser = new User().withName(userName).withRoles(toEntityReferences(List.of(role)));
    EntityRepository.CACHE_WITH_NAME.put(
        new ImmutablePair<>(Entity.USER, userName), JsonUtils.pojoToJson(racingUser));
  }

  private static void pauseFirstReadOf(
      Policy policy, CountDownLatch readOldRules, CountDownLatch resume) {
    AtomicBoolean paused = new AtomicBoolean();
    doAnswer(
            invocation -> {
              Policy loaded =
                  JsonUtils.readValue(
                      EntityRepository.CACHE_WITH_ID.get(
                          new ImmutablePair<>(Entity.POLICY, invocation.getArgument(1))),
                      Policy.class);
              if (policy.getId().equals(loaded.getId()) && paused.compareAndSet(false, true)) {
                readOldRules.countDown();
                assertTrue(resume.await(10, TimeUnit.SECONDS));
              }
              return loaded;
            })
        .when(policyRepository)
        .get(isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean());
  }

  private static void restorePolicyReads() {
    doAnswer(
            invocation ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.POLICY, invocation.getArgument(1))),
                    Policy.class))
        .when(policyRepository)
        .get(isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean());
  }

  private static List<Role> getRoles(String prefix) {
    List<Role> roles = new ArrayList<>(3);
    for (int i = 1; i <= 3; i++) {
      String name = prefix + "_role_" + i;
      List<EntityReference> policies = toEntityReferences(getPolicies(name));
      Role role = new Role().withName(name).withId(UUID.randomUUID()).withPolicies(policies);
      EntityRepository.CACHE_WITH_ID.put(
          new ImmutablePair<>(Entity.ROLE, role.getId()), JsonUtils.pojoToJson(role));
      roles.add(role);
    }
    return roles;
  }

  private static List<Policy> getPolicies(String prefix) {
    List<Policy> policies = new ArrayList<>(3);
    for (int i = 1; i <= 3; i++) {
      String name = prefix + "_policy_" + i;
      Policy policy =
          new Policy().withName(name).withId(UUID.randomUUID()).withRules(getRules(name));
      policies.add(policy);
      EntityRepository.CACHE_WITH_ID.put(
          new ImmutablePair<>(Entity.POLICY, policy.getId()), JsonUtils.pojoToJson(policy));
    }
    return policies;
  }

  private static List<Rule> getRules(String prefix) {
    List<Rule> rules = new ArrayList<>(3);
    for (int i = 1; i <= 3; i++) {
      rules.add(new Rule().withName(prefix + "_rule_" + i));
    }
    return rules;
  }

  private static <T extends EntityInterface<?>> List<EntityReference> toEntityReferences(
      List<T> entities) {
    List<EntityReference> references = new ArrayList<>();
    for (T entity : entities) {
      references.add(entity.getEntityReference());
    }
    return references;
  }

  private static Team createTeam(
      String name, List<Role> roles, List<Policy> policies, List<Team> parents) {
    List<EntityReference> parentList = parents == null ? null : toEntityReferences(parents);
    Team team =
        new Team()
            .withName(name)
            .withId(UUID.randomUUID())
            .withDefaultRoles(toEntityReferences(roles))
            .withPolicies(toEntityReferences(policies))
            .withParents(parentList);
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.TEAM, team.getId()), JsonUtils.pojoToJson(team));
    TeamGraphFixture.register(team);
    return team;
  }
}
