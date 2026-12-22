/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.ResultSetFormatter;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.rdf.model.StmtIterator;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;
import org.openmetadata.mcp.AuthEnrichedMcpContextExtractor;
import org.openmetadata.mcp.McpServer;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.rdf.RdfProjectionStateResolver;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.SparqlQueryExecutionGuard;
import org.openmetadata.service.rdf.storage.JenaFusekiStorage;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.rdf.storage.SparqlReadResult;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.ReferenceScope;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.CatalogPrincipal;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ImpersonationAuthorizer;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * End-to-end MCP regression exercising {@link SparqlQueryTool#execute} with real {@code
 * ListAccess.forFuseki} policy compilation, real {@link JsonLdTranslator} nested-tag projection
 * ({@code om:policyTagFQN}), real {@link JenaFusekiStorage} HTTP pushdown, and real SPARQL
 * execution filtered by {@code X-OpenMetadata-Policy-Ast}.
 */
class SparqlQueryToolPolicyPushdownTest {
  private AutoCloseable policyEnforcement;

  @BeforeEach
  void enforceKnowledgeGraphPolicies() {
    policyEnforcement = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterEach
  void restorePolicyEnforcement() throws Exception {
    policyEnforcement.close();
  }

  private static final String BASE_URI = "https://open-metadata.org/";
  private static final String OM_NS = "https://open-metadata.org/ontology/";
  private static final String WRITE_TIMEOUT_HEADER = "X-OpenMetadata-Write-Timeout-Ms";
  private static final String MAX_UPLOAD_HEADER = "X-OpenMetadata-Max-Upload-Bytes";
  private static final String QUERY_TIMEOUT_HEADER = "X-OpenMetadata-Query-Timeout-Ms";
  private static final String UPDATE_TIMEOUT_HEADER = "X-OpenMetadata-Update-Timeout-Ms";
  private static final String POLICY_AST_HEADER = "X-OpenMetadata-Policy-Ast";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final UUID ALLOWED_TABLE_ID =
      UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID DENIED_ML_MODEL_ID =
      UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID DENIED_FINANCE_TABLE_ID =
      UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID ENG_DOMAIN_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
  private static final UUID FIN_DOMAIN_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
  private static final UUID PII_TAG_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

  @Test
  void mcpSparqlToolFiltersDeniedAndNestedTagEntitiesAndAggregatesAndFailsClosed()
      throws Exception {
    Model projectedGraph = buildCanonicalProjectedGraph();
    String allowedTableUri = BASE_URI + "entity/table/" + ALLOWED_TABLE_ID;
    String deniedMlModelUri = BASE_URI + "entity/mlmodel/" + DENIED_ML_MODEL_ID;
    String deniedFinanceTableUri = BASE_URI + "entity/table/" + DENIED_FINANCE_TABLE_ID;

    AtomicBoolean advertisePolicyAst = new AtomicBoolean(true);
    AtomicReference<String> lastReceivedAstHeader = new AtomicReference<>();
    HttpServer server =
        startPolicyFilteringFusekiServer(projectedGraph, advertisePolicyAst, lastReceivedAstHeader);

    try {
      String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/om";
      RdfConfiguration config =
          new RdfConfiguration()
              .withEnabled(true)
              .withStorageType(RdfConfiguration.StorageType.FUSEKI)
              .withRemoteEndpoint(URI.create(endpoint));

      UUID roleId = UUID.randomUUID();
      UUID policyId = UUID.randomUUID();
      EntityReference policyRef =
          new EntityReference().withId(policyId).withType(Entity.POLICY).withName("EngNoPiiPolicy");
      EntityReference roleRef =
          new EntityReference().withId(roleId).withType(Entity.ROLE).withName("EngReaderRole");
      Policy engNoPiiPolicy =
          new Policy()
              .withId(policyId)
              .withName("EngNoPiiPolicy")
              .withEnabled(true)
              .withRules(
                  List.of(
                      policyRule(Rule.Effect.ALLOW, "matchAnyDomain('Engineering')"),
                      policyRule(Rule.Effect.DENY, "matchAnyTag('PII.Sensitive')")));
      Role engReaderRole =
          new Role().withId(roleId).withName("EngReaderRole").withPolicies(List.of(policyRef));
      User aliceUser =
          new User()
              .withId(UUID.randomUUID())
              .withName("alice-rdf-mcp-e2e")
              .withIsAdmin(false)
              .withRoles(List.of(roleRef));
      SubjectContext alice = new SubjectContext(aliceUser, null);
      CatalogSecurityContext aliceCtx =
          new CatalogSecurityContext(
              new CatalogPrincipal(aliceUser.getName(), "alice@example.com"),
              "https",
              "jwt",
              Set.of());

      @SuppressWarnings("unchecked")
      EntityRepository<Policy> policyRepo = mock(EntityRepository.class);
      when(policyRepo.getFields("teams")).thenReturn(Fields.EMPTY_FIELDS);
      when(policyRepo.listAfter(isNull(), any(), any(), anyInt(), isNull()))
          .thenReturn(new ResultList<>(List.of(), null, null, 0));

      SubjectCache.invalidateUser(aliceUser.getName());
      try (JenaFusekiStorage storage = new JenaFusekiStorage(config);
          MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<DefaultAuthorizer> authorizerMock = mockStatic(DefaultAuthorizer.class)) {
        entityMock.when(() -> Entity.getEntityRepository(Entity.POLICY)).thenReturn(policyRepo);
        entityMock
            .when(
                () ->
                    Entity.getEntityByName(
                        anyString(), anyString(), anyString(), any(Include.class)))
            .thenReturn(aliceUser);
        entityMock
            .when(() -> Entity.getEntity(Entity.ROLE, roleId, "policies", Include.NON_DELETED))
            .thenReturn(engReaderRole);
        entityMock
            .when(() -> Entity.getEntity(Entity.POLICY, policyId, "rules", Include.NON_DELETED))
            .thenReturn(engNoPiiPolicy);
        ListAccess.currentTeamDenies();
        assertFalse(SubjectCache.getPolicies(aliceUser.getName()).isEmpty());
        authorizerMock.when(() -> DefaultAuthorizer.getSubjectContext(aliceCtx)).thenReturn(alice);

        RdfRepository repository = repositoryBackedBy(config, storage);
        SparqlQueryTool tool =
            new SparqlQueryTool(
                () -> repository,
                SparqlQueryExecutionGuard.shared()::execute,
                () -> RdfProjectionState.READY);

        String selectAssets =
            "SELECT ?s WHERE { ?s a <https://open-metadata.org/ontology/DataAsset> } ORDER BY ?s";
        String countAssets =
            "SELECT (COUNT(?s) AS ?cnt) WHERE { ?s a <https://open-metadata.org/ontology/DataAsset> }";

        // 1. Non-admin MCP SELECT returns only allowed Engineering table (nested-tag MlModel and
        // Finance table excluded)
        SparqlQueryTool.Result selectResult =
            tool.execute(mock(Authorizer.class), aliceCtx, Map.of("query", selectAssets));
        assertNotNull(lastReceivedAstHeader.get(), "MCP non-admin query must send Policy AST");
        List<String> bindings = bindingValues(selectResult.body(), "s");
        assertEquals(List.of(allowedTableUri), bindings);
        assertFalse(bindings.contains(deniedMlModelUri));
        assertFalse(bindings.contains(deniedFinanceTableUri));

        // 2. Non-admin MCP aggregate COUNT returns 1 (not 3)
        SparqlQueryTool.Result countResult =
            tool.execute(mock(Authorizer.class), aliceCtx, Map.of("query", countAssets));
        assertEquals(List.of("1"), bindingValues(countResult.body(), "cnt"));
      }

      // 3. When Fuseki does not advertise Policy AST pushdown, MCP non-admin query fails closed
      advertisePolicyAst.set(false);
      try (JenaFusekiStorage legacyStorage = new JenaFusekiStorage(config);
          MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<DefaultAuthorizer> authorizerMock = mockStatic(DefaultAuthorizer.class)) {
        entityMock.when(() -> Entity.getEntityRepository(Entity.POLICY)).thenReturn(policyRepo);
        ListAccess.currentTeamDenies();
        authorizerMock.when(() -> DefaultAuthorizer.getSubjectContext(aliceCtx)).thenReturn(alice);

        RdfRepository legacyRepo = repositoryBackedBy(config, legacyStorage);
        SparqlQueryTool legacyTool =
            new SparqlQueryTool(
                () -> legacyRepo,
                SparqlQueryExecutionGuard.shared()::execute,
                () -> RdfProjectionState.READY);

        RuntimeException rejected =
            assertThrows(
                RuntimeException.class,
                () ->
                    legacyTool.execute(
                        mock(Authorizer.class),
                        aliceCtx,
                        Map.of(
                            "query",
                            "SELECT ?s WHERE { ?s a <https://open-metadata.org/ontology/DataAsset> }")));
        assertTrue(
            rejected.getMessage().contains(RdfPolicyFilterUnavailableException.CALLER_MESSAGE),
            rejected.getMessage());
        assertFalse(rejected.getMessage().contains(POLICY_AST_HEADER), rejected.getMessage());
      } finally {
        SubjectCache.invalidateUser(aliceUser.getName());
      }
    } finally {
      server.stop(0);
    }
  }

  private static final String FIXTURE_ROOT = BASE_URI + "entity/table/" + ALLOWED_TABLE_ID;
  private static final String ALLOWED_FIXTURE = BASE_URI + "entity/table/allowed-fixture";
  private static final String DENIED_FIXTURE = BASE_URI + "entity/table/denied-fixture";
  private static final String IMPERSONATING_BOT = "fixture-reader-bot";

  @ParameterizedTest
  @EnumSource(GraphRead.class)
  void graphToolsApplyTheDispatchersImpersonationPolicy(GraphRead read) throws Exception {
    User user =
        new User().withId(UUID.randomUUID()).withName("rdf-impersonation-" + read.ordinal());
    Model fixtures = graphReadFixtures();
    try (var entities = mockStatic(Entity.class);
        var repositories = mockStatic(RdfRepository.class);
        var projection = mockStatic(RdfProjectionStateResolver.class);
        var grants = mockStatic(ImpersonationAuthorizer.class)) {
      prepareImpersonationPolicy(entities, user);
      RdfRepository repository = graphReadRepository(fixtures);
      repositories.when(RdfRepository::getInstanceOrNull).thenReturn(repository);
      projection
          .when(() -> RdfProjectionStateResolver.resolveConfiguredForScope(any()))
          .thenReturn(RdfProjectionState.READY);

      GraphToolServer server = new GraphToolServer(user.getName());
      JsonNode direct = server.read(read, Map.of("Authorization", "fixture-token"));
      JsonNode impersonated =
          server.read(
              read,
              Map.of(
                  "Authorization",
                  "fixture-token",
                  AuthEnrichedMcpContextExtractor.IMPERSONATE_USER_HEADER,
                  user.getName()));
      for (String field : read.resultFields) {
        assertFalse(fieldText(direct.path(field)).contains(ALLOWED_FIXTURE));
        String visible = fieldText(impersonated.path(field));
        assertTrue(
            visible.contains(ALLOWED_FIXTURE), () -> field + " did not return the visible fixture");
        assertFalse(visible.contains(DENIED_FIXTURE));
      }
    } finally {
      SubjectCache.invalidateUser(user.getName());
      fixtures.close();
    }
  }

  private static String fieldText(JsonNode field) {
    return field.isTextual() ? field.textValue() : field.toString();
  }

  private static void prepareImpersonationPolicy(MockedStatic<Entity> entities, User user) {
    var policy =
        new Policy()
            .withId(UUID.randomUUID())
            .withName("GraphFixtures")
            .withEnabled(true)
            .withRules(
                List.of(
                    policyRule(
                        Rule.Effect.ALLOW,
                        "impersonatedBy('"
                            + IMPERSONATING_BOT
                            + "') && matchAnyTag('Fixture.Visible')")));
    var role =
        new Role()
            .withId(UUID.randomUUID())
            .withName("GraphFixtureRole")
            .withPolicies(
                List.of(new EntityReference().withId(policy.getId()).withType(Entity.POLICY)));
    user.withRoles(List.of(new EntityReference().withId(role.getId()).withType(Entity.ROLE)));
    @SuppressWarnings("unchecked")
    EntityRepository<Policy> policyRepo = mock(EntityRepository.class);
    when(policyRepo.getFields("teams")).thenReturn(Fields.EMPTY_FIELDS);
    when(policyRepo.listAfter(isNull(), any(), any(), anyInt(), isNull()))
        .thenReturn(new ResultList<>(List.of(), null, null, 0));
    entities.when(() -> Entity.getEntityRepository(Entity.POLICY)).thenReturn(policyRepo);
    entities
        .when(
            () -> Entity.getEntityByName(anyString(), anyString(), anyString(), any(Include.class)))
        .thenReturn(user);
    entities
        .when(() -> Entity.getEntity(Entity.ROLE, role.getId(), "policies", Include.NON_DELETED))
        .thenReturn(role);
    entities
        .when(() -> Entity.getEntity(Entity.POLICY, policy.getId(), "rules", Include.NON_DELETED))
        .thenReturn(policy);
    ListAccess.currentTeamDenies();
    assertFalse(SubjectCache.getPolicies(user.getName()).isEmpty());
  }

  private static Model graphReadFixtures() {
    Model graph = ModelFactory.createDefaultModel();
    Resource tag =
        graph
            .createResource("urn:fixture:shared-tag")
            .addLiteral(graph.createProperty(OM_NS, "tagFQN"), "Fixture.Shared");
    Property policyTag = graph.createProperty(OM_NS, "policyTagFQN");
    Property linked = graph.createProperty("urn:fixture:linked");
    Resource root = graph.createResource(FIXTURE_ROOT).addLiteral(policyTag, "Fixture.Visible");
    Resource allowed =
        graph.createResource(ALLOWED_FIXTURE).addLiteral(policyTag, "Fixture.Visible");
    Resource denied = graph.createResource(DENIED_FIXTURE).addLiteral(policyTag, "Fixture.Hidden");
    for (Resource fixture : List.of(allowed, denied)) {
      fixture
          .addProperty(RDF.type, graph.createResource(OM_NS + "Table"))
          .addProperty(graph.createProperty(OM_NS, "hasTag"), tag);
      root.addProperty(linked, fixture);
    }
    return graph;
  }

  private static RdfRepository graphReadRepository(Model fixtures) {
    RdfRepository repository = mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getBaseUri()).thenReturn(BASE_URI);
    when(repository.readSparqlQuery(anyString(), anyString(), any(AccessScope.class)))
        .thenAnswer(
            read ->
                SparqlReadResult.of(
                    queryFixtures(fixtures, read.getArgument(0), read.getArgument(2))));
    return repository;
  }

