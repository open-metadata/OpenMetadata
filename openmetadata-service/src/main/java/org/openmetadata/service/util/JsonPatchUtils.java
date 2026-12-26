/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.util;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.resources.ai.AISkillVisibility;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

/**
 * Decides which operations a JSON Patch needs. Every location an operation touches counts: its
 * {@code path} and, for {@code copy} and {@code move}, its {@code from}. A field name selects a
 * narrower operation than EditAll only where it is a declared field of the entity's type, not a key
 * of a map or of an untyped object. A field registered with {@link
 * ResourceRegistry#authorizeFieldByChange} has no operation here: its repository authorizes what the
 * patch changes in it. ADR:2026-11-03-a-patch-is-authorized-at-every-location-it-touches
 */
@Slf4j
public class JsonPatchUtils {
  private static final String FROM_MEMBER = "from";
  private static final String PATH_MEMBER = "path";
  private static final String OP_MEMBER = "op";
  private static final String TEST_OPERATION = "test";
  private static final String MOVE_OPERATION = "move";
  private static final String REMOVE_OPERATION = "remove";
  private static final String ROOT_POINTER = "/";
  private static final String TAGS_FIELD = "tags";
  private static final String TAG_FQN_FIELD = "tagFQN";
  private static final String SOURCE_FIELD = "source";
  private static final String LABEL_TYPE_FIELD = "labelType";
  private static final String DERIVED = TagLabel.LabelType.DERIVED.value();
  private static final String NAME_FIELD = "name";
  private static final String NAME_KEY = "@";
  private static final String DATA_TYPE_FIELD = "dataType";
  private static final String ARRAY_DATA_TYPE_FIELD = "arrayDataType";
  // Updaters that give a re-added object its old labels when the write sends it none: columns
  // (EntityRepository.updateColumns) and search index fields.
  private static final String COLUMNS_SEGMENT = "/columns/";
  private static final String SEARCH_INDEX_FIELDS = "/fields/";
  private static final String EXTENSION_POINTER = ROOT_POINTER + Entity.FIELD_EXTENSION;
  private static final Set<String> CHANGE_DESCRIPTIONS =
      Set.of("changeDescription", "incrementalChangeDescription");
  private static final int MAX_INTROSPECTED_TYPES = 1000;
  private static final Set<MetadataOperation> LABEL_OPERATIONS =
      Set.of(
          MetadataOperation.EDIT_ALL,
          MetadataOperation.EDIT_TAGS,
          MetadataOperation.EDIT_TIER,
          MetadataOperation.EDIT_CERTIFICATION,
          MetadataOperation.EDIT_GLOSSARY_TERMS);

  // Every operation a label of a known source maps to. EditAll stays out: the roles that edit
  // labels without it (Data Consumer, Data Steward) must still reach the error of a stale patch.
  private static final Set<MetadataOperation> EVERY_LABEL_EDIT =
      Set.of(
          MetadataOperation.EDIT_TAGS,
          MetadataOperation.EDIT_TIER,
          MetadataOperation.EDIT_CERTIFICATION,
          MetadataOperation.EDIT_GLOSSARY_TERMS);

  // JSON field name -> declared type, per bean class; entity types and their nested types only.
  private static final Cache<Class<?>, Map<String, JavaType>> BEAN_FIELDS =
      Caffeine.newBuilder().maximumSize(MAX_INTROSPECTED_TYPES).build();

  private JsonPatchUtils() {}

  /** Check source visibility before resolving edit operations, which may apply the patch to compare tags. */
  public static void authorize(
      final Authorizer authorizer,
      final SecurityContext caller,
      final ResourceContextInterface resource,
      final JsonPatch patch) {
    final String type = resource.getResource();
    if (Entity.AI_SKILL.equals(type) && AISkillVisibility.requiresPackageRead(patch)) {
      authorizer.authorize(
          caller, new OperationContext(type, MetadataOperation.VIEW_ALL), resource);
    }
    authorizer.authorize(caller, new OperationContext(type, patch), resource);
  }

  public static Set<MetadataOperation> getMetadataOperations(
      ResourceContextInterface resourceContextInterface, JsonPatch jsonPatch) {
    return getMetadataOperations(
        resourceContextInterface.getResource(), resourceContextInterface.getEntity(), jsonPatch);
  }

