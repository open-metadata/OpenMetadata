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

package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.entityRelationship.EsEntityRelationshipData;
import org.openmetadata.schema.api.entityRelationship.RelationshipRef;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.entityRelationship.SearchSchemaEntityRelationshipResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LayerPaging;
import org.openmetadata.schema.type.entityRelationship.NodeInformation;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Cuts an entity relationship graph down to the assets the caller can view.
 *
 * <p>Authorizing the table or schema a graph starts from authorizes only that asset. The related
 * nodes are search documents of other assets, so they are checked one by one:
 *
 * <ul>
 *   <li>a node the caller cannot view is removed, and so is every node reachable from a root only
 *       through one;
 *   <li>an edge is kept only when both of its ends are kept;
 *   <li>a node that cannot be identified has no decision and is not returned.
 * </ul>
 *
 * <p>Decisions come from {@link ViewPermissionFilter}, which fails closed. Admins see everything.
 */
public class EntityRelationshipPermissionFilter {
  private static final String ID = "id";
  private static final String ENTITY_TYPE = "entityType";
  private static final String TYPE = "type";
  private static final String UPSTREAM_RELATIONSHIPS = "upstreamEntityRelationship";

  private final ViewPermissionFilter viewFilter;

  public EntityRelationshipPermissionFilter(Authorizer authorizer) {
    this(new ViewPermissionFilter(authorizer));
  }

  EntityRelationshipPermissionFilter(ViewPermissionFilter viewFilter) {
    this.viewFilter = viewFilter;
  }

  /**
   * {@code graph} as the caller may see it, cut in place. {@code rootFqns} are the nodes the walk
   * starts from; the caller has already been authorized to view the table route's root.
   */
  public SearchEntityRelationshipResult filter(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchEntityRelationshipResult graph,
      Set<String> rootFqns) {
    if (needsFiltering(subjectContext) && graph != null) {
      retainOnly(graph, decide(securityContext, graph, rootFqns, true));
    }
    return graph;
  }

  /**
   * A schema's graph starts from every table of the schema, none of which has been authorized, so
   * a table the caller cannot view is removed as well, and the total drops by the tables removed
   * from this page.
   */
  public SearchSchemaEntityRelationshipResult filterSchema(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      SearchSchemaEntityRelationshipResult page,
      String schemaFqn) {
    if (needsFiltering(subjectContext) && page != null && page.getData() != null) {
      SearchEntityRelationshipResult graph = page.getData();
      Set<String> tables = tablesOf(graph, schemaFqn);
      Visibility visibility = decide(securityContext, graph, tables, false);
      int before = tables.size();
      Set<String> kept = new HashSet<>(tables);
      kept.removeIf(fqn -> !visibility.isViewable(fqn));
      retainOnly(graph, visibility);
      reduceTotal(page, before - kept.size());
    }
    return page;
  }

  private static void reduceTotal(SearchSchemaEntityRelationshipResult page, int removedTables) {
    if (page.getPaging() != null && page.getPaging().getTotal() != null) {
      page.getPaging().setTotal(Math.max(0, page.getPaging().getTotal() - removedTables));
    }
  }

  private static Set<String> tablesOf(SearchEntityRelationshipResult graph, String schemaFqn) {
    Set<String> tables = new HashSet<>();
    if (graph.getNodes() != null) {
      graph.getNodes().keySet().stream()
          .filter(fqn -> fqn.startsWith(schemaFqn + "."))
          .forEach(tables::add);
    }
    return tables;
  }

  private static boolean needsFiltering(SubjectContext subjectContext) {
    return subjectContext == null || !subjectContext.isAdmin();
  }

  /** What the caller may view among the nodes and edge ends of a graph. */
  private record Visibility(
      Map<String, UUID> nodeIds, Set<UUID> graphIds, Set<UUID> viewable, Set<UUID> reachable) {
    /** A node of this graph is kept by reachability; any other asset by its own view decision. */
    boolean keepsEntryEnd(UUID id) {
      return graphIds.contains(id) ? reachable.contains(id) : viewable.contains(id);
    }

    boolean isViewable(String fqn) {
      UUID id = nodeIds.get(fqn);
      return id != null && viewable.contains(id);
    }

    boolean keeps(String fqn) {
      UUID id = nodeIds.get(fqn);
      return id != null && reachable.contains(id);
    }
  }

  private Visibility decide(
      SecurityContext securityContext,
      SearchEntityRelationshipResult graph,
      Set<String> rootFqns,
      boolean rootsAreAuthorized) {
    Map<String, UUID> nodeIds = nodeIds(graph);
    Map<UUID, EntityReference> references = references(graph);
    Set<UUID> rootIds = new HashSet<>();
    rootFqns.forEach(fqn -> addIfPresent(rootIds, nodeIds.get(fqn)));
    List<EntityReference> toCheck =
        references.values().stream()
            .filter(ref -> !(rootsAreAuthorized && rootIds.contains(ref.getId())))
            .toList();
    Set<UUID> viewable =
        toCheck.isEmpty()
            ? new HashSet<>()
            : new HashSet<>(viewFilter.viewableIds(securityContext, toCheck));
    if (rootsAreAuthorized) {
      viewable.addAll(rootIds);
    }
    Set<UUID> startingPoints = new HashSet<>(rootIds);
    startingPoints.retainAll(viewable);
    return new Visibility(
        nodeIds,
        new HashSet<>(nodeIds.values()),
        viewable,
        reachableFrom(startingPoints, viewable, graph));
  }

