package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.bytes;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.parse;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.process;
import static org.openmetadata.service.businessprocess.BpmnTestDocuments.rejectedErrors;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;

class BpmnDocumentReaderOmTest {
  private static final String LINKS_IN_DOCUMENT =
      "om-links-in-document: om:dataAsset is not allowed, links are saved through /links";

  private static String task(String extension) {
    return "<userTask id=\"t\"><extensionElements>" + extension + "</extensionElements></userTask>";
  }

  private static Map<String, String> propertiesOf(String processBody) {
    return parse(process(processBody)).graph().nodes().getFirst().properties();
  }

  @Test
  void propertiesOfAFlowNodeAreReadSortedByName() {
    Parsed parsed =
        parse(
            process(
                task(
                    "<om:property name=\"targetTime\" value=\"PT4H\"/>"
                        + "<om:property name=\"performer\" value=\"Finance\"/>")));

    assertEquals(
        List.of(Map.entry("performer", "Finance"), Map.entry("targetTime", "PT4H")),
        List.copyOf(parsed.graph().nodes().getFirst().properties().entrySet()));
    assertEquals(List.of(), parsed.warnings());
  }

  @Test
  void aNodeWithoutPropertiesHasAnEmptyMap() {
    assertEquals(Map.of(), propertiesOf("<task id=\"t\"/>"));
  }

