package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.ROOT;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.bytes;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.definitions;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.parse;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.rejectedErrors;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BpmnGraph.Access;
import org.openmetadata.service.businessprocess.BpmnGraph.Step;
import org.openmetadata.service.businessprocess.BpmnKind.EventDefinition;

class BpmnDocumentReaderTest {
  private static final Path MIWG = Path.of("src/test/resources/bpmn/miwg");

  @ParameterizedTest
  @CsvSource({
    "A.1.0,5,4,1",
    "A.2.0,8,9,1",
    "A.3.0,10,8,1",
    "A.4.0,17,13,2",
    "B.1.0,29,26,4",
    "B.2.0,94,85,4",
    "C.1.0,21,20,2",
    "C.2.0,29,25,4",
    "C.3.0,14,15,1",
    "C.4.0,40,41,4",
    "C.5.0,37,40,2",
    "C.6.0,40,32,1",
    "C.7.0,11,12,1",
    "C.8.0,18,16,1",
    "C.9.0,25,21,1"
  })
  void referenceModelsParseWithExpectedCounts(String file, int nodes, int flows, int processes)
      throws IOException {
    Parsed parsed =
        assertInstanceOf(
            Parsed.class,
            BpmnDocumentReader.read(Files.readAllBytes(MIWG.resolve(file + ".bpmn"))));

    assertEquals(nodes, parsed.graph().nodes().size(), file + " nodes");
    assertEquals(flows, parsed.graph().flows().size(), file + " flows");
    assertEquals(processes, parsed.graph().processes().size(), file + " processes");
    assertTrue(parsed.facts().hasDiagram(), file + " diagram");
  }

  @Test
  void referenceModelFactsCarryEncodingAndExporter() throws IOException {
    Parsed parsed =
        assertInstanceOf(
            Parsed.class, BpmnDocumentReader.read(Files.readAllBytes(MIWG.resolve("C.8.0.bpmn"))));

    assertEquals("utf-8", parsed.facts().encoding());
    assertEquals(1, parsed.graph().processes().size());
  }

  @Test
  void hostileDocumentsAreRejectedWithoutAnyConnection() throws Exception {
    AtomicInteger connections = new AtomicInteger();
    try (ServerSocket listener = new ServerSocket(0)) {
      Thread acceptor =
          new Thread(
              () -> {
                try {
                  while (true) {
                    listener.accept().close();
                    connections.incrementAndGet();
                  }
                } catch (IOException closed) {
                  // the listener closes when the test ends
                }
              });
      acceptor.setDaemon(true);
      acceptor.start();
      String url = "http://127.0.0.1:" + listener.getLocalPort();

      assertHostileDocuments(url);
    }
    assertEquals(0, connections.get());
  }

  private static void assertHostileDocuments(String url) {
    String xxe = "<!DOCTYPE definitions [ <!ENTITY xxe SYSTEM \"" + url + "/general\"> ]>";
    String laughs =
        "<!DOCTYPE definitions [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \""
            + "&a;".repeat(10)
            + "\"><!ENTITY c \""
            + "&b;".repeat(10)
            + "\">]>";
    assertFirstError(
        hostile(xxe, "&xxe;", "<startEvent id=\"s\"/>", ""), BpmnDocumentReader.DTD_NOT_ALLOWED);
    assertFirstError(
        hostile(
            "<!DOCTYPE definitions [ <!ENTITY % ext SYSTEM \"" + url + "/param\"> %ext; ]>",
            "&leak;",
            "",
            ""),
        BpmnDocumentReader.DTD_NOT_ALLOWED);
    assertFirstError(
        hostile("<!DOCTYPE definitions SYSTEM \"" + url + "/dtd\">", "&leak;", "", ""),
        BpmnDocumentReader.DTD_NOT_ALLOWED);
    assertFirstError(
        hostile(
            "<!DOCTYPE definitions [ <!ENTITY xxe SYSTEM \"file:///etc/hostname\"> ]>",
            "&xxe;",
            "",
            ""),
        BpmnDocumentReader.DTD_NOT_ALLOWED);
    assertFirstError(hostile(laughs, "&c;", "", ""), BpmnDocumentReader.DTD_NOT_ALLOWED);
    assertFirstError(
        hostile("", "", "", "<?xml-stylesheet type=\"text/xsl\" href=\"" + url + "/xsl\"?>"),
        BpmnDocumentReader.PROCESSING_INSTRUCTION_NOT_ALLOWED);
    String nested = "<x:n xmlns:x=\"urn:x\">".repeat(100) + "</x:n>".repeat(100);
    assertFirstError(
        hostile("", "", "<extensionElements>" + nested + "</extensionElements>", ""),
        BpmnDocumentReader.LIMIT_EXCEEDED);
    String manyTasks =
        IntStream.range(0, 50_001)
            .mapToObj(i -> "<task id=\"t" + i + "\"/>")
            .collect(Collectors.joining());
    assertFirstError(hostile("", "", manyTasks, ""), BpmnDocumentReader.LIMIT_EXCEEDED);
    assertFirstError(
        hostile("", "", "<task id=\"t\"/><task id=\"t\"/>", ""),
        BpmnDocumentReader.DUPLICATE_LINKABLE_ID);
    assertFirstError(
        bytes("<project xmlns=\"urn:other\"><task id=\"t\"/></project>"),
        BpmnDocumentReader.WRONG_ROOT);
    assertFirstError(
        hostile("", "x".repeat(5 * 1024 * 1024), "", ""), BpmnDocumentReader.DOCUMENT_TOO_LARGE);
  }

