/*
 *  Copyright 2024 Collate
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.api.configuration.rdf.CustomOntology;
import org.openmetadata.schema.api.configuration.rdf.CustomOntologyClass;
import org.openmetadata.schema.api.configuration.rdf.InferenceMaterializationResult;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.configuration.rdf.InferenceRuleList;
import org.openmetadata.schema.api.configuration.rdf.InferenceRuleStatus;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.data.RdfEntityDiff;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessStatus;
import org.openmetadata.schema.api.rdf.AgentSparqlErrorCode;
import org.openmetadata.schema.api.rdf.AgentSparqlResponse;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.api.rdf.RdfStatus;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.configuration.SparqlQuerySettings;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.rdf.RdfEntityDiffService;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.agent.AgentSparqlAudit;
import org.openmetadata.service.rdf.agent.AgentSparqlException;
import org.openmetadata.service.rdf.extension.CustomOntologyRepository;
import org.openmetadata.service.rdf.inference.InferenceRuleService;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class RdfResourceTest {
  private AutoCloseable policyEnforcement;

  @BeforeEach
  void enforceKnowledgeGraphPolicies() {
    policyEnforcement = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterEach
  void restorePolicyEnforcement() throws Exception {
    policyEnforcement.close();
  }

  private Authorizer authorizer;
  private SecurityContext securityContext;
  private RdfResource rdfResource;
  private static final String AGENT_QUERY_BODY = "{\"query\":\"SELECT ?s WHERE { ?s ?p ?o }\"}";

  @BeforeEach
  void setUp() {
    registerTableRepository();
    authorizer = Mockito.mock(Authorizer.class);
    securityContext = Mockito.mock(SecurityContext.class);
    doNothing().when(authorizer).authorizeAdmin(securityContext);
    rdfResource = new RdfResource(authorizer);
  }

  private static void registerTableRepository() {
    if (!Entity.hasEntityRepository(Entity.TABLE)) {
      TableRepository tableRepository = Mockito.mock(TableRepository.class);
      // This registration is global and never torn down, so the stand-in must answer the indexing
      // policy hooks the way the real repository does. A bare mock answers false, which would make
      // Entity.isSearchIndexable/isVectorEmbeddable report every table as excluded for the rest of
      // the JVM.
      Mockito.doReturn(true).when(tableRepository).isSearchIndexable(any());
      Mockito.doReturn(true).when(tableRepository).isVectorEmbeddable(any());
      Entity.registerEntity(Table.class, Entity.TABLE, tableRepository);
    }
  }

  @Test
  void exploreEntityGraphRejectsInvalidEntityType() {
    assertThrows(
        BadRequestException.class,
        () ->
            rdfResource.exploreEntityGraph(
                null,
                securityContext,
                UUID.randomUUID(),
                "table } UNION { ?s ?p ?o",
                2,
                null,
                null));
  }

  @Test
  void getFullLineageRejectsInvalidEntityType() {
    assertThrows(
        BadRequestException.class,
        () ->
            rdfResource.getFullLineage(
                securityContext, UUID.randomUUID(), "table } UNION { ?s ?p ?o", "both"));
  }

  @Test
  void exportEntityGraphRejectsUnsupportedFormat() {
    assertThrows(
        BadRequestException.class,
        () ->
            rdfResource.exportEntityGraph(
                securityContext, UUID.randomUUID(), "table", 2, null, null, "rdfxml"));
  }

  @Test
  void normalizeEntityGraphExportFormatAcceptsAliases() {
    assertEquals("TURTLE", RdfRepository.normalizeEntityGraphExportFormat("ttl"));
    assertEquals("TURTLE", RdfRepository.normalizeEntityGraphExportFormat("turtle"));
    assertEquals("JSON-LD", RdfRepository.normalizeEntityGraphExportFormat("jsonld"));
    assertEquals("JSON-LD", RdfRepository.normalizeEntityGraphExportFormat("json-ld"));
  }

  @Test
  void savedSparqlQueriesRequireAnAuthenticatedUser() {
    assertThrows(
        NotAuthorizedException.class, () -> rdfResource.listSavedSparqlQueries(securityContext));
  }

  @Test
  void sparqlQueryTemplatesRequireAnAuthenticatedUser() {
    assertThrows(
        NotAuthorizedException.class, () -> rdfResource.listSparqlQueryTemplates(securityContext));
  }

  @Test
  void agentSparqlRequiresAnAuthenticatedUser() {
    assertThrows(
        NotAuthorizedException.class,
        () -> rdfResource.queryAgentSparql(securityContext, AGENT_QUERY_BODY));
  }

  @Test
  void agentSparqlChecksTheDedicatedOperationBeforeExecuting() {
    RdfRepository repository = enabledRepository();
    Principal alice = () -> "alice";
    when(securityContext.getUserPrincipal()).thenReturn(alice);
    Mockito.doThrow(new AuthorizationException("not allowed"))
        .when(authorizer)
        .authorize(eq(securityContext), any(OperationContext.class), any());

    AgentSparqlException denied =
        assertThrows(
            AgentSparqlException.class,
            () -> rdfResource.queryAgentSparql(securityContext, AGENT_QUERY_BODY));

    ArgumentCaptor<OperationContext> operation = ArgumentCaptor.forClass(OperationContext.class);
    ArgumentCaptor<ResourceContextInterface> resource =
        ArgumentCaptor.forClass(ResourceContextInterface.class);
    verify(authorizer).authorize(eq(securityContext), operation.capture(), resource.capture());
    assertEquals(AgentSparqlErrorCode.RDF_QUERY_FORBIDDEN, denied.getCode());
    assertNotNull(denied.getRequestId());
    assertEquals(Entity.RDF, resource.getValue().getResource());
    assertEquals(
        List.of(MetadataOperation.EXECUTE_SPARQL_QUERY), operation.getValue().getOperations(null));
    verify(repository, never()).executeAssertedSparqlQuery(any(), any(), any(AccessScope.class));
  }

  @Test
  void agentSparqlReturnsTheTypedResultForAPermittedCaller() {
    RdfRepository repository = enabledRepository();
    Principal alice = () -> "alice";
    when(securityContext.getUserPrincipal()).thenReturn(alice);
    ArgumentCaptor<AccessScope> scope = ArgumentCaptor.forClass(AccessScope.class);
    when(repository.executeAssertedSparqlQuery(
            any(), eq("application/sparql-results+json"), scope.capture()))
        .thenReturn("{\"head\":{\"vars\":[\"s\"]},\"results\":{\"bindings\":[]}}");

    Response response;
    try (MockedStatic<DefaultAuthorizer> subjects = callerIs(securityContext, "alice")) {
      response = rdfResource.queryAgentSparql(securityContext, AGENT_QUERY_BODY);
    }

    AgentSparqlResponse body =
        JsonUtils.readValue(new String((byte[]) response.getEntity()), AgentSparqlResponse.class);
    assertEquals(200, response.getStatus());
    assertEquals(List.of("s"), body.getHead().getVars());
    assertEquals(
        AgentSparqlCompletenessStatus.COMPLETE, body.getMetadata().getCompleteness().getStatus());
    assertEquals("alice", scope.getValue().subjectOrNull().user().getName());
    assertTrue(scope.getValue().requiresUserPolicyPushdown());
  }

  @Test
  void agentSparqlAuditKeepsTheImpersonatingBotAsServiceActor() {
    RdfRepository repository = enabledRepository();
    Principal alice = () -> "alice";
    CatalogSecurityContext impersonated =
        new CatalogSecurityContext(
            alice, "http", SecurityContext.DIGEST_AUTH, Set.of(), false, "bot", null);
    when(repository.executeAssertedSparqlQuery(
            any(), eq("application/sparql-results+json"), any(AccessScope.class)))
        .thenReturn("{\"head\":{\"vars\":[\"s\"]},\"results\":{\"bindings\":[]}}");
    Logger auditLogger = (Logger) org.slf4j.LoggerFactory.getLogger(AgentSparqlAudit.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    auditLogger.addAppender(appender);
    try {
      Response response;
      try (MockedStatic<DefaultAuthorizer> subjects = callerIs(impersonated, "alice")) {
        response = rdfResource.queryAgentSparql(impersonated, AGENT_QUERY_BODY);
      }

      assertEquals(200, response.getStatus());
      String event =
          appender.list.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .filter(message -> message.contains("effectiveUser=alice"))
              .findFirst()
              .orElseThrow();
      assertTrue(event.contains("serviceActor=bot"), event);
    } finally {
      auditLogger.detachAppender(appender);
    }
  }

  @Test
  void rdfQueryResourceContextCarriesNoOwnersTagsDomainsOrEntity() {
    assertEquals(Entity.RDF, RdfQueryResourceContext.INSTANCE.getResource());
    assertTrue(RdfQueryResourceContext.INSTANCE.getOwners().isEmpty());
    assertTrue(RdfQueryResourceContext.INSTANCE.getTags().isEmpty());
    assertTrue(RdfQueryResourceContext.INSTANCE.getDomains().isEmpty());
    assertNull(RdfQueryResourceContext.INSTANCE.getEntity());
  }

  private static MockedStatic<DefaultAuthorizer> callerIs(
      final SecurityContext context, final String userName) {
    final MockedStatic<DefaultAuthorizer> subjects = Mockito.mockStatic(DefaultAuthorizer.class);
    subjects
        .when(() -> DefaultAuthorizer.getSubjectContext(context))
        .thenReturn(new SubjectContext(new User().withName(userName), null, null));
    return subjects;
  }

  private RdfRepository enabledRepository() {
    RdfRepository repository = Mockito.mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    rdfResource = new RdfResource(authorizer, () -> repository);
    return repository;
  }

  @Test
  void sparqlUpdateMapsDisallowedFederationToForbidden() {
    RdfRepository repository = Mockito.mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    rdfResource = new RdfResource(authorizer, () -> repository);
    SparqlQuery query =
        new SparqlQuery()
            .withQuery(
                "INSERT { ?subject ?predicate ?object } WHERE { SERVICE <https://blocked.example/sparql> { ?subject ?predicate ?object } }");

    ForbiddenException exception =
        assertThrows(
            ForbiddenException.class, () -> rdfResource.updateSparql(securityContext, query));

    assertTrue(exception.getMessage().contains("https://blocked.example/sparql"));
    verify(repository, never()).executeSparqlUpdate(any());
  }

  @Test
  void rdfStatusRequiresAuthenticationButNotAdministratorPrivileges() {
    Principal principal = () -> "steward";
    when(securityContext.getUserPrincipal()).thenReturn(principal);
    rdfResource = new RdfResource(authorizer, () -> null);

    Response response = rdfResource.getRdfStatus(securityContext);
    RdfStatus status = (RdfStatus) response.getEntity();

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertEquals(URI.create("https://open-metadata.org/"), status.getBaseUri());
    assertEquals(false, status.getEnabled());
    assertEquals(RdfProjectionState.DISABLED, status.getProjectionState());
    assertEquals(false, status.getAiEnabled());
    assertEquals("NONE", status.getInference().getDefaultLevel());
    verify(authorizer, never()).authorizeAdmin(securityContext);
  }

  @Test
  void rdfStatusAdvertisesMaterializedRulesAsTheOnlyAvailableInference() {
    final RdfStatus status =
        statusFor(
            fusekiConfiguration()
                .withMaterializedInferenceEnabled(true)
                .withInferenceEnabled(true)
                .withDefaultInferenceLevel(RdfConfiguration.ReasoningLevel.OWL_DL));

    assertEquals(true, status.getInference().getEnabled());
    assertEquals("NONE", status.getInference().getDefaultLevel());
    assertEquals(Set.of("NONE", "CUSTOM"), status.getInference().getAvailableLevels());
  }

  @Test
  void rdfStatusReportsNoInferenceWithoutMaterializedRules() {
    final RdfStatus status =
        statusFor(
            fusekiConfiguration()
                .withInferenceEnabled(true)
                .withDefaultInferenceLevel(RdfConfiguration.ReasoningLevel.RDFS));

    assertEquals(false, status.getInference().getEnabled());
    assertEquals("NONE", status.getInference().getDefaultLevel());
    assertEquals(Set.of("NONE"), status.getInference().getAvailableLevels());
  }

  private RdfStatus statusFor(final RdfConfiguration configuration) {
    final RdfRepository repository = Mockito.mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getConfig()).thenReturn(configuration);
    when(securityContext.getUserPrincipal()).thenReturn(() -> "steward");
    rdfResource = new RdfResource(authorizer, () -> repository, null);
    return (RdfStatus) rdfResource.getRdfStatus(securityContext).getEntity();
  }

  private static RdfConfiguration fusekiConfiguration() {
    return new RdfConfiguration()
        .withEnabled(true)
        .withStorageType(RdfConfiguration.StorageType.FUSEKI);
  }

  @Test
  void entityRdfUsesEntityViewAuthorizationInsteadOfAdministratorPrivileges() throws IOException {
    RdfRepository repository = Mockito.mock(RdfRepository.class);
    UUID entityId = UUID.randomUUID();
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getEntityAsJsonLd("table", entityId)).thenReturn("{}");
    rdfResource = new RdfResource(authorizer, () -> repository);

    Response response = rdfResource.getEntityAsRdf(securityContext, "table", entityId, "jsonld");

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    verify(authorizer).authorize(eq(securityContext), any(), any());
    verify(authorizer, never()).authorizeAdmin(securityContext);
  }

  @Test
  void entityRdfDiffUsesDatabaseHistoryWithoutRequiringRdfStorage() {
    RdfEntityDiffService diffService = Mockito.mock(RdfEntityDiffService.class);
    UUID entityId = UUID.randomUUID();
    RdfEntityDiff expected = new RdfEntityDiff().withEntityId(entityId);
    when(diffService.diff("table", entityId, 0.1, 0.2)).thenReturn(expected);
    rdfResource = new RdfResource(authorizer, () -> null, diffService);

    Response response = rdfResource.getEntityRdfDiff(securityContext, "table", entityId, 0.1, 0.2);

    assertEquals(expected, response.getEntity());
    verify(diffService).diff("table", entityId, 0.1, 0.2);
  }

  /**
   * The diff reads stored versions, past the redaction each entity's versions endpoint applies, so
   * viewing the entity is not enough to read it.
   */
  @Test
  void entityRdfDiffIsForAdministratorsOnly() {
    RdfEntityDiffService diffService = Mockito.mock(RdfEntityDiffService.class);
    UUID entityId = UUID.randomUUID();
    Mockito.doThrow(new AuthorizationException("not an admin"))
        .when(authorizer)
        .authorizeAdmin(securityContext);
    rdfResource = new RdfResource(authorizer, () -> null, diffService);

    assertThrows(
        AuthorizationException.class,
        () -> rdfResource.getEntityRdfDiff(securityContext, "table", entityId, 0.1, 0.2));
    verify(diffService, never()).diff(any(), any(), any(), any());
  }

  /** A user's graph node carries the email that the user endpoints mask for most callers. */
  @Test
  void aUsersRdfIsOnlyForCallersWhoMayReadItsEmail() throws IOException {
    RdfRepository repository = Mockito.mock(RdfRepository.class);
    UUID userId = UUID.randomUUID();
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getEntityAsJsonLd(Entity.USER, userId)).thenReturn("{}");
    rdfResource = new RdfResource(authorizer, () -> repository);

    try (MockedStatic<Entity> entities = Mockito.mockStatic(Entity.class, CALLS_REAL_METHODS)) {
      entities.when(() -> Entity.hasEntityRepository(Entity.USER)).thenReturn(true);
      entities
          .when(() -> Entity.getEntityRepository(Entity.USER))
          .thenReturn(Mockito.mock(UserRepository.class));

      when(authorizer.authorizePII(securityContext, null)).thenReturn(false);
      assertThrows(
          AuthorizationException.class,
          () -> rdfResource.getEntityAsRdf(securityContext, Entity.USER, userId, "jsonld"));
      verify(repository, never()).getEntityAsJsonLd(any(), any());

      when(authorizer.authorizePII(securityContext, null)).thenReturn(true);
      Response response =
          rdfResource.getEntityAsRdf(securityContext, Entity.USER, userId, "jsonld");
      assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    }
  }

  @Test
  void settingsRowMapperReadsSparqlQuerySettings() {
    Settings settings =
        CollectionDAO.SettingsRowMapper.getSettings(
            SettingsType.SPARQL_QUERY_SETTINGS, "{\"queryTemplates\":[]}");

    assertTrue(settings.getConfigValue() instanceof SparqlQuerySettings);
  }

  @Test
  void getGlossaryTermGraphPassesGlossaryTermIdFilter() throws IOException {
    RdfRepository repository = Mockito.mock(RdfRepository.class);
    UUID glossaryId = UUID.randomUUID();
    UUID glossaryTermId = UUID.randomUUID();
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getGlossaryTermGraph(glossaryId, glossaryTermId, null, 500, 0, true))
        .thenReturn("{\"nodes\":[],\"edges\":[]}");
    rdfResource = new RdfResource(authorizer, () -> repository);

    Response response =
        rdfResource.getGlossaryTermGraph(
            securityContext, glossaryId, glossaryTermId, null, 500, 0, true);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    verify(repository).getGlossaryTermGraph(glossaryId, glossaryTermId, null, 500, 0, true);
  }

  @Test
  void inferenceRuleEndpointsUseTheSharedTypedService() {
    final InferenceRuleService service = Mockito.mock(InferenceRuleService.class);
    final InferenceRule rule = new InferenceRule().withName("custom-rule");
    final InferenceRuleStatus status = new InferenceRuleStatus().withRule(rule);
    final InferenceMaterializationResult materialization =
        new InferenceMaterializationResult().withSuccessfulRules(1);
    when(service.list()).thenReturn(List.of(status));
    when(service.upsert("custom-rule", rule)).thenReturn(status);
    when(service.materialize(true, "custom-rule")).thenReturn(materialization);
    rdfResource = new RdfResource(authorizer, () -> null, null, service);

    final InferenceRuleList listed =
        (InferenceRuleList) rdfResource.listInferenceRules(securityContext).getEntity();
    final Response saved = rdfResource.upsertInferenceRule(securityContext, "custom-rule", rule);
    final Response materialized =
        rdfResource.materializeInferenceRules(securityContext, true, "custom-rule");
    final Response deleted = rdfResource.deleteInferenceRule(securityContext, "custom-rule");

    assertEquals(List.of(status), listed.getRules());
    assertEquals(status, saved.getEntity());
    assertEquals(materialization, materialized.getEntity());
    assertEquals(Response.Status.NO_CONTENT.getStatusCode(), deleted.getStatus());
    verify(service).delete("custom-rule");
    verify(authorizer, Mockito.times(4)).authorizeAdmin(securityContext);
  }

  @Test
  void customOntologyEndpointsPersistAndDeleteExtensions() {
    CustomOntologyRepository ontologyRepository = Mockito.mock(CustomOntologyRepository.class);
    String suffix = UUID.randomUUID().toString();
    String name = "review-" + suffix;
    CustomOntology extension =
        new CustomOntology()
            .withName(name)
            .withClasses(
                List.of(
                    new CustomOntologyClass()
                        .withUri("https://open-metadata.org/ontology-extension/Review-" + suffix)
                        .withSubClassOf(List.of("om:Entity"))));
    when(ontologyRepository.upsert(extension)).thenReturn(true);
    when(ontologyRepository.get(name)).thenReturn(Optional.of(extension), Optional.empty());
    when(ontologyRepository.delete(name)).thenReturn(true);
    rdfResource = new RdfResource(authorizer, () -> null, null, null, ontologyRepository);

    Response created = rdfResource.upsertCustomOntologyExtension(securityContext, name, extension);
    Response fetched = rdfResource.getCustomOntologyExtension(securityContext, name);
    Response deleted = rdfResource.deleteCustomOntologyExtension(securityContext, name);
    Response missing = rdfResource.getCustomOntologyExtension(securityContext, name);

    assertEquals(Response.Status.CREATED.getStatusCode(), created.getStatus());
    assertEquals(extension, created.getEntity());
    assertEquals(extension, fetched.getEntity());
    assertEquals(Response.Status.NO_CONTENT.getStatusCode(), deleted.getStatus());
    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), missing.getStatus());
    verify(ontologyRepository).upsert(extension);
    verify(ontologyRepository, Mockito.times(2)).get(name);
    verify(ontologyRepository).delete(name);
    verify(authorizer, Mockito.times(4)).authorizeAdmin(securityContext);
  }
}