  private static String queryFixtures(Model fixtures, String sparql, AccessScope scope)
      throws IOException {
    String policy =
        ListAccess.forFuseki(scope.subjectOrNull(), List.of(MetadataOperation.VIEW_BASIC), false)
            .query();
    Model visible = filterGraphByPolicyAst(fixtures, policy);
    Dataset dataset = DatasetFactory.create(visible);
    dataset.addNamedModel(BASE_URI + "graph/knowledge", visible);
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    try (QueryExecution query = QueryExecutionFactory.create(sparql, dataset)) {
      if (query.getQuery().isSelectType()) {
        ResultSetFormatter.outputAsJSON(body, query.execSelect());
      } else {
        Model result =
            query.getQuery().isDescribeType() ? query.execDescribe() : query.execConstruct();
        RDFDataMgr.write(body, result, Lang.NTRIPLES);
      }
    } finally {
      dataset.close();
      visible.close();
    }
    return body.toString(StandardCharsets.UTF_8);
  }

  private enum GraphRead {
    NEIGHBORHOOD(
        "entity_neighborhood",
        Map.of("entityId", ALLOWED_TABLE_ID.toString(), "entityType", "table", "depth", 1),
        List.of("triples", "edges")),
    TAG("find_by_tag", Map.of("tagFqn", "Fixture.Shared"), List.of("results")),
    DESCRIPTION("ontology_describe", Map.of("resource", FIXTURE_ROOT), List.of("body"));

