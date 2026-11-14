package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.definitions;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.graph;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.parse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.api.data.BusinessProcessUsageList;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessRestrictedLinks;
import org.openmetadata.schema.type.BusinessProcessStep;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.businessprocess.ElementLinks.Key;
import org.openmetadata.service.businessprocess.ElementLinks.Row;
import org.openmetadata.service.businessprocess.ElementLinks.Scope;
import org.openmetadata.service.businessprocess.ElementLinks.Target;

class ElementLinksTest {
  private static final UUID ORDERS = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID INVOICES = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final Target ORDERS_TABLE = new Target(ORDERS, "table");
  private static final Target INVOICES_TABLE = new Target(INVOICES, "table");
  private static final String STORE_READ_BY_TWO_TASKS =
      "<dataStoreReference id=\"store\"/>"
          + "<task id=\"read\" name=\"Read orders\"><dataInputAssociation id=\"i\">"
          + "<sourceRef>store</sourceRef></dataInputAssociation></task>"
          + "<task id=\"write\"><dataOutputAssociation id=\"o\">"
          + "<targetRef>store</targetRef></dataOutputAssociation></task>";

  private static Key key(String elementId, UUID entityId) {
    return new Key(elementId, entityId, "table");
  }

  private static EntityReference table(UUID id, String fullyQualifiedName) {
    return new EntityReference()
        .withId(id)
        .withType("table")
        .withFullyQualifiedName(fullyQualifiedName);
  }

  private static Row publishedRow(String... elementIds) {
    return new Row(List.of(elementIds), List.of(elementIds), List.of(), 0);
  }

  private static BusinessProcessElementLink link(String elementId, EntityReference entity) {
    return new BusinessProcessElementLink().withElementId(elementId).withEntity(entity);
  }

  @Test
  void stagingAddsAndRemovesElementIdsPerLinkedEntityAndKeepsWhatIsPublic() {
    Map<Target, Row> rows = Map.of(ORDERS_TABLE, publishedRow("a", "b"));

    assertEquals(
        Map.of(
            ORDERS_TABLE,
            new Row(List.of("a", "c"), List.of("a", "b"), List.of(), 0),
            INVOICES_TABLE,
            new Row(List.of("a"), List.of(), List.of(), 0)),
        ElementLinks.stage(
            rows, List.of(key("c", ORDERS), key("a", INVOICES)), List.of(key("b", ORDERS))));
  }

  @Test
  void stagingALinkThatIsThereOrRemovingOneThatIsNotChangesNothing() {
    Map<Target, Row> rows = Map.of(ORDERS_TABLE, publishedRow("a"));

    assertEquals(
        Map.of(), ElementLinks.stage(rows, List.of(key("a", ORDERS)), List.of(key("z", ORDERS))));
  }

  @Test
  void aLinkNamedInBothListsEndsUpRemoved() {
    Map<Target, Row> rows = Map.of(ORDERS_TABLE, publishedRow("a"));

    assertEquals(
        Map.of(ORDERS_TABLE, new Row(List.of(), List.of("a"), List.of(), 0)),
        ElementLinks.stage(rows, List.of(key("a", ORDERS)), List.of(key("a", ORDERS))));
    assertEquals(
        Map.of(), ElementLinks.stage(rows, List.of(key("n", ORDERS)), List.of(key("n", ORDERS))));
  }

  @Test
  void aStagedRowKeepsWhatIsPublicUntilItIsPublished() {
    BpmnGraph graph = graph(STORE_READ_BY_TWO_TASKS);

    Row staged = Row.EMPTY.staged(Set.of("store"));
    Row published = staged.published(graph.index());

    assertEquals(new Row(List.of("store"), List.of(), List.of(), 0), staged);
    assertTrue(staged.hasUnpublishedEdit());
    assertEquals(
        new Row(
            List.of("store"),
            List.of("store"),
            List.of(
                new BusinessProcessStep()
                    .withId("read")
                    .withName("Read orders")
                    .withAccess(BusinessProcessStep.Access.READS),
                new BusinessProcessStep()
                    .withId("write")
                    .withName("write")
                    .withAccess(BusinessProcessStep.Access.WRITES)),
            2),
        published);
    assertFalse(published.hasUnpublishedEdit());
    assertEquals(List.of("store"), published.elementIds(Scope.PUBLISHED));
    assertEquals(List.of(), staged.elementIds(Scope.PUBLISHED));
    assertEquals(List.of("store"), staged.elementIds(Scope.DRAFT));
  }

