package org.openmetadata.service.resources.glossary;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonString;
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
  private static final String OP_MEMBER = "op";
  private static final String PATH_MEMBER = "path";
  private static final String FROM_MEMBER = "from";
  private static final String MOVE_OPERATION = "move";
  private static final String REMOVE_OPERATION = "remove";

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

  /**
   * The operations whose effect is not on the definitions, which the stored-versus-patched diff
   * covers. An operation counts as a definition edit by where it writes: a copy out of a definition
   * into {@code /name} still writes {@code /name}. A move out of another field into a definition
   * leaves a remove of that field behind.
   */
  static JsonPatch withoutDefinitionEdits(final JsonPatch patch) {
    final JsonArrayBuilder kept = Json.createArrayBuilder();
    patch.toJsonArray().forEach(operation -> keepOutsideDefinitions(operation, kept));
    return Json.createPatch(kept.build());
  }

  private static void keepOutsideDefinitions(
      final JsonValue operation, final JsonArrayBuilder kept) {
    if (!writesDefinitions(operation)) {
      kept.add(operation);
    } else if (operation instanceof JsonObject object && movesOutOfElsewhere(object)) {
      kept.add(
          Json.createObjectBuilder()
              .add(OP_MEMBER, REMOVE_OPERATION)
              .add(PATH_MEMBER, object.getString(FROM_MEMBER))
              .build());
    }
  }

  private static boolean writesDefinitions(final JsonValue operation) {
    return operation instanceof JsonObject object
        && object.get(PATH_MEMBER) instanceof JsonString path
        && isDefinitionLocation(path.getString());
  }

  private static boolean movesOutOfElsewhere(final JsonObject operation) {
    return MOVE_OPERATION.equals(operation.getString(OP_MEMBER, null))
        && operation.get(FROM_MEMBER) instanceof JsonString from
        && !isDefinitionLocation(from.getString());
  }

  // The root is not a definition location: a patch that rewrites the document needs EditAll.
  private static boolean isDefinitionLocation(final String location) {
    return location.equals(DEFINITIONS_POINTER) || location.startsWith(DEFINITIONS_POINTER + "/");
  }
}
