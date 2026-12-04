package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * The property values a term's history names: the values of a stored version, and the old and new
 * values its change descriptions record under {@code propertyValues.<key>}. A reference value there
 * is an entity id, so the history is shown to a caller the way the term's values are
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 */
@Slf4j
public final class GlossaryTermPropertyHistory {
  private static final String VALUE_CHANGE_PREFIX =
      GlossaryPropertyPatchOperations.VALUES_FIELD + Entity.SEPARATOR;

  private enum Kind {
    ADDED,
    UPDATED,
    DELETED,
    DROPPED
  }

  private record Placed(Kind kind, FieldChange change) {}

  private GlossaryTermPropertyHistory() {}

  /** The values {@code term} and its change descriptions name, by property key. */
  public static Map<String, Set<String>> namedValues(final GlossaryTerm term) {
    final Map<String, Set<String>> named = new LinkedHashMap<>();
    if (term.getPropertyValues() != null) {
      term.getPropertyValues().forEach((key, values) -> name(named, key, listOrEmpty(values)));
    }
    valueChangesOf(term)
        .forEach(
            change -> {
              valuesIn(change.getOldValue())
                  .ifPresent(values -> name(named, keyOf(change), values));
              valuesIn(change.getNewValue())
                  .ifPresent(values -> name(named, keyOf(change), values));
            });
    return named;
  }

  /** The ids among the values {@code term} and its change descriptions name. */
  public static Set<UUID> namedIds(final GlossaryTerm term) {
    return namedValues(term).values().stream()
        .flatMap(Set::stream)
        .map(GlossaryTermPropertyValues::referencedId)
        .flatMap(Optional::stream)
        .collect(Collectors.toSet());
  }

  /** Removes from {@code term} and its change descriptions every value {@code shown} rejects. */
  public static void retainShown(final GlossaryTerm term, final BiPredicate<String, String> shown) {
    if (term.getPropertyValues() != null) {
      final Map<String, List<String>> kept = new LinkedHashMap<>();
      term.getPropertyValues()
          .forEach((key, values) -> putUnlessEmpty(kept, key, shownOf(key, values, shown)));
      term.setPropertyValues(kept);
    }
    descriptionsOf(term).forEach(description -> retainShown(description, shown));
  }

  /**
   * Which values of one term a caller is shown. A value that is not an id is shown. An id the term
   * holds is shown unless the caller may not view the entity. An id the term no longer holds is
   * shown under a reference property only when the caller was confirmed to view the entity; under
   * a property of another datatype it is a plain string; and under a property that no longer
   * exists nothing says what it named, so it is not shown.
   */
  public record ShownValues(
      Set<UUID> held,
      Set<UUID> hidden,
      Set<String> referenceKeys,
      Set<String> otherKeys,
      Set<UUID> confirmed)
      implements BiPredicate<String, String> {
    @Override
    public boolean test(final String key, final String value) {
      return GlossaryTermPropertyValues.referencedId(value)
          .map(id -> showsId(key, id))
          .orElse(true);
    }

    private boolean showsId(final String key, final UUID id) {
      final boolean shown;
      if (hidden.contains(id)) {
        shown = false;
      } else if (held.contains(id)) {
        shown = true;
      } else if (referenceKeys.contains(key)) {
        shown = confirmed.contains(id);
      } else {
        shown = otherKeys.contains(key);
      }
      return shown;
    }
  }

  private static void retainShown(
      final ChangeDescription description, final BiPredicate<String, String> shown) {
    final Map<Kind, List<FieldChange>> placed = new EnumMap<>(Kind.class);
    place(description.getFieldsAdded(), Kind.ADDED, shown, placed);
    place(description.getFieldsUpdated(), Kind.UPDATED, shown, placed);
    place(description.getFieldsDeleted(), Kind.DELETED, shown, placed);
    description.setFieldsAdded(placed.getOrDefault(Kind.ADDED, new ArrayList<>()));
    description.setFieldsUpdated(placed.getOrDefault(Kind.UPDATED, new ArrayList<>()));
    description.setFieldsDeleted(placed.getOrDefault(Kind.DELETED, new ArrayList<>()));
  }

  private static void place(
      final List<FieldChange> changes,
      final Kind recordedAs,
      final BiPredicate<String, String> shown,
      final Map<Kind, List<FieldChange>> placed) {
    for (final FieldChange change : listOrEmpty(changes)) {
      final Placed place =
          isValueChange(change)
              ? shownChange(change, recordedAs, shown)
              : new Placed(recordedAs, change);
      placed.computeIfAbsent(place.kind(), kind -> new ArrayList<>()).add(place.change());
    }
  }

