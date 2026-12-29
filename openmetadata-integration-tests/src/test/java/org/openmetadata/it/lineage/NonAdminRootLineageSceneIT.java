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

package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.api.lineage.LineageScene;
import org.openmetadata.schema.api.lineage.LineageSceneEdge;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Verifies non-admin unfocused {@code GET /v1/lineage/scene} against the live search engine after
 * switching non-admin root reads to bounded {@code search_after} paging with band-specific source
 * projection (#40988).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class NonAdminRootLineageSceneIT {
  private static final Logger LOG = LoggerFactory.getLogger(NonAdminRootLineageSceneIT.class);
  private static final Duration INDEXED = Duration.ofSeconds(60);
  private static final Duration POLL = Duration.ofMillis(500);
  private static final Map<String, String> RECURSIVE_HARD_DELETE =
      Map.of("hardDelete", "true", "recursive", "true");
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SCENE_PATH = "/v1/lineage/scene";
  private static final String ENGINE_INVALID_QUERY_FILTER =
      "{\"query_string\":{\"query\":\"name:(\"}}";

  private OpenMetadataClient admin;
  private OpenMetadataClient nonAdmin;
  private OpenMetadataClient denyPipelineClient;
  private TestNamespace namespace;
  private DatabaseService sourceService;
  private DatabaseService targetService;
  private PipelineService pipelineService;
  private Table sourceTable;
  private Table targetTable;
  private Pipeline pipeline;
  private Policy denyPipelinePolicy;
  private Role denyPipelineRole;
  private User denyPipelineUser;
  private String sourceColumn;
  private String targetColumn;
  private String servicesFilter;

  @BeforeAll
  void setUp() throws Exception {
    admin = SdkClients.adminClient();
    nonAdmin = SdkClients.testUserClient();
    namespace = new TestNamespace("NonAdminRootLineageSceneIT");
    sourceService = DatabaseServiceTestFactory.createPostgres(namespace);
    targetService = DatabaseServiceTestFactory.createSnowflake(namespace);
    pipelineService = PipelineServiceTestFactory.createAirflow(namespace);
    DatabaseSchema sourceSchema = DatabaseSchemaTestFactory.createSimple(namespace, sourceService);
    DatabaseSchema targetSchema = DatabaseSchemaTestFactory.createSimple(namespace, targetService);
    sourceTable = createTable(sourceSchema, "root_src");
    targetTable = createTable(targetSchema, "root_dst");
    pipeline =
        admin
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(namespace.prefix("root_etl"))
                    .withService(pipelineService.getFullyQualifiedName()));
    sourceColumn = sourceTable.getColumns().getFirst().getFullyQualifiedName();
    targetColumn = targetTable.getColumns().getFirst().getFullyQualifiedName();
    servicesFilter =
        String.format(
            "{\"terms\":{\"service.fullyQualifiedName.keyword\":[\"%s\",\"%s\"]}}",
            sourceService.getFullyQualifiedName(), targetService.getFullyQualifiedName());
    addLineageWithPipelineAndColumns();
    createDenyPipelineUser();
  }

  private void createDenyPipelineUser() {
    denyPipelinePolicy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(namespace.prefix("deny_pipeline_view"))
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("denyPipelineView")
                                .withResources(List.of("pipeline"))
                                .withOperations(List.of(MetadataOperation.VIEW_BASIC))
                                .withEffect(Rule.Effect.DENY))));
    denyPipelineRole =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(namespace.prefix("deny_pipeline_role"))
                    .withPolicies(List.of(denyPipelinePolicy.getFullyQualifiedName())));
    String userName = "no-pipeline-" + namespace.uniqueShortId();
    String email = userName + "@test.openmetadata.org";
    denyPipelineUser =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(email)
                    .withRoles(List.of(denyPipelineRole.getId())));
    denyPipelineClient = SdkClients.createClient(email, email, new String[] {});
  }

  @AfterAll
  void tearDown() {
    deleteQuietly(
        "denyPipelineUser",
        () -> {
          if (denyPipelineUser != null) {
            admin.users().delete(denyPipelineUser.getId().toString(), RECURSIVE_HARD_DELETE);
          }
        });
    deleteQuietly(
        "denyPipelineRole",
        () -> {
          if (denyPipelineRole != null) {
            admin.roles().delete(denyPipelineRole.getId().toString(), RECURSIVE_HARD_DELETE);
          }
        });
    deleteQuietly(
        "denyPipelinePolicy",
        () -> {
          if (denyPipelinePolicy != null) {
            admin.policies().delete(denyPipelinePolicy.getId().toString(), RECURSIVE_HARD_DELETE);
          }
        });
    deleteQuietly(
        "sourceService",
        () -> {
          if (sourceService != null) {
            admin
                .databaseServices()
                .delete(sourceService.getId().toString(), RECURSIVE_HARD_DELETE);
          }
        });
    deleteQuietly(
        "targetService",
        () -> {
          if (targetService != null) {
            admin
                .databaseServices()
                .delete(targetService.getId().toString(), RECURSIVE_HARD_DELETE);
          }
        });
    deleteQuietly(
        "pipelineService",
        () -> {
          if (pipelineService != null) {
            admin
                .pipelineServices()
                .delete(pipelineService.getId().toString(), RECURSIVE_HARD_DELETE);
          }
        });
  }

  private static void deleteQuietly(String label, Runnable deleteAction) {
    try {
      deleteAction.run();
    } catch (RuntimeException error) {
      LOG.warn(
          "Failed to clean up {} in NonAdminRootLineageSceneIT: {}", label, error.getMessage());
    }
  }

  @Test
  void nonAdminRootLayerSceneReturnsCrossServiceEdgeFromPagedParticipants() {
    LineageScene scene =
        awaitRootScene(
            LineageBand.LAYER,
            loaded ->
                hasEdgeBetween(
                    loaded,
                    sourceService.getFullyQualifiedName(),
                    targetService.getFullyQualifiedName()));

    assertEquals(LineageBand.LAYER, scene.getBand());
    assertTrue(Boolean.TRUE.equals(scene.getSampled()));
    assertTrue(
        hasEdgeBetween(
            scene, sourceService.getFullyQualifiedName(), targetService.getFullyQualifiedName()),
        "Expected cross-service LAYER edge "
            + sourceService.getFullyQualifiedName()
            + " -> "
            + targetService.getFullyQualifiedName());
  }

  @Test
  void nonAdminRootAssetSceneProjectsPipelineReferenceOntoEdge() {
    LineageScene scene =
        awaitRootScene(
            LineageBand.ASSET,
            loaded ->
                loaded.getEdges().stream()
                    .anyMatch(
                        edge ->
                            edge.getPipeline() != null
                                && pipeline.getId().equals(edge.getPipeline().getId())));

    LineageSceneEdge assetEdge =
        scene.getEdges().stream()
            .filter(
                edge ->
                    edge.getPipeline() != null
                        && pipeline.getId().equals(edge.getPipeline().getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(LineageBand.ASSET, scene.getBand());
    assertTrue(Boolean.TRUE.equals(scene.getSampled()));
    assertNotNull(assetEdge.getPipeline());
    assertEquals(pipeline.getId(), assetEdge.getPipeline().getId());
    assertEquals("pipeline", assetEdge.getPipeline().getType());
    assertEquals(pipeline.getFullyQualifiedName(), assetEdge.getPipeline().getFullyQualifiedName());
  }

  @Test
  void nonAdminRootAssetSceneRedactsDeniedEdgePipeline() {
    assertEquals(
        targetTable.getId(),
        denyPipelineClient.tables().get(targetTable.getId().toString()).getId());
    assertThrows(
        ForbiddenException.class,
        () -> denyPipelineClient.pipelines().get(pipeline.getId().toString()));
    String sourceDatabaseFqn = sourceTable.getDatabase().getFullyQualifiedName();
    String targetDatabaseFqn = targetTable.getDatabase().getFullyQualifiedName();

    LineageScene scene =
        awaitRootScene(
            denyPipelineClient,
            LineageBand.ASSET,
            loaded -> hasEdgeBetween(loaded, sourceDatabaseFqn, targetDatabaseFqn));

    LineageSceneEdge assetEdge = findEdgeBetween(scene, sourceDatabaseFqn, targetDatabaseFqn);
    assertEquals(LineageBand.ASSET, scene.getBand());
    assertNull(assetEdge.getPipeline(), "Denied pipeline must be redacted from scene edge");
    assertFalse(
        assetEdge.getUnderlyingEdgeIds().stream()
            .anyMatch(id -> id.contains(pipeline.getId().toString())),
        "Denied pipeline id must not leak in underlyingEdgeIds");
  }

  @Test
  void nonAdminRootFieldSceneReturnsColumnEdgeFromProjectedSource() {
    LineageScene scene =
        awaitRootScene(
            LineageBand.FIELD,
            loaded ->
                loaded.getEdges().stream()
                    .anyMatch(
                        edge ->
                            edge.getBand() == LineageBand.FIELD
                                && edge.getFrom().contains(sourceColumn)
                                && edge.getTo().contains(targetColumn)));

    assertEquals(LineageBand.FIELD, scene.getBand());
    assertTrue(Boolean.TRUE.equals(scene.getSampled()));
    assertTrue(
        scene.getEdges().stream()
            .anyMatch(
                edge ->
                    edge.getBand() == LineageBand.FIELD
                        && edge.getFrom().contains(sourceColumn)
                        && edge.getTo().contains(targetColumn)),
        "Expected column edge " + sourceColumn + " -> " + targetColumn + " in FIELD scene");
  }

  @Test
  void nonAdminRootSceneRejectsEngineInvalidQueryFilterWithBadRequest() {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("lens", LineageLens.SERVICE.value())
            .queryParam("band", LineageBand.LAYER.value())
            .queryParam("query_filter", ENGINE_INVALID_QUERY_FILTER)
            .build();

    InvalidRequestException error =
        assertThrows(
            InvalidRequestException.class,
            () ->
                nonAdmin
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, SCENE_PATH, null, options));

    assertEquals(400, error.getStatusCode());
    assertTrue(error.getMessage().startsWith("Invalid query_filter"), error.getMessage());
  }

  private Table createTable(DatabaseSchema schema, String suffix) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(namespace.prefix(suffix))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(ColumnBuilder.of("order_id", "BIGINT").build())));
  }

  private void addLineageWithPipelineAndColumns() throws Exception {
    LineageDetails details = new LineageDetails().withPipeline(pipeline.getEntityReference());
    details
        .getColumnsLineage()
        .add(new ColumnLineage().withFromColumns(List.of(sourceColumn)).withToColumn(targetColumn));
    AddLineage request =
        new AddLineage()
            .withEdge(
                new EntitiesEdge()
                    .withFromEntity(sourceTable.getEntityReference())
                    .withToEntity(targetTable.getEntityReference())
                    .withLineageDetails(details));
    admin.getHttpClient().executeForString(HttpMethod.PUT, "/v1/lineage", request);
  }

  private static boolean hasEdgeBetween(LineageScene scene, String fromFqn, String toFqn) {
    return findEdgeBetweenOrNull(scene, fromFqn, toFqn) != null;
  }

  private static LineageSceneEdge findEdgeBetween(
      LineageScene scene, String fromFqn, String toFqn) {
    LineageSceneEdge edge = findEdgeBetweenOrNull(scene, fromFqn, toFqn);
    assertNotNull(edge, "Expected edge " + fromFqn + " -> " + toFqn);
    return edge;
  }

  private static LineageSceneEdge findEdgeBetweenOrNull(
      LineageScene scene, String fromFqn, String toFqn) {
    String fromId =
        scene.getNodes().stream()
            .filter(node -> fromFqn.equals(node.getFullyQualifiedName()))
            .map(node -> node.getId())
            .findFirst()
            .orElse(null);
    String toId =
        scene.getNodes().stream()
            .filter(node -> toFqn.equals(node.getFullyQualifiedName()))
            .map(node -> node.getId())
            .findFirst()
            .orElse(null);
    LineageSceneEdge matched = null;
    if (fromId != null && toId != null) {
      matched =
          scene.getEdges().stream()
              .filter(edge -> fromId.equals(edge.getFrom()) && toId.equals(edge.getTo()))
              .findFirst()
              .orElse(null);
    }
    return matched;
  }

  private LineageScene awaitRootScene(LineageBand band, Predicate<LineageScene> ready) {
    return awaitRootScene(nonAdmin, band, ready);
  }

  private LineageScene awaitRootScene(
      OpenMetadataClient client, LineageBand band, Predicate<LineageScene> ready) {
    LineageScene[] holder = {null};
    Awaitility.await(
            "non-admin root " + band + " scene for " + targetService.getFullyQualifiedName())
        .atMost(INDEXED)
        .pollDelay(Duration.ZERO)
        .pollInterval(POLL)
        .ignoreException(IOException.class)
        .until(
            () -> {
              LineageScene scene = fetchRootScene(client, band);
              boolean matched = ready.test(scene);
              if (matched) {
                holder[0] = scene;
              }
              return matched;
            });
    return holder[0];
  }

  private LineageScene fetchRootScene(OpenMetadataClient client, LineageBand band)
      throws IOException {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("lens", LineageLens.SERVICE.value())
            .queryParam("band", band.value())
            .queryParam("size", "200")
            .queryParam("includeDeleted", "false")
            .queryParam("query_filter", servicesFilter)
            .build();
    String body =
        client.getHttpClient().executeForString(HttpMethod.GET, SCENE_PATH, null, options);
    return MAPPER.readValue(body, LineageScene.class);
  }
}
