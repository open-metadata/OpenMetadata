package org.openmetadata.service.businessprocess;

import com.ctc.wstx.api.WstxInputProperties;
import com.ctc.wstx.stax.WstxInputFactory;
import java.io.ByteArrayInputStream;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * The hardened StAX input a document is streamed through: no DTD, no external entity, and a limit
 * on every dimension an uploaded document controls.
 */
final class BpmnXmlInput {
  // Woodstox reports a limit hit as a plain XMLStreamException, so the message is the only marker.
  // The wording varies by limit: "Maximum element count limit (N) exceeded", "Text size limit (N)
  // exceeded", "Attribute limit (N) exceeded".
  private static final Pattern LIMIT_MESSAGE =
      Pattern.compile("limit \\(\\d+\\) exceeded", Pattern.CASE_INSENSITIVE);
  private static final XMLInputFactory FACTORY = newFactory();

  private BpmnXmlInput() {}

  static XMLStreamReader open(byte[] xml) throws XMLStreamException {
    return FACTORY.createXMLStreamReader(new ByteArrayInputStream(xml));
  }

  /** The named reader error for a stream failure: a limit that was hit, or malformed XML. */
  static String describe(XMLStreamException e) {
    String message = Objects.requireNonNullElse(e.getMessage(), "").lines().findFirst().orElse("");
    return (LIMIT_MESSAGE.matcher(message).find()
            ? BpmnDocumentReader.LIMIT_EXCEEDED
            : BpmnDocumentReader.MALFORMED_XML)
        + ": "
        + message;
  }

  private static XMLInputFactory newFactory() {
    XMLInputFactory factory = new WstxInputFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    factory.setProperty(XMLInputFactory.IS_COALESCING, true);
    factory.setProperty(WstxInputProperties.P_LAZY_PARSING, false);
    factory.setProperty(WstxInputProperties.P_MAX_ELEMENT_COUNT, 50_000);
    factory.setProperty(WstxInputProperties.P_MAX_ELEMENT_DEPTH, 64);
    factory.setProperty(WstxInputProperties.P_MAX_ATTRIBUTE_SIZE, 65_536);
    factory.setProperty(WstxInputProperties.P_MAX_TEXT_LENGTH, 1_048_576);
    return factory;
  }
}
