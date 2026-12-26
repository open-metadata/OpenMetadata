package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.DATA_PRODUCT;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;

import com.google.common.collect.Lists;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.handlers.DomainSyncHandler;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.LineageDomainRollups;
import org.openmetadata.service.util.LineageDomainRollups.DomainMove;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Keeps Context Center content in the domain of the folder or article that holds it. The domain is
 * written when an item is created or moved, never inherited on read, so content without a domain
 * stays open to everyone (ADR:2026-12-24-context-center-content-takes-its-containers-domain).
 */
final class ContainerDomains {
  private static final int WRITE_BATCH_SIZE = 500;
  private static final Set<String> CONTAINER_TYPES =
      Set.of(
          KnowledgePageRepository.KNOWLEDGE_PAGE_ENTITY,
          FolderRepository.FOLDER_ENTITY,
          ContextFileRepository.CONTEXT_FILE_ENTITY);
  private static final List<ContainedType> CONTAINED_TYPES =
      List.of(
          new ContainedType(KnowledgePageRepository.KNOWLEDGE_PAGE_ENTITY, Relationship.CONTAINS),
          new ContainedType(FolderRepository.FOLDER_ENTITY, Relationship.CONTAINS),
          new ContainedType(ContextFileRepository.CONTEXT_FILE_ENTITY, Relationship.CONTAINS),
          new ContainedType(Entity.CONTEXT_MEMORY, Relationship.APPLIED_TO));

  private final CollectionDAO daoCollection;
  private final SearchRepository searchRepository;

  private record ContainedType(String type, Relationship relation) {}

  ContainerDomains(CollectionDAO daoCollection, SearchRepository searchRepository) {
    this.daoCollection = daoCollection;
    this.searchRepository = searchRepository;
  }

  /** Puts {@code item} in its container's domains; a container without one leaves it as it is. */
  static void assign(EntityInterface<?> item, EntityReference container) {
    if (container != null) {
      EntityInterface<?> stored = Entity.getEntity(container, FIELD_DOMAINS, Include.ALL);
      List<EntityReference> domains = listOrEmpty(stored.getDomains());
      if (!domains.isEmpty()) {
        item.setDomains(new ArrayList<>(domains));
      }
    }
  }

  /**
   * Moves what {@code updated} holds, at any depth, along with it. An item follows while it holds
   * the domains its container held: one with no domain, or with a domain of its own, stays as it is
   * and so does everything below it. Clearing the container's domain moves nothing, because it would
   * open the whole subtree to everyone.
   */
  void moveContents(EntityInterface<?> original, EntityInterface<?> updated, ChangeActor actor) {
    EntityReference container = original.getEntityReference();
    DomainMove move =
        new DomainMove(
            container, listOrEmpty(original.getDomains()), listOrEmpty(updated.getDomains()));
    if (takesContentsAlong(move)) {
      List<EntityReference> moved = new ArrayList<>(moveContents(move));
      moved.add(container);
      dataProducts().detachDataProductsOutsideDomains(moved, actor);
      keepStoredDataProducts(updated);
    }
  }

  /** As above, for containers a data product took to its new domains, which are stored already. */
  void moveContents(List<DomainMove> moves, ChangeActor actor) {
    List<EntityReference> moved =
        moves.stream()
            .filter(move -> CONTAINER_TYPES.contains(move.entity().getType()))
            .filter(ContainerDomains::takesContentsAlong)
            .flatMap(move -> moveContents(move).stream())
            .toList();
    if (!moved.isEmpty()) {
      dataProducts().detachDataProductsOutsideDomains(moved, actor);
    }
  }

  private static boolean takesContentsAlong(DomainMove move) {
    Set<UUID> held = idsOf(move.before());
    return !held.isEmpty() && !move.after().isEmpty() && !held.equals(idsOf(move.after()));
  }

  private List<EntityReference> moveContents(DomainMove move) {
    List<EntityReference> following = contentsHolding(move.entity(), idsOf(move.before()));
    if (!following.isEmpty()) {
      storeMove(following, move.before(), move.after());
      indexMove(following, move.before(), move.after());
      PostCommitActionQueue.runOrDefer(() -> syncDependents(following));
    }
    return following;
  }

