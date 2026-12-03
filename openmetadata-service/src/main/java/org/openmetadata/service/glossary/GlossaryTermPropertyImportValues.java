package org.openmetadata.service.glossary;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.service.exception.EntityNotFoundException;

/** Turns the values a CSV cell names into the values a term stores, over the values it has. */
public final class GlossaryTermPropertyImportValues {
  /** Finds the entity a {@code type:fqn} reference value names; throws when there is none. */
  @FunctionalInterface
  public interface ReferenceLookup {
    EntityReference find(String type, String fqn);
  }

  /**
   * What an import row brings: the values its cell names, how to resolve reference values, and
   * the stored ids the importer may not view, which the row cannot have named and so keeps.
   */
  public record Imported(
      Map<String, List<String>> cell,
      ReferenceLookup lookup,
      Set<UUID> hidden,
      Set<String> singleValued) {}

  private GlossaryTermPropertyImportValues() {}

  /**
   * The stored values with the named properties replaced. A property written with no value is
   * removed. A name no effective property has is kept as written, for the key check to refuse.
   */
  static Map<String, List<String>> merge(
      final Map<String, List<String>> stored,
      final Imported imported,
      final Map<String, GlossaryTermProperty> effective) {
    final Map<String, List<String>> merged = new LinkedHashMap<>();
    stored.forEach((name, values) -> merged.put(name, new ArrayList<>(values)));
    imported
        .cell()
        .forEach(
            (name, values) -> {
              final List<String> storedIds = toStored(effective.get(name), values, imported);
              if (storedIds.isEmpty()) {
                merged.remove(name);
              } else {
                merged.put(name, storedIds);
              }
            });
    return merged;
  }

  private static List<String> toStored(
      final GlossaryTermProperty property, final List<String> values, final Imported imported) {
    final boolean isReference =
        property != null && property.getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE;
    return values.stream()
        .map(value -> isReference ? referenceId(property, value, imported.lookup()) : value)
        .distinct()
        .toList();
  }

  private static String referenceId(
      final GlossaryTermProperty property, final String value, final ReferenceLookup lookup) {
    final int separator = value.indexOf(':');
    if (separator <= 0 || separator == value.length() - 1) {
      throw new IllegalArgumentException(
          "Property '%s' value '%s' must be written type:fqn".formatted(property.getName(), value));
    }
    final String type = value.substring(0, separator);
    requireListedType(property, type);
    try {
      return lookup.find(type, value.substring(separator + 1)).getId().toString();
    } catch (EntityNotFoundException e) {
      throw new IllegalArgumentException(
          "Property '%s' references %s, which does not exist".formatted(property.getName(), value),
          e);
    }
  }

  private static void requireListedType(final GlossaryTermProperty property, final String type) {
    if (property.getEntityTypes() != null && !property.getEntityTypes().contains(type)) {
      throw new IllegalArgumentException(
          "Property '%s' cannot reference an entity of type '%s'; it takes %s"
              .formatted(property.getName(), type, property.getEntityTypes()));
    }
  }
}
