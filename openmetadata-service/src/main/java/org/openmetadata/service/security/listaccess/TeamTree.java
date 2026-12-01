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

  /** {@code complete} is false when the subtree is larger than the SQL may list. */
  record TeamSubtree(Set<UUID> teams, boolean complete) {
    public TeamSubtree {
      teams = Set.copyOf(teams);
    }

    static TeamSubtree tooLarge() {
      return new TeamSubtree(Set.of(), false);
    }
  }

  /** {@code complete} is true when every live member user of the teams is enumerated in {@code users}. */
  record TeamMembers(Set<UUID> users, boolean complete) {
    public TeamMembers {
      users = Set.copyOf(users);
    }

    public static TeamMembers unexpanded() {
      return new TeamMembers(Set.of(), false);
    }
  }
}