  // A side that is not a list of strings is not something the updater records; it is not shown.
  private static Placed shownChange(
      final FieldChange change, final Kind recordedAs, final BiPredicate<String, String> shown) {
    final Optional<List<String>> oldValues = valuesIn(change.getOldValue());
    final Optional<List<String>> newValues = valuesIn(change.getNewValue());
    Placed placed = new Placed(Kind.DROPPED, change);
    if (oldValues.isPresent() && newValues.isPresent()) {
      final List<String> shownOld = shownOf(keyOf(change), oldValues.get(), shown);
      final List<String> shownNew = shownOf(keyOf(change), newValues.get(), shown);
      final boolean asRecorded =
          shownOld.size() == oldValues.get().size() && shownNew.size() == newValues.get().size();
      placed =
          asRecorded
              ? new Placed(recordedAs, change)
              : changeBetween(change.getName(), shownOld, shownNew);
    }
    return placed;
  }

  /** The change as it reads between the values that are shown; none when they are the same. */
  private static Placed changeBetween(
      final String name, final List<String> shownOld, final List<String> shownNew) {
    final Kind kind;
    if (shownOld.equals(shownNew)) {
      kind = Kind.DROPPED;
    } else if (shownOld.isEmpty()) {
      kind = Kind.ADDED;
    } else if (shownNew.isEmpty()) {
      kind = Kind.DELETED;
    } else {
      kind = Kind.UPDATED;
    }
    return new Placed(
        kind,
        new FieldChange()
            .withName(name)
            .withOldValue(shownOld.isEmpty() ? null : JsonUtils.pojoToJson(shownOld))
            .withNewValue(shownNew.isEmpty() ? null : JsonUtils.pojoToJson(shownNew)));
  }

  private static Stream<FieldChange> valueChangesOf(final GlossaryTerm term) {
    return descriptionsOf(term)
        .flatMap(
            description ->
                Stream.of(
                        description.getFieldsAdded(),
                        description.getFieldsUpdated(),
                        description.getFieldsDeleted())
                    .flatMap(changes -> listOrEmpty(changes).stream()))
        .filter(GlossaryTermPropertyHistory::isValueChange);
  }

  private static Stream<ChangeDescription> descriptionsOf(final GlossaryTerm term) {
    return Stream.of(term.getChangeDescription(), term.getIncrementalChangeDescription())
        .filter(description -> description != null);
  }

  private static boolean isValueChange(final FieldChange change) {
    return change.getName() != null && change.getName().startsWith(VALUE_CHANGE_PREFIX);
  }

  private static String keyOf(final FieldChange change) {
    return change.getName().substring(VALUE_CHANGE_PREFIX.length());
  }

  private static List<String> shownOf(
      final String key, final List<String> values, final BiPredicate<String, String> shown) {
    return listOrEmpty(values).stream().filter(value -> shown.test(key, value)).toList();
  }

  private static void name(
      final Map<String, Set<String>> named, final String key, final List<String> values) {
    named.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).addAll(values);
  }

  private static void putUnlessEmpty(
      final Map<String, List<String>> values, final String key, final List<String> shownValues) {
    if (!shownValues.isEmpty()) {
      values.put(key, new ArrayList<>(shownValues));
    }
  }

  /** One side of a recorded change: none of a missing side, nothing when it is no string list. */
  private static Optional<List<String>> valuesIn(final Object recorded) {
    Optional<List<String>> values = Optional.empty();
    if (recorded == null) {
      values = Optional.of(List.of());
    } else if (recorded instanceof String text) {
      values = stringsIn(text);
    }
    return values;
  }

  private static Optional<List<String>> stringsIn(final String text) {
    final JsonNode json = parsed(text);
    final boolean strings =
        json != null
            && json.isArray()
            && StreamSupport.stream(json.spliterator(), false).allMatch(JsonNode::isTextual);
    return strings
        ? Optional.of(
            StreamSupport.stream(json.spliterator(), false).map(JsonNode::asText).toList())
        : Optional.empty();
  }

  private static JsonNode parsed(final String text) {
    JsonNode json = null;
    try {
      json = JsonUtils.readTree(text);
    } catch (JsonParsingException e) {
      // The text is not logged: it may name what the caller is not shown.
      LOG.debug("A recorded property value change is not JSON");
    }
    return json;
  }
}
