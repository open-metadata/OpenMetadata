package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.glossary.GlossaryTermPropertyHistory.ShownValues;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * Shows a caller the property values of glossary terms without the reference values that name
 * entities it may not view: in the values a term holds, in its effective properties and in the
 * changes of values its change descriptions record. A stored version is shown the same way, and so
 * is a term a write answers with. An admin is shown everything
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 */
public final class GlossaryTermPropertyVisibility {
  private static final int MAX_REMEMBERED = 1000;
  private static final String VALUES_FIELD = GlossaryPropertyPatchOperations.VALUES_FIELD;

  private final GlossaryTermRepository repository;
  private final ViewPermissionFilter viewPermissionFilter;

  public GlossaryTermPropertyVisibility(
      final GlossaryTermRepository repository, final Authorizer authorizer) {
    this.repository = repository;
    this.viewPermissionFilter = new ViewPermissionFilter(authorizer);
  }

  /**
   * {@link #viewableCopy(SecurityContext, GlossaryTerm)} for a transport other than the glossary
   * term resource, which holds its own instance. A term that names no reference is shown whole to
   * every caller, so it is answered before the repository is looked up.
   */
  public static GlossaryTerm viewableCopy(
      final Authorizer authorizer, final SecurityContext securityContext, final GlossaryTerm term) {
    return namesReferences(term)
        ? new GlossaryTermPropertyVisibility(
                (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM),
                authorizer)
            .viewableCopy(securityContext, term)
        : term;
  }

  /**
   * Shows a stored change event of a term as a read shows the term; none for a caller shown
   * everything. An event records what its write stored, whoever made it, so each reader of the
   * event is filtered. One request applies it to every event it returns.
   */
  public static Optional<UnaryOperator<ChangeEvent>> eventRedaction(
      final Authorizer authorizer, final SecurityContext securityContext) {
    return new GlossaryTermPropertyVisibility(
            (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM), authorizer)
        .snapshotRedaction(securityContext)
        .map(redaction -> event -> GlossaryTermPropertyEvents.shown(event, redaction));
  }

  /** Removes, from the terms a read returns, what the caller is not shown. */
  public void retainViewable(
      final SecurityContext securityContext, final List<GlossaryTerm> terms) {
    if (!isAdmin(securityContext)) {
      new CallerView(securityContext).retain(terms);
    }
  }

  /**
   * The term as a write answers with it. The term the repository wrote is read again by what runs
   * after the write, so the caller gets a copy; the term itself when all of it is shown.
   */
  public GlossaryTerm viewableCopy(final SecurityContext securityContext, final GlossaryTerm term) {
    GlossaryTerm viewable = term;
    if (namesReferences(term) && !isAdmin(securityContext)) {
      final GlossaryTerm copy = JsonUtils.deepCopy(term, GlossaryTerm.class);
      new CallerView(securityContext).retain(List.of(copy));
      viewable = showsSame(copy, term) ? term : copy;
    }
    return viewable;
  }

  /**
   * Shows a stored version as a read shows the term; none for a caller shown everything. One
   * request applies it to every version it returns, so it keeps what it looked up for the first.
   */
  public Optional<UnaryOperator<GlossaryTerm>> snapshotRedaction(
      final SecurityContext securityContext) {
    Optional<UnaryOperator<GlossaryTerm>> redaction = Optional.empty();
    if (!isAdmin(securityContext)) {
      final CallerView view = new CallerView(securityContext);
      redaction = Optional.of(view::retained);
    }
    return redaction;
  }

  /**
   * A PUT names the values as the caller was shown them, so the stored ones the caller was not
   * shown are added back before the write is authorized and stored.
   */
  public void keepHidden(
      final SecurityContext securityContext, final GlossaryTerm sent, final UUID storedId) {
    if (sent.getPropertyValues() != null && !isAdmin(securityContext)) {
      final List<EntityReference> held = repository.getHeldReferences(storedId);
      final Set<UUID> hidden =
          held.isEmpty() ? Set.of() : viewPermissionFilter.hiddenIds(securityContext, held);
      if (!hidden.isEmpty()) {
        GlossaryTermPropertyViews.addBackHidden(
            sent,
            repository.get(null, storedId, repository.getFields(VALUES_FIELD), Include.ALL, false),
            hidden,
            repository.getSingleValuedPropertyNames(storedId));
      }
    }
  }

  private static boolean isAdmin(final SecurityContext securityContext) {
    return DefaultAuthorizer.getSubjectContext(securityContext).isAdmin();
  }

  private static boolean namesReferences(final GlossaryTerm term) {
    return term.getId() != null
        && (!GlossaryTermPropertyHistory.namedIds(term).isEmpty() || !effectiveIds(term).isEmpty());
  }

