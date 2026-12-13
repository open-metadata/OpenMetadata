/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.ontology;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.ConceptAssetCount;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;

/**
 * The version of an ontology that a statement reads: its active release, or its working draft. The
 * class, its properties, the display name flag and the relations come from that version. Table
 * bindings sit outside versions (ADR:2026-11-22-record-statements-start-from-the-identity-table).
 *
 * <p>A release keeps the id of the working row it was captured from, and it answers as it was
 * released: a definition is found among the members of the release by id, and a later delete of
 * its working row changes nothing. The caller's right to a released definition is checked on the
 * definition itself, with the policy inputs the catalog holds now for its id. The working draft
 * is read through the working rows, which must be live.
 */
sealed interface OntologyVersion {
  /** One statement reads at most this many of the shapes of a draft that name one class. */
  int MOST_SHAPES_NAMING_A_CLASS = 1000;

  /** The shape members of a release are read this many at a time. */
  int SHAPE_MEMBERS_READ = 1000;

  /** The definition a statement looks for, and what to do when it belongs to another ontology. */
  record Wanted(
      String entityType,
      MemberKind kind,
      String noun,
      UUID ontologyId,
      Function<OntologyDefinition, RuntimeException> otherOntology) {}

  /** What a plan says about the version it read. */
  OntologyStatementVersionRead read();

  /**
   * The definition as this version declares it, after the caller's right to view it is checked. A
   * definition of another ontology is refused with {@code otherOntology}, and one that the version
   * lacks is a 404 that names its IRI.
   */
  OntologyDefinition declared(OntologyBindingAccess catalog, Access access, Wanted wanted, UUID id);

  /** The properties among {@code ids} that this version declares and the caller may view. */
  Map<UUID, OntologyProperty> viewableProperties(
      OntologyBindingAccess catalog, Access access, Collection<UUID> ids);

  /**
   * The ids of the definitions among {@code read} that the caller may view. They are definitions
   * of one type, read from this version whoever asks, and they are authorized as they were read,
   * with no second read. A row that changed between a second read and the first would be compiled
   * from one and authorized from the other. The rows of a release are the definitions as released,
   * so one whose working row is deleted since is still found. The rows of the working draft are
   * the live working rows. The caller's right is the policy input that the catalog holds now for
   * the id: owners, domains and reviewers, loaded onto the rows.
   */
  default Set<UUID> viewable(
      final OntologyBindingAccess catalog,
      final Access access,
      final String entityType,
      final List<? extends OntologyDefinition> read) {
    return read.isEmpty()
        ? Set.of()
        : Set.copyOf(catalog.viewable(access, entityType, read).keySet());
  }

  /**
   * The id of the one class this version declares with one of {@code iris}, empty when it has
   * none.
   */
  Optional<UUID> classNamed(OntologyConceptBindingStore store, UUID ontologyId, List<URI> iris);

  /** The shapes this version holds whose target is the class {@code iri}, in any order. */
  List<OntologyShape> shapesTargeting(OntologyConceptBindingStore store, UUID ontologyId, URI iri);

  /** The properties this version declares with one of {@code iris}. */
  List<OntologyProperty> propertiesNamed(
      OntologyConceptBindingStore store, UUID ontologyId, Collection<URI> iris);

  /** The classes this version declares with one of {@code iris}. */
  List<OntologyConcept> classesNamed(
      OntologyConceptBindingStore store, UUID ontologyId, Collection<URI> iris);

  /**
   * The IRIs among the keys of {@code candidatesByIri} for which this version declares one of the
   * classes in the entry as a subclass of the class with that IRI, however many named subclass
   * steps apart. All the entries are answered together, so the statements do not grow with them.
   */
  Set<URI> withSubclassAmong(
      OntologyConceptBindingStore store,
      UUID ontologyId,
      Map<URI, ? extends Collection<UUID>> candidatesByIri);

