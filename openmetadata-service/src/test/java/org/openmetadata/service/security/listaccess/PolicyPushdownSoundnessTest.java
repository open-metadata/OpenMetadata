package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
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
  private static final UUID CALLER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID COLLEAGUE_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID DEPT_ID = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final UUID GROUP_ID = UUID.fromString("00000000-0000-0000-0000-000000000011");
  private static final UUID SUBTEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000012");
  private static final UUID RISK_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000020");
  private static final UUID FINANCE_DOMAIN_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000030");
  private static final UUID PAYROLL_DOMAIN_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000031");
  private static final UUID SALES_DOMAIN_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000032");

  private record TestEntity(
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
              "adminUser",
              Entity.USER,
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              true,
              false,
              false),
          new TestEntity(
              "botUser",
              Entity.USER,
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              Set.of(),
              false,
              true,
              true),
          new TestEntity(
              "regularUser",
              Entity.USER,
              Set.of(),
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
    PolicyPushdownCache.invalidateAll();
  }

  @Test
  void exhaustiveSoundnessAndCompletenessAcrossConditionsCombinatorsAndBounds() throws Exception {
    List<NamedCondition> atoms = atomicConditions();
    List<NamedCondition> compounds = compoundConditions(atoms);
    List<NamedCondition> allExpressions = new ArrayList<>(atoms);
    allExpressions.addAll(compounds);

    int checkedPairs = 0;
    for (boolean completeMembers : List.of(true, false)) {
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
        PolicyPushdownCache.get(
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

    // Team membership invalidation must miss
    SubjectCache.invalidateUser("alice");
    String afterMembershipChange =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "mem-" + loads.incrementAndGet());
    assertNotEquals(first, afterMembershipChange);
    assertEquals(4, loads.get());

    // Policy invalidation must miss
    SubjectCache.invalidateAll();
    String afterPolicyChange =
        PolicyPushdownCache.get(
            "fuseki:ViewBasic", subject, () -> "pol-" + loads.incrementAndGet());
    assertNotEquals(afterMembershipChange, afterPolicyChange);
    assertEquals(5, loads.get());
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
    String op = node.get("op").asText();
    return switch (op) {
      case "TRUE" -> true;
      case "FALSE" -> false;
      case "NOT" -> !evalFuseki(node.get("child"), entity);
      case "AND" -> allChildren(node.get("children"), child -> evalFuseki(child, entity));
      case "OR" -> anyChild(node.get("children"), child -> evalFuseki(child, entity));
      case "ATTR" -> evalFusekiAttr(
          node.get("family").asText(), node.get("value").asText(), entity);
      default -> throw new IllegalStateException("Unexpected Fuseki op: " + op);
    };
  }

  private static boolean evalFusekiAttr(String family, String value, TestEntity entity) {
    return switch (family) {
      case "owner" -> entity.ownerIds().contains(UUID.fromString(value));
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
    return switch (field) {
      case "owners.id" -> !entity.ownerIds().isEmpty();
      case "domains.id" -> !entity.domainIds().isEmpty();
      default -> false;
    };
  }

  private static boolean matchesFieldValue(String field, JsonNode valueNode, TestEntity entity) {
    return switch (field) {
      case "owners.id" -> entity.ownerIds().contains(UUID.fromString(valueNode.asText()));
      case "domains.id" -> entity.domainIds().contains(UUID.fromString(valueNode.asText()));
      case "domains.fullyQualifiedName" -> entity.domainFqns().contains(valueNode.asText());
      case "tags.tagFQN", "tier.tagFQN", "policyTags" -> entity.tags().contains(valueNode.asText());
      case "entityType" -> entity.entityType().equals(valueNode.asText());
      case "isAdmin" -> entity.isAdmin() == valueNode.asBoolean();
      case "isBot" -> entity.isBot() == valueNode.asBoolean();
      case "id.keyword", "fullyQualifiedName" -> false;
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

  private static TeamTree teamTree(boolean completeMembers) {
    return new TeamTree() {
      @Override
      public TeamSubtree subtreeOf(String teamName) {
        return "Department".equals(teamName)
            ? new TeamSubtree(DEPT_TEAMS, true)
            : new TeamSubtree(Set.of(), true);
      }

      @Override
      public TeamSubtree subtreeOf(UUID teamId) {
        return RISK_TEAM_ID.equals(teamId)
            ? new TeamSubtree(Set.of(RISK_TEAM_ID), true)
            : new TeamSubtree(Set.of(teamId), true);
      }

      @Override
      public TeamMembers membersOf(Set<UUID> teamIds) {
        return completeMembers ? new TeamMembers(DEPT_MEMBERS, true) : TeamMembers.unexpanded();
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
