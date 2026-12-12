package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.openmetadata.service.util.TestUtils.assertFieldDoesNotExist;
import static org.openmetadata.service.util.TestUtils.assertFieldExists;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import jakarta.json.stream.JsonGenerator;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.TeamGraphFixture;

@Execution(ExecutionMode.CONCURRENT)
class ElasticSearchRBACConditionEvaluatorTest {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final JacksonJsonpMapper JACKSON_JSONP_MAPPER =
      new JacksonJsonpMapper(OBJECT_MAPPER);

  private RBACConditionEvaluator evaluator;
  private User mockUser;
  private SubjectContext mockSubjectContext;
  private List<SubjectContext.PolicyContext> policies;

  /**
   * TeamHierarchyResolver reads the team graph out of entity_relationship rather than loading a
   * Team per node, so tests that exercise hasAnyRole() or inAnyTeam() register the graph here.
   * Installed once because this class runs its tests concurrently and each of them uses fresh ids.
   */
  @BeforeAll
  static void installTeamGraph() {
    TeamRepository teamRepository = mock(TeamRepository.class);
    RoleRepository roleRepository = mock(RoleRepository.class);
    Entity.registerEntity(Team.class, Entity.TEAM, teamRepository);
    Entity.registerEntity(Role.class, Entity.ROLE, roleRepository);
    TeamGraphFixture.install();
    TeamGraphFixture.registerNoTeamPolicies();
    TeamGraphFixture.stubReferences(teamRepository, Entity.TEAM);
    TeamGraphFixture.stubReferences(roleRepository, Entity.ROLE);
  }

  private static EntityReference reference(String entityType, String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(entityType).withName(name);
  }

  @BeforeEach
  public void setUp() {
    policies = new ArrayList<>(); // Initialize the policies list

    QueryBuilderFactory queryBuilderFactory = new ElasticQueryBuilderFactory();
    evaluator = new RBACConditionEvaluator(queryBuilderFactory);

    SearchRepository mockSearchRepository = mock(SearchRepository.class);
    when(mockSearchRepository.getIndexOrAliasName(anyString()))
        .thenAnswer(
            invocation -> {
              String resource = invocation.getArgument(0);
              return resource.toLowerCase();
            });
    when(mockSearchRepository.getChildIndexAliases(anyString()))
        .thenReturn(Collections.emptyList());
    Entity.setSearchRepository(mockSearchRepository);

    mockSubjectContext = mock(SubjectContext.class);
    mockUser = mock(User.class);
    EntityReference mockUserReference = mock(EntityReference.class);
    when(mockUser.getEntityReference()).thenReturn(mockUserReference);
    when(mockUserReference.getId()).thenReturn(UUID.randomUUID());
    when(mockUser.getId()).thenReturn(UUID.randomUUID());
    when(mockUser.getName()).thenReturn("testUser");
    when(mockSubjectContext.user()).thenReturn(mockUser);

    // Set up the mock behavior to return the policies iterator
    when(mockSubjectContext.getPolicies(any())).thenAnswer(invocation -> policies.iterator());
  }

  @AfterEach
  public void tearDown() {
    Entity.setSearchRepository(null);
  }

  private void setupMockPolicies(
      List<String> expressions,
      String effect,
      List<List<String>> resourcesList,
      List<List<MetadataOperation>> operationsList) {

    SubjectContext.PolicyContext mockPolicyContext = mock(SubjectContext.PolicyContext.class);
    when(mockPolicyContext.getPolicyName()).thenReturn("TestPolicy");

    List<CompiledRule> mockRules = new ArrayList<>();
    for (int i = 0; i < expressions.size(); i++) {
      CompiledRule mockRule = mock(CompiledRule.class);
      when(mockRule.getCondition()).thenReturn(expressions.get(i));

      List<String> resources = (resourcesList.size() > i) ? resourcesList.get(i) : List.of("All");
      when(mockRule.getResources()).thenReturn(resources);

      List<MetadataOperation> operations =
          (operationsList.size() > i) ? operationsList.get(i) : List.of(MetadataOperation.VIEW_ALL);
      when(mockRule.getOperations()).thenReturn(operations);

      CompiledRule.Effect mockEffect = CompiledRule.Effect.valueOf(effect.toUpperCase());
      when(mockRule.getEffect()).thenReturn(mockEffect);

      mockRules.add(mockRule);
    }

    when(mockPolicyContext.getRules()).thenReturn(mockRules);

    // Add the policy context to the policies list
    policies.add(mockPolicyContext);
  }

  private void setupMockPolicies(String expression, String effect, List<String> resources) {
    setupMockPolicies(
        List.of(expression),
        effect,
        List.of(resources),
        List.of(List.of(MetadataOperation.VIEW_ALL)));
  }

  private void setupMockPolicies(String expression, String effect) {
    setupMockPolicies(expression, effect, List.of("All"));
  }

  private String serializeQueryToJson(Query query) {
    try {
      StringWriter writer = new StringWriter();
      JsonGenerator generator = JACKSON_JSONP_MAPPER.jsonProvider().createGenerator(writer);
      query.serialize(generator, JACKSON_JSONP_MAPPER);
      generator.close();
      return writer.toString();
    } catch (Exception e) {
      throw new RuntimeException("Failed to serialize Query to JSON", e);
    }
  }

  @Test
  void testIsOwner() {
    setupMockPolicies("isOwner()", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("owners.id"), "The query should contain 'owners.id'.");
    assertTrue(
        generatedQuery.contains(mockUser.getId().toString()),
        "The query should contain the user's ID.");
  }

  @Test
  void testNegationWithIsOwner() {
    setupMockPolicies("!isOwner()", "DENY");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(
        generatedQuery.contains("must_not"), "The query should contain 'must_not' for negation.");
    assertTrue(
        generatedQuery.contains("owners.id"),
        "The query should contain 'owners.id' in the negation.");
    assertTrue(
        generatedQuery.contains(mockUser.getId().toString()),
        "The negation should contain the user's ID.");
  }

