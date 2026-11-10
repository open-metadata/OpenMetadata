package org.openmetadata.service.businessprocess;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tracks the ids met while streaming. A repeated id is an error when either element is linkable,
 * since links are keyed by id, and a warning otherwise.
 */
final class IdRegistry {
  private static final int MAX_ERRORS = 20;

  private final Map<String, Boolean> idIsLinkable = new HashMap<>();
  private final List<String> errors = new ArrayList<>();
  private final GraphAssembler assembly;

  IdRegistry(GraphAssembler assembly) {
    this.assembly = assembly;
  }

  void register(String id, String elementName) {
    if (id != null && id.length() > BpmnDocumentReader.MAX_LABEL_CHARS) {
      error(
          BpmnDocumentReader.LIMIT_EXCEEDED
              + ": an id is longer than "
              + BpmnDocumentReader.MAX_LABEL_CHARS
              + " characters");
      return;
    }
    BpmnKind kind = BpmnKind.ofElement(elementName);
    boolean linkable = kind != null && kind.isLinkable();
    Boolean previous = id == null ? null : idIsLinkable.putIfAbsent(id, linkable);
    if (previous == null) {
      return;
    }
    if (previous || linkable) {
      error(BpmnDocumentReader.DUPLICATE_LINKABLE_ID + ": " + id);
    } else {
      assembly.warn("duplicate id " + id + " on " + elementName);
    }
  }

  /**
   * The id a QName reference names: its part after the prefix. A reference longer than any id can
   * never resolve, so it is refused like a long id, and no unbounded value reaches the graph.
   */
  String reference(String reference) {
    if (reference == null) {
      return null;
    }
    String trimmed = reference.trim();
    String id = trimmed.substring(trimmed.lastIndexOf(':') + 1);
    if (id.length() > BpmnDocumentReader.MAX_LABEL_CHARS) {
      error(
          BpmnDocumentReader.LIMIT_EXCEEDED
              + ": a reference is longer than "
              + BpmnDocumentReader.MAX_LABEL_CHARS
              + " characters");
    }
    return id;
  }

  private void error(String message) {
    if (errors.size() < MAX_ERRORS) {
      errors.add(message);
    }
  }

  List<String> errors() {
    return errors;
  }

  Set<String> ids() {
    return idIsLinkable.keySet();
  }
}
