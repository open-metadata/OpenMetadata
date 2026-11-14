package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITHOUT_STORE;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITH_SHIPPING;
import static org.openmetadata.it.tests.BusinessProcessFixtures.adding;
import static org.openmetadata.it.tests.BusinessProcessFixtures.bytes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.create;
import static org.openmetadata.it.tests.BusinessProcessFixtures.createOwnedBy;
import static org.openmetadata.it.tests.BusinessProcessFixtures.drafted;
import static org.openmetadata.it.tests.BusinessProcessFixtures.extensionsOf;
import static org.openmetadata.it.tests.BusinessProcessFixtures.link;
import static org.openmetadata.it.tests.BusinessProcessFixtures.linkRowsOf;
import static org.openmetadata.it.tests.BusinessProcessFixtures.process;
import static org.openmetadata.it.tests.BusinessProcessFixtures.processes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.published;
import static org.openmetadata.it.tests.BusinessProcessFixtures.publishedLinkedTo;
import static org.openmetadata.it.tests.BusinessProcessFixtures.removing;
import static org.openmetadata.it.tests.BusinessProcessFixtures.sha256;
import static org.openmetadata.it.tests.BusinessProcessFixtures.shown;
import static org.openmetadata.it.tests.BusinessProcessFixtures.signedIn;
import static org.openmetadata.it.tests.BusinessProcessFixtures.statusOf;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;
import static org.openmetadata.it.util.ApiAssertions.assertNotFound;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.tests.BusinessProcessFixtures.Principal;
import org.openmetadata.it.tests.BusinessProcessFixtures.Shown;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.BusinessProcessDraft;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.api.data.BusinessProcessLinkTarget;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.api.data.BusinessProcessUsageList;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessIssue;
import org.openmetadata.schema.type.BusinessProcessIssue.Code;
import org.openmetadata.schema.type.BusinessProcessIssue.Severity;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.schema.type.BusinessProcessRestrictedLinks;
import org.openmetadata.schema.type.BusinessProcessStep;
import org.openmetadata.schema.type.BusinessProcessStep.Access;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.services.governance.BusinessProcessService;
import org.openmetadata.service.Entity;

