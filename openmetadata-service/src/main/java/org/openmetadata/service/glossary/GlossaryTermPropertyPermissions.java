package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.MetadataOperation;

/**
 * The operations a write of a glossary or term needs for its properties. Definitions are diffed by
 * name because one JSON Patch index can add, change or remove a definition; values need one
 * operation whatever their key.
 */
public final class GlossaryTermPropertyPermissions {
  private GlossaryTermPropertyPermissions() {}

  /** One operation per kind of change the definitions go through. */
  public static Set<MetadataOperation> definitionOperations(
      final List<GlossaryTermProperty> original, final List<GlossaryTermProperty> updated) {
    final GlossaryTermPropertyChange change = GlossaryTermPropertyChange.between(original, updated);
    final Set<MetadataOperation> operations = EnumSet.noneOf(MetadataOperation.class);
    if (!change.added().isEmpty()) {
      operations.add(MetadataOperation.CREATE_PROPERTY);
    }
    if (!change.edited().isEmpty()) {
      operations.add(MetadataOperation.EDIT_PROPERTY);
    }
    if (!change.removed().isEmpty()) {
      operations.add(MetadataOperation.DELETE_PROPERTY);
    }
    return operations;
  }

  public static boolean changesValues(
      final Map<String, List<String>> original, final Map<String, List<String>> updated) {
    return !normalized(original).equals(normalized(updated));
  }

  /**
   * The definitions a PUT leaves behind: an omitted list keeps what is stored, a sent list replaces
   * it, and a bot's list only adds to it, so a bot never needs DeleteProperty.
   */
  public static List<GlossaryTermProperty> afterPut(
      final List<GlossaryTermProperty> stored,
      final List<GlossaryTermProperty> sent,
      final boolean sentByBot) {
    if (sent == null) {
      return listOrEmpty(stored);
    }
    if (!sentByBot) {
      return sent;
    }
    final Map<String, GlossaryTermProperty> merged = new LinkedHashMap<>();
    listOrEmpty(stored).forEach(definition -> merged.put(definition.getName(), definition));
    sent.forEach(definition -> merged.put(definition.getName(), definition));
    return List.copyOf(merged.values());
  }

  /**
   * The values a PUT leaves behind, by the same rule as {@link #afterPut}. A bot's empty list is
   * dropped before the merge, because a bot PUT never removes a stored value.
   */
  public static Map<String, List<String>> valuesAfterPut(
      final Map<String, List<String>> stored,
      final Map<String, List<String>> sent,
      final boolean sentByBot) {
    if (sent == null) {
      return normalized(stored);
    }
    if (!sentByBot) {
      return normalized(sent);
    }
    final Map<String, List<String>> merged = new LinkedHashMap<>(normalized(stored));
    merged.putAll(normalized(sent));
    return merged;
  }

  private static Map<String, List<String>> normalized(final Map<String, List<String>> values) {
    final Map<String, List<String>> kept = new LinkedHashMap<>();
    if (!nullOrEmpty(values)) {
      values.forEach(
          (key, entry) -> {
            if (!nullOrEmpty(entry)) {
              kept.put(key, entry);
            }
          });
    }
    return kept;
  }
}