  /**
   * The contents are moved without an update event of their own, which is what moves the tasks,
   * announcements and conversations about an entity. A folder can hold thousands of articles, so
   * nobody waits for it, and each gets the domains it holds by then. One deleted since has none to
   * give, and nothing may be written as open to everyone for it.
   */
  private static void syncDependents(List<EntityReference> moved) {
    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.BULK_ASSET_OPERATION,
            "domains of what is about " + moved.size() + " moved items",
            () -> {
              Map<UUID, List<EntityReference>> domains = LineageDomainRollups.domainsHeldBy(moved);
              moved.stream()
                  .filter(item -> domains.containsKey(item.getId()))
                  .forEach(
                      item ->
                          DomainSyncHandler.syncDependents(
                              item.getId(), item.getType(), domains.get(item.getId())));
            });
  }

  // The write caches and returns updated, which still names the data products just detached.
  private static void keepStoredDataProducts(EntityInterface<?> updated) {
    if (!listOrEmpty(updated.getDataProducts()).isEmpty()) {
      String type = updated.getEntityReference().getType();
      updated.setDataProducts(
          Entity.getEntityRepository(type).getDataProducts(updated.getId(), type));
    }
  }

  private List<EntityReference> contentsHolding(EntityReference container, Set<UUID> domainIds) {
    Set<UUID> seen = new HashSet<>(Set.of(container.getId()));
    List<EntityReference> found = new ArrayList<>();
    List<EntityReference> level = List.of(container);
    while (!level.isEmpty()) {
      List<EntityReference> contents =
          contentsOf(level).stream().filter(item -> seen.add(item.getId())).toList();
      Map<UUID, List<EntityReference>> domains = LineageDomainRollups.domainsHeldBy(contents);
      level =
          contents.stream()
              .filter(item -> idsOf(domains.get(item.getId())).equals(domainIds))
              .toList();
      found.addAll(level);
    }
    return found;
  }

  // Archived contents move too: restored later, they must not come back in the old domain.
  private List<EntityReference> contentsOf(List<EntityReference> containers) {
    List<String> ids = containers.stream().map(item -> item.getId().toString()).toList();
    List<EntityReference> contents = new ArrayList<>();
    for (ContainedType contained : CONTAINED_TYPES) {
      List<UUID> containedIds =
          daoCollection
              .relationshipDAO()
              .findToBatch(ids, contained.relation().ordinal(), contained.type(), Include.ALL)
              .stream()
              .map(edge -> UUID.fromString(edge.getToId()))
              .distinct()
              .toList();
      if (!containedIds.isEmpty()) {
        contents.addAll(
            Entity.getEntityReferencesByIds(contained.type(), containedIds, Include.ALL));
      }
    }
    return contents;
  }

  private void storeMove(
      List<EntityReference> items, List<EntityReference> before, List<EntityReference> after) {
    items.stream()
        .collect(
            Collectors.groupingBy(
                EntityReference::getType,
                Collectors.mapping(EntityReference::getId, Collectors.toList())))
        .forEach(
            (type, ids) ->
                Lists.partition(ids, WRITE_BATCH_SIZE)
                    .forEach(batch -> storeMove(type, batch, before, after)));
    List<DomainMove> moves =
        items.stream().map(item -> new DomainMove(item, before, after)).toList();
    LineageDomainRollups.move(moves);
    mirrorInGraph(moves);
    items.forEach(
        item ->
            EntityRepository.invalidateCacheForEntity(
                item.getType(), item.getId(), item.getFullyQualifiedName()));
  }

  private void storeMove(
      String type, List<UUID> ids, List<EntityReference> before, List<EntityReference> after) {
    int has = Relationship.HAS.ordinal();
    for (EntityReference domain : before) {
      daoCollection
          .relationshipDAO()
          .bulkRemoveToRelationship(domain.getId(), ids, DOMAIN, type, has);
    }
    for (EntityReference domain : after) {
      daoCollection
          .relationshipDAO()
          .bulkInsertToRelationship(domain.getId(), ids, DOMAIN, type, has);
    }
  }

  /**
   * The graph holds an item's domains twice: on the item, and as an edge from each domain, whose
   * rows a bulk write changed. Both are read from the database once the move is committed.
   */
  static void mirrorInGraph(List<DomainMove> moves) {
    if (RdfUpdater.isEnabled()) {
      RdfUpdater.refreshRelationships(
          moves.stream().flatMap(ContainerDomains::domainEdges).distinct().toList());
      RdfUpdater.refreshEntities(moves.stream().map(DomainMove::entity).toList());
    }
  }

  private static Stream<EntityRelationship> domainEdges(DomainMove move) {
    return Stream.concat(move.before().stream(), move.after().stream())
        .map(
            domain ->
                new EntityRelationship()
                    .withFromId(domain.getId())
                    .withFromEntity(DOMAIN)
                    .withToId(move.entity().getId())
                    .withToEntity(move.entity().getType())
                    .withRelationshipType(Relationship.HAS));
  }

  private void indexMove(
      List<EntityReference> items, List<EntityReference> before, List<EntityReference> after) {
    if (searchRepository != null) {
      List<String> oldFqns = before.stream().map(EntityReference::getFullyQualifiedName).toList();
      for (List<EntityReference> batch : Lists.partition(items, WRITE_BATCH_SIZE)) {
        List<UUID> ids = batch.stream().map(EntityReference::getId).toList();
        searchRepository.updateAssetDomainsByIds(ids, oldFqns, after);
        searchRepository.propagateInheritedDomainsToChildren(List.copyOf(batch), after);
      }
    }
  }

  private static DataProductRepository dataProducts() {
    return (DataProductRepository) Entity.getEntityRepository(DATA_PRODUCT);
  }

  private static Set<UUID> idsOf(List<EntityReference> references) {
    return listOrEmpty(references).stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
