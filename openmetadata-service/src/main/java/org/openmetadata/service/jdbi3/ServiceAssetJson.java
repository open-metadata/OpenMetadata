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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.Entity.API_ENDPOINT;
import static org.openmetadata.service.Entity.CONTAINER;
import static org.openmetadata.service.Entity.DASHBOARD_DATA_MODEL;
import static org.openmetadata.service.Entity.MLMODEL;
import static org.openmetadata.service.Entity.PIPELINE;
import static org.openmetadata.service.Entity.SEARCH_INDEX;
import static org.openmetadata.service.Entity.TOPIC;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.tags.TagLabelUtil;

/**
 * Reads and edits service assets as JSON, so one walker serves every asset type: where an asset
 * keeps its columns, fields, tasks or features, and how a CSV row's values are written onto the
 * asset or one of those nested nodes. A nested node is identified by its own {@code
 * fullyQualifiedName}; columns and fields nest further under {@code children}.
 */
final class ServiceAssetJson {
  static final String TYPE_SEPARATOR = ".";
  private static final String CHILDREN = "children";
  private static final String FULLY_QUALIFIED_NAME = "fullyQualifiedName";
  private static final TypeReference<List<TagLabel>> TAG_LABELS = new TypeReference<>() {};
  private static final TypeReference<List<EntityReference>> REFERENCES = new TypeReference<>() {};

  /** One nested list: its row kind and the path from the asset root to the array. */
  record Nesting(String kind, List<String> path) {}

  private static final Map<String, List<Nesting>> BY_ASSET_TYPE =
      Map.of(
          DASHBOARD_DATA_MODEL, List.of(new Nesting("column", List.of("columns"))),
          CONTAINER, List.of(new Nesting("column", List.of("dataModel", "columns"))),
          TOPIC, List.of(new Nesting("field", List.of("messageSchema", "schemaFields"))),
          SEARCH_INDEX, List.of(new Nesting("field", List.of("fields"))),
          API_ENDPOINT,
              List.of(
                  new Nesting("field", List.of("requestSchema", "schemaFields")),
                  new Nesting("field", List.of("responseSchema", "schemaFields"))),
          PIPELINE, List.of(new Nesting("task", List.of("tasks"))),
          MLMODEL, List.of(new Nesting("feature", List.of("mlFeatures"))));

  /** A nested node and the row type it is exported under, e.g. {@code topic.field}. */
  record NestedNode(String rowType, ObjectNode node) {}

  private ServiceAssetJson() {}

  /** Every nested row type the layout knows, e.g. {@code topic.field}. */
  static Set<String> nestedRowTypes() {
    return BY_ASSET_TYPE.entrySet().stream()
        .flatMap(
            asset -> asset.getValue().stream().map(nesting -> rowType(asset.getKey(), nesting)))
        .collect(Collectors.toUnmodifiableSet());
  }

  static boolean isNestedRowType(String rowType) {
    return rowType != null && rowType.contains(TYPE_SEPARATOR);
  }

  static String assetTypeOf(String rowType) {
    return isNestedRowType(rowType)
        ? rowType.substring(0, rowType.indexOf(TYPE_SEPARATOR))
        : rowType;
  }

  static boolean isKnownNestedRowType(String rowType) {
    return nestings(assetTypeOf(rowType)).stream()
        .anyMatch(nesting -> rowType(assetTypeOf(rowType), nesting).equals(rowType));
  }

  /** The asset fields that must be loaded for its nested nodes to be present. */
  static Set<String> nestedFields(String assetType) {
    Set<String> fields = new LinkedHashSet<>();
    nestings(assetType).forEach(nesting -> fields.add(nesting.path().getFirst()));
    return fields;
  }

  /** Every nested node of {@code asset}, depth first, in the order the asset stores them. */
  static List<NestedNode> nestedNodes(String assetType, JsonNode asset) {
    List<NestedNode> nodes = new ArrayList<>();
    for (Nesting nesting : nestings(assetType)) {
      collect(rowType(assetType, nesting), arrayAt(asset, nesting.path()), nodes);
    }
    return nodes;
  }

