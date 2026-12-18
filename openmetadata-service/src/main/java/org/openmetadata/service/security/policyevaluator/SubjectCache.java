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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.NON_DELETED;

import com.google.common.base.Ticker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheInvalidationPubSub;
import org.openmetadata.service.cache.Invalidatable;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Cache for user policies to improve authorization performance. Caches the compiled policies for
 * each user including policies from direct roles and team hierarchy.
 */
@Slf4j
public class SubjectCache {
  private static final String USER_FIELDS = "roles,teams,isAdmin,profile,domains";
  private static final String USER_CONTEXT_FIELDS =
      "roles,teams,isAdmin,profile,domains,personas,defaultPersona,defaultDomain";

  /** Snapshot of one cached policy entry's load revision and expiry timestamp (nanos on the cache ticker). */
  public record PolicyStamp(long revision, long expiresAtNanos) {
    public static final PolicyStamp NONE = new PolicyStamp(-1L, Long.MAX_VALUE);
  }

  private static final AtomicLong POLICY_LOAD_REVISION = new AtomicLong();

  // Open only inside withOwnerTeamPoliciesShared. An entry is an owning team plus the teams already
  // walked before it, so a team can take more than one; an evicted entry is simply loaded again.
  private static final int MAX_SHARED_OWNER_TEAMS = 1_000;
  private static final ThreadLocal<Map<OwnerTeamKey, OwnerTeamPolicies>> SHARED_OWNER_TEAMS =
      new ThreadLocal<>();

  static class UserPoliciesContext {
    final List<PolicyContext> policies;
    final List<UUID> teamsVisited;
    final TeamHierarchySummary hierarchy;
    final long revision;
    final long expiresAtNanos;

    UserPoliciesContext(
        List<PolicyContext> policies, List<UUID> teamsVisited, TeamHierarchySummary hierarchy) {
      this.policies = policies;
      this.teamsVisited = teamsVisited;
      this.hierarchy = hierarchy;
      this.revision = POLICY_LOAD_REVISION.incrementAndGet();
      this.expiresAtNanos = policiesTicker.read() + POLICIES_TTL.toNanos();
    }
  }

  /**
   * The answers {@code inAnyTeam()}, {@code matchTeam()} and {@code hasAnyRole()} need, flattened
   * out of the team hierarchy the policy loader already walked. Those are rule conditions, so they
   * are evaluated once per rule per entity; resolving the hierarchy on each call is what made a
   * listing request for a member of many teams issue thousands of queries (#19778).
   */
  record TeamHierarchySummary(Set<UUID> teamIds, Set<String> teamNames, Set<String> roleNames) {

    static TeamHierarchySummary of(List<EntityReference> teams) {
      return of(teams, TeamHierarchyResolver.closure(teams));
    }

    static TeamHierarchySummary of(
        List<EntityReference> teams, Map<UUID, TeamHierarchyResolver.TeamNode> hierarchy) {
      Set<String> teamNames = new HashSet<>();
      Set<String> roleNames = new HashSet<>();
      for (TeamHierarchyResolver.TeamNode node : hierarchy.values()) {
        teamNames.add(node.name());
        node.defaultRoles().forEach(role -> roleNames.add(role.getName()));
      }
      return new TeamHierarchySummary(teamIdsOf(teams), teamNames, roleNames);
    }

    /**
     * Whether this summary was built for exactly {@code teams}. A {@link SubjectContext} can be
     * constructed around a {@code User} that did not come from this cache, and answering such a
     * caller from the cached hierarchy would silently authorize against the wrong memberships.
     */
    boolean covers(List<EntityReference> teams) {
      return teamIds.equals(teamIdsOf(teams));
    }

    private static Set<UUID> teamIdsOf(List<EntityReference> teams) {
      Set<UUID> ids = new HashSet<>();
      for (EntityReference team : listOrEmpty(teams)) {
        if (team != null && team.getId() != null) {
          ids.add(team.getId());
        }
      }
      return ids;
    }
  }

