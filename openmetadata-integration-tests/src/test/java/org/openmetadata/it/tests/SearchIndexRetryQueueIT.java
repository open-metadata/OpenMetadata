package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.TeamHierarchyTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchIndexRetryWorker;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.LineageUtil;

/**
 * Runs alone ({@link TestLane#SERIAL}): it owns the server's global search retry queue and the
 * application worker lifecycle, which no test can scope to its own data.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class SearchIndexRetryQueueIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String LIVE_INDEXING_QUEUE_PATH =
      "/v1/apps/name/SearchIndexingApplication/live-indexing-queue";

  private static CollectionDAO collectionDAO;
  private static SearchIndexRetryQueueDAO retryQueueDAO;
  private static SearchRepository searchRepository;
  private static SearchIndexRetryWorker applicationRetryWorker;

  @BeforeAll
  static void setupAll() throws Exception {
    SdkClients.adminClient();
    collectionDAO = Entity.getCollectionDAO();
    retryQueueDAO = collectionDAO.searchIndexRetryQueueDAO();
    searchRepository = Entity.getSearchRepository();
    applicationRetryWorker = pauseApplicationRetryWorker();
  }

  @AfterAll
  static void resumeApplicationRetryWorker() {
    if (applicationRetryWorker != null) {
      applicationRetryWorker.start();
      applicationRetryWorker = null;
    }
  }

  /**
   * Pauses the always-on {@link SearchIndexRetryWorker} the application registers at startup and
   * returns it, so {@link #resumeApplicationRetryWorker()} can put it back.
   *
   * <p>That worker runs four threads that poll the shared {@code search_index_retry_queue} table
   * every five seconds and claim <i>every</i> row sitting in PENDING, PENDING_RETRY_1 or
   * PENDING_RETRY_2 — flipping it to IN_PROGRESS, then deleting it once processed. The tests below
   * write rows in exactly those statuses and read them straight back, so the worker takes them in
   * the window between the write and the read and the read finds nothing:
   * {@code java.util.NoSuchElementException: No value present}.
   *
   * <p>Nothing here needs it running: the worker tests construct and start their own worker, and
   * the DAO-level tests want no worker at all. Pausing it for the duration of the class is what
   * makes them deterministic instead of timing-dependent.
   */
  private static SearchIndexRetryWorker pauseApplicationRetryWorker() {
    SearchIndexRetryWorker worker =
        TestSuiteBootstrap.findManagedObject(SearchIndexRetryWorker.class)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "The application registered no SearchIndexRetryWorker. These tests pause "
                            + "it to keep their assertions deterministic; without it they race the "
                            + "worker for rows in the shared retry queue."));
    worker.stop();
    return worker;
  }

  @BeforeEach
  void cleanQueue() {
    retryQueueDAO.deleteByStatuses(
        List.of(
            SearchIndexRetryQueue.STATUS_PENDING,
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
            SearchIndexRetryQueue.STATUS_IN_PROGRESS,
            SearchIndexRetryQueueDAO.STATUS_IN_PROGRESS_REQUEUED,
            SearchIndexRetryQueue.STATUS_COMPLETED,
            SearchIndexRetryQueue.STATUS_FAILED));
  }

  // ---------------------------------------------------------------------------
  // Live Indexing tab endpoint
  // ---------------------------------------------------------------------------

  /** The Search Indexing app's Live Indexing tab lists the queue through this endpoint. */
  @Test
  void testLiveIndexingQueueListsQueuedRecords(TestNamespace ns) throws Exception {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".failed_table";
    // FAILED: a status the retry worker never claims, so the row stays put.
    retryQueueDAO.upsert(
        entityId,
        entityFqn,
        "Bulk request timeout after 60s",
        SearchIndexRetryQueue.STATUS_FAILED,
        "table");

    try {
      JsonNode page =
          MAPPER.readTree(
              SdkClients.adminClient()
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      LIVE_INDEXING_QUEUE_PATH + "?limit=1000&offset=0",
                      null,
                      RequestOptions.builder().build()));

      JsonNode listed = null;
      for (JsonNode record : page.path("data")) {
        if (entityId.equals(record.path("entityId").asText())) {
          listed = record;
        }
      }
      assertNotNull(listed, "the queued record should be listed: " + page);
      assertEquals(entityFqn, listed.path("entityFqn").asText());
      assertEquals(SearchIndexRetryQueue.STATUS_FAILED, listed.path("status").asText());
      assertEquals("table", listed.path("entityType").asText());
      assertEquals("Bulk request timeout after 60s", listed.path("failureReason").asText());
      assertTrue(page.path("paging").path("total").asInt() >= 1);
    } finally {
      retryQueueDAO.deleteByEntity(entityId, entityFqn);
    }
  }

  @Test
  void testLiveIndexingQueueIsOnlyForSearchIndexing() {
    Exception error =
        assertThrows(
            Exception.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/apps/name/DataInsightsApplication/live-indexing-queue",
                        null,
                        RequestOptions.builder().build()));
    assertTrue(
        error.getMessage().contains("only available for SearchIndexingApplication"),
        "another app's queue should be rejected, got: " + error.getMessage());
  }

  // ---------------------------------------------------------------------------
  // DAO-level tests
  // ---------------------------------------------------------------------------

  @Test
  void testUpsertAndFindByStatus(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".testEntity";

    retryQueueDAO.upsert(
        entityId,
        entityFqn,
        "test failure reason",
        SearchIndexRetryQueue.STATUS_COMPLETED,
        "table");

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_COMPLETED, 1000);
    assertTrue(records.stream().anyMatch(r -> r.getEntityId().equals(entityId)));

    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(entityFqn, record.getEntityFqn());
    assertEquals("test failure reason", record.getFailureReason());
    assertEquals(SearchIndexRetryQueue.STATUS_COMPLETED, record.getStatus());
    assertEquals("table", record.getEntityType());
    assertEquals(0, record.getRetryCount());
    assertNull(record.getClaimedAt());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testPendingRecordIsStableWithoutAWorker(TestNamespace ns) {
    final String entityId = UUID.randomUUID().toString();
    final String entityFqn = ns.prefix("unclaimed");
    retryQueueDAO.upsert(
        entityId, entityFqn, "pending", SearchIndexRetryQueue.STATUS_PENDING, "table");
    try {
      Awaitility.await("DAO tests own the retry queue until they start a worker")
          .during(Duration.ofSeconds(6))
          .atMost(Duration.ofSeconds(8))
          .untilAsserted(
              () ->
                  assertTrue(
                      retryQueueDAO
                          .findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000)
                          .stream()
                          .anyMatch(record -> record.getEntityId().equals(entityId))));
    } finally {
      retryQueueDAO.deleteByEntity(entityId, entityFqn);
    }
  }

  @Test
  void testUpsertWithEntityType(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "dashboard");

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals("dashboard", record.getEntityType());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testUpsertOverwritesOnConflict(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(entityId, entityFqn, "first", SearchIndexRetryQueue.STATUS_COMPLETED, "");
    retryQueueDAO.upsert(
        entityId, entityFqn, "second", SearchIndexRetryQueue.STATUS_COMPLETED, "table");

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_COMPLETED, 1000);
    long count = records.stream().filter(r -> r.getEntityId().equals(entityId)).count();
    assertEquals(1, count);

    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals("second", record.getFailureReason());
    assertEquals("table", record.getEntityType());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testPlainUpsertPreservesExistingPropagationContext(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";
    String propagationContext =
        "\n" + SearchIndexRetryQueueDAO.PROPAGATION_CONTEXT_TOKEN + "eyJwcmV2aW91c1ZlcnNpb24iOjF9";

    retryQueueDAO.upsert(
        entityId,
        entityFqn,
        "propagation failure" + propagationContext,
        SearchIndexRetryQueue.STATUS_COMPLETED,
        "table");
    retryQueueDAO.upsert(
        entityId,
        entityFqn,
        "new indexing failure",
        SearchIndexRetryQueue.STATUS_COMPLETED,
        "table");

    SearchIndexRetryRecord record =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_COMPLETED, 1000).stream()
            .filter(r -> r.getEntityId().equals(entityId))
            .findFirst()
            .orElseThrow();
    assertEquals("new indexing failure" + propagationContext, record.getFailureReason());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testFindByStatuses(TestNamespace ns) {
    String id1 = UUID.randomUUID().toString();
    String id2 = UUID.randomUUID().toString();
    String id3 = UUID.randomUUID().toString();
    String fqn1 = ns.prefix("rq") + ".a";
    String fqn2 = ns.prefix("rq") + ".b";
    String fqn3 = ns.prefix("rq") + ".c";

    // Use statuses that the background SearchIndexRetryWorker does not claim
    // (COMPLETED, FAILED, IN_PROGRESS) to avoid race conditions where a worker thread
    // changes a PENDING record to IN_PROGRESS between insert and assertion.
    retryQueueDAO.upsert(id1, fqn1, "f", SearchIndexRetryQueue.STATUS_COMPLETED, "");
    retryQueueDAO.upsert(id2, fqn2, "f", SearchIndexRetryQueue.STATUS_FAILED, "");
    retryQueueDAO.upsert(id3, fqn3, "f", SearchIndexRetryQueue.STATUS_IN_PROGRESS, "");

    List<SearchIndexRetryRecord> matchedRecords =
        retryQueueDAO.findByStatuses(
            List.of(SearchIndexRetryQueue.STATUS_COMPLETED, SearchIndexRetryQueue.STATUS_FAILED),
            1000);
    assertTrue(matchedRecords.stream().anyMatch(r -> r.getEntityId().equals(id1)));
    assertTrue(matchedRecords.stream().anyMatch(r -> r.getEntityId().equals(id2)));
    assertFalse(matchedRecords.stream().anyMatch(r -> r.getEntityId().equals(id3)));
  }

  @Test
  void testCountByStatus(TestNamespace ns) {
    String id1 = UUID.randomUUID().toString();
    String id2 = UUID.randomUUID().toString();

    retryQueueDAO.upsert(id1, ns.prefix("rq") + ".a", "f", SearchIndexRetryQueue.STATUS_FAILED, "");
    retryQueueDAO.upsert(id2, ns.prefix("rq") + ".b", "f", SearchIndexRetryQueue.STATUS_FAILED, "");

    int count = retryQueueDAO.countByStatus(SearchIndexRetryQueue.STATUS_FAILED);
    assertTrue(count >= 2);
  }

  @Test
  void testDeleteByEntity(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "");
    int deleted = retryQueueDAO.deleteByEntity(entityId, entityFqn);
    assertEquals(1, deleted);

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    assertFalse(records.stream().anyMatch(r -> r.getEntityId().equals(entityId)));
  }

  @Test
  void testDeleteByStatuses(TestNamespace ns) {
    String id1 = UUID.randomUUID().toString();
    String id2 = UUID.randomUUID().toString();
    String fqn1 = ns.prefix("rq") + ".a";
    String fqn2 = ns.prefix("rq") + ".b";

    retryQueueDAO.upsert(id1, fqn1, "f", SearchIndexRetryQueue.STATUS_PENDING, "");
    retryQueueDAO.upsert(id2, fqn2, "f", SearchIndexRetryQueue.STATUS_FAILED, "");

    int deleted = retryQueueDAO.deleteByStatuses(List.of(SearchIndexRetryQueue.STATUS_FAILED));
    assertTrue(deleted >= 1);

    List<SearchIndexRetryRecord> remaining =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    assertTrue(remaining.stream().anyMatch(r -> r.getEntityId().equals(id1)));
  }

  // ---------------------------------------------------------------------------
  // Claim and claimedAt tests
  // ---------------------------------------------------------------------------

  @Test
  void testClaimRecordSetsClaimedAt(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "table");

    String claimToken = UUID.randomUUID().toString();
    int claimed =
        retryQueueDAO.claimRecord(
            entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, claimToken);
    assertEquals(1, claimed);

    List<SearchIndexRetryRecord> inProgress =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 1000);
    SearchIndexRetryRecord record =
        inProgress.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(SearchIndexRetryQueue.STATUS_IN_PROGRESS, record.getStatus());
    assertNotNull(record.getClaimedAt());
    assertEquals(claimToken, record.getClaimToken());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testClaimRecordFailsIfStatusChanged(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_COMPLETED, "");

    int first =
        retryQueueDAO.claimRecord(
            entityId,
            entityFqn,
            SearchIndexRetryQueue.STATUS_COMPLETED,
            UUID.randomUUID().toString());
    assertEquals(1, first);

    int second =
        retryQueueDAO.claimRecord(
            entityId,
            entityFqn,
            SearchIndexRetryQueue.STATUS_COMPLETED,
            UUID.randomUUID().toString());
    assertEquals(0, second);

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testClaimPendingBatch(TestNamespace ns) {
    for (int i = 0; i < 5; i++) {
      retryQueueDAO.upsert(
          UUID.randomUUID().toString(),
          ns.prefix("rq") + ".entity" + i,
          "failure",
          SearchIndexRetryQueue.STATUS_PENDING,
          "");
    }

    List<SearchIndexRetryRecord> claimed = retryQueueDAO.claimPending(3);
    assertEquals(3, claimed.size());

    for (SearchIndexRetryRecord record : claimed) {
      List<SearchIndexRetryRecord> inProgress =
          retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 100);
      assertTrue(inProgress.stream().anyMatch(r -> r.getEntityId().equals(record.getEntityId())));
    }
  }

  @Test
  void testClaimPendingIncludesRetryStatuses(TestNamespace ns) {
    String id1 = UUID.randomUUID().toString();
    String id2 = UUID.randomUUID().toString();
    String id3 = UUID.randomUUID().toString();
    String fqn1 = ns.prefix("rq") + ".a";
    String fqn2 = ns.prefix("rq") + ".b";
    String fqn3 = ns.prefix("rq") + ".c";

    retryQueueDAO.upsert(id1, fqn1, "f", SearchIndexRetryQueue.STATUS_PENDING, "");
    retryQueueDAO.upsert(id2, fqn2, "f", SearchIndexRetryQueue.STATUS_PENDING_RETRY_1, "");
    retryQueueDAO.upsert(id3, fqn3, "f", SearchIndexRetryQueue.STATUS_PENDING_RETRY_2, "");

    Set<String> ourIds = Set.of(id1, id2, id3);

    Awaitility.await()
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(200))
        .untilAsserted(
            () -> {
              retryQueueDAO.claimPending(50);
              // IDs still visible in the queue with proof of claiming
              Set<String> claimed = new HashSet<>();
              // IDs still present in any status (not yet deleted or fully processed)
              Set<String> stillPresent = new HashSet<>();
              for (String status :
                  List.of(
                      SearchIndexRetryQueue.STATUS_PENDING,
                      SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                      SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                      SearchIndexRetryQueue.STATUS_IN_PROGRESS,
                      SearchIndexRetryQueue.STATUS_FAILED)) {
                retryQueueDAO.findByStatus(status, 5000).stream()
                    .filter(r -> ourIds.contains(r.getEntityId()))
                    .forEach(
                        r -> {
                          stillPresent.add(r.getEntityId());
                          if (r.getClaimedAt() != null || r.getRetryCount() > 0) {
                            claimed.add(r.getEntityId());
                          }
                        });
              }
              // A record absent from all statuses was deleted by the worker after a successful
              // claim — deleteByEntity is only reached after claimPending accepted the record,
              // so absence is also proof that claimPending's SQL filter worked.
              for (String id : ourIds) {
                if (!stillPresent.contains(id)) {
                  claimed.add(id);
                }
              }
              assertTrue(claimed.contains(id1), "id1 (PENDING) was never claimed");
              assertTrue(claimed.contains(id2), "id2 (PENDING_RETRY_1) was never claimed");
              assertTrue(claimed.contains(id3), "id3 (PENDING_RETRY_2) was never claimed");
            });
  }

  // ---------------------------------------------------------------------------
  // Stale IN_PROGRESS recovery tests
  // ---------------------------------------------------------------------------

  @Test
  void testRecoverStaleInProgress(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "table");
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, UUID.randomUUID().toString());

    List<SearchIndexRetryRecord> inProgress =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 1000);
    SearchIndexRetryRecord claimedRecord =
        inProgress.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertNotNull(claimedRecord.getClaimedAt());

    // Build the cutoff from the database-generated claim time to avoid host/DB clock skew.
    Timestamp futureCutoff = new Timestamp(claimedRecord.getClaimedAt().getTime() + 1_000);
    int recovered = retryQueueDAO.recoverStaleInProgress(futureCutoff);
    assertTrue(recovered >= 1);

    List<SearchIndexRetryRecord> pending =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        pending.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(SearchIndexRetryQueue.STATUS_PENDING, record.getStatus());
    assertNull(record.getClaimedAt());
    assertNull(record.getClaimToken());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testRecoverStaleDoesNotAffectRecentClaims(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "");
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, UUID.randomUUID().toString());

    List<SearchIndexRetryRecord> inProgress =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 1000);
    SearchIndexRetryRecord claimedRecord =
        inProgress.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertNotNull(claimedRecord.getClaimedAt());

    // Build the cutoff from the database-generated claim time to avoid host/DB clock skew.
    Timestamp pastCutoff = new Timestamp(claimedRecord.getClaimedAt().getTime() - 1_000);
    int recovered = retryQueueDAO.recoverStaleInProgress(pastCutoff);
    assertEquals(0, recovered);

    List<SearchIndexRetryRecord> updatedInProgress =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 100);
    assertTrue(updatedInProgress.stream().anyMatch(r -> r.getEntityId().equals(entityId)));
  }

  /**
   * Renewing a claim moves its claim time on, so the stale recovery leaves a claim that waits for
   * a queued reconcile, and only the claims named are renewed.
   */
  @Test
  void testRenewClaimKeepsOnlyTheNamedClaimFromGoingStale(TestNamespace ns) {
    final String entityFqn = ns.prefix("rq") + ".entity";
    final String held = UUID.randomUUID().toString();
    final String other = UUID.randomUUID().toString();
    final String heldToken = UUID.randomUUID().toString();
    for (final String entityId : List.of(held, other)) {
      retryQueueDAO.upsert(
          entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "table");
      retryQueueDAO.claimRecord(
          entityId,
          entityFqn,
          SearchIndexRetryQueue.STATUS_PENDING,
          held.equals(entityId) ? heldToken : UUID.randomUUID().toString());
    }

    // The claim time has the column's precision, so renew until it has moved past the other's.
    Awaitility.await("the renewed claim time moves past the other claim's")
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(200))
        .untilAsserted(
            () -> {
              assertEquals(1, retryQueueDAO.renewClaim(held, entityFqn, heldToken));
              assertTrue(claimedAt(held).after(claimedAt(other)));
            });
    retryQueueDAO.recoverStaleInProgress(claimedAt(held));

    assertEquals(SearchIndexRetryQueue.STATUS_IN_PROGRESS, statusOf(held));
    assertEquals(SearchIndexRetryQueue.STATUS_PENDING, statusOf(other));
    retryQueueDAO.deleteByEntity(held, entityFqn);
    retryQueueDAO.deleteByEntity(other, entityFqn);
  }

  @Test
  void testClaimReadsPayloadWrittenAfterCandidateSelection(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    SearchIndexRetryQueue.enqueueWithPropagation(parent, addedFields(Entity.FIELD_TAGS), "first");
    final SearchIndexRetryRecord candidate = recordOf(parent.getId().toString());
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_OWNERS), "second");

    final SearchIndexRetryRecord claimed = retryQueueDAO.claimCandidate(candidate);

    assertEquals(SearchIndexRetryQueue.STATUS_IN_PROGRESS, claimed.getStatus());
    assertEquals(Set.of(Entity.FIELD_TAGS, Entity.FIELD_OWNERS), queuedFields(claimed));
  }

  @Test
  void testEnqueueKeepsClaimUntilActiveReplayFinishes(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    final String id = parent.getId().toString();
    final String fqn = parent.getFullyQualifiedName();
    SearchIndexRetryQueue.enqueueWithPropagation(parent, addedFields(Entity.FIELD_TAGS), "first");
    final SearchIndexRetryRecord claimed = retryQueueDAO.claimCandidate(recordOf(id));

    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_OWNERS), "second");

    assertEquals(Set.of(Entity.FIELD_TAGS), queuedFields(claimed));
    assertEquals(claimed.getClaimToken(), retryQueueDAO.findByEntity(id, fqn).getClaimToken());
    assertTrue(retryQueueDAO.claimPending(1).isEmpty());
    assertEquals(1, retryQueueDAO.renewClaim(id, fqn, claimed.getClaimToken()));
    assertEquals(0, retryQueueDAO.deleteClaimed(id, fqn, claimed.getClaimToken()));
    assertEquals(
        0,
        retryQueueDAO.updateFailureAndRetryCount(
            id, fqn, "old failure", SearchIndexRetryQueue.STATUS_FAILED, claimed.getClaimToken()));
    assertEquals(1, retryQueueDAO.releaseRequeuedClaim(id, fqn, claimed.getClaimToken()));
    final SearchIndexRetryRecord next = retryQueueDAO.claimPending(1).getFirst();
    assertEquals(Set.of(Entity.FIELD_TAGS, Entity.FIELD_OWNERS), queuedFields(next));
    assertEquals(0, next.getRetryCount());
  }

  @Test
  void testStaleRequeuedClaimBecomesPendingWithJoinedFields(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    final String id = parent.getId().toString();
    SearchIndexRetryQueue.enqueueWithPropagation(parent, addedFields(Entity.FIELD_TAGS), "first");
    final SearchIndexRetryRecord claimed = retryQueueDAO.claimCandidate(recordOf(id));
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_DOMAINS), "second");

    assertEquals(
        1,
        retryQueueDAO.recoverStaleInProgress(
            new Timestamp(claimed.getClaimedAt().getTime() + 1_000)));

    final SearchIndexRetryRecord pending = recordOf(id);
    assertEquals(SearchIndexRetryQueue.STATUS_PENDING, pending.getStatus());
    assertNull(pending.getClaimToken());
    assertEquals(Set.of(Entity.FIELD_TAGS, Entity.FIELD_DOMAINS), queuedFields(pending));
  }

  @Test
  void testReleaseClaimPreservesCountAndJoinedContext(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    final String id = parent.getId().toString();
    final String fqn = parent.getFullyQualifiedName();
    SearchIndexRetryQueue.enqueueWithPropagation(parent, addedFields(Entity.FIELD_TAGS), "first");
    final SearchIndexRetryRecord first = retryQueueDAO.claimCandidate(recordOf(id));
    assertEquals(
        1,
        retryQueueDAO.updateFailureAndRetryCount(
            id,
            fqn,
            first.getFailureReason(),
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
            first.getClaimToken()));
    final SearchIndexRetryRecord retry =
        retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
    assertEquals(0, releaseClaim(id, fqn, first.getClaimToken()));
    assertEquals(1, releaseClaim(id, fqn, retry.getClaimToken()));
    assertEquals(1, retryQueueDAO.findByEntity(id, fqn).getRetryCount());
    final SearchIndexRetryRecord next =
        retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_DOMAINS), "second");
    assertEquals(1, releaseClaim(id, fqn, next.getClaimToken()));
    final SearchIndexRetryRecord pending = retryQueueDAO.findByEntity(id, fqn);
    assertEquals(SearchIndexRetryQueue.STATUS_PENDING_RETRY_2, pending.getStatus());
    assertNull(pending.getClaimToken());
    assertEquals(Set.of(Entity.FIELD_TAGS, Entity.FIELD_DOMAINS), queuedFields(pending));
  }

  private int releaseClaim(final String id, final String fqn, final String claimToken) {
    return retryQueueDAO.releaseClaim(
        id, fqn, SearchIndexRetryQueue.STATUS_PENDING_RETRY_2, claimToken);
  }

  @Test
  void testLateChunkFailureRetainsAttemptCountAndBackoff(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    final String id = parent.getId().toString();
    final String fqn = parent.getFullyQualifiedName();
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_DOMAINS), "first");
    for (final String status :
        List.of(
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
            SearchIndexRetryQueue.STATUS_FAILED)) {
      final SearchIndexRetryRecord claimed =
          retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
      if (SearchIndexRetryQueue.STATUS_PENDING_RETRY_2.equals(status)) {
        assertEquals(1, releaseClaim(id, fqn, claimed.getClaimToken()));
      } else {
        assertEquals(1, retryQueueDAO.deleteClaimed(id, fqn, claimed.getClaimToken()));
      }
      assertEquals(
          status,
          retryQueueDAO.enqueueRetry(claimed, status, ignored -> claimed.getFailureReason()));
      final SearchIndexRetryRecord queued = retryQueueDAO.findByEntity(id, fqn);
      assertEquals(claimed.getRetryCount() + 1, queued.getRetryCount());
      assertEquals(status, queued.getStatus());
      assertNotNull(queued.getClaimedAt());
      assertNull(queued.getClaimToken());
      assertEquals(Set.of(Entity.FIELD_DOMAINS), queuedFields(queued));
      assertTrue(
          retryQueueDAO.findRetryCandidates(10, 20, 1000).stream()
              .noneMatch(candidate -> id.equals(candidate.getEntityId())));
    }
  }

  @Test
  void testLateDeferredRefreshRetainsAttemptCountAndBackoff(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    final String id = parent.getId().toString();
    final String fqn = parent.getFullyQualifiedName();
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_DOMAINS), "first");
    for (final String status :
        List.of(
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_2)) {
      final SearchIndexRetryRecord claimed =
          retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
      assertEquals(1, retryQueueDAO.deleteClaimed(id, fqn, claimed.getClaimToken()));
      retryQueueDAO.enqueueDeferred(claimed, status, ignored -> claimed.getFailureReason());
      final SearchIndexRetryRecord queued = retryQueueDAO.findByEntity(id, fqn);
      assertEquals(claimed.getRetryCount(), queued.getRetryCount());
      assertEquals(status, queued.getStatus());
      assertNotNull(queued.getClaimedAt());
      assertNull(queued.getClaimToken());
      assertTrue(
          retryQueueDAO.findRetryCandidates(10, 20, 1000).stream()
              .noneMatch(candidate -> id.equals(candidate.getEntityId())));
      final String nextStatus =
          switch (claimed.getRetryCount()) {
            case 0 -> SearchIndexRetryQueue.STATUS_PENDING_RETRY_1;
            case 1 -> SearchIndexRetryQueue.STATUS_PENDING_RETRY_2;
            default -> SearchIndexRetryQueue.STATUS_FAILED;
          };
      assertEquals(
          nextStatus,
          retryQueueDAO.enqueueRetry(claimed, nextStatus, ignored -> claimed.getFailureReason()));
      assertEquals(
          claimed.getRetryCount() + 1, retryQueueDAO.findByEntity(id, fqn).getRetryCount());
    }
  }

  @Test
  void testLateChunkFailureDoesNotExhaustAFreshWaitingChange(TestNamespace ns) {
    final EntityReference parent = retryParent(ns);
    final String id = parent.getId().toString();
    final String fqn = parent.getFullyQualifiedName();
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_DOMAINS), "first");
    for (final String retryStatus :
        List.of(
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
            SearchIndexRetryQueue.STATUS_PENDING_RETRY_2)) {
      final SearchIndexRetryRecord attempt =
          retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
      assertEquals(
          1,
          retryQueueDAO.updateFailureAndRetryCount(
              id, fqn, attempt.getFailureReason(), retryStatus, attempt.getClaimToken()));
    }
    final SearchIndexRetryRecord initial =
        retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
    assertEquals(2, initial.getRetryCount());
    assertEquals(1, retryQueueDAO.deleteClaimed(id, fqn, initial.getClaimToken()));
    SearchIndexRetryQueue.enqueueWithPropagation(parent, addedFields(Entity.FIELD_TAGS), "fresh");
    final SearchIndexRetryRecord fresh =
        retryQueueDAO.claimCandidate(retryQueueDAO.findByEntity(id, fqn));
    assertEquals(
        SearchIndexRetryQueueDAO.STATUS_IN_PROGRESS_REQUEUED,
        retryQueueDAO.enqueueRetry(
            initial,
            SearchIndexRetryQueue.STATUS_FAILED,
            SearchIndexRetryRecord::getFailureReason));
    final SearchIndexRetryRecord staged = retryQueueDAO.findByEntity(id, fqn);
    assertEquals(SearchIndexRetryQueueDAO.STATUS_IN_PROGRESS_REQUEUED, staged.getStatus());
    assertEquals(fresh.getClaimToken(), staged.getClaimToken());
    assertEquals(0, staged.getRetryCount());
    assertEquals(Set.of(Entity.FIELD_TAGS), queuedFields(staged));
  }

  @Test
  void testConcurrentFirstEnqueuesKeepBothFieldSets(TestNamespace ns) throws Exception {
    final EntityReference parent = retryParent(ns);
    final var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      final var tags =
          executor.submit(
              () -> {
                start.await();
                SearchIndexRetryQueue.enqueueWithPropagation(
                    parent, addedFields(Entity.FIELD_TAGS), "tags");
                return null;
              });
      final var domains =
          executor.submit(
              () -> {
                start.await();
                SearchIndexRetryQueue.enqueueWithPropagation(
                    parent, addedFields(Entity.FIELD_DOMAINS), "domains");
                return null;
              });
      start.countDown();
      tags.get();
      domains.get();
    }

    assertEquals(
        Set.of(Entity.FIELD_TAGS, Entity.FIELD_DOMAINS),
        queuedFields(recordOf(parent.getId().toString())));
  }

  private static EntityReference retryParent(TestNamespace ns) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.DATABASE)
        .withFullyQualifiedName(ns.prefix("rq") + ".db");
  }

  private static Set<String> queuedFields(SearchIndexRetryRecord record) {
    return propagationContextOf(record).getFieldsAdded().stream()
        .map(FieldChange::getName)
        .collect(Collectors.toSet());
  }

  /**
   * A parent keeps one row. A change queued for it while an earlier one waits there joins that
   * change instead of replacing it, so an owners-only requeue cannot drop a waiting tag repair.
   */
  @Test
  void testANarrowerChangeQueuedOverAWaitingRowKeepsItsOtherFields(TestNamespace ns) {
    final EntityReference parent =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.DATABASE)
            .withFullyQualifiedName(ns.prefix("rq") + ".db");
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent,
        addedFields(Entity.FIELD_TAGS, Entity.FIELD_OWNERS),
        "updateChildrenInBackground: incomplete");
    SearchIndexRetryQueue.enqueueWithPropagation(
        parent, addedFields(Entity.FIELD_OWNERS), "reconcileInheritedReferences: failed");

    final SearchIndexRetryRecord record =
        retryQueueDAO.findByEntity(parent.getId().toString(), parent.getFullyQualifiedName());
    assertEquals(
        "reconcileInheritedReferences: failed",
        SearchIndexRetryQueue.visibleFailureReason(record.getFailureReason()));
    assertEquals(
        Set.of(Entity.FIELD_TAGS, Entity.FIELD_OWNERS),
        propagationContextOf(record).getFieldsAdded().stream()
            .map(FieldChange::getName)
            .collect(Collectors.toSet()));
    retryQueueDAO.deleteByEntity(parent.getId().toString(), parent.getFullyQualifiedName());
  }

  private static ChangeDescription addedFields(final String... names) {
    return new ChangeDescription()
        .withPreviousVersion(0.1)
        .withFieldsAdded(
            Arrays.stream(names).map(name -> new FieldChange().withName(name)).toList())
        .withFieldsUpdated(List.of())
        .withFieldsDeleted(List.of());
  }

  private static ChangeDescription propagationContextOf(final SearchIndexRetryRecord record) {
    final String reason = record.getFailureReason();
    final String token = SearchIndexRetryQueueDAO.PROPAGATION_CONTEXT_TOKEN;
    final String encoded = reason.substring(reason.lastIndexOf(token) + token.length());
    return JsonUtils.readValue(
        new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8),
        ChangeDescription.class);
  }

  private Timestamp claimedAt(final String entityId) {
    return recordOf(entityId).getClaimedAt();
  }

  private String statusOf(final String entityId) {
    return recordOf(entityId).getStatus();
  }

  private SearchIndexRetryRecord recordOf(final String entityId) {
    return retryQueueDAO
        .findByStatuses(
            List.of(SearchIndexRetryQueue.STATUS_IN_PROGRESS, SearchIndexRetryQueue.STATUS_PENDING),
            1000)
        .stream()
        .filter(record -> record.getEntityId().equals(entityId))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aClaimIsRenewedOnlyByItsHolder(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";
    String claimToken = UUID.randomUUID().toString();
    retryQueueDAO.upsert(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "table");
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, claimToken);

    assertEquals(0, retryQueueDAO.renewClaim(entityId, entityFqn, UUID.randomUUID().toString()));
    assertEquals(1, retryQueueDAO.renewClaim(entityId, entityFqn, claimToken));

    SearchIndexRetryRecord renewed = inProgress(entityId);
    assertEquals(claimToken, renewed.getClaimToken());
    assertNotNull(renewed.getClaimedAt());
    retryQueueDAO.deleteByEntity(entityId, entityFqn);
    assertEquals(0, retryQueueDAO.renewClaim(entityId, entityFqn, claimToken));
  }

  @Test
  void aReleasedClaimIsBackedOffAndKeepsItsAttempts(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";
    String claimToken = UUID.randomUUID().toString();
    retryQueueDAO.upsert(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING, "table");
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, claimToken);
    retryQueueDAO.updateFailureAndRetryCount(
        entityId, entityFqn, "failure", SearchIndexRetryQueue.STATUS_PENDING_RETRY_1, claimToken);
    String secondClaimToken = UUID.randomUUID().toString();
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING_RETRY_1, secondClaimToken);

    assertEquals(
        0,
        retryQueueDAO.releaseClaim(
            entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING_RETRY_2, claimToken));
    assertEquals(
        1,
        retryQueueDAO.releaseClaim(
            entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING_RETRY_2, secondClaimToken));

    SearchIndexRetryRecord released =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING_RETRY_2, 1000).stream()
            .filter(r -> r.getEntityId().equals(entityId))
            .findFirst()
            .orElseThrow();
    assertEquals(1, released.getRetryCount(), "a release spends no attempt");
    assertNull(released.getClaimToken());
    assertNotNull(released.getClaimedAt(), "the backoff counts from the release");
    assertTrue(
        retryQueueDAO.findRetryCandidates(0, 3_600, 1000).stream()
            .noneMatch(r -> r.getEntityId().equals(entityId)),
        "not replayed before the backoff has passed");
    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  private SearchIndexRetryRecord inProgress(String entityId) {
    return retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 1000).stream()
        .filter(r -> r.getEntityId().equals(entityId))
        .findFirst()
        .orElseThrow();
  }

  // ---------------------------------------------------------------------------
  // Retry count progression tests
  // ---------------------------------------------------------------------------

  @Test
  void testUpdateFailureAndRetryCountIncrementsCountAndRetainsAttemptTime(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "initial", SearchIndexRetryQueue.STATUS_PENDING, "table");
    String claimToken = UUID.randomUUID().toString();
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, claimToken);

    retryQueueDAO.updateFailureAndRetryCount(
        entityId, entityFqn, "retry 1 failed", SearchIndexRetryQueue.STATUS_PENDING, claimToken);

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(1, record.getRetryCount());
    assertEquals("retry 1 failed", record.getFailureReason());
    assertNotNull(record.getClaimedAt());
    assertNull(record.getClaimToken());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testClaimPendingHonorsRetryBackoff(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".backoff";

    retryQueueDAO.upsert(
        entityId, entityFqn, "initial", SearchIndexRetryQueue.STATUS_PENDING, "table");
    String initialClaimToken = UUID.randomUUID().toString();
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, initialClaimToken);
    retryQueueDAO.updateFailureAndRetryCount(
        entityId,
        entityFqn,
        "retry 1 failed",
        SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
        initialClaimToken);

    List<SearchIndexRetryRecord> delayedFirstRetry = retryQueueDAO.claimPending(1000, 3600, 7200);
    assertTrue(
        delayedFirstRetry.stream().noneMatch(record -> record.getEntityId().equals(entityId)));

    List<SearchIndexRetryRecord> eligibleFirstRetry = retryQueueDAO.claimPending(1000, 0, 0);
    SearchIndexRetryRecord firstRetryClaim =
        eligibleFirstRetry.stream()
            .filter(record -> record.getEntityId().equals(entityId))
            .findFirst()
            .orElseThrow();

    retryQueueDAO.updateFailureAndRetryCount(
        entityId,
        entityFqn,
        "retry 2 failed",
        SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
        firstRetryClaim.getClaimToken());

    List<SearchIndexRetryRecord> delayedSecondRetry = retryQueueDAO.claimPending(1000, 0, 7200);
    assertTrue(
        delayedSecondRetry.stream().noneMatch(record -> record.getEntityId().equals(entityId)));

    List<SearchIndexRetryRecord> eligibleSecondRetry = retryQueueDAO.claimPending(1000, 0, 0);
    assertTrue(
        eligibleSecondRetry.stream().anyMatch(record -> record.getEntityId().equals(entityId)));

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testRetryCountProgressionToFailed(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "initial failure", SearchIndexRetryQueue.STATUS_PENDING, "table");

    // Simulate the retry progression: PENDING → PENDING_RETRY_1 → PENDING_RETRY_2 → FAILED
    String[] statusProgression = {
      SearchIndexRetryQueue.STATUS_PENDING,
      SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
      SearchIndexRetryQueue.STATUS_PENDING_RETRY_2
    };
    String[] nextStatuses = {
      SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
      SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
      SearchIndexRetryQueue.STATUS_FAILED
    };
    for (int i = 0; i < 3; i++) {
      String claimToken = UUID.randomUUID().toString();
      retryQueueDAO.claimRecord(entityId, entityFqn, statusProgression[i], claimToken);
      retryQueueDAO.updateFailureAndRetryCount(
          entityId, entityFqn, "attempt " + (i + 1) + " failed", nextStatuses[i], claimToken);
    }

    List<SearchIndexRetryRecord> failed =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_FAILED, 1000);
    SearchIndexRetryRecord record =
        failed.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(SearchIndexRetryQueue.STATUS_FAILED, record.getStatus());
    assertEquals(3, record.getRetryCount());
    assertEquals("attempt 3 failed", record.getFailureReason());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  // ---------------------------------------------------------------------------
  // SearchIndexRetryQueue utility class tests
  // ---------------------------------------------------------------------------

  @Test
  void testEnqueueCreatesRecord(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    SearchIndexRetryQueue.enqueue(entityId, entityFqn, "enqueue test failure");

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(entityFqn, record.getEntityFqn());
    assertEquals(SearchIndexRetryQueue.STATUS_PENDING, record.getStatus());
    assertTrue(record.getFailureReason().contains("enqueue test failure"));

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testEnqueueWithEntityTypeStoresType(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".entity";

    SearchIndexRetryQueue.enqueue(entityId, entityFqn, "pipeline", "pipeline failure");

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals("pipeline", record.getEntityType());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testEnqueueSkipsWhenBothKeysEmpty(TestNamespace ns) {
    int beforeCount = retryQueueDAO.countByStatus(SearchIndexRetryQueue.STATUS_PENDING);

    SearchIndexRetryQueue.enqueue("", "", "should not be inserted");
    SearchIndexRetryQueue.enqueue(null, null, "also should not be inserted");

    int afterCount = retryQueueDAO.countByStatus(SearchIndexRetryQueue.STATUS_PENDING);
    assertEquals(beforeCount, afterCount);
  }

  @Test
  void testEnqueueNormalizesWhitespace(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();

    SearchIndexRetryQueue.enqueue("  " + entityId + "  ", "  some.fqn  ", "failure");

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertEquals(entityId, record.getEntityId());
    assertEquals("some.fqn", record.getEntityFqn());

    retryQueueDAO.deleteByEntity(entityId, "some.fqn");
  }

  @Test
  void testFailureReasonFormat(TestNamespace ns) {
    String reason =
        SearchIndexRetryQueue.failureReason(
            "createEntityIndex", new RuntimeException("connection refused"));
    assertTrue(reason.startsWith("createEntityIndex: "));
    assertTrue(reason.contains("connection refused"));
  }

  @Test
  void testFailureReasonTruncation(TestNamespace ns) {
    String longMessage = "x".repeat(20000);
    String reason = SearchIndexRetryQueue.failureReason("op", new RuntimeException(longMessage));
    assertTrue(reason.length() <= 8192);
  }

  // ---------------------------------------------------------------------------
  // Status code classification tests
  // ---------------------------------------------------------------------------

  @Test
  void testClientErrorStatusCodesAreNotRetryable() {
    assertFalse(SearchIndexRetryQueue.isRetryableStatusCode(400));
    assertFalse(SearchIndexRetryQueue.isRetryableStatusCode(404));
    assertFalse(SearchIndexRetryQueue.isRetryableStatusCode(409));
    assertFalse(SearchIndexRetryQueue.isRetryableStatusCode(413));
    assertFalse(SearchIndexRetryQueue.isRetryableStatusCode(422));
  }

  @Test
  void testRateLimitStatusCodeIsRetryable() {
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(429));
  }

  @Test
  void testServerErrorStatusCodesAreRetryable() {
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(500));
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(502));
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(503));
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(504));
  }

  @Test
  void testSuccessAndUnknownStatusCodesAreRetryable() {
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(200));
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(0));
    assertTrue(SearchIndexRetryQueue.isRetryableStatusCode(-1));
  }

  // ---------------------------------------------------------------------------
  // Worker integration tests
  // ---------------------------------------------------------------------------

  @Test
  void failedLineageRemovalQueuesTheDownstreamTableAndService(final TestNamespace ns)
      throws Exception {
    final var edge = LineageIndexWriteOrderIT.TableEdge.create(ns);
    final var sourceDomain = assignDomain(ns, edge.from(), "source");
    final var targetDomain = assignDomain(ns, edge.to(), "target");
    edge.add();
    edge.assertIndexed();
    LineageIndexWriteOrderIT.assertIndexedEdge(sourceDomain, targetDomain);
    withLineageWritesBlocked(
        () -> {
          LineageUtil.removeDomainLineage(edge.from().getId(), Entity.TABLE, sourceDomain);
          edge.delete();
        });
    assertQueuedRemovals(
        "deleteLineageFromSearch", edge.to().getEntityReference(), edge.to().getService());
    assertQueuedRemovals("deleteDerivedLineageFromSearch", targetDomain);
    assertRepairClearsIndexedEdges(
        edge.to().getEntityReference(), edge.to().getService(), targetDomain);
  }

  private static void assertRepairClearsIndexedEdges(final EntityReference... downstream) {
    final var worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () -> {
                for (final var entity : downstream) {
                  assertTrue(
                      LineageIndexWriteOrderIT.indexedEdges(entity).isEmpty(),
                      entity.getFullyQualifiedName());
                }
              });
    } finally {
      worker.stop();
    }
  }

  private static EntityReference assignDomain(
      final TestNamespace ns, final Table table, final String name) {
    final var domain = TeamHierarchyTestFactory.domain(ns, name).getEntityReference();
    SdkClients.adminClient()
        .tables()
        .update(table.getId().toString(), table.withDomains(List.of(domain)));
    return domain;
  }

  private static void withLineageWritesBlocked(final Runnable remove) {
    final var search = new SearchClient(OssTestServer.defaultHandle());
    final String settings =
        "/"
            + String.join(
                ",",
                writeIndex(Entity.TABLE),
                writeIndex(Entity.DOMAIN),
                writeIndex(Entity.DATABASE_SERVICE))
            + "/_settings";
    try {
      search.put(settings, "{\"index.blocks.write\":true}");
      remove.run();
    } finally {
      search.put(settings, "{\"index.blocks.write\":null}");
    }
  }

  private static String writeIndex(final String entityType) {
    return searchRepository.getWriteIndexName(searchRepository.getIndexMapping(entityType));
  }

  private static void assertQueuedRemovals(
      final String operation, final EntityReference... expected) {
    final var queued =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000).stream()
            .filter(row -> row.getFailureReason().startsWith(operation + ":"))
            .collect(
                Collectors.toMap(
                    SearchIndexRetryRecord::getEntityId, SearchIndexRetryRecord::getEntityFqn));
    assertEquals(
        Arrays.stream(expected)
            .collect(
                Collectors.toMap(
                    ref -> ref.getId().toString(), EntityReference::getFullyQualifiedName)),
        queued);
  }

  /**
   * A column document carries its table's owners without the inherited mark. A replayed owner
   * change of a table with no test suite, which the worker reindexes alone, writes the table's
   * owners onto its column documents, so they follow the table.
   */
  @Test
  void aReplayedTableOwnerChangeHasItsColumnsFollowTheTable(final TestNamespace ns)
      throws Exception {
    assumeTrue(searchRepository.isColumnIndexingEnabled(), "column indexing is off");
    final EntityReference previous =
        UserTestFactory.createUser(ns, "previousOwner").getEntityReference();
    final EntityReference current =
        UserTestFactory.createUser(ns, "currentOwner").getEntityReference();
    final Table created = createTestTable(ns);
    final Table table =
        SdkClients.adminClient()
            .tables()
            .update(created.getId().toString(), created.withOwners(List.of(current)));
    final var search = new SearchClient(OssTestServer.defaultHandle());
    awaitColumnOwners(search, table, current);
    setColumnOwners(search, table, previous);
    awaitColumnOwners(search, table, previous);

    SearchIndexRetryQueue.enqueueWithPropagation(
        table.getEntityReference(), addedFields(Entity.FIELD_OWNERS), "simulated failure");
    final var worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      awaitColumnOwners(search, table, current);
    } finally {
      worker.stop();
    }
  }

  private static String columnIndex() {
    return searchRepository
        .getIndexMapping(Entity.TABLE_COLUMN)
        .getIndexName(searchRepository.getClusterAlias());
  }

  private static void setColumnOwners(
      final SearchClient search, final Table table, final EntityReference owner) {
    final var body = MAPPER.createObjectNode();
    body.putObject("query").putObject("term").put("table.id", table.getId().toString());
    final var script = body.putObject("script");
    script.put("source", "ctx._source.owners = params.owners");
    script
        .putObject("params")
        .putArray("owners")
        .addObject()
        .put("id", owner.getId().toString())
        .put("type", owner.getType())
        .put("name", owner.getName())
        .put("displayName", owner.getName())
        .put("fullyQualifiedName", owner.getFullyQualifiedName());
    search.post(
        "/" + columnIndex() + "/_update_by_query?refresh=true&conflicts=proceed", body.toString());
  }

  private static void awaitColumnOwners(
      final SearchClient search, final Table table, final EntityReference owner) {
    final String query =
        "{\"size\":100,\"query\":{\"term\":{\"table.id\":\"%s\"}}}".formatted(table.getId());
    Awaitility.await("the column documents carry the owner " + owner.getName())
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              final JsonNode hits = search.search(columnIndex(), query).path("hits").path("hits");
              assertFalse(hits.isEmpty(), "the table has column documents");
              for (final JsonNode hit : hits) {
                final List<String> owners = new ArrayList<>();
                hit.path("_source").path("owners").forEach(o -> owners.add(o.path("id").asText()));
                assertEquals(List.of(owner.getId().toString()), owners, hit.path("_id").asText());
              }
            });
  }

  @Test
  void testWorkerProcessesValidEntityRetry(TestNamespace ns) throws Exception {
    var table = createTestTable(ns);
    String tableId = table.getId().toString();
    String tableFqn = table.getFullyQualifiedName();

    SearchIndexRetryQueue.enqueue(tableId, tableFqn, Entity.TABLE, "simulated failure");

    List<SearchIndexRetryRecord> before =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    assertTrue(before.stream().anyMatch(r -> r.getEntityId().equals(tableId)));

    SearchIndexRetryWorker worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await("Worker should process and remove the retry record")
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(1))
          .until(
              () -> {
                List<SearchIndexRetryRecord> pending =
                    retryQueueDAO.findByStatuses(
                        List.of(
                            SearchIndexRetryQueue.STATUS_PENDING,
                            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                            SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                            SearchIndexRetryQueue.STATUS_IN_PROGRESS),
                        1000);
                return pending.stream().noneMatch(r -> r.getEntityId().equals(tableId));
              });
    } finally {
      worker.stop();
    }

    List<SearchIndexRetryRecord> allRecords =
        retryQueueDAO.findByStatuses(
            List.of(
                SearchIndexRetryQueue.STATUS_PENDING,
                SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                SearchIndexRetryQueue.STATUS_IN_PROGRESS,
                SearchIndexRetryQueue.STATUS_FAILED),
            1000);
    assertFalse(allRecords.stream().anyMatch(r -> r.getEntityId().equals(tableId)));
  }

  @Test
  void testWorkerUsesEntityTypeHintForResolution(TestNamespace ns) throws Exception {
    var table = createTestTable(ns);
    String tableId = table.getId().toString();
    String tableFqn = table.getFullyQualifiedName();

    SearchIndexRetryQueue.enqueue(tableId, tableFqn, Entity.TABLE, "hint test failure");

    SearchIndexRetryWorker worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await("Worker should process retry record using entityType hint")
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(1))
          .until(
              () -> {
                List<SearchIndexRetryRecord> remaining =
                    retryQueueDAO.findByStatuses(
                        List.of(
                            SearchIndexRetryQueue.STATUS_PENDING,
                            SearchIndexRetryQueue.STATUS_IN_PROGRESS),
                        1000);
                return remaining.stream().noneMatch(r -> r.getEntityId().equals(tableId));
              });
    } finally {
      worker.stop();
    }
  }

  @Test
  void testWorkerHandlesDeletedEntity(TestNamespace ns) throws Exception {
    String deletedId = UUID.randomUUID().toString();
    String deletedFqn = ns.prefix("rq") + ".deleted.entity";

    retryQueueDAO.upsert(
        deletedId, deletedFqn, "entity was deleted", SearchIndexRetryQueue.STATUS_PENDING, "table");

    SearchIndexRetryWorker worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await("Worker should handle deleted entity and remove from queue")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(1))
          .until(() -> isHandledByAnyWorker(deletedId));
    } finally {
      worker.stop();
    }
  }

  @Test
  void testWorkerHandlesUnresolvableEntity(TestNamespace ns) throws Exception {
    String fakeId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".unresolvable.entity";

    retryQueueDAO.upsert(
        fakeId, entityFqn, "cannot resolve", SearchIndexRetryQueue.STATUS_PENDING, "");

    SearchIndexRetryWorker worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await("Worker should move unresolvable entity to retry/failed status")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(1))
          .until(() -> isHandledByAnyWorker(fakeId));
    } finally {
      worker.stop();
    }

    retryQueueDAO.deleteByEntity(fakeId, entityFqn);
  }

  @Test
  void testWorkerStaleRecoveryIntegration(TestNamespace ns) throws Exception {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".stale.entity";

    retryQueueDAO.upsert(
        entityId, entityFqn, "stale test", SearchIndexRetryQueue.STATUS_PENDING, "");
    retryQueueDAO.claimRecord(
        entityId, entityFqn, SearchIndexRetryQueue.STATUS_PENDING, UUID.randomUUID().toString());

    List<SearchIndexRetryRecord> inProgress =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_IN_PROGRESS, 1000);
    SearchIndexRetryRecord claimedRecord =
        inProgress.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertNotNull(claimedRecord.getClaimedAt());

    Timestamp futureCutoff = new Timestamp(claimedRecord.getClaimedAt().getTime() + 1_000);
    int recovered = retryQueueDAO.recoverStaleInProgress(futureCutoff);
    assertTrue(recovered >= 1);

    List<SearchIndexRetryRecord> pending =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    assertTrue(pending.stream().anyMatch(r -> r.getEntityId().equals(entityId)));

    SearchIndexRetryRecord record =
        pending.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();
    assertNull(record.getClaimedAt());
    assertNull(record.getClaimToken());

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  @Test
  void testWorkerExhaustsRetriesAndMarksFailed(TestNamespace ns) throws Exception {
    String entityFqn = ns.prefix("rq") + ".exhaust.retries";

    // Use a non-UUID entityId with a non-existent FQN so the worker cannot resolve or
    // clean up the entity, forcing it through the retry count progression to FAILED.
    retryQueueDAO.upsert(
        "", entityFqn, "initial failure", SearchIndexRetryQueue.STATUS_PENDING, "");

    SearchIndexRetryWorker worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await("Record should reach FAILED after exhausting retries")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(1))
          .until(
              () -> {
                List<SearchIndexRetryRecord> failed =
                    retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_FAILED, 1000);
                return failed.stream().anyMatch(r -> r.getEntityFqn().equals(entityFqn));
              });
    } finally {
      worker.stop();
    }

    SearchIndexRetryRecord record =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_FAILED, 1000).stream()
            .filter(r -> r.getEntityFqn().equals(entityFqn))
            .findFirst()
            .orElseThrow();
    assertEquals(SearchIndexRetryQueue.STATUS_FAILED, record.getStatus());
    assertEquals(3, record.getRetryCount());

    retryQueueDAO.deleteByEntity("", entityFqn);
  }

  @Test
  void testWorkerRecoversPendingRetryRecord(TestNamespace ns) throws Exception {
    var table = createTestTable(ns);
    String tableId = table.getId().toString();
    String tableFqn = table.getFullyQualifiedName();

    retryQueueDAO.upsert(
        tableId,
        tableFqn,
        "transient failure",
        SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
        Entity.TABLE);

    SearchIndexRetryWorker worker = new SearchIndexRetryWorker(collectionDAO, searchRepository);
    worker.start();
    try {
      Awaitility.await("Worker should process PENDING_RETRY_1 record for valid entity")
          .atMost(Duration.ofSeconds(30))
          .pollInterval(Duration.ofSeconds(1))
          .until(
              () -> {
                List<SearchIndexRetryRecord> remaining =
                    retryQueueDAO.findByStatuses(
                        List.of(
                            SearchIndexRetryQueue.STATUS_PENDING,
                            SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                            SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                            SearchIndexRetryQueue.STATUS_IN_PROGRESS),
                        1000);
                return remaining.stream().noneMatch(r -> r.getEntityId().equals(tableId));
              });
    } finally {
      worker.stop();
    }

    List<SearchIndexRetryRecord> allRecords =
        retryQueueDAO.findByStatuses(
            List.of(
                SearchIndexRetryQueue.STATUS_PENDING,
                SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                SearchIndexRetryQueue.STATUS_IN_PROGRESS,
                SearchIndexRetryQueue.STATUS_FAILED),
            1000);
    assertFalse(allRecords.stream().anyMatch(r -> r.getEntityId().equals(tableId)));
  }

  @Test
  void testEnqueuePreservesErrorDetailInFailureReason(TestNamespace ns) {
    String entityId = UUID.randomUUID().toString();
    String entityFqn = ns.prefix("rq") + ".errordetail";

    String reason =
        SearchIndexRetryQueue.failureReason(
            "createEntityIndex",
            new RuntimeException(
                "mapper_parsing_exception: failed to parse field [data] of type [keyword]"));

    SearchIndexRetryQueue.enqueue(entityId, entityFqn, Entity.TABLE, reason);

    List<SearchIndexRetryRecord> records =
        retryQueueDAO.findByStatus(SearchIndexRetryQueue.STATUS_PENDING, 1000);
    SearchIndexRetryRecord record =
        records.stream().filter(r -> r.getEntityId().equals(entityId)).findFirst().orElseThrow();

    assertTrue(record.getFailureReason().contains("mapper_parsing_exception"));
    assertTrue(record.getFailureReason().startsWith("createEntityIndex:"));

    retryQueueDAO.deleteByEntity(entityId, entityFqn);
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  /**
   * A row enqueued for an unresolvable/deleted entity is "handled" once the worker this test
   * started has touched it: the row is either gone (the success path after remove-stale) or no
   * longer sitting untouched in its initial PENDING state. The row counts as untouched only while
   * it is still PENDING with retryCount 0 and no claimedAt — so this still fails if no worker ever
   * processes the row.
   */
  private boolean isHandledByAnyWorker(String entityId) {
    SearchIndexRetryRecord record =
        retryQueueDAO
            .findByStatuses(
                List.of(
                    SearchIndexRetryQueue.STATUS_PENDING,
                    SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                    SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                    SearchIndexRetryQueue.STATUS_IN_PROGRESS,
                    SearchIndexRetryQueue.STATUS_FAILED),
                5000)
            .stream()
            .filter(r -> r.getEntityId().equals(entityId))
            .findFirst()
            .orElse(null);
    boolean stillUntouched =
        record != null
            && SearchIndexRetryQueue.STATUS_PENDING.equals(record.getStatus())
            && record.getRetryCount() == 0
            && record.getClaimedAt() == null;
    return !stillUntouched;
  }

  private Table createTestTable(TestNamespace ns) {
    var service = DatabaseServiceTestFactory.createPostgres(ns);
    var schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    return TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
  }
}
