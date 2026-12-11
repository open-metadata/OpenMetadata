package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CustomPropertyReferences;
import org.openmetadata.service.jdbi3.EntityDataDAOs.GlossaryTermDAO;

/** Scope checks that read the reference index and are the same for a glossary and a term. */
final class GlossaryTermPropertyScopeChecks {
  private GlossaryTermPropertyScopeChecks() {}

  /** Rule 5: terms below {@code fqn} that reference an entity of a type the property drops. */
  static void collectTermsReferencingOutsideTypes(
      final GlossaryTermDAO dao,
      final GlossaryTermProperty definition,
      final String fqn,
      final TermPropertyViolations broken) {
    if (nullOrEmpty(definition.getEntityTypes())) {
      return;
    }
    final List<GlossaryTerm> terms =
        dao
            .listTermsReferencingOutsideTypes(
                fqn,
                definition.getName(),
                CustomPropertyReferences.GLOSSARY_TERM_PROPERTY_KEY,
                List.copyOf(definition.getEntityTypes()),
                TermPropertyViolations.SAMPLE_LIMIT)
            .stream()
            .map(json -> JsonUtils.readValue(json, GlossaryTerm.class))
            .toList();
    terms.forEach(term -> broken.add(term.getFullyQualifiedName()));
  }
}