  private static final int DEFAULT_MAX_ENTRIES = 10000;
  public static final Duration POLICIES_TTL = Duration.ofMinutes(2);
  private static final Duration USER_CONTEXT_TTL = Duration.ofMinutes(15);

  // Bumped whenever the compiled policy caches are dropped wholesale, which is what a policy-rule
  // or
  // role-policy change does. Downstream caches keyed only by user/role/team ids — the search RBAC
  // query cache — add this so a rule edit that leaves those ids unchanged still invalidates them.
  private static final AtomicLong POLICY_GENERATION = new AtomicLong();
  private static final AtomicLong TEAM_MEMBERSHIP_GENERATION = new AtomicLong();

  public static long policyGeneration() {
    return POLICY_GENERATION.get();
  }

  public static long membershipGeneration() {
    return TEAM_MEMBERSHIP_GENERATION.get();
  }

  private static volatile Ticker policiesTicker = Ticker.systemTicker();
  private static volatile RevocableLoadingCache<UserPoliciesContext> userPoliciesCache =
      newPoliciesCache(DEFAULT_MAX_ENTRIES, policiesTicker);

  private static final RevocableLoadingCache<User> USER_CONTEXT_CACHE =
      new RevocableLoadingCache<>(
          DEFAULT_MAX_ENTRIES,
          USER_CONTEXT_TTL,
          Ticker.systemTicker(),
          SubjectCache::loadUserContextFresh);

  private static RevocableLoadingCache<UserPoliciesContext> newPoliciesCache(
      int maxEntries, Ticker ticker) {
    return new RevocableLoadingCache<>(
        maxEntries, POLICIES_TTL, ticker, SubjectCache::loadPoliciesFresh);
  }

  /**
   * Returns the load revision and expiry deadline of the caller's currently cached policy entry
   * without triggering a DB load, or {@link PolicyStamp#NONE} when absent or expired.
   */
  public static PolicyStamp cachedPolicyStamp(String userName) {
    PolicyStamp stamp = PolicyStamp.NONE;
    if (userName != null) {
      UserPoliciesContext cached = userPoliciesCache.getIfPresent(userName);
      if (cached != null) {
        stamp = new PolicyStamp(cached.revision, cached.expiresAtNanos);
      }
    }
    return stamp;
  }

  /**
   * Monotonic invalidation counter for {@code userName}'s policy shard, bumped on every per-user or
   * global policy cache invalidation.
   */
  public static long userPolicyShardGeneration(String userName) {
    return userName == null ? 0L : userPoliciesCache.shardGeneration(userName);
  }

  /** Monotonic counter incremented every time any user's policy context is loaded. */
  public static long policyLoadRevision() {
    return POLICY_LOAD_REVISION.get();
  }

  /** Replaces the policies cache clock for deterministic expiry tests. */
  public static void setPoliciesClockForTest(LongSupplier nanoClock) {
    Ticker customTicker =
        new Ticker() {
          @Override
          public long read() {
            return nanoClock.getAsLong();
          }
        };
    policiesTicker = customTicker;
    userPoliciesCache = newPoliciesCache(DEFAULT_MAX_ENTRIES, customTicker);
  }

  /** Restores the system ticker on the policies cache after deterministic expiry tests. */
  public static void resetPoliciesClockForTest() {
    policiesTicker = Ticker.systemTicker();
    userPoliciesCache = newPoliciesCache(DEFAULT_MAX_ENTRIES, policiesTicker);
  }

  private static final Invalidatable INVALIDATOR =
      (type, id, fqn) -> {
        if (Entity.TEAM.equals(type) || Entity.ROLE.equals(type) || Entity.POLICY.equals(type)) {
          invalidateAll();
        } else if (Entity.PERSONA.equals(type)
            || CacheInvalidationPubSub.TYPE_USER_CONTEXTS.equals(type)) {
          invalidateAllUserContexts();
        } else if (CacheInvalidationPubSub.TYPE_TEAM_MEMBERSHIP.equals(type)) {
          invalidateTeamMembership();
        } else if (Entity.USER.equals(type) && fqn != null) {
          invalidateUserByFqn(fqn);
        }
      };

