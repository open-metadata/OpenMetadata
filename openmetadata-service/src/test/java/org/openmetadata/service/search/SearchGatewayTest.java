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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.search.security.ContextMemorySearchEvidence;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.search.security.RBACConditionEvaluator.CompiledPredicate;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class SearchGatewayTest {
  private static final String USER_INDEX = "user_search_index";
  private static final String DISABLED_INDEX = "disabled_search_index";

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final Authorizer authorizer = mock(Authorizer.class);
  private final ContextMemorySearchEvidence memoryEvidence =
      new ContextMemorySearchEvidence(() -> authorizer);
  private FakeEngine engine;
  private RBACConditionEvaluator evaluator;
  private SearchGateway gateway;
  private SearchRepository previousSearchRepository;

  @BeforeEach
  void setUp() {
    previousSearchRepository = withSnapshotIndex();
    engine = new FakeEngine();
    evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.compileCachedPredicate(any()))
        .thenReturn(new CompiledPredicate(RowPredicate.TRUE, true));
    gateway = gateway(evaluator);
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
  }

  private SearchGateway gateway(RBACConditionEvaluator rbac) {
    FieldVisibility visibility = new FieldVisibility(FieldVisibility.DEFAULT_RULES, type -> null);
    return new SearchGateway(
        engine,
        new ReadPolicyFactory(rbac, visibility, () -> true),
        DISABLED_INDEX::equals,
        memoryEvidence,
        meters);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void keywordSearchUsesTheCapturedDecisionInsteadOfTheLiveSwitch(boolean liveSwitch)
      throws IOException {
    FieldVisibility visibility = new FieldVisibility(FieldVisibility.DEFAULT_RULES, type -> null);
    SearchGateway searchGateway =
        new SearchGateway(
            engine,
            new ReadPolicyFactory(null, visibility, () -> liveSwitch),
            DISABLED_INDEX::equals,
            memoryEvidence,
            meters);
    SearchRequest request = new SearchRequest().withIndex(Entity.TABLE).withQuery("*");
    AccessScope scope = AccessScope.forUser(plainUser());

    searchGateway.search(request, scope, SearchAccessDecision.ENFORCED);
    searchGateway.search(request, scope, SearchAccessDecision.NOT_ENFORCED);
    searchGateway.search(request, scope);

    assertEquals(RowPredicate.FALSE, engine.policies.get(0).rows());
    assertTrue(engine.policies.get(1).memoryVisibility().isPresent());
    assertEquals(engine.policies.get(liveSwitch ? 0 : 1), engine.policies.get(2));
  }

  @Test
  void aUserReadReachesTheEngineWithThePolicyBuiltForThatUser() throws IOException {
    SearchRequest request = new SearchRequest().withIndex(Entity.TABLE).withQuery("*");

    gateway.search(request, AccessScope.forUser(plainUser()));

    assertEquals(1, engine.operations.size());
    assertEquals(new ReadOperation.Search(request), engine.operations.getFirst());
    assertTrue(engine.policies.getFirst().appliesCallerVisibility());
  }

  @Test
  void anExactReadIsRefusedWhenThePolicyIsApproximated() {
    when(evaluator.compileCachedPredicate(any()))
        .thenReturn(new CompiledPredicate(RowPredicate.TRUE, false));
    AggregationRequest request =
        new AggregationRequest().withIndex(Entity.TABLE).withFieldName("x");

    SearchException error =
        assertThrows(
            SearchException.class,
            () -> gateway.aggregate(request, AccessScope.forUser(plainUser())));

    assertEquals(403, error.getResponse().getStatus());
    assertTrue(engine.operations.isEmpty());
  }

  @Test
  void anApproximatedPolicyStillServesAReadThatNeedsNoExactRows() throws IOException {
    when(evaluator.compileCachedPredicate(any()))
        .thenReturn(new CompiledPredicate(RowPredicate.TRUE, false));

    gateway.search(
        new SearchRequest().withIndex(Entity.TABLE).withQuery("*"),
        AccessScope.forUser(plainUser()));

    assertEquals(1, engine.operations.size());
  }

  @Test
  void aUserCannotSortOnAHiddenFieldButMaySearchIt() throws IOException {
    AccessScope scope = AccessScope.forUser(plainUser());

    SearchException sort =
        assertThrows(
            SearchException.class,
            () ->
                gateway.search(
                    new SearchRequest()
                        .withIndex(USER_INDEX)
                        .withQuery("email:a@b.com")
                        .withSortFieldParam("email.keyword"),
                    scope));
    assertEquals(403, sort.getResponse().getStatus());
    assertTrue(engine.operations.isEmpty());

    gateway.search(new SearchRequest().withIndex(USER_INDEX).withQuery("email:a@b.com"), scope);
    assertEquals(1, engine.operations.size());
    assertEquals(Set.of("email"), engine.policies.getFirst().hiddenFields());
  }

  @Test
  void aUserCannotAggregateOnAHiddenField() {
    AggregationRequest request =
        new AggregationRequest().withIndex(USER_INDEX).withFieldName("email.keyword");

    SearchException error =
        assertThrows(
            SearchException.class,
            () -> gateway.aggregate(request, AccessScope.forUser(plainUser())));

    assertEquals(403, error.getResponse().getStatus());
    assertTrue(engine.operations.isEmpty());
  }

  @Test
  void anAdminMaySortAndAggregateOnTheFieldAUserCannot() throws IOException {
    AccessScope admin = AccessScope.forUser(user(true, false));

    gateway.aggregate(
        new AggregationRequest().withIndex(USER_INDEX).withFieldName("email.keyword"), admin);

    assertEquals(1, engine.operations.size());
    assertTrue(engine.policies.getFirst().hiddenFields().isEmpty());
  }

  @Test
  void systemScopeMaySortOnAHiddenFieldAndIsUnrestricted() throws IOException {
    gateway.search(
        new SearchRequest()
            .withIndex(USER_INDEX)
            .withQuery("*")
            .withSortFieldParam("email.keyword"),
        AccessScope.system(SystemReason.UNIT_TEST));

    assertSame(ReadPolicy.UNRESTRICTED, engine.policies.getFirst());
  }

  @Test
  void aSystemReadIsCountedByReasonAndOperation() throws IOException {
    gateway.search(
        new SearchRequest().withIndex(Entity.TABLE).withQuery("*"),
        AccessScope.system(SystemReason.UNIT_TEST));

    assertEquals(
        1.0,
        meters
            .counter(
                SearchGateway.SYSTEM_READ_METRIC,
                "reason",
                SystemReason.UNIT_TEST.name(),
                "operation",
                "Search")
            .count());
    assertEquals("search.access_scope.system", SearchGateway.SYSTEM_READ_METRIC);
  }

  @Test
  void aUserReadIsNotCountedAsASystemRead() throws IOException {
    gateway.search(
        new SearchRequest().withIndex(Entity.TABLE).withQuery("*"),
        AccessScope.forUser(plainUser()));

    assertTrue(meters.getMeters().isEmpty());
  }

  @Test
  void aDisabledIndexAnswersEmptyWithoutReachingTheEngine() throws IOException {
    Response response =
        gateway.search(
            new SearchRequest().withIndex(DISABLED_INDEX).withQuery("*"),
            AccessScope.forUser(plainUser()));

    assertEquals(200, response.getStatus());
    assertSame(engine.emptyResponse, response);
    assertTrue(engine.operations.isEmpty());
  }

  @Test
  void aSnapshotChartIsRefusedWhenThePolicyCannotBeJudgedOnTheCopy() {
    when(evaluator.compileSnapshotRewrite(any()))
        .thenReturn(DataInsightSnapshotPolicy.Rewrite.NO_ROWS.withExact(false));
    SearchRepository previous = withSnapshotIndex();
    try {
      SearchException error =
          assertThrows(
              SearchException.class,
              () -> gateway.buildDIChart(snapshotChart(), 0, 1, false, userScope()));

      assertEquals(403, error.getResponse().getStatus());
      assertTrue(engine.operations.isEmpty());
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  @Test
  void aSystemSnapshotChartIsServedCatalogWide() throws IOException {
    when(evaluator.compileSnapshotRewrite(any()))
        .thenReturn(DataInsightSnapshotPolicy.Rewrite.NO_ROWS.withExact(false));
    SearchRepository previous = withSnapshotIndex();
    try {
      gateway.execute(snapshotRead(), AccessScope.system(SystemReason.KPI_EVALUATION));

      assertTrue(engine.policies.getFirst().snapshot().unrestricted());
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  @Test
  void aSnapshotChartReachesTheEngineWithTheCallersRewrite() throws IOException {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        DataInsightSnapshotPolicy.rewrite(RowPredicate.FALSE);
    when(evaluator.compileSnapshotRewrite(any())).thenReturn(rewrite);
    SearchRepository previous = withSnapshotIndex();
    try {
      gateway.execute(snapshotRead(), userScope());

      assertSame(rewrite, engine.policies.getFirst().snapshot());
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  private static AccessScope userScope() {
    return AccessScope.forUser(plainUser());
  }

  private static ReadOperation.DataInsightChart snapshotRead() {
    return new ReadOperation.DataInsightChart(
        DataInsightChartQuery.of(snapshotChart(), 0, 1, false));
  }

  private static DataInsightCustomChart snapshotChart() {
    return new DataInsightCustomChart().withName("snapshot_chart");
  }

  private static SearchRepository withSnapshotIndex() {
    SearchRepository previous = Entity.getSearchRepository();
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getClusterAlias()).thenReturn("");
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.getKnownIndexNames())
        .thenReturn(Set.of(Entity.TABLE, USER_INDEX, DISABLED_INDEX, "table_search_index"));
    Entity.setSearchRepository(repository);
    return previous;
  }

  @Test
  void aRefusedReadIsNotRecordedAsASystemRead() {
    assertThrows(
        NullPointerException.class,
        () -> gateway.execute(new ReadOperation.Search(new SearchRequest()), null));
    assertTrue(meters.getMeters().isEmpty());
  }

  private static SubjectContext plainUser() {
    return user(false, false);
  }

  private static SubjectContext user(boolean admin, boolean bot) {
    return new SubjectContext(
        new User().withId(UUID.randomUUID()).withName("subject").withIsAdmin(admin).withIsBot(bot),
        null);
  }

  private static final class FakeEngine implements SearchEngine {
    private final List<ReadOperation<?>> operations = new ArrayList<>();
    private final List<ReadPolicy> policies = new ArrayList<>();
    private final Response emptyResponse = Response.ok("{}").build();

    @Override
    @SuppressWarnings("unchecked")
    public <R> R execute(ReadOperation<R> operation, ReadPolicy policy) {
      operations.add(operation);
      policies.add(policy);
      return (R) Response.ok("{\"hits\":{}}").build();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R> R empty(ReadOperation<R> operation) {
      return (R) emptyResponse;
    }
  }
}
