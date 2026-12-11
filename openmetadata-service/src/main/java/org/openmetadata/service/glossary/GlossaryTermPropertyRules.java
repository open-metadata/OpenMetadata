package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.glossary.GlossaryTermPropertyResolver.DeclaredProperty;

/**
 * The write rules for glossary term properties that need no database, see
 * docs/plans/2026-11-12-glossary-term-properties.md. A violation of a definition or a value throws
 * {@link IllegalArgumentException} (400). A clash between terms or a change that would break stored
 * values throws a 409 through {@link TermPropertyViolations}.
 */
public final class GlossaryTermPropertyRules {
  public static final int MAX_DEFINITIONS = 50;
  public static final int MAX_STORED_BYTES = 256 * 1024;
  private static final int MIN_ENUM_VALUES = 2;
  private static final int MAX_ENUM_VALUES = 1000;
  private static final int MAX_UNIT_LENGTH = 256;
  private static final int MAX_NAME_LENGTH = 256;
  private static final int MAX_DISPLAY_NAME_LENGTH = 256;
  private static final Pattern NAME_PATTERN =
      Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 _\\-.,;%#@!'(){}\\[\\]|=+?`]*$");
  private static final int MAX_ENTITY_TYPES = 20;
  private static final Set<GlossaryTermPropertyDatatype> MULTI_VALUED_DATATYPES =
      Set.of(
          GlossaryTermPropertyDatatype.STRING,
          GlossaryTermPropertyDatatype.ENUM,
          GlossaryTermPropertyDatatype.ENTITY_REFERENCE);

  private GlossaryTermPropertyRules() {}

  /** Rule 1: each definition follows the definition table and names are unique ignoring case. */
  public static void validateDefinitions(
      final List<GlossaryTermProperty> definitions,
      final boolean declaredByGlossary,
      final Predicate<String> isReferenceableType) {
    final List<GlossaryTermProperty> checked = listOrEmpty(definitions);
    if (checked.size() > MAX_DEFINITIONS) {
      throw badRequest(
          "A glossary or term declares at most %d properties, got %d"
              .formatted(MAX_DEFINITIONS, checked.size()));
    }
    final Set<String> names = new HashSet<>();
    for (final GlossaryTermProperty definition : checked) {
      validateDefinition(definition, declaredByGlossary, isReferenceableType);
      if (!names.add(definition.getName().toLowerCase(Locale.ROOT))) {
        throw badRequest(
            "Property name '%s' is declared twice; names are unique ignoring case"
                .formatted(definition.getName()));
      }
    }
  }

  /** Rule 1: the serialized definitions and values of one term fit the per-term cap. */
  public static void validateStoredSize(
      final List<GlossaryTermProperty> definitions, final Map<String, List<String>> values) {
    final int bytes =
        JsonUtils.pojoToJson(listOrEmpty(definitions)).getBytes(StandardCharsets.UTF_8).length
            + JsonUtils.pojoToJson(nullOrEmpty(values) ? Map.of() : values)
                .getBytes(StandardCharsets.UTF_8)
                .length;
    if (bytes > MAX_STORED_BYTES) {
      throw badRequest(
          "Property definitions and values take at most %d bytes, got %d"
              .formatted(MAX_STORED_BYTES, bytes));
    }
  }

  /**
   * Rule 2 against the scope above a term: no own name equals a name its glossary declares or an
   * ancestor makes inheritable.
   */
  public static Optional<String> ancestorClash(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final Set<String> own = lowerCaseNames(term.getPropertyDefinitions());
    final Optional<String> inAncestor =
        listOrEmpty(ancestorsNearestFirst).stream()
            .flatMap(
                ancestor ->
                    listOrEmpty(ancestor.getPropertyDefinitions()).stream()
                        .filter(GlossaryTermPropertyResolver::isInheritable)
                        .filter(def -> own.contains(def.getName().toLowerCase(Locale.ROOT)))
                        .map(def -> clashMessage(term, def, ancestor.getFullyQualifiedName())))
            .findFirst();
    return inAncestor.isPresent() || glossary == null
        ? inAncestor
        : listOrEmpty(glossary.getPropertyDefinitions()).stream()
            .filter(def -> own.contains(def.getName().toLowerCase(Locale.ROOT)))
            .map(def -> clashMessage(term, def, glossary.getFullyQualifiedName()))
            .findFirst();
  }

