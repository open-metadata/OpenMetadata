package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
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
import org.openmetadata.schema.type.LayerPaging;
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
  void nodeCountsNeverExceedTheNeighboursThatAreLeft() {
    SearchEntityRelationshipResult graph = graph();
    graph.getNodes().get(fqn("root")).setPaging(counts(10, 10));
    graph.getNodes().get(fqn("viewable")).setPaging(counts(10, 10));
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    LayerPaging root = graph.getNodes().get(fqn("root")).getPaging();
    assertEquals(1, root.getEntityUpstreamCount());
    assertEquals(0, root.getEntityDownstreamCount());
    LayerPaging viewable = graph.getNodes().get(fqn("viewable")).getPaging();
    assertEquals(0, viewable.getEntityUpstreamCount());
    assertEquals(1, viewable.getEntityDownstreamCount());
  }

  @Test
  void aCountBelowTheNeighboursThatAreLeftIsKeptWhileAnotherIsCapped() {
    SearchEntityRelationshipResult graph = graph();
    graph.getNodes().get(fqn("root")).setPaging(counts(0, 10));
    viewableAre(viewableId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    LayerPaging root = graph.getNodes().get(fqn("root")).getPaging();
    assertEquals(0, root.getEntityUpstreamCount());
    assertEquals(0, root.getEntityDownstreamCount());
  }

  @Test
  void referencesToTablesOutsideTheGraphAreKeptOnlyWhenViewable() {
    SearchEntityRelationshipResult graph = graph();
    UUID outsideViewable = UUID.randomUUID();
    UUID outsideDenied = UUID.randomUUID();
    Map<String, Object> root = (Map<String, Object>) graph.getNodes().get(fqn("root")).getEntity();
    root.put(
        "upstreamEntityRelationship",
        List.of(
            Map.<String, Object>of("entity", ref(viewableId, "viewable")),
            Map.<String, Object>of("entity", ref(deniedId, "denied")),
            Map.<String, Object>of("entity", ref(outsideViewable, "outsideViewable")),
            Map.<String, Object>of("entity", ref(outsideDenied, "outsideDenied"))));
    graph.getNodes().get(fqn("root")).setPaging(counts(10, 10));
    viewableAre(viewableId, outsideViewable);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    List<?> held =
        (List<?>)
            ((Map<?, ?>) graph.getNodes().get(fqn("root")).getEntity())
                .get("upstreamEntityRelationship");
    assertEquals(
        Set.of(viewableId.toString(), outsideViewable.toString()),
        held.stream()
            .map(entry -> ((Map<?, ?>) ((Map<?, ?>) entry).get("entity")).get("id").toString())
            .collect(Collectors.toSet()));
    assertEquals(2, graph.getNodes().get(fqn("root")).getPaging().getEntityUpstreamCount());
  }

  @Test
  void aCallerWithoutASubjectIsFilteredLikeAnyoneElse() {
    SearchEntityRelationshipResult graph = graph();
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, null, graph, Set.of(fqn("root")));

    assertEquals(Set.of(fqn("root"), fqn("viewable")), graph.getNodes().keySet());
  }

  @Test
  void anAdminIsNotChecked() {
    SearchEntityRelationshipResult graph = graph();

    filter.filter(securityContext, subject(true), graph, Set.of(fqn("root")));

    assertEquals(4, graph.getNodes().size());
    verify(viewFilter, never()).viewableIds(any(SecurityContext.class), any(List.class));
  }

  /**
   * The schema's tables are searched with the caller's access, so the total already counts only
   * tables it may view; a table the view check still removes does not change the total page by
   * page.
   */
  @Test
  void aSchemaTotalIsTheTotalTheCallersSearchCounted() {
    SearchEntityRelationshipResult graph = graph();
    SearchSchemaEntityRelationshipResult page =
        new SearchSchemaEntityRelationshipResult()
            .withData(graph)
            .withPaging(new Paging().withOffset(2).withLimit(2).withTotal(4));
    viewableAre(rootId, viewableId, behindDeniedId);

    filter.filterSchema(securityContext, subject(false), page, SCHEMA);

    assertEquals(Set.of(fqn("root"), fqn("viewable"), fqn("behind")), graph.getNodes().keySet());
    assertEquals(new Paging().withOffset(2).withLimit(2).withTotal(4), page.getPaging());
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

  @Test
  void aConstraintKeepsOnlyTheReferredColumnsOfKeptTablesAndGoesWhenNoneRemain() {
    SearchEntityRelationshipResult graph = graph();
    rootDocument(graph)
        .put(
            "tableConstraints",
            List.of(
                constraint(column("viewable"), column("denied")),
                constraint(column("denied")),
                constraint(column("viewable")),
                Map.<String, Object>of("constraintType", "PRIMARY_KEY", "columns", List.of("id"))));
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    List<?> constraints = (List<?>) rootDocument(graph).get("tableConstraints");
    assertEquals(3, constraints.size());
    assertEquals(
        List.of(column("viewable")), ((Map<?, ?>) constraints.get(0)).get("referredColumns"));
    assertEquals(
        List.of(column("viewable")), ((Map<?, ?>) constraints.get(1)).get("referredColumns"));
    assertEquals(false, ((Map<?, ?>) constraints.get(2)).containsKey("referredColumns"));
  }

  @Test
  void aForeignKeyOfTheAiContextFollowsTheSameRule() {
    SearchEntityRelationshipResult graph = graph();
    rootDocument(graph)
        .put(
            "aiContext",
            Map.of(
                "table",
                Map.of(
                    "foreignKeys",
                    List.of(
                        constraint(column("viewable"), column("denied")),
                        constraint(column("denied"))),
                    "frequentJoins",
                    List.of(
                        Map.of("column", "id", "joinedWith", column("denied"), "joinCount", 3),
                        Map.of(
                            "column", "id", "joinedWith", column("viewable"), "joinCount", 2)))));
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    Map<?, ?> table = (Map<?, ?>) ((Map<?, ?>) rootDocument(graph).get("aiContext")).get("table");
    List<?> foreignKeys = (List<?>) table.get("foreignKeys");
    assertEquals(1, foreignKeys.size());
    assertEquals(
        List.of(column("viewable")), ((Map<?, ?>) foreignKeys.get(0)).get("referredColumns"));
    List<?> joins = (List<?>) table.get("frequentJoins");
    assertEquals(1, joins.size());
    assertEquals(column("viewable"), ((Map<?, ?>) joins.get(0)).get("joinedWith"));
  }

  @Test
  void foreignKeyTargetsNameOnlyKeptTables() {
    SearchEntityRelationshipResult graph = graph();
    rootDocument(graph)
        .put(
            "aiContextForeignKeyTargets",
            List.of(column("viewable"), column("denied"), column("root"), column("behind")));
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    assertEquals(
        List.of(column("viewable"), column("root")),
        rootDocument(graph).get("aiContextForeignKeyTargets"));
  }

  @Test
  void aTargetOutsideTheGraphIsDecidedInTheSameBatchAndAnUnknownOneIsDropped() {
    UUID outsideViewable = UUID.randomUUID();
    UUID outsideDenied = UUID.randomUUID();
    Map<String, EntityReference> known =
        Map.of(
            fqn("outsideViewable"), table(outsideViewable, "outsideViewable"),
            fqn("outsideDenied"), table(outsideDenied, "outsideDenied"));
    EntityRelationshipPermissionFilter resolving =
        new EntityRelationshipPermissionFilter(
            viewFilter,
            names ->
                names.stream()
                    .filter(known::containsKey)
                    .collect(Collectors.toMap(name -> name, known::get)));
    SearchEntityRelationshipResult graph = graph();
    rootDocument(graph)
        .put(
            "aiContextForeignKeyTargets",
            List.of(
                column("outsideViewable"),
                column("outsideDenied"),
                column("unknown"),
                "not-a-column"));
    viewableAre(viewableId, behindDeniedId, outsideViewable);

    resolving.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    assertEquals(
        List.of(column("outsideViewable")), rootDocument(graph).get("aiContextForeignKeyTargets"));
  }

  @Test
  void everyOutsideTableIsResolvedInBatchesAndKeepsItsForeignKey() {
    int count = 250;
    Map<String, EntityReference> known = new HashMap<>();
    List<String> targets = new ArrayList<>();
    UUID[] viewable = new UUID[count];
    for (int i = 0; i < count; i++) {
      viewable[i] = UUID.randomUUID();
      known.put(fqn("outside" + i), table(viewable[i], "outside" + i));
      targets.add(column("outside" + i));
    }
    targets.add(column("unknown"));
    List<Integer> batchSizes = new ArrayList<>();
    EntityRelationshipPermissionFilter resolving =
        new EntityRelationshipPermissionFilter(
            viewFilter,
            names -> {
              batchSizes.add(names.size());
              return names.stream()
                  .filter(known::containsKey)
                  .collect(Collectors.toMap(name -> name, known::get));
            });
    SearchEntityRelationshipResult graph = graph();
    rootDocument(graph).put("aiContextForeignKeyTargets", targets);
    List<UUID> allowed = new ArrayList<>(List.of(viewableId, behindDeniedId));
    allowed.addAll(List.of(viewable));
    viewableAre(allowed.toArray(new UUID[0]));

    resolving.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    assertEquals(count, ((List<?>) rootDocument(graph).get("aiContextForeignKeyTargets")).size());
    assertEquals(3, batchSizes.size());
    assertEquals(count + 1, batchSizes.stream().mapToInt(Integer::intValue).sum());
    assertTrue(batchSizes.stream().allMatch(size -> size <= 100));
  }

  @Test
  void aForeignKeyOfAnAdminIsNotChanged() {
    SearchEntityRelationshipResult graph = graph();
    List<Object> constraints = List.of(constraint(column("denied")));
    rootDocument(graph).put("tableConstraints", constraints);

    filter.filter(securityContext, subject(true), graph, Set.of(fqn("root")));

    assertEquals(constraints, rootDocument(graph).get("tableConstraints"));
  }

  @Test
  void anUpstreamLineageEntryNamesOnlyKeptAssets() {
    SearchEntityRelationshipResult graph = graph();
    rootDocument(graph)
        .put(
            "upstreamLineage",
            List.of(
                Map.of("fromEntity", ref(viewableId, "viewable")),
                Map.of("fromEntity", ref(deniedId, "denied"))));
    viewableAre(viewableId, behindDeniedId);

    filter.filter(securityContext, subject(false), graph, Set.of(fqn("root")));

    List<?> lineage = (List<?>) rootDocument(graph).get("upstreamLineage");
    assertEquals(1, lineage.size());
    assertEquals(
        viewableId.toString(),
        ((Map<?, ?>) ((Map<?, ?>) lineage.get(0)).get("fromEntity")).get("id"));
  }

  private static Map<String, Object> rootDocument(SearchEntityRelationshipResult graph) {
    return (Map<String, Object>) graph.getNodes().get(fqn("root")).getEntity();
  }

  private static String column(String table) {
    return fqn(table) + ".id";
  }

  private static Map<String, Object> constraint(String... referredColumns) {
    return Map.of(
        "constraintType",
        "FOREIGN_KEY",
        "columns",
        List.of("id"),
        "referredColumns",
        List.of(referredColumns));
  }

  private static EntityReference table(UUID id, String name) {
    return new EntityReference().withId(id).withType("table").withFullyQualifiedName(fqn(name));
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

  private static LayerPaging counts(int upstream, int downstream) {
    return new LayerPaging()
        .withEntityUpstreamCount(upstream)
        .withEntityDownstreamCount(downstream);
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