  /**
   * The ids of the classes of this version that may bind tables: for a release, every class it
   * holds, and for the working draft, the live classes that bind any asset.
   */
  Set<UUID> boundClassIds(OntologyConceptBindingStore store, UUID ontologyId);

  /** Whether {@link #boundClassIds} always answers the same: true for a release, false for the draft. */
  boolean fixedClassSet();

  /** The classes among {@code ids} that this version declares, as it declares them. */
  List<OntologyConcept> classes(
      OntologyConceptBindingStore store, UUID ontologyId, Collection<UUID> ids);

  /** The properties among {@code ids} that this version declares, as it declares them. */
  List<OntologyProperty> properties(
      OntologyConceptBindingStore store, UUID ontologyId, Collection<UUID> ids);

  /**
   * The named parents, by IRI, of the classes that a walk up from {@code iris} reaches in this
   * version.
   */
  Map<String, Set<String>> namedParents(
      OntologyConceptBindingStore store, UUID ontologyId, Collection<String> iris);

  /** The active release of {@code ontology}, or a 404 that says it has none. */
  static OntologyVersion release(final CollectionDAO dao, final EntityReference ontology) {
    final OntologyState state = dao.ontologyStateDAO().get(ontology.getId());
    if (state == null || state.getActiveReleaseId() == null) {
      throw EntityNotFoundException.byMessage(
          String.format("Ontology %s has no active release", ontology.getFullyQualifiedName()));
    }
    return new Release(
        dao,
        dao.ontologyReleaseDAO().findEntityById(state.getActiveReleaseId()),
        ontology.getFullyQualifiedName());
  }

  /** The working draft of {@code ontology}. The caller has checked the right to read it. */
  static OntologyVersion draft(final CollectionDAO dao, final EntityReference ontology) {
    final OntologyState state = dao.ontologyStateDAO().get(ontology.getId());
    return new Draft(state == null ? 0L : state.getWorkingRevision());
  }

  /** The working draft, whose definitions are the working rows themselves. */
  record Draft(long workingRevision) implements OntologyVersion {
    @Override
    public boolean fixedClassSet() {
      return false;
    }

    @Override
    public OntologyStatementVersionRead read() {
      return new OntologyStatementVersionRead()
          .withKind(OntologyStatementVersion.DRAFT)
          .withWorkingRevision(workingRevision);
    }

    @Override
    public OntologyDefinition declared(
        final OntologyBindingAccess catalog,
        final Access access,
        final Wanted wanted,
        final UUID id) {
      final var working =
          (OntologyDefinition)
              catalog.authorized(access, wanted.entityType(), id, MetadataOperation.VIEW_BASIC);
      if (!wanted.ontologyId().equals(working.getOntology().getId())) {
        throw wanted.otherOntology().apply(working);
      }
      return working;
    }

    @Override
    public Map<UUID, OntologyProperty> viewableProperties(
        final OntologyBindingAccess catalog, final Access access, final Collection<UUID> ids) {
      return catalog.viewable(access, Entity.ONTOLOGY_PROPERTY, ids).values().stream()
          .map(OntologyProperty.class::cast)
          .collect(Collectors.toMap(OntologyProperty::getId, Function.identity()));
    }

    @Override
    public Optional<UUID> classNamed(
        final OntologyConceptBindingStore store, final UUID ontologyId, final List<URI> iris) {
      return store.liveConcepts(ontologyId, iris).stream().findFirst().map(OntologyConcept::getId);
    }

    /**
     * One statement reads the live shapes that name the class, as a target or in a constraint. A
     * class that more shapes name than one statement reads gets no answer, because a shape left
     * out would be a constraint left unchecked.
     */
    @Override
    public List<OntologyShape> shapesTargeting(
        final OntologyConceptBindingStore store, final UUID ontologyId, final URI iri) {
      final List<OntologyShape> naming =
          store.shapesNamingClass(ontologyId, iri, MOST_SHAPES_NAMING_A_CLASS + 1);
      if (naming.size() > MOST_SHAPES_NAMING_A_CLASS) {
        throw OntologyRecordMapping.conflict(
            "More than %d shapes name class %s", MOST_SHAPES_NAMING_A_CLASS, iri);
      }
      return naming.stream().filter(shape -> iri.equals(shape.getTargetConcept())).toList();
    }