  /** The operations needed to apply {@code jsonPatch} to {@code originalEntity}, if known. */
  public static Set<MetadataOperation> getMetadataOperations(
      String resourceType, EntityInterface<?> originalEntity, JsonPatch jsonPatch) {
    Set<MetadataOperation> uniqueOperations = new HashSet<>();
    Class<?> entityClass =
        originalEntity != null ? originalEntity.getClass() : entityClass(resourceType);
    Set<String> authorizedByChange = ResourceRegistry.fieldsAuthorizedByChange(resourceType);
    boolean tagsAffected = false;

    for (String location : locationsWithAnOperation(jsonPatch, authorizedByChange)) {
      MetadataOperation metadataOperation =
          getMetadataOperation(location, resourceType, entityClass);
      if (metadataOperation.equals(MetadataOperation.EDIT_TAGS)) {
        tagsAffected = true;
      } else {
        uniqueOperations.add(metadataOperation);
      }
    }
    if (uniqueOperations.contains(MetadataOperation.EDIT_ALL)) {
      // EditAll stands in for the other field operations: the seeded bot policies deny
      // EditDisplayName outright, and ingestion patches that rewrite the entity also fill in
      // display names. The label operations below are still added, so a deny conditioned on
      // tags applies whatever else the patch touches.
      uniqueOperations.retainAll(Set.of(MetadataOperation.EDIT_ALL));
    }
    if (isCustomPropertyPatch(jsonPatch, entityClass)) {
      // Added after the collapse above: a value the caller may not view is not theirs to write or
      // read back through a copy, move or test
      // (ADR:2026-12-03-custom-property-values-need-view-custom-fields).
      uniqueOperations.add(MetadataOperation.VIEW_CUSTOM_FIELDS);
    }
    if (tagsAffected && originalEntity == null) {
      // Without the entity there is no way to tell which labels change.
      uniqueOperations.addAll(Set.of(MetadataOperation.EDIT_ALL, MetadataOperation.EDIT_TAGS));
    } else if (tagsAffected) {
      Set<MetadataOperation> tagOperations =
          tagOperations(originalEntity, jsonPatch, authorizedByChange);
      // A patch that touches tags without changing a label still writes the entity.
      uniqueOperations.addAll(
          tagOperations.isEmpty() ? Set.of(MetadataOperation.EDIT_TAGS) : tagOperations);
      LOG.debug("Returning patch operations {}", uniqueOperations);
    }
    if (uniqueOperations.isEmpty()) {
      // An empty patch changes nothing, but its response carries the entity.
      uniqueOperations.add(MetadataOperation.VIEW_BASIC);
    }
    return uniqueOperations;
  }

  /**
   * The locations a patch operation touches: its {@code path} and, when present, its {@code
   * from}. A location that is missing or not a string is reported as the document root.
   */
  public static List<String> touchedLocations(JsonValue patchOperation) {
    if (!(patchOperation instanceof JsonObject operation)) {
      return List.of("");
    }
    List<String> locations = new ArrayList<>(2);
    locations.add(location(operation, PATH_MEMBER));
    if (operation.containsKey(FROM_MEMBER)) {
      locations.add(location(operation, FROM_MEMBER));
    }
    return locations;
  }

  /** Every location the operations of {@code jsonPatch} touch; see {@link #touchedLocations}. */
  public static List<String> touchedLocations(JsonPatch jsonPatch) {
    List<String> locations = new ArrayList<>();
    for (JsonValue operation : jsonPatch.toJsonArray()) {
      locations.addAll(touchedLocations(operation));
    }
    return locations;
  }

  private static boolean isCustomPropertyPatch(JsonPatch jsonPatch, Class<?> entityClass) {
    return entityClass != null
        && declaredFields(JsonUtils.getObjectMapper().constructType(entityClass))
            .containsKey(Entity.FIELD_EXTENSION)
        && touchedLocations(jsonPatch).stream()
            .anyMatch(location -> isAtOrUnder(location, EXTENSION_POINTER));
  }

  private static String location(JsonObject operation, String member) {
    return operation.get(member) instanceof JsonString value ? value.getString() : "";
  }

