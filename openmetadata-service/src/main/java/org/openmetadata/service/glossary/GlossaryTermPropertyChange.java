package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * What an edit does to the definitions of a glossary or term, matched by name because the name is the key
 * values are stored under. Renaming a property is a removal and a new declaration.
 */
public record GlossaryTermPropertyChange(
    List<GlossaryTermProperty> removed,
    List<GlossaryTermProperty> added,
    List<GlossaryTermProperty> becameInheritable,
    List<GlossaryTermProperty> lostInheritance,
    List<GlossaryTermProperty> shapeChanged,
    List<GlossaryTermProperty> edited) {

  public static GlossaryTermPropertyChange between(
      final List<GlossaryTermProperty> original, final List<GlossaryTermProperty> updated) {
    final Map<String, GlossaryTermProperty> before = byName(original);
    final Map<String, GlossaryTermProperty> after = byName(updated);
    return new GlossaryTermPropertyChange(
        before.values().stream().filter(def -> !after.containsKey(def.getName())).toList(),
        after.values().stream().filter(def -> !before.containsKey(def.getName())).toList(),
        after.values().stream()
            .filter(def -> inheritanceTurnedOn(before.get(def.getName()), def))
            .toList(),
        before.values().stream()
            .filter(def -> after.containsKey(def.getName()))
            .filter(def -> inheritanceTurnedOn(after.get(def.getName()), def))
            .toList(),
        after.values().stream()
            .filter(def -> shapeDiffers(before.get(def.getName()), def))
            .toList(),
        after.values().stream()
            .filter(def -> before.containsKey(def.getName()))
            .filter(def -> !normalized(def).equals(normalized(before.get(def.getName()))))
            .toList());
  }

  /**
   * A definition with its flags read the way the rest of the feature reads them, so a literal
   * {@link GlossaryTermProperty#equals(Object)} does not treat an absent flag as different from its
   * default: {@code inheritable} defaults to true, {@code multiValued} and {@code required} to
   * false. Returns a copy: the generated {@code with*} methods are setters, not copiers, so mutating
   * the supplied definition would surface in later validation (a glossary definition cannot carry
   * {@code inheritable}, so the PUT it came in on would then be rejected).
   */
  private static GlossaryTermProperty normalized(final GlossaryTermProperty def) {
    return JsonUtils.deepCopy(def, GlossaryTermProperty.class)
        .withInheritable(GlossaryTermPropertyResolver.isInheritable(def))
        .withMultiValued(Boolean.TRUE.equals(def.getMultiValued()))
        .withRequired(GlossaryTermPropertyResolver.isRequired(def));
  }

  /** Definitions whose inheritance starts below the declaring term, so old entries must go. */
  public List<GlossaryTermProperty> startingToReachBelow() {
    return Stream.concat(
            added.stream().filter(GlossaryTermPropertyResolver::isInheritable),
            becameInheritable.stream())
        .toList();
  }

  /** Definitions whose entries below the declaring term no longer apply to any property. */
  public List<GlossaryTermProperty> stoppingToReachBelow() {
    return Stream.concat(
            removed.stream().filter(GlossaryTermPropertyResolver::isInheritable),
            lostInheritance.stream())
        .toList();
  }

  public boolean changesWhatReachesBelow() {
    return !startingToReachBelow().isEmpty() || !stoppingToReachBelow().isEmpty();
  }

  public boolean isEmpty() {
    return removed.isEmpty()
        && added.isEmpty()
        && becameInheritable.isEmpty()
        && lostInheritance.isEmpty()
        && shapeChanged.isEmpty()
        && edited.isEmpty();
  }

  private static Map<String, GlossaryTermProperty> byName(final List<GlossaryTermProperty> defs) {
    return listOrEmpty(defs).stream()
        .collect(
            Collectors.toMap(
                GlossaryTermProperty::getName,
                Function.identity(),
                (first, second) -> first,
                LinkedHashMap::new));
  }

  private static boolean inheritanceTurnedOn(
      final GlossaryTermProperty off, final GlossaryTermProperty on) {
    return off != null
        && !GlossaryTermPropertyResolver.isInheritable(off)
        && GlossaryTermPropertyResolver.isInheritable(on);
  }

  private static boolean shapeDiffers(
      final GlossaryTermProperty before, final GlossaryTermProperty after) {
    return before != null && GlossaryTermPropertyRules.changesShape(before, after);
  }
}
