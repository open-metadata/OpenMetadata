package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.schema.type.MetadataOperation.CREATE;
import static org.openmetadata.schema.type.MetadataOperation.EDIT_TAGS;
import static org.openmetadata.service.security.policyevaluator.CompiledRule.parseExpression;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.DataProductRepository;
import org.openmetadata.service.jdbi3.DatabaseRepository;
import org.openmetadata.service.jdbi3.DatabaseSchemaRepository;
import org.openmetadata.service.jdbi3.DomainRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GlossaryRepository;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.util.EntityUtil;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.spel.support.StandardEvaluationContext;

@Slf4j
class RuleEvaluatorTest {
  private static final String DATA_CONSUMER_ROLE_NAME = "DataConsumer";
  private static final String TEAM_FIELDS = "defaultRoles,parents";
  private static final Table table =
      new Table().withId(UUID.randomUUID()).withName("table").withFullyQualifiedName("test.table");
  private static User user;
  private static EvaluationContext evaluationContext;
  private static SubjectContext subjectContext;
  private static ResourceContext<?> resourceContext;
  private static final String DATA_CONSUMER_POLICY_NAME = "DataConsumerPolicy";

  private static CreateResourceContext<?> createResourceContextSchema;
  private static CreateResourceContext<?> createResourceContextDataProduct;
  private static ResourceContext<DataProduct> resourceContextDataProduct;

  private static User ownerUser;
  private static User nonOwnerUser;
  private static EntityReference ownerRef;
  private static EntityReference databaseRef;
  private static TableRepository tableRepository;

