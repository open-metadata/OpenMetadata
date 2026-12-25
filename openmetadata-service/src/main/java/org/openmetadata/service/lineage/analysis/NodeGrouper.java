package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.lineage.ArchitectureLayer;
import org.openmetadata.schema.api.lineage.LineageSettings;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.OverviewGroup;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.GroupedContainer;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.GroupedNode;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.util.FullyQualifiedName;

/** Tells which groups of an overview an asset belongs to. */
interface NodeGrouper {
  int[] groupsOf(LineageNode node);

  /** Whether an entity of this type is itself one of the groups. */
  boolean isGroup(String entityType);

  static NodeGrouper by(final OverviewBy by, final OverviewGrouping grouping) {
    return switch (by) {
      case SERVICE -> new ByService(grouping);
      case DOMAIN -> new ByDomain(grouping);
      case DATA_PRODUCT -> new ByDataProduct(grouping);
      case ARCHITECTURE_LAYER -> new ByLayer(grouping);
    };
  }

  static OverviewGroup entityGroup(final EntityReference entity) {
    return new OverviewGroup()
        .withKey(entity.getId().toString())
        .withEntity(entity)
        .withName(entity.getDisplayName() == null ? entity.getName() : entity.getDisplayName());
  }

  /** An asset's service is the first part of its name. A service stands for itself. */
  final class ByService implements NodeGrouper {
    private static final Map<String, String> SERVICE_TYPES = serviceTypes();

    private final OverviewGrouping grouping;
    private final Map<String, int[]> found = new HashMap<>();

    ByService(final OverviewGrouping grouping) {
      this.grouping = grouping;
    }

    private static Map<String, String> serviceTypes() {
      final Map<String, String> types = new HashMap<>();
      for (final String service : Entity.getServiceEntityTypes()) {
        types.put(service, service);
        AssetContainers.typesInside(service).forEach(asset -> types.put(asset, service));
      }
      return types;
    }

    @Override
    public boolean isGroup(final String entityType) {
      return Entity.getServiceEntityTypes().contains(entityType);
    }

    @Override
    public int[] groupsOf(final LineageNode node) {
      final String serviceType = SERVICE_TYPES.get(node.entityType());
      return serviceType == null
          ? OverviewGrouping.NO_GROUP
          : found.computeIfAbsent(
              serviceType + ' ' + FullyQualifiedName.split(node.fqn())[0],
              key -> group(serviceType, FullyQualifiedName.split(node.fqn())[0]));
    }

    private int[] group(final String serviceType, final String fqn) {
      final EntityInterface<?> service =
          Entity.findEntityByNameOrNull(serviceType, fqn, Include.ALL);
      final OverviewGroup group =
          service == null
              ? new OverviewGroup().withKey(serviceType + ' ' + fqn).withName(fqn)
              : entityGroup(service.getEntityReference());
      return new int[] {grouping.numberOf(group)};
    }
  }

  /** The groups that hold an asset themselves, by the asset's key. */
  static Map<Integer, List<UUID>> holding(final String groupType) {
    return Entity.getCollectionDAO()
        .lineageNodeDAO()
        .groupedBy(groupType, Relationship.HAS.ordinal())
        .stream()
        .collect(groupingBy(GroupedNode::nodeKey, mapping(GroupedNode::groupId, toList())));
  }

  final class ByDataProduct implements NodeGrouper {
    private final EntityGroups products;
    private final Map<Integer, List<UUID>> own = holding(Entity.DATA_PRODUCT);

    ByDataProduct(final OverviewGrouping grouping) {
      this.products = new EntityGroups(Entity.DATA_PRODUCT, grouping);
    }

    @Override
    public boolean isGroup(final String entityType) {
      return Entity.DATA_PRODUCT.equals(entityType);
    }

    @Override
    public int[] groupsOf(final LineageNode node) {
      return Entity.DATA_PRODUCT.equals(node.entityType())
          ? products.numbersOf(List.of(node.entityId()))
          : products.numbersOf(own.getOrDefault(node.nodeKey(), List.of()));
    }
  }

  /** An asset without a domain of its own is in that of the nearest schema, database or service. */
  final class ByDomain implements NodeGrouper {
    private record Container(Set<String> typesInside, List<UUID> domains) {}

    private final EntityGroups domains;
    private final Map<Integer, List<UUID>> own = holding(Entity.DOMAIN);
    private final Map<String, List<Container>> containers = new HashMap<>();

    ByDomain(final OverviewGrouping grouping) {
      this.domains = new EntityGroups(Entity.DOMAIN, grouping);
      Entity.getCollectionDAO()
          .lineageNodeDAO()
          .containersIn(Entity.DOMAIN, Relationship.HAS.ordinal(), AssetContainers.types())
          .stream()
          .collect(groupingBy(GroupedContainer::containerType))
          .forEach(this::addContainers);
    }