  private SubjectCache() {}

  /**
   * Rebuild auth caches with configured max entries. TTLs are kept at their original values
   * (2 min for policies, 15 min for user context) because they serve different freshness needs.
   */
  public static void initCaches(int maxEntries) {
    userPoliciesCache.resize(maxEntries);
    USER_CONTEXT_CACHE.resize(maxEntries);
    LOG.info("Auth caches initialized: maxEntries={}", maxEntries);
  }

  public static List<PolicyContext> getPolicies(String userName) {
    try {
      return userPoliciesCache.get(userName).policies;
    } catch (Exception e) {
      LOG.warn("Failed to load policies from cache for user {}", userName, e);
      return loadPoliciesFresh(userName).policies;
    }
  }

  /** Names of every team the user belongs to or sits under, including the teams themselves. */
  public static Set<String> getTeamNamesInHierarchy(String userName, List<EntityReference> teams) {
    return hierarchyFor(userName, teams).teamNames();
  }

  /** Names of the default roles the user inherits from the team hierarchy. */
  public static Set<String> getInheritedRoleNames(String userName, List<EntityReference> teams) {
    return hierarchyFor(userName, teams).roleNames();
  }

  private static TeamHierarchySummary hierarchyFor(String userName, List<EntityReference> teams) {
    try {
      TeamHierarchySummary cached = userPoliciesCache.get(userName).hierarchy;
      if (cached.covers(teams)) {
        return cached;
      }
    } catch (Exception e) {
      LOG.warn("Failed to load the team hierarchy from cache for user {}", userName, e);
    }
    return TeamHierarchySummary.of(teams);
  }

  public static List<UUID> getVisitedTeams(String userName) {
    try {
      return new ArrayList<>(userPoliciesCache.get(userName).teamsVisited);
    } catch (Exception e) {
      LOG.warn("Failed to load visited teams from cache for user {}", userName, e);
      return new ArrayList<>();
    }
  }

  public static void invalidateUser(String userName) {
    LOG.debug("Invalidating policy cache for user: {}", userName);
    userPoliciesCache.invalidateUser(userName);
    USER_CONTEXT_CACHE.invalidateUser(userName);
  }

  /**
   * Bumps the team-membership generation so caches holding expanded team member sets (such as
   * {@code PolicyPushdownCache} and {@code TeamPolicySnapshot}) recompute on membership or user
   * liveness changes without thrashing on logins or profile updates.
   */
  public static void invalidateTeamMembership() {
    TEAM_MEMBERSHIP_GENERATION.incrementAndGet();
  }

  /** Announces a team-membership change to peer pods via Redis pub/sub when configured. */
  public static void publishTeamMembershipInvalidation() {
    try {
      CacheInvalidationPubSub pubSub = CacheBundle.getCacheInvalidationPubSub();
      if (pubSub != null) {
        pubSub.publish(CacheInvalidationPubSub.TYPE_TEAM_MEMBERSHIP, null, null, "update");
      }
    } catch (RuntimeException failure) {
      LOG.warn("Team membership invalidation was not announced to peer servers", failure);
    }
  }

  public static void invalidateUserContext(String userName) {
    LOG.debug("Invalidating user context cache for user: {}", userName);
    USER_CONTEXT_CACHE.invalidateUser(userName);
  }

  public static void invalidateUserContexts(List<EntityReference> users) {
    Set<String> userNames = new HashSet<>();
    for (EntityReference user : listOrEmpty(users)) {
      if (user == null || nullOrEmpty(user.getName())) {
        invalidateAllUserContexts();
        return;
      }
      userNames.add(user.getName());
    }
    userNames.forEach(SubjectCache::invalidateUserContext);
  }

