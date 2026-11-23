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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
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
   * The id of the one class this version declares with one of {@code iris}, empty when it has
   * none.
   */
  Optional<UUID> classNamed(OntologyConceptBindingStore store, UUID ontologyId, List<URI> iris);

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
  }

  /** A sealed release, whose members are stored payloads that never change. */
  record Release(CollectionDAO dao, OntologyRelease release, String ontologyName)
      implements OntologyVersion {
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