  @Test
  void publishingARemovalEmptiesTheRow() {
    Row removed = new Row(List.of("store"), List.of("store"), List.of(), 0).staged(Set.of());

    assertTrue(removed.hasUnpublishedEdit());
    assertFalse(removed.holdsNothing());
    assertTrue(removed.published(graph(STORE_READ_BY_TWO_TASKS).index()).holdsNothing());
  }

  private static final String POOL_WITH_A_NESTED_LANE =
      "<dataStore id=\"store\" name=\"Orders\"/>"
          + "<collaboration id=\"c\"><participant id=\"pool\" name=\"Sales\" processRef=\"p\"/>"
          + "</collaboration><process id=\"p\"><laneSet id=\"ls\"><lane id=\"outer\" name=\"Ops\">"
          + "<flowNodeRef>start</flowNodeRef><flowNodeRef>check</flowNodeRef>"
          + "<flowNodeRef>ship</flowNodeRef><flowNodeRef>record</flowNodeRef>"
          + "<childLaneSet id=\"cls\"><lane id=\"inner\" name=\"Clerks\">"
          + "<flowNodeRef>check</flowNodeRef><flowNodeRef>record</flowNodeRef>"
          + "</lane></childLaneSet></lane></laneSet>"
          + "<dataStoreReference id=\"storeRef\" dataStoreRef=\"store\"/>"
          + "<startEvent id=\"start\"/>"
          + "<task id=\"check\" name=\"Check order\"><dataInputAssociation id=\"in\">"
          + "<sourceRef>storeRef</sourceRef></dataInputAssociation></task>"
          + "<callActivity id=\"ship\" name=\"Ship\" calledElement=\"tns:shipping\"/>"
          + "<task id=\"record\" name=\"Record shipment\"><dataOutputAssociation id=\"out\">"
          + "<targetRef>storeRef</targetRef></dataOutputAssociation></task>"
          + "<endEvent id=\"end\"/></process>";

  private static BusinessProcessStep step(
      String id, String name, BusinessProcessStep.Access access) {
    return new BusinessProcessStep().withId(id).withName(name).withAccess(access);
  }

  @Test
  void aPublishedRowListsItsStepsInTheOrderOfItsLinksThenOfTheDocumentEachOnce() {
    BpmnGraph graph = parse(definitions(POOL_WITH_A_NESTED_LANE)).graph();
    List<String> links = List.of("check", "inner", "pool", "ship", "storeRef");

    Row published = Row.EMPTY.staged(links).published(graph.index());

    assertEquals(
        new Row(
            links,
            links,
            List.of(
                step("check", "Check order", BusinessProcessStep.Access.RUNS),
                step("check", "Check order", BusinessProcessStep.Access.PERFORMS),
                step("record", "Record shipment", BusinessProcessStep.Access.PERFORMS),
                step("start", "start", BusinessProcessStep.Access.PERFORMS),
                step("ship", "Ship", BusinessProcessStep.Access.PERFORMS),
                step("end", "end", BusinessProcessStep.Access.PERFORMS),
                step("ship", "Ship", BusinessProcessStep.Access.CALLS),
                step("check", "Check order", BusinessProcessStep.Access.READS),
                step("record", "Record shipment", BusinessProcessStep.Access.WRITES)),
            9),
        published);
  }

