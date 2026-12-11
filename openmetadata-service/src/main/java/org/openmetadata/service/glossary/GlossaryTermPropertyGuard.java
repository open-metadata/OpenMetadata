package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.GlossaryTermMoveCheck;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.service.Entity;
import org.openmetadata.service.glossary.GlossaryTermPropertyImportValues.Imported;
import org.openmetadata.service.glossary.GlossaryTermPropertyReferences.Typed;
import org.openmetadata.service.glossary.GlossaryTermPropertyResolver.DeclaredProperty;
import org.openmetadata.service.glossary.GlossaryTermPropertyScopes.Above;
import org.openmetadata.service.governance.workflows.EntityStatusWorkflows;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CustomPropertyReferences;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Runs the write rules of {@link GlossaryTermPropertyRules} for a term, loading what each rule
 * reads. The repository calls it where the design says the rules run.
 */
public final class GlossaryTermPropertyGuard {
  /** What a term write found to store in the reference index; null when the write is exempt. */
  public record PropertyWrite(Typed typed) {
    static final PropertyWrite EXEMPT = new PropertyWrite(null);
  }

  private final GlossaryTermPropertyScopes scopes;
  private final GlossaryTermPropertyReferences references;

  public GlossaryTermPropertyGuard(final CollectionDAO dao) {
    this.scopes = new GlossaryTermPropertyScopes(dao);
    this.references = new GlossaryTermPropertyReferences(dao);
  }

  public GlossaryTermPropertyReferences references() {
    return references;
  }

  static boolean isReferenceableType(final String type) {
    return Entity.hasEntityRepository(type) && CustomPropertyReferences.hasEntityTable(type);
  }

  /** Sets {@code effectiveProperties} on every term, reading what they share once. */
  public void setEffectiveProperties(final List<GlossaryTerm> terms) {
    final Map<String, Above> above = scopes.aboveMany(terms);
    final Map<UUID, Map<String, Map<String, String>>> held =
        references.held(
            terms.stream()
                .filter(term -> hasReferenceProperty(term, above.get(term.getFullyQualifiedName())))
                .map(GlossaryTerm::getId)
                .toList());
    final Map<String, EntityReference> resolved = references.resolve(held);
    for (final GlossaryTerm term : terms) {
      final Above scope = above.get(term.getFullyQualifiedName());
      final List<EffectiveGlossaryTermProperty> effective =
          GlossaryTermPropertyResolver.resolve(
              term,
              scope.ancestors(),
              scope.glossary(),
              liveReferences(held.get(term.getId()), resolved));
      term.setEffectiveProperties(effective.isEmpty() ? null : effective);
    }
  }

  /**
   * Rules 1 to 4 for a new term. For an existing one only the checks that read no other entity run
   * here; {@link #checkEdit} runs the rest in the updater, against the stored term.
   */
  public void checkOnPrepare(final GlossaryTerm entity, final boolean update) {
    entity.setEffectiveProperties(null);
    GlossaryTermPropertyRules.validateDefinitions(
        entity.getPropertyDefinitions(), false, GlossaryTermPropertyGuard::isReferenceableType);
    GlossaryTermPropertyRules.validateStoredSize(
        entity.getPropertyDefinitions(), entity.getPropertyValues());
    GlossaryTermPropertyRules.removeEmptyValues(entity.getPropertyValues());
    if (!update) {
      checkNewTerm(entity);
    }
  }

  private void checkNewTerm(final GlossaryTerm entity) {
    final Above above = scopes.above(entity.getParent(), entity.getGlossary());
    GlossaryTermPropertyRules.validateNoAncestorClash(entity, above.ancestors(), above.glossary());
    GlossaryTermPropertyRules.validateKeys(
        entity, above.ancestors(), above.glossary(), keysOf(entity));
    final List<DeclaredProperty> declared =
        GlossaryTermPropertyResolver.declaredProperties(
            entity, above.ancestors(), above.glossary());
    references.validateAndDropDangling(entity, declared, Map.of(), Map.of());
    requireValuesUnlessWorkflow(entity, above);
  }

  /** Writes the reference rows of a term that was just created. */
  public void writeReferencesOnCreate(final GlossaryTerm entity) {
    if (nullOrEmpty(entity.getPropertyValues())) {
      return;
    }
    final Above above = scopes.above(entity.getParent(), entity.getGlossary());
    final List<DeclaredProperty> declared =
        GlossaryTermPropertyResolver.declaredProperties(
            entity, above.ancestors(), above.glossary());
    references.write(
        entity, references.validateAndDropDangling(entity, declared, Map.of(), Map.of()));
  }