  private static byte[] hostile(
      String doctype, String documentation, String children, String prolog) {
    return bytes(
        "<?xml version=\"1.0\"?>\n"
            + prolog
            + "\n"
            + doctype
            + "\n<definitions "
            + ROOT
            + "><process id=\"p\" isExecutable=\"false\"><documentation>"
            + documentation
            + "</documentation>"
            + children
            + "</process></definitions>");
  }

  private static void assertFirstError(byte[] xml, String expectedName) {
    List<String> errors = rejectedErrors(xml);
    assertTrue(errors.getFirst().startsWith(expectedName), errors.toString());
  }

  @Test
  void everyParserLimitIsReportedAsALimit() {
    String manyAttributes =
        IntStream.range(0, 200_000)
            .mapToObj(i -> " a" + i + "=\"x\"")
            .collect(Collectors.joining());
    List<String> documents =
        List.of(
            "<process id=\"p\"><task id=\"t\" name=\"" + "n".repeat(200_000) + "\"/></process>",
            "<process id=\"p\"><documentation>"
                + "d".repeat(1_100_000)
                + "</documentation></process>",
            "<process id=\"p\"><task id=\"t\"" + manyAttributes + "/></process>");

    documents.forEach(
        document ->
            assertFirstError(bytes(definitions(document)), BpmnDocumentReader.LIMIT_EXCEEDED));
  }

  @Test
  void aNameLongerThanTheLabelLimitIsCutInTheGraphAndTheDocumentIsKept() {
    String longName = "n".repeat(100_000);
    byte[] xml =
        bytes(
            definitions("<process id=\"p\"><task id=\"t\" name=\"" + longName + "\"/></process>"));

    Parsed parsed = assertInstanceOf(Parsed.class, BpmnDocumentReader.read(xml));

    assertEquals(
        "n".repeat(BpmnDocumentReader.MAX_LABEL_CHARS), parsed.graph().nodes().getFirst().name());
    assertTrue(new String(xml, StandardCharsets.UTF_8).contains(longName));
  }

  /** U+1F600, two UTF-16 units: a cut between them would leave half a character. */
  private static final String EMOJI = "\uD83D\uDE00";