  @Test
  void twoElementsSharingAnIdAreOneStepNamedByTheFirst() {
    BpmnGraph graph =
        graph(
            "<laneSet id=\"ls\"><lane id=\"lane\"><flowNodeRef>s</flowNodeRef>"
                + "<flowNodeRef>t</flowNodeRef><flowNodeRef>e</flowNodeRef></lane></laneSet>"
                + "<startEvent id=\"s\" name=\"Order received\"/>"
                + "<startEvent id=\"s\" name=\"Order resent\"/>"
                + "<task id=\"t\" name=\"Pick\"/><endEvent id=\"e\"/>");

    Row published = Row.EMPTY.staged(List.of("lane")).published(graph.index());

    assertEquals(
        List.of(
            step("s", "Order received", BusinessProcessStep.Access.PERFORMS),
            step("t", "Pick", BusinessProcessStep.Access.PERFORMS),
            step("e", "e", BusinessProcessStep.Access.PERFORMS)),
        published.steps());
    assertEquals(3, published.stepCount());
    assertEquals(3, graph.stepCount());
  }

  @Test
  void aSharedIdStepStillCountsForThePoolOfItsLaterElement() {
    BpmnGraph graph =
        parse(
                definitions(
                    "<collaboration id=\"c\"><participant id=\"sales\" processRef=\"pa\"/>"
                        + "<participant id=\"warehouse\" processRef=\"pb\"/></collaboration>"
                        + "<process id=\"pa\"><startEvent id=\"s\" name=\"Sales starts\"/></process>"
                        + "<process id=\"pb\"><startEvent id=\"s\" name=\"Warehouse starts\"/>"
                        + "<task id=\"ship\" name=\"Ship\"/></process>"))
            .graph();

    assertEquals(
        List.of(
            step("s", "Sales starts", BusinessProcessStep.Access.PERFORMS),
            step("ship", "Ship", BusinessProcessStep.Access.PERFORMS)),
        Row.EMPTY.staged(List.of("warehouse")).published(graph.index()).steps());
  }

  @Test
  void aSharedIdStepStillCountsForTheDataItsLaterElementReadsInDocumentOrder() {
    BpmnGraph graph =
        graph(
            "<dataObject id=\"do\"/><dataObjectReference id=\"dor\" dataObjectRef=\"do\"/>"
                + "<intermediateThrowEvent id=\"ev\" name=\"Notify A\"/>"
                + "<task id=\"check\" name=\"Check\"><dataInputAssociation id=\"i1\">"
                + "<sourceRef>dor</sourceRef></dataInputAssociation></task>"
                + "<intermediateThrowEvent id=\"ev\" name=\"Notify B\"><dataInputAssociation id=\"i2\">"
                + "<sourceRef>dor</sourceRef></dataInputAssociation></intermediateThrowEvent>");

    assertEquals(
        List.of(
            step("ev", "Notify A", BusinessProcessStep.Access.READS),
            step("check", "Check", BusinessProcessStep.Access.READS)),
        Row.EMPTY.staged(List.of("dor")).published(graph.index()).steps());
  }

  @Test
  void aPublishedRowKeepsTheFirstStepsOfItsLinksInOrderAndCountsEveryStep() {
    String early =
        IntStream.range(0, 20)
            .mapToObj(i -> "<flowNodeRef>early" + i + "</flowNodeRef>")
            .collect(Collectors.joining());
    String late =
        IntStream.range(0, 20)
            .mapToObj(i -> "<flowNodeRef>late" + i + "</flowNodeRef>")
            .collect(Collectors.joining());
    String tasks =
        IntStream.range(0, 20)
                .mapToObj(i -> "<task id=\"early" + i + "\"/>")
                .collect(Collectors.joining())
            + IntStream.range(0, 20)
                .mapToObj(i -> "<task id=\"late" + i + "\"/>")
                .collect(Collectors.joining());
    BpmnGraph graph =
        graph(
            "<laneSet id=\"ls\"><lane id=\"a\">"
                + late
                + "</lane><lane id=\"b\">"
                + early
                + "</lane></laneSet>"
                + tasks);

    Row published = Row.EMPTY.staged(List.of("b", "a")).published(graph.index());

    List<BusinessProcessStep> expected = new ArrayList<>();
    IntStream.range(0, 20)
        .forEach(
            i -> expected.add(step("late" + i, "late" + i, BusinessProcessStep.Access.PERFORMS)));
    IntStream.range(0, 5)
        .forEach(
            i -> expected.add(step("early" + i, "early" + i, BusinessProcessStep.Access.PERFORMS)));
    assertEquals(expected, published.steps());
    assertEquals(40, published.stepCount());
  }