  /**
   * Rules 1 to 5 and 8 for an edit of {@code original} into {@code updated}. Drops stored entries
   * that name no effective property and stored references whose target was hard deleted, and
   * returns what the reference index must hold afterwards.
   *
   * <p>An edit that changes no definition, value or placement reads nothing when the term holds no
   * values, and skips the required check either way. A term that holds values is still read: a
   * definition deleted since the caller read the term leaves a value its copy still carries, and
   * that value is dropped here rather than written back.
   */
  public PropertyWrite checkEdit(final GlossaryTerm original, final GlossaryTerm updated) {
    final boolean changesContent = changesPropertyContent(original, updated);
    final boolean readsNothing =
        isExempt(original, updated) || !changesContent && nullOrEmpty(updated.getPropertyValues());
    return readsNothing ? PropertyWrite.EXEMPT : checkWrite(original, updated, changesContent);
  }

  private PropertyWrite checkWrite(
      final GlossaryTerm original, final GlossaryTerm updated, final boolean changesContent) {
    final boolean placementChanged = placementChanged(original, updated);
    final Above above =
        placementChanged
            ? scopes.above(updated.getParent(), updated.getGlossary())
            : scopes.above(original.getFullyQualifiedName());
    validateOwnDefinitions(original, updated);
    if (placementChanged) {
      // Before the per-term checks below, so every move is refused with the same property-naming
      // message.
      checkMove(
          updated, original.getFullyQualifiedName(), updated.getParent(), updated.getGlossary());
    }
    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(
            original.getPropertyDefinitions(), updated.getPropertyDefinitions());
    GlossaryTermPropertyRules.removeEmptyValues(updated.getPropertyValues());
    if (!placementChanged) {
      dropStaleEntries(original, updated, change, above);
    }
    if (!change.isEmpty() || placementChanged) {
      GlossaryTermPropertyRules.validateNoAncestorClash(
          updated, above.ancestors(), above.glossary());
    }
    GlossaryTermPropertyRules.validateKeys(
        updated,
        above.ancestors(),
        above.glossary(),
        GlossaryTermPropertyRules.changedKeys(
            original.getPropertyValues(), updated.getPropertyValues()));
    final Typed typed = syncReferences(original, updated, above);
    if (changesContent) {
      requireValuesUnlessWorkflow(updated, above);
    }
    checkBelow(original, updated, change);
    return new PropertyWrite(typed);
  }

  /** Writes the reference rows {@link #checkEdit} found, and drops ids a concurrent delete took. */
  public void writeReferences(final GlossaryTerm updated, final PropertyWrite write) {
    if (write.typed() != null) {
      final Set<String> dropped = references.write(updated, write.typed());
      if (!dropped.isEmpty() && updated.getPropertyValues() != null) {
        updated.getPropertyValues().values().forEach(ids -> ids.removeAll(dropped));
        GlossaryTermPropertyRules.removeEmptyValues(updated.getPropertyValues());
      }
    }
  }

  /** Rules 6 and 7: the names whose entries the edit leaves without a property below the term. */
  public static List<String> namesLosingEntriesBelow(
      final GlossaryTerm original, final GlossaryTerm updated) {
    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(
            original.getPropertyDefinitions(), updated.getPropertyDefinitions());
    return Stream.concat(
            change.stoppingToReachBelow().stream(), change.startingToReachBelow().stream())
        .map(GlossaryTermProperty::getName)
        .distinct()
        .toList();
  }

  /** Whether no term at or below {@code glossaryFqn} has a definition or a value, deleted ones included. */
  public boolean holdsNoTermProperties(final String glossaryFqn) {
    final boolean[] found = {false};
    scopes.scanBelow(
        glossaryFqn,
        page ->
            found[0] |=
                page.stream()
                    .anyMatch(
                        term ->
                            !nullOrEmpty(term.getPropertyDefinitions())
                                || !nullOrEmpty(term.getPropertyValues())));
    return !found[0];
  }

  /** Rule 4 for a CSV row, which is written without the updater. */
  public void requireValuesForImport(final GlossaryTerm row) {
    final Above above = scopes.above(row.getParent(), row.getGlossary());
    GlossaryTermPropertyRules.validateRequired(row, above.ancestors(), above.glossary());
  }

