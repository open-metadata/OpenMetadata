package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.entityRelationship.EsEntityRelationshipData;
import org.openmetadata.schema.api.entityRelationship.RelationshipRef;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.entityRelationship.SearchSchemaEntityRelationshipResult;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.entityRelationship.NodeInformation;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class EntityRelationshipPermissionFilterTest {
  private static final String SCHEMA = "svc.db.schema";
  private final SecurityContext securityContext = mock(SecurityContext.class);
  private final ViewPermissionFilter viewFilter = mock(ViewPermissionFilter.class);
  private final EntityRelationshipPermissionFilter filter =
      new EntityRelationshipPermissionFilter(viewFilter);

  private final UUID rootId = UUID.randomUUID();
  private final UUID viewableId = UUID.randomUUID();
  private final UUID deniedId = UUID.randomUUID();
  private final UUID behindDeniedId = UUID.randomUUID();

  @Test
  void deniedTableIsRemovedWithItsEdgeAndWhatOnlyItReaches() {
    SearchEntityRelationshipResult graph = graph();
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    assertEquals(Set.of(fqn("root"), fqn("viewable")), graph.getNodes().keySet());
    assertEquals(Set.of("root-viewable"), graph.getUpstreamEdges().keySet());
    assertEquals(Set.of(), graph.getDownstreamEdges().keySet());
  }

  @Test
  void deniedReferenceIsRemovedFromAKeptNodesDocument() {
    SearchEntityRelationshipResult graph = graph();
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    List<?> held =
        (List<?>)
            ((Map<?, ?>) graph.getNodes().get(fqn("root")).getEntity())
                .get("upstreamEntityRelationship");
    assertEquals(1, held.size());
  }

  @Test
  void anAdminIsNotChecked() {
    SearchEntityRelationshipResult graph = graph();

    filter.filter(securityContext, subject(true), graph, Set.of(fqn("root")));

    assertEquals(4, graph.getNodes().size());
    verify(viewFilter, never()).viewableIds(any(SecurityContext.class), any(List.class));
  }

  @Test
  void aSchemaTotalDropsByTheDeniedTablesOfThePage() {
    SearchEntityRelationshipResult graph = graph();
    SearchSchemaEntityRelationshipResult page =
        new SearchSchemaEntityRelationshipResult()
            .withData(graph)
            .withPaging(new Paging().withTotal(4));
    viewableAre(rootId, viewableId, behindDeniedId);

    filter.filterSchema(securityContext, subject(false), page, SCHEMA);

    assertEquals(Set.of(fqn("root"), fqn("viewable"), fqn("behind")), graph.getNodes().keySet());
    assertEquals(3, page.getPaging().getTotal());
  }

  @Test
  void aNodeWithoutAnIdentityIsNotReturned() {
    SearchEntityRelationshipResult graph = graph();
    graph.getNodes().put(fqn("anonymous"), new NodeInformation().withEntity(Map.of()));
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    assertEquals(false, graph.getNodes().containsKey(fqn("anonymous")));
  }

  @Test
  void theSameGraphIsReturnedWhenThereIsNothingToFilter() {
    assertSame(null, filter.filter(securityContext, subject(false), null, Set.of()));
  }

  private void viewableAre(UUID... ids) {
    Set<UUID> viewable = Set.of(ids);
    when(viewFilter.viewableIds(any(SecurityContext.class), any(List.class)))
        .thenAnswer(
            invocation ->
                ((List<EntityReference>) invocation.getArgument(1))
                    .stream()
                        .map(EntityReference::getId)
                        .filter(viewable::contains)
                        .collect(Collectors.toSet()));
  }

  private static SubjectContext subject(boolean admin) {
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.isAdmin()).thenReturn(admin);
    return subject;
  }

  private static String fqn(String name) {
    return SCHEMA + "." + name;
  }

  /** root refers to viewable and to denied; behind refers to denied. */
  private SearchEntityRelationshipResult graph() {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(fqn("root"), node(rootId, fqn("root"), true));
    nodes.put(fqn("viewable"), node(viewableId, fqn("viewable"), false));
    nodes.put(fqn("denied"), node(deniedId, fqn("denied"), false));
    nodes.put(fqn("behind"), node(behindDeniedId, fqn("behind"), false));
    Map<String, EsEntityRelationshipData> upstream = new HashMap<>();
    upstream.put("root-viewable", edge(viewableId, "viewable", rootId, "root"));
    upstream.put("root-denied", edge(deniedId, "denied", rootId, "root"));
    Map<String, EsEntityRelationshipData> downstream = new HashMap<>();
    downstream.put("denied-behind", edge(deniedId, "denied", behindDeniedId, "behind"));
    return new SearchEntityRelationshipResult()
        .withNodes(nodes)
        .withUpstreamEdges(upstream)
        .withDownstreamEdges(downstream);
  }

  private NodeInformation node(UUID id, String fqn, boolean holdsReferences) {
    Map<String, Object> entity = new HashMap<>();
    entity.put("id", id.toString());
    entity.put("entityType", "table");
    entity.put("fullyQualifiedName", fqn);
    if (holdsReferences) {
      entity.put(
          "upstreamEntityRelationship",
          List.of(
              Map.<String, Object>of("entity", ref(viewableId, "viewable")),
              Map.<String, Object>of("entity", ref(deniedId, "denied"))));
    }
    return new NodeInformation().withEntity(entity);
  }

  private static Map<String, Object> ref(UUID id, String name) {
    return Map.of("id", id.toString(), "fullyQualifiedName", fqn(name), "type", "table");
  }

  private static EsEntityRelationshipData edge(UUID fromId, String from, UUID toId, String to) {
    return new EsEntityRelationshipData()
        .withEntity(
            new RelationshipRef()
                .withId(fromId)
                .withFullyQualifiedName(fqn(from))
                .withType("table"))
        .withRelatedEntity(
            new RelationshipRef().withId(toId).withFullyQualifiedName(fqn(to)).withType("table"));
  }
}
