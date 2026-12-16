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
package org.openmetadata.service.resources.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.rdf.AgentSparqlError;
import org.openmetadata.schema.api.rdf.AgentSparqlErrorCode;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceAttributes;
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
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.agent.AgentSparqlException;
import org.openmetadata.service.rdf.storage.JenaFusekiStorage;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.rdf.storage.RdfStorageFactory;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.storage.RdfStorageUnsupportedException;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.ReferenceScope;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.CatalogPrincipal;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.NoopAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * End-to-end REST regression exercising {@link RdfResource#queryAgentSparql} with real {@code
 * ListAccess.forFuseki} policy compilation, real {@link JsonLdTranslator} / {@code
 * RdfPropertyMapper} triple projection (including nested {@code MlFeature} tags via {@code
 * om:policyTagFQN}), real {@link JenaFusekiStorage} HTTP transport, and real SPARQL execution
 * filtered by the received {@code X-OpenMetadata-Policy-Ast} header.
 */
class RdfResourcePolicyPushdownTest {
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
  private static final UUID DENIED_PROD_TABLE_ID =
      UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final UUID PROD_SNOWFLAKE_SERVICE_ID =
      UUID.fromString("55555555-5555-5555-5555-555555555555");
  private static final UUID ENG_DOMAIN_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
  private static final UUID FIN_DOMAIN_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
  private static final UUID PII_TAG_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

