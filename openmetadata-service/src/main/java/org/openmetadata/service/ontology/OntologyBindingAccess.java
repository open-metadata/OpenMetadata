package org.openmetadata.service.ontology;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.Table;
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
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Loads the catalog entities a binding names through their canonical repositories and applies the
 * caller's current policies to each one.
 */
@Slf4j
final class OntologyBindingAccess {
  private static final Set<String> TABLE_COUNT_FIELDS =
      Set.of("tableConstraints", "tablePartition", "tableProfilerConfig");
  private final Authorizer authorizer;
  private final Function<String, EntityRepository<?>> repositories;
  private final boolean unrestricted;

  OntologyBindingAccess(
      final Authorizer authorizer, final Function<String, EntityRepository<?>> repositories) {
    this(authorizer, repositories, false);
  }

  private OntologyBindingAccess(
      final Authorizer authorizer,
      final Function<String, EntityRepository<?>> repositories,
      final boolean unrestricted) {
    this.authorizer = authorizer;
    this.repositories = repositories;
    this.unrestricted = unrestricted;
  }

  /**
   * An access that sees every definition and table, for work the server does for no caller. What
   * it reads is the same for everyone, and each person's rights apply where a result is shown or
   * acted on.
   */
  static OntologyBindingAccess unrestricted(
      final Function<String, EntityRepository<?>> repositories) {
    return new OntologyBindingAccess(null, repositories, true);
  }

  private void permit(
      final SecurityContext securityContext,
      final OperationContext operation,
      final ResourceContextInterface resource) {
    if (!unrestricted) {
      authorizer.authorize(securityContext, operation, resource);
    }
  }

  /** The live entity, or an authorization or not-found failure for the caller. */
  EntityInterface<?> authorized(
      final Access access, final String type, final UUID id, final MetadataOperation operation) {
    return authorized(access, repositories.apply(type), id, operation, Include.NON_DELETED);
  }

  /** The working row of {@code id}, deleted or not, after the caller's right to it is checked. */
  EntityInterface<?> authorizedWorking(
      final Access access, final String type, final UUID id, final MetadataOperation operation) {
    return authorized(access, repositories.apply(type), id, operation, Include.ALL);
  }

  /** The working row of {@code id}, deleted or not, with no check of the caller's rights. */
  EntityInterface<?> working(final Access access, final String type, final UUID id) {
    final EntityRepository<?> repository = repositories.apply(type);
    return repository.get(access.uriInfo(), id, fields(repository), Include.ALL, false);
  }

  /**
   * A released definition, after the caller's right to it is checked with the policy inputs the
   * catalog holds now for its id (owners, tags and domains), hydrated as a read of a release
   * does. Nothing here reads the working row, which a later delete may have removed.
   */
  EntityInterface<?> authorized(
      final Access access,
      final String type,
      final OntologyDefinition released,
      final MetadataOperation operation) {
    return hydratedAndAuthorized(access, repositories.apply(type), released, operation);
  }

  /** The live entity when the caller may view it, and empty when it is hidden or gone. */
  Optional<EntityInterface<?>> readable(final Access access, final String type, final UUID id) {
    try {
      return Optional.of(authorized(access, type, id, MetadataOperation.VIEW_BASIC));
    } catch (final AuthorizationException | EntityNotFoundException unavailable) {
      LOG.debug("A binding target of type {} is unavailable to the current reader", type);
      return Optional.empty();
    }
  }

