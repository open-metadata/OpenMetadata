package org.openmetadata.service.glossary;

import java.util.List;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.service.jdbi3.CollectionDAO;

/** Runs the write rules for the definitions a glossary declares for every term in it. */
public final class GlossaryPropertyGuard {
  private final GlossaryTermPropertyScopes scopes;

  public GlossaryPropertyGuard(final CollectionDAO dao) {
    this.scopes = new GlossaryTermPropertyScopes(dao);
  }

  /** Rule 1 for a glossary being written. */
  public void checkOnPrepare(final Glossary glossary) {
    GlossaryTermPropertyRules.validateDefinitions(
        glossary.getPropertyDefinitions(), true, GlossaryTermPropertyGuard::isReferenceableType);
    GlossaryTermPropertyRules.validateStoredSize(glossary.getPropertyDefinitions(), null);
  }

  /** Rules 1, 2 and 5 across every term of the glossary. */
  public void checkEdit(final Glossary original, final Glossary updated) {
    checkOnPrepare(updated);
    GlossaryTermPropertyRules.validateDatatypesUnchanged(
        original.getPropertyDefinitions(), updated.getPropertyDefinitions());
    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(
            original.getPropertyDefinitions(), updated.getPropertyDefinitions());
    if (change.added().isEmpty() && change.shapeChanged().isEmpty()) {
      return;
    }
    final TermPropertyViolations clashes = new TermPropertyViolations();
    final TermPropertyViolations broken = new TermPropertyViolations();
    scopes.scanBelow(
        original.getFullyQualifiedName(),
        page -> {
          GlossaryTermPropertyRules.collectNameClashes(change.added(), page, clashes);
          change
              .shapeChanged()
              .forEach(
                  definition ->
                      GlossaryTermPropertyRules.collectBrokenValues(definition, page, broken));
        });
    change
        .shapeChanged()
        .forEach(
            definition ->
                GlossaryTermPropertyScopeChecks.collectTermsReferencingOutsideTypes(
                    scopes.termDao(), definition, original.getFullyQualifiedName(), broken));
    clashes.throwConflictIfAny(
        "A term in '%s' already declares a property with the same name"
            .formatted(original.getFullyQualifiedName()));
    broken.throwConflictIfAny(
        "The change to the property would break values stored by these terms");
  }

  /** Rules 6 and 7: removes the entries of deleted and newly declared properties from every term. */
  public void purgeEntries(final Glossary original, final Glossary updated) {
    final GlossaryTermPropertyChange change =
        GlossaryTermPropertyChange.between(
            original.getPropertyDefinitions(), updated.getPropertyDefinitions());
    final List<String> names =
        Stream.concat(change.removed().stream(), change.added().stream())
            .map(GlossaryTermProperty::getName)
            .distinct()
            .toList();
    if (!names.isEmpty()) {
      scopes.removeEntriesBelow(original.getFullyQualifiedName(), names);
    }
  }
}
