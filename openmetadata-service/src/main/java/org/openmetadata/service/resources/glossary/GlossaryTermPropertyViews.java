package org.openmetadata.service.resources.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonPatch;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * What a caller is shown of the reference values of a term, and what a write of them must keep.
 * Pure, so it is tested without a server
 * (ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view).
 */
final class GlossaryTermPropertyViews {
  private static final String VALUES_FIELD = "propertyValues";
  private static final String VALUES_POINTER = "/" + VALUES_FIELD;

  private GlossaryTermPropertyViews() {}

  /** Removes the hidden ids from the term's values and from its effective properties. */
  static void removeHidden(final GlossaryTerm term, final Set<UUID> hidden) {
    if (term.getPropertyValues() != null) {
      term.getPropertyValues().replaceAll((key, ids) -> withoutHidden(ids, hidden));
      term.getPropertyValues().values().removeIf(List::isEmpty);
    }
    for (final EffectiveGlossaryTermProperty effective :
        listOrEmpty(term.getEffectiveProperties())) {
      effective.setValues(withoutHidden(effective.getValues(), hidden));
      if (effective.getReferences() != null) {
        effective.setReferences(
            effective.getReferences().stream()
                .filter(reference -> !hidden.contains(reference.getId()))
                .collect(Collectors.toCollection(ArrayList::new)));
      }
    }
  }

  /** The stored ids of each key that the caller may not view. */
  static Map<String, List<String>> hiddenByKey(final GlossaryTerm stored, final Set<UUID> hidden) {
    final Map<String, List<String>> byKey = new LinkedHashMap<>();
    if (stored.getPropertyValues() != null) {
      stored
          .getPropertyValues()
          .forEach(
              (key, ids) -> {
                final List<String> hiddenIds =
                    ids.stream().filter(id -> isHidden(id, hidden)).toList();
                if (!hiddenIds.isEmpty()) {
                  byKey.put(key, hiddenIds);
                }
              });
    }
    return byKey;
  }

  /**
   * A PUT names a list as the caller was shown it, so the stored hidden ids are added back. A
   * single-valued property has one slot: a value the caller sends takes it over from the hidden
   * one, since hiding protects reading the target, not the slot
   * (ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view).
   */
  static void addBackHidden(
      final GlossaryTerm sent,
      final GlossaryTerm stored,
      final Map<String, List<String>> hiddenByKey,
      final Set<String> singleValued) {
    if (sent.getPropertyValues() == null) {
      return;
    }
    hiddenByKey.forEach(
        (key, hiddenIds) -> {
          if (replacesHidden(key, singleValued, sent.getPropertyValues().get(key))) {
            return;
          }
          final Set<String> merged =
              new LinkedHashSet<>(listOrEmpty(sent.getPropertyValues().get(key)));
          merged.addAll(hiddenIds);
          sent.getPropertyValues().put(key, inStoredOrder(merged, stored, key));
        });
  }

  /**
   * {@code patch} as it applies to a term whose hidden ids the caller was not shown. The caller's
   * operations on the values run on the values as shown, and the result is written whole with the
   * hidden ids added back, so an index in the patch means what the caller saw.
   */
  static JsonPatch keepHidden(
      final GlossaryTerm stored,
      final JsonPatch patch,
      final Set<UUID> hidden,
      final Set<String> singleValued) {
    final Map<String, List<String>> hiddenByKey = hiddenByKey(stored, hidden);
    if (hiddenByKey.isEmpty()) {
      return patch;
    }
    final GlossaryTerm shown = JsonUtils.deepCopy(stored, GlossaryTerm.class);
    removeHidden(shown, hidden);
    final JsonObject intended = JsonUtils.applyPatch(shown, patch).asJsonObject();
    final JsonArrayBuilder operations = Json.createArrayBuilder();
    // A patch that replaces the document keeps all its operations; the values it wrote are
    // written again with the hidden ids added back.
    final boolean wholeDocument = JsonPatchUtils.replacesWholeDocument(patch);
    patch.toJsonArray().stream()
        .filter(operation -> wholeDocument || !touchesValues(operation))
        .forEach(operations::add);
    operations.add(
        writeValues(
            intended.get(VALUES_FIELD) instanceof JsonObject values ? values : null,
            hiddenByKey,
            singleValued));
    return Json.createPatch(operations.build());
  }

  /** Whether a patch can change values, or the document as a whole. */
  static boolean mayChangeValues(final JsonPatch patch) {
    return JsonPatchUtils.touchedLocations(patch).stream()
        .anyMatch(location -> JsonPatchUtils.isAtOrUnder(location, VALUES_POINTER));
  }

  private static JsonObject writeValues(
      final JsonObject intendedValues,
      final Map<String, List<String>> hiddenByKey,
      final Set<String> singleValued) {
    final Map<String, Set<String>> merged = new LinkedHashMap<>();
    if (intendedValues != null) {
      intendedValues.forEach(
          (key, list) ->
              merged.put(
                  key,
                  list.asJsonArray().getValuesAs(JsonString.class).stream()
                      .map(JsonString::getString)
                      .collect(Collectors.toCollection(LinkedHashSet::new))));
    }
    hiddenByKey.forEach(
        (key, hiddenIds) -> {
          if (!replacesHidden(key, singleValued, listOf(merged.get(key)))) {
            merged.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).addAll(hiddenIds);
          }
        });
    final JsonObjectBuilder values = Json.createObjectBuilder();
    merged.forEach(
        (key, ids) -> {
          final JsonArrayBuilder list = Json.createArrayBuilder();
          ids.forEach(list::add);
          values.add(key, list);
        });
    return Json.createObjectBuilder()
        .add("op", "add")
        .add("path", VALUES_POINTER)
        .add("value", values)
        .build();
  }

  // Each id goes back where it was stored, so a list returned as shown equals the stored one.
  private static List<String> inStoredOrder(
      final Set<String> ids, final GlossaryTerm stored, final String key) {
    final List<String> storedIds =
        stored.getPropertyValues() == null
            ? List.of()
            : listOrEmpty(stored.getPropertyValues().get(key));
    final List<String> ordered = new ArrayList<>(ids);
    ordered.sort(
        Comparator.comparingInt(
            id -> storedIds.contains(id) ? storedIds.indexOf(id) : Integer.MAX_VALUE));
    return ordered;
  }

  private static boolean replacesHidden(
      final String key, final Set<String> singleValued, final List<String> sent) {
    return singleValued.contains(key) && !listOrEmpty(sent).isEmpty();
  }

  private static List<String> listOf(final Set<String> ids) {
    return ids == null ? List.of() : List.copyOf(ids);
  }

  private static boolean touchesValues(final JsonValue operation) {
    return JsonPatchUtils.touchedLocations(operation).stream()
        .anyMatch(location -> JsonPatchUtils.isAtOrUnder(location, VALUES_POINTER));
  }

  private static List<String> withoutHidden(final List<String> ids, final Set<UUID> hidden) {
    return ids == null
        ? null
        : ids.stream()
            .filter(id -> !isHidden(id, hidden))
            .collect(Collectors.toCollection(ArrayList::new));
  }

  private static boolean isHidden(final String id, final Set<UUID> hidden) {
    try {
      return hidden.contains(UUID.fromString(id));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