  @Test
  void testIsReviewer() {
    // Setup a mock policy with the 'isReviewer()' condition
    setupMockPolicies("isReviewer()", "ALLOW");

    // Create a mock user and reviewer reference
    UUID reviewerId = UUID.randomUUID();
    when(mockUser.getId()).thenReturn(reviewerId);

    EntityReference reviewerRef = new EntityReference();
    reviewerRef.setId(reviewerId);
    reviewerRef.setType(Entity.USER);
    when(mockUser.getEntityReference()).thenReturn(reviewerRef);

    // Evaluate the condition through RBAC evaluator
    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    // Verify that the generated query correctly contains reviewer information
    assertTrue(generatedQuery.contains("reviewers.id"), "The query should contain 'reviewers.id'.");
    assertTrue(
        generatedQuery.contains(reviewerId.toString()),
        "The query should contain the user's reviewer ID.");
  }

  @Test
  void testMatchAnyTag() {
    setupMockPolicies("matchAnyTag('PII.Sensitive', 'PersonalData.Personal')", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("tags.tagFQN"), "The query should contain 'tags.tagFQN'.");
    assertTrue(
        generatedQuery.contains("PII.Sensitive"), "The query should contain 'PII.Sensitive' tag.");
    assertTrue(
        generatedQuery.contains("PersonalData.Personal"),
        "The query should contain 'PersonalData.Personal' tag.");
  }

  @Test
  void aTagConditionMatchesADocumentsOwnLabelsOrItsPolicyTags() {
    setupMockPolicies("matchAnyTag('PII.Sensitive') && matchAllTags('Tier.Tier1')", "DENY");

    DocumentContext jsonContext =
        JsonPath.parse(
            serializeQueryToJson(
                ((ElasticQueryBuilder) evaluator.evaluateConditions(mockSubjectContext)).build()));

    for (String path :
        List.of(
            "$..bool.should[?(@.term['tags.tagFQN'].value=='PII.Sensitive')]",
            "$..bool.should[?(@.term['policyTags'].value=='PII.Sensitive')]",
            "$..bool.should[?(@.term['tier.tagFQN'].value=='Tier.Tier1')]",
            "$..bool.should[?(@.term['policyTags'].value=='Tier.Tier1')]")) {
      assertFieldExists(jsonContext, path, path);
    }
  }

  @Test
  void testComplexCondition() {
    setupMockPolicies(
        "(matchAnyTag('PII.Sensitive') || matchAllTags('Test.Test1', 'Test.Test2')) && (!isOwner() || noOwner())",
        "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("tags.tagFQN"), "The query should contain 'tags.tagFQN'.");
    assertTrue(
        generatedQuery.contains("PII.Sensitive"), "The query should contain 'PII.Sensitive' tag.");
    assertTrue(generatedQuery.contains("Test.Test1"), "The query should contain 'Test.Test1' tag.");
    assertTrue(generatedQuery.contains("Test.Test2"), "The query should contain 'Test.Test2' tag.");
    assertTrue(generatedQuery.contains("owners.id"), "The query should contain 'owners.id'.");

    assertTrue(
        generatedQuery.contains("must_not"), "The query should contain a negation (must_not).");
  }

  @Test
  void testComplexQueryStructure() throws IOException {
    setupMockPolicies(
        "(matchAnyTag('PII.Sensitive') || matchAllTags('Test.Test1', 'Test.Test2')) && (!isOwner() || noOwner())",
        "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must[0].bool.should[*].bool.should[?(@.term['tags.tagFQN'].value=='PII.Sensitive')]",
        "PII.Sensitive tag");

    assertFieldExists(
        jsonContext,
        "$.bool.must[0].bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Test.Test1')]",
        "Test.Test1 tag");

    assertFieldExists(
        jsonContext,
        "$.bool.must[0].bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Test.Test2')]",
        "Test.Test2 tag");

    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[0].bool.must_not[?(@.nested.query.term['owners.id'])]",
        "owners.id in must_not");

    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[1].bool.must_not[?(@.nested.query.exists.field=='owners.id')]",
        "no owner must_not clause");