  @Test
  void restAgentSparqlFiltersDeniedAndNestedTagEntitiesAndAggregatesAndFailsClosed()
      throws Exception {
    Model projectedGraph = buildCanonicalProjectedGraph();
    String allowedTableUri = BASE_URI + "entity/table/" + ALLOWED_TABLE_ID;
    String deniedMlModelUri = BASE_URI + "entity/mlmodel/" + DENIED_ML_MODEL_ID;
    String deniedFinanceTableUri = BASE_URI + "entity/table/" + DENIED_FINANCE_TABLE_ID;
    String deniedProdTableUri = BASE_URI + "entity/table/" + DENIED_PROD_TABLE_ID;
    String prodServiceUri = BASE_URI + "entity/databaseService/" + PROD_SNOWFLAKE_SERVICE_ID;

    // Verify RdfPropertyMapper actually projected the nested MlFeature tag onto om:policyTagFQN
    // and projected DatabaseService.serviceAttributes.environment onto om:serviceEnvironment.
    assertTrue(
        projectedGraph.contains(
            projectedGraph.createResource(deniedMlModelUri),
            projectedGraph.createProperty(OM_NS, "policyTagFQN"),
            "PII.Sensitive"),
        "RdfPropertyMapper must emit om:policyTagFQN for nested MlFeature tags");
    assertTrue(
        projectedGraph.contains(
            projectedGraph.createResource(prodServiceUri),
            projectedGraph.createProperty(OM_NS, "serviceEnvironment"),
            "Production"),
        "RdfPropertyMapper must emit om:serviceEnvironment for serviceAttributes.environment");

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
                      policyRule(Rule.Effect.DENY, "matchAnyTag('PII.Sensitive')"),
                      policyRule(Rule.Effect.DENY, "matchAnyServiceEnvironment('production')")));
      Role engReaderRole =
          new Role().withId(roleId).withName("EngReaderRole").withPolicies(List.of(policyRef));
      User aliceUser =
          new User()
              .withId(UUID.randomUUID())
              .withName("alice-rdf-rest-e2e")
              .withIsAdmin(false)
              .withRoles(List.of(roleRef));
      User adminUser =
          new User().withId(UUID.randomUUID()).withName("admin-rdf-rest-e2e").withIsAdmin(true);

      SubjectContext alice = new SubjectContext(aliceUser, null);
      SubjectContext admin = new SubjectContext(adminUser, null);

      CatalogSecurityContext aliceCtx =
          new CatalogSecurityContext(
              new CatalogPrincipal(aliceUser.getName(), "alice@example.com"),
              "https",
              "jwt",
              Set.of());
      CatalogSecurityContext adminCtx =
          new CatalogSecurityContext(
              new CatalogPrincipal(adminUser.getName(), "admin@example.com"),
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
        // Warm process-wide SubjectCache and TeamPolicySnapshot on this thread before
        // SparqlQueryExecutionGuard dispatches policy compilation onto a virtual worker thread.
        ListAccess.currentTeamDenies();
        assertFalse(SubjectCache.getPolicies(aliceUser.getName()).isEmpty());
        authorizerMock.when(() -> DefaultAuthorizer.getSubjectContext(aliceCtx)).thenReturn(alice);
        authorizerMock.when(() -> DefaultAuthorizer.getSubjectContext(adminCtx)).thenReturn(admin);

        RdfRepository repository = repositoryBackedBy(config, storage);
        RdfResource resource =
            new RdfResource(
                mock(Authorizer.class), () -> repository, null, () -> RdfProjectionState.READY);

        String selectAssets =
            "{\"query\": \"SELECT ?s WHERE { ?s a <https://open-metadata.org/ontology/DataAsset> } ORDER BY ?s\"}";
        String countAssets =
            "{\"query\": \"SELECT (COUNT(?s) AS ?cnt) WHERE { ?s a <https://open-metadata.org/ontology/DataAsset> }\"}";

        // 1. Non-admin SELECT returns ONLY the allowed Engineering table (nested-tag MlModel and
        // Finance table are filtered out by real compiled Policy AST)
        Response aliceSelect = resource.queryAgentSparql(aliceCtx, selectAssets);
        assertEquals(200, aliceSelect.getStatus());
        assertNotNull(lastReceivedAstHeader.get(), "Non-admin query must send Policy AST header");
        List<String> aliceBindings = bindingValues(aliceSelect, "s");
        assertEquals(List.of(allowedTableUri), aliceBindings);
        assertFalse(aliceBindings.contains(deniedMlModelUri));
        assertFalse(aliceBindings.contains(deniedFinanceTableUri));
        assertFalse(aliceBindings.contains(deniedProdTableUri));

        // 2. Non-admin aggregate COUNT reflects ONLY authorized assets (1, not 4)
        Response aliceCount = resource.queryAgentSparql(aliceCtx, countAssets);
        assertEquals(200, aliceCount.getStatus());
        assertEquals(List.of("1"), bindingValues(aliceCount, "cnt"));

        // 3. Admin aggregate COUNT sees all 4 assets without Policy AST filtering
        lastReceivedAstHeader.set("sentinel");
        Response adminCount = resource.queryAgentSparql(adminCtx, countAssets);
        assertEquals(200, adminCount.getStatus());
        assertEquals(List.of("4"), bindingValues(adminCount, "cnt"));
      }

      // 4. When Fuseki does not advertise X-OpenMetadata-Policy-Ast, non-admin REST queries fail
      // closed
      advertisePolicyAst.set(false);
      try (JenaFusekiStorage legacyStorage = new JenaFusekiStorage(config);
          MockedStatic<Entity> entityMock = mockStatic(Entity.class);
          MockedStatic<DefaultAuthorizer> authorizerMock = mockStatic(DefaultAuthorizer.class)) {
        entityMock.when(() -> Entity.getEntityRepository(Entity.POLICY)).thenReturn(policyRepo);
        // Warm the process-wide TeamPolicySnapshot on this thread before SparqlQueryExecutionGuard
        // dispatches policy compilation onto a worker virtual thread.
        ListAccess.currentTeamDenies();
        authorizerMock.when(() -> DefaultAuthorizer.getSubjectContext(aliceCtx)).thenReturn(alice);
        authorizerMock.when(() -> DefaultAuthorizer.getSubjectContext(adminCtx)).thenReturn(admin);
        RdfRepository legacyRepo = repositoryBackedBy(config, legacyStorage);
        RdfResource legacyResource =
            new RdfResource(
                mock(Authorizer.class), () -> legacyRepo, null, () -> RdfProjectionState.READY);

        assertEquals(
            200,
            legacyResource
                .queryAgentSparql(adminCtx, "{\"query\": \"" + NOOP_QUERY + "\"}")
                .getStatus());
        AgentSparqlException refusal =
            assertThrows(
                AgentSparqlException.class,
                () ->
                    legacyResource.queryAgentSparql(
                        aliceCtx, "{\"query\": \"" + NOOP_QUERY + "\"}"));
        Response response = AgentSparqlTransport.errorResponse(refusal);
        assertEquals(503, response.getStatus());
        AgentSparqlError error = (AgentSparqlError) response.getEntity();
        assertEquals(AgentSparqlErrorCode.POLICY_FILTER_UNAVAILABLE, error.getCode());
        assertTrue(
            error.getMessage().contains(RdfPolicyFilterUnavailableException.CALLER_MESSAGE),
            error.getMessage());
        assertFalse(error.getMessage().contains(POLICY_AST_HEADER), error.getMessage());

      } finally {
        SubjectCache.invalidateUser(aliceUser.getName());
      }
    } finally {
      server.stop(0);
    }
  }

  @Test
  void rdfStatusShowsWhenThePolicyFilterIsUnavailable() throws Exception {
    RdfConfiguration config =
        new RdfConfiguration()
            .withEnabled(true)
            .withStorageType(RdfConfiguration.StorageType.FUSEKI);
    RdfRepository repository = repositoryBackedBy(config, mock(RdfStorageInterface.class));
    RdfResource resource = new RdfResource(mock(Authorizer.class), () -> repository, null);
    CatalogSecurityContext caller =
        new CatalogSecurityContext(
            new CatalogPrincipal("alice", "alice@example.com"), "https", "jwt", Set.of());

    JsonNode status = MAPPER.valueToTree(resource.getRdfStatus(caller).getEntity());

    assertEquals(MAPPER.getNodeFactory().booleanNode(false), status.get("policyAstSupported"));
  }

  private static final String NOOP_QUERY = "SELECT ?value WHERE { VALUES ?value { 1 } }";
  private static final String SELECT_JSON = "application/sparql-results+json";
  private static final String NOOP_SQL = "SELECT name, description FROM tables";

  @Test
  void noopAdminRoutesUseTheSameStoragePolicyAsAgentSparqlWithEitherSwitchSetting()
      throws Exception {
    assertNoopAdminRoutes(true);
    assertNoopAdminRoutes(false);
  }

  private static void assertNoopAdminRoutes(boolean enforce) throws Exception {
    var config = new RdfConfiguration().withEnabled(true);
    var store = mock(RdfStorageInterface.class, CALLS_REAL_METHODS);
    when(store.executeSparqlQuery(anyString(), anyString()))
        .thenAnswer(
            read ->
                "turtle".equals(read.getArgument(1))
                    ? ""
                    : "{\"head\":{\"vars\":[\"value\"]},\"results\":{\"bindings\":[]}}");
    RdfRepository repository = repositoryBackedBy(config, store);
    when(repository.getBaseUri()).thenReturn(BASE_URI);
    when(repository.executeSparqlQueryDirect(anyString(), anyString(), any(AccessScope.class)))
        .thenAnswer(
            read ->
                store.executeSparqlQuery(
                    read.getArgument(0), read.getArgument(1), read.getArgument(2)));
    var authorizer = new NoopAuthorizer();
    var caller =
        new CatalogSecurityContext(
            new CatalogPrincipal("anonymous", "anonymous@openmetadata.org"),
            "https",
            "BASIC",
            Set.of());
    var anonymous = new User().withName("anonymous").withIsAdmin(false);
    var scope = AccessScope.forUser(new SubjectContext(anonymous, null));
    var rdf = new RdfResource(authorizer, () -> repository, null, () -> RdfProjectionState.READY);
    var sql = new RdfSqlResource(authorizer);
    var surfaces =
        enforce
            ? new PolicyEnforcement.Surface[] {PolicyEnforcement.Surface.KNOWLEDGE_GRAPH}
            : new PolicyEnforcement.Surface[0];
    try (var settings = PolicyEnforcementStubs.storing(surfaces);
        var factory = mockStatic(RdfStorageFactory.class);
        var entities = mockStatic(Entity.class, CALLS_REAL_METHODS);
        var users = mockStatic(SubjectCache.class)) {
      factory.when(() -> RdfStorageFactory.createStorage(config)).thenReturn(store);
      entities.when(() -> Entity.hasEntityRepository(Entity.TABLE)).thenReturn(true);
      users.when(() -> SubjectCache.getUserContext("anonymous")).thenReturn(anonymous);
      var serverConfig = new OpenMetadataApplicationConfig();
      serverConfig.setRdfConfiguration(config);
      sql.initialize(serverConfig);
      assertNoopRouteOutcomes(rdf, sql, caller, enforce);
    }
    var scopes = ArgumentCaptor.forClass(AccessScope.class);
    verify(store, times(6)).executeSparqlQuery(anyString(), anyString(), scopes.capture());
    assertEquals(java.util.Collections.nCopies(6, scope), scopes.getAllValues());
    verify(store, times(enforce ? 0 : 6)).executeSparqlQuery(anyString(), anyString());
  }

  private static void assertNoopRouteOutcomes(
      RdfResource rdf, RdfSqlResource sql, CatalogSecurityContext caller, boolean enforce) {
    var postQuery = new SparqlQuery().withQuery(NOOP_QUERY);
    var agentBody = JsonUtils.pojoToJson(Map.of("query", NOOP_QUERY));
    if (enforce) {
      assertThrows(AgentSparqlException.class, () -> rdf.queryAgentSparql(caller, agentBody));
      assertThrows(
          RdfStorageUnsupportedException.class,
          () -> rdf.querySparqlGet(caller, NOOP_QUERY, "json", "none"));
      assertThrows(
          RdfStorageUnsupportedException.class, () -> rdf.querySparqlPost(caller, postQuery));
      assertThrows(
          RdfStorageUnsupportedException.class,
          () -> rdf.validateGraph(caller, BASE_URI, "turtle"));
      assertThrows(
          RdfStorageUnsupportedException.class,
          () -> rdf.getFullLineage(caller, ALLOWED_TABLE_ID, Entity.TABLE, "both"));
      assertEquals(400, sql.executeQuery(caller, NOOP_SQL, SELECT_JSON).getStatus());
    } else {
      assertEquals(200, rdf.queryAgentSparql(caller, agentBody).getStatus());
      assertEquals(200, rdf.querySparqlGet(caller, NOOP_QUERY, "json", "none").getStatus());
      assertEquals(200, rdf.querySparqlPost(caller, postQuery).getStatus());
      assertEquals(200, rdf.validateGraph(caller, BASE_URI, "turtle").getStatus());
      assertEquals(
          200, rdf.getFullLineage(caller, ALLOWED_TABLE_ID, Entity.TABLE, "both").getStatus());
      assertEquals(200, sql.executeQuery(caller, NOOP_SQL, SELECT_JSON).getStatus());
    }
  }

  private static RdfRepository repositoryBackedBy(
      RdfConfiguration config, RdfStorageInterface storage) {
    RdfRepository repository = mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getConfig()).thenReturn(config);
    when(repository.supportsPolicyAst()).thenAnswer(invocation -> storage.supportsPolicyAst());
    when(repository.executeAssertedSparqlQuery(anyString(), anyString(), any(AccessScope.class)))
        .thenAnswer(
            inv ->
                storage.executeSparqlQuery(
                    inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
    when(repository.executeAssertedSparqlQuery(anyString(), anyString()))
        .thenAnswer(
            inv ->
                storage.executeSparqlQuery(
                    inv.getArgument(0),
                    inv.getArgument(1),
                    AccessScope.system(AccessScope.SystemReason.UNIT_TEST)));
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

    // Nested sensitive tag ONLY on MlFeature (not on top-level MlModel.tags)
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

    DatabaseService prodSnowflakeService =
        databaseServiceEntity(
            PROD_SNOWFLAKE_SERVICE_ID,
            "snowflake_prod",
            CreateDatabaseService.DatabaseServiceType.Snowflake,
            ServiceAttributes.Environment.PRODUCTION);
    EntityReference prodServiceRef =
        new EntityReference()
            .withId(PROD_SNOWFLAKE_SERVICE_ID)
            .withType(Entity.DATABASE_SERVICE)
            .withName("snowflake_prod")
            .withFullyQualifiedName("snowflake_prod");
    Table deniedProdTable =
        tableEntity(
                DENIED_PROD_TABLE_ID,
                "prod_events",
                "snowflake_prod.db.schema.prod_events",
                engDomain)
            .withService(prodServiceRef);

    Model graph = ModelFactory.createDefaultModel();
    graph.add(translator.toRdf(allowedTable));
    graph.add(translator.toRdf(deniedMlModel));
    graph.add(translator.toRdf(deniedFinanceTable));
    graph.add(translator.toRdf(prodSnowflakeService));
    graph.add(translator.toRdf(deniedProdTable));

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
        graph.createResource(BASE_URI + "entity/table/" + DENIED_PROD_TABLE_ID),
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

  private static DatabaseService databaseServiceEntity(
      UUID id,
      String name,
      CreateDatabaseService.DatabaseServiceType serviceType,
      ServiceAttributes.Environment environment) {
    DatabaseService service =
        new DatabaseService() {
          @Override
          public EntityReference getEntityReference() {
            return new EntityReference()
                .withId(getId())
                .withType(Entity.DATABASE_SERVICE)
                .withName(getName())
                .withFullyQualifiedName(getFullyQualifiedName());
          }
        };
    return service
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(name)
        .withServiceType(serviceType)
        .withServiceAttributes(new ServiceAttributes().withEnvironment(environment));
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

  private static List<String> bindingValues(Response response, String varName) throws Exception {
    byte[] bytes = (byte[]) response.getEntity();
    JsonNode root = MAPPER.readTree(bytes);
    List<String> values = new java.util.ArrayList<>();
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
    Property belongsToService = fullGraph.createProperty(OM_NS, "belongsToService");
    Property fqnProp = fullGraph.createProperty(OM_NS, "fullyQualifiedName");
    Property policyTagProp = fullGraph.createProperty(OM_NS, "policyTagFQN");
    Property serviceEnvProp = fullGraph.createProperty(OM_NS, "serviceEnvironment");
    Property serviceTypeProp = fullGraph.createProperty(OM_NS, "serviceType");

    Map<String, String> domainFqnByUri = new HashMap<>();
    StmtIterator domainIter = fullGraph.listStatements(null, fqnProp, (RDFNode) null);
    while (domainIter.hasNext()) {
      Statement stmt = domainIter.next();
      if (stmt.getSubject().isURIResource() && stmt.getObject().isLiteral()) {
        domainFqnByUri.put(stmt.getSubject().getURI(), stmt.getObject().asLiteral().getString());
      }
    }

    Map<String, Set<String>> serviceEnvsByUri = new HashMap<>();
    StmtIterator envIter = fullGraph.listStatements(null, serviceEnvProp, (RDFNode) null);
    while (envIter.hasNext()) {
      Statement stmt = envIter.next();
      if (stmt.getSubject().isURIResource() && stmt.getObject().isLiteral()) {
        serviceEnvsByUri
            .computeIfAbsent(stmt.getSubject().getURI(), ignored -> new HashSet<>())
            .add(stmt.getObject().asLiteral().getString().toLowerCase(Locale.ROOT));
      }
    }

    Map<String, Set<String>> serviceTypesByUri = new HashMap<>();
    StmtIterator typeIter = fullGraph.listStatements(null, serviceTypeProp, (RDFNode) null);
    while (typeIter.hasNext()) {
      Statement stmt = typeIter.next();
      if (stmt.getSubject().isURIResource() && stmt.getObject().isLiteral()) {
        serviceTypesByUri
            .computeIfAbsent(stmt.getSubject().getURI(), ignored -> new HashSet<>())
            .add(stmt.getObject().asLiteral().getString().toLowerCase(Locale.ROOT));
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
      Set<String> svcEnvs = new HashSet<>(serviceEnvsByUri.getOrDefault(entity.getURI(), Set.of()));
      Set<String> svcTypes =
          new HashSet<>(serviceTypesByUri.getOrDefault(entity.getURI(), Set.of()));
      StmtIterator svcStmts = fullGraph.listStatements(entity, belongsToService, (RDFNode) null);
      while (svcStmts.hasNext()) {
        RDFNode obj = svcStmts.next().getObject();
        if (obj.isURIResource()) {
          String svcUri = obj.asResource().getURI();
          svcEnvs.addAll(serviceEnvsByUri.getOrDefault(svcUri, Set.of()));
          svcTypes.addAll(serviceTypesByUri.getOrDefault(svcUri, Set.of()));
        }
      }
      if (!evaluateAst(ast, domains, tags, svcEnvs, svcTypes)) {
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

  private static boolean evaluateAst(
      JsonNode node,
      Set<String> domains,
      Set<String> tags,
      Set<String> svcEnvs,
      Set<String> svcTypes) {
    String op = node.path("op").asText();
    return switch (op) {
      case "TRUE" -> true;
      case "FALSE" -> false;
      case "NOT" -> !evaluateAst(node.path("child"), domains, tags, svcEnvs, svcTypes);
      case "AND" -> {
        boolean all = true;
        for (JsonNode child : node.path("children")) {
          all = all && evaluateAst(child, domains, tags, svcEnvs, svcTypes);
        }
        yield all;
      }
      case "OR" -> {
        boolean any = false;
        for (JsonNode child : node.path("children")) {
          any = any || evaluateAst(child, domains, tags, svcEnvs, svcTypes);
        }
        yield any;
      }
      case "ATTR" -> {
        String family = node.path("family").asText();
        String value = node.path("value").asText();
        yield switch (family) {
          case "domain", "domainTree" -> domains.contains(value);
          case "tag" -> tags.contains(value);
          case "svcEnv" -> svcEnvs.contains(value.toLowerCase(Locale.ROOT));
          case "svcType" -> svcTypes.contains(value.toLowerCase(Locale.ROOT));
          default -> false;
        };
      }
      default -> false;
    };
  }
}