    private final String name;
    private final Map<String, Object> arguments;
    private final List<String> resultFields;

    GraphRead(String name, Map<String, Object> arguments, List<String> resultFields) {
      this.name = name;
      this.arguments = arguments;
      this.resultFields = resultFields;
    }
  }

  private static final class GraphToolServer extends McpServer {
    GraphToolServer(String user) {
      super(new DefaultToolContext(), null);
      authorizer = mock(Authorizer.class);
      jwtFilter = mock(JwtFilter.class);
      when(jwtFilter.getCatalogSecurityContext("fixture-token"))
          .thenReturn(new CatalogSecurityContext(() -> user, "https", "jwt", Set.of()));
      when(jwtFilter.getCatalogSecurityContext("fixture-token", null, user))
          .thenReturn(
              new CatalogSecurityContext(
                  () -> user, "https", "jwt", Set.of(), false, IMPERSONATING_BOT));
    }

    JsonNode read(GraphRead read, Map<String, Object> headers) {
      var tool = McpSchema.Tool.builder(read.name, Map.of("type", "object")).build();
      var request = McpSchema.CallToolRequest.builder(read.name).arguments(read.arguments).build();
      var result = getTool(tool).callHandler().apply(McpTransportContext.create(headers), request);
      assertFalse(result.isError(), () -> result.content().toString());
      return MAPPER.valueToTree(result.structuredContent());
    }
  }

