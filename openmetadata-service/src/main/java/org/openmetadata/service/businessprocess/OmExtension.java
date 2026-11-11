package org.openmetadata.service.businessprocess;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.truncateAtCodePoint;

import java.util.Objects;
import java.util.Optional;
import org.openmetadata.service.businessprocess.GraphAssembler.NodeBuilder;

/**
 * OpenMetadata's own elements in a BPMN document. A flow node carries the designer's properties as
 * {@code <om:property name="" value=""/>} children of its extensionElements. Links never travel in
 * the document, so an {@code om:dataAsset} makes the reader refuse it.
 */
final class OmExtension {
  static final String NAMESPACE = "https://open-metadata.org/schema/bpmn";
  static final String PROPERTY = "property";
  static final String DATA_ASSET = "dataAsset";
  static final String VALUE = "value";
  static final int MAX_PROPERTIES = 20;
  static final int MAX_NAME_CHARS = 64;
  static final int MAX_VALUE_CHARS = 1_000;

  private OmExtension() {}

  /**
   * Adds one property to {@code node}, where a repeated name keeps its last value. Returns the
   * warning when the property is left out instead.
   */
  static Optional<String> addProperty(NodeBuilder node, String name, String value) {
    Optional<String> refusal = refusal(node, name);
    if (refusal.isEmpty()) {
      node.properties.put(name, cut(Objects.requireNonNullElse(value, "")));
    }
    return refusal.map(reason -> "om:property of " + node.id + " is ignored: " + reason);
  }

  private static Optional<String> refusal(NodeBuilder node, String name) {
    String reason = null;
    if (nullOrEmpty(name)) {
      reason = "it has no name";
    } else if (name.length() > MAX_NAME_CHARS) {
      reason = "its name is longer than " + MAX_NAME_CHARS + " characters";
    } else if (node.properties.size() >= MAX_PROPERTIES && !node.properties.containsKey(name)) {
      reason = "the node already has " + MAX_PROPERTIES + " properties";
    }
    return Optional.ofNullable(reason);
  }

  private static String cut(String value) {
    return truncateAtCodePoint(value, MAX_VALUE_CHARS);
  }
}