    private void addContainers(final String type, final List<GroupedContainer> held) {
      final Map<UUID, List<UUID>> domainsOf =
          held.stream()
              .collect(
                  groupingBy(
                      GroupedContainer::containerId, mapping(GroupedContainer::groupId, toList())));
      Entity.getEntityReferencesByIds(type, new ArrayList<>(domainsOf.keySet()), Include.ALL)
          .forEach(
              container ->
                  containers
                      .computeIfAbsent(
                          FullyQualifiedName.buildHash(container.getFullyQualifiedName()),
                          key -> new ArrayList<>())
                      .add(
                          new Container(
                              AssetContainers.typesInside(type),
                              domainsOf.get(container.getId()))));
    }

    @Override
    public boolean isGroup(final String entityType) {
      return Entity.DOMAIN.equals(entityType);
    }

    @Override
    public int[] groupsOf(final LineageNode node) {
      final List<UUID> itself =
          Entity.DOMAIN.equals(node.entityType())
              ? List.of(node.entityId())
              : own.getOrDefault(node.nodeKey(), List.of());
      return domains.numbersOf(itself.isEmpty() ? inherited(node) : itself);
    }

    private List<UUID> inherited(final LineageNode node) {
      List<UUID> found = List.of();
      String hash = node.fqnHash();
      while (found.isEmpty() && hash.contains(".")) {
        hash = hash.substring(0, hash.lastIndexOf('.'));
        found =
            containers.getOrDefault(hash, List.of()).stream()
                .filter(container -> container.typesInside().contains(node.entityType()))
                .flatMap(container -> container.domains().stream())
                .toList();
      }
      return found;
    }
  }

  /** The first layer whose patterns or tags match an asset is its layer. */
  final class ByLayer implements NodeGrouper {
    private record Layer(int[] group, List<Pattern> patterns, Set<Integer> tagged) {}

    private final List<Layer> layers = new ArrayList<>();

    ByLayer(final OverviewGrouping grouping) {
      final LineageSettings settings =
          SettingsCache.getSetting(SettingsType.LINEAGE_SETTINGS, LineageSettings.class);
      for (final ArchitectureLayer layer : listOrEmpty(settings.getArchitectureLayers())) {
        final int number =
            grouping.numberOf(
                new OverviewGroup().withKey(layer.getName()).withName(layer.getName()));
        layers.add(
            new Layer(
                new int[] {number},
                listOrEmpty(layer.getFqnPatterns()).stream().map(ByLayer::pattern).toList(),
                tagged(listOrEmpty(layer.getTags()))));
      }
    }

    private static Pattern pattern(final String glob) {
      final StringBuilder regex = new StringBuilder();
      for (final char symbol : glob.toCharArray()) {
        switch (symbol) {
          case '*' -> regex.append(".*");
          case '?' -> regex.append('.');
          default -> regex.append(Pattern.quote(String.valueOf(symbol)));
        }
      }
      return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    }

    private static Set<Integer> tagged(final List<String> tags) {
      return tags.isEmpty()
          ? Set.of()
          : Entity.getCollectionDAO()
              .lineageNodeDAO()
              .tagged(tags.stream().map(FullyQualifiedName::buildHash).toList())
              .stream()
              .collect(Collectors.toSet());
    }

    @Override
    public boolean isGroup(final String entityType) {
      return false;
    }

    @Override
    public int[] groupsOf(final LineageNode node) {
      return layers.stream()
          .filter(
              layer ->
                  layer.tagged().contains(node.nodeKey())
                      || layer.patterns().stream()
                          .anyMatch(pattern -> pattern.matcher(node.fqn()).matches()))
          .findFirst()
          .map(Layer::group)
          .orElse(OverviewGrouping.NO_GROUP);
    }
  }

  /** Numbers the groups of one type of entity as they turn up. */
  final class EntityGroups {
    private static final int GONE = -1;

    private final String type;
    private final OverviewGrouping grouping;
    private final Map<UUID, Integer> numbers = new HashMap<>();

    EntityGroups(final String type, final OverviewGrouping grouping) {
      this.type = type;
      this.grouping = grouping;
    }

    int[] numbersOf(final List<UUID> ids) {
      return ids.stream()
          .distinct()
          .mapToInt(id -> numbers.computeIfAbsent(id, this::number))
          .filter(number -> number != GONE)
          .toArray();
    }

    private int number(final UUID id) {
      return Entity.getEntityReferencesByIds(type, List.of(id), Include.NON_DELETED).stream()
          .findFirst()
          .map(entity -> grouping.numberOf(entityGroup(entity)))
          .orElse(GONE);
    }
  }
}