  /**
   * Sets the values a CSV row names on top of the ones it already carries, checks the changed ones
   * as a write checks them, and keeps the stored ids the importer was not shown.
   */
  public void applyImportedValues(
      final GlossaryTerm row, final GlossaryTerm stored, final Imported imported) {
    final Above above = scopes.above(row.getParent(), row.getGlossary());
    final Map<String, List<String>> before =
        nullOrEmpty(row.getPropertyValues()) ? Map.of() : row.getPropertyValues();
    final Map<String, GlossaryTermProperty> effective = new HashMap<>();
    GlossaryTermPropertyResolver.declaredProperties(row, above.ancestors(), above.glossary())
        .forEach(
            declared -> effective.putIfAbsent(declared.property().getName(), declared.property()));
    row.setPropertyValues(GlossaryTermPropertyImportValues.merge(before, imported, effective));
    if (stored != null) {
      GlossaryTermPropertyViews.addBackHidden(
          row, stored, imported.hidden(), imported.singleValued());
    }
    GlossaryTermPropertyRules.removeEmptyValues(row.getPropertyValues());
    GlossaryTermPropertyRules.validateKeys(
        row,
        above.ancestors(),
        above.glossary(),
        GlossaryTermPropertyRules.changedKeys(before, row.getPropertyValues()));
    if (row.getPropertyValues().isEmpty()) {
      row.setPropertyValues(null);
    }
  }

