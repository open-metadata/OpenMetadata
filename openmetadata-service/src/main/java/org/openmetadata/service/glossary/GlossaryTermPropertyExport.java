package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * The {@code properties} cell of each term in a CSV export: the term's own values, with each
 * reference written as {@code type:fqn}. A reference whose entity is gone, or that the exporting
 * user may not view, is left out; an admin may view every one.
 */
public final class GlossaryTermPropertyExport {
  private final GlossaryTermPropertyReferences references;
  private final ViewPermissionFilter viewFilter;

  public GlossaryTermPropertyExport(
      final GlossaryTermPropertyReferences references, final ViewPermissionFilter viewFilter) {
    this.references = references;
    this.viewFilter = viewFilter;
  }

  /** The cell of each term that has a value to write, by term id. */
  public Map<UUID, String> cells(
      final List<GlossaryTerm> terms,
      final Map<UUID, Set<String>> referenceProperties,
      final String user) {
    final List<GlossaryTerm> withValues =
        terms.stream().filter(term -> !nullOrEmpty(term.getPropertyValues())).toList();
    final Map<String, EntityReference> shown = shownReferences(withValues, user);
    final Map<UUID, String> cells = new HashMap<>();
    for (final GlossaryTerm term : withValues) {
      final String cell =
          GlossaryTermPropertyCsv.format(
              textsOf(term, referenceProperties.getOrDefault(term.getId(), Set.of()), shown));
      if (!cell.isEmpty()) {
        cells.put(term.getId(), cell);
      }
    }
    return cells;
  }

  private Map<String, EntityReference> shownReferences(
      final List<GlossaryTerm> terms, final String user) {
    final Map<String, EntityReference> resolved =
        references.resolve(references.held(terms.stream().map(GlossaryTerm::getId).toList()));
    final boolean admin = SubjectContext.getSubjectContext(user).isAdmin();
    final Set<UUID> viewable =
        admin
            ? Set.of()
            : viewFilter.viewableIds(
                user, MetadataOperation.VIEW_BASIC, new ArrayList<>(resolved.values()));
    final Map<String, EntityReference> shown = new HashMap<>();
    resolved.forEach(
        (id, reference) -> {
          if (admin || viewable.contains(reference.getId())) {
            shown.put(id, reference);
          }
        });
    return shown;
  }

  private static Map<String, List<String>> textsOf(
      final GlossaryTerm term,
      final Set<String> referenceProperties,
      final Map<String, EntityReference> shown) {
    final Map<String, List<String>> texts = new LinkedHashMap<>();
    term.getPropertyValues()
        .forEach(
            (name, values) ->
                texts.put(
                    name,
                    referenceProperties.contains(name)
                        ? values.stream()
                            .filter(shown::containsKey)
                            .map(id -> textOf(shown.get(id)))
                            .toList()
                        : values));
    return texts;
  }

  private static String textOf(final EntityReference reference) {
    return reference.getType() + ":" + reference.getFullyQualifiedName();
  }
}
