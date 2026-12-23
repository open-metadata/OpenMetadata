/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.csv;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.tags.TagLabelUtil;

/**
 * The one definition of "this CSV row changes nothing" for imports. Both sides are reduced to a
 * comparable JSON form that drops audit fields, inherited references and system-generated tags, and
 * keeps everything else, so a new entity field is compared without touching this class.
 */
public final class CsvEntityDiff {
  private static final Set<String> IGNORED_FIELDS =
      Set.of(
          "id",
          "version",
          "updatedAt",
          "updatedBy",
          "impersonatedBy",
          "createdAt",
          "createdBy",
          "changeDescription",
          "incrementalChangeDescription",
          "href",
          "followers",
          "votes",
          "fqnHash",
          "deleted");

  private static final String CERTIFICATION = "certification";
  private static final String TAG_LABEL = "tagLabel";
  private static final String EXTENSION = "extension";
  private static final String DOMAINS_PATH = "/domains";
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private CsvEntityDiff() {}

  /**
   * A stored entity's comparable form, captured before an import mutates the entity in place.
   * {@code inheritedReferences} are the stored side's inherited references, keyed by the field
   * they sit in: an export writes them as plain cells, so the same reference coming back in that
   * field is not an edit, while the same reference added to another field is. Inherited domains are
   * left out: an export writes them as a blank cell, so a filled one is always an edit.
   */
  public record Baseline(
      Class<?> entityClass, JsonNode comparable, Set<String> inheritedReferences) {
    public boolean matches(final EntityInterface<?> incoming) {
      return incoming != null
          && entityClass.equals(incoming.getClass())
          && !Boolean.TRUE.equals(incoming.getDeleted())
          && comparable.equals(comparableForm(incoming, inheritedReferences));
    }
  }

  /** Null for a missing or soft-deleted entity: restoring one is always a write. */
  public static Baseline capture(final EntityInterface<?> stored) {
    Baseline baseline = null;
    if (stored != null && !Boolean.TRUE.equals(stored.getDeleted())) {
      final Set<String> inherited = new HashSet<>();
      collectInheritedReferences(JsonUtils.valueToTree(stored), "", inherited);
      baseline =
          new Baseline(stored.getClass(), comparableForm(stored, Set.of()), Set.copyOf(inherited));
    }
    return baseline;
  }

  public static boolean isUnchanged(
      final EntityInterface<?> stored, final EntityInterface<?> incoming) {
    final Baseline baseline = capture(stored);
    return baseline != null && baseline.matches(incoming);
  }

  /**
   * Keeps {@code existing} when both the stored value and the CSV cell are empty, preventing {@code
   * null -> ""} phantom JSON patches on untouched columns.
   */
  public static String preserveEmptyAsExisting(final String existing, final String incoming) {
    return nullOrEmpty(incoming) && nullOrEmpty(existing) ? existing : incoming;
  }

  /**
   * Keeps {@code existing} when its tags other than system-generated ones equal {@code incoming},
   * avoiding phantom JSON patches caused by read-only TagLabel metadata ({@code description},
   * {@code style}, {@code state}).
   */
  public static List<TagLabel> resolveTags(
      final List<TagLabel> existing, final List<TagLabel> incoming) {
    final List<TagLabel> resolved;
    if (tagKeys(existing).equals(tagKeys(incoming))) {
      resolved = existing;
    } else {
      resolved = nullOrEmpty(incoming) ? null : incoming;
    }
    return resolved;
  }

  /** Computes the next 1-based ordinal position for a newly added column among its siblings. */
  public static int nextOrdinalPosition(final List<Column> siblings) {
    int maxPosition = 0;
    for (Column sibling : listOrEmpty(siblings)) {
      if (sibling.getOrdinalPosition() != null && sibling.getOrdinalPosition() > maxPosition) {
        maxPosition = sibling.getOrdinalPosition();
      }
    }
    return maxPosition + 1;
  }

  private static Set<String> tagKeys(final List<TagLabel> tags) {
    final Set<String> keys = new HashSet<>();
    for (TagLabel tag : listOrEmpty(tags)) {
      if (tag != null && !nullOrEmpty(tag.getTagFQN()) && !TagLabelUtil.isSystemGenerated(tag)) {
        keys.add(tagKey(tag.getSource() == null ? null : tag.getSource().value(), tag.getTagFQN()));
      }
    }
    return keys;
  }

  private static JsonNode comparableForm(
      final EntityInterface<?> entity, final Set<String> droppedReferences) {
    final ObjectNode tree = (ObjectNode) JsonUtils.valueToTree(entity);
    IGNORED_FIELDS.forEach(tree::remove);
    final JsonNode certification = tree.path(CERTIFICATION).path(TAG_LABEL);
    if (!certification.isMissingNode()) {
      tree.set(CERTIFICATION, certification);
    }
    return normalize(tree, "", droppedReferences);
  }

  private static JsonNode normalize(
      final JsonNode node, final String path, final Set<String> droppedReferences) {
    final JsonNode normalized;
    if (isReference(node)) {
      final String key = referenceKey(node);
      final boolean dropped = isInherited(node) || droppedReferences.contains(scopedKey(path, key));
      normalized = dropped ? null : TextNode.valueOf(key);
    } else if (isTag(node)) {
      normalized = normalizeTag(node);
    } else if (node.isObject()) {
      normalized = normalizeObject(node, path, droppedReferences);
    } else if (node.isArray()) {
      normalized = normalizeArray(node, path, droppedReferences);
    } else {
      normalized = node;
    }
    return isEmpty(normalized) ? null : normalized;
  }

