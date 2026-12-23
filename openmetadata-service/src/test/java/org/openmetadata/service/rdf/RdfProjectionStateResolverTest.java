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

package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.SuccessContext;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.system.IndexingError;
import org.openmetadata.schema.system.Stats;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.AppExtensionTimeSeries;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class RdfProjectionStateResolverTest {
  private MockedStatic<PolicyEnforcement> policyEnforcement;

  @BeforeEach
  void enforceKnowledgeGraphPolicies() {
    policyEnforcement = PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterEach
  void restorePolicyEnforcement() {
    policyEnforcement.close();
  }

  private static final int PAGE = RdfProjectionStateResolver.RUN_PAGE_SIZE;
  private final AppExtensionTimeSeries runStore = mock(AppExtensionTimeSeries.class);
  private final AtomicBoolean degraded = new AtomicBoolean();
  private final RdfProjectionStateResolver resolver =
      new RdfProjectionStateResolver(runStore, degraded::get);

  private void givenRuns(final String... runs) {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(runs));
  }

  @Test
  void reportsRebuildingUntilTheFirstPostMigrationRun() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status")).thenReturn(List.of());

    assertEquals(RdfProjectionState.REBUILDING, resolver.resolve());
  }

  @Test
  void reportsRebuildingWhileTheFirstRunIsStarting() {
    final AppRunRecord run = new AppRunRecord().withStatus(AppRunRecord.Status.STARTED);
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(JsonUtils.pojoToJson(run)));

    assertEquals(RdfProjectionState.REBUILDING, resolver.resolve());
  }

  @Test
  void reportsReadyOnceTheFirstRunSucceedsOnAnEmptyCatalog() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(run(AppRunRecord.Status.SUCCESS)));

    assertEquals(RdfProjectionState.READY, resolver.resolve());
  }

  @Test
  void preUpgradeSuccessfulRunWithoutAuthProjectionVersionReportsDegraded() {
    final AppRunRecord preUpgrade =
        new AppRunRecord()
            .withStatus(AppRunRecord.Status.SUCCESS)
            .withSuccessContext(new SuccessContext().withStats(new Stats()));
    givenRuns(JsonUtils.pojoToJson(preUpgrade));

    SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(java.util.UUID.randomUUID()).withName("reader").withIsAdmin(false),
            null);
    SubjectContext admin =
        new SubjectContext(
            new User().withId(java.util.UUID.randomUUID()).withName("admin").withIsAdmin(true),
            null);

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
    assertEquals(
        RdfProjectionState.DEGRADED, resolver.resolveForScope(AccessScope.forUser(nonAdmin)));
    assertEquals(RdfProjectionState.READY, resolver.resolveForScope(AccessScope.forUser(admin)));
    assertEquals(
        RdfProjectionState.READY,
        resolver.resolveForScope(AccessScope.system(AccessScope.SystemReason.UNIT_TEST)));
  }

  @Test
  void hasPriorCurrentAuthProjectionSkipsCurrentRunningRecordAndUnchangedRuns() {
    String currentRunning =
        JsonUtils.pojoToJson(
            new AppRunRecord().withStartTime(200L).withStatus(AppRunRecord.Status.RUNNING));
    String fullRebuild =
        JsonUtils.pojoToJson(
            new AppRunRecord()
                .withStartTime(100L)
                .withStatus(AppRunRecord.Status.COMPLETED)
                .withSuccessContext(
                    RdfProjectionStateResolver.successContextForProjection(null, true)));
    givenRuns(currentRunning, skippedRun(), fullRebuild);

    assertTrue(resolver.hasPriorCurrentAuthProjection(200L));

    // Pre-upgrade prior run returns false so partial reindexes cannot upgrade it
    String preUpgrade =
        JsonUtils.pojoToJson(
            new AppRunRecord().withStartTime(100L).withStatus(AppRunRecord.Status.COMPLETED));
    givenRuns(currentRunning, preUpgrade);
    assertFalse(resolver.hasPriorCurrentAuthProjection(200L));

    // Failed prior run returns false so a full rebuild is required to recover
    givenRuns(currentRunning, run(AppRunRecord.Status.FAILED), fullRebuild);
    assertFalse(resolver.hasPriorCurrentAuthProjection(200L));
  }

  @Test
  void olderAuthProjectionVersionReportsDegradedUntilFullRebuildCompletes() {
    final AppRunRecord older =
        new AppRunRecord()
            .withStatus(AppRunRecord.Status.COMPLETED)
            .withSuccessContext(
                new SuccessContext()
                    .withAdditionalProperty(RdfProjectionStateResolver.AUTH_PROJECTION_VERSION, 0));
    givenRuns(JsonUtils.pojoToJson(older));

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
  }

  @ParameterizedTest
  @MethodSource("projectionStates")
  void mapsLatestApplicationRunState(
      final AppRunRecord.Status runStatus, final RdfProjectionState expectedState) {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(run(runStatus)));

    assertEquals(expectedState, resolver.resolve());
  }

  @Test
  void resolveConfiguredReadsTheRunStoreOfTheRunningServer() {
    RdfProjectionHealth.markReady();
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(run(AppRunRecord.Status.SUCCESS)));
    final CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.appExtensionTimeSeriesDao()).thenReturn(runStore);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getCollectionDAO).thenReturn(dao);

      assertEquals(RdfProjectionState.READY, RdfProjectionStateResolver.resolveConfigured());
    }
  }

  @Test
  void reportsDegradedForMalformedRunState() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of("not-json"));

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
  }

  @Test
  void reportsDegradedWhenAnIncrementalWriteFailsAfterACompletedRebuild() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(run(AppRunRecord.Status.COMPLETED)));
    degraded.set(true);

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
  }

  @Test
  void aRunSkippedForTheLockLeavesTheStateOfTheRunBeforeIt() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(skippedRun(), run(AppRunRecord.Status.COMPLETED)));

    assertEquals(RdfProjectionState.READY, resolver.resolve());
  }

  @Test
  void onlySkippedRunsReportRebuilding() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(skippedRun()));

    assertEquals(RdfProjectionState.REBUILDING, resolver.resolve());
  }

  @Test
  void aRunStoppedWhileIndexingStillReportsDegraded() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(List.of(run(AppRunRecord.Status.STOPPED), run(AppRunRecord.Status.COMPLETED)));

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
  }

  @Test
  void readsPastAFullPageOfSkippedRuns() {
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, 0, "status"))
        .thenReturn(Collections.nCopies(PAGE, skippedRun()));
    when(runStore.listAppExtensionByName("RdfIndexApp", PAGE, PAGE, "status"))
        .thenReturn(List.of(run(AppRunRecord.Status.FAILED)));

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
  }

  @Test
  void stopsPagingAfterTheCapAndReportsRebuilding() {
    when(runStore.listAppExtensionByName(eq("RdfIndexApp"), eq(PAGE), anyInt(), eq("status")))
        .thenReturn(Collections.nCopies(PAGE, skippedRun()));

    assertEquals(RdfProjectionState.REBUILDING, resolver.resolve());
    verify(runStore, times(RdfProjectionStateResolver.MAX_RUN_PAGES))
        .listAppExtensionByName(eq("RdfIndexApp"), eq(PAGE), anyInt(), eq("status"));
  }

  @Test
  void aSuccessfulRunThatFoundRdfOffIsSkippedLikeAFlaggedFailure() {
    givenRuns(unchangedRun(), run(AppRunRecord.Status.FAILED));

    assertEquals(RdfProjectionState.DEGRADED, resolver.resolve());
  }

  @Test
  void onlyRunsThatFoundRdfOffReportRebuilding() {
    givenRuns(unchangedRun(), unchangedRun());

    assertEquals(RdfProjectionState.REBUILDING, resolver.resolve());
  }

  @Test
  void aSuccessContextWithoutTheFlagIsNotSkipped() {
    final AppRunRecord indexed =
        new AppRunRecord()
            .withStatus(AppRunRecord.Status.SUCCESS)
            .withSuccessContext(
                RdfProjectionStateResolver.successContextForProjection(new Stats(), true));
    givenRuns(JsonUtils.pojoToJson(indexed));

    assertEquals(RdfProjectionState.READY, resolver.resolve());
  }

  private static String unchangedRun() {
    return JsonUtils.pojoToJson(
        new AppRunRecord()
            .withStatus(AppRunRecord.Status.SUCCESS)
            .withSuccessContext(RdfProjectionStateResolver.successContextOfUnchangedProjection()));
  }

  private static String run(final AppRunRecord.Status status) {
    final AppRunRecord record = new AppRunRecord().withStatus(status);
    if (status == AppRunRecord.Status.SUCCESS || status == AppRunRecord.Status.COMPLETED) {
      record.setSuccessContext(RdfProjectionStateResolver.successContextForProjection(null, true));
    }
    return JsonUtils.pojoToJson(record);
  }

  private static String skippedRun() {
    final IndexingError held =
        new IndexingError()
            .withErrorSource(IndexingError.ErrorSource.JOB)
            .withMessage("Skipped: another RDF reindex is running");
    return JsonUtils.pojoToJson(
        new AppRunRecord()
            .withStatus(AppRunRecord.Status.STOPPED)
            .withFailureContext(RdfProjectionStateResolver.failureContext(held, true)));
  }

  private static Stream<Arguments> projectionStates() {
    return Stream.of(
        Arguments.of(AppRunRecord.Status.SUCCESS, RdfProjectionState.READY),
        Arguments.of(AppRunRecord.Status.COMPLETED, RdfProjectionState.READY),
        Arguments.of(AppRunRecord.Status.RUNNING, RdfProjectionState.REBUILDING),
        Arguments.of(AppRunRecord.Status.PENDING, RdfProjectionState.REBUILDING),
        Arguments.of(AppRunRecord.Status.FAILED, RdfProjectionState.DEGRADED),
        Arguments.of(AppRunRecord.Status.ACTIVE_ERROR, RdfProjectionState.DEGRADED),
        Arguments.of(AppRunRecord.Status.STOPPED, RdfProjectionState.DEGRADED));
  }
}
