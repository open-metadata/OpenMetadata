package org.openmetadata.it.tests;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ADMIN;
import static org.openmetadata.it.tests.BusinessProcessFixtures.MEBIBYTE;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITH_SHIPPING;
import static org.openmetadata.it.tests.BusinessProcessFixtures.adding;
import static org.openmetadata.it.tests.BusinessProcessFixtures.bytes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.create;
import static org.openmetadata.it.tests.BusinessProcessFixtures.documentOfSize;
import static org.openmetadata.it.tests.BusinessProcessFixtures.drafted;
import static org.openmetadata.it.tests.BusinessProcessFixtures.link;
import static org.openmetadata.it.tests.BusinessProcessFixtures.process;
import static org.openmetadata.it.tests.BusinessProcessFixtures.processes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.published;
import static org.openmetadata.it.tests.BusinessProcessFixtures.setting;
import static org.openmetadata.it.tests.BusinessProcessFixtures.sha256;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;
import static org.openmetadata.it.util.ApiAssertions.assertRejected;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.BusinessProcessDraft;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.governance.BusinessProcessService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;

/** The draft of a business process: what a save stores, what it refuses, and who reads it. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class BusinessProcessDraftIT {
  private static final String NOT_READABLE =
      "The document is not a BPMN 2.0 model the server can read: ";

  @Test
  void aFirstSave_storesTheDraftAndKeepsTheVersion(TestNamespace ns) {
    BusinessProcess process = create(ns, "first");
    byte[] document = bytes(ORDER);

    BusinessProcessDraft saved = processes().saveDraft(process.getId(), document, null);

    BusinessProcessDraftSummary draft = saved.getDraft();
    assertEquals(sha256(document), draft.getSha256());
    assertEquals(document.length, draft.getSizeBytes());
    assertEquals(3, draft.getStepCount());
    assertEquals(ADMIN, draft.getSavedBy());
    assertFalse(draft.getLinksChanged());
    assertEquals(BusinessProcessPublicationStatus.DRAFT, saved.getPublicationStatus());
    assertEquals(List.of(), saved.getIssues());
    assertNull(saved.getXml());
    BusinessProcess read =
        processes().get(process.getId().toString(), "document,draft,publicationStatus");
    assertEquals(process.getVersion(), read.getVersion());
    assertEquals(draft, read.getDraft());
    assertEquals(BusinessProcessPublicationStatus.DRAFT, read.getPublicationStatus());
    assertNull(read.getDocument());
    OpenMetadataException unpublished =
        assertNotFound(() -> processes().getDocument(process.getId()), "a draft is not public");
    assertEquals(
        "Business process '%s' has no published document".formatted(process.getName()),
        unpublished.getMessage());
  }

  @Test
  void savingTheSameBytesAgain_changesNothing(TestNamespace ns) {
    BusinessProcess process = create(ns, "same");
    BusinessProcessDraft first = processes().saveDraft(process.getId(), bytes(ORDER), null);

    BusinessProcessDraft again = processes().saveDraft(process.getId(), bytes(ORDER), null);

    assertEquals(first.getDraft(), again.getDraft());
  }

  @Test
  void aLaterSave_namesTheDraftItReplaces(TestNamespace ns) {
    UUID id = drafted(ns, "named", ORDER).getId();
    byte[] next = bytes(ORDER_WITH_SHIPPING);

    OpenMetadataException unnamed =
        assertRejected(
            Response.Status.PRECONDITION_REQUIRED,
            () -> processes().saveDraft(id, next, null),
            "a save over a draft without If-Match");
    assertEquals(
        "The business process already has a draft; send If-Match with the draft's sha256",
        unnamed.getMessage());
    assertRejected(
        Response.Status.PRECONDITION_REQUIRED,
        () -> processes().saveDraft(id, next, "*"),
        "a save over a draft with If-Match: *");
    OpenMetadataException stale =
        assertRejected(
            Response.Status.PRECONDITION_FAILED,
            () -> processes().saveDraft(id, next, sha256(next)),
            "a save that names another draft");
    assertEquals(
        "If-Match does not match the draft's sha256 '%s'".formatted(sha256(ORDER)),
        stale.getMessage());
    assertEquals(sha256(ORDER), processes().getDraft(id).getDraft().getSha256());

    BusinessProcessDraft saved = processes().saveDraft(id, next, sha256(ORDER));

    assertEquals(sha256(next), saved.getDraft().getSha256());
    assertEquals(4, saved.getDraft().getStepCount());
  }

  @Test
  void ifMatchOnAFirstSave_412(TestNamespace ns) {
    UUID id = create(ns, "nothing").getId();

    OpenMetadataException refused =
        assertRejected(
            Response.Status.PRECONDITION_FAILED,
            () -> processes().saveDraft(id, bytes(ORDER), sha256(ORDER)),
            "If-Match while there is no draft");

    assertEquals(
        "The business process has no draft, so If-Match cannot match", refused.getMessage());
    assertNotFound(() -> processes().getDraft(id), "nothing was stored");
  }

  @Test
  void aDraftOfFiveMebibytes_isStoredAndOneByteMoreIsRefused(TestNamespace ns) {
    UUID id = create(ns, "largest").getId();
    byte[] largest = documentOfSize(5 * MEBIBYTE);

    BusinessProcessDraft saved = processes().saveDraft(id, largest, null);

    assertEquals(5 * MEBIBYTE, saved.getDraft().getSizeBytes());
    OpenMetadataException refused =
        assertRejected(
            Response.Status.REQUEST_ENTITY_TOO_LARGE,
            () -> processes().saveDraft(id, documentOfSize(5 * MEBIBYTE + 1), sha256(largest)),
            "one byte over the limit");
    assertEquals("A BPMN document can be at most 5 MiB", refused.getMessage());
    processes().publish(id, sha256(largest));
    assertArrayEquals(largest, processes().getDocument(id));
    assertEquals(new String(largest, UTF_8), processes().getDraft(id).getXml());
  }

  @ParameterizedTest
  @ValueSource(strings = {"text/xml", "application/octet-stream"})
  void aDraft_isAlsoAcceptedAsTextOrAsBytes(String contentType, TestNamespace ns) {
    UUID id = create(ns, contentType.replaceAll("\\W", "_")).getId();

    BusinessProcessDraft saved = saveAs(contentType, id, bytes(ORDER));

    assertEquals(sha256(ORDER), saved.getDraft().getSha256());
    assertEquals(ORDER, processes().getDraft(id).getXml());
  }

  @Test
  void aDraftSentAsJson_415(TestNamespace ns) {
    UUID id = create(ns, "json").getId();

    assertRejected(
        Response.Status.UNSUPPORTED_MEDIA_TYPE,
        () -> saveAs("application/json", id, bytes(ORDER)),
        "a draft sent as JSON");

    assertNotFound(() -> processes().getDraft(id), "nothing was stored");
  }

  @Test
  void aDocumentWithADoctype_400(TestNamespace ns) {
    UUID id = create(ns, "doctype").getId();
    String withDoctype =
        ORDER.replace("<definitions", "<!DOCTYPE definitions [<!ENTITY note \"n\">]><definitions");

    OpenMetadataException refused =
        assertBadRequest(
            () -> processes().saveDraft(id, bytes(withDoctype), null), "a document with a DTD");

    assertEquals(NOT_READABLE + "dtd-not-allowed", refused.getMessage());
    assertNotFound(() -> processes().getDraft(id), "nothing was stored");
  }

  @Test
  void aDocumentThatCarriesLinks_400(TestNamespace ns) {
    UUID id = create(ns, "carried").getId();
    String withLink =
        process(
            """
            <startEvent id="start"/>
            <task id="check">
              <extensionElements>
                <om:dataAsset xmlns:om="https://open-metadata.org/schema/bpmn"
                    type="table" fullyQualifiedName="service.database.schema.orders"/>
              </extensionElements>
            </task>
            """);

    OpenMetadataException refused =
        assertBadRequest(
            () -> processes().saveDraft(id, bytes(withLink), null), "a document with om:dataAsset");

    assertEquals(
        NOT_READABLE
            + "om-links-in-document: om:dataAsset is not allowed, links are saved through /links",
        refused.getMessage());
  }

  @Test
  void theDraft_isReadAsTextInTheEncodingItDeclares(TestNamespace ns) {
    UUID id = create(ns, "latin").getId();
    String xml = ORDER.replace("UTF-8", "ISO-8859-1").replace("Check order", "Prüfen");
    byte[] document = xml.getBytes(StandardCharsets.ISO_8859_1);
    processes().saveDraft(id, document, null);

    BusinessProcessDraft read = processes().getDraft(id);

    assertEquals(xml, read.getXml());
    assertEquals(sha256(document), read.getDraft().getSha256());
    assertEquals(BusinessProcessPublicationStatus.DRAFT, read.getPublicationStatus());
    assertEquals(List.of(), read.getIssues());
  }

  @Test
  void aBusinessProcessWithNeitherDraftNorDocument_hasNoDraftToRead(TestNamespace ns) {
    BusinessProcess process = create(ns, "empty");

    OpenMetadataException missing =
        assertNotFound(() -> processes().getDraft(process.getId()), "no draft and no document");

    assertEquals(
        "Business process '%s' has no draft".formatted(process.getName()), missing.getMessage());
  }

  @Test
  void aPublishedProcessWithoutDraftRows_answersWithItsPublishedDocument(TestNamespace ns) {
    BusinessProcess process = published(ns, "standin", ORDER);
    UUID id = process.getId();
    // No request leaves a published business process without its draft rows, so they go here.
    EntityExtensionDAO extensions = Entity.getCollectionDAO().entityExtensionDAO();
    extensions.delete(id, "businessProcess.draft");
    extensions.delete(id, "businessProcess.draftDocument");

    BusinessProcessDraft read = processes().getDraft(id);

    assertEquals(ORDER, read.getXml());
    assertEquals(sha256(ORDER), read.getDraft().getSha256());
    assertEquals(process.getUpdatedAt(), read.getDraft().getSavedAt());
    assertEquals(ADMIN, read.getDraft().getSavedBy());
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, read.getPublicationStatus());
    BusinessProcessDraft saved =
        processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    assertEquals(
        BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES, saved.getPublicationStatus());
  }

  @Test
  void aViewer_readsWhatWasPublishedAndNotTheDraft(TestNamespace ns) {
    UUID id = published(ns, "viewer", ORDER).getId();
    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    UserTestFactory.getDataConsumer(ns);
    BusinessProcessService viewer = SdkClients.dataConsumerClient().businessProcesses();

    assertArrayEquals(bytes(ORDER), viewer.getDocument(id));
    assertEquals(
        BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES,
        viewer.get(id.toString(), "publicationStatus").getPublicationStatus());
    BusinessProcess asked = viewer.get(id.toString(), "draft,publicationStatus");
    assertNull(asked.getDraft(), "the draft summary is left out for a caller without EditAll");
    assertEquals(
        BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES, asked.getPublicationStatus());
    assertEquals(
        sha256(ORDER_WITH_SHIPPING),
        processes().get(id.toString(), "draft").getDraft().getSha256());
    assertForbidden(() -> viewer.getDraft(id), "reading the draft needs EditAll");
    assertForbidden(() -> viewer.getDraftLinks(id), "reading the draft's links needs EditAll");
    assertForbidden(
        () -> viewer.saveDraft(id, bytes(ORDER), sha256(ORDER_WITH_SHIPPING)),
        "saving the draft needs EditAll");
    assertEquals(sha256(ORDER_WITH_SHIPPING), processes().getDraft(id).getDraft().getSha256());
  }

  @Test
  void draftSavesAndLinkEdits_recordNoChangeEventAndThePublishRecordsOne(TestNamespace ns) {
    long since = System.currentTimeMillis();
    BusinessProcess process = create(ns, "events");
    UUID id = process.getId();
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();

    processes().saveDraft(id, bytes(ORDER), null);
    processes().changeLinks(id, adding(link("orders", table)));
    BusinessProcess unpublished = processes().get(id.toString());
    BusinessProcess published = processes().publish(id, sha256(ORDER));

    assertEquals(process.getVersion(), unpublished.getVersion());
    assertEquals(0.2, published.getVersion(), 0.001);
    assertEquals(List.of("entityCreated 0.1", "entityUpdated 0.2"), eventsUntil("0.2", id, since));
  }

  /**
   * Alerts, the audit log and {@code GET /v1/events} read the stored events, and none of them asks
   * for EditAll, so no event carries the draft summary, whichever write recorded it. The writer's
   * own answer keeps it, because the designer reads it there.
   */
  @Test
  void noStoredChangeEvent_carriesTheDraftSummary(TestNamespace ns) {
    long since = System.currentTimeMillis();
    BusinessProcess process = create(ns, "eventDraft");
    UUID id = process.getId();
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();

    processes().saveDraft(id, bytes(ORDER), null);
    processes().changeLinks(id, adding(link("orders", table)));
    BusinessProcess published = processes().publish(id, sha256(ORDER));
    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    BusinessProcess patched = processes().patch(id, setting("/description", "Takes orders"));
    BusinessProcess put = putDescription(process.getName(), "Takes and ships orders");

    assertEquals(sha256(ORDER), published.getDraft().getSha256());
    assertEquals("Takes and ships orders", put.getDescription());
    List<JsonNode> recorded = eventsCountedUntil(4, id, since);
    assertEquals(
        List.of("entityCreated", "entityUpdated", "entityUpdated", "entityUpdated"),
        recorded.stream().map(event -> event.path("eventType").asText()).sorted().toList());
    recorded.forEach(
        event ->
            assertFalse(
                JsonUtils.readTree(event.path("entity").asText()).has("draft"),
                event.path("eventType").asText() + " " + event.path("currentVersion").asText()));
    assertEquals(
        sha256(ORDER_WITH_SHIPPING),
        processes().get(id.toString(), "draft").getDraft().getSha256());
    assertEquals("Takes orders", patched.getDescription());
  }

  private static BusinessProcess putDescription(String name, String description) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/businessProcesses",
            new CreateBusinessProcess().withName(name).withDescription(description),
            BusinessProcess.class);
  }

  /** The stored events about one business process, once there are {@code count} of them. */
  private static List<JsonNode> eventsCountedUntil(int count, UUID id, long since) {
    return Awaitility.await(count + " change events")
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(30))
        .until(
            () -> eventsAbout(id, since, SdkClients.botClient()), events -> events.size() >= count);
  }

  private static BusinessProcessDraft saveAs(String contentType, UUID id, byte[] document) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/businessProcesses/%s/draft".formatted(id),
            document,
            BusinessProcessDraft.class,
            RequestOptions.builder().header("Content-Type", contentType).build());
  }

  /**
   * The events about one business process, once the event of its {@code version} is recorded.
   * Events are written after their response is sent, and that event belongs to the last request,
   * so any event an earlier request recorded is there too.
   */
  private static List<String> eventsUntil(String version, UUID id, long since) {
    return Awaitility.await("the change event of version " + version)
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(30))
        .until(
            () -> events(id, since),
            events -> events.stream().anyMatch(event -> event.endsWith(" " + version)));
  }

  private static List<String> events(UUID id, long since) {
    return eventsAbout(id, since, SdkClients.adminClient()).stream()
        .map(
            event -> event.path("eventType").asText() + " " + event.path("currentVersion").asText())
        .sorted()
        .toList();
  }

  private static List<JsonNode> eventsAbout(UUID id, long since, OpenMetadataClient reader) {
    String window =
        ("/v1/events?entityCreated=%1$s&entityUpdated=%1$s&entityDeleted=%1$s"
                + "&entityRestored=%1$s&limit=1000&timestamp=%2$d")
            .formatted(Entity.BUSINESS_PROCESS, since);
    List<JsonNode> events = new ArrayList<>();
    String after = null;
    do {
      String cursor = after == null ? "" : "&after=" + URLEncoder.encode(after, UTF_8);
      JsonNode page =
          JsonUtils.readTree(
              reader.getHttpClient().executeForString(HttpMethod.GET, window + cursor, null));
      page.path("data").forEach(event -> addEventAbout(id, event, events));
      after = page.path("paging").path("after").textValue();
    } while (after != null);
    return events;
  }

  private static void addEventAbout(UUID id, JsonNode event, List<JsonNode> events) {
    if (id.toString().equals(event.path("entityId").asText())) {
      events.add(event);
    }
  }
}
