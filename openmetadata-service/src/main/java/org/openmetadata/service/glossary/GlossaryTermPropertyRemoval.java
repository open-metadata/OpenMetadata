package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.EntityUtil;

/**
 * A term as it is stored once the entries of properties it no longer has leave it: one version on,
 * with a change that lists each value it lost the way an edit of the term records a removed value.
 * The term did not ask for the change, so it is not checked as an edit of the term is.
 */
public final class GlossaryTermPropertyRemoval {
  private GlossaryTermPropertyRemoval() {}

  /** Who left the entries without a property, and when. */
  public record Writer(String name, long at) {
    /** Whether {@code row} is as this writer stored it. A later write stamps its name or time. */
    public boolean wrote(final GlossaryTerm row) {
      return name.equals(row.getUpdatedBy()) && Long.valueOf(at).equals(row.getUpdatedAt());
    }
  }

  /** The next version of {@code term} without its entries for {@code names}, if it has any. */
  public static Optional<GlossaryTerm> without(
      final GlossaryTerm term, final Collection<String> names, final Writer writer) {
    final GlossaryTerm next = JsonUtils.deepCopy(term, GlossaryTerm.class);
    final ChangeDescription change = changeAfter(next);
    final Map<String, List<String>> values = valuesOf(next);
    for (final String name : new TreeSet<>(names)) {
      final List<String> lost = values.remove(name);
      if (lost != null) {
        EntityUtil.fieldDeleted(change, changeName(name), JsonUtils.pojoToJson(lost));
      }
    }
    Optional<GlossaryTerm> stripped = Optional.empty();
    if (!change.getFieldsDeleted().isEmpty()) {
      next.setPropertyValues(values.isEmpty() ? null : values);
      stripped = Optional.of(written(next, change, writer));
    }
    return stripped;
  }

  /**
   * Whether {@code change} only takes away values of properties the term no longer has, as a
   * removal writes it. The definition change that caused it is the change a workflow reviews.
   */
  public static boolean removesOnlyUndeclared(
      final ChangeDescription change, final Set<String> declaredNames) {
    final List<FieldChange> deleted =
        change == null ? List.of() : listOrEmpty(change.getFieldsDeleted());
    return change != null
        && listOrEmpty(change.getFieldsAdded()).isEmpty()
        && listOrEmpty(change.getFieldsUpdated()).isEmpty()
        && !deleted.isEmpty()
        && deleted.stream().allMatch(field -> isUndeclaredValue(field.getName(), declaredNames));
  }

  private static boolean isUndeclaredValue(final String field, final Set<String> declaredNames) {
    final String prefix = GlossaryPropertyPatchOperations.VALUES_FIELD + Entity.SEPARATOR;
    return field.startsWith(prefix) && !declaredNames.contains(field.substring(prefix.length()));
  }

  private static GlossaryTerm written(
      final GlossaryTerm next, final ChangeDescription change, final Writer writer) {
    next.setVersion(EntityUtil.nextVersion(next.getVersion()));
    next.setChangeDescription(change);
    next.setIncrementalChangeDescription(JsonUtils.deepCopy(change, ChangeDescription.class));
    EntityUtil.recordWriter(next, writer.name());
    next.setUpdatedAt(writer.at());
    return next;
  }

  // The summary of who last wrote which field carries over: a removed value is in none of them.
  private static ChangeDescription changeAfter(final GlossaryTerm stored) {
    final ChangeDescription change =
        new ChangeDescription().withPreviousVersion(stored.getVersion());
    if (stored.getChangeDescription() != null) {
      change.setChangeSummary(stored.getChangeDescription().getChangeSummary());
    }
    return change;
  }

  private static Map<String, List<String>> valuesOf(final GlossaryTerm term) {
    return term.getPropertyValues() == null
        ? new LinkedHashMap<>()
        : new LinkedHashMap<>(term.getPropertyValues());
  }

  private static String changeName(final String propertyName) {
    return GlossaryPropertyPatchOperations.VALUES_FIELD + Entity.SEPARATOR + propertyName;
  }
}