  private static JsonNode normalizeTag(final JsonNode node) {
    final TagLabel tag = JsonUtils.convertValue(node, TagLabel.class);
    return TagLabelUtil.isSystemGenerated(tag)
        ? null
        : TextNode.valueOf(tagKey(textAt(node, "source"), tag.getTagFQN()));
  }

  private static ObjectNode normalizeObject(
      final JsonNode node, final String path, final Set<String> droppedReferences) {
    final ObjectNode out = NODES.objectNode();
    for (Map.Entry<String, JsonNode> field : node.properties()) {
      final JsonNode value =
          EXTENSION.equals(field.getKey())
              ? normalizeCustomProperties(field.getValue())
              : normalize(field.getValue(), path + "/" + field.getKey(), droppedReferences);
      if (value != null) {
        out.set(field.getKey(), value);
      }
    }
    return out;
  }

  /**
   * Custom property values are user data whose keys can be any name (e.g. a table column called
   * {@code id} or {@code name}), so they are compared as stored. Only a value that is itself a
   * reference, or a list of them, is reduced to its key.
   */
  private static JsonNode normalizeCustomProperties(final JsonNode extension) {
    final ObjectNode out = NODES.objectNode();
    for (Map.Entry<String, JsonNode> property : extension.properties()) {
      final JsonNode value = property.getValue();
      final JsonNode normalized =
          isReference(value) || isReferenceList(value)
              ? normalize(value, EXTENSION, Set.of())
              : plainValue(value);
      if (!isEmpty(normalized)) {
        out.set(property.getKey(), normalized);
      }
    }
    return out.isEmpty() ? null : out;
  }

  /**
   * The same value whichever side wrote it: a row writes a missing table cell as a blank one, and
   * reads whole numbers as longs.
   */
  private static JsonNode plainValue(final JsonNode node) {
    final JsonNode plain;
    if (node.isObject()) {
      final ObjectNode cells = NODES.objectNode();
      node.properties().stream()
          .filter(cell -> !isEmpty(cell.getValue()))
          .forEach(cell -> cells.set(cell.getKey(), plainValue(cell.getValue())));
      plain = cells;
    } else if (node.isArray()) {
      final ArrayNode items = NODES.arrayNode();
      node.forEach(item -> items.add(plainValue(item)));
      plain = items;
    } else {
      plain = node.isInt() ? NODES.numberNode(node.longValue()) : node;
    }
    return plain;
  }

  private static boolean isReferenceList(final JsonNode node) {
    return node.isArray() && node.valueStream().allMatch(CsvEntityDiff::isReference);
  }

  /**
   * Reference and tag lists, and lists of named objects such as columns, are compared as sets: their
   * stored order is not something a CSV row edits.
   */
  private static ArrayNode normalizeArray(
      final JsonNode node, final String path, final Set<String> droppedReferences) {
    final List<JsonNode> items = new ArrayList<>(node.size());
    boolean allKeys = true;
    boolean allNamed = true;
    for (JsonNode element : node) {
      allKeys &= isReference(element) || isTag(element);
      allNamed &= element.isObject() && element.path("name").isTextual();
      final JsonNode value = normalize(element, elementPath(path, element), droppedReferences);
      if (value != null) {
        items.add(value);
      }
    }
    if (allKeys) {
      items.sort(Comparator.comparing(JsonNode::asText));
    } else if (allNamed) {
      items.sort(Comparator.comparing(item -> item.path("name").asText()));
    }
    final ArrayNode out = NODES.arrayNode();
    items.forEach(out::add);
    return out;
  }

  private static void collectInheritedReferences(
      final JsonNode node, final String path, final Set<String> found) {
    if (isReference(node) && isInherited(node) && !DOMAINS_PATH.equals(path)) {
      found.add(scopedKey(path, referenceKey(node)));
    } else if (node.isObject()) {
      node.properties()
          .forEach(f -> collectInheritedReferences(f.getValue(), path + "/" + f.getKey(), found));
    } else if (node.isArray()) {
      node.forEach(
          element -> collectInheritedReferences(element, elementPath(path, element), found));
    }
  }

  /** Elements of a named list (e.g. columns) are told apart by name, those of a reference list share the list's path. */
  private static String elementPath(final String path, final JsonNode element) {
    final JsonNode name = element.path("name");
    return element.isObject() && name.isTextual() && !isReference(element)
        ? path + "/" + name.asText()
        : path;
  }

  private static String scopedKey(final String path, final String referenceKey) {
    return path + "|" + referenceKey;
  }

  private static boolean isReference(final JsonNode node) {
    return node.isObject() && node.path("id").isTextual() && node.path("type").isTextual();
  }

  private static boolean isTag(final JsonNode node) {
    return node.isObject() && node.path("tagFQN").isTextual();
  }

  private static boolean isInherited(final JsonNode node) {
    return node.path("inherited").asBoolean(false);
  }

  private static String referenceKey(final JsonNode reference) {
    return reference.path("type").asText() + ":" + reference.path("id").asText();
  }

  private static String tagKey(final String source, final String tagFqn) {
    return Objects.toString(source, "") + ":" + tagFqn;
  }

  private static String textAt(final JsonNode node, final String field) {
    final JsonNode child = node.path(field);
    return child.isTextual() ? child.asText() : null;
  }

  private static boolean isEmpty(final JsonNode node) {
    final boolean empty;
    if (node == null || node.isNull() || node.isMissingNode()) {
      empty = true;
    } else if (node.isTextual()) {
      empty = node.asText().isEmpty();
    } else {
      empty = node.isContainerNode() && node.isEmpty();
    }
    return empty;
  }
}
