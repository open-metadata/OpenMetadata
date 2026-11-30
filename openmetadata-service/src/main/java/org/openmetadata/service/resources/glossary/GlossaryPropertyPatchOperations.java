package org.openmetadata.service.resources.glossary;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.glossary.GlossaryTermPropertyPermissions;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * The operations a patch of a glossary or term needs for its property definitions. One index of
 * `propertyDefinitions` can add, change or remove a definition, so the operations come from the
 * difference between the stored and the patched definitions, not from the field name.
 */
final class GlossaryPropertyPatchOperations {
  private static final String DEFINITIONS_POINTER = "/propertyDefinitions";

  private GlossaryPropertyPatchOperations() {}

  static <E extends EntityInterface<?>> OperationContext contextFor(
      final String entityType,
      final JsonPatch patch,
      final ResourceContextInterface resourceContext,
      final Class<E> entityClass,
      final Function<UUID, E> loadStoredDefinitions,
      final Function<E, List<GlossaryTermProperty>> definitions) {
    if (!touchesDefinitions(patch) || resourceContext.getEntity() == null) {
      return new OperationContext(entityType, patch);
    }
    try {
      final E stored = loadStoredDefinitions.apply(resourceContext.getEntity().getId());
      final E updated = JsonUtils.applyPatch(stored, patch, entityClass);
      final Set<MetadataOperation> operations =
          new LinkedHashSet<>(
              JsonPatchUtils.getMetadataOperations(resourceContext, withoutDefinitionEdits(patch)));
      operations.addAll(
          GlossaryTermPropertyPermissions.definitionOperations(
              definitions.apply(stored), definitions.apply(updated)));
      return new OperationContext(entityType, operations.toArray(new MetadataOperation[0]));
    } catch (RuntimeException e) {
      // An unappliable patch fails in the write with its own error; until then it needs EditAll.
      return new OperationContext(entityType, patch);
    }
  }

  static boolean touchesDefinitions(final JsonPatch patch) {
    return JsonPatchUtils.touchedLocations(patch).stream()
        .anyMatch(location -> JsonPatchUtils.isAtOrUnder(location, DEFINITIONS_POINTER));
  }

  // Root operations stay, so a patch that rewrites the document still needs EditAll.
  private static JsonPatch withoutDefinitionEdits(final JsonPatch patch) {
    final JsonArrayBuilder kept = Json.createArrayBuilder();
    patch.toJsonArray().stream()
        .filter(operation -> !editsDefinitions(operation))
        .forEach(kept::add);
    return Json.createPatch(kept.build());
  }

  private static boolean editsDefinitions(final JsonValue operation) {
    return JsonPatchUtils.touchedLocations(operation).stream()
        .anyMatch(
            location ->
                location.equals(DEFINITIONS_POINTER)
                    || location.startsWith(DEFINITIONS_POINTER + "/"));
  }
}