  /**
   * Whether an operation of {@code jsonPatch} reads a value from another location of the document,
   * as {@code copy} and {@code move} do through their {@code from} member.
   */
  public static boolean readsFromAnotherPath(JsonPatch jsonPatch) {
    // jakarta JsonPatch exposes its operations as untyped JsonValues; each operation is a JSON
    // object.
    return jsonPatch.toJsonArray().stream()
        .anyMatch(
            operation -> operation instanceof JsonObject object && object.containsKey(FROM_MEMBER));
  }

  /** Whether an operation of {@code jsonPatch} reads a value from under {@code pointerPrefix}. */
  public static boolean readsFrom(JsonPatch jsonPatch, String pointerPrefix) {
    return jsonPatch.toJsonArray().stream()
        .filter(
            operation -> operation instanceof JsonObject object && object.containsKey(FROM_MEMBER))
        .map(operation -> location(operation.asJsonObject(), FROM_MEMBER))
        .anyMatch(from -> isAtOrUnder(from, pointerPrefix));
  }

  /**
   * Whether {@code location} is {@code pointer}, lies under it, or is the document root, which
   * contains it.
   */
  public static boolean isAtOrUnder(String location, String pointer) {
    return location.isEmpty()
        || ROOT_POINTER.equals(location)
        || location.equals(pointer)
        || location.startsWith(pointer + ROOT_POINTER);
  }

  /**
   * Whether an operation of {@code jsonPatch} writes the document root ({@code ""} or {@code "/"}),
   * so it can change any field. {@link JsonUtils#extractPatchedFields} skips root paths, which makes
   * a root replace bundled with, say, a {@code /description} edit look like a description edit alone;
   * a check that keys off the patched fields must ask this as well. A {@code test} operation only
   * reads the document, so a root {@code test} does not count.
   */
  public static boolean replacesWholeDocument(JsonPatch jsonPatch) {
    return jsonPatch.toJsonArray().stream()
        .anyMatch(
            operation -> {
              if (!(operation instanceof JsonObject object)
                  || TEST_OPERATION.equals(object.getString(OP_MEMBER, null))) {
                return false;
              }
              String path = object.getString(PATH_MEMBER, null);
              return path == null || path.isEmpty() || ROOT_POINTER.equals(path);
            });
  }

  /**
   * The tag operations of a patch of an entity that may have fields authorized by change. The
   * patch is applied here before any permission is decided, so those fields stay out of it: an edit
   * of one is left to its repository and the entity is compared without them, so that neither a
   * failed {@code test} nor an error message answers with what they hold. A value read out of one
   * into another location could become any label, so it needs every label operation.
   */
  private static Set<MetadataOperation> tagOperations(
      EntityInterface<?> originalEntity, JsonPatch jsonPatch, Set<String> authorizedByChange) {
    Set<MetadataOperation> operations;
    if (authorizedByChange.isEmpty()) {
      operations = tagOperations(originalEntity, jsonPatch);
    } else if (readsOutOf(jsonPatch, authorizedByChange)) {
      operations = LABEL_OPERATIONS;
    } else {
      operations =
          tagOperations(
              without(originalEntity, authorizedByChange),
              effectOutside(jsonPatch, authorizedByChange));
    }
    return operations;
  }

  private static List<String> locationsWithAnOperation(
      JsonPatch jsonPatch, Set<String> authorizedByChange) {
    return touchedLocations(jsonPatch).stream()
        .filter(location -> !isIn(location, authorizedByChange))
        .toList();
  }

  private static boolean isIn(String location, Set<String> fields) {
    return !fields.isEmpty()
        && location.startsWith(ROOT_POINTER)
        && fields.contains(pointerSegments(location).getFirst());
  }

  private static boolean readsOutOf(JsonPatch jsonPatch, Set<String> fields) {
    return jsonPatch.toJsonArray().stream()
        .anyMatch(
            operation ->
                operation instanceof JsonObject object
                    && object.containsKey(FROM_MEMBER)
                    && isIn(location(object, FROM_MEMBER), fields)
                    && !isIn(location(object, PATH_MEMBER), fields));
  }

  /** The operations of {@code jsonPatch} as they change the entity outside {@code fields}. */
  private static JsonPatch effectOutside(JsonPatch jsonPatch, Set<String> fields) {
    JsonArrayBuilder kept = Json.createArrayBuilder();
    jsonPatch.toJsonArray().stream()
        .map(operation -> effectOutside(operation, fields))
        .flatMap(Optional::stream)
        .forEach(kept::add);
    return Json.createPatch(kept.build());
  }

