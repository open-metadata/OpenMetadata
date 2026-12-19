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

package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Every search-lineage response keeps a node's {@code lineageSqlQueries} only while a kept {@code
 * upstreamLineage} entry names it: on a graph, on a filtered page decided on the page and on the
 * walk, on an entity-count page, in both directions, and on the data-quality lineage.
 */
class SearchLineageNodeSqlTest {
  private static final String ROOT = "svc.db.schema.root";
  private static final String CHILD = "svc.db.schema.child";
  private static final UUID HIDDEN_UPSTREAM = UUID.randomUUID();
  private static final String KEPT_SQL = "select kept";
  private static final String DROPPED_SQL = "select dropped";
  private static final Map<String, Object> KEPT_ONLY = Map.of("1", KEPT_SQL);
  private static final SubjectContext RESTRICTED =
      new SubjectContext(
          new User().withId(UUID.randomUUID()).withName("u").withEmail("u@x.org"), null);

  /** Registered here, as {@code SearchLineagePermissionFilterTest} does: the type map is static. */
  @BeforeAll
  static void registerRepository() {
    Entity.registerEntity(Table.class, Entity.TABLE, tables());
  }

  @Test
  void aGraphNodeKeepsOnlyTheSqlItsKeptEntriesNameInEitherDirection() {
    for (LineageDirection direction : LineageDirection.values()) {
      SearchLineageResult lineage = rootAndChild(direction);

      restrictedFilter().filter(mock(SecurityContext.class), RESTRICTED, lineage, ROOT);

      assertKeepsOnlyTheViewableEntry(lineage, CHILD, direction.name());
    }
  }