  @Test
  void aPublishedRowCutsItsStepsInDocumentOrderAlsoForASharedIdStep() {
    BpmnGraph graph =
        graph(
            "<dataObject id=\"do\"/><dataObjectReference id=\"dor\" dataObjectRef=\"do\"/>"
                + "<intermediateThrowEvent id=\"ev\" name=\"Notify A\"/>"
                + IntStream.range(0, 30)
                    .mapToObj(i -> "<task id=\"t" + i + "\">" + readsDor("in" + i) + "</task>")
                    .collect(Collectors.joining())
                + "<intermediateThrowEvent id=\"ev\" name=\"Notify B\">"
                + readsDor("inEv")
                + "</intermediateThrowEvent>");

    Row published = Row.EMPTY.staged(List.of("dor")).published(graph.index());

    List<BusinessProcessStep> expected = new ArrayList<>();
    expected.add(step("ev", "Notify A", BusinessProcessStep.Access.READS));
    IntStream.range(0, 24)
        .forEach(i -> expected.add(step("t" + i, "t" + i, BusinessProcessStep.Access.READS)));
    assertEquals(expected, published.steps());
    assertEquals(31, published.stepCount());
  }

  private static String readsDor(String associationId) {
    return "<dataInputAssociation id=\""
        + associationId
        + "\"><sourceRef>dor</sourceRef></dataInputAssociation>";
  }

  @Test
  void aRowIsStoredAsTheContractNamesItsKeys() {
    Row row = Row.EMPTY.staged(List.of("b", "a"));

    assertEquals(
        JsonUtils.readTree(
            "{\"draft\":[\"a\",\"b\"],\"elementIds\":[],\"steps\":[],\"stepCount\":0}"),
        JsonUtils.readTree(JsonUtils.pojoToJson(row)));
    assertEquals(row, Row.read(JsonUtils.pojoToJson(row)));
    assertEquals(Row.EMPTY, Row.read(null));
    assertEquals(
        new Row(List.of(), List.of("a"), List.of(), 0), Row.read("{\"elementIds\":[\"a\"]}"));
  }

  @Test
  void aLinkIsValidOnlyOnAnElementOfTheDraftThatMayLinkToThatType() {
    BpmnGraph graph = graph(STORE_READ_BY_TWO_TASKS + "<startEvent id=\"s\"/>");

    ElementLinks.validate(graph, List.of(key("store", ORDERS)));
    assertEquals(
        "Element 'gone' is not in the draft",
        assertThrows(
                IllegalArgumentException.class,
                () -> ElementLinks.validate(graph, List.of(key("gone", ORDERS))))
            .getMessage());
    assertEquals(
        "Element 's' (startEvent) cannot carry links",
        assertThrows(
                IllegalArgumentException.class,
                () -> ElementLinks.validate(graph, List.of(key("s", ORDERS))))
            .getMessage());
    ElementLinks.validate(graph, List.of(key("read", ORDERS)));
    assertEquals(
        "Element 'read' (task) links to "
            + "[apiEndpoint, container, dashboard, dashboardDataModel, file"
            + ", mlmodel, pipeline, searchIndex, spreadsheet, storedProcedure, table, topic, worksheet], not to 'user'",
        assertThrows(
                IllegalArgumentException.class,
                () -> ElementLinks.validate(graph, List.of(new Key("read", ORDERS, "user"))))
            .getMessage());
  }

  @Test
  void aTransactionAndAnAdHocSubProcessTakeTheAssetLinksOfASubProcess() {
    BpmnGraph graph =
        graph("<subProcess id=\"sub\"/><transaction id=\"tx\"/><adHocSubProcess id=\"adHoc\"/>");

    ElementLinks.validate(
        graph, List.of(key("sub", ORDERS), key("tx", ORDERS), key("adHoc", ORDERS)));
    assertEquals(
        List.of(BpmnKind.SUB_PROCESS.linkTargets(), BpmnKind.SUB_PROCESS.linkTargets()),
        List.of(BpmnKind.TRANSACTION.linkTargets(), BpmnKind.AD_HOC_SUB_PROCESS.linkTargets()));
  }

