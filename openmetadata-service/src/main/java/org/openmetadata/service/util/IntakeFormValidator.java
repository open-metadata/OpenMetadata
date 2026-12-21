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

package org.openmetadata.service.util;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_EXTENSION;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.governance.IntakeForm;
import org.openmetadata.schema.entity.governance.IntakeFormField;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.EntityStatusWorkflows;
import org.openmetadata.service.jdbi3.IntakeFormRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Org-configurable intake-form validator for governance entities (DataProduct, Domain,
 * GlossaryTerm). Fires only when an {@link IntakeForm} exists for the entity type and is enabled
 * — no-ops otherwise, so existing behavior is unchanged.
 *
 * <p>Schema-required fields (name, description, etc.) are intrinsic to the entity's JSON schema
 * and are enforced at the request boundary by Jackson + Bean Validation. This class intentionally
 * does NOT re-check schema-required fields: doing so during {@code repo.prepare()} would also run
 * for patch/update paths and reject legitimate operations that clear optional values on already-
 * created entities.
 *
 * <p>Fails fast with {@link IllegalArgumentException} so the resource layer can map it to HTTP
 * 400 responses.
 */
public final class IntakeFormValidator {

  private static final Logger LOG = LoggerFactory.getLogger(IntakeFormValidator.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String EXTENSION_PREFIX = "extension.";

  private IntakeFormValidator() {}

  /** Validate a newly created entity against the org-configured intake form, if any. */
  public static void validate(EntityInterface<?> entity, String entityType) {
    validate(entity, entityType, false);
  }

  /**
   * Validate the entity against org-configured intake-form required fields, if any. A workflow
   * moving the entity between stages is not an edit the form gates, so its writes are not checked:
   * an asset created before a field became required can still be approved or rejected.
   *
   * <p>On update only the required fields the edit clears are rejected. A field that was already
   * unset on the stored entity — because it became required after the entity was created — does
   * not block the edit: the UI saves one field per PATCH, so demanding every missing field at once
   * would leave such an entity impossible to complete.
   *
   * @throws IllegalArgumentException if any intake-form required field is unset.
   */
  public static void validate(EntityInterface<?> entity, String entityType, boolean update) {
    IntakeForm form =
        EntityStatusWorkflows.isWorkflowChange(entity) ? null : loadIntakeForm(entityType);
    List<IntakeFormField> missing =
        form == null ? List.of() : checkIntakeFormRequiredFields(entity, form);
    if (update && !missing.isEmpty()) {
      missing = clearedByUpdate(entity, entityType, missing);
    }
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException(
          "Missing required field(s) per intake form '"
              + form.getName()
              + "': "
              + String.join(", ", missing.stream().map(IntakeFormValidator::describe).toList()));
    }
  }

  private static List<IntakeFormField> checkIntakeFormRequiredFields(
      EntityInterface<?> entity, IntakeForm form) {
    List<IntakeFormField> missing = new ArrayList<>();
    for (IntakeFormField field : IntakeFormUtil.getEffectiveFormFields(form)) {
      if (!Boolean.TRUE.equals(field.getRequired())) continue;
      if (field.getFieldPath() == null || field.getFieldPath().isBlank()) continue;
      if (!isFieldSet(entity, field)) {
        missing.add(field);
      }
    }
    return missing;
  }

  /** The missing fields the stored entity still has set, i.e. the ones this update clears. */
  private static List<IntakeFormField> clearedByUpdate(
      EntityInterface<?> entity, String entityType, List<IntakeFormField> missing) {
    EntityInterface<?> original = findStored(entity, entityType, fieldsToRead(entityType, missing));
    return original == null
        ? missing
        : missing.stream().filter(field -> isFieldSet(original, field)).toList();
  }

