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

package org.openmetadata.service.projection;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.extension.HandleSupplier;
import org.jdbi.v3.sqlobject.Handler;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlCall;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlBatch;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;

/**
 * Every DAO write must be captured or excluded here with its reason. Under strict capture an
 * unclassified write fails; otherwise it runs, is logged once and is counted, and the live search
 * and RDF writes still project it.
 */
@Slf4j
final class CaptureWritePolicy {
  static final String UNCAPTURED_WRITES_METRIC = "om_projection_uncaptured_writes_total";
  private static volatile boolean strict = true;
  private static volatile MeterRegistry registry = Metrics.globalRegistry;
  private static final Cache<String, Boolean> WARNED =
      Caffeine.newBuilder().maximumSize(4096).build();

  /** Single writes that change nothing a search document or the RDF graph is built from. */
  private static final Set<String> EXCLUDED_WRITES =
      Set.of(
          // Task id sequence.
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#incrementSequenceMysql",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#getNextTaskIdPostgres",
          "org.openmetadata.service.jdbi3.FeedDAOs$TaskDAO#resetSequence",
          // Table statistics; no row changes.
          "org.openmetadata.service.jdbi3.EntityDAO#analyze",
          // Run with the deleted entity's own delete, which is captured.
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UsageDAO#delete",
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UsageDAO#deleteByIdsInternal",
          // Recomputes the percentiles of every entity of one type for a day. Re-projecting that
          // every day
          // would re-deliver whole catalogs; percentiles reach documents with the entity's next
          // change.
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UsageDAO#computePercentile",
          // A reverse index of entity-reference extension values, which are captured themselves.
          "org.openmetadata.service.jdbi3.EntityDataDAOs$GlossaryTermDAO#deletePropertyReferences",
          // Alert delivery offsets, dead letters and sent-event logs.
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#batchUpsertFailedEventsInternal",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#batchUpsertSuccessfulChangeEventsInternal",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#compareAndSetSubscriberExtension",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteAlertMetrics",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteChangeEventsInBatches",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteConsumersDlqInBatches",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteFailedRecordsBySubscriptionId",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteOldRecords",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteSubscriberExtension",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteSuccessfulChangeEventBySubscriptionId",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#deleteSuccessfulSentChangeEventsInBatches",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#insertSubscriberExtensionIfAbsent",
          "org.openmetadata.service.jdbi3.EventSubscriptionDAOs$EventSubscriptionDAO#upsertSubscriberExtension",
          // An ontology release has no search document and reaches RDF only through its activated
          // graph.
          "org.openmetadata.service.jdbi3.OntologyReleaseDAO#appendEvent",
          "org.openmetadata.service.jdbi3.OntologyReleaseDAO#insertMember",
          "org.openmetadata.service.jdbi3.OntologyReleaseDAO#insertMemberRows",
          "org.openmetadata.service.jdbi3.OntologyReleaseDAO#seal");

