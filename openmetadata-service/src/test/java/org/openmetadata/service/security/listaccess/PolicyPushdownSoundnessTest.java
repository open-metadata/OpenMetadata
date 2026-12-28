package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.SearchPolicyPushdown;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Executable small-universe model checker verifying formal soundness and completeness of the real
 * Java policy compiler ({@link RowFilterCompiler}, {@link ConditionTranslator}, {@link
 * SearchPolicyPushdown}, {@link FusekiPolicyAstRenderer}) against a reference {@code
 * PolicyEvaluator} oracle.
 *
 * <p>Checks three invariants across every generated policy, entity, and approximation mode:
 *
 * <ol>
 *   <li><b>No-Leak Soundness:</b> {@code LOWER_BOUND(P) => Oracle(P)} (never leaks a denied row).
 *   <li><b>No-False-Drop Completeness:</b> {@code Oracle(P) => UPPER_BOUND(P)} (never drops an
 *       allowed row).
 *   <li><b>Exactness Equivalence:</b> {@code plan.exact() => (LOWER_BOUND(P) == Oracle(P))}.
 * </ol>
 */
class PolicyPushdownSoundnessTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private int leafPlans;
  private static final UUID CALLER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID COLLEAGUE_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID ADMIN_USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000003");
  private static final UUID BOT_USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000004");
  private static final UUID REGULAR_USER_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000005");
  private static final UUID TABLE_1_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
  private static final UUID TABLE_2_ID = UUID.fromString("00000000-0000-0000-0000-000000000102");
  private static final UUID TABLE_3_ID = UUID.fromString("00000000-0000-0000-0000-000000000103");
  private static final UUID TABLE_4_ID = UUID.fromString("00000000-0000-0000-0000-000000000104");
  private static final UUID TABLE_5_ID = UUID.fromString("00000000-0000-0000-0000-000000000105");
  private static final UUID TABLE_6_ID = UUID.fromString("00000000-0000-0000-0000-000000000106");
  private static final UUID DEPT_ID = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final UUID GROUP_ID = UUID.fromString("00000000-0000-0000-0000-000000000011");
  private static final UUID SUBTEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000012");
  private static final UUID RISK_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000020");
  private static final UUID ORG_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000021");
  private static final UUID HUGE_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000022");
  private static final UUID FINANCE_DOMAIN_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000030");
  private static final UUID PAYROLL_DOMAIN_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000031");
  private static final UUID SALES_DOMAIN_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000032");

  private record TestEntity(
      UUID id,
      String name,
      String entityType,
      Set<UUID> ownerIds,
      Set<UUID> teamOwnerIds,
      Set<String> domainFqns,
      Set<UUID> domainIds,
      Set<String> tags,
      boolean isAdmin,
      boolean isBot,
      boolean matchesUnknownSource) {}

  private record NamedCondition(String spel, Predicate<TestEntity> oracle) {}

  private static final List<TestEntity> UNIVERSE =
      List.of(
          new TestEntity(
              TABLE_1_ID,
              "callerOwnedFinance",
              Entity.TABLE,
              Set.of(CALLER_ID),
              Set.of(),
              Set.of("Finance"),
              Set.of(FINANCE_DOMAIN_ID),
              Set.of(),
              false,
              false,
              true),
          new TestEntity(
              TABLE_2_ID,
              "groupOwnedSubdomainPii",
              Entity.TABLE,
              Set.of(GROUP_ID),
              Set.of(GROUP_ID),
              Set.of("Finance.Payroll"),
              Set.of(PAYROLL_DOMAIN_ID),
              Set.of("PII.Sensitive"),
              false,
              false,
              false),
          new TestEntity(
              TABLE_3_ID,
              "subteamOwnedDomainlessTagged",
              Entity.TABLE,
              Set.of(SUBTEAM_ID),
              Set.of(SUBTEAM_ID),
              Set.of(),
              Set.of(),
              Set.of("PII.Sensitive", "Tier.Tier1"),
              false,
              false,
              true),
          new TestEntity(
              TABLE_4_ID,
              "colleagueOwnedSalesTier",
              Entity.TABLE,
              Set.of(COLLEAGUE_ID),
              Set.of(),
              Set.of("Sales"),
              Set.of(SALES_DOMAIN_ID),
              Set.of("Tier.Tier1"),
              false,
              false,
              false),
          new TestEntity(
              TABLE_5_ID,
              "riskTeamOwnedFinance",
              Entity.TABLE,
              Set.of(RISK_TEAM_ID),
              Set.of(RISK_TEAM_ID),
              Set.of("Finance"),
              Set.of(FINANCE_DOMAIN_ID),
              Set.of(),
              false,
              false,
              true),
          new TestEntity(
              TABLE_6_ID,
              "unownedDomainless",
              Entity.TABLE,
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              false,
              false,
              false),
          new TestEntity(
              CALLER_ID,
              "callerUser",
              Entity.USER,
              Set.of(CALLER_ID),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              false,
              false,
              false),
          new TestEntity(
              COLLEAGUE_ID,
              "colleagueUser",
              Entity.USER,
              Set.of(COLLEAGUE_ID),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              false,
              false,
              false),
          new TestEntity(
              ADMIN_USER_ID,
              "adminUser",
              Entity.USER,
              Set.of(ADMIN_USER_ID),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              true,
              false,
              false),
          new TestEntity(
              BOT_USER_ID,
              "botUser",
              Entity.USER,
              Set.of(BOT_USER_ID),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              false,
              true,
              true),
          new TestEntity(
              REGULAR_USER_ID,
              "regularUser",
              Entity.USER,
              Set.of(REGULAR_USER_ID),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              false,
              false,
              false));

  private static final Set<UUID> DEPT_TEAMS = Set.of(DEPT_ID, GROUP_ID, SUBTEAM_ID);
  private static final Set<UUID> DEPT_MEMBERS = Set.of(CALLER_ID, COLLEAGUE_ID);

  @AfterEach
  void tearDown() {
    ImpersonationContext.clear();
    SubjectCache.resetPoliciesClockForTest();
    TeamPolicySnapshot.resetForTest(Ticker.systemTicker());
    PolicyPushdownCache.resetForTest(
        CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES, Ticker.systemTicker());
  }

  @ParameterizedTest
  @ValueSource(ints = {1100, 2000, 2001})
  void expandsTeamsAndMembersUpToTheInclusiveLimit(int size) {
    List<UUID> teams = IntStream.range(0, size).mapToObj(i -> new UUID(0, i)).toList();
    List<UUID> users = IntStream.range(0, size).mapToObj(i -> new UUID(1, i)).toList();
    UUID root = teams.getFirst();
    withSnapshotOf(
        teams,
        users,
        new AtomicInteger(),
        snapshot -> {
          boolean complete = size <= 2000;
          assertEquals(
              complete ? new TeamSubtree(Set.copyOf(teams), true) : TeamSubtree.tooLarge(),
              snapshot.subtreeOf(root));
          assertEquals(
              complete ? new TeamMembers(Set.copyOf(users), true) : TeamMembers.unexpanded(),
              snapshot.membersOf(Set.of(root)));
          assertEquals(
              complete
                  ? new TeamMembers(Set.copyOf(users), true)
                  : TeamMembers.digestOnly(Set.copyOf(users)),
              snapshot.withMemberDigests().membersOf(Set.of(root)));
        });
  }

  /**
   * A version 2 graph read loads the digest of a team set too large to list; a team set that can
   * be listed is loaded once, whichever engine asks first.
   */
  @Test
  void onlyAVersionTwoGraphReadLoadsTheDigestOfATeamSetTooLargeToList() {
    UUID root = new UUID(0, 0);
    List<UUID> large =
        IntStream.range(0, TeamPolicySnapshot.MAX_SUBTREE_USERS + 1)
            .mapToObj(i -> new UUID(1, i))
            .toList();
    AtomicInteger largeLoads = new AtomicInteger();
    withSnapshotOf(
        List.of(root),
        large,
        largeLoads,
        snapshot -> {
          snapshot.membersOf(Set.of(root));
          assertEquals(0, largeLoads.get());
          assertEquals(
              TeamMembers.digestOnly(Set.copyOf(large)),
              snapshot.withMemberDigests().membersOf(Set.of(root)));
          assertEquals(1, largeLoads.get());
        });

    List<UUID> listable =
        IntStream.range(0, TeamPolicySnapshot.MAX_SUBTREE_USERS)
            .mapToObj(i -> new UUID(1, i))
            .toList();
    AtomicInteger listableLoads = new AtomicInteger();
    withSnapshotOf(
        List.of(root),
        listable,
        listableLoads,
        snapshot -> {
          snapshot.membersOf(Set.of(root));
          snapshot.withMemberDigests().membersOf(Set.of(root));
          assertEquals(1, listableLoads.get());
        });
  }

  /**
   * Search and a version 1 Fuseki cannot use the digest of a team set too large to list, so they
   * load none of its users (ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id).
   */
  @Test
  void aTeamSetTooLargeToListLoadsNoUserForSearchOrVersionOne() {
    int size = TeamPolicySnapshot.MAX_SUBTREE_USERS + 1;
    List<UUID> users = IntStream.range(0, size).mapToObj(i -> new UUID(1, i)).toList();
    UUID root = new UUID(0, 0);
    AtomicInteger userLoads = new AtomicInteger();
    withSnapshotOf(
        List.of(root),
        users,
        userLoads,
        snapshot -> assertEquals(TeamMembers.unexpanded(), snapshot.membersOf(Set.of(root))));
    assertEquals(0, userLoads.get());
  }

  /**
   * Runs {@code check} against a snapshot whose first team has the others as sub-teams and {@code
   * users} as members; {@code userLoads} counts the user reference loads.
   */
  private static void withSnapshotOf(
      List<UUID> teams,
      List<UUID> users,
      AtomicInteger userLoads,
      Consumer<TeamPolicySnapshot> check) {
    UUID root = teams.getFirst();
    CollectionDAO database = mock(CollectionDAO.class);
    EntityRelationshipDAO relationships = mock(EntityRelationshipDAO.class);
    when(database.relationshipDAO()).thenReturn(relationships);
    List<String> rootId = List.of(root.toString());
    when(relationships.findToBatch(
            rootId, Relationship.PARENT_OF.ordinal(), Entity.TEAM, Entity.TEAM))
        .thenReturn(relationshipTargets(teams.subList(1, teams.size())));
    when(relationships.findToBatch(rootId, Relationship.HAS.ordinal(), Entity.TEAM, Entity.USER))
        .thenReturn(relationshipTargets(users));

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(database);
      entities
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      Entity.TEAM, Entity.ORGANIZATION_NAME, Include.NON_DELETED))
          .thenReturn(new EntityReference().withId(ORG_TEAM_ID));
      entities
          .when(() -> Entity.getEntityReferencesByIds(anyString(), any(), eq(Include.ALL)))
          .thenAnswer(
              call -> {
                if (Entity.USER.equals(call.getArgument(0))) {
                  userLoads.incrementAndGet();
                }
                return call.<List<UUID>>getArgument(1).stream()
                    .map(id -> new EntityReference().withId(id))
                    .toList();
              });

      TeamPolicySnapshot.seedForTest(List.of());
      check.accept(TeamPolicySnapshot.current());
    }
  }

  private static List<EntityRelationshipObject> relationshipTargets(List<UUID> ids) {
    return ids.stream()
        .map(id -> EntityRelationshipObject.builder().toId(id.toString()).build())
        .toList();
  }

  @Test
  void exhaustiveSoundnessAndCompletenessAcrossConditionsCombinatorsAndBounds() throws Exception {
    List<NamedCondition> atoms = atomicConditions();
    List<NamedCondition> compounds = compoundConditions(atoms);
    List<NamedCondition> allExpressions = new ArrayList<>(atoms);
    allExpressions.addAll(compounds);

    int checkedPairs = 0;
    for (MemberState completeMembers : MemberState.values()) {
      TeamTree tree = teamTree(completeMembers);
      for (boolean includeRiskOwningDeny : List.of(false, true)) {
        List<TeamDenies> owningDenies =
            includeRiskOwningDeny
                ? List.of(new TeamDenies(RISK_TEAM_ID, "Risk", List.of(deny(null))))
                : List.of();
        for (NamedCondition expr : allExpressions) {
          // Case 1: ALLOW <expr>
          verifyPolicy(
              "ALLOW("
                  + expr.spel()
                  + ") complete="
                  + completeMembers
                  + " risk="
                  + includeRiskOwningDeny,
              List.of(new PolicyRules(Entity.TEAM, "Department", List.of(allow(expr.spel())))),
              owningDenies,
              tree,
              e ->
                  expr.oracle().test(e)
                      && !(includeRiskOwningDeny && e.teamOwnerIds().contains(RISK_TEAM_ID)));
          // Case 2: ALLOW all + DENY <expr>
          verifyPolicy(
              "DENY("
                  + expr.spel()
                  + ") complete="
                  + completeMembers
                  + " risk="
                  + includeRiskOwningDeny,
              List.of(
                  new PolicyRules(
                      Entity.TEAM, "Department", List.of(allow(null), deny(expr.spel())))),
              owningDenies,
              tree,
              e ->
                  !expr.oracle().test(e)
                      && !(includeRiskOwningDeny && e.teamOwnerIds().contains(RISK_TEAM_ID)));
          checkedPairs += UNIVERSE.size() * 2;
        }
      }
    }
    assertTrue(
        checkedPairs > 1500, "Expected extensive exhaustive matrix coverage: " + checkedPairs);
    assertTrue(leafPlans > 50, "Expected the matrix to send OWNER_IN_TEAM: " + leafPlans);
  }

  @Test
  void unifiedPolicyPushdownCacheReusesPlansAndInvalidatesOnGenerationsAndImpersonation() {
    User user =
        new User()
            .withId(CALLER_ID)
            .withName("alice")
            .withRoles(
                List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.ROLE)));
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(user);

    AtomicInteger loads = new AtomicInteger();
    String first =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "plan-" + loads.incrementAndGet());
    String second =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "plan-" + loads.incrementAndGet());
    assertEquals(first, second, "Repeat lookup with unchanged state must hit cache");
    assertEquals(1, loads.get());

    // Different engine scope must not collide with Fuseki entry
    String sqlPlan =
        PolicyPushdownCache.getForSql(
            "sql:table:ViewBasic", subject, () -> "sql-" + loads.incrementAndGet());
    assertNotEquals(first, sqlPlan);
    assertEquals(2, loads.get());

    // Impersonation must miss and compute a distinct entry
    ImpersonationContext.setImpersonatedBy("McpApplicationBot");
    String impersonated =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "imp-" + loads.incrementAndGet());
    assertNotEquals(first, impersonated);
    assertEquals(3, loads.get());
    ImpersonationContext.clear();

    // User login / profile invalidation must NOT bump membershipGeneration or evict other caches
    SubjectCache.invalidateUser("alice");
    String afterLoginInvalidation =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "login-" + loads.incrementAndGet());
    assertEquals(first, afterLoginInvalidation);
    assertEquals(3, loads.get());

    // Explicit team membership invalidation must miss for Search/Fuseki while SQL stays warm
    SubjectCache.invalidateTeamMembership();
    String afterMembershipChange =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "mem-" + loads.incrementAndGet());
    assertNotEquals(first, afterMembershipChange);
    assertEquals(4, loads.get());
    String sqlAfterMembershipChange =
        PolicyPushdownCache.getForSql(
            "sql:table:ViewBasic", subject, () -> "sql-mem-" + loads.incrementAndGet());
    assertEquals(sqlPlan, sqlAfterMembershipChange);
    assertEquals(4, loads.get());

    // Policy invalidation must miss for both Fuseki and SQL
    SubjectCache.invalidateAll();
    String afterPolicyChange =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "pol-" + loads.incrementAndGet());
    assertNotEquals(afterMembershipChange, afterPolicyChange);
    assertEquals(5, loads.get());
    String sqlAfterPolicyChange =
        PolicyPushdownCache.getForSql(
            "sql:table:ViewBasic", subject, () -> "sql-pol-" + loads.incrementAndGet());
    assertNotEquals(sqlPlan, sqlAfterPolicyChange);
    assertEquals(6, loads.get());
  }

  @Test
  void staggeredExpiryNeverExtendsCachedPlanPastSourcePolicyOrTeamSnapshotTtl() {
    AtomicLong clockNanos = new AtomicLong(0L);
    SubjectCache.setPoliciesClockForTest(clockNanos::get);
    TeamPolicySnapshot.resetForTest(clockNanos::get);
    PolicyPushdownCache.resetForTest(64, clockNanos::get);

    User alice = new User().withId(CALLER_ID).withName("alice");
    User bob = new User().withId(COLLEAGUE_ID).withName("bob");
    SubjectContext aliceSubject = mock(SubjectContext.class);
    when(aliceSubject.user()).thenReturn(alice);
    SubjectContext bobSubject = mock(SubjectContext.class);
    when(bobSubject.user()).thenReturn(bob);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.USER), eq("alice"), anyString(), any(Include.class)))
          .thenReturn(alice);
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.USER), eq("bob"), anyString(), any(Include.class)))
          .thenReturn(bob);

      // t = 0s: Alice's policies are cached (expires at t = 120s).
      SubjectCache.getPolicies("alice");
      AtomicInteger loads = new AtomicInteger();

      // t = 119s: plan compiled from Alice's t=0 policy must inherit the remaining 1s lifetime
      // rather than starting a fresh 120s TTL extending to t = 239s.
      clockNanos.set(Duration.ofSeconds(119).toNanos());
      String planAt119 =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "plan-" + loads.incrementAndGet());
      assertEquals("plan-1", planAt119);

      // t = 119.5s: still within the original 120s window -> cache hit.
      clockNanos.set(Duration.ofMillis(119_500).toNanos());
      assertEquals(
          planAt119,
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "plan-" + loads.incrementAndGet()));
      assertEquals(1, loads.get());

      // t = 120.1s: source policy cache expired at t = 120s -> plan MUST miss and recompile.
      clockNanos.set(Duration.ofMillis(120_100).toNanos());
      String planAt120 =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic",
              aliceSubject,
              () -> {
                SubjectCache.getPolicies("alice");
                return "plan-" + loads.incrementAndGet();
              });
      assertEquals("plan-2", planAt120);
      assertEquals(2, loads.get());

      // Scenario 2: TeamPolicySnapshot seeded at t = 120.1s (expires at t = 240.1s) while Bob's
      // policy is loaded at t = 200s (expires at t = 320s). A plan compiled at t = 239.5s must
      // expire at t = 240.1s when the team snapshot expires, not at t = 320s or t = 359.5s.
      TeamPolicySnapshot.seedForTest(List.of());
      clockNanos.set(Duration.ofSeconds(200).toNanos());
      SubjectCache.getPolicies("bob");

      clockNanos.set(Duration.ofMillis(239_500).toNanos());
      String bobBeforeTeamExpiry =
          PolicyPushdownCache.get(
              "opensearch:test", bobSubject, () -> "bob-" + loads.incrementAndGet());
      assertEquals("bob-3", bobBeforeTeamExpiry);

      clockNanos.set(Duration.ofMillis(240_200).toNanos());
      String bobAfterTeamExpiry =
          PolicyPushdownCache.get(
              "opensearch:test", bobSubject, () -> "bob-" + loads.incrementAndGet());
      assertEquals("bob-4", bobAfterTeamExpiry);

      // Scenario 3: Per-user invalidation of Alice drops Alice's cached plan immediately via
      // userPolicyRevision mismatch without evicting Bob's cached plan.
      TeamPolicySnapshot.seedForTest(List.of());
      SubjectCache.getPolicies("alice");
      String aliceWarm =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "alice-" + loads.incrementAndGet());
      String bobWarm =
          PolicyPushdownCache.get(
              "opensearch:test", bobSubject, () -> "bob-" + loads.incrementAndGet());

      SubjectCache.invalidateUser("alice");
      String aliceAfterInvalidate =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "alice-" + loads.incrementAndGet());
      String bobAfterAliceInvalidate =
          PolicyPushdownCache.get(
              "opensearch:test", bobSubject, () -> "bob-" + loads.incrementAndGet());
      assertNotEquals(aliceWarm, aliceAfterInvalidate);
      assertEquals(bobWarm, bobAfterAliceInvalidate);

      // Scenario 4: Concurrent invalidation + reload while loader.get() is in flight must NOT
      // store the stale plan stamped with the newer revision.
      SubjectCache.getPolicies("alice");
      PolicyPushdownCache.invalidateAll();
      String staleCompiled =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic",
              aliceSubject,
              () -> {
                // Simulate concurrent revoke + reload to revision B while compiling from A
                SubjectCache.invalidateUser("alice");
                SubjectCache.getPolicies("alice");
                return "stale-A-" + loads.incrementAndGet();
              });
      String freshFromB =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "fresh-B-" + loads.incrementAndGet());
      assertNotEquals(
          staleCompiled,
          freshFromB,
          "Plan compiled across a concurrent revision change must not be cached under the new revision");

      // Scenario 4b: Cold-cache variant — Alice's policy entry was just invalidated (stamp NONE),
      // loader loads revision A, and a concurrent revoke + reload moves SubjectCache to revision B
      // before loader finishes. The stale plan from A must NOT be stored stamped with revision B.
      SubjectCache.invalidateUser("alice");
      PolicyPushdownCache.invalidateAll();
      String coldStaleCompiled =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic",
              aliceSubject,
              () -> {
                SubjectCache.getPolicies("alice");
                SubjectCache.invalidateUser("alice");
                SubjectCache.getPolicies("alice");
                return "cold-stale-A-" + loads.incrementAndGet();
              });
      String coldFreshFromB =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "cold-fresh-B-" + loads.incrementAndGet());
      assertNotEquals(
          coldStaleCompiled,
          coldFreshFromB,
          "Cold-cache plan compiled across a concurrent revoke + reload must not be cached under the new revision");
      // Revision B is now warm before compile, so the next lookup hits the cached B plan.
      String coldFreshHit =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "unexpected-" + loads.incrementAndGet());
      assertEquals(coldFreshFromB, coldFreshHit);

      // Scenario 4c: Cold-cache variant where concurrent invalidateUser evicts revision A without
      // an immediate reload — the stale plan from A must not be cached with an unversioned stamp.
      SubjectCache.invalidateUser("alice");
      PolicyPushdownCache.invalidateAll();
      String evictedStaleCompiled =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic",
              aliceSubject,
              () -> {
                SubjectCache.getPolicies("alice");
                SubjectCache.invalidateUser("alice");
                return "evicted-stale-A-" + loads.incrementAndGet();
              });
      String postEvictCompiled =
          PolicyPushdownCache.getForSql(
              "sql:table:ViewBasic", aliceSubject, () -> "post-evict-" + loads.incrementAndGet());
      assertNotEquals(
          evictedStaleCompiled,
          postEvictCompiled,
          "Cold-cache plan evicted before loader returns must not be cached as unversioned");

      // Scenario 4d: Cold TeamPolicySnapshot variant — snapshot starts absent, loader populates
      // snapshot X, and a concurrent reload installs snapshot Y before loader finishes.
      TeamPolicySnapshot.resetForTest(clockNanos::get);
      SubjectCache.getPolicies("alice");
      PolicyPushdownCache.invalidateAll();
      String coldTeamStale =
          PolicyPushdownCache.get(
              "opensearch:test",
              aliceSubject,
              () -> {
                TeamPolicySnapshot.seedForTest(List.of());
                TeamPolicySnapshot.seedForTest(List.of());
                return "cold-team-stale-" + loads.incrementAndGet();
              });
      String coldTeamFresh =
          PolicyPushdownCache.get(
              "opensearch:test", aliceSubject, () -> "cold-team-fresh-" + loads.incrementAndGet());
      assertNotEquals(
          coldTeamStale,
          coldTeamFresh,
          "Plan compiled when TeamPolicySnapshot started cold must not be cached under a newer snapshot revision");
      assertEquals(
          coldTeamFresh,
          PolicyPushdownCache.get(
              "opensearch:test", aliceSubject, () -> "unexpected-" + loads.incrementAndGet()));
    }
  }

  @Test
  void renamingDomainWithSameIdInvalidatesCachedSqlAndSearchPlans() {
    UUID domainId = UUID.randomUUID();
    User beforeRename =
        new User()
            .withId(CALLER_ID)
            .withName("alice")
            .withDomains(
                List.of(
                    new EntityReference()
                        .withId(domainId)
                        .withType(Entity.DOMAIN)
                        .withName("Finance")
                        .withFullyQualifiedName("Finance")));
    User afterRename =
        new User()
            .withId(CALLER_ID)
            .withName("alice")
            .withDomains(
                List.of(
                    new EntityReference()
                        .withId(domainId)
                        .withType(Entity.DOMAIN)
                        .withName("Treasury")
                        .withFullyQualifiedName("Treasury")));
    SubjectContext beforeSubject = mock(SubjectContext.class);
    when(beforeSubject.user()).thenReturn(beforeRename);
    SubjectContext afterSubject = mock(SubjectContext.class);
    when(afterSubject.user()).thenReturn(afterRename);

    AtomicInteger loads = new AtomicInteger();
    String sqlBefore =
        PolicyPushdownCache.getForSql(
            "sql:table:ViewBasic", beforeSubject, () -> "sql-" + loads.incrementAndGet());
    String sqlAfter =
        PolicyPushdownCache.getForSql(
            "sql:table:ViewBasic", afterSubject, () -> "sql-" + loads.incrementAndGet());
    assertNotEquals(
        sqlBefore, sqlAfter, "Renaming a domain with the same UUID must miss SQL pushdown cache");

    String searchBefore =
        PolicyPushdownCache.get(
            "opensearch:test", beforeSubject, () -> "os-" + loads.incrementAndGet());
    String searchAfter =
        PolicyPushdownCache.get(
            "opensearch:test", afterSubject, () -> "os-" + loads.incrementAndGet());
    assertNotEquals(
        searchBefore,
        searchAfter,
        "Renaming a domain with the same UUID must miss Search pushdown cache");
  }

  @Test
  void organizationAndTruncatedOwningTeamDeniesRemainSoundAcrossAllEntities() throws Exception {
    TeamTree tree = teamTree(MemberState.COMPLETE);
    List<PolicyRules> allowAll =
        List.of(new PolicyRules(Entity.TEAM, "Department", List.of(allow(null))));
    // Organization owning-team deny (allTeams=true): denies every team-owned entity, keeps
    // unowned & user-owned entities (and User docs) exactly
    verifyPolicy(
        "OrgOwningTeamDeny",
        allowAll,
        List.of(new TeamDenies(ORG_TEAM_ID, Entity.ORGANIZATION_NAME, List.of(deny(null)))),
        tree,
        e -> e.teamOwnerIds().isEmpty());
    // Truncated owning-team deny: LOWER_BOUND denies all team-owned entities
    // (fails closed without collapsing to match_none) while UPPER_BOUND keeps all entities
    verifyPolicy(
        "TruncatedOwningTeamDeny",
        allowAll,
        List.of(new TeamDenies(HUGE_TEAM_ID, "HugeTeam", List.of(deny(null)))),
        tree,
        e -> !e.teamOwnerIds().contains(RISK_TEAM_ID));
  }

  private void verifyPolicy(
      String label,
      List<PolicyRules> policies,
      List<TeamDenies> owningDenies,
      TeamTree tree,
      Predicate<TestEntity> oracle)
      throws Exception {
    Caller caller = caller(policies);
    RowFilter compiled =
        new RowFilterCompiler(caller, tree, owningDenies)
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));

    RowPredicate predicate =
        switch (compiled) {
          case RowFilter.AllRows ignored -> RowPredicate.TRUE;
          case RowFilter.NoRows ignored -> RowPredicate.FALSE;
          case RowFilter.Where where -> where.predicate();
        };

    FusekiPolicyAstRenderer fuseki = new FusekiPolicyAstRenderer();
    PushdownPlan<String> fusekiLower = fuseki.render(predicate, Bound.LOWER_BOUND);
    PushdownPlan<String> fusekiUpper = fuseki.render(predicate, Bound.UPPER_BOUND);
    JsonNode fusekiLowerAst = MAPPER.readTree(fusekiLower.query());
    JsonNode fusekiUpperAst = MAPPER.readTree(fusekiUpper.query());
    PushdownPlan<String> byIdLower =
        FusekiPolicyAstRenderer.withOwnerInTeam().render(predicate, Bound.LOWER_BOUND);
    JsonNode byIdLowerAst = MAPPER.readTree(byIdLower.query());
    if (byIdLower.query().contains("\"OWNER_IN_TEAM\"")) {
      leafPlans++;
    }

    SearchPolicyPushdown search = new SearchPolicyPushdown(new OpenSearchQueryBuilderFactory());
    PushdownPlan<OMQueryBuilder> searchLower = search.render(predicate, Bound.LOWER_BOUND);
    PushdownPlan<OMQueryBuilder> searchUpper = search.render(predicate, Bound.UPPER_BOUND);
    JsonNode searchLowerAst =
        MAPPER.readTree(((OpenSearchQueryBuilder) searchLower.query()).build().toJsonString());
    JsonNode searchUpperAst =
        MAPPER.readTree(((OpenSearchQueryBuilder) searchUpper.query()).build().toJsonString());

    for (TestEntity entity : UNIVERSE) {
      boolean expected = oracle.test(entity);
      boolean fLower = evalFuseki(fusekiLowerAst, entity);
      boolean fUpper = evalFuseki(fusekiUpperAst, entity);
      boolean sLower = evalSearch(searchLowerAst, entity);
      boolean sUpper = evalSearch(searchUpperAst, entity);

      if (fLower) {
        assertTrue(expected, "Fuseki LOWER_BOUND leaked " + entity.name() + " under " + label);
      }
      if (sLower) {
        assertTrue(expected, "Search LOWER_BOUND leaked " + entity.name() + " under " + label);
      }
      if (expected) {
        assertTrue(fUpper, "Fuseki UPPER_BOUND dropped " + entity.name() + " under " + label);
        assertTrue(sUpper, "Search UPPER_BOUND dropped " + entity.name() + " under " + label);
      }
      if (fusekiLower.exact()) {
        assertEquals(
            expected, fLower, "Exact Fuseki mismatch on " + entity.name() + " under " + label);
      }
      for (GraphMembers graph : GraphMembers.values()) {
        if (evalFuseki(byIdLowerAst, entity, false, graph)) {
          assertTrue(
              expected,
              "Fuseki v2 LOWER_BOUND leaked " + entity.name() + " under " + label + " " + graph);
        }
      }
      if (byIdLower.exact()) {
        assertEquals(
            expected,
            evalFuseki(byIdLowerAst, entity, false, GraphMembers.STALE),
            "Exact Fuseki v2 mismatch on " + entity.name() + " under " + label);
      }
      if (searchLower.exact()) {
        assertEquals(
            expected, sLower, "Exact Search mismatch on " + entity.name() + " under " + label);
      }
    }
  }

  private static List<NamedCondition> atomicConditions() {
    return List.of(
        new NamedCondition(
            "isOwner()", e -> e.ownerIds().contains(CALLER_ID) || e.ownerIds().contains(GROUP_ID)),
        new NamedCondition(
            "!isOwner",
            e -> !(e.ownerIds().contains(CALLER_ID) || e.ownerIds().contains(GROUP_ID))),
        new NamedCondition("noOwner", e -> e.ownerIds().isEmpty()),
        new NamedCondition(
            "hasDomain()",
            e ->
                e.domainFqns().isEmpty()
                    || e.domainFqns().stream()
                        .anyMatch(d -> d.equals("Finance") || d.startsWith("Finance."))),
        new NamedCondition("noDomain()", e -> e.domainFqns().isEmpty()),
        new NamedCondition("matchAnyDomain('Finance')", e -> e.domainFqns().contains("Finance")),
        new NamedCondition(
            "matchAnyDomain({'Finance', 'Sales'})",
            e -> e.domainFqns().contains("Finance") || e.domainFqns().contains("Sales")),
        new NamedCondition("matchAnyTag('PII.Sensitive')", e -> e.tags().contains("PII.Sensitive")),
        new NamedCondition(
            "matchAllTags('PII.Sensitive', 'Tier.Tier1')",
            e -> e.tags().contains("PII.Sensitive") && e.tags().contains("Tier.Tier1")),
        new NamedCondition(
            "matchTeam()",
            e ->
                e.ownerIds().stream()
                    .anyMatch(id -> DEPT_TEAMS.contains(id) || DEPT_MEMBERS.contains(id))),
        new NamedCondition("isAdminUser()", e -> Entity.USER.equals(e.entityType()) && e.isAdmin()),
        new NamedCondition("isBotUser()", e -> Entity.USER.equals(e.entityType()) && e.isBot()),
        new NamedCondition(
            "isOwner() == true",
            e -> e.ownerIds().contains(CALLER_ID) || e.ownerIds().contains(GROUP_ID)),
        new NamedCondition(
            "isOwner() != false",
            e -> e.ownerIds().contains(CALLER_ID) || e.ownerIds().contains(GROUP_ID)),
        new NamedCondition(
            "isOwner() ? hasDomain() : noOwner()",
            e ->
                (e.ownerIds().contains(CALLER_ID) || e.ownerIds().contains(GROUP_ID))
                    ? (e.domainFqns().isEmpty()
                        || e.domainFqns().stream()
                            .anyMatch(d -> d.equals("Finance") || d.startsWith("Finance.")))
                    : e.ownerIds().isEmpty()),
        new NamedCondition(
            "isOwner() ?: noOwner()",
            e -> e.ownerIds().contains(CALLER_ID) || e.ownerIds().contains(GROUP_ID)),
        new NamedCondition("matchAnySource('dbt')", TestEntity::matchesUnknownSource));
  }

  private static List<NamedCondition> compoundConditions(List<NamedCondition> atoms) {
    List<NamedCondition> out = new ArrayList<>();
    // Focus on high-interaction pairs: isOwner, matchTeam, hasDomain, matchAnyTag, isBotUser,
    // unknown
    List<NamedCondition> key =
        List.of(
            atoms.get(0), atoms.get(3), atoms.get(7), atoms.get(9), atoms.get(11), atoms.get(16));
    for (int i = 0; i < key.size(); i++) {
      for (int j = i + 1; j < key.size(); j++) {
        NamedCondition a = key.get(i);
        NamedCondition b = key.get(j);
        out.add(
            new NamedCondition(
                a.spel() + " && " + b.spel(), e -> a.oracle().test(e) && b.oracle().test(e)));
        out.add(
            new NamedCondition(
                a.spel() + " || " + b.spel(), e -> a.oracle().test(e) || b.oracle().test(e)));
        out.add(
            new NamedCondition(
                "!(" + a.spel() + " && " + b.spel() + ")",
                e -> !(a.oracle().test(e) && b.oracle().test(e))));
        out.add(
            new NamedCondition(
                a.spel() + " == " + b.spel(), e -> a.oracle().test(e) == b.oracle().test(e)));
      }
    }
    return out;
  }

  private static boolean evalFuseki(JsonNode node, TestEntity entity) {
    return evalFuseki(node, entity, false, GraphMembers.MATCHING);
  }

  /** {@code negated} is true under an odd number of NOTs, which Fuseki counts for the leaf. */
  private static boolean evalFuseki(
      JsonNode node, TestEntity entity, boolean negated, GraphMembers graph) {
    String op = node.get("op").asText();
    return switch (op) {
      case "TRUE" -> true;
      case "FALSE" -> false;
      case "NOT" -> !evalFuseki(node.get("child"), entity, !negated, graph);
      case "AND" -> allChildren(
          node.get("children"), child -> evalFuseki(child, entity, negated, graph));
      case "OR" -> anyChild(
          node.get("children"), child -> evalFuseki(child, entity, negated, graph));
      case "ATTR" -> evalFusekiAttr(
          node.get("family").asText(), node.get("value").asText(), entity);
      case "OWNER_IN_TEAM" -> evalOwnerInTeam(node, entity, negated, graph);
      default -> throw new IllegalStateException("Unexpected Fuseki op: " + op);
    };
  }

  /**
   * Fuseki's {@code AuthIndex}: the graph's members count only when they digest to the members
   * OpenMetadata sent; otherwise the teams' own rows, or under a NOT every owned row.
   */
  private static boolean evalOwnerInTeam(
      JsonNode leaf, TestEntity entity, boolean negated, GraphMembers graph) {
    Set<UUID> teams = new HashSet<>();
    leaf.get("teams").forEach(team -> teams.add(UUID.fromString(team.asText())));
    boolean matches = MembershipDigest.of(graph.members).equals(leaf.get("members").asText());
    boolean result;
    if (matches) {
      Set<UUID> owners = new HashSet<>(teams);
      owners.addAll(graph.members);
      result = entity.ownerIds().stream().anyMatch(owners::contains);
    } else if (negated) {
      result = !entity.ownerIds().isEmpty();
    } else {
      result = entity.ownerIds().stream().anyMatch(teams::contains);
    }
    return result;
  }

  /** The members OpenMetadata read from its database, as the team tree reports them. */
  private enum MemberState {
    COMPLETE,
    DIGEST_ONLY,
    UNEXPANDED
  }

  /** Fuseki's graph members of the team: in step with the database, or still holding a leaver. */
  private enum GraphMembers {
    MATCHING(DEPT_MEMBERS),
    STALE(Set.of(CALLER_ID, COLLEAGUE_ID, REGULAR_USER_ID));

    private final Set<UUID> members;

    GraphMembers(Set<UUID> members) {
      this.members = members;
    }
  }

  private static boolean evalFusekiAttr(String family, String value, TestEntity entity) {
    return switch (family) {
      case "owner" -> entity.ownerIds().contains(UUID.fromString(value));
      case "ownerType" -> Entity.TEAM.equals(value) && !entity.teamOwnerIds().isEmpty();
      case "noOwner" -> entity.ownerIds().isEmpty();
      case "domainTree" -> entity.domainFqns().stream()
          .anyMatch(d -> d.equals(value) || d.startsWith(value + "."));
      case "domain" -> entity.domainFqns().contains(value);
      case "noDomain" -> entity.domainFqns().isEmpty();
      case "tag" -> entity.tags().contains(value);
      case "type" -> entity.entityType().equals(value);
      case "isAdmin" -> entity.isAdmin();
      case "isBot" -> entity.isBot();
      default -> false;
    };
  }

  private static boolean evalSearch(JsonNode node, TestEntity entity) {
    String kind = node.fieldNames().next();
    return switch (kind) {
      case "match_all" -> true;
      case "match_none" -> false;
      case "bool" -> evalSearchBool(node.get("bool"), entity);
      case "nested" -> evalSearch(node.get("nested").get("query"), entity);
      case "term" -> evalSearchTerm(node.get("term"), entity);
      case "terms" -> evalSearchTerms(node.get("terms"), entity);
      case "prefix" -> evalSearchPrefix(node.get("prefix"), entity);
      case "exists" -> evalSearchExists(node.get("exists").get("field").asText(), entity);
      default -> throw new IllegalStateException("Unexpected Search DSL node: " + node);
    };
  }

  private static boolean evalSearchBool(JsonNode bool, TestEntity entity) {
    boolean matched = true;
    if (bool.has("must")) {
      matched = allChildren(bool.get("must"), child -> evalSearch(child, entity));
    }
    if (matched && bool.has("must_not")) {
      matched = !anyChild(bool.get("must_not"), child -> evalSearch(child, entity));
    }
    if (matched && bool.has("should")) {
      matched = anyChild(bool.get("should"), child -> evalSearch(child, entity));
    }
    return matched;
  }

  private static boolean evalSearchTerm(JsonNode term, TestEntity entity) {
    String field = term.fieldNames().next();
    JsonNode valueNode = term.get(field).get("value");
    return matchesFieldValue(field, valueNode, entity);
  }

  private static boolean evalSearchTerms(JsonNode terms, TestEntity entity) {
    String field = terms.fieldNames().next();
    return anyChild(terms.get(field), val -> matchesFieldValue(field, val, entity));
  }

  private static boolean evalSearchPrefix(JsonNode prefix, TestEntity entity) {
    String field = prefix.fieldNames().next();
    String value = prefix.get(field).get("value").asText();
    return "domains.fullyQualifiedName".equals(field)
        && entity.domainFqns().stream().anyMatch(d -> d.startsWith(value));
  }

  private static boolean evalSearchExists(String field, TestEntity entity) {
    // user_index_mapping.json has no mapped owners field, so nested("owners", ...) is false on
    // User documents (ignore_unmapped=true).
    return switch (field) {
      case "owners.id" -> !Entity.USER.equals(entity.entityType()) && !entity.ownerIds().isEmpty();
      case "domains.id" -> !entity.domainIds().isEmpty();
      default -> false;
    };
  }

  private static boolean matchesFieldValue(String field, JsonNode valueNode, TestEntity entity) {
    return switch (field) {
      case "owners.id" -> !Entity.USER.equals(entity.entityType())
          && entity.ownerIds().contains(UUID.fromString(valueNode.asText()));
      case "owners.type" -> !Entity.USER.equals(entity.entityType())
          && Entity.TEAM.equals(valueNode.asText())
          && !entity.teamOwnerIds().isEmpty();
      case "domains.id" -> entity.domainIds().contains(UUID.fromString(valueNode.asText()));
      case "domains.fullyQualifiedName" -> entity.domainFqns().contains(valueNode.asText());
      case "tags.tagFQN", "tier.tagFQN", "policyTags" -> entity.tags().contains(valueNode.asText());
      case "entityType" -> entity.entityType().equals(valueNode.asText());
      case "isAdmin" -> entity.isAdmin() == valueNode.asBoolean();
      case "isBot" -> entity.isBot() == valueNode.asBoolean();
      case "id.keyword" -> entity.id().toString().equals(valueNode.asText());
      case "fullyQualifiedName" -> false;
      default -> false;
    };
  }

  private static boolean allChildren(JsonNode array, Predicate<JsonNode> check) {
    boolean result = true;
    for (JsonNode child : array) {
      if (!check.test(child)) {
        result = false;
        break;
      }
    }
    return result;
  }

  private static boolean anyChild(JsonNode array, Predicate<JsonNode> check) {
    boolean result = false;
    for (JsonNode child : array) {
      if (check.test(child)) {
        result = true;
        break;
      }
    }
    return result;
  }

  private static CompiledRule allow(String condition) {
    return new CompiledRule(
        new Rule()
            .withName("allow")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition(condition));
  }

  private static CompiledRule deny(String condition) {
    return new CompiledRule(
        new Rule()
            .withName("deny")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition(condition));
  }

  private static TeamTree teamTree(MemberState completeMembers) {
    return new TeamTree() {
      @Override
      public TeamSubtree subtreeOf(String teamName) {
        return "Department".equals(teamName)
            ? new TeamSubtree(DEPT_TEAMS, true)
            : new TeamSubtree(Set.of(), true);
      }

      @Override
      public TeamSubtree subtreeOf(UUID teamId) {
        TeamSubtree result;
        if (ORG_TEAM_ID.equals(teamId)) {
          result = TeamSubtree.ofAllTeams();
        } else if (HUGE_TEAM_ID.equals(teamId)) {
          result = TeamSubtree.tooLarge();
        } else if (RISK_TEAM_ID.equals(teamId)) {
          result = new TeamSubtree(Set.of(RISK_TEAM_ID), true);
        } else {
          result = new TeamSubtree(Set.of(teamId), true);
        }
        return result;
      }

      @Override
      public TeamMembers membersOf(Set<UUID> teamIds) {
        return switch (completeMembers) {
          case COMPLETE -> new TeamMembers(DEPT_MEMBERS, true);
          case DIGEST_ONLY -> TeamMembers.digestOnly(DEPT_MEMBERS);
          case UNEXPANDED -> TeamMembers.unexpanded();
        };
      }
    };
  }

  private static Caller caller(List<PolicyRules> policies) {
    return new Caller() {
      @Override
      public UUID userId() {
        return CALLER_ID;
      }

      @Override
      public boolean isAdmin() {
        return false;
      }

      @Override
      public Set<UUID> selfAndDirectTeams() {
        return Set.of(CALLER_ID, GROUP_ID);
      }

      @Override
      public Set<String> domainFqns() {
        return Set.of("Finance");
      }

      @Override
      public Set<UUID> domainIds() {
        return Set.of(FINANCE_DOMAIN_ID);
      }

      @Override
      public boolean isUnderTeam(String teamName) {
        return "Department".equals(teamName);
      }

      @Override
      public boolean hasAnyRole(String roleName) {
        return false;
      }

      @Override
      public String impersonatedBy() {
        return null;
      }

      @Override
      public Set<UUID> visitedTeams() {
        return Set.of(GROUP_ID, DEPT_ID);
      }

      @Override
      public List<PolicyRules> policies() {
        return policies;
      }
    };
  }
}