  @Test
  void aCutNameDocumentationOrWarningNeverEndsInHalfACharacter() {
    String name = "n".repeat(BpmnDocumentReader.MAX_LABEL_CHARS - 1) + EMOJI;
    String documentation = "d".repeat(BpmnDocumentReader.MAX_DOCUMENTATION_CHARS - 1) + EMOJI;
    String warningStart = "boundary event b is attached to missing activity ";
    String reference =
        "r".repeat(BusinessProcessDocuments.MAX_TEXT_CHARS - warningStart.length() - 1) + EMOJI;

    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"t\" name=\""
                    + name
                    + "\"><documentation>"
                    + documentation
                    + "</documentation></task><boundaryEvent id=\"b\" attachedToRef=\""
                    + reference
                    + "\"/></process>"));

    BpmnGraph.Node task = parsed.graph().nodes().getFirst();
    assertEquals("n".repeat(BpmnDocumentReader.MAX_LABEL_CHARS - 1), task.name());
    assertEquals("d".repeat(BpmnDocumentReader.MAX_DOCUMENTATION_CHARS - 1), task.documentation());
    assertEquals(
        List.of(warningStart + "r".repeat(reference.length() - EMOJI.length())), parsed.warnings());
  }

  @Test
  void anIdLongerThanTheLabelLimitIsALimitAndNeverRepeatedInAnError() {
    String longId = "i".repeat(100_000);

    List<String> errors =
        rejectedErrors(
            bytes(
                definitions(
                    "<process id=\"p\"><task id=\""
                        + longId
                        + "\"/><task id=\""
                        + longId
                        + "\"/></process>")));

    assertEquals(
        List.of(
            "limit-exceeded: an id is longer than "
                + BpmnDocumentReader.MAX_LABEL_CHARS
                + " characters"),
        errors.stream().distinct().toList());
  }

  /** Each place a document names an element by its id; {ref} stands for the reference. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "<process id=\"p\"><callActivity id=\"c\" calledElement=\"{ref}\"/></process>",
        "<process id=\"p\"><task id=\"t\"/><boundaryEvent id=\"b\" attachedToRef=\"{ref}\"/></process>",
        "<process id=\"p\"><task id=\"t\"/><sequenceFlow id=\"f\" sourceRef=\"{ref}\" targetRef=\"t\"/></process>",
        "<process id=\"p\"><task id=\"t\"/><sequenceFlow id=\"f\" sourceRef=\"t\" targetRef=\"{ref}\"/></process>",
        "<process id=\"p\"><task id=\"t\"/><sequenceFlow id=\"f\"><sourceRef>t</sourceRef><targetRef>{ref}</targetRef></sequenceFlow></process>",
        "<process id=\"p\"><exclusiveGateway id=\"g\" default=\"{ref}\"/></process>",
        "<collaboration id=\"c\"><participant id=\"pa\" processRef=\"{ref}\"/></collaboration>",
        "<process id=\"p\"><dataStoreReference id=\"s\" dataStoreRef=\"{ref}\"/></process>",
        "<process id=\"p\"><dataObjectReference id=\"o\"><dataObjectRef>{ref}</dataObjectRef></dataObjectReference></process>",
        "<process id=\"p\"><task id=\"t\"><dataInputAssociation id=\"i\"><sourceRef>{ref}</sourceRef></dataInputAssociation></task></process>",
        "<process id=\"p\"><task id=\"t\"><dataOutputAssociation id=\"o\"><targetRef>{ref}</targetRef></dataOutputAssociation></task></process>",
        "<process id=\"p\"><laneSet id=\"ls\"><lane id=\"l\"><flowNodeRef>{ref}</flowNodeRef></lane></laneSet></process>",
        "<process id=\"p\"/><bpmndi:BPMNDiagram xmlns:bpmndi=\"http://www.omg.org/spec/BPMN/20100524/DI\" id=\"dg\"><bpmndi:BPMNPlane id=\"pl\" bpmnElement=\"{ref}\"/></bpmndi:BPMNDiagram>"
      })
  void aReferenceLongerThanAnyIdIsALimitAndNeverRepeatedInAnError(String body) {
    String longest = "r".repeat(BpmnDocumentReader.MAX_LABEL_CHARS);

    List<String> errors =
        rejectedErrors(bytes(definitions(body.replace("{ref}", "tns:" + longest + "r"))));

    assertEquals(
        List.of(
            "limit-exceeded: a reference is longer than "
                + BpmnDocumentReader.MAX_LABEL_CHARS
                + " characters"),
        errors);
    parse(definitions(body.replace("{ref}", "tns:" + longest)));
  }

  @Test
  void malformedXmlIsRejectedByName() {
    assertTrue(
        rejectedErrors(bytes("<definitions"))
            .getFirst()
            .startsWith(BpmnDocumentReader.MALFORMED_XML));
  }

  @Test
  void idsInsideExtensionElementsAreVendorIdsAndIgnored() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><startEvent id=\"s\"/><extensionElements><v:meta xmlns:v=\"urn:v\" id=\"p\"/>"
                    + "<task id=\"s\"/></extensionElements></process>"));

    assertEquals(1, parsed.graph().nodes().size());
    assertEquals(List.of(), parsed.warnings());
  }

  @Test
  void duplicateLinkableIdIsAnError() {
    List<String> errors =
        rejectedErrors(
            bytes(definitions("<process id=\"p\"><task id=\"t\"/><userTask id=\"t\"/></process>")));

    assertEquals(List.of("duplicate-linkable-id: t"), errors);
  }

  @Test
  void duplicateNonLinkableIdIsAWarning() {
    Parsed parsed =
        parse(
            definitions("<process id=\"p\"><startEvent id=\"e\"/><endEvent id=\"e\"/></process>"));

    assertEquals(List.of("duplicate id e on endEvent"), parsed.warnings());
    assertEquals(2, parsed.graph().nodes().size());
  }

  @Test
  void qnameRefsResolveByLocalPart() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"Task_1\"/><task id=\"Task_2\"/>"
                    + "<sequenceFlow id=\"f\" sourceRef=\"tns:Task_1\" targetRef=\"tns:Task_2\"/></process>"));

    assertEquals("Task_1", parsed.graph().flows().getFirst().sourceId());
    assertEquals("Task_2", parsed.graph().flows().getFirst().targetId());
  }

  @Test
  void textFormRefsAreRead() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><laneSet id=\"ls\"><lane id=\"L\" name=\"Ops\"><flowNodeRef>A</flowNodeRef></lane></laneSet>"
                    + "<task id=\"A\"/><task id=\"B\"/>"
                    + "<sequenceFlow id=\"f\"><sourceRef>A</sourceRef><targetRef>B</targetRef></sequenceFlow></process>"));

    assertEquals("A", parsed.graph().flows().getFirst().sourceId());
    assertEquals("B", parsed.graph().flows().getFirst().targetId());
    assertEquals("L", parsed.graph().nodes().getFirst().laneId());
    assertNull(parsed.graph().nodes().get(1).laneId());
  }

  @Test
  void documentationOverTheLimitIsCut() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"t\"><documentation>"
                    + "a".repeat(9_000)
                    + "</documentation></task></process>"));

    assertEquals(8_000, parsed.graph().nodes().getFirst().documentation().length());
  }

  @Test
  void missingRefWarnsAndDropsTheFlow() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"a\"/><sequenceFlow id=\"f\" sourceRef=\"a\" targetRef=\"gone\"/></process>"));

    assertEquals(0, parsed.graph().flows().size());
    assertEquals(
        List.of("f references a missing source or target and is left out"), parsed.warnings());
  }

  @Test
  void unresolvedDiagramElementWarnsAndSetsHasDiagram() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"a\"/></process>"
                    + "<bpmndi:BPMNDiagram xmlns:bpmndi=\"http://www.omg.org/spec/BPMN/20100524/DI\" id=\"dg\">"
                    + "<bpmndi:BPMNPlane id=\"pl\" bpmnElement=\"p\"><bpmndi:BPMNShape id=\"sh\" bpmnElement=\"ghost\"/>"
                    + "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>"));

    assertTrue(parsed.facts().hasDiagram());
    assertEquals(List.of("diagram shape references missing element ghost"), parsed.warnings());
  }

  @Test
  void iso88591DocumentKeepsItsEncodingFact() {
    String xml =
        "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<definitions "
            + ROOT
            + " exporter=\"Tool\" exporterVersion=\"1.2\"><process id=\"p\"><task id=\"t\" name=\"klären\"/></process></definitions>";
    Parsed parsed =
        assertInstanceOf(
            Parsed.class, BpmnDocumentReader.read(xml.getBytes(StandardCharsets.ISO_8859_1)));

    assertEquals("ISO-8859-1", parsed.facts().encoding());
    assertEquals("Tool", parsed.facts().exporter());
    assertEquals("1.2", parsed.facts().exporterVersion());
    assertEquals("klären", parsed.graph().nodes().getFirst().name());
    assertFalse(parsed.facts().hasDiagram());
  }

  @Test
  void eventDefinitionsBoundaryAndSkippedElementsAreModelled() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"t\"/><boundaryEvent id=\"b\" attachedToRef=\"t\"><timerEventDefinition/></boundaryEvent>"
                    + "<startEvent id=\"s\"><messageEventDefinition/><signalEventDefinition/></startEvent>"
                    + "<textAnnotation id=\"ta\"/></process>"));

    assertEquals(EventDefinition.TIMER, parsed.graph().nodes().get(1).eventDefinition());
    assertEquals("t", parsed.graph().nodes().get(1).attachedToId());
    assertEquals(EventDefinition.MULTIPLE, parsed.graph().nodes().get(2).eventDefinition());
    assertEquals(1, parsed.graph().skipped().get("textAnnotation"));
  }

  @Test
  void boundaryEventWithCompensateDefinitionIsCompensate() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"t\"/><boundaryEvent id=\"b\" attachedToRef=\"t\">"
                    + "<compensateEventDefinition/></boundaryEvent></process>"));

    assertEquals(EventDefinition.COMPENSATE, parsed.graph().nodes().get(1).eventDefinition());
    assertEquals("compensate", EventDefinition.COMPENSATE.value());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<task id=\"t\"><conditionExpression>x &gt; 1</conditionExpression></task>",
        "<flowNodeRef>t</flowNodeRef><task id=\"t\"/>",
        "<task id=\"t\"><dataStoreRef>s</dataStoreRef><dataObjectRef>o</dataObjectRef></task>",
        "<dataInputAssociation><sourceRef>x</sourceRef></dataInputAssociation>",
        "<dataOutputAssociation><targetRef>x</targetRef></dataOutputAssociation>",
        "<sourceRef>x</sourceRef><targetRef>y</targetRef><task id=\"t\"/>",
        "<task id=\"t\"><documentation>a<b>kept</b></documentation></task>"
      })
  void misplacedTextFormsAreSkippedNotFatal(String processBody) {
    Parsed parsed = parse(definitions("<process id=\"p\">" + processBody + "</process>"));

    assertEquals(1, parsed.graph().processes().size());
  }

  @Test
  void nestedTextInsideATextFormIsKept() {
    Parsed parsed =
        parse(
            definitions(
                "<process id=\"p\"><task id=\"t\"><documentation>a<b>kept</b></documentation></task></process>"));

    assertEquals("akept", parsed.graph().nodes().getFirst().documentation());
  }

  @Test
  void invalidUtf8InsideDocumentationIsMalformedXml() {
    ByteArrayOutputStream xml = new ByteArrayOutputStream();
    xml.writeBytes(bytes("<?xml version=\"1.0\"?>\n<definitions " + ROOT + "><process id=\"p\">"));
    xml.writeBytes(bytes("<task id=\"t\"><documentation>"));
    xml.writeBytes(new byte[] {(byte) 0xC3, 0x28});
    xml.writeBytes(bytes("</documentation></task></process></definitions>"));

    assertFirstError(xml.toByteArray(), BpmnDocumentReader.MALFORMED_XML);
  }

  @Test
  void illegalCharacterReferenceIsMalformedXml() {
    String inName = definitions("<process id=\"p\"><task id=\"t\" name=\"a&#0;b\"/></process>");
    String inText =
        definitions(
            "<process id=\"p\"><task id=\"t\"><documentation>a&#0;b</documentation></task></process>");

    assertFirstError(bytes(inName), BpmnDocumentReader.MALFORMED_XML);
    assertFirstError(bytes(inText), BpmnDocumentReader.MALFORMED_XML);
  }

  @Test
  void warningsKeepTheFirstTwentyAndCountAll() {
    String flows =
        IntStream.range(0, 30)
            .mapToObj(i -> "<sequenceFlow id=\"f" + i + "\" sourceRef=\"a\" targetRef=\"gone\"/>")
            .collect(Collectors.joining());
    Parsed parsed = parse(definitions("<process id=\"p\"><task id=\"a\"/>" + flows + "</process>"));

    assertEquals(20, parsed.warnings().size());
    assertEquals(30, parsed.warningCount());
    assertEquals(
        "f0 references a missing source or target and is left out", parsed.warnings().getFirst());
  }

  @Test
  void choreographyElementsAreCountedAsSkipped() {
    Parsed parsed =
        parse(
            definitions(
                "<choreography id=\"c\"><choreographyTask id=\"ct\"/><subChoreography id=\"sc\"/></choreography>"));

    assertEquals(1, parsed.graph().skipped().get("choreographyTask"));
    assertEquals(1, parsed.graph().skipped().get("subChoreography"));
  }

  private static final String ORDERS =
      "<dataStore id=\"Store\" name=\"orders\"/>"
          + "<collaboration id=\"c\"><participant id=\"P\" name=\"Pool\" processRef=\"tns:proc\"/></collaboration>"
          + "<process id=\"proc\"><laneSet id=\"ls\"><lane id=\"L1\" name=\"Ops\">"
          + "<flowNodeRef>T1</flowNodeRef><flowNodeRef>T2</flowNodeRef></lane></laneSet>"
          + "<dataStoreReference id=\"Ref\" name=\"orders\" dataStoreRef=\"Store\"/>"
          + "<task id=\"T1\" name=\"Read orders\"><dataInputAssociation><sourceRef>Ref</sourceRef>"
          + "<targetRef>In</targetRef></dataInputAssociation></task>"
          + "<task id=\"T2\" name=\"Write orders\"><dataOutputAssociation><targetRef>Ref</targetRef>"
          + "</dataOutputAssociation></task>"
          + "<callActivity id=\"C1\" name=\"Ship\" calledElement=\"tns:other\"/></process>";

  @Test
  void stepsDescribeReadsWritesRunsCallsAndPerforms() {
    BpmnGraph graph = parse(definitions(ORDERS)).graph();

    assertEquals("Store", graph.index().resolveData("Ref").orElseThrow().id());
    assertEquals(
        List.of(
            new Step("T1", "Read orders", Access.READS),
            new Step("T2", "Write orders", Access.WRITES)),
        graph.index().steps(List.of("Store")).steps());
    assertEquals(graph.index().steps(List.of("Store")), graph.index().steps(List.of("Ref")));
    assertEquals(
        List.of(new Step("T1", "Read orders", Access.RUNS)),
        graph.index().steps(List.of("T1")).steps());
    assertEquals(
        List.of(new Step("C1", "Ship", Access.CALLS)), graph.index().steps(List.of("C1")).steps());
    assertEquals(
        List.of(
            new Step("T1", "Read orders", Access.PERFORMS),
            new Step("T2", "Write orders", Access.PERFORMS)),
        graph.index().steps(List.of("L1")).steps());
    assertEquals(3, graph.index().steps(List.of("P")).total());
    assertEquals(Access.PERFORMS, graph.index().steps(List.of("P")).steps().getLast().access());
    assertEquals("performs", Access.PERFORMS.value());
    assertEquals(BpmnKind.DATA_STORE_REFERENCE, graph.index().kindOf("Ref").orElseThrow());
    assertEquals(BpmnKind.LANE, graph.index().kindOf("L1").orElseThrow());
  }

  @Test
  void stepsAreCappedAtTwentyFiveWithTheTotal() {
    String tasks =
        IntStream.range(0, 30)
            .mapToObj(i -> "<task id=\"t" + i + "\"/>")
            .collect(Collectors.joining());
    String refs =
        IntStream.range(0, 30)
            .mapToObj(i -> "<flowNodeRef>t" + i + "</flowNodeRef>")
            .collect(Collectors.joining());
    BpmnGraph graph =
        parse(
                definitions(
                    "<process id=\"p\"><laneSet id=\"ls\"><lane id=\"L\">"
                        + refs
                        + "</lane></laneSet>"
                        + tasks
                        + "</process>"))
            .graph();

    assertEquals(25, graph.index().steps(List.of("L")).steps().size());
    assertEquals(30, graph.index().steps(List.of("L")).total());
  }

  @Test
  void linkAllowlistFollowsTheDesignTable() {
    java.util.Set<String> assets =
        java.util.Set.of(
            "table",
            "topic",
            "pipeline",
            "dashboard",
            "container",
            "searchIndex",
            "dashboardDataModel",
            "apiEndpoint",
            "mlmodel",
            "storedProcedure",
            "file",
            "spreadsheet",
            "worksheet");
    assertEquals(assets, BpmnKind.SERVICE_TASK.linkTargets());
    assertEquals(assets, BpmnKind.SUB_PROCESS.linkTargets());
    assertEquals(assets, BpmnKind.DATA_STORE.linkTargets());
    assertEquals(java.util.Set.of("businessProcess"), BpmnKind.CALL_ACTIVITY.linkTargets());
    assertEquals(java.util.Set.of("team", "user"), BpmnKind.LANE.linkTargets());
    assertTrue(BpmnKind.START_EVENT.linkTargets().isEmpty());
    assertEquals(22, Arrays.stream(BpmnKind.values()).filter(BpmnKind::isFlowNode).count());
  }

  @Test
  void largestReferenceModelParsesQuickly() throws IOException {
    byte[] xml = Files.readAllBytes(MIWG.resolve("C.8.0.bpmn"));
    for (int i = 0; i < 300; i++) {
      BpmnDocumentReader.read(xml);
    }
    long[] nanos = new long[1_000];
    for (int i = 0; i < nanos.length; i++) {
      long start = System.nanoTime();
      BpmnDocumentReader.read(xml);
      nanos[i] = System.nanoTime() - start;
    }
    Arrays.sort(nanos);
    double medianMs = nanos[nanos.length / 2] / 1e6;
    System.out.printf("C.8.0 median parse: %.3f ms%n", medianMs);
    assertTrue(medianMs < 50, "median " + medianMs + " ms");
  }
}