  /**
   * DAOs whose tables no entity projection reads. Entity DAOs are never listed whole: a write on an
   * entity table is captured or excluded on its own.
   */
  static final Set<String> EXCLUDED_DAOS =
      Set.of(
          // Sessions, tokens, OAuth and SSO state, and user preferences.
          "org.openmetadata.service.jdbi3.SystemTokenDAOs$TokenDAO",
          "org.openmetadata.service.jdbi3.SystemTokenDAOs$UserSessionDAO",
          "org.openmetadata.service.jdbi3.OAuthDAOs$OAuthClientDAO",
          "org.openmetadata.service.jdbi3.OAuthDAOs$OAuthAuthorizationCodeDAO",
          "org.openmetadata.service.jdbi3.OAuthDAOs$OAuthAccessTokenDAO",
          "org.openmetadata.service.jdbi3.OAuthDAOs$OAuthRefreshTokenDAO",
          "org.openmetadata.service.jdbi3.OAuthDAOs$McpPendingAuthRequestDAO",
          "org.openmetadata.service.jdbi3.OAuthDAOs$SsoTestLoginSessionDAO",
          "org.openmetadata.service.jdbi3.McpConnectionDAO",
          "org.openmetadata.service.jdbi3.AccessControlDAOs$UserPreferencesDAO",
          // Server bookkeeping. SystemDAO's one entity-row delete runs only from the
          // openmetadata-ops CLI,
          // whose JDBI has no capture.
          "org.openmetadata.service.jobs.JobDAO",
          "org.openmetadata.service.jdbi3.MigrationDAO",
          "org.openmetadata.service.socket.WsRelayDAO",
          "org.openmetadata.service.jdbi3.SystemTokenDAOs$SystemDAO",
          "org.openmetadata.service.jdbi3.DeletionLockDAO",
          "org.openmetadata.service.jdbi3.IndexMappingVersionDAO",
          "org.openmetadata.service.jdbi3.CoreRelationshipDAOs$DomainLineageRebuildStateDAO",
          // Reindex and RDF projection bookkeeping.
          "org.openmetadata.service.jdbi3.SearchReindexDAOs$SearchIndexJobDAO",
          "org.openmetadata.service.jdbi3.SearchReindexDAOs$SearchIndexPartitionDAO",
          "org.openmetadata.service.jdbi3.SearchReindexDAOs$SearchReindexLockDAO",
          "org.openmetadata.service.jdbi3.SearchReindexDAOs$SearchIndexFailureDAO",
          "org.openmetadata.service.jdbi3.SearchReindexDAOs$SearchIndexRetryQueueDAO",
          "org.openmetadata.service.jdbi3.SearchReindexDAOs$SearchIndexServerStatsDAO",
          "org.openmetadata.service.jdbi3.RdfInfraDAOs$RdfIndexFailureDAO",
          "org.openmetadata.service.jdbi3.RdfInfraDAOs$RdfInferenceRuleDAO",
          "org.openmetadata.service.jdbi3.RdfInfraDAOs$RdfReindexLockDAO",
          "org.openmetadata.service.jdbi3.RdfInfraDAOs$OntologyEditLockDAO",
          // Ontology graphs, published to RDF by ontology activation rather than per entity.
          "org.openmetadata.service.jdbi3.RdfInfraDAOs$OntologyAnnexDAO",
          "org.openmetadata.service.jdbi3.RdfInfraDAOs$RdfCustomOntologyDAO",
          "org.openmetadata.service.jdbi3.OntologyStateDAO",
          "org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO",
          "org.openmetadata.service.jdbi3.OntologyReferenceDAO",
          // Activity, audit, change events, conversations, attachments, drafts, reviews,
          // suggestions and
          // recognizer feedback: none has a search document or an RDF projection.
          "org.openmetadata.service.jdbi3.AccessControlDAOs$ChangeEventDAO",
          "org.openmetadata.service.jdbi3.ActivityAuditDAOs$ActivityStreamDAO",
          "org.openmetadata.service.jdbi3.ActivityAuditDAOs$ActivityStreamConfigDAO",
          "org.openmetadata.service.jdbi3.ActivityAuditDAOs$AuditLogDAO",
          "org.openmetadata.service.jdbi3.FeedDAOs$ConversationDAO",
          "org.openmetadata.service.jdbi3.CollectionDAO$AssetDAO",
          "org.openmetadata.service.jdbi3.ContentDraftDAO",
          "org.openmetadata.service.jdbi3.InlineReviewDAO",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$SuggestionDAO",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$RecognizerFeedbackDAO",
          // Change requests and approval decisions.
          "org.openmetadata.service.jdbi3.GovernanceDAOs$ChangeRequestDAO",
          "org.openmetadata.service.jdbi3.GovernanceDAOs$ChangeRevisionDAO",
          "org.openmetadata.service.jdbi3.GovernanceDAOs$ApprovalDecisionDAO",
          "org.openmetadata.service.jdbi3.GovernanceDAOs$ChangeLifecycleEventDAO",
          "org.openmetadata.service.jdbi3.GovernanceDAOs$ChangeApplicationDAO",
          // A reverse index of entity-reference extension values, which are captured themselves.
          "org.openmetadata.service.jdbi3.CoreRelationshipDAOs$CustomPropertyReferenceDAO",
          // Time-series records. Their documents are written by EntityTimeSeriesRepository and the
          // live
          // pipeline-status and execution writes, outside the entity projection.
          "org.openmetadata.service.jdbi3.EntityTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.PipelineStatusTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.IncidentOpenIntervalDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$AppExtensionTimeSeries",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$AppsDataStore",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$DataQualityDataTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$EntityExtensionTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$ProfilerDataTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$QueryCostTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$ReportDataTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$TestCaseDimensionResultTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$TestCaseResolutionStatusTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.TimeSeriesDAOs$TestCaseResultTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$WorkflowInstanceStateTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs$WorkflowInstanceTimeSeriesDAO",
          "org.openmetadata.service.jdbi3.AiGovernanceDAOs$McpExecutionDAO",
          "org.openmetadata.service.jdbi3.AiGovernanceDAOs$AgentExecutionDAO");

