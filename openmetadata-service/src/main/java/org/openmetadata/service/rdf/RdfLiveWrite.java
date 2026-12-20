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
package org.openmetadata.service.rdf;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.PipelineRepository;

/** Replayable live hooks. Entity payloads stay in the authoritative metadata tables. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "operation")
@JsonSubTypes({
  @JsonSubTypes.Type(value = RdfLiveWrite.OntologyGraph.class, name = "ontologyGraph"),
  @JsonSubTypes.Type(value = RdfLiveWrite.EntityUpdate.class, name = "entity"),
  @JsonSubTypes.Type(value = RdfLiveWrite.EntityDelete.class, name = "delete"),
  @JsonSubTypes.Type(value = RdfLiveWrite.RelationshipChange.class, name = "relationship"),
  @JsonSubTypes.Type(value = RdfLiveWrite.GlossaryRelationChange.class, name = "glossaryRelation"),
  @JsonSubTypes.Type(value = RdfLiveWrite.PipelineExecution.class, name = "pipelineExecution")
})
public sealed interface RdfLiveWrite {
  String DEFAULT_GLOSSARY_RELATION_TYPE = new TermRelation().getRelationType();

  void apply(RdfRepository repository);

  /**
   * Applies the write as the database stands now, whatever was delivered before it: a live write
   * may reach the queue before one that committed earlier, and a dead-lettered one is replayed
   * after later writes. Entity writes read the current row, and an edge change leaves the edge as
   * the database has it, so a late write never restores a removed edge or removes a re-added one.
   */
  default void replay(final RdfRepository repository) {
    apply(repository);
  }

  /**
   * Replaces the ontology's active release graph, then queues an entity update for each asset bound
   * to its concepts, since which of their bindings the graph states depends on that release. Each
   * asset is its own write with its own retries and dead letter, so one that cannot be projected
   * blocks neither the release nor the other assets. Enqueueing takes the queue's enqueue lock,
   * which is independent of the writer fence this write holds.
   */
  record OntologyGraph(UUID ontologyId) implements RdfLiveWrite {
    @Override
    public void apply(final RdfRepository repository) {
      repository.refreshOntologyGraph(ontologyId);
      repository.forEachBoundAssetPage(ontologyId, RdfUpdater::refreshEntities);
    }
  }

  record EntityUpdate(String entityType, UUID entityId) implements RdfLiveWrite {
    public static EntityUpdate capture(final EntityInterface<?> entity) {
      return new EntityUpdate(Entity.getEntityTypeFromObject(entity), entity.getId());
    }

    @Override
    public void apply(final RdfRepository repository) {
      repository.refreshEntity(entityType, entityId);
    }
  }

  record EntityDelete(String entityType, UUID entityId) implements RdfLiveWrite {
    @Override
    public void apply(final RdfRepository repository) {
      repository.delete(new EntityReference().withType(entityType).withId(entityId));
    }

    @Override
    public void replay(final RdfRepository repository) {
      repository.refreshEntity(entityType, entityId);
    }
  }

  record RelationshipChange(String relationshipJson, boolean remove) implements RdfLiveWrite {
    public static RelationshipChange capture(
        final EntityRelationship relationship, final boolean remove) {
      return new RelationshipChange(JsonUtils.pojoToJson(relationship), remove);
    }

    @Override
    public void apply(final RdfRepository repository) {
      final EntityRelationship relationship =
          JsonUtils.readValue(relationshipJson, EntityRelationship.class);
      if (remove) {
        repository.removeRelationship(relationship);
      } else {
        repository.refreshRelationship(relationship);
      }
    }

    @Override
    public void replay(final RdfRepository repository) {
      repository.refreshRelationship(
          JsonUtils.readValue(relationshipJson, EntityRelationship.class));
    }
  }

  /**
   * A typed relation between two terms added or removed. A removal carries the predicates its type
   * had, because the type can be deleted before the removal is applied; rows queued before that was
   * recorded carry none.
   */
  record GlossaryRelationChange(
      UUID fromId, UUID toId, String relationType, boolean remove, Set<String> predicates)
      implements RdfLiveWrite {
    public GlossaryRelationChange {
      predicates = predicates == null ? Set.of() : Set.copyOf(predicates);
    }

    public GlossaryRelationChange(
        final UUID fromId, final UUID toId, final String relationType, final boolean remove) {
      this(fromId, toId, relationType, remove, Set.of());
    }

    @Override
    public void apply(final RdfRepository repository) {
      if (remove) {
        repository.removeGlossaryTermRelation(fromId, toId, relationType, predicates);
      } else {
        repository.refreshGlossaryTermRelation(fromId, toId, relationType);
      }
    }

    @Override
    public void replay(final RdfRepository repository) {
      if (!remove || !exists()) {
        apply(repository);
      }
    }

    private boolean exists() {
      boolean exists;
      try {
        final GlossaryTerm term =
            Entity.getEntity(Entity.GLOSSARY_TERM, fromId, "relatedTerms", Include.ALL);
        exists = listOrEmpty(term.getRelatedTerms()).stream().anyMatch(this::isThisRelation);
      } catch (EntityNotFoundException missing) {
        exists = false;
      }
      return exists;
    }

    private boolean isThisRelation(final TermRelation related) {
      return related.getTerm() != null
          && toId.equals(related.getTerm().getId())
          && relationType.equals(
              Objects.requireNonNullElse(
                  related.getRelationType(), DEFAULT_GLOSSARY_RELATION_TYPE));
    }
  }

  /** One pipeline run's PROV-O triples, read back from the run's stored status when applied. */
  record PipelineExecution(UUID pipelineId, long timestamp) implements RdfLiveWrite {
    @Override
    public void apply(final RdfRepository repository) {
      final PipelineRepository pipelines =
          (PipelineRepository) Entity.getEntityRepository(Entity.PIPELINE);
      pipelines.writePipelineExecutionToRdf(repository, pipelineId, timestamp);
    }
  }
}
