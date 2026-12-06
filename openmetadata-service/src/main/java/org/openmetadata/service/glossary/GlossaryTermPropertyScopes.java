package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CustomPropertyReferences;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityDataDAOs.GlossaryDAO;
import org.openmetadata.service.jdbi3.EntityDataDAOs.GlossaryTermDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.FullyQualifiedName;

/** Loads the glossary and the terms above or below a term, which is where its properties come from. */
final class GlossaryTermPropertyScopes {
  static final int SUBTREE_PAGE_SIZE = 1000;
  private final GlossaryTermDAO terms;
  private final GlossaryDAO glossaries;

  GlossaryTermPropertyScopes(final CollectionDAO dao) {
    this.terms = dao.glossaryTermDAO();
    this.glossaries = dao.glossaryDAO();
  }

  GlossaryTermDAO termDao() {
    return terms;
  }

  /** What sits above a term: its ancestor terms, nearest first, and its glossary. */
  record Above(List<GlossaryTerm> ancestors, Glossary glossary) {}

  Above above(final String termFqn) {
    final List<String> fqns = FullyQualifiedName.getAncestors(termFqn);
    return new Above(loadTerms(fqns), glossaryAt(fqns.isEmpty() ? null : fqns.getLast()));
  }

  /** The scope a term gets under {@code parent}, or at the root of {@code glossary}. */
  Above above(final EntityReference parent, final EntityReference glossary) {
    final Glossary loaded = glossary == null ? null : glossaryById(glossary);
    if (parent == null || !Entity.GLOSSARY_TERM.equals(parent.getType())) {
      return new Above(List.of(), loaded);
    }
    final String parentFqn = fqnOf(parent);
    final List<String> fqns = new ArrayList<>();
    fqns.add(parentFqn);
    fqns.addAll(FullyQualifiedName.getAncestors(parentFqn));
    final List<GlossaryTerm> chain = loadTerms(fqns);
    return new Above(chain, loaded != null ? loaded : glossaryAt(fqns.getLast()));
  }

  /** Terms and glossaries above many terms, in one query each. */
  Map<String, Above> aboveMany(final Collection<GlossaryTerm> page) {
    final List<String> termFqns = new ArrayList<>();
    final List<String> glossaryFqns = new ArrayList<>();
    for (final GlossaryTerm term : page) {
      final List<String> ancestors = FullyQualifiedName.getAncestors(term.getFullyQualifiedName());
      termFqns.addAll(ancestors);
      glossaryFqns.add(ancestors.isEmpty() ? null : ancestors.getLast());
    }
    final Map<String, GlossaryTerm> byFqn = termsByFqn(termFqns);
    final Map<String, Glossary> glossaryByFqn =
        glossaries
            .findEntityByNames(glossaryFqns.stream().filter(Objects::nonNull).toList(), Include.ALL)
            .stream()
            .collect(Collectors.toMap(Glossary::getFullyQualifiedName, g -> g, (a, b) -> a));
    final Map<String, Above> result = new LinkedHashMap<>();
    for (final GlossaryTerm term : page) {
      final List<String> ancestors = FullyQualifiedName.getAncestors(term.getFullyQualifiedName());
      final List<GlossaryTerm> chain =
          ancestors.stream().map(byFqn::get).filter(Objects::nonNull).toList();
      final String glossaryFqn = ancestors.isEmpty() ? null : ancestors.getLast();
      result.put(term.getFullyQualifiedName(), new Above(chain, glossaryByFqn.get(glossaryFqn)));
    }
    return result;
  }

  Glossary glossaryAt(final String glossaryFqn) {
    return glossaryFqn == null ? null : glossaries.findEntityByName(glossaryFqn, Include.ALL);
  }

  private Glossary glossaryById(final EntityReference reference) {
    return reference.getId() != null
        ? glossaries.findEntityById(reference.getId(), Include.ALL)
        : glossaryAt(reference.getFullyQualifiedName());
  }

  String fqnOf(final EntityReference term) {
    return nullOrEmpty(term.getFullyQualifiedName())
        ? terms.findEntityById(term.getId(), Include.ALL).getFullyQualifiedName()
        : term.getFullyQualifiedName();
  }

  List<GlossaryTerm> loadTerms(final List<String> fqnsNearestFirst) {
    final Map<String, GlossaryTerm> byFqn = termsByFqn(fqnsNearestFirst);
    return fqnsNearestFirst.stream().map(byFqn::get).filter(Objects::nonNull).toList();
  }

  Map<String, GlossaryTerm> termsByFqn(final Collection<String> fqns) {
    return terms.findEntityByNames(new ArrayList<>(fqns), Include.ALL).stream()
        .collect(
            Collectors.toMap(
                GlossaryTerm::getFullyQualifiedName,
                term -> term,
                (first, second) -> first,
                LinkedHashMap::new));
  }

  /** Pages through every term below {@code fqn}, soft-deleted ones included. */
  void scanBelow(final String fqn, final Consumer<List<GlossaryTerm>> pageConsumer) {
    String afterId = "";
    boolean more = true;
    while (more) {
      final List<GlossaryTerm> page =
          terms.listSubtreeAfter(fqn, afterId, SUBTREE_PAGE_SIZE).stream()
              .map(json -> JsonUtils.readValue(json, GlossaryTerm.class))
              .toList();
      if (!page.isEmpty()) {
        pageConsumer.accept(page);
        afterId = page.getLast().getId().toString();
      }
      more = page.size() == SUBTREE_PAGE_SIZE;
    }
  }

  /**
   * Removes the entries and reference rows of {@code names} from every term below {@code fqn},
   * soft-deleted ones included, without a new version of any of them.
   */
  void removeEntriesBelow(final String fqn, final List<String> names) {
    final List<EntityDAO.EntityIdFqnPair> affected =
        EntityRepository.invalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, fqn);
    names.forEach(
        name -> {
          terms.removePropertyEntries(fqn, GlossaryTermDAO.propertyEntryPath(name), name);
          terms.deletePropertyReferences(
              fqn, name, CustomPropertyReferences.GLOSSARY_TERM_PROPERTY_KEY);
        });
    EntityRepository.finishInvalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, affected);
  }
}
