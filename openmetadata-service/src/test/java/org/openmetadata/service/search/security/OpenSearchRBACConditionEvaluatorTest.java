package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.util.TestUtils.assertFieldDoesNotExist;
import static org.openmetadata.service.util.TestUtils.assertFieldExists;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.TeamGraphFixture;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;

class OpenSearchRBACConditionEvaluatorTest {

  private RBACConditionEvaluator evaluator;
  private User mockUser;
  private SubjectContext mockSubjectContext;
  private SearchRepository previousSearchRepository;

  /** The caller's inherited roles and team ancestry come from the relationship graph. */
  @BeforeAll
  static void installTeamGraph() {
    TeamRepository teamRepository = mock(TeamRepository.class);
    RoleRepository roleRepository = mock(RoleRepository.class);
    Entity.registerEntity(Team.class, Entity.TEAM, teamRepository);
    Entity.registerEntity(Role.class, Entity.ROLE, roleRepository);
    TeamGraphFixture.install();
    TeamGraphFixture.stubReferences(teamRepository, Entity.TEAM);
    TeamGraphFixture.stubReferences(roleRepository, Entity.ROLE);
  }

  private static EntityReference reference(String entityType, String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(entityType).withName(name);
  }

  @BeforeEach
  public void setUp() {
    previousSearchRepository = Entity.getSearchRepository();
    QueryBuilderFactory queryBuilderFactory = new OpenSearchQueryBuilderFactory();
    evaluator =
        new RBACConditionEvaluator(
            queryBuilderFactory, TeamGraphFixture::emptyOwningTeamTree, List::of);

    SearchRepository mockSearchRepository = mock(SearchRepository.class);
    when(mockSearchRepository.getIndexOrAliasName(anyString()))
        .thenAnswer(invocation -> invocation.getArgument(0).toString().toLowerCase());
    when(mockSearchRepository.getChildIndexAliases(anyString()))
        .thenReturn(Collections.emptyList());
    Entity.setSearchRepository(mockSearchRepository);
  }