  /** Rule 2 as names: every own property name that the scope above the term already declares. */
  public static List<String> clashingNames(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final Set<String> aboveNames =
        Stream.concat(
                listOrEmpty(ancestorsNearestFirst).stream()
                    .flatMap(ancestor -> listOrEmpty(ancestor.getPropertyDefinitions()).stream())
                    .filter(GlossaryTermPropertyResolver::isInheritable),
                glossary == null
                    ? Stream.<GlossaryTermProperty>empty()
                    : listOrEmpty(glossary.getPropertyDefinitions()).stream())
            .map(def -> def.getName().toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
    return listOrEmpty(term.getPropertyDefinitions()).stream()
        .map(GlossaryTermProperty::getName)
        .filter(name -> aboveNames.contains(name.toLowerCase(Locale.ROOT)))
        .toList();
  }

  /** Rule 3 as names: the stored value keys that no effective property of the term covers. */
  public static List<String> uncoveredKeys(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final Set<String> keys =
        nullOrEmpty(term.getPropertyValues()) ? Set.of() : term.getPropertyValues().keySet();
    return keys.stream()
        .filter(key -> keyProblem(term, ancestorsNearestFirst, glossary, List.of(key)).isPresent())
        .sorted()
        .toList();
  }

  public static void validateNoAncestorClash(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    ancestorClash(term, ancestorsNearestFirst, glossary)
        .ifPresent(
            reason -> {
              throw TermPropertyViolations.conflict(reason);
            });
  }

  /** Rule 3: each key names an effective property of the term and each value fits it. */
  public static Optional<String> keyProblem(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary,
      final Collection<String> keys) {
    final Map<String, GlossaryTermProperty> effective =
        GlossaryTermPropertyResolver.declaredProperties(term, ancestorsNearestFirst, glossary)
            .stream()
            .map(DeclaredProperty::property)
            .collect(Collectors.toMap(GlossaryTermProperty::getName, def -> def, (a, b) -> a));
    return keys.stream()
        .map(key -> problemForKey(term, effective.get(key), key))
        .flatMap(Optional::stream)
        .findFirst();
  }

  public static void validateKeys(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary,
      final Collection<String> keys) {
    keyProblem(term, ancestorsNearestFirst, glossary, keys)
        .ifPresent(
            reason -> {
              throw badRequest(reason);
            });
  }

  /** Keys whose list differs from the original, or that the original did not have. */
  public static Set<String> changedKeys(
      final Map<String, List<String>> original, final Map<String, List<String>> updated) {
    final Map<String, List<String>> before = nullOrEmpty(original) ? Map.of() : original;
    return (nullOrEmpty(updated) ? Map.<String, List<String>>of() : updated)
        .entrySet().stream()
            .filter(entry -> !entry.getValue().equals(before.get(entry.getKey())))
            .map(Map.Entry::getKey)
            .collect(Collectors.toSet());
  }

  /** The datatype is what stored values are checked against, so it never changes. */
  public static void validateDatatypesUnchanged(
      final List<GlossaryTermProperty> original, final List<GlossaryTermProperty> updated) {
    final Map<String, GlossaryTermPropertyDatatype> before =
        listOrEmpty(original).stream()
            .collect(
                Collectors.toMap(
                    GlossaryTermProperty::getName, GlossaryTermProperty::getDatatype, (a, b) -> a));
    for (final GlossaryTermProperty definition : listOrEmpty(updated)) {
      final GlossaryTermPropertyDatatype was = before.get(definition.getName());
      if (was != null && was != definition.getDatatype()) {
        throw badRequest(
            "The datatype of property '%s' cannot change from %s to %s; delete the property and declare it again"
                .formatted(definition.getName(), was.value(), definition.getDatatype().value()));
      }
    }
  }

  /** Rule 2 below the declaring term: terms in {@code page} that declare one of the names. */
  public static void collectNameClashes(
      final Collection<GlossaryTermProperty> nowInheritable,
      final List<GlossaryTerm> page,
      final TermPropertyViolations violations) {
    final Set<String> names =
        nowInheritable.stream()
            .map(def -> def.getName().toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
    page.stream()
        .filter(
            term ->
                lowerCaseNames(term.getPropertyDefinitions()).stream().anyMatch(names::contains))
        .forEach(term -> violations.add(term.getFullyQualifiedName()));
  }

  /** Rule 4: terms in {@code page} whose stored entry for the property breaks the new shape. */
  public static void collectBrokenValues(
      final GlossaryTermProperty definition,
      final List<GlossaryTerm> page,
      final TermPropertyViolations violations) {
    page.stream()
        .filter(term -> hasBrokenEntry(term, definition))
        .forEach(term -> violations.add(term.getFullyQualifiedName()));
  }

  /** Rule 8: whether a moved term still fits the scope it will have. */
  public static boolean fitsAncestors(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final Set<String> keys =
        nullOrEmpty(term.getPropertyValues()) ? Set.of() : term.getPropertyValues().keySet();
    return ancestorClash(term, ancestorsNearestFirst, glossary).isEmpty()
        && keyProblem(term, ancestorsNearestFirst, glossary, keys).isEmpty();
  }

  /** Rule 4: the names of the required effective properties for which the term stores no value. */
  public static List<String> missingRequired(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final Map<String, List<String>> values =
        nullOrEmpty(term.getPropertyValues()) ? Map.of() : term.getPropertyValues();
    return GlossaryTermPropertyResolver.declaredProperties(term, ancestorsNearestFirst, glossary)
        .stream()
        .map(DeclaredProperty::property)
        .filter(GlossaryTermPropertyResolver::isRequired)
        .map(GlossaryTermProperty::getName)
        .filter(name -> nullOrEmpty(values.get(name)))
        .toList();
  }

  public static void validateRequired(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final List<String> missing = missingRequired(term, ancestorsNearestFirst, glossary);
    if (!missing.isEmpty()) {
      throw badRequest(
          "Term '%s' needs a value for the required properties: %s"
              .formatted(term.getFullyQualifiedName(), String.join(", ", missing)));
    }
  }

  /** Rule 3: a key whose list is empty means no value, so it is removed before the term is stored. */
  public static void removeEmptyValues(final Map<String, List<String>> values) {
    if (values != null) {
      values.values().removeIf(entry -> entry == null || entry.isEmpty());
    }
  }

  /** Rule 5: a change to enumValues, entityTypes or multiValued that may break stored values. */
  public static boolean changesShape(
      final GlossaryTermProperty before, final GlossaryTermProperty after) {
    return !Objects.equals(before.getEnumValues(), after.getEnumValues())
        || !Objects.equals(before.getEntityTypes(), after.getEntityTypes())
        || isMultiValued(before) != isMultiValued(after);
  }

  private static boolean isMultiValued(final GlossaryTermProperty property) {
    return Boolean.TRUE.equals(property.getMultiValued());
  }

  private static String clashMessage(
      final GlossaryTerm term, final GlossaryTermProperty declared, final String declaringFqn) {
    return "Term '%s' declares '%s', which '%s' already declares for it as '%s'"
        .formatted(
            term.getFullyQualifiedName(),
            matchingOwnName(term, declared),
            declaringFqn,
            declared.getName());
  }

  public static IllegalArgumentException badRequest(final String message) {
    return new IllegalArgumentException(message);
  }

  private static boolean hasBrokenEntry(
      final GlossaryTerm term, final GlossaryTermProperty definition) {
    final List<String> entry =
        nullOrEmpty(term.getPropertyValues())
            ? null
            : term.getPropertyValues().get(definition.getName());
    return entry != null && GlossaryTermPropertyValues.problem(definition, entry).isPresent();
  }

  private static Optional<String> problemForKey(
      final GlossaryTerm term, final GlossaryTermProperty definition, final String key) {
    return definition == null
        ? Optional.of(
            "Term '%s' has no property named '%s'; declare it on the term or an ancestor that makes it inheritable"
                .formatted(term.getFullyQualifiedName(), key))
        : GlossaryTermPropertyValues.problem(definition, term.getPropertyValues().get(key));
  }

  private static void validateDefinition(
      final GlossaryTermProperty definition,
      final boolean declaredByGlossary,
      final Predicate<String> isReferenceableType) {
    validateName(definition);
    if (definition.getDatatype() == null) {
      throw badRequest("Property '%s' needs a datatype".formatted(definition.getName()));
    }
    if (declaredByGlossary && definition.getInheritable() != null) {
      throw badRequest(
          "Property '%s' is declared by a glossary, so it always applies to every term and cannot carry 'inheritable'"
              .formatted(definition.getName()));
    }
    validateEnumValues(definition);
    validateEntityTypes(definition, isReferenceableType);
    validateUnitAndLabel(definition);
    if (Boolean.TRUE.equals(definition.getMultiValued())
        && !MULTI_VALUED_DATATYPES.contains(definition.getDatatype())) {
      throw badRequest(
          "Property '%s' of datatype %s cannot be multi-valued; only string, enum and entityReference can"
              .formatted(definition.getName(), definition.getDatatype().value()));
    }
  }

  private static void validateEntityTypes(
      final GlossaryTermProperty definition, final Predicate<String> isReferenceableType) {
    final Set<String> types = definition.getEntityTypes();
    final boolean isReference =
        definition.getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE;
    final int size = types == null ? 0 : types.size();
    if (isReference && (size < 1 || size > MAX_ENTITY_TYPES)) {
      throw badRequest(
          "Reference property '%s' needs 1 to %d entity types, got %d"
              .formatted(definition.getName(), MAX_ENTITY_TYPES, size));
    }
    if (!isReference && size > 0) {
      throw badRequest(
          "Property '%s' is not an entityReference, so it cannot list entity types"
              .formatted(definition.getName()));
    }
    if (isReference) {
      types.stream()
          .filter(type -> !isReferenceableType.test(type))
          .findFirst()
          .ifPresent(
              type -> {
                throw badRequest(
                    "Property '%s' lists '%s', which is not an entity type with stored entities"
                        .formatted(definition.getName(), type));
              });
    }
  }

  private static void validateName(final GlossaryTermProperty definition) {
    final String name = definition.getName();
    if (name == null || name.length() > MAX_NAME_LENGTH || !NAME_PATTERN.matcher(name).matches()) {
      throw badRequest(
          "Invalid property name '%s'; it starts with a letter or digit and cannot contain / ~ \" \\ * & < > : ^ $"
              .formatted(name));
    }
  }

  private static void validateEnumValues(final GlossaryTermProperty definition) {
    final Set<String> enumValues = definition.getEnumValues();
    final boolean isEnum = definition.getDatatype() == GlossaryTermPropertyDatatype.ENUM;
    final int size = enumValues == null ? 0 : enumValues.size();
    if (isEnum && (size < MIN_ENUM_VALUES || size > MAX_ENUM_VALUES)) {
      throw badRequest(
          "Enum property '%s' needs %d to %d allowed values, got %d"
              .formatted(definition.getName(), MIN_ENUM_VALUES, MAX_ENUM_VALUES, size));
    }
    if (!isEnum && size > 0) {
      throw badRequest(
          "Property '%s' is not an enum, so it cannot list allowed values"
              .formatted(definition.getName()));
    }
  }

  private static void validateUnitAndLabel(final GlossaryTermProperty definition) {
    final String unit = definition.getUnit();
    if (unit != null && (unit.isEmpty() || unit.length() > MAX_UNIT_LENGTH)) {
      throw badRequest(
          "The unit of property '%s' is 1 to %d characters"
              .formatted(definition.getName(), MAX_UNIT_LENGTH));
    }
    final String label = definition.getDisplayName();
    if (label != null && label.length() > MAX_DISPLAY_NAME_LENGTH) {
      throw badRequest(
          "The display name of property '%s' is at most %d characters"
              .formatted(definition.getName(), MAX_DISPLAY_NAME_LENGTH));
    }
  }

  private static Set<String> lowerCaseNames(final List<GlossaryTermProperty> definitions) {
    return listOrEmpty(definitions).stream()
        .map(def -> def.getName().toLowerCase(Locale.ROOT))
        .collect(Collectors.toSet());
  }

  private static String matchingOwnName(
      final GlossaryTerm term, final GlossaryTermProperty inherited) {
    return term.getPropertyDefinitions().stream()
        .map(GlossaryTermProperty::getName)
        .filter(name -> name.equalsIgnoreCase(inherited.getName()))
        .findFirst()
        .orElse(inherited.getName());
  }
}
