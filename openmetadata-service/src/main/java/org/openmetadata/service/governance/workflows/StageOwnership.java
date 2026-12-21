package org.openmetadata.service.governance.workflows;

import static org.openmetadata.service.exception.CatalogExceptionMessage.entityStatusOwnedByWorkflow;

import java.util.List;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.service.security.AuthorizationException;

/** Which governance workflows own the lifecycle stage of an entity type, or of one entity. */
public interface StageOwnership {
  /** Names of the workflows that own the stage of entities of this type, sorted. */
  List<String> owningStageOf(String entityType);

  /** Names of workflows owning this entity's stage, sorted after applying each trigger filter. */
  List<String> owningStageOf(String entityType, EntityInterface<?> entity);

  /** Rejects a manual stage change if any applicable owner reserves that move. */
  default void requireAvailableStage(
      String entityType, EntityInterface<?> entity, String permittedOwner) {
    owningStageOf(entityType, entity).stream()
        .filter(owner -> !owner.equals(permittedOwner))
        .findFirst()
        .ifPresent(
            owner -> {
              throw new AuthorizationException(
                  entityStatusOwnedByWorkflow(entityType, entity.getFullyQualifiedName(), owner));
            });
  }

  /** Whether the workflow that owns this entity's stage is a lifecycle playbook. */
  default boolean playbookOwnsStageOf(String entityType, EntityInterface<?> entity) {
    return false;
  }

  /**
   * Stages a user can request for this entity from {@code currentStage}: the on-request transitions
   * leaving it in the lifecycle that owns the entity.
   */
  default List<String> requestableStagesOf(
      String entityType, EntityInterface<?> entity, String currentStage) {
    return List.of();
  }
}
