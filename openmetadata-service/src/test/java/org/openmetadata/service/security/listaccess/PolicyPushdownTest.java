package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.Function;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.listaccess.RowPredicate.AnyTeamOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.ApproxReason;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.listaccess.ValueSource.Own;
import org.openmetadata.service.security.listaccess.ValueSource.Self;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.RuleEvaluator;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Verifies the shared {@link RowPredicate} compiler and {@link PolicyPushdown} contract across SQL
 * and Fuseki renderers, and guards that every {@link RuleEvaluator} {@code @Function} is mapped in
 * {@link ConditionTranslator}.
 */
class PolicyPushdownTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID RISK_TEAM_ID = UUID.fromString("00000000-0000-0000-0000-000000000009");
  private static final RowStorage TABLE_STORAGE =
      new RowStorage(
          Entity.TABLE, "table_entity", "fqnHash", new Own(), new Own(), new Own(), true);

  @Test
  void everyRuleEvaluatorFunctionIsMappedInConditionTranslator() {
    Set<String> ruleEvaluatorFunctions =
        Arrays.stream(RuleEvaluator.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(Function.class))
            .map(method -> method.getAnnotation(Function.class).name())
            .collect(Collectors.toSet());

    Set<String> translatedFunctions =
        Arrays.stream(ConditionTranslator.ConditionFunction.values())
            .map(ConditionTranslator.ConditionFunction::functionName)
            .collect(Collectors.toSet());

    assertEquals(
        ruleEvaluatorFunctions,
        translatedFunctions,
        "Every @Function in RuleEvaluator must be mapped in ConditionTranslator.ConditionFunction");
  }

  /** A read changes no labels, so a deny on the labels a write changes filters no row out. */
  @Test
  void aDenyOnChangedLabelsFiltersNoRowOutOfAList() {
    ListTarget tables =
        new ListTarget(Entity.TABLE, List.of(MetadataOperation.VIEW_BASIC), TABLE_STORAGE);
    Caller allowOnly =
        stubCaller(List.of(new PolicyRules(Entity.ROLE, "Reader", List.of(allow(null)))));
    Caller guarded =
        stubCaller(
            List.of(
                new PolicyRules(
                    Entity.ROLE,
                    "Reader",
                    List.of(allow(null), deny("matchAnyClassification('PersonalData')")))));

    RowFilter expected = new RowFilterCompiler(allowOnly, emptyTree(), List.of()).compile(tables);
    RowFilter compiled = new RowFilterCompiler(guarded, emptyTree(), List.of()).compile(tables);

    assertEquals(expected, compiled);
  }

  @Test
  void sqlPushdownRendersMatchAnyDomainAsExactHashMatchWithoutSubdomainPrefix() {
    Caller caller =
        stubCaller(
            List.of(
                new PolicyRules(
                    Entity.ROLE, "DomainRole", List.of(allow("matchAnyDomain('Finance')")))));
    RowFilter compiled =
        new RowFilterCompiler(caller, emptyTree(), List.of())
            .compile(
                new ListTarget(Entity.TABLE, List.of(MetadataOperation.VIEW_BASIC), TABLE_STORAGE));

    assertTrue(compiled.exact(), "matchAnyDomain must produce an exact SQL plan on covered types");
    RowFilter.Where where = (RowFilter.Where) compiled;
    PushdownPlan<String> plan =
        SqlRowFilterRenderer.pushdownFor(TABLE_STORAGE, "table_entity")
            .render(where.predicate(), Bound.UPPER_BOUND);

    assertTrue(plan.exact());
    assertTrue(plan.query().contains("IN ('"), "ExactDomains must render exact IN hash check");
    assertFalse(plan.query().contains("LIKE '"), "matchAnyDomain must not match sub-domains");
  }

  @Test
  void fusekiRendererSerializesOwningTeamDenyAndTagDenyIntoCanonicalJsonAst() throws Exception {
    CompiledRule allowAll = allow(null);
    CompiledRule denyPii = deny("matchAnyTag('PII.Sensitive')");
    CompiledRule riskDeny = deny(null);
    Caller caller =
        stubCaller(
            List.of(new PolicyRules(Entity.ROLE, "DataConsumer", List.of(allowAll, denyPii))));
    List<TeamDenies> teamDenies = List.of(new TeamDenies(RISK_TEAM_ID, "Risk", List.of(riskDeny)));

    RowFilter compiled =
        new RowFilterCompiler(caller, emptyTree(), teamDenies)
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    RowFilter.Where where = (RowFilter.Where) compiled;

    PushdownPlan<String> plan =
        new FusekiPolicyAstRenderer().render(where.predicate(), Bound.LOWER_BOUND);
    assertTrue(plan.exact());

    JsonNode root = MAPPER.readTree(plan.query());
    assertEquals("AND", root.get("op").asText());
    assertTrue(plan.query().contains("\"family\":\"tag\""));
    assertTrue(plan.query().contains("\"value\":\"PII.Sensitive\""));
    assertTrue(plan.query().contains("\"family\":\"owner\""));
    assertTrue(plan.query().contains(RISK_TEAM_ID.toString()));
  }

  @Test
  void fusekiRendererAppliesPolarityAwareBoundsToUnknownConditions() {
    FusekiPolicyAstRenderer renderer = new FusekiPolicyAstRenderer();
    RowPredicate unknown = RowPredicate.unknown(ApproxReason.UNTRANSLATED_CONDITION);

    PushdownPlan<String> positiveLower = renderer.render(unknown, Bound.LOWER_BOUND);
    PushdownPlan<String> negatedLower =
        renderer.render(RowPredicate.not(unknown), Bound.LOWER_BOUND);
    PushdownPlan<String> positiveUpper = renderer.render(unknown, Bound.UPPER_BOUND);

    assertFalse(positiveLower.exact());
    assertEquals("{\"op\":\"FALSE\"}", positiveLower.query(), "Positive LOWER_BOUND fails closed");
    assertEquals(
        "{\"op\":\"NOT\",\"child\":{\"op\":\"TRUE\"}}",
        negatedLower.query(),
        "Negated LOWER_BOUND takes upper bound so NOT(TRUE) fails closed");
    assertEquals("{\"op\":\"TRUE\"}", positiveUpper.query(), "Positive UPPER_BOUND stays superset");
  }

  @Test
  void compoundIsOwnerAndMatchTeamCompilesExactlyForSqlAndFuseki() {
    UUID colleagueId = UUID.fromString("00000000-0000-0000-0000-000000000003");
    TeamTree tree =
        new TeamTree() {
          @Override
          public TeamSubtree subtreeOf(String teamName) {
            return "Engineering".equals(teamName)
                ? new TeamSubtree(Set.of(TEAM_ID, RISK_TEAM_ID), true)
                : new TeamSubtree(Set.of(), true);
          }

          @Override
          public TeamSubtree subtreeOf(UUID teamId) {
            return new TeamSubtree(Set.of(teamId), true);
          }

          @Override
          public TeamMembers membersOf(Set<UUID> teamIds) {
            return new TeamMembers(Set.of(USER_ID, colleagueId), true);
          }
        };
    Caller caller =
        stubCallerInTeam(
            "Engineering",
            List.of(
                new PolicyRules(
                    Entity.TEAM, "Engineering", List.of(allow("isOwner() && matchTeam()")))));

    // SQL: exact plan combining OwnedBy and OwnerUnderTeams
    RowFilter sqlFilter =
        new RowFilterCompiler(caller, tree, List.of())
            .compile(
                new ListTarget(Entity.TABLE, List.of(MetadataOperation.VIEW_BASIC), TABLE_STORAGE));
    assertTrue(sqlFilter.exact());
    PushdownPlan<String> sqlPlan =
        SqlRowFilterRenderer.pushdownFor(TABLE_STORAGE, "table_entity")
            .render(((RowFilter.Where) sqlFilter).predicate(), Bound.UPPER_BOUND);
    assertTrue(sqlPlan.exact());
    assertTrue(sqlPlan.query().contains(" AND "), sqlPlan.query());

    // Fuseki: exact plan with team subtree + member users expanded
    RowFilter crossResource =
        new RowFilterCompiler(caller, tree, List.of())
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    PushdownPlan<String> fusekiPlan =
        new FusekiPolicyAstRenderer()
            .render(((RowFilter.Where) crossResource).predicate(), Bound.LOWER_BOUND);
    assertTrue(fusekiPlan.exact(), "Complete team members must keep Fuseki AST exact");
    assertTrue(fusekiPlan.query().contains(colleagueId.toString()), fusekiPlan.query());
    assertTrue(fusekiPlan.query().contains(RISK_TEAM_ID.toString()), fusekiPlan.query());
  }

  @AfterEach
  void clearCache() {
    PolicyPushdownCache.invalidateAll();
  }

  @Test
  void fusekiRendererSerializesIsAdminUserAndIsBotUserExactly() {
    Caller caller =
        stubCaller(
            List.of(
                new PolicyRules(
                    Entity.ROLE,
                    "Viewer",
                    List.of(allow(null), deny("isAdminUser() || isBotUser()")))));
    RowFilter compiled =
        new RowFilterCompiler(caller, emptyTree(), List.of())
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    PushdownPlan<String> plan =
        new FusekiPolicyAstRenderer()
            .render(((RowFilter.Where) compiled).predicate(), Bound.LOWER_BOUND);

    assertTrue(plan.exact());
    assertTrue(plan.query().contains("\"family\":\"isAdmin\""), plan.query());
    assertTrue(plan.query().contains("\"family\":\"isBot\""), plan.query());
    assertTrue(plan.query().contains("\"value\":\"user\""), plan.query());
  }

  @Test
  void fusekiRendererNormalizesServiceTypeAndEnvironmentCaseInsensitively() {
    Caller caller =
        stubCaller(
            List.of(
                new PolicyRules(
                    Entity.ROLE,
                    "Viewer",
                    List.of(
                        allow(null),
                        deny(
                            "matchAnyServiceType('Snowflake', 'snowflake')"
                                + " || matchAnyServiceEnvironment('Production', 'PRODUCTION')")))));
    RowFilter compiled =
        new RowFilterCompiler(caller, emptyTree(), List.of())
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    PushdownPlan<String> plan =
        new FusekiPolicyAstRenderer()
            .render(((RowFilter.Where) compiled).predicate(), Bound.LOWER_BOUND);

    assertTrue(plan.exact());
    assertTrue(
        plan.query().contains("{\"op\":\"ATTR\",\"family\":\"svcType\",\"value\":\"snowflake\"}"),
        plan.query());
    assertTrue(
        plan.query().contains("{\"op\":\"ATTR\",\"family\":\"svcEnv\",\"value\":\"production\"}"),
        plan.query());
    assertFalse(plan.query().contains("Snowflake"), plan.query());
    assertFalse(plan.query().contains("Production"), plan.query());
  }

  @Test
  void anyTeamOwnerRendersForSqlOwnSelfAndFuseki() {
    RowStorage userStorage =
        new RowStorage(
            Entity.USER, "user_entity", "nameHash", new Self(), new Own(), new Own(), false);

    PushdownPlan<String> tableSql =
        SqlRowFilterRenderer.pushdownFor(TABLE_STORAGE, "table_entity")
            .render(new AnyTeamOwner(), Bound.UPPER_BOUND);
    assertTrue(tableSql.exact());
    assertTrue(tableSql.query().contains("fromEntity = 'team'"), tableSql.query());

    PushdownPlan<String> userSql =
        SqlRowFilterRenderer.pushdownFor(userStorage, "user_entity")
            .render(new AnyTeamOwner(), Bound.UPPER_BOUND);
    assertTrue(userSql.exact());
    assertEquals("FALSE", userSql.query());

    PushdownPlan<String> fuseki =
        new FusekiPolicyAstRenderer().render(new AnyTeamOwner(), Bound.LOWER_BOUND);
    assertTrue(fuseki.exact());
    assertEquals("{\"op\":\"ATTR\",\"family\":\"ownerType\",\"value\":\"team\"}", fuseki.query());
  }

  @Test
  void listAccessForFusekiShortCircuitsAdminsAndHandlesAllRowFilterVariants() {
    SubjectContext admin = mock(SubjectContext.class);
    when(admin.isAdmin()).thenReturn(true);

    PushdownPlan<String> adminPlan =
        ListAccess.forFuseki(admin, List.of(MetadataOperation.VIEW_BASIC), true);
    assertTrue(adminPlan.exact());
    assertEquals("{\"op\":\"TRUE\"}", adminPlan.query());

    Caller caller =
        stubCaller(List.of(new PolicyRules(Entity.ROLE, "Viewer", List.of(allow("isOwner()")))));
    RowFilter whereFilter =
        new RowFilterCompiler(caller, emptyTree(), List.of())
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));
    RowFilter noRowsFilter =
        new RowFilterCompiler(stubCaller(List.of()), emptyTree(), List.of())
            .compileForAllResources(List.of(MetadataOperation.VIEW_BASIC));

    assertEquals("{\"op\":\"TRUE\"}", ListAccess.renderFuseki(RowFilter.ALL_ROWS, false).query());
    assertEquals("{\"op\":\"FALSE\"}", ListAccess.renderFuseki(noRowsFilter, false).query());
    assertTrue(ListAccess.renderFuseki(whereFilter, false).query().contains(USER_ID.toString()));
  }

  /** A plan that refers to teams by id must never reach a Fuseki that only knows version 1. */
  @Test
  void fusekiPlansForEachProtocolVersionAreCachedApart() {
    List<MetadataOperation> operations = List.of(MetadataOperation.VIEW_BASIC);

    assertEquals("fuseki:ViewBasic", ListAccess.fusekiCacheScope(operations, false));
    assertEquals("fuseki:v2:ViewBasic", ListAccess.fusekiCacheScope(operations, true));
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

  private static Caller stubCaller(List<PolicyRules> policies) {
    return stubCallerInTeam(null, policies);
  }

  private static Caller stubCallerInTeam(String memberOfTeam, List<PolicyRules> policies) {
    return new Caller() {
      @Override
      public UUID userId() {
        return USER_ID;
      }

      @Override
      public boolean isAdmin() {
        return false;
      }

      @Override
      public Set<UUID> selfAndDirectTeams() {
        return Set.of(USER_ID, TEAM_ID);
      }

      @Override
      public Set<String> domainFqns() {
        return Set.of("Marketing");
      }

      @Override
      public boolean isUnderTeam(String teamName) {
        return memberOfTeam != null && memberOfTeam.equals(teamName);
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
        return Set.of(TEAM_ID);
      }

      @Override
      public List<PolicyRules> policies() {
        return policies;
      }
    };
  }
}