  /** The nested node whose fully qualified name is {@code fqn}, or null. */
  static ObjectNode findNested(String assetType, JsonNode asset, String fqn) {
    ObjectNode found = null;
    for (NestedNode nested : nestedNodes(assetType, asset)) {
      if (found == null && fqn.equals(nested.node().path(FULLY_QUALIFIED_NAME).asText())) {
        found = nested.node();
      }
    }
    return found;
  }

  private static List<Nesting> nestings(String assetType) {
    return BY_ASSET_TYPE.getOrDefault(assetType, List.of());
  }

  private static String rowType(String assetType, Nesting nesting) {
    return assetType + TYPE_SEPARATOR + nesting.kind();
  }

  private static JsonNode arrayAt(JsonNode asset, List<String> path) {
    JsonNode node = asset;
    for (String step : path) {
      node = node == null ? null : node.get(step);
    }
    return node;
  }

  private static void collect(String rowType, JsonNode array, List<NestedNode> nodes) {
    if (array != null && array.isArray()) {
      for (JsonNode element : array) {
        if (element instanceof ObjectNode node) {
          nodes.add(new NestedNode(rowType, node));
          collect(rowType, node.get(CHILDREN), nodes);
        }
      }
    }
  }

  static List<TagLabel> tagsOf(JsonNode node) {
    JsonNode tags = node.get("tags");
    return tags == null || !tags.isArray() ? List.of() : JsonUtils.convertValue(tags, TAG_LABELS);
  }

  static void setText(ObjectNode node, String field, String value) {
    if (value == null || value.isEmpty()) {
      node.remove(field);
    } else {
      node.put(field, value);
    }
  }

  // Labels the system derives (from glossary terms, classification agents) are not in the CSV,
  // so they are kept rather than removed by every edit to the row.
  static void setTags(ObjectNode node, List<TagLabel> tags) {
    List<TagLabel> stored = tagsOf(node);
    List<TagLabel> merged = new ArrayList<>(tags == null ? List.of() : tags);
    stored.stream().filter(TagLabelUtil::isSystemGenerated).forEach(merged::add);
    if (!tagKeys(merged).equals(tagKeys(stored))) {
      node.set("tags", JsonUtils.valueToTree(merged));
    }
  }

  private static Set<String> tagKeys(List<TagLabel> tags) {
    return tags.stream()
        .map(tag -> tag.getSource() + ":" + tag.getTagFQN())
        .collect(Collectors.toSet());
  }

  // Resolved references carry fewer fields than stored ones; replacing an unchanged list would
  // patch every row that only edited a description.
  static void setReferences(ObjectNode node, String field, List<EntityReference> references) {
    List<EntityReference> parsed = references == null ? List.of() : references;
    List<EntityReference> stored =
        node.has(field) ? JsonUtils.convertValue(node.get(field), REFERENCES) : List.of();
    if (!referenceIds(parsed).equals(referenceIds(stored))) {
      node.set(field, JsonUtils.valueToTree(parsed));
    }
  }

  private static Set<UUID> referenceIds(List<EntityReference> references) {
    return references.stream()
        .map(EntityReference::getId)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  // A parsed certification is stamped with the current time, so an unchanged level keeps the
  // stored one and its dates.
  static void setCertification(ObjectNode node, AssetCertification certification) {
    String stored = node.path("certification").path("tagLabel").path("tagFQN").asText("");
    String parsed =
        certification == null || certification.getTagLabel() == null
            ? ""
            : certification.getTagLabel().getTagFQN();
    if (!stored.equals(parsed)) {
      setValue(node, "certification", certification);
    }
  }

  static void setValue(ObjectNode node, String field, Object value) {
    boolean empty = value == null || (value instanceof Map<?, ?> map && map.isEmpty());
    if (empty) {
      node.remove(field);
    } else {
      node.set(field, JsonUtils.valueToTree(value));
    }
  }
}