    @Override
    public List<OntologyProperty> propertiesNamed(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<URI> iris) {
      return store.liveProperties(ontologyId, iris);
    }

    @Override
    public List<OntologyConcept> classesNamed(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<URI> iris) {
      return store.liveConcepts(ontologyId, iris);
    }

    @Override
    public Set<UUID> boundClassIds(final OntologyConceptBindingStore store, final UUID ontologyId) {
      return store.boundConcepts(ontologyId, Integer.MAX_VALUE, 0).stream()
          .map(ConceptAssetCount::conceptId)
          .collect(Collectors.toSet());
    }

    @Override
    public List<OntologyConcept> classes(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<UUID> ids) {
      return store.liveConcepts(ids).stream()
          .filter(concept -> ontologyId.equals(concept.getOntology().getId()))
          .toList();
    }

    @Override
    public List<OntologyProperty> properties(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<UUID> ids) {
      return store.liveProperties(ids).stream()
          .filter(property -> ontologyId.equals(property.getOntology().getId()))
          .toList();
    }

    @Override
    public Map<String, Set<String>> namedParents(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<String> iris) {
      return store.namedParentsAbove(ontologyId, iris);
    }

    @Override
    public Set<URI> withSubclassAmong(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Map<URI, ? extends Collection<UUID>> candidatesByIri) {
      final Map<UUID, String> iriById = new HashMap<>();
      store
          .liveConcepts(
              candidatesByIri.values().stream().flatMap(Collection::stream).distinct().toList())
          .stream()
          .filter(candidate -> ontologyId.equals(candidate.getOntology().getId()))
          .forEach(candidate -> iriById.put(candidate.getId(), candidate.getIri().toString()));
      final Map<String, Set<String>> parents =
          store.namedParentsAbove(ontologyId, Set.copyOf(iriById.values()));
      return candidatesByIri.entrySet().stream()
          .filter(
              entry ->
                  OntologyClassHierarchy.reachable(
                          parents,
                          entry.getValue().stream()
                              .map(iriById::get)
                              .filter(Objects::nonNull)
                              .toList())
                      .contains(entry.getKey().toString()))
          .map(Map.Entry::getKey)
          .collect(Collectors.toSet());
    }
  }

