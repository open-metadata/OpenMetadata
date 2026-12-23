package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;

/**
 * Version 2 Policy AST headers rendered from compiled policies whose team members were kept only as
 * a digest, so each one carries {@code OWNER_IN_TEAM}. The same file is committed in the Fuseki
 * extension (open-metadata/jena, {@code openmetadata/fuseki/extension/src/test/resources/
 * openmetadata-policy-ast/owner-in-team-v2.json}), where {@code OpenMetadataPolicyGoldenTest} parses
 * and evaluates every case, so a renderer change that the parser or evaluator would read
 * differently fails here first. Regenerate with {@code -Dfuseki.golden.update=true} and copy the
 * file to the extension.
 */
class FusekiPolicyAstGoldenTest {
  static final Path GOLDEN = Path.of("src/test/resources/fuseki-policy-ast/owner-in-team-v2.json");
  private static final ObjectMapper MAPPER =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
  private static final UUID CALLER = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
  private static final UUID TEAM = UUID.fromString("00000000-0000-0000-0000-00000000a001");
  private static final UUID SUB_TEAM = UUID.fromString("00000000-0000-0000-0000-00000000a002");
  private static final UUID RISK_TEAM = UUID.fromString("00000000-0000-0000-0000-00000000a003");
  private static final Set<UUID> TEAM_MEMBERS =
      Set.of(
          CALLER,
          UUID.fromString("00000000-0000-0000-0000-0000000000b1"),
          UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
  private static final Set<UUID> RISK_MEMBERS =
      Set.of(UUID.fromString("00000000-0000-0000-0000-0000000000b3"));

  @Test
  void versionTwoRenderingMatchesTheSharedGoldenFile() throws Exception {
    ObjectNode rendered = MAPPER.createObjectNode();
    rendered.set("teams", teams());
    ArrayNode cases = rendered.putArray("cases");
    cases.add(render("allowMatchTeam", List.of(allow("matchTeam()")), List.of()));
    cases.add(render("denyMatchTeam", List.of(allow(null), deny("matchTeam()")), List.of()));
    cases.add(render("denyNotMatchTeam", List.of(allow(null), deny("!matchTeam()")), List.of()));
    cases.add(
        render(
            "denyMatchTeamAndTag",
            List.of(allow(null), deny("matchTeam() && matchAnyTag('PII.Sensitive')")),
            List.of()));
    cases.add(
        render(
            "allowMatchTeamWithOwningTeamDeny",
            List.of(allow("matchTeam()")),
            List.of(new TeamDenies(RISK_TEAM, "Risk", List.of(deny(null))))));
    String expected = MAPPER.writeValueAsString(rendered) + "\n";

    if (Boolean.getBoolean("fuseki.golden.update")) {
      Files.createDirectories(GOLDEN.getParent());
      Files.writeString(GOLDEN, expected, StandardCharsets.UTF_8);
    }
    assertEquals(Files.readString(GOLDEN, StandardCharsets.UTF_8), expected);
  }

  private static ObjectNode teams() {
    ObjectNode teams = MAPPER.createObjectNode();
    teams.set("team", membersOf(Set.of(TEAM, SUB_TEAM), TEAM_MEMBERS));
    teams.set("risk", membersOf(Set.of(RISK_TEAM), RISK_MEMBERS));
    return teams;
  }

  private static ObjectNode membersOf(Set<UUID> teams, Set<UUID> members) {
    ObjectNode node = MAPPER.createObjectNode();
    ArrayNode teamIds = node.putArray("teams");
    teams.stream().map(UUID::toString).sorted().forEach(teamIds::add);
    ArrayNode memberIds = node.putArray("members");
    members.stream().map(UUID::toString).sorted().forEach(memberIds::add);
    return node;
  }

  private static ObjectNode render(
      String name, List<CompiledRule> rules, List<TeamDenies> owningDenies) throws Exception {
    PolicyRules policy = new PolicyRules(Entity.TEAM, "Department", rules);
    RowFilter filter =
        new RowFilterCompiler(new OneCaller(policy), new DigestOnlyTeams(), owningDenies)
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    RowPredicate predicate =
        switch (filter) {
          case RowFilter.AllRows ignored -> RowPredicate.TRUE;
          case RowFilter.NoRows ignored -> RowPredicate.FALSE;
          case RowFilter.Where where -> where.predicate();
        };
    JsonNode ast =
        MAPPER.readTree(
            FusekiPolicyAstRenderer.withOwnerInTeam().render(predicate, Bound.LOWER_BOUND).query());
    ObjectNode entry = MAPPER.createObjectNode();
    entry.put("name", name);
    entry.set("ast", ast);
    return entry;
  }

  private static CompiledRule allow(String condition) {
    return rule(Rule.Effect.ALLOW, condition);
  }

  private static CompiledRule deny(String condition) {
    return rule(Rule.Effect.DENY, condition);
  }

  private static CompiledRule rule(Rule.Effect effect, String condition) {
    return new CompiledRule(
        new Rule()
            .withName(effect.value())
            .withEffect(effect)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition(condition));
  }

  /** "Department" is the team and its sub-team; every team set's members are digest-only. */
  private static final class DigestOnlyTeams implements TeamTree {
    private static final Map<UUID, Set<UUID>> SUBTREES =
        Map.of(TEAM, Set.of(TEAM, SUB_TEAM), RISK_TEAM, Set.of(RISK_TEAM));

    @Override
    public TeamSubtree subtreeOf(String teamName) {
      return "Department".equals(teamName)
          ? new TeamSubtree(Set.of(TEAM, SUB_TEAM), true)
          : new TeamSubtree(Set.of(), true);
    }

    @Override
    public TeamSubtree subtreeOf(UUID teamId) {
      return new TeamSubtree(SUBTREES.getOrDefault(teamId, Set.of(teamId)), true);
    }

    @Override
    public TeamMembers membersOf(Set<UUID> teamIds) {
      return TeamMembers.digestOnly(teamIds.contains(RISK_TEAM) ? RISK_MEMBERS : TEAM_MEMBERS);
    }
  }

  private record OneCaller(PolicyRules policy) implements Caller {
    public UUID userId() {
      return CALLER;
    }

    public boolean isAdmin() {
      return false;
    }

    public Set<UUID> selfAndDirectTeams() {
      return Set.of(CALLER, TEAM);
    }

    public Set<String> domainFqns() {
      return Set.of();
    }

    public boolean isUnderTeam(String teamName) {
      return "Department".equals(teamName);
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
  }
}
