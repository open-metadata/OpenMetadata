package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.TeamDenies;
import org.openmetadata.service.security.listaccess.TeamTree;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Verifies the Search RBAC gaps fixed by unifying {@link RBACConditionEvaluator} onto the shared
 * {@code RowFilterCompiler} and {@link SearchPolicyPushdown}: owning-team denies, {@code
 * matchTeam()}, {@code noDomain()}, sub-domain hierarchy in {@code hasDomain()}, impersonation
 * predicates, and fail-closed lowering on untranslated or empty policies.
 */
class SearchPolicyPushdownTest {
  private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final UUID COLLEAGUE_ID = UUID.fromString("00000000-0000-0000-0000-000000000011");
  private static final UUID FINANCE_TEAM_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000020");
  private static final UUID RISK_SUBTEAM_ID =
      UUID.fromString("00000000-0000-0000-0000-000000000021");

  private static final String MUST_NOT = "must_not";
  private static final String SHOULD = "should";
  private static final String PREFIX = "prefix";
  private static final String FULLY_QUALIFIED_NAME = "fullyQualifiedName";
  private static final String VALUE = "value";
  private static final String STORED_DOMAIN_PREFIX = "Finance.";
  private static final String LOWERCASED_DOMAIN_PREFIX = "finance.";
  private static final String FQN_PREFIX_LOWER = fqnPrefixClause(LOWERCASED_DOMAIN_PREFIX);
  private static final String FQN_PREFIX_STORED = fqnPrefixClause(STORED_DOMAIN_PREFIX);

  @AfterEach
  void clearImpersonation() {
    ImpersonationContext.clear();
  }

  @Test
  void owningTeamDenyExcludesAssetsOwnedByTeamAndItsSubteams() {
    CompiledRule allowAll = rule(Rule.Effect.ALLOW, null);
    CompiledRule owningTeamDeny = rule(Rule.Effect.DENY, null);
    TeamTree tree = subtreeTree(FINANCE_TEAM_ID, Set.of(FINANCE_TEAM_ID, RISK_SUBTEAM_ID));
    List<TeamDenies> denies =
        List.of(new TeamDenies(FINANCE_TEAM_ID, "Finance", List.of(owningTeamDeny)));

    RBACConditionEvaluator osEval =
        new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory(), () -> tree, () -> denies);
    RBACConditionEvaluator esEval =
        new RBACConditionEvaluator(new ElasticQueryBuilderFactory(), () -> tree, () -> denies);

    SubjectContext subject = subjectWithRules(Entity.ROLE, "DataConsumer", List.of(allowAll));
    String osJson = osJson(osEval.evaluateConditions(subject));
    String esJson = esJson(esEval.evaluateConditions(subject));