  @AfterEach
  public void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
  }

  @AfterAll
  static void tearDownTeamGraph() {
    SearchRepository previousSearchRepository = Entity.getSearchRepository();
    try {
      TeamGraphFixture.uninstall();
    } finally {
      Entity.setSearchRepository(previousSearchRepository);
    }
  }

  private void setupMockPolicies(String expression, String effect) {
    // Mock the user
    mockUser = mock(User.class);
    EntityReference mockUserReference = mock(EntityReference.class);
    when(mockUser.getEntityReference()).thenReturn(mockUserReference);
    when(mockUserReference.getId()).thenReturn(UUID.randomUUID());
    when(mockUser.getId()).thenReturn(UUID.randomUUID());
    when(mockUser.getName()).thenReturn("testUser");

    // Mock the policy context and rules
    SubjectContext.PolicyContext mockPolicyContext = mock(SubjectContext.PolicyContext.class);
    when(mockPolicyContext.getPolicyName()).thenReturn("TestPolicy");

    CompiledRule mockRule = mock(CompiledRule.class);
    when(mockRule.getResources()).thenReturn(List.of("All"));
    when(mockRule.getOperations())
        .thenReturn(List.of(MetadataOperation.VIEW_BASIC)); // Mock operation
    when(mockRule.getCondition()).thenReturn(expression);

    // Mock the effect of the rule (ALLOW/DENY)
    CompiledRule.Effect mockEffect = CompiledRule.Effect.valueOf(effect.toUpperCase());
    when(mockRule.getEffect()).thenReturn(mockEffect);

    when(mockPolicyContext.getRules()).thenReturn(List.of(mockRule));

    // Mock the subject context with this policy
    mockSubjectContext = mock(SubjectContext.class);
    when(mockSubjectContext.getPolicies(any())).thenReturn(List.of(mockPolicyContext).iterator());
    when(mockSubjectContext.user()).thenReturn(mockUser);
  }

  private void setupAllowAllWithDeny(String denyCondition) {
    setupMockPolicies(denyCondition, "DENY");
    List<CompiledRule> rules =
        List.of(viewBasicRule("", "ALLOW"), viewBasicRule(denyCondition, "DENY"));
    SubjectContext.PolicyContext policyContext = mock(SubjectContext.PolicyContext.class);
    when(policyContext.getPolicyName()).thenReturn("TestPolicy");
    when(policyContext.getRules()).thenReturn(rules);
    when(mockSubjectContext.getPolicies(any())).thenReturn(List.of(policyContext).iterator());
  }

  private static CompiledRule viewBasicRule(String condition, String effect) {
    CompiledRule rule = mock(CompiledRule.class);
    when(rule.getResources()).thenReturn(List.of("All"));
    when(rule.getOperations()).thenReturn(List.of(MetadataOperation.VIEW_BASIC));
    when(rule.getCondition()).thenReturn(condition);
    when(rule.getEffect()).thenReturn(CompiledRule.Effect.valueOf(effect));
    return rule;
  }

  /**
   * One evaluator compiles every caller's conditions. A second caller's request that runs while the
   * first is mid-compilation must not make the first compile {@code isOwner()} against the second
   * caller's identity - the result is cached under the first caller's key.
   */
  @Test
  void callerCompiledMidwayThroughAnotherCallerKeepsItsOwnIdentity() throws Exception {
    User first = ownerUser();
    User second = ownerUser();
    CountDownLatch firstMidCompilation = new CountDownLatch(1);
    CountDownLatch secondCompiled = new CountDownLatch(1);
    SubjectContext firstSubject =
        ownerRuleSubject(
            first,
            () -> {
              firstMidCompilation.countDown();
              assertTrue(secondCompiled.await(10, TimeUnit.SECONDS), "second caller never ran");
            });
    SubjectContext secondSubject = ownerRuleSubject(second, () -> {});

    AtomicReference<OMQueryBuilder> firstQuery = new AtomicReference<>();
    Thread firstCaller =
        new Thread(() -> firstQuery.set(evaluator.evaluateConditions(firstSubject)));
    firstCaller.start();
    assertTrue(firstMidCompilation.await(10, TimeUnit.SECONDS), "first caller never started");
    evaluator.evaluateConditions(secondSubject);
    secondCompiled.countDown();
    firstCaller.join(TimeUnit.SECONDS.toMillis(10));

    String compiled = ((OpenSearchQueryBuilder) firstQuery.get()).build().toJsonString();
    assertTrue(compiled.contains(first.getId().toString()), compiled);
    assertFalse(compiled.contains(second.getId().toString()), compiled);
  }

  private static User ownerUser() {
    User user = mock(User.class);
    UUID id = UUID.randomUUID();
    when(user.getId()).thenReturn(id);
    when(user.getEntityReference())
        .thenReturn(new EntityReference().withId(id).withType(Entity.USER));
    return user;
  }

  /** A subject whose one rule is {@code isOwner()}; {@code onCondition} runs as it is compiled. */
  private static SubjectContext ownerRuleSubject(User user, ThrowingRunnable onCondition)
      throws Exception {
    CompiledRule rule = mock(CompiledRule.class);
    when(rule.getResources()).thenReturn(List.of("All"));
    when(rule.getOperations()).thenReturn(List.of(MetadataOperation.VIEW_BASIC));
    when(rule.getEffect()).thenReturn(CompiledRule.Effect.ALLOW);
    when(rule.getCondition())
        .thenAnswer(
            invocation -> {
              onCondition.run();
              return "isOwner()";
            });
    SubjectContext.PolicyContext policy = mock(SubjectContext.PolicyContext.class);
    when(policy.getRules()).thenReturn(List.of(rule));
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(user);
    when(subject.getPolicies(any())).thenAnswer(invocation -> List.of(policy).iterator());
    return subject;
  }

  @FunctionalInterface
  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  @Test
  void testOpenSearchSimpleRoleAndTagMatching() {
    setupMockPolicies("hasAnyRole('Admin') && matchAnyTag('Finance', 'Confidential')", "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext, "$..bool.should[?(@.term['tags.tagFQN'].value=='Finance')]", "Finance tag");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['tags.tagFQN'].value=='Confidential')]",
        "Confidential tag");
    assertFieldDoesNotExist(jsonContext, "$..must_not", "role satisfied must not deny");
  }

  @Test
  void testOpenSearchRoleAndDomainCheck() {
    setupMockPolicies("hasAnyRole('DataSteward') && hasDomain()", "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("DataSteward");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.id'].value=='" + domain.getId().toString() + "')]",
        "domains.id");
  }

  @Test
  void testMatchAnyDomain() {
    setupMockPolicies("matchAnyDomain('Domain.Finance', 'Domain.Procurement')", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertTrue(
        generatedQuery.contains("domains.fullyQualifiedName"),
        "The query should contain 'domains.fullyQualifiedName'.");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.fullyQualifiedName'].value=='Domain.Finance')]",
        "Domain.Finance should be in a should (OR) clause");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.fullyQualifiedName'].value=='Domain.Procurement')]",
        "Domain.Procurement should be in a should (OR) clause");
  }

  @Test
  void testHasDomainWithMultipleDomains() {
    setupMockPolicies("hasDomain()", "ALLOW");

    EntityReference domain1 = new EntityReference();
    domain1.setId(UUID.randomUUID());
    domain1.setName("Finance");

    EntityReference domain2 = new EntityReference();
    domain2.setId(UUID.randomUUID());
    domain2.setName("Engineering");

    when(mockUser.getDomains()).thenReturn(List.of(domain1, domain2));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertTrue(
        generatedQuery.contains(domain1.getId().toString()),
        "domain1 should be in the domains.id clause");
    assertTrue(
        generatedQuery.contains(domain2.getId().toString()),
        "domain2 should be in the domains.id clause");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.terms['domains.id'])]",
        "multiple domains should be matched via domains.id terms clause");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must_not)]",
        "should include a clause for entities with no domain");
  }

  @Test
  void testHasDomainCoversSubDomainsOfTheUsersDomain() {
    setupMockPolicies("hasDomain()", "ALLOW");

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Finance");
    domain.setFullyQualifiedName("Finance");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(((OpenSearchQueryBuilder) finalQuery).build().toJsonString());

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.id'].value=='" + domain.getId() + "')]",
        "assets of the user's own domain must match by id");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.prefix['domains.fullyQualifiedName'].value=='Finance.')]",
        "assets of a sub-domain (Finance.Payments) must match, as entity-level hasDomain() allows");
  }

  @Test
  void testHasDomainMatchesSubDomainDocumentsByLowercasedFqn() {
    setupMockPolicies("hasDomain()", "ALLOW");
    when(mockUser.getDomains()).thenReturn(List.of(domainRef("Finance")));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(((OpenSearchQueryBuilder) finalQuery).build().toJsonString());

    assertFieldExists(
        jsonContext,
        "$..bool.must[*].bool.should[?(@.prefix['fullyQualifiedName'].value=='finance.')]",
        "a sub-domain's own document must match by its lowercased FQN prefix");
  }

  @Test
  void testDenyNotHasDomainKeepsSubDomainsOutOfTheDeny() {
    setupAllowAllWithDeny("!hasDomain()");
    when(mockUser.getDomains()).thenReturn(List.of(domainRef("Finance")));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(((OpenSearchQueryBuilder) finalQuery).build().toJsonString());

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.prefix['domains.fullyQualifiedName'].value=='Finance.')]",
        "the deny must exempt sub-domain assets, so the allowed rows include the sub-domain prefix");
    assertTrue(
        jsonContext.read("$..must_not..prefix", List.class).isEmpty(),
        "no sub-domain prefix may be denied");
  }

  @Test
  void testHasDomainCoversSubDomainsOfEveryUserDomain() {
    setupMockPolicies("hasDomain()", "ALLOW");
    when(mockUser.getDomains()).thenReturn(List.of(domainRef("Finance"), domainRef("Sales")));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(((OpenSearchQueryBuilder) finalQuery).build().toJsonString());

    for (String fqn : List.of("Finance", "Sales")) {
      assertFieldExists(
          jsonContext,
          "$..bool.should[?(@.prefix['domains.fullyQualifiedName'].value=='" + fqn + ".')]",
          "assets of " + fqn + "'s sub-domains must match");
    }
  }

  private static EntityReference domainRef(String fqn) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withName(fqn)
        .withFullyQualifiedName(fqn);
  }

  @Test
  void testHasDomainRestrictsDomainIndexToOwnDomains() {
    setupMockPolicies("hasDomain()", "ALLOW");

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Finance");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    String generatedQuery = ((OpenSearchQueryBuilder) finalQuery).build().toJsonString();
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.terms['id.keyword'])]",
        "a Domain entity must be matchable by its own id so the domain index hides foreign domains");
    assertTrue(
        generatedQuery.contains(domain.getId().toString()),
        "The id terms clause should contain the user's domain id.");
    assertFieldExists(
        jsonContext,
        "$..bool.must_not[?(@.term['entityType'].value=='domain')]",
        "the no-domain clause must exclude Domain documents so foreign domains do not leak");
  }

  @Test
  void testOpenSearchNegationWithDomainAndOwnerChecks() {
    setupMockPolicies("!hasDomain() && isOwner()", "ALLOW");
    when(mockUser.getId()).thenReturn(UUID.randomUUID());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$..bool.must_not[?(@.bool.must_not[?(@.exists.field=='domains.id')])]",
        "must_not for hasDomain");
    assertFieldExists(
        jsonContext,
        "$..nested.query.term['owners.id'][?(@.value=='" + mockUser.getId().toString() + "')]",
        "owner.id");
    assertFieldDoesNotExist(jsonContext, "$.bool[?(@.match_none)]", "match_none should not exist");
  }

  /** A {@code false} literal must match no document, as it does when evaluated in memory. */
  @Test
  void falseLiteralMakesAnAllowRuleMatchNothing() {
    setupMockPolicies("isOwner() && false", "ALLOW");
    when(mockUser.getId()).thenReturn(UUID.randomUUID());

    DocumentContext jsonContext = compiledQuery();

    assertFieldExists(jsonContext, "$.bool.must_not[?(@.match_all)]", "rule should match nothing");
    assertFieldDoesNotExist(
        jsonContext, "$..nested.query.term['owners.id']", "owner clause should not survive");
  }

  @Test
  void falseLiteralDropsOutOfAnOr() {
    setupMockPolicies("false || isOwner()", "ALLOW");
    when(mockUser.getId()).thenReturn(UUID.randomUUID());

    DocumentContext jsonContext = compiledQuery();

    assertFieldExists(
        jsonContext,
        "$..nested.query.term['owners.id']",
        "owner clause should be the whole Allow rule");
    assertFieldDoesNotExist(jsonContext, "$..match_all", "false must not read as match_all");
  }

  @Test
  void negatedFalseLiteralMatchesEverything() {
    setupMockPolicies("!false", "ALLOW");

    DocumentContext jsonContext = compiledQuery();

    assertFieldExists(jsonContext, "$..match_all", "rule should match everything");
    assertFieldDoesNotExist(jsonContext, "$..must_not", "nothing should be excluded");
  }

  private DocumentContext compiledQuery() {
    return JsonPath.parse(
        ((OpenSearchQueryBuilder) evaluator.evaluateConditions(mockSubjectContext))
            .build()
            .toJsonString());
  }

  @Test
  void testOpenSearchComplexCombination() {
    setupMockPolicies(
        "hasAnyRole('Admin') && matchAnyTag('Sensitive', 'Confidential') && hasDomain() && inAnyTeam('Analytics')",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Analytics");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.id'].value=='" + domain.getId().toString() + "')]",
        "domains.id");

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "Sensitive tag");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['tags.tagFQN'].value=='Confidential')]",
        "Confidential tag");

    assertFieldDoesNotExist(jsonContext, "$.bool[?(@.match_none)]", "match_none should not exist");
  }

  @Test
  void testHasAnyRoleWithInheritedRoleFromTeam() {
    setupMockPolicies("hasAnyRole('DataSteward') && matchAnyTag('Sensitive')", "ALLOW");

    when(mockUser.getRoles()).thenReturn(List.of());

    UUID teamId = UUID.randomUUID();
    EntityReference teamRef = new EntityReference();
    teamRef.setId(teamId);
    teamRef.setName("EngineeringTeam");
    when(mockUser.getTeams()).thenReturn(List.of(teamRef));

    TeamGraphFixture.registerTeam(
        teamRef, List.of(), List.of(reference(Entity.ROLE, "DataSteward")), List.of());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    assertTrue(generatedQuery.contains("Sensitive"), "Query should contain tag condition");
    assertFalse(generatedQuery.contains("must_not"), "Query should not be match_none");
  }

  @Test
  void testInAnyTeamWithTeamHierarchy() {
    setupMockPolicies("inAnyTeam('ParentTeam') && matchAnyTag('Confidential')", "ALLOW");

    UUID childTeamId = UUID.randomUUID();
    EntityReference childTeamRef = new EntityReference();
    childTeamRef.setId(childTeamId);
    childTeamRef.setName("ChildTeam");
    when(mockUser.getTeams()).thenReturn(List.of(childTeamRef));

    EntityReference parentTeamRef = reference(Entity.TEAM, "ParentTeam");
    TeamGraphFixture.registerTeam(parentTeamRef, List.of(), List.of(), List.of());
    TeamGraphFixture.registerTeam(childTeamRef, List.of(parentTeamRef), List.of(), List.of());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    assertTrue(generatedQuery.contains("Confidential"), "Query should contain tag condition");
    assertFalse(generatedQuery.contains("must_not"), "Query should not be match_none");
  }

  @Test
  void testHasAnyRoleWithNoMatchingInheritedRole() {
    setupMockPolicies("hasAnyRole('Admin') && matchAnyTag('Public')", "ALLOW");

    when(mockUser.getRoles()).thenReturn(List.of());

    UUID teamId = UUID.randomUUID();
    EntityReference teamRef = new EntityReference();
    teamRef.setId(teamId);
    teamRef.setName("RegularTeam");
    when(mockUser.getTeams()).thenReturn(List.of(teamRef));

    TeamGraphFixture.registerTeam(
        teamRef, List.of(), List.of(reference(Entity.ROLE, "Viewer")), List.of());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    assertTrue(
        generatedQuery.contains("must_not") && generatedQuery.contains("match_all"),
        "Query should result in match_nothing since user doesn't have Admin role");
  }

  @Test
  void testNestedQueryWorksForMappedFields() {
    // Verifies nested query produces correct structure for indexes that have the field mapped
    OpenSearchQueryBuilderFactory factory = new OpenSearchQueryBuilderFactory();

    OMQueryBuilder nested =
        factory.nestedQuery("owners", factory.termQuery("owners.id", "user-abc"));
    Query query = ((OpenSearchQueryBuilder) nested).build();
    String json = query.toJsonString();

    assertTrue(json.contains("\"path\":\"owners\""), "must target correct nested path");
    assertTrue(json.contains("\"owners.id\""), "must query the nested field");
    assertTrue(json.contains("\"user-abc\""), "must contain the search value");
  }

  @Test
  void testNestedQueryDoesNotFailForUnmappedFields() {
    // Verifies ignore_unmapped=true is set so indexes without the nested field don't throw errors
    OpenSearchQueryBuilderFactory factory = new OpenSearchQueryBuilderFactory();

    OMQueryBuilder nested =
        factory.nestedQuery("owners", factory.termQuery("owners.id", "user-abc"));
    Query query = ((OpenSearchQueryBuilder) nested).build();
    String json = query.toJsonString();

    assertTrue(
        json.contains("\"ignore_unmapped\":true"),
        "must set ignore_unmapped so query works on indexes without this nested field");
  }

  @Test
  void testStaticNestedQueryWorksForMappedFields() {
    Query inner =
        Query.of(q -> q.term(t -> t.field("owners.id").value(v -> v.stringValue("team-1"))));

    Query nested =
        org.openmetadata.service.search.opensearch.OpenSearchQueryBuilder.nestedQuery(
            "owners", inner);
    String json = nested.toJsonString();

    assertTrue(json.contains("\"path\":\"owners\""), "must target correct nested path");
    assertTrue(json.contains("\"owners.id\""), "must query the nested field");
    assertTrue(json.contains("\"team-1\""), "must contain the search value");
  }

  @Test
  void testStaticNestedQueryDoesNotFailForUnmappedFields() {
    Query inner =
        Query.of(q -> q.term(t -> t.field("owners.id").value(v -> v.stringValue("team-1"))));

    Query nested =
        org.openmetadata.service.search.opensearch.OpenSearchQueryBuilder.nestedQuery(
            "owners", inner);
    String json = nested.toJsonString();

    assertTrue(
        json.contains("\"ignore_unmapped\":true"),
        "must set ignore_unmapped so query works on indexes without this nested field");
  }

  /**
   * Regression for the empty-condition ALLOW leak: {@code matchAnyDomain()} with zero arguments used
   * to emit an empty bool query, which OpenSearch evaluates as match_all, so an ALLOW rule granted
   * access to every searchable resource. The generated query must fail closed (match_none) and must
   * not contain an empty must/should clause.
   */
  @Test
  void testMatchAnyCertificationWithNoArgumentsDoesNotGrantAccess() {
    setupMockPolicies("matchAnyCertification()", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[?(@.match_all)]",
        "an ALLOW rule with an empty matchAnyCertification() must fail closed to a never-matching query");
    assertFalse(
        generatedQuery.contains("\"should\":[]"),
        "no empty bool clause may be emitted, it is treated as match_all by OpenSearch");
  }

  @Test
  void testMatchAnyDomainWithNoArgumentsDoesNotGrantAccess() {
    setupMockPolicies("matchAnyDomain()", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query openSearchQuery = ((OpenSearchQueryBuilder) finalQuery).build();
    String generatedQuery = openSearchQuery.toJsonString();

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);
    // RBACConditionEvaluator fails closed by returning ConditionCollector's match_none query, which
    // serializes as {"bool":{"must_not":[{"match_all":{}}]}} — a query that can never match.
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[?(@.match_all)]",
        "an ALLOW rule with an empty matchAnyDomain() must fail closed to a never-matching query");
    assertFalse(
        generatedQuery.contains("domains.fullyQualifiedName"),
        "no domain clause should be emitted for an empty argument list");
    assertFalse(
        generatedQuery.contains("\"should\":[]"),
        "no empty bool clause may be emitted, it is treated as match_all by OpenSearch");
    // Safe against PathNotFoundException: a match_none query omits `must` entirely.
    assertFieldDoesNotExist(
        jsonContext, "$.bool.must", "must (an empty bool is treated as match_all by OpenSearch)");
  }
}
