package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDataDAOs.GlossaryTermDAO;

/** Counts the terms a change to one property reaches, so the UI can confirm it first. */
public final class GlossaryTermPropertyImpacts {
  private final GlossaryTermDAO dao;

  public GlossaryTermPropertyImpacts(final CollectionDAO collectionDao) {
    this.dao = collectionDao.glossaryTermDAO();
  }

  /**
   * The impact on the terms below {@code scopeFqn} of the property {@code name}. A term property
   * that is declared and not inheritable reaches no other term, so its scope is empty; a name that
   * is not declared yet is previewed as an inheritable property would be.
   */
  public GlossaryTermPropertyImpact impact(
      final String scopeFqn, final String name, final List<GlossaryTermProperty> declared) {
    final boolean reachesBelow =
        listOrEmpty(declared).stream()
            .filter(definition -> definition.getName().equals(name))
            .allMatch(GlossaryTermPropertyResolver::isInheritable);
    return reachesBelow ? impactBelow(scopeFqn, name) : empty();
  }

  private GlossaryTermPropertyImpact impactBelow(final String fqn, final String name) {
    final String path = GlossaryTermDAO.propertyEntryPath(name);
    final int limit = TermPropertyViolations.SAMPLE_LIMIT;
    final int liveTerms = dao.countLiveTermsBelow(fqn);
    final int liveWithValue = dao.countLivePropertyEntries(fqn, path, name);
    return new GlossaryTermPropertyImpact()
        .withTermsWithValues(dao.countPropertyEntries(fqn, path, name))
        .withTermsWithValuesSample(references(dao.listPropertyEntries(fqn, path, name, limit)))
        .withTermsMissingValue(liveTerms - liveWithValue)
        .withTermsMissingValueSample(
            references(dao.listLiveTermsMissingProperty(fqn, path, name, limit)));
  }

  private static GlossaryTermPropertyImpact empty() {
    return new GlossaryTermPropertyImpact()
        .withTermsWithValues(0)
        .withTermsWithValuesSample(List.of())
        .withTermsMissingValue(0)
        .withTermsMissingValueSample(List.of());
  }

  private static List<EntityReference> references(final List<String> jsonRows) {
    return jsonRows.stream()
        .map(json -> JsonUtils.readValue(json, GlossaryTerm.class).getEntityReference())
        .toList();
  }
}