  /** The names of the reference properties each term has, its own, inherited and its glossary's. */
  public Map<UUID, Set<String>> referencePropertyNames(final List<GlossaryTerm> terms) {
    final Map<String, Above> above = scopes.aboveMany(terms);
    final Map<UUID, Set<String>> names = new HashMap<>();
    for (final GlossaryTerm term : terms) {
      final Above scope = above.get(term.getFullyQualifiedName());
      names.put(
          term.getId(),
          GlossaryTermPropertyResolver.declaredProperties(term, scope.ancestors(), scope.glossary())
              .stream()
              .map(DeclaredProperty::property)
              .filter(
                  property ->
                      property.getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
              .map(GlossaryTermProperty::getName)
              .collect(Collectors.toSet()));
    }
    return names;
  }

  /**
   * Rule 8: the moved term and everything below it must still fit the glossary and ancestors they
   * get. A clash or a value no property covers is a 409, a missing required value a 400.
   */
  public void checkMove(
      final GlossaryTerm movedRoot,
      final String rootFqn,
      final EntityReference newParent,
      final EntityReference newGlossary) {
    findMoveProblems(movedRoot, rootFqn, newParent, newGlossary).throwIfAny(rootFqn);
  }

  /** Rule 8 without refusing: what would stop the move, for the caller to show. */
  public GlossaryTermMoveCheck checkMoveProblems(
      final GlossaryTerm movedRoot,
      final String rootFqn,
      final EntityReference newParent,
      final EntityReference newGlossary) {
    return findMoveProblems(movedRoot, rootFqn, newParent, newGlossary).toCheck();
  }

  private GlossaryTermMoveProblems findMoveProblems(
      final GlossaryTerm movedRoot,
      final String rootFqn,
      final EntityReference newParent,
      final EntityReference newGlossary) {
    final Above newAbove = scopes.above(newParent, newGlossary);
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();
    problems.collect(movedRoot, newAbove.ancestors(), newAbove.glossary());
    final Map<String, GlossaryTerm> declarers = declarersBelow(movedRoot, rootFqn);
    scopes.scanBelow(
        rootFqn,
        page ->
            page.forEach(
                term ->
                    problems.collect(
                        term,
                        chainAbove(term, rootFqn, declarers, newAbove),
                        newAbove.glossary())));
    return problems;
  }

  private static List<GlossaryTerm> chainAbove(
      final GlossaryTerm term,
      final String rootFqn,
      final Map<String, GlossaryTerm> declarers,
      final Above newAbove) {
    final List<GlossaryTerm> chain = new ArrayList<>(subtreeAncestors(term, rootFqn, declarers));
    chain.addAll(newAbove.ancestors());
    return chain;
  }

  private void validateOwnDefinitions(final GlossaryTerm original, final GlossaryTerm updated) {
    GlossaryTermPropertyRules.validateDefinitions(
        updated.getPropertyDefinitions(), false, GlossaryTermPropertyGuard::isReferenceableType);
    GlossaryTermPropertyRules.validateDatatypesUnchanged(
        original.getPropertyDefinitions(), updated.getPropertyDefinitions());
    GlossaryTermPropertyRules.validateStoredSize(
        updated.getPropertyDefinitions(), updated.getPropertyValues());
  }

  private Typed syncReferences(
      final GlossaryTerm original, final GlossaryTerm updated, final Above above) {
    final List<DeclaredProperty> declared =
        GlossaryTermPropertyResolver.declaredProperties(
            updated, above.ancestors(), above.glossary());
    final Map<String, Map<String, String>> held =
        references.held(List.of(updated.getId())).getOrDefault(updated.getId(), Map.of());
    final Map<String, List<String>> stored =
        original.getPropertyValues() == null ? Map.of() : original.getPropertyValues();
    return references.validateAndDropDangling(updated, declared, stored, held);
  }

  // An entry that names no effective property is dropped when it is the stored one; a changed
  // entry naming none is rejected by the key check that follows.
  private void dropStaleEntries(
      final GlossaryTerm original,
      final GlossaryTerm updated,
      final GlossaryTermPropertyChange change,
      final Above above) {
    final Map<String, List<String>> values = updated.getPropertyValues();
    if (nullOrEmpty(values)) {
      return;
    }
    change.removed().forEach(removed -> values.remove(removed.getName()));
    final Set<String> effective =
        GlossaryTermPropertyResolver.declaredProperties(
                updated, above.ancestors(), above.glossary())
            .stream()
            .map(declared -> declared.property().getName())
            .collect(Collectors.toSet());
    final Set<String> changed =
        GlossaryTermPropertyRules.changedKeys(original.getPropertyValues(), values);
    new LinkedHashSet<>(values.keySet())
        .stream()
            .filter(key -> !changed.contains(key) && !effective.contains(key))
            .forEach(values::remove);
  }

  private void checkBelow(
      final GlossaryTerm original,
      final GlossaryTerm updated,
      final GlossaryTermPropertyChange change) {
    final List<GlossaryTermProperty> reaching = change.startingToReachBelow();
    final List<GlossaryTermProperty> reshaped = change.shapeChanged();
    final TermPropertyViolations broken = new TermPropertyViolations();
    reshaped.forEach(
        definition -> {
          GlossaryTermPropertyRules.collectBrokenValues(definition, List.of(updated), broken);
          collectBrokenReferenceTypes(definition, List.of(updated.getId()), broken, updated);
        });
    final TermPropertyViolations clashes = new TermPropertyViolations();
    scanBelowIfNeeded(original, reaching, reshaped, clashes, broken);
    clashes.throwConflictIfAny(
        "A term below '%s' already declares a property with the same name"
            .formatted(original.getFullyQualifiedName()));
    broken.throwConflictIfAny(
        "The change to the property would break values stored by these terms");
  }

  private void collectBrokenReferenceTypes(
      final GlossaryTermProperty definition,
      final List<UUID> termIds,
      final TermPropertyViolations broken,
      final GlossaryTerm term) {
    if (definition.getEntityTypes() == null) {
      return;
    }
    references
        .held(termIds)
        .getOrDefault(term.getId(), Map.of())
        .getOrDefault(definition.getName(), Map.of())
        .values()
        .stream()
        .filter(type -> !definition.getEntityTypes().contains(type))
        .findFirst()
        .ifPresent(type -> broken.add(term.getFullyQualifiedName()));
  }

  private void scanBelowIfNeeded(
      final GlossaryTerm original,
      final List<GlossaryTermProperty> reaching,
      final List<GlossaryTermProperty> reshaped,
      final TermPropertyViolations clashes,
      final TermPropertyViolations broken) {
    final List<GlossaryTermProperty> reshapedInherited =
        reshaped.stream().filter(GlossaryTermPropertyResolver::isInheritable).toList();
    if (reaching.isEmpty() && reshapedInherited.isEmpty()) {
      return;
    }
    scopes.scanBelow(
        original.getFullyQualifiedName(),
        page -> {
          GlossaryTermPropertyRules.collectNameClashes(reaching, page, clashes);
          reshapedInherited.forEach(
              definition ->
                  GlossaryTermPropertyRules.collectBrokenValues(definition, page, broken));
        });
    reshapedInherited.forEach(
        definition ->
            collectBrokenTypesBelow(definition, original.getFullyQualifiedName(), broken));
  }

  private void collectBrokenTypesBelow(
      final GlossaryTermProperty definition,
      final String fqn,
      final TermPropertyViolations broken) {
    GlossaryTermPropertyScopeChecks.collectTermsReferencingOutsideTypes(
        scopes.termDao(), definition, fqn, broken);
  }

  private Map<String, GlossaryTerm> declarersBelow(final GlossaryTerm root, final String rootFqn) {
    final Map<String, GlossaryTerm> declarers = new HashMap<>();
    if (hasInheritableDefinition(root)) {
      declarers.put(rootFqn, root);
    }
    scopes.scanBelow(
        rootFqn,
        page ->
            page.stream()
                .filter(GlossaryTermPropertyGuard::hasInheritableDefinition)
                .forEach(term -> declarers.put(term.getFullyQualifiedName(), term)));
    return declarers;
  }

  // The terms between a moved term and the moved root, root included, that declare an inheritable
  // property, nearest first.
  private static List<GlossaryTerm> subtreeAncestors(
      final GlossaryTerm term, final String rootFqn, final Map<String, GlossaryTerm> declarers) {
    final List<GlossaryTerm> found = new ArrayList<>();
    for (final String ancestorFqn : FullyQualifiedName.getAncestors(term.getFullyQualifiedName())) {
      if (declarers.containsKey(ancestorFqn)) {
        found.add(declarers.get(ancestorFqn));
      }
      if (ancestorFqn.equals(rootFqn)) {
        break;
      }
    }
    return found;
  }

  // A workflow acts on a term whose scope gained a required property after the term was written,
  // and failing it would strand an approval whose task is already resolved. Every other check
  // still applies to it.
  static void requireValuesUnlessWorkflow(final GlossaryTerm term, final Above above) {
    if (!EntityStatusWorkflows.isWorkflowChange(term)) {
      GlossaryTermPropertyRules.validateRequired(term, above.ancestors(), above.glossary());
    }
  }

  /**
   * A delete or restore that leaves the property content and placement as stored. A PUT can restore
   * a term and change its content in one write, and that write is checked like any other edit.
   */
  static boolean isExempt(final GlossaryTerm original, final GlossaryTerm updated) {
    return isDeletedStateChange(original, updated) && !changesPropertyContent(original, updated);
  }

  private static boolean isDeletedStateChange(
      final GlossaryTerm original, final GlossaryTerm updated) {
    return Boolean.TRUE.equals(original.getDeleted()) || Boolean.TRUE.equals(updated.getDeleted());
  }

  private static boolean changesPropertyContent(
      final GlossaryTerm original, final GlossaryTerm updated) {
    return placementChanged(original, updated)
        || !GlossaryTermPropertyChange.between(
                original.getPropertyDefinitions(), updated.getPropertyDefinitions())
            .isEmpty()
        || GlossaryTermPropertyPermissions.changesValues(
            original.getPropertyValues(), updated.getPropertyValues());
  }

  private boolean hasReferenceProperty(final GlossaryTerm term, final Above above) {
    return GlossaryTermPropertyResolver.declaredProperties(
            term, above.ancestors(), above.glossary())
        .stream()
        .anyMatch(
            declared ->
                declared.property().getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE);
  }

  private static Map<String, EntityReference> liveReferences(
      final Map<String, Map<String, String>> heldByProperty,
      final Map<String, EntityReference> resolved) {
    final Map<String, EntityReference> live = new HashMap<>();
    listOrEmpty(heldByProperty == null ? null : List.copyOf(heldByProperty.values()))
        .forEach(
            ids ->
                ids.keySet().stream()
                    .filter(resolved::containsKey)
                    .forEach(id -> live.put(id, resolved.get(id))));
    return live;
  }

  static boolean placementChanged(final GlossaryTerm original, final GlossaryTerm updated) {
    return !Objects.equals(idOf(original.getParent()), idOf(updated.getParent()))
        || !Objects.equals(idOf(original.getGlossary()), idOf(updated.getGlossary()));
  }

  private static Object idOf(final EntityReference reference) {
    return reference == null ? null : reference.getId();
  }

  private static boolean hasInheritableDefinition(final GlossaryTerm term) {
    return listOrEmpty(term.getPropertyDefinitions()).stream()
        .anyMatch(GlossaryTermPropertyResolver::isInheritable);
  }

  private static Set<String> keysOf(final GlossaryTerm term) {
    return nullOrEmpty(term.getPropertyValues()) ? Set.of() : term.getPropertyValues().keySet();
  }
}
