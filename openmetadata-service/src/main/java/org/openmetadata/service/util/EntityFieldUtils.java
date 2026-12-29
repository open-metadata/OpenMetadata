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

import jakarta.json.JsonPatch;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.governance.EntityStatusAdapter;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.security.ChangeActor;

@Slf4j
public class EntityFieldUtils {

  /**
   * Sets a field on an entity using the most appropriate method based on field type.
   * This method handles both simple fields and complex entity relationships.
   *
   * @param entity The entity to update
   * @param entityType The entity type (for repository operations)
   * @param user The user making the change
   * @param fieldName The name of the field to set
   * @param fieldValue The value to set (format depends on field type)
   * @param applyPatch Whether to apply the patch immediately (true for workflows, false for manual patching)
   */
  public static void setEntityField(
      EntityInterface<?> entity,
      String entityType,
      String user,
      String fieldName,
      String fieldValue,
      boolean applyPatch) {
    setEntityField(entity, entityType, user, fieldName, fieldValue, applyPatch, null);
  }

  public static void setEntityField(
      EntityInterface<?> entity,
      String entityType,
      String user,
      String fieldName,
      String fieldValue,
      boolean applyPatch,
      String impersonatedBy) {

    // Store original state for patch creation
    String originalJson = applyPatch ? JsonUtils.pojoToJson(entity) : null;
    applyField(entity, entityType, fieldName, fieldValue);
    if (applyPatch) {
      String updatedJson = JsonUtils.pojoToJson(entity);
      if (!originalJson.equals(updatedJson)) {
        JsonPatch patch = JsonUtils.getJsonPatch(originalJson, updatedJson);
        EntityRepository<?> entityRepository = Entity.getEntityRepository(entityType);
        // The wildcard accepts any current ETag while selecting the version-guarded storage path.
        // This prevents an asynchronously loaded entity from overwriting a concurrent user patch.
        EntityInterface<?> patched =
            (EntityInterface<?>)
                entityRepository
                    .patch(null, entity.getId(), user, patch, null, "*", impersonatedBy)
                    .entity();
        recordUpdate(entityType, user, impersonatedBy, patched);
      }
    }
  }

  /**
   * {@link #setEntityField} with the patch applied, on an entity read by {@link
   * EntityRepository#getForPatchByNames}: the change is saved by {@link
   * EntityRepository#patchLoaded}, version-guarded as a PATCH with {@code If-Match: *}, without
   * reading the entity again. {@code original} is left as it was read.
   */
  public static void setLoadedEntityField(
      EntityInterface<?> original,
      String entityType,
      String user,
      String fieldName,
      String fieldValue,
      String impersonatedBy) {
    EntityInterface<?> edited = JsonUtils.deepCopy(original, original.getClass());
    applyField(edited, entityType, fieldName, fieldValue);
    String originalJson = JsonUtils.pojoToJson(original);
    String updatedJson = JsonUtils.pojoToJson(edited);
    if (!originalJson.equals(updatedJson)) {
      EntityInterface<?> patched =
          patchLoaded(
              Entity.getEntityRepository(entityType),
              original,
              JsonUtils.getJsonPatch(originalJson, updatedJson),
              ChangeActor.recorded(user, impersonatedBy));
      recordUpdate(entityType, user, impersonatedBy, patched);
    }
  }

  // The repository is looked up by entity type, so its entity type parameter is not known here;
  // original was read by this same repository.
  @SuppressWarnings({"unchecked", "rawtypes"})
  private static EntityInterface<?> patchLoaded(
      EntityRepository repository,
      EntityInterface<?> original,
      JsonPatch patch,
      ChangeActor actor) {
    return (EntityInterface<?>) repository.patchLoaded(original, patch, actor).entity();
  }

  private static void applyField(
      EntityInterface<?> entity, String entityType, String fieldName, String fieldValue) {
    switch (fieldName) {
      case "description":
      case "displayName":
      case "name":
        setSimpleStringField(entity, fieldName, fieldValue);
        break;
      case "tags":
        appendTags(entity, fieldValue);
        break;
      case "glossaryTerms":
        appendGlossaryTerms(entity, fieldValue);
        break;
      case "certification":
        setCertification(entity, fieldValue);
        break;
      case "tier":
        setTier(entity, fieldValue);
        break;
      case "owners":
        setOwners(entity, fieldValue);
        break;
      case "reviewers":
        setReviewers(entity, fieldValue);
        break;
      case "status":
      case "entityStatus":
        setEntityStatus(entity, fieldValue);
        break;
      default:
        // A misspelt field would otherwise leave the entity unchanged and the run successful.
        if (!setStringField(entity, fieldName, fieldValue)) {
          throw new IllegalArgumentException(
              "Entity type '%s' has no text field '%s' to set".formatted(entityType, fieldName));
        }
        break;
    }
  }