  private static RdfRepository repositoryBackedBy(
      RdfConfiguration config, JenaFusekiStorage storage) {
    RdfRepository repository = mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getConfig()).thenReturn(config);
    when(repository.readAssertedSparqlQuery(anyString(), anyString(), any(AccessScope.class)))
        .thenAnswer(
            inv ->
                storage.readSparqlQuery(
                    inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
    when(repository.executeAssertedSparqlQuery(anyString(), anyString()))
        .thenThrow(new AssertionError("Non-admin MCP query must not drop caller AccessScope"));
    return repository;
  }

  private static Model buildCanonicalProjectedGraph() {
    JsonLdTranslator translator =
        new JsonLdTranslator(
            JsonUtils.getObjectMapper(),
            BASE_URI,
            (entityType, fqns) -> Map.of("PII.Sensitive", PII_TAG_ID),
            ReferenceScope.ALL);

    EntityReference engDomain =
        new EntityReference()
            .withId(ENG_DOMAIN_ID)
            .withType(Entity.DOMAIN)
            .withName("Engineering")
            .withFullyQualifiedName("Engineering");
    EntityReference finDomain =
        new EntityReference()
            .withId(FIN_DOMAIN_ID)
            .withType(Entity.DOMAIN)
            .withName("Finance")
            .withFullyQualifiedName("Finance");

    Table allowedTable = tableEntity(ALLOWED_TABLE_ID, "orders", "svc.db.schema.orders", engDomain);

    MlModel deniedMlModel =
        mlModelEntity(
            DENIED_ML_MODEL_ID,
            "churn_model",
            "mlsvc.churn_model",
            engDomain,
            List.of(
                new MlFeature()
                    .withName("customer_ssn")
                    .withTags(
                        List.of(
                            new TagLabel()
                                .withTagFQN("PII.Sensitive")
                                .withSource(TagLabel.TagSource.CLASSIFICATION)))));

    Table deniedFinanceTable =
        tableEntity(DENIED_FINANCE_TABLE_ID, "payroll", "svc.db.schema.payroll", finDomain);

    Model graph = ModelFactory.createDefaultModel();
    graph.add(translator.toRdf(allowedTable));
    graph.add(translator.toRdf(deniedMlModel));
    graph.add(translator.toRdf(deniedFinanceTable));

    Property dataAssetType = graph.createProperty(OM_NS, "DataAsset");
    Property fqnProp = graph.createProperty(OM_NS, "fullyQualifiedName");
    graph.add(
        graph.createResource(BASE_URI + "entity/table/" + ALLOWED_TABLE_ID),
        RDF.type,
        dataAssetType);
    graph.add(
        graph.createResource(BASE_URI + "entity/mlmodel/" + DENIED_ML_MODEL_ID),
        RDF.type,
        dataAssetType);
    graph.add(
        graph.createResource(BASE_URI + "entity/table/" + DENIED_FINANCE_TABLE_ID),
        RDF.type,
        dataAssetType);
    graph.add(
        graph.createResource(BASE_URI + "entity/domain/" + ENG_DOMAIN_ID), fqnProp, "Engineering");
    graph.add(
        graph.createResource(BASE_URI + "entity/domain/" + FIN_DOMAIN_ID), fqnProp, "Finance");
    return graph;
  }

  private static Table tableEntity(UUID id, String name, String fqn, EntityReference domain) {
    Table table =
        new Table() {
          @Override
          public EntityReference getEntityReference() {
            return new EntityReference()
                .withId(getId())
                .withType(Entity.TABLE)
                .withName(getName())
                .withFullyQualifiedName(getFullyQualifiedName());
          }
        };
    return table.withId(id).withName(name).withFullyQualifiedName(fqn).withDomains(List.of(domain));
  }

  private static MlModel mlModelEntity(
      UUID id, String name, String fqn, EntityReference domain, List<MlFeature> features) {
    MlModel model =
        new MlModel() {
          @Override
          public EntityReference getEntityReference() {
            return new EntityReference()
                .withId(getId())
                .withType(Entity.MLMODEL)
                .withName(getName())
                .withFullyQualifiedName(getFullyQualifiedName());
          }
        };
    return model
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(fqn)
        .withDomains(List.of(domain))
        .withMlFeatures(features);
  }

  private static Rule policyRule(Rule.Effect effect, String condition) {
    return new Rule()
        .withName("rule-" + effect.value())
        .withEffect(effect)
        .withResources(List.of(Entity.ALL_RESOURCES))
        .withOperations(List.of(MetadataOperation.VIEW_BASIC))
        .withCondition(condition);
  }

  private static List<String> bindingValues(String jsonBody, String varName) throws Exception {
    JsonNode root = MAPPER.readTree(jsonBody);
    List<String> values = new ArrayList<>();
    for (JsonNode binding : root.at("/results/bindings")) {
      values.add(binding.path(varName).path("value").asText());
    }
    return values;
  }

  private static HttpServer startPolicyFilteringFusekiServer(
      Model fullGraph, AtomicBoolean advertisePolicyAst, AtomicReference<String> lastHeader)
      throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/om/data",
        exchange -> {
          exchange.getResponseHeaders().add(WRITE_TIMEOUT_HEADER, "50000");
          exchange.getResponseHeaders().add(MAX_UPLOAD_HEADER, "67108864");
          exchange.getResponseHeaders().add(QUERY_TIMEOUT_HEADER, "50000");
          exchange.getResponseHeaders().add(UPDATE_TIMEOUT_HEADER, "50000");
          if (advertisePolicyAst.get()) {
            exchange.getResponseHeaders().add(POLICY_AST_HEADER, "1");
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    com.sun.net.httpserver.HttpHandler sparqlHandler =
        exchange -> {
          String astHeader = exchange.getRequestHeaders().getFirst(POLICY_AST_HEADER);
          lastHeader.set(astHeader);
          String sparql = extractSparqlQuery(exchange);
          Model activeModel =
              astHeader == null ? fullGraph : filterGraphByPolicyAst(fullGraph, astHeader);
          Dataset ds = DatasetFactory.create(activeModel);
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          try (QueryExecution qe = QueryExecutionFactory.create(sparql, ds)) {
            ResultSetFormatter.outputAsJSON(out, qe.execSelect());
          }
          byte[] body = out.toByteArray();
          exchange.getResponseHeaders().add("Content-Type", "application/sparql-results+json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        };
    server.createContext("/om/sparql", sparqlHandler);
    server.createContext("/om/query", sparqlHandler);
    server.createContext("/om", sparqlHandler);
    server.start();
    return server;
  }

  private static String extractSparqlQuery(HttpExchange exchange) throws IOException {
    String rawBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
    String sparql;
    if (contentType != null && contentType.contains("application/sparql-query")) {
      sparql = rawBody;
    } else {
      String querySource = rawBody.isEmpty() ? exchange.getRequestURI().getRawQuery() : rawBody;
      sparql = "";
      if (querySource != null) {
        for (String pair : querySource.split("&")) {
          String[] kv = pair.split("=", 2);
          if (kv.length == 2 && "query".equals(kv[0])) {
            sparql = URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
          }
        }
      }
    }
    return sparql;
  }

  private static Model filterGraphByPolicyAst(Model fullGraph, String astJson) throws IOException {
    JsonNode ast = MAPPER.readTree(astJson);
    Property belongsToDomain = fullGraph.createProperty(OM_NS, "belongsToDomain");
    Property fqnProp = fullGraph.createProperty(OM_NS, "fullyQualifiedName");
    Property policyTagProp = fullGraph.createProperty(OM_NS, "policyTagFQN");

    Map<String, String> domainFqnByUri = new HashMap<>();
    StmtIterator domainIter = fullGraph.listStatements(null, fqnProp, (RDFNode) null);
    while (domainIter.hasNext()) {
      Statement stmt = domainIter.next();
      if (stmt.getSubject().isURIResource() && stmt.getObject().isLiteral()) {
        domainFqnByUri.put(stmt.getSubject().getURI(), stmt.getObject().asLiteral().getString());
      }
    }

    Set<String> deniedEntities = new HashSet<>();
    StmtIterator allSubjects = fullGraph.listStatements();
    Set<Resource> entitySubjects = new HashSet<>();
    while (allSubjects.hasNext()) {
      Resource subj = allSubjects.next().getSubject();
      if (subj.isURIResource() && subj.getURI().startsWith(BASE_URI + "entity/")) {
        entitySubjects.add(subj);
      }
    }

    for (Resource entity : entitySubjects) {
      Set<String> domains = new HashSet<>();
      StmtIterator doms = fullGraph.listStatements(entity, belongsToDomain, (RDFNode) null);
      while (doms.hasNext()) {
        RDFNode obj = doms.next().getObject();
        if (obj.isURIResource() && domainFqnByUri.containsKey(obj.asResource().getURI())) {
          domains.add(domainFqnByUri.get(obj.asResource().getURI()));
        }
      }
      Set<String> tags = new HashSet<>();
      StmtIterator tagStmts = fullGraph.listStatements(entity, policyTagProp, (RDFNode) null);
      while (tagStmts.hasNext()) {
        RDFNode obj = tagStmts.next().getObject();
        if (obj.isLiteral()) {
          tags.add(obj.asLiteral().getString());
        }
      }
      if (!evaluateAst(ast, domains, tags)) {
        deniedEntities.add(entity.getURI());
      }
    }

    Model filtered = ModelFactory.createDefaultModel();
    StmtIterator iter = fullGraph.listStatements();
    while (iter.hasNext()) {
      Statement stmt = iter.next();
      boolean subjectDenied =
          stmt.getSubject().isURIResource() && deniedEntities.contains(stmt.getSubject().getURI());
      boolean objectDenied =
          stmt.getObject().isURIResource()
              && deniedEntities.contains(stmt.getObject().asResource().getURI());
      if (!subjectDenied && !objectDenied) {
        filtered.add(stmt);
      }
    }
    return filtered;
  }

  private static boolean evaluateAst(JsonNode node, Set<String> domains, Set<String> tags) {
    String op = node.path("op").asText();
    return switch (op) {
      case "TRUE" -> true;
      case "FALSE" -> false;
      case "NOT" -> !evaluateAst(node.path("child"), domains, tags);
      case "AND" -> {
        boolean all = true;
        for (JsonNode child : node.path("children")) {
          all = all && evaluateAst(child, domains, tags);
        }
        yield all;
      }
      case "OR" -> {
        boolean any = false;
        for (JsonNode child : node.path("children")) {
          any = any || evaluateAst(child, domains, tags);
        }
        yield any;
      }
      case "ATTR" -> {
        String family = node.path("family").asText();
        String value = node.path("value").asText();
        yield switch (family) {
          case "domain", "domainTree" -> domains.contains(value);
          case "tag" -> tags.contains(value);
          default -> false;
        };
      }
      default -> false;
    };
  }
}
