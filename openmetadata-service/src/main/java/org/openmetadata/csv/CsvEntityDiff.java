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
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.LabelType;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Pure comparison and normalization helpers used by CSV imports to avoid phantom diffs on unchanged
 * entities and columns (such as {@code null} vs {@code ""}, derived/inherited tag labels, or
 * metadata fields attached on DB read that CSV cells do not carry).
 */
public final class CsvEntityDiff {
  private static final Set<String> VOLATILE_AUDIT_FIELDS =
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
          "fqnHash");

  private static final Set<String> REFERENCE_LIST_FIELDS =
      Set.of(
          "owners",
          "reviewers",
          "domains",
          "parents",
          "defaultRoles",
          "policies",
          "teams",
          "personas",
          "dataProducts",
          "experts");

  private static final Set<String> SINGLE_REFERENCE_FIELDS =
      Set.of(
          "parent",
          "glossary",
          "service",
          "database",
          "databaseSchema",
          "directory",
          "spreadsheet",
          "classification",
          "defaultPersona",
          "testSuite",
          "testDefinition");

  private CsvEntityDiff() {}

  /**
   * Keeps {@code existing} when both the stored value and the CSV cell are empty, preventing {@code
   * null -> ""} phantom JSON patches on untouched columns.
   */
  public static String preserveEmptyAsExisting(final String existing, final String incoming) {
    return nullOrEmpty(incoming) && nullOrEmpty(existing) ? existing : incoming;
  }

  /**
   * Keeps {@code existing} when its direct (non-derived, non-inherited) tag set equals {@code
   * incoming}, avoiding phantom JSON patches caused by read-only TagLabel metadata ({@code
   * description}, {@code style}, {@code labelType}, {@code state}).
   */
  public static List<TagLabel> resolveTags(
      final List<TagLabel> existing, final List<TagLabel> incoming) {
    final List<TagLabel> resolved;
    if (sameDirectTags(existing, incoming)) {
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

  public static boolean sameDirectTags(
      final List<TagLabel> existing, final List<TagLabel> incoming) {
    return directTagKeys(existing).equals(directTagKeys(incoming));
  }

  public static boolean sameDirectReferences(
      final List<EntityReference> existing, final List<EntityReference> incoming) {
    return directReferenceKeys(existing).equals(directReferenceKeys(incoming));
  }

  public static boolean sameOptionalText(final String left, final String right) {
    final boolean result;
    if (nullOrEmpty(left) && nullOrEmpty(right)) {
      result = true;
    } else {
      result = Objects.equals(left, right);
    }
    return result;
  }

  public static boolean sameCertification(
      final AssetCertification left, final AssetCertification right) {
    final String leftFqn =
        left != null && left.getTagLabel() != null ? left.getTagLabel().getTagFQN() : null;
    final String rightFqn =
        right != null && right.getTagLabel() != null ? right.getTagLabel().getTagFQN() : null;
    return sameOptionalText(leftFqn, rightFqn);
  }

  public static boolean sameExtension(final Object left, final Object right) {
    final boolean leftEmpty = isEmptyExtension(left);
    final boolean rightEmpty = isEmptyExtension(right);
    return (leftEmpty && rightEmpty) || Objects.equals(left, right);
  }

  /** Snapshot of all CSV-editable metadata fields on an existing entity before in-place mutation. */
  record EntitySnapshot(
      String displayName,
      String description,
      Set<String> owners,
      Set<String> tags,
      String certification,
      String retentionPeriod,
      String sourceUrl,
      Set<String> domains,
      Object extension,
      String storedProcedureCode,
      String storedProcedureLanguage) {

    static EntitySnapshot capture(final EntityInterface<?> entity) {
      String retentionPeriod = null;
      String sourceUrl = null;
      String code = null;
      String language = null;
      if (entity instanceof Database db) {
        retentionPeriod = db.getRetentionPeriod();
        sourceUrl = db.getSourceUrl();
      } else if (entity instanceof DatabaseSchema schema) {
        retentionPeriod = schema.getRetentionPeriod();
        sourceUrl = schema.getSourceUrl();
      } else if (entity instanceof Table table) {
        retentionPeriod = table.getRetentionPeriod();
        sourceUrl = table.getSourceUrl();
      } else if (entity instanceof StoredProcedure sp) {
        sourceUrl = sp.getSourceUrl();
        final StoredProcedureCode spCode = sp.getStoredProcedureCode();
        if (spCode != null) {
          code = spCode.getCode();
          language = spCode.getLanguage() == null ? null : spCode.getLanguage().value();
        }
      }
      final String certFqn =
          entity.getCertification() != null && entity.getCertification().getTagLabel() != null
              ? entity.getCertification().getTagLabel().getTagFQN()
              : null;
      return new EntitySnapshot(
          entity.getDisplayName(),
          entity.getDescription(),
          directReferenceKeys(entity.getOwners()),
          directTagKeys(entity.getTags()),
          certFqn,
          retentionPeriod,
          sourceUrl,
          directReferenceKeys(entity.getDomains()),
          entity.getExtension(),
          code,
          language);
    }

    boolean matches(final EntityInterface<?> updated) {
      final EntitySnapshot after = capture(updated);
      return sameOptionalText(displayName, after.displayName)
          && sameOptionalText(description, after.description)
          && owners.equals(after.owners)
          && tags.equals(after.tags)
          && sameOptionalText(certification, after.certification)
          && sameOptionalText(retentionPeriod, after.retentionPeriod)
          && sameOptionalText(sourceUrl, after.sourceUrl)
          && domains.equals(after.domains)
          && sameExtension(extension, after.extension)
          && sameOptionalText(storedProcedureCode, after.storedProcedureCode)
          && sameOptionalText(storedProcedureLanguage, after.storedProcedureLanguage);
    }
  }

  private static Set<String> directTagKeys(final List<TagLabel> tags) {
    final Set<String> keys = new HashSet<>();
    for (TagLabel tag : listOrEmpty(tags)) {
      if (isDirectTag(tag)) {
        final String source = tag.getSource() == null ? "" : tag.getSource().value();
        keys.add(source + ":" + tag.getTagFQN());
      }
    }
    return keys;
  }

  private static boolean isDirectTag(final TagLabel tag) {
    return tag != null
        && !nullOrEmpty(tag.getTagFQN())
        && tag.getLabelType() != LabelType.DERIVED
        && tag.getLabelType() != LabelType.PROPAGATED;
  }

  private static Set<String> directReferenceKeys(final List<EntityReference> references) {
    final Set<String> keys = new HashSet<>();
    for (EntityReference ref : listOrEmpty(references)) {
      if (ref != null && !Boolean.TRUE.equals(ref.getInherited())) {
        final String idOrFqn =
            ref.getId() != null
                ? ref.getId().toString()
                : Objects.toString(ref.getFullyQualifiedName(), ref.getName());
        keys.add(Objects.toString(ref.getType(), "") + ":" + idOrFqn);
      }
    }
    return keys;
  }

  /**
   * Conservative full-entity comparison for CSV bulk updates across all entity types. Compares
   * every non-audit field (including {@code extension} custom properties, {@code entityStatus},
   * tags, relationships, synonyms, references, style, and columns) so real edits are never skipped
   * while strictly unchanged rows avoid unnecessary DB/ES writes.
   */
  public static boolean isImportEntityUnchanged(
      final EntityInterface<?> original, final EntityInterface<?> updated) {
    final boolean unchanged;
    if (original == null
        || updated == null
        || !original.getClass().equals(updated.getClass())
        || Boolean.TRUE.equals(original.getDeleted())
        || Boolean.TRUE.equals(updated.getDeleted())) {
      unchanged = false;
    } else {
      final ObjectNode left =
          normalizeEntityNode(JsonUtils.convertValue(original, ObjectNode.class));
      final ObjectNode right =
          normalizeEntityNode(JsonUtils.convertValue(updated, ObjectNode.class));
      left.remove("deleted");
      right.remove("deleted");
      unchanged = left.equals(right);
    }
    return unchanged;
  }

  private static ObjectNode normalizeEntityNode(final ObjectNode source) {
    final ObjectNode normalized = JsonUtils.getObjectMapper().createObjectNode();
    for (Map.Entry<String, JsonNode> entry : source.properties()) {
      final String fieldName = entry.getKey();
      final JsonNode value = entry.getValue();
      if (!VOLATILE_AUDIT_FIELDS.contains(fieldName) && !isEmptyNode(value)) {
        putNormalizedField(normalized, fieldName, value);
      }
    }
    return normalized;
  }

  private static void putNormalizedField(
      final ObjectNode target, final String fieldName, final JsonNode value) {
    if ("tags".equals(fieldName) && value.isArray()) {
      final ArrayNode normalizedTags = normalizeTagArray((ArrayNode) value);
      if (!normalizedTags.isEmpty()) {
        target.set(fieldName, normalizedTags);
      }
    } else if (REFERENCE_LIST_FIELDS.contains(fieldName) && value.isArray()) {
      final ArrayNode normalizedRefs = normalizeReferenceArray((ArrayNode) value);
      if (!normalizedRefs.isEmpty()) {
        target.set(fieldName, normalizedRefs);
      }
    } else if (SINGLE_REFERENCE_FIELDS.contains(fieldName) && value.isObject()) {
      target.put(fieldName, referenceKey(value));
    } else if ("relatedTerms".equals(fieldName) && value.isArray()) {
      final ArrayNode normalizedRelated = normalizeRelatedTerms((ArrayNode) value);
      if (!normalizedRelated.isEmpty()) {
        target.set(fieldName, normalizedRelated);
      }
    } else if ("certification".equals(fieldName) && value.isObject()) {
      final String certFqn = textAt(value.path("tagLabel"), "tagFQN");
      if (!nullOrEmpty(certFqn)) {
        target.put(fieldName, certFqn);
      }
    } else if ("columns".equals(fieldName) && value.isArray()) {
      final ArrayNode normalizedCols = normalizeColumnArray((ArrayNode) value);
      if (!normalizedCols.isEmpty()) {
        target.set(fieldName, normalizedCols);
      }
    } else {
      target.set(fieldName, value);
    }
  }

  private static ArrayNode normalizeTagArray(final ArrayNode tags) {
    final Set<String> keys = new TreeSet<>();
    for (JsonNode tag : tags) {
      final String labelType = textAt(tag, "labelType");
      final String tagFqn = textAt(tag, "tagFQN");
      if (!nullOrEmpty(tagFqn)
          && !LabelType.DERIVED.value().equals(labelType)
          && !LabelType.PROPAGATED.value().equals(labelType)) {
        keys.add(Objects.toString(textAt(tag, "source"), "") + ":" + tagFqn);
      }
    }
    final ArrayNode out = JsonUtils.getObjectMapper().createArrayNode();
    keys.forEach(out::add);
    return out;
  }

  private static ArrayNode normalizeReferenceArray(final ArrayNode refs) {
    final Set<String> keys = new TreeSet<>();
    for (JsonNode ref : refs) {
      if (ref.isObject() && !ref.path("inherited").asBoolean(false)) {
        keys.add(referenceKey(ref));
      }
    }
    final ArrayNode out = JsonUtils.getObjectMapper().createArrayNode();
    keys.forEach(out::add);
    return out;
  }

  private static ArrayNode normalizeRelatedTerms(final ArrayNode related) {
    final Set<String> keys = new TreeSet<>();
    for (JsonNode item : related) {
      if (item.isObject()) {
        final String relType = Objects.toString(textAt(item, "relationType"), "");
        final JsonNode term = item.path("term");
        final String refKey = term.isObject() ? referenceKey(term) : referenceKey(item);
        keys.add(relType + "|" + refKey);
      }
    }
    final ArrayNode out = JsonUtils.getObjectMapper().createArrayNode();
    keys.forEach(out::add);
    return out;
  }

  private static ArrayNode normalizeColumnArray(final ArrayNode columns) {
    final List<ObjectNode> normalizedList = new ArrayList<>(columns.size());
    for (JsonNode col : columns) {
      if (col.isObject()) {
        normalizedList.add(normalizeColumnNode((ObjectNode) col));
      }
    }
    normalizedList.sort(Comparator.comparing(node -> Objects.toString(textAt(node, "name"), "")));
    final ArrayNode out = JsonUtils.getObjectMapper().createArrayNode();
    normalizedList.forEach(out::add);
    return out;
  }

  private static ObjectNode normalizeColumnNode(final ObjectNode column) {
    final ObjectNode out = JsonUtils.getObjectMapper().createObjectNode();
    for (Map.Entry<String, JsonNode> entry : column.properties()) {
      final String fieldName = entry.getKey();
      final JsonNode value = entry.getValue();
      if (!isEmptyNode(value)) {
        if ("tags".equals(fieldName) && value.isArray()) {
          final ArrayNode normalizedTags = normalizeTagArray((ArrayNode) value);
          if (!normalizedTags.isEmpty()) {
            out.set(fieldName, normalizedTags);
          }
        } else if ("children".equals(fieldName) && value.isArray()) {
          final ArrayNode normalizedChildren = normalizeColumnArray((ArrayNode) value);
          if (!normalizedChildren.isEmpty()) {
            out.set(fieldName, normalizedChildren);
          }
        } else {
          out.set(fieldName, value);
        }
      }
    }
    return out;
  }

  private static String referenceKey(final JsonNode ref) {
    final String type = Objects.toString(textAt(ref, "type"), "");
    final String id = textAt(ref, "id");
    final String fqn = textAt(ref, "fullyQualifiedName");
    final String name = textAt(ref, "name");
    final String identity =
        !nullOrEmpty(id) ? id : (!nullOrEmpty(fqn) ? fqn : Objects.toString(name, ""));
    return type + ":" + identity;
  }

  private static String textAt(final JsonNode node, final String field) {
    final JsonNode child = node.path(field);
    return child.isTextual() ? child.asText() : null;
  }

  private static boolean isEmptyNode(final JsonNode node) {
    final boolean empty;
    if (node == null || node.isNull() || node.isMissingNode()) {
      empty = true;
    } else if (node.isTextual()) {
      empty = node.asText().isEmpty();
    } else if (node.isArray() || node.isObject()) {
      empty = node.isEmpty();
    } else {
      empty = false;
    }
    return empty;
  }

  private static boolean isEmptyExtension(final Object extension) {
    final boolean empty;
    if (extension == null) {
      empty = true;
    } else if (extension instanceof Map<?, ?> map) {
      empty = map.isEmpty();
    } else {
      empty = false;
    }
    return empty;
  }
}
