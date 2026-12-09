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
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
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
      "roles,teams,isAdmin,profile,domains,personas,defaultPersona";
  private static final String TEAM_FIELDS = "defaultRoles,policies,parents,profile,domains";

  // Open only inside withOwnerTeamPoliciesShared. An entry is an owning team plus the teams already
  // walked before it, so a team can take more than one; an evicted entry is simply loaded again.
  private static final int MAX_SHARED_OWNER_TEAMS = 1_000;
  private static final ThreadLocal<Map<OwnerTeamKey, OwnerTeamPolicies>> SHARED_OWNER_TEAMS =
      new ThreadLocal<>();

  static class UserPoliciesContext {
    final List<PolicyContext> policies;
    final List<UUID> teamsVisited;

    UserPoliciesContext(List<PolicyContext> policies, List<UUID> teamsVisited) {
      this.policies = policies;
      this.teamsVisited = teamsVisited;
    }
  }

  private static final int DEFAULT_MAX_ENTRIES = 10000;
  private static final Duration POLICIES_TTL = Duration.ofMinutes(2);
  private static final Duration USER_CONTEXT_TTL = Duration.ofMinutes(15);

  private static final RevocableLoadingCache<UserPoliciesContext> USER_POLICIES_CACHE =
      new RevocableLoadingCache<>(
          DEFAULT_MAX_ENTRIES,
          POLICIES_TTL,
          Ticker.systemTicker(),
          SubjectCache::loadPoliciesFresh);

  private static final RevocableLoadingCache<User> USER_CONTEXT_CACHE =
      new RevocableLoadingCache<>(
          DEFAULT_MAX_ENTRIES,
          USER_CONTEXT_TTL,
          Ticker.systemTicker(),
          SubjectCache::loadUserContextFresh);

  // Bumped whenever the compiled policy caches are dropped wholesale, which is what a policy-rule
  // or role-policy change does. Downstream caches keyed only by user/role/team ids — the search
  // RBAC query cache — add this so a rule edit that leaves those ids unchanged still invalidates
  // them.
  private static final AtomicLong POLICY_GENERATION = new AtomicLong();

  public static long policyGeneration() {
    return POLICY_GENERATION.get();
  }

  private static final Invalidatable INVALIDATOR =
      (type, id, fqn) -> {
        if (Entity.TEAM.equals(type) || Entity.ROLE.equals(type) || Entity.POLICY.equals(type)) {
          invalidateAll();
        } else if (Entity.PERSONA.equals(type)) {
          invalidateAllUserContexts();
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
    USER_POLICIES_CACHE.resize(maxEntries);
    USER_CONTEXT_CACHE.resize(maxEntries);
    LOG.info("Auth caches initialized: maxEntries={}", maxEntries);
  }

  public static List<PolicyContext> getPolicies(String userName) {
    try {
      return USER_POLICIES_CACHE.get(userName).policies;
    } catch (Exception e) {
      LOG.warn("Failed to load policies from cache for user {}", userName, e);
      return loadPoliciesFresh(userName).policies;
    }
  }

  public static List<UUID> getVisitedTeams(String userName) {
    try {
      return new ArrayList<>(USER_POLICIES_CACHE.get(userName).teamsVisited);
    } catch (Exception e) {
      LOG.warn("Failed to load visited teams from cache for user {}", userName, e);
      return new ArrayList<>();
    }
  }

  public static void invalidateUser(String userName) {
    LOG.debug("Invalidating policy cache for user: {}", userName);
    USER_POLICIES_CACHE.invalidateUser(userName);
    USER_CONTEXT_CACHE.invalidateUser(userName);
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
   * cache holds each user's compiled policies, resolved through their roles and team hierarchy, so
   * any of those writes can change what it grants, a policy's {@code enabled} flag included. The
   * entity write path calls this after the write commits, and the Redis pub/sub carries it to the
   * other pods. These are rare administrative writes, so dropping every entry is the cheaper trade
   * against deriving the affected users from the message.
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
      USER_POLICIES_CACHE.invalidateUser(userName);
    } catch (Exception e) {
      LOG.debug("Could not invalidate caches for user fqn {}", fqn, e);
    }
  }

  public static void invalidateAll() {
    LOG.info("Invalidating all user policy caches");
    USER_POLICIES_CACHE.invalidateAll();
    USER_CONTEXT_CACHE.invalidateAll();
    // Bump last: a concurrent read that sees the new generation must do so only after the stale
    // policies are gone, so it recomputes from fresh state rather than re-caching the old rules.
    POLICY_GENERATION.incrementAndGet();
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
        USER_POLICIES_CACHE.stats(), USER_CONTEXT_CACHE.stats());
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
      return Entity.getEntityByName(Entity.USER, userName, USER_CONTEXT_FIELDS, NON_DELETED);
    }
  }

  private static UserPoliciesContext loadPoliciesForUser(String userName) {
    LOG.debug("Loading policies for user: {}", userName);
    User user = Entity.getEntityByName(Entity.USER, userName, USER_FIELDS, NON_DELETED);
    List<PolicyContext> policies = new ArrayList<>();
    List<UUID> teamsVisited = new ArrayList<>();

    // 1. User's direct roles
    for (EntityReference roleRef : listOrEmpty(user.getRoles())) {
      policies.addAll(loadRolePolicies(Entity.USER, user.getName(), roleRef));
    }

    // 2. Team policies (skip for bots)
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      for (EntityReference teamRef : listOrEmpty(user.getTeams())) {
        policies.addAll(loadTeamPolicies(teamRef.getId(), teamsVisited, false));
      }
    }

    LOG.debug("Loaded {} policies for user: {}", policies.size(), userName);
    return new UserPoliciesContext(policies, teamsVisited);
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
      UUID teamId, List<UUID> visited, boolean skipRoles) {
    List<PolicyContext> policies = new ArrayList<>();
    if (visited.contains(teamId)) {
      return policies;
    }
    visited.add(teamId);

    try {
      Team team = Entity.getEntity(Entity.TEAM, teamId, TEAM_FIELDS, NON_DELETED);

      // Team's default roles
      if (!skipRoles) {
        for (EntityReference roleRef : listOrEmpty(team.getDefaultRoles())) {
          policies.addAll(loadRolePolicies(Entity.TEAM, team.getName(), roleRef));
        }
      }

      // Direct policies on team
      for (EntityReference policyRef : listOrEmpty(team.getPolicies())) {
        policies.add(loadPolicyContext(Entity.TEAM, team.getName(), null, policyRef));
      }

      // Parent teams
      for (EntityReference parentRef : listOrEmpty(team.getParents())) {
        policies.addAll(loadTeamPolicies(parentRef.getId(), visited, skipRoles));
      }
    } catch (Exception e) {
      LOG.warn("Failed to load team: {}", teamId, e);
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
        ? loadTeamPolicies(teamId, teamsVisited, true)
        : sharedOwnerTeamPolicies(teamId, teamsVisited, shared);
  }

  private static List<PolicyContext> sharedOwnerTeamPolicies(
      UUID teamId, List<UUID> teamsVisited, Map<OwnerTeamKey, OwnerTeamPolicies> shared) {
    OwnerTeamPolicies loaded =
        shared.computeIfAbsent(
            new OwnerTeamKey(teamId, Set.copyOf(teamsVisited)),
            key -> {
              List<UUID> walked = new ArrayList<>(teamsVisited);
              List<PolicyContext> policies = loadTeamPolicies(teamId, walked, true);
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

  // The walk depends only on the team and the teams already visited, not on who is asking.
  private record OwnerTeamKey(UUID teamId, Set<UUID> visited) {}

  private record OwnerTeamPolicies(List<PolicyContext> policies, List<UUID> visited) {}
}