  private static void addIfPresent(Set<UUID> ids, UUID id) {
    if (id != null) {
      ids.add(id);
    }
  }

  /** The viewable ends reached from {@code roots} by walking edges in either direction. */
  private static Set<UUID> reachableFrom(
      Set<UUID> roots, Set<UUID> viewable, SearchEntityRelationshipResult graph) {
    Map<UUID, Set<UUID>> neighbours = new HashMap<>();
    allEdges(graph).forEach(edge -> link(neighbours, edge));
    Set<UUID> reached = new HashSet<>(roots);
    Deque<UUID> pending = new ArrayDeque<>(roots);
    while (!pending.isEmpty()) {
      for (UUID next : neighbours.getOrDefault(pending.poll(), Set.of())) {
        if (viewable.contains(next) && reached.add(next)) {
          pending.add(next);
        }
      }
    }
    return reached;
  }

  private static void link(Map<UUID, Set<UUID>> neighbours, EsEntityRelationshipData edge) {
    UUID from = idOf(edge.getEntity());
    UUID to = idOf(edge.getRelatedEntity());
    if (from != null && to != null) {
      neighbours.computeIfAbsent(from, id -> new HashSet<>()).add(to);
      neighbours.computeIfAbsent(to, id -> new HashSet<>()).add(from);
    }
  }

  private static void retainOnly(SearchEntityRelationshipResult graph, Visibility visibility) {
    retainEdges(graph.getUpstreamEdges(), visibility);
    retainEdges(graph.getDownstreamEdges(), visibility);
    if (graph.getNodes() != null) {
      graph.getNodes().keySet().removeIf(fqn -> !visibility.keeps(fqn));
      Map<UUID, Set<UUID>> upstream = new HashMap<>();
      Map<UUID, Set<UUID>> downstream = new HashMap<>();
      allEdges(graph)
          .forEach(
              edge -> {
                addNeighbour(upstream, idOf(edge.getRelatedEntity()), idOf(edge.getEntity()));
                addNeighbour(downstream, idOf(edge.getEntity()), idOf(edge.getRelatedEntity()));
              });
      graph
          .getNodes()
          .values()
          .forEach(node -> restrictNode(node, visibility, upstream, downstream));
    }
  }

  private static void addNeighbour(Map<UUID, Set<UUID>> neighbours, UUID node, UUID neighbour) {
    if (node != null && neighbour != null) {
      neighbours.computeIfAbsent(node, id -> new HashSet<>()).add(neighbour);
    }
  }

  /**
   * A kept node's document lists the tables it refers to; those the caller cannot view go. Its
   * neighbour counts never exceed the neighbours that are left, so they do not tell how many were
   * removed.
   */
  private static void restrictNode(
      NodeInformation node,
      Visibility visibility,
      Map<UUID, Set<UUID>> upstream,
      Map<UUID, Set<UUID>> downstream) {
    UUID id = idOf(node);
    Set<UUID> upstreamNeighbours = new LinkedHashSet<>(upstream.getOrDefault(id, Set.of()));
    withoutHiddenRelationships(node, visibility, upstreamNeighbours);
    LayerPaging paging = node.getPaging();
    if (paging != null && paging.getEntityUpstreamCount() != null) {
      paging.setEntityUpstreamCount(
          Math.min(paging.getEntityUpstreamCount(), upstreamNeighbours.size()));
    }
    if (paging != null && paging.getEntityDownstreamCount() != null) {
      paging.setEntityDownstreamCount(
          Math.min(
              paging.getEntityDownstreamCount(), downstream.getOrDefault(id, Set.of()).size()));
    }
  }

  private static void withoutHiddenRelationships(
      NodeInformation node, Visibility visibility, Set<UUID> upstreamNeighbours) {
    if (node.getEntity() instanceof Map<?, ?> entity
        && entity.get(UPSTREAM_RELATIONSHIPS) instanceof List<?> entries) {
      List<?> kept = entries.stream().filter(entry -> isViewableEntry(entry, visibility)).toList();
      Map<Object, Object> cleaned = new HashMap<>(entity);
      cleaned.put(UPSTREAM_RELATIONSHIPS, kept);
      node.setEntity(cleaned);
      kept.forEach(
          entry -> {
            UUID upstreamId = entry instanceof Map<?, ?> map ? endId(map.get("entity")) : null;
            if (upstreamId != null) {
              upstreamNeighbours.add(upstreamId);
            }
          });
    }
  }

