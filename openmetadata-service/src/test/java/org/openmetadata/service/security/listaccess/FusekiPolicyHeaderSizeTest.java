package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;

/**
 * The size of the {@code X-OpenMetadata-Policy-Ast} header for a caller under one team whose
 * policy allows {@code matchTeam()}, compiled and rendered as {@link ListAccess#forFuseki} does
 * after its cache. Members load through {@link TeamPolicySnapshot#membersFrom}, so the listing and
 * digest caps are the real ones; Fuseki refuses a header over 128 KiB.
 */
class FusekiPolicyHeaderSizeTest {
  private static final int FUSEKI_HEADER_CAP = 128 * 1024;
  private static final UUID TEAM = new UUID(3L, 1L);
  private static final UUID CALLER = new UUID(3L, 2L);

  @ParameterizedTest
  @CsvSource({"1679, true", "1680, false", "2000, false", "2001, true"})
  void versionOneStillListsUpToTwoThousandMembers(int size, boolean fits) {
    assertEquals(fits, headerBytes(size, false) <= FUSEKI_HEADER_CAP);
  }

  @ParameterizedTest
  @ValueSource(ints = {1_679, 1_680, 2_000, 2_001, 5_000, 20_000})
  void versionTwoStaysUnderThreeHundredBytesAtEverySize(int size) {
    assertTrue(headerBytes(size, true) < 300, "" + headerBytes(size, true));
  }

  private static int headerBytes(int size, boolean ownerInTeam) {
    RowFilter filter =
        new RowFilterCompiler(caller(), new OneTeam(size), List.of())
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    return ListAccess.renderFuseki(filter, ownerInTeam)
        .query()
        .getBytes(StandardCharsets.UTF_8)
        .length;
  }

  private static Caller caller() {
    Rule rule =
        new Rule()
            .withName("team-rows")
            .withEffect(Rule.Effect.ALLOW)
            .withOperations(List.of(MetadataOperation.VIEW_ALL))
            .withResources(List.of("all"))
            .withCondition("matchTeam()");
    PolicyRules policy = new PolicyRules(Entity.TEAM, "Big", List.of(new CompiledRule(rule)));
    return new Caller() {
      public UUID userId() {
        return CALLER;
      }

      public boolean isAdmin() {
        return false;
      }

      public Set<UUID> selfAndDirectTeams() {
        return Set.of(CALLER);
      }

      public Set<String> domainFqns() {
        return Set.of();
      }

      public boolean isUnderTeam(String teamName) {
        return "Big".equals(teamName);
      }

      public boolean hasAnyRole(String roleName) {
        return false;
      }

      public String impersonatedBy() {
        return null;
      }

      public Set<UUID> visitedTeams() {
        return Set.of();
      }

      public List<PolicyRules> policies() {
        return List.of(policy);
      }
    };
  }

  private record OneTeam(int size) implements TeamTree {
    @Override
    public TeamSubtree subtreeOf(String teamName) {
      return new TeamSubtree(Set.of(TEAM), true);
    }

    @Override
    public TeamSubtree subtreeOf(UUID teamId) {
      return new TeamSubtree(Set.of(teamId), true);
    }

    @Override
    public TeamMembers membersOf(Set<UUID> teamIds) {
      List<UUID> members = IntStream.range(0, size).mapToObj(i -> new UUID(4L, i)).toList();
      return TeamPolicySnapshot.membersFrom(members, Set::copyOf);
    }
  }
}
