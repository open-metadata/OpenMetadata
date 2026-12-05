/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.datacontract.odcs;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.datacontract.odcs.ODCSImportIssueCategory;
import org.openmetadata.schema.type.SemanticsRule;

/**
 * The parts of an effective contract that come from a parent contract. An effective export names
 * them in root custom properties, so a reader can tell them from the asset's own and an import
 * leaves them out instead of storing them on the asset's contract, which would stop the asset from
 * following its parent.
 *
 * @param contract fully qualified name of the contract the parts are inherited from
 * @param sections inherited OpenMetadata contract sections, from {@link #SECTION_NAMES}
 * @param semantics names of the inherited semantics rules; ODCS has no field for the rules
 *     themselves
 */
public record ODCSInheritance(String contract, List<String> sections, List<String> semantics) {
  public static final String FROM_PROPERTY = "openMetadataInheritedFrom";
  public static final String SECTIONS_PROPERTY = "openMetadataInheritedSections";
  public static final String SEMANTICS_PROPERTY = "openMetadataInheritedSemantics";
  public static final String SLA = "sla";
  public static final String SECURITY = "security";
  public static final String TERMS_OF_USE = "termsOfUse";
  public static final String SEMANTICS = "semantics";
  static final List<String> SECTION_NAMES = List.of(SLA, SECURITY, TERMS_OF_USE, SEMANTICS);
  static final String TERMS_OF_USE_TAG = "terms-of-use";
  private static final Set<String> MARKER_PROPERTIES =
      Set.of(FROM_PROPERTY, SECTIONS_PROPERTY, SEMANTICS_PROPERTY);
  private static final String CUSTOM_PROPERTIES = "customProperties";
  private static final String PROPERTY = "property";
  private static final String VALUE = "value";
  private static final String TAGS = "tags";

  public ODCSInheritance {
    sections = List.copyOf(sections);
    semantics = List.copyOf(semantics);
  }

  /**
   * @return what {@code effective} inherits from {@code parent}, or null when it inherits nothing
   */
  public static ODCSInheritance of(DataContract effective, DataContract parent) {
    ODCSInheritance inheritance = null;
    if (effective != null && parent != null) {
      List<String> semantics =
          listOrEmpty(effective.getSemantics()).stream()
              .filter(rule -> Boolean.TRUE.equals(rule.getInherited()))
              .map(SemanticsRule::getName)
              .toList();
      List<String> sections = new ArrayList<>();
      if (effective.getSla() != null && Boolean.TRUE.equals(effective.getSla().getInherited())) {
        sections.add(SLA);
      }
      if (effective.getSecurity() != null
          && Boolean.TRUE.equals(effective.getSecurity().getInherited())) {
        sections.add(SECURITY);
      }
      if (effective.getTermsOfUse() != null
          && Boolean.TRUE.equals(effective.getTermsOfUse().getInherited())) {
        sections.add(TERMS_OF_USE);
      }
      if (!semantics.isEmpty()) {
        sections.add(SEMANTICS);
      }
      if (!sections.isEmpty()) {
        inheritance = new ODCSInheritance(parent.getFullyQualifiedName(), sections, semantics);
      }
    }
    return inheritance;
  }

  /** Appends the marker to a finished document of any supported ODCS version. */
  JsonNode mark(JsonNode document) {
    ObjectNode marked = document.deepCopy();
    ArrayNode properties =
        marked.path(CUSTOM_PROPERTIES).isArray()
            ? (ArrayNode) marked.get(CUSTOM_PROPERTIES)
            : marked.putArray(CUSTOM_PROPERTIES);
    properties.addObject().put(PROPERTY, FROM_PROPERTY).put(VALUE, contract);
    properties.addObject().put(PROPERTY, SECTIONS_PROPERTY).set(VALUE, textArray(sections));
    if (!semantics.isEmpty()) {
      properties.addObject().put(PROPERTY, SEMANTICS_PROPERTY).set(VALUE, textArray(semantics));
    }
    return marked;
  }

  /**
   * Removes the marker and every section it names from a document about to be imported. A document
   * without the marker is returned as it is.
   */
  static JsonNode withoutInherited(JsonNode source, ODCSImportIssues issues) {
    JsonNode result = source;
    if (hasMarker(source)) {
      ObjectNode own = source.deepCopy();
      Set<String> sections = markedSections(own.path(CUSTOM_PROPERTIES));
      String parent = markedParent(own.path(CUSTOM_PROPERTIES));
      removeMarker(own);
      if (sections.contains(SLA)) {
        own.remove("slaProperties");
      }
      if (sections.contains(SECURITY)) {
        own.remove("roles");
      }
      if (sections.contains(TERMS_OF_USE)) {
        removeTermsOfUseTag(own);
      }
      issues.info(
          ODCSImportIssueCategory.DOCUMENT,
          CUSTOM_PROPERTIES,
          CUSTOM_PROPERTIES,
          "The document marks "
              + sections
              + " as inherited from contract `"
              + parent
              + "`; they are not imported, so the asset keeps inheriting them.");
      result = own;
    }
    return result;
  }

  private static boolean hasMarker(JsonNode source) {
    boolean found = false;
    if (source != null && source.isObject()) {
      for (JsonNode property : source.path(CUSTOM_PROPERTIES)) {
        found = found || isMarker(property);
      }
    }
    return found;
  }

  private static boolean isMarker(JsonNode property) {
    return MARKER_PROPERTIES.contains(property.path(PROPERTY).asText());
  }

  private static Set<String> markedSections(JsonNode properties) {
    Set<String> sections = new LinkedHashSet<>();
    for (JsonNode property : properties) {
      if (SECTIONS_PROPERTY.equals(property.path(PROPERTY).asText())) {
        for (JsonNode section : property.path(VALUE)) {
          if (SECTION_NAMES.contains(section.asText())) {
            sections.add(section.asText());
          }
        }
      }
    }
    return sections;
  }

  private static String markedParent(JsonNode properties) {
    String parent = "";
    for (JsonNode property : properties) {
      if (FROM_PROPERTY.equals(property.path(PROPERTY).asText())) {
        parent = property.path(VALUE).asText();
      }
    }
    return parent;
  }

  private static void removeMarker(ObjectNode document) {
    ArrayNode kept = JsonNodeFactory.instance.arrayNode();
    for (JsonNode property : document.path(CUSTOM_PROPERTIES)) {
      if (!isMarker(property)) {
        kept.add(property);
      }
    }
    if (kept.isEmpty()) {
      document.remove(CUSTOM_PROPERTIES);
    } else {
      document.set(CUSTOM_PROPERTIES, kept);
    }
  }

  // The export writes the tag only to say the contract has terms of use; ODCS has no field for
  // them.
  private static void removeTermsOfUseTag(ObjectNode document) {
    if (document.path(TAGS).isArray()) {
      ArrayNode kept = JsonNodeFactory.instance.arrayNode();
      for (JsonNode tag : document.path(TAGS)) {
        if (!TERMS_OF_USE_TAG.equals(tag.asText())) {
          kept.add(tag);
        }
      }
      if (kept.isEmpty()) {
        document.remove(TAGS);
      } else {
        document.set(TAGS, kept);
      }
    }
  }

  private static ArrayNode textArray(List<String> values) {
    ArrayNode array = JsonNodeFactory.instance.arrayNode();
    values.forEach(array::add);
    return array;
  }
}