  private static final Pattern LOCKING_READ =
      Pattern.compile("\\bFOR\\s+(NO\\s+KEY\\s+)?UPDATE\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern DATA_CHANGE =
      Pattern.compile(
          "\\b(INSERT|UPDATE|DELETE|MERGE|TRUNCATE|REPLACE\\s+INTO)\\b", Pattern.CASE_INSENSITIVE);

  private CaptureWritePolicy() {}

  /** Set once when capture is installed; decorators read it when they build a handler. */
  static void configure(final boolean strictCapture, final MeterRegistry meters) {
    strict = strictCapture;
    registry = meters;
  }

  static Handler unsupportedWriteOrRead(final Handler base, final Method method) {
    return unsupportedWriteOrRead(base, method.getDeclaringClass(), method);
  }

  static Handler unsupportedWriteOrRead(
      final Handler base, final Class<?> sqlObjectType, final Method method) {
    if (!isWrite(method) || isExcluded(sqlObjectType, method)) {
      return base;
    }
    return strict ? unsupported(method) : uncaptured(base, method);
  }

  static boolean isExcluded(final Class<?> sqlObjectType, final Method method) {
    return EXCLUDED_WRITES.contains(key(method))
        || EXCLUDED_DAOS.contains(sqlObjectType.getName())
        || EXCLUDED_DAOS.contains(method.getDeclaringClass().getName());
  }

  private static Handler uncaptured(final Handler base, final Method method) {
    final String key = key(method);
    // Handlers are rebuilt for every attachment, so the warning is remembered per method.
    if (WARNED.asMap().putIfAbsent(key, Boolean.TRUE) == null) {
      LOG.warn("DAO write {} runs without projection capture", key);
    }
    return (target, arguments, supplier) -> {
      registry.counter(UNCAPTURED_WRITES_METRIC).increment();
      return base.invoke(target, arguments, supplier);
    };
  }

  static Handler unsupported(final Method method) {
    return new Unsupported(key(method));
  }

  static boolean isWrite(final Method method) {
    return method.isAnnotationPresent(SqlUpdate.class)
        || method.isAnnotationPresent(SqlBatch.class)
        || method.isAnnotationPresent(SqlCall.class)
        || method.getAnnotationsByType(ConnectionAwareSqlUpdate.class).length != 0
        || method.getAnnotationsByType(ConnectionAwareSqlBatch.class).length != 0
        || queryMutates(method);
  }

  private static boolean queryMutates(final Method method) {
    final SqlQuery query = method.getAnnotation(SqlQuery.class);
    return (query != null && !isRead(query.value()))
        || Arrays.stream(method.getAnnotationsByType(ConnectionAwareSqlQuery.class))
            .anyMatch(annotation -> !isRead(annotation.value()));
  }

  /**
   * A query reads when it is a SELECT or SHOW, or a WITH query none of whose statements changes
   * data: a CTE can hold an INSERT, UPDATE or DELETE, and EXPLAIN ANALYZE executes its statement.
   */
  static boolean isRead(final String sql) {
    final String statement = sql.stripLeading();
    if (statement.matches("(?is)^(SELECT|SHOW)\\b.*")) {
      return true;
    }
    return statement.matches("(?is)^WITH\\b.*")
        && !DATA_CHANGE.matcher(LOCKING_READ.matcher(statement).replaceAll("")).find();
  }

  static String key(final Method method) {
    return method.getDeclaringClass().getName() + "#" + method.getName();
  }

  /** Refuses an uncaptured write before it reaches the database. */
  static final class Unsupported implements Handler {
    private final String key;

    private Unsupported(final String key) {
      this.key = key;
    }

    String key() {
      return key;
    }

    @Override
    public Object invoke(
        final Object target, final Object[] arguments, final HandleSupplier handles) {
      throw new UnsupportedOperationException("Projection capture is missing for DAO write " + key);
    }
  }
}