  @BeforeAll
  public static void setup() {
    TeamRepository teamRepository = stubIndexingPolicy(mock(TeamRepository.class));
    Entity.registerEntity(Team.class, Entity.TEAM, teamRepository);
    Mockito.when(teamRepository.find(any(UUID.class), any(Include.class)))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.TEAM, i.getArgument(0))),
                    Team.class));
    Mockito.when(teamRepository.getReference(any(UUID.class), any(Include.class)))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                        EntityRepository.CACHE_WITH_ID.get(
                            new ImmutablePair<>(Entity.TEAM, i.getArgument(0))),
                        Team.class)
                    .getEntityReference());

    Mockito.when(teamRepository.findByName(anyString(), any(Include.class)))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_NAME.get(
                        new ImmutablePair<>(Entity.TEAM, i.getArgument(0))),
                    Team.class));

    Mockito.when(
            teamRepository.get(
                isNull(), any(UUID.class), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.TEAM, i.getArgument(1))),
                    Team.class));

    Mockito.when(
            teamRepository.getByName(
                isNull(), anyString(), isNull(), any(Include.class), anyBoolean()))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.TEAM, i.getArgument(1))),
                    Team.class));

    RoleRepository roleRepository = stubIndexingPolicy(mock(RoleRepository.class));
    Entity.registerEntity(Role.class, Entity.ROLE, roleRepository);

    // TeamHierarchyResolver reads the team graph out of entity_relationship rather than loading a
    // Team per node, so the graph has to exist as relationship rows, not only as cached entities.
    TeamGraphFixture.install();
    TeamGraphFixture.stubReferences(teamRepository, Entity.TEAM);
    TeamGraphFixture.stubReferences(roleRepository, Entity.ROLE);

    tableRepository = stubIndexingPolicy(mock(TableRepository.class));
    Entity.registerEntity(Table.class, Entity.TABLE, tableRepository);
    Mockito.when(tableRepository.getAllTags(any()))
        .thenAnswer((Answer<List<TagLabel>>) invocationOnMock -> table.getTags());
    Mockito.when(tableRepository.getEntityType()).thenReturn(Entity.TABLE);
    Mockito.when(tableRepository.isSupportsOwners()).thenReturn(Boolean.TRUE);
    // A lazily-resolved ResourceContext asks the repository which fields authorization needs;
    // the mock would otherwise hand back null. Real repositories always return a Fields.
    Mockito.when(tableRepository.getFields(anyString())).thenReturn(EntityUtil.Fields.EMPTY_FIELDS);

    DatabaseRepository databaseRepository = stubIndexingPolicy(mock(DatabaseRepository.class));
    Mockito.when(databaseRepository.getEntityType()).thenReturn(Entity.DATABASE);
    Mockito.when(databaseRepository.isSupportsOwners()).thenReturn(Boolean.TRUE);
    Entity.registerEntity(Database.class, Entity.DATABASE, databaseRepository);

    DatabaseSchemaRepository databaseSchemaRepository =
        stubIndexingPolicy(mock(DatabaseSchemaRepository.class));
    Mockito.when(databaseSchemaRepository.getEntityType()).thenReturn(Entity.DATABASE_SCHEMA);
    Mockito.when(databaseSchemaRepository.isSupportsOwners()).thenReturn(Boolean.TRUE);
    Entity.registerEntity(DatabaseSchema.class, Entity.DATABASE_SCHEMA, databaseSchemaRepository);

    DomainRepository domainRepository = stubIndexingPolicy(mock(DomainRepository.class));
    Mockito.when(domainRepository.getEntityType()).thenReturn(Entity.DOMAIN);
    Mockito.when(domainRepository.isSupportsOwners()).thenReturn(Boolean.TRUE);
    Entity.registerEntity(Domain.class, Entity.DOMAIN, domainRepository);
    Mockito.when(domainRepository.get(isNull(), any(UUID.class), any(EntityUtil.Fields.class)))
        .thenAnswer(
            i ->
                JsonUtils.readValue(
                    EntityRepository.CACHE_WITH_ID.get(
                        new ImmutablePair<>(Entity.DOMAIN, i.getArgument(1))),
                    Domain.class));

    DataProductRepository dataProductRepository =
        stubIndexingPolicy(mock(DataProductRepository.class));
    Mockito.when(dataProductRepository.getEntityType()).thenReturn(Entity.DATA_PRODUCT);
    Mockito.when(dataProductRepository.isSupportsOwners()).thenReturn(Boolean.TRUE);
    Entity.registerEntity(DataProduct.class, Entity.DATA_PRODUCT, dataProductRepository);
    Mockito.when(dataProductRepository.getParentEntity(any(DataProduct.class), anyString()))
        .thenReturn(null); // DataProduct doesn't have direct parent, should use domains

    user = new User().withId(UUID.randomUUID()).withName("user").withFullyQualifiedName("user");
    ownerUser =
        new User().withId(UUID.randomUUID()).withName("owner").withFullyQualifiedName("owner");
    nonOwnerUser =
        new User()
            .withId(UUID.randomUUID())
            .withName("nonOwner")
            .withFullyQualifiedName("nonOwner");
    ownerRef = ownerUser.getEntityReference().withType(Entity.USER);

    Database database = new Database().withId(UUID.randomUUID()).withName("testDB");
    databaseRef = database.getEntityReference();
    DatabaseSchema schema = new DatabaseSchema().withId(UUID.randomUUID()).withName("testSchema");
    schema.setDatabase(databaseRef);
    database.setOwners(List.of(ownerRef));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DATABASE_SCHEMA, schema.getId()), JsonUtils.pojoToJson(schema));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DATABASE, database.getId()), JsonUtils.pojoToJson(database));
    Mockito.when(databaseSchemaRepository.getParentEntity(any(DatabaseSchema.class), anyString()))
        .thenAnswer(
            i -> {
              DatabaseSchema cachedSchema = i.getArgument(0);
              EntityReference dbRef = cachedSchema.getDatabase();
              if (dbRef == null) return null;
              return JsonUtils.readValue(
                  EntityRepository.CACHE_WITH_ID.get(
                      new ImmutablePair<>(Entity.DATABASE, dbRef.getId())),
                  Database.class);
            });
    createResourceContextSchema =
        Mockito.spy(new CreateResourceContext<>(Entity.DATABASE_SCHEMA, schema));

    Domain domain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("testDomain")
            .withFullyQualifiedName("testDomain")
            .withOwners(List.of(ownerRef));
    DataProduct dataProduct =
        new DataProduct()
            .withId(UUID.randomUUID())
            .withName("testDataProduct")
            .withFullyQualifiedName("testDataProduct")
            .withDomains(List.of(domain.getEntityReference()));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, domain.getId()), JsonUtils.pojoToJson(domain));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DATA_PRODUCT, dataProduct.getId()),
        JsonUtils.pojoToJson(dataProduct));
    resourceContextDataProduct =
        Mockito.spy(new ResourceContext<>(Entity.DATA_PRODUCT, dataProduct, dataProductRepository));
    createResourceContextDataProduct =
        Mockito.spy(new CreateResourceContext<>(Entity.DATA_PRODUCT, dataProduct));

    resourceContext = new ResourceContext<>(Entity.TABLE, table, tableRepository);
    subjectContext = new SubjectContext(user, null);
    RuleEvaluator ruleEvaluator = new RuleEvaluator(null, subjectContext, resourceContext);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
  }

  @Test
  void serviceEntityTypeIsCheckedAgainstTheParentReference() {
    final Table asset =
        new Table().withService(new EntityReference().withType(Entity.DATABASE_SERVICE));
    final RuleEvaluator evaluator =
        new RuleEvaluator(
            null, subjectContext, new ResourceContext<>(Entity.TABLE, asset, tableRepository));
    assertTrue(evaluator.matchAnyServiceEntityType(Entity.DATABASE_SERVICE));
    assertFalse(evaluator.matchAnyServiceEntityType(Entity.DASHBOARD_SERVICE));
    asset.setService(null);
    assertFalse(evaluator.matchAnyServiceEntityType(Entity.DATABASE_SERVICE));
  }

  @Test
  void test_noOwner() {
    // Set no owner to the entity and test noOwner method
    table.setOwners(null);
    assertTrue(evaluateExpression("noOwner()"));
    assertFalse(evaluateExpression("!noOwner()"));

    // Set owner to the entity and test noOwner method
    table.setOwners(List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    assertFalse(evaluateExpression("noOwner()"));
    assertTrue(evaluateExpression("!noOwner()"));
  }

  @Test
  void test_isOwner() {
    // Table owner is a different user (random ID) and hence isOwner returns false
    table.setOwners(
        List.of(
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType(Entity.USER)
                .withName("otherUser")));
    assertFalse(evaluateExpression("isOwner()"));
    assertTrue(evaluateExpression("!isOwner()"));

    // Table owner is same as the user in subjectContext and hence isOwner returns true
    table.setOwners(
        List.of(
            new EntityReference()
                .withId(user.getId())
                .withType(Entity.USER)
                .withName(user.getName())));
    assertTrue(evaluateExpression("isOwner()"));
    assertFalse(evaluateExpression("!isOwner()"));

    // noOwner() || isOwner() - with noOwner being true and isOwner false
    table.setOwners(null);
    assertTrue(evaluateExpression("noOwner() || isOwner()"));
    assertFalse(evaluateExpression("!noOwner() && !isOwner()"));

    // noOwner() || isOwner() - with noOwner is false and isOwner true
    table.setOwners(
        List.of(
            new EntityReference()
                .withId(user.getId())
                .withType(Entity.USER)
                .withName(user.getName())));
    assertTrue(evaluateExpression("noOwner() || isOwner()"));
    assertFalse(evaluateExpression("!noOwner() && !isOwner()"));

    // Verify that parent owner has the necessary permissions to create child entities -
    // createResourceContext
    Role dataConsumerRole = new Role().withId(UUID.randomUUID()).withName(DATA_CONSUMER_ROLE_NAME);
    ownerUser.setRoles(List.of(dataConsumerRole.getEntityReference()));
    Rule createRule =
        new Rule()
            .withResources(List.of("All"))
            .withOperations(List.of(CREATE))
            .withCondition("isOwner()")
            .withEffect(Rule.Effect.ALLOW);
    Policy policy = new Policy().withName(DATA_CONSUMER_POLICY_NAME).withRules(List.of(createRule));
    List<CompiledRule> compiledRules = List.of(new CompiledRule(createRule));
    PolicyContext policyContext =
        new PolicyContext(
            Entity.USER,
            ownerUser.getName(),
            DATA_CONSUMER_ROLE_NAME,
            policy.getName(),
            compiledRules);

    subjectContext = new SubjectContext(ownerUser, null);
    RuleEvaluator ruleEvaluator =
        new RuleEvaluator(policyContext, subjectContext, createResourceContextSchema);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertTrue(evaluateExpression("isOwner()"));

    subjectContext = new SubjectContext(nonOwnerUser, null);
    ruleEvaluator = new RuleEvaluator(policyContext, subjectContext, createResourceContextSchema);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertFalse(evaluateExpression("isOwner()"));

    // Verify that domain owner has the necessary permissions to create/edit its  dataProduct -
    // ResourceContext (edit related permissions)
    Rule editRule =
        new Rule()
            .withResources(List.of("All"))
            .withOperations(List.of(CREATE, EDIT_TAGS))
            .withCondition("isOwner()")
            .withEffect(Rule.Effect.ALLOW);
    policy = new Policy().withName(DATA_CONSUMER_POLICY_NAME).withRules(List.of(editRule));
    compiledRules = List.of(new CompiledRule(editRule));
    policyContext =
        new PolicyContext(
            Entity.USER,
            ownerUser.getName(),
            DATA_CONSUMER_ROLE_NAME,
            policy.getName(),
            compiledRules);

    subjectContext = new SubjectContext(ownerUser, null);
    ruleEvaluator = new RuleEvaluator(policyContext, subjectContext, resourceContextDataProduct);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertTrue(evaluateExpression("isOwner()"));
    ruleEvaluator =
        new RuleEvaluator(policyContext, subjectContext, createResourceContextDataProduct);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertTrue(evaluateExpression("isOwner()"));

    subjectContext = new SubjectContext(nonOwnerUser, null);
    ruleEvaluator = new RuleEvaluator(policyContext, subjectContext, resourceContextDataProduct);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertFalse(evaluateExpression("isOwner()"));
    ruleEvaluator =
        new RuleEvaluator(policyContext, subjectContext, createResourceContextDataProduct);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertFalse(evaluateExpression("isOwner()"));
  }

  @Test
  void test_isReviewer() {
    GlossaryRepository glossaryRepository = stubIndexingPolicy(mock(GlossaryRepository.class));
    Entity.registerEntity(Glossary.class, Entity.GLOSSARY, glossaryRepository);

    User reviewer = new User().withId(UUID.randomUUID()).withName("reviewerUser");
    EntityReference reviewerRef =
        new EntityReference()
            .withId(reviewer.getId())
            .withType(Entity.USER)
            .withName("reviewerUser");

    Glossary glossary =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("testGlossary")
            .withReviewers(List.of(reviewerRef));

    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.GLOSSARY, glossary.getId()), JsonUtils.pojoToJson(glossary));

    SubjectContext subjectContext = new SubjectContext(reviewer, null);

    ResourceContext<Glossary> glossaryResourceContext =
        new ResourceContext<>(Entity.GLOSSARY, glossary, glossaryRepository);

    RuleEvaluator ruleEvaluator = new RuleEvaluator(null, subjectContext, glossaryResourceContext);
    EvaluationContext evaluationContext = new StandardEvaluationContext(ruleEvaluator);

    assertTrue(
        parseExpression("isReviewer()").getValue(evaluationContext, Boolean.class),
        "Reviewer user should return true for isReviewer()");

    User otherUser = new User().withId(UUID.randomUUID()).withName("otherUser");
    SubjectContext otherSubjectContext = new SubjectContext(otherUser, null);
    ruleEvaluator = new RuleEvaluator(null, otherSubjectContext, glossaryResourceContext);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertFalse(
        parseExpression("isReviewer()").getValue(evaluationContext, Boolean.class),
        "Non-reviewer user should return false for isReviewer()");

    Glossary createGlossary =
        new Glossary()
            .withId(UUID.randomUUID())
            .withName("createGlossary")
            .withReviewers(List.of(reviewerRef));
    CreateResourceContext<Glossary> createResourceContext =
        new CreateResourceContext<>(Entity.GLOSSARY, createGlossary);
    ruleEvaluator = new RuleEvaluator(null, subjectContext, createResourceContext);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    assertFalse(
        parseExpression("isReviewer()").getValue(evaluationContext, Boolean.class),
        "Self-assigned reviewer on CREATE should return false for isReviewer()");
  }

  @Test
  void test_matchAllTags() {
    table.withTags(getTags("tag1", "tag2", "tag3"));

    // All tags present
    assertTrue(evaluateExpression("matchAllTags('tag1', 'tag2', 'tag3')"));
    assertFalse(evaluateExpression("!matchAllTags('tag1', 'tag2', 'tag3')"));
    assertTrue(evaluateExpression("matchAllTags('tag1', 'tag2')"));
    assertFalse(evaluateExpression("!matchAllTags('tag1', 'tag2')"));
    assertTrue(evaluateExpression("matchAllTags('tag1')"));
    assertFalse(evaluateExpression("!matchAllTags('tag1')"));

    // Tag 'tag4' is missing
    assertFalse(evaluateExpression("matchAllTags('tag1', 'tag2', 'tag3', 'tag4')"));
    assertTrue(evaluateExpression("!matchAllTags('tag1', 'tag2', 'tag3', 'tag4')"));
    assertFalse(evaluateExpression("matchAllTags('tag1', 'tag2', 'tag4')"));
    assertTrue(evaluateExpression("!matchAllTags('tag1', 'tag2', 'tag4')"));
    assertFalse(evaluateExpression("matchAllTags('tag2', 'tag4')"));
    assertTrue(evaluateExpression("!matchAllTags('tag2', 'tag4')"));
    assertFalse(evaluateExpression("matchAllTags('tag4')"));
    assertTrue(evaluateExpression("!matchAllTags('tag4')"));
  }

  @Test
  void test_matchAllTags_withNullTags() {
    // Test the scenario where getTags() returns null (e.g., due to deny policies)
    // Set table tags to null to simulate the deny policy scenario
    table.setTags(null);

    // Create a mock ResourceContext that returns null for getTags()
    ResourceContext<?> nullTagsResourceContext = Mockito.spy(resourceContext);
    Mockito.when(nullTagsResourceContext.getTags()).thenReturn(null);

    // Create RuleEvaluator with the mock context
    RuleEvaluator ruleEvaluator = new RuleEvaluator(null, subjectContext, nullTagsResourceContext);
    EvaluationContext testEvaluationContext = new StandardEvaluationContext(ruleEvaluator);

    // Test that matchAllTags handles null tags gracefully without throwing NPE
    // Before the fix, this would throw: "Cannot invoke \"java.util.List.toArray()\" because
    // \"tags\" is null"
    Boolean result =
        parseExpression("matchAllTags('tag1', 'tag2')")
            .getValue(testEvaluationContext, Boolean.class);
    assertNotEquals(Boolean.TRUE, result, "matchAllTags should return false when tags is null");

    // Test with single tag
    result = parseExpression("matchAllTags('tag1')").getValue(testEvaluationContext, Boolean.class);
    assertNotEquals(Boolean.TRUE, result, "matchAllTags should return false when tags is null");
  }

  @Test
  void test_matchAnyTag() {
    table.withTags(getTags("tag1", "tag2", "tag3"));

    // Tag is present
    assertTrue(evaluateExpression("matchAnyTag('tag1', 'tag2', 'tag3', 'tag4')"));
    assertFalse(evaluateExpression("!matchAnyTag('tag1', 'tag2', 'tag3', 'tag4')"));
    assertTrue(evaluateExpression("matchAnyTag('tag1', 'tag2', 'tag4')"));
    assertFalse(evaluateExpression("!matchAnyTag('tag1', 'tag2', 'tag4')"));
    assertTrue(evaluateExpression("matchAnyTag('tag1', 'tag2', 'tag4')"));
    assertFalse(evaluateExpression("!matchAnyTag('tag1', 'tag2', 'tag4')"));
    assertTrue(evaluateExpression("matchAnyTag('tag1', 'tag4')"));
    assertFalse(evaluateExpression("!matchAnyTag('tag1', 'tag4')"));

    // Tag `tag4` is not present
    assertFalse(evaluateExpression("matchAnyTag('tag4')"));
    assertTrue(evaluateExpression("!matchAnyTag('tag4')"));
  }

  @Test
  void test_matchAnyDomain() {
    EntityReference finance =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withName("Finance")
            .withFullyQualifiedName("Domain.Finance");
    EntityReference procurement =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withName("Procurement")
            .withFullyQualifiedName("Domain.Procurement");

    CreateResourceContext<?> contextWithDomains = mock(CreateResourceContext.class);
    Mockito.when(contextWithDomains.getDomains()).thenReturn(listOf(finance, procurement));
    StandardEvaluationContext ctx =
        new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, contextWithDomains));

    // Resource belongs to Finance; both the first and the second input match
    assertTrue(
        parseExpression("matchAnyDomain('Domain.Finance', 'Domain.Engineering')")
            .getValue(ctx, Boolean.class));
    assertTrue(
        parseExpression("matchAnyDomain('Domain.Engineering', 'Domain.Procurement')")
            .getValue(ctx, Boolean.class));
    assertTrue(parseExpression("matchAnyDomain('Domain.Finance')").getValue(ctx, Boolean.class));
    assertFalse(parseExpression("!matchAnyDomain('Domain.Finance')").getValue(ctx, Boolean.class));

    // Domain.Finance is not present in the resource's domains
    assertFalse(
        parseExpression("matchAnyDomain('Domain.Engineering')").getValue(ctx, Boolean.class));
    assertTrue(
        parseExpression("!matchAnyDomain('Domain.Engineering')").getValue(ctx, Boolean.class));
    assertFalse(
        parseExpression("matchAnyDomain('Domain.Engineering', 'Domain.Marketing')")
            .getValue(ctx, Boolean.class));

    // Resource with no domains never matches
    CreateResourceContext<?> contextNoDomains = mock(CreateResourceContext.class);
    Mockito.when(contextNoDomains.getDomains()).thenReturn(new ArrayList<>());
    StandardEvaluationContext emptyCtx =
        new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, contextNoDomains));
    assertFalse(
        parseExpression("matchAnyDomain('Domain.Finance')").getValue(emptyCtx, Boolean.class));
    assertTrue(
        parseExpression("!matchAnyDomain('Domain.Finance')").getValue(emptyCtx, Boolean.class));

    // getDomains() returning null must not blow up
    CreateResourceContext<?> contextNullDomains = mock(CreateResourceContext.class);
    Mockito.when(contextNullDomains.getDomains()).thenReturn(null);
    StandardEvaluationContext nullCtx =
        new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, contextNullDomains));
    assertFalse(
        parseExpression("matchAnyDomain('Domain.Finance')").getValue(nullCtx, Boolean.class));

    // A null resource context never matches
    StandardEvaluationContext noResourceCtx =
        new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, null));
    assertFalse(
        parseExpression("matchAnyDomain('Domain.Finance')").getValue(noResourceCtx, Boolean.class));
  }

  @Test
  void test_matchAnyDomain_matchesTheExactSubDomainFqnOnly() {
    EntityReference payments =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withName("Payments")
            .withFullyQualifiedName("Finance.Payments");
    CreateResourceContext<?> context = mock(CreateResourceContext.class);
    Mockito.when(context.getDomains()).thenReturn(listOf(payments));
    StandardEvaluationContext ctx =
        new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, context));

    assertTrue(parseExpression("matchAnyDomain('Finance.Payments')").getValue(ctx, Boolean.class));
    // Like matchAnyTag, the match is on the exact FQN: neither the parent domain nor the
    // sub-domain's bare name matches. Widening this later would silently widen existing policies.
    assertFalse(parseExpression("matchAnyDomain('Finance')").getValue(ctx, Boolean.class));
    assertFalse(parseExpression("matchAnyDomain('Payments')").getValue(ctx, Boolean.class));
  }

  @Test
  void test_matchAnyDomain_duringExpressionValidation() {
    // The validating RuleEvaluator has no resource context; the function must only resolve the
    // referenced domains and return false instead of throwing or NPE-ing.
    StandardEvaluationContext ctx = new StandardEvaluationContext(new RuleEvaluator(false));
    assertFalse(
        parseExpression("matchAnyDomain('Domain.Finance', 'Domain.Procurement')")
            .getValue(ctx, Boolean.class));
    assertTrue(parseExpression("!matchAnyDomain('Domain.Finance')").getValue(ctx, Boolean.class));
  }

  @Test
  void test_matchAnyCertification() {
    // Certification is not Present
    assertTrue(evaluateExpression("!matchAnyCertification('Certification.Gold')"));
    assertTrue(
        evaluateExpression("!matchAnyCertification('Certification.Gold', 'Certification.Silver')"));
    assertFalse(evaluateExpression("matchAnyCertification('Certification.Bronze')"));

    table.withCertification(
        new AssetCertification().withTagLabel(new TagLabel().withTagFQN("Certification.Gold")));

    // Certification is present
    assertTrue(
        evaluateExpression("matchAnyCertification('Certification.Gold', 'Certification.Silver')"));
    assertFalse(
        evaluateExpression("!matchAnyCertification('Certification.Gold', 'Certification.Silver')"));
    assertTrue(evaluateExpression("matchAnyCertification('Certification.Gold')"));
    assertFalse(evaluateExpression("!matchAnyCertification('Certification.Gold')"));

    // Certification is different
    assertFalse(
        evaluateExpression(
            "matchAnyCertification('Certification.Bronze', 'Certification.Silver')"));
    assertTrue(
        evaluateExpression(
            "!matchAnyCertification('Certification.Bronze', 'Certification.Silver')"));
    assertFalse(evaluateExpression("matchAnyCertification('Certification.Bronze')"));
    assertTrue(evaluateExpression("!matchAnyCertification('Certification.Bronze')"));
  }

  @Test
  void test_matchAnyClassification_matchesAClassificationLabelTheWriteAddsOrRemoves() {
    assertTrue(matchAnyClassification("'PII'", classificationLabel("PII.Sensitive")));
    assertTrue(matchAnyClassification("'PII'", classificationLabel("PII.Sensitive.Restricted")));
    assertTrue(matchAnyClassification("'Tier', 'PII'", classificationLabel("PII.Sensitive")));
    assertTrue(
        matchAnyClassification(
            "'\"Data.Class\"'", classificationLabel("\"Data.Class\".Confidential")));
  }

  @Test
  void test_matchAnyClassification_matchesANeedlesslyQuotedSpellingOnEitherSide() {
    assertTrue(matchAnyClassification("'PII'", classificationLabel("\"PII\".Sensitive")));
    assertTrue(matchAnyClassification("'\"PII\"'", classificationLabel("PII.Sensitive")));
  }

  @Test
  void test_matchAnyClassification_ignoresLabelsOutsideTheClassification() {
    assertFalse(matchAnyClassification("'PII'", classificationLabel("PersonalData.Personal")));
    assertFalse(matchAnyClassification("'PII'", classificationLabel("PIIX.Sensitive")));
    assertFalse(
        matchAnyClassification(
            "'PII'",
            new TagLabel().withTagFQN("PII.Term").withSource(TagLabel.TagSource.GLOSSARY)));
    assertFalse(
        matchAnyClassification(
            "'PII'",
            classificationLabel("PII.Sensitive").withLabelType(TagLabel.LabelType.DERIVED)));
  }

  /** Before a write is built there are no changed labels, so the condition does not match. */
  @Test
  void test_matchAnyClassification_isFalseWhenTheRequestChangesNoLabels() {
    ResourceContextInterface stored = mock(ResourceContextInterface.class);
    Mockito.when(stored.getTags()).thenReturn(List.of(classificationLabel("PII.Sensitive")));
    ResourceContextInterface unchanged = new UpdatedDomainsResourceContext(stored, List.of());

    assertFalse(
        parseExpression("matchAnyClassification('PII')")
            .getValue(
                new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, unchanged)),
                Boolean.class));
    assertFalse(
        parseExpression("matchAnyClassification('PII')")
            .getValue(
                new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, null)),
                Boolean.class));
  }

  @Test
  void test_changedTagsResourceContext_delegatesEverythingButTheChangedLabels() {
    ResourceContextInterface stored = mock(ResourceContextInterface.class);
    List<EntityReference> owners = List.of(new EntityReference().withId(UUID.randomUUID()));
    List<TagLabel> storedTags = List.of(classificationLabel("PersonalData.Personal"));
    List<EntityReference> domains = List.of(new EntityReference().withId(UUID.randomUUID()));
    Mockito.when(stored.getResource()).thenReturn(Entity.TABLE);
    Mockito.when(stored.getOwners()).thenReturn(owners);
    Mockito.when(stored.getTags()).thenReturn(storedTags);
    Mockito.when(stored.getEntity()).thenReturn((EntityInterface) table);
    Mockito.when(stored.getResolvedEntity()).thenReturn((EntityInterface) table);
    Mockito.when(stored.getLoadedFields()).thenReturn(Set.of(Entity.FIELD_TAGS));
    Mockito.when(stored.getDomains()).thenReturn(domains);
    List<TagLabel> changed = List.of(classificationLabel("PII.Sensitive"));

    ChangedTagsResourceContext context = new ChangedTagsResourceContext(stored, changed);

    assertEquals(Entity.TABLE, context.getResource());
    assertEquals(owners, context.getOwners());
    assertEquals(storedTags, context.getTags());
    assertEquals(table, context.getEntity());
    assertEquals(table, context.getResolvedEntity());
    assertEquals(Set.of(Entity.FIELD_TAGS), context.getLoadedFields());
    assertEquals(domains, context.getDomains());
    assertEquals(changed, context.getChangedTags());
  }

  private Boolean matchAnyClassification(String classifications, TagLabel changed) {
    ResourceContextInterface context =
        new ChangedTagsResourceContext(mock(ResourceContextInterface.class), List.of(changed));
    return parseExpression("matchAnyClassification(" + classifications + ")")
        .getValue(
            new StandardEvaluationContext(new RuleEvaluator(null, subjectContext, context)),
            Boolean.class);
  }

  private static TagLabel classificationLabel(String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL);
  }

  @Test
  void test_matchAnyCertification_nullEntity() {
    ResourceContextInterface nullEntityContext = mock(ResourceContextInterface.class);
    Mockito.when(nullEntityContext.getEntity()).thenReturn(null);

    RuleEvaluator ruleEvaluator = new RuleEvaluator(null, subjectContext, nullEntityContext);
    EvaluationContext ctx = new StandardEvaluationContext(ruleEvaluator);

    assertFalse(
        parseExpression("matchAnyCertification('Certification.Gold')")
            .getValue(ctx, Boolean.class));
    assertTrue(
        parseExpression("!matchAnyCertification('Certification.Gold')")
            .getValue(ctx, Boolean.class));
  }

  @Test
  void test_matchAnyCertification_nullResourceContext() {
    RuleEvaluator ruleEvaluator = new RuleEvaluator(null, subjectContext, null);
    EvaluationContext ctx = new StandardEvaluationContext(ruleEvaluator);

    assertFalse(
        parseExpression("matchAnyCertification('Certification.Gold')")
            .getValue(ctx, Boolean.class));
    assertTrue(
        parseExpression("!matchAnyCertification('Certification.Gold')")
            .getValue(ctx, Boolean.class));
  }

  @Test
  void test_matchTeam() {
    // Create a team hierarchy
    Team team1 = createTeam("team1", null);
    Team team11 = createTeam("team11", "team1");
    Team team12 = createTeam("team12", "team1");
    Team team111 = createTeam("team111", "team11");

    // Resource belongs to team111 and the Policy executed is coming from team111
    table.setOwners(List.of(team111.getEntityReference()));
    updatePolicyContext("team111");
    for (Team team : listOf(team111)) { // For users in team111 hierarchy matchTeam is true
      user.setTeams(listOf(team.getEntityReference()));
      assertTrue(evaluateExpression("matchTeam()"));
    }
    for (Team team :
        listOf(team1, team12, team11)) { // For users not in team111 hierarchy matchTeam is false
      user.setTeams(listOf(team.getEntityReference()));
      assertFalse(evaluateExpression("matchTeam()"), "Failed for team " + team.getName());
    }

    // Resource belongs to team111 and the Policy executed is coming from team11
    updatePolicyContext("team11");
    for (Team team : listOf(team11, team111)) { // For users in team11 hierarchy matchTeam is true
      user.setTeams(listOf(team.getEntityReference()));
      assertTrue(evaluateExpression("matchTeam()"));
    }
    for (Team team :
        listOf(team1, team12)) { // For users not in team11 hierarchy matchTeam is false
      user.setTeams(listOf(team.getEntityReference()));
      assertFalse(evaluateExpression("matchTeam()"), "Failed for team " + team.getName());
    }

    // Resource belongs to team111 and the Policy executed is coming from team1
    updatePolicyContext("team1");
    for (Team team :
        listOf(team1, team11, team111, team12)) { // For users in team1 hierarchy matchTeam is true
      user.setTeams(listOf(team.getEntityReference()));
      assertTrue(evaluateExpression("matchTeam()"));
    }
  }

  @Test
  void test_inAnyTeam() {
    // Create a team hierarchy
    Team team1 = createTeam("team1", null);
    createTeam("team11", "team1");
    Team team12 = createTeam("team12", "team1");
    Team team111 = createTeam("team111", "team11");

    // User in team111 - that means user is also in parent teams team11 and team1
    user.setTeams(listOf(team111.getEntityReference()));
    assertTrue(evaluateExpression("inAnyTeam('team1')"));
    assertTrue(evaluateExpression("inAnyTeam('team11')"));
    assertTrue(evaluateExpression("inAnyTeam('team111')"));
    assertFalse(evaluateExpression("inAnyTeam('team12')"));

    // User in team12 - that means user is also in parent team team1
    user.setTeams(listOf(team12.getEntityReference()));
    assertTrue(evaluateExpression("inAnyTeam('team1')"));
    assertTrue(evaluateExpression("inAnyTeam('team12')"));
    assertFalse(evaluateExpression("inAnyTeam('team111', 'team11')"));

    // User in team1 with no parents
    user.setTeams(listOf(team1.getEntityReference()));
    assertTrue(evaluateExpression("inAnyTeam('team1')"));
    assertFalse(evaluateExpression("inAnyTeam('team12', 'team11', 'team111')"));
  }

  @Test
  void test_hasAnyRole() {
    // Create a team hierarchy
    Team team1 = createTeamWithRole("team1", null);
    Team team11 = createTeamWithRole("team11", "team1");
    Team team111 = createTeamWithRole("team111", "team11");
    user.setRoles(listOf(createRole("user").getEntityReference()));

    // User in team111 inherits all roles
    user.setTeams(listOf(team111.getEntityReference()));
    for (String role : listOf("user", "team111", "team11", "team1")) {
      assertTrue(evaluateExpression(String.format("hasAnyRole('%s')", role)));
    }

    // User in team11 inherits all roles except team111
    user.setTeams(listOf(team11.getEntityReference()));
    for (String role : listOf("user", "team11", "team1")) {
      assertTrue(evaluateExpression(String.format("hasAnyRole('%s')", role)));
    }

    // User in team1 does not have parent team to inherit from
    user.setTeams(listOf(team1.getEntityReference()));
    for (String role : listOf("user", "team1")) {
      assertTrue(evaluateExpression(String.format("hasAnyRole('%s')", role)));
    }
  }

  @Test
  void test_isTaskFiler() {
    User filer = new User().withId(UUID.randomUUID()).withName("filer");
    User other = new User().withId(UUID.randomUUID()).withName("other");
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withName("test-task")
            .withFullyQualifiedName("test-task")
            .withCreatedBy(filer.getEntityReference().withType(Entity.USER).withName("filer"));

    TaskResourceContext taskContext = new TaskResourceContext(task);

    // Filer sees themselves as the task filer
    SubjectContext filerSubject = new SubjectContext(filer, null);
    RuleEvaluator evaluator = new RuleEvaluator(null, filerSubject, taskContext);
    EvaluationContext ctx = new StandardEvaluationContext(evaluator);
    assertTrue(parseExpression("isTaskFiler()").getValue(ctx, Boolean.class));

    // Another user does not match the filer
    SubjectContext otherSubject = new SubjectContext(other, null);
    evaluator = new RuleEvaluator(null, otherSubject, taskContext);
    ctx = new StandardEvaluationContext(evaluator);
    assertFalse(parseExpression("isTaskFiler()").getValue(ctx, Boolean.class));

    // Task with no createdBy is not filed by anyone
    Task unowned = new Task().withId(UUID.randomUUID()).withName("unowned");
    TaskResourceContext unownedContext = new TaskResourceContext(unowned);
    evaluator = new RuleEvaluator(null, filerSubject, unownedContext);
    ctx = new StandardEvaluationContext(evaluator);
    assertFalse(parseExpression("isTaskFiler()").getValue(ctx, Boolean.class));
  }

  @Test
  void test_isTaskAssignee_directAndTeam() {
    Team team = createTeam("approvers", null);
    User assignee = new User().withId(UUID.randomUUID()).withName("assignee");
    User teamMember =
        new User()
            .withId(UUID.randomUUID())
            .withName("teamMember")
            .withTeams(List.of(team.getEntityReference()));
    User outsider = new User().withId(UUID.randomUUID()).withName("outsider");

    EntityReference assigneeRef = assignee.getEntityReference().withType(Entity.USER);
    EntityReference teamRef = team.getEntityReference().withType(Entity.TEAM);
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withName("assign-task")
            .withAssignees(List.of(assigneeRef, teamRef));

    TaskResourceContext taskContext = new TaskResourceContext(task);

    RuleEvaluator evaluator =
        new RuleEvaluator(null, new SubjectContext(assignee, null), taskContext);
    EvaluationContext ctx = new StandardEvaluationContext(evaluator);
    assertTrue(parseExpression("isTaskAssignee()").getValue(ctx, Boolean.class));

    evaluator = new RuleEvaluator(null, new SubjectContext(teamMember, null), taskContext);
    ctx = new StandardEvaluationContext(evaluator);
    assertTrue(parseExpression("isTaskAssignee()").getValue(ctx, Boolean.class));

    evaluator = new RuleEvaluator(null, new SubjectContext(outsider, null), taskContext);
    ctx = new StandardEvaluationContext(evaluator);
    assertFalse(parseExpression("isTaskAssignee()").getValue(ctx, Boolean.class));
  }

  @Test
  void test_isTaskReviewer() {
    User reviewer = new User().withId(UUID.randomUUID()).withName("reviewer");
    User other = new User().withId(UUID.randomUUID()).withName("notReviewer");
    EntityReference reviewerRef = reviewer.getEntityReference().withType(Entity.USER);
    Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withName("review-task")
            .withReviewers(List.of(reviewerRef));

    TaskResourceContext taskContext = new TaskResourceContext(task);

    RuleEvaluator evaluator =
        new RuleEvaluator(null, new SubjectContext(reviewer, null), taskContext);
    EvaluationContext ctx = new StandardEvaluationContext(evaluator);
    assertTrue(parseExpression("isTaskReviewer()").getValue(ctx, Boolean.class));

    evaluator = new RuleEvaluator(null, new SubjectContext(other, null), taskContext);
    ctx = new StandardEvaluationContext(evaluator);
    assertFalse(parseExpression("isTaskReviewer()").getValue(ctx, Boolean.class));
  }

  @Test
  void test_taskSpecificConditionsReturnFalseForNonTaskResources() {
    // Each of the three task conditions must be safely false when the resource is not a task.
    RuleEvaluator evaluator = new RuleEvaluator(null, subjectContext, resourceContext);
    EvaluationContext ctx = new StandardEvaluationContext(evaluator);
    assertFalse(parseExpression("isTaskFiler()").getValue(ctx, Boolean.class));
    assertFalse(parseExpression("isTaskAssignee()").getValue(ctx, Boolean.class));
    assertFalse(parseExpression("isTaskReviewer()").getValue(ctx, Boolean.class));
  }

  @Test
  void test_isAdminUser() {
    User adminTarget =
        new User().withId(UUID.randomUUID()).withName("admin-target").withIsAdmin(true);
    User regularTarget = new User().withId(UUID.randomUUID()).withName("regular-target");

    assertTrue(evaluateUserResourceCondition(adminTarget, "isAdminUser()"));
    assertFalse(evaluateUserResourceCondition(adminTarget, "!isAdminUser()"));
    assertFalse(evaluateUserResourceCondition(regularTarget, "isAdminUser()"));
    assertTrue(evaluateUserResourceCondition(regularTarget, "!isAdminUser()"));
  }

  @Test
  void test_isBotUser() {
    User botTarget = new User().withId(UUID.randomUUID()).withName("bot-target").withIsBot(true);
    User regularTarget = new User().withId(UUID.randomUUID()).withName("regular-target");

    assertTrue(evaluateUserResourceCondition(botTarget, "isBotUser()"));
    assertFalse(evaluateUserResourceCondition(botTarget, "isAdminUser()"));
    assertFalse(evaluateUserResourceCondition(regularTarget, "isBotUser()"));
  }

  @Test
  void test_userSpecificConditionsReturnFalseForNonUserResources() {
    RuleEvaluator evaluator = new RuleEvaluator(null, subjectContext, resourceContext);
    EvaluationContext ctx = new StandardEvaluationContext(evaluator);
    assertFalse(parseExpression("isAdminUser()").getValue(ctx, Boolean.class));
    assertFalse(parseExpression("isBotUser()").getValue(ctx, Boolean.class));
  }

  private Boolean evaluateUserResourceCondition(User target, String condition) {
    ResourceContext<User> userResourceContext = new ResourceContext<>(Entity.USER, target, null);
    RuleEvaluator evaluator = new RuleEvaluator(null, subjectContext, userResourceContext);
    EvaluationContext ctx = new StandardEvaluationContext(evaluator);
    return parseExpression(condition).getValue(ctx, Boolean.class);
  }

  /**
   * A ResourceContext built with neither an id nor a name never resolves an entity, so every
   * attribute a policy condition reads comes back empty - and nothing reports that it did. A tag
   * condition then answers the same way whether or not the tag is present, which makes a Deny fire
   * on every entity in one polarity and on none in the other. This is the root cause of #31941; the
   * fix is that callers holding a specific entity must pass its identity in.
   */
  @Test
  void test_bareResourceContextCannotSeeTags() {
    table.withTags(getTags("MCP.DEMO"));

    RuleEvaluator bare =
        new RuleEvaluator(null, subjectContext, new ResourceContext<>(Entity.TABLE));
    EvaluationContext bareContext = new StandardEvaluationContext(bare);

    assertFalse(
        parseExpression("matchAnyTag('MCP.DEMO')").getValue(bareContext, Boolean.class),
        "an unresolved context reads a present tag as absent");
    assertTrue(
        parseExpression("!matchAnyTag('MCP.DEMO')").getValue(bareContext, Boolean.class),
        "so the negated form is true for a tagged entity, and a Deny over-blocks");

    // The entity-scoped context, which is what the fixed callers build, sees the truth.
    assertTrue(evaluateExpression("matchAnyTag('MCP.DEMO')"));
    assertFalse(evaluateExpression("!matchAnyTag('MCP.DEMO')"));
  }

  @Test
  void test_isImpersonated() {
    try {
      assertFalse(evaluateExpression("isImpersonated()"));
      assertFalse(evaluateExpression("impersonatedBy('McpApplicationBot')"));

      ImpersonationContext.setImpersonatedBy("McpApplicationBot");
      assertTrue(evaluateExpression("isImpersonated()"));
      assertTrue(evaluateExpression("impersonatedBy('McpApplicationBot')"));
      assertTrue(evaluateExpression("impersonatedBy('ingestion-bot', 'McpApplicationBot')"));
      assertFalse(evaluateExpression("impersonatedBy('ingestion-bot')"));

      // An application bot's entity name and its user name differ only in case, and either one can
      // be what a policy author copies in, so a rule written with the user name must still fire.
      assertTrue(evaluateExpression("impersonatedBy('mcpapplicationbot')"));
    } finally {
      ImpersonationContext.clear();
    }
  }

  /**
   * Case-insensitive matching must not also fold distinct letters: {@code equalsIgnoreCase} equates
   * a dotless {@code ı} with {@code i}, so a bot named with one would satisfy a rule naming another.
   */
  @Test
  void test_impersonatedByDoesNotFoldDistinctLetters() {
    try {
      ImpersonationContext.setImpersonatedBy("mcpappl\u0131cationbot");
      assertFalse(evaluateExpression("impersonatedBy('McpApplicationBot')"));
    } finally {
      ImpersonationContext.clear();
    }
  }

  /**
   * Policy authoring runs the same expression with no request behind it. The attribution must not
   * leak into validation, otherwise saving a policy from an impersonated session evaluates
   * differently than saving it from a normal one.
   */
  @Test
  void test_isImpersonatedIsInertDuringValidation() {
    try {
      ImpersonationContext.setImpersonatedBy("McpApplicationBot");
      CompiledRule.validateExpression("isImpersonated()", Boolean.class);
      CompiledRule.validateExpression("!isImpersonated()", Boolean.class);
    } finally {
      ImpersonationContext.clear();
    }
  }

  private Boolean evaluateExpression(String condition) {
    return parseExpression(condition).getValue(evaluationContext, Boolean.class);
  }

  private List<TagLabel> getTags(String... tags) {
    List<TagLabel> tagLabels = new ArrayList<>();
    for (String tag : tags) {
      tagLabels.add(new TagLabel().withTagFQN(tag));
    }
    return tagLabels;
  }

  private Team createTeam(String teamName, String parentName) {
    UUID teamId = UUID.nameUUIDFromBytes(teamName.getBytes(StandardCharsets.UTF_8));
    Team team = new Team().withName(teamName).withId(teamId);
    if (parentName != null) {
      UUID parentId = UUID.nameUUIDFromBytes(parentName.getBytes(StandardCharsets.UTF_8));
      EntityReference parentTeam =
          Entity.getEntityReferenceById(Entity.TEAM, parentId, Include.NON_DELETED);
      team.setParents(listOf(parentTeam));
    }
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.TEAM, team.getId()), JsonUtils.pojoToJson(team));
    TeamGraphFixture.register(team);
    return team;
  }

  private Team createTeamWithRole(String teamName, String parentName) {
    Team team = createTeam(teamName, parentName);
    Role role = createRole(teamName); // Create a role with same name as the teamName
    team.setDefaultRoles(listOf(role.getEntityReference()));
    team.setInheritedRoles(new ArrayList<>());
    for (EntityReference parent : listOrEmpty(team.getParents())) {
      Team parentTeam =
          Entity.getEntity(Entity.TEAM, parent.getId(), TEAM_FIELDS, Include.NON_DELETED);
      team.getInheritedRoles().addAll(listOrEmpty(parentTeam.getDefaultRoles()));
      team.getInheritedRoles().addAll(listOrEmpty(parentTeam.getInheritedRoles()));
    }
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.TEAM, team.getId()), JsonUtils.pojoToJson(team));
    TeamGraphFixture.register(team);
    return team;
  }

  private Role createRole(String roleName) {
    UUID roleId = UUID.nameUUIDFromBytes(roleName.getBytes(StandardCharsets.UTF_8));
    Role role = new Role().withName(roleName).withId(roleId);
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.ROLE, role.getId()), JsonUtils.pojoToJson(role));
    return role;
  }

  private void updatePolicyContext(String team) {
    PolicyContext policyContext = new PolicyContext(Entity.TEAM, team, null, null, null);
    RuleEvaluator ruleEvaluator = new RuleEvaluator(policyContext, subjectContext, resourceContext);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
  }

  @Test
  void test_hasDomain() {
    // Create domain hierarchy with proper FQN setup
    Domain rootDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Engineering")
            .withFullyQualifiedName("Engineering");

    Domain subDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Backend")
            .withFullyQualifiedName("Engineering.Backend")
            .withParent(rootDomain.getEntityReference());

    Domain subSubDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("APIs")
            .withFullyQualifiedName("Engineering.Backend.APIs")
            .withParent(subDomain.getEntityReference());

    Domain unrelatedDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Marketing")
            .withFullyQualifiedName("Marketing");

    // Cache domains for Entity.getEntity calls
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, rootDomain.getId()), JsonUtils.pojoToJson(rootDomain));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, subDomain.getId()), JsonUtils.pojoToJson(subDomain));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, subSubDomain.getId()),
        JsonUtils.pojoToJson(subSubDomain));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, unrelatedDomain.getId()),
        JsonUtils.pojoToJson(unrelatedDomain));

    // Test 1: User with no domains should not have access
    user.setDomains(null);
    table.setDomains(List.of(rootDomain.getEntityReference()));
    assertFalse(evaluateExpression("hasDomain()"));
    assertTrue(evaluateExpression("!hasDomain()"));

    // Test 2: User with direct domain access
    user.setDomains(List.of(rootDomain.getEntityReference()));
    table.setDomains(List.of(rootDomain.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));
    assertFalse(evaluateExpression("!hasDomain()"));

    // Test 3: User with parent domain should have access to sub-domain resources
    user.setDomains(List.of(rootDomain.getEntityReference()));
    table.setDomains(List.of(subDomain.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));
    assertFalse(evaluateExpression("!hasDomain()"));

    // Test 4: User with parent domain should have access to nested sub-domain resources
    user.setDomains(List.of(rootDomain.getEntityReference()));
    table.setDomains(List.of(subSubDomain.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));
    assertFalse(evaluateExpression("!hasDomain()"));

    // Test 5: User should not have access to unrelated domains
    user.setDomains(List.of(rootDomain.getEntityReference()));
    table.setDomains(List.of(unrelatedDomain.getEntityReference()));
    assertFalse(evaluateExpression("hasDomain()"));
    assertTrue(evaluateExpression("!hasDomain()"));

    // Test 6: User with multiple domains
    user.setDomains(
        Arrays.asList(rootDomain.getEntityReference(), unrelatedDomain.getEntityReference()));
    table.setDomains(List.of(subDomain.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));

    // Test 7: Resource with no domains - everyone has access
    user.setDomains(List.of(rootDomain.getEntityReference()));
    table.setDomains(null);
    assertTrue(evaluateExpression("hasDomain()"));

    // Test 8: Resource with multiple domains
    user.setDomains(List.of(rootDomain.getEntityReference()));
    table.setDomains(
        Arrays.asList(subDomain.getEntityReference(), unrelatedDomain.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));
  }

  @Test
  void test_hasDomain_withComplexHierarchy() {
    // Create a more complex domain hierarchy with proper FQNs
    Domain company =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Company")
            .withFullyQualifiedName("Company");

    Domain engineering =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Engineering")
            .withFullyQualifiedName("Company.Engineering")
            .withParent(company.getEntityReference());

    Domain dataEngineering =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("DataEngineering")
            .withFullyQualifiedName("Company.Engineering.DataEngineering")
            .withParent(engineering.getEntityReference());

    Domain analytics =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Analytics")
            .withFullyQualifiedName("Company.Analytics")
            .withParent(company.getEntityReference());

    // Cache domains
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, company.getId()), JsonUtils.pojoToJson(company));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, engineering.getId()), JsonUtils.pojoToJson(engineering));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, dataEngineering.getId()),
        JsonUtils.pojoToJson(dataEngineering));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, analytics.getId()), JsonUtils.pojoToJson(analytics));

    // Test: User with Engineering domain should have access to DataEngineering resources
    user.setDomains(List.of(engineering.getEntityReference()));
    table.setDomains(List.of(dataEngineering.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));

    // Test: User with Engineering domain should NOT have access to Analytics resources
    user.setDomains(List.of(engineering.getEntityReference()));
    table.setDomains(List.of(analytics.getEntityReference()));
    assertFalse(evaluateExpression("hasDomain()"));

    // Test: User with Company domain should have access to all sub-domains
    user.setDomains(List.of(company.getEntityReference()));
    table.setDomains(List.of(dataEngineering.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));

    table.setDomains(List.of(analytics.getEntityReference()));
    assertTrue(evaluateExpression("hasDomain()"));
  }

  @Test
  void test_hasDomain_edgeCases_realFQNFormat() {
    // Test edge cases for domain hierarchy matching using proper OpenMetadata FQN format

    // Edge Case 1: Domains with dots in names (quoted format)
    Domain corpDomain = createDomain("Corp.Domain", "\"Corp.Domain\"");
    Domain corpSubDomain = createDomain("Sub.Division", "\"Corp.Domain\".\"Sub.Division\"");
    Domain corpDifferent = createDomain("Other.Division", "\"Corp.Domain\".\"Other.Division\"");

    user.setDomains(List.of(corpDomain.getEntityReference()));
    table.setDomains(List.of(corpSubDomain.getEntityReference()));
    assertTrue(
        evaluateExpression("hasDomain()"),
        "User with '\"Corp.Domain\"' should have access to '\"Corp.Domain\".\"Sub.Division\"'"
            + " resources");

    user.setDomains(List.of(corpDomain.getEntityReference()));
    table.setDomains(List.of(corpDifferent.getEntityReference()));
    assertTrue(
        evaluateExpression("hasDomain()"),
        "User with '\"Corp.Domain\"' should have access to '\"Corp.Domain\".\"Other.Division\"'"
            + " resources");

    // Edge Case 2: Similar but different root domains
    Domain engineering = createDomain("Engineering", "Engineering");
    Domain engineeringOps = createDomain("EngineeringOps", "EngineeringOps");

    user.setDomains(List.of(engineering.getEntityReference()));
    table.setDomains(List.of(engineeringOps.getEntityReference()));
    assertFalse(
        evaluateExpression("hasDomain()"),
        "User with 'Engineering' domain should NOT have access to 'EngineeringOps' resources");

    // Edge Case 3: Multi-level hierarchy with quoted names
    Domain rootWithDots = createDomain("AI.ML", "\"AI.ML\"");
    Domain level2 = createDomain("Models.Production", "\"AI.ML\".\"Models.Production\"");
    Domain level3 = createDomain("Team.Alpha", "\"AI.ML\".\"Models.Production\".\"Team.Alpha\"");

    // Test root can access deep levels
    user.setDomains(List.of(rootWithDots.getEntityReference()));
    table.setDomains(List.of(level3.getEntityReference()));
    assertTrue(
        evaluateExpression("hasDomain()"),
        "User with root domain should have access to deep hierarchy");

    // Test middle level can access child but not parent
    user.setDomains(List.of(level2.getEntityReference()));
    table.setDomains(List.of(level3.getEntityReference()));
    assertTrue(
        evaluateExpression("hasDomain()"), "User with middle level should have access to child");

    user.setDomains(List.of(level2.getEntityReference()));
    table.setDomains(List.of(rootWithDots.getEntityReference()));
    assertFalse(
        evaluateExpression("hasDomain()"),
        "User with middle level should NOT have access to parent");

    // Edge Case 4: Empty/null domains
    user.setDomains(null);
    table.setDomains(List.of(engineering.getEntityReference()));
    assertFalse(evaluateExpression("hasDomain()"), "User with null domains should not have access");

    user.setDomains(List.of(engineering.getEntityReference()));
    table.setDomains(null);
    assertTrue(
        evaluateExpression("hasDomain()"),
        "Resource with null domains should allow access to any user");

    // Edge Case 5: Mixed quoted and unquoted
    Domain simpleRoot = createDomain("SimpleRoot", "SimpleRoot");
    Domain quotedChild = createDomain("Child.With.Dots", "SimpleRoot.\"Child.With.Dots\"");

    user.setDomains(List.of(simpleRoot.getEntityReference()));
    table.setDomains(List.of(quotedChild.getEntityReference()));
    assertTrue(
        evaluateExpression("hasDomain()"),
        "User with simple root should have access to child with quoted segments");
  }

  private Domain createDomain(String name, String fqn) {
    Domain domain =
        new Domain().withId(UUID.randomUUID()).withName(name).withFullyQualifiedName(fqn);
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, domain.getId()), JsonUtils.pojoToJson(domain));
    return domain;
  }

  @Test
  void test_hasDomain_hierarchicalAccess_parentDomainUsersCanAccessSubDomainResources() {
    // This test explicitly demonstrates that hasDomain() includes hierarchical access
    // where users with parent domain access can access resources in sub-domains

    // Create domain hierarchy: Finance -> Finance.Accounting -> Finance.Accounting.Payroll
    Domain financeDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Finance")
            .withFullyQualifiedName("Finance");

    Domain accountingDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Accounting")
            .withFullyQualifiedName("Finance.Accounting")
            .withParent(financeDomain.getEntityReference());

    Domain payrollDomain =
        new Domain()
            .withId(UUID.randomUUID())
            .withName("Payroll")
            .withFullyQualifiedName("Finance.Accounting.Payroll")
            .withParent(accountingDomain.getEntityReference());

    // Cache domains for Entity.getEntity calls
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, financeDomain.getId()),
        JsonUtils.pojoToJson(financeDomain));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, accountingDomain.getId()),
        JsonUtils.pojoToJson(accountingDomain));
    EntityRepository.CACHE_WITH_ID.put(
        new ImmutablePair<>(Entity.DOMAIN, payrollDomain.getId()),
        JsonUtils.pojoToJson(payrollDomain));

    // MAIN TEST: User with Finance domain access should have access to Payroll resources
    // This is the core functionality - parent domain users can access sub-domain resources
    EntityReference financeRef = financeDomain.getEntityReference();
    EntityReference payrollRef = payrollDomain.getEntityReference();
    EntityReference accountingRef = accountingDomain.getEntityReference();

    user.setDomains(List.of(financeRef));
    table.setDomains(List.of(payrollRef));

    // This assertion proves that hasDomain() checks sub-domains hierarchically
    assertTrue(
        evaluateExpression("hasDomain()"),
        "User with Finance domain should have access to Finance.Accounting.Payroll resources");

    // Also test with intermediate domain
    table.setDomains(List.of(accountingRef));
    assertTrue(
        evaluateExpression("hasDomain()"),
        "User with Finance domain should have access to Finance.Accounting resources");

    // Test the opposite - user with sub-domain should NOT have access to parent domain resources
    user.setDomains(List.of(payrollRef));
    table.setDomains(List.of(financeRef));
    assertFalse(
        evaluateExpression("hasDomain()"),
        "User with Payroll domain should NOT have access to Finance domain resources");

    // Test with policy expression combinations
    user.setDomains(List.of(financeRef));
    table.setDomains(List.of(payrollRef));

    // Set up table with proper owner to test complex expressions
    table.setOwners(List.of(user.getEntityReference()));
    assertTrue(
        evaluateExpression("hasDomain() && !noOwner()"),
        "Complex expression with hasDomain should work for sub-domain access");

    // Test with no owner
    table.setOwners(null);
    assertTrue(
        evaluateExpression("hasDomain() || noOwner()"),
        "hasDomain should work correctly in OR expressions");
  }

  @Test
  void test_hasDomain_onCreate_needsTheContainersDomainAndEveryRequestedDomain() {
    EntityReference finance =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DOMAIN)
            .withName("Finance")
            .withFullyQualifiedName("Finance");
    EntityReference marketing =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DOMAIN)
            .withName("Marketing")
            .withFullyQualifiedName("Marketing");
    SubjectContext marketer =
        new SubjectContext(new User().withName("marketer").withDomains(List.of(marketing)), null);

    assertFalse(hasDomainOnCreate(marketer, List.of(finance), List.of(marketing)));
    assertFalse(hasDomainOnCreate(marketer, List.of(marketing), List.of(finance)));
    assertFalse(hasDomainOnCreate(marketer, List.of(), List.of(finance)));
    assertTrue(hasDomainOnCreate(marketer, List.of(marketing), List.of(marketing)));
    assertTrue(hasDomainOnCreate(marketer, List.of(marketing), List.of()));
    assertTrue(hasDomainOnCreate(marketer, List.of(), List.of()));
  }

  private static boolean hasDomainOnCreate(
      SubjectContext subject, List<EntityReference> container, List<EntityReference> requested) {
    CreateResourceContext<?> create = mock(CreateResourceContext.class);
    Mockito.when(create.getContainerDomains()).thenReturn(container);
    Mockito.when(create.getRequestedDomains()).thenReturn(requested);
    return new RuleEvaluator(null, subject, create).hasDomain();
  }

  @Test
  void test_noDomain() {
    // Test 1: Entity with no domains assigned
    CreateResourceContext<?> contextNoDomains = mock(CreateResourceContext.class);
    Mockito.when(contextNoDomains.getDomains()).thenReturn(new ArrayList<>());

    RuleEvaluator ruleEvaluatorNoDomains =
        new RuleEvaluator(null, subjectContext, contextNoDomains);
    StandardEvaluationContext contextEmpty = new StandardEvaluationContext(ruleEvaluatorNoDomains);

    // Should return true when entity has no domains
    Boolean noDomainResult = parseExpression("noDomain()").getValue(contextEmpty, Boolean.class);
    assertTrue(noDomainResult);

    // Test 2: Entity with null domains (no parent entities)
    CreateResourceContext<?> contextNullDomains = mock(CreateResourceContext.class);
    Mockito.when(contextNullDomains.getDomains()).thenReturn(null);

    RuleEvaluator ruleEvaluatorNullDomains =
        new RuleEvaluator(null, subjectContext, contextNullDomains);
    StandardEvaluationContext contextNull = new StandardEvaluationContext(ruleEvaluatorNullDomains);

    // Should return true when getDomains() returns null
    Boolean noDomainNullResult = parseExpression("noDomain()").getValue(contextNull, Boolean.class);
    assertTrue(noDomainNullResult);

    // Test 3: Entity with directly assigned domains
    EntityReference domainRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withName("Engineering")
            .withFullyQualifiedName("Engineering");

    CreateResourceContext<?> contextWithDomains = mock(CreateResourceContext.class);
    Mockito.when(contextWithDomains.getDomains()).thenReturn(listOf(domainRef));

    RuleEvaluator ruleEvaluatorWithDomains =
        new RuleEvaluator(null, subjectContext, contextWithDomains);
    StandardEvaluationContext contextWithDomainsEval =
        new StandardEvaluationContext(ruleEvaluatorWithDomains);

    // Should return false when entity has domains
    Boolean hasDomainResult =
        parseExpression("noDomain()").getValue(contextWithDomainsEval, Boolean.class);
    assertFalse(hasDomainResult);

    // Test 4: Entity with inherited domains from parent
    EntityReference inheritedDomainRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withName("DataScience")
            .withFullyQualifiedName("DataScience");

    CreateResourceContext<?> contextWithInheritedDomains = mock(CreateResourceContext.class);
    Mockito.when(contextWithInheritedDomains.getDomains()).thenReturn(listOf(inheritedDomainRef));

    RuleEvaluator ruleEvaluatorWithInheritedDomains =
        new RuleEvaluator(null, subjectContext, contextWithInheritedDomains);
    StandardEvaluationContext contextInherited =
        new StandardEvaluationContext(ruleEvaluatorWithInheritedDomains);

    // Should return false when entity has inherited domains
    Boolean inheritedDomainResult =
        parseExpression("noDomain()").getValue(contextInherited, Boolean.class);
    assertTrue(inheritedDomainResult != null && !inheritedDomainResult);

    // Test 5: Entity with multiple domains (direct + inherited)
    EntityReference domain2Ref =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withName("Marketing")
            .withFullyQualifiedName("Marketing");

    CreateResourceContext<?> contextWithMultipleDomains = mock(CreateResourceContext.class);
    Mockito.when(contextWithMultipleDomains.getDomains())
        .thenReturn(listOf(domainRef, inheritedDomainRef, domain2Ref));

    RuleEvaluator ruleEvaluatorWithMultipleDomains =
        new RuleEvaluator(null, subjectContext, contextWithMultipleDomains);
    StandardEvaluationContext contextMultiple =
        new StandardEvaluationContext(ruleEvaluatorWithMultipleDomains);

    // Should return false when entity has multiple domains
    Boolean multipleDomainResult =
        parseExpression("noDomain()").getValue(contextMultiple, Boolean.class);
    assertTrue(multipleDomainResult != null && !multipleDomainResult);

    // Test 6: Negation tests - !noDomain()
    Boolean negatedNoDomainEmpty =
        parseExpression("!noDomain()").getValue(contextEmpty, Boolean.class);
    assertTrue(negatedNoDomainEmpty != null && !negatedNoDomainEmpty);

    Boolean negatedNoDomainWithDomains =
        parseExpression("!noDomain()").getValue(contextWithDomainsEval, Boolean.class);
    assertTrue(negatedNoDomainWithDomains != null && negatedNoDomainWithDomains);

    Boolean negatedNoDomainInherited =
        parseExpression("!noDomain()").getValue(contextInherited, Boolean.class);
    assertTrue(negatedNoDomainInherited != null && negatedNoDomainInherited);
  }

  @AfterEach
  void resetContext() {
    subjectContext = new SubjectContext(user, null);
    RuleEvaluator ruleEvaluator = new RuleEvaluator(null, subjectContext, resourceContext);
    evaluationContext = new StandardEvaluationContext(ruleEvaluator);
    LOG.info("Context reset to default state after test completion.");
  }

  @AfterAll
  static void tearDownAll() {
    TeamGraphFixture.uninstall();
  }

  /**
   * These repository registrations are global and never torn down, so each stand-in has to answer
   * the indexing policy hooks the way a real repository does. A bare mock answers false, which
   * would make {@link Entity#isSearchIndexable} report every entity of that type as non-indexable
   * for the rest of the JVM and break unrelated tests that run later.
   */
  private static <T extends EntityRepository<?>> T stubIndexingPolicy(T repository) {
    Mockito.doReturn(true).when(repository).isSearchIndexable(any());
    Mockito.doReturn(true).when(repository).isVectorEmbeddable(any());
    return repository;
  }
}
