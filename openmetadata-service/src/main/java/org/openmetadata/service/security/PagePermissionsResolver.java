package org.openmetadata.service.security;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.policyevaluator.BulkFieldHydrator;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

/**
 * Resolves each row's {@link ResourcePermission} for one page of a list response.
 *
 * <p>The rows the page returns are serialized as they were loaded, so the entities the decision
 * reads are loaded separately with exactly the attributes authorization needs ({@link
 * ResourceContext#authorizationFields}). Hydrating the response rows instead would add owners and
 * domains to JSON the caller never asked for.
 *
 * <p>One batch load plus one {@link BulkFieldHydrator} per page keeps the cost proportional to
 * pages rather than rows, mirroring {@code LineagePermissionFilter}, which solved the same N+1 for
 * lineage nodes. A row the batch could not resolve falls back to the lazy per-id context so the map
 * always describes every row the page returned.
 */
public final class PagePermissionsResolver {

  private PagePermissionsResolver() {}

  public static <T extends EntityInterface<?>> Map<String, ResourcePermission> resolve(
      Authorizer authorizer,
      SecurityContext securityContext,
      String entityType,
      EntityRepository<T> repository,
      List<T> page) {
    return resolveByIds(authorizer, securityContext, entityType, repository, idsOf(page));
  }

  /**
   * The caller's permissions on each of {@code ids}, for a page whose rows refer to entities of
   * {@code entityType} rather than being them (an incident and its test case, for example). Null
   * and repeated ids are skipped. The user passed to the authorizer is {@code null}, as {@code
   * GET /v1/permissions} passes it for the caller's own permissions: the caller's subject context
   * is used as is, with no name lookup that could fail or drop an active persona.
   */
  public static <T extends EntityInterface<?>> Map<String, ResourcePermission> resolveByIds(
      Authorizer authorizer,
      SecurityContext securityContext,
      String entityType,
      EntityRepository<T> repository,
      List<UUID> ids) {
    List<UUID> distinctIds = distinctIds(ids);
    Map<String, ResourcePermission> permissions = new LinkedHashMap<>();
    if (!distinctIds.isEmpty()) {
      Map<UUID, T> resolved = loadForAuthorization(repository, distinctIds);
      BulkFieldHydrator hydrator = tagHydrator(repository, resolved.values());
      for (UUID id : distinctIds) {
        ResourceContext<T> context =
            contextFor(entityType, repository, resolved.get(id), id, hydrator);
        permissions.put(id.toString(), authorizer.getPermission(securityContext, null, context));
      }
    }
    return permissions;
  }

  private static List<UUID> distinctIds(List<UUID> ids) {
    return listOrEmpty(ids).stream().filter(Objects::nonNull).distinct().toList();
  }

  private static <T extends EntityInterface<?>> List<UUID> idsOf(List<T> page) {
    return listOrEmpty(page).stream().map(EntityInterface<?>::getId).toList();
  }

  /**
   * Include.ALL: a soft-deleted row still needs its policy evaluated rather than resolving to
   * nothing and leaving every conditional rule reading an absent attribute.
   */
  private static <T extends EntityInterface<?>> Map<UUID, T> loadForAuthorization(
      EntityRepository<T> repository, List<UUID> ids) {
    List<T> entities =
        repository.get(null, ids, ResourceContext.authorizationFields(repository), Include.ALL);
    if (entities == null) {
      return Map.of();
    }
    return entities.stream()
        .collect(
            Collectors.toMap(
                EntityInterface<?>::getId, entity -> entity, (first, second) -> first));
  }

  private static <T extends EntityInterface<?>> BulkFieldHydrator tagHydrator(
      EntityRepository<T> repository, Collection<T> entities) {
    return BulkFieldHydrator.forTags(repository, entities);
  }

  private static <T extends EntityInterface<?>> ResourceContext<T> contextFor(
      String entityType,
      EntityRepository<T> repository,
      T resolved,
      UUID id,
      BulkFieldHydrator hydrator) {
    return resolved != null
        ? new ResourceContext<>(entityType, resolved, repository, hydrator)
        : new ResourceContext<>(entityType, id, null);
  }
}