    for (String json : List.of(osJson, esJson)) {
      assertTrue(json.contains("must_not"), "Owning-team deny must negate matched owners: " + json);
      assertTrue(json.contains("owners.id"), "Owning-team deny must filter nested owners.id");
      assertTrue(json.contains(FINANCE_TEAM_ID.toString()), "Owning team id must be excluded");
      assertTrue(json.contains(RISK_SUBTEAM_ID.toString()), "Owning subteam id must be excluded");
    }
  }

  @Test
  void matchTeamOnTeamOnlyPolicyLimitsResultsToTeamOwnedAssetsAndFailsClosedForOutsiders() {
    CompiledRule allowAll = rule(Rule.Effect.ALLOW, null);
    CompiledRule teamOnlyDeny = rule(Rule.Effect.DENY, "!matchTeam()");
    TeamTree tree = namedSubtreeTree("Finance", Set.of(FINANCE_TEAM_ID, RISK_SUBTEAM_ID));
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory(), () -> tree, List::of);

    // Member of Finance team: DENY !matchTeam() simplifies to OwnerUnderTeams({Finance, Risk})
    SubjectContext member =
        subjectWithTeamAndRules(
            FINANCE_TEAM_ID, "Finance", Entity.TEAM, "Finance", List.of(allowAll, teamOnlyDeny));
    PushdownPlan<OMQueryBuilder> memberPlan = evaluator.evaluatePlan(member);
    String memberJson = osJson(memberPlan.query());
    assertFalse(memberPlan.exact(), "OwnerUnderTeams is lower-bounded to direct team ownership");
    assertTrue(memberJson.contains(FINANCE_TEAM_ID.toString()), memberJson);
    assertTrue(memberJson.contains(RISK_SUBTEAM_ID.toString()), memberJson);

    // Outsider (not in Finance): matchTeam() folds to FALSE -> DENY !FALSE -> DENY TRUE ->
    // match_none
    SubjectContext outsider =
        subjectWithRules(Entity.TEAM, "Finance", List.of(allowAll, teamOnlyDeny));
    assertTrue(
        evaluator.evaluateConditions(outsider).isMatchNone(),
        "Outsider under TeamOnlyPolicy (!matchTeam()) must match nothing");
  }

  @Test
  void matchTeamWithExpandedMembersIsExactAndIncludesColleagueOwners() {
    CompiledRule allowAll = rule(Rule.Effect.ALLOW, null);
    CompiledRule teamOnlyDeny = rule(Rule.Effect.DENY, "!matchTeam()");
    TeamTree tree =
        namedSubtreeWithMembers(
            "Finance", Set.of(FINANCE_TEAM_ID, RISK_SUBTEAM_ID), Set.of(USER_ID, COLLEAGUE_ID));
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory(), () -> tree, List::of);

    SubjectContext member =
        subjectWithTeamAndRules(
            FINANCE_TEAM_ID, "Finance", Entity.TEAM, "Finance", List.of(allowAll, teamOnlyDeny));
    PushdownPlan<OMQueryBuilder> plan = evaluator.evaluatePlan(member);
    String json = osJson(plan.query());

    assertTrue(plan.exact(), "Complete team member expansion must produce an exact search plan");
    assertTrue(json.contains(FINANCE_TEAM_ID.toString()), json);
    assertTrue(json.contains(RISK_SUBTEAM_ID.toString()), json);
    assertTrue(json.contains(USER_ID.toString()), json);
    assertTrue(json.contains(COLLEAGUE_ID.toString()), json);
  }

  @Test
  void compoundIsOwnerAndMatchTeamHandlesAllowDenyAndPolarityFlip() {
    TeamTree completeTree =
        namedSubtreeWithMembers(
            "Finance", Set.of(FINANCE_TEAM_ID, RISK_SUBTEAM_ID), Set.of(USER_ID, COLLEAGUE_ID));
    RBACConditionEvaluator exactEval =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), () -> completeTree, List::of);

    // ALLOW isOwner() && matchTeam() for member -> exact conjunction of OwnedBy and expanded
    // OwnerUnderTeams
    SubjectContext allowMember =
        subjectWithTeamAndRules(
            FINANCE_TEAM_ID,
            "Finance",
            Entity.TEAM,
            "Finance",
            List.of(rule(Rule.Effect.ALLOW, "isOwner() && matchTeam()")));
    PushdownPlan<OMQueryBuilder> allowPlan = exactEval.evaluatePlan(allowMember);
    String allowJson = osJson(allowPlan.query());
    assertTrue(allowPlan.exact(), "Complete members must keep isOwner() && matchTeam() exact");
    assertTrue(allowJson.contains("\"must\""), allowJson);
    assertTrue(allowJson.contains(USER_ID.toString()), allowJson);
    assertTrue(allowJson.contains(FINANCE_TEAM_ID.toString()), allowJson);
    assertTrue(allowJson.contains(COLLEAGUE_ID.toString()), allowJson);

    // ALLOW isOwner() && matchTeam() for outsider -> matchTeam() folds to FALSE -> match_none
    SubjectContext allowOutsider =
        subjectWithRules(
            Entity.TEAM, "Finance", List.of(rule(Rule.Effect.ALLOW, "isOwner() && matchTeam()")));
    assertTrue(
        exactEval.evaluateConditions(allowOutsider).isMatchNone(),
        "Outsider cannot satisfy isOwner() && matchTeam()");

    // DENY isOwner() && matchTeam() with truncated members -> flips OwnerUnderTeams to upper bound
    // (exists(owners.id)) so NOT(...) fails closed
    TeamTree truncatedTree = namedSubtreeTree("Finance", Set.of(FINANCE_TEAM_ID, RISK_SUBTEAM_ID));
    RBACConditionEvaluator truncatedEval =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), () -> truncatedTree, List::of);
    SubjectContext denyMember =
        subjectWithTeamAndRules(
            FINANCE_TEAM_ID,
            "Finance",
            Entity.TEAM,
            "Finance",
            List.of(
                rule(Rule.Effect.ALLOW, null), rule(Rule.Effect.DENY, "isOwner() && matchTeam()")));
    PushdownPlan<OMQueryBuilder> denyPlan = truncatedEval.evaluatePlan(denyMember);
    String denyJson = osJson(denyPlan.query());
    assertFalse(denyPlan.exact(), "Truncated member set must mark negated plan inexact");
    assertTrue(denyJson.contains("\"must_not\""), denyJson);
    assertTrue(denyJson.contains("\"exists\""), "Negated LOWER_BOUND must use exists upper bound");
  }

  @Test
  void isAdminUserAndIsBotUserRenderExactBooleanFiltersInSearch() {
    RBACConditionEvaluator osEval =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);
    RBACConditionEvaluator esEval =
        new RBACConditionEvaluator(
            new ElasticQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);
    SubjectContext denyAdminOrBot =
        subjectWithRules(
            Entity.ROLE,
            "UserViewer",
            List.of(
                rule(Rule.Effect.ALLOW, null),
                rule(Rule.Effect.DENY, "isAdminUser() || isBotUser()")));

    PushdownPlan<OMQueryBuilder> osPlan = osEval.evaluatePlan(denyAdminOrBot);
    PushdownPlan<OMQueryBuilder> esPlan = esEval.evaluatePlan(denyAdminOrBot);
    assertTrue(osPlan.exact());
    assertTrue(esPlan.exact());
    for (String json : List.of(osJson(osPlan.query()), esJson(esPlan.query()))) {
      assertTrue(json.contains("must_not"), json);
      assertTrue(json.contains("entityType"), json);
      assertTrue(json.contains("isAdmin"), json);
      assertTrue(json.contains("isBot"), json);
    }
  }

  @Test
  void noDomainMatchesOnlyDomainlessNonDomainDocuments() {
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);
    SubjectContext subject =
        subjectWithRules(Entity.ROLE, "Role", List.of(rule(Rule.Effect.ALLOW, "noDomain()")));

    String json = osJson(evaluator.evaluateConditions(subject));
    assertTrue(json.contains("must_not"), json);
    assertTrue(json.contains("domains.id"), json);
    assertTrue(json.contains("entityType"), json);
    assertTrue(json.contains(Entity.DOMAIN), json);
  }

  @Test
  void hasDomainMatchesSubdomainsByPrefixInAdditionToDomainId() {
    UUID financeId = UUID.randomUUID();
    EntityReference financeDomain =
        new EntityReference()
            .withId(financeId)
            .withType(Entity.DOMAIN)
            .withName("Finance")
            .withFullyQualifiedName("Finance");
    SubjectContext subject =
        subjectWithDomainAndRules(financeDomain, List.of(rule(Rule.Effect.ALLOW, "hasDomain()")));
    RBACConditionEvaluator osEval =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);
    RBACConditionEvaluator esEval =
        new RBACConditionEvaluator(
            new ElasticQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);

    for (String json :
        List.of(
            osJson(osEval.evaluateConditions(subject)),
            esJson(esEval.evaluateConditions(subject)))) {
      assertTrue(json.contains(financeId.toString()), "Exact domain id must be matched: " + json);
      assertTrue(json.contains("prefix"), "Sub-domains must be matched via prefix query: " + json);
      assertTrue(json.contains("Finance."), "Sub-domain prefix must carry FQN delimiter: " + json);
    }
  }

  @Test
  void vectorTargetMatchesSubdomainChunksByStoredAndLowercasedPrefix() {
    final String json = domainPrefixJson("Finance", true);

    assertEquals(1, countOccurrences(json, FQN_PREFIX_STORED), json);
    assertEquals(1, countOccurrences(json, FQN_PREFIX_LOWER), json);
    assertTrue(
        prefixSiblingGroups(json).stream()
            .anyMatch(
                g ->
                    !g.insideMustNot()
                        && g.values()
                            .containsAll(List.of(STORED_DOMAIN_PREFIX, LOWERCASED_DOMAIN_PREFIX))),
        "Stored and lowercased prefixes must be alternatives of one OR: " + json);
  }

  @Test
  void vectorTargetDenyOnDomainExcludesSubdomainChunksByStoredAndLowercasedPrefix() {
    final String json = domainPrefixJson("Finance", true, Rule.Effect.DENY);

    assertEquals(1, countOccurrences(json, FQN_PREFIX_STORED), json);
    assertEquals(1, countOccurrences(json, FQN_PREFIX_LOWER), json);
    final List<PrefixGroup> groups = prefixSiblingGroups(json);
    assertTrue(
        groups.stream()
            .anyMatch(
                g ->
                    g.insideMustNot()
                        && g.values()
                            .containsAll(List.of(STORED_DOMAIN_PREFIX, LOWERCASED_DOMAIN_PREFIX))),
        "Both prefixes must sit in the OR inside the negated clause: " + json);
    assertTrue(
        groups.stream()
            .noneMatch(g -> !g.insideMustNot() && g.values().contains(STORED_DOMAIN_PREFIX)),
        "The stored prefix must not be outside the negated clause: " + json);
  }

  @Test
  void entityTargetKeepsOnlyLowercasedDomainEntityPrefix() {
    final String json = domainPrefixJson("Finance", false);

    assertEquals(1, countOccurrences(json, FQN_PREFIX_LOWER), json);
    assertEquals(0, countOccurrences(json, FQN_PREFIX_STORED), json);
  }

  @Test
  void vectorTargetAddsNoDuplicatePrefixForLowercaseParentDomain() {
    final String json = domainPrefixJson("finance", true);

    assertEquals(1, countOccurrences(json, FQN_PREFIX_LOWER), json);
  }

  private static String fqnPrefixClause(final String prefix) {
    return "\"" + FULLY_QUALIFIED_NAME + "\":{\"" + VALUE + "\":\"" + prefix + "\"";
  }

  private static String domainPrefixJson(final String domainName, final boolean vector) {
    return domainPrefixJson(domainName, vector, Rule.Effect.ALLOW);
  }

  private record PrefixGroup(boolean insideMustNot, List<String> values) {}

  private static List<PrefixGroup> prefixSiblingGroups(final String json) {
    final List<PrefixGroup> groups = new ArrayList<>();
    collectPrefixGroups(JsonUtils.readTree(json), false, groups);
    return groups;
  }

  private static void collectPrefixGroups(
      final JsonNode node, final boolean insideMustNot, final List<PrefixGroup> out) {
    if (node.isObject()) {
      node.fields()
          .forEachRemaining(
              e -> {
                final boolean inside = insideMustNot || MUST_NOT.equals(e.getKey());
                if (SHOULD.equals(e.getKey()) && e.getValue().isArray()) {
                  out.add(new PrefixGroup(inside, prefixValues(e.getValue())));
                }
                collectPrefixGroups(e.getValue(), inside, out);
              });
    } else if (node.isArray()) {
      node.forEach(c -> collectPrefixGroups(c, insideMustNot, out));
    }
  }

  private static List<String> prefixValues(final JsonNode shouldArray) {
    final List<String> values = new ArrayList<>();
    shouldArray.forEach(
        c -> {
          final JsonNode v = c.path(PREFIX).path(FULLY_QUALIFIED_NAME).path(VALUE);
          if (v.isTextual()) {
            values.add(v.asText());
          }
        });
    return values;
  }

  private static String domainPrefixJson(
      final String domainName, final boolean vector, final Rule.Effect effect) {
    final EntityReference domain =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DOMAIN)
            .withName(domainName)
            .withFullyQualifiedName(domainName);
    final SubjectContext subject =
        subjectWithDomainAndRules(domain, List.of(rule(effect, "hasDomain()")));
    final SearchPolicyPushdown.Target target =
        vector
            ? SearchPolicyPushdown.Target.VECTOR_INDEX
            : SearchPolicyPushdown.Target.ENTITY_INDEX;
    final RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(),
            target,
            vector,
            SearchPolicyPushdownTest::emptyTree,
            List::of);
    return osJson(evaluator.evaluateConditions(subject));
  }

  private static int countOccurrences(final String haystack, final String needle) {
    return haystack.split(Pattern.quote(needle), -1).length - 1;
  }

  @Test
  void userSelfOwnershipIsEnforcedForNoOwnerAndIsOwnerInSearch() {
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);

    SubjectContext allowNoOwner =
        subjectWithRules(Entity.ROLE, "Role", List.of(rule(Rule.Effect.ALLOW, "noOwner()")));
    String noOwnerJson = osJson(evaluator.evaluateConditions(allowNoOwner));
    assertTrue(noOwnerJson.contains("must_not"), noOwnerJson);
    assertTrue(noOwnerJson.contains("owners.id"), noOwnerJson);
    assertTrue(noOwnerJson.contains("\"entityType\""), noOwnerJson);
    assertTrue(noOwnerJson.contains("\"" + Entity.USER + "\""), noOwnerJson);

    SubjectContext allowIsOwner =
        subjectWithRules(Entity.ROLE, "Role", List.of(rule(Rule.Effect.ALLOW, "isOwner()")));
    String isOwnerJson = osJson(evaluator.evaluateConditions(allowIsOwner));
    assertTrue(isOwnerJson.contains("owners.id"), isOwnerJson);
    assertTrue(isOwnerJson.contains("id.keyword"), isOwnerJson);
    assertTrue(isOwnerJson.contains(USER_ID.toString()), isOwnerJson);
    assertTrue(isOwnerJson.contains("\"" + Entity.USER + "\""), isOwnerJson);
  }

  @Test
  void emptyRuleResourcesFailsClosedToMatchNone() {
    CompiledRule emptyResourcesAllow =
        new CompiledRule(
            new Rule()
                .withName("empty-resources")
                .withEffect(Rule.Effect.ALLOW)
                .withResources(List.of())
                .withOperations(List.of(MetadataOperation.VIEW_BASIC)));
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);
    SubjectContext subject = subjectWithRules(Entity.ROLE, "Role", List.of(emptyResourcesAllow));

    assertTrue(
        evaluator.evaluateConditions(subject).isMatchNone(),
        "ALLOW rule with empty resources must fail closed to match_none");
  }

  @Test
  void organizationAndTruncatedOwningTeamDenyBoundToTeamOwnersNotMatchNone() {
    UUID orgId = UUID.fromString("00000000-0000-0000-0000-000000000099");
    TeamTree orgAndHugeTree =
        new TeamTree() {
          @Override
          public TeamSubtree subtreeOf(String teamName) {
            return new TeamSubtree(Set.of(), true);
          }

          @Override
          public TeamSubtree subtreeOf(UUID teamId) {
            return orgId.equals(teamId)
                ? new TeamSubtree(Set.of(), false, true)
                : new TeamSubtree(Set.of(), false, false);
          }
        };
    SubjectContext subject =
        subjectWithRules(Entity.ROLE, "BotRole", List.of(rule(Rule.Effect.ALLOW, null)));

    // Organization owning-team deny: exact negation of owners.type=team (does NOT collapse to
    // match_none)
    RBACConditionEvaluator orgEval =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(),
            () -> orgAndHugeTree,
            () ->
                List.of(
                    new TeamDenies(
                        orgId, Entity.ORGANIZATION_NAME, List.of(rule(Rule.Effect.DENY, null)))));
    PushdownPlan<OMQueryBuilder> orgPlan = orgEval.evaluatePlan(subject);
    String orgJson = osJson(orgPlan.query());
    assertTrue(orgPlan.exact(), "Organization owning-team deny must be exact via AnyTeamOwner");
    assertFalse(orgPlan.query().isMatchNone(), "Unowned and user-owned docs must remain readable");
    assertTrue(orgJson.contains("must_not"), orgJson);
    assertTrue(orgJson.contains("owners.type"), orgJson);
    assertTrue(orgJson.contains("\"" + Entity.TEAM + "\""), orgJson);

    // Truncated owning-team deny: inexact negation of owners.type=team
    RBACConditionEvaluator hugeEval =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(),
            () -> orgAndHugeTree,
            () ->
                List.of(
                    new TeamDenies(
                        FINANCE_TEAM_ID, "Huge", List.of(rule(Rule.Effect.DENY, null)))));
    PushdownPlan<OMQueryBuilder> hugePlan = hugeEval.evaluatePlan(subject);
    String hugeJson = osJson(hugePlan.query());
    assertFalse(hugePlan.exact(), "Truncated owning-team subtree must be marked inexact");
    assertFalse(
        hugePlan.query().isMatchNone(), "Truncated team deny must not collapse to match_none");
    assertTrue(hugeJson.contains("owners.type"), hugeJson);
  }

  @Test
  void impersonationConditionsFoldToConstantsInSearch() {
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);
    CompiledRule allowAll = rule(Rule.Effect.ALLOW, null);
    CompiledRule denyWhenImpersonatedByMcp =
        rule(Rule.Effect.DENY, "isImpersonated() && impersonatedBy('McpApplicationBot')");
    SubjectContext subject =
        subjectWithRules(Entity.ROLE, "Role", List.of(allowAll, denyWhenImpersonatedByMcp));

    // Direct caller (not impersonated): deny folds to FALSE -> match_all
    assertTrue(
        evaluator.evaluateConditions(subject).isMatchAll(),
        "Non-impersonated caller must not trigger impersonation deny");

    // Impersonated by McpApplicationBot: deny folds to TRUE -> match_none
    ImpersonationContext.setImpersonatedBy("McpApplicationBot");
    assertTrue(
        evaluator.evaluateConditions(subject).isMatchNone(),
        "Impersonated caller matching impersonatedBy must fail closed");
  }

  @Test
  void untranslatedFunctionAndEmptyPoliciesFailClosedInLowerBoundMode() {
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(
            new OpenSearchQueryBuilderFactory(), SearchPolicyPushdownTest::emptyTree, List::of);

    // Empty policies -> match_none (was previously match_all!)
    SubjectContext noPolicies = subjectWithRules(Entity.ROLE, "Empty", List.of());
    assertTrue(
        evaluator.evaluateConditions(noPolicies).isMatchNone(),
        "Empty policies must fail closed to match_none");

    // Untranslated condition in ALLOW -> LOWER_BOUND = FALSE -> match_none (never widens to
    // match_all)
    SubjectContext unknownAllow =
        subjectWithRules(
            Entity.ROLE, "Role", List.of(rule(Rule.Effect.ALLOW, "matchAnySource('dbt')")));
    assertTrue(
        evaluator.evaluateConditions(unknownAllow).isMatchNone(),
        "Untranslated ALLOW condition must fail closed to match_none");

    // Untranslated condition in DENY -> NOT(UPPER_BOUND=TRUE) = FALSE -> match_none (never drops
    // deny)
    SubjectContext unknownDeny =
        subjectWithRules(
            Entity.ROLE,
            "Role",
            List.of(
                rule(Rule.Effect.ALLOW, null), rule(Rule.Effect.DENY, "matchAnySource('dbt')")));
    assertTrue(
        evaluator.evaluateConditions(unknownDeny).isMatchNone(),
        "Untranslated DENY condition must fail closed to match_none");
  }

  private static CompiledRule rule(Rule.Effect effect, String condition) {
    return new CompiledRule(
        new Rule()
            .withName("rule")
            .withEffect(effect)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition(condition));
  }

  private static SubjectContext subjectWithRules(
      String policyEntityType, String policyEntityName, List<CompiledRule> rules) {
    return buildSubject(null, null, null, policyEntityType, policyEntityName, rules);
  }

  private static SubjectContext subjectWithTeamAndRules(
      UUID teamId,
      String teamName,
      String policyEntityType,
      String policyEntityName,
      List<CompiledRule> rules) {
    return buildSubject(teamId, teamName, null, policyEntityType, policyEntityName, rules);
  }

  private static SubjectContext subjectWithDomainAndRules(
      EntityReference domain, List<CompiledRule> rules) {
    return buildSubject(null, null, domain, Entity.ROLE, "DomainRole", rules);
  }

  private static SubjectContext buildSubject(
      UUID teamId,
      String teamName,
      EntityReference domain,
      String policyEntityType,
      String policyEntityName,
      List<CompiledRule> rules) {
    User user = new User().withId(USER_ID).withName("alice");
    if (teamId != null) {
      user.withTeams(
          List.of(new EntityReference().withId(teamId).withType(Entity.TEAM).withName(teamName)));
    }
    if (domain != null) {
      user.withDomains(List.of(domain));
    }

    SubjectContext.PolicyContext policyContext = mock(SubjectContext.PolicyContext.class);
    when(policyContext.getEntityType()).thenReturn(policyEntityType);
    when(policyContext.getEntityName()).thenReturn(policyEntityName);
    when(policyContext.getRules()).thenReturn(rules);

    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(user);
    when(subject.getPolicies(any())).thenAnswer(invocation -> List.of(policyContext).iterator());
    return subject;
  }

  private static TeamTree emptyTree() {
    return new TeamTree() {
      @Override
      public TeamSubtree subtreeOf(String teamName) {
        return new TeamSubtree(Set.of(), true);
      }

      @Override
      public TeamSubtree subtreeOf(UUID teamId) {
        return new TeamSubtree(Set.of(teamId), true);
      }
    };
  }

  private static TeamTree subtreeTree(UUID rootId, Set<UUID> subtree) {
    return new TeamTree() {
      @Override
      public TeamSubtree subtreeOf(String teamName) {
        return new TeamSubtree(Set.of(), true);
      }

      @Override
      public TeamSubtree subtreeOf(UUID teamId) {
        return rootId.equals(teamId)
            ? new TeamSubtree(subtree, true)
            : new TeamSubtree(Set.of(teamId), true);
      }
    };
  }

  private static TeamTree namedSubtreeTree(String rootName, Set<UUID> subtree) {
    return new TeamTree() {
      @Override
      public TeamSubtree subtreeOf(String teamName) {
        return rootName.equals(teamName)
            ? new TeamSubtree(subtree, true)
            : new TeamSubtree(Set.of(), true);
      }

      @Override
      public TeamSubtree subtreeOf(UUID teamId) {
        return new TeamSubtree(Set.of(teamId), true);
      }
    };
  }

  private static TeamTree namedSubtreeWithMembers(
      String rootName, Set<UUID> subtree, Set<UUID> members) {
    return new TeamTree() {
      @Override
      public TeamSubtree subtreeOf(String teamName) {
        return rootName.equals(teamName)
            ? new TeamSubtree(subtree, true)
            : new TeamSubtree(Set.of(), true);
      }

      @Override
      public TeamSubtree subtreeOf(UUID teamId) {
        return new TeamSubtree(Set.of(teamId), true);
      }

      @Override
      public TeamMembers membersOf(Set<UUID> teamIds) {
        return new TeamMembers(members, true);
      }
    };
  }

  private static String osJson(OMQueryBuilder query) {
    return ((OpenSearchQueryBuilder) query).build().toJsonString();
  }

  private static String esJson(OMQueryBuilder query) {
    return ((ElasticQueryBuilder) query).build().toString();
  }
}
