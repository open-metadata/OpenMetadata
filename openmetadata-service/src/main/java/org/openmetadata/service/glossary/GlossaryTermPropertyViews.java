package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * What a caller is shown of the reference values of a term, and what a write of them must keep.
 * Pure, so it is tested without a server
 * (ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view).
 */
public final class GlossaryTermPropertyViews {
  private static final String VALUES_FIELD = GlossaryPropertyPatchOperations.VALUES_FIELD;
  // No patch writes these. The effective properties are computed on read, and the change
  // descriptions record the values the caller is shown separately.
  private static final List<String> NOT_PATCHED =
      List.of("effectiveProperties", "changeDescription", "incrementalChangeDescription");
  private static final TypeReference<LinkedHashMap<String, List<String>>> VALUES_TYPE =
      new TypeReference<>() {};

  private GlossaryTermPropertyViews() {}

  /** Removes the hidden ids from the term's values and from its effective properties. */
  public static void removeHidden(final GlossaryTerm term, final Set<UUID> hidden) {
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

  /**
   * A PUT names the values as the caller was shown them, so the stored hidden ids are added back.
   * A PUT that sends no values keeps the stored ones as they are.
   */
  public static void addBackHidden(
      final GlossaryTerm sent,
      final GlossaryTerm stored,
      final Set<UUID> hidden,
      final Set<String> singleValued) {
    if (sent.getPropertyValues() != null) {
      sent.setPropertyValues(
          withHidden(sent.getPropertyValues(), stored.getPropertyValues(), hidden, singleValued));
    }
  }

  /**
   * {@code sent} as it applies to the stored term for a caller who was shown the term without its
   * {@code hidden} ids. The patch runs on the term as it was shown, so an index, a {@code test},
   * a {@code copy} and the error of a patch that cannot be applied mean what the caller saw, and
   * the hidden ids are added back to what it leaves. The patch returned is the difference between
   * the stored term and that result, so it names only what the caller changed. A caller shown
   * every value the term names keeps the patch it sent.
   */
  public static JsonPatch patchOfShown(
      final GlossaryTerm stored,
      final JsonPatch sent,
      final Set<UUID> hidden,
      final Set<String> singleValued) {
    return showsEveryValue(stored, hidden)
        ? sent
        : differenceFromStored(stored, sent, hidden, singleValued);
  }

  // An id the term no longer holds was not checked against what the caller may view.
  private static boolean showsEveryValue(final GlossaryTerm stored, final Set<UUID> hidden) {
    return hiddenByKey(stored.getPropertyValues(), hidden).isEmpty()
        && idsIn(stored.getPropertyValues())
            .containsAll(GlossaryTermPropertyHistory.namedIds(stored));
  }

  private static Set<UUID> idsIn(final Map<String, List<String>> values) {
    return values == null
        ? Set.of()
        : values.values().stream()
            .flatMap(ids -> listOrEmpty(ids).stream())
            .map(GlossaryTermPropertyValues::referencedId)
            .flatMap(Optional::stream)
            .collect(Collectors.toSet());
  }

  private static JsonPatch differenceFromStored(
      final GlossaryTerm stored,
      final JsonPatch sent,
      final Set<UUID> hidden,
      final Set<String> singleValued) {
    final ObjectNode storedJson = objectOf(JsonUtils.readTree(JsonUtils.pojoToJson(stored)));
    final ObjectNode written =
        objectOf(
            JsonUtils.readTree(
                JsonUtils.applyPatch(shown(stored, storedJson, hidden), sent).toString()));
    final Map<String, List<String>> values = valuesOf(written);
    final Map<String, List<String>> kept =
        withHidden(values, stored.getPropertyValues(), hidden, singleValued);
    if (!kept.equals(values)) {
      written.set(VALUES_FIELD, JsonUtils.valueToTree(kept));
    }
    keepAsStored(written, storedJson);
    return JsonUtils.getJsonPatch(storedJson.toString(), written.toString());
  }

  // The same document the write patches, so the caller's patch fails or applies as it would there;
  // only the values differ.
  private static ObjectNode shown(
      final GlossaryTerm stored, final ObjectNode storedJson, final Set<UUID> hidden) {
    final ObjectNode shown = storedJson.deepCopy();
    if (stored.getPropertyValues() != null) {
      shown.set(
          VALUES_FIELD, JsonUtils.valueToTree(withoutHidden(stored.getPropertyValues(), hidden)));
    }
    shown.remove(NOT_PATCHED);
    return shown;
  }

  private static void keepAsStored(final ObjectNode written, final ObjectNode storedJson) {
    for (final String field : NOT_PATCHED) {
      written.remove(field);
      if (storedJson.has(field)) {
        written.set(field, storedJson.get(field));
      }
    }
  }

  private static ObjectNode objectOf(final JsonNode json) {
    if (!(json instanceof ObjectNode object)) {
      throw new IllegalArgumentException("A JSON Patch must leave the glossary term an object");
    }
    return object;
  }

  // The values are read before the write binds the whole term, to add the hidden ids back.
  private static Map<String, List<String>> valuesOf(final ObjectNode written) {
    final JsonNode values = written.get(VALUES_FIELD);
    try {
      return values == null || values.isNull()
          ? new LinkedHashMap<>()
          : JsonUtils.convertValue(values, VALUES_TYPE);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Invalid value for field 'propertyValues' on GlossaryTerm: "
              + "each property must hold a list of strings",
          e);
    }
  }

