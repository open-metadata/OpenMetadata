package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;

/**
 * Works out which properties a term has. Definitions come from the term, its inheritable ancestors
 * and its glossary; values come from the term alone.
 */
public final class GlossaryTermPropertyResolver {
  /** A property definition and the glossary or term that declares it. */
  public record DeclaredProperty(EntityReference declaredBy, GlossaryTermProperty property) {}

  private GlossaryTermPropertyResolver() {}

  /** A term definition applies below its declaring term unless it says otherwise. */
  public static boolean isInheritable(final GlossaryTermProperty property) {
    return !Boolean.FALSE.equals(property.getInheritable());
  }

  public static boolean isRequired(final GlossaryTermProperty property) {
    return Boolean.TRUE.equals(property.getRequired());
  }

  /**
   * The term's own definitions in declared order, then the inheritable definitions of its
   * ancestors, nearest first, then its glossary's. When two definitions share a name ignoring case
   * the nearest wins, which only a concurrent edit can cause.
   */
  public static List<DeclaredProperty> declaredProperties(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary) {
    final List<DeclaredProperty> declared = new ArrayList<>();
    final Set<String> seenNames = new HashSet<>();
    addUnseen(declared, seenNames, term.getEntityReference(), term.getPropertyDefinitions());
    for (final GlossaryTerm ancestor : listOrEmpty(ancestorsNearestFirst)) {
      final List<GlossaryTermProperty> inheritable =
          listOrEmpty(ancestor.getPropertyDefinitions()).stream()
              .filter(GlossaryTermPropertyResolver::isInheritable)
              .toList();
      addUnseen(declared, seenNames, ancestor.getEntityReference(), inheritable);
    }
    if (glossary != null) {
      addUnseen(
          declared, seenNames, glossary.getEntityReference(), glossary.getPropertyDefinitions());
    }
    return declared;
  }

  /**
   * The effective properties of {@code term}. {@code referencesById} holds the entities that
   * reference values still point at; an id missing from it is dropped from the result.
   */
  public static List<EffectiveGlossaryTermProperty> resolve(
      final GlossaryTerm term,
      final List<GlossaryTerm> ancestorsNearestFirst,
      final Glossary glossary,
      final Map<String, EntityReference> referencesById) {
    return declaredProperties(term, ancestorsNearestFirst, glossary).stream()
        .map(declared -> effective(term, declared, referencesById))
        .toList();
  }

  private static void addUnseen(
      final List<DeclaredProperty> declared,
      final Set<String> seenNames,
      final EntityReference declaredBy,
      final List<GlossaryTermProperty> properties) {
    for (final GlossaryTermProperty property : listOrEmpty(properties)) {
      if (seenNames.add(property.getName().toLowerCase(Locale.ROOT))) {
        declared.add(new DeclaredProperty(declaredBy, property));
      }
    }
  }

  private static EffectiveGlossaryTermProperty effective(
      final GlossaryTerm term,
      final DeclaredProperty declared,
      final Map<String, EntityReference> referencesById) {
    final GlossaryTermProperty property = declared.property();
    final List<String> stored = valuesOf(term, property);
    final EffectiveGlossaryTermProperty result =
        new EffectiveGlossaryTermProperty()
            .withProperty(property)
            .withDeclaredBy(declared.declaredBy())
            .withInherited(!declared.declaredBy().getId().equals(term.getId()));
    if (property.getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE) {
      final List<String> live =
          stored.stream()
              .filter(referencesById::containsKey)
              .collect(java.util.stream.Collectors.toList());
      return result
          .withValues(live)
          .withReferences(live.stream().map(referencesById::get).toList());
    }
    return result.withValues(new ArrayList<>(stored));
  }

  private static List<String> valuesOf(
      final GlossaryTerm term, final GlossaryTermProperty property) {
    final Map<String, List<String>> values = term.getPropertyValues();
    final List<String> stored = values == null ? null : values.get(property.getName());
    return stored == null ? List.of() : stored;
  }
}