  /** Drops every user context on this pod and, through Redis pub/sub, on its peers. */
  public static void invalidateAllUserContextsEverywhere() {
    invalidateAllUserContexts();
    CacheInvalidationPubSub pubsub = CacheBundle.getCacheInvalidationPubSub();
    if (pubsub != null) {
      pubsub.publish(CacheInvalidationPubSub.TYPE_USER_CONTEXTS, null, null, "invalidate");
    }
  }

  public static void invalidateAllUserContexts() {
    LOG.info("Invalidating all user context caches");
    USER_CONTEXT_CACHE.invalidateAll();
  }

  /**
   * The {@link Invalidatable} to register with {@code CacheBundle} so persona assignments converge
   * across pods. The repositories invalidate only the JVM that served the write, so without this a
   * peer keeps a {@code User} carrying the old persona list for up to the 15-minute TTL and
   * {@code SubjectContext.getActivePersona()} discards the requested persona as "not assigned" —
   * which reads to the user as a persona switch that intermittently doesn't take.
   *
   * <p>A persona or team write drops every user context because the affected set isn't derivable
   * from the message: assignments change through the persona, the user's {@code defaultPersona},
   * and a team's default (which reaches users as {@code inheritedPersonas}, via membership or the
   * parent hierarchy) alike. Both are rare admin actions, so the blunt drop is the cheaper trade.
   * A context {@code refresh} is published under {@code TYPE_PERSONA_CONTEXT} and so does not land
   * here.
   *
   * <p>A team, role or policy write drops the policy cache too, not just the user contexts. That
   * cache carries the team names and inherited role names {@code hasAnyRole()} and
   * {@code inAnyTeam()} answer from, and both used to be read from the database on every
   * evaluation; if only the writing pod dropped it, a peer would keep granting access through a
   * role that was removed from a team, or through a parent that was reparented away, until the
   * entry expired. These are rare administrative writes, so dropping every entry is the cheaper
   * trade against deriving the affected users from the message.
   */
  public static Invalidatable invalidator() {
    return INVALIDATOR;
  }

  /**
   * A user's FQN is the lower-cased quoted name while the cache is keyed by the principal name as
   * the request presented it, so match case-insensitively rather than dropping a key that may not
   * exist in that exact form.
   *
   * <p>{@code SecurityUtil.getUserName} only splits the principal on {@code [/@]} and does not
   * case-fold, so an IdP emitting {@code John.Doe@corp.com} keys this cache under {@code John.Doe}
   * while the FQN is {@code john.doe}. Keys also arrive from {@code createdBy}/{@code updatedBy}
   * strings. The cache shards by the lower-cased key, so every spelling of the name is dropped
   * together, and this only runs on user writes — logins and profile edits; per-request activity
   * tracking updates the row through a raw {@code JSON_SET} that publishes nothing.
   */
  private static void invalidateUserByFqn(String fqn) {
    try {
      String userName = FullyQualifiedName.unquoteName(fqn);
      USER_CONTEXT_CACHE.invalidateUser(userName);
      // The policy entry holds this user's roles and their resolved team hierarchy, so a
      // membership or role change on a peer has to drop it too.
      userPoliciesCache.invalidateUser(userName);
    } catch (Exception e) {
      LOG.debug("Could not invalidate caches for user fqn {}", fqn, e);
    }
  }

  public static void invalidateAll() {
    LOG.info("Invalidating all user policy caches");
    // The policy caches are derived from the team graph, so they have to be dropped together. The
    // graph goes first: a load that starts once the caches are swapped must not read it stale and
    // publish the result into the new cache.
    TeamHierarchyResolver.invalidateAll();
    userPoliciesCache.invalidateAll();
    USER_CONTEXT_CACHE.invalidateAll();
    // Bump last: a concurrent read that sees the new generation must do so only after the stale
    // policies are gone, so it recomputes from fresh state rather than re-caching the old rules.
    POLICY_GENERATION.incrementAndGet();
    TEAM_MEMBERSHIP_GENERATION.incrementAndGet();
  }

