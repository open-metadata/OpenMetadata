/*
 *  Copyright 2026 Collate.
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
package org.openmetadata.service.resources.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.lineage.LineageAggregationRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Verifies that {@link LineageResource#aggregateLineage} passes the resolved root {@link
 * EntityReference} and {@code isConnectedVia(root.getType())} to {@link
 * SearchRepository#lineageToAggregate}, including when the request omits {@code type}.
 */
class LineageResourceAggregateLineageTest {

  private MockedStatic<Entity> entityMock;
  private MockedStatic<SubjectContext> subjectContextMock;
  private SearchRepository searchRepository;
  private SecurityContext securityContext;
  private LineageResource lineageResource;
  private SubjectContext adminContext;

  @BeforeEach
  void setUp() throws Exception {
    entityMock = mockStatic(Entity.class);
    subjectContextMock = mockStatic(SubjectContext.class);
    searchRepository = mock(SearchRepository.class);
    when(searchRepository.getSearchClient()).thenReturn(mock(SearchClient.class));
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
    entityMock.when(Entity::getLineageRepository).thenReturn(mock(LineageRepository.class));

    Principal principal = () -> "admin";
    securityContext = mock(SecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(principal);
    adminContext =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);
    subjectContextMock
        .when(() -> SubjectContext.getSubjectContext("admin"))
        .thenReturn(adminContext);

    when(searchRepository.lineageToAggregate(
            any(LineageAggregationRequest.class), any(EntityReference.class), anyBoolean(), any()))
        .thenReturn(new SearchLineageResult().withNodes(Map.of()));
    when(searchRepository.aggregate(any(AggregationRequest.class), any()))
        .thenReturn(Response.ok("{}").build());

    lineageResource = new LineageResource(mock(Authorizer.class));
  }

  @AfterEach
  void tearDown() {
    subjectContextMock.close();
    entityMock.close();
  }

  @Test
  void untypedPipelineRootResolvesRootAndSetsConnectedViaTrue() throws Exception {
    UUID pipelineId = UUID.randomUUID();
    EntityReference pipelineRoot =
        new EntityReference()
            .withId(pipelineId)
            .withType(Entity.PIPELINE)
            .withName("nightly_etl")
            .withFullyQualifiedName("airflow.nightly_etl");
    when(searchRepository.getLineageRoot("airflow.nightly_etl"))
        .thenReturn(Optional.of(pipelineRoot));
    entityMock.when(() -> Entity.hasEntityRepository(Entity.PIPELINE)).thenReturn(true);
    entityMock
        .when(
            () ->
                Entity.getEntityReferenceByName(
                    Entity.PIPELINE, "airflow.nightly_etl", Include.ALL))
        .thenReturn(pipelineRoot);

    LineageAggregationRequest request =
        new LineageAggregationRequest()
            .withFqn("airflow.nightly_etl")
            .withAggregation(
                new AggregationRequest()
                    .withIndex("all")
                    .withFieldName("fullyQualifiedName")
                    .withFieldValue(".*"));

    try (Response response = lineageResource.aggregateLineage(securityContext, request)) {
      assertEquals(200, response.getStatus());
    }

    verify(searchRepository)
        .lineageToAggregate(eq(request), eq(pipelineRoot), eq(true), eq(adminContext));
  }

  @Test
  void typedTableRootForwardsRootWithConnectedViaFalse() throws Exception {
    UUID tableId = UUID.randomUUID();
    EntityReference tableRoot =
        new EntityReference()
            .withId(tableId)
            .withType(Entity.TABLE)
            .withName("orders")
            .withFullyQualifiedName("svc.db.schema.orders");
    entityMock
        .when(
            () ->
                Entity.getEntityReferenceByName(Entity.TABLE, "svc.db.schema.orders", Include.ALL))
        .thenReturn(tableRoot);

    LineageAggregationRequest request =
        new LineageAggregationRequest()
            .withFqn("svc.db.schema.orders")
            .withType(Entity.TABLE)
            .withAggregation(
                new AggregationRequest()
                    .withIndex("all")
                    .withFieldName("fullyQualifiedName")
                    .withFieldValue(".*"));

    try (Response response = lineageResource.aggregateLineage(securityContext, request)) {
      assertEquals(200, response.getStatus());
    }

    verify(searchRepository)
        .lineageToAggregate(eq(request), eq(tableRoot), eq(false), eq(adminContext));
  }
}