  private static final Duration SCALE_BUDGET = Duration.ofSeconds(5);

  @Test
  void validatingAndPublishingManyLinksOnALargeDraftTakesTimeInProportionToTheirNumber() {
    int tasks = 45_000;
    StringBuilder body = new StringBuilder();
    IntStream.range(0, tasks).forEach(i -> body.append("<task id=\"t" + i + "\"/>"));
    BpmnGraph graph = graph(body.toString());
    List<Key> adds =
        IntStream.range(0, tasks).mapToObj(i -> new Key("t" + i, ORDERS, "pipeline")).toList();

    assertTimeoutPreemptively(SCALE_BUDGET, () -> ElementLinks.validate(graph, adds));
    Row published =
        assertTimeoutPreemptively(
            SCALE_BUDGET,
            () ->
                new Row(adds.stream().map(Key::elementId).toList(), List.of(), List.of(), 0)
                    .published(graph.index()));
    assertEquals(tasks, published.stepCount());
    assertEquals(BpmnGraph.MAX_STEPS, published.steps().size());
  }

  @Test
  void publishingManyRowsOfALargeDraftTakesTimeInProportionToTheirNumber() {
    int tasks = 45_000;
    int linkedEntities = 2_000;
    StringBuilder body = new StringBuilder();
    IntStream.range(0, tasks).forEach(i -> body.append("<task id=\"t" + i + "\"/>"));
    BpmnGraph graph = graph(body.toString());
    Map<Target, Row> rows = new HashMap<>();
    IntStream.range(0, linkedEntities)
        .forEach(i -> rows.put(pipeline(i), Row.EMPTY.staged(List.of("t" + i))));

    Map<Target, Row> published =
        assertTimeoutPreemptively(SCALE_BUDGET, () -> ElementLinks.published(rows, graph));

    assertEquals(linkedEntities, published.size());
    assertEquals(
        new Row(
            List.of("t7"),
            List.of("t7"),
            List.of(
                new BusinessProcessStep()
                    .withId("t7")
                    .withName("t7")
                    .withAccess(BusinessProcessStep.Access.RUNS)),
            1),
        published.get(pipeline(7)));
    assertEquals(Map.of(), ElementLinks.published(published, graph));
  }

  private static Target pipeline(int index) {
    return new Target(new UUID(0, index), "pipeline");
  }

  @Test
  void aLaneOfManyNestedLanesIsExpandedOnceNotOncePerLevel() {
    int depth = 24_000;
    List<BpmnGraph.Lane> lanes = new ArrayList<>();
    lanes.add(new BpmnGraph.Lane("lane0", null, "p", null));
    IntStream.range(1, depth)
        .forEach(i -> lanes.add(new BpmnGraph.Lane("lane" + i, null, "p", "lane" + (i - 1))));
    BpmnGraph.Node inDeepest =
        new BpmnGraph.Node(
            "deep",
            null,
            BpmnKind.TASK,
            null,
            "p",
            "lane" + (depth - 1),
            null,
            null,
            null,
            List.of(),
            List.of(),
            null,
            new java.util.TreeMap<>(),
            false,
            false);
    BpmnGraph graph =
        new BpmnGraph(
            List.of(),
            List.of(),
            lanes,
            List.of(inDeepest),
            List.of(),
            List.of(),
            List.of(),
            Map.of());

    BpmnGraph.Steps steps =
        assertTimeoutPreemptively(SCALE_BUDGET, () -> graph.index().steps(List.of("lane0")));

    assertEquals(1, steps.total());
    assertEquals("deep", steps.steps().getFirst().id());
  }

  @Test
  void aChangeNamingMoreLinksThanTheCapIsRefused() {
    List<Key> adds =
        IntStream.range(0, ElementLinks.MAX_CHANGES)
            .mapToObj(i -> new Key("t" + i, ORDERS, "table"))
            .toList();

    ElementLinks.requireWithinLimit(adds, List.of());
    assertEquals(
        "A change may add and remove at most 1000 links; this one names 1001",
        assertThrows(
                IllegalArgumentException.class,
                () -> ElementLinks.requireWithinLimit(adds, List.of(key("x", ORDERS))))
            .getMessage());
  }

