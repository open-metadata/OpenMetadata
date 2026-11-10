package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITHOUT_STORE;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITH_SHIPPING;
import static org.openmetadata.it.tests.BusinessProcessFixtures.adding;
import static org.openmetadata.it.tests.BusinessProcessFixtures.bytes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.create;
import static org.openmetadata.it.tests.BusinessProcessFixtures.drafted;
import static org.openmetadata.it.tests.BusinessProcessFixtures.extensionsOf;
import static org.openmetadata.it.tests.BusinessProcessFixtures.link;
import static org.openmetadata.it.tests.BusinessProcessFixtures.linkRowsOf;
import static org.openmetadata.it.tests.BusinessProcessFixtures.process;
import static org.openmetadata.it.tests.BusinessProcessFixtures.processes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.publishedLinkedTo;
import static org.openmetadata.it.tests.BusinessProcessFixtures.sha256;
import static org.openmetadata.it.tests.BusinessProcessFixtures.shown;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;
import static org.openmetadata.it.util.RowLocks.awaitBlocked;
import static org.openmetadata.it.util.RowLocks.holdRow;
import static org.openmetadata.it.util.RowLocks.release;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.tests.BusinessProcessFixtures.Shown;
import org.openmetadata.it.util.SqlFailureProbe;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;