  // A move into one of the fields still takes its value away from where it was.
  private static Optional<JsonValue> effectOutside(JsonValue operation, Set<String> fields) {
    Optional<JsonValue> effect = Optional.of(operation);
    if (operation instanceof JsonObject object && isIn(location(object, PATH_MEMBER), fields)) {
      effect =
          movesFromOutside(object, fields)
              ? Optional.of(removalOf(location(object, FROM_MEMBER)))
              : Optional.empty();
    }
    return effect;
  }

  private static boolean movesFromOutside(JsonObject operation, Set<String> fields) {
    return MOVE_OPERATION.equals(operation.getString(OP_MEMBER, null))
        && operation.get(FROM_MEMBER) instanceof JsonString from
        && !isIn(from.getString(), fields);
  }

  private static JsonValue removalOf(String location) {
    return Json.createObjectBuilder()
        .add(OP_MEMBER, REMOVE_OPERATION)
        .add(PATH_MEMBER, location)
        .build();
  }

  // The change descriptions go too: they record the values of those fields.
  @SuppressWarnings("unchecked")
  private static EntityInterface<?> without(EntityInterface<?> entity, Set<String> fields) {
    ObjectNode json = (ObjectNode) JsonUtils.valueToTree(entity);
    json.remove(fields);
    json.remove(CHANGE_DESCRIPTIONS);
    return JsonUtils.treeToValue(json, (Class<EntityInterface<?>>) entity.getClass());
  }

  /**
   * The tag operations a patch needs: one per label that it adds or removes, where a label is
   * compared together with the object that carries it, so moving a label counts as removing it
   * from one place and adding it to another. The patched entity is built with the call {@code
   * EntityRepository} stores through, so the labels compared are the labels written.
   */
  private static Set<MetadataOperation> tagOperations(
      EntityInterface<?> originalEntity, JsonPatch jsonPatch) {
    EntityInterface<?> patchedEntity = patchedOrNull(originalEntity, jsonPatch);
    return patchedEntity == null
        ? EVERY_LABEL_EDIT
        : changedLabelOperations(originalEntity, patchedEntity);
  }

  /**
   * The patch applied before any permission is decided, without its {@code test} operations: they
   * change no label, and whether a guessed value matched must not decide what a caller is asked
   * for. A patch that does not apply gets null, so that it needs the edit of every label and the
   * apply after authorization reports the failure. Whether a path exists can still show, through
   * the operations a refusal lists. ADR:2026-12-15-a-failed-patch-does-not-answer-with-the-entity
   */
  @SuppressWarnings("unchecked")
  private static EntityInterface<?> patchedOrNull(
      EntityInterface<?> originalEntity, JsonPatch jsonPatch) {
    EntityInterface<?> patchedEntity;
    try {
      patchedEntity =
          JsonUtils.applyPatch(
              originalEntity,
              withoutTests(jsonPatch),
              (Class<EntityInterface<?>>) originalEntity.getClass());
    } catch (JsonException | IllegalArgumentException e) {
      LOG.debug("Patch does not apply before authorization: {}", e.getMessage());
      patchedEntity = null;
    }
    return patchedEntity;
  }

  private static JsonPatch withoutTests(JsonPatch jsonPatch) {
    JsonArrayBuilder kept = Json.createArrayBuilder();
    jsonPatch.toJsonArray().stream()
        .filter(operation -> !isTestOperation(operation))
        .forEach(kept::add);
    return Json.createPatch(kept.build());
  }

  private static boolean isTestOperation(JsonValue operation) {
    // JSON-P reads op names in any case, so "TEST" is a test too.
    return operation instanceof JsonObject object
        && TEST_OPERATION.equalsIgnoreCase(object.getString(OP_MEMBER, null));
  }

  private static Set<MetadataOperation> changedLabelOperations(
      EntityInterface<?> originalEntity, EntityInterface<?> patchedEntity) {
    Set<LocatedTag> originalTags = locatedTags(JsonUtils.pojoToJsonNode(originalEntity));
    Set<LocatedTag> patchedTags = locatedTags(JsonUtils.pojoToJsonNode(patchedEntity));
    Set<MetadataOperation> operations = new HashSet<>();
    for (LocatedTag tag : patchedTags) {
      if (!originalTags.contains(tag)) {
        operations.add(mapTagToOperation(tag.tag()));
      }
    }
    for (LocatedTag tag : originalTags) {
      if (!patchedTags.contains(tag)) {
        operations.add(mapTagToOperation(tag.tag()));
      }
    }
    return operations;
  }

