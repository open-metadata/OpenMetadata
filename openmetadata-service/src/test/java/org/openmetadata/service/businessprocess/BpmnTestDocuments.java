package org.openmetadata.service.businessprocess;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Parsed;
import org.openmetadata.service.businessprocess.BpmnDocumentReader.Rejected;

/** Small BPMN documents for the tests of this package, written out so each test shows its input. */
final class BpmnTestDocuments {
  static final String ROOT =
      "xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
          + " xmlns:tns=\"http://example.com/t\" targetNamespace=\"http://example.com/t\" id=\"d\"";
  static final String OM = "xmlns:om=\"https://open-metadata.org/schema/bpmn\"";

  private BpmnTestDocuments() {}

  static byte[] bytes(String xml) {
    return xml.getBytes(StandardCharsets.UTF_8);
  }

  static String definitions(String body) {
    return "<?xml version=\"1.0\"?>\n<definitions " + ROOT + ">" + body + "</definitions>";
  }

  /** One process named {@code p}, with the OpenMetadata namespace bound to {@code om}. */
  static String process(String body) {
    return "<?xml version=\"1.0\"?>\n<definitions "
        + ROOT
        + " "
        + OM
        + "><process id=\"p\">"
        + body
        + "</process></definitions>";
  }

  static Parsed parse(String xml) {
    return assertInstanceOf(Parsed.class, BpmnDocumentReader.read(bytes(xml)));
  }

  static BpmnGraph graph(String processBody) {
    return parse(process(processBody)).graph();
  }

  static List<String> rejectedErrors(byte[] xml) {
    return assertInstanceOf(Rejected.class, BpmnDocumentReader.read(xml)).errors();
  }
}