  private static boolean isViewableEntry(Object entry, Visibility visibility) {
    return entry instanceof Map<?, ?> map
        && isViewableEnd(map.get("entity"), visibility)
        && isViewableEnd(map.get("relatedEntity"), visibility);
  }

  private static boolean isViewableEnd(Object end, Visibility visibility) {
    boolean viewable = end == null;
    if (end != null) {
      UUID id = endId(end);
      viewable = id != null && visibility.keepsEntryEnd(id);
    }
    return viewable;
  }

  private static UUID endId(Object end) {
    UUID id = null;
    if (end instanceof Map<?, ?> ref && ref.get(ID) != null) {
      try {
        id = UUID.fromString(ref.get(ID).toString());
      } catch (IllegalArgumentException e) {
        id = null;
      }
    }
    return id;
  }

  private static void retainEdges(
      Map<String, EsEntityRelationshipData> edges, Visibility visibility) {
    if (edges != null) {
      edges
          .values()
          .removeIf(
              edge ->
                  !isKept(edge.getEntity(), visibility)
                      || !isKept(edge.getRelatedEntity(), visibility));
    }
  }

  private static boolean isKept(RelationshipRef end, Visibility visibility) {
    UUID id = idOf(end);
    return id != null && visibility.reachable().contains(id);
  }

  private static Map<String, UUID> nodeIds(SearchEntityRelationshipResult graph) {
    Map<String, UUID> ids = new HashMap<>();
    if (graph.getNodes() != null) {
      graph.getNodes().forEach((fqn, node) -> addIfPresent(ids, fqn, idOf(node)));
    }
    return ids;
  }

  private static void addIfPresent(Map<String, UUID> ids, String fqn, UUID id) {
    if (id != null) {
      ids.put(fqn, id);
    }
  }

  private static Map<UUID, EntityReference> references(SearchEntityRelationshipResult graph) {
    Map<UUID, EntityReference> references = new HashMap<>();
    if (graph.getNodes() != null) {
      graph.getNodes().values().forEach(node -> addReference(references, referenceOf(node)));
      graph.getNodes().values().forEach(node -> addEntryReferences(references, node));
    }
    allEdges(graph)
        .forEach(
            edge -> {
              addReference(references, referenceOf(edge.getEntity()));
              addReference(references, referenceOf(edge.getRelatedEntity()));
            });
    return references;
  }

  private static void addEntryReferences(
      Map<UUID, EntityReference> references, NodeInformation node) {
    entriesOf(node)
        .forEach(
            entry -> {
              if (entry instanceof Map<?, ?> map) {
                addReference(references, entryReference(map.get("entity")));
                addReference(references, entryReference(map.get("relatedEntity")));
              }
            });
  }

  private static List<?> entriesOf(NodeInformation node) {
    return node != null
            && node.getEntity() instanceof Map<?, ?> entity
            && entity.get(UPSTREAM_RELATIONSHIPS) instanceof List<?> entries
        ? entries
        : List.of();
  }

  private static EntityReference entryReference(Object end) {
    return end instanceof Map<?, ?> ref ? reference(ref.get(ID), ref.get(TYPE)) : null;
  }

  private static void addReference(Map<UUID, EntityReference> references, EntityReference ref) {
    if (ref != null) {
      references.putIfAbsent(ref.getId(), ref);
    }
  }

  private static List<EsEntityRelationshipData> allEdges(SearchEntityRelationshipResult graph) {
    List<EsEntityRelationshipData> edges = new ArrayList<>();
    addAll(edges, graph.getUpstreamEdges());
    addAll(edges, graph.getDownstreamEdges());
    return edges;
  }

  private static void addAll(
      List<EsEntityRelationshipData> target, Map<String, EsEntityRelationshipData> edges) {
    if (!nullOrEmpty(edges)) {
      Collection<EsEntityRelationshipData> values = edges.values();
      target.addAll(values);
    }
  }

  private static UUID idOf(NodeInformation node) {
    EntityReference reference = referenceOf(node);
    return reference == null ? null : reference.getId();
  }

  private static UUID idOf(RelationshipRef end) {
    return end == null ? null : end.getId();
  }

  private static EntityReference referenceOf(NodeInformation node) {
    EntityReference reference = null;
    if (node != null && node.getEntity() instanceof Map<?, ?> entity) {
      Object type = entity.get(ENTITY_TYPE) != null ? entity.get(ENTITY_TYPE) : entity.get(TYPE);
      reference = reference(entity.get(ID), type);
    }
    return reference;
  }

  private static EntityReference referenceOf(RelationshipRef end) {
    return end == null ? null : reference(end.getId(), end.getType());
  }

  private static EntityReference reference(Object id, Object type) {
    EntityReference reference = null;
    if (id != null && type != null && !nullOrEmpty(type.toString())) {
      try {
        reference =
            new EntityReference().withId(UUID.fromString(id.toString())).withType(type.toString());
      } catch (IllegalArgumentException e) {
        reference = null;
      }
    }
    return reference;
  }
}