  /** A sealed release, whose members are stored payloads that never change. */
  record Release(CollectionDAO dao, OntologyRelease release, String ontologyName)
      implements OntologyVersion {
    @Override
    public boolean fixedClassSet() {
      return true;
    }

    @Override
    public OntologyStatementVersionRead read() {
      return new OntologyStatementVersionRead()
          .withKind(OntologyStatementVersion.RELEASE)
          .withReleaseId(release.getId())
          .withReleaseRevision(release.getReleaseRevision())
          .withSemanticVersion(release.getSemanticVersion());
    }

    /**
     * A class is found by IRI through the working rows, deleted ones too, and kept only when the
     * release holds a member with that id and that IRI. A class deleted for good and made again
     * with the same IRI has a new id, which the release lacks, so it is not found.
     */
    @Override
    public Optional<UUID> classNamed(
        final OntologyConceptBindingStore store, final UUID ontologyId, final List<URI> iris) {
      return store.workingConcepts(ontologyId, iris).stream()
          .filter(
              row ->
                  member(MemberKind.CONCEPT, row.getId())
                      .map(held -> ((OntologyConcept) held).getIri().equals(row.getIri()))
                      .orElse(false))
          .findFirst()
          .map(OntologyConcept::getId);
    }

    /** The shape members of the release, read a page at a time, since no index names a target. */
    @Override
    public List<OntologyShape> shapesTargeting(
        final OntologyConceptBindingStore store, final UUID ontologyId, final URI iri) {
      final List<OntologyShape> targeting = new ArrayList<>();
      String after = "";
      List<OntologyReleaseMember> page;
      do {
        page =
            dao.ontologyReleaseDAO()
                .listMembers(release.getId(), MemberKind.SHAPE.value(), after, SHAPE_MEMBERS_READ);
        for (final OntologyReleaseMember member : page) {
          final OntologyShape shape =
              (OntologyShape) OntologyReleaseReader.definition(release, member);
          if (iri.equals(shape.getTargetConcept())) {
            targeting.add(shape);
          }
          after = member.getMemberId().toString();
        }
      } while (page.size() == SHAPE_MEMBERS_READ);
      return List.copyOf(targeting);
    }

    @Override
    public List<OntologyProperty> propertiesNamed(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<URI> iris) {
      return released(
          MemberKind.PROPERTY,
          store.workingProperties(ontologyId, iris).stream().map(OntologyProperty::getId).toList(),
          OntologyProperty.class,
          property -> iris.contains(property.getIri()));
    }

    @Override
    public List<OntologyConcept> classesNamed(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<URI> iris) {
      return released(
          MemberKind.CONCEPT,
          store.workingConcepts(ontologyId, iris).stream().map(OntologyConcept::getId).toList(),
          OntologyConcept.class,
          concept -> iris.contains(concept.getIri()));
    }

    @Override
    public Set<UUID> boundClassIds(final OntologyConceptBindingStore store, final UUID ontologyId) {
      return dao
          .ontologyReleaseDAO()
          .listAllMemberVersions(List.of(release.getId().toString()))
          .stream()
          .filter(member -> MemberKind.CONCEPT.value().equals(member.memberKind()))
          .map(member -> UUID.fromString(member.memberId()))
          .collect(Collectors.toSet());
    }

    @Override
    public List<OntologyConcept> classes(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<UUID> ids) {
      return released(MemberKind.CONCEPT, List.copyOf(ids), OntologyConcept.class, concept -> true);
    }

    @Override
    public List<OntologyProperty> properties(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<UUID> ids) {
      return released(
          MemberKind.PROPERTY, List.copyOf(ids), OntologyProperty.class, property -> true);
    }

    @Override
    public Map<String, Set<String>> namedParents(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Collection<String> iris) {
      return OntologyClassHierarchy.namedEdges(
          new OntologyReleaseReader(dao)
              .read(release, unchecked -> {}).stream()
                  .map(member -> OntologyReleaseReader.definition(release, member))
                  .toList());
    }

    /**
     * The subclass steps come from the axioms of the release, so the answer is the released one
     * whatever the draft changed since. The release is read whole, through the cache that every
     * whole read of a sealed release shares.
     */
    @Override
    public Set<URI> withSubclassAmong(
        final OntologyConceptBindingStore store,
        final UUID ontologyId,
        final Map<URI, ? extends Collection<UUID>> candidatesByIri) {
      final List<OntologyDefinition> members =
          new OntologyReleaseReader(dao)
              .read(release, unchecked -> {}).stream()
                  .map(member -> OntologyReleaseReader.definition(release, member))
                  .toList();
      final List<OntologyConcept> classes =
          members.stream()
              .filter(OntologyConcept.class::isInstance)
              .map(OntologyConcept.class::cast)
              .toList();
      final Map<String, Set<String>> parents = OntologyClassHierarchy.namedEdges(members);
      return candidatesByIri.entrySet().stream()
          .filter(
              entry ->
                  OntologyClassHierarchy.reachable(
                          parents,
                          classes.stream()
                              .filter(type -> entry.getValue().contains(type.getId()))
                              .map(type -> type.getIri().toString())
                              .toList())
                      .contains(entry.getKey().toString()))
          .map(Map.Entry::getKey)
          .collect(Collectors.toSet());
    }

    /**
     * The members of one kind with these ids that the release declares with a wanted IRI, in one
     * statement. The ids come from the working rows, deleted ones too, so a definition is found
     * as it was released whatever the draft lost since.
     */
    private <T extends OntologyDefinition> List<T> released(
        final MemberKind kind,
        final List<UUID> ids,
        final Class<T> type,
        final Predicate<T> wanted) {
      final List<String> memberIds = ids.stream().distinct().map(UUID::toString).toList();
      final List<String> releaseIds = List.of(release.getId().toString());
      final List<OntologyReleaseMember> members =
          memberIds.isEmpty()
              ? List.of()
              : EntityDAO.queryInChunks(
                  memberIds,
                  chunk ->
                      dao.ontologyReleaseDAO().listMemberPayloads(releaseIds, kind.value(), chunk));
      return members.stream()
          .map(member -> type.cast(OntologyReleaseReader.definition(release, member)))
          .filter(wanted)
          .toList();
    }

    /** The member of this release with the id, or empty when the release lacks it. */
    Optional<OntologyDefinition> member(final MemberKind kind, final UUID id) {
      return Optional.ofNullable(
              dao.ontologyReleaseDAO().getMember(release.getId(), kind.value(), id))
          .map(member -> OntologyReleaseReader.definition(release, member));
    }

    @Override
    public OntologyDefinition declared(
        final OntologyBindingAccess catalog,
        final Access access,
        final Wanted wanted,
        final UUID id) {
      final Optional<OntologyDefinition> held = member(wanted.kind(), id);
      if (held.isPresent()) {
        return (OntologyDefinition)
            catalog.authorized(
                access, wanted.entityType(), held.get(), MetadataOperation.VIEW_BASIC);
      }
      // The release lacks it. The working row, deleted or not, says which refusal fits: a
      // definition of another ontology is a 400, and one of this ontology is a 404.
      final var working =
          (OntologyDefinition)
              catalog.authorizedWorking(
                  access, wanted.entityType(), id, MetadataOperation.VIEW_BASIC);
      if (!wanted.ontologyId().equals(working.getOntology().getId())) {
        throw wanted.otherOntology().apply(working);
      }
      throw lacks(wanted.noun(), iriOf(working));
    }

    private static URI iriOf(final OntologyDefinition definition) {
      return definition instanceof OntologyConcept concept
          ? concept.getIri()
          : ((OntologyProperty) definition).getIri();
    }

    /** The 404 for a class or relation that this release does not hold. */
    EntityNotFoundException lacks(final String noun, final URI iri) {
      return EntityNotFoundException.byMessage(
          String.format(
              "%s %s is not in the active release of ontology %s", noun, iri, ontologyName));
    }

    @Override
    public Map<UUID, OntologyProperty> viewableProperties(
        final OntologyBindingAccess catalog, final Access access, final Collection<UUID> ids) {
      final List<String> memberIds = ids.stream().map(UUID::toString).toList();
      final List<String> releaseIds = List.of(release.getId().toString());
      final List<OntologyReleaseMember> members =
          memberIds.isEmpty()
              ? List.of()
              : EntityDAO.queryInChunks(
                  memberIds,
                  chunk ->
                      dao.ontologyReleaseDAO()
                          .listMemberPayloads(releaseIds, MemberKind.PROPERTY.value(), chunk));
      final List<OntologyProperty> released =
          members.stream()
              .map(member -> (OntologyProperty) OntologyReleaseReader.definition(release, member))
              .toList();
      return catalog.viewable(access, Entity.ONTOLOGY_PROPERTY, released).values().stream()
          .map(OntologyProperty.class::cast)
          .collect(Collectors.toMap(OntologyProperty::getId, Function.identity()));
    }
  }
}