  @Test
  void aSubProcessKeepsItsOwnPropertiesApartFromItsChildren() {
    Parsed parsed =
        parse(
            process(
                "<subProcess id=\"sp\"><extensionElements><om:property name=\"performer\" value=\"Ops\"/>"
                    + "</extensionElements>"
                    + task("<om:property name=\"performer\" value=\"Finance\"/>")
                    + "</subProcess>"));

    assertEquals(Map.of("performer", "Ops"), parsed.graph().nodes().get(0).properties());
    assertEquals(Map.of("performer", "Finance"), parsed.graph().nodes().get(1).properties());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<extensionElements><om:property name=\"performer\" value=\"x\"/></extensionElements><task id=\"t\"/>",
        "<task id=\"t\"><om:property name=\"performer\" value=\"x\"/></task>",
        "<task id=\"t\"><extensionElements><v:meta xmlns:v=\"urn:v\">"
            + "<om:property name=\"performer\" value=\"x\"/></v:meta></extensionElements></task>",
        "<task id=\"t\"><extensionElements><v:property xmlns:v=\"urn:v\" name=\"performer\" value=\"x\"/>"
            + "</extensionElements></task>",
        "<task id=\"t\"/><sequenceFlow id=\"f\" sourceRef=\"t\" targetRef=\"t\"><extensionElements>"
            + "<om:property name=\"performer\" value=\"x\"/></extensionElements></sequenceFlow>"
      })
  void aPropertyAnywhereElseIsNotANodeProperty(String processBody) {
    assertEquals(Map.of(), propertiesOf(processBody));
  }

  @Test
  void aRepeatedNameKeepsItsLastValue() {
    assertEquals(
        Map.of("performer", "second"),
        propertiesOf(
            task(
                "<om:property name=\"performer\" value=\"first\"/>"
                    + "<om:property name=\"performer\" value=\"second\"/>")));
  }

  @Test
  void theTwentyFirstPropertyIsLeftOutWithAWarning() {
    String properties =
        IntStream.range(0, 21)
            .mapToObj(i -> "<om:property name=\"p%02d\" value=\"v\"/>".formatted(i))
            .collect(Collectors.joining());
    Parsed parsed = parse(process(task(properties + "<om:property name=\"p00\" value=\"w\"/>")));
    Map<String, String> kept = parsed.graph().nodes().getFirst().properties();

    assertEquals(20, kept.size());
    assertEquals("w", kept.get("p00"));
    assertFalse(kept.containsKey("p20"));
    assertEquals(
        List.of("om:property of t is ignored: the node already has 20 properties"),
        parsed.warnings());
  }

  @Test
  void aNameOfSixtyFourCharsIsKeptAndALongerOneIsLeftOut() {
    Parsed parsed =
        parse(
            process(
                task(
                    "<om:property name=\""
                        + "n".repeat(64)
                        + "\" value=\"kept\"/><om:property name=\""
                        + "n".repeat(65)
                        + "\" value=\"dropped\"/>")));

    assertEquals(Map.of("n".repeat(64), "kept"), parsed.graph().nodes().getFirst().properties());
    assertEquals(
        List.of("om:property of t is ignored: its name is longer than 64 characters"),
        parsed.warnings());
  }

  @Test
  void aPropertyWithoutANameIsLeftOutAndOneWithoutAValueIsEmpty() {
    Parsed parsed =
        parse(process(task("<om:property value=\"x\"/><om:property name=\"decisionRef\"/>")));

    assertEquals(Map.of("decisionRef", ""), parsed.graph().nodes().getFirst().properties());
    assertEquals(List.of("om:property of t is ignored: it has no name"), parsed.warnings());
  }

  @Test
  void aValueIsCutToAThousandChars() {
    String value =
        propertiesOf(
                task("<om:property name=\"implementation\" value=\"" + "v".repeat(1_001) + "\"/>"))
            .get("implementation");

    assertEquals("v".repeat(1_000), value);
  }

  @Test
  void aValueIsNeverCutBetweenTheTwoHalvesOfACharacter() {
    String value =
        propertiesOf(
                task(
                    "<om:property name=\"implementation\" value=\""
                        + "v".repeat(999)
                        + "\uD83D\uDE00\"/>"))
            .get("implementation");

    assertEquals("v".repeat(999), value);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<task id=\"t\"><extensionElements><om:dataAsset type=\"table\" fullyQualifiedName=\"a.b\"/>"
            + "</extensionElements></task>",
        "<extensionElements><om:dataAsset/></extensionElements>",
        "<task id=\"t\"><extensionElements><v:meta xmlns:v=\"urn:v\"><v:deep><om:dataAsset/></v:deep>"
            + "</v:meta></extensionElements></task>",
        "<task id=\"t\"><documentation><om:dataAsset/></documentation></task>",
        "<om:dataAsset/>"
      })
  void aDataAssetAnywhereRejectsTheDocument(String processBody) {
    assertEquals(List.of(LINKS_IN_DOCUMENT), rejectedErrors(bytes(process(processBody))));
  }

  @Test
  void aDataAssetOfAnotherNamespaceIsNotOurs() {
    Parsed parsed =
        parse(
            process(
                "<task id=\"t\"><extensionElements><v:dataAsset xmlns:v=\"urn:v\"/></extensionElements></task>"));

    assertEquals(1, parsed.graph().nodes().size());
  }

  @Test
  void aDocumentOfExactlyFiveMebibytesIsReadAndOneByteMoreIsTooLarge() {
    byte[] atLimit = bytes(documentOf(BpmnDocumentReader.MAX_BYTES));
    byte[] overLimit = bytes(documentOf(BpmnDocumentReader.MAX_BYTES + 1));

    assertEquals(5 * 1024 * 1024, atLimit.length);
    assertEquals(
        7, assertInstanceOf(Parsed.class, BpmnDocumentReader.read(atLimit)).graph().stepCount());
    assertEquals(List.of("document-too-large: the limit is 5 MiB"), rejectedErrors(overLimit));
  }

  /** Seven tasks whose documentation pads the document to {@code size} bytes, each under 1 MiB. */
  private static String documentOf(int size) {
    int tasks = 7;
    String empty =
        process(
            IntStream.range(0, tasks)
                .mapToObj(i -> "<task id=\"t" + i + "\"><documentation></documentation></task>")
                .collect(Collectors.joining()));
    int padding = size - empty.length();
    return process(
        IntStream.range(0, tasks)
            .mapToObj(
                i ->
                    "<task id=\"t"
                        + i
                        + "\"><documentation>"
                        + "x".repeat(padding / tasks + (i < padding % tasks ? 1 : 0))
                        + "</documentation></task>")
            .collect(Collectors.joining()));
  }
}