  // A term read for its effective properties alone carries its values only there.
  private static Set<UUID> effectiveIds(final GlossaryTerm term) {
    return listOrEmpty(term.getEffectiveProperties()).stream()
        .flatMap(effective -> listOrEmpty(effective.getValues()).stream())
        .map(GlossaryTermPropertyValues::referencedId)
        .flatMap(Optional::stream)
        .collect(Collectors.toSet());
  }

  private static boolean showsSame(final GlossaryTerm shown, final GlossaryTerm term) {
    return GlossaryTermPropertyHistory.namedValues(shown)
            .equals(GlossaryTermPropertyHistory.namedValues(term))
        && Objects.equals(shown.getEffectiveProperties(), term.getEffectiveProperties());
  }

  private static <K, V> Cache<K, V> remembered() {
    return Caffeine.newBuilder().maximumSize(MAX_REMEMBERED).build();
  }

  /** The references a term holds now, and those of them the caller may not view. */
  private record Held(Set<UUID> ids, Set<UUID> hidden) {
    static final Held NONE = new Held(Set.of(), Set.of());
  }

  /** An id a term no longer holds, with the entity types the property it sits under may name. */
  private record Candidate(UUID id, Set<String> types) {
    Stream<EntityReference> references() {
      return types.stream().map(type -> new EntityReference().withId(id).withType(type));
    }
  }

  /**
   * One term or stored version, with what decides which of its values are shown: the references
   * the term holds now, and, for the ids it names but no longer holds, the properties their keys
   * are declared as.
   */
  private record Scope(
      GlossaryTerm term,
      Held held,
      Map<String, Set<String>> referenceTypes,
      Set<String> otherKeys) {

    List<Candidate> candidates() {
      final List<Candidate> candidates = new ArrayList<>();
      GlossaryTermPropertyHistory.namedValues(term)
          .forEach(
              (key, values) -> {
                if (referenceTypes.containsKey(key)) {
                  unheld(values).forEach(id -> candidates.add(candidate(key, id)));
                }
              });
      return candidates;
    }

    private Candidate candidate(final String key, final UUID id) {
      return new Candidate(id, referenceTypes.get(key));
    }

    Stream<UUID> unheld(final Collection<String> values) {
      return values.stream()
          .map(GlossaryTermPropertyValues::referencedId)
          .flatMap(Optional::stream)
          .filter(id -> !held.ids().contains(id));
    }

    void retain(final Set<UUID> confirmed) {
      GlossaryTermPropertyViews.removeHidden(term, held.hidden());
      GlossaryTermPropertyHistory.retainShown(
          term,
          new ShownValues(
              held.ids(), held.hidden(), referenceTypes.keySet(), otherKeys, confirmed));
    }
  }

  /** What one caller is shown, with what a request looked up kept for the next term it shows. */
  private final class CallerView {
    private final SecurityContext securityContext;
    private final Cache<UUID, Held> heldByTerm = remembered();
    private final Cache<UUID, List<GlossaryTermProperty>> declaredByTerm = remembered();
    private final Cache<Candidate, Boolean> viewable = remembered();

    private CallerView(final SecurityContext securityContext) {
      this.securityContext = securityContext;
    }

    GlossaryTerm retained(final GlossaryTerm term) {
      retain(List.of(term));
      return term;
    }

    void retain(final List<GlossaryTerm> terms) {
      final List<GlossaryTerm> naming =
          terms.stream().filter(GlossaryTermPropertyVisibility::namesReferences).toList();
      if (!naming.isEmpty()) {
        final List<Scope> scopes = scopesOf(naming);
        final Set<UUID> confirmed = confirmedAmong(scopes);
        scopes.forEach(scope -> scope.retain(confirmed));
      }
    }

    private List<Scope> scopesOf(final List<GlossaryTerm> terms) {
      final Map<UUID, Held> held = heldByTerm.getAll(idsOf(terms), this::loadHeld);
      final List<Scope> holding =
          terms.stream().map(term -> holding(term, held.get(term.getId()))).toList();
      final Map<UUID, List<GlossaryTermProperty>> declared =
          declaredByTerm.getAll(idsOf(namingUnheld(holding)), this::loadDeclared);
      return holding.stream()
          .map(scope -> withKeys(scope, declared.get(scope.term().getId())))
          .toList();
    }

    private static Scope holding(final GlossaryTerm term, final Held held) {
      return new Scope(term, held == null ? Held.NONE : held, Map.of(), Set.of());
    }

    private static List<GlossaryTerm> namingUnheld(final List<Scope> scopes) {
      return scopes.stream()
          .filter(
              scope ->
                  GlossaryTermPropertyHistory.namedValues(scope.term()).values().stream()
                      .anyMatch(values -> scope.unheld(values).findAny().isPresent()))
          .map(Scope::term)
          .toList();
    }

