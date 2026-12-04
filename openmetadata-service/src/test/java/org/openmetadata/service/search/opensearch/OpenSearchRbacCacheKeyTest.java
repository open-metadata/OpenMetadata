package org.openmetadata.service.search.opensearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.ServiceAttributeResolver;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * The compiled RBAC query is cached for five minutes with no invalidation hook, so the key has to
 * cover every input {@code RBACConditionEvaluator} reads. {@code hasDomain()} compiles the subject's
 * domain ids into literal term clauses, which is why domains sit in the key alongside roles.
 */
class OpenSearchRbacCacheKeyTest {

  private static final UUID USER_ID = UUID.randomUUID();
  private static final UUID ROLE_ID = UUID.randomUUID();
  private static final long GENERATION = 7L;
  private static final long POLICY_GENERATION = 3L;
  private static final long MEMBERSHIP_GENERATION = 5L;

  @Test
  @DisplayName("Two subjects sharing roles but not domains do not share a cached query")
  void testDomainsChangeTheKey() {
    SubjectContext financeSubject = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));
    SubjectContext marketingSubject = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));

    assertNotEquals(pinnedKey(financeSubject), pinnedKey(marketingSubject));
  }

  @Test
  @DisplayName("Role order does not change the key, so equivalent subjects share one cached query")
  void testKeyIsStableAcrossOrdering() {
    UUID secondRoleId = UUID.randomUUID();
    UUID domainId = UUID.randomUUID();

    assertEquals(
        pinnedKey(subject(List.of(ROLE_ID, secondRoleId), List.of(domainId))),
        pinnedKey(subject(List.of(secondRoleId, ROLE_ID), List.of(domainId))));
  }

  @Test
  @DisplayName("Two subjects sharing roles and domains but not teams do not share a cached query")
  void testTeamsChangeTheKey() {
    UUID domainId = UUID.randomUUID();
    SubjectContext engineering =
        subject(List.of(ROLE_ID), List.of(domainId), List.of(UUID.randomUUID()));
    SubjectContext marketing =
        subject(List.of(ROLE_ID), List.of(domainId), List.of(UUID.randomUUID()));

    assertNotEquals(
        pinnedKey(engineering),
        pinnedKey(marketing),
        "isOwner, isReviewer and inAnyTeam compile team ids into the query");
  }

  @Test
  @DisplayName("A subject with no roles, domains or teams keys cleanly rather than throwing")
  void testKeyToleratesNullCollections() {
    SubjectContext bareSubject = subject(null, null, null);

    assertEquals(
        GENERATION + ":" + POLICY_GENERATION + ":" + MEMBERSHIP_GENERATION + ":" + USER_ID + ":::",
        pinnedKey(bareSubject));
  }

  /**
   * A policy-rule or role-policy edit leaves the subject's role, domain and team ids unchanged but
   * bumps the policy generation, so the compiled query is re-evaluated rather than served stale.
   */
  @Test
  @DisplayName("A policy-cache invalidation produces a different key")
  void testPolicyGenerationChangeChangesTheKey() {
    SubjectContext subjectContext = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));

    String beforeKey;
    String afterKey;
    try (MockedStatic<ServiceAttributeResolver> resolver =
            mockStatic(ServiceAttributeResolver.class);
        MockedStatic<SubjectCache> subjectCache = mockStatic(SubjectCache.class)) {
      resolver.when(ServiceAttributeResolver::generation).thenReturn(GENERATION);
      subjectCache.when(SubjectCache::policyGeneration).thenReturn(1L);
      beforeKey = OpenSearchSearchManager.rbacCacheKey(subjectContext);
      subjectCache.when(SubjectCache::policyGeneration).thenReturn(2L);
      afterKey = OpenSearchSearchManager.rbacCacheKey(subjectContext);
    }

    assertNotEquals(beforeKey, afterKey);
  }

  /**
   * The {@code matchAnyService*} conditions compile the ids of the matching services into the query
   * as literals. That is global state, not a subject field, so without the resolver generation in
   * the key a service tag change would keep serving the old ids for the rest of the five-minute
   * TTL — and nothing invalidates this cache.
   */
  @Test
  @DisplayName("A change in the resolved service state produces a different key")
  void testServiceStateChangeChangesTheKey() {
    SubjectContext subjectContext = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));

    String beforeKey;
    String afterKey;
    try (MockedStatic<ServiceAttributeResolver> resolver =
        mockStatic(ServiceAttributeResolver.class)) {
      resolver.when(ServiceAttributeResolver::generation).thenReturn(1L);
      beforeKey = OpenSearchSearchManager.rbacCacheKey(subjectContext);
      resolver.when(ServiceAttributeResolver::generation).thenReturn(2L);
      afterKey = OpenSearchSearchManager.rbacCacheKey(subjectContext);
    }

    assertNotEquals(beforeKey, afterKey);
  }

  @Test
  @DisplayName("Direct and impersonated requests for the same user do not share a cached query")
  void testImpersonationChangesTheKey() {
    SubjectContext subjectContext = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));
    String directKey = pinnedKey(subjectContext);
    String impersonatedKey;
    try {
      ImpersonationContext.setImpersonatedBy("McpApplicationBot");
      impersonatedKey = pinnedKey(subjectContext);
    } finally {
      ImpersonationContext.clear();
    }

    assertNotEquals(directKey, impersonatedKey);
  }

  @Test
  @DisplayName("A team-membership generation change produces a different key")
  void testMembershipGenerationChangeChangesTheKey() {
    SubjectContext subjectContext = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));

    String beforeKey;
    String afterKey;
    try (MockedStatic<ServiceAttributeResolver> resolver =
            mockStatic(ServiceAttributeResolver.class);
        MockedStatic<SubjectCache> subjectCache = mockStatic(SubjectCache.class)) {
      resolver.when(ServiceAttributeResolver::generation).thenReturn(GENERATION);
      subjectCache.when(SubjectCache::policyGeneration).thenReturn(POLICY_GENERATION);
      subjectCache.when(SubjectCache::membershipGeneration).thenReturn(1L);
      beforeKey = OpenSearchSearchManager.rbacCacheKey(subjectContext);
      subjectCache.when(SubjectCache::membershipGeneration).thenReturn(2L);
      afterKey = OpenSearchSearchManager.rbacCacheKey(subjectContext);
    }

    assertNotEquals(beforeKey, afterKey);
  }

  @Test
  @DisplayName(
      "User login/profile invalidation keeps key stable; team membership invalidation changes it")
  void testMembershipInvalidationBumpsKeyWithoutThrashingOnUserLogin() {
    SubjectContext subjectContext = subject(List.of(ROLE_ID), List.of(UUID.randomUUID()));

    String before;
    String afterUserLogin;
    String afterMembershipChange;
    try (MockedStatic<ServiceAttributeResolver> resolver =
        mockStatic(ServiceAttributeResolver.class)) {
      resolver.when(ServiceAttributeResolver::generation).thenReturn(GENERATION);
      before = OpenSearchSearchManager.rbacCacheKey(subjectContext);
      SubjectCache.invalidateUser("alice");
      afterUserLogin = OpenSearchSearchManager.rbacCacheKey(subjectContext);
      SubjectCache.invalidateTeamMembership();
      afterMembershipChange = OpenSearchSearchManager.rbacCacheKey(subjectContext);
    }

    assertEquals(before, afterUserLogin, "Login invalidation must not thrash global search cache");
    assertNotEquals(
        before, afterMembershipChange, "Team membership change must invalidate search cache");
  }

  /**
   * The generation is the signature of a process-wide snapshot that refreshes in the background
   * once it is a minute old, so two unpinned reads in one test can straddle a reload and differ for
   * a reason the test is not about. Pinning it keeps each test on the subject fields it varies.
   */
  private static String pinnedKey(SubjectContext subjectContext) {
    try (MockedStatic<ServiceAttributeResolver> resolver =
            mockStatic(ServiceAttributeResolver.class);
        MockedStatic<SubjectCache> subjectCache = mockStatic(SubjectCache.class)) {
      resolver.when(ServiceAttributeResolver::generation).thenReturn(GENERATION);
      subjectCache.when(SubjectCache::policyGeneration).thenReturn(POLICY_GENERATION);
      subjectCache.when(SubjectCache::membershipGeneration).thenReturn(MEMBERSHIP_GENERATION);
      return OpenSearchSearchManager.rbacCacheKey(subjectContext);
    }
  }

  private static SubjectContext subject(List<UUID> roleIds, List<UUID> domainIds) {
    return subject(roleIds, domainIds, null);
  }

  private static SubjectContext subject(
      List<UUID> roleIds, List<UUID> domainIds, List<UUID> teamIds) {
    User user = mock(User.class);
    when(user.getId()).thenReturn(USER_ID);
    when(user.getRoles()).thenReturn(references(roleIds, Entity.ROLE));
    when(user.getDomains()).thenReturn(references(domainIds, Entity.DOMAIN));
    when(user.getTeams()).thenReturn(references(teamIds, Entity.TEAM));

    SubjectContext subjectContext = mock(SubjectContext.class);
    when(subjectContext.user()).thenReturn(user);
    return subjectContext;
  }

  private static List<EntityReference> references(List<UUID> ids, String type) {
    return ids == null
        ? null
        : ids.stream().map(id -> new EntityReference().withId(id).withType(type)).toList();
  }
}