  @Test
  void aLinkSaysWhenItsElementIsGoneOrItsEntityIsDeleted() {
    BpmnGraph graph = graph(STORE_READ_BY_TWO_TASKS);
    EntityReference orders = table(ORDERS, "s.d.orders");
    EntityReference deleted = table(INVOICES, "s.d.invoices").withDeleted(true);
    Map<Target, Row> rows =
        Map.of(
            ORDERS_TABLE,
            new Row(List.of("gone", "store"), List.of("store"), List.of(), 0),
            INVOICES_TABLE,
            new Row(List.of("store"), List.of(), List.of(), 0));
    Map<UUID, EntityReference> entities = Map.of(ORDERS, orders, INVOICES, deleted);

    assertEquals(
        List.of(
            link("gone", orders).withDangling(true),
            link("store", deleted).withDeleted(true),
            link("store", orders)),
        ElementLinks.links(graph, rows, Scope.DRAFT, entities));
    assertEquals(
        List.of(link("store", orders)), ElementLinks.links(graph, rows, Scope.PUBLISHED, entities));
  }

  @Test
  void aRowWhoseEntityIsGoneHasNoLinks() {
    Map<Target, Row> rows = Map.of(ORDERS_TABLE, publishedRow("store"));

    assertEquals(
        List.of(),
        ElementLinks.links(graph(STORE_READ_BY_TWO_TASKS), rows, Scope.PUBLISHED, Map.of()));
  }

  @Test
  void hiddenLinksAreCountedPerElementAndNeverNamed() {
    EntityReference orders = table(ORDERS, "s.d.orders");
    EntityReference invoices = table(INVOICES, "s.d.invoices");
    UUID payments = UUID.fromString("00000000-0000-0000-0000-000000000003");

    BusinessProcessLinks shown =
        ElementLinks.shown(
            List.of(
                link("a", orders),
                link("a", invoices),
                link("a", table(payments, "s.d.payments")),
                link("b", invoices)),
            Set.of(INVOICES, payments));

    assertEquals(List.of(link("a", orders)), shown.getLinks());
    assertEquals(3, shown.getHiddenLinks());
    assertEquals(
        List.of(
            new BusinessProcessRestrictedLinks().withElementId("a").withCount(2),
            new BusinessProcessRestrictedLinks().withElementId("b").withCount(1)),
        shown.getRestricted());
    assertFalse(JsonUtils.pojoToJson(shown).contains("invoices"));
    assertEquals(ElementLinks.linkTargets(), shown.getLinkTargets());
  }

  @Test
  void usagesAreSortedByNameCutToTheLimitAndCountOnlyWhatTheCallerMayView() {
    Row row = new Row(List.of("store"), List.of("store"), List.of(), 2);
    UUID hidden = UUID.randomUUID();
    List<BusinessProcessUsage> usages =
        List.of(
            ElementLinks.usage(process(UUID.randomUUID(), "Returns"), row),
            ElementLinks.usage(process(hidden, "Hidden"), row),
            ElementLinks.usage(process(UUID.randomUUID(), "Billing"), row),
            ElementLinks.usage(process(UUID.randomUUID(), "Orders"), row));

    BusinessProcessUsageList shown = ElementLinks.shownUsages(usages, Set.of(hidden), 2);

    assertEquals(3, shown.getTotal());
    assertEquals(
        List.of("Billing", "Orders"),
        shown.getData().stream().map(usage -> usage.getBusinessProcess().getName()).toList());
    assertEquals(List.of("store"), shown.getData().getFirst().getElementIds());
    assertEquals(2, shown.getData().getFirst().getStepCount());
  }

  @Test
  void aScopeIsReadFromItsLowercaseName() {
    assertEquals(Scope.PUBLISHED, Scope.of("published"));
    assertEquals(Scope.DRAFT, Scope.of("draft"));
    assertEquals(
        "scope must be 'published' or 'draft'",
        assertThrows(IllegalArgumentException.class, () -> Scope.of("all")).getMessage());
  }

  private static EntityReference process(UUID id, String name) {
    return new EntityReference().withId(id).withType("businessProcess").withName(name);
  }
}