  /**
   * The values a write leaves once the stored ids the caller was not shown are back. Each goes back
   * where it is stored, so values returned as they were shown equal the stored ones, and the order
   * the caller gave the others is kept. A single-valued property has one slot: a value the caller
   * wrote takes it over from the hidden one, since hiding protects reading the target, not the slot
   * (ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view).
   */
  private static Map<String, List<String>> withHidden(
      final Map<String, List<String>> written,
      final Map<String, List<String>> stored,
      final Set<UUID> hidden,
      final Set<String> singleValued) {
    final Map<String, List<String>> merged = new LinkedHashMap<>(written);
    hiddenByKey(stored, hidden)
        .forEach(
            (key, hiddenIds) -> {
              final List<String> sent = listOrEmpty(merged.get(key));
              if (sent.isEmpty() || !singleValued.contains(key)) {
                merged.put(key, atStoredPositions(sent, stored.get(key), hiddenIds));
              }
            });
    return merged;
  }

  private static List<String> atStoredPositions(
      final List<String> sent, final List<String> storedIds, final List<String> hiddenIds) {
    final List<String> merged = new ArrayList<>(sent);
    for (final String hiddenId : hiddenIds) {
      if (!merged.contains(hiddenId)) {
        merged.add(Math.min(storedIds.indexOf(hiddenId), merged.size()), hiddenId);
      }
    }
    return merged;
  }

  /** The stored ids of each key that the caller may not view, in the order they are stored. */
  private static Map<String, List<String>> hiddenByKey(
      final Map<String, List<String>> stored, final Set<UUID> hidden) {
    final Map<String, List<String>> byKey = new LinkedHashMap<>();
    if (stored != null) {
      stored.forEach(
          (key, ids) -> {
            final List<String> hiddenIds =
                listOrEmpty(ids).stream().filter(id -> isHidden(id, hidden)).toList();
            if (!hiddenIds.isEmpty()) {
              byKey.put(key, hiddenIds);
            }
          });
    }
    return byKey;
  }

  private static Map<String, List<String>> withoutHidden(
      final Map<String, List<String>> values, final Set<UUID> hidden) {
    final Map<String, List<String>> shown = new LinkedHashMap<>();
    values.forEach(
        (key, ids) -> {
          final List<String> shownIds = withoutHidden(ids, hidden);
          if (!nullOrEmpty(shownIds)) {
            shown.put(key, shownIds);
          }
        });
    return shown;
  }

  private static List<String> withoutHidden(final List<String> ids, final Set<UUID> hidden) {
    return ids == null
        ? null
        : ids.stream()
            .filter(id -> !isHidden(id, hidden))
            .collect(Collectors.toCollection(ArrayList::new));
  }

  private static boolean isHidden(final String value, final Set<UUID> hidden) {
    return GlossaryTermPropertyValues.referencedId(value).filter(hidden::contains).isPresent();
  }
}
