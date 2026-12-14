package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.listaccess.RowPredicate.Not;
import org.openmetadata.service.security.listaccess.RowPredicate.Or;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerUnderTeams;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;

/**
 * Protocol version 2 refers to a team of more than {@link
 * FusekiPolicyAstRenderer#LISTED_MEMBERS_MAX} live members by id and member digest ({@code
 * OWNER_IN_TEAM}); smaller teams are listed as in version 1.
 */
class FusekiOwnerInTeamRendererTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final FusekiPolicyAstRenderer V1 = new FusekiPolicyAstRenderer();
  private static final FusekiPolicyAstRenderer V2 = FusekiPolicyAstRenderer.withOwnerInTeam();
  private static final UUID TEAM = new UUID(1L, 1L);
  private static final UUID SUB_TEAM = new UUID(1L, 2L);

  @Test
  void versionTwoListsATeamOfAtMostTwoHundredMembersExactlyAsVersionOne() {
    OwnerUnderTeams team =
        listed(Set.of(TEAM, SUB_TEAM), FusekiPolicyAstRenderer.LISTED_MEMBERS_MAX);

    PushdownPlan<String> plan = V2.render(team, Bound.LOWER_BOUND);

    assertEquals(V1.render(team, Bound.LOWER_BOUND), plan);
    assertTrue(plan.exact());
  }

  @Test
  void versionTwoRefersToALargerTeamByIdAndMemberDigest() throws Exception {
    OwnerUnderTeams team =
        listed(Set.of(SUB_TEAM, TEAM), FusekiPolicyAstRenderer.LISTED_MEMBERS_MAX + 1);

    PushdownPlan<String> plan = V2.render(team, Bound.LOWER_BOUND);

    assertEquals(leaf(team.memberDigest(), TEAM, SUB_TEAM), MAPPER.readTree(plan.query()));
    assertTrue(plan.exact());
  }

  @Test
  void versionTwoKeepsTheLeafUnderANot() throws Exception {
    OwnerUnderTeams team = digestOnly(Set.of(TEAM), 5_000);

    PushdownPlan<String> plan = V2.render(new Not(team), Bound.LOWER_BOUND);

    JsonNode root = MAPPER.readTree(plan.query());
    assertEquals("NOT", root.get("op").asText());
    assertEquals(leaf(team.memberDigest(), TEAM), root.get("child"));
    assertTrue(plan.exact());
  }

  @Test
  void versionOneKeepsTheTeamIdsOnlyLowerBoundForADigestOnlyTeam() throws Exception {
    PushdownPlan<String> plan = V1.render(digestOnly(Set.of(TEAM), 5_000), Bound.LOWER_BOUND);

    assertEquals(
        MAPPER.readTree("{\"op\":\"ATTR\",\"family\":\"owner\",\"value\":\"" + TEAM + "\"}"),
        MAPPER.readTree(plan.query()));
    assertFalse(plan.exact());
  }

  @Test
  void versionTwoKeepsTheLowerBoundWhenNoDigestWasLoaded() {
    OwnerUnderTeams unexpanded = new OwnerUnderTeams(Set.of(TEAM));

    assertEquals(
        V1.render(unexpanded, Bound.LOWER_BOUND), V2.render(unexpanded, Bound.LOWER_BOUND));
  }

  @Test
  void versionTwoSendsTheLeafOnlyForTheLowerBound() {
    OwnerUnderTeams team = digestOnly(Set.of(TEAM), 5_000);

    assertEquals(V1.render(team, Bound.UPPER_BOUND), V2.render(team, Bound.UPPER_BOUND));
  }

  /** Listed teams that together pass 96 KiB switch to the leaf, largest first, until it fits. */
  @Test
  void versionTwoSwitchesTheLargestListedTeamsUntilTheHeaderFits() throws Exception {
    List<RowPredicate> teams = new ArrayList<>();
    IntStream.range(0, 20)
        .forEach(index -> teams.add(listed(Set.of(new UUID(2L, index)), 100 + index * 5)));
    OwnerUnderTeams smallest = (OwnerUnderTeams) teams.getFirst();
    OwnerUnderTeams largest = (OwnerUnderTeams) teams.getLast();
    assertTrue(bytes(V1.render(new Or(teams), Bound.LOWER_BOUND)) > 96 * 1024);

    PushdownPlan<String> plan = V2.render(new Or(teams), Bound.LOWER_BOUND);

    assertTrue(bytes(plan) <= FusekiPolicyAstRenderer.HEADER_BUDGET_BYTES, "" + bytes(plan));
    assertTrue(plan.query().contains(largest.memberDigest()));
    assertFalse(plan.query().contains(smallest.memberDigest()));
    assertTrue(plan.query().contains(smallest.members().iterator().next().toString()));
    assertTrue(plan.exact());
  }

  @ParameterizedTest
  @ValueSource(ints = {201, 1_679, 1_680, 2_000})
  void versionTwoHeaderStaysSmallForAListedTeamOfAnySize(int size) {
    assertTrue(bytes(V2.render(listed(Set.of(TEAM), size), Bound.LOWER_BOUND)) < 300);
  }

  @ParameterizedTest
  @ValueSource(ints = {2_001, 5_000, 20_000})
  void versionTwoHeaderStaysSmallForADigestOnlyTeam(int size) {
    assertTrue(bytes(V2.render(digestOnly(Set.of(TEAM), size), Bound.LOWER_BOUND)) < 300);
  }

  private static JsonNode leaf(String digest, UUID... teams) throws Exception {
    StringBuilder json = new StringBuilder("{\"op\":\"OWNER_IN_TEAM\",\"teams\":[");
    List<String> sorted = new ArrayList<>();
    for (UUID team : teams) {
      sorted.add(team.toString());
    }
    sorted.sort(null);
    json.append(String.join(",", sorted.stream().map(id -> "\"" + id + "\"").toList()));
    json.append("],\"members\":\"").append(digest).append("\"}");
    return MAPPER.readTree(json.toString());
  }

  private static OwnerUnderTeams listed(Set<UUID> teams, int size) {
    TeamMembers members = new TeamMembers(users(teams, size), true);
    return new OwnerUnderTeams(teams, members.users(), true, members.digest());
  }

  private static OwnerUnderTeams digestOnly(Set<UUID> teams, int size) {
    return new OwnerUnderTeams(teams, Set.of(), false, MembershipDigest.of(users(teams, size)));
  }

  private static Set<UUID> users(Set<UUID> teams, int size) {
    long seed = teams.iterator().next().getLeastSignificantBits();
    Set<UUID> users = new HashSet<>();
    IntStream.range(0, size).forEach(index -> users.add(new UUID(seed + 100, index)));
    return users;
  }

  private static int bytes(PushdownPlan<String> plan) {
    return plan.query().getBytes(StandardCharsets.UTF_8).length;
  }
}