  @Test
  void aFilteredPageNodeKeepsOnlyTheSqlItsKeptEntriesNameOnThePageAndOnTheWalk() throws Exception {
    SearchRepository previous = Entity.getSearchRepository();
    SearchRepository search = mock(SearchRepository.class);
    when(search.lineageWalkedForPage(any(), any()))
        .thenAnswer(call -> rootAndChild(LineageDirection.DOWNSTREAM));
    try {
      Entity.setSearchRepository(search);
      SearchLineageResult settledOnPage = rootAndChild(LineageDirection.DOWNSTREAM);
      SearchLineageResult walked = rootAndChild(LineageDirection.DOWNSTREAM);

      restrictedFilter()
          .filterLineagePage(
              mock(SecurityContext.class), RESTRICTED, settledOnPage, filteredPage(true));
      restrictedFilter()
          .filterLineagePage(mock(SecurityContext.class), RESTRICTED, walked, filteredPage(false));

      assertKeepsOnlyTheViewableEntry(settledOnPage, CHILD, "graph page");
      assertKeepsOnlyTheViewableEntry(walked, CHILD, "whole filtered lineage");
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  @Test
  void anEntityCountPageNodeKeepsOnlyTheSqlItsKeptEntriesName() throws Exception {
    SearchRepository previous = Entity.getSearchRepository();
    SearchRepository search = mock(SearchRepository.class);
    when(search.walkLineage(any(SearchLineageRequest.class), any(), anyInt()))
        .thenAnswer(call -> rootAndChild(LineageDirection.DOWNSTREAM));
    try {
      Entity.setSearchRepository(search);
      SearchLineageResult page = rootAndChild(LineageDirection.DOWNSTREAM);

      restrictedFilter()
          .filterPage(
              mock(SecurityContext.class),
              RESTRICTED,
              page,
              new EntityCountLineageRequest()
                  .withFqn(ROOT)
                  .withDirection(LineageDirection.DOWNSTREAM)
                  .withNodeDepth(1)
                  .withMaxDepth(1));

      assertKeepsOnlyTheViewableEntry(page, CHILD, "entity-count page");
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  @Test
  void aDataQualityLineageNodeKeepsOnlyTheSqlItsKeptEntriesName() {
    Authorizer previous = Entity.getAuthorizer();
    Authorizer authorizer = mock(Authorizer.class);
    doAnswer(SearchLineageNodeSqlTest::refuseTheHiddenUpstream)
        .when(authorizer)
        .authorize(any(), any(), any());
    Map<String, Object> child = documentWithSql(CHILD);
    Set<Map<String, Object>> nodes = new HashSet<>(List.of(child));
    try {
      Entity.setAuthorizer(authorizer);

      SearchLineagePermissionFilter.filterDataQualityLineageFor(RESTRICTED, nodes, new HashSet<>());

      Map<String, Object> kept = nodes.iterator().next();
      assertEquals(1, UpstreamLineageEntries.of(kept).size());
      assertEquals(KEPT_ONLY, kept.get(UpstreamLineageEntries.SQL_QUERIES));
    } finally {
      Entity.setAuthorizer(previous);
    }
  }

  private static Object refuseTheHiddenUpstream(InvocationOnMock invocation) {
    ResourceContextInterface resource = invocation.getArgument(2);
    if (resource.getEntity() != null && HIDDEN_UPSTREAM.equals(resource.getEntity().getId())) {
      throw new AuthorizationException("hidden");
    }
    return null;
  }

  /** Decides as a caller who may view both nodes and the root's upstream, not the hidden one. */
  private static SearchLineagePermissionFilter restrictedFilter() {
    ViewPermissionFilter decisions = mock(ViewPermissionFilter.class);
    when(decisions.viewableIds(any(), anyList()))
        .thenAnswer(
            call -> {
              List<EntityReference> refs = call.getArgument(1);
              Set<UUID> viewable = new HashSet<>();
              refs.stream()
                  .map(EntityReference::getId)
                  .filter(id -> !HIDDEN_UPSTREAM.equals(id))
                  .forEach(viewable::add);
              return viewable;
            });
    return new SearchLineagePermissionFilter(decisions);
  }

  private static void assertKeepsOnlyTheViewableEntry(
      SearchLineageResult lineage, String fqn, String where) {
    Map<String, Object> node = lineage.getNodes().get(fqn).getEntity();
    assertEquals(1, UpstreamLineageEntries.of(node).size(), where);
    assertEquals(KEPT_ONLY, node.get(UpstreamLineageEntries.SQL_QUERIES), where);
  }

  /** The root and a child it is linked to, the edge drawn in {@code direction}. */
  private static SearchLineageResult rootAndChild(LineageDirection direction) {
    Map<String, NodeInformation> nodes = new HashMap<>();
    nodes.put(ROOT, new NodeInformation().withEntity(document(ROOT)));
    nodes.put(CHILD, new NodeInformation().withEntity(documentWithSql(CHILD)));
    boolean upstream = direction == LineageDirection.UPSTREAM;
    EsLineageData edge =
        new EsLineageData()
            .withFromEntity(new RelationshipRef().withFullyQualifiedName(upstream ? CHILD : ROOT))
            .withToEntity(new RelationshipRef().withFullyQualifiedName(upstream ? ROOT : CHILD));
    Map<String, EsLineageData> edges = new HashMap<>(Map.of("edge", edge));
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(upstream ? edges : new HashMap<>())
        .withDownstreamEdges(upstream ? new HashMap<>() : edges);
  }

  private static SearchLineageRequest filteredPage(boolean graphPage) {
    return new SearchLineageRequest()
        .withFqn(ROOT)
        .withGraphPage(graphPage)
        .withPreservePaths(true)
        .withQueryFilter(
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"serviceType\":\"Mysql\"}}]}}}");
  }

  /** A node with an entry from an asset the caller may view and one from an asset it may not. */
  private static Map<String, Object> documentWithSql(String fqn) {
    Map<String, Object> kept = UpstreamLineageEntriesTest.entry(UUID.randomUUID(), null);
    kept.put("sqlQueryKey", "1");
    Map<String, Object> dropped = UpstreamLineageEntriesTest.entry(HIDDEN_UPSTREAM, null);
    dropped.put("sqlQueryKey", "2");
    Map<String, Object> document = document(fqn);
    document.put(UpstreamLineageEntries.FIELD, new ArrayList<>(List.of(kept, dropped)));
    document.put(
        UpstreamLineageEntries.SQL_QUERIES, new HashMap<>(Map.of("1", KEPT_SQL, "2", DROPPED_SQL)));
    return document;
  }

  private static Map<String, Object> document(String fqn) {
    return new HashMap<>(
        Map.of(
            "fullyQualifiedName",
            fqn,
            "id",
            UUID.nameUUIDFromBytes(fqn.getBytes()).toString(),
            "entityType",
            Entity.TABLE));
  }

  // The registration is global and never torn down, so the stand-in answers the indexing policy
  // hooks the way the real repository does.
  private static TableRepository tables() {
    TableRepository tables = mock(TableRepository.class);
    when(tables.isSearchIndexable(any())).thenReturn(true);
    when(tables.isVectorEmbeddable(any())).thenReturn(true);
    when(tables.getEntityType()).thenReturn(Entity.TABLE);
    when(tables.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(tables.get(isNull(), anyList(), any(Fields.class), any(Include.class)))
        .thenAnswer(
            invocation -> {
              List<UUID> ids = invocation.getArgument(1);
              return ids.stream()
                  .map(
                      id ->
                          new Table()
                              .withId(id)
                              .withName("t_" + id)
                              .withFullyQualifiedName("svc.db.sch.t_" + id))
                  .toList();
            });
    return tables;
  }
}
