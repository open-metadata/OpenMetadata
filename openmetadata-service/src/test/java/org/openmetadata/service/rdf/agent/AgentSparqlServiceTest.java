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

package org.openmetadata.service.rdf.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.ServiceUnavailableException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.jena.query.QueryFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.rdf.AgentSparqlBinding;
import org.openmetadata.schema.api.rdf.AgentSparqlCompleteness;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessReason;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessStatus;
import org.openmetadata.schema.api.rdf.AgentSparqlErrorCode;
import org.openmetadata.schema.api.rdf.AgentSparqlRdfTerm;
import org.openmetadata.schema.api.rdf.AgentSparqlRdfTermType;
import org.openmetadata.schema.api.rdf.AgentSparqlResponse;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.AppExtensionTimeSeries;
import org.openmetadata.service.rdf.RdfProjectionHealth;
import org.openmetadata.service.rdf.RdfProjectionStateResolver;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfSparqlService;
import org.openmetadata.service.rdf.SparqlQueryExecutionGuard;
import org.openmetadata.service.rdf.SparqlQueryLimits;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;
import org.openmetadata.service.rdf.storage.AccessFilterExactness;
import org.openmetadata.service.rdf.storage.RdfStorageCircuitOpenException;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class AgentSparqlServiceTest {
  private MockedStatic<PolicyEnforcement> policyEnforcement;

  @BeforeEach
  void enforceKnowledgeGraphPolicies() {
    policyEnforcement = PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterEach
  void restorePolicyEnforcement() {
    policyEnforcement.close();
  }

  private static final String SPARQL_JSON = "application/sparql-results+json";
  private static final String SELECT_ALL = "SELECT ?s WHERE { ?s ?p ?o }";
  private static final AccessScope SYSTEM_SCOPE =
      AccessScope.system(AccessScope.SystemReason.UNIT_TEST);

  private final RdfRepository repository = mock(RdfRepository.class);

  @Test
  void returnsTypedBindingsWithoutApplyingInference() {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenReturn(
            """
            {"head":{"vars":["s","label","count","blank","missing"]},
             "results":{"bindings":[{
               "s":{"type":"uri","value":"https://open-metadata.org/entity/table/1"},
               "label":{"type":"literal","value":"orders","xml:lang":"en"},
               "count":{"type":"literal","value":"3",
                        "datatype":"http://www.w3.org/2001/XMLSchema#integer"},
               "blank":{"type":"bnode","value":"b0"}}]}}
            """);

    AgentSparqlResponse response = execute(SELECT_ALL + " LIMIT 5");

    AgentSparqlBinding row = response.getResults().getBindings().getFirst();
    assertEquals(List.of("s", "label", "count", "blank", "missing"), response.getHead().getVars());
    assertTerm(row, "s", AgentSparqlRdfTermType.URI, null, null);
    assertTerm(row, "label", AgentSparqlRdfTermType.LITERAL, null, "en");
    assertTerm(
        row,
        "count",
        AgentSparqlRdfTermType.LITERAL,
        "http://www.w3.org/2001/XMLSchema#integer",
        null);
    assertTerm(row, "blank", AgentSparqlRdfTermType.BNODE, null, null);
    assertTrue(!row.getAdditionalProperties().containsKey("missing"), "Unbound stays absent");
    verify(repository, never())
        .executeSparqlQueryWithInferenceResult(anyString(), anyString(), anyString(), any());
  }

  @Test
  void returnsRdf12TripleTermsAndDirectionalLanguageLiterals() {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenReturn(
            """
            {"head":{"vars":["statement"]},
             "results":{"bindings":[{
               "statement":{"type":"triple","value":{
                 "subject":{"type":"uri","value":"urn:subject"},
                 "predicate":{"type":"uri","value":"urn:predicate"},
                 "object":{"type":"literal","value":"\u0642\u0637\u0629",
                           "xml:lang":"ar","its:dir":"rtl"}}}}]}}
            """);

    AgentSparqlResult result =
        readyService().execute("user", SELECT_ALL + " LIMIT 1", SYSTEM_SCOPE);
    JsonNode statement =
        JsonUtils.readTree(new String(result.body(), StandardCharsets.UTF_8))
            .at("/results/bindings/0/statement");

    assertEquals("triple", statement.path("type").asText());
    assertEquals("urn:subject", statement.at("/value/subject/value").asText());
    assertEquals("rtl", statement.at("/value/object/its:dir").asText());
    assertEquals(1, result.rowCount());
  }

  @Test
  void emptyResultIsACompleteSuccess() {
    returnRows(0);

    AgentSparqlResponse response = execute(SELECT_ALL);

    assertTrue(response.getResults().getBindings().isEmpty());
    assertEquals(
        AgentSparqlCompletenessStatus.COMPLETE,
        response.getMetadata().getCompleteness().getStatus());
  }

  @Test
  void resultCarriesTheCompletenessEmbeddedInItsBody() {
    returnRows(1_001);

    AgentSparqlResult result = readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE);

    assertEquals(AgentSparqlCompletenessStatus.TRUNCATED, result.completeness().getStatus());
    assertEquals(AgentSparqlCompletenessReason.SERVER_ROW_LIMIT, result.completeness().getReason());
  }

  @Test
  void anUncutReadUnderAnInexactAccessFilterHasUnknownCompleteness() {
    returnRows(2, false);

    AgentSparqlResult result = readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE);
    AgentSparqlResponse response =
        JsonUtils.readValue(new String(result.body()), AgentSparqlResponse.class);

    assertEquals(2, response.getResults().getBindings().size());
    assertEquals(AgentSparqlCompletenessStatus.UNKNOWN, result.completeness().getStatus());
    assertNull(result.completeness().getReason());
    assertEquals(Boolean.FALSE, result.completeness().getAccessFilterExact());
    assertEquals(result.completeness(), response.getMetadata().getCompleteness());
  }

  /** Paging recovers the rows the server limit cut, whatever the access filter left out. */
  @Test
  void anInexactReadCutByTheServerLimitReportsBoth() {
    returnRows(1_001, false);

    AgentSparqlResponse response = execute(SELECT_ALL);

    assertEquals(1_000, response.getResults().getBindings().size());
    AgentSparqlCompleteness completeness = response.getMetadata().getCompleteness();
    assertEquals(AgentSparqlCompletenessStatus.TRUNCATED, completeness.getStatus());
    assertEquals(AgentSparqlCompletenessReason.SERVER_ROW_LIMIT, completeness.getReason());
    assertEquals(Boolean.FALSE, completeness.getAccessFilterExact());
  }

  /** A client built with the older schema reads an exact answer unchanged. */
  @ParameterizedTest
  @ValueSource(ints = {2, 1_001})
  void anExactAnswerDoesNotCarryTheAccessFilterField(int rows) {
    returnRows(rows);

    AgentSparqlResult result = readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE);

    assertFalse(new String(result.body()).contains("accessFilterExact"));
    assertNull(result.completeness().getAccessFilterExact());
  }

  @Test
  void theSharedFactoryWiresTheRepositoryReadinessAndGuardTogether() {
    returnRows(2);
    when(repository.getConfig()).thenReturn(new RdfConfiguration());
    AgentSparqlService wired =
        AgentSparqlService.forRepository(() -> repository, () -> RdfProjectionState.READY);

    AgentSparqlResult result = wired.execute("user", SELECT_ALL + " LIMIT 5", SYSTEM_SCOPE);

    assertEquals(2, result.rowCount());
    assertEquals(AgentSparqlCompletenessStatus.COMPLETE, result.completeness().getStatus());
  }

  @Test
  void theConfiguredResolverReadsReadinessFromTheServersRunStore() {
    returnRows(1);
    when(repository.getConfig()).thenReturn(new RdfConfiguration());
    final AppExtensionTimeSeries runStore = mock(AppExtensionTimeSeries.class);
    final AppRunRecord run =
        new AppRunRecord()
            .withStatus(AppRunRecord.Status.SUCCESS)
            .withSuccessContext(RdfProjectionStateResolver.successContextForProjection(null, true));
    when(runStore.listAppExtensionByName(eq("RdfIndexApp"), anyInt(), eq(0), eq("status")))
        .thenReturn(List.of(JsonUtils.pojoToJson(run)));
    final CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.appExtensionTimeSeriesDao()).thenReturn(runStore);
    RdfProjectionHealth.markReady();

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getCollectionDAO).thenReturn(dao);

      AgentSparqlResult result =
          AgentSparqlService.forRepository(
                  () -> repository, RdfProjectionStateResolver::resolveConfiguredForScope)
              .execute("user", SELECT_ALL + " LIMIT 5", SYSTEM_SCOPE);

      assertEquals(1, result.rowCount());
    }
  }

  @Test
  void preUpgradeGraphWithoutAuthProjectionVersionRejectsNonAdminButAllowsAdminQueries() {
    returnRows(1);
    when(repository.getConfig()).thenReturn(new RdfConfiguration());
    final AppExtensionTimeSeries runStore = mock(AppExtensionTimeSeries.class);
    final AppRunRecord preUpgradeRun = new AppRunRecord().withStatus(AppRunRecord.Status.SUCCESS);
    when(runStore.listAppExtensionByName(eq("RdfIndexApp"), anyInt(), eq(0), eq("status")))
        .thenReturn(List.of(JsonUtils.pojoToJson(preUpgradeRun)));
    final CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.appExtensionTimeSeriesDao()).thenReturn(runStore);
    RdfProjectionHealth.markReady();
    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("analyst").withIsAdmin(false), null);
    SubjectContext admin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getCollectionDAO).thenReturn(dao);

      AgentSparqlService configured =
          AgentSparqlService.forRepository(
              () -> repository, RdfProjectionStateResolver::resolveConfiguredForScope);

      AgentSparqlException rejected =
          assertThrows(
              AgentSparqlException.class,
              () ->
                  configured.execute(
                      "analyst", SELECT_ALL + " LIMIT 5", AccessScope.forUser(nonAdmin)));

      assertEquals(AgentSparqlErrorCode.PROJECTION_NOT_READY, rejected.getCode());
      assertEquals(RdfProjectionState.DEGRADED, rejected.getProjectionState());
      verify(repository, never()).executeAssertedSparqlQuery(anyString(), anyString(), any());
      verify(repository, never()).executeAssertedSparqlQuery(anyString(), anyString());

      // Admin and system scopes do not rely on Policy AST pushdown, so a healthy pre-upgrade graph
      // remains queryable for them while non-admin queries wait for a full rebuild.
      AgentSparqlResult adminResult =
          configured.execute("admin", SELECT_ALL + " LIMIT 5", AccessScope.forUser(admin));
      assertEquals(1, adminResult.rowCount());
    }
  }

  @Test
  void theSharedFactoryHonoursTheReadinessSupplierItIsGiven() {
    when(repository.getConfig()).thenReturn(new RdfConfiguration());
    AgentSparqlService wired =
        AgentSparqlService.forRepository(() -> repository, () -> RdfProjectionState.REBUILDING);

    assertCode(
        AgentSparqlErrorCode.PROJECTION_NOT_READY,
        () -> wired.execute("user", SELECT_ALL, SYSTEM_SCOPE));
    verify(repository, never()).executeSparqlQueryDirect(anyString(), anyString());
  }

  @Test
  void aProjectionFailureCarriesTheStateTheResolverReported() {
    final AgentSparqlException rebuilding =
        assertThrows(
            AgentSparqlException.class,
            () -> AgentSparqlService.requireReadyProjection(() -> RdfProjectionState.REBUILDING));
    final AgentSparqlException degraded =
        assertThrows(
            AgentSparqlException.class,
            () -> AgentSparqlService.requireReadyProjection(() -> RdfProjectionState.DEGRADED));
    final AgentSparqlException unknown =
        assertThrows(
            AgentSparqlException.class,
            () ->
                AgentSparqlService.requireReadyProjection(
                    () -> {
                      throw new IllegalStateException("run store unavailable");
                    }));

    assertEquals(RdfProjectionState.REBUILDING, rebuilding.getProjectionState());
    assertEquals(RdfProjectionState.DEGRADED, degraded.getProjectionState());
    assertNull(unknown.getProjectionState());
    assertEquals(AgentSparqlErrorCode.PROJECTION_NOT_READY, unknown.getCode());
    AgentSparqlService.requireReadyProjection(() -> RdfProjectionState.READY);
  }

  @Test
  void explicitLimitIsCompleteRelativeToTheSubmittedQuery() {
    returnRows(10);

    AgentSparqlResponse response = execute(SELECT_ALL + " LIMIT 10");

    assertEquals(10, response.getResults().getBindings().size());
    assertEquals(
        AgentSparqlCompletenessStatus.COMPLETE,
        response.getMetadata().getCompleteness().getStatus());
    assertEquals(10, response.getMetadata().getEffectiveLimits().getExplicitQueryLimit());
    assertEquals(10, QueryFactory.create(executedQuery()).getLimit());
  }

  @Test
  void exactlyTheServerLimitWithoutAnOverflowRowIsComplete() {
    returnRows(SparqlQueryLimits.DEFAULT_RESULT_LIMIT);

    AgentSparqlResponse response = execute(SELECT_ALL);

    assertEquals(
        SparqlQueryLimits.DEFAULT_RESULT_LIMIT, response.getResults().getBindings().size());
    assertEquals(
        AgentSparqlCompletenessStatus.COMPLETE,
        response.getMetadata().getCompleteness().getStatus());
    assertNull(response.getMetadata().getEffectiveLimits().getExplicitQueryLimit());
    assertEquals(
        SparqlQueryLimits.DEFAULT_RESULT_LIMIT + 1,
        QueryFactory.create(executedQuery()).getLimit());
  }

  @Test
  void anOverflowRowTruncatesToTheServerLimit() {
    returnRows(SparqlQueryLimits.DEFAULT_RESULT_LIMIT + 1);

    AgentSparqlResponse response = execute(SELECT_ALL + " OFFSET 5");

    assertEquals(
        SparqlQueryLimits.DEFAULT_RESULT_LIMIT, response.getResults().getBindings().size());
    assertEquals(
        AgentSparqlCompletenessStatus.TRUNCATED,
        response.getMetadata().getCompleteness().getStatus());
    assertEquals(
        AgentSparqlCompletenessReason.SERVER_ROW_LIMIT,
        response.getMetadata().getCompleteness().getReason());
    assertEquals(5, QueryFactory.create(executedQuery()).getOffset());
  }

  @Test
  void notReadyBeforeExecutionNeverTouchesTheRepository() {
    for (RdfProjectionState state :
        List.of(RdfProjectionState.REBUILDING, RdfProjectionState.DEGRADED)) {
      AgentSparqlService service = service(() -> state);

      assertCode(
          AgentSparqlErrorCode.PROJECTION_NOT_READY,
          () -> service.execute("user", SELECT_ALL, SYSTEM_SCOPE));
    }
    verifyNoInteractions(repository);
  }

  @Test
  void unreadableProjectionStateIsNotReady() {
    AgentSparqlService service =
        service(
            () -> {
              throw new IllegalStateException("app run store unavailable");
            });

    assertCode(
        AgentSparqlErrorCode.PROJECTION_NOT_READY,
        () -> service.execute("user", SELECT_ALL, SYSTEM_SCOPE));
    verifyNoInteractions(repository);
  }

  @Test
  void projectionThatDegradesDuringExecutionDiscardsTheResult() {
    returnRows(1);
    Deque<RdfProjectionState> states =
        new ArrayDeque<>(List.of(RdfProjectionState.READY, RdfProjectionState.DEGRADED));
    AgentSparqlService service = service(states::removeFirst);

    assertCode(
        AgentSparqlErrorCode.PROJECTION_NOT_READY,
        () -> service.execute("user", SELECT_ALL, SYSTEM_SCOPE));
    verify(repository)
        .executeAssertedSparqlQuery(anyString(), eq(SPARQL_JSON), any(AccessScope.class));
  }

  @Test
  void disabledRepositoryIsUnavailableRatherThanNotReady() {
    AgentSparqlService service =
        new AgentSparqlService(
            () -> {
              throw new ServiceUnavailableException("RDF repository is not enabled");
            },
            () -> RdfProjectionState.READY,
            SparqlQueryExecutionGuard.shared());

    assertCode(
        AgentSparqlErrorCode.RDF_REPOSITORY_UNAVAILABLE,
        () -> service.execute("user", SELECT_ALL, SYSTEM_SCOPE));
  }

  @Test
  void storageFailuresMapToDistinctCodes() {
    assertStorageFailure(
        new RuntimeException("Failed", new ConnectException("refused")),
        AgentSparqlErrorCode.RDF_REPOSITORY_UNAVAILABLE);
    assertStorageFailure(
        new RdfStorageCircuitOpenException("executeSparqlQuery"),
        AgentSparqlErrorCode.RDF_REPOSITORY_UNAVAILABLE);
    assertStorageFailure(
        new RuntimeException("Failed", new SocketTimeoutException("read timed out")),
        AgentSparqlErrorCode.EXECUTION_TIMEOUT);
    assertStorageFailure(
        new RuntimeException("Failed", new IllegalStateException("Query too complex")),
        AgentSparqlErrorCode.RDF_BACKEND_FAILURE);
  }

  @Test
  void backendFailureMessagesDoNotLeakStorageDetails() {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenThrow(new RuntimeException("http://admin:secret@fuseki:3030 exploded"));

    AgentSparqlException failure =
        assertThrows(
            AgentSparqlException.class,
            () -> readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE));

    assertTrue(!failure.getMessage().contains("secret"), failure.getMessage());
  }

  @Test
  void oversizedBackendResultIsAStructuredError() {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenReturn("x".repeat(SparqlQueryLimits.MAX_OUTPUT_BYTES + 1));

    assertCode(
        AgentSparqlErrorCode.RESULT_OUTPUT_LIMIT_EXCEEDED,
        () -> readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE));
  }

  @Test
  void unreadableBackendResultIsABackendFailure() {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenReturn("<html/>");

    assertCode(
        AgentSparqlErrorCode.RDF_BACKEND_FAILURE,
        () -> readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE));
  }

  @Test
  void emptyJsonObjectIsAnUnreadableBackendResult() {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenReturn("{}");

    assertCode(
        AgentSparqlErrorCode.RDF_BACKEND_FAILURE,
        () -> readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE));
  }

  @Test
  void envelopeGrowthPastTheByteCeilingIsAStructuredError() {
    // The backend payload stays under the ceiling; the mapped envelope adds the fixed metadata
    // block, which pushes the serialized response over it.
    String template =
        "{\"head\":{\"vars\":[\"s\"]},\"results\":{\"bindings\":"
            + "[{\"s\":{\"type\":\"literal\",\"value\":\"%s\"}}]}}";
    int padding = SparqlQueryLimits.MAX_OUTPUT_BYTES - 100 - template.length() + 2;
    String backend = template.formatted("v".repeat(padding));
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenReturn(backend);

    assertCode(
        AgentSparqlErrorCode.RESULT_OUTPUT_LIMIT_EXCEEDED,
        () -> readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE));
  }

  @Test
  void guardKeysOnTheEffectiveUserRatherThanAnyServiceActor() {
    SparqlQueryExecutionGuard guard = mock(SparqlQueryExecutionGuard.class);
    when(guard.execute(eq("alice"), any()))
        .thenAnswer(invocation -> invocation.getArgument(1, Supplier.class).get());
    returnRows(1);
    AgentSparqlService service =
        new AgentSparqlService(
            () -> new RdfSparqlService(repository, new SparqlFederationGuard(null)),
            () -> RdfProjectionState.READY,
            guard);

    service.execute("alice", SELECT_ALL, SYSTEM_SCOPE);

    ArgumentCaptor<String> principal = ArgumentCaptor.forClass(String.class);
    verify(guard).execute(principal.capture(), any());
    assertEquals("alice", principal.getValue());
  }

  @Test
  void propagatesImpersonationContextToExecutionGuardWorkerThreadAndClearsIt() {
    AtomicReference<String> seenOnWorker = new AtomicReference<>();
    AtomicReference<Thread> workerThread = new AtomicReference<>();
    Answer<String> recordWorker =
        invocation -> {
          workerThread.set(Thread.currentThread());
          seenOnWorker.set(ImpersonationContext.getImpersonatedBy());
          return "{\"head\":{\"vars\":[\"s\"]},\"results\":{\"bindings\":[]}}";
        };
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenAnswer(recordWorker);
    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);

    ImpersonationContext.setImpersonatedBy("mcp-bot");
    try {
      readyService().execute("alice", SELECT_ALL + " LIMIT 5", AccessScope.forUser(nonAdmin));
    } finally {
      ImpersonationContext.clear();
    }

    assertEquals("mcp-bot", seenOnWorker.get());
    assertTrue(
        workerThread.get() != Thread.currentThread(),
        "Expected real SparqlQueryExecutionGuard to execute on a worker thread");
    assertNull(ImpersonationContext.getImpersonatedBy());

    // A subsequent non-impersonated query on the same guard pool must not see stale attribution
    seenOnWorker.set("stale");
    readyService().execute("alice", SELECT_ALL + " LIMIT 5", AccessScope.forUser(nonAdmin));
    assertNull(seenOnWorker.get());
  }

  @Test
  void invalidQueriesAreRejectedBeforeExecution() {
    assertCode(
        AgentSparqlErrorCode.GRAPH_SELECTION_NOT_ALLOWED,
        () ->
            readyService()
                .execute("user", "SELECT ?s WHERE { GRAPH ?g { ?s ?p ?o } }", SYSTEM_SCOPE));
    verifyNoInteractions(repository);
  }

  private void assertStorageFailure(RuntimeException failure, AgentSparqlErrorCode expected) {
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenThrow(failure);

    assertCode(expected, () -> readyService().execute("user", SELECT_ALL, SYSTEM_SCOPE));
  }

  private AgentSparqlResponse execute(String sparql) {
    AgentSparqlResult result = readyService().execute("user", sparql, SYSTEM_SCOPE);
    AgentSparqlResponse response =
        JsonUtils.readValue(new String(result.body()), AgentSparqlResponse.class);
    assertEquals(response.getResults().getBindings().size(), result.rowCount());
    return response;
  }

  private String executedQuery() {
    ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
    verify(repository)
        .executeAssertedSparqlQuery(query.capture(), eq(SPARQL_JSON), any(AccessScope.class));
    return query.getValue();
  }

  private void returnRows(int rows) {
    returnRows(rows, true);
  }

  /** Answers like the store does: the rows, and a report of how exact their access filter was. */
  private void returnRows(int rows, boolean accessExact) {
    String bindings =
        IntStream.range(0, rows)
            .mapToObj(index -> "{\"s\":{\"type\":\"uri\",\"value\":\"urn:row:" + index + "\"}}")
            .collect(Collectors.joining(","));
    String body = "{\"head\":{\"vars\":[\"s\"]},\"results\":{\"bindings\":[" + bindings + "]}}";
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq(SPARQL_JSON), any(AccessScope.class)))
        .thenAnswer(
            read -> {
              AccessFilterExactness.report(accessExact);
              return body;
            });
  }

  private AgentSparqlService readyService() {
    return service(() -> RdfProjectionState.READY);
  }

  private AgentSparqlService service(Supplier<RdfProjectionState> projectionState) {
    return new AgentSparqlService(
        () -> new RdfSparqlService(repository, new SparqlFederationGuard(null)),
        projectionState,
        SparqlQueryExecutionGuard.shared());
  }

  private static void assertTerm(
      AgentSparqlBinding row,
      String variable,
      AgentSparqlRdfTermType type,
      String datatype,
      String language) {
    AgentSparqlRdfTerm term = row.getAdditionalProperties().get(variable);
    assertEquals(type, term.getType());
    assertEquals(datatype, term.getDatatype());
    assertEquals(language, term.getXmlLang());
  }

  private static void assertCode(AgentSparqlErrorCode expected, Runnable execution) {
    AgentSparqlException failure = assertThrows(AgentSparqlException.class, execution::run);
    assertEquals(expected, failure.getCode());
  }
}
