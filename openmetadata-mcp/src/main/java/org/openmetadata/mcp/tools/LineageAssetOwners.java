package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import com.google.common.collect.Lists;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.mcp.tools.LineageEdgeFilter.Asset;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;

/**
 * The lineage assets owned by one of the named users or teams. Owners are read with each type's
 * bulk entity read, the way get_entity_details reads them, so an owner inherited from a schema or
 * database counts. Only nodes the caller can already see are read, so the filter never tells
 * whether some other user or team exists.
 */
final class LineageAssetOwners {

  // Bounds the entities held at once on a graph near the 10,000-node authorization limit.
  private static final int READ_CHUNK = 500;

  private LineageAssetOwners() {}

  /** The graph's nodes owned by any of {@code ownerNames}, which are lower-cased. */
  static Set<Asset> ownedBy(final Set<String> ownerNames, final EntityLineage lineage) {
    return ownerNames.isEmpty() || nullOrEmpty(lineage.getNodes())
        ? Set.of()
        : lookUp(ownerNames, lineage.getNodes());
  }

  private static Set<Asset> lookUp(
      final Set<String> ownerNames, final List<EntityReference> nodes) {
    final Map<String, List<UUID>> idsByType =
        nodes.stream()
            .filter(node -> hasOwners(node.getType()))
            .collect(
                Collectors.groupingBy(
                    EntityReference::getType,
                    Collectors.mapping(EntityReference::getId, Collectors.toList())));
    return idsByType.entrySet().stream()
        .flatMap(
            byType ->
                Lists.partition(byType.getValue(), READ_CHUNK).stream()
                    .flatMap(ids -> ownedIn(byType.getKey(), ids, ownerNames).stream()))
        .collect(Collectors.toUnmodifiableSet());
  }

  /** Soft-deleted endpoints stay in the lineage graph, so they are read too. */
  private static List<Asset> ownedIn(
      final String type, final List<UUID> ids, final Set<String> ownerNames) {
    final EntityRepository<?> repository = Entity.getEntityRepository(type);
    return repository.get(null, ids, repository.getFields(FIELD_OWNERS), Include.ALL).stream()
        .filter(entity -> isOwnedByAny(entity, ownerNames))
        .map(entity -> new Asset(type, entity.getFullyQualifiedName()))
        .toList();
  }

  private static boolean isOwnedByAny(
      final EntityInterface<?> entity, final Set<String> ownerNames) {
    return listOrEmpty(entity.getOwners()).stream()
        .anyMatch(owner -> ownerNames.contains(owner.getName().toLowerCase(Locale.ROOT)));
  }

  /** A type with no owners field, or no repository, owns nothing. */
  private static boolean hasOwners(final String type) {
    return Entity.hasEntityRepository(type)
        && !Entity.isTimeSeriesEntity(type)
        && Entity.entityHasField(type, FIELD_OWNERS);
  }
}
