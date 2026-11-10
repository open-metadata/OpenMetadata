package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ADMIN;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITH_SHIPPING;
import static org.openmetadata.it.tests.BusinessProcessFixtures.adding;
import static org.openmetadata.it.tests.BusinessProcessFixtures.bytes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.create;
import static org.openmetadata.it.tests.BusinessProcessFixtures.createOwnedBy;
import static org.openmetadata.it.tests.BusinessProcessFixtures.drafted;
import static org.openmetadata.it.tests.BusinessProcessFixtures.editor;
import static org.openmetadata.it.tests.BusinessProcessFixtures.link;
import static org.openmetadata.it.tests.BusinessProcessFixtures.memberOf;
import static org.openmetadata.it.tests.BusinessProcessFixtures.process;
import static org.openmetadata.it.tests.BusinessProcessFixtures.processes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.published;
import static org.openmetadata.it.tests.BusinessProcessFixtures.setting;
import static org.openmetadata.it.tests.BusinessProcessFixtures.sha256;
import static org.openmetadata.it.tests.BusinessProcessFixtures.shown;
import static org.openmetadata.it.tests.BusinessProcessFixtures.statusOf;
import static org.openmetadata.it.tests.BusinessProcessFixtures.team;
import static org.openmetadata.it.tests.BusinessProcessFixtures.user;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;
import static org.openmetadata.it.util.ApiAssertions.assertRejected;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.tests.BusinessProcessFixtures.Principal;
import org.openmetadata.it.tests.BusinessProcessFixtures.Shown;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.BusinessProcessDocumentChanges;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessIssue;
import org.openmetadata.schema.type.BusinessProcessIssue.Code;
import org.openmetadata.schema.type.BusinessProcessIssue.Severity;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;

