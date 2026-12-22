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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.AppExtensionTimeSeries;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.storage.AccessFilterExactness;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class RdfGraphToolAccessTest {
  private static final String BASE_URI = "https://open-metadata.org/";
  private static final String BOT_NAME = "graph-bot";
  private static final String USER_NAME = "graph-reader";
  private static final String EMPTY_RESULT = "{}";
  private final Authorizer authorizer = mock(Authorizer.class);

  @Test
  @SuppressWarnings("deprecation")
  void legacyAdministratorCheckUsesTheResolvedCaller() {
    final CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    try (var subjects = RdfToolAuthorization.resolvingCallersAs(false)) {
      assertFalse(RdfMcpTool.isAdministrator(context));
      RdfToolAuthorization.resolveCallersAs(subjects, true);
      assertTrue(RdfMcpTool.isAdministrator(context));
    }
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyReadinessCheckUsesTheCallerScopeAndExemptsAdministrators() {
    final CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    final RdfMcpTool<Void> tool =
        new RdfMcpTool<>(
            () -> null,
            scope -> {
              assertEquals("caller", scope.subjectOrNull().user().getName());
              assertTrue(scope.requiresUserPolicyPushdown());
              return RdfProjectionState.REBUILDING;
            }) {};
    try (var subjects = RdfToolAuthorization.resolvingCallersAs(false)) {
      assertThrows(
          RdfRetryLaterException.class, () -> tool.requireReadyProjectionForNonAdmin(context));
      RdfToolAuthorization.resolveCallersAs(subjects, true);
      tool.requireReadyProjectionForNonAdmin(context);
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void ordinaryUserScopeCoversEveryRead(GraphTool graphTool) throws Exception {
    assertScopedRead(graphTool, USER_NAME, false);
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void botScopeCoversEveryRead(GraphTool graphTool) throws Exception {
    assertScopedRead(graphTool, BOT_NAME, true);
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void administratorUsesUnfilteredStoreEvenWhenEnforcementIsOn(GraphTool graphTool)
      throws Exception {
    RdfRepository repository = enabledRepository();
    RdfStorageInterface store = unfilteredOnlyStore(repository);
    CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    try (var settings = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
        var subjects = resolvingUser(context, true)) {
      graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.REBUILDING);
      verify(store, times(graphTool.readCount)).executeSparqlQuery(anyString(), anyString());
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void enforcementOnRequiresAStoreThatCanFilter(GraphTool graphTool) throws Exception {
    RdfRepository repository = enabledRepository();
    RdfStorageInterface store = unfilteredOnlyStore(repository);
    CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    try (var settings = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
        var subjects = resolvingUser(context, false)) {
      assertThrows(
          IllegalStateException.class,
          () -> graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.READY));
      verify(store, never()).executeSparqlQuery(anyString(), anyString());
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void enforcementOffAllowsUnfilteredReads(GraphTool graphTool) throws Exception {
    RdfRepository repository = enabledRepository();
    RdfStorageInterface store = unfilteredOnlyStore(repository);
    CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    try (var settings = PolicyEnforcementStubs.storing();
        var subjects = resolvingUser(context, false)) {
      graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.READY);
      verify(store, times(graphTool.readCount)).executeSparqlQuery(anyString(), anyString());
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void missingPrincipalIsRefusedBeforeAccessingRepository(GraphTool graphTool) {
    RdfRepository repository = enabledRepository();
    CatalogSecurityContext context = new CatalogSecurityContext(null, "https", "jwt", Set.of());
    try (var subjects = resolvingUser(context, true)) {
      assertThrows(
          AuthorizationException.class,
          () -> graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.READY));
      verifyNoInteractions(repository);
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void nonAdminReadsStartOnlyAfterProjectionIsReady(GraphTool graphTool) throws Exception {
    RdfRepository repository = enabledRepository();
    RdfStorageInterface store = unfilteredOnlyStore(repository);
    CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    try (var settings = PolicyEnforcementStubs.storing();
        var subjects = resolvingUser(context, false)) {
      assertThrows(
          RdfRetryLaterException.class,
          () ->
              graphTool.execute(
                  authorizer, context, repository, () -> RdfProjectionState.REBUILDING));
      verifyNoInteractions(store);

      graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.READY);
      verify(store, times(graphTool.readCount)).executeSparqlQuery(anyString(), anyString());
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void nonAdminResultsAreRefusedIfTheProjectionStartsRebuildingDuringTheRead(GraphTool graphTool)
      throws Exception {
    RdfRepository repository = enabledRepository();
    unfilteredOnlyStore(repository);
    CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    AtomicBoolean projectionChecked = new AtomicBoolean();
    try (var settings = PolicyEnforcementStubs.storing();
        var subjects = resolvingUser(context, false)) {
      assertThrows(
          RdfRetryLaterException.class,
          () ->
              graphTool.execute(
                  authorizer,
                  context,
                  repository,
                  () ->
                      projectionChecked.getAndSet(true)
                          ? RdfProjectionState.REBUILDING
                          : RdfProjectionState.READY));
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void authorizationProjectionVersionIsRequiredOnlyWhenEnforcementIsOn(GraphTool graphTool)
      throws Exception {
    RdfRepository repository = enabledRepository();
    RdfStorageInterface store = unfilteredOnlyStore(repository);
    CatalogSecurityContext context = RdfToolAuthorization.caller(USER_NAME);
    CollectionDAO dao = mock(CollectionDAO.class);
    AppExtensionTimeSeries runs = mock(AppExtensionTimeSeries.class);
    when(dao.appExtensionTimeSeriesDao()).thenReturn(runs);
    when(runs.listAppExtensionByName(anyString(), anyInt(), anyInt(), anyString()))
        .thenReturn(
            List.of(
                JsonUtils.pojoToJson(new AppRunRecord().withStatus(AppRunRecord.Status.SUCCESS))));
    try (var entities = mockStatic(Entity.class, CALLS_REAL_METHODS);
        var subjects = resolvingUser(context, false)) {
      entities.when(Entity::getCollectionDAO).thenReturn(dao);
      RdfMcpTool<?> tool = graphTool.configuredTool(repository);
      try (var settings =
          PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH)) {
        assertThrows(
            RdfProjectionDegradedException.class,
            () -> tool.execute(authorizer, context, graphTool.parameters));
        verifyNoInteractions(store);
      }
      try (var settings = PolicyEnforcementStubs.storing()) {
        tool.execute(authorizer, context, graphTool.parameters);
        verify(store, times(graphTool.readCount)).executeSparqlQuery(anyString(), anyString());
      }
    }
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void anAnswerReadUnderAnInexactAccessFilterSaysItMayBeIncomplete(GraphTool graphTool)
      throws Exception {
    RdfRepository repository = enabledRepository();
    answerReporting(repository, false);

    JsonNode answer = answerForAnOrdinaryUser(graphTool, repository);

    assertEquals(RdfMcpTool.ACCESS_FILTER_INEXACT_WARNING, answer.path("warning").asText());
  }

  @ParameterizedTest
  @EnumSource(GraphTool.class)
  void anAnswerReadUnderAnExactAccessFilterCarriesNoWarning(GraphTool graphTool) throws Exception {
    RdfRepository repository = enabledRepository();
    answerReporting(repository, true);

    JsonNode answer = answerForAnOrdinaryUser(graphTool, repository);

    assertTrue(answer.path("warning").isMissingNode() || answer.path("warning").isNull());
  }

  /** The edge summary is part of the answer, so its read alone being inexact is enough. */
  @Test
  void aNeighbourhoodWhoseEdgeSummaryReadIsInexactSaysItMayBeIncomplete() throws Exception {
    RdfRepository repository = enabledRepository();
    answerReporting(repository, true, false);

    JsonNode answer = answerForAnOrdinaryUser(GraphTool.NEIGHBORHOOD, repository);

    assertEquals(RdfMcpTool.ACCESS_FILTER_INEXACT_WARNING, answer.path("warning").asText());
  }

  private JsonNode answerForAnOrdinaryUser(GraphTool graphTool, RdfRepository repository)
      throws Exception {
    CatalogSecurityContext context =
        new CatalogSecurityContext(() -> USER_NAME, "https", "jwt", Set.of(), false, null);
    var user = new User().withName(USER_NAME).withIsAdmin(false);
    try (var settings = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
        var subjects = mockStatic(SubjectCache.class)) {
      subjects.when(() -> SubjectCache.getUserContext(USER_NAME)).thenReturn(user);
      Object answer =
          graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.READY);
      return JsonUtils.readTree(JsonUtils.pojoToJson(answer));
    }
  }

  /** Answers each read in turn, reporting to the caller how exact its access filter was. */
  private static void answerReporting(RdfRepository repository, Boolean first, Boolean... next) {
    var exactness = new ArrayDeque<Boolean>(List.of(next));
    exactness.addFirst(first);
    when(repository.executeSparqlQueryDirect(anyString(), anyString(), any(AccessScope.class)))
        .thenAnswer(
            read -> {
              AccessFilterExactness.report(
                  exactness.size() > 1 ? exactness.poll() : exactness.peek());
              return EMPTY_RESULT;
            });
  }

  private void assertScopedRead(GraphTool graphTool, String name, boolean bot) throws Exception {
    RdfRepository repository = enabledRepository();
    CatalogSecurityContext context =
        new CatalogSecurityContext(() -> name, "https", "jwt", Set.of(), bot, null);
    var user = new User().withName(name).withIsBot(bot).withIsAdmin(false);
    var subject = new SubjectContext(user, null);
    when(repository.executeSparqlQueryDirect(anyString(), anyString(), any(AccessScope.class)))
        .thenReturn(EMPTY_RESULT);
    try (var settings = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
        var subjects = mockStatic(SubjectCache.class)) {
      subjects.when(() -> SubjectCache.getUserContext(name)).thenReturn(user);
      graphTool.execute(authorizer, context, repository, () -> RdfProjectionState.READY);

      var scopes = ArgumentCaptor.forClass(AccessScope.class);
      verify(repository, times(graphTool.readCount))
          .executeSparqlQueryDirect(anyString(), anyString(), scopes.capture());
      for (AccessScope scope : scopes.getAllValues()) {
        assertEquals(new AccessScope.User(subject), scope);
      }
    }
  }

  private static MockedStatic<DefaultAuthorizer> resolvingUser(
      CatalogSecurityContext context, boolean admin) {
    var subjects = mockStatic(DefaultAuthorizer.class);
    var subject = new SubjectContext(new User().withName(USER_NAME).withIsAdmin(admin), null);
    subjects.when(() -> DefaultAuthorizer.getSubjectContext(context)).thenReturn(subject);
    return subjects;
  }

  private static RdfRepository enabledRepository() {
    var repository = mock(RdfRepository.class);
    when(repository.isEnabled()).thenReturn(true);
    when(repository.getBaseUri()).thenReturn(BASE_URI);
    return repository;
  }

  private static RdfStorageInterface unfilteredOnlyStore(RdfRepository repository) {
    var store = mock(RdfStorageInterface.class, CALLS_REAL_METHODS);
    when(store.executeSparqlQuery(anyString(), anyString())).thenReturn(EMPTY_RESULT);
    when(repository.executeSparqlQueryDirect(anyString(), anyString(), any(AccessScope.class)))
        .thenAnswer(
            read ->
                store.executeSparqlQuery(
                    read.getArgument(0), read.getArgument(1), read.getArgument(2)));
    return store;
  }

  private enum GraphTool {
    NEIGHBORHOOD(
        2, Map.of("entityId", "11111111-1111-1111-1111-111111111111", "entityType", "table")),
    TAG(1, Map.of("tagFqn", "Business.Classified")),
    DESCRIPTION(1, Map.of("resource", BASE_URI + "entity/table/sample"));

    private final int readCount;
    private final Map<String, Object> parameters;

    GraphTool(int readCount, Map<String, Object> parameters) {
      this.readCount = readCount;
      this.parameters = parameters;
    }

    RdfMcpTool<?> configuredTool(RdfRepository repository) {
      return switch (this) {
        case NEIGHBORHOOD -> new EntityNeighborhoodTool(() -> repository);
        case TAG -> new FindByTagTool(() -> repository);
        case DESCRIPTION -> new OntologyDescribeTool(() -> repository);
      };
    }

    Object execute(
        Authorizer authorizer,
        CatalogSecurityContext context,
        RdfRepository repository,
        Supplier<RdfProjectionState> projectionState)
        throws Exception {
      RdfMcpTool<?> tool =
          switch (this) {
            case NEIGHBORHOOD -> new EntityNeighborhoodTool(() -> repository, projectionState);
            case TAG -> new FindByTagTool(() -> repository, projectionState);
            case DESCRIPTION -> new OntologyDescribeTool(() -> repository, projectionState);
          };
      return tool.execute(authorizer, context, parameters);
    }
  }
}
