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

package org.openmetadata.service.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.lineage.NodeInformation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.PipelineRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.EntityUtil.Fields;

class LineageHydratorTest {
  private static final String UPSTREAM_FQN = "svc.db.schema.raw_orders";
  private static final String DOWNSTREAM_FQN = "svc.db.schema.orders";

  private Authorizer authorizer;
  private SecurityContext securityContext;
  private LineageHydrator hydrator;

  @BeforeEach
  void setUp() {
    Entity.registerEntity(Table.class, Entity.TABLE, stubTableRepository());
    Entity.registerEntity(Pipeline.class, Entity.PIPELINE, stubPipelineRepository());
    authorizer = mock(Authorizer.class);
    securityContext = mock(SecurityContext.class);
    hydrator = new LineageHydrator(authorizer);
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
  }

  @Test
  void pruneUnauthorizedLineageRetainsPermittedEdgePipeline() {
    UUID upstreamId = UUID.randomUUID();
    UUID downstreamId = UUID.randomUUID();
    UUID pipelineId = UUID.randomUUID();
    SearchLineageResult lineage =
        lineageWithPipelineEdge(upstreamId, downstreamId, pipelineId, Entity.PIPELINE);

    hydrator.pruneUnauthorizedLineage(securityContext, lineage, Include.NON_DELETED, false);

    EsLineageData edge = lineage.getUpstreamEdges().get("edge-1");
    assertNotNull(edge);
    assertNotNull(edge.getPipeline());
    assertEquals(Entity.PIPELINE, edge.getPipelineEntityType());
    assertNotNull(edge.getDocId());
  }

  @Test
  void pruneUnauthorizedLineageRedactsDeniedEdgePipelineWhileKeepingTableEdge() {
    UUID upstreamId = UUID.randomUUID();
    UUID downstreamId = UUID.randomUUID();
    UUID pipelineId = UUID.randomUUID();
    doThrow(new AuthorizationException("pipeline denied"))
        .when(authorizer)
        .authorize(
            any(),
            argThat(
                operation -> operation != null && Entity.PIPELINE.equals(operation.getResource())),
            any());
    SearchLineageResult lineage =
        lineageWithPipelineEdge(upstreamId, downstreamId, pipelineId, Entity.PIPELINE);

    hydrator.pruneUnauthorizedLineage(securityContext, lineage, Include.NON_DELETED, false);

    assertEquals(Set.of(UPSTREAM_FQN, DOWNSTREAM_FQN), lineage.getNodes().keySet());
    EsLineageData edge = lineage.getUpstreamEdges().get("edge-1");
    assertNotNull(edge, "Authorized table edge must survive when only its pipeline is denied");
    assertNull(edge.getPipeline());
    assertNull(edge.getPipelineEntityType());
    assertNull(edge.getDocId(), "docId embeds pipelineType:pipelineId and must be cleared");
    assertEquals(upstreamId + "--->" + downstreamId, edge.getDocUniqueId());
  }

  @Test
  void pruneUnauthorizedLineageFailsClosedWhenEdgePipelineLacksEntityType() {
    UUID upstreamId = UUID.randomUUID();
    UUID downstreamId = UUID.randomUUID();
    UUID pipelineId = UUID.randomUUID();
    SearchLineageResult lineage =
        lineageWithPipelineEdge(upstreamId, downstreamId, pipelineId, null);

    hydrator.pruneUnauthorizedLineage(securityContext, lineage, Include.NON_DELETED, false);

    EsLineageData edge = lineage.getUpstreamEdges().get("edge-1");
    assertNotNull(edge);
    assertNull(edge.getPipeline());
    assertNull(edge.getPipelineEntityType());
    assertNull(edge.getDocId());
  }