  /** What a write does to the stored labels it does not send. */
  public enum StoredLabels {
    /** Removes them: a PATCH. */
    REPLACED,
    /** Keeps them: a PUT. */
    MERGED,
    /** Removes the entity's own and keeps those of its columns and other nested objects: an import. */
    REPLACED_AT_ENTITY,
    /** Removes only those of a classification or glossary it sends at the same place. */
    REPLACED_WITHIN_SENT_CLASSIFICATIONS
  }

  /** A label as the updater stores it: by tag and source, at the object that carries it. */
  private record StoredLabel(String owner, String tagFqn, String source) {}

  /**
   * The labels a write adds to {@code original} or removes from it, matched by tag and source at
   * the object that carries them, as the updater matches them: a nested object such as a column by
   * its name, and one whose type changes as dropped and re-added (a column or search index field
   * sent without labels keeps its old ones). DERIVED labels are never stored, so neither side counts
   * them. See
   * ADR:2026-12-21-tag-conditions-on-a-write-see-the-labels-it-changes.
   */
  public static List<TagLabel> changedLabels(
      EntityInterface<?> original, EntityInterface<?> updated, StoredLabels stored) {
    LabelWalk before = walk(JsonUtils.pojoToJsonNode(original));
    LabelWalk after = walk(JsonUtils.pojoToJsonNode(updated));
    Map<StoredLabel, JsonNode> beforeLabels = storedLabels(before);
    Map<StoredLabel, JsonNode> afterLabels = storedLabels(after);
    Set<String> labelled = new HashSet<>();
    after.tags().forEach(located -> labelled.add(located.owner()));
    Predicate<String> replacedCarrier = owner -> isReplacedCarrier(owner, before, after, labelled);
    Stream<JsonNode> added =
        afterLabels.entrySet().stream()
            .filter(entry -> !beforeLabels.containsKey(entry.getKey()))
            .map(Map.Entry::getValue);
    Stream<JsonNode> removed =
        beforeLabels.entrySet().stream()
            .filter(
                entry ->
                    !afterLabels.containsKey(entry.getKey())
                        && isRemoved(entry.getKey(), replacedCarrier, afterLabels.keySet(), stored))
            .map(Map.Entry::getValue);
    return Stream.concat(added, removed)
        .map(JsonPatchUtils::tagLabel)
        .filter(Objects::nonNull)
        .toList();
  }

  // Keyed from the label's text so only the labels that changed are bound.
  private static Map<StoredLabel, JsonNode> storedLabels(LabelWalk walk) {
    Map<StoredLabel, JsonNode> labels = new HashMap<>();
    for (LocatedTagNode located : walk.tags()) {
      JsonNode tag = located.tag();
      if (!DERIVED.equals(tag.path(LABEL_TYPE_FIELD).asText())) {
        labels.put(
            new StoredLabel(
                located.owner(), tag.path(TAG_FQN_FIELD).asText(), tag.path(SOURCE_FIELD).asText()),
            tag);
      }
    }
    return labels;
  }

  private static boolean isRemoved(
      StoredLabel storedLabel,
      Predicate<String> replacedCarrier,
      Set<StoredLabel> sent,
      StoredLabels stored) {
    String owner = storedLabel.owner();
    return replacedCarrier.test(owner)
        || switch (stored) {
          case REPLACED -> true;
          case MERGED -> false;
          case REPLACED_AT_ENTITY -> owner.isEmpty();
          case REPLACED_WITHIN_SENT_CLASSIFICATIONS -> sent.stream()
              .anyMatch(
                  label ->
                      label.owner().equals(owner)
                          && Objects.equals(rootOf(label.tagFqn()), rootOf(storedLabel.tagFqn())));
        };
  }

  // The updater drops an object the write leaves out, and re-adds one it re-types: with the labels
  // the write sends it, or its old ones where its updater carries them forward.
  private static boolean isReplacedCarrier(
      String owner, LabelWalk before, LabelWalk after, Set<String> labelled) {
    String afterType = after.carriers().get(owner);
    boolean retyped = afterType != null && !afterType.equals(before.carriers().get(owner));
    boolean keptForward = retyped && carriesLabelsForward(owner) && !labelled.contains(owner);
    return afterType == null || (retyped && !keptForward);
  }