/** Links from a diagram's elements to catalog entities: staged in the draft, public on publish. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class BusinessProcessLinksIT {
  private static final String ORDERS = "orders";
  private static final int FIRST_PAGE = 25;

  @Test
  void aDraftLink_becomesPublicWithThePublish(TestNamespace ns) {
    EntityReference table = table(ns);
    BusinessProcess process = published(ns, "staged", ORDER);
    UUID id = process.getId();
    List<Shown> toTheTable = List.of(Shown.of(ORDERS, table.getId()));

    BusinessProcessLinks staged = processes().changeLinks(id, adding(link(ORDERS, table)));

    assertEquals(toTheTable, shown(staged));
    assertEquals(
        table.getFullyQualifiedName(),
        staged.getLinks().getFirst().getEntity().getFullyQualifiedName());
    assertTrue(
        staged
            .getLinkTargets()
            .contains(
                new BusinessProcessLinkTarget()
                    .withKind("callActivity")
                    .withEntityTypes(List.of(Entity.BUSINESS_PROCESS))));
    assertEquals(toTheTable, shown(processes().getDraftLinks(id)));
    assertEquals(List.of(), shown(processes().getLinks(id)));
    assertEquals(0, usagesOf(table).getTotal());
    assertEquals(BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES, statusOf(id));

    processes().publish(id, sha256(ORDER));

    assertEquals(toTheTable, shown(processes().getLinks(id)));
    BusinessProcessUsageList usages = usagesOf(table);
    BusinessProcessUsage usage = usages.getData().getFirst();
    assertEquals(1, usages.getTotal());
    assertEquals(id, usage.getBusinessProcess().getId());
    assertEquals(process.getName(), usage.getBusinessProcess().getName());
    assertEquals(List.of(ORDERS), usage.getElementIds());
    assertEquals(List.of(step("check", "Check order", Access.READS)), usage.getSteps());
    assertEquals(1, usage.getStepCount());
  }

  @Test
  void aRemovedLink_staysPublicUntilThePublish(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "removed", table).getId();

    BusinessProcessLinks staged = processes().changeLinks(id, removing(link(ORDERS, table)));

    assertEquals(List.of(), shown(staged));
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
    assertEquals(1, usagesOf(table).getTotal());

    processes().publish(id, sha256(ORDER));

    assertEquals(List.of(), shown(processes().getLinks(id)));
    assertEquals(0, usagesOf(table).getTotal());
  }

  @Test
  void aLinkEditThatChangesNothing_leavesTheDraftAsItWas(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "repeated", table).getId();
    BusinessProcessDraftSummary before = processes().get(id.toString(), "draft").getDraft();

    processes().changeLinks(id, adding(link(ORDERS, table)));
    processes().changeLinks(id, removing(link("check", table)));

    assertEquals(before, processes().get(id.toString(), "draft").getDraft());
    assertEquals(BusinessProcessPublicationStatus.PUBLISHED, statusOf(id));
  }

  @Test
  void withoutEditLineageOnTheLinkedEntity_403(TestNamespace ns) {
    EntityReference table = table(ns);
    Principal owner =
        signedIn(
            DenyPolicyPrincipals.userDeniedWhen(
                "bp_" + ns.uniqueShortId(), Entity.TABLE, MetadataOperation.EDIT_LINEAGE, null));
    UUID id = createOwnedBy(ns, "noLineage", owner.reference()).getId();
    owner.processes().saveDraft(id, bytes(ORDER), null);
    BusinessProcessElementLink toTheTable = link(ORDERS, table);

    OpenMetadataException refused =
        assertForbidden(
            () -> owner.processes().changeLinks(id, adding(toTheTable)), "adding a link");

    assertTrue(refused.getMessage().contains("EditLineage"), refused.getMessage());
    assertEquals(List.of(), shown(processes().getDraftLinks(id)));
    processes().changeLinks(id, adding(toTheTable));
    assertForbidden(
        () -> owner.processes().changeLinks(id, removing(toTheTable)), "removing a link");
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getDraftLinks(id)));
  }

  @Test
  void aLinkTheDraftCannotCarry_400(TestNamespace ns) {
    EntityReference table = table(ns);
    BusinessProcess process = drafted(ns, "refused", ORDER);
    UUID id = process.getId();

    assertRefused(id, link("missing", table), "Element 'missing' is not in the draft");
    assertRefused(id, link("start", table), "Element 'start' (startEvent) cannot carry links");
    assertRefused(
        id,
        link("check", process.getEntityReference()),
        "Element 'check' (task) links to "
            + "[apiEndpoint, container, dashboard, dashboardDataModel, file"
            + ", mlmodel, pipeline, searchIndex, spreadsheet, storedProcedure, table, topic, worksheet], not to 'businessProcess'");
    assertEquals(List.of(), shown(processes().getDraftLinks(id)));
  }

  @Test
  void aChangeNamingMoreThanAThousandLinks_400(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = drafted(ns, "toomany", ORDER).getId();
    BusinessProcessLinkChange tooMany =
        new BusinessProcessLinkChange()
            .withAdd(IntStream.range(0, 1_001).mapToObj(index -> link("check", table)).toList());

    OpenMetadataException refused =
        assertBadRequest(() -> processes().changeLinks(id, tooMany), "1001 links in one change");

    assertEquals(
        "A change may add and remove at most 1000 links; this one names 1001",
        refused.getMessage());
  }

  /**
   * The cap is checked before any linked entity is: an editor who may not edit the lineage of
   * these tables, and would be refused for each of them, is told about the cap first.
   */
  @Test
  void aChangeOverTheCap_isRefusedBeforeAnyLinkedEntityIsChecked(TestNamespace ns) {
    Principal editor =
        signedIn(
            DenyPolicyPrincipals.userDeniedWhen(
                "bp_" + ns.uniqueShortId(), Entity.TABLE, MetadataOperation.EDIT_LINEAGE, null));
    UUID id = createOwnedBy(ns, "capFirst", editor.reference()).getId();
    editor.processes().saveDraft(id, bytes(ORDER), null);
    BusinessProcessLinkChange tooMany =
        new BusinessProcessLinkChange()
            .withAdd(
                IntStream.range(0, 1_001)
                    .mapToObj(
                        index ->
                            link(
                                ORDERS,
                                new EntityReference()
                                    .withId(UUID.randomUUID())
                                    .withType(Entity.TABLE)))
                    .toList());

    OpenMetadataException refused =
        assertBadRequest(
            () -> editor.processes().changeLinks(id, tooMany), "1001 links in one change");

    assertEquals(
        "A change may add and remove at most 1000 links; this one names 1001",
        refused.getMessage());
    assertEquals(List.of(), shown(processes().getDraftLinks(id)));
  }

  private static void assertRefused(UUID id, BusinessProcessElementLink link, String reason) {
    OpenMetadataException refused =
        assertBadRequest(() -> processes().changeLinks(id, adding(link)), reason);
    assertEquals(reason, refused.getMessage());
  }

  @Test
  void aBusinessProcessWithoutDraft_takesNoLinks_400(TestNamespace ns) {
    BusinessProcess process = create(ns, "undrafted");

    OpenMetadataException refused =
        assertBadRequest(
            () -> processes().changeLinks(process.getId(), adding(link(ORDERS, table(ns)))),
            "a link without a draft");

    assertEquals(
        "Business process '%s' has no draft".formatted(process.getName()), refused.getMessage());
  }

  @Test
  void aLinkToAnEntityThatDoesNotExist_404(TestNamespace ns) {
    UUID id = drafted(ns, "unknown", ORDER).getId();
    EntityReference missing =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);

    OpenMetadataException refused =
        assertNotFound(
            () -> processes().changeLinks(id, adding(link(ORDERS, missing))), "an unknown table");

    assertEquals(
        "table instance for %s not found".formatted(missing.getId()), refused.getMessage());
  }

  @Test
  void aLinkToATableTheCallerCannotView_isOnlyCounted(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "restricted", table).getId();
    BusinessProcessService withoutTables = clientDeniedViewOf(ns, Entity.TABLE);

    BusinessProcessLinks links = withoutTables.getLinks(id);

    assertEquals(List.of(), links.getLinks());
    assertEquals(1, links.getHiddenLinks());
    assertEquals(
        List.of(new BusinessProcessRestrictedLinks().withElementId(ORDERS).withCount(1)),
        links.getRestricted());
    assertForbidden(
        () -> withoutTables.getLinkedTo(Entity.TABLE, table.getId(), FIRST_PAGE),
        "the usages of a table the caller cannot view");
    BusinessProcessLinks all = processes().getLinks(id);
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(all));
    assertEquals(0, all.getHiddenLinks());
    assertEquals(List.of(), all.getRestricted());
  }

  @Test
  void linkedTo_listsOnlyBusinessProcessesTheCallerMayView(TestNamespace ns) {
    EntityReference table = table(ns);
    publishedLinkedTo(ns, "unseen", table);
    BusinessProcessService withoutProcesses = clientDeniedViewOf(ns, Entity.BUSINESS_PROCESS);

    BusinessProcessUsageList usages =
        withoutProcesses.getLinkedTo(Entity.TABLE, table.getId(), FIRST_PAGE);

    assertEquals(0, usages.getTotal());
    assertEquals(List.of(), usages.getData());
    assertEquals(1, usagesOf(table).getTotal());
  }

  @Test
  void aLinkToASoftDeletedTable_isFlaggedUntilTheTableIsRestored(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "flagged", table).getId();
    List<Shown> toTheDeletedTable = List.of(new Shown(ORDERS, table.getId(), false, true));

    SdkClients.adminClient().tables().delete(table.getId());

    assertEquals(toTheDeletedTable, shown(processes().getLinks(id)));
    assertEquals(toTheDeletedTable, shown(processes().getDraftLinks(id)));
    assertEquals(
        List.of(warning(Code.DELETED_ASSET, "Element 'orders' links to a deleted asset")),
        processes().getDraft(id).getIssues());

    SdkClients.adminClient().tables().restore(table.getId());

    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
    assertEquals(List.of(), processes().getDraft(id).getIssues());
  }

  @Test
  void aLinkToASoftDeletedTable_canBeRemovedAndNotAdded(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "unlinked", table).getId();
    SdkClients.adminClient().tables().delete(table.getId());

    BusinessProcessLinks removed = processes().changeLinks(id, removing(link(ORDERS, table)));

    assertEquals(List.of(), shown(removed));
    assertNotFound(
        () -> processes().changeLinks(id, adding(link(ORDERS, table))),
        "a link to a deleted table");
  }

  @Test
  void aLinkWhoseElementLeftTheDraft_isDanglingAndCanBeRemoved(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "dangling", table).getId();

    BusinessProcessDraft saved =
        processes().saveDraft(id, bytes(ORDER_WITHOUT_STORE), sha256(ORDER));

    assertEquals(
        List.of(
            warning(
                Code.DANGLING_LINK, "A link names element 'orders', which is not in the draft")),
        saved.getIssues());
    assertEquals(
        List.of(new Shown(ORDERS, table.getId(), true, false)),
        shown(processes().getDraftLinks(id)));
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));

    BusinessProcessLinks removed = processes().changeLinks(id, removing(link(ORDERS, table)));

    assertEquals(List.of(), shown(removed));
    assertEquals(List.of(), processes().getDraft(id).getIssues());
  }

  @Test
  void aSoftDeletedBusinessProcess_leavesLinkedToUntilItIsRestored(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "softDeleted", table).getId();

    processes().delete(id);

    assertEquals(0, usagesOf(table).getTotal());
    assertArrayEquals(bytes(ORDER), processes().getDocument(id));
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
    assertNotFound(
        () -> processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER)),
        "a draft save on a deleted business process");

    processes().restore(id);

    assertEquals(1, usagesOf(table).getTotal());
    assertEquals(List.of(Shown.of(ORDERS, table.getId())), shown(processes().getLinks(id)));
  }

  @Test
  void aHardDelete_removesTheDocumentsTheDraftAndTheLinks(TestNamespace ns) {
    EntityReference table = table(ns);
    UUID id = publishedLinkedTo(ns, "hardDeleted", table).getId();
    processes().saveDraft(id, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));
    assertEquals(
        List.of(
            "businessProcess.currentDocument",
            "businessProcess.document." + sha256(ORDER),
            "businessProcess.draft",
            "businessProcess.draftDocument",
            "businessProcess.version.0.1"),
        extensionsOf(id));
    assertEquals(1, linkRowsOf(id));

    processes().delete(id.toString(), Map.of("hardDelete", "true"));

    assertEquals(List.of(), extensionsOf(id));
    assertEquals(0, linkRowsOf(id));
    assertEquals(0, usagesOf(table).getTotal());
  }

  @Test
  void aCallActivity_linksToTheBusinessProcessItCalls(TestNamespace ns) {
    BusinessProcess called = create(ns, "called");
    String calling =
        process(
            """
            <startEvent id="start"/>
            <callActivity id="call" name="Ship order"/>
            <endEvent id="end"/>
            <sequenceFlow id="f1" sourceRef="start" targetRef="call"/>
            <sequenceFlow id="f2" sourceRef="call" targetRef="end"/>
            """);
    UUID id = drafted(ns, "calling", calling).getId();
    processes().changeLinks(id, adding(link("call", called.getEntityReference())));
    processes().publish(id, sha256(calling));

    BusinessProcessUsageList usages =
        processes().getLinkedTo(Entity.BUSINESS_PROCESS, called.getId(), FIRST_PAGE);

    assertEquals(1, usages.getTotal());
    assertEquals(id, usages.getData().getFirst().getBusinessProcess().getId());
    assertEquals(
        List.of(step("call", "Ship order", Access.CALLS)), usages.getData().getFirst().getSteps());
  }

  private static EntityReference table(TestNamespace ns) {
    return ShortStackFactory.table(ns).getEntityReference();
  }

  private static BusinessProcessUsageList usagesOf(EntityReference table) {
    return processes().getLinkedTo(Entity.TABLE, table.getId(), FIRST_PAGE);
  }

  /** Signs in as someone who may view everything but the entities of one type. */
  private static BusinessProcessService clientDeniedViewOf(TestNamespace ns, String entityType) {
    return DenyPolicyPrincipals.clientDenied(
            "bp_" + ns.uniqueShortId(), entityType, MetadataOperation.VIEW_BASIC)
        .businessProcesses();
  }

  private static BusinessProcessStep step(String id, String name, Access access) {
    return new BusinessProcessStep().withId(id).withName(name).withAccess(access);
  }

  private static BusinessProcessIssue warning(Code code, String message) {
    return new BusinessProcessIssue()
        .withSeverity(Severity.WARNING)
        .withCode(code)
        .withElementId(ORDERS)
        .withMessage(message);
  }
}
