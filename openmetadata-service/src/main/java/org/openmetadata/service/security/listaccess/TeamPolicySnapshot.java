package org.openmetadata.service.security.listaccess;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * The team graph and team policies as of one policy generation: the deny rules each team's own
 * policies bring to the rows it owns, and the teams under a team. A team, role or policy change
 * starts a new generation, and the snapshot also expires with the compiled policies, so a change made
 * on another server is seen within the same bound.
 */
@Slf4j
final class TeamPolicySnapshot implements TeamTree {
  private static final int POLICY_PAGE_SIZE = 100;
  private static final int MAX_GENERATIONS = 4;
  private static final int MAX_SUBTREES = 256;
  // SQL can check live membership. Search can omit allowed hits when expansion is incomplete.
  static final int MAX_SUBTREE_TEAMS = 2_000;
  static final int MAX_SUBTREE_USERS = 2_000;
  // Fuseki checks members up to this many by digest
  // (ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id).
  static final int MAX_DIGEST_USERS = 20_000;

  private static final AtomicLong SNAPSHOT_REVISION = new AtomicLong();
  private static volatile Ticker ticker = Ticker.systemTicker();
  private static volatile Cache<Long, TeamPolicySnapshot> snapshots = buildSnapshots(ticker);

  private final List<TeamDenies> denies;
  private final long revision;
  private final long expiresAtNanos;
  private final Cache<UUID, TeamSubtree> subtrees =
      Caffeine.newBuilder().maximumSize(MAX_SUBTREES).build();
  private final Cache<MemberKey, TeamMembers> members =
      Caffeine.newBuilder().maximumSize(MAX_SUBTREES).build();

  private record MemberKey(long membershipGeneration, Set<UUID> teamIds, boolean withDigest) {}

  private TeamPolicySnapshot(List<TeamDenies> denies) {
    this.denies = List.copyOf(denies);
    this.revision = SNAPSHOT_REVISION.incrementAndGet();
    this.expiresAtNanos = ticker.read() + SubjectCache.POLICIES_TTL.toNanos();
  }

  private static Cache<Long, TeamPolicySnapshot> buildSnapshots(Ticker activeTicker) {
    return Caffeine.newBuilder()
        .maximumSize(MAX_GENERATIONS)
        .expireAfterWrite(SubjectCache.POLICIES_TTL)
        .ticker(activeTicker)
        .build();
  }

  static TeamPolicySnapshot current() {
    return snapshots.get(SubjectCache.policyGeneration(), ignored -> load());
  }

  /**
   * Returns the revision and expiry deadline of the cached snapshot for the current policy
   * generation without triggering a DB load, or {@link SubjectCache.PolicyStamp#NONE} if absent.
   */
  static SubjectCache.PolicyStamp cachedSnapshotStamp() {
    TeamPolicySnapshot cached = snapshots.getIfPresent(SubjectCache.policyGeneration());
    return cached == null
        ? SubjectCache.PolicyStamp.NONE
        : new SubjectCache.PolicyStamp(cached.revision, cached.expiresAtNanos);
  }

  /** Monotonic counter incremented every time a team policy snapshot is created. */
  static long snapshotRevision() {
    return SNAPSHOT_REVISION.get();
  }

  static void resetForTest(Ticker activeTicker) {
    ticker = activeTicker;
    snapshots = buildSnapshots(activeTicker);
  }

  static void seedForTest(List<TeamDenies> testDenies) {
    snapshots.put(SubjectCache.policyGeneration(), new TeamPolicySnapshot(testDenies));
  }

  List<TeamDenies> denies() {
    return denies;
  }

  @Override
  public TeamSubtree subtreeOf(String teamName) {
    TeamSubtree subtree = new TeamSubtree(Set.of(), true);
    if (Entity.ORGANIZATION_NAME.equals(teamName)) {
      subtree = TeamSubtree.ofAllTeams();
    } else {
      UUID teamId = liveTeamId(teamName);
      if (teamId != null) {
        subtree = subtreeOf(teamId);
      }
    }
    return subtree;
  }

  /**
   * The team and every live team under it, walked down the edges {@code TeamHierarchyResolver} walks
   * up. A deleted team ends its branch there too. Every team without a live parent sits under the
   * Organization, so its subtree is never listed. Callers pass a live team: the name overload
   * resolves only live teams, and {@link #denies()} holds only live teams.
   */
  @Override
  public TeamSubtree subtreeOf(UUID teamId) {
    return subtrees.get(teamId, TeamPolicySnapshot::walkDown);
  }