  /**
   * The stored version of the entity, or null when it does not exist yet. A PATCH carries the
   * stored id; a PUT carries a fresh id from its create request, so the fully qualified name the
   * caller set before validating is the only way to find what the PUT updates.
   */
  private static EntityInterface<?> findStored(
      EntityInterface<?> entity, String entityType, String fields) {
    EntityInterface<?> byId =
        entity.getId() == null
            ? null
            : Entity.getEntityOrNull(entityType, entity.getId(), fields, Include.ALL);
    EntityInterface<?> byName =
        byId != null || entity.getFullyQualifiedName() == null
            ? null
            : Entity.findByNameOrNull(entityType, entity.getFullyQualifiedName(), Include.ALL);
    EntityInterface<?> stored = byId;
    if (stored == null && byName != null) {
      stored = Entity.getEntityOrNull(entityType, byName.getId(), fields, Include.ALL);
    }
    return stored;
  }

  private static String fieldsToRead(String entityType, List<IntakeFormField> fields) {
    Set<String> allowed = Entity.getEntityRepository(entityType).getAllowedFieldsCopy();
    Set<String> toRead = new LinkedHashSet<>();
    for (IntakeFormField field : fields) {
      String name = isCustomProperty(field) ? FIELD_EXTENSION : field.getFieldPath();
      if (allowed.contains(name)) {
        toRead.add(name);
      }
    }
    return String.join(",", toRead);
  }

  /**
   * How a missing field is named in the error. Falls through to the field path when the label is
   * blank as well as when it is absent: a form field configured with an empty label would otherwise
   * contribute an empty entry, leaving the caller an error that names nothing.
   */
  private static String describe(IntakeFormField field) {
    String described = field.getFieldPath();
    if (field.getErrorMessage() != null && !field.getErrorMessage().isBlank()) {
      described = field.getErrorMessage();
    } else if (field.getFieldLabel() != null && !field.getFieldLabel().isBlank()) {
      described = field.getFieldLabel();
    }
    return described;
  }

  private static boolean isFieldSet(EntityInterface<?> entity, IntakeFormField field) {
    if (isCustomProperty(field)) {
      return isExtensionFieldSet(entity, field.getFieldPath());
    }
    return isNativeFieldSet(entity, field.getFieldPath());
  }

  private static boolean isCustomProperty(IntakeFormField field) {
    return IntakeFormField.FieldKind.CUSTOM_PROPERTY.equals(field.getFieldKind())
        || field.getFieldPath().startsWith(EXTENSION_PREFIX);
  }

  private static boolean isNativeFieldSet(EntityInterface<?> entity, String fieldName) {
    try {
      JsonNode node = MAPPER.valueToTree(entity);
      return hasMeaningfulValue(node.get(fieldName));
    } catch (Exception e) {
      LOG.debug("Could not resolve native field '{}' on entity: {}", fieldName, e.getMessage());
      return false;
    }
  }

  private static boolean isExtensionFieldSet(EntityInterface<?> entity, String path) {
    String propertyName =
        path.startsWith(EXTENSION_PREFIX) ? path.substring(EXTENSION_PREFIX.length()) : path;
    Object ext = entity.getExtension();
    if (ext == null) return false;
    try {
      JsonNode extNode = MAPPER.valueToTree(ext);
      return hasMeaningfulValue(extNode.get(propertyName));
    } catch (Exception e) {
      LOG.debug(
          "Could not resolve extension field '{}' on entity: {}", propertyName, e.getMessage());
      return false;
    }
  }

  private static boolean hasMeaningfulValue(JsonNode value) {
    // nullOrEmpty covers null/JSON-null/missing/empty-text/empty-array/empty-object.
    if (nullOrEmpty(value)) return false;
    // Whitespace-only strings are effectively missing values for required-field
    // enforcement — treating them as present would let users bypass validation
    // by typing spaces. nullOrEmpty uses isEmpty() to match the (String) overload,
    // so we re-check blankness explicitly here.
    if (value.isTextual()) return !value.asText().isBlank();
    return true;
  }

  private static IntakeForm loadIntakeForm(String entityType) {
    // Intentionally no catch: findEnabledForEntityType returns null when no
    // form is configured (or it's disabled), so the only thing that can throw
    // here is a real repository-registration / DAO / JSON-deserialization
    // failure. Swallowing those to null would silently bypass intake-form
    // enforcement on a transient error — let them propagate so writes fail
    // closed.
    IntakeFormRepository repo =
        (IntakeFormRepository) Entity.getEntityRepository(Entity.INTAKE_FORM);
    return repo.findEnabledForEntityType(entityType);
  }
}
