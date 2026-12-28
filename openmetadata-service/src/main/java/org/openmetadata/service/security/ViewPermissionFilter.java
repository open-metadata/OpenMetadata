package org.openmetadata.service.security;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.policyevaluator.BulkFieldHydrator;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Decides which of many entity references the caller may {@link MetadataOperation#VIEW_BASIC}, for
 * responses that mix entities the caller asked about with others they did not: lineage neighbours,
 * activity feeds, the rows of a CSV export.
 *
 * <p>Each reference is checked with the same {@code authorize} call a direct read gets, so a
 * decision here can never diverge from one on the entity itself. {@code authorize} rather than
 * {@code getPermission}: the latter evaluates every {@link MetadataOperation}, re-running each
 * policy condition per operation, to answer one yes/no - and it reports a conditional rule as
 * CONDITIONAL_ALLOW, which a filter must not read as "allowed".
 *
 * <p><b>Cost.</b> {@code DefaultAuthorizer.authorize} resolves the entity before any policy runs
 * (its reviewer check reads it), so a lazily-built {@code ResourceContext} per reference would be an
 * N+1 of entity loads. References are therefore bucketed by type, loaded one batch per type with
 * exactly the fields authorization reads, and handed to the pre-resolved {@code ResourceContext} so
 * the authorizer re-fetches nothing. Tags have unbounded cardinality and are excluded from that set,
 * so they are batch-loaded through a {@link BulkFieldHydrator} the first time a policy actually
 * reads them - a deployment with no tag conditions never pays for them.
 *
 * <p><b>Failure is closed.</b> Denied references and references whose check throws are both
 * treated as not viewable. Admins are not exempted here; callers that know the subject skip the
 * filter for them.
 */
@Slf4j
public class ViewPermissionFilter {
  private static final List<MetadataOperation> VIEW_BASIC_ONLY =
      List.of(MetadataOperation.VIEW_BASIC);

  private final Authorizer authorizer;

  public ViewPermissionFilter(Authorizer authorizer) {
    this.authorizer = authorizer;
  }

  /** Ids of the {@code references} the caller may view. Never throws. */
  public Set<UUID> viewableIds(SecurityContext securityContext, List<EntityReference> references) {
    return viewableIds(requestCheck(securityContext, MetadataOperation.VIEW_BASIC), references);
  }

  /** Ids of the {@code references} the caller may perform {@code operation} on. Never throws. */
  public Set<UUID> viewableIds(
      SecurityContext securityContext,
      MetadataOperation operation,
      List<EntityReference> references) {
    return viewableIds(requestCheck(securityContext, operation), references);
  }

  /** Ids permitted for every operation required by the requested projection. */
  public Set<UUID> viewableIds(
      SecurityContext context,
      List<MetadataOperation> operations,
      List<EntityReference> references) {
    return viewableIds(
        requestCheck(context, operations.toArray(MetadataOperation[]::new)), references);
  }

  /**
   * Ids of the {@code references} {@code userName} may perform {@code operation} on, for work that
   * runs without the request's security context (e.g. an asynchronous export). Never throws.
   */
  public Set<UUID> viewableIds(
      String userName, MetadataOperation operation, List<EntityReference> references) {
    AccessCheck check =
        (reference, resource) ->
            authorizer.authorizeActor(
                ChangeActor.recorded(userName, null),
                new OperationContext(reference.getType(), operation),
                resource);
    return viewableIds(check, references);
  }

  /**
   * Ids among {@code references} the caller may not view, checked in one batch per target type
   * where a row-dependent rule could refuse a view.
   */
  public Set<UUID> hiddenIds(SecurityContext securityContext, List<EntityReference> references) {
    return hiddenIds(
        DefaultAuthorizer.getSubjectContext(securityContext),
        requestCheck(securityContext, MetadataOperation.VIEW_BASIC),
        references);
  }

  /** Whether the caller could be refused a view of one entity of {@code types} and not another. */
  public static boolean mayHide(SecurityContext securityContext, Collection<String> types) {
    SubjectContext subject = DefaultAuthorizer.getSubjectContext(securityContext);
    return types.stream()
        .anyMatch(type -> RowDecisionGate.mayDiffer(subject, type, VIEW_BASIC_ONLY));
  }

  /**
   * {@link #hiddenIds(SecurityContext, List)} for the author of a write, which a repository decides
   * without the request. An author that does not resolve to a user is refused.
   */
  public Set<UUID> hiddenIds(ChangeActor actor, List<EntityReference> references) {
    AccessCheck check =
        (reference, resource) ->
            authorizer.authorizeActor(
                actor,
                new OperationContext(reference.getType(), MetadataOperation.VIEW_BASIC),
                resource);
    return hiddenIds(subjectOf(actor), check, references);
  }

  /**
   * Whether the author of a write is an admin, from whom no reference is hidden. An author that
   * does not resolve to a user is refused.
   */
  public static boolean isAdmin(ChangeActor actor) {
    return subjectOf(actor).isAdmin();
  }

  private static SubjectContext subjectOf(ChangeActor actor) {
    try {
      return SubjectContext.getSubjectContext(actor.userName(), actor.impersonatedBy());
    } catch (EntityNotFoundException e) {
      throw new AuthorizationException(
          "The author of the write, " + actor.userName() + ", is not a user", e);
    }
  }

  private Set<UUID> hiddenIds(
      SubjectContext subject, AccessCheck check, List<EntityReference> references) {
    Map<String, Boolean> typeMayDiffer = new HashMap<>();
    List<EntityReference> toCheck =
        references.stream()
            .filter(
                ref ->
                    ref.getType() != null
                        && ref.getId() != null
                        && typeMayDiffer.computeIfAbsent(
                            ref.getType(),
                            type -> RowDecisionGate.mayDiffer(subject, type, VIEW_BASIC_ONLY)))
            .toList();
    Set<UUID> hidden = new HashSet<>();
    if (!toCheck.isEmpty()) {
      Set<UUID> viewable = viewableIds(check, toCheck);
      toCheck.stream()
          .map(EntityReference::getId)
          .filter(id -> !viewable.contains(id))
          .forEach(hidden::add);
    }
    return hidden;
  }

  /** Whether the caller may view one reference. Never throws; anything but a clear allow denies. */
  public boolean canView(SecurityContext securityContext, EntityReference reference) {
    return reference != null
        && reference.getType() != null
        && authorizeQuietly(
            requestCheck(securityContext, MetadataOperation.VIEW_BASIC), reference, null);
  }

  /**
   * The {@code rows} the caller may read with every one of {@code operations}, in order. Each row
   * must carry at least {@link ResourceContext#authorizationFields}; tags are batch-loaded into the
   * rows only if a policy reads them. Never throws; a row whose check fails is left out.
   */
  public <T extends EntityInterface<?>> List<T> retainPermitted(
      SecurityContext securityContext,
      String entityType,
      EntityRepository<T> repository,
      List<T> rows,
      List<MetadataOperation> operations) {
    if (rows.isEmpty()) {
      return rows;
    }
    AccessCheck check = requestCheck(securityContext, operations.toArray(MetadataOperation[]::new));
    BulkFieldHydrator hydrator = tagHydrator(repository, rows);
    return SubjectCache.withOwnerTeamPoliciesShared(
        () -> {
          List<T> permitted = new ArrayList<>(rows.size());
          for (T row : rows) {
            ResourceContext<T> context =
                new ResourceContext<>(entityType, row, repository, hydrator);
            if (authorizeQuietly(
                check, new EntityReference().withId(row.getId()).withType(entityType), context)) {
              permitted.add(row);
            }
          }
          return permitted;
        });
  }

  /**
   * Whether the caller may perform {@code operations} on {@code resource} as {@code context}
   * describes it, for a row whose item endpoint authorizes it through another entity, as a test
   * case is authorized through the table it tests. Never throws; anything but a clear allow denies.
   */
  public boolean isPermitted(
      SecurityContext securityContext,
      String resource,
      List<MetadataOperation> operations,
      ResourceContextInterface context) {
    return authorizeQuietly(
        requestCheck(securityContext, operations.toArray(MetadataOperation[]::new)),
        new EntityReference().withType(resource),
        context);
  }

  /**
   * Whether the caller passes {@code requests} as an item endpoint authorized with {@link
   * AuthorizationLogic#ANY} decides them, for a row whose endpoint accepts any of several grants,
   * as a test case result or incident is read through its test case or the entity it tests. The
   * requests are built inside the check, so a row whose authorization context cannot be resolved
   * is denied too. Never throws; anything but a clear allow denies.
   */
  public boolean isPermittedAny(
      final SecurityContext securityContext, final Supplier<List<AuthRequest>> requests) {
    boolean permitted = false;
    try {
      authorizer.authorizeRequests(securityContext, requests.get(), AuthorizationLogic.ANY);
      permitted = true;
    } catch (RuntimeException e) {
      LOG.debug("Hiding row: {}", e.getMessage());
    }
    return permitted;
  }

  private Set<UUID> viewableIds(AccessCheck check, List<EntityReference> references) {
    return SubjectCache.withOwnerTeamPoliciesShared(
        () -> {
          Set<UUID> viewable = new HashSet<>();
          bucketByType(references)
              .forEach((type, refs) -> addViewableFromBucket(check, type, refs, viewable));
          return viewable;
        });
  }

  // OperationContext is stateful - it drops operations as they are satisfied - so each decision
  // needs its own.
  private AccessCheck requestCheck(
      SecurityContext securityContext, MetadataOperation... operations) {
    return (reference, resource) ->
        authorizer.authorize(
            securityContext, new OperationContext(reference.getType(), operations), resource);
  }

  /** One batch load and one hydrator per entity type, so cost scales with types, not references. */
  private <T extends EntityInterface<?>> void addViewableFromBucket(
      AccessCheck check, String entityType, List<EntityReference> refs, Set<UUID> viewable) {
    EntityRepository<T> repository = repositoryOrNull(entityType);
    if (repository == null) {
      return;
    }
    List<T> entities = loadForAuthorization(repository, entityType, refs);
    BulkFieldHydrator hydrator = tagHydrator(repository, entities);
    for (T entity : entities) {
      ResourceContext<T> context = new ResourceContext<>(entityType, entity, repository, hydrator);
      if (authorizeQuietly(check, entity.getEntityReference(), context)) {
        viewable.add(entity.getId());
      }
    }
  }

  private <T extends EntityInterface<?>> BulkFieldHydrator tagHydrator(
      EntityRepository<T> repository, List<T> entities) {
    return BulkFieldHydrator.forTags(repository, entities);
  }

  @SuppressWarnings("unchecked")
  private <T extends EntityInterface<?>> EntityRepository<T> repositoryOrNull(String entityType) {
    EntityRepository<T> repository = null;
    try {
      repository = (EntityRepository<T>) Entity.getEntityRepository(entityType);
    } catch (RuntimeException e) {
      // No repository means no decision for the whole bucket, so none of its references survive.
      LOG.warn("Hiding all '{}' references: no repository: {}", entityType, e.getMessage());
    }
    return repository;
  }

  private <T extends EntityInterface<?>> List<T> loadForAuthorization(
      EntityRepository<T> repository, String entityType, List<EntityReference> refs) {
    List<T> entities = List.of();
    List<UUID> ids = refs.stream().map(EntityReference::getId).filter(Objects::nonNull).toList();
    try {
      // Include.ALL: a soft-deleted entity still needs its policy evaluated rather than resolving
      // to nothing and re-entering the unloaded-attribute failure mode.
      List<T> loaded =
          repository.get(null, ids, ResourceContext.authorizationFields(repository), Include.ALL);
      entities = loaded == null ? List.of() : loaded;
    } catch (RuntimeException e) {
      LOG.warn(
          "Hiding all '{}' references: authorization load failed: {}", entityType, e.getMessage());
    }
    return entities;
  }

  /**
   * Broad on purpose, against the usual no-catch-RuntimeException rule: this is a fail-closed
   * security decision, and one malformed reference - a null type reaching a {@code @NonNull}
   * parameter, a bad SpEL condition in a policy - must hide that reference rather than fail the
   * caller's request.
   */
  private boolean authorizeQuietly(
      AccessCheck check, EntityReference reference, ResourceContextInterface resolved) {
    boolean viewable = false;
    try {
      check.authorize(reference, resolved != null ? resolved : lazyContext(reference));
      viewable = true;
    } catch (RuntimeException e) {
      LOG.debug("Hiding reference {}: {}", reference.getId(), e.getMessage());
    }
    return viewable;
  }

  @FunctionalInterface
  private interface AccessCheck {
    void authorize(EntityReference reference, ResourceContextInterface resource);
  }

  private static ResourceContext<?> lazyContext(EntityReference reference) {
    return new ResourceContext<>(
        reference.getType(), reference.getId(), reference.getFullyQualifiedName());
  }

  private static Map<String, List<EntityReference>> bucketByType(List<EntityReference> refs) {
    Map<String, List<EntityReference>> byType = new LinkedHashMap<>();
    for (EntityReference ref : refs) {
      if (ref != null && ref.getType() != null && ref.getId() != null) {
        byType.computeIfAbsent(ref.getType(), key -> new ArrayList<>()).add(ref);
      }
    }
    byType.replaceAll((type, typed) -> new ArrayList<>(new LinkedHashSet<>(typed)));
    return byType;
  }
}