  private static boolean carriesLabelsForward(String owner) {
    return owner.contains(COLUMNS_SEGMENT) || owner.startsWith(SEARCH_INDEX_FIELDS);
  }

  private static String rootOf(String tagFqn) {
    return tagFqn == null ? null : FullyQualifiedName.getRoot(tagFqn);
  }

  /** A tag label and the JSON pointer of the object whose {@code tags} carry it. */
  private record LocatedTag(String owner, TagLabel tag) {}

  /** A tag label's JSON, not yet bound, and the pointer of the object that carries it. */
  private record LocatedTagNode(String owner, JsonNode tag) {}

  private static Set<LocatedTag> locatedTags(JsonNode entityJson) {
    Set<LocatedTag> tags = new HashSet<>();
    for (LocatedTagNode located : locatedTagNodes(entityJson)) {
      TagLabel tag = tagLabel(located.tag());
      if (tag != null) {
        tags.add(new LocatedTag(located.owner(), tag));
      }
    }
    return tags;
  }

  /** The labels of an entity and the type of every object that can carry them, by location. */
  private record LabelWalk(List<LocatedTagNode> tags, Map<String, String> carriers) {}

  // Binding every label is most of a walk's cost, so callers bind only the labels they need.
  private static List<LocatedTagNode> locatedTagNodes(JsonNode entityJson) {
    return walk(entityJson).tags();
  }

  private static LabelWalk walk(JsonNode entityJson) {
    LabelWalk walk = new LabelWalk(new ArrayList<>(), new HashMap<>());
    collectTags(entityJson, "", walk);
    return walk;
  }

