package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;

/** How many live members a team set keeps as ids, as a digest only, or not at all. */
class TeamMemberLoadingTest {

  @Test
  void upToTheListingCapKeepsTheLiveIdsAndTheirDigest() {
    List<UUID> ids = users(TeamPolicySnapshot.MAX_SUBTREE_USERS);
    UUID deleted = ids.getFirst();

    TeamMembers members = TeamPolicySnapshot.membersFrom(ids, found -> liveExcept(found, deleted));

    assertTrue(members.complete());
    assertEquals(ids.size() - 1, members.users().size());
    assertFalse(members.users().contains(deleted));
    assertEquals(MembershipDigest.of(members.users()), members.digest());
  }

  @Test
  void aboveTheListingCapKeepsOnlyTheDigestOfTheLiveMembers() {
    List<UUID> ids = users(TeamPolicySnapshot.MAX_DIGEST_USERS);
    UUID deleted = ids.getLast();

    TeamMembers members = TeamPolicySnapshot.membersFrom(ids, found -> liveExcept(found, deleted));

    assertFalse(members.complete());
    assertTrue(members.users().isEmpty());
    assertEquals(MembershipDigest.of(liveExcept(ids, deleted)), members.digest());
  }

  @Test
  void aboveTheDigestCapLoadsNoUserAndKeepsNoDigest() {
    TeamMembers members =
        TeamPolicySnapshot.membersFrom(
            users(TeamPolicySnapshot.MAX_DIGEST_USERS + 1),
            found -> {
              throw new AssertionError("no user is loaded above the digest cap");
            });

    assertFalse(members.complete());
    assertNull(members.digest());
  }

  @Test
  void aTeamWithoutMembersDigestsTheEmptySet() {
    TeamMembers members = TeamPolicySnapshot.membersFrom(List.of(), Set::copyOf);

    assertTrue(members.complete());
    assertEquals(MembershipDigest.of(Set.of()), members.digest());
  }

  private static Set<UUID> liveExcept(List<UUID> ids, UUID deleted) {
    Set<UUID> live = new HashSet<>(ids);
    live.remove(deleted);
    return live;
  }

  private static List<UUID> users(int count) {
    return IntStream.range(0, count).mapToObj(index -> new UUID(7L, index)).toList();
  }
}
