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
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;

/**
 * The version of an ontology that a statement reads: its active release, or its working draft. The
 * class, its properties, the display name flag and the relations come from that version. Table
 * bindings sit outside versions (ADR:2026-11-22-record-statements-start-from-the-identity-table).
 *
 * <p>Every method takes the working definition, because a release keeps the id of the working row
 * it was captured from. A definition that the version lacks is a 404 that names its IRI.
 */
sealed interface OntologyVersion {
  /** What a plan says about the version it read. */
  OntologyStatementVersionRead read();

  /** The class as this version declares it. */
  OntologyConcept type(OntologyConcept working);

  /** The relation as this version declares it. */
  OntologyProperty relation(OntologyProperty working);

  /** The properties among {@code working} that this version declares, by id. */
  Map<UUID, OntologyProperty> properties(Collection<OntologyProperty> working);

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
    public OntologyConcept type(final OntologyConcept working) {
      return working;
    }

    @Override
    public OntologyProperty relation(final OntologyProperty working) {
      return working;
    }

    @Override
    public Map<UUID, OntologyProperty> properties(final Collection<OntologyProperty> working) {
      return working.stream()
          .collect(Collectors.toMap(OntologyProperty::getId, Function.identity()));
    }
  }

  /** A sealed release, whose members are stored payloads that never change. */
  record Release(CollectionDAO dao, OntologyRelease release, String ontologyName)
      implements OntologyVersion {
    private static final String CLASS = "Class";
    private static final String RELATION = "Relation";

    @Override
    public OntologyStatementVersionRead read() {
      return new OntologyStatementVersionRead()
          .withKind(OntologyStatementVersion.RELEASE)
          .withReleaseId(release.getId())
          .withReleaseRevision(release.getReleaseRevision())
          .withSemanticVersion(release.getSemanticVersion());
    }

    @Override
    public OntologyConcept type(final OntologyConcept working) {
      return (OntologyConcept) member(MemberKind.CONCEPT, working.getId(), CLASS, working.getIri());
    }

    @Override
    public OntologyProperty relation(final OntologyProperty working) {
      return (OntologyProperty)
          member(MemberKind.PROPERTY, working.getId(), RELATION, working.getIri());
    }

    @Override
    public Map<UUID, OntologyProperty> properties(final Collection<OntologyProperty> working) {
      final List<String> ids =
          working.stream().map(property -> property.getId().toString()).toList();
      final List<String> releaseIds = List.of(release.getId().toString());
      final List<OntologyReleaseMember> members =
          ids.isEmpty()
              ? List.of()
              : EntityDAO.queryInChunks(
                  ids,
                  chunk ->
                      dao.ontologyReleaseDAO()
                          .listMemberPayloads(releaseIds, MemberKind.PROPERTY.value(), chunk));
      return members.stream()
          .map(member -> (OntologyProperty) OntologyReleaseReader.definition(release, member))
          .collect(Collectors.toMap(OntologyProperty::getId, Function.identity()));
    }

    private OntologyDefinition member(
        final MemberKind kind, final UUID id, final String noun, final URI iri) {
      final OntologyReleaseMember member =
          dao.ontologyReleaseDAO().getMember(release.getId(), kind.value(), id);
      if (member == null) {
        throw EntityNotFoundException.byMessage(
            String.format(
                "%s %s is not in the active release of ontology %s", noun, iri, ontologyName));
      }
      return OntologyReleaseReader.definition(release, member);
    }
  }
}