  @Test
  void pruneUnauthorizedLineageRetainsPipelineAlreadyAuthorizedAsNode() {
    UUID upstreamId = UUID.randomUUID();
    UUID downstreamId = UUID.randomUUID();
    UUID pipelineId = UUID.randomUUID();
    SearchLineageResult lineage =
        lineageWithPipelineEdge(upstreamId, downstreamId, pipelineId, Entity.PIPELINE);
    lineage
        .getNodes()
        .put(
            "airflow.orders_etl",
            new NodeInformation()
                .withEntity(
                    Map.of(
                        "id",
                        pipelineId.toString(),
                        "entityType",
                        Entity.PIPELINE,
                        "fullyQualifiedName",
                        "airflow.orders_etl")));

    hydrator.pruneUnauthorizedLineage(securityContext, lineage, Include.NON_DELETED, false);

    assertEquals(
        Set.of(UPSTREAM_FQN, DOWNSTREAM_FQN, "airflow.orders_etl"), lineage.getNodes().keySet());
    EsLineageData edge = lineage.getUpstreamEdges().get("edge-1");
    assertNotNull(edge.getPipeline());
    assertEquals(Entity.PIPELINE, edge.getPipelineEntityType());
  }

  @Test
  void pruneUnauthorizedLineageScrubsRawNodeUpstreamLineageBeforeSceneEnrichment() {
    UUID upstreamId = UUID.randomUUID();
    UUID downstreamId = UUID.randomUUID();
    UUID pipelineId = UUID.randomUUID();
    doThrow(new AuthorizationException("pipeline denied"))
        .when(authorizer)
        .authorize(
            any(),
            argThat(
                operation -> operation != null && Entity.PIPELINE.equals(operation.getResource())),
            any());
    Map<String, Object> rawEntry = new HashMap<>();
    rawEntry.put("docId", UPSTREAM_FQN + "--->pipeline:" + pipelineId + "--->" + DOWNSTREAM_FQN);
    rawEntry.put("docUniqueId", upstreamId + "--->" + downstreamId);
    rawEntry.put(
        "fromEntity",
        new HashMap<>(
            Map.of(
                "id",
                upstreamId.toString(),
                "type",
                Entity.TABLE,
                "fullyQualifiedName",
                UPSTREAM_FQN)));
    rawEntry.put(
        "pipeline",
        new HashMap<>(
            Map.of(
                "id",
                pipelineId.toString(),
                "name",
                "secret_etl",
                "fullyQualifiedName",
                "airflow.secret_etl")));
    rawEntry.put("pipelineEntityType", Entity.PIPELINE);
    Map<String, Object> downstreamEntity = new HashMap<>();
    downstreamEntity.put("id", downstreamId.toString());
    downstreamEntity.put("entityType", Entity.TABLE);
    downstreamEntity.put("fullyQualifiedName", DOWNSTREAM_FQN);
    downstreamEntity.put("upstreamLineage", new ArrayList<>(List.of(rawEntry)));
    SearchLineageResult focused =
        new SearchLineageResult()
            .withNodes(
                new LinkedHashMap<>(
                    Map.of(
                        UPSTREAM_FQN,
                        tableNode(upstreamId, UPSTREAM_FQN),
                        DOWNSTREAM_FQN,
                        new NodeInformation().withEntity(downstreamEntity))))
            .withUpstreamEdges(new LinkedHashMap<>())
            .withDownstreamEdges(
                new LinkedHashMap<>(
                    Map.of(
                        "edge-1",
                        new EsLineageData()
                            .withDocId(
                                UPSTREAM_FQN
                                    + "--->pipeline:"
                                    + pipelineId
                                    + "--->"
                                    + DOWNSTREAM_FQN)
                            .withDocUniqueId(upstreamId + "--->" + downstreamId)
                            .withFromEntity(tableRef(upstreamId, UPSTREAM_FQN))
                            .withToEntity(tableRef(downstreamId, DOWNSTREAM_FQN))
                            .withPipeline(Map.of("id", pipelineId.toString(), "name", "secret_etl"))
                            .withPipelineEntityType(Entity.PIPELINE))));

    hydrator.pruneUnauthorizedLineage(securityContext, focused, Include.NON_DELETED, false);
    LineageSceneEdges.enrichIndexedUpstreamLineage(focused);

    EsLineageData downstreamEdge = focused.getDownstreamEdges().get("edge-1");
    assertNull(downstreamEdge.getPipeline());
    assertNull(downstreamEdge.getDocId());
    EsLineageData enrichedEdge = focused.getUpstreamEdges().get(upstreamId + "--->" + downstreamId);
    assertNotNull(enrichedEdge, "Authorized table edge must still be enriched from node source");
    assertNull(enrichedEdge.getPipeline(), "Enrichment must not restore a denied edge pipeline");
    assertNull(enrichedEdge.getPipelineEntityType());
    assertNull(enrichedEdge.getDocId());
  }

