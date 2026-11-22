package org.openmetadata.service.ontology;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.BulkFieldHydrator;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Loads the catalog entities a binding names through their canonical repositories and applies the
 * caller's current policies to each one.
 */
@Slf4j
final class OntologyBindingAccess {
  private final Authorizer authorizer;
  private final Function<String, EntityRepository<?>> repositories;

  OntologyBindingAccess(
      final Authorizer authorizer, final Function<String, EntityRepository<?>> repositories) {
    this.authorizer = authorizer;
    this.repositories = repositories;
  }

  /** The live entity, or an authorization or not-found failure for the caller. */
  EntityInterface<?> authorized(
      final Access access, final String type, final UUID id, final MetadataOperation operation) {
    return authorized(access, repositories.apply(type), id, operation);
  }

  /** The live entity when the caller may view it, and empty when it is hidden or gone. */
  Optional<EntityInterface<?>> readable(final Access access, final String type, final UUID id) {
    try {
      return Optional.of(authorized(access, type, id, MetadataOperation.VIEW_BASIC));
    } catch (final AuthorizationException | EntityNotFoundException unavailable) {
      LOG.debug("Binding target {} {} is unavailable to the current reader", type, id);
      return Optional.empty();
    }
  }

  /** Applies one more operation to an entity of {@code type} already loaded for the caller. */
  void require(
      final Access access,
      final String type,
      final EntityInterface<?> entity,
      final MetadataOperation operation) {
    require(access, repositories.apply(type), entity, operation);
  }

  /** The live entities of one type that the caller may view, by id, read in one statement. */
  Map<UUID, EntityInterface<?>> viewable(
      final Access access, final String type, final Collection<UUID> ids) {
    final Map<UUID, EntityInterface<?>> viewable = new HashMap<>();
    loadViewable(access, repositories.apply(type), ids.stream().distinct().toList(), viewable);
    return viewable;
  }

  private <T extends EntityInterface<?>> void loadViewable(
      final Access access,
      final EntityRepository<T> repository,
      final List<UUID> ids,
      final Map<UUID, EntityInterface<?>> viewable) {
    if (ids.isEmpty()) {
      return;
    }
    final List<T> entities =
        repository.get(access.uriInfo(), ids, fields(repository), Include.NON_DELETED);
    final var tags = BulkFieldHydrator.forTags(repository, entities);
    for (final T entity : entities) {
      try {
        authorizer.authorize(
            access.securityContext(),
            new OperationContext(repository.getEntityType(), MetadataOperation.VIEW_BASIC),
            new ResourceContext<>(repository.getEntityType(), entity, repository, tags));
        viewable.put(entity.getId(), entity);
      } catch (final AuthorizationException hidden) {
        LOG.debug(
            "Binding target {} {} is hidden from the reader",
            repository.getEntityType(),
            entity.getId());
      }
    }
  }

  private <T extends EntityInterface<?>> T authorized(
      final Access access,
      final EntityRepository<T> repository,
      final UUID id,
      final MetadataOperation operation) {
    final T entity =
        repository.get(access.uriInfo(), id, fields(repository), Include.NON_DELETED, false);
    authorizer.authorize(
        access.securityContext(),
        new OperationContext(repository.getEntityType(), operation),
        new ResourceContext<>(repository.getEntityType(), entity, repository));
    return entity;
  }

  private <T extends EntityInterface<?>> void require(
      final Access access,
      final EntityRepository<T> repository,
      final EntityInterface<?> entity,
      final MetadataOperation operation) {
    authorizer.authorize(
        access.securityContext(),
        new OperationContext(repository.getEntityType(), operation),
        new ResourceContext<>(
            repository.getEntityType(), repository.getEntityClass().cast(entity), repository));
  }

  private static Fields fields(final EntityRepository<?> repository) {
    final var fieldNames =
        new HashSet<>(ResourceContext.authorizationFields(repository).getFieldList());
    if (Entity.TABLE.equals(repository.getEntityType())) {
      fieldNames.add(Entity.FIELD_COLUMNS);
    }
    return new Fields(fieldNames);
  }
}