  /** As above, and a deleted entity counts when the caller may view it. */
  boolean viewableEvenIfDeleted(final Access access, final String type, final UUID id) {
    try {
      authorizedWorking(access, type, id, MetadataOperation.VIEW_BASIC);
      return true;
    } catch (final AuthorizationException | EntityNotFoundException unavailable) {
      LOG.debug("A binding target of type {} is unavailable to the current reader", type);
      return false;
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
    return viewable(access, type, ids, Set.of());
  }

  /** As above, with the fields in {@code extra} loaded as well. */
  Map<UUID, EntityInterface<?>> viewable(
      final Access access, final String type, final Collection<UUID> ids, final Set<String> extra) {
    final Map<UUID, EntityInterface<?>> viewable = new HashMap<>();
    final EntityRepository<?> repository = repositories.apply(type);
    loadViewable(
        access, repository, ids.stream().distinct().toList(), viewable, fields(repository, extra));
    return viewable;
  }

  /**
   * The live tables that the caller may view, by id, read in one statement with the columns, the
   * declared constraints, the partition and the profiler configuration that a count reads.
   */
  Map<UUID, Table> viewableTables(final Access access, final Collection<UUID> ids) {
    final EntityRepository<?> repository = repositories.apply(Entity.TABLE);
    final Map<UUID, EntityInterface<?>> viewable = new HashMap<>();
    loadViewable(
        access,
        repository,
        ids.stream().distinct().toList(),
        viewable,
        fields(repository, TABLE_COUNT_FIELDS));
    final Map<UUID, Table> tables = new HashMap<>();
    viewable.forEach((id, table) -> tables.put(id, (Table) table));
    return tables;
  }

  /**
   * The live tables among {@code ids}, whoever asks, with what the caller may view.
   *
   * @param live every table that exists, by id, with its columns and declared constraints
   * @param viewable the ids of the tables the caller may view
   */
  record TableViews(Map<UUID, Table> live, Set<UUID> viewable) {}

  /**
   * The live tables among {@code ids}, read in one statement whoever asks, and the ids of those
   * the caller may view. An answer that must be the same for every caller is built from all of
   * them, and what the caller may not view is masked afterwards.
   */
  TableViews tableViews(final Access access, final Collection<UUID> ids) {
    return tableViews(access, repositories.apply(Entity.TABLE), ids.stream().distinct().toList());
  }

  private <T extends EntityInterface<?>> TableViews tableViews(
      final Access access, final EntityRepository<T> repository, final List<UUID> ids) {
    if (ids.isEmpty()) {
      return new TableViews(Map.of(), Set.of());
    }
    final List<T> tables =
        repository.get(
            access.uriInfo(), ids, fields(repository, TABLE_COUNT_FIELDS), Include.NON_DELETED);
    final Map<UUID, Table> live = new HashMap<>();
    tables.forEach(table -> live.put(table.getId(), (Table) table));
    final Set<UUID> viewable = new HashSet<>();
    viewableAmong(access, repository, tables).forEach(table -> viewable.add(table.getId()));
    return new TableViews(live, viewable);
  }

  /** The released definitions of one type that the caller may view, by id. */
  Map<UUID, EntityInterface<?>> viewable(
      final Access access, final String type, final List<? extends OntologyDefinition> released) {
    return authorizedBatch(access, repositories.apply(type), released);
  }

  private <T extends EntityInterface<?>> T hydratedAndAuthorized(
      final Access access,
      final EntityRepository<T> repository,
      final OntologyDefinition released,
      final MetadataOperation operation) {
    final T entity = repository.getEntityClass().cast(released);
    repository.setFieldsInBulk(ResourceContext.authorizationFields(repository), List.of(entity));
    permit(
        access.securityContext(),
        new OperationContext(repository.getEntityType(), operation),
        new ResourceContext<>(repository.getEntityType(), entity, repository));
    return entity;
  }

  private <T extends EntityInterface<?>> Map<UUID, EntityInterface<?>> authorizedBatch(
      final Access access,
      final EntityRepository<T> repository,
      final List<? extends OntologyDefinition> released) {
    final List<T> batch = released.stream().map(repository.getEntityClass()::cast).toList();
    // Every attribute a condition reads; setFieldsInBulk clears the fields it is not asked for.
    repository.setFieldsInBulk(ResourceContext.authorizationFields(repository), batch);
    final Map<UUID, EntityInterface<?>> viewable = new HashMap<>();
    int hidden = 0;
    for (final T entity : batch) {
      try {
        permit(
            access.securityContext(),
            new OperationContext(repository.getEntityType(), MetadataOperation.VIEW_BASIC),
            new ResourceContext<>(repository.getEntityType(), entity, repository));
        viewable.put(entity.getId(), entity);
      } catch (final AuthorizationException denied) {
        hidden++;
      }
    }
    logHidden("Released", repository.getEntityType(), hidden, batch.size());
    return viewable;
  }

  private <T extends EntityInterface<?>> void loadViewable(
      final Access access,
      final EntityRepository<T> repository,
      final List<UUID> ids,
      final Map<UUID, EntityInterface<?>> viewable,
      final Fields fields) {
    if (ids.isEmpty()) {
      return;
    }
    final List<T> entities = repository.get(access.uriInfo(), ids, fields, Include.NON_DELETED);
    viewableAmong(access, repository, entities)
        .forEach(entity -> viewable.put(entity.getId(), entity));
  }

  /** The entities of one batch that the caller may view. */
  private <T extends EntityInterface<?>> List<T> viewableAmong(
      final Access access, final EntityRepository<T> repository, final List<T> entities) {
    final var tags = BulkFieldHydrator.forTags(repository, entities);
    final List<T> viewable = new ArrayList<>();
    int hidden = 0;
    for (final T entity : entities) {
      try {
        permit(
            access.securityContext(),
            new OperationContext(repository.getEntityType(), MetadataOperation.VIEW_BASIC),
            new ResourceContext<>(repository.getEntityType(), entity, repository, tags));
        viewable.add(entity);
      } catch (final AuthorizationException denied) {
        hidden++;
      }
    }
    logHidden("Binding target", repository.getEntityType(), hidden, entities.size());
    return viewable;
  }

  private static void logHidden(
      final String what, final String type, final int hidden, final int total) {
    if (hidden > 0) {
      LOG.debug("{} of type {}: {} of {} are hidden from the reader", what, type, hidden, total);
    }
  }

  private <T extends EntityInterface<?>> T authorized(
      final Access access,
      final EntityRepository<T> repository,
      final UUID id,
      final MetadataOperation operation,
      final Include include) {
    final T entity = repository.get(access.uriInfo(), id, fields(repository), include, false);
    permit(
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
    permit(
        access.securityContext(),
        new OperationContext(repository.getEntityType(), operation),
        new ResourceContext<>(
            repository.getEntityType(), repository.getEntityClass().cast(entity), repository));
  }

  private static Fields fields(final EntityRepository<?> repository) {
    return fields(repository, Set.of());
  }

  private static Fields fields(final EntityRepository<?> repository, final Set<String> extra) {
    final var fieldNames =
        new HashSet<>(ResourceContext.authorizationFields(repository).getFieldList());
    fieldNames.addAll(extra);
    if (Entity.TABLE.equals(repository.getEntityType())) {
      fieldNames.add(Entity.FIELD_COLUMNS);
    }
    return new Fields(fieldNames);
  }
}