  private static SearchLineageResult lineageWithPipelineEdge(
      UUID upstreamId, UUID downstreamId, UUID pipelineId, String pipelineEntityType) {
    Map<String, NodeInformation> nodes = new LinkedHashMap<>();
    nodes.put(UPSTREAM_FQN, tableNode(upstreamId, UPSTREAM_FQN));
    nodes.put(DOWNSTREAM_FQN, tableNode(downstreamId, DOWNSTREAM_FQN));
    EsLineageData edge =
        new EsLineageData()
            .withDocId(UPSTREAM_FQN + "--->pipeline:" + pipelineId + "--->" + DOWNSTREAM_FQN)
            .withDocUniqueId(upstreamId + "--->" + downstreamId)
            .withFromEntity(tableRef(upstreamId, UPSTREAM_FQN))
            .withToEntity(tableRef(downstreamId, DOWNSTREAM_FQN))
            .withPipeline(
                Map.of(
                    "id",
                    pipelineId.toString(),
                    "name",
                    "orders_etl",
                    "fullyQualifiedName",
                    "airflow.orders_etl"))
            .withPipelineEntityType(pipelineEntityType);
    Map<String, EsLineageData> upstreamEdges = new LinkedHashMap<>();
    upstreamEdges.put("edge-1", edge);
    return new SearchLineageResult()
        .withNodes(nodes)
        .withUpstreamEdges(upstreamEdges)
        .withDownstreamEdges(new LinkedHashMap<>());
  }

  private static NodeInformation tableNode(UUID id, String fqn) {
    return new NodeInformation()
        .withEntity(
            Map.of("id", id.toString(), "entityType", Entity.TABLE, "fullyQualifiedName", fqn));
  }

  private static RelationshipRef tableRef(UUID id, String fqn) {
    return new RelationshipRef().withId(id).withType(Entity.TABLE).withFullyQualifiedName(fqn);
  }

  private static TableRepository stubTableRepository() {
    TableRepository repository = mock(TableRepository.class);
    when(repository.isSearchIndexable(any())).thenReturn(true);
    when(repository.isVectorEmbeddable(any())).thenReturn(true);
    when(repository.getEntityType()).thenReturn(Entity.TABLE);
    when(repository.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(repository.get(isNull(), anyList(), any(Fields.class), any(Include.class)))
        .thenAnswer(
            invocation -> {
              List<UUID> ids = invocation.getArgument(1);
              return ids.stream().map(id -> new Table().withId(id).withName("t_" + id)).toList();
            });
    return repository;
  }

  private static PipelineRepository stubPipelineRepository() {
    PipelineRepository repository = mock(PipelineRepository.class);
    when(repository.isSearchIndexable(any())).thenReturn(true);
    when(repository.isVectorEmbeddable(any())).thenReturn(true);
    when(repository.getEntityType()).thenReturn(Entity.PIPELINE);
    when(repository.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(repository.get(isNull(), anyList(), any(Fields.class), any(Include.class)))
        .thenAnswer(
            invocation -> {
              List<UUID> ids = invocation.getArgument(1);
              return ids.stream().map(id -> new Pipeline().withId(id).withName("p_" + id)).toList();
            });
    return repository;
  }
}
