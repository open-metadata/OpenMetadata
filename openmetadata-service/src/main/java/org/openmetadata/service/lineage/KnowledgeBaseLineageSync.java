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

package org.openmetadata.service.lineage;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.AI_APPLICATION;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.LineageRepository;

/**
 * Keeps one lineage edge from every knowledge base an AI application lists into the application.
 * The edges carry their own source, so only they are removed when a knowledge base leaves the
 * list. An edge between the two written by anyone else is never replaced or removed.
 * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
 */
@Slf4j
public final class KnowledgeBaseLineageSync {
  private static final LineageDetails.Source SOURCE = LineageDetails.Source.KNOWLEDGE_BASE_LINEAGE;

  private final LineageRepository lineageRepository;
  private final EntityRelationshipDAO relationshipDAO;
  private final EntityDAO<AIApplication> applicationDAO;

  public KnowledgeBaseLineageSync(
      final LineageRepository lineageRepository,
      final EntityRelationshipDAO relationshipDAO,
      final EntityDAO<AIApplication> applicationDAO) {
    this.lineageRepository = lineageRepository;
    this.relationshipDAO = relationshipDAO;
    this.applicationDAO = applicationDAO;
  }

  /**
   * Reads each application's knowledge bases from the database, so a partial entity cannot drop
   * edges.
   */
  public void sync(final List<AIApplication> applications) {
    applications.forEach(application -> syncApplication(application.getId()));
  }

  // Runs after the application committed, as a post-commit action that only logs: any failure here
  // is caught per application so the rest of a bulk write still gets its edges.
  private void syncApplication(final UUID applicationId) {
    try {
      addMissingEdges(applicationId);
      removeStaleEdges(applicationId);
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not sync the knowledge base lineage of AI application {}",
          applicationId,
          exception);
    }
  }

  private void addMissingEdges(final UUID applicationId) {
    final AIApplication application = storedApplication(applicationId);
    final Set<UUID> upstream = upstreamIds(applicationId);
    knowledgeBases(application).values().stream()
        .filter(knowledgeBase -> !upstream.contains(knowledgeBase.getId()))
        .forEach(knowledgeBase -> addEdge(application, knowledgeBase));
  }

  // Reads the list again after adding: a save that committed meanwhile may have dropped a knowledge
  // base whose edge was just added, and its own sync may already have finished.
  private void removeStaleEdges(final UUID applicationId) {
    final AIApplication application = storedApplication(applicationId);
    final Set<UUID> listed = knowledgeBases(application).keySet();
    upstreamEdges(applicationId).stream()
        .filter(edge -> sourceOf(edge.getJson()) == SOURCE && !listed.contains(edge.getId()))
        .forEach(edge -> removeEdge(application, edge));
  }

  private AIApplication storedApplication(final UUID applicationId) {
    return applicationDAO.findEntityById(applicationId, Include.ALL);
  }

  // Keyed by ID: an application may list a knowledge base twice, and the edge is drawn once.
  private static Map<UUID, EntityReference> knowledgeBases(final AIApplication application) {
    return listOrEmpty(application.getKnowledgeBases()).stream()
        .filter(reference -> reference.getId() != null && reference.getType() != null)
        .filter(reference -> !reference.getId().equals(application.getId()))
        .collect(
            Collectors.toMap(
                EntityReference::getId,
                Function.identity(),
                (first, second) -> first,
                LinkedHashMap::new));
  }

  private List<EntityRelationshipRecord> upstreamEdges(final UUID applicationId) {
    return relationshipDAO.findFrom(applicationId, AI_APPLICATION, Relationship.UPSTREAM.ordinal());
  }

  private Set<UUID> upstreamIds(final UUID applicationId) {
    return upstreamEdges(applicationId).stream()
        .map(EntityRelationshipRecord::getId)
        .collect(Collectors.toSet());
  }

  // A row without details was written by another writer; a null source keeps it out of our edges.
  private static LineageDetails.Source sourceOf(final String json) {
    final LineageDetails details = JsonUtils.readValue(json, LineageDetails.class);
    return details == null ? null : details.getSource();
  }

  private void addEdge(final AIApplication application, final EntityReference knowledgeBase) {
    final EntitiesEdge edge =
        new EntitiesEdge()
            .withFromEntity(
                new EntityReference()
                    .withId(knowledgeBase.getId())
                    .withType(knowledgeBase.getType()))
            .withToEntity(
                new EntityReference().withId(application.getId()).withType(AI_APPLICATION))
            .withLineageDetails(new LineageDetails().withSource(SOURCE));
    try {
      lineageRepository.addLineage(new AddLineage().withEdge(edge), application.getUpdatedBy());
    } catch (EntityNotFoundException exception) {
      // Every save retries it while the reference stays listed, so no stack trace each time.
      LOG.warn(
          "Knowledge base {} {} of AI application {} does not exist, so it gets no lineage edge",
          knowledgeBase.getType(),
          knowledgeBase.getId(),
          application.getId());
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not add the lineage edge from {} {} to AI application {}",
          knowledgeBase.getType(),
          knowledgeBase.getId(),
          application.getId(),
          exception);
    }
  }

  private void removeEdge(final AIApplication application, final EntityRelationshipRecord edge) {
    try {
      lineageRepository.deleteLineage(
          edge.getType(),
          edge.getId().toString(),
          AI_APPLICATION,
          application.getId().toString(),
          application.getUpdatedBy());
    } catch (RuntimeException exception) {
      LOG.warn(
          "Could not remove the lineage edge from {} {} to AI application {}",
          edge.getType(),
          edge.getId(),
          application.getId(),
          exception);
    }
  }
}
