package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.service.jdbi3.EntityDAO;

/**
 * The lock a write takes on the glossaries whose property scope it reads or changes
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 *
 * <p>The properties in effect on a term come from its glossary and from the terms above it, so the
 * row of the glossary stands for the scope of every term in it. A write that changes that scope,
 * by changing property definitions or by moving a term, holds the row exclusively. A write that
 * only reads the scope, to check the values of one term, shares it. So no check of a term's values
 * runs beside a change of the definitions it checks them against, and the write that removes a
 * property finds every entry written before it.
 *
 * <p>The lock is decided before the transaction opens and taken as its first statement. On MySQL
 * a read made before the lock would fix a snapshot that hides what committed while the write
 * waited for it.
 */
public record GlossaryPropertyScopeLock(List<UUID> glossaryIds, boolean exclusive) {
  private static final GlossaryPropertyScopeLock NONE =
      new GlossaryPropertyScopeLock(List.of(), false);

  /** A write of a glossary changes the scope when it changes the definitions, and reads none. */
  public static GlossaryPropertyScopeLock ofGlossaryWrite(
      final Glossary original, final List<GlossaryTermProperty> definitionsWritten) {
    return sameDefinitions(original.getPropertyDefinitions(), definitionsWritten)
        ? NONE
        : new GlossaryPropertyScopeLock(List.of(original.getId()), true);
  }

  /**
   * A write of a term reads the scope to check the term's values. It changes the scope when it
   * changes the term's own definitions, or moves the term to another parent or glossary.
   */
  public static GlossaryPropertyScopeLock ofTermWrite(
      final GlossaryTerm original,
      final GlossaryTerm updated,
      final List<GlossaryTermProperty> definitionsWritten) {
    final boolean changesScope =
        !sameDefinitions(original.getPropertyDefinitions(), definitionsWritten)
            || GlossaryTermPropertyGuard.placementChanged(original, updated);
    return new GlossaryPropertyScopeLock(glossaryIdsOf(original, updated), changesScope);
  }

  /** A new term reads the scope it is created under; no term is below it to take its definitions. */
  public static GlossaryPropertyScopeLock ofNewTerm(final GlossaryTerm created) {
    return new GlossaryPropertyScopeLock(glossaryIdsOf(created), false);
  }

  /** Takes the lock in the caller's transaction, which holds it until it ends. */
  public void take(final EntityDAO<Glossary> glossaries) {
    if (!glossaryIds.isEmpty()) {
      final List<String> ids = glossaryIds.stream().map(UUID::toString).toList();
      if (exclusive) {
        glossaries.lockIdsForUpdate(glossaries.getTableName(), ids);
      } else {
        glossaries.lockExistingIds(glossaries.getTableName(), ids);
      }
    }
  }

  private static boolean sameDefinitions(
      final List<GlossaryTermProperty> stored, final List<GlossaryTermProperty> written) {
    return listOrEmpty(stored).equals(listOrEmpty(written));
  }

  // Two glossaries only for a move, which locks exclusively, in the order of their ids.
  private static List<UUID> glossaryIdsOf(final GlossaryTerm... terms) {
    return Stream.of(terms)
        .map(GlossaryTerm::getGlossary)
        .filter(Objects::nonNull)
        .map(EntityReference::getId)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }
}