/**
 * The writers of one business process's document state run one after the other. Each race holds
 * the entity's row on a connection of its own until both requests wait for it, so each of them has
 * to compute from what the other left. Which one the database lets through first is its choice,
 * and the assertions hold for both orders.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
@Isolated("Counts row-lock waits and temporarily decorates the application's SQL logger")
class BusinessProcessConcurrencyIT {
  private static final String ENTITY_TABLE = "business_process_entity";
  private static final String POINTER_ROW = "businessProcess.currentDocument";
  private static final String ORDERS = "orders";
  private static final String ARCHIVE = "archive";
  private static final Map<String, String> HARD_DELETE = Map.of("hardDelete", "true");
  private static final long ANSWERED_WITHIN_SECONDS = 60;
  private static final int OK = 200;
  private static final int NOT_FOUND = 404;
  private static final int PRECONDITION_FAILED = 412;
  private static final int PRECONDITION_REQUIRED = 428;

  /** {@link BusinessProcessFixtures#ORDER} with a second data store, archive. */
  private static final String ORDER_WITH_ARCHIVE =
      process(
          """
          <startEvent id="start"/>
          <task id="check" name="Check order">
            <dataInputAssociation><sourceRef>orders</sourceRef></dataInputAssociation>
          </task>
          <endEvent id="end"/>
          <dataStoreReference id="orders" name="Orders"/>
          <dataStoreReference id="archive" name="Archive"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="check"/>
          <sequenceFlow id="f2" sourceRef="check" targetRef="end"/>
          """);

  /** What viewers see of a business process: its published document and its status. */
  private record Public(String sha256, BusinessProcessPublicationStatus status) {
    static Public of(BusinessProcess process) {
      return new Public(
          process.getDocument() == null ? null : process.getDocument().getSha256(),
          process.getPublicationStatus());
    }
  }

  /**
   * What is public once a publish that named {@link BusinessProcessFixtures#ORDER} has answered,
   * while a save of another draft ran beside it: by the status the publish was answered with.
   */
  private static final Map<Integer, Public> AFTER_A_PUBLISH_OF_ORDER =
      Map.of(
          OK, new Public(sha256(ORDER), BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES),
          PRECONDITION_FAILED, new Public(null, BusinessProcessPublicationStatus.DRAFT));

  private static ExecutorService requests;

  @BeforeAll
  static void setUp() {
    requests = Executors.newCachedThreadPool();
  }

  @AfterAll
  static void tearDown() {
    requests.shutdownNow();
  }

  @Test
  void twoSavesThatNameTheSameDraft_oneIsStoredAndTheOtherIs412(TestNamespace ns) throws Exception {
    UUID id = drafted(ns, "saves", ORDER).getId();

    assertOneOfTwoSavesIsStored(id, sha256(ORDER), PRECONDITION_FAILED);
  }

  @Test
  void twoFirstSaves_oneIsStoredAndTheOtherIs428(TestNamespace ns) throws Exception {
    UUID id = create(ns, "first").getId();

    assertOneOfTwoSavesIsStored(id, null, PRECONDITION_REQUIRED);
  }

  private static void assertOneOfTwoSavesIsStored(UUID id, String ifMatch, int refusal)
      throws Exception {
    List<Integer> statuses =
        race(
            id,
            () -> processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), ifMatch),
            () -> processes().saveDraft(id, bytes(ORDER_WITHOUT_STORE), ifMatch));

    assertEquals(List.of(OK, refusal), statuses.stream().sorted().toList());
    assertEquals(
        sha256(statuses.getFirst() == OK ? ORDER_WITH_SHIPPING : ORDER_WITHOUT_STORE),
        processes().getDraft(id).getDraft().getSha256());
  }

  @Test
  void twoLinkEditsOfOneEntity_bothStay(TestNamespace ns) throws Exception {
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();
    UUID id = drafted(ns, "links", ORDER_WITH_ARCHIVE).getId();

    List<Integer> statuses =
        race(
            id,
            () -> processes().changeLinks(id, adding(link(ORDERS, table))),
            () -> processes().changeLinks(id, adding(link(ARCHIVE, table))));

    assertEquals(List.of(OK, OK), statuses);
    assertEquals(
        Set.of(Shown.of(ORDERS, table.getId()), Shown.of(ARCHIVE, table.getId())),
        Set.copyOf(shown(processes().getDraftLinks(id))));
  }

  @Test
  void aSaveRacingAPublish_publishesTheDraftThePublishNamedOrNothing(TestNamespace ns)
      throws Exception {
    UUID id = drafted(ns, "publish", ORDER).getId();

    List<Integer> statuses =
        race(
            id,
            () -> processes().publish(id, sha256(ORDER)),
            () -> processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER)));

    BusinessProcess after = processes().get(id.toString(), "document,draft,publicationStatus");
    assertEquals(OK, statuses.getLast());
    assertEquals(sha256(ORDER_WITH_SHIPPING), after.getDraft().getSha256());
    assertEquals(AFTER_A_PUBLISH_OF_ORDER.get(statuses.getFirst()), Public.of(after));
  }

  @Test
  void aSaveRacingAHardDelete_leavesNoRows(TestNamespace ns) throws Exception {
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();
    UUID id = publishedLinkedTo(ns, "deleted", table).getId();

    List<Integer> statuses =
        race(
            id,
            () -> processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER)),
            () -> processes().delete(id.toString(), HARD_DELETE));

    assertTrue(Set.of(OK, NOT_FOUND).contains(statuses.getFirst()), "the save: " + statuses);
    assertEquals(OK, statuses.getLast());
    assertEquals(List.of(), extensionsOf(id));
    assertEquals(0, linkRowsOf(id));
    assertNotFound(() -> processes().get(id.toString(), null, "all"), "the deleted process");
  }

  @Test
  void aPublishThatMeetsADeadlock_isReplayedAndPublishesOnce(TestNamespace ns) {
    UUID id = drafted(ns, "replayed", ORDER).getId();

    BusinessProcess published;
    try (SqlFailureProbe deadlock =
        SqlFailureProbe.forRequests(
            Entity.getJdbi(),
            "into entity_extension",
            SqlFailureProbe.deadlock(),
            statement -> writesThePointerRowOf(id, statement))) {
      published = processes().publish(id, sha256(ORDER));
      assertTrue(deadlock.injected(), "the publish met the deadlock");
    }

    assertEquals(1, published.getDocument().getRevision());
    assertEquals(0.2, published.getVersion());
    assertEquals(2, processes().getVersionList(id).getVersions().size());
    assertArrayEquals(bytes(ORDER), processes().getDocument(id));
  }

  private static boolean writesThePointerRowOf(UUID id, StatementContext statement) {
    String bound = statement.getBinding().toString();
    return bound.contains(POINTER_ROW) && bound.contains(id.toString());
  }

  /**
   * Starts {@code first} and then {@code second} while this test holds the row both need, lets go
   * of the row once both wait for it, and returns the status each was answered with, in that
   * order.
   */
  private static List<Integer> race(UUID id, Runnable first, Runnable second) throws Exception {
    List<String> ids = List.of(id.toString());
    CompletableFuture<Integer> firstAnswer;
    CompletableFuture<Integer> secondAnswer;
    Handle holder = holdRow(ENTITY_TABLE, id.toString());
    try {
      firstAnswer = answerTo(first);
      awaitBlocked(firstAnswer, 1, ids, List.of(ENTITY_TABLE));
      secondAnswer = answerTo(second);
      awaitBlocked(secondAnswer, 2, ids, List.of(ENTITY_TABLE));
      assertFalse(firstAnswer.isDone() || secondAnswer.isDone(), "a writer did not take the row");
    } finally {
      release(holder);
    }
    return List.of(
        firstAnswer.get(ANSWERED_WITHIN_SECONDS, TimeUnit.SECONDS),
        secondAnswer.get(ANSWERED_WITHIN_SECONDS, TimeUnit.SECONDS));
  }

  private static CompletableFuture<Integer> answerTo(Runnable request) {
    return CompletableFuture.supplyAsync(() -> statusOf(request), requests);
  }

  private static int statusOf(Runnable request) {
    int status = OK;
    try {
      request.run();
    } catch (OpenMetadataException refused) {
      status = refused.getStatusCode();
    }
    return status;
  }
}
