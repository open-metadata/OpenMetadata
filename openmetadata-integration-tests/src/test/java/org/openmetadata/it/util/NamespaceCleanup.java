package org.openmetadata.it.util;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.awaitility.pollinterval.IterativePollInterval;
import org.awaitility.pollinterval.PollInterval;
import org.openmetadata.it.util.TestNamespace.EntityRoot;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Recursively hard-deletes the root entities a test created (tracked via {@link
 * TestNamespace#trackRoot}). Deleting a root cascades its children (a databaseService takes its
 * databases/schemas/tables/columns with it), so only roots are tracked and deleted. Best-effort:
 * failures are logged, never thrown, so cleanup never fails a green test.
 *
 * <p>Normal runs delete roots synchronously so cleanup never spends extra HTTP polls or blocks on
 * a failed async job. Scale runs (opt-in via {@code -Djpw.cleanup.async=true} or raising {@code
 * -Djpw.cleanup.cascadeTimeoutMin} above the default) use asynchronous deletion for hierarchical
 * roots so a 100k-entity cascade cannot outlive the client's read timeout, then wait for each root
 * to return 404 before the next test seeds.
 */
public final class NamespaceCleanup {

  private static final Logger LOG = LoggerFactory.getLogger(NamespaceCleanup.class);

  // How long to wait for a recursive hard delete to finish cascading. Sized for the scale suite's
  // 100k-table service, whose cascade ran ~6 minutes on an unloaded cluster; small tests fall
  // through on the first poll, so a generous cap costs them nothing. Override with
  // -Djpw.cleanup.cascadeTimeoutMin.
  //
  // Default is 2 minutes, not 15: a cascade that fails (rather than runs long) never reaches 404,
  // so the cap is billed in full to a test that is already doomed to leak. Two runs measured
  // 2 x 15 idle minutes on one UIIT lane from a single unreachable-Airflow abort. Suites that
  // really do delete a 100k-table service raise it explicitly.
  // Scale runs delete 100k-entity services that would outlive the client's HTTP read timeout, so
  // they opt into /async/ + polling. Normal ITs delete tiny fixtures synchronously so cleanup never
  // issues polling GETs or blocks for 2 minutes waiting on a failed async delete job.
  private static final int DEFAULT_CASCADE_TIMEOUT_MIN = 2;
  private static final Duration CASCADE_TIMEOUT =
      Duration.ofMinutes(
          Integer.getInteger("jpw.cleanup.cascadeTimeoutMin", DEFAULT_CASCADE_TIMEOUT_MIN));
  private static final boolean USE_ASYNC_CLEANUP =
      Boolean.getBoolean("jpw.cleanup.async")
          || Integer.getInteger("jpw.cleanup.cascadeTimeoutMin", DEFAULT_CASCADE_TIMEOUT_MIN)
              > DEFAULT_CASCADE_TIMEOUT_MIN;

  // A normal test's cascade completes in tens of milliseconds, so poll fast at first and back off.
  // The interval must not be fixed: Awaitility derives the poll *delay* — the wait before the very
  // first check — from a FixedPollInterval unless one is set explicitly, so a flat 5s interval
  // billed every cleanup 5 idle seconds. That is 5265 cleanups x ~5s of pure sleep in one parallel
  // lane, which is what pushed the lane past its 65m budget. Backing off to MAX_CASCADE_POLL keeps
  // a 100k-table cascade from polling the cluster hundreds of times a minute for 15 minutes.
  private static final Duration INITIAL_CASCADE_POLL = Duration.ofMillis(100);
  // Package-private so NamespaceCleanupTest can pin the "not a fixed interval" invariant.
  static final Duration MAX_CASCADE_POLL = Duration.ofSeconds(5);
  static final PollInterval CASCADE_POLL =
      IterativePollInterval.iterative(NamespaceCleanup::nextCascadePoll, INITIAL_CASCADE_POLL);

  // OM entity type -> REST collection path. Every type a test tracks needs an entry: TestNamespace
  // refuses to track a type that is missing here, so nothing a test created is left behind.
  private static final Map<String, String> COLLECTION_PATHS =
      Map.ofEntries(
          Map.entry(Entity.APPLICATION, "apps"),
          Map.entry(Entity.APP_MARKET_PLACE_DEF, "apps/marketplace"),
          Map.entry(Entity.EVENT_SUBSCRIPTION, "events/subscriptions"),
          Map.entry(Entity.INGESTION_PIPELINE, "services/ingestionPipelines"),
          Map.entry(Entity.MLMODEL, "mlmodels"),
          Map.entry(Entity.ONTOLOGY, "ontologies"),
          Map.entry(Entity.TASK, "tasks"),
          Map.entry(Entity.TEST_CASE, "dataQuality/testCases"),
          Map.entry(Entity.WORKFLOW, "automations/workflows"),
          Map.entry(Entity.METADATA_SERVICE, "services/metadataServices"),
          Map.entry(Entity.SECURITY_SERVICE, "services/securityServices"),
          Map.entry(Entity.DATABASE_SERVICE, "services/databaseServices"),
          Map.entry(Entity.MESSAGING_SERVICE, "services/messagingServices"),
          Map.entry(Entity.DASHBOARD_SERVICE, "services/dashboardServices"),
          Map.entry(Entity.PIPELINE_SERVICE, "services/pipelineServices"),
          Map.entry(Entity.MLMODEL_SERVICE, "services/mlmodelServices"),
          Map.entry(Entity.MCP_SERVICE, "services/mcpServices"),
          Map.entry(Entity.LLM_SERVICE, "services/llmServices"),
          Map.entry(Entity.STORAGE_SERVICE, "services/storageServices"),
          Map.entry(Entity.SEARCH_SERVICE, "services/searchServices"),
          Map.entry(Entity.API_SERVICE, "services/apiServices"),
          Map.entry(Entity.DRIVE_SERVICE, "services/driveServices"),
          Map.entry(Entity.GLOSSARY, "glossaries"),
          Map.entry(Entity.WORKFLOW_DEFINITION, "governance/workflowDefinitions"),
          Map.entry(Entity.CLASSIFICATION, "classifications"),
          Map.entry(Entity.DOMAIN, "domains"),
          Map.entry(Entity.AI_SKILL, "aiSkills"),
          Map.entry(Entity.AI_APPLICATION, "aiApplications"),
          Map.entry(Entity.AI_GOVERNANCE_FRAMEWORK, "aiGovernanceFrameworks"),
          Map.entry(Entity.LLM_MODEL, "llmModels"),
          Map.entry(Entity.MCP_SERVER, "mcpServers"),
          Map.entry(Entity.PROMPT_TEMPLATE, "promptTemplates"),
          Map.entry(Entity.DATA_PRODUCT, "dataProducts"),
          Map.entry(Entity.TEAM, "teams"),
          Map.entry(Entity.USER, "users"),
          Map.entry(Entity.ROLE, "roles"),
          Map.entry(Entity.POLICY, "policies"),
          Map.entry(Entity.PERSONA, "personas"),
          Map.entry(Entity.PAGE, "contextCenter/pages"),
          Map.entry(Entity.CONTEXT_MEMORY, "contextCenter/memories"),
          Map.entry(Entity.CONTEXT_FILE, "contextCenter/drive/files"),
          Map.entry(Entity.ONTOLOGY_CHANGE_SET, "ontologyChangeSets"),
          Map.entry(Entity.METRIC, "metrics"),
          Map.entry(Entity.METRIC_GROUP, "metricGroups"),
          Map.entry(Entity.BOT, "bots"),
          Map.entry(Entity.TEST_SUITE, "dataQuality/testSuites"));

  // These leaf resources do not expose the /async/ deletion endpoint.
  private static final Set<String> DIRECT_DELETE_TYPES =
      Set.of(
          Entity.CONTEXT_MEMORY,
          Entity.AI_SKILL,
          Entity.AI_GOVERNANCE_FRAMEWORK,
          Entity.CONTEXT_FILE,
          Entity.ONTOLOGY_CHANGE_SET,
          Entity.METRIC_GROUP,
          Entity.ONTOLOGY,
          Entity.TASK);

  // ContextFileResource#delete(..., hardDelete=true) always delegates to deleteByIdAsync (202),
  // even on DELETE /{id}, so callers must await 404 even in synchronous cleanup mode.
  private static final Set<String> ALWAYS_ASYNC_DELETE_TYPES = Set.of(Entity.CONTEXT_FILE);

  private NamespaceCleanup() {}

  /**
   * Fails when a test tracks a type cleanup has no delete route for. Skipping it would leave the
   * entity on the shared server for the rest of the run, where other tests see it.
   */
  static void requireDeletable(final String entityType) {
    if (!COLLECTION_PATHS.containsKey(entityType)) {
      throw new IllegalArgumentException(
          "NamespaceCleanup has no delete route for entity type '"
              + entityType
              + "': add its collection path to COLLECTION_PATHS");
    }
  }

  public static void deleteRoots(final List<EntityRoot> roots) {
    if (!roots.isEmpty()) {
      deleteNonEmptyRoots(roots, SdkClients.adminClient().getHttpClient(), USE_ASYNC_CLEANUP);
    }
  }

  static void deleteNonEmptyRoots(
      final List<EntityRoot> roots, final HttpClient http, final boolean useAsync) {
    final List<PendingAsyncDelete> pendingAsync = new ArrayList<>();
    int deleted = 0;
    for (final EntityRoot root : roots) {
      if (deleteRoot(root, http, useAsync, pendingAsync)) {
        deleted++;
      }
    }
    for (final PendingAsyncDelete pending : pendingAsync) {
      if (awaitGone(http, pending.collection(), pending.root())) {
        deleted++;
      }
    }
    LOG.info("Namespace cleanup deleted {}/{} root entities", deleted, roots.size());
  }

  private static boolean deleteRoot(
      final EntityRoot root,
      final HttpClient http,
      final boolean useAsync,
      final List<PendingAsyncDelete> pendingAsync) {
    final String collection = COLLECTION_PATHS.get(root.entityType());
    boolean deletedImmediately = false;
    if (collection == null) {
      LOG.warn("No cleanup collection mapping for entity type '{}' — skipping", root.entityType());
    } else {
      final boolean asyncRoute = useAsync && !DIRECT_DELETE_TYPES.contains(root.entityType());
      final boolean awaitsAsync =
          asyncRoute || ALWAYS_ASYNC_DELETE_TYPES.contains(root.entityType());
      final String path = deletePath(collection, root.id(), asyncRoute);
      try {
        http.execute(HttpMethod.DELETE, path, null, Object.class);
        if (awaitsAsync) {
          pendingAsync.add(new PendingAsyncDelete(collection, root));
        } else {
          deletedImmediately = true;
        }
      } catch (final RuntimeException e) {
        LOG.warn(
            "Cleanup delete failed for {} {}: {}", root.entityType(), root.id(), e.getMessage());
      }
    }
    return deletedImmediately;
  }

  private static String deletePath(final String collection, final UUID id, final boolean async) {
    final String deletionPath = async ? "/async/" : "/";
    return "/v1/" + collection + deletionPath + id + "?hardDelete=true&recursive=true";
  }

  private record PendingAsyncDelete(String collection, EntityRoot root) {}

  /**
   * Blocks until the root is actually gone. The next test in the JVM seeds into this same cluster,
   * so returning while a recursive hard delete is still cascading just hands the cost to that
   * test's seed phase — at 100k tables that showed up as a seed going from ~31 minutes to 95-314,
   * and then as ServiceDeleteSearchCleanupScaleIT missing its own 5-minute search-cleanup budget.
   *
   * <p>Best-effort, like the delete itself: a cascade still running at the cap is logged, not
   * thrown, so cleanup never fails an otherwise green test.
   */
  private static boolean awaitGone(
      final HttpClient http, final String collection, final EntityRoot root) {
    final String path = "/v1/" + collection + "/" + root.id() + "?include=all";
    boolean gone = true;
    try {
      Awaitility.await("cleanup cascade for " + root.entityType() + " " + root.id())
          .atMost(CASCADE_TIMEOUT)
          .pollDelay(Duration.ZERO)
          .pollInterval(CASCADE_POLL)
          .until(() -> isGone(http, path));
    } catch (final ConditionTimeoutException stillRunning) {
      LOG.warn(
          "Cleanup cascade for {} {} still running after {} — the next test seeds on top of it",
          root.entityType(),
          root.id(),
          CASCADE_TIMEOUT);
      gone = false;
    }
    return gone;
  }

  /** Doubles the poll interval up to {@link #MAX_CASCADE_POLL} so a long cascade is not hammered. */
  private static Duration nextCascadePoll(final Duration previous) {
    final Duration doubled = previous.multipliedBy(2);
    return doubled.compareTo(MAX_CASCADE_POLL) > 0 ? MAX_CASCADE_POLL : doubled;
  }

  /**
   * A 404 is the only answer that proves the root is gone. A 5xx thrown mid-cascade, or a transient
   * auth blip, must read as "keep polling" — treating any failure as success would hand the next
   * test the very cluster state this wait exists to prevent.
   */
  private static boolean isGone(final HttpClient http, final String path) {
    boolean gone = false;
    try {
      http.execute(HttpMethod.GET, path, null, Object.class);
    } catch (final OpenMetadataException e) {
      gone = e.getStatusCode() == 404;
    }
    return gone;
  }
}