  private static void collectTags(JsonNode node, String pointer, LabelWalk walk) {
    if (node.isObject()) {
      walk.carriers().put(pointer, typeOf(node));
      JsonNode tagArray = node.get(TAGS_FIELD);
      if (tagArray != null && tagArray.isArray()) {
        for (JsonNode tagNode : tagArray) {
          walk.tags().add(new LocatedTagNode(pointer, tagNode));
        }
      }
      Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> field = fields.next();
        // Only objects and arrays can carry labels; skipping scalars spares building their pointer.
        if (field.getValue().isContainerNode()) {
          collectTags(field.getValue(), pointer + ROOT_POINTER + escape(field.getKey()), walk);
        }
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        JsonNode element = node.get(i);
        if (element.isContainerNode()) {
          collectTags(element, pointer + ROOT_POINTER + elementKey(element, i), walk);
        }
      }
    }
  }

  // Columns and fields are matched by name, so their position is no part of where a label is (e.g.
  // reordering columns moves no label). The name keeps its case: columns differing only in case are
  // kept apart, at the cost of refusing a case-only rename of a column carrying a guarded label.
  private static String elementKey(JsonNode element, int index) {
    JsonNode name = element.path(NAME_FIELD);
    return name.isTextual() ? NAME_KEY + escape(name.asText()) : String.valueOf(index);
  }

  // A column or field whose type changes is dropped and re-added (EntityUtil.columnMatch).
  private static String typeOf(JsonNode node) {
    return node.path(DATA_TYPE_FIELD).asText() + "|" + node.path(ARRAY_DATA_TYPE_FIELD).asText();
  }

  // Both entities come from typed objects, so every label of a declared tags field binds; what does
  // not bind is a "tags" key of an untyped object, which carries no labels.
  private static TagLabel tagLabel(JsonNode tagNode) {
    try {
      return JsonUtils.treeToValue(tagNode, TagLabel.class);
    } catch (RuntimeException e) {
      LOG.debug("Not a tag label: {}", tagNode);
      return null;
    }
  }

  private static String escape(String key) {
    return key.replace("~", "~0").replace("/", "~1");
  }

  /**
   * The operation adding or removing {@code tag} needs. A glossary term needs EditGlossaryTerms
   * whatever its name; Tier and Certification are read from the FQN of any other label, including
   * labels decoded from a task without their source.
   */
  public static MetadataOperation mapTagToOperation(TagLabel tag) {
    if (tag == null) {
      return null;
    }
    if (tag.getSource() == TagLabel.TagSource.GLOSSARY) {
      return MetadataOperation.EDIT_GLOSSARY_TERMS;
    }
    if (isTierClassification(tag.getTagFQN())) {
      return MetadataOperation.EDIT_TIER;
    }
    if (isCertificationClassification(tag.getTagFQN())) {
      return MetadataOperation.EDIT_CERTIFICATION;
    }
    return tag.getSource() == TagLabel.TagSource.CLASSIFICATION
        ? MetadataOperation.EDIT_TAGS
        : MetadataOperation.EDIT_ALL;
  }

  private static boolean isTierClassification(String tagFQN) {
    return tagFQN != null && tagFQN.startsWith("Tier.");
  }

  private static boolean isCertificationClassification(String tagFQN) {
    return tagFQN != null && tagFQN.startsWith("Certification.");
  }

  public static MetadataOperation getMetadataOperation(String path) {
    return getMetadataOperation(path, null);
  }

  /** The operation needed to write {@code path} of an entity of {@code resourceType}. */
  public static MetadataOperation getMetadataOperation(String path, String resourceType) {
    return getMetadataOperation(path, resourceType, entityClass(resourceType));
  }

  private static MetadataOperation getMetadataOperation(
      String path, String resourceType, Class<?> entityClass) {
    return entityClass == null
        ? operationByFieldName(path, resourceType)
        : operationByDeclaredField(path, resourceType, entityClass);
  }

  private static Class<?> entityClass(String resourceType) {
    if (resourceType == null) {
      return null;
    }
    try {
      return Entity.getEntityClassFromType(resourceType);
    } catch (RuntimeException e) {
      return null;
    }
  }

  // Without a type to walk, the first mapped field name decides.
  private static MetadataOperation operationByFieldName(String path, String resourceType) {
    for (String segment : path.split(ROOT_POINTER)) {
      MetadataOperation operation = ResourceRegistry.getEntityEditOperation(resourceType, segment);
      if (operation != null) {
        return operation;
      }
    }
    LOG.debug("No specific operation for patch path {}", path);
    return MetadataOperation.EDIT_ALL;
  }

  private static MetadataOperation operationByDeclaredField(
      String path, String resourceType, Class<?> entityClass) {
    JavaType type = JsonUtils.getObjectMapper().constructType(entityClass);
    for (String segment : pointerSegments(path)) {
      if (type.isCollectionLikeType() || type.isArrayType()) {
        type = type.getContentType();
        continue;
      }
      JavaType fieldType = declaredFields(type).get(segment);
      if (fieldType == null) {
        // A map key, a key of an untyped object, or a field the type does not declare.
        return MetadataOperation.EDIT_ALL;
      }
      MetadataOperation operation = ResourceRegistry.getEntityEditOperation(resourceType, segment);
      if (operation != null) {
        return operation;
      }
      type = fieldType;
    }
    LOG.debug("No specific operation for patch path {}", path);
    return MetadataOperation.EDIT_ALL;
  }

  private static List<String> pointerSegments(String path) {
    if (path.isEmpty()) {
      return List.of();
    }
    String[] parts = path.substring(path.startsWith(ROOT_POINTER) ? 1 : 0).split(ROOT_POINTER, -1);
    List<String> segments = new ArrayList<>(parts.length);
    for (String part : parts) {
      segments.add(part.replace("~1", "/").replace("~0", "~"));
    }
    return segments;
  }

  private static Map<String, JavaType> declaredFields(JavaType type) {
    if (!isBean(type)) {
      return Map.of();
    }
    return BEAN_FIELDS.get(type.getRawClass(), raw -> introspect(type));
  }

  private static boolean isBean(JavaType type) {
    Class<?> raw = type.getRawClass();
    String name = raw.getName();
    return !type.isContainerType()
        && !type.isPrimitive()
        && !raw.isEnum()
        && !raw.isInterface()
        && raw != Object.class
        && !name.startsWith("java.")
        && !name.startsWith("javax.")
        && !name.startsWith("jakarta.")
        && !name.startsWith("com.fasterxml.");
  }

  private static Map<String, JavaType> introspect(JavaType type) {
    Map<String, JavaType> fields = new HashMap<>();
    for (BeanPropertyDefinition property :
        JsonUtils.getObjectMapper().getDeserializationConfig().introspect(type).findProperties()) {
      fields.put(property.getName(), property.getPrimaryType());
    }
    return Map.copyOf(fields);
  }
}