    // The definitions a stored version carries are those its values were written under, so they
    // are read beside the ones in effect now.
    private static Scope withKeys(final Scope scope, final List<GlossaryTermProperty> declaredNow) {
      Scope keyed = scope;
      if (declaredNow != null) {
        final List<GlossaryTermProperty> definitions =
            new ArrayList<>(listOrEmpty(scope.term().getPropertyDefinitions()));
        definitions.addAll(declaredNow);
        final Map<String, Set<String>> referenceTypes = referenceTypesOf(definitions);
        keyed =
            new Scope(
                scope.term(),
                scope.held(),
                referenceTypes,
                otherKeysOf(definitions, referenceTypes.keySet()));
      }
      return keyed;
    }

    private Map<UUID, Held> loadHeld(final Set<? extends UUID> termIds) {
      final Map<UUID, List<EntityReference>> references =
          repository.getHeldReferences(List.copyOf(termIds));
      final List<EntityReference> all = references.values().stream().flatMap(List::stream).toList();
      final Set<UUID> hidden =
          all.isEmpty() ? Set.of() : viewPermissionFilter.hiddenIds(securityContext, all);
      final Map<UUID, Held> loaded = new HashMap<>();
      for (final UUID termId : termIds) {
        final Set<UUID> ids =
            references.getOrDefault(termId, List.of()).stream()
                .map(EntityReference::getId)
                .collect(Collectors.toSet());
        loaded.put(
            termId,
            new Held(ids, ids.stream().filter(hidden::contains).collect(Collectors.toSet())));
      }
      return loaded;
    }

    // A term that was deleted since has no properties in effect; its own definitions still count.
    private Map<UUID, List<GlossaryTermProperty>> loadDeclared(final Set<? extends UUID> termIds) {
      final Map<UUID, List<GlossaryTermProperty>> loaded =
          new HashMap<>(repository.getEffectiveDefinitions(List.copyOf(termIds)));
      termIds.forEach(termId -> loaded.putIfAbsent(termId, List.of()));
      return loaded;
    }

    private Set<UUID> confirmedAmong(final List<Scope> scopes) {
      final Set<Candidate> candidates =
          scopes.stream().flatMap(scope -> scope.candidates().stream()).collect(Collectors.toSet());
      return viewable.getAll(candidates, this::decide).entrySet().stream()
          .filter(Map.Entry::getValue)
          .map(decided -> decided.getKey().id())
          .collect(Collectors.toSet());
    }

    /**
     * Whether the caller may view the entity each id names. The id is no longer indexed with its
     * type, so it is confirmed when no entity of a type its property may name can be hidden from
     * the caller, or when it is an entity of one of those types the caller may view.
     */
    private Map<Candidate, Boolean> decide(final Set<? extends Candidate> candidates) {
      final List<EntityReference> references =
          candidates.stream().flatMap(Candidate::references).toList();
      final Set<UUID> unsure =
          references.isEmpty()
              ? Set.of()
              : viewPermissionFilter.hiddenIds(securityContext, references);
      final Set<UUID> viewed =
          unsure.isEmpty()
              ? Set.of()
              : viewPermissionFilter.viewableIds(
                  securityContext,
                  references.stream().filter(ref -> unsure.contains(ref.getId())).toList());
      final Map<Candidate, Boolean> decided = new HashMap<>();
      candidates.forEach(
          candidate ->
              decided.put(
                  candidate,
                  !candidate.types().isEmpty()
                      && (!unsure.contains(candidate.id()) || viewed.contains(candidate.id()))));
      return decided;
    }
  }

  private static Set<UUID> idsOf(final List<GlossaryTerm> terms) {
    return terms.stream().map(GlossaryTerm::getId).collect(Collectors.toSet());
  }

  /** The entity types a key may name: those of every definition that declares it a reference. */
  private static Map<String, Set<String>> referenceTypesOf(
      final List<GlossaryTermProperty> definitions) {
    final Map<String, Set<String>> types = new LinkedHashMap<>();
    definitions.stream()
        .filter(property -> property.getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
        .forEach(
            property ->
                types
                    .computeIfAbsent(property.getName(), ignored -> new HashSet<>())
                    .addAll(listOrEmpty(typesOf(property))));
    types.replaceAll((name, named) -> Set.copyOf(named));
    return types;
  }

  private static List<String> typesOf(final GlossaryTermProperty property) {
    return property.getEntityTypes() == null ? null : List.copyOf(property.getEntityTypes());
  }

  private static Set<String> otherKeysOf(
      final List<GlossaryTermProperty> definitions, final Set<String> referenceKeys) {
    return definitions.stream()
        .map(GlossaryTermProperty::getName)
        .filter(name -> !referenceKeys.contains(name))
        .collect(Collectors.toSet());
  }
}