/** Publishing a draft: what becomes public, the version it leaves, and who may do it. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class BusinessProcessPublishIT {
  private static final String DOCUMENT = "document";
  private static final String DESCRIPTION = "/description";
  private static final String ORDERS = "orders";

  /** A start and an end event, drawn by a modeler that names itself. */
  private static final String DRAWN =
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
          xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
          targetNamespace="http://example.com/it" id="definitions"
          exporter="Modeler" exporterVersion="5.1">
        <process id="p">
          <startEvent id="start"/>
          <endEvent id="end"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="end"/>
        </process>
        <bpmndi:BPMNDiagram id="diagram">
          <bpmndi:BPMNPlane id="plane" bpmnElement="p"/>
        </bpmndi:BPMNDiagram>
      </definitions>
      """;

  private static final String PUBLISH_RULE =
      "Only an admin, an owner of the business process, a member of a team that owns it, "
          + "or an owner of one of its domains can publish it";

  @Test
  void eachPublish_isOneVersionThatSaysWhatChanged(TestNamespace ns) {
    UUID id = drafted(ns, "revisions", ORDER).getId();

    BusinessProcess first = processes().publish(id, sha256(ORDER));

    BusinessProcessDocumentSummary firstDocument = first.getDocument();
    assertEquals(0.2, first.getVersion(), 0.001);
    assertEquals(ADMIN, first.getUpdatedBy());
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, first.getPublicationStatus());
    assertEquals(List.of(DOCUMENT), names(first.getChangeDescription().getFieldsAdded()));
    assertEquals(sha256(ORDER), firstDocument.getSha256());
    assertEquals(1, firstDocument.getRevision());
    assertEquals(3, firstDocument.getStepCount());
    assertEquals(changes(new Counts(4, 0, 0), new Counts(2, 0, 0)), firstDocument.getChanges());

    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    BusinessProcess second = processes().publish(id, sha256(ORDER_WITH_SHIPPING));

    assertEquals(0.3, second.getVersion(), 0.001);
    assertEquals(List.of(DOCUMENT), names(second.getChangeDescription().getFieldsUpdated()));
    assertEquals(2, second.getDocument().getRevision());
    assertEquals(4, second.getDocument().getStepCount());
    assertEquals(
        changes(new Counts(1, 0, 1), new Counts(1, 0, 1)), second.getDocument().getChanges());
    assertEquals(3, processes().getVersionList(id).getVersions().size());
    assertArrayEquals(bytes(ORDER), processes().getDocument(id, 0.2));
    assertArrayEquals(bytes(ORDER_WITH_SHIPPING), processes().getDocument(id, 0.3));
    assertArrayEquals(bytes(ORDER_WITH_SHIPPING), processes().getDocument(id));
    assertNotFound(() -> processes().getDocument(id, 0.1), "version 0.1 had no document");
  }

  /**
   * A document published under reader version 2, whose id of 257 characters the reader now
   * refuses, stays the published document until the next publish. A corrected draft is published
   * over it, and what changed against it is not counted, because the server cannot read it.
   */
  @Test
  void aCorrectedDraft_isPublishedOverADocumentTheReaderNoLongerReads(TestNamespace ns) {
    UUID id = published(ns, "unreadable", ORDER).getId();
    String unreadable =
        ORDER.replace(
            "<endEvent id=\"end\"/>",
            "<task id=\"" + "t".repeat(257) + "\"/><endEvent id=\"end\"/>");
    storeAsPublished(id, unreadable);
    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));

    BusinessProcess republished = processes().publish(id, sha256(ORDER_WITH_SHIPPING));

    assertEquals(sha256(ORDER_WITH_SHIPPING), republished.getDocument().getSha256());
    assertEquals(2, republished.getDocument().getRevision());
    assertNull(republished.getDocument().getChanges());
    assertArrayEquals(bytes(ORDER_WITH_SHIPPING), processes().getDocument(id));
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, statusOf(id));
  }

  /** Writes the rows a publish of {@code xml} under an older reader left behind. */
  private static void storeAsPublished(UUID id, String xml) {
    EntityExtensionDAO extensions = Entity.getCollectionDAO().entityExtensionDAO();
    BusinessProcessDocumentSummary summary =
        JsonUtils.readValue(
                extensions.getExtension(id, "businessProcess.currentDocument"),
                BusinessProcessDocumentSummary.class)
            .withSha256(sha256(xml))
            .withSizeBytes(bytes(xml).length)
            .withReaderVersion(2);
    extensions.insert(
        id,
        "businessProcess.document." + sha256(xml),
        "businessProcessDocument",
        JsonUtils.pojoToJson(Map.of("base64", Base64.getEncoder().encodeToString(bytes(xml)))));
    extensions.insert(
        id,
        "businessProcess.currentDocument",
        "businessProcessCurrentDocument",
        JsonUtils.pojoToJson(summary));
  }

  @Test
  void thePublishedSummary_saysWhatTheReaderFound(TestNamespace ns) {
    UUID id = drafted(ns, "drawn", DRAWN).getId();

    BusinessProcessDocumentSummary document = processes().publish(id, sha256(DRAWN)).getDocument();

    assertEquals(
        new BusinessProcessDocumentSummary()
            .withSha256(sha256(DRAWN))
            .withSizeBytes(bytes(DRAWN).length)
            .withEncoding("UTF-8")
            .withExporter("Modeler")
            .withExporterVersion("5.1")
            .withHasDiagram(true)
            .withReaderVersion(4)
            .withWarningCount(0)
            .withWarnings(List.of())
            .withRevision(1)
            .withStepCount(2)
            .withChanges(changes(new Counts(2, 0, 0), new Counts(1, 0, 0))),
        document);
  }

  @Test
  void publishingAnUnchangedDraft_changesNothing(TestNamespace ns) {
    BusinessProcess published = published(ns, "unchanged", ORDER);
    UUID id = published.getId();

    BusinessProcess again = processes().publish(id, sha256(ORDER));

    assertEquals(published.getVersion(), again.getVersion());
    assertEquals(published.getDocument(), again.getDocument());
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, again.getPublicationStatus());
    assertEquals(2, processes().getVersionList(id).getVersions().size());
  }

  @Test
  void aDraftWithValidationErrors_isNotPublished(TestNamespace ns) {
    String withoutStart =
        process(
            """
            <task id="check"/>
            <endEvent id="end"/>
            <sequenceFlow id="f1" sourceRef="check" targetRef="end"/>
            """);
    BusinessProcess process = drafted(ns, "invalid", withoutStart);
    UUID id = process.getId();

    OpenMetadataException refused =
        assertBadRequest(
            () -> processes().publish(id, sha256(withoutStart)), "a draft with no start event");

    assertEquals(
        "The draft cannot be published. Validation errors (2): The process has no start event; "
            + "Element 'check' has no incoming sequence flow",
        refused.getMessage());
    assertEquals(
        List.of(
            issue(Code.NO_START_EVENT, null, "The process has no start event"),
            issue(Code.NO_INCOMING_FLOW, "check", "Element 'check' has no incoming sequence flow")),
        processes().getDraft(id).getIssues());
    BusinessProcess read = processes().get(id.toString(), "document,publicationStatus");
    assertEquals(process.getVersion(), read.getVersion());
    assertNull(read.getDocument());
    assertEquals(BusinessProcessPublicationStatus.DRAFT, read.getPublicationStatus());
    assertNotFound(() -> processes().getDocument(id), "nothing was published");
  }

  @Test
  void aPublish_namesTheDraftItPublishes(TestNamespace ns) {
    UUID id = drafted(ns, "named", ORDER).getId();

    assertRejected(
        Response.Status.PRECONDITION_REQUIRED,
        () -> processes().publish(id, null),
        "a publish without If-Match");
    assertRejected(
        Response.Status.PRECONDITION_FAILED,
        () -> processes().publish(id, sha256(ORDER_WITH_SHIPPING)),
        "a publish that names another draft");
    assertEquals(BusinessProcessPublicationStatus.DRAFT, statusOf(id));
  }

  @Test
  void aLinkStagedAfterThePublisherReadTheLinks_isNotPublishedUntilTheyReadThemAgain(
      TestNamespace ns) {
    Principal editor = user(ns);
    UUID id = createOwnedBy(ns, "unseenLink", editor.reference()).getId();
    editor.processes().saveDraft(id, bytes(ORDER), null);
    EntityReference table = tableOwnedBy(ns, editor);
    int seen = processes().getDraftLinks(id).getLinksRevision();
    assertEquals(seen, processes().getDraft(id).getDraft().getLinksRevision());

    editor.processes().changeLinks(id, adding(link(ORDERS, table)));
    OpenMetadataException refused =
        assertRejected(
            Response.Status.PRECONDITION_FAILED,
            () -> processes().publish(id, sha256(ORDER), seen),
            "a publish that names the links revision from before the editor's link");

    assertEquals(
        ("The links of the draft changed after linksRevision %d; they are at revision %d. "
                + "Read the draft's links again before publishing them")
            .formatted(seen, seen + 1),
        refused.getMessage());
    assertEquals(BusinessProcessPublicationStatus.DRAFT, statusOf(id));
    assertEquals(List.of(), shown(processes().getLinks(id)));

    BusinessProcessLinks reread = processes().getDraftLinks(id);
    processes().publish(id, sha256(ORDER), reread.getLinksRevision());

    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(reread));
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
    assertEquals(seen + 1, processes().getDraftLinks(id).getLinksRevision());
    assertRejected(
        Response.Status.PRECONDITION_FAILED,
        () -> processes().publish(id, sha256(ORDER), seen),
        "a revision from before the publish does not match again after it");
  }

  @Test
  void thePublishersOwnLinkEdit_givesTheRevisionTheirPublishNames(TestNamespace ns) {
    UUID id = published(ns, "ownLink", ORDER).getId();
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();

    BusinessProcessLinks staged = processes().changeLinks(id, adding(link(ORDERS, table)));
    BusinessProcessLinks repeated = processes().changeLinks(id, adding(link(ORDERS, table)));
    int saved =
        processes()
            .saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER))
            .getDraft()
            .getLinksRevision();

    assertEquals(1, staged.getLinksRevision());
    assertEquals(1, repeated.getLinksRevision());
    assertEquals(1, saved);
    assertEquals(1, processes().get(id.toString(), "draft").getDraft().getLinksRevision());
    assertNull(processes().getLinks(id).getLinksRevision());

    processes().publish(id, sha256(ORDER_WITH_SHIPPING), staged.getLinksRevision());

    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
  }

  @Test
  void aPublishThatNamesNoLinksRevision_publishesTheStagedLinksAsBefore(TestNamespace ns) {
    Principal editor = user(ns);
    UUID id = createOwnedBy(ns, "noRevision", editor.reference()).getId();
    editor.processes().saveDraft(id, bytes(ORDER), null);
    EntityReference table = tableOwnedBy(ns, editor);
    editor.processes().changeLinks(id, adding(link(ORDERS, table)));

    processes().publish(id, sha256(ORDER));

    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
  }

  @Test
  void aBusinessProcessWithoutDraft_cannotBePublished(TestNamespace ns) {
    BusinessProcess process = create(ns, "nothing");

    OpenMetadataException refused =
        assertBadRequest(() -> processes().publish(process.getId(), null), "nothing to publish");

    assertEquals(
        "Business process '%s' has no draft".formatted(process.getName()), refused.getMessage());
  }

  @Test
  void publicationStatus_followsTheDraftAndItsLinks(TestNamespace ns) {
    UUID id = create(ns, "status").getId();
    EntityReference table = ShortStackFactory.table(ns).getEntityReference();
    assertEquals(BusinessProcessPublicationStatus.DRAFT, statusOf(id));

    processes().saveDraft(id, bytes(ORDER), null);
    assertEquals(BusinessProcessPublicationStatus.DRAFT, statusOf(id));

    processes().publish(id, sha256(ORDER));
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, statusOf(id));

    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    assertEquals(BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES, statusOf(id));

    processes().publish(id, sha256(ORDER_WITH_SHIPPING));
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, statusOf(id));

    processes().changeLinks(id, adding(link("orders", table)));
    assertEquals(BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES, statusOf(id));

    BusinessProcess linksPublished = processes().publish(id, sha256(ORDER_WITH_SHIPPING));
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, statusOf(id));
    assertEquals(3, linksPublished.getDocument().getRevision());
    assertEquals(
        changes(new Counts(0, 0, 0), new Counts(0, 0, 0)),
        linksPublished.getDocument().getChanges());
  }

  @Test
  void anEditorWhoOwnsNothing_cannotPublish(TestNamespace ns) {
    UUID id = create(ns, "editor").getId();
    Principal editor = editor(ns);
    editor.processes().saveDraft(id, bytes(ORDER), null);

    OpenMetadataException refused =
        assertForbidden(
            () -> editor.processes().publish(id, sha256(ORDER)), "EditAll is not enough");

    assertEquals(PUBLISH_RULE, refused.getMessage());
    assertEquals(BusinessProcessPublicationStatus.DRAFT, statusOf(id));
  }

  @Test
  void anOwner_publishes(TestNamespace ns) {
    Principal owner = user(ns);

    assertPublishes(owner, createOwnedBy(ns, "owned", owner.reference()));
  }

  @Test
  void aMemberOfAnOwningTeam_publishes(TestNamespace ns) {
    Team team = team(ns);
    Principal member = memberOf(ns, team);

    assertPublishes(member, createOwnedBy(ns, "teamOwned", team.getEntityReference()));
  }

  @Test
  void anOwnerOfTheDomain_publishes(TestNamespace ns) {
    Principal domainOwner = user(ns);
    Domain domain =
        ns.trackRoot(
            Entity.DOMAIN,
            SdkClients.adminClient()
                .domains()
                .create(
                    new CreateDomain()
                        .withName("bp_domain_" + ns.uniqueShortId())
                        .withDomainType(CreateDomain.DomainType.AGGREGATE)
                        .withDescription("A domain whose owner publishes its business processes")
                        .withOwners(List.of(domainOwner.reference()))));
    CreateBusinessProcess inDomain =
        new CreateBusinessProcess()
            .withName(ns.prefix("inDomain"))
            .withDomains(List.of(domain.getFullyQualifiedName()));

    assertPublishes(domainOwner, processes().create(inDomain));
  }

  private static void assertPublishes(Principal publisher, BusinessProcess process) {
    processes().saveDraft(process.getId(), bytes(ORDER), null);

    BusinessProcess published = publisher.processes().publish(process.getId(), sha256(ORDER));

    assertEquals(1, published.getDocument().getRevision());
    assertEquals(publisher.user().getName(), published.getUpdatedBy());
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, statusOf(process.getId()));
  }

  @Test
  void aMetadataEdit_keepsThePublishedDocument(TestNamespace ns) {
    Principal owner = user(ns);
    BusinessProcess process = createOwnedBy(ns, "edited", owner.reference());
    UUID id = process.getId();
    processes().saveDraft(id, bytes(ORDER), null);
    BusinessProcess published = processes().publish(id, sha256(ORDER));

    BusinessProcess sameSession = processes().patch(id, setting(DESCRIPTION, "Handles an order"));
    BusinessProcess otherUser =
        owner.processes().patch(id, setting(DESCRIPTION, "Handles one order"));

    assertEquals("Handles one order", otherUser.getDescription());
    BusinessProcess read = processes().get(id.toString(), "document,publicationStatus");
    assertEquals(published.getDocument(), read.getDocument());
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, read.getPublicationStatus());
    assertArrayEquals(bytes(ORDER), processes().getDocument(id, sameSession.getVersion()));
    assertArrayEquals(bytes(ORDER), processes().getDocument(id, otherUser.getVersion()));
    assertNotFound(() -> processes().getDocument(id, 0.1), "version 0.1 had no document");
  }

  @Test
  void aPatchOfTheDocumentField_changesNothing(TestNamespace ns) {
    BusinessProcess published = published(ns, "patched", ORDER);
    UUID id = published.getId();

    BusinessProcess patched = processes().patch(id, setting("/document/sha256", "deadbeef"));

    assertEquals(published.getVersion(), patched.getVersion());
    assertEquals(published.getDocument(), processes().get(id.toString(), DOCUMENT).getDocument());
    assertArrayEquals(bytes(ORDER), processes().getDocument(id));
  }

  @Test
  void thePublishedDocument_isADownloadABrowserWillNotRun(TestNamespace ns)
      throws IOException, InterruptedException {
    BusinessProcess published = published(ns, "download", ORDER);
    String fileName = published.getName() + ".bpmn";
    URI document =
        URI.create(
            "%s/v1/businessProcesses/%s/document"
                .formatted(SdkClients.getServerUrl(), published.getId()));
    HttpRequest request =
        HttpRequest.newBuilder(document)
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .GET()
            .build();

    HttpResponse<byte[]> response;
    try (HttpClient http = HttpClient.newHttpClient()) {
      response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    HttpHeaders headers = response.headers();
    assertEquals(200, response.statusCode());
    assertArrayEquals(bytes(ORDER), response.body());
    assertEquals(Optional.of("\"" + sha256(ORDER) + "\""), headers.firstValue("ETag"));
    assertEquals(Optional.of("application/xml"), headers.firstValue("Content-Type"));
    assertEquals(
        Optional.of("attachment; filename=\"%1$s\"; filename*=UTF-8''%1$s".formatted(fileName)),
        headers.firstValue("Content-Disposition"));
    assertEquals(List.of("nosniff"), headers.allValues("X-Content-Type-Options"));
    assertEquals(List.of("sandbox"), headers.allValues("Content-Security-Policy"));
  }

  /** A table that {@code owner} owns, so they may link to it. */
  private static EntityReference tableOwnedBy(TestNamespace ns, Principal owner) {
    Table table = ShortStackFactory.table(ns);
    return SdkClients.adminClient()
        .tables()
        .update(table.getId().toString(), table.withOwners(List.of(owner.reference())))
        .getEntityReference();
  }

  private static BusinessProcessIssue issue(Code code, String elementId, String message) {
    return new BusinessProcessIssue()
        .withSeverity(Severity.ERROR)
        .withCode(code)
        .withElementId(elementId)
        .withMessage(message);
  }

  private record Counts(int added, int removed, int changed) {}

  private static BusinessProcessDocumentChanges changes(Counts elements, Counts flows) {
    return new BusinessProcessDocumentChanges()
        .withElementsAdded(elements.added())
        .withElementsRemoved(elements.removed())
        .withElementsChanged(elements.changed())
        .withFlowsAdded(flows.added())
        .withFlowsRemoved(flows.removed())
        .withFlowsChanged(flows.changed());
  }

  private static List<String> names(List<FieldChange> changes) {
    return changes.stream().map(FieldChange::getName).toList();
  }
}