    ObjectMapper objectMapper = new ObjectMapper();
    JsonNode rootNode = objectMapper.readTree(generatedQuery);
    AtomicInteger boolQueryCount = new AtomicInteger(0);
    countBoolQueries(rootNode, boolQueryCount);
    // Each of the three tags adds one should over its own labels and policyTags.
    assertEquals(9, boolQueryCount.get(), "Unexpected number of 'bool' clauses in the query.");
  }

  @Test
  void getIndexFilterFallsBackToLowercaseResourcesWhenSearchRepositoryIsUnavailable()
      throws Exception {
    Entity.setSearchRepository(null);

    Method method = RBACConditionEvaluator.class.getDeclaredMethod("getIndexFilter", List.class);
    method.setAccessible(true);

    OMQueryBuilder queryBuilder =
        (OMQueryBuilder) method.invoke(evaluator, List.of("TABLE", "MlModel"));
    Query elasticQuery = ((ElasticQueryBuilder) queryBuilder).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("\"_index\""));
    assertTrue(generatedQuery.contains("\"table\""));
    assertTrue(generatedQuery.contains("\"mlmodel\""));
  }

  @Test
  void testHasDomain() {
    setupMockPolicies("hasDomain()", "ALLOW");

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Finance");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("domains.id"), "The query should contain 'domains.id'.");
    assertTrue(
        generatedQuery.contains(domain.getId().toString()),
        "The query should contain the user's domain ID.");
  }

  @Test
  void testMatchAnyDomain() {
    setupMockPolicies("matchAnyDomain('Domain.Finance', 'Domain.Procurement')", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertTrue(
        generatedQuery.contains("domains.fullyQualifiedName"),
        "The query should contain 'domains.fullyQualifiedName'.");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.term['domains.fullyQualifiedName'].value=='Domain.Finance')]",
        "Domain.Finance should be in a should (OR) clause");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.term['domains.fullyQualifiedName'].value=='Domain.Procurement')]",
        "Domain.Procurement should be in a should (OR) clause");
  }

  @Test
  void testMatchAnyDomainWithSingleDomain() {
    setupMockPolicies("matchAnyDomain('Domain.Finance')", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(
        generatedQuery.contains("domains.fullyQualifiedName"),
        "The query should contain 'domains.fullyQualifiedName'.");
    assertTrue(
        generatedQuery.contains("Domain.Finance"),
        "The query should contain the requested domain FQN.");
  }

  @Test
  void testMatchAnyDomainUsesAnExactTermSoSubDomainsAreNotIncluded() {
    setupMockPolicies("matchAnyDomain('Finance')", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    List<String> termValues =
        jsonContext.read("$..term['domains.fullyQualifiedName'].value", List.class);
    assertEquals(List.of("Finance"), termValues);
    assertFalse(
        generatedQuery.contains("\"prefix\"") || generatedQuery.contains("\"wildcard\""),
        "An asset in Finance.Payments must not match matchAnyDomain('Finance')");
  }

  @Test
  void testMatchAnyDomainMatchesTheNamedDomainDocument() {
    setupMockPolicies("matchAnyDomain('Finance')", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    DocumentContext jsonContext = JsonPath.parse(serializeQueryToJson(elasticQuery));

    assertFieldExists(
        jsonContext,
        "$.bool.should[*].bool.must[?(@.term['entityType'].value=='domain')]",
        "Domain documents have no domains field, so they must be matched by entityType");
    assertFieldExists(
        jsonContext,
        "$.bool.should[*].bool.must[?(@.terms['fullyQualifiedName'])]",
        "the named Domain document must be matched by its own FQN");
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
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertTrue(generatedQuery.contains("domains.id"), "The query should contain 'domains.id'.");
    assertTrue(
        generatedQuery.contains(domain1.getId().toString()),
        "The query should contain domain1 ID.");
    assertTrue(
        generatedQuery.contains(domain2.getId().toString()),
        "The query should contain domain2 ID.");

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.term['domains.id'].value=='" + domain1.getId() + "')]",
        "domain1 should be in a should (OR) clause");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.term['domains.id'].value=='" + domain2.getId() + "')]",
        "domain2 should be in a should (OR) clause");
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
        JsonPath.parse(serializeQueryToJson(((ElasticQueryBuilder) finalQuery).build()));

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.term['domains.id'].value=='" + domain.getId() + "')]",
        "assets of the user's own domain must match by id");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.prefix['domains.fullyQualifiedName'].value=='Finance.')]",
        "assets of a sub-domain (Finance.Payments) must match, as entity-level hasDomain() allows");
  }

  @Test
  void testHasDomainMatchesSubDomainDocumentsByLowercasedFqn() {
    setupMockPolicies("hasDomain()", "ALLOW");
    when(mockUser.getDomains()).thenReturn(List.of(domainRef("Finance")));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(serializeQueryToJson(((ElasticQueryBuilder) finalQuery).build()));

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must[?(@.prefix['fullyQualifiedName'].value=='finance.')])]",
        "a sub-domain's own document must match by its lowercased FQN prefix");
  }

  @Test
  void testDenyNotHasDomainKeepsSubDomainsOutOfTheDeny() {
    setupMockPolicies("!hasDomain()", "DENY");
    when(mockUser.getDomains()).thenReturn(List.of(domainRef("Finance")));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(serializeQueryToJson(((ElasticQueryBuilder) finalQuery).build()));

    assertFieldExists(
        jsonContext,
        "$..must_not..prefix['domains.fullyQualifiedName']",
        "the deny must exempt sub-domain assets, so the prefix belongs inside must_not");
    assertTrue(
        jsonContext
            .read("$..must_not..prefix['domains.fullyQualifiedName'].value")
            .toString()
            .contains("Finance."),
        "the exempted prefix is the user's domain FQN plus the separator");
  }

  @Test
  void testHasDomainCoversSubDomainsOfEveryUserDomain() {
    setupMockPolicies("hasDomain()", "ALLOW");
    when(mockUser.getDomains()).thenReturn(List.of(domainRef("Finance"), domainRef("Sales")));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    DocumentContext jsonContext =
        JsonPath.parse(serializeQueryToJson(((ElasticQueryBuilder) finalQuery).build()));

    for (String fqn : List.of("Finance", "Sales")) {
      assertFieldExists(
          jsonContext,
          "$.bool.should[?(@.prefix['domains.fullyQualifiedName'].value=='" + fqn + ".')]",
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
    String generatedQuery = serializeQueryToJson(((ElasticQueryBuilder) finalQuery).build());
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.terms['id.keyword'])]",
        "a Domain entity must be matchable by its own id so the domain index hides foreign domains");
    assertTrue(
        generatedQuery.contains(domain.getId().toString()),
        "The id terms clause should contain the user's domain id.");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must_not[?(@.term['entityType'].value=='domain')])]",
        "the no-domain clause must exclude Domain documents so foreign domains do not leak");
  }

  @Test
  void testComplexConditionWithRolesDomainTagsTeams() {
    setupMockPolicies(
        "hasAnyRole('Admin', 'DataSteward') && hasDomain() && (matchAnyTag('Sensitive') || inAnyTeam('Interns'))",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("DataSteward");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Finance");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Analytics");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(jsonContext, "$..bool.should[?(@.term['domains.id'])]", "domains.id");

    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.id'].value=='" + domain.getId().toString() + "')]",
        "user's domain ID");

    assertFieldExists(
        jsonContext, "$.bool.must[?(@.match_all)]", "match_all for inAnyTeam 'Analytics'");

    assertFieldDoesNotExist(
        jsonContext, "$.bool.must[?(@.term['tags.tagFQN'])]", "matchAnyTag 'Sensitive'");

    assertFieldDoesNotExist(jsonContext, "$.bool[?(@.match_none)]", "match_none");
  }

  @Test
  void testAndConditionWithMatchAnyTagAndInAnyTeam() {
    setupMockPolicies("matchAnyTag('Sensitive') && inAnyTeam('Analytics')", "ALLOW");

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Analytics");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "tags.tagFQN 'Sensitive'");

    assertFieldDoesNotExist(jsonContext, "$.bool[?(@.match_none)]", "match_none");
  }

  @Test
  void testConditionUserDoesNotHaveRole() {
    setupMockPolicies("hasAnyRole('Admin', 'DataSteward') && isOwner()", "ALLOW");
    EntityReference role = new EntityReference();
    role.setName("DataConsumer");
    when(mockUser.getRoles()).thenReturn(List.of(role));
    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(
        generatedQuery.contains("\"must_not\""), "The query should contain 'must_not' clause.");
    assertTrue(
        generatedQuery.contains("\"match_all\""),
        "The must_not clause should contain 'match_all' query.");
  }

  @Test
  void testNegationWithRolesAndTeams() {
    setupMockPolicies("!(hasAnyRole('Viewer') || inAnyTeam('Marketing')) && isOwner()", "ALLOW");
    EntityReference role = new EntityReference();
    role.setName("Viewer");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Marketing");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    assertTrue(generatedQuery.contains("must_not"), "The query should contain 'must_not'.");
    assertTrue(
        generatedQuery.contains("match_all"), "The must_not clause should contain 'match_all'.");
  }

  @Test
  void testComplexConditionUserMeetsAllCriteria() {
    setupMockPolicies(
        "hasDomain() && inAnyTeam('Engineering', 'Analytics') && matchAllTags('Confidential', 'Internal')",
        "ALLOW");

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Technology");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Engineering");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("domains.id"), "The query should contain 'domains.id'.");
    assertTrue(
        generatedQuery.contains(domain.getId().toString()),
        "The query should contain the user's domain ID.");
    assertTrue(generatedQuery.contains("tags.tagFQN"), "The query should contain 'tags.tagFQN'.");
    assertTrue(
        generatedQuery.contains("Confidential"), "The query should contain 'Confidential' tag.");
    assertTrue(generatedQuery.contains("Internal"), "The query should contain 'Internal' tag.");
    assertFalse(generatedQuery.contains("match_none"), "The query should not be match_none.");
  }

  @Test
  void testConditionUserLacksDomain() {
    setupMockPolicies("hasDomain() && isOwner() && matchAnyTag('Public', 'Private')", "ALLOW");
    when(mockUser.getDomains()).thenReturn(null);
    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);
    assertFieldExists(
        jsonContext, "$.bool.must_not[?(@.exists.field=='domains.id')]", "must_not for domains.id");

    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.nested.query.term['owners.id'].value=='"
            + mockUser.getId().toString()
            + "')]",
        "owner.id");
    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[?(@.term['tags.tagFQN'].value=='Public')]",
        "Public tag");
  }

  @Test
  void testNestedLogicalOperators() {
    setupMockPolicies(
        "(hasAnyRole('Admin') || inAnyTeam('Engineering')) && (matchAnyTag('Sensitive') || isOwner())",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Marketing");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("tags.tagFQN"), "The query should contain 'tags.tagFQN'.");
    assertTrue(generatedQuery.contains("Sensitive"), "The query should contain 'Sensitive' tag.");
    assertTrue(generatedQuery.contains("owners.id"), "The query should contain 'owners.id'.");
    assertFalse(generatedQuery.contains("match_none"), "The query should not be match_none.");
  }

  private void countBoolQueries(JsonNode node, AtomicInteger count) {
    if (node.isObject()) {
      if (node.has("bool")) {
        count.incrementAndGet();
        countBoolQueries(node.get("bool"), count);
      } else {
        node.fields().forEachRemaining(entry -> countBoolQueries(entry.getValue(), count));
      }
    } else if (node.isArray()) {
      node.forEach(element -> countBoolQueries(element, count));
    }
  }

  @Test
  void testComplexNestedConditions() {
    setupMockPolicies(
        "(hasAnyRole('Admin') || (matchAnyTag('Confidential') && hasDomain())) && (!inAnyTeam('HR') || noOwner())",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Engineering");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldDoesNotExist(
        jsonContext, "$.bool.must[?(@.term['tags.tagFQN'])]", "matchAnyTag 'Confidential'");
    assertFieldDoesNotExist(
        jsonContext, "$.bool.must[?(@.term['domains.id'])]", "hasDomain 'domains.id'");

    assertFieldDoesNotExist(
        jsonContext, "$.bool.must_not[?(@.exists.field=='owners.id')]", "noOwner clause");

    assertFieldDoesNotExist(jsonContext, "$.bool[?(@.match_none)]", "match_none");
  }

  @Test
  void testMultipleNestedNotOperators() {
    setupMockPolicies(
        "!(matchAllTags('Sensitive', 'Internal') && (!hasDomain()) || isOwner())", "ALLOW");

    when(mockUser.getDomains()).thenReturn(null); // User has no domain
    when(mockUser.getId()).thenReturn(UUID.randomUUID());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.should[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "Sensitive");
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.should[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Internal')]",
        "Internal");
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.should[?(@.nested.query.term['owners.id'])]",
        "owners.id");
  }

  @Test
  void testComplexOrConditionsWithNegations() {
    setupMockPolicies(
        "(hasAnyRole('Analyst') && matchAnyTag('Public')) || (!hasAnyRole('Viewer') && !inAnyTeam('Finance'))",
        "ALLOW");

    // Mock user roles
    EntityReference role = new EntityReference();
    role.setName("DataScientist");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    // Mock user teams
    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Marketing");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    // Evaluate condition
    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    // The user does not have the 'Analyst' role and is not in 'Finance' team.
    // The condition '!hasAnyRole('Viewer') && !inAnyTeam('Finance')' evaluates to true.
    // The overall condition is true, so the query should be match_all or have no must_not clauses.
    assertFalse(
        generatedQuery.contains("\"must_not\""),
        "The query should not contain 'must_not' clause for roles or teams.");
  }

  @Test
  void testNestedAndOrWithMultipleMethods() {
    setupMockPolicies(
        "(hasDomain() || matchAnyTag('External')) && (inAnyTeam('Engineering', 'Analytics') || hasAnyRole('DataEngineer')) && !noOwner()",
        "ALLOW");

    // Mock user domain
    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    // Mock user teams
    EntityReference team1 = new EntityReference();
    team1.setId(UUID.randomUUID());
    team1.setName("Engineering");
    EntityReference team2 = new EntityReference();
    team2.setId(UUID.randomUUID());
    team2.setName("Marketing");
    when(mockUser.getTeams()).thenReturn(List.of(team1, team2));

    // Mock user roles
    EntityReference role = new EntityReference();
    role.setName("DataScientist");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    // Evaluate condition
    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    // Assertions
    assertTrue(
        generatedQuery.contains("\"domains.id\""), "The query should contain 'domains.id' term.");
    assertTrue(
        generatedQuery.contains("\"owners.id\""), "The query should contain 'owners.id' term.");
    assertFalse(
        generatedQuery.contains("\"must_not\" : [ { \"exists\""),
        "The query should not contain 'must_not' clause for 'noOwner()'.");
  }

  @Test
  void testComplexConditionWithAllMethods() {
    setupMockPolicies(
        "(hasAnyRole('Admin') && hasDomain() && matchAllTags('PII', 'Sensitive')) || (isOwner() && !matchAnyTag('Restricted'))",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    when(mockUser.getId()).thenReturn(UUID.randomUUID());
    EntityReference userRef = new EntityReference();
    userRef.setId(mockUser.getId());
    userRef.setType("user");
    when(mockUser.getEntityReference()).thenReturn(userRef);

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext, "$.bool.should[?(@.bool.must[?(@.term['domains.id'])])]", "domains.id");

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must[?(@.term['tags.tagFQN'].value=='PII')])]",
        "PII tag");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must[?(@.term['tags.tagFQN'].value=='Sensitive')])]",
        "Sensitive tag");

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must_not[?(@.term['tags.tagFQN'].value=='Restricted')])]",
        "must_not for matchAnyTag 'Restricted'");

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.bool.must[?(@.nested.query.term['owners.id'])])]",
        "owners.id");
  }

  @Test
  void testMultipleOrConditionsWithNestedAnd() {
    setupMockPolicies(
        "(hasAnyRole('Admin') || hasAnyRole('DataSteward')) && (matchAnyTag('Finance') || matchAllTags('Confidential', 'Internal')) && !inAnyTeam('Data')",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("DataSteward");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Engineering");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);
    // Assertions
    // Assert that the `hasAnyRole` check results in `match_all` since the user has 'DataSteward'
    // role
    // Assert that the `hasAnyRole` check results in `match_all`
    assertFieldExists(jsonContext, "$.bool.must[?(@.match_all)]", "match_all for hasAnyRole");

    // Assert that the query contains tag conditions for matchAnyTag('Finance') and
    // matchAllTags('Confidential', 'Internal')
    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[*].bool.should[?(@.term['tags.tagFQN'].value=='Finance')]",
        "Finance tag");

    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Confidential')]",
        "Confidential tag");

    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Internal')]",
        "Internal tag");

    // Ensure no must_not for inAnyTeam('Data') since the user is in 'Engineering'
    assertFieldDoesNotExist(jsonContext, "$.bool.must_not", "must_not for inAnyTeam('Data')");
  }

  @Test
  void testComplexConditionWithMultipleNegations() {
    setupMockPolicies(
        "!((hasAnyRole('Admin') || inAnyTeam('Engineering')) && matchAnyTag('Confidential') && matchAllTags('Sensitive', 'Classified')) && hasDomain() && isOwner()",
        "ALLOW");

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Engineering");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    when(mockUser.getId()).thenReturn(UUID.randomUUID());
    EntityReference userRef = new EntityReference();
    userRef.setId(mockUser.getId());
    userRef.setType("user");
    when(mockUser.getEntityReference()).thenReturn(userRef);

    // Evaluate condition
    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);
    assertFieldExists(jsonContext, "$..bool.should[?(@.term['domains.id'])]", "domains.id");

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "Sensitive");
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Classified')]",
        "Classified");

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Confidential')]",
        "Confidential");

    // Ownership (isOwner condition) should be in `should`
    assertFieldExists(
        jsonContext,
        "$.bool.must[1].bool.should[?(@.nested.query.term['owners.id'])]",
        "owners.id");
  }

  @Test
  void testNotHasDomainWhenUserHasNoDomain() {
    setupMockPolicies("!hasDomain() && isOwner()", "ALLOW");
    when(mockUser.getDomains()).thenReturn(null);
    when(mockUser.getId()).thenReturn(UUID.randomUUID());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.must_not[?(@.exists.field=='domains.id')]",
        "must_not for hasDomain");
    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.nested.query.term['owners.id'].value=='"
            + mockUser.getId().toString()
            + "')]",
        "owners.id");
    assertFieldDoesNotExist(jsonContext, "$.bool[?(@.match_none)]", "match_none should not exist");
  }

  @Test
  void testIndexFilteringBasedOnResource() {
    setupMockPolicies("hasAnyRole('Admin') && matchAnyTag('Sensitive')", "ALLOW", List.of("Table"));

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.terms._index && @.terms._index[?(@ == 'table')])]",
        "Index filtering for 'Table' resource");
    assertFieldExists(
        jsonContext,
        "$.bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "Sensitive tag");
  }

  @Test
  void testComplexConditionWithIndexFiltering() {
    setupMockPolicies(
        "hasDomain() && matchAnyTag('Sensitive')", "ALLOW", List.of("Database", "Table"));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Technology");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.terms._index && @.terms._index[?(@ == 'database')])]",
        "Index filtering for 'Database' resource");
    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.terms._index && @.terms._index[?(@ == 'table')])]",
        "Index filtering for 'Table' resource");

    assertFieldExists(
        jsonContext,
        "$.bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "Sensitive tag");
    assertFieldExists(
        jsonContext,
        "$..bool.should[?(@.term['domains.id'].value=='" + domain.getId().toString() + "')]",
        "domains.id");
  }

  @Test
  void testMultipleRulesInPolicy() {
    setupMockPolicies(
        List.of(
            "hasAnyRole('Admin') && matchAnyTag('Sensitive')",
            "inAnyTeam('Engineering') && matchAllTags('Confidential', 'Internal')"),
        "ALLOW",
        List.of(List.of("Table"), List.of("Dashboard")),
        List.of(List.of(MetadataOperation.VIEW_BASIC)));

    EntityReference role = new EntityReference();
    role.setName("Admin");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Engineering");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.should[0].bool.must[?(@.terms._index && @.terms._index[?(@ == 'table')])]",
        "Index filtering for 'Table' resource");
    assertFieldExists(
        jsonContext,
        "$.bool.should[0].bool.must[?(@.match_all)]",
        "match_all for hasAnyRole 'Admin'");
    assertFieldExists(
        jsonContext,
        "$.bool.should[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Sensitive')]",
        "Sensitive tag");

    assertFieldExists(
        jsonContext,
        "$.bool.should[1].bool.must[?(@.terms._index && @.terms._index[?(@ == 'Dashboard')])]",
        "Index filtering for 'Dashboard' resource");
    assertFieldExists(
        jsonContext,
        "$.bool.should[1].bool.must[?(@.match_all)]",
        "match_all for inAnyTeam 'Engineering'");
    assertFieldExists(
        jsonContext,
        "$.bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Confidential')]",
        "Confidential tag");
    assertFieldExists(
        jsonContext,
        "$.bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Internal')]",
        "Internal tag");
  }

  @Test
  void testMultiplePoliciesInRole() {
    setupMockPolicies(
        List.of("hasDomain() && matchAnyTag('Public')", "!inAnyTeam('HR') || isOwner()"),
        "ALLOW",
        List.of(List.of("Table"), List.of("Dashboard")),
        List.of(List.of(MetadataOperation.VIEW_BASIC)));

    EntityReference role = new EntityReference();
    role.setName("DataSteward");
    when(mockUser.getRoles()).thenReturn(List.of(role));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Finance");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    when(mockUser.getId()).thenReturn(UUID.randomUUID());

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.should[0]..bool.should[?(@.term['domains.id'].value=='"
            + domain.getId().toString()
            + "')]",
        "user's domain ID");

    assertFieldExists(
        jsonContext,
        "$.bool.should[0].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Public')]",
        "Public tag");
  }

  @Test
  void testRoleAndPolicyInheritanceFromTeams() {
    setupMockPolicies(
        List.of(
            "hasAnyRole('Manager') && hasDomain()",
            "inAnyTeam('Engineering') && matchAnyTag('Critical')"),
        "ALLOW",
        List.of(List.of("All"), List.of("All")),
        List.of(List.of(MetadataOperation.VIEW_BASIC)));

    EntityReference team = new EntityReference();
    team.setId(UUID.randomUUID());
    team.setName("Engineering");
    when(mockUser.getTeams()).thenReturn(List.of(team));

    EntityReference inheritedRole = new EntityReference();
    inheritedRole.setName("Manager");
    when(mockUser.getRoles())
        .thenReturn(List.of(inheritedRole)); // User inherits the 'Manager' role

    EntityReference domain = new EntityReference();
    domain.setId(UUID.randomUUID());
    domain.setName("Operations");
    when(mockUser.getDomains()).thenReturn(List.of(domain));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.should[0]..bool.should[?(@.term['domains.id'].value=='"
            + domain.getId().toString()
            + "')]",
        "user's domain ID");

    assertFieldExists(
        jsonContext,
        "$.bool.should[1].bool.must[?(@.match_all)]",
        "match_all for inAnyTeam 'Engineering'");

    assertFieldExists(
        jsonContext,
        "$.bool.should[1].bool.must[*].bool.should[?(@.term['tags.tagFQN'].value=='Critical')]",
        "Critical tag");
  }

  @Test
  void testRuleWithNonViewOperationIgnored() {
    setupMockPolicies(
        List.of("isOwner()"),
        "ALLOW",
        List.of(List.of("All")),
        List.of(List.of(MetadataOperation.EDIT_DESCRIPTION)));

    UUID userId = UUID.randomUUID();
    when(mockUser.getId()).thenReturn(userId);

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    assertTrue(generatedQuery.contains("match_all"), "The query should contain 'match_all'");
  }

  @Test
  void testRuleWithViewBasicOperationApplied() {
    setupMockPolicies(
        List.of("isOwner()"),
        "ALLOW",
        List.of(List.of("All")),
        List.of(List.of(MetadataOperation.VIEW_BASIC)));

    UUID userId = UUID.randomUUID();
    when(mockUser.getId()).thenReturn(userId);

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(generatedQuery.contains("owners.id"), "The query should contain 'owner.id'");
    assertTrue(
        generatedQuery.contains(userId.toString()), "The query should contain the user's ID");
  }

  @Test
  void testDenyAllOperationsOnTableResource() {
    setupMockPolicies(
        List.of(""), "DENY", List.of(List.of("table")), List.of(List.of(MetadataOperation.ALL)));

    UUID userId = UUID.randomUUID();
    when(mockUser.getId()).thenReturn(userId);

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[0].bool.must[?(@.terms._index && @.terms._index[?(@ == 'table')])]",
        "must_not clause excluding 'table'");

    assertFieldDoesNotExist(
        jsonContext,
        "$.bool.must[?(@.terms._index && @.terms._index[?(@ == 'table')])]",
        "'table' should not be included in must clauses");
    assertFieldDoesNotExist(
        jsonContext,
        "$.bool.should[?(@.terms._index && @.terms._index[?(@ == 'table')])]",
        "'table' should not be included in should clauses");
  }

  @Test
  void testUserSeesOwnedAndUnownedResourcesIncludingTeamOwnership() {
    setupMockPolicies(
        List.of(
            "noOwner()", // Rule 1 condition (ViewBasic)
            "isOwner()" // Rule 2 condition (All operations)
            ),
        "ALLOW",
        List.of(
            List.of("All"), // Rule 1 resources
            List.of("All") // Rule 2 resources
            ),
        List.of(List.of(MetadataOperation.EDIT_OWNERS), List.of(MetadataOperation.ALL)));

    UUID userId = UUID.randomUUID();
    when(mockUser.getId()).thenReturn(userId);

    UUID teamId1 = UUID.randomUUID();
    UUID teamId2 = UUID.randomUUID();
    EntityReference team1 = new EntityReference();
    team1.setId(teamId1);
    team1.setName("TeamA");

    EntityReference team2 = new EntityReference();
    team2.setId(teamId2);
    team2.setName("TeamB");

    when(mockUser.getTeams()).thenReturn(List.of(team1, team2));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.nested.query.term['owners.id'].value=='" + userId + "')]",
        "The query should allow resources where the user is the owner");

    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.nested.query.term['owners.id'].value=='" + teamId1 + "')]",
        "The query should allow resources where TeamA is the owner");
    assertFieldExists(
        jsonContext,
        "$.bool.should[?(@.nested.query.term['owners.id'].value=='" + teamId2 + "')]",
        "The query should allow resources where TeamB is the owner");
  }

  @Test
  void testPoliciesProcessing() {
    List<CompiledRule> compiledRules = new ArrayList<>();
    List<Map<String, Object>> policies = getPolicies();

    for (Map<String, Object> policy : policies) {
      CompiledRule rule = createCompiledRule(policy);
      compiledRules.add(rule);
    }

    SubjectContext.PolicyContext mockPolicyContext = mock(SubjectContext.PolicyContext.class);
    when(mockPolicyContext.getRules()).thenReturn(compiledRules);
    Iterator<SubjectContext.PolicyContext> policyContextIterator =
        Collections.singletonList(mockPolicyContext).iterator();
    when(mockSubjectContext.getPolicies(anyList())).thenReturn(policyContextIterator);

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);

    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFalse(
        generatedQuery.contains("Create"), "The query should not contain 'Create' operation");
    assertFalse(
        generatedQuery.contains("Delete"), "The query should not contain 'Delete' operation");
    assertFalse(generatedQuery.contains("Edit"), "The query should not contain 'Edit' operation");

    boolean containsOwnerCondition = generatedQuery.contains("owners.id");
    boolean containsTagCondition = generatedQuery.contains("tags.tagFQN");
    assertTrue(
        containsOwnerCondition || containsTagCondition,
        "The query should include 'isOwner' or 'matchAnyTag' conditions where applicable");
  }

  private CompiledRule createCompiledRule(Map<String, Object> policyDef) {
    CompiledRule rule = mock(CompiledRule.class);
    when(rule.getName()).thenReturn((String) policyDef.get("name"));
    when(rule.getDescription()).thenReturn((String) policyDef.get("description"));
    when(rule.getEffect())
        .thenReturn(CompiledRule.Effect.valueOf(((String) policyDef.get("effect")).toUpperCase()));
    when(rule.getOperations())
        .thenReturn(mapOperations((List<String>) policyDef.get("operations")));
    when(rule.getResources()).thenReturn((List<String>) policyDef.get("resources"));
    when(rule.getCondition()).thenReturn((String) policyDef.getOrDefault("condition", ""));
    return rule;
  }

  private List<MetadataOperation> mapOperations(List<String> operations) {
    List<MetadataOperation> mappedOperations = new ArrayList<>();
    for (String op : operations) {
      if (op.equalsIgnoreCase("Create")
          || op.equalsIgnoreCase("Delete")
          || op.toLowerCase().startsWith("edit")) {
        mappedOperations.add(MetadataOperation.VIEW_BASIC);
      } else if (op.equalsIgnoreCase("All")) {
        mappedOperations.add(MetadataOperation.ALL);
      } else {
        mappedOperations.add(MetadataOperation.fromValue(op));
      }
    }
    return mappedOperations;
  }

  private List<Map<String, Object>> getPolicies() {
    List<Map<String, Object>> policyDefs = new ArrayList<>();

    Map<String, Object> policy1 = new HashMap<>();
    policy1.put("name", "APP_ALLOW");
    policy1.put("description", "APP MARKET PLACE DEFINITION ALLOW AS OWNER");
    policy1.put("effect", "allow");
    policy1.put("operations", List.of("ViewAll"));
    policy1.put("resources", List.of("appMarketPlaceDefinition"));
    policy1.put("condition", "matchAnyTag('tags.a') && isOwner()");
    policyDefs.add(policy1);

    Map<String, Object> policy2 = new HashMap<>();
    policy2.put("name", "APP_ALLOW_2");
    policy2.put("description", "APP MARKET PLACE DEFINITION ALLOW");
    policy2.put("effect", "allow");
    policy2.put("operations", List.of("ViewBasic"));
    policy2.put("resources", List.of("appMarketPlaceDefinition"));
    policyDefs.add(policy2);

    Map<String, Object> policy3 = new HashMap<>();
    policy3.put("name", "APP_DENY");
    policy3.put("description", "APP MARKET PLACE DEFINITION DENY");
    policy3.put("effect", "deny");
    policy3.put("operations", List.of("Create", "Delete", "EditAll"));
    policy3.put("resources", List.of("appMarketPlaceDefinition"));
    policyDefs.add(policy3);

    Map<String, Object> policy4 = new HashMap<>();
    policy4.put("name", "APP_ALLOW_2");
    policy4.put("description", "APP ALLOW");
    policy4.put("effect", "allow");
    policy4.put("operations", List.of("ViewBasic"));
    policy4.put("resources", List.of("app"));
    policyDefs.add(policy4);

    Map<String, Object> policy5 = new HashMap<>();
    policy5.put("name", "APP_ALLOW_3");
    policy5.put("description", "APP DENY");
    policy5.put("effect", "deny");
    policy5.put("operations", List.of("Create", "Delete", "EditAll"));
    policy5.put("resources", List.of("app"));
    policyDefs.add(policy5);

    return policyDefs;
  }

  @Test
  void testAllowPoliciesWithoutMinimumShouldMatch() {
    setupMockPolicies(
        List.of(""), // No condition
        "ALLOW",
        List.of(List.of("table", "dashboard")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    setupMockPolicies(
        List.of(""), // No condition
        "ALLOW",
        List.of(List.of("glossary", "glossaryTerm")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.should[*].bool.must[?(@.terms._index && @.terms._index[?(@ == 'table' || @ == 'dashboard')])]",
        "Allow policy should include 'table' and 'dashboard' in should clause");

    assertFieldExists(
        jsonContext,
        "$.bool.should[*].bool.must[?(@.terms._index && @.terms._index[?(@ == 'glossary' || @ == 'glossaryterm')])]",
        "Allow policy should include 'glossary' and 'glossaryTerm' in should clause");
  }

  @Test
  void testPoliciesWithDeny() {
    setupMockPolicies(
        List.of(""),
        "ALLOW",
        List.of(List.of("table", "dashboard")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    setupMockPolicies(
        List.of(""),
        "ALLOW",
        List.of(List.of("glossary", "glossaryTerm")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    setupMockPolicies(
        List.of(""),
        "DENY",
        List.of(List.of("glossary", "glossaryTerm")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must[0].bool.should[*].bool.must[?(@.terms._index && @.terms._index[?(@ == 'table' || @ == 'dashboard')])]",
        "Allow policy should include 'table' and 'dashboard' in should clause");

    assertFieldExists(
        jsonContext,
        "$.bool.must[0].bool.should[*].bool.must[?(@.terms._index && @.terms._index[?(@ == 'glossary' || @ == 'glossaryterm')])]",
        "Allow policy should include 'glossary' and 'glossaryTerm' in should clause");

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[*].bool.must[?(@.terms._index && @.terms._index[?(@ == 'glossary' || @ == 'glossaryterm')])]",
        "Deny policy should exclude 'glossary' and 'glossaryTerm' in must_not clause");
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
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(
        generatedQuery.contains("match_all"),
        "Query should contain match_all since user inherits DataSteward role from team");
    assertTrue(generatedQuery.contains("Sensitive"), "Query should contain tag condition");
    assertFalse(generatedQuery.contains("match_none"), "Query should not be match_none");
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
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(
        generatedQuery.contains("match_all"),
        "Query should contain match_all since user's team is child of ParentTeam");
    assertTrue(generatedQuery.contains("Confidential"), "Query should contain tag condition");
    assertFalse(generatedQuery.contains("match_none"), "Query should not be match_none");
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
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    assertTrue(
        generatedQuery.contains("must_not") && generatedQuery.contains("match_all"),
        "Query should result in match_nothing since user doesn't have Admin role");
  }

  @Test
  void testAllowOnTableIncludesChildAliasesInIndexFilter() {
    SearchRepository mockRepo = mock(SearchRepository.class);
    when(mockRepo.getIndexOrAliasName(anyString()))
        .thenAnswer(invocation -> invocation.getArgument(0).toString().toLowerCase());
    when(mockRepo.getChildIndexAliases(anyString())).thenReturn(Collections.emptyList());
    when(mockRepo.getChildIndexAliases("table")).thenReturn(List.of("column"));
    Entity.setSearchRepository(mockRepo);

    setupMockPolicies(
        List.of(""),
        "ALLOW",
        List.of(List.of("table")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.terms._index[?(@ == 'table')])]",
        "Allow policy should include 'table' in _index filter");
    assertFieldExists(
        jsonContext,
        "$.bool.must[?(@.terms._index[?(@ == 'column')])]",
        "Allow policy should include 'column' (child of table) in _index filter");
  }

  @Test
  void testDenyOnTableIncludesChildAliasesInIndexFilter() {
    SearchRepository mockRepo = mock(SearchRepository.class);
    when(mockRepo.getIndexOrAliasName(anyString()))
        .thenAnswer(invocation -> invocation.getArgument(0).toString().toLowerCase());
    when(mockRepo.getChildIndexAliases(anyString())).thenReturn(Collections.emptyList());
    when(mockRepo.getChildIndexAliases("table")).thenReturn(List.of("column"));
    Entity.setSearchRepository(mockRepo);

    setupMockPolicies(
        List.of(""),
        "DENY",
        List.of(List.of("table")),
        List.of(List.of(MetadataOperation.VIEW_ALL)));

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);
    DocumentContext jsonContext = JsonPath.parse(generatedQuery);

    assertFieldExists(
        jsonContext,
        "$.bool.must_not[*].bool.must[?(@.terms._index[?(@ == 'table')])]",
        "Deny policy should include 'table' in must_not _index filter");
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[*].bool.must[?(@.terms._index[?(@ == 'column')])]",
        "Deny policy should include 'column' (child of table) in must_not _index filter");
  }

  @Test
  void testNestedQueryWorksForMappedFields() {
    // Verifies nested query produces correct structure for indexes that have the field mapped
    ElasticQueryBuilderFactory factory = new ElasticQueryBuilderFactory();

    OMQueryBuilder nested =
        factory.nestedQuery("owners", factory.termQuery("owners.id", "user-abc"));
    Query query = ((ElasticQueryBuilder) nested).build();
    String json = serializeQueryToJson(query);

    assertTrue(json.contains("\"path\":\"owners\""), "must target correct nested path");
    assertTrue(json.contains("\"owners.id\""), "must query the nested field");
    assertTrue(json.contains("\"user-abc\""), "must contain the search value");
  }

  @Test
  void testNestedQueryDoesNotFailForUnmappedFields() {
    // Verifies ignore_unmapped=true is set so indexes without the nested field don't throw errors
    ElasticQueryBuilderFactory factory = new ElasticQueryBuilderFactory();

    OMQueryBuilder nested =
        factory.nestedQuery("owners", factory.termQuery("owners.id", "user-abc"));
    Query query = ((ElasticQueryBuilder) nested).build();
    String json = serializeQueryToJson(query);

    assertTrue(
        json.contains("\"ignore_unmapped\":true"),
        "must set ignore_unmapped so query works on indexes without this nested field");
  }

  @Test
  void testStaticNestedQueryWorksForMappedFields() {
    Query inner = Query.of(q -> q.term(t -> t.field("owners.id").value("team-1")));

    Query nested =
        org.openmetadata.service.search.elasticsearch.ElasticQueryBuilder.nestedQuery(
            "owners", inner);
    String json = serializeQueryToJson(nested);

    assertTrue(json.contains("\"path\":\"owners\""), "must target correct nested path");
    assertTrue(json.contains("\"owners.id\""), "must query the nested field");
    assertTrue(json.contains("\"team-1\""), "must contain the search value");
  }

  @Test
  void testStaticNestedQueryDoesNotFailForUnmappedFields() {
    Query inner = Query.of(q -> q.term(t -> t.field("owners.id").value("team-1")));

    Query nested =
        org.openmetadata.service.search.elasticsearch.ElasticQueryBuilder.nestedQuery(
            "owners", inner);
    String json = serializeQueryToJson(nested);

    assertTrue(
        json.contains("\"ignore_unmapped\":true"),
        "must set ignore_unmapped so query works on indexes without this nested field");
  }

  /**
   * Regression for the empty-condition ALLOW leak: {@code matchAnyDomain()} with zero arguments used
   * to emit an empty bool query, which Elasticsearch evaluates as match_all, so an ALLOW rule
   * granted access to every searchable resource. The generated query must fail closed (match_none)
   * and must not contain an empty must/should clause.
   */
  @Test
  void testMatchAnyCertificationWithNoArgumentsDoesNotGrantAccess() {
    setupMockPolicies("matchAnyCertification()", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

    DocumentContext jsonContext = JsonPath.parse(generatedQuery);
    assertFieldExists(
        jsonContext,
        "$.bool.must_not[?(@.match_all)]",
        "an ALLOW rule with an empty matchAnyCertification() must fail closed to a never-matching query");
    assertFalse(
        generatedQuery.contains("\"should\":[]"),
        "no empty bool clause may be emitted, it is treated as match_all by Elasticsearch");
  }

  @Test
  void testMatchAnyDomainWithNoArgumentsDoesNotGrantAccess() {
    setupMockPolicies("matchAnyDomain()", "ALLOW");

    OMQueryBuilder finalQuery = evaluator.evaluateConditions(mockSubjectContext);
    Query elasticQuery = ((ElasticQueryBuilder) finalQuery).build();
    String generatedQuery = serializeQueryToJson(elasticQuery);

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
        "no empty bool clause may be emitted, it is treated as match_all by Elasticsearch");
    // Safe against PathNotFoundException: a match_none query omits `must` entirely.
    assertFieldDoesNotExist(
        jsonContext,
        "$.bool.must",
        "must (an empty bool is treated as match_all by Elasticsearch)");
  }
}
