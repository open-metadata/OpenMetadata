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

package org.openmetadata.service.resources.ontology;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.time.Clock;
import java.util.UUID;
import org.openmetadata.schema.api.data.DeclineOntologyDefinitions;
import org.openmetadata.schema.api.data.MatchOntologyDeclinedDefinitions;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatches;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyChangeSetRepository;
import org.openmetadata.service.ontology.OntologyChangeSetReadAccess;
import org.openmetadata.service.ontology.OntologyDeclinedDefinitions;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

/**
 * Authorizes and serves the declined-definition endpoints of an ontology. Declining edits the
 * change set the operations came from, so it needs the right to edit that change set. Listing and
 * matching read what the change sets hold, so they need the right that reads them.
 */
final class OntologyDeclinedDefinitionEndpoint {
  private final Authorizer authorizer;
  private final OntologyDeclinedDefinitions declined;

  OntologyDeclinedDefinitionEndpoint(final Authorizer authorizer) {
    this.authorizer = authorizer;
    declined =
        new OntologyDeclinedDefinitions(
            Entity.getCollectionDAO().ontologyDeclinedDefinitionDAO(), Clock.systemUTC());
  }

  OntologyDeclinedDefinitionPage decline(
      final SecurityContext securityContext,
      final UUID ontologyId,
      final DeclineOntologyDefinitions request) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.ONTOLOGY_CHANGE_SET, MetadataOperation.EDIT_ALL),
        new ResourceContext<>(Entity.ONTOLOGY_CHANGE_SET, request.getChangeSetId(), null));
    final OntologyChangeSet changeSet = changeSetOf(request.getChangeSetId());
    OntologyChangeSetReadAccess.requireRead(authorizer, securityContext, changeSet);
    requireBelongs(changeSet, ontologyId);
    return declined.decline(
        changeSet,
        request.getOperationIds(),
        request.getReason(),
        securityContext.getUserPrincipal().getName());
  }

  OntologyDeclinedDefinitionPage list(
      final SecurityContext securityContext,
      final UUID ontologyId,
      final int limit,
      final String after) {
    requireRead(securityContext, ontologyId);
    return declined.list(ontologyId, limit, after);
  }

  OntologyDeclinedDefinitionMatches match(
      final SecurityContext securityContext,
      final UUID ontologyId,
      final MatchOntologyDeclinedDefinitions request) {
    requireRead(securityContext, ontologyId);
    return declined.match(ontologyId, request.getCandidates());
  }

  private void requireRead(final SecurityContext securityContext, final UUID ontologyId) {
    OntologyResourceAccess.requireDraftRead(
        authorizer, securityContext, new ResourceContext<>(Entity.ONTOLOGY, ontologyId, null));
  }

  private static OntologyChangeSet changeSetOf(final UUID changeSetId) {
    final OntologyChangeSetRepository repository =
        (OntologyChangeSetRepository) Entity.getEntityRepository(Entity.ONTOLOGY_CHANGE_SET);
    return repository.get(
        null,
        changeSetId,
        repository.getFields(OntologyChangeSetReadAccess.SCOPE_FIELDS),
        Include.ALL,
        false);
  }

  private static void requireBelongs(final OntologyChangeSet changeSet, final UUID ontologyId) {
    if (changeSet.getOntology() == null || !ontologyId.equals(changeSet.getOntology().getId())) {
      throw new BadRequestException(
          "Change set '"
              + changeSet.getId()
              + "' does not belong to ontology '"
              + ontologyId
              + "'");
    }
  }
}