  @Override
  public TeamMembers membersOf(Set<UUID> teamIds) {
    return membersOf(teamIds, false);
  }

  @Override
  public TeamTree withMemberDigests() {
    return new WithMemberDigests(this);
  }

  /**
   * A team set that can be listed is loaded once for every engine; only a team set too large to
   * list is loaded again, for its digest, and only when a version 2 Fuseki plan asks.
   */
  private TeamMembers membersOf(Set<UUID> teamIds, boolean withDigest) {
    TeamMembers resolved;
    if (teamIds.isEmpty()) {
      resolved = new TeamMembers(Set.of(), true);
    } else {
      long generation = SubjectCache.membershipGeneration();
      Set<UUID> teams = Set.copyOf(teamIds);
      TeamMembers listed =
          members.get(new MemberKey(generation, teams, false), TeamPolicySnapshot::loadLiveMembers);
      resolved =
          withDigest && !listed.complete()
              ? members.get(
                  new MemberKey(generation, teams, true), TeamPolicySnapshot::loadLiveMembers)
              : listed;
    }
    return resolved;
  }

  /** This snapshot as a version 2 Fuseki plan reads it: with the digest of large team sets. */
  private record WithMemberDigests(TeamPolicySnapshot snapshot) implements TeamTree {
    @Override
    public TeamSubtree subtreeOf(String teamName) {
      return snapshot.subtreeOf(teamName);
    }

    @Override
    public TeamSubtree subtreeOf(UUID teamId) {
      return snapshot.subtreeOf(teamId);
    }

    @Override
    public TeamMembers membersOf(Set<UUID> teamIds) {
      return snapshot.membersOf(teamIds, true);
    }
  }

  private static TeamMembers loadLiveMembers(MemberKey key) {
    List<UUID> memberIds = memberIdsOf(key.teamIds());
    return key.withDigest()
        ? membersFrom(memberIds, TeamPolicySnapshot::liveUsers)
        : listedMembersFrom(memberIds, TeamPolicySnapshot::liveUsers);
  }

  private static List<UUID> memberIdsOf(Set<UUID> teamIds) {
    List<String> ids = teamIds.stream().map(UUID::toString).toList();
    List<UUID> memberIds =
        Entity.getCollectionDAO()
            .relationshipDAO()
            .findToBatch(ids, Relationship.HAS.ordinal(), Entity.TEAM, Entity.USER)
            .stream()
            .map(edge -> UUID.fromString(edge.getToId()))
            .distinct()
            .toList();
    return memberIds;
  }

  /**
   * The live members of {@code memberIds} as a version 2 Fuseki plan needs them: listed up to
   * {@link #MAX_SUBTREE_USERS}, kept only as a digest up to {@link #MAX_DIGEST_USERS}, and not
   * loaded above that.
   */
  static TeamMembers membersFrom(
      List<UUID> memberIds, Function<List<UUID>, Set<UUID>> liveUsersOf) {
    return memberIds.size() > MAX_SUBTREE_USERS && memberIds.size() <= MAX_DIGEST_USERS
        ? TeamMembers.digestOnly(liveUsersOf.apply(memberIds))
        : listedMembersFrom(memberIds, liveUsersOf);
  }

  /** The live members of {@code memberIds}, listed up to {@link #MAX_SUBTREE_USERS}. */
  static TeamMembers listedMembersFrom(
      List<UUID> memberIds, Function<List<UUID>, Set<UUID>> liveUsersOf) {
    TeamMembers result;
    if (memberIds.isEmpty()) {
      result = new TeamMembers(Set.of(), true);
    } else if (memberIds.size() > MAX_SUBTREE_USERS) {
      result = TeamMembers.unexpanded();
    } else {
      result = new TeamMembers(liveUsersOf.apply(memberIds), true);
    }
    return result;
  }

  private static Set<UUID> liveUsers(List<UUID> userIds) {
    Set<UUID> live = new HashSet<>();
    for (EntityReference user :
        Entity.getEntityReferencesByIds(Entity.USER, userIds, Include.ALL)) {
      if (!Boolean.TRUE.equals(user.getDeleted())) {
        live.add(user.getId());
      }
    }
    return live;
  }

