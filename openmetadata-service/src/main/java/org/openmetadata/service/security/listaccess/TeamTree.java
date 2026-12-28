package org.openmetadata.service.security.listaccess;

import java.util.Set;
import java.util.UUID;

/** The teams under a team, for conditions that read team membership of a row's owners. */
public interface TeamTree {
  /** The team and every team under it, or an incomplete subtree when there are too many to list. */
  TeamSubtree subtreeOf(String teamName);

  TeamSubtree subtreeOf(UUID teamId);

  /** Live users belonging to any team in {@code teamIds}, bounded for non-SQL pushdown engines. */
  default TeamMembers membersOf(Set<UUID> teamIds) {
    return TeamMembers.unexpanded();
  }

  /**
   * This tree, also keeping the member digest of a team set too large to list. Only a Fuseki that
   * takes teams by id reads that digest (ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id), so
   * search and a version 1 Fuseki do not load those members.
   */
  default TeamTree withMemberDigests() {
    return this;
  }

  /**
   * {@code complete} is false when the subtree is larger than the SQL may list. {@code allTeams} is
   * true for the root {@code Organization} team, which contains every live team.
   */
  record TeamSubtree(Set<UUID> teams, boolean complete, boolean allTeams) {
    public TeamSubtree {
      teams = Set.copyOf(teams);
    }

    public TeamSubtree(Set<UUID> teams, boolean complete) {
      this(teams, complete, false);
    }

    static TeamSubtree tooLarge() {
      return new TeamSubtree(Set.of(), false, false);
    }

    static TeamSubtree ofAllTeams() {
      return new TeamSubtree(Set.of(), false, true);
    }
  }

  /**
   * {@code complete} is true when every live member user of the teams is enumerated in {@code
   * users}. {@code digest} is the {@link MembershipDigest} of every live member, or null when there
   * are too many to load; a team set above the listing cap keeps the digest without the ids.
   */
  record TeamMembers(Set<UUID> users, boolean complete, String digest) {
    public TeamMembers {
      users = Set.copyOf(users);
    }

    public TeamMembers(Set<UUID> users, boolean complete) {
      this(users, complete, complete ? MembershipDigest.of(users) : null);
    }

    public static TeamMembers unexpanded() {
      return new TeamMembers(Set.of(), false, null);
    }

    static TeamMembers digestOnly(Set<UUID> users) {
      return new TeamMembers(Set.of(), false, MembershipDigest.of(users));
    }
  }
}
