package org.openmetadata.service.glossary;

import jakarta.json.JsonPatch;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * The operations a patch of a glossary or term needs for what it changes in the properties. One
 * location of {@code propertyDefinitions} can add, change or remove a definition, and a patch that
 * names a value can leave the values as they are, so the operations are read off the stored entity
 * and the patched one, never off the locations the patch names
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 */
public final class GlossaryPropertyPatchOperations {
  public static final String DEFINITIONS_FIELD = "propertyDefinitions";
  public static final String VALUES_FIELD = "propertyValues";
  private static final Set<String> PROPERTY_FIELDS = Set.of(DEFINITIONS_FIELD, VALUES_FIELD);

  private GlossaryPropertyPatchOperations() {}

  /**
   * The operations {@code patch} needs for the definitions and the values of {@code stored}. A
   * patch that cannot be applied fails here with its own error, so it is never authorized on less.
   */
  public static Set<MetadataOperation> of(final GlossaryTerm stored, final JsonPatch patch) {
    final Set<MetadataOperation> operations = EnumSet.noneOf(MetadataOperation.class);
    if (addressesProperties(patch)) {
      final GlossaryTerm patched = JsonUtils.applyPatch(stored, patch, GlossaryTerm.class);
      operations.addAll(
          definitionOperations(stored.getPropertyDefinitions(), patched.getPropertyDefinitions()));
      if (GlossaryTermPropertyPermissions.changesValues(
          stored.getPropertyValues(), patched.getPropertyValues())) {
        operations.add(MetadataOperation.EDIT_PROPERTY_VALUES);
      }
    }
    return operations;
  }

  /** The operations {@code patch} needs for the definitions of {@code stored}. */
  public static Set<MetadataOperation> of(final Glossary stored, final JsonPatch patch) {
    final Set<MetadataOperation> operations = EnumSet.noneOf(MetadataOperation.class);
    if (addressesProperties(patch)) {
      final Glossary patched = JsonUtils.applyPatch(stored, patch, Glossary.class);
      operations.addAll(
          definitionOperations(stored.getPropertyDefinitions(), patched.getPropertyDefinitions()));
    }
    return operations;
  }

  // A patch of the document as a whole can change any field.
  private static boolean addressesProperties(final JsonPatch patch) {
    return JsonPatchUtils.replacesWholeDocument(patch)
        || !Collections.disjoint(JsonUtils.extractPatchedFields(patch), PROPERTY_FIELDS);
  }

  private static Set<MetadataOperation> definitionOperations(
      final List<GlossaryTermProperty> stored, final List<GlossaryTermProperty> patched) {
    return GlossaryTermPropertyPermissions.definitionOperations(stored, patched);
  }
}