  public static User getUserContext(String userName) {
    try {
      return USER_CONTEXT_CACHE.get(userName);
    } catch (Exception e) {
      LOG.warn("Failed to load user context from cache for user {}", userName, e);
      return loadUserContextFresh(userName);
    }
  }

  public static String getCacheStats() {
    return String.format(
        "PolicyCache: %s, UserContextCache: %s",
        userPoliciesCache.stats(), USER_CONTEXT_CACHE.stats());
  }

  /**
   * Every load runs in its own fresh-read scope. The request entity cache is thread-local and
   * survives on pool threads, so a load that reuses it would read the rules cached before an edit,
   * and a retry after an invalidation would publish them into the new shared cache.
   *
   * <p>Bypass the entity L1 as well: inline transaction evictions can be refilled from pre-edit
   * rows, and a Guava load can finish publishing after post-commit eviction. A new authorization
   * generation must read the database rather than join or reuse that older entity load. See
   * ADR:2026-10-13-authorization-caches-retire-generations-after-commit.
   */
  private static UserPoliciesContext loadPoliciesFresh(String userName) {
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      return loadPoliciesForUser(userName);
    }
  }

  private static User loadUserContextFresh(String userName) {
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      LOG.debug("Loading user context from database for user: {}", userName);
      return TeamHierarchyResolver.walkingOnce(
          () -> Entity.getEntityByName(Entity.USER, userName, USER_CONTEXT_FIELDS, NON_DELETED));
    }
  }

  private static UserPoliciesContext loadPoliciesForUser(String userName) {
    LOG.debug("Loading policies for user: {}", userName);
    User user = Entity.getEntityByName(Entity.USER, userName, USER_FIELDS, NON_DELETED);
    List<EntityReference> teams = listOrEmpty(user.getTeams());
    Map<UUID, TeamHierarchyResolver.TeamNode> hierarchy = TeamHierarchyResolver.closure(teams);
    List<PolicyContext> policies = new ArrayList<>();
    List<UUID> teamsVisited = new ArrayList<>();

    // 1. User's direct roles
    for (EntityReference roleRef : listOrEmpty(user.getRoles())) {
      policies.addAll(loadRolePolicies(Entity.USER, user.getName(), roleRef));
    }

    // 2. Team policies (skip for bots)
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      for (EntityReference teamRef : teams) {
        policies.addAll(loadTeamPolicies(teamRef.getId(), hierarchy, teamsVisited, false));
      }
    }

    LOG.debug("Loaded {} policies for user: {}", policies.size(), userName);
    return new UserPoliciesContext(
        policies, teamsVisited, TeamHierarchySummary.of(teams, hierarchy));
  }

  private static List<PolicyContext> loadRolePolicies(
      String entityType, String entityName, EntityReference roleRef) {
    List<PolicyContext> policies = new ArrayList<>();
    try {
      Role role = Entity.getEntity(Entity.ROLE, roleRef.getId(), "policies", NON_DELETED);
      for (EntityReference policyRef : listOrEmpty(role.getPolicies())) {
        policies.add(loadPolicyContext(entityType, entityName, roleRef.getName(), policyRef));
      }
    } catch (Exception e) {
      LOG.warn("Failed to load role: {}", roleRef.getName(), e);
    }
    return policies;
  }

  private static List<PolicyContext> loadTeamPolicies(
      UUID teamId,
      Map<UUID, TeamHierarchyResolver.TeamNode> hierarchy,
      List<UUID> visited,
      boolean skipRoles) {
    List<PolicyContext> policies = new ArrayList<>();
    if (visited.contains(teamId)) {
      return policies;
    }
    visited.add(teamId);

    TeamHierarchyResolver.TeamNode team = hierarchy.get(teamId);
    if (team == null) {
      LOG.warn("Failed to load team: {}", teamId);
      return policies;
    }

    // Team's default roles
    if (!skipRoles) {
      for (EntityReference roleRef : team.defaultRoles()) {
        policies.addAll(loadRolePolicies(Entity.TEAM, team.name(), roleRef));
      }
    }

    // Direct policies on team
    for (EntityReference policyRef : team.policies()) {
      policies.add(loadPolicyContext(Entity.TEAM, team.name(), null, policyRef));
    }

    // Parent teams
    for (EntityReference parentRef : team.parents()) {
      policies.addAll(loadTeamPolicies(parentRef.getId(), hierarchy, visited, skipRoles));
    }
    return policies;
  }

  private static PolicyContext loadPolicyContext(
      String entityType, String entityName, String roleName, EntityReference policyRef) {
    Policy policy = Entity.getEntity(Entity.POLICY, policyRef.getId(), "rules", NON_DELETED);
    return new PolicyContext(
        entityType, entityName, roleName, policyRef.getName(), CompiledRule.enforcedRules(policy));
  }

  public static List<PolicyContext> getTeamPoliciesForResource(
      UUID teamId, List<UUID> teamsVisited) {
    Map<OwnerTeamKey, OwnerTeamPolicies> shared = SHARED_OWNER_TEAMS.get();
    return shared == null
        ? loadOwnerTeamPolicies(teamId, teamsVisited)
        : sharedOwnerTeamPolicies(teamId, teamsVisited, shared);
  }

  private static List<PolicyContext> sharedOwnerTeamPolicies(
      UUID teamId, List<UUID> teamsVisited, Map<OwnerTeamKey, OwnerTeamPolicies> shared) {
    OwnerTeamPolicies loaded =
        shared.computeIfAbsent(
            new OwnerTeamKey(teamId, Set.copyOf(teamsVisited)),
            key -> {
              List<UUID> walked = new ArrayList<>(teamsVisited);
              List<PolicyContext> policies = loadOwnerTeamPolicies(teamId, walked);
              return new OwnerTeamPolicies(List.copyOf(policies), List.copyOf(walked));
            });
    // The walk marks the teams it visits; replay that so a later owner skips them as before.
    teamsVisited.clear();
    teamsVisited.addAll(loaded.visited());
    return loaded.policies();
  }

  /**
   * Runs {@code work} with each owning team's policies loaded once, not once per entity it owns. For
   * a bulk check (one caller, many entities, one moment): nothing is shared past {@code work}, so a
   * policy edit reaches the next check exactly as it would without sharing.
   */
  public static <T> T withOwnerTeamPoliciesShared(Supplier<T> work) {
    boolean outermost = SHARED_OWNER_TEAMS.get() == null;
    if (outermost) {
      SHARED_OWNER_TEAMS.set(newSharedOwnerTeams());
    }
    T result;
    try {
      result = work.get();
    } finally {
      if (outermost) {
        SHARED_OWNER_TEAMS.remove();
      }
    }
    return result;
  }

  private static Map<OwnerTeamKey, OwnerTeamPolicies> newSharedOwnerTeams() {
    return new LinkedHashMap<>(16, 0.75f, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<OwnerTeamKey, OwnerTeamPolicies> eldest) {
        return size() > MAX_SHARED_OWNER_TEAMS;
      }
    };
  }

  private static List<PolicyContext> loadOwnerTeamPolicies(UUID teamId, List<UUID> teamsVisited) {
    EntityReference teamRef = new EntityReference().withId(teamId).withType(Entity.TEAM);
    return loadTeamPolicies(
        teamId, TeamHierarchyResolver.closure(List.of(teamRef)), teamsVisited, true);
  }

  // The walk depends only on the team and the teams already visited, not on who is asking.
  private record OwnerTeamKey(UUID teamId, Set<UUID> visited) {}

  private record OwnerTeamPolicies(List<PolicyContext> policies, List<UUID> visited) {}
}