  private static TeamSubtree walkDown(UUID teamId) {
    TeamSubtree result;
    if (isOrganization(teamId)) {
      result = TeamSubtree.ofAllTeams();
    } else {
      Set<UUID> teams = new HashSet<>(Set.of(teamId));
      Set<UUID> level = Set.of(teamId);
      boolean complete = true;
      while (complete && !level.isEmpty()) {
        level = liveChildren(level, teams);
        teams.addAll(level);
        complete = teams.size() <= MAX_SUBTREE_TEAMS;
      }
      result = complete ? new TeamSubtree(teams, true) : TeamSubtree.tooLarge();
    }
    return result;
  }

  private static Set<UUID> liveChildren(Set<UUID> parents, Set<UUID> seen) {
    List<String> parentIds = parents.stream().map(UUID::toString).toList();
    List<UUID> children =
        Entity.getCollectionDAO()
            .relationshipDAO()
            .findToBatch(parentIds, Relationship.PARENT_OF.ordinal(), Entity.TEAM, Entity.TEAM)
            .stream()
            .map(edge -> UUID.fromString(edge.getToId()))
            .filter(child -> !seen.contains(child))
            .distinct()
            .toList();
    return children.isEmpty() ? Set.of() : liveTeams(children);
  }

  private static Set<UUID> liveTeams(List<UUID> teamIds) {
    Set<UUID> live = new HashSet<>();
    for (EntityReference team :
        Entity.getEntityReferencesByIds(Entity.TEAM, teamIds, Include.ALL)) {
      if (!Boolean.TRUE.equals(team.getDeleted())) {
        live.add(team.getId());
      }
    }
    return live;
  }

  private static boolean isOrganization(UUID teamId) {
    UUID organizationId = liveTeamId(Entity.ORGANIZATION_NAME);
    return teamId.equals(organizationId);
  }

  private static UUID liveTeamId(String teamName) {
    UUID teamId = null;
    try {
      teamId = Entity.getEntityReferenceByName(Entity.TEAM, teamName, Include.NON_DELETED).getId();
    } catch (EntityNotFoundException e) {
      LOG.debug("Team {} no longer exists, so it reaches no row", teamName, e);
    }
    return teamId;
  }

  /**
   * The deny rules of every policy attached to a live team, grouped by the team. A policy lists its
   * deleted teams too, and the read path never resolves a deleted team as an owner or a parent, so
   * its rules reach no row.
   */
  private static TeamPolicySnapshot load() {
    Map<UUID, TeamDenies> byTeam = new LinkedHashMap<>();
    for (Policy policy : teamPolicies()) {
      List<CompiledRule> denyRules =
          CompiledRule.enforcedRules(policy).stream()
              .filter(rule -> rule.getEffect() == Rule.Effect.DENY)
              .toList();
      if (!denyRules.isEmpty()) {
        policy.getTeams().stream()
            .filter(team -> !Boolean.TRUE.equals(team.getDeleted()))
            .forEach(team -> addDenies(byTeam, team, denyRules));
      }
    }
    return new TeamPolicySnapshot(new ArrayList<>(byTeam.values()));
  }

  private static void addDenies(
      Map<UUID, TeamDenies> byTeam, EntityReference team, List<CompiledRule> denyRules) {
    byTeam.merge(
        team.getId(),
        new TeamDenies(team.getId(), team.getName(), denyRules),
        (held, added) -> {
          List<CompiledRule> rules = new ArrayList<>(held.denyRules());
          rules.addAll(added.denyRules());
          return new TeamDenies(held.teamId(), held.teamName(), rules);
        });
  }

  private static List<Policy> teamPolicies() {
    @SuppressWarnings("unchecked")
    EntityRepository<Policy> repository =
        (EntityRepository<Policy>) Entity.getEntityRepository(Entity.POLICY);
    Fields teams = repository.getFields("teams");
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    List<Policy> attached = new ArrayList<>();
    String after = null;
    do {
      ResultList<Policy> page = repository.listAfter(null, teams, filter, POLICY_PAGE_SIZE, after);
      page.getData().stream()
          .filter(policy -> !nullOrEmpty(policy.getTeams()))
          .forEach(attached::add);
      after = page.getPaging() == null ? null : page.getPaging().getAfter();
    } while (after != null);
    return attached;
  }
}