  // Built from the patched entity so the event carries its changeDescription: alert and
  // activity-feed filters match on the changed fields and drop events without one.
  private static void recordUpdate(
      String entityType, String user, String impersonatedBy, EntityInterface<?> patched) {
    ChangeEvent changeEvent =
        ChangeEvents.createChangeEventForEntity(user, EventType.ENTITY_UPDATED, patched)
            .withEntityType(entityType)
            .withImpersonatedBy(impersonatedBy);
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToMaskedJson(changeEvent));
  }

  public static void setSimpleStringField(
      EntityInterface<?> entity, String fieldName, String fieldValue) {
    setStringField(entity, fieldName, fieldValue);
  }

  /** Whether the entity has a text field of that name, which now holds {@code fieldValue}. */
  static boolean setStringField(EntityInterface<?> entity, String fieldName, String fieldValue) {
    boolean isSet = false;
    try {
      Method setter = findStringSetter(entity, fieldName);
      if (setter != null) {
        setter.invoke(entity, fieldValue);
      } else {
        Field field = entity.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(entity, fieldValue);
      }
      isSet = true;
    } catch (ReflectiveOperationException | IllegalArgumentException e) {
      LOG.debug("Could not set field {} on entity: {}", fieldName, e.getMessage());
    }
    return isSet;
  }

  private static Method findStringSetter(EntityInterface<?> entity, String fieldName) {
    String setterName =
        fieldName.isEmpty()
            ? ""
            : "set%s%s"
                .formatted(
                    fieldName.substring(0, 1).toUpperCase(Locale.ROOT), fieldName.substring(1));
    return Arrays.stream(entity.getClass().getMethods())
        .filter(method -> method.getName().equals(setterName))
        .filter(method -> method.getParameterCount() == 1)
        .filter(method -> method.getParameterTypes()[0] == String.class)
        .findFirst()
        .orElse(null);
  }

  /**
   * Reads a multi-value FQN field. FQNs may contain commas, so the UI writes a JSON array; a plain
   * comma-separated string is still accepted for workflows saved before that.
   * ADR:2026-10-13-set-action-multi-fqn-field-values-are-json-arrays
   */
  static List<String> parseFqnList(String value) {
    String trimmed = value.trim();
    if (trimmed.startsWith("[")) {
      try {
        return JsonUtils.readObjects(trimmed, String.class);
      } catch (JsonParsingException e) {
        LOG.debug("Field value {} is not a JSON array, reading it as comma-separated", trimmed);
      }
    }
    return Arrays.asList(trimmed.split(","));
  }

  /**
   * Appends tags to the entity by fetching actual Tag entities.
   * If new tags are mutually exclusive with existing tags, replaces the conflicting tags.
   */
  public static void appendTags(EntityInterface<?> entity, String tagFQNs) {
    if (tagFQNs == null || tagFQNs.isEmpty()) {
      return;
    }

    List<TagLabel> existingTags = entity.getTags() != null ? entity.getTags() : new ArrayList<>();
    List<TagLabel> newTagsToAdd = new ArrayList<>();
    // First, collect all new tags to add
    for (String fqn : parseFqnList(tagFQNs)) {
      String trimmedFQN = fqn.trim();
      if (!trimmedFQN.isEmpty()) {
        // Check if tag already exists
        boolean exists = existingTags.stream().anyMatch(tag -> trimmedFQN.equals(tag.getTagFQN()));

        if (!exists) {
          try {
            // Fetch the actual Tag entity
            Tag tag = TagLabelUtil.getTag(trimmedFQN);
            if (tag != null) {
              // Convert to TagLabel and add
              TagLabel tagLabel = EntityUtil.toTagLabel(tag);
              tagLabel.setLabelType(TagLabel.LabelType.AUTOMATED);
              tagLabel.setState(TagLabel.State.CONFIRMED);
              newTagsToAdd.add(tagLabel);
            }
          } catch (Exception e) {
            LOG.warn("Could not fetch tag {}: {}", trimmedFQN, e.getMessage());
          }
        }
      }
    }

    // Try to append first
    List<TagLabel> combinedTags = new ArrayList<>(existingTags);
    combinedTags.addAll(newTagsToAdd);

    // Check for mutual exclusivity
    try {
      TagLabelUtil.checkMutuallyExclusive(combinedTags);
      // If no exception, we can safely append
      entity.setTags(combinedTags);
    } catch (IllegalArgumentException e) {
      // Mutual exclusivity conflict detected - remove conflicting tags and add new ones
      LOG.debug(
          "Mutual exclusivity conflict detected. Replacing conflicting tags: {}", e.getMessage());

      // Keep only non-glossary tags that don't conflict with new tags
      List<TagLabel> filteredTags = new ArrayList<>();
      for (TagLabel existingTag : existingTags) {
        // Keep glossary terms (they have different source)
        if (TagLabel.TagSource.GLOSSARY.equals(existingTag.getSource())) {
          filteredTags.add(existingTag);
          continue;
        }

        // Check if this existing tag conflicts with any new tag
        boolean conflicts = false;
        for (TagLabel newTag : newTagsToAdd) {
          List<TagLabel> testList = List.of(existingTag, newTag);
          try {
            TagLabelUtil.checkMutuallyExclusive(testList);
          } catch (IllegalArgumentException ex) {
            conflicts = true;
            break;
          }
        }

        if (!conflicts) {
          filteredTags.add(existingTag);
        }
      }

      // Add the new tags
      filteredTags.addAll(newTagsToAdd);

      // Final validation
      try {
        TagLabelUtil.checkMutuallyExclusive(filteredTags);
        entity.setTags(filteredTags);
      } catch (IllegalArgumentException ex) {
        throw new RuntimeException("Cannot resolve tag conflicts: " + ex.getMessage(), ex);
      }
    }
  }

  /**
   * Appends glossary terms to the entity by fetching actual GlossaryTerm entities.
   * If new glossary terms are mutually exclusive with existing tags/terms, replaces the conflicting ones.
   */
  public static void appendGlossaryTerms(EntityInterface<?> entity, String termFQNs) {
    if (termFQNs == null || termFQNs.isEmpty()) {
      return;
    }
    List<TagLabel> existingTags = entity.getTags() != null ? entity.getTags() : new ArrayList<>();
    List<TagLabel> newTermsToAdd = new ArrayList<>();
    // First, collect all new glossary terms to add
    for (String fqn : parseFqnList(termFQNs)) {
      String trimmedFQN = fqn.trim();
      if (!trimmedFQN.isEmpty()) {
        // Check if term already exists
        boolean exists =
            existingTags.stream()
                .anyMatch(
                    tag ->
                        trimmedFQN.equals(tag.getTagFQN())
                            && TagLabel.TagSource.GLOSSARY.equals(tag.getSource()));

        if (!exists) {
          try {
            // Fetch the actual GlossaryTerm entity
            GlossaryTerm term = TagLabelUtil.getGlossaryTerm(trimmedFQN);
            if (term != null) {
              // Convert to TagLabel and add
              TagLabel tagLabel = EntityUtil.toTagLabel(term);
              tagLabel.setLabelType(TagLabel.LabelType.AUTOMATED);
              tagLabel.setState(TagLabel.State.CONFIRMED);
              newTermsToAdd.add(tagLabel);
            }
          } catch (Exception e) {
            LOG.warn("Could not fetch glossary term {}: {}", trimmedFQN, e.getMessage());
          }
        }
      }
    }

    // Try to append first
    List<TagLabel> combinedTags = new ArrayList<>(existingTags);
    combinedTags.addAll(newTermsToAdd);

    // Check for mutual exclusivity
    try {
      TagLabelUtil.checkMutuallyExclusive(combinedTags);
      entity.setTags(combinedTags);
    } catch (IllegalArgumentException e) {
      LOG.debug(
          "Mutual exclusivity conflict detected. Replacing conflicting glossary terms: {}",
          e.getMessage());

      // Keep only tags/terms that don't conflict with new terms
      List<TagLabel> filteredTags = new ArrayList<>();
      for (TagLabel existingTag : existingTags) {
        // Check if this existing tag/term conflicts with any new term
        boolean conflicts = false;
        for (TagLabel newTerm : newTermsToAdd) {
          List<TagLabel> testList = List.of(existingTag, newTerm);
          try {
            TagLabelUtil.checkMutuallyExclusive(testList);
          } catch (IllegalArgumentException ex) {
            conflicts = true;
            break;
          }
        }

        if (!conflicts) {
          filteredTags.add(existingTag);
        }
      }
      filteredTags.addAll(newTermsToAdd);
      try {
        TagLabelUtil.checkMutuallyExclusive(filteredTags);
        entity.setTags(filteredTags);
      } catch (IllegalArgumentException ex) {
        throw new RuntimeException(
            "Cannot resolve glossary term conflicts: " + ex.getMessage(), ex);
      }
    }
  }

  /**
   * The entity fields {@link #setEntityField} reads or replaces for {@code fieldName}, as a field
   * list for a repository read. Fields the entity type does not have are left out, so a setter on
   * a plain attribute such as {@code description} loads no field at all.
   */
  public static String fieldsToLoad(String entityType, String fieldName) {
    Set<String> allowedFields = Entity.getEntityRepository(entityType).getAllowedFieldsCopy();
    return entityFieldsFor(fieldName).stream()
        .filter(allowedFields::contains)
        .collect(Collectors.joining(","));
  }

  private static List<String> entityFieldsFor(String fieldName) {
    return switch (fieldName) {
      case "tags", "glossaryTerms", "tier" -> List.of(Entity.FIELD_TAGS);
      case "status", "entityStatus" -> List.of(Entity.FIELD_ENTITY_STATUS, "status");
      default -> List.of(fieldName);
    };
  }

  /**
   * Sets certification on the entity (replaces existing).
   */
  public static void setCertification(EntityInterface<?> entity, String certificationFQN) {
    if (certificationFQN == null || certificationFQN.isEmpty()) {
      entity.setCertification(null);
      return;
    }
    // The repository keeps a stored certification whose tag is unchanged, dates included
    // (EntityRepository.updateCertification), so writing the same tag again changes nothing.
    if (hasCertification(entity, certificationFQN)) {
      return;
    }

    try {
      // Fetch the certification tag
      Tag certTag = TagLabelUtil.getTag(certificationFQN);
      if (certTag != null) {
        TagLabel tagLabel = EntityUtil.toTagLabel(certTag);
        tagLabel.setLabelType(TagLabel.LabelType.AUTOMATED);
        tagLabel.setState(TagLabel.State.CONFIRMED);

        AssetCertification certification = new AssetCertification();
        certification.setTagLabel(tagLabel);
        entity.setCertification(certification);
      }
    } catch (Exception e) {
      LOG.warn("Could not set certification {}: {}", certificationFQN, e.getMessage());
    }
  }

  private static boolean hasCertification(EntityInterface<?> entity, String certificationFQN) {
    AssetCertification current = entity.getCertification();
    return current != null
        && current.getTagLabel() != null
        && certificationFQN.equals(current.getTagLabel().getTagFQN());
  }

  /**
   * Sets tier on the entity by managing Tier.* tags (replaces existing tier).
   */
  public static void setTier(EntityInterface<?> entity, String tierFQN) {
    if (tierFQN == null || tierFQN.isEmpty()) {
      return;
    }

    List<TagLabel> tags =
        entity.getTags() != null ? new ArrayList<>(entity.getTags()) : new ArrayList<>();

    // Remove existing Tier.* tags
    tags.removeIf(tag -> tag.getTagFQN() != null && tag.getTagFQN().startsWith("Tier."));

    // Add new tier tag
    try {
      Tag tierTag = TagLabelUtil.getTag(tierFQN);
      if (tierTag != null) {
        TagLabel tagLabel = EntityUtil.toTagLabel(tierTag);
        tagLabel.setLabelType(TagLabel.LabelType.AUTOMATED);
        tagLabel.setState(TagLabel.State.CONFIRMED);
        tags.add(tagLabel);
      }
    } catch (Exception e) {
      LOG.warn("Could not set tier {}: {}", tierFQN, e.getMessage());
    }

    entity.setTags(tags);
  }

  /**
   * Sets owners on the entity by fetching User/Team entities.
   * Format: "user:userName" or "team:teamName"
   */
  public static void setOwners(EntityInterface<?> entity, String ownerNames) {
    if (ownerNames == null || ownerNames.isEmpty()) {
      entity.setOwners(null);
      return;
    }

    List<EntityReference> owners = new ArrayList<>();
    String[] names = ownerNames.contains(",") ? ownerNames.split(",") : new String[] {ownerNames};

    for (String ownerSpec : names) {
      String trimmedSpec = ownerSpec.trim();
      if (!trimmedSpec.isEmpty()) {
        // Parse format like "user:john.doe" or "team:data-team"
        String[] parts = trimmedSpec.split(":", 2);
        if (parts.length != 2) {
          LOG.warn("Invalid owner format: {}. Expected 'user:name' or 'team:name'", trimmedSpec);
          continue;
        }

        String type = parts[0].trim().toLowerCase();
        String name = parts[1].trim();

        try {
          if ("user".equals(type)) {
            User user = Entity.getEntityByName(Entity.USER, name, "", Include.NON_DELETED);
            if (user != null) {
              owners.add(user.getEntityReference());
            }
          } else if ("team".equals(type)) {
            Team team = Entity.getEntityByName(Entity.TEAM, name, "", Include.NON_DELETED);
            if (team != null) {
              owners.add(team.getEntityReference());
            }
          } else {
            LOG.warn("Unknown owner type: {}. Expected 'user' or 'team'", type);
          }
        } catch (Exception e) {
          LOG.warn("Could not find {} with name: {}", type, name);
        }
      }
    }

    if (!owners.isEmpty()) {
      entity.setOwners(owners);
    }
  }

  /**
   * Sets reviewers on the entity by fetching User entities.
   * Format: "user:userName" or "team:teamName"
   */
  public static void setReviewers(EntityInterface<?> entity, String reviewerNames) {
    if (reviewerNames == null || reviewerNames.isEmpty()) {
      entity.setReviewers(null);
      return;
    }

    List<EntityReference> reviewers = new ArrayList<>();
    String[] names =
        reviewerNames.contains(",") ? reviewerNames.split(",") : new String[] {reviewerNames};

    for (String reviewerSpec : names) {
      String trimmedSpec = reviewerSpec.trim();
      if (!trimmedSpec.isEmpty()) {
        // Parse format like "user:john.doe" or "team:data-team"
        String[] parts = trimmedSpec.split(":", 2);
        if (parts.length != 2) {
          LOG.warn("Invalid reviewer format: {}. Expected 'user:name' or 'team:name'", trimmedSpec);
          continue;
        }

        String type = parts[0].trim().toLowerCase();
        String name = parts[1].trim();

        try {
          if ("user".equals(type)) {
            User user = Entity.getEntityByName(Entity.USER, name, "", Include.NON_DELETED);
            if (user != null) {
              reviewers.add(user.getEntityReference());
            }
          } else if ("team".equals(type)) {
            Team team = Entity.getEntityByName(Entity.TEAM, name, "", Include.NON_DELETED);
            if (team != null) {
              reviewers.add(team.getEntityReference());
            }
          } else {
            LOG.warn("Unknown reviewer type: {}. Expected 'user' or 'team'", type);
          }
        } catch (Exception e) {
          LOG.warn("Could not find {} with name: {}", type, name);
        }
      }
    }

    if (!reviewers.isEmpty()) {
      entity.setReviewers(reviewers);
    }
  }

  /**
   * Parses an {@link EntityStatus} from a string in a case-insensitive way so that
   * CSV imports and other user inputs accept values like {@code draft} / {@code DRAFT}
   * in addition to the canonical {@code Draft}. Multi-word values such as
   * {@code "In Review"} are matched ignoring case as well.
   *
   * @throws IllegalArgumentException when the value does not match any enum constant
   */
  public static EntityStatus parseEntityStatus(String value) {
    String normalized = value == null ? "" : value.trim();
    for (EntityStatus status : EntityStatus.values()) {
      if (status.value().equalsIgnoreCase(normalized)) {
        return status;
      }
    }
    throw new IllegalArgumentException("Unknown EntityStatus value: " + value);
  }

  /**
   * Sets the status field on various entity types using appropriate enum values.
   * Handles both legacy 'status' field and new 'entityStatus' field.
   */
  public static void setEntityStatus(EntityInterface<?> entity, String statusValue) {
    EntityStatusAdapter<?> adapter;
    try {
      adapter = EntityStatusAdapter.forEntityType(entity.getClass());
    } catch (IllegalArgumentException exception) {
      setLegacyStatus(entity, statusValue, exception);
      return;
    }
    try {
      adapter.write(entity, statusValue);
    } catch (UnsupportedOperationException exception) {
      setLegacyStatus(entity, statusValue, exception);
    }
  }

  private static void setLegacyStatus(
      EntityInterface<?> entity, String statusValue, RuntimeException exception) {
    if (Arrays.stream(entity.getClass().getMethods())
        .noneMatch(method -> method.getName().equals("getStatus"))) {
      throw exception;
    }
    setSimpleStringField(entity, "status", statusValue);
  }
}
